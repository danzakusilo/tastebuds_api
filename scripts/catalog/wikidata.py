"""Asks Wikidata slowly, and keeps every answer in a folder, so that a run that stops can go on later."""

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
ENTITIES = "https://www.wikidata.org/w/api.php"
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
        answer = self._answer(query, ENDPOINT, {"query": query})
        return [{name: _short(found["value"]) for name, found in row.items()} for row in answer["results"]["bindings"]]

    def claims(self, ids: list[str]) -> dict[str, dict]:
        """The statements of at most 50 items, by item and property. Only these are in the order in which people read them."""
        fields = {"action": "wbgetentities", "ids": "|".join(ids), "props": "claims", "format": "json", "formatversion": "2"}
        answer = self._answer("claims " + fields["ids"], ENTITIES, fields)
        return {identifier: entity.get("claims") or {} for identifier, entity in answer["entities"].items()}

    def _answer(self, name: str, address: str, fields: dict[str, str]) -> dict:
        file = self.cache / (hashlib.sha256(name.encode()).hexdigest()[:24] + ".json.gz")
        if not file.exists():
            part = file.with_suffix(".part")
            part.write_bytes(gzip.compress(self._fetch(address, fields)))
            part.rename(file)
            time.sleep(PAUSE_SECONDS)
        return json.loads(gzip.decompress(file.read_bytes()))

    def _fetch(self, address: str, fields: dict[str, str]) -> bytes:
        request = urllib.request.Request(
            address,
            data=urllib.parse.urlencode(fields).encode(),
            headers={"User-Agent": self.user_agent, "Accept": "application/sparql-results+json", "Accept-Encoding": "gzip"},
        )
        for attempt in range(ATTEMPTS):
            try:
                with urllib.request.urlopen(request, timeout=LONGEST_ANSWER_SECONDS) as answer:
                    body = answer.read()
                    text = gzip.decompress(body) if answer.headers.get("Content-Encoding") == "gzip" else body
                # When something goes wrong late, the answer just stops, with status 200. Then this fails.
                if "error" in json.loads(text):
                    raise ValueError("an error with status 200")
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
