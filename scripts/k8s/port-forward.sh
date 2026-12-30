#!/usr/bin/env bash
# Makes the API and Grafana of the local cluster reachable from this machine until you press Ctrl-C.
set -euo pipefail

# shellcheck source=scripts/k8s/env.sh
source "$(dirname "$0")/env.sh"

work="$(mktemp -d)"
# `kube` is a function, so a background call is a shell with kubectl below it. With job control each of them is a process
# group, and the whole group can be stopped.
set -m
pids=()
cleanup() {
  local pid
  exec 2>/dev/null   # bash reports every job that it stops
  for pid in ${pids[@]+"${pids[@]}"}; do kill -- "-$pid" || true; done
  wait || true
  rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

# Waits a second, and gives up when one of the forwards has ended. kubectl has said why.
watch_forwards() {
  local pid
  sleep 1
  for pid in "${pids[@]}"; do
    kill -0 "$pid" 2>/dev/null || { echo "error: a port-forward has ended" >&2; exit 1; }
  done
}

# Only on 127.0.0.1: Grafana lets everybody in as admin.
kube -n "$NAMESPACE" port-forward --address 127.0.0.1 svc/tastebuds-core-api 18080:80 > "$work/api" & pids+=("$!")
kube -n observability port-forward --address 127.0.0.1 deploy/lgtm 13000:3000 > "$work/grafana" & pids+=("$!")

until [[ -s "$work/api" && -s "$work/grafana" ]]; do watch_forwards; done
echo "API: http://127.0.0.1:18080/v1/meta"
echo "Grafana: http://127.0.0.1:13000"
while true; do watch_forwards; done
