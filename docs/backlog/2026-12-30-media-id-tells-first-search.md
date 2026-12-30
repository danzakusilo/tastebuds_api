# The id of a work tells when somebody's search found it first
- **Found during:** 024
- **Location:** services/core/src/main/kotlin/dev/danya/tastebuds/core/catalog/MediaWriter.kt (`newWork`)
- **Severity:** low
- **What:** Works get a UUIDv7, whose first 48 bits are the time in milliseconds. We store a work when a search finds it for the
  first time, and every later search sends the id to everybody.
- **Why it matters:** While there are few people, someone who knows that a friend uses Tastebuds and likes a rare record can see
  that somebody searched for something like it last Tuesday at 21:14. It is only a hint, because one search stores many works.
- **Suggested fix:** Random ids (UUIDv4) for works. `MediaWriter.workFor` takes the smallest id as the oldest work, so it needs
  `created_at` for that. docs/PLAN.md §8.2 names UUIDv7 for external ids and has to change too.
