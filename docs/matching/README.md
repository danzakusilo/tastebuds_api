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

**An answer doesn't show what one or two people love.** A work counts only when at least 3 of the people behind this answer love
it. The query drops all others before it ranks or cuts anything, so they are no pick, add to no count and don't change
`fallback`. The number of people that we send is rounded down to 3, 5, 10, 20, 50, 100, 200 or 500, so that one person more or
less rarely shows. It can still show a little in the order, because everybody who loves a work counts in how famous it is.

**This doesn't stop somebody who makes sessions of their own.** Say that a person is almost the only fan of a rare work. Two
invented sessions that love this work and 200 others make the number up to three, and then a third session asks for picks for
the rare work. Every one of the 200 that comes back with people behind it is loved by that person. At 2000 saved takes a
day, one address can test about 1000 works a day, so the 4,000 of the starter catalogue in four days. So this finds works that
nobody suspected, too.
- What stands in the way: it takes days, and one has to know a rare favourite of that person first. With
  many fans one can't tell who of them loves what comes back.
- What doesn't: the limit of 3, the rounding, and the limits for an address when somebody has several addresses.

What to do about it is [to be decided](../backlog/2026-12-30-matching-reveals-loves-by-bulk-guessing.md) before the service is
open to the public.

**A few people with many sessions can't steer the picks cheaply.** Somebody who loves fewer than 10 works counts like somebody
who loves 10, so a nearly empty session is worth no more than somebody with ten. When people are few or share only what everybody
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

**The table has a version**, a number and a checksum in its first line, which every stored vibe and every match carries. Raise the
number with every change, also when `WordTable` computes differently. The service doesn't start with a table whose checksum is wrong. The worker then computes all works again, 100,000 in about ten seconds. Until it is done, picks by
feel come from the works that are done, and the feel of the favourites and of what people love is computed during the request.

A worker replaces what a lower number has computed, so old and new ones can run side by side during a rollout. It also replaces
what has its own number and another checksum: when somebody takes a change back, the next change can get the same number.
**After going back to an older release** its worker leaves the higher numbers alone, and there are no picks by feel until somebody
[marks everything as due](../deploy/DATABASE.md#going-back-to-an-older-release).

**New and changed works** get version 0, which means due, from a trigger on `core.media`, because searches and commands outside
of the service both write works. The worker looks for them every ten seconds (`tastebuds.vibes.interval`).

## From candidates to picks
| Tier | What it takes |
|---|---|
| `SAFE` | People and a close feel, and a kind that is among the favourites |
| `LIKELY` | One of the two, people or a close feel |
| `POSSIBLE` | A close feel in a kind that is not among the favourites, with or without people |

"People" always means at least 3. Close means 0.7 or more to at least one favourite, and something in common that we can put
into words.

`Lineup` gives the places away, 5 in each tier:
- **People don't take all places.** In `LIKELY`, at least 2 go to works with a close feel, if there are that many. The other 3
  go to whatever has the higher score, from people or by feel. So "Pride and Prejudice" leads to the other novels by Jane
  Austen as well, however many people love "Friends" too.
- **Every favourite has its say.** Close works are given in turns: the best for the first favourite, for the second, for the third,
  and again. Otherwise two favourites that are alike would leave nothing for a third one. The turns go on from tier to
  tier, so a favourite that got nothing in one comes first in the next.
- For every further favourite that a work is close to, 0.05 is added to its closeness. That decides between works that are about
  equally close. More would let a work that is only just close to two favourites win against one that is very close to one: with
  0.15, "The Matrix" would come before "The Butterfly Effect" for somebody who loves "Arrival" and "Dune".

A match has at most 2 of one creator, and in `POSSIBLE` 2 of one kind. Never picked are the favourites, works with
the title of a favourite (the film of the book), and what the session rated 2.5 or less. Compositions share titles by accident
("Requiem"), so for them the composer has to be the same too.

`fallback` is true when none of the picks has people behind it.

**The reason** of a close pick names what it and the closest favourite have in common, in words from `VibeWording.kt`. A pick
that isn't close is there because of people, and its reason says that. No text of a person is ever quoted.

## What somebody wrote
Two people can love the same film for opposite reasons. When a favourite has a text, the match is answered at once with the picks
from above and the status `REFINING`. Then the worker has a language model (Claude Haiku 5.5) read the text, finds the picks
again, and the status becomes `REFINED`. When that isn't possible within 25 seconds, it is `SKIPPED` and the first picks stay. The
app stops asking after 30.

- **What the model does.** It gets the kind and title of the work and the text, and says for each of the 16 axes a value and how
  sure it is. How it should judge is in [`vibes/rubric.md`](../../services/core/src/main/resources/vibes/rubric.md), one file to
  read and correct: both ends of every axis, a few rules and examples. It has a version in its first line, like the word table.
  A new version reads texts again when somebody asks for a match with them, and that costs money.
- **What it changes.** For this match, the favourite feels like the text says, as far as the text is sure. What the text leaves out
  counts less than before, down to half (`NoteFeel`). Everything after that is the same: which works are close, the turns, and the
  reasons, which name what the picks have in common with that feel. What other people love isn't affected.
- **What it doesn't change.** Nothing that others see. The feel of the work itself stays as it is.
- With several texts, one that could be read is enough for `REFINED`. When no work feels like the text says, the match is
  `SKIPPED`, because the first picks are better than none.
- **The way there.** The request stores the match together with an event, which Spring Modulith then sends to the Kafka topic
  `matching.recompute-requested`. It holds the id of the match and nothing else. The worker loads the text from the database.
  Nothing is read when somebody only saves a take.

### What it costs, and what stops it
Every call is a row in `core.llm_call`, without a hint at whose text it was. Before a call, the highest price that it can have is
added to the month and the day in `core.llm_month`, in one statement that does nothing when a limit would be exceeded. Afterwards it is
replaced by the price of the tokens that were used. So the sums never exceed the limits, however many workers there are.
When nobody knows what a call has cost (a timeout, an error of the server, a worker that died), it keeps the highest price.

| Limit | Default | Setting under `tastebuds.reading` |
|---|---|---|
| A calendar month (UTC), everything together | 20 dollars | `dollars-per-month` |
| A day (UTC), everything together | 2 dollars | `dollars-per-day` |
| New texts of a session in 24 hours | 20 | `notes-per-session-and-day` |
| New texts of an address in 24 hours | 60, and 240 for a whole IPv6 /48 network | `notes-per-address-and-day` |

By the prices of 2026-12-30 (0.10 dollars for a million tokens of input, 0.50 for output) a short text costs about 0.0004 dollars,
**estimated** with 2,500 tokens of input and 350 of output, and at most 0.0012. The longest text, 4,000 characters that each need many
bytes, can cost up to 0.0047. So the 2 dollars of a day are enough for at least 1,700 short texts, probably for 5,000, but perhaps
only for 430 of the most expensive ones.

The limits for a session and an address are counted in Redis, before the match is answered. Without Redis no new text is read. The
same text about the same work is read once, for everybody who wrote it, but counts once for each take. A text that was replaced and
came back counts again, because it has to be read again. **Somebody with 8 addresses, or two IPv6 /48 networks, can use up the money
of a day with the most expensive texts,** and with about 30 addresses with short ones. Doing that on ten days uses up the month.
Then matches go on without new texts until the next day or month, or until somebody raises the limit.

Reading pauses for everybody when the model refuses requests (for as long as it asks, or five minutes), and for five minutes after
three failures in a row: errors of the server, no answer within 60 seconds, or an answer that isn't from the model. Nothing that a
text can make the model write counts as one: an answer that is odd, too long or cut off is unusable, and the text isn't sent again.

A match waits for the model until about 22 seconds after it was asked for. The call goes on after that for up to 60 seconds, and the
next match has the answer. That matters most for the first text of a day: Anthropic prepares the form of the answer at its first use
and again after 24 hours without use, and doesn't say how long that takes. Three things can still pause reading without anything being
broken:

- That preparation, if it takes longer than 60 seconds for three texts in a row.
- Three texts in a row that make the server itself fail, or need a minute for their 600 tokens of answer. We know of no such text.
- Many texts in a short time, if together they reach the limit that Anthropic sets for our requests. It then says how long we have to
  wait, and reading pauses for everybody that long, up to an hour.

What was spent, and on what:
```sql
SELECT month, cost / 1e9 AS dollars FROM core.llm_month ORDER BY month DESC;
SELECT day, outcome, count(*), sum(cost) / 1e9 AS dollars, max(paused_until) AS paused_until
FROM core.llm_call GROUP BY 1, 2 ORDER BY 1 DESC, 2;
```
Every message also leaves a wide event with the price ([schema](../observability/WIDE_EVENT_SCHEMA.md)).

### When something fails
| What | What happens |
|---|---|
| No key, over a limit of a day, or no Redis | `SKIPPED` in the first answer. Nothing is sent |
| Over the limit of the day or month, or a pause | `SKIPPED` in the first answer, and nothing counts towards the limits of the session and the address. When it begins only after that answer, `SKIPPED` as soon as the worker sees it, and the text has counted |
| The model fails, is too slow or answers nonsense | `SKIPPED`. The text isn't sent again for this match. For the next one it is after a failure, but not after nonsense, and a late answer is there already |
| Kafka is down, or its address is unknown | Matches and takes go on. The event waits in `core.event_publication` and is sent again every few seconds. A match that waited too long is `SKIPPED`. A worker that starts at this moment does its other work, and looks for Kafka every 10 seconds |
| No worker runs, or it is too slow | `SKIPPED` after 25 seconds. Messages that come too late do nothing |
| A worker stops for an update | It finishes the match it is working on. The other messages go to the next worker |
| A worker is killed during a call | The message comes again, but the text isn't sent again, because nobody knows whether the call was paid. The match is `SKIPPED`. The next match with this text reads it, from two minutes later |
| A message fails three times | It goes to `matching.recompute-requested.dlq` ([how to see and repeat it](../deploy/LOCAL_CLUSTER.md#messages-that-were-put-aside)) |

### What a text can't do
The model gets it as data in a JSON object, apart from the rubric, and has no tools. We take 32 numbers from its answer, cut them to
their range, and throw everything else away. So a text that talks the model into something changes the feel of its own work, in a
match that only its writer sees. Nothing the model writes is shown, stored or logged.

### Deleting
Triggers on `core.take` delete with a text what was understood of it (unless somebody else wrote the same about the same work) and
the picks that count it. The match then has its first picks again and is `SKIPPED`. This also happens when a text is replaced, when
a session ends, and while a worker is reading: it then finds no row to save its answer in. The row in `core.llm_call` stays,
because the money is spent.

## What it costs
Nearest works are found by comparing the favourites with every work in one pass over `core.media_vibe`, without an index.
Measured on 2026-12-30 on a developer's PC that was busy with other work, with 100,000 works, 197,000 takes and three
favourites in each request:

| Sessions that ask without a pause | Half of the requests take less than | 95 of 100 less than | The slowest |
|---|---|---|---|
| 1 | 260 ms | 280 ms | 290 ms |
| 3 | 170 ms | 280 ms | 290 ms |
| 6, so that some wait for a place | 380 ms | 510 ms | 580 ms |

An instance runs 3 matches at a time, so that they can't take all connections to the database. Another one waits up to a second
for a place, and then gets a `429` with `Retry-After: 1`. A second match of the same session gets that at once.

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
The axes haven't been checked against ratings by people yet ([how one can do that](../../scripts/vibes/README.md)), and a table of words can't know that one
drama is tender and another one cruel. It also knows only what the sources say. Nothing in the tags of "Persepolis" says how
terrible parts of it are, so it doesn't count as heavy. And it believes them: Wikidata calls Agatha Christie's first detective
novel "romantic fiction", so it comes up for "Pride and Prejudice". A song with few genres of its own has some of its singer in
the starter catalogue, which is why "I Kissed a Girl" counts as gospel and comes up for "Imagine". All of this gets better
when the language model reads about the works too (task 023).

The rubric for texts and how much a text counts are drafts as well. No real text has been read with it yet: all tests use a made-up
model.
