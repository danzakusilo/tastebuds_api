# Works that nobody needs stay in the database forever
- **Found during:** 025
- **Location:** services/core/src/main/kotlin/dev/danya/tastebuds/core/catalog/MediaStore.kt (`save`)
- **Severity:** medium
- **What:** Every work that a source finds is stored, up to 295 for one search, and nothing deletes any. Most of them are never
  looked at. One address can add up to 295,000 a day, and an IPv6 /48 network 1.2 million, if all of them were new.
- **Why it matters:** The database only grows, also without an attacker, and every search looks through all of it.
- **Suggested fix:** A job of the worker that deletes works that no take is about and that no search has found for some months. We
  don't store when a work was last found, so it needs a column for that. The ids of deleted works stop working, so whatever
  else keeps one by then (matches, vibes) has to count as a use too. `take` then needs an index that begins with `media_id`:
  without one, Postgres looks through all takes for each work that is deleted, which took up to 14 seconds for 10,000
  works and 100,000 takes.
