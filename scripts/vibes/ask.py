#!/usr/bin/env python3
"""Asks the model of Anthropic how the works of works.json feel, three times each, and then makes the page for a person.

    TASTEBUDS_ANTHROPIC_APIKEY=... scripts/vibes/ask.py

Says first what that costs at most, and asks. Every answer is kept in docs/research/vibe-axes/answers.jsonl, together with what it
cost, so a run that was interrupted goes on where it stopped. Delete that file only to pay for everything again.
"""

import fcntl
import hashlib
import http.client
import json
import os
import pathlib
import re
import sys
import time
import urllib.parse
from typing import NamedTuple

import page
from axes import AXES, FOLDER, FULL, ROUNDS, RUBRIC, works

ADDRESS = "https://api.anthropic.com"
MODEL = "claude-haiku-5-5"
KEY = "TASTEBUDS_ANTHROPIC_APIKEY"

# In billionths of a dollar. That is the price of a million tokens in dollars, times 1000.
PRICES = {"input_tokens": 100, "cache_creation_input_tokens": 125, "cache_read_input_tokens": 10, "output_tokens": 500}
DOLLAR = 1_000_000_000
LIMIT = DOLLAR
"""All runs together never cost more."""

MAX_ANSWER_TOKENS = 500
"""The 16 numbers with their names need about 150."""
ADDED_TOKENS = 2_000
"""More than what Anthropic adds to a request to explain the form of the answer. It doesn't say how much that is."""
MAX_ANSWER_BYTES = 64 * 1024

TIMEOUT_SECONDS = 200
"""The first request waits until the form of the answer is compiled, which can take 180 seconds."""
PAUSES = [2, 5, 15, 45]
LONGEST_PAUSE = 300
MOST_UNUSABLE = 2
"""So often we pay for an answer about the same thing that we can't use."""

VALUES = list(range(-FULL, FULL + 1))
FORM = {
    "type": "object",
    "$defs": {"value": {"type": "integer", "enum": VALUES}},
    "properties": {axis: {"$ref": "#/$defs/value"} for axis in AXES},
    "required": list(AXES),
    "additionalProperties": False,
}


class Result(NamedTuple):
    outcome: str
    """READ, UNUSABLE for an answer that isn't what we asked for, FAILED when asking again can help, or REFUSED."""
    cost: int | None = 0
    """None when nobody knows it."""
    values: list[int] | None = None
    status: int | None = None
    pause: int | None = None
    """For how many seconds the model asks us to wait."""


def request(work: dict) -> bytes:
    question = {"kind": work["kind"], "title": work["title"], "year": work["year"], "creators": work["creators"]}
    body = {
        "model": MODEL,
        "max_tokens": MAX_ANSWER_TOKENS,
        "thinking": {"type": "disabled"},
        "system": [{"type": "text", "text": RUBRIC, "cache_control": {"type": "ephemeral"}}],
        "messages": [{"role": "user", "content": json.dumps(question, ensure_ascii=False)}],
        "output_config": {"format": {"type": "json_schema", "schema": FORM}},
    }
    return json.dumps(body, ensure_ascii=False).encode()


def highest_price(body: bytes) -> int:
    """What a request can cost at most: a token has at least one byte."""
    return (len(body) + ADDED_TOKENS) * PRICES["cache_creation_input_tokens"] + MAX_ANSWER_TOKENS * PRICES["output_tokens"]


def send(body: bytes, key: str) -> Result:
    """Never repeats anything, and lets no error out, because its message could quote the key."""
    address = urllib.parse.urlsplit(ADDRESS)
    connect = http.client.HTTPSConnection if address.scheme == "https" else http.client.HTTPConnection
    connection = connect(address.hostname, address.port, timeout=TIMEOUT_SECONDS)
    headers = {"Authorization": f"Bearer {key}", "anthropic-version": "2026-10-21", "Content-Type": "application/json"}
    try:
        connection.connect()
    except OSError:
        return Result("FAILED")
    try:
        connection.request("POST", "/v1/messages", body, headers)
        response = connection.getresponse()
        if response.status == 200:
            return read(response.read(MAX_ANSWER_BYTES))
        pause = response.getheader("retry-after", "")
        pause = min(int(pause), LONGEST_PAUSE) if re.fullmatch(r"\d{1,9}", pause) else None
        if response.status in (429, 503, 529):
            return Result("FAILED", status=response.status, pause=pause)
        if response.status >= 500:
            return Result("FAILED", cost=None, status=response.status, pause=pause)
        return Result("REFUSED", status=response.status)
    except (OSError, http.client.HTTPException):
        return Result("FAILED", cost=None)
    finally:
        connection.close()


def read(answer: bytes) -> Result:
    try:
        message = json.loads(answer)
        cost = cost_of(message["usage"])
    except (ValueError, KeyError, TypeError, AttributeError, RecursionError):
        return Result("UNUSABLE", cost=None)
    try:
        found = json.loads("".join(block["text"] for block in message["content"] if block["type"] == "text"))
        values = [found[axis] for axis in AXES]
    except (ValueError, KeyError, TypeError, RecursionError):
        return Result("UNUSABLE", cost)
    is_usable = message.get("stop_reason") == "end_turn" and all(type(value) is int and value in VALUES for value in values)
    return Result("READ", cost, values) if is_usable else Result("UNUSABLE", cost)


def cost_of(usage: dict) -> int | None:
    if not {"input_tokens", "output_tokens"} <= usage.keys():
        return None
    tokens = {name: usage.get(name) or 0 for name in PRICES}
    if not all(type(number) is int and number >= 0 for number in tokens.values()):
        return None
    return sum(number * PRICES[name] for name, number in tokens.items())


class Answers:
    """
    The file with everything that was asked. A line is written before a request, with the most that it can cost, and another one after
    it. So when a run dies in between, the next one counts the highest price.
    """

    def __init__(self, folder: pathlib.Path):
        # Answers to another request can't be compared with these. They stay in the file, because they cost money.
        self.version = hashlib.sha256(json.dumps([MODEL, RUBRIC, FORM]).encode()).hexdigest()[:8]
        self.spent = 0
        self.dearest = 0
        self.unusable: dict[str, int] = {}
        self.read: dict[str, list[int]] = {}
        self._open = None
        folder.mkdir(parents=True, exist_ok=True)
        self._file = (folder / "answers.jsonl").open("a+b")
        try:
            fcntl.flock(self._file, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            sys.exit("Another run is still asking.")
        self._file.seek(0)
        content = self._file.read()
        whole = content[: content.rfind(b"\n") + 1]
        self._file.truncate(len(whole))
        for line in whole.splitlines():
            self._add(json.loads(line))
        self._close_open_one()

    def _add(self, entry: dict) -> None:
        if "highest" in entry:
            self._close_open_one()
            self._open = entry
            return
        cost = self._open["highest"] if entry["cost"] is None else entry["cost"]
        self.spent += cost
        self.dearest = max(self.dearest, cost)
        if self._open["version"] == self.version:
            question = self._open["question"]
            if entry["outcome"] == "READ":
                self.read[question] = entry["values"]
            elif entry["outcome"] == "UNUSABLE":
                self.unusable[question] = self.unusable.get(question, 0) + 1
        self._open = None

    def _close_open_one(self) -> None:
        if self._open:
            self.spent += self._open["highest"]
            self._open = None

    def _write(self, entry: dict) -> None:
        self._file.write(json.dumps(entry).encode() + b"\n")
        self._file.flush()
        os.fsync(self._file.fileno())
        self._add(entry)

    def before(self, question: str, highest: int) -> None:
        self._write({"question": question, "version": self.version, "highest": highest})

    def after(self, result: Result) -> None:
        self._write({"outcome": result.outcome, "cost": result.cost, "values": result.values})

    def is_open(self, question: str) -> bool:
        return question not in self.read and self.unusable.get(question, 0) < MOST_UNUSABLE

    def open_questions(self) -> list[tuple[str, bytes]]:
        """Their names and requests, first one about every work, so that the rounds are apart from each other."""
        questions = [(name(work, number), work) for number in range(ROUNDS) for work in works()]
        return [(question, request(work)) for question, work in questions if self.is_open(question)]

    def by_work(self) -> dict[str, list[list[int]]]:
        """Only works with all of their answers, so that every work counts the same."""
        found = {work["id"]: [self.read.get(name(work, number)) for number in range(ROUNDS)] for work in works()}
        return {i: values for i, values in found.items() if all(values)}

    def close(self) -> None:
        self._file.close()


def name(work: dict, number: int) -> str:
    return f"{work['id']}/{number + 1}"


def dollars(amount: int) -> str:
    return f"${amount / DOLLAR:.2f}"


def ask_all(answers: Answers, todo: list[tuple[str, bytes]], key: str) -> None:
    """One question after the other, so that the model finds the rubric in its cache and the limit is easy to hold."""
    failures = 0
    for place, (question, body) in enumerate(todo, 1):
        while answers.is_open(question):
            highest = max(highest_price(body), answers.dearest)
            if answers.spent + highest > LIMIT:
                sys.exit(f"\nStopped, because the next question could go over the limit of {dollars(LIMIT)}. Spent: {dollars(answers.spent)}.")
            answers.before(question, highest)
            result = send(body, key)
            answers.after(result)
            if result.outcome == "REFUSED":
                sys.exit(f"\nThe model takes no requests from us (status {result.status}): {REFUSALS.get(result.status, 'see its documentation')}.")
            if result.outcome != "FAILED":
                failures = 0
                continue
            if failures == len(PAUSES):
                sys.exit("\nThe model doesn't answer. Run this again later. It goes on where it stopped.")
            time.sleep(result.pause or PAUSES[failures])
            failures += 1
        print(f"\r{place} of {len(todo)} questions, {dollars(answers.spent)} spent", end="", flush=True)
    print()


REFUSALS = {
    400: "it doesn't understand the request, or the account has reached a limit for its spending",
    401: "the key is wrong or has ended",
    402: "there is something wrong with the payment of the account",
    403: "the key may not do this",
    404: f"it doesn't know {MODEL}",
}


def read_key() -> str:
    key = os.environ.get(KEY, "").strip()
    if not re.fullmatch(r"[!-~]+", key):
        sys.exit(f"Put the key for the model into {KEY}. What is there now is empty or has characters that no key has.")
    return key


def main():
    answers = Answers(FOLDER)
    todo = answers.open_questions()
    if todo:
        key = read_key()
        highest = sum(highest_price(body) for _, body in todo)
        print(f"{len(todo)} questions for {MODEL}. They cost {dollars(highest)} at most, and probably much less.")
        print(f"When some have to be repeated it can be more, but it stops before {dollars(LIMIT)}. Spent until now: {dollars(answers.spent)}.")
        if input('Type "yes" to go on: ').strip().lower() != "yes":
            sys.exit("Nothing was asked.")
        try:
            ask_all(answers, todo, key)
        except KeyboardInterrupt:
            sys.exit("\nStopped. Run this again to go on. What is answered already won't be paid again.")
    by_work = answers.by_work()
    answers.close()
    missing = len(works()) - len(by_work)
    if missing:
        print(f"{missing} works are left out, because the model gave no usable answer about them.")
    print(f"Open this page in a browser and answer its questions: {page.write(FOLDER, by_work)}")


if __name__ == "__main__":
    main()
