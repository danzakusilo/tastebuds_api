# How the quick match finds picks

Somebody names one to three works that they love, and gets works that they could love too. `PickFinder` puts two signals
together: what the people love who love the same, and which works feel the same.

## People
`Tastes.alsoLoved` looks for others who rated a favourite 4 or more, and at what else they rated 4 or more. Three rules keep
the obvious from winning:

- Sharing a favourite that few people love counts more than sharing one that everybody loves (`1 / ln(e + people)`).
- The votes of one person are divided by the square root of how many works that person loves, so nobody who loves
  everything decides the result.
- What a work gets is divided by the square root of how many people love it at all (100 at most), so a hit doesn't win just
  by being a hit. Ten people are added to that number, or else a work that hardly anyone knows would look special.

**Nobody can read off what one person loves.** A work counts only when at least 3 of the people behind this answer love it.
The query drops all others before it ranks or cuts anything, so they change neither the picks, their order, a reason, a count
nor `fallback`. The number of people that we send is rounded down to 3, 5, 10, 20, 50, 100, 200 or 500, so that one person more
or less rarely shows. What remains: somebody with several sessions can confirm a guess about a work that hardly anyone knows.

**A few people with many sessions can't steer the picks cheaply.** Somebody who loves fewer than 10 works counts like somebody
who loves 10, so an empty session is never worth more than a real person. When people are few or share only what everybody
loves, they can't outweigh a close feel, however well they agree. And an address can start only 200 sessions a day
([what that means](../security/ANON_SESSIONS.md)).

One request looks at no more than 20,000 people per favourite, takes the 500 closest and up to 200 works of each. That
keeps its cost the same however many people there are. Who counts when there are more is decided by a hash with a secret of the
server and the favourites, so nobody can throw sessions away until one has an id that wins. The same favourites always
get the same people.

A person is an anonymous session. Somebody who comes back with a new session after a month, or on another device, counts
twice. Accounts will change that. When a session ends, its takes stop counting at once.

## Feel
A feel is a vector with a value from -1 to 1 on each of the 16 axes in `VibeAxis`. For now it comes from the words that
describe a work, through the table in [`vibes/words.txt`](../../services/core/src/main/resources/vibes/words.txt):

- The words are the genres and topics of the work, its description if that is as short as the ones in Wikidata ("2016 film by
  Barry Jenkins"), and for a composition also the title ("Nocturne in E-flat major"). A summary of the plot doesn't
  count, because it says "war" and "love" about almost everything.
- **A tag counts only when the table knows all of its words**, because an unknown one can change the meaning. The longest
  phrase wins. A description counts up to the first unknown word.
- **A word that only names a subject, a period, a place or a group of people says nothing about the feel.** Such words are below
  `[nothing]`, so that tags with them are still understood. A film about childhood isn't warm for that.
- **Terrible subjects are below `[heavy]`**: violence, abuse, genocide, slavery, suicide, illness, discrimination. They count
  wherever they stand, and with one of them a work is never warm, funny, nostalgic, romantic, joyful or lush, whatever its other
  words say. So no reason calls a film about the Holocaust "warm", but a comedy with a serial killer isn't "funny" either.
- `[music]` has the words that mean something else for music, and `[compositions]` those for the titles of compositions.
- An axis gets the average of the words that say something about it. The first tags weigh more, and an axis that a single
  word speaks about is pulled towards 0.
- A work has no feel when fewer than three axes are clearly away from 0. It can still be picked because of people.

How close two works are is the cosine of the angle between their vectors: 1 is the same feel, 0 has nothing in common.

**The table has a version**, a number in its first line, which every stored vibe and every match carries. Raise it with
every change, also when `WordTable` computes differently. A checksum stands behind it, and the service doesn't start with a table
that was changed without it. The worker then computes all works again, 100,000 in about ten seconds. Until it is done, picks by
feel come from the works that are done, and the feel of the favourites and of what people love is computed during the request.

A worker replaces only what a lower version has computed, so old and new ones can run side by side during a rollout. **After
going back to an older release** its worker would therefore do nothing, and there would be no picks by feel. Mark everything as
due then: `UPDATE core.media_vibe SET version = 0;`

**New and changed works** get version 0, which means due, from a trigger on `core.media`, because searches and commands outside
of the service both write works. The worker looks for them every ten seconds (`tastebuds.vibes.interval`).

## From candidates to picks
| Tier | What it takes |
|---|---|
| `SAFE` | People and a close feel, and a kind that is among the favourites |
| `LIKELY` | One of the two, people or a close feel |
| `POSSIBLE` | A close feel in a kind that is not among the favourites, with or without people |

"People" always means at least 3. Close means 0.7 or more to at least one favourite, and something in common that we can put
into words. Within a tier, a work that is near all favourites comes before one that is near a single one.
Each tier has at most 5 picks, 2 of one creator, and in `POSSIBLE` 2 of one kind. Never picked are the favourites, works with
the title of a favourite (the film of the book), and what the session rated 2.5 or less. Compositions share titles by accident
("Requiem"), so for them the composer has to be the same too.

`fallback` is true when none of the picks has people behind it.

**The reason** of a close pick names what it and the closest favourite have in common, in words from `VibeWording.kt`. A pick
that isn't close is there because of people, and its reason says that. No text of a person is ever used.

## What it costs
Nearest works are found by comparing the favourites with every work in one pass over `core.media_vibe`, without an index.
Measured on 2026-12-30 on a developer's PC that was busy with other work, with 100,000 works, 197,000 takes and three
favourites in each request: half of the requests took less than 150 ms and 95 of 100 less than 165 ms, with one request at a time and with
three. The slowest was the very first one, with 600 ms.

An instance runs 3 matches at a time and one per session, so that they can't take all connections to the database. Any
other gets a `429` with `Retry-After: 1`.

## Trying it
```bash
./gradlew :services:core:bootTestRun --args='--tastebuds.made-up-people=true'
```
starts the service with made-up people (`made-up-people.txt` in the test resources), who love those works of their list that
the database has.

## How many works the table knows
Measured on 2026-12-30 with the 4,000 works of the starter catalogue. The table knows enough about 95 of 100:

| Films | TV | Anime | Games | Books | Albums | Songs | Compositions | Podcasts |
|---|---|---|---|---|---|---|---|---|
| 98% | 97% | 91% | 96% | 86% | 100% | 99% | 99% | 79% |

These are the best described works that there are. A work that a search finds often has fewer tags or none, so there the
numbers are lower. Knowing a work's words also doesn't mean that they say much: all albums of a band with the same genres
feel exactly the same.

## What is a draft
The axes haven't been checked against ratings by people yet (docs/PLAN.md §11), and a table of words can't know that one
drama is tender and another one cruel. It also knows only what the sources say. Nothing in the tags of "Persepolis" says how
terrible parts of it are, so it doesn't count as heavy. Both get better with the language model.
