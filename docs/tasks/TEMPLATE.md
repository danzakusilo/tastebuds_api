# NNN: <what changes, as a sentence>

- **Status:** PLANNED | BUILDING | HANDOFF | DONE
- **Serves:** <the exit criterion of the phase in docs/PLAN.md §11, or the backlog item>

## Why
<the need or the problem, in two or three sentences>

## What will be different
<what a client, a developer or an operator sees after the change>

## Decisions
<only the ones that were open: the choice, its reason, and what was not chosen. Mark the ones the user took.>

## Not in this change
<what a reader might expect and will not get>

## Allowed paths
<!-- The folders this change may touch, one glob per line in backticks. `*` also matches `/`. `scripts/agentic/scope.sh diff`
     compares the finished change with this list. The plan itself and docs/backlog/ are always allowed. -->
- `docs/tasks/README.md`
- `services/core/src/*/kotlin/dev/danya/tastebuds/core/<module>/**`

## How we know it works
<behaviours a reviewer can check, not test names. Say what is refused as well as what is allowed.>
