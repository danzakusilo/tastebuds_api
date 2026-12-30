# 017: Someone can search for films, books, music, games and more

- **Status:** HANDOFF
- **Serves:** Phase 2 exit, "an anonymous user searches across kinds" (docs/PLAN.md §11), and the app's page "Something you love"

## Why
The app's demo starts with a search, and until now it only talks to a made-up server. The API has no media at all.

## What will be different
- `GET /v1/media/search?q=&kind=&cursor=` answers with real media, in the shape of `tastebuds_spec` F01 §6: a page of 20,
  best match first, and a cursor. `kind` can be repeated. Finding nothing is a 200 with empty `items`.
- Every item found is kept in our own database, so it has a stable id that a take can point to.

## Decisions
- **Search our database, and fill it from the sources first.** A new search asks the sources for the chosen kinds at the
  same time, stores what they return, and then answers from Postgres. One place ranks and pages the results, whatever
  their source. A search that a source has answered isn't sent to it again for a day. A failed one is not remembered.
- **Sources that need no key:** Open Library (books), MusicBrainz (albums, tracks, works), AniList (anime) and Wikidata
  (every kind). Wikidata isn't in PLAN.md §11 yet: add it there. Its data is CC0, it is the only source for podcasts,
  and with it all kinds work before anyone has a TMDB or IGDB key (task 018). It is also the second source for books and
  music: on 2026-12-30 Open Library didn't answer within 20 seconds and MusicBrainz refused with 503, twice each.
- **A slow or broken source never breaks a search.** All sources together get about 2.5 seconds. What is missing by then is
  left out. "Nothing found" means that every source for the chosen kinds has answered. When one is missing and nothing is stored
  for the search, the answer is 503.
- **Their limits are ours to keep.** At most one MusicBrainz request per second for the whole deployment, and a cap on
  parallel requests per source. A search that finds no free place skips that source.
- **jOOQ (D11) with generated classes** from the Flyway migrations. The build must not need a running database just to
  compile, and a check fails when the classes no longer match the migrations. This adds `jooq` and its code generator,
  in the version of the Spring Boot BOM. `pg_trgm` serves the search index.
- **Rows are never merged.** Anyone can edit Wikidata, and its item for "Dune" lists the id of "Dune Messiah", so a shared id
  proves too little. Something new joins a stored work only when a source gives it the same id as before; or when it shares
  an id of another source and the title fits; or when kind, title, year and a creator are all the same. Joining adds ids and
  fills empty fields. A work that a source has described takes no second entry of that source because of a shared id. The
  source that described a work may correct it when it sends the same id again: kind, title, other titles, year,
  creators, description, tags, cover and popularity. Other sources can't change what is there. A few works will be there twice, which does less harm
  than a wrong merge, because takes point to these ids.
- **One person can't use up the sources for everybody.** Each session and address may send only some searches a minute on to
  the sources, and each source has a shared limit for the whole deployment, of which one address gets half, rounded up to
  whole searches. Above a limit, a search answers from our database. When that has nothing, the answer is 429
  with `Retry-After` if it was the person's own limit, and otherwise 503. Without Redis, no search goes to a source with such a limit.
- **Text of a search is private.** It goes to the sources without anything about the person. It appears in no log, wide
  event, trace or stored row in readable form: the memory of answered searches keeps a hash. Watch out for the
  HTTP client's trace spans, which contain the full address by default.
- **The name we send to the sources** is a setting with the neutral default `media-catalog/1.0`. No name, address or
  repository goes into the code; an operator adds contact details for production.

## Not in this change
TMDB and IGDB (018), takes (019), a page for one item, covers served by us.

## Allowed paths
- `docs/tasks/README.md`
- `docs/PLAN.md`
- `docs/observability/**`
- `docs/security/**`
- `SECURITY.md`
- `CLAUDE.md`
- `README.md`
- `gradle/**`
- `build-logic/**`
- `buildscript-gradle.lockfile`
- `settings-gradle.lockfile`
- `config/**`
- `deploy/helm/**`
- `docs/deploy/**`
- `services/core/**`

## How we know it works
- A search over all kinds, one kind and several kinds, with pages that neither repeat nor skip an item.
- Refused: no session, a query under 2 or over 200 characters (the app's limit), an unknown kind, a cursor that isn't ours or belongs to
  another search. Each is a problem+json answer.
- With one source down, slow or sending nonsense, the others' results still come within the time limit.
- `%`, `_`, quotes and other scripts (Cyrillic, Japanese) in a search are ordinary text.
- The words of a search are in no log line, wide event or span.
- Two searches at the same moment that store the same item leave one row.
