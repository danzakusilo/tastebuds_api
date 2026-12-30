# Anonymous sessions

## Purpose
Signed-out users get an anonymous session (tastebuds_spec F01) in Phases 1-3 (docs/PLAN.md D4). A session is a signed
bearer token, not server state. The API verifies it without I/O, so authentication keeps working while Redis is down.

## Client contract
- `POST /v1/sessions/anonymous`: no credentials, no body. Answer: `201` with
  `{"token":"tba1.k1.…","tokenType":"Bearer","expiresAt":"2026-12-20T10:15:30Z"}`.
- Send `Authorization: Bearer <token>` on later requests. Never put the token in a URL.
- A token is live while now < `expiresAt`. The lifetime is 30 days by default, with no renewal.
- Any `401` on a request that carried the token means the token is dead. Drop it and create a new session. The data of
  the old session is not reachable any more.
- A live token on an endpoint without an `ANON_SESSION` rule gets `403`, never `401`.
- **An address can start 200 sessions a day** (`per-address-and-day` of the rule under `tastebuds.rate-limit.rules`), because
  every session counts as a person when we look for what people love. After that the answer is a `429` with `Retry-After`, up to
  86400 seconds. A device needs a new session only every 30 days, so a home or an office doesn't get there. **But a mobile
  network, a university or a big company can have thousands of people behind one IPv4 address, and then the 201st new one
  can't start until the next day.** Somebody can also do that on purpose: 200 requests from a mobile or company network lock out
  everybody new behind the same address for the day. People who have a session aren't affected. Once the app is public, watch how
  often this route answers `429` with `rate_limit.limited_by = ip_day`, and raise the number if real people are refused. An
  IPv6 address stands for its /64 network.

## Takes of a session
A take is what someone thinks of one work. `/v1/me/takes/{mediaId}` reads (`GET`), saves (`PUT`) and deletes (`DELETE`) the
take of the session that sends the request. A session has at most one take on each work.

- **The body of a `PUT`** is `{"rating": 4.5, "text": "…", "spoiler": false, "loggedOn": "2026-11-18"}`. Every field may be
  left out, but a rating or a text has to be there. `rating` is 0.5 to 5 in half steps. `text` is trimmed, has at most 4000
  characters, and counts as left out when it has only spaces and invisible characters. `loggedOn` is a day from 1900 until today.
- **A `PUT` replaces the whole take.** A field that is left out is empty afterwards (`spoiler` is `false`).
- **The answer** of `GET` and `PUT` is `200` with the take as it is stored, all four fields, `null` for an empty one. A
  `DELETE` answers `204`.
- **`Idempotency-Key`** is optional: 1 to 100 visible ASCII characters. The API remembers only the key of the last `PUT`
  that saved the take. Another `PUT` with that same key changes nothing: with the same content it gets the stored take, and
  with other content a `422`. So it is safe to repeat a request that got no answer. It isn't safe to repeat it after a
  `PUT` with another key or after a `DELETE`: the API no longer knows the older key, and the late repeat brings the old take
  back.
- **A session can have 500 takes** (`tastebuds.takes.max-per-session`). A `PUT` that would add one more gets a `409` with the
  problem type `urn:tastebuds:too-many-takes`; changing a take still works. Requests at the same moment can exceed the
  limit a little.
- **An address can send 2000 `PUT`s a day** (`per-address-and-day` of the rule under `tastebuds.rate-limit.rules`), because
  anyone can get a new session. The day begins with the first one. Every `PUT` counts, also one that is refused or changes
  nothing. After that the answer is a `429` with `Retry-After`, which can be up to 86400 seconds. People who share an address
  share this limit. An IPv6 address stands for its /64 network, and all networks
  of a /48 together can send four times as many (`tastebuds.web.clients-per-ipv6-network`).
- **While Redis is down, the limit for the address doesn't work**, like every rate limit (docs/PLAN.md §8.2). The limit for the
  session still does, because it counts rows in Postgres, but nothing limits how many sessions somebody gets.
- **Whose take it is** comes only from the token. A take of another session gets the same `404` as one that doesn't exist.
- **Takes end with their session.** Nobody can reach them after `expiresAt`, because the token was the only proof of whose
  they are. The `worker` role deletes them within about an hour. While no worker runs, they stay in the database.
- **The text is private.** It appears in no log, wide event, span, error answer or Kafka message, and no other user sees it.
- **A language model reads it only when the session asks for a match with that work**, and only when the operator has set a key.
  Then the text and the title and kind of the work go to Anthropic (Claude Haiku 5.5). No id, session, address or date goes with
  them. Whatever people write about themselves in the text does. The [privacy notes](#what-leaves-our-system) say more.

## Matches of a session
`POST /v1/matches/quick` with `{"mediaIds": ["…"]}` finds picks for 1 to 3 different works, and `GET /v1/matches/{id}` reads the
same match again. Both answer `200` with the shape in `tastebuds_spec` F01 §6. How picks are found is in
[docs/matching](../matching/README.md).

- **The session needs a take on each work.** Otherwise the answer is a `400`, also when the work doesn't exist. After a new
  session, save the takes again first.
- **`status`** says whether the picks can still change:
  - `QUICK`: none of the takes has a text. Final.
  - `REFINING`: the texts are being read. Ask again with `GET`, every 2 seconds. It is over after 25 seconds at the latest.
  - `REFINED`: other picks, which count at least one of the texts. They stay, unless such a text is deleted or replaced.
  - `SKIPPED`: the texts don't count, and the picks are the first ones. Final. It can be the first answer, when nobody can read now,
    and a `REFINED` match gets it when the text is deleted or replaced.
- **A session can have 20 new texts read in 24 hours, and an address 60** (an IPv6 /48 network 240), because each costs money. After
  that, matches with a new text are `SKIPPED` at once. There is no error.
- **`GET` sends an `ETag`** and answers `304` to a matching `If-None-Match`. Apart from `REFINING`, the picks stay the same, but what is
  known about a work, such as its cover, can change.
- **Whose match it is** comes only from the token. A match of another session gets the same `404` as one that doesn't exist.
- **A session keeps its latest 20 matches.** They end with it, like its takes.
- **An address can ask for 1000 matches a day**, because each one is stored and new sessions cost almost nothing.
- **One match at a time.** A second request of the session at the same moment gets a `429` with `Retry-After: 1`. An instance works
  on 3 matches at once. Others wait up to a second for a place, and then get the same `429`.
- **Takes count for the matches of others**, but only as numbers, and only when at least 3 people behind the answer love the same
  work. The number is rounded down (3, 5, 10, 20, 50 and so on). No answer says whose takes they are, when they were saved or what
  they say. Somebody who makes sessions of their own can still find out what a person loves, if they know a rare favourite of
  that person ([how, and what stands in the way](../matching/README.md#people)). After the session has ended they don't count
  any more.

## What leaves our system
Only for a match with a text, and only when `TASTEBUDS_ANTHROPIC_APIKEY` is set:

| Goes to Anthropic | Doesn't |
|---|---|
| The text, as it was written. The title and kind of the work | Ids, the session, the address, dates, ratings, other takes |

By [its documentation](https://platform.claude.com/docs/en/manage-claude/api-and-data-retention) (read on 2026-12-30), Anthropic doesn't
use what comes through the API for training without permission and doesn't keep it by default. The app has to tell people about this
before they write.

What the model understood (32 numbers) is stored under a SHA-256 hash of the text, the work and the version of the rubric, and is
deleted with the last take that has this text. Somebody who guesses a text word for word could notice that it is already known,
because the match is refined faster. That tells them that somebody wrote it, not who.

## Format v1
`tba1.<kid>.<payload>.<mac>`

| Part | Content |
|---|---|
| `tba1` | Format version. A new format gets a new prefix |
| `<kid>` | Id of the signing key, `[a-z0-9]{1,16}`, in clear so verification can pick the key |
| `<payload>` | Base64url without padding of 24 bytes, big-endian: session id (128 bits), `expiresAt` epoch seconds (signed 64 bit). 32 characters |
| `<mac>` | Base64url without padding of HMAC-SHA256(key, US-ASCII bytes of `tba1.<kid>.<payload>`). 43 characters |

Verification order: length at most 128; the whole token matches the format; the key id is known; the signature is equal
(constant time, on the encoded strings); the payload is decoded; the token has not expired. Every failure gives the same
401 problem+json with `WWW-Authenticate: Bearer error="invalid_token"`. Only the wide event records the reason.

## Keys
- Set `TASTEBUDS_ANONSESSION_SIGNINGKEYS_<n>_ID` and `TASTEBUDS_ANONSESSION_SIGNINGKEYS_<n>_SECRET` from a secret.
  `<n>` is the index of the key in the list: index 0 signs new tokens, and every key in the list verifies. The indices
  must run 0, 1, 2, ... with no gap and no leading zero (`_01_` is not index 1). A gap or a leading zero leaves
  variables unbound, and the `api` role fails at startup. It also fails at startup without any key.
- Generate a secret with `openssl rand -base64 32 | tr -d '\n'`. The value must be one line without a trailing
  newline: the Base64 decoder rejects the newline that `openssl rand -base64 32` writes, and startup fails with
  `tastebuds.anon-session.signing-keys[<n>].secret must be Base64 of at least 32 bytes`. A Secret created with
  `kubectl create secret generic --from-file` keeps the newline at the end of the file.
- Every `api` replica needs the same keys. The `worker` role needs none.
- Other parts of the service that need a secret hash get one from `SecretHash`. It uses a key of its own for each purpose,
  derived from the key at index 0, so its results never help to forge a token. They change when the key at index 0 changes, so
  nothing may be stored that has to be compared later. Today it decides whose takes count when a match finds too many
  people. A match keeps that hash until it is deleted, so that the worker can choose the same people.
- `tastebuds.anon-session.ephemeral-signing-key=true` gives a random key per start. Use it for local development and
  tests only: tokens stop working on restart and are not shared between replicas.

## Rotation
Rotation takes three deploys. During a rolling deploy old and new replicas serve at the same time. No replica may
receive a token signed with a key it does not know, because a 401 makes the client drop its session.

1. Add the new key at index 1. It verifies only. Deploy to every `api` replica.
2. Move the new key to index 0 and the old key to index 1. Deploy.
3. Wait until the step 2 rollout has finished on every `api` replica, then wait one token lifetime and one hour more
   (a margin for old pods that are still shutting down). Then remove the old key. Deploy.

The token lifetime is `tastebuds.anon-session.ttl` (environment variable `TASTEBUDS_ANONSESSION_TTL`): 30 days by
default, from 1 hour to 90 days. Replicas of the old release sign with the old key until the step 2 rollout ends, and
each token keeps the lifetime that was set when it was issued. If the lifetime changed while the old key signed, wait
for the longest value.

## Leaked key
Take the leaked key out of service at once, but always deploy a valid key list:

1. Write the key list again without the leaked key. Move the remaining keys down so that the indices run 0, 1, 2, ...
   with no gap. If no key remains, put a new key at index 0.
2. Deploy to every `api` replica.

Deleting only the variables of the leaked key works only when it has the highest index and another key remains. In
every other case the list has a gap or no key: the new `api` pods fail at startup and the rollout stops (the Helm
chart rolls out with `maxUnavailable: 0`). The old pods keep serving with the list they started with: they accept the
leaked key, and if it is at index 0 they also sign new tokens with it. The chart reads every key from one Secret, so
an old pod that restarts after the Secret was edited reads the broken list and fails at startup too.

Every session signed with the leaked key ends, and clients create new ones. During the rollout, old pods reject tokens
signed with a key that only the new pods know, and new pods reject tokens signed with the leaked key. A client that
gets a 401 creates a new session, so a client can lose its session more than once during the rollout.

## Limits
- No revocation before Phase 4: a stolen token works until it expires.
- No renewal.
- Per-session budgets are later work (docs/PLAN.md §5.6).
