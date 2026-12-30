# Decide before the service is open to the public: matching can reveal what one person loves
- **Found during:** 021 (review)
- **Location:** services/core/src/main/kotlin/dev/danya/tastebuds/core/takes/Tastes.kt (`FEWEST`)
- **Severity:** high
- **What:** A work counts as loved when at least 3 sessions love it, but one person can make as many sessions as they like. If
  they know that somebody is almost the only fan of a rare work, two sessions of their own can love that work and 200 others. A
  third session then asks for picks for the rare work, and everything that comes back with people behind it is loved by
  that somebody. One address can test about 1000 works a day, and so the 4,000 of the starter catalogue in four days.
- **Why it matters:** What somebody loves can be private, and the app promises that nobody sees whose takes are behind a
  pick. Nobody would notice such a search, because each request looks normal.
- **Suggested fix:** Count people from at least 3 different networks. For that, a keyed hash of the network would have to be stored
  with each take, and deleted with it. It is something new that we would store about people, so the user decides. It also makes
  real people behind one address count as one, and doesn't stop somebody who has three networks. Accounts (Phase 4)
  make invented people more expensive too.
