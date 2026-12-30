# 021: "Find my people" gives real picks

- **Status:** HANDOFF
- **Serves:** Phase 3, "Quick match (overlap-IDF) … partial reveal for anon" and "Computed cross-media vibe links" (docs/PLAN.md §11)

## Why
This is what Tastebuds is for: someone names what they love, and gets what people with a similar feeling love. The app shows it
already, but only with made-up answers.

## What will be different
- `POST /v1/matches/quick` `{mediaIds}` answers within a second with picks in three tiers, each with a reason, up to a few vibe
  words and the number of people behind it. `GET /v1/matches/{id}` returns the same match again, with an ETag.
- When nobody loves the same things yet, the picks are works with a similar feel, and the answer says `fallback: true`.

## Decisions
- **Two signals, as in docs/PLAN.md §5.4.** People: others who rated a favourite 4 or more, where sharing a rare work counts
  more than sharing a famous one; their other favourites are the candidates. Feel: how close a work is to the favourites on the 16 axes of §5.1.
- **The feel of a work comes from its genres, tags and facts for now**, through a table of words and axis values in the repository.
  It costs nothing and is there as soon as a work is stored, which the quick match needs anyway. Works about which we know
  too little have no vibe and are never picked for their feel. The language model improves this in a later task.
- **The axes are a draft.** The plan asks for a check of the axes before Phase 3, and that needs the model and ratings by a
  person. Decided by the main session, not by the user: matching is built before that check, and the check follows once there
  is a key. So that this costs little, the table has a version that every vibe and match stores. Other axes then mean
  computing again, not migrating people's data.
- **People don't take all places.** Among the likely picks, at least 2 of the 5 places go to the works that feel closest, when
  there are such works. If one side has too few, the other fills up.
- **Every favourite has its say.** With several favourites, the places by feel are given in turns: the closest to the first, to
  the second, to the third, and again. A work that is close to more than one of them gets a small bonus.
  It decides between works that are about equally close, but doesn't lift one that is only just close to two above one that is
  very close to one.
- **Tiers:** safe = several people and a close feel; likely = fewer people or a looser fit; possible = another kind of media
  than the favourites with a close feel, also without people. Well-known works don't win just because everybody loves them.
- **Reasons are sentences of ours**, built from the axes that the pick shares with the favourites. Nothing that a person wrote is
  ever shown to someone else, and nothing says who they are: no ids, dates or handles.
- **An answer doesn't show what one or two people love.** A work counts as loved by people only when at least 3 of them love
  it. Below that it is no pick, adds to no count and doesn't change `fallback`. The count that we send is rounded down to 3, 5,
  10, 20, 50 and so on. With few people, most picks therefore come from the feel. **This doesn't stop somebody who makes
  sessions of their own to fill up the three.** Who knows that a person is almost the only fan of a work can find out in a few
  days which works of the catalogue that person loves, also ones that they didn't suspect. Only time and the need to know such
  a work first stand in the way. What to do about it is decided before the service is open to the public (`docs/backlog/`).
- **A few people with many free sessions can't steer the picks cheaply.** A nearly empty session counts no more than
  somebody who loves ten works, who counts when there are too many can't be chosen from outside, and an address can start only
  200 sessions a day.
- **A match belongs to its session**, is stored with it and is deleted with it. Favourites are never among the picks, nor is
  what the session has rated 2.5 or less.
- **When a favourite has a text**, the status is `SKIPPED` until the reading of texts exists (022). The app then says that it couldn't read the note.
- **Local runs can start with made-up people**, so that picks from people can be tried. They exist only in the test sources, never in the image.

## Not in this change
Reading what people wrote (022), the model's view of a work and embeddings (023), links on media pages, feedback on picks.

## Allowed paths
- `docs/tasks/README.md`
- `docs/PLAN.md`
- `docs/matching/**`
- `docs/deploy/**`
- `docs/observability/**`
- `docs/security/**`
- `docs/backlog/**`
- `README.md`
- `deploy/helm/**`
- `services/core/**`

## How we know it works
- A small made-up world with known answers: the expected works come first, a rare shared favourite beats a famous one, a hated
  work never appears, and one very active person doesn't decide everything.
- For ten well-known works of different kinds, the picks by feel make sense to a reader. The list is in the pull request.
- Refused: no session, 0 or 4 ids, the same id twice, an id without a take of this session, someone else's match (404).
- The same request gives the same picks while nothing has changed. With 100,000 takes and 10,000 works it stays under 500 ms.
- No text, title or id of a favourite is in a log, event or trace.
