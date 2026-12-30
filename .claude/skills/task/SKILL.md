---
name: task
description: Plan, build, review and hand off one change. Use when the user asks for a feature or a fix, says "run task NNN", or says "task <something>".
---

# task

1. **Look first.** If the checkout has uncommitted changes, or `.claude/active-task` exists, another task is under way.
   Ask the user. To work on both at once, they start a new session inside a separate worktree: the scope guard follows the
   folder in which a session started, so don't switch to a worktree halfway. If the request names an existing plan, read
   the status in the plan file: one with HANDOFF or DONE is not built again.
2. **Understand.** Read the request, the part of `docs/PLAN.md` it belongs to and the code it touches. Name what the
   change is for: a line of the phase's exit criteria, a backlog item, or a need the user described. If it serves
   nothing, say so and stop.
3. **Plan, in the conversation.** Tell the user in plain words what will be different, which decisions you took and why,
   and what you will not do. Go through `docs/agentic/BACKEND_CHECKS.md`, and try out what the plan relies on. Ask what
   only the user can decide, one question at a time, each with the background that someone new to the topic needs. For a
   change of more than a few files, write the plan as `docs/tasks/NNN-slug.md` from the template and add its row to
   `docs/tasks/README.md`: at most about 60 lines, no code, no list of tests. Wait for a yes when the change adds a
   dependency or something that runs, changes the public API or stored data, touches security, or changes `docs/PLAN.md`
   §2. For a decision that is hard to undo, offer `/challenge`.
4. **Build.** `git fetch` and create the branch from `origin/main`: `task/NNN-slug` when there is a plan file, otherwise
   `fix/slug` or `chore/slug`. With a plan file, set its status to BUILDING, and then switch on the scope guard by writing
   the plan's path to `.claude/active-task`. Start the `builder` agent with the plan. If it reports `PLAN_PROBLEM` or
   `SCOPE_BLOCKED`, settle it with the user. To change the plan, delete the `.claude/active-task` that you wrote, edit the
   plan, and write the file again. When the plan is already on `main` and its Allowed paths change, that change has to be
   merged to `main` first, and the task branch rebased on it. Otherwise the scope check fails, here and in CI. If the task
   is given up, delete the `.claude/active-task` that you wrote.
5. **Review once.** Start the `reviewer` agent with the plan and the base branch. Don't tell it what you think of the
   change. When the change touches sign-in, sessions, permissions, rate limiting, the handling of untrusted input, or a
   database migration, start a second `reviewer` at the same time, in `attack` mode. Neither hears about the other.
6. **Fix.** Send the defects to the builder, and the "Unrelated" problems, which the builder files in the backlog.
   Check those items yourself, because the review is over: is the problem real, and are place and consequence right?
   Suggestions are the builder's choice. Review a second time only when a defect was serious and its fix was not a few
   lines.
7. **Hand off.** With a plan file, run `scripts/agentic/scope.sh diff <plan>`, delete the `.claude/active-task` that you
   wrote, and set the status to HANDOFF. `./gradlew check` has to pass on the final state. When a test fails here or in
   CI, follow "When a test fails" in `.claude/agents/builder.md`. Begin the handoff with "Why are we doing this?" and
   answer it in one to three sentences. Then: what is different, what was checked and how, what was not checked, the
   suggestions that were not taken, each test that was changed or deleted because the plan removed what it relied on, and
   each new backlog item in one line. Don't commit, push or open a pull request unless the user asked. Once the pull
   request is open, suggest `/brief-pr <PR#>`.

Never leave a temporary fix, and never fix an unrelated problem in place. What the goal needs is done now. A real problem
that has nothing to do with the goal goes to `docs/backlog/`.
