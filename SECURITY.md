# Security policy

## Reporting a vulnerability
Please **do not open a public issue**. Use GitHub's private vulnerability reporting
(Security tab → "Report a vulnerability"). You can expect an acknowledgement within 72 hours and a fix or
mitigation plan within 14 days for high-severity issues. Good-faith research is welcome; please avoid privacy
violations, data destruction and service degradation, and only test against your own local deployment.

## Scope
This repository (API, identity service, deployment manifests). Third-party services are out of scope.

## Security design
Who could attack what, what stops them and what doesn't yet: [docs/security/THREAT_MODEL.md](docs/security/THREAT_MODEL.md).
The control set targets OWASP ASVS 5.0 Level 2 and is described in [docs/PLAN.md §8](docs/PLAN.md#8-security).
Highlights already in place:
- Deny-by-default authorization, stateless API (no cookies, no CSRF surface), strict CORS allow-list
- Hardened headers (CSP `default-src 'none'`, HSTS preload, frame deny, no-referrer, nosniff)
- Forwarded headers honoured only from internal proxies (client IP and scheme behind the ingress), see [docs/security/FORWARDED_HEADERS.md](docs/security/FORWARDED_HEADERS.md)
- RFC 9457 problem+json for application errors, including 401/403 from Spring Security and 413 for oversized bodies; internals and stack traces never leave the server. Known gaps: CORS rejections; responses that Spring Boot's `/error` endpoint renders as its default JSON, for example the 400 (without `X-Content-Type-Options`) for requests the Spring Security firewall rejects, such as a `;`, `//` or an encoded `.` in the path; and errors raised by the servlet container before the application, such as oversized headers or an encoded `/` in the path (Tomcat's HTML error page)
- Raw `java.sql.Statement` use is banned by an ArchUnit test; queries use jOOQ or bound parameters by convention and review. Known gap: string-built SQL passed to `JdbcClient`/jOOQ plain-SQL APIs is not yet detected automatically (planned Semgrep rule)
- Least-privilege database roles: the app connects as a member of `app_rw` (data access in schema `core` only: no
  DDL, no access to the migration history); migrations run as the non-superuser schema owner `migrator` in a separate
  `migrate` process, and integration tests use the same roles. See [docs/deploy/DATABASE.md](docs/deploy/DATABASE.md)
- Actuator on a separate, non-public port with only health/info exposed
- Postgres statement timeout (5 s); request limits: headers 16 KB, any request body 1 MB (413 problem+json), form posts 1 MB
- Per-client rate limiting on `/v1/**`: cost-weighted token buckets in Redis, keyed by client IP (IPv6 by /64, and by /48 with four times the limit) and, for requests with a valid anonymous session token, also by session (both buckets must allow), checked before authentication; over the limit: 429 problem+json with `Retry-After`. Fails open while Redis is unavailable (unreachable, or no answer within `tastebuds.rate-limit.timeout`, 250 ms by default); parallel requests on one bucket beyond 16 in flight on one pod (also while Redis does not answer on an open connection), or after 32 lost compare-and-swap attempts, get 429 with `Retry-After: 1`; the calls in flight (at most 16 per bucket and pod) still fail open when Redis answers too slowly
- Anonymous sessions (`POST /v1/sessions/anonymous`): HMAC-SHA256-signed bearer tokens with a fixed lifetime (30 days by default), verified without server state; invalid or expired tokens get one uniform 401 problem+json. A session opens only endpoints whose rule allows it; unlisted paths need a signed-in account. Format and key rotation: [docs/security/ANON_SESSIONS.md](docs/security/ANON_SESSIONS.md)
- Media search (`GET /v1/media/search`, anonymous sessions only) asks public databases at fixed HTTPS addresses. They get
  the words of the search and a neutral client name, nothing about the person: no address, session or trace header. The
  words appear in no log, wide event, span or stored row; the memory of answered searches keeps a SHA-256 hash (short
  words could still be guessed from it). Answers are capped at 2 MB (Wikidata 6 MB) and treated as untrusted:
  redirects are not followed, texts are cut to size and lose invisible characters, cover addresses must be HTTPS, and only
  the source that described a work can correct it, no source can change what the starter catalogue says about its works, and
  nobody can merge two works. A session may send 20 searches a minute on
  to the sources and an address 40, at most 1,000 a day, and each source has a limit for the whole deployment, of which one address gets
  half, rounded up to whole searches (6 of 10 requests a minute for Wikidata, because a search needs 3). All of this is counted in
  Redis, which also keeps the hash of a running search for up to 40 seconds; without Redis no source is asked
- Posters and covers of games come from TMDB and IGDB. A worker asks them, with nothing but the ids that Wikidata lists, whose form is
  checked first. Their keys come from a Secret that only the worker reads, and appear in no address, log, wide event, span or error.
  We store only the address of the picture, and show one of TMDB for at most 180 days and one of IGDB for at most 30 unless it is renewed.
  Whether a worker runs makes no difference to that. The worker also deletes the old ones, and all of a service without a key
- Takes (`/v1/me/takes/{mediaId}`, anonymous sessions only) are private to the session that saved them. The owner comes only
  from the token, and a take of another session gets the same 404 as one that doesn't exist. What people write appears in no
  log, wide event, span or error answer. The worker deletes takes when their session has ended. So that nobody can fill
  the database, a session can have 500 takes, and an address can send 2,000 requests a day that save one (an IPv6 /48 8,000). The second
  limit is counted in Redis, whose key contains the address in plain form for up to a day (that of the other rate limits
  for a few minutes), and it fails open like them
- What people write about their favourites is read by a language model, but only when they ask for a match with it and an operator has
  set a key. The model gets the text as data, has no tools, and must answer with numbers, which are checked and cut to their range.
  Nothing it writes is shown, stored or logged, so a text can only change the picks of its own writer. Every call is counted before it
  is made, against limits for the day and the month that parallel workers can't exceed, and against limits for a session, an address and an IPv6 /48,
  which fail closed. The key is only in the worker. Kafka gets ids and no texts. What was understood is deleted with the text.
  See [docs/matching](docs/matching/README.md#what-somebody-wrote)
- A scan of the running service from outside: OWASP ZAP attacks every endpoint in a throwaway cluster in CI, see [docs/security/SCAN.md](docs/security/SCAN.md)
- Distroless non-root container image; Trivy, CodeQL, gitleaks and Renovate in CI
- Helm chart: every pod runs with the restricted Pod Security profile (non-root, read-only root filesystem, all
  capabilities dropped, `RuntimeDefault` seccomp, no service-account token, no service links); only the migration Job
  receives the schema owner's credentials, see [deploy/helm/tastebuds-core/README.md](deploy/helm/tastebuds-core/README.md)
- Telemetry redaction of sensitive fields at the source
