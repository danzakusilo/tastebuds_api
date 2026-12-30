#!/usr/bin/env bash
# Deletes the local cluster with its database, passwords and kubeconfig. Keeps the downloaded tools in .tools/.
set -euo pipefail

# shellcheck source=scripts/k8s/env.sh
source "$(dirname "$0")/env.sh"
require_docker

if k3d cluster get "$CLUSTER_NAME" >/dev/null 2>&1; then
  k3d cluster delete "$CLUSTER_NAME" >&2
else
  echo "No cluster $CLUSTER_NAME to delete." >&2
fi
rm -f "$KUBECONFIG"
