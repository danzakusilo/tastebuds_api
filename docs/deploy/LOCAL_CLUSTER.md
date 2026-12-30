# Local Kubernetes cluster

One command creates a small Kubernetes cluster in Docker with the Postgres and Redis that core needs. Use it to try the
Helm chart and the database roles as they are in production. For everyday work on the code, `bootTestRun` is enough.

```bash
scripts/k8s/cluster-up.sh     # create it, or resume it after a stop or a reboot; safe to run again at any time
scripts/k8s/cluster-down.sh   # delete it with all its data
```

You need Linux or macOS with Docker, git, curl and openssl. The cluster itself uses about 1 GB of memory; keep about
6 GB free when core and the observability stack run in it too. The scripts download k3d, kubectl and Helm in fixed
versions into `.tools/` (ignored by git) and check their SHA-256 first. The first run downloads about 600 MB in total.

A cluster that you leave running starts again together with Docker, for example after a reboot, and takes its 1 GB of
memory again. To stop it and keep the database until the next `cluster-up.sh`:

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

The namespace `tastebuds` enforces the `restricted` Pod Security Standard, so Kubernetes refuses a pod that asks for more
rights than it needs.

At the end `cluster-up.sh` checks in the database that the roles are as DATABASE.md describes them, and fails if not:
the owner, who can log in, no extra rights such as `SUPERUSER` or `CREATEDB`, and `tastebuds_app` in `app_rw` as the
only membership.

## Passwords

`cluster-up.sh` creates two random passwords once. It never prints them or writes them to a file.

| Secret | Keys | Used by |
|---|---|---|
| `tastebuds-db-migrator` | `username` (`migrator`), `password` | The migrate Job |
| `tastebuds-db-app` | `username` (`tastebuds_app`), `password` | The api and worker pods |

To get new passwords, delete the cluster and create it again. Deleting only a Secret doesn't work as a rotation.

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

- `cluster-down.sh` deletes the database, Redis, the passwords and `.tools/kubeconfig`. The tools in `.tools/` stay.
- Stopping the cluster or rebooting keeps the database.
- Redis loses its data on every restart.
- Deleting a `DatabaseRole` resource keeps the role in Postgres.

## When something goes wrong

- **A wait timed out.** The first image pull can be slow. It continues in the cluster; run `cluster-up.sh` again.
- **Port 6550 is in use.** Another program or cluster has it. Stop that one.
- **Pods are evicted or killed.** Give Docker more memory.
- **Helm says "another operation (install/upgrade/rollback) is in progress".** An earlier run was interrupted. Run
  `helm_local -n cnpg-system status cnpg`. For `pending-upgrade`, run `helm_local -n cnpg-system rollback cnpg` and then
  `cluster-up.sh`. For `pending-install`, start over.
- **Start over:** `cluster-down.sh`, then `cluster-up.sh`.

## Not for production

Redis without a password, a single Postgres instance without backups, and database connections that don't verify the
server's certificate are shortcuts for this cluster only.
