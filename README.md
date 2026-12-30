# Tastebuds API

Find new media through people who share your *vibe*, across film, TV, anime, games, books, music and podcasts.
Tastebuds matches users on **why** they love things, and links works across media
(*"this book reads like this Chopin nocturne sounds"*).

This is the backend: an open-source, production-minded Kotlin/Spring system built with an emphasis on
observability, security, scalability and transparent agentic development.

> Status: **Phases 1 and 2 in progress** (platform, anonymous access, media search). See the [plan](docs/PLAN.md) for architecture, roadmap and decisions.

## Highlights
- **Modular monolith** (Spring Modulith, boundaries verified in CI) shipped as one image running `api` / `worker` roles
- **Vibe engine** (in progress): media-agnostic vibe dimensions, explainable matches, and a language model that reads why somebody loves
  something, with a hard limit on what it can cost ([how it works](docs/matching/README.md#what-somebody-wrote))
- **LLM-ready observability**: one schema-stable *wide event* per request, correlated with OpenTelemetry traces,
  exported over OTLP (Grafana LGTM locally); digests for analytics and incident work
- **Security**: ASVS 5.0 L2 target, deny-by-default, hardened headers, supply-chain scanning ([SECURITY.md](SECURITY.md))
- **Agentic workflow**: Opus plans → Sonnet implements → Opus reviews, with tool-enforced task scope
  ([workflow](docs/agentic/WORKFLOW.md))

## Stack
Kotlin 2.3 · Java 21 (virtual threads) · Spring Boot 4.1 · Spring Security / Authorization Server · PostgreSQL 17 + pgvector ·
jOOQ · Flyway · Kafka · Redis · OpenTelemetry · Grafana LGTM · Testcontainers · Kubernetes (k3d / k3s) · GitHub Actions

## Run it
Requirements: JDK 21, Docker.

```bash
./gradlew check                                        # full quality gate
docker compose -f deploy/compose/compose.yaml up -d    # optional: Grafana on http://localhost:3000
./gradlew :services:core:bootTestRun                   # core API on :8080 (Postgres, Redis and Kafka via Testcontainers)
curl localhost:8080/v1/meta
token=$(curl -s -X POST localhost:8080/v1/sessions/anonymous | jq -r .token)
curl -H "Authorization: Bearer $token" 'localhost:8080/v1/media/search?q=dune'
```
Add `--args='--tastebuds.made-up-people=true'` to `bootTestRun` to try matches with made-up people
([how matching works](docs/matching/README.md)).

Without a key for the language model nobody reads the texts, and matches with one say `SKIPPED`. With `TASTEBUDS_ANTHROPIC_APIKEY` set,
they are sent to Anthropic, which costs money ([how much](docs/matching/README.md#what-it-costs-and-what-stops-it)).

The database starts with a few thousand well-known works ([starter catalogue](services/core/src/main/resources/catalog/starter/README.md)).
For more, the search asks Wikidata, Open Library, MusicBrainz and AniList. Wikimedia allows only 10 requests a minute (about three
new searches) until the name we send has contact details. Then set both
`TASTEBUDS_CATALOG_USERAGENT="media-catalog/1.0 (you@example.org)"` and `TASTEBUDS_CATALOG_WIKIDATAREQUESTSPERMINUTE=200`.

The web page of `tastebuds_app` may call this API when it runs on http://localhost:8090 or http://localhost:8091.

Then open Grafana → Explore → Tempo/Loki and search for service `tastebuds-core`.

### Posters
Films, series and games show an icon until you give the worker keys for two services that have pictures. Both are free for projects
that earn no money.

- **TMDB** (films and series): make an account at [themoviedb.org](https://www.themoviedb.org), ask for a key under Settings → API, and take
  the long *API Read Access Token*, not the short *API Key*.
- **IGDB** (games): it belongs to Twitch. Register an app of the type "Confidential" in the
  [Twitch console](https://dev.twitch.tv/console/apps) ([their steps](https://api-docs.igdb.com/#account-creation)).

```bash
read -rs TASTEBUDS_TMDB_ACCESSTOKEN      # paste it; this way it doesn't get into the history of the shell
read -r  TASTEBUDS_IGDB_CLIENTID
read -rs TASTEBUDS_IGDB_CLIENTSECRET
export TASTEBUDS_TMDB_ACCESSTOKEN TASTEBUDS_IGDB_CLIENTID TASTEBUDS_IGDB_CLIENTSECRET
./gradlew :services:core:bootTestRun
```
One of the two is enough to start with. The pictures of the starter catalogue are there after about three minutes, the best
known works first. We use only pictures, and send only ids that Wikidata lists. **TMDB wants to be named with its logo in an app that shows its
posters,** and the app doesn't do that yet, so don't use a key where the public can see it.

### Run on Kubernetes (k3d)
Requirements: Docker, JDK 21, jq, and about 6 GB of free memory. This runs the Helm chart with Postgres, Redis, Kafka and Grafana
in a local cluster and doesn't touch your own kubeconfig. More in [Local Kubernetes cluster](docs/deploy/LOCAL_CLUSTER.md).

```bash
scripts/k8s/up.sh              # create the cluster and install core
scripts/k8s/smoke.sh           # check it: sessions, rate limit, wide events, traces
scripts/k8s/port-forward.sh    # API on http://127.0.0.1:18080, Grafana on http://127.0.0.1:13000
scripts/k8s/cluster-down.sh    # delete everything
```

## Repository map
| Path | What |
|---|---|
| `services/core` | Core API + worker (modular monolith) |
| `libs/observability` | Wide events, error fingerprints, OTLP log bridge |
| `build-logic` | Gradle convention plugins and quality gates |
| `deploy` | Helm chart (`deploy/helm`), local k3d cluster (`deploy/k3d`, `deploy/k8s/local`), compose for local observability |
| `scripts/catalog` | Makes the starter catalogue from Wikidata |
| `docs` | [Plan](docs/PLAN.md), [tasks](docs/tasks), [backlog](docs/backlog), [wide event schema](docs/observability/WIDE_EVENT_SCHEMA.md), [database roles](docs/deploy/DATABASE.md) |
| `.claude` | Agent roles, the `/task` workflow, scope-guard hook ([how agents work here](docs/agentic/WORKFLOW.md)) |

## License
Apache License 2.0, see [LICENSE](LICENSE). The data of the starter catalogue comes from Wikidata and is
[CC0](https://creativecommons.org/publicdomain/zero/1.0/).
