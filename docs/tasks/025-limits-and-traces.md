# 025: Limits hold for people with many addresses, and traces don't say what someone loves

- **Status:** HANDOFF
- **Serves:** Phase 1, rate limits and "no personal data in telemetry" (docs/PLAN.md §8.2 and §7); three gaps found by task 024

## Why
The threat model showed that three of our promises don't hold yet. Someone with an ordinary rented server has 65,536 IPv6 networks and
gets every limit that often. A trace shows which works a person saves takes on. And anyone can make us look broken by calling `/error`.

## What will be different
- An IPv6 client is counted twice: by its /64 network as now, and by the /48 network around it, which gets more.
- No trace, event or log has the path of a request with its ids. They have the route, `/v1/me/takes/{mediaId}`.
- `/error` can't be called from outside any more.

## Decisions
- **The /48 network gets 4 times the allowance** of one address, for every kind of limit: per minute, per day, and at the media sources.
  A provider often puts many homes behind one /48, so it can't be the same as for one address. The factor is a setting.
- **The access test of 024 also covers endpoints without an id.** The review of this change found that hole. `CLAUDE.md` says what the test forces.
- **IPv4 stays as it is.** Many people behind one address are already an accepted cost there.
- **No ceiling for the whole service.** It would let an attacker stop everybody from saving by reaching it. What remains open
  goes into the threat model: someone with many /48 networks or many rented machines.
- **Spans lose the full address, the query and everything else that holds an id or a word from a request,** also those of the calls that we
  make to media sources, where the search words are in the address. One place decides that, for all HTTP spans.
- **New searches have a limit for the day too:** 1,000 for one address, as a setting, and 4 times that for a /48 network. A
  search stores what it finds, up to 295 works, so without it one address could store 6.6 million works a day. After the
  limit a search answers from our database, as it does at the limit of the minute. When that has nothing, the answer is a 429
  with a problem type of its own, `urn:tastebuds:daily-search-limit`, because the wait can be up to a day.
- **Requests outside `/v1` stay without a limit.** The review asked for one because each writes an event and a trace. But a request that
  a limit refuses writes both as well, so the limit wouldn't help. What would help is in the backlog.

## Not in this change
Checking downloads of the build and random ids for works (both in the backlog).

## Allowed paths
- `docs/tasks/README.md`
- `docs/PLAN.md`
- `docs/security/**`
- `docs/observability/**`
- `docs/backlog/**`
- `SECURITY.md`
- `CLAUDE.md`
- `libs/observability/**`
- `services/core/**`

## How we know it works
- Requests from many /64 networks of one /48 run into the limit, for the minute, the day and the media sources. Another /48 isn't
  affected, and neither is IPv4.
- A test goes through every endpoint with an id or a search word and finds neither in any span, event or log line.
- `/error` from outside answers like any unknown path, and real errors still get their proper answer.
