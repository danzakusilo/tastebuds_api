# 020: Well-known works are there before anyone searches

- **Status:** BUILDING
- **Serves:** Phase 2 exit, "an anonymous user searches across kinds", and Phase 3: matching needs media that it can suggest.

## Why
An empty database makes the first search for "Dune" slow and often wrong: the sources get 2.5 seconds, and Wikidata allows a
client without contact details only about three new searches a minute. Matching can also only suggest what we already know.

## What will be different
- A new installation starts with about 3,000 to 4,000 well-known works of all nine kinds.
- A search for something we know answers at once. The sources are still asked, but nobody waits for them.

## Decisions
- **The starter catalogue is a file in the repository**, made by a script from Wikidata, whose data is CC0. Loading it needs
  no internet, and tests, local runs and production start with the same works. The script and the date are named in the
  file's folder. It is run by hand, asks slowly, and stops when Wikidata refuses.
- **Chosen by how many Wikipedia languages have an article**, with a number per kind, so that films don't crowd out podcasts.
- **What each work needs:** title, other titles, year, creators, genres and other facts that say something about its
  feel, the short description, and the ids of other sources. These ids let live answers join the same row later. Covers
  only from addresses that the app accepts (books: Open Library; albums: Cover Art Archive; anime: AniList; else a poster on Wikimedia).
- **Loaded by the `migrate` command after the migrations**, and in local runs at start. Loading twice changes nothing, and
  a newer file adds and updates works but never removes one, because takes may point to it.
- **Search waits for the sources only when it has to:** when our own results contain no well-known work whose title fits
  the search. Otherwise it answers from the database, and the sources' answers are stored for next time, with the same
  limits as today. The pages of one search stay consistent: later pages never ask the sources.

## Not in this change
TMDB and IGDB (018), vibes of the works (021).

## Allowed paths
- `docs/tasks/README.md`
- `docs/tasks/017-catalog-search.md`
- `docs/PLAN.md`
- `docs/observability/**`
- `docs/deploy/**`
- `docs/catalog/**`
- `README.md`
- `CLAUDE.md`
- `LICENSE*`
- `scripts/catalog/**`
- `deploy/helm/**`
- `services/core/**`

## How we know it works
- After a fresh start without internet: "dune", "home", "breaking bad", "bohemian rhapsody", "moonlight sonata" and "spirited
  away" give the famous work first, in well under 300 ms.
- With all sources down, a search for a known work is a normal answer. Only a search that finds nothing at all is a 503.
- Loading the file twice, or two pods loading at once, leaves one row per work. Rows found by live searches are joined, not doubled.
- A work without a year, creator or genre loads. A broken line in the file fails the load by name and leaves nothing half done.
