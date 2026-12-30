#!/usr/bin/env bash
# Makes the API and Grafana of the local cluster reachable from this machine until you press Ctrl-C.
set -euo pipefail

# shellcheck source=scripts/k8s/env.sh
source "$(dirname "$0")/env.sh"

# `kube` is a function, so a background call is a shell with kubectl below it. With job control each of them is a process
# group, and the whole group can be stopped.
set -m
pids=()
stop_forwards() {
  local pid
  exec 2>/dev/null   # bash reports every job that it stops
  for pid in "${pids[@]}"; do kill -- "-$pid" || true; done
  wait || true
}
trap stop_forwards EXIT
trap 'exit 130' INT TERM

# Only on 127.0.0.1: Grafana lets everybody in as admin.
kube -n "$NAMESPACE" port-forward --address 127.0.0.1 svc/tastebuds-core-api 18080:80 >/dev/null & pids+=("$!")
kube -n observability port-forward --address 127.0.0.1 deploy/lgtm 13000:3000 >/dev/null & pids+=("$!")

echo "API: http://127.0.0.1:18080/v1/meta"
echo "Grafana: http://127.0.0.1:13000"
wait
