#!/usr/bin/env python3
"""Writes down how the works of works.json feel according to the table of words that the service uses now, to words.json.

    ./gradlew :services:core:classes
    scripts/vibes/words.py

The compiled code of the service does the computing, so the values are exactly those that it would store. Do this again when the
version in the first line of vibes/words.txt has changed. It needs a JDK, and the Kotlin library that Gradle has downloaded.
"""

import json
import pathlib
import re
import subprocess
import sys

from choose import CATALOG, CHOSEN, ROOT

HERE = pathlib.Path(__file__).parent
FEELS = HERE / "words.json"
CLASSES = ROOT / "services/core/build/classes/kotlin/main"
RESOURCES = ROOT / "services/core/src/main/resources"
LIBRARIES = pathlib.Path.home() / ".gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib"


def line(work: dict) -> str:
    fields = [work["kind"], work["title"], work.get("description", ""), *work.get("tags", [])]
    return "\t".join(re.sub(r"\s", " ", field) for field in fields)


def main():
    kotlin = re.search(r'^kotlin = "(.+)"', (ROOT / "gradle/libs.versions.toml").read_text(), re.MULTILINE)[1]
    library = next(LIBRARIES.glob(f"{kotlin}/*/kotlin-stdlib-{kotlin}.jar"), None)
    if not library or not (CLASSES / "dev/danya/tastebuds/core/vibes/WordTable.class").exists():
        sys.exit("The service isn't compiled yet. Run ./gradlew :services:core:classes first.")
    catalog = {work["id"]: work for work in map(json.loads, CATALOG.read_text().splitlines())}
    ids = [work["id"] for work in json.loads(CHOSEN.read_text())]
    path = f"{CLASSES}:{RESOURCES}:{library}"
    answer = subprocess.run(
        ["java", "--class-path", path, HERE / "WordFeels.java"],
        input="".join(line(catalog[i]) + "\n" for i in ids),
        capture_output=True,
        check=True,
        encoding="utf-8",
    )
    version, *lines = answer.stdout.splitlines()
    feels = {i: [round(float(v), 4) for v in values.split()] or None for i, values in zip(ids, lines, strict=True)}
    entries = ",\n".join(f'"{i}": {json.dumps(feel)}' for i, feel in feels.items())
    FEELS.write_text(f'{{"version": "{version}", "feels": {{\n{entries}\n}}}}\n')
    print(f"{sum(map(bool, feels.values()))} of {len(ids)} works have a feel in version {version} of the table.")


if __name__ == "__main__":
    main()
