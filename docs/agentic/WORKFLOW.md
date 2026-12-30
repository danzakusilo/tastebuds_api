# How agents work in this repo

Agents write most of the code here. You decide what is built and you look at finished changes. This page says how a
change gets from an idea to a pull request and when you are asked.

```
 your request ─▶ plan, in the conversation with you
                   │
                   ▼
                 builder ─▶ reviewer (once) ─▶ defects fixed ─▶ handoff to you ─▶ pull request ─▶ /brief-pr
                    ▲            │
                    └────────────┘ only defects come back
```

1. **Plan.** The session you talk to reads the code and the product plan and tells you in plain words what will change.
   A change of more than a few files gets a one-page plan in `docs/tasks/`.
2. **Build.** The `builder` agent writes the code and the tests. It decides everything that the plan leaves open.
3. **Review.** The `reviewer` agent, which hasn't seen how the change was made, reads it once. Only defects stop the
   change. Suggestions are listed, and the builder may ignore them. A change to sign-in, sessions, permissions, rate
   limiting, untrusted input or a database migration gets a second reviewer that only tries to break it, because
   mistakes there cost the most.
4. **Hand off.** You get a short report that starts with why the change was made.
5. **Explain.** Once the pull request is open, `/brief-pr` explains it to you and asks a few questions, so that you can
   defend the change yourself. It never blocks a merge.

The exact steps are in `.claude/skills/task/SKILL.md`. [BACKEND_CHECKS.md](BACKEND_CHECKS.md) lists the mistakes that
planning, building and review look out for.

## When you are asked
- Before the build: when the change adds a dependency or something that runs, changes the public API or stored data,
  touches security, or changes a decision in `docs/PLAN.md` §2.
- During the build: when the plan turns out to be wrong.
- At the end: you decide about the commit, the pull request and the merge.

For a second opinion on a decision that is hard to undo, use `/challenge`. An agent argues for the best alternative and
ends with one question that you can answer without backend knowledge. See [docs/challenges](../challenges/README.md).

## Staying inside the change
A plan lists the folders that the change may touch, under "Allowed paths". While `.claude/active-task` names a plan, a
hook refuses edits to other files. `scripts/agentic/scope.sh diff <plan>` checks the finished change, also for files that
a shell command changed, and CI runs it on branches named `task/NNN-*`.

These checks only see file names. Whether an edit inside an allowed file serves the goal is judged by the reviewer.

A problem that an agent notices on the way is handled in one of two ways:
- **The goal needs it:** it is fixed in this change. It never goes to the backlog.
- **It has nothing to do with the goal:** the agent leaves the code alone and files the problem in `docs/backlog/`. The
  reviewer or the session checks each new item, and the handoff names it. You decide which items become tasks.

## What the checks cover
`./gradlew check` runs the same way here and in CI. It compiles the code with warnings treated as errors, runs ktlint,
detekt, the unit tests, the integration tests against real Postgres and Redis containers, and the architecture rules
(ArchUnit and Spring Modulith). It fails when test coverage drops below 70%.

## Changing these instructions
All text that agents read for a normal task (`CLAUDE.md`, the `task` skill, `builder`, `reviewer`, this page,
BACKEND_CHECKS.md and the plan template) stays under about 4,000 words together. A new rule replaces an old one, and it is
added after the second real case, not the first. The reason goes into the commit message.
