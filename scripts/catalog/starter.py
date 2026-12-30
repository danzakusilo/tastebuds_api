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
from collections import Counter, defaultdict

import covers
from choices import KINDS, NAMES, UNWANTED_CLASSES, UNWANTED_PICTURES, UNWANTED_TAGS, UNWANTED_WORKS, YEARS
from wikidata import Wikidata

ROOT = pathlib.Path(__file__).resolve().parents[2]
RESULT = ROOT / "services/core/src/main/resources/catalog/starter/works.jsonl"

WORKS_PER_QUERY = 200
NAMES_PER_QUERY = 800
ITEMS_PER_REQUEST = 50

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
# A work of these kinds with few tags also gets those that several other works of the first person behind it have. What
# Wikidata says about the person itself misleads: Katy Perry once sang gospel. The genres of classical works are forms, and
# nobody should read that an opera is a symphony, so those works get only the movement.
TAGS_OF_CREATOR = {
    "MUSIC_ALBUM": ["P135", "P136"],
    "MUSIC_TRACK": ["P135", "P136"],
    "MUSIC_WORK": ["P135"],
    "BOOK": ["P135", "P136"],
    "PODCAST": ["P136"],
}
# The genre of these is about one text: "Julius Caesar" is no comedy because its author wrote some, and a story has no plot of a
# novel. So they borrow only the movement too, and give nobody their genres. Poems and comics had no such contradictions.
FORMS_WITH_OWN_GENRE = {
    *["Q25379", "Q116476516"],  # play, dramatic work
    *["Q149537", "Q43334491", "Q49084", "Q1279564"],  # novella (twice), short story, short story collection
}
FEW_TAGS = 3
TAGS_FROM_CREATOR = 3
SEVERAL_WORKS = 2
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
PERFORMER, SONG_WRITERS = "P175", ("P86", "P676")
# A song whose first performer recorded it this many years later is one that many people sing, like "Silent Night". Then the
# writers count. In other songs, whoever recorded it more than a year after the first one sings a cover.
YEARS_UNTIL_A_COVER = 10
# "traditional", twice "public domain", "various authors", "group of authors" and "anonymous", which stand where a person should
NOBODY = {"Q56260622", "Q19652", "Q59754537", "Q2818964", "Q1690980", "Q4233718"}
# Ids of other sources, only those for this kind of work, as in Wikidata.kt.
OTHER_IDS = {
    "ANIME": {"P8729": "ANILIST", "P4086": "MYANIMELIST"},
    "BOOK": {"P648": "OPEN_LIBRARY_WORK"},
    "MUSIC_ALBUM": {"P436": "MUSICBRAINZ_RELEASE_GROUP"},
    "MUSIC_TRACK": {"P435": "MUSICBRAINZ_WORK"},
    "MUSIC_WORK": {"P435": "MUSICBRAINZ_WORK"},
}
# Where TMDB and IGDB, which need a key, have a picture of the work. The first property that has a value counts, as in Wikidata.kt.
COVER_IDS = {
    "FILM": ("tmdb", {"P4947": "movie/", "P4983": "tv/"}),
    "TV": ("tmdb", {"P4983": "tv/", "P4947": "movie/"}),
    "GAME": ("igdb", {"P5794": ""}),
}
COVER_ID_FORMS = {"tmdb": re.compile(r"(movie|tv)/[1-9][0-9]{0,8}"), "igdb": re.compile(r"[a-z0-9][a-z0-9$~-]{0,99}")}
POSTER = "P3383"
CLASS, PART_OF, TITLE = "P31", "P361", "P1476"
GENRE, MOVEMENT = "P136", "P135"
RECORDED = "performers whose recording has a year"
FIRST_SHOWN, WRITTEN = ("P577", "P580", "P1191"), "P571"

# What we ask about each work
FACTS = [CLASS, PART_OF, TITLE, POSTER, *TAGS, *sum(CREATORS.values(), []), *sum(map(list, OTHER_IDS.values()), [])]

# A work that came out this many years after it was written is known for the year when it was written, like "Für Elise". Often
# the later year is just that of an edition.
YEARS_UNTIL_AN_EDITION = 40
# "2004 video game"
YEAR_IN_DESCRIPTION = re.compile(r"(1\d{3}|20\d{2})(?:–\d{2,4})? [^\d ]")
FAR_APART = 3

# Advertisements in newspapers, and photos
NO_COVER = re.compile(r"(?<![a-z])(ad|advert|advertisement|newspaper|theat(er|re)|photo)(?![a-z])", re.IGNORECASE)
# A day or a year says nothing about the feel of a work. A decade or a century does.
EXACT_DATE = re.compile(r"(January|February|March|April|May|June|July|August|September|October|November|December) \d.*|\d+( BC)?")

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


def put_in_order(wikidata: Wikidata, groups, work) -> None:
    """
    Puts the classes and the people into the order of Wikidata, as Wikidata.kt reads them, because a query has no order: the
    first class decides the kind, and the first people are the most important ones. Only for works where it matters.
    """

    def is_open(item) -> bool:
        kind = kind_of(item)
        possible = {name for name, kind in KINDS.items() if set(kind.classes) & set(item[CLASS])}
        return len(possible) > 1 or "MUSIC_TRACK" in {*possible, kind} or any(len(item[p]) > 1 for p in CREATORS[kind])

    ids = dict.fromkeys(i for works in groups.values() for i in works)
    for batch in batches([i for i in ids if is_open(work[i])], ITEMS_PER_REQUEST):
        for identifier, claims in wikidata.claims(batch).items():
            item = work[identifier]
            for prop in {CLASS, *sum(CREATORS.values(), []), *SONG_WRITERS}:
                item[prop] = [value_of(statement) for statement in best(claims.get(prop, []))]
            for performance in best(claims.get(PERFORMER, [])):
                dates = [date for date in performance.get("qualifiers", {}).get(FIRST_SHOWN[0], []) if "datavalue" in date]
                item[RECORDED] += [(value_of(performance), int(date["datavalue"]["value"]["time"][1:5])) for date in dates[:1]]


def best(statements: list[dict]) -> list[dict]:
    """The preferred statements with a value, or all but the deprecated ones."""
    known = [s for s in statements if s["rank"] != "deprecated" and "datavalue" in s["mainsnak"]]
    return [s for s in known if s["rank"] == "preferred"] or known


def value_of(statement: dict) -> str:
    value = statement["mainsnak"]["datavalue"]["value"]
    return value["id"] if isinstance(value, dict) else value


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
    return result | {i: name for i, name in NAMES.items() if i in result}


def kind_of(work: dict[str, list[str]]) -> str | None:
    """As Wikidata.kt decides it, so that a live answer and this file agree."""
    kind = next((name for c in work[CLASS] for name, kind in KINDS.items() if c in kind.classes), None)
    if kind in ("FILM", "TV") and (work["P8729"] or work["P4086"]):
        return "ANIME"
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


def shared_properties(kind: str, work: dict[str, list[str]]) -> list[str]:
    """What a work has in common with the others of the same person."""
    if FORMS_WITH_OWN_GENRE & {*work[CLASS], *work["P7937"]}:
        return [MOVEMENT]
    return TAGS_OF_CREATOR.get(kind, [])


def tags_by_person(work, kinds: dict[str, str], creators: dict[str, list[str]]) -> dict[str, list[tuple[str, str]]]:
    """The genres and movements that several works of a person have, each with its property, the most frequent first."""
    counted = defaultdict(Counter)
    for identifier, kind in kinds.items():
        found = {(p, v) for p in shared_properties(kind, work[identifier]) for v in work[identifier][p] if v not in UNWANTED_TAGS}
        for person in creators[identifier]:
            counted[person].update(found)
    return {
        person: sorted((tag for tag, works in tags.items() if works >= SEVERAL_WORKS), key=lambda tag: (-tags[tag], tag[1]))
        for person, tags in counted.items()
    }


def with_tags_of_creator(shared: list[str], own: list[str], creators: list[str], known_tags) -> list[str]:
    if len(own) >= FEW_TAGS or not creators:
        return own
    return own + [v for p, v in known_tags[creators[0]] if p in shared and v not in own][:TAGS_FROM_CREATOR]


def creator_ids(kind: str, work: dict[str, list[str]], year: int | None) -> list[str]:
    people = next((work[p] for p in CREATORS[kind] if work[p]), [])
    if kind == "MUSIC_TRACK":
        recorded = dict(reversed(work[RECORDED]))
        first = recorded.get(people[0]) if people else None
        if first and (year is None or first - year > YEARS_UNTIL_A_COVER):
            people = sum((work[p] for p in SONG_WRITERS), [])
        elif first or year:
            people = [v for v in people if recorded.get(v, 0) <= (first or year) + 1]
    return [v for v in dict.fromkeys(people) if v.startswith("Q") and v not in NOBODY][:MAX_CREATORS]


def year_of(identifier: str, dates: dict[str, int], description: str | None) -> int | None:
    if identifier in YEARS:
        return YEARS[identifier]
    written = dates.get(WRITTEN)
    year = min((dates[p] for p in FIRST_SHOWN if p in dates), default=written)
    if year and written and year - written >= YEARS_UNTIL_AN_EDITION:
        year = written
    described = YEAR_IN_DESCRIPTION.match(description or "")
    if described and (year is None or year - int(described[1]) >= FAR_APART):
        year = int(described[1])
    return year


def commons_thumbnail(address: str) -> str | None:
    """As commonsThumbnail in Wikidata.kt, but only for pictures that can be a cover. The folders are the start of the MD5 hash of the file name."""
    name = urllib.parse.unquote(address.rsplit("/", 1)[1]).replace(" ", "_")
    ending = name.rpartition(".")[2].lower()
    if ending not in ("jpg", "jpeg", "png", "svg") or name in UNWANTED_PICTURES or NO_COVER.search(name):
        return None
    digest = hashlib.md5(name.encode()).hexdigest()
    encoded = urllib.parse.quote(name, safe="*-._")
    thumbnail = f"250px-{encoded}" + (".png" if ending == "svg" else "")
    return f"https://upload.wikimedia.org/wikipedia/commons/thumb/{digest[0]}/{digest[:2]}/{encoded}/{thumbnail}"


def cover_id(kind: str, work: dict[str, list[str]]) -> dict[str, str]:
    """The shortest id, because later editions of a game have longer ones. That is the first in the order of facts()."""
    if kind not in COVER_IDS:
        return {}
    service, properties = COVER_IDS[kind]
    ids = [start + value for prop, start in properties.items() for value in work[prop]]
    return {service: i for i in list(filter(COVER_ID_FORMS[service].fullmatch, ids))[:1]}


def distinct(items) -> list[str]:
    seen = {}
    for item in items:
        seen.setdefault(item.casefold(), item)
    return list(seen.values())


def description_of(text: dict[str, list[tuple[str, str]]]) -> str | None:
    return next((value for _, value in text["schema:description"]), None)


def line(identifier, kind, links, work, tags, year, creators, text, known_names) -> dict | None:
    labels = dict(text["rdfs:label"])
    title = labels.get("en") or labels.get("mul") or next(iter(work[TITLE]), None)
    if not title:
        return None
    # Wikidata's names have no such additions, but some were copied from Wikipedia.
    title, original = TITLE_ADDITION.sub("", title), title
    others = [original, *work[TITLE], *(labels[language] for language in LANGUAGES if language in labels)]
    others += sorted(alias for _, alias in text["skos:altLabel"])
    ids = {source: work[p] for p, source in OTHER_IDS.get(kind, {}).items() if work[p]}
    if "OPEN_LIBRARY_WORK" in ids:
        # The property also takes authors (…A) and editions (…M).
        ids["OPEN_LIBRARY_WORK"] = [i for i in ids["OPEN_LIBRARY_WORK"] if i.endswith("W")]
    cover = None
    if kind in ("FILM", "TV", "GAME", "PODCAST"):
        cover = next(filter(None, map(commons_thumbnail, work[POSTER])), None)
    result = {
        "id": identifier,
        "kind": kind,
        "title": title,
        "year": year,
        "creators": [known_names[i] for i in creators if i in known_names],
        "links": links,
        "description": description_of(text),
        "tags": distinct(known_names[i] for i in tags if i in known_names and not EXACT_DATE.fullmatch(known_names[i])),
        "ids": {source: found for source, found in ids.items() if found},
        **cover_id(kind, work),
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
    put_in_order(wikidata, groups, work)
    kinds = {i: kind for i in links if (kind := kind_of(work[i]))}
    by_kind = defaultdict(list)
    for identifier in sorted(kinds, key=lambda i: (-links[i], int(i[1:]))):
        kind = kinds[identifier]
        if not is_unwanted(identifier, work[identifier]) and len(by_kind[kind]) < KINDS[kind].number:
            by_kind[kind].append(identifier)
    chosen = [i for kind in COVER_IDS for i in by_kind[kind]]
    properties = [p for _, properties in COVER_IDS.values() for p in properties]
    for identifier, found in facts(wikidata, batches(chosen, WORKS_PER_QUERY), properties).items():
        work[identifier].update(found)
    # Asking about all candidates, not only the chosen ones, keeps the kept answers useful when choices.py changes.
    dates = years(wikidata, groups)
    text = texts(wikidata, groups)
    year = {i: year_of(i, dates[i], description_of(text[i])) for i in kinds}
    creators = {i: creator_ids(kind, work[i], year[i]) for i, kind in kinds.items()}
    known_tags = tags_by_person(work, kinds, creators)
    shared = {i: shared_properties(kind, work[i]) for i, kind in kinds.items()}
    tags = {i: with_tags_of_creator(shared[i], tag_ids(work[i]), creators[i], known_tags) for i in kinds}
    known_names = names(wikidata, {i for w in kinds for i in tags[w] + creators[w]})

    lines = []
    for kind in KINDS:
        for i in by_kind[kind]:
            lines.append(line(i, kind, links[i], work[i], tags[i], year[i], creators[i], text[i], known_names))
    lines = [found for found in lines if found]
    covers.add(lines, arguments.cache, arguments.user_agent)
    RESULT.parent.mkdir(parents=True, exist_ok=True)
    RESULT.write_text("".join(json.dumps(found, ensure_ascii=False) + "\n" for found in lines))
    print(f"{len(lines)} works in {RESULT.relative_to(ROOT)}", file=sys.stderr)


if __name__ == "__main__":
    main()
