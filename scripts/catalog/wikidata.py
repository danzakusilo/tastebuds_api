"""Asks query.wikidata.org slowly, and keeps every answer in a folder, so that a run that stops can go on later."""

import gzip
import hashlib
import http.client
import json
import pathlib
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

ENDPOINT = "https://query.wikidata.org/sparql"
PAUSE_SECONDS = 8
LONGEST_ANSWER_SECONDS = 70
ATTEMPTS = 4


class Wikidata:
    def __init__(self, cache: pathlib.Path, user_agent: str):
        self.cache = cache
        self.user_agent = user_agent
        cache.mkdir(parents=True, exist_ok=True)

    def ask(self, query: str) -> list[dict[str, str]]:
        """The rows of an answer. Items are shortened to their id, like Q190192."""
        file = self.cache / (hashlib.sha256(query.encode()).hexdigest()[:24] + ".json.gz")
        if not file.exists():
            part = file.with_suffix(".part")
            part.write_bytes(gzip.compress(self._fetch(query)))
            part.rename(file)
            time.sleep(PAUSE_SECONDS)
        answer = json.loads(gzip.decompress(file.read_bytes()))
        return [{name: _short(found["value"]) for name, found in row.items()} for row in answer["results"]["bindings"]]

    def _fetch(self, query: str) -> bytes:
        request = urllib.request.Request(
            ENDPOINT,
            data=urllib.parse.urlencode({"query": query}).encode(),
            headers={"User-Agent": self.user_agent, "Accept": "application/sparql-results+json", "Accept-Encoding": "gzip"},
        )
        for attempt in range(ATTEMPTS):
            try:
                with urllib.request.urlopen(request, timeout=LONGEST_ANSWER_SECONDS) as answer:
                    body = answer.read()
                    text = gzip.decompress(body) if answer.headers.get("Content-Encoding") == "gzip" else body
                # When something goes wrong late, the answer just stops, with status 200. Then this fails.
                json.loads(text)
                return text
            except urllib.error.HTTPError as error:
                if error.code in (403, 429):
                    wait = error.headers.get("Retry-After")
                    sys.exit(f"Wikidata refuses with status {error.code} (Retry-After: {wait}). Run this again later, it goes on from here.")
                problem = f"status {error.code}"
            except (OSError, EOFError, ValueError, http.client.HTTPException) as error:
                problem = f"{type(error).__name__}: {error}"
            print(f"  no proper answer ({problem})", file=sys.stderr)
            time.sleep(PAUSE_SECONDS * (attempt + 2))
        sys.exit("Wikidata did not answer properly. Run this again later, it goes on from here.")


def _short(value: str) -> str:
    return value.removeprefix("http://www.wikidata.org/entity/")
