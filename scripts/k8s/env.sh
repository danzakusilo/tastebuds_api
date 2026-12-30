# shellcheck shell=bash
# Source it, never execute it. Pins every tool and every kubectl/helm call to the local cluster: the user's kubeconfig,
# current context and Helm configuration are never read or changed.

root="$(git -C "$(dirname "${BASH_SOURCE[0]}")" rev-parse --show-toplevel)" || return 1

# shellcheck disable=SC2034  # used by the scripts that source this file
CLUSTER_NAME=tastebuds
KUBE_CONTEXT=k3d-tastebuds
# shellcheck disable=SC2034
NAMESPACE=tastebuds

export KUBECONFIG="$root/.tools/kubeconfig"
# Defaults and aliases from ~/.kube/kuberc would apply to our kubectl calls too.
export KUBERC=off
# kubectl and Helm otherwise write their discovery cache to ~/.kube/cache, even with KUBECONFIG set.
export KUBECACHEDIR="$root/.tools/kube-cache"
# Any HELM_* variable of the user can send Helm elsewhere: HELM_KUBEAPISERVER even wins over --kube-context.
unset "${!HELM_@}"
export HELM_CONFIG_HOME="$root/.tools/helm/config"
export HELM_CACHE_HOME="$root/.tools/helm/cache"
export HELM_DATA_HOME="$root/.tools/helm/data"

tools_bin="$("$root/scripts/k8s/tools.sh")" || return 1
PATH="$tools_bin:$PATH"

kube() { kubectl --context "$KUBE_CONTEXT" "$@"; }
helm_local() { helm --kube-context "$KUBE_CONTEXT" "$@"; }

# install_core <image tag> [more arguments for Helm]: core with the normal settings of this cluster, whatever it has now.
# The migration Job may take 10 minutes, so Helm waits longer than that.
install_core() {
  local tag="$1"
  shift
  helm_local upgrade --install tastebuds-core "$root/deploy/helm/tastebuds-core" --namespace "$NAMESPACE" \
    -f "$root/deploy/k3d/tastebuds-core-values.yaml" --set "image.tag=$tag" --wait --timeout 12m "$@" || return
  # Helm doesn't wait for the old pods. A worker that is stopping still works on messages, with its old settings.
  retry 40 3 old_pods_are_gone || { echo "error: the old pods of core are still stopping" >&2; return 1; }
}
old_pods_are_gone() {
  local stopping
  stopping="$(kube -n "$NAMESPACE" get pods -l app.kubernetes.io/instance=tastebuds-core \
    -o jsonpath='{.items[?(@.metadata.deletionTimestamp)].metadata.name}')" && [[ -z "$stopping" ]]
}

# retry <attempts> <delay-seconds> <command...>
retry() {
  local attempts="$1" delay="$2" attempt=1 status
  shift 2
  while true; do
    status=0
    "$@" || status=$?
    if (( status == 0 || attempt >= attempts )); then return "$status"; fi
    attempt=$((attempt + 1))
    sleep "$delay"
  done
}

require_docker() {
  docker info >/dev/null 2>&1 || { echo "error: Docker is not running" >&2; exit 1; }
}

# show_state <namespace>: what the pods are doing, for a wait that failed.
show_state() {
  kube -n "$1" get pods -o wide >&2 || true
  kube -n "$1" get events --sort-by=.metadata.creationTimestamp 2>&1 | tail -n 20 >&2 || true
}
