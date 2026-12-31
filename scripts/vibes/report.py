#!/usr/bin/env python3
"""Writes the report about the 16 axes, from the answers of the model and the judgement of a person.

    scripts/vibes/report.py

Takes the newest judgement that the page of ask.py has saved in the download folder, and says which one that is. When the browser
saves elsewhere, give it the file: scripts/vibes/report.py <file>. Without a judgement, the report only says whether the model
answers the same every time and which axes say the same. The report goes to docs/research/vibe-axes/report.md and has numbers, but nothing about single works, so it doesn't
show what the person said.
"""

import json
import pathlib
import sys
from itertools import combinations
from typing import NamedTuple

import page
from ask import MODEL, Answers
from axes import AXES, FOLDER, FULL, SOURCES, feels_by_model, feels_by_table, sources_of, works
from measures import Measured, correlation, redraw, reliability, right_order
from thresholds import (
    AGREES,
    FEWEST_AXES,
    FEWEST_DESCRIBED,
    FEWEST_GROUPS,
    FEWEST_KEPT,
    FEWEST_OTHERS,
    FEWEST_WORKS,
    FITS,
    SAME,
    STABLE,
    SURE,
)

DOWNLOADS = pathlib.Path.home() / "Downloads"
NOTHING_JUDGED = {"feel": {}, "groups": []}

CHANCE = 0.5
"""How often guessing puts two works in the right order."""

GROUP = 3


class Axis(NamedTuple):
    name: str
    stable: Measured | None
    """None when the model says the same about every work."""
    agrees: Measured | None
    """None when there are too few judgements."""
    judged: int
    advice: str
    """KEEP, DROP, MERGE or UNCLEAR."""
    why: str


class Comparison(NamedTuple):
    model: Measured
    other: Measured
    difference: Measured


def enough(judgements: list[int]) -> bool:
    most_frequent = max(map(judgements.count, judgements), default=0)
    return len(judgements) >= FEWEST_WORKS.value and len(judgements) - most_frequent >= FEWEST_OTHERS.value


def judge_axis(name: str, stable, agrees, judged: int, better: dict[str, Measured]) -> Axis:
    """[better] has the correlations with the axes that stay in any case."""

    def result(advice, why):
        return Axis(name, stable, agrees, judged, advice, why)

    if stable is None:
        return result("DROP", "The model says the same about every work.")
    if stable.high < STABLE.value:
        return result("DROP", "The model doesn't give the same answer twice.")
    if agrees and agrees.high < AGREES.value:
        return result("DROP", "The person sees it differently.")
    twin = next((other for other, found in better.items() if min(abs(found.low), abs(found.high)) >= SAME.value and found.low * found.high > 0), None)
    if twin:
        return result("MERGE", f"It says the same as {twin}" + (", the other way round." if better[twin].value < 0 else "."))
    if stable.low < STABLE.value:
        return result("UNCLEAR", "The answers of the model differ so much that we can't say whether they are stable.")
    if agrees is None:
        return result("UNCLEAR", "The model is stable, but there are too few judgements to say whether it is right.")
    if agrees.low > CHANCE and agrees.value >= AGREES.value:
        return result("KEEP", "The model is stable, and the person agrees.")
    return result("UNCLEAR", "The model is stable, but there are too few judgements to say whether the person agrees.")


def judge_axes(answers: dict[str, list[list[int]]], feels: dict[str, list[float]], judged: dict[str, list[tuple]]) -> list[Axis]:
    places = {name: place for place, name in enumerate(AXES)}
    known = [answers[work] for work in feels]
    stable = {name: redraw([[values[place] for values in found] for found in known], reliability) for name, place in places.items()}
    agrees = {
        name: redraw(judged[name], lambda rows: right_order([(person, model) for person, model, _ in rows]))
        if enough([person for person, *_ in judged[name]])
        else None
        for name in AXES
    }
    columns = {name: [feel[place] for feel in feels.values()] for name, place in places.items()}

    def quality(name):
        return (agrees[name].value if agrees[name] else 0, stable[name].value if stable[name] else 0)

    result = {}
    # The best ones first, so that of two that say the same the better one stays.
    for name in sorted(AXES, key=quality, reverse=True):
        staying = [other for other in result if result[other].advice in ("KEEP", "UNCLEAR")]
        better = {other: found for other in staying if (found := correlation(columns[name], columns[other]))}
        result[name] = judge_axis(name, stable[name], agrees[name], len(judged[name]), better)
    return [result[name] for name in AXES]


def compare_orders(feel: dict[str, dict[str, int]], model, table, axes: list[str]) -> Comparison | None:
    """How often the model and the table of words order works as the person does, on average over the axes."""
    places = {name: place for place, name in enumerate(AXES)}

    def average(source):
        def measure(works):
            rows = {name: [(feel[work][name], source(work)[places[name]]) for work in works if name in feel[work]] for name in axes}
            found = [share for pairs in rows.values() if (share := right_order(pairs)) is not None]
            return sum(found) / len(found) if found else None

        return measure

    return compare(list(feel), average(lambda work: model[work]), average(lambda work: table[work] or [0] * len(AXES))) if axes else None


def compare(items: list, model, other) -> Comparison:
    def difference(chosen):
        one, two = model(chosen), other(chosen)
        return None if one is None or two is None else one - two

    return Comparison(redraw(items, model), redraw(items, other), redraw(items, difference))


def fitting(judgement: dict) -> list[dict]:
    """The groups about which the person could say something."""
    return [group for group in judgement["groups"] if group["fit"] is not None]


def fits_by_work(groups: list[dict]) -> dict[str, dict[str, float]]:
    """The share of the neighbours that fit, by work and source."""
    fits = {}
    for group in groups:
        for place in group["lists"]:
            fits.setdefault(group["work"], {})[sources_of(group["work"])[place]] = group["fit"] / GROUP
    return fits


def compare_neighbours(fits: dict[str, dict[str, float]], other: str) -> Comparison | None:
    both = [found for found in fits.values() if "model" in found and other in found]
    if len(both) < FEWEST_GROUPS.value:
        return None
    return compare(both, lambda rows: sum(row["model"] for row in rows) / len(rows), lambda rows: sum(row[other] for row in rows) / len(rows))


def of_100(found: Measured) -> str:
    return f"{found.value * 100:.0f} of 100 ({found.low * 100:.0f} to {found.high * 100:.0f})"


def number(found: Measured) -> str:
    return f"{found.value:.2f} ({found.low:.2f} to {found.high:.2f})"


def direction(comparison: Comparison | None) -> int:
    """1 when the model is surely better, -1 when it is surely worse, 0 when nobody can say."""
    if comparison is None:
        return 0
    return (comparison.difference.low > 0) - (comparison.difference.high < 0)


def is_sensible(chance: Comparison | None) -> bool:
    return direction(chance) > 0 and chance.model.value >= FITS.value


def conclusion(axes: list[Axis], orders, table, chance) -> list[str]:
    kept = [axis.name for axis in axes if axis.advice == "KEEP"]
    unclear = [axis.name for axis in axes if axis.advice == "UNCLEAR"]
    left = kept + unclear
    if len(left) < FEWEST_AXES.value:
        return [
            f"**Don't pay for describing all works yet.** Only {len(left)} of the 16 axes are left after dropping and merging, and we want at"
            f" least {FEWEST_AXES.value}. Write the rubric again and repeat this check."
        ]
    against_table = {direction(orders), direction(table)}
    fails = chance and chance.model.high < FITS.value
    if -1 in against_table or fails:
        reason = "The table of words, which costs nothing, does better." if -1 in against_table else "Its neighbours don't feel alike to the person."
        return [f"**Don't let the model describe all works like this.** {reason}"]
    if 1 in against_table and is_sensible(chance):
        still = f" We can't say yet whether these mean anything, so show no reasons from them: {', '.join(unclear)}." if unclear else ""
        if len(kept) < FEWEST_KEPT.value:
            return [
                "**Not yet.** The model does better than the table of words that the service uses now, and its neighbours feel alike to the person."
                f" But only {len(kept)} axes are stable and agree with the person, and we want at least {FEWEST_KEPT.value}. Go on with the page, which"
                f" offers more works at its end, and make this report again.{still}"
            ]
        return [
            "**The model can describe all works.** It is better than the table of words that the service uses now, and its neighbours feel alike"
            f" to the person. These {len(kept)} axes are stable and agree with the person: {', '.join(kept)}.{still}"
        ]
    return [
        "**Too few judgements to say whether the model is better than the table of words that we have.** Go on with the page, which offers"
        " more works at its end, and make this report again. The ranges below show how far away we are from an answer."
    ]


def advice(axes: list[Axis]) -> list[str]:
    names = {kind: [axis.name for axis in axes if axis.advice == kind] for kind in ("KEEP", "MERGE", "DROP", "UNCLEAR")}
    texts = {
        "KEEP": "Keep",
        "MERGE": "Merge into another axis",
        "DROP": "Drop, or describe better in the rubric and check again",
        "UNCLEAR": "Too few judgements to say, or not stable enough to say. They stay until we know more",
    }
    return [f"- {texts[kind]}: {', '.join(found)}." for kind, found in names.items() if found]


def same_axes(feels: dict[str, list[float]]) -> tuple[list[str], float]:
    """The pairs of axes that say the same, or could, and how many independent axes would tell works apart as well as all of them."""
    columns = dict(zip(AXES, zip(*feels.values())))
    lines, squares = [], len(AXES)
    for one, other in combinations(AXES, 2):
        found = correlation(columns[one], columns[other])
        if found is None:
            continue
        squares += 2 * found.value**2
        if max(abs(found.low), abs(found.high)) >= SAME.value:
            is_sure = min(abs(found.low), abs(found.high)) >= SAME.value
            lines.append(f"- {one} and {other}: {number(found)}. " + ("They say the same." if is_sure else "They could say the same."))
    return lines, len(AXES) ** 2 / squares


def compared(comparison: Comparison) -> list[str]:
    better = {1: "The model is better.", -1: "The model is worse.", 0: "Too few judgements to say which one is better."}
    value, low, high = (f"{share * 100:+.0f}" for share in comparison.difference)
    return [
        f"- The model: {of_100(comparison.model)}",
        f"- The table of words: {of_100(comparison.other)}",
        f"- Difference: {value} ({low} to {high}). {better[direction(comparison)]}",
    ]


def write(answers: dict[str, list[list[int]]], judgement: dict) -> str:
    feels = feels_by_model(answers)
    version, table = feels_by_table()
    # A work that the model doesn't know has no feel, which counts as 0 on every axis.
    model = {work: feels.get(work, [0.0] * len(AXES)) for work in answers}
    feel = {work: found for work, found in judgement["feel"].items() if found and work in model}
    places = {name: place for place, name in enumerate(AXES)}
    judged = {
        name: [(found[name], model[work][place], (table[work] or [0] * len(AXES))[place]) for work, found in feel.items() if name in found]
        for name, place in places.items()
    }
    axes = judge_axes(answers, feels, judged)
    orders = compare_orders(feel, model, table, [axis.name for axis in axes if axis.agrees])
    fits = fits_by_work(fitting(judgement))
    against_table, against_chance = compare_neighbours(fits, "table"), compare_neighbours(fits, "chance")
    pairs, independent = same_axes(feels)
    unknown = len(answers) - len(feels)

    lines = [
        "# Do the 16 axes say how a work feels?",
        "",
        "Tastebuds compares how works feel, as values on 16 axes such as energy or warmth. Before a language model describes all works of the"
        f" catalogue, this check asks whether its values mean anything. The model `{MODEL}` described {len(answers)} well-known works three times"
        f" each, and it got only their kind, title, year and creators. "
        + (
            f"One person said how {len(feel)} of them feel to them and judged {len(fitting(judgement))} groups of neighbours, without knowing what"
            f" the model said. That was saved on {judgement['saved']}."
            if judgement is not NOTHING_JUDGED
            else "Nobody has judged them yet."
        ),
        "",
        "## What follows",
        "",
        *conclusion(axes, orders, against_table, against_chance),
        "",
        *advice(axes),
        "",
        "## Axis by axis",
        "",
        "\"Stable\" is the share of the differences between works that is still there when the model is asked again: 1 is perfect, 0 is chance."
        " \"Agrees\" takes all pairs of works that the person put differently on an axis, and says how many of 100 the model puts in the same"
        f" order. Guessing gets {CHANCE * 100:.0f}. The range in brackets says how sure that is: the true value is probably inside.",
        "",
        "| Axis | From | To | Stable | Agrees | Works judged | Advice |",
        "|---|---|---|---|---|---|---|",
        *(
            f"| {axis.name} | {AXES[axis.name][0]} | {AXES[axis.name][1]} | {number(axis.stable) if axis.stable else 'always the same value'}"
            f" | {of_100(axis.agrees) if axis.agrees else 'too few judgements to say'} | {axis.judged} | {axis.advice.capitalize()}. {axis.why} |"
            for axis in axes
        ),
        "",
        f"Two answers about the same work differ by {typical_difference(answers):.1f} points on average, on a scale from -{FULL} to {FULL}."
        + (f" The model said about {unknown} works that it doesn't know them. They count as not described." if unknown else ""),
        "",
        "## Axes that say the same",
        "",
        "1 means that two axes always go together, -1 that one is always the opposite of the other, and 0 that they have nothing to do with each"
        " other.",
        "",
        *(pairs or [f"No two axes come near the limit of {SAME.value:.2f}."]),
        "",
        f"All 16 together tell works apart about as well as {independent:.0f} axes would that have nothing to do with each other.",
        "",
        "## Better than the table of words?",
        "",
        f"The service now takes the feel from the genres and topics of a work, with a table of words (version {version}). For the works and axes that"
        " the person judged, this is how often each of the two puts two works in the same order as the person, on average over the axes:",
        "",
        *(compared(orders) if orders else ["Too few judgements to say."]),
        "",
        "## Do neighbours feel alike?",
        "",
        "The person saw works beside three others of other kinds, and said how many of the three feel like it. Some of these groups were the closest"
        " works according to the model, some according to the table of words, and some were picked at random. The person didn't know which.",
        "",
        *neighbour_lines(fits, against_table, against_chance),
        "",
        "## What this check can't say",
        "",
        "- One person judged. Others can feel differently, and we don't know how often two people agree.",
        "- Agreement and neighbours use the average of the model's three answers. The service would ask only once per work, and a single answer is"
        " less exact, so these numbers flatter the model a little.",
        "- The works are famous. The model has read much about them, and it will know less about the others in the catalogue.",
        "- Only works that the person knows were judged, and only those that both the model and the table of words can describe have neighbours.",
        "",
        "## What counts as good enough",
        "",
        "These limits were written down in `scripts/vibes/thresholds.py` before the model was asked and before anybody judged:",
        "",
        f"- **Stable: {STABLE.value}.** {STABLE.reason}",
        f"- **Agrees: {AGREES.value * 100:.0f} of 100.** {AGREES.reason}",
        f"- **Say the same: {SAME.value:.2f}.** {SAME.reason}",
        f"- **Neighbours that fit: {FITS.value * 100:.0f} of 100.** {FITS.reason}",
        f"- **Works that have to be judged on an axis: {FEWEST_WORKS.value}.** {FEWEST_WORKS.reason}",
        f"- **Of these, works with another answer than the most frequent one: {FEWEST_OTHERS.value}.** {FEWEST_OTHERS.reason}",
        f"- **Works whose neighbours have to be judged: {FEWEST_GROUPS.value}.** {FEWEST_GROUPS.reason}",
        f"- **Axes that have to be left: {FEWEST_AXES.value}.** {FEWEST_AXES.reason}",
        f"- **Axes that have to be stable and agree with the person before we say yes: {FEWEST_KEPT.value}.** {FEWEST_KEPT.reason}",
        f"- **Works that the model has to be able to describe: {FEWEST_DESCRIBED.value}.** {FEWEST_DESCRIBED.reason}",
        f"- **How sure we want to be: {SURE.value * 100:.0f} of 100.** {SURE.reason}",
        "",
        "How to repeat this: [scripts/vibes](../../../scripts/vibes/README.md).",
    ]
    return "\n".join(lines) + "\n"


def typical_difference(answers: dict[str, list[list[int]]]) -> float:
    differences = [abs(a - b) for found in answers.values() for one, other in combinations(found, 2) for a, b in zip(one, other)]
    return sum(differences) / len(differences)


def neighbour_lines(fits, against_table, against_chance) -> list[str]:
    if not against_table or not against_chance:
        return [f"Too few judgements to say. It takes {FEWEST_GROUPS.value} works whose groups were all judged, and there are {complete(fits)}."]
    verdict = "The neighbours of the model feel alike to the person." if is_sensible(against_chance) else (
        "The neighbours of the model don't feel alike to the person."
        if against_chance.model.high < FITS.value
        else "Too few judgements to say whether the neighbours of the model feel alike."
    )
    return [
        "So many of the neighbours fit:",
        "",
        *compared(against_table),
        f"- Works picked at random: {of_100(against_chance.other)}",
        "",
        verdict,
    ]


def complete(fits) -> int:
    return sum(found.keys() == set(SOURCES) for found in fits.values())


def newest_judgement() -> pathlib.Path | None:
    """By the time that the page wrote into it, because copying a file or saving it again changes everything else."""
    found = DOWNLOADS.glob("vibe-judgement*.json")
    return max(found, key=lambda path: json.loads(path.read_text())["saved"], default=None)


def read_judgement(path: pathlib.Path | None, current_page: str) -> dict:
    if path is None:
        print(f"There is no vibe-judgement file in {DOWNLOADS}, so this report is only about the model.")
        return NOTHING_JUDGED
    judgement = json.loads(path.read_text())
    if judgement["page"] != current_page:
        sys.exit(f"{path} was entered on another page, so the groups in it aren't those of these answers. Delete it, or name another file.")
    print(f"Read {len(judgement['feel'])} works and {len(fitting(judgement))} groups, saved on {judgement['saved']}, from {path}")
    return judgement


def main():
    answers = Answers(FOLDER)
    by_work = answers.by_work()
    todo = len(answers.open_questions())
    answers.close()
    if todo:
        sys.exit(f"The model hasn't answered {todo} questions yet. Run scripts/vibes/ask.py first. It goes on where it stopped.")
    described = len(feels_by_model(by_work))
    if described < FEWEST_DESCRIBED.value:
        sys.exit(
            f"The model could describe {described or 'none'} of the {len(works())} works, and this check needs {FEWEST_DESCRIBED.value}."
            f" {FEWEST_DESCRIBED.reason} So don't pay for that, and look at the rubric or at another model."
        )
    judgement = read_judgement(pathlib.Path(sys.argv[1]) if len(sys.argv) > 1 else newest_judgement(), page.content(by_work)["page"])
    path = FOLDER / "report.md"
    path.write_text(write(by_work, judgement))
    print(f"The report is in {path}")


if __name__ == "__main__":
    main()
