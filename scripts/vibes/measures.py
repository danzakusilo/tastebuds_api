"""The statistics behind the report. A range is what remains when the most extreme results of many repeated draws are cut off."""

import math
import random
from typing import NamedTuple

from thresholds import SURE

DRAWS = 1000


class Measured(NamedTuple):
    value: float
    low: float
    high: float


def redraw(items: list, measure) -> Measured | None:
    """
    What [measure] says about the items, and how much that depends on which items these happen to be: it is measured again for
    many random selections, in which an item can be there several times. None when it says nothing about them.
    """
    value = measure(items)
    if value is None:
        return None
    chance = random.Random(1)
    found = sorted(v for _ in range(DRAWS) if (v := measure(chance.choices(items, k=len(items)))) is not None)
    cut = round(len(found) * (1 - SURE.value) / 2)
    return Measured(value, found[cut], found[-1 - cut])


def reliability(answers: list[list[float]]) -> float | None:
    """
    Which share of the differences between single answers comes from the works, and not from asking again (the intraclass
    correlation ICC(1,1)). None when all answers are the same.
    """
    repeats = len(answers[0])
    means = [sum(row) / repeats for row in answers]
    mean = sum(means) / len(means)
    between = repeats * sum((m - mean) ** 2 for m in means) / (len(answers) - 1)
    within = sum((value - m) ** 2 for row, m in zip(answers, means) for value in row) / (len(answers) * (repeats - 1))
    everything = between + (repeats - 1) * within
    return (between - within) / everything if everything else None


def right_order(judged: list[tuple[float, float]]) -> float | None:
    """
    Of all pairs of works that the person put differently, the share that the other side puts in the same order. When it says the
    same about both, that is half right. None without such a pair.
    """
    pairs = points = 0
    for index, (person, value) in enumerate(judged):
        for other_person, other_value in judged[:index]:
            if person != other_person:
                pairs += 1
                direction = (person - other_person) * (value - other_value)
                points += 1 if direction > 0 else 0.5 if direction == 0 else 0
    return points / pairs if pairs else None


def correlation(one: list[float], other: list[float]) -> Measured | None:
    """Pearson's correlation, with the range that follows from Fisher's transformation. None when one of them never changes."""
    mean, other_mean = sum(one) / len(one), sum(other) / len(other)
    products = sum((a - mean) * (b - other_mean) for a, b in zip(one, other))
    size = math.sqrt(sum((a - mean) ** 2 for a in one) * sum((b - other_mean) ** 2 for b in other))
    if not size:
        return None
    value = max(-0.999999, min(0.999999, products / size))
    width = 1.96 / math.sqrt(len(one) - 3)
    return Measured(value, math.tanh(math.atanh(value) - width), math.tanh(math.atanh(value) + width))
