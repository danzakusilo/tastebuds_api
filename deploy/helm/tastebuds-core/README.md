# tastebuds-core Helm chart

Deploys the core service (the `api` and `worker` roles of one image) and runs the `migrate` command as a Helm
pre-install/pre-upgrade Job.

| Resource | Purpose |
|---|---|
| Deployment `<release>-api` | HTTP API (role `api`), port 8080, actuator on 8081 |
| Deployment `<release>-worker` | Background work (role `worker`): deletes the takes and matches of ended sessions every hour, computes how works feel, and has a language model read what people write about their favourites. Rendered when `worker.enabled`; without it, what people wrote stays in the database, matches never find works by their feel, and nobody reads the texts |
| Service `<release>-api` | ClusterIP in front of the api pods only (actuator port is never exposed) |
| Job `<release>-migrate` | Runs Flyway as the schema owner before pods roll (hook, last run is kept until the next upgrade) |
| ServiceAccount `<release>` | Used by api and worker; no token is mounted, no RBAC objects |

In this README, `<release>` means the chart fullname. That is `fullnameOverride` if set; otherwise the release name
when it contains `tastebuds-core`; otherwise `<release name>-tastebuds-core`.

## Requirements

- Kubernetes 1.30 or newer (`lifecycle.preStop.sleep`).
- Postgres prepared as described in [docs/deploy/DATABASE.md](../../../docs/deploy/DATABASE.md).
- Redis (used by the api for rate limiting and for the request limits of the media sources; without it a search only finds
  what is stored).
- Kafka, without TLS or a login: the chart has no settings for them yet. Pods start without it, also when
  its name can't be resolved, and matches with a text then end as `SKIPPED`. The worker looks for Kafka every 10 seconds, creates the
  topics that it needs, and begins with the messages. Its other work doesn't wait for that.
- To have texts read, outgoing HTTPS from the worker pods to `api.anthropic.com`, and a key ([what it costs](../../../docs/matching/README.md#what-it-costs-and-what-stops-it)).
- Outgoing HTTPS from the api pods to `www.wikidata.org`, `openlibrary.org`, `musicbrainz.org` and `graphql.anilist.co`
  (media search). Set `TASTEBUDS_CATALOG_USERAGENT` through `extraEnv` to a name with contact details, for example
  `media-catalog/1.0 (https://example.org; admin@example.org)`. Then also set
  `TASTEBUDS_CATALOG_WIKIDATAREQUESTSPERMINUTE` to `200`. Without contact details Wikimedia allows 10 requests a minute,
  and one search takes three.
- To have posters of films and series, a free key of TMDB and outgoing HTTPS from the worker pods to `api.themoviedb.org`. To
  have covers of games, a free key of IGDB and HTTPS to `id.twitch.tv` and `api.igdb.com`
  ([how to get the keys](../../../README.md#posters)).
- An OTLP/HTTP endpoint.
- Ingress is not part of the chart.

## Secrets

The chart never creates Secrets. Create these before install:

| Value key | Type | Keys | Read by |
|---|---|---|---|
| `database.appSecret` | `kubernetes.io/basic-auth` | `username`, `password` | api and worker |
| `database.migratorSecret` | `kubernetes.io/basic-auth` | `username`, `password` | migration Job only |
| `anonSession.existingSecret` | `Opaque` | env names `TASTEBUDS_ANONSESSION_SIGNINGKEYS_<n>_ID` / `_SECRET` | api only |
| `anthropic.existingSecret` (optional) | `Opaque` | `TASTEBUDS_ANTHROPIC_APIKEY` | worker only |

Optional ones, which only the worker reads:

| Value key | Type | Keys |
|---|---|---|
| `tmdb.existingSecret` | `Opaque` | `TASTEBUDS_TMDB_ACCESSTOKEN` |
| `igdb.existingSecret` | `Opaque` | `TASTEBUDS_IGDB_CLIENTID`, `TASTEBUDS_IGDB_CLIENTSECRET` |

When you take one of them away, the worker deletes the pictures of that service within a minute or two, as its terms want. When you
want to stop using them, do that before you turn off the worker.

## Values

Required values have no default; `helm template` fails with `<key> is required` when one is missing.

| Key | Default | Meaning |
|---|---|---|
| `nameOverride`, `fullnameOverride` | `""` | Standard Helm name overrides |
| `image.repository` | `tastebuds-core` | Image repository |
| `image.tag` | `""` | Image tag; the chart `appVersion` when empty |
| `image.pullPolicy` | `IfNotPresent` | Image pull policy |
| `environment` | required | `TASTEBUDS_ENV`, for example `local`, `staging`, `prod` |
| `database.url` | required | JDBC URL |
| `database.appSecret` | required | Secret of the runtime login role |
| `database.migratorSecret` | required | Secret of the schema owner |
| `database.poolSize` | `10` | Connection pool size |
| `redis.host` | required | Redis host (api only) |
| `redis.port` | `6379` | Redis port |
| `kafka.bootstrapServers` | required | `host:port`, comma-separated |
| `anthropic.existingSecret` | `""` | Secret with the key of the language model (worker only). Without it, or without a worker, the api doesn't promise that texts are read, and matches with a text are `SKIPPED` at once |
| `anonSession.existingSecret` | required | Secret with the signing keys (api only) |
| `tmdb.existingSecret`, `igdb.existingSecret` | `""` | Secrets with the keys of the services that have pictures (worker only) |
| `otel.endpoint` | required | OTLP/HTTP base URL |
| `extraEnv` | `[]` | Extra non-secret env vars for api and worker, list of `{name, value}` |
| `api.replicas`, `api.resources` | `2`, 768Mi memory | Api Deployment |
| `worker.enabled`, `worker.replicas`, `worker.resources` | `true`, `1`, 768Mi memory | Worker Deployment |
| `migration.connectRetries` | `6` | Flyway connection attempts (backoff 1 s, 2 s, 4 s, ...) |
| `migration.activeDeadlineSeconds` | `600` | Job deadline |
| `migration.resources` | 512Mi memory | Job resources |
| `service.port` | `80` | Service port |
| `terminationGracePeriodSeconds` | `45` | Pod termination grace period |

There are no CPU limits on purpose (throttling); the memory limit equals the request.

## Upgrades

The migration Job runs before the new pods roll. During the rollout the previous release keeps serving against the
new schema, so every migration must be backward compatible; see
[docs/deploy/DATABASE.md](../../../docs/deploy/DATABASE.md).

## Rotating a Secret

Edit the Secret, then run `kubectl rollout restart deployment/<release>-api` (and `-worker` for the database Secret, or only `-worker` for the key of the language model).
A new key of TMDB or IGDB only needs a restart of the worker.
Signing keys follow [docs/security/ANON_SESSIONS.md](../../../docs/security/ANON_SESSIONS.md).

## Pod security

Every pod (api, worker, migration Job) meets the `restricted` Pod Security Standard: non-root user 65532, read-only
root filesystem (`/tmp` is an `emptyDir`), all capabilities dropped, no privilege escalation, `RuntimeDefault`
seccomp, no service-account token, no service links. Only the migration Job receives the schema owner's credentials.

## Checks

Run `scripts/k8s/lint.sh` from the repository root. It needs Docker, git and jq, and runs shellcheck, `helm lint`,
a required-values check, kubeconform, the chart unit tests (`tests/`) and a Trivy misconfiguration scan with pinned
tool images. CI runs the same script. `ci/ci-values.yaml` holds the values used by these checks.
