"""What counts as good enough. This was written down on 2026-12-30 and 31, before anybody had seen an answer of the model or a judgement, so
that nobody can choose the limits that fit the result. The report prints the reasons."""

from typing import NamedTuple


class Threshold(NamedTuple):
    value: float
    reason: str


STABLE = Threshold(
    0.75,
    "In the service the model describes each work only once. At 0.75, three quarters of the differences between works in a single"
    " answer are real and one quarter is chance. With more chance than that, two works that feel the same drift apart.",
)
AGREES = Threshold(
    0.70,
    "Guessing puts 50 of 100 pairs in the right order. At 70, the model is right more than twice as often as it is wrong. With less, too"
    " many of the reasons that we show, like 'both are warm', would be plainly wrong. We don't ask for much more, because one person's"
    " taste isn't the truth either, and 16 axes together forgive the mistakes of one. In 30 minutes a person can judge so few works that the"
    " range stays wide. So to keep an axis, the value has to reach this limit, and the range only has to be above 50.",
)
SAME = Threshold(
    0.80,
    "At a correlation of 0.80, about two thirds of what one axis says already follow from the other one (0.80 times 0.80 is 0.64). Two such"
    " axes count the same thing twice when works are compared.",
)
FITS = Threshold(
    0.50,
    "Neighbours are what people get as picks. When fewer than half of them feel alike, a list of picks looks random. Here too the"
    " value has to reach the limit, and the model has to be surely better than works picked at random.",
)
FEWEST_WORKS = Threshold(12, "With fewer works on an axis, a single one that the person sees differently changes the result by too much.")
FEWEST_OTHERS = Threshold(
    4,
    "The order of two works can only be checked when the person put them differently. So at least this many works need another answer than"
    " the most frequent one.",
)
FEWEST_GROUPS = Threshold(8, "With fewer works whose neighbours were judged, one of them moves the share by more than 12 of 100.")
FEWEST_AXES = Threshold(
    8,
    "When fewer than half of the 16 axes are left after dropping and merging, the description for the model is at fault, and it has to be"
    " written again before 4,000 works are paid for.",
)
FEWEST_KEPT = Threshold(
    8,
    "An axis that nobody could check yet is no reason to say yes. Describing all works is paid for on the word of this report, so at"
    " least half of the 16 axes have to be stable and agree with the person.",
)
FEWEST_DESCRIBED = Threshold(
    100,
    "All 150 works are famous. When the model can't describe a third of them, it can't describe a catalogue of 4,000 that are known less.",
)
SURE = Threshold(
    0.95,
    "Every range in this report is made so that it would contain the true value in about 95 of 100 such checks. Unless a limit above says"
    " otherwise, we say that something is so only when the whole range says it. With 16 axes that still means that one of them can look"
    " better or worse by accident.",
)
