# Backlog: out-of-scope findings

Agents (and humans) working on a task **do not fix unrelated problems in place**, even in the same file. They record
them here, one file per finding, and move on. The user decides which findings become tasks.

An item describes a real problem, with its place and its consequence. An idea doesn't belong here, and neither does a
part of the current task: what the goal needs is done now. The change that fixes a problem deletes its item.

File name: `YYYY-MM-DD-short-slug.md`

```markdown
# <one-line summary>
- **Found during:** <task id or "ad hoc">
- **Location:** <path:line>
- **Severity:** low | medium | high | security
- **What:** <observed problem>
- **Why it matters:** <impact>
- **Suggested fix:** <optional>
```
