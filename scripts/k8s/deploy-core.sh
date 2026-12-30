#!/usr/bin/env bash
# Builds core and installs it into the local cluster, together with Grafana LGTM for its logs, traces and metrics.
# Run it again after a code change. See docs/deploy/LOCAL_CLUSTER.md.
set -euo pipefail

# shellcheck source=scripts/k8s/env.sh
source "$(dirname "$0")/env.sh"
require_docker
step() { echo "==> $*" >&2; }

if ! kube get namespace "$NAMESPACE" >/dev/null 2>&1; then
  echo "error: the cluster is not there or not running. Run scripts/k8s/cluster-up.sh first." >&2
  exit 1
fi

step "LGTM (the first image pull is about 1 GB)"
kube apply -f "$root/deploy/k8s/local/lgtm.yaml" >&2
if ! kube -n observability rollout status deployment/lgtm --timeout=1260s >&2; then
  show_state observability
  echo "error: LGTM was not ready in 1260 s. If its pod is still pulling the image, wait until it is Running (source scripts/k8s/env.sh; kube -n observability get pods), then run scripts/k8s/deploy-core.sh again." >&2
  exit 1
fi

step "Image of core"
"$root/gradlew" -p "$root" :services:core:bootJar >&2
jars=("$root"/services/core/build/libs/core-*.jar)
if [[ ! -f "${jars[0]}" ]]; then
  echo "error: no jar in services/core/build/libs" >&2
  exit 1
fi
if (( ${#jars[@]} > 1 )); then
  echo "error: more than one jar, delete the old ones:" >&2
  printf '%s\n' "${jars[@]}" >&2
  exit 1
fi
# The tag follows the content, so that the pods are replaced after a change of the code and only then.
hash="$(cat "${jars[0]}" "$root/services/core/Dockerfile" \
  | if command -v sha256sum >/dev/null; then sha256sum; else shasum -a 256; fi | cut -c 1-12)"
image="tastebuds-core:local-$hash"
docker build -t "$image" "$root/services/core" >&2
k3d image import "$image" --cluster "$CLUSTER_NAME" >&2

step "Signing key for anonymous sessions"
# A pipe of the builtin printf and `create`: see create_login_secret in cluster-up.sh.
if ! kube -n "$NAMESPACE" get secret tastebuds-anon-session >/dev/null 2>&1; then
  key="$(openssl rand -base64 32)"
  printf '%s\n' \
    'apiVersion: v1' \
    'kind: Secret' \
    'metadata:' \
    '  name: tastebuds-anon-session' \
    '  labels:' \
    '    app.kubernetes.io/part-of: tastebuds' \
    'type: Opaque' \
    'stringData:' \
    '  TASTEBUDS_ANONSESSION_SIGNINGKEYS_0_ID: "local1"' \
    "  TASTEBUDS_ANONSESSION_SIGNINGKEYS_0_SECRET: \"$key\"" \
    | kube -n "$NAMESPACE" create -f - >&2
fi

step "Key of the language model"
# Not a real one: the made-up model of the cluster takes any (docs/deploy/LOCAL_CLUSTER.md).
if ! kube -n "$NAMESPACE" get secret tastebuds-anthropic >/dev/null 2>&1; then
  kube -n "$NAMESPACE" create secret generic tastebuds-anthropic --from-literal=TASTEBUDS_ANTHROPIC_APIKEY=made-up >&2
fi

step "Release tastebuds-core with image $image"
if ! install_core "${image#*:}" >&2; then
  show_state "$NAMESPACE"
  echo "error: the release failed." >&2
  echo "Migration logs: source scripts/k8s/env.sh; kube -n $NAMESPACE logs job/tastebuds-core-migrate" >&2
  echo "If Helm says another operation (install/upgrade/rollback) is in progress, see 'Recover a stuck release' in docs/deploy/LOCAL_CLUSTER.md." >&2
  exit 1
fi

echo "Core is running with image $image."
echo "Check it: scripts/k8s/smoke.sh. Open it: scripts/k8s/port-forward.sh"
