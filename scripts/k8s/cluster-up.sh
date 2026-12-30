#!/usr/bin/env bash
# Creates the local cluster with Postgres, Redis and Kafka, or resumes it, and checks the database roles.
# Safe to run again at any time. See docs/deploy/LOCAL_CLUSTER.md.
set -euo pipefail

# shellcheck source=scripts/k8s/env.sh
source "$(dirname "$0")/env.sh"
require_docker

manifests="$root/deploy/k8s/local"
step() { echo "==> $*" >&2; }

# not_ready <what> <seconds that the wait took>
not_ready() {
  echo "error: $1 was not ready in $2 s. Image pulls and start-up continue in the cluster; run scripts/k8s/cluster-up.sh again to keep waiting." >&2
  exit 1
}

# create_login_secret <secret> <database user>: a random password, once. The value goes through a pipe of the builtin
# printf, so it is never an argument of a process or a file (bash 3.2 writes heredocs to one). `create` and not
# `apply`, because `apply` keeps a readable copy of its input in an annotation.
create_login_secret() {
  if kube -n "$NAMESPACE" get secret "$1" >/dev/null 2>&1; then return; fi
  local password
  password="$(openssl rand -hex 32)"
  printf '%s\n' \
    'apiVersion: v1' \
    'kind: Secret' \
    'metadata:' \
    "  name: $1" \
    '  labels:' \
    '    app.kubernetes.io/part-of: tastebuds' \
    '    cnpg.io/reload: "true"' \
    'type: kubernetes.io/basic-auth' \
    'stringData:' \
    "  username: \"$2\"" \
    "  password: \"$password\"" \
    | kube -n "$NAMESPACE" create -f - >&2
}

# Sets `primary` to the pod to query. After a hard stop (power loss) the Cluster still says Ready from before, for the few
# seconds until its pod runs again, so only an answer from Postgres counts.
postgres_answers() {
  primary="$(kube -n "$NAMESPACE" get pod -l cnpg.io/cluster=tastebuds-db,cnpg.io/instanceRole=primary -o name)" \
    && [[ -n "$primary" ]] \
    && kube -n "$NAMESPACE" exec "$primary" -c postgres -- psql -d tastebuds -tAc 'select 1' >/dev/null
}

# check_database <name> <query> <expected output>
check_database() {
  local actual
  actual="$(kube -n "$NAMESPACE" exec "$primary" -c postgres -- psql -d tastebuds -tAc "$2")"
  if [[ "$actual" != "$3" ]]; then
    echo "error: database check '$1' failed: expected '$3', got '$actual'" >&2
    exit 1
  fi
  echo "    $1: $actual" >&2
}

step "k3d cluster $CLUSTER_NAME"
if k3d cluster get "$CLUSTER_NAME" >/dev/null 2>&1; then
  k3d cluster start "$CLUSTER_NAME" >&2
else
  k3d cluster create --config "$root/deploy/k3d/cluster.yaml" >&2
fi

step "Kubeconfig .tools/kubeconfig"
(umask 077 && k3d kubeconfig get "$CLUSTER_NAME" > "$KUBECONFIG.tmp")
mv "$KUBECONFIG.tmp" "$KUBECONFIG"
kube wait --for=condition=Ready node --all --timeout=180s >&2

step "Leftovers of a scan that was killed"
kube delete namespace security-scan --ignore-not-found --timeout=120s >&2
kube delete networkpolicy --all-namespaces --field-selector metadata.name=no-internet >&2

step "CloudNativePG operator"
helm_local upgrade --install cnpg cloudnative-pg --repo https://cloudnative-pg.github.io/charts --version 0.29.2 \
  --namespace cnpg-system --create-namespace --hide-notes --wait --timeout 5m >&2

step "Namespace $NAMESPACE"
kube apply -f "$manifests/namespaces.yaml" >&2

# The namespace refuses pods without the restricted settings, and the operator only writes them into its pods with this provider.
step "Strimzi operator (Kafka)"
helm_local upgrade --install strimzi oci://quay.io/strimzi-helm/strimzi-kafka-operator --version 1.4.0 \
  --namespace strimzi-system --create-namespace --hide-notes --wait --timeout 5m \
  --set "watchNamespaces={$NAMESPACE}" \
  --set 'extraEnvs[0].name=STRIMZI_POD_SECURITY_PROVIDER_CLASS,extraEnvs[0].value=restricted' >&2

step "Database passwords"
create_login_secret tastebuds-db-migrator migrator
create_login_secret tastebuds-db-app tastebuds_app

step "Postgres"
retry 12 5 kube apply -f "$manifests/postgres.yaml" >&2   # the operator's webhook answers a little after the operator is ready

step "Redis"
kube apply -f "$manifests/redis.yaml" >&2

step "Kafka and the made-up language model"
kube apply -f "$manifests/kafka.yaml" -f "$manifests/made-up-model.yaml" >&2

step "Waiting for Postgres, its roles, Redis, Kafka and the made-up model (the first image pull can take minutes)"
if ! kube -n "$NAMESPACE" wait --for=condition=Ready cluster/tastebuds-db --timeout=600s >&2; then
  show_state "$NAMESPACE"
  kube -n "$NAMESPACE" get cluster tastebuds-db >&2 || true
  not_ready "Postgres cluster tastebuds-db" 600
fi
if ! kube -n "$NAMESPACE" wait --for=jsonpath='{.status.applied}'=true \
  databaserole/app-rw databaserole/tastebuds-app --timeout=300s >&2; then
  show_state "$NAMESPACE"
  kube -n "$NAMESPACE" get databaserole app-rw tastebuds-app -o yaml >&2 || true
  not_ready "database roles" 300
fi
if ! kube -n "$NAMESPACE" rollout status deployment/redis --timeout=180s >&2; then
  show_state "$NAMESPACE"
  not_ready "Redis" 180
fi

if ! kube -n "$NAMESPACE" wait --for=condition=Ready kafka/tastebuds --timeout=600s >&2; then
  show_state "$NAMESPACE"
  not_ready "Kafka" 600
fi
if ! kube -n "$NAMESPACE" rollout status deployment/made-up-model --timeout=180s >&2; then
  show_state "$NAMESPACE"
  not_ready "the made-up model" 180
fi

step "Checking the database roles (docs/deploy/DATABASE.md)"
if ! retry 12 5 postgres_answers; then
  show_state "$NAMESPACE"
  not_ready "Postgres in tastebuds-db" 60
fi
check_database "database owner" \
  "select pg_get_userbyid(datdba) from pg_database where datname = 'tastebuds'" "migrator"
# Extra rights: superuser, CREATEDB, CREATEROLE, REPLICATION or BYPASSRLS.
check_database "roles" \
  "select string_agg(concat(rolname, ' login=', rolcanlogin, ' extra_rights=', rolsuper or rolcreatedb or rolcreaterole or rolreplication or rolbypassrls), ', ' order by rolname) from pg_roles where rolname in ('app_rw', 'migrator', 'tastebuds_app')" \
  "app_rw login=f extra_rights=f, migrator login=t extra_rights=f, tastebuds_app login=t extra_rights=f"
check_database "memberships" \
  "select string_agg(concat(member::regrole, ' in ', roleid::regrole), ', ' order by member::regrole::text, roleid::regrole::text) from pg_auth_members where member::regrole::text in ('app_rw', 'migrator', 'tastebuds_app') or roleid::regrole::text in ('app_rw', 'migrator', 'tastebuds_app')" \
  "tastebuds_app in app_rw"
check_database "pgvector extensions" \
  "select count(*) from pg_extension where extname = 'vector'" "1"

echo "Platform ready: Postgres tastebuds-db, Redis and Kafka in namespace $NAMESPACE."
echo "Use the cluster from bash: source $root/scripts/k8s/env.sh, then kube ... and helm_local ... (docs/deploy/LOCAL_CLUSTER.md)."
