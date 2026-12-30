# 019: Someone without an account can save what they love about an item

- **Status:** HANDOFF
- **Serves:** Phase 2 exit, "an anonymous user … records takes" (docs/PLAN.md §11), and the app's page "What about it gets you?"

## Why
Matching needs to know what someone loves and why. The app already sends this "take", but the API can't store it.

## What will be different
- `PUT /v1/me/takes/{mediaId}` saves or replaces the take of the session on one item, `GET` returns it, `DELETE` removes it.
- Takes are deleted when their session ends, after 30 days. Nobody can reach them after that, because the session is all
  that proves whose they are.

## Decisions
- **The body** is `{rating?, text?, spoiler?, loggedOn?}` as in docs/PLAN.md §6. Rating or text has to be there. Ratings
  go from 0.5 to 5 in half steps; sentiment is derived when it is needed and not stored. Text is trimmed, only spaces
  count as no text, and the limit is 4000 characters (spec F07; the demo stops at 1000 by itself).
- **`PUT` replaces the whole take.** A field that is left out is empty afterwards.
- **`Idempotency-Key` is optional and remembered per take, only the last one.** A repeated `PUT` with that key changes
  nothing and answers as before. It protects a newer change from a late repeat of the request before it only when the
  keys differ from the last one; say so in the API docs, and don't build a store of old keys for it.
- **The same key with different content is refused (422).** Otherwise a client that reuses a key by mistake would lose what
  someone wrote without noticing.
- **One person can't fill the database.** A session has at most 500 takes, and one address can save at most 2,000 a day,
  because a new session costs almost nothing. Replacing a take counts for the address, but not for the session.
- **Whose take it is comes only from the session token**, never from the request. The owner column leaves room for
  accounts (Phase 4) without building them.
- **The clean-up** is a scheduled job of the `worker` role, one delete by date in small steps. Running twice at once does no harm.
- **What someone writes is private:** never in a log, wide event, trace, error answer or `toString`.

## Not in this change
Reading the text (021), takes of accounts, imports, lists of takes, comments and likes.

## Allowed paths
- `docs/tasks/README.md`
- `docs/observability/**`
- `docs/security/**`
- `docs/backlog/**`
- `SECURITY.md`
- `services/core/**`
- `deploy/helm/**`

## How we know it works
- Save, read, replace and delete; the same key twice changes nothing.
- Another session gets 404 for a take that isn't its own, on every call, exactly as for one that doesn't exist.
- Refused: no session, an unknown item (404), a rating of 0, 5.5 or 3.3, a text over the limit, an empty body, a date in the
  future, a malformed id or key.
- Two saves at the same moment leave one take, and none fails.
- The job deletes takes of ended sessions and no others.
