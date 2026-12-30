"""Addresses of covers from the sources that have them for books, anime and albums."""

import hashlib
import json
import pathlib
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

AT_ONCE = 50
PAUSE_SECONDS = 4
ANILIST_QUERY = "query($ids: [Int]) { Page(perPage: 50) { media(id_in: $ids, type: ANIME) { id coverImage { large } } } }"


def add(works: list[dict], cache: pathlib.Path, user_agent: str) -> None:
    ask = Client(cache / "covers", user_agent)
    for work in works:
        # The Cover Art Archive answers for the id of an album, and the app shows a tile when it has no picture.
        for album in work.get("ids", {}).get("MUSICBRAINZ_RELEASE_GROUP", [])[:1]:
            work["cover"] = f"https://coverartarchive.org/release-group/{album}/front-250"
    _add_from(works, "OPEN_LIBRARY_WORK", lambda ids: _open_library(ask, ids))
    _add_from(works, "ANILIST", lambda ids: _anilist(ask, ids))


def _add_from(works, source, find) -> None:
    ids = sorted({i for work in works for i in work.get("ids", {}).get(source, [])})
    covers = {}
    for start in range(0, len(ids), AT_ONCE):
        covers |= find(ids[start : start + AT_ONCE])
    for work in works:
        cover = next((covers[i] for i in work.get("ids", {}).get(source, []) if i in covers), None)
        if cover:
            work["cover"] = cover


def _open_library(ask, ids) -> dict[str, str]:
    keys = " OR ".join(f'"/works/{i}"' for i in ids)
    query = urllib.parse.urlencode({"q": f"key:({keys})", "fields": "key,cover_i", "limit": AT_ONCE})
    books = ask(f"https://openlibrary.org/search.json?{query}")["docs"]
    found = {book["key"].rsplit("/", 1)[1]: book.get("cover_i") for book in books}
    return {i: f"https://covers.openlibrary.org/b/id/{cover}-M.jpg" for i, cover in found.items() if cover and cover > 0}


def _anilist(ask, ids) -> dict[str, str]:
    body = {"query": ANILIST_QUERY, "variables": {"ids": [int(i) for i in ids]}}
    found = ask("https://graphql.anilist.co", body)["data"]["Page"]["media"]
    return {str(anime["id"]): anime["coverImage"]["large"] for anime in found}


class Client:
    def __init__(self, cache: pathlib.Path, user_agent: str):
        self.cache = cache
        self.user_agent = user_agent
        cache.mkdir(parents=True, exist_ok=True)

    def __call__(self, address: str, body: dict | None = None) -> dict:
        data = json.dumps(body).encode() if body else None
        file = self.cache / hashlib.sha256(address.encode() + (data or b"")).hexdigest()[:24]
        if not file.exists():
            headers = {"User-Agent": self.user_agent, "Content-Type": "application/json", "Accept": "application/json"}
            try:
                with urllib.request.urlopen(urllib.request.Request(address, data, headers), timeout=40) as answer:
                    file.write_bytes(answer.read())
            except urllib.error.HTTPError as error:
                sys.exit(f"{address.split('/')[2]} refused with status {error.code}. Run this again later, it goes on from here.")
            except OSError as error:
                sys.exit(f"{address.split('/')[2]} did not answer: {error}. Run this again later, it goes on from here.")
            time.sleep(PAUSE_SECONDS)
        return json.loads(file.read_bytes())
