# Anyone can test whether somebody searched for an exact text in the last day
- **Found during:** review of 024
- **Location:** services/core/src/main/kotlin/dev/danya/tastebuds/core/catalog/MediaSources.kt (`ask`), MediaStore.kt (`answered`)
- **Severity:** low
- **What:** We remember for a day which searches the sources have answered, and only a new one asks them and counts against the
  limits. So a remembered text is answered faster. The difference is certain for a text without results: a session that has
  used up its 20 new searches of the minute gets 429 for a new text and 200 with an empty list for a remembered one. Such a
  refused attempt isn't remembered itself, so it can be repeated.
- **Why it matters:** Someone who suspects that a person they know searches for something rare can confirm that somebody did.
  It doesn't say who, and one has to guess the exact text (apart from case, accents and punctuation), so it is only a hint.
- **Suggested fix:** Count remembered searches against the limits of the session too, so that both get the same answer at the limit.
  The time still tells it then. Hiding that would mean to wait on purpose, which makes every search slower.
