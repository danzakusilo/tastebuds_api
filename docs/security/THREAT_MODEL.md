# Threat model

What somebody could want from this service, how they would try, what stops them today, and what doesn't yet. It describes the
code as of 2026-12-30. There is no production yet: the service runs in tests, in local development and in a
[local cluster](../deploy/LOCAL_CLUSTER.md). A protection stands here only if it exists, with the class, test or file where you
find it. What is only planned stands under [What is still open](#what-is-still-open).

When you add an endpoint, a table, a source or a limit, read the section it belongs to and correct it in the same change.

## In short
Everything can be used without an account. A session is free, so assume that an attacker has as many as they want.

| With free sessions, an attacker can | and can't |
|---|---|
| save 2,000 takes a day from one address, 8,000 from one IPv6 network of the size /48, and more from more networks | read, change or delete the take of another session, or find out that it exists |
| use up what we may ask the media sources, so that others find only what is stored already. Two or three addresses are enough | make the service call an address of their choice, or put a work of their own into the catalog through our API |
| use up the daily limits of the people who share their address: nobody there can save a take or find anything new until the next day | act as another session without its token |
| use up the money of a day for reading texts, with as few as 8 addresses, so that nobody's new text counts until the next day | make us spend more than the limits of the day and the month, or change with a text what others see |
| see from the id of a work when it was first found here, and test whether somebody searched for an exact text in the last day | see who searched for it, who has a take on it, or how many have |

## What is worth attacking
1. **What people love and write.** A take can be very personal, and people write it because it is private.
2. **What can be concluded about a person,** even when no answer names anybody: from counts, picks, ids and times.
3. **Sessions.** The token is the only proof of whose takes they are. Whoever has the signing key can make a valid token for
   any session id.
4. **The service itself:** its time, its database space, and the goodwill of the media sources, who can block us.
5. **Our money.** Reading a text with the language model costs some, and whoever has the key can spend it elsewhere.
6. **The catalog.** Wrong or offensive data there reaches everybody.
7. **The way into it all:** database passwords, the cluster, the build.

## Who could attack
- **Anyone on the internet**, with a script, many free sessions and perhaps many addresses.
- **Someone curious about a person they know**, who can guess what that person loves.
- **A source, or whoever can edit it.** Anyone can edit Wikidata.
- **Someone who is already inside**: in another pod of the cluster, or with access to logs and traces.
- **Whoever publishes a library or image** that we build with.

## How the parts connect

```mermaid
flowchart LR
    people([Anyone]) -->|token in a header| api
    api -->|words of a search| sources([Wikidata, AniList,<br/>Open Library, MusicBrainz])
    worker -->|"texts, only for a match"| model([Anthropic])
    subgraph cluster [Our cluster]
        api --> redis[(Redis<br/>limits)]
        api --> db[(Postgres<br/>takes, catalog)]
        worker --> db
        api -->|id of a match| kafka[(Kafka)] --> worker
        migrate[migrate job] -->|as owner of the tables| db
        api --> telemetry[(logs, events, traces)]
        worker --> telemetry
    end
```

Nothing that crosses the border of the cluster is trusted: neither what people send nor what the sources and the language
model answer. Inside the
cluster the parts trust each other today.

## Sessions
A session is a signed token that the server doesn't store ([how it works](ANON_SESSIONS.md)).

| Someone tries to | What stops them | Where |
|---|---|---|
| use an endpoint that they may not | Everything is closed unless a rule opens it. A test asks Spring for every endpoint and tries each one without a session and with an expired and a forged one. What belongs to a session is tried with a stranger's too | `SecurityConfiguration`, `EndpointAccessTest` |
| make up or change a token | It is signed with HMAC-SHA256, and every fault gets the same answer | `AnonSessionTokens`, `AnonSessionTokensTest` |
| use the session of a visitor from another website | There are no cookies, the token is read only from the `Authorization` header, and only listed websites may call the API from a browser. The list is empty by default | `BearerCredentials`, `CorsIntegrationTest` |
| find tokens in the logs | Tokens and session ids are never written there | `AnonSessionIntegrationTest` |
| get the signing key | It comes from a Secret that only the api pods read, and startup fails without it. Keys can be replaced | `AnonSessionConfigurationTest`, `deployment-api.yaml` |

Only an id in the path, or a path under `/v1/me`, forces an endpoint to be tried with a stranger's session. One that takes
the id of somebody's thing from the body or the query is noticed only by whoever writes or reviews it.

**Open:** a stolen token works until it expires, up to 30 days.

## Takes
| Someone tries to | What stops them | Where |
|---|---|---|
| read, change or delete a stranger's take, or find out that it exists | The owner comes only from the token and is part of every query. A stranger gets the same answer as for nothing, headers included | `TakeStore`, `EndpointAccessTest` |
| find texts in logs, traces or errors | They are never written there, also when saving fails | `TakesIntegrationTest` |
| get at takes that nobody needs any more | The worker deletes them within about an hour after their session has ended | `EndedTakesJob` |
| fill the database | A session can have 500 takes, a text 4,000 characters, and an address can save 2,000 times a day. An IPv6 network of the size /48 can 8,000 times | `TakeController`, `TakeRequest`, `application.yaml` |

The check of the owner exists only in our queries. The database itself would give the api every take, so a mistake in a query
or an injection would reach all of them.

**Open:** whoever has many rented machines, or many /48 networks, gets the limit that often. There is no limit for the whole
service, because an attacker could reach it on purpose and then nobody could save anything. And in a mobile network or an
office, where many people share an address or a /48, one of them can use up the daily limit of all.

## Search and catalog
| Someone tries to | What stops them | Where |
|---|---|---|
| make us call an address of their choice | The addresses of the sources are fixed, and redirects are not followed | `CatalogProperties`, `SourceClient` |
| get us blocked by a source | Each source has a limit for all of us together, which holds because nobody is asked while Redis can't count. One address gets half of it, rounded up to whole searches, and can send 1,000 new searches a day. A source that refuses is left alone for a while | `RequestBudget`, `MediaSources`, `SourceGuard` |
| damage works by editing a source | Only the source that first described a work can correct it, and works are never merged | `MediaWriter`, `MediaStoreTest` |
| bring harmful content in through a source | Answers have a maximum size, also when they were compressed. Texts are cut and lose invisible characters, and covers need an HTTPS address | `SourceClient`, `MediaWriter`, `MediaSourcesTest` |
| use Wikidata to change what we ask TMDB and IGDB | The ids there must have the exact form of an id before they get into an address or a query, and only addresses of pictures on the servers of the two come out. A picture that TMDB marks as pornographic is left out | `CoverId`, `Tmdb`, `Igdb`, `CoversJobTest` |
| get the keys of TMDB and IGDB | Only the worker has them, from a Secret. They are sent in headers and in the body, never in an address, and no log, event, span or error quotes them | `CoverProperties`, `Igdb`, `CoversJobTest`, `deployment-worker.yaml` |
| inject SQL | Queries use jOOQ with bound values, and the plain JDBC class for SQL text is forbidden | `ArchitectureTest`, `MediaStoreTest` |

**Open:** search can fill the database, faster than takes can. Every work that a source finds is stored, and nothing deletes
works. One search brings at most 295: 200 from MusicBrainz, 50 from Open Library, 25 from AniList and 20 from Wikidata. So with its
1,000 new searches a day, an address can add up to 295,000 works, and a /48 network with 4,000 searches 1.2 million, if all of
them were new. Real searches find much that is stored already. However many addresses take part, the limits of the
sources end it at about 13 million a day.

**Open:** two addresses are still enough to use up what we may ask the sources, because each gets half. A /48 network
gets four times the share of an address there too, which is more than there is, so it stops nobody at the sources.

**Open:** one person can stop new searches for everybody at their address for a day. Two sessions with 20 searches a minute each
use up the 1,000 in 25 minutes, with random words. With four /64 networks, the 4,000 of a whole /48 are gone in the same time,
which can be many homes or phones. The others still find what is stored already, and get an answer that says why.

What remains besides is vandalism in the source itself: a wrong title in Wikidata shows up here too, until it is corrected there. So does
the poster of another film, when somebody writes its id there. The works of the starter catalogue keep the ids of their file.

## What can be concluded about others
This matters most while there are few people, because then every trace points to somebody.

- **Searches.** The sources get the words and our name, nothing about the person. We store only a hash of
  the words. It counts for a day, and is deleted when a search is stored after that. Someone who can read the database could
  guess short ones from it (`SearchText`, `MediaSearchIntegrationTest`).
- **Posters and covers of games.** We send TMDB and IGDB only the ids of works, never a typed text or anything about a person. But the
  worker asks about exactly the new works of a search, within about a minute. With few users, the two can often guess the search
  from that. And the app then loads the pictures from them, with the internet address of the person. **Open,** to be decided before
  the service is public. The solution is to deliver the pictures through our own server. That costs storage and traffic, and
  the terms of the two have to allow it.
- **Somebody else's picture.** Anyone can upload a picture to TMDB or IGDB and then link to that entry in Wikidata, so that it becomes
  the cover of a work here. We leave out what the two mark as adult or erotic, and rely on their moderation for the rest.
- **Whether a text was searched.** Anyone can test whether somebody searched for an exact text within the last day. We ask the
  sources only for texts that are new, so a remembered one is answered faster. And a session that has used up its 20 new
  searches of the minute gets 429 for a new text without results, but 200 for a remembered one. It doesn't tell who
  searched, and one has to guess the whole text. **Open.**
- **Takes** of others appear in no answer (`EndpointAccessTest`), except as numbers in a match: about how many people love a pick
  ([Matching](#matching)).
- **The id of a work** contains the time when we stored it, which is when somebody's search found it first. For
  someone who knows a person with rare taste, that is a hint. **Open.**
- **Covers** come directly from the sources, also from TMDB and IGDB (we send only the address), so they see the internet address of whoever looks at the
  results. **Open,** with the same solution as for the posters above.

### Matching
Matching is the first feature where the takes of one person change what another one sees.

| Someone tries to | What stops them | Where |
|---|---|---|
| read off what one or two people love | A work counts as loved only when at least 3 people love it. Below that it is no pick and changes no count, though it can move the order a little ([why](../matching/README.md#people)). The count is rounded down to 3, 5, 10, 20, 50 and so on. **Not enough against invented sessions, see below** | `Tastes`, `QuickMatchIntegrationTest` |
| learn who is behind a pick | Reasons are sentences of ours. Nothing that a person wrote is shown, and no id, date or name | `VibeWording`, `VibeWordingTest` |
| read the match of somebody else | A match belongs to its session, like a take, and ends with it | `QuickMatchStore`, `EndpointAccessTest` |
| steer the picks with many sessions | A session with fewer than ten loved works counts like one with ten, a few people can't outweigh a close feel, a secret of the server decides who counts when there are too many, and an address can start only 200 sessions a day | `Tastes`, `QuickMatchIntegrationTest`, [sessions](ANON_SESSIONS.md) |
| tie us up with expensive matches | A match costs 5 points, an address can ask for 1000 a day, and one runs at a time for each session and 3 in each instance | `MatchPlaces`, `application.yaml`, `QuickMatchIntegrationTest` |

**Open, and to be decided before the service is open to the public:** the 3 people can be invented. Who knows that somebody is almost
the only fan of a rare work can add two sessions of their own and ask with a third. In a few days that shows which works of the
catalogue that person loves, also ones that nobody suspected ([backlog](../backlog/2026-12-30-matching-reveals-loves-by-bulk-guessing.md)).

### Reading what people wrote
When somebody asks for a match and has written about a favourite, a language model of Anthropic reads the text
([how it works](../matching/README.md#what-somebody-wrote)). Without a key, nothing is sent.

| Someone tries to | What stops them | Where |
|---|---|---|
| spend our money | Each call is set aside with its highest price before it is sent, in one statement that does nothing over the limit of the day (2 dollars) or the month (20). So parallel workers can't exceed them. A session can have 20 new texts read a day, an address 60 and an IPv6 /48 network 240. Without Redis nothing is read | `CallLedger`, `NoteReader`, `NoteReaderTest`, `RefinedMatchIntegrationTest` |
| have more read than was counted, by changing a text at the right moment | Only the texts that were counted are read. When one was replaced in the meantime, the match does without | `MatchMaker`, `RefinedMatchIntegrationTest` |
| make a text give orders to the model | The model gets it as data, apart from our rules, and has no tools. Of its answer we use only 32 numbers, cut to their range. A text that fools it changes only the match of its own writer | `ModelClient`, `NoteReaderTest` |
| stop the reading for everybody with a text | Three failures in a row pause it, but whatever a text makes the model write is no failure ([what is left](../matching/README.md#what-it-costs-and-what-stops-it)) | `ModelClient`, `NoteReaderTest` |
| steer the picks of others with a text | What a text says counts only in that match. The feel of the work and what others love stay as they are | `MatchRefinement`, `NoteFeel` |
| find texts, the key or answers of the model in logs, events, traces or Kafka | They are never written there. A message has the id of a match and nothing else | `RefinedMatchIntegrationTest` |
| get the key | It comes from a Secret that only the worker reads. The api only knows whether there is one | `deployment-worker.yaml`, `deployment_api_test.yaml` |
| get at what was understood of a deleted text | It is deleted with the text, also while the model is reading, and so are the picks that counted it | `V9__note_reading.sql`, `V10__refined_match.sql`, `RefinedMatchIntegrationTest` |

**What goes to Anthropic:** the text as it was written, and the title and kind of the work. No id, session, address, date or rating.
What people write about themselves goes along, so the app has to tell them before they write
([what leaves our system](ANON_SESSIONS.md#what-leaves-our-system)).

**What is stored:** 32 numbers for each text, under a hash of the text, the work and the version of our rules. They are deleted
with the last take that has this text. Of each call we keep the time, the price and how it went, without a hint at whose text it was. That stays.

**Open:** 8 addresses, or two /48 networks, can use up the money of a day with the most expensive texts, and about 30 addresses with
short ones ([the numbers](../matching/README.md#what-it-costs-and-what-stops-it)). Then new texts don't count until the next day. Doing
that on ten days uses up the month.

**Open:** the same text about the same work is read only once, for everybody. So somebody who guesses a text word for word can notice
that their match is refined faster, and conclude that somebody has written exactly this. It doesn't tell who.

**Open:** no real text has been read yet, only made-up answers were tested. So we don't know how easily a text fools the model.

## Too many requests
| Someone tries to | What stops them | Where |
|---|---|---|
| send more than we can answer | Under `/v1`, each session and each address has 120 points a minute, and expensive requests cost more. A new session costs 10, so an address can start 12 a minute | `RateLimitFilter`, `application.yaml` |
| get around that with many IPv6 addresses | An address counts by its /64 network, and again by the /48 network around it, which gets every limit 4 times | `Ipv6NetworkKeyResolver`, `RateLimitIntegrationTest`, `MediaSearchIntegrationTest` |
| get around that with new sessions or parallel requests | The address counts too, and too many requests at the same moment are refused | `AnonSessionRateLimitIntegrationTest`, `RedisRateLimiterContentionTest` |
| pretend to have another address | The address in a header counts only when a proxy of ours sent it | `ForwardedHeadersIntegrationTest`, [details](FORWARDED_HEADERS.md) |
| tie us up with one big or slow request | Bodies have at most 1 MB ([uploads in parts](../backlog/2026-11-18-multipart-limits-exceed-body-cap.md) 10 MB) and headers 16 KB, and a query is stopped after 5 seconds | `RequestBodyLimitFilter`, `application.yaml` |

**Open:** every request writes an event and a trace. That includes one that a limit refuses, and one outside `/v1`, where nothing
is limited because nothing is there. So no limit keeps anyone from filling the storage for events and traces.

Also open: when Redis fails, requests are let through without a limit. That is on purpose, so that a
limiter can't take the service down, but whoever can overload Redis gets rid of the limits. And the limits stop single
clients, not thousands of addresses or thousands of slow connections.

## Postgres and Redis
| Someone tries to | What stops them | Where |
|---|---|---|
| change tables with the password of the app | The app can only read and change rows. Only the migrate job has the password of the owner | `DatabaseIntegrationTest`, `job-migrate.yaml`, [roles](../deploy/DATABASE.md) |
| learn something from Redis | It has only counters and times, no text and no token. But their names contain addresses in plain form, for up to a day, and session ids | `RedisRateLimiter`, `RequestBudget` |

**Open:** the app doesn't insist on an encrypted connection to Postgres and can't use one to Redis. There are no backups, and
what is stored isn't encrypted.

## Logs, events and traces
| Someone tries to | What stops them | Where |
|---|---|---|
| read private things in telemetry | Events take only simple values, and hide those whose name sounds secret. No text, search words, address, session id or id of a work is written. Spans have the route of a request, not its path | `Redaction`, `ObservabilityAutoConfiguration`, `MediaSearchIntegrationTest`, `TakesIntegrationTest`, `EndpointAccessTest` |
| learn from error messages how we work | An unexpected error says only that it happened, with an id for us | `ProblemDetailsAdvice`, `ErrorResponsesIntegrationTest` |
| reach the endpoints for operators | They are on another port, which the Kubernetes service doesn't pass on, and only health and version are open | `service.yaml`, `EndpointAccessTest` |

**Open:** nothing says yet how long events and traces are kept. An exception that no handler catches would be in the span with
its message. We know of none that quotes a request.

## Cluster, build and repository
| Someone tries to | What stops them | Where |
|---|---|---|
| do damage from a pod that they broke into | Pods don't run as root, can write only temporary files, and have no extra rights and no access to Kubernetes | `_helpers.tpl`, `deployment_api_test.yaml` |
| bring in a known weak library | The versions of our libraries are locked (not those of the [build plugins](../backlog/2026-11-21-buildscript-classpath-not-locked.md)), and every change is scanned for known holes, as is the image | `gradle.lockfile`, `ci.yml`, `codeql.yml` |
| replace one of the actions that CI runs | They are pinned to a commit, and CI may only read the repository, except to report findings | `ci.yml`, `codeql.yml` |
| find a password in the public repository | None is stored there, and a scan looks for them in every change | `.pre-commit-config.yaml`, `ci.yml` |

**Open:** every pod can talk to every other one. One that is taken over can empty Redis, and tell the api any client address.
The Kafka of the local cluster has no login, so it can also delete messages, or send ids of matches. An id makes nobody read a
text twice, or one that wasn't counted.

## What is still open
The worst first. "Backlog" links to the item with the details.

| Gap | What it allows | When |
|---|---|---|
| Two addresses can use up what we may ask the sources | Others find only what is stored already | Higher limits at the sources, with our contact details |
| 8 addresses can use up the money of a day for reading texts, and that of the month in ten days | Nobody's new text counts until the next day or month | To be decided before there is a key in production ([above](#reading-what-people-wrote)) |
| Someone with many /48 networks or rented machines gets the limits that often | Filling the database slowly | Cloudflare, Phase 6 |
| Search stores every work that it finds, and nothing deletes works | Filling the database, with up to 295,000 works a day from one address | [Backlog](../backlog/2026-12-30-works-are-never-deleted.md) |
| Every request writes an event and a trace, also a refused one | Filling their storage | [Backlog](../backlog/2026-12-30-refused-requests-fill-telemetry.md), with the ingress |
| Nothing stands in front of the service: no ingress, no TLS, no protection against floods | Taking it down, and reading traffic | An ingress has no task yet; Cloudflare in Phase 6 |
| Limits end when Redis is overloaded | The same as without limits | [Backlog](../backlog/2026-11-21-rate-limiter-redis-wide-overload-fails-open.md) |
| Pods can reach each other freely, without encryption, and the Redis of the local cluster has no password | One pod that is taken over endangers the others | NetworkPolicies and Linkerd, Phase 6 |
| No backups, no encryption of stored data | Losing everything, or losing it to whoever gets the disk | Phase 6 |
| Sessions can't be ended, and nobody can fetch or delete all their data at once | A stolen token works for up to 30 days | Accounts, Phase 4 |
| SQL that is put together from text isn't detected in every form | An injection could slip through a review | [Backlog](../backlog/2026-11-15-archunit-sql-string-templates.md) |
| Nothing says how long events and traces are kept | More to read for whoever gets at them | With the production cluster, Phase 6 |
| The build doesn't compare what it downloads with known checksums, and images aren't signed | A replaced library or image would go unnoticed | [Backlog](../backlog/2026-12-30-build-downloads-not-verified.md); signing in Phase 6 |
| A made-up address header can cause DNS lookups, if a request gets past a proxy that doesn't add the real address | Slowing us down | [Backlog](../backlog/2026-11-21-remoteip-valve-dns-lookups.md) |
| One person can use up the daily limits of a shared address, or of a /48 with four /64 networks | Others there can't save takes or find anything new for a day | Limits for accounts, Phase 4 |
| The id of a work tells when it was first found | A hint about a person with rare taste | [Backlog](../backlog/2026-12-30-media-id-tells-first-search.md) |
| The answer to a search tells whether somebody has searched for the same text in the last day | A guess about a person can be confirmed, if one knows the exact text | [Backlog](../backlog/2026-12-30-search-tells-what-was-searched.md) |
| A refined match comes faster when the same text about the same work was read before | A guess about what somebody wrote can be confirmed, word for word | To be decided ([above](#reading-what-people-wrote)) |
