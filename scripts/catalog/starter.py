#!/usr/bin/env python3
"""Makes the starter catalogue: the works that every installation knows before anyone has searched.

    scripts/catalog/starter.py --user-agent "<neutral name>/<version>"

Takes the works of each kind that most Wikipedia languages cover from Wikidata, whose data is CC0, and writes them to
services/core/src/main/resources/catalog/starter/works.jsonl, one per line. The addresses of covers for books and anime
come from Open Library and AniList. A run takes about an hour, because it asks slowly. Every answer is kept in --cache, so
a run that was refused goes on where it stopped. Delete that folder for fresh data. Look through the result before you
commit it, and add what a reader would find silly to choices.py.
"""

import argparse
import hashlib
import json
import pathlib
import re
import sys
import urllib.parse
from collections import defaultdict

import covers
from choices import KINDS, UNWANTED_CLASSES, UNWANTED_TAGS, UNWANTED_WORKS
from wikidata import Wikidata

ROOT = pathlib.Path(__file__).resolve().parents[2]
RESULT = ROOT / "services/core/src/main/resources/catalog/starter/works.jsonl"

WORKS_PER_QUERY = 200
NAMES_PER_QUERY = 800

# The main languages of the people who search, and those with many speakers. "mul" is the name for all languages.
LANGUAGES = "en mul de fr es it pt nl sv pl cs ru uk ja zh ko ar tr fi hu el he hi fa id vi".split()

SONG = "Q7366"
BLACK_AND_WHITE = "Q838368"

# What says something about the feel of a work, the most telling first, and how many values of each we take.
TAGS = {
    "P136": 10,  # genre
    "P7937": 3,  # form of creative work
    "P135": 3,  # movement
    "P826": 1,  # tonality
    "P870": 4,  # instrumentation
    "P921": 8,  # main subject
    "P6962": 6,  # narrative motif
    "P1552": 4,  # has characteristic
    "P8411": 4,  # set in environment
    "P840": 4,  # narrative location
    "P2408": 3,  # set in period
    "P2360": 2,  # intended public
    "P404": 3,  # game mode
    "P462": 1,  # colour, only when it is black and white
}
# A work of these kinds with few tags also gets some of the first person behind it. The genres of composers are forms, and
# nobody should read that an opera is a symphony, so classical works get only the movement.
TAGS_OF_CREATOR = {
    "MUSIC_ALBUM": ["P135", "P136"],
    "MUSIC_TRACK": ["P135", "P136"],
    "MUSIC_WORK": ["P135"],
    "BOOK": ["P135", "P136"],
    "PODCAST": ["P136", "P101"],
}
FEW_TAGS = 3
TAGS_FROM_CREATOR = 3
# Where to look for the people behind a work, as in Wikidata.kt. The first property that has a value counts.
CREATORS = {
    "FILM": ["P57"],
    "TV": ["P170", "P57"],
    "ANIME": ["P57"],
    "GAME": ["P178"],
    "BOOK": ["P50", "P170"],
    "MUSIC_ALBUM": ["P175"],
    "MUSIC_TRACK": ["P175", "P86"],
    "MUSIC_WORK": ["P86"],
    "PODCAST": ["P371", "P170"],
}
MAX_CREATORS = 3
# Ids of other sources, only those for this kind of work, as in Wikidata.kt.
OTHER_IDS = {
    "ANIME": {"P8729": "ANILIST", "P4086": "MYANIMELIST"},
    "BOOK": {"P648": "OPEN_LIBRARY_WORK"},
    "MUSIC_ALBUM": {"P436": "MUSICBRAINZ_RELEASE_GROUP"},
    "MUSIC_TRACK": {"P435": "MUSICBRAINZ_WORK"},
    "MUSIC_WORK": {"P435": "MUSICBRAINZ_WORK"},
}
POSTER, LOGO = "P3383", "P154"
CLASS, PART_OF, TITLE = "P31", "P361", "P1476"
GENRE = "P136"
FIRST_SHOWN, WRITTEN = ("P577", "P580", "P1191"), "P571"

# What we ask about each work
FACTS = [CLASS, PART_OF, TITLE, POSTER, LOGO, *TAGS, *sum(CREATORS.values(), []), *sum(map(list, OTHER_IDS.values()), [])]

TITLE_ADDITION = re.compile(r" \([^()]*(film series|film|album|song|novel)\)$")
DIRECT = "http://www.wikidata.org/prop/direct/"


def values(ids) -> str:
    return " ".join(f"wd:{i}" for i in ids)


def batches(ids, size):
    return [ids[start : start + size] for start in range(0, len(ids), size)]


def by_batch(groups: dict[str, dict[str, int]]):
    """Each kind has its own batches, so that a change in one kind leaves the kept answers for the others useful."""
    return [batch for works in groups.values() for batch in batches(list(works), WORKS_PER_QUERY)]


def candidates(wikidata: Wikidata) -> dict[str, dict[str, int]]:
    """The best known works of each kind, with the number of Wikipedia languages and sister projects that cover them."""
    found = {}
    for name, kind in KINDS.items():
        rows = wikidata.ask(
            f"SELECT DISTINCT ?i ?links ?c WHERE {{ VALUES ?c {{ {values(kind.classes)} }} ?i wdt:P31 ?c; wikibase:sitelinks ?links."
            f" FILTER(?links >= {kind.fewest_links}) }}"
        )
        rows = [row for row in rows if int(row["links"]) >= kind.fewest_links_of_class.get(row["c"], 0)]
        links = {row["i"]: int(row["links"]) for row in sorted(rows, key=lambda row: (-int(row["links"]), row["i"]))}
        print(f"{name}: {len(links)} candidates", file=sys.stderr)
        found[name] = dict(list(links.items())[: kind.looked_at])
    return found


def facts(wikidata: Wikidata, id_batches, properties) -> dict[str, dict[str, list[str]]]:
    """All values of the properties, by item and property."""
    wanted = " ".join(f"wdt:{p}" for p in sorted(set(properties)))
    result = defaultdict(lambda: defaultdict(list))
    for batch in id_batches:
        for row in wikidata.ask(f"SELECT ?i ?p ?v WHERE {{ VALUES ?i {{ {values(batch)} }} VALUES ?p {{ {wanted} }} ?i ?p ?v }}"):
            result[row["i"]][row["p"].removeprefix(DIRECT)].append(row["v"])
    for item in result.values():
        for found in item.values():
            found.sort(key=lambda value: (len(value), value))
    return result


def years(wikidata: Wikidata, groups) -> dict[str, dict[str, int]]:
    """The earliest year of each date property. A date that is only good for a decade or a century doesn't count."""
    dates = " ".join(f"(p:{p} psv:{p} '{p}')" for p in (*FIRST_SHOWN, WRITTEN))
    result = defaultdict(dict)
    for batch in by_batch(groups):
        rows = wikidata.ask(
            f"SELECT ?i ?name (MIN(YEAR(?time)) AS ?year) WHERE {{ VALUES ?i {{ {values(batch)} }}"
            f" VALUES (?p ?value ?name) {{ {dates} }} ?i ?p ?s. ?s ?value ?node; wikibase:rank ?rank."
            " ?node wikibase:timeValue ?time; wikibase:timePrecision ?precision."
            " FILTER(?rank != wikibase:DeprecatedRank && ?precision >= 9 && YEAR(?time) > 0) } GROUP BY ?i ?name"
        )
        for row in rows:
            result[row["i"]][row["name"]] = int(row["year"])
    return result


def texts(wikidata: Wikidata, groups) -> dict[str, dict[str, list[tuple[str, str]]]]:
    """Names in all LANGUAGES, other names and descriptions in English, as pairs of language and text."""
    languages = ", ".join(f"'{language}'" for language in LANGUAGES)
    result = defaultdict(lambda: defaultdict(list))
    for batch in by_batch(groups):
        for what, among in (("rdfs:label", languages), ("skos:altLabel", "'en', 'mul'"), ("schema:description", "'en'")):
            rows = wikidata.ask(
                f"SELECT ?i ?v (LANG(?v) AS ?l) WHERE {{ VALUES ?i {{ {values(batch)} }} ?i {what} ?v. FILTER(LANG(?v) IN ({among})) }}"
            )
            for row in rows:
                result[row["i"]][what].append((row["l"], row["v"]))
    return result


def names(wikidata: Wikidata, ids) -> dict[str, str]:
    """The English name of people, genres and places, or the one for all languages."""
    result = {}
    for batch in batches(sorted(ids), NAMES_PER_QUERY):
        rows = wikidata.ask(
            f"SELECT ?i ?v (LANG(?v) AS ?l) WHERE {{ VALUES ?i {{ {values(batch)} }} ?i rdfs:label ?v. FILTER(LANG(?v) IN ('en', 'mul')) }}"
        )
        for row in sorted(rows, key=lambda row: row["l"] == "en"):
            result[row["i"]] = row["v"]
    return result


def kind_of(work: dict[str, list[str]]) -> str | None:
    """As Wikidata.kt decides it, so that a live answer and this file agree."""
    kind = next((name for name, kind in KINDS.items() if set(kind.classes) & set(work[CLASS])), None)
    if kind in ("FILM", "TV", "ANIME"):
        return "ANIME" if work["P8729"] or work["P4086"] or kind == "ANIME" else kind
    if kind == "MUSIC_WORK" and SONG in work["P7937"]:
        return "MUSIC_TRACK"
    return kind


def is_unwanted(identifier: str, work: dict[str, list[str]]) -> bool:
    return identifier in UNWANTED_WORKS or bool(UNWANTED_CLASSES & {*work[CLASS], *work[PART_OF], *work[GENRE], *work["P7937"]})


def tag_ids(work: dict[str, list[str]]) -> list[str]:
    found = []
    for prop, most in TAGS.items():
        wanted = [v for v in work[prop] if v.startswith("Q") and v not in UNWANTED_TAGS]
        found += [v for v in wanted if prop != "P462" or v == BLACK_AND_WHITE][:most]
    return found


def tag_ids_of(kind: str, work: dict[str, list[str]], people: dict[str, dict[str, list[str]]]) -> list[str]:
    own = tag_ids(work)
    creators = creator_ids(kind, work)
    if kind not in TAGS_OF_CREATOR or len(own) >= FEW_TAGS or not creators:
        return own
    creator = people[creators[0]]
    found = sum((creator[p] for p in TAGS_OF_CREATOR[kind]), [])
    theirs = [v for v in found if v.startswith("Q") and v not in own and v not in UNWANTED_TAGS]
    return own + theirs[:TAGS_FROM_CREATOR]


def creator_ids(kind: str, work: dict[str, list[str]]) -> list[str]:
    people = next((work[p] for p in CREATORS[kind] if work[p]), [])
    return [v for v in people if v.startswith("Q")][:MAX_CREATORS]


def commons_thumbnail(address: str) -> str | None:
    """As commonsThumbnail in Wikidata.kt: the folders are the start of the MD5 hash of the file name."""
    name = urllib.parse.unquote(address.rsplit("/", 1)[1]).replace(" ", "_")
    ending = name.rpartition(".")[2].lower()
    if ending not in ("jpg", "jpeg", "png", "svg"):
        return None
    digest = hashlib.md5(name.encode()).hexdigest()
    encoded = urllib.parse.quote(name, safe="*-._")
    thumbnail = f"250px-{encoded}" + (".png" if ending == "svg" else "")
    return f"https://upload.wikimedia.org/wikipedia/commons/thumb/{digest[0]}/{digest[:2]}/{encoded}/{thumbnail}"


def distinct(items) -> list[str]:
    seen = {}
    for item in items:
        seen.setdefault(item.casefold(), item)
    return list(seen.values())


def line(identifier, kind, links, work, tags, year, text, known_names) -> dict | None:
    labels = dict(text["rdfs:label"])
    title = labels.get("en") or labels.get("mul") or next(iter(work[TITLE]), None)
    if not title:
        return None
    # Wikidata's names have no such additions, but some were copied from Wikipedia.
    title, original = TITLE_ADDITION.sub("", title), title
    others = [original, *work[TITLE], *(labels[language] for language in LANGUAGES if language in labels)]
    others += sorted(alias for _, alias in text["skos:altLabel"])
    shown = [year[p] for p in FIRST_SHOWN if p in year]
    ids = {source: work[p] for p, source in OTHER_IDS.get(kind, {}).items() if work[p]}
    if "OPEN_LIBRARY_WORK" in ids:
        # The property also takes authors (…A) and editions (…M).
        ids["OPEN_LIBRARY_WORK"] = [i for i in ids["OPEN_LIBRARY_WORK"] if i.endswith("W")]
    cover = None
    if kind in ("FILM", "TV", "GAME", "PODCAST"):
        cover = next(filter(None, map(commons_thumbnail, work[POSTER] + work[LOGO])), None)
    result = {
        "id": identifier,
        "kind": kind,
        "title": title,
        "year": min(shown) if shown else year.get(WRITTEN),
        "creators": [known_names[i] for i in creator_ids(kind, work) if i in known_names],
        "links": links,
        "description": next((value for _, value in text["schema:description"]), None),
        "tags": distinct(known_names[i] for i in tags if i in known_names),
        "ids": {source: found for source, found in ids.items() if found},
        "cover": cover,
        "titles": [t for t in distinct([title, *others]) if t != title],
    }
    return {key: value for key, value in result.items() if value not in (None, [], {})}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--user-agent", required=True, help="a neutral name, without anything about you or this project")
    parser.add_argument("--cache", type=pathlib.Path, default=ROOT / "build/starter-catalog")
    arguments = parser.parse_args()
    wikidata = Wikidata(arguments.cache, arguments.user_agent)

    groups = candidates(wikidata)
    links = {i: number for works in groups.values() for i, number in works.items()}
    work = facts(wikidata, by_batch(groups), FACTS)
    by_kind = defaultdict(list)
    for identifier in sorted(links, key=lambda i: (-links[i], int(i[1:]))):
        kind = kind_of(work[identifier])
        if kind and not is_unwanted(identifier, work[identifier]) and len(by_kind[kind]) < KINDS[kind].number:
            by_kind[kind].append(identifier)
    # Asking about all candidates, not only the chosen ones, keeps the kept answers useful when choices.py changes.
    year = years(wikidata, groups)
    text = texts(wikidata, groups)
    kinds = {i: kind for i in links if (kind := kind_of(work[i]))}
    creators = {i for w, kind in kinds.items() if kind in TAGS_OF_CREATOR for i in creator_ids(kind, work[w])[:1]}
    people = facts(wikidata, batches(sorted(creators), WORKS_PER_QUERY), sum(TAGS_OF_CREATOR.values(), []))
    tags = {i: tag_ids_of(kind, work[i], people) for i, kind in kinds.items()}
    mentioned = {i for w, kind in kinds.items() for i in tags[w] + creator_ids(kind, work[w])}
    known_names = names(wikidata, mentioned)

    lines = []
    for kind in KINDS:
        for i in by_kind[kind]:
            lines.append(line(i, kind, links[i], work[i], tags[i], year[i], text[i], known_names))
    lines = [found for found in lines if found]
    covers.add(lines, arguments.cache, arguments.user_agent)
    RESULT.parent.mkdir(parents=True, exist_ok=True)
    RESULT.write_text("".join(json.dumps(found, ensure_ascii=False) + "\n" for found in lines))
    print(f"{len(lines)} works in {RESULT.relative_to(ROOT)}", file=sys.stderr)


if __name__ == "__main__":
    main()
