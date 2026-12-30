# Local Kubernetes cluster

One command creates a small Kubernetes cluster in Docker with Postgres, Redis, Kafka and Grafana, and installs core with its Helm
chart. Use it to try the chart, the migration and the database roles as they are in production. For everyday work on the
code, `bootTestRun` is enough.

```bash
scripts/k8s/up.sh             # create everything, or resume and update it; safe to run again at any time
scripts/k8s/smoke.sh          # check that it works
scripts/security/scan.sh      # attack it with a security scanner
scripts/k8s/port-forward.sh   # open the API and Grafana on this machine
scripts/k8s/cluster-down.sh   # delete it with all its data
```

`up.sh` runs `cluster-up.sh` (the cluster with Postgres, Redis and Kafka) and then `deploy-core.sh` (Grafana and core).

You need Linux or macOS with Docker, git, curl, openssl and jq, and JDK 21 to build core. The whole stack uses about
3.5 GB of memory, of which Grafana LGTM takes 0.7 to 1.1 GB and the api and the worker 0.4 GB each. Keep about 6 GB free,
because the pods may use more under load. The scripts download k3d, kubectl and Helm in fixed versions into `.tools/`
(ignored by git) and check their SHA-256 first. The first run downloads about 1.6 GB in total.

A cluster that you leave running starts again together with Docker, for example after a reboot, and takes its memory
again. To stop it and keep the database until the next `up.sh`:

```bash
source scripts/k8s/env.sh && k3d cluster stop tastebuds
```

## What it creates

| Component | Namespace | Details |
|---|---|---|
| k3d cluster `tastebuds` | | One node with k3s v1.35.10. The API listens on 127.0.0.1:6550 only. No Traefik |
| CloudNativePG operator 1.30.2 | `cnpg-system` | Helm release `cnpg`; runs Postgres |
| Postgres `tastebuds-db` | `tastebuds` | 17.12 with pgvector 0.8.7 (a dated image build), one instance, database `tastebuds` owned by `migrator` |
| Roles `app_rw` and `tastebuds_app` | `tastebuds` | `DatabaseRole` resources; see [DATABASE.md](DATABASE.md) for what each role may do |
| Redis 8.10 | `tastebuds` | Service `redis`, port 6379. No password, nothing stored on disk, 64 MB of data at most |
| Strimzi operator 1.4.0 | `strimzi-system` | Helm release `strimzi`; runs Kafka |
| Kafka `tastebuds` | `tastebuds` | 4.4.0, one broker with 256 MB of heap, Service `tastebuds-kafka-bootstrap`, port 9092. No encryption, no login |
| Made-up language model | `tastebuds` | Service `made-up-model`: an nginx that gives every text the same answer, so nothing is sent out and nothing costs money |
| Grafana LGTM 0.41.0 | `observability` | Grafana, Loki, Tempo and a metrics store in one pod; core sends its telemetry there |
| Core | `tastebuds` | Helm release `tastebuds-core`: one api pod, one worker pod and the migration Job |

The namespaces `tastebuds` and `observability` enforce the `restricted` Pod Security Standard, so Kubernetes refuses a pod that asks for more rights than
it needs.

At the end `cluster-up.sh` checks in the database that the roles are as DATABASE.md describes them, and fails if not:
the owner, who can log in, no extra rights such as `SUPERUSER` or `CREATEDB`, and `tastebuds_app` in `app_rw` as the
only membership.

## Core in the cluster

`deploy-core.sh` builds the image, copies it into the cluster and runs `helm upgrade --install` with
`deploy/k3d/tastebuds-core-values.yaml`. The tag of the image comes from its content. So run the script again after a code
change: the pods are replaced when the code has changed, and stay when it hasn't. A newer base image alone changes nothing.

`port-forward.sh` opens the API on http://127.0.0.1:18080 and Grafana on http://127.0.0.1:13000 until you press Ctrl-C. It
stops with an error when one of the connections ends, for example because a deploy replaced the pod. In Grafana, go to Explore,
choose Loki or Tempo, and search for the service `tastebuds-core`.

`smoke.sh` checks the exit criterion of Phase 1. It prints `PASS` or `FAIL` with a reason, and stops at the first failure:

| Check | What it proves |
|---|---|
| `the newest version is rolled out` | The last deploy finished, so the other checks don't test old pods |
| `port-forward` | The api, the worker and Loki answer |
| `migration job succeeded` | Flyway ran as `migrator` before the pods started |
| `meta is served` | The api answers through its Service |
| `runtime role reaches the database and redis` | The api is healthy, and Postgres sees it connected as `tastebuds_app` only |
| `worker reaches the database` | The same for the worker |
| `anonymous session is issued` | The signing key arrives in the api |
| `media search reads the catalog` | A session may search, and `tastebuds_app` may read the tables that `migrator` made |
| `the session is rate-limited` | The limit per session refuses the requests above it |
| `wide events reach Loki` | Both an ordinary and a refused request leave a wide event |
| `a text travels through Kafka and changes the picks` | A match with a text goes from the api through Kafka to the worker, the (made-up) model reads it, and the picks change. After the take is deleted, the first picks are back. It adds two works for this and deletes them again |
| `the request trace is in Tempo` | The wide event leads to its trace |

It doesn't depend on the internet: its search is one that asks no outside source. It also doesn't cover the worker's
clean-up job for takes, which first runs 5 minutes after the start.

`scan.sh` is described in [SCAN.md](../security/SCAN.md). CI runs `up.sh`, `smoke.sh` and `scan.sh` in the workflow `scan`.

The rate limits differ from production. Every request comes from the same address here, so the limit per address is high
(600 a minute) and the limit per session low (20 a minute). With the usual values you couldn't tell which of the two
refused a request.

A search for real works asks Wikidata, Open Library, MusicBrainz and AniList. For more than about three new searches a
minute, Wikimedia wants to know whom to contact. Then add two settings to `extraEnv` in
`deploy/k3d/tastebuds-core-values.yaml`, and don't commit your address:

```yaml
  - name: TASTEBUDS_CATALOG_USERAGENT
    value: "media-catalog/1.0 (you@example.org)"
  - name: TASTEBUDS_CATALOG_WIKIDATAREQUESTSPERMINUTE   # never without contact details
    value: "200"
```

## Passwords and keys

The scripts create two random passwords and a signing key once. They never print them or write them to a file.

| Secret | Keys | Used by |
|---|---|---|
| `tastebuds-db-migrator` | `username` (`migrator`), `password` | The migrate Job |
| `tastebuds-db-app` | `username` (`tastebuds_app`), `password` | The api and worker pods |
| `tastebuds-anthropic` | `TASTEBUDS_ANTHROPIC_APIKEY` | The worker pod. Not a real key: `made-up` |
| `tastebuds-anon-session` | `TASTEBUDS_ANONSESSION_SIGNINGKEYS_0_ID` and `_SECRET` | The api pod, to sign anonymous sessions |

To get new passwords, delete the cluster and create it again. Deleting only a Secret doesn't work as a rotation.

## The real language model

**This costs money and sends what you write to Anthropic.** Replace the key, remove `TASTEBUDS_ANTHROPIC_URL` from `extraEnv` in
`deploy/k3d/tastebuds-core-values.yaml`, and deploy again:

```bash
source scripts/k8s/env.sh
read -rs key   # paste the key; it doesn't get into the history of the shell
kube -n tastebuds delete secret tastebuds-anthropic
printf '%s' "$key" | kube -n tastebuds create secret generic tastebuds-anthropic --from-file=TASTEBUDS_ANTHROPIC_APIKEY=/dev/stdin
scripts/k8s/deploy-core.sh
```

The limits are 2 dollars a day and 20 a month. For others, add `TASTEBUDS_READING_DOLLARSPERDAY` and `TASTEBUDS_READING_DOLLARSPERMONTH` to `extraEnv`.

## Messages that were put aside

When the worker fails three times on a message, or can't read it, it moves the message to the topic with `.dlq` behind its name.

```bash
scripts/k8s/dead-letters.sh show     # which ones, since when, and the class of the exception
scripts/k8s/dead-letters.sh repeat   # sends each of them once more
```

A repeated message about a match does nothing when the match is older than 25 seconds, because nobody waits for it any more.
`repeat` remembers what it has sent. If it breaks off in the middle, `show` still has everything.

## Posters

The cluster starts without keys for TMDB and IGDB, so films, series and games show an icon. With your own keys
([how to get them](../../README.md#posters)), create the Secrets first:

```bash
source scripts/k8s/env.sh
read -rs token    # the API Read Access Token of TMDB; it doesn't get into the history of the shell
printf '%s' "$token" | kube -n tastebuds create secret generic tastebuds-tmdb --from-file=TASTEBUDS_TMDB_ACCESSTOKEN=/dev/stdin
read -r id; read -rs secret    # of the app at Twitch, for IGDB
printf 'TASTEBUDS_IGDB_CLIENTID=%s\nTASTEBUDS_IGDB_CLIENTSECRET=%s\n' "$id" "$secret" \
  | kube -n tastebuds create secret generic tastebuds-igdb --from-env-file=/dev/stdin
```

Then add this to `deploy/k3d/tastebuds-core-values.yaml` and run `scripts/k8s/deploy-core.sh` again:

```yaml
tmdb:
  existingSecret: tastebuds-tmdb
igdb:
  existingSecret: tastebuds-igdb
```

The worker leaves an event `fetch_covers` in Loki. `catalog_source_tmdb` in it says `key_refused` when a key is wrong.

## Using kubectl, Helm and psql

In bash, from the repository root:

```bash
source scripts/k8s/env.sh
kube -n tastebuds get pods
helm_local list -A
kube -n tastebuds exec -it tastebuds-db-1 -c postgres -- psql tastebuds   # as the superuser
```

`kube` and `helm_local` are kubectl and Helm, tied to this cluster. Sourcing the file points `KUBECONFIG`,
`KUBECACHEDIR`, the `HELM_*_HOME` variables and `PATH` of that shell to `.tools/`, and removes every other `HELM_*`
variable from it. Your own `~/.kube` and Helm configuration are never read or changed.

## Newer pgvector

A newer Postgres image can bring a newer pgvector. The superuser owns that extension, so a migration can't update it.
After the image has changed, and before the next deploy, run:

```bash
kube -n tastebuds exec tastebuds-db-1 -c postgres -- psql -d tastebuds -c 'ALTER EXTENSION vector UPDATE'
```

## What is kept

- `cluster-down.sh` deletes everything in the cluster and `.tools/kubeconfig`. The tools in `.tools/` stay.
- Stopping the cluster or rebooting keeps the database.
- Redis loses its data on every restart. So does LGTM: logs, traces and changes to dashboards go with its pod.
- Every code change leaves an image `tastebuds-core:local-<hash>` in Docker. List them with
  `docker image ls tastebuds-core` and delete them with `docker image rm tastebuds-core:local-<hash>`.
- `helm_local -n tastebuds uninstall tastebuds-core` keeps the Job `tastebuds-core-migrate`. The next install replaces it,
  or delete it with `kube -n tastebuds delete job tastebuds-core-migrate`.
- Deleting a `DatabaseRole` resource keeps the role in Postgres.

## When something goes wrong

The commands need `source scripts/k8s/env.sh` first.

- **A wait timed out.** The first image pull can be slow. It continues in the cluster; run the same script again. For LGTM,
  first wait until its pod is `Running` (`kube -n observability get pods`).
- **The migration fails.** Its log says why: `kube -n tastebuds logs job/tastebuds-core-migrate`.
- **Port 6550 is in use.** Another program or cluster has it. Stop that one.
- **Pods are evicted or killed.** Give Docker more memory.
- **Start over:** `cluster-down.sh`, then `up.sh`.

### Recover a stuck release

Helm says "another operation (install/upgrade/rollback) is in progress" when an earlier run was killed. Ask for the status
with `helm_local -n tastebuds status tastebuds-core`, or `helm_local -n cnpg-system status cnpg` for the database operator.

- `failed` (also after Ctrl-C): run `up.sh` again.
- `pending-upgrade`: run `helm_local -n tastebuds rollback tastebuds-core`, or `helm_local -n cnpg-system rollback cnpg`,
  and then `up.sh`.
- `pending-install`: run `helm_local -n tastebuds uninstall tastebuds-core` and then `up.sh`. For `cnpg`, start over.

## Not for production

Redis without a password, Kafka without encryption or a login, a single Postgres instance without backups, database connections that don't verify the server's
certificate, and a Grafana where everybody is admin are shortcuts for this cluster only.
