# 023: One can check whether the 16 axes say how a work feels

- **Status:** BUILDING
- **Serves:** the entry gate of Phase 3, "vibe-axis validation" in `docs/PLAN.md` §11

## Why
Matching describes how a work feels with 16 numbers, and nobody has checked yet whether these numbers mean anything. Before a
language model describes all 4,000 works, which costs money and decides every pick, we want to know: does it say the same when asked
twice, does a person agree, and is it better than the table of words that we use now?

## What will be different
One command with a key for the model asks it about 150 works, for less than a dollar. A page in the browser then asks a
person what they think, in about 30 minutes. A second command writes a report that says which axes to keep, merge or drop.

## Decisions
- **This replaces the original task,** the model's view of all works and embeddings. Both need this answer first, and embeddings
  only pay off with many more people. The main agent decided this, not the user.
- **150 works from the starter catalogue**, chosen once and kept in a file, so that every run compares the same: all kinds,
  famous enough for a person to know them.
- **The model gets kind, title, year and creator, nothing else.** It is asked three times about each work, with a rubric for works
  that has the same axes as the one for notes (022).
- **The person doesn't see what the model said.** They choose works that they know and say for each axis: this end, that end, or
  neither. Then they see works beside three that supposedly feel alike, some found with the model and some with the table of words,
  without being told which.
- **The money has a limit.** The command says first what it will cost at most, asks, and stops at that limit. An interrupted run goes on
  without paying twice.
- **The key comes from the environment** and is never printed or stored.
- Python without packages, like the other scripts. The page is one local file that loads nothing from the internet.

## Not in this change
The run with the real model, the judgement of a person, and anything in the service.

## Allowed paths
- `docs/tasks/README.md`
- `docs/PLAN.md`
- `docs/research/**`
- `docs/matching/**`
- `docs/backlog/**`
- `scripts/vibes/**`
- `.github/workflows/**`
- `.gitignore`

## How we know it works
- With a made-up model, everything runs from the first command to the report.
- With made-up answers that are random on one axis and the same on two others, the report says so.
- The limit holds, also when the model reports more tokens than expected.
- The key is in no file and no output, also when a request fails.
