"""The works, the axes, and how works feel according to the model and to the table of words."""

import hashlib
import json
import math
import pathlib
import re

from choose import CHOSEN, ROOT

HERE = pathlib.Path(__file__).parent
FOLDER = ROOT / "docs/research/vibe-axes"
"""Where the answers of the model, the page and the report go."""

RUBRIC = (HERE / "rubric.md").read_text()
AXES = {name: (low, high) for name, low, high in re.findall(r"^\| ([a-z]+) \| (.+?) \| (.+?) \|$", RUBRIC, re.MULTILINE)}
"""The two ends of each axis, by name, in the order of VibeAxis.kt."""

FULL = 10
"""The value of the model that means 1."""

ROUNDS = 3
"""How often the model is asked about each work."""

SOURCES = ("model", "table", "chance")
"""Where neighbours come from: the feel according to the model, the one according to the table of words, or any works at all."""


def works() -> list[dict]:
    return json.loads(CHOSEN.read_text())


def feels_by_table() -> tuple[str, dict[str, list[float] | None]]:
    """The version of the table of words, and the feel of each work, which is None when the table knows too little."""
    stored = json.loads((HERE / "words.json").read_text())
    return stored["version"], stored["feels"]


def feels_by_model(answers: dict[str, list[list[int]]]) -> dict[str, list[float]]:
    """The average of the answers about each work, without the works that the model says it doesn't know."""
    averages = {i: [sum(values) / len(values) / FULL for values in zip(*found)] for i, found in answers.items()}
    return {i: feel for i, feel in averages.items() if any(feel)}


def mixed(items, seed: str) -> list:
    """In an order that looks random and is the same every time."""
    return sorted(items, key=lambda item: hashlib.sha256(f"{seed}/{item}".encode()).digest())


def closeness(one: list[float], other: list[float]) -> float:
    """As Feel.closenessTo in the service."""
    return sum(a * b for a, b in zip(one, other)) / (math.hypot(*one) * math.hypot(*other))


def sources_of(work: str) -> list[str]:
    """Which source each of the lists of neighbour_lists comes from. The page doesn't say it."""
    return mixed(SOURCES, f"sources of {work}")


def neighbour_lists(model: dict[str, list[float]], table: dict[str, list[float] | None]) -> dict[str, list[list[str]]]:
    """For each work three lists of all works of other kinds, the closest first. Only works whose feel both sources know take part."""
    kinds = {work["id"]: work["kind"] for work in works() if work["id"] in model and table[work["id"]]}
    lists = {}
    for work, kind in kinds.items():
        others = [other for other in kinds if kinds[other] != kind]
        by_source = {
            "model": sorted(others, key=lambda other: -closeness(model[work], model[other])),
            "table": sorted(others, key=lambda other: -closeness(table[work], table[other])),
            "chance": mixed(others, f"neighbours of {work}"),
        }
        lists[work] = [by_source[source] for source in sources_of(work)]
    return lists
