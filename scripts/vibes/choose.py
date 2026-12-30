#!/usr/bin/env python3
"""Chooses the works that the check of the axes asks about, and writes them to works.json beside this script.

    scripts/vibes/choose.py

This was done once, so that every check asks about the same works. Doing it again makes earlier answers and judgements worthless
for the works that change.

The rule: from every kind the best known works of the starter catalogue (those that most languages of Wikipedia cover), as many as
KINDS says, but
- only one of each creator and kind, or else half of the albums would be by the Beatles,
- no work whose title contains the title of a chosen one or the other way round, because a book beside its film shows nothing,
- nothing newer than NEWEST, because the model has read little about it,
- nothing from LEFT_OUT.
"""

import json
import pathlib
import re

ROOT = pathlib.Path(__file__).resolve().parents[2]
CATALOG = ROOT / "services/core/src/main/resources/catalog/starter/works.jsonl"
CHOSEN = pathlib.Path(__file__).with_name("works.json")

# More of the kinds of which most people know many works. Few people know more than a handful of podcasts.
KINDS = {
    "FILM": 32,
    "TV": 22,
    "ANIME": 12,
    "GAME": 18,
    "BOOK": 24,
    "MUSIC_ALBUM": 12,
    "MUSIC_TRACK": 14,
    "MUSIC_WORK": 10,
    "PODCAST": 6,
}
NEWEST = 2024
# Holy books and texts of political movements, because saying whether they are funny or cold means judging a belief, and textbooks.
LEFT_OUT = {
    *["Q1845", "Q428", "Q8276", "Q37293", "Q43290", "Q459842"],  # Bible, Qur'an, Mahabharata, Ramayana, Talmud, Book of Mormon
    *["Q727413", "Q46802", "Q40591", "Q49617"],  # Rigveda, Bhagavad Gita, The Communist Manifesto, The Internationale
    *["Q8251", "Q123397", "Q131719", "Q47228"],  # The Art of War, The Republic, The Prince, Kama Sutra
}


def words(title: str) -> str:
    return " " + " ".join(re.findall(r"\w+", title.casefold())) + " "


def choose(catalog: list[dict]) -> list[dict]:
    chosen = []
    for kind, number in KINDS.items():
        creators = set()
        for work in (w for w in catalog if w["kind"] == kind):
            if len([w for w in chosen if w["kind"] == kind]) == number:
                break
            creator = next(iter(work.get("creators", [])), None)
            title = words(work["title"])
            is_taken = creator in creators or any(title in words(w["title"]) or words(w["title"]) in title for w in chosen)
            if is_taken or work["id"] in LEFT_OUT or work.get("year", 0) > NEWEST:
                continue
            if creator:
                creators.add(creator)
            chosen.append({"id": work["id"], "kind": kind, "title": work["title"], "year": work.get("year"), "creators": work.get("creators", [])})
    return chosen


def main():
    catalog = [json.loads(line) for line in CATALOG.read_text().splitlines()]
    lines = ",\n".join(json.dumps(work, ensure_ascii=False) for work in choose(catalog))
    CHOSEN.write_text(f"[\n{lines}\n]\n")


if __name__ == "__main__":
    main()
