"""A made-up model for the tests: a server that answers as Anthropic does, about works whose feel is made up too."""

import http.server
import json
import random
import threading

from axes import AXES, works

USAGE = {"input_tokens": 100, "cache_creation_input_tokens": 0, "cache_read_input_tokens": 1900, "output_tokens": 150}


TITLES = {work["id"]: work["title"] for work in works()}


def feel_of(title: str) -> dict[str, float]:
    chance = random.Random(title)
    return {axis: chance.uniform(-9, 9) for axis in AXES}


FEELS = {work: feel_of(title) for work, title in TITLES.items()}


class Model:
    def __init__(self):
        self.usage = USAGE
        self.random_axis = None
        self.same_axes = None
        self.failures = []
        """The next answers as status, headers and body. After them it answers normally."""
        self.requests = []
        self.answered = []
        """What it has said something usable about, once for each time."""
        self._chance = random.Random(1)
        model = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                model.requests.append((dict(self.headers), body))
                status, headers, answer = model.failures.pop(0) if model.failures else (200, {}, model.answer(body))
                self.send_response(status)
                for name, value in headers.items():
                    self.send_header(name, value)
                self.send_header("Content-Length", str(len(answer)))
                self.end_headers()
                self.wfile.write(answer)

            def log_message(self, *_):
                pass

        self._server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.address = f"http://127.0.0.1:{self._server.server_port}"
        threading.Thread(target=self._server.serve_forever, daemon=True).start()

    def answer(self, body: dict) -> bytes:
        title = json.loads(body["messages"][0]["content"])["title"]
        self.answered.append(title)
        values = {axis: value + self._chance.gauss(0, 1) for axis, value in feel_of(title).items()}
        if self.random_axis:
            values[self.random_axis] = self._chance.uniform(-9, 9)
        if self.same_axes:
            one, other = self.same_axes
            values[other] = values[one]
        return self.message({axis: max(-10, min(10, round(value))) for axis, value in values.items()})

    def message(self, values: dict, stop_reason: str = "end_turn") -> bytes:
        content = [{"type": "text", "text": json.dumps(values)}]
        return json.dumps({"content": content, "stop_reason": stop_reason, "usage": self.usage}).encode()

    def close(self):
        self._server.shutdown()
        self._server.server_close()


def judgement(content: dict, number: int, groups: int, feels: dict[str, dict[str, float]] = FEELS) -> dict:
    """What a person enters to whom works feel like [feels], about so many works, and about the neighbours of so many works."""

    def side(value):
        return 0 if abs(value) < 1 else 1 if value > 0 else -1

    def alike(one, other):
        return sum(feels[one][axis] * feels[other][axis] for axis in AXES) > 0

    chosen = [work for work in content["works"] if work["lists"]]
    return {
        "page": content["page"],
        "saved": "2026-12-31 10:00:00",
        "feel": {work["id"]: {axis: side(value) for axis, value in feels[work["id"]].items()} for work in chosen[:number]},
        "groups": [
            {"work": work["id"], "lists": [place], "shown": found[:3], "fit": sum(alike(work["id"], other) for other in found[:3])}
            for work in chosen[:groups]
            for place, found in enumerate(work["lists"])
        ],
    }
