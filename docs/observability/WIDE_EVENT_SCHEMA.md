# Wide event schema

One `wide_event` log record per unit of work (HTTP request, job, Kafka message). It is the primary
input for dashboards, alerts and the LLM digests (docs/PLAN.md §7), so **field names are an API**: add freely, rename
never (deprecate, then remove after 90 days, which is the digest retention).

## Transport
- Logger `wide_event`, message `wide_event`, fields as SLF4J key-value pairs.
- Console: ECS JSON. Dotted keys become nested objects (`http.route` → `{"http":{"route":...}}`).
- OTLP → Loki: attributes with dots replaced by underscores (`http_route`), queryable as structured metadata:
  `{service_name="tastebuds-core"} |= "wide_event" | http_response_status_code >= 500`
- Correlation: `traceId`/`spanId` (MDC, console) and `trace_id` (OTLP) link to the trace in Tempo.
- Level: `ERROR` when `outcome=error`, else `INFO`.

## Rules
- Keys: lowercase, dot-separated namespaces, `snake_case` segments (`^[a-z][a-z0-9_]*(\.[a-z0-9_]+)*$`). Invalid keys are dropped (never thrown) and counted in `wide_event.invalid_keys`.
- Values: scalars only (string ≤ 256 chars, number, boolean, enum → lowercase name). Others become `unsupported:<Type>`.
- No PII or secrets. Keys containing `password`, `passwd`, `secret`, `token`, `authorization`, `cookie`, `api_key`,
  `apikey`, `email`, `phone`, `ssn` are force-redacted (substring match: false positives are preferred over leaks). The
  only exemptions are the exact keys `llm.tokens_in` and `llm.tokens_out`; add new ones in `Redaction.kt` deliberately.
  No raw user input; no exception messages.
- Low cardinality: route templates, not paths; IDs only when needed for investigation, and then opaque ones.
- HTTP fields follow OpenTelemetry semantic conventions.

## Fields

### Common
| Field | Type | Source | Description |
|---|---|---|---|
| `work.kind` | string | lib | `http`, `job`, `message` |
| `outcome` | string | lib / handler | `success`, `client_error`, `error`; handlers may set others (e.g. `degraded`) |
| `duration_ms` | long | lib | Wall time of the unit of work |
| `error.class` | string | lib / advice | Exception class name |
| `error.fingerprint` | string | lib / advice | 12-hex hash of the root-cause type + top app frames; groups "the same bug" |
| `app.role` | string | core | `api`, `worker`, `all` |
| `wide_event.invalid_keys` | long | lib | Number of `put`/`increment` calls dropped for an invalid key (absent when 0) |

### HTTP (`work.kind = http`)
| Field | Type | Description |
|---|---|---|
| `http.request.method` | string | `GET`, `POST`, … |
| `http.route` | string | Matched route template (`/v1/media/{id}`), or `UNMATCHED` |
| `http.response.status_code` | int | Final status (500 if an exception escaped) |
| `http.request.body_too_large` | boolean | `true` when the request was rejected with 413 (absent otherwise) |

### Auth
| Field | Type | Description |
|---|---|---|
| `auth.failure` | string | `unauthenticated` (401 from the entry point), `access_denied` (403 from the access-denied handler) or `invalid_token` (401: the bearer token is malformed, signed with an unknown key, forged or expired); absent otherwise |
| `auth.failure_reason` | string | Only with `invalid_token`: `malformed`, `unknown_key`, `bad_signature` or `expired` |
| `principal.tier` | string | `anon`: the request carries a valid anonymous session token. Absent without credentials (`user`, `admin` from Phase 4) |

Never the token, the session id or a key id.

### Rate limiting (`/v1/**` only)
| Field | Type | Description |
|---|---|---|
| `rate_limit.outcome` | string | `allowed`, `rejected` (429; `rate_limit.reject_reason` says why) or `unavailable` (Redis unreachable or too slow; the request went through) |
| `rate_limit.cost` | long | Tokens this request costs |
| `rate_limit.remaining` | long | Tokens left after this request in the bucket that decided: the smallest of its buckets when allowed, the rejecting bucket when rejected; absent when `unavailable` or when `reject_reason` is `contention` |
| `rate_limit.rule` | string | Matching rule (`GET /v1/meta`, `* /v1/...`) or `default`. Needed because `http.route` is `UNMATCHED` on a 429 |
| `rate_limit.key_type` | string | `ip4`, `ip6` (counted by the /64 and by the /48 around it) or `invalid` (unparsable address, one shared bucket) |
| `rate_limit.limited_by` | string | Only when `rejected`: `session` (the anonymous session's bucket), `ip` (the client address bucket), `ip_network` (all addresses of the same IPv6 /48 together), `ip_day` (the client address has sent as many requests of this rule as it may in a day) or `ip_network_day` (the same for the /48) |
| `rate_limit.reject_reason` | string | Only when `rejected`: `tokens` (the bucket had fewer tokens than the cost) or `contention` (too many parallel requests on one bucket: 16 already in flight on this pod, or 32 lost compare-and-swap attempts; `Retry-After: 1`, the contended bucket was not charged) |

Never the client address, the session id or the bucket key (personal data).

### Catalog (`GET /v1/media/search`)
| Field | Type | Description |
|---|---|---|
| `catalog.results` | int | Items in the page. 0 also when nothing is there yet but a source is still being asked. Absent when the search was refused, or when we have nothing, a source is missing and none is being asked any more (429 or 503) |
| `catalog.waited` | bool | On the first page: whether the search waited for the sources. `false` when we already know a well-known work with exactly this title, in any language. The sources are asked all the same, and only the spans say what became of that |
| `catalog.source.<name>` | string | What became of asking `wikidata`, `anilist`, `open_library` or `musicbrainz`: `answered`; `remembered` (it answered the same search within a day, so it wasn't asked); `busy` (our own limit for it is used up; it is asked again for a few seconds after the search); `over_limit` (this session, address or IPv6 /48 has sent as many searches on to the sources as it may in a minute); `over_daily_limit` (the same for the address or the /48 and 24 hours); `paused` (it refused or failed a moment ago, for this search or for others); `refused` (429 or 503); `failed`; `too_late` (it needed longer than `tastebuds.catalog.sources-timeout`; its answer is stored for the next search; also when the same search was already asking and is still at it). For MusicBrainz it says what became of the first of its two requests. Absent when the search didn't wait for the answer, for a source that doesn't have the kind or can't search for this text, and on every page after the first |
| `catalog.failure.<name>` | string | With `refused` and `failed`: why, as one of our own short texts (`answered with status 500`, `reported cirrussearch-too-busy-error`) or the type of the exception |

Never the text of the search. Each request to a source is also a span `catalog.source` with the attributes `catalog.source`
and `catalog.outcome` (and a timer of the same name). It has no address, because the address contains the text.

### Spans of HTTP requests
A span has the route in `uri` (`/v1/me/takes/{mediaId}`), never the path or the query: they hold ids and search words, which
tell what somebody likes. `ObservabilityAutoConfiguration` removes `http.url` for that. This holds for the requests that we
receive. The media sources are asked without Spring's HTTP clients, so these requests have no such span. Whoever uses one
of those clients has to check its spans first: when a call fails, the message of the error quotes its address.

### Matching (`POST /v1/matches/quick`)
| Field | Type | Description |
|---|---|---|
| `matching.algo_version` | string | The version of the rules and that of the word table that made the picks, e.g. `quick-2/2-5f0c21aa`. Also stored with the match |
| `matching.status` | string | The first answer: `quick`, `refining` (texts will be read) or `skipped` (there are texts, but nobody can read them now) |
| `matching.favourites` | int | How many works the request names, 1 to 3 |
| `matching.candidates` | int | Works that could have become a pick |
| `matching.fallback` | boolean | `true` when no pick has people behind it |
| `matching.picks.<tier>` | int | Picks in the tier `safe`, `likely` or `possible` |

Absent when the request was refused. Never which works they are.

### Messages (`work.kind = message`)
One event for each try to work on a message from Kafka.

| Field | Type | Description |
|---|---|---|
| `kafka.topic` | string | `matching.recompute-requested`: the worker reads the texts on the favourites of a match and finds the picks again |
| `matching.refinement` | string | What became of the match: `refined`; `skipped` (no text could be read); `nothing_found` (no work feels like the text says); `too_late` (the picks were there, but nobody waited any more or the text was deleted); `nobody_waits` (the match was over, done or deleted before the message came). Absent after an error |
| `matching.algo_version` | string | As above, and the version of the rubric: `quick-2/2-3f0b2dfb/notes-1-2ef6e4a5`. Also `matching.candidates`, `matching.fallback` and `matching.picks.<tier>` as above, only when texts were read |
| `reading.<result>` | long | How many texts of this match had this result. After a call to the model: `read`, `unusable` (an answer that isn't what we asked for), `rejected` (it didn't accept the request), `refused` (a limit, the key or the payment), `failed` (no answer within a minute, or an error on its side), `slow` (the match stopped waiting; the call goes on, and its end is only in the ledger). Without a call: `known` (read before), `over_limit` (of the day or month), `paused` (after failures), `too_late`, `other_failed` (another match was reading it, without success), `no_key`. `deleted`: the text was deleted before or during the call |
| `llm.model` | string | The model, only when it was called. The same for the next fields |
| `llm.calls` | int | Calls for this match, 1 to 3 |
| `llm.tokens_in`, `llm.tokens_out` | long | As the model counts them, 0 for a call whose tokens nobody knows |
| `llm.cost_usd` | double | What these calls have cost, with the highest possible price for those that nobody knows |
| `llm.month_cost_usd` | double | What the calendar month (UTC) has cost so far, with the highest price of the calls that are still running |

Never the text, what the model has answered, or which works they are. The ledger with every call is in Postgres
([how to read it](../matching/README.md#what-it-costs-and-what-stops-it)).

### Jobs (`work.kind = job`)
| Field | Type | Description |
|---|---|---|
| `job.name` | string | `migrate`: the Flyway migration command (docs/deploy/DATABASE.md). `delete_ended_takes`: the worker deletes the takes of ended sessions, every hour. `delete_ended_matches`: the same for their matches. `compute_vibes`: the worker computes how new and changed works feel; there is no event when it finds nothing to do. `fetch_covers`: the worker asks TMDB or IGDB for pictures, with one event for each of the two that had something to do. `delete_covers`: it deletes their pictures that we may no longer keep, because we have no key any more or couldn't renew them; no event when there are none |
| `flyway.migrations_executed` | int | Migrations applied by this run (0 when the schema was current); absent when the run failed |
| `flyway.schema_version` | string | Schema version after the run, e.g. `2`; absent when the run failed or no migration was ever applied |
| `takes.deleted` | long | Only with `delete_ended_takes`: how many takes this run deleted, 0 when no session had ended. When the run failed, those that it deleted before the failure; absent when it failed before it could delete any |
| `catalog.starter.works` | int | Works of the starter catalogue that this run added or updated (0 when it is the file that was loaded last); absent when the run failed |
| `matching.deleted` | long | The same for the matches, only with `delete_ended_matches` |
| `vibes.computed` | long | Only with `compute_vibes`: how many works this run computed |
| `catalog.source.tmdb`, `catalog.source.igdb` | string | Only with `fetch_covers`: how the last requests of this run went. `answered`; `refused` (429 or 503: it is left alone for as long as it says); `key_refused` (401 or 403: our key is wrong or blocked, **somebody has to replace it**; the next try is after 10 minutes); `failed` (no proper answer; the next try is after 5 minutes). The job itself has the outcome `success` in all these cases |
| `catalog.failure.tmdb`, `catalog.failure.igdb` | string | Without `answered`: why, as in [Catalog](#catalog-get-v1mediasearch) |
| `catalog.covers.answered` | long | Only with `fetch_covers`: how many works this run asked about until something went wrong, also those without a picture |
| `catalog.covers.deleted` | long | Only with `delete_covers`: how many pictures this run deleted |

The `migrate` command writes its event to the console only (no OTLP export); read it with `kubectl logs job/<release>-migrate`.
`<release>` is the chart fullname, as defined in the [chart README](../../deploy/helm/tastebuds-core/README.md).

### Reserved namespaces (to be filled by their modules)
`auth.*`, `principal.*`, `db.*`
(`db.query_count`), `import.*`.
