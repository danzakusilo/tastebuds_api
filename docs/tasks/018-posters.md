# 018: Films, series and games have their posters

- **Status:** HANDOFF
- **Serves:** Phase 2, "Providers: … TMDB, IGDB (task 018)" in `docs/PLAN.md` §11

## Why
Most films and all series and games show an icon, because free posters hardly exist. A list of icons is hard to scan: people
recognise a film by its poster.

## What will be different
With a key for TMDB, films and series get their poster, and with one for IGDB, games get their cover. This happens within a minute
or two after the first start, and later for each work that a search finds. Without the keys, everything stays as it is.

## Decisions
- **TMDB gives us pictures only** (user, 2026-12-30). Its terms restrict "AI based" applications, commercial use and storing data
  for more than 6 months. So its genres and descriptions never get into our catalogue, the matching or the language
  model. The same rule holds for IGDB, so that there is one rule to remember. Not chosen: asking both during a search, as
  the plan had it.
- **A job in the worker fetches them, not the search.** Works know their TMDB and IGDB ids from Wikidata. The job looks for works that
  have such an id and no cover, and asks for the address of the picture. It sends no typed text and nothing
  about a person, and no search waits for it. With few users the two can still often guess a search from the new works, see
  the threat model.
- **A poster of TMDB is renewed after 5 months and deleted after 6** if that didn't work, as its terms want. A cover of IGDB is
  renewed after 20 days and deleted after 30, because IGDB keeps a replaced picture for only 30 days. A work without a
  picture at the source is asked about again after a month.
- **Without a key, the pictures of that source are deleted**, because the terms want that when the use ends. A missing key is a
  normal state, not an error.
- **The keys are secrets:** environment variables or the Kubernetes secret, never in a log, an event, a trace or an error
  message. A refused key pauses the job and shows in its event.
- **Who wins:** a cover that a work already has stays. A new starter file doesn't remove these pictures.
- **The starter file gets the ids** of its films, series and games.

## Not in this change
The credits page that TMDB's terms ask for (it comes in the app, before a key is used in public), descriptions, ratings, pictures of
people, serving pictures ourselves.

## Allowed paths
- `docs/tasks/README.md`
- `docs/PLAN.md`
- `docs/deploy/**`
- `docs/observability/**`
- `docs/security/**`
- `SECURITY.md`
- `README.md`
- `deploy/**`
- `scripts/catalog/**`
- `services/core/**`

## How we know it works
- A film from the starter file and one that a search found get a poster, and a game gets its cover. A work with a cover keeps it.
- No request to TMDB or IGDB has a text that somebody typed.
- Without keys, nothing is sent, and pictures of these sources go away.
- A refused key, a 429, a broken answer and an unknown id: the job ends without harm, waits as told, and goes on later.
- After 5 months a poster is asked for again, and after 6 it is gone. For a cover of IGDB it is 20 and 30 days.
- No key is in logs, events, spans or errors, also not when a request fails.
