# Plans

A change of more than a few files starts as a one-page plan in this folder: `NNN-short-slug.md`, created from
[TEMPLATE.md](TEMPLATE.md). See [docs/agentic/WORKFLOW.md](../agentic/WORKFLOW.md).

Tasks 001–016 were written for an earlier workflow and are much longer. One that is still READY counts as a plan that was
agreed: its goal, decisions, allowed paths and acceptance criteria are fixed, and its design notes are advice. Where it
has no "Decisions" section, the design notes hold the decisions, and they are fixed too.

| ID | Title | Phase | Status |
|----|-------|-------|--------|
| [001](001-rate-limiting.md) | Cost-weighted rate limiting per client IP (Redis + Bucket4j; revised 2026-11-20, depends on 003–005) | 1 | DONE |
| [002](002-db-and-wide-event-hardening.md) | Harden DB wiring (pgvector search path, Flyway connection, non-superuser tests) and fail-safe wide events | 0 | DONE |
| [003](003-error-responses-and-body-limit.md) | problem+json for security errors, request body cap, truthful security docs, LICENSE | 0 | DONE |
| [004](004-forwarded-headers.md) | Trust forwarded headers only from internal proxies (depends on 003) | 0 | DONE |
| [005](005-build-and-scope-guard-hardening.md) | Build info without time, dependency locking, fail-closed scope guard | 0 | DONE |
| [006](006-anon-session-tokens.md) | Anonymous sessions: signed bearer tokens, `POST /v1/sessions/anonymous`, authentication | 1 | DONE |
| [007](007-rate-limit-per-anon-session.md) | Rate-limit bucket per anonymous session, in addition to the IP bucket (depends on 006) | 1 | DONE |
| [008](008-migrate-command-and-db-roles.md) | `migrate` command (Flyway as a separate process with the non-superuser schema owner), test roles mirror production, DB role docs | 1 | DONE |
| [009](009-helm-chart-core.md) | Helm chart for core: api/worker Deployments, migration Job hook, restricted pod security, `scripts/k8s/lint.sh` in CI (depends on 008) | 1 | DONE |
| [010](010-local-k3d-cluster.md) | Local k3d cluster: pinned tools, CloudNativePG with roles and pgvector, Redis (depends on 008, 009) | 1 | DONE |
| [011](011-deploy-core-local-smoke.md) | Deploy core to k3d with in-cluster LGTM; exit-criterion smoke test (depends on 009, 010) | 1 | DONE |
| [012](012-rate-limit-contention-fail-closed.md) | Cap parallel calls per bucket: in-flight cap per key + Bucket4j retry cap, contention gets 429 instead of failing open; fail-open tests name the failure (audit B1, D3) | 1 | DONE |
| [013](013-docs-audit-fixes.md) | Documentation fixes from the spec audit (C1–C11): leaked keys and rotation, DNS lookups in forwarded headers, DB default privileges, error gaps | 1 | DONE |
| [014](014-tests-name-the-reason.md) | Tests name the reason: least-privilege SQLSTATE 42501, V2 default privileges, controllers only in the api role (audit D1, D2, D4) | 1 | DONE |
| [015](015-agentic-scripts-hardening.md) | Agentic scope scripts: fail-closed hook (EXIT trap, path checks, stale active-task hint), review-log text that cannot change spec structure, tested git listings | 1 | DONE |
| [016](016-ci-and-test-hygiene.md) | Pin GitHub Actions to commits, Boot security test starter so `@WithMockUser` works, un-ignore `docs/build/` | 1 | DONE |
| [017](017-catalog-search.md) | Someone can search for films, books, music, games and more | 2 | DONE |
| [018](018-posters.md) | Films, series and games have their posters | 2 | PLANNED |
| [019](019-takes.md) | Someone without an account can save what they love about an item | 2 | DONE |
| [020](020-starter-catalog.md) | Well-known works are there before anyone searches | 2 | DONE |
| [021](021-quick-match.md) | "Find my people" gives real picks | 3 | HANDOFF |
| [022](022-reading-notes.md) | The picks take into account what someone wrote | 3 | HANDOFF |
| [023](023-check-the-axes.md) | One can check whether the 16 axes say how a work feels | 3 | HANDOFF |
| [024](024-who-may-do-what.md) | Threat model, and a test that asks every endpoint whose data it hands out | 1 | DONE |
| [025](025-limits-and-traces.md) | Limits hold for people with many addresses, and traces don't say what someone loves | 1 | DONE |
| [026](026-scan-from-outside.md) | CI starts the real service and scans it from outside | 1 | HANDOFF |
