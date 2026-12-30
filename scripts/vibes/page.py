"""Makes the page on which a person says how works feel to them. It holds nothing of what the model or the table of words said."""

import hashlib
import json
import pathlib

from axes import AXES, HERE, feels_by_model, feels_by_table, mixed, neighbour_lists, works

KINDS = {
    "FILM": "Film",
    "TV": "Series",
    "ANIME": "Anime",
    "GAME": "Game",
    "BOOK": "Book",
    "MUSIC_ALBUM": "Album",
    "MUSIC_TRACK": "Song",
    "MUSIC_WORK": "Composition",
    "PODCAST": "Podcast",
}


def content(answers: dict[str, list[list[int]]]) -> dict:
    lists = neighbour_lists(feels_by_model(answers), feels_by_table()[1])
    found = [
        {
            "id": work["id"],
            "kind": KINDS[work["kind"]],
            "title": work["title"],
            "about": ", ".join([str(work["year"])] * bool(work["year"]) + work["creators"][:2]),
            "axes": mixed(AXES, f"axes for {work['id']}"),
            "lists": lists.get(work["id"]),
        }
        for work in mixed(works(), "works")
    ]
    axes = {name: {"low": low, "high": high} for name, (low, high) in AXES.items()}
    text = json.dumps([found, axes], sort_keys=True)
    return {"page": hashlib.sha256(text.encode()).hexdigest()[:12], "works": found, "axes": axes}


def write(folder: pathlib.Path, answers: dict[str, list[list[int]]]) -> pathlib.Path:
    # "</script>" in a title would end the script.
    data = json.dumps(content(answers), ensure_ascii=False).replace("<", "\\u003c")
    path = folder / "page.html"
    path.write_text((HERE / "page.html").read_text().replace("/* data */ null", data))
    return path
