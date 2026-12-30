#!/usr/bin/env bash
# Attacks the api in the running local cluster from outside, with OWASP ZAP and an anonymous session, and fails on every
# finding that accepted-findings.json doesn't accept. Afterwards it removes what it has put into the cluster.
# See docs/security/SCAN.md.
set -euo pipefail

command -v jq >/dev/null || { echo "error: 'jq' is required but not installed" >&2; exit 1; }
# shellcheck source=scripts/k8s/env.sh
source "$(dirname "$0")/../k8s/env.sh"

security="$root/scripts/security"
manifests="$root/deploy/k8s/local"
report="$root/build/scan"
API=http://tastebuds-core-api.tastebuds.svc
step() { echo "==> $*" >&2; }
die() { echo "error: $*" >&2; exit 1; }
zap() { kube -n security-scan exec -i zap -- "$@"; }

if ! kube -n "$NAMESPACE" rollout status deployment/tastebuds-core-api --timeout=10s >/dev/null 2>&1; then
  die "core is not running in the local cluster. Run scripts/k8s/up.sh first."
fi
image="$(kube -n "$NAMESPACE" get deployment tastebuds-core-api -o jsonpath='{.spec.template.spec.containers[0].image}')"
primary="$(kube -n "$NAMESPACE" get pod -l cnpg.io/cluster=tastebuds-db,cnpg.io/instanceRole=primary -o name)"
rm -rf "$report"
mkdir -p "$report"
work="$(mktemp -d)"

# One step of the clean-up. It prints a command that failed, so that somebody can repeat it.
undo() {
  "$@" >"$work/undo" 2>&1 && return
  cat "$work/undo" >&2
  touch "$work/incomplete"
  { echo "error: the clean-up is not complete. To repeat this step in bash, from the root of the repository:"
    echo "  source scripts/k8s/env.sh; $(printf '%q ' "$@")"; } >&2
}
undo_all() {
  undo kube delete namespace security-scan --ignore-not-found --timeout=120s
  undo kube delete networkpolicy --all-namespaces --field-selector metadata.name=no-internet
  undo kube -n "$NAMESPACE" exec "$primary" -c postgres -- \
    psql -d tastebuds -v ON_ERROR_STOP=1 -qc "$(cat "$security/remove.sql")"
  if [[ -n "$is_reconfigured" ]]; then
    # Helm refuses to upgrade a release while an upgrade that was killed still counts as running.
    if [[ "$(helm_local -n "$NAMESPACE" status tastebuds-core 2>&1)" == *"STATUS: pending-"* ]]; then
      undo helm_local -n "$NAMESPACE" rollback tastebuds-core
    fi
    undo install_core "${image##*:}" --timeout 5m
  fi
}
is_reconfigured=""
cleanup() {
  local status=$?
  trap '' HUP INT TERM PIPE
  set +e
  step "Undoing the settings of the scan. This takes about half a minute and can't be interrupted."
  # In a process group of its own: Ctrl+C reaches every program of this one, and Helm stops even when the script goes on.
  set -m
  undo_all </dev/null &
  wait $!
  if [[ -e "$work/incomplete" && $status == 0 ]]; then status=1; fi
  rm -rf "$work"
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM PIPE

step "Closing the way to the internet"
kube apply -f "$manifests/zap.yaml" >&2
for namespace in $(kube get namespaces -o jsonpath='{.items[*].metadata.name}'); do
  [[ "$namespace" == security-scan ]] || kube -n "$namespace" apply -f "$manifests/no-internet.yaml" >&2
done
kube -n security-scan wait --for=condition=Ready pod/zap --timeout=600s >&2 \
  || { show_state security-scan; die "ZAP didn't start in 600 s. If its image is still being downloaded, run this again later."; }
# Asks the api first, because an image without nc and curl would find everything closed. The address outside is not a name,
# because CoreDNS could still remember a name.
is_closed_for() {
  # shellcheck disable=SC2016  # the shell in the pod expands it
  kube "$@" -- sh -c 'reaches() { nc -z -w 3 "$1" 80 || curl -s -m 3 -o /dev/null "http://$1/"; }
    reaches tastebuds-core-api.tastebuds.svc && ! reaches 1.1.1.1' >/dev/null 2>&1
}
retry 10 3 is_closed_for -n "$NAMESPACE" exec deployment/redis \
  || die "the pods of the service can reach the internet, or not even the api"
retry 10 3 is_closed_for -n security-scan exec zap || die "ZAP can reach the internet, or not even the api"
# A policy doesn't end connections that are open already, and Grafana downloads its plugins for a minute after its start.
# Connections that leave the cluster have a translated source address. The command fails when there are none.
docker exec "k3d-$CLUSTER_NAME-server-0" conntrack -D --src-nat >/dev/null 2>&1 || true
docker exec "k3d-$CLUSTER_NAME-server-0" conntrack -L --src-nat >/dev/null || die "can't see the open connections of the cluster"

step "Settings for the scan: high rate limits, no media sources"
is_reconfigured=yes
install_core "${image##*:}" -f "$root/deploy/k3d/scan-values.yaml" --timeout 5m >&2 \
  || { show_state "$NAMESPACE"; die "core didn't start with the settings of the scan in 5 minutes"; }
api_pod="$(kube -n "$NAMESPACE" get pod -l app.kubernetes.io/instance=tastebuds-core,app.kubernetes.io/component=api \
  --sort-by=.metadata.creationTimestamp -o name | tail -n 1)"

step "Is every endpoint of the service in endpoints.json?"
kube -n "$NAMESPACE" logs "$api_pod" | grep '^{' \
  | jq -r 'select(.log.logger == "_org.springframework.web.servlet.HandlerMapping.Mappings") | .message' \
  | jq -Rnr --slurpfile listed "$security/endpoints.json" -f "$security/compare-endpoints.jq" >&2 \
  || die "endpoints.json doesn't match the endpoints of the service"

step "Two works for the takes"
cat "$security/remove.sql" "$security/seed.sql" \
  | kube -n "$NAMESPACE" exec -i "$primary" -c postgres -- psql -d tastebuds -v ON_ERROR_STOP=1 -q1 >&2

step "Headers of the answers"
session="$(zap curl -sS --max-time 10 -X POST "$API/v1/sessions/anonymous" | jq -r '.token')"
[[ "$session" == tba1.* ]] || die "the api gave no session"
# Holds the session token, so it only goes through pipes, never into a file or the arguments of a process.
requests="$(SESSION="$session" jq -c --arg api "$API" -f "$security/requests.jq" "$security/endpoints.json")"
while IFS= read -r request <&3; do
  field() { printf '%s' "$request" | jq -r "$1"; }
  field .curl | zap curl -sS --max-time 10 -o /dev/null -D - -K - \
    | jq -Rnc --arg method "$(field .method)" --arg path "$(field .path)" --arg expect "$(field .expect)" \
      -f "$security/missing-headers.jq" >> "$work/findings"
done 3< <(printf '%s\n' "$requests")

step "ZAP (a minute or two)"
printf '%s\n' "$requests" \
  | jq -s --slurpfile plan "$security/zap-plan.json" \
    'map(.zap) as $requests | $plan[0] | (.jobs[] | select(.type == "requestor")).requests = $requests' \
  | zap sh -c 'cat > /zap/wrk/plan.yaml'
started="$(date +%s)"
# Without -Xmx it takes a quarter of the memory of the machine, not of the container.
zap timeout 900 zap.sh -cmd -silent -Xmx1g -autorun /zap/wrk/plan.yaml >&2 || {
  if [[ $? == 124 ]]; then die "ZAP wasn't done after 15 minutes"; fi
  die "ZAP reported problems with the scan itself"
}
finished="$(date +%s)"
zap cat /zap/wrk/report.json > "$report/zap.json"
zap cat /zap/wrk/report.html > "$report/zap.html"
jq -c '.site[].alerts[] | . as $alert | .instances[]
  | {id: $alert.alertRef, risk: ($alert.riskdesc | split(" ")[0]), name: $alert.name, method,
     path: (.uri | sub("^https?://[^/]+"; "") | sub("[?].*"; ""))}' "$report/zap.json" >> "$work/findings"

step "Failures of the service during the scan"
restarts="$(kube -n "$NAMESPACE" get "$api_pod" -o jsonpath='{.status.containerStatuses[0].restartCount}')"
[[ "$restarts" == 0 ]] || die "the api restarted $restarts times during the scan"
# ZAP doesn't report an attack that ends in a 500. The api sends its counters every 30 s. Only 500 is a failure of ours: a
# search answers 503 when it needs the media sources, and those are switched off.
REQUESTS=http_server_requests_milliseconds_count
prometheus() {
  kube -n observability exec deployment/lgtm -- \
    curl -sS --max-time 10 -G http://localhost:9090/api/v1/query --data-urlencode "query=$1" | jq -ce '.data.result[]'
}
retry 30 3 prometheus "timestamp($REQUESTS{uri=\"/v1/meta\", status=\"200\"}) > $finished" >/dev/null \
  || die "the counters of the api didn't arrive in Prometheus"
# Without this, a scan whose attacks all stop at the login or a limit would pass. Nobody can call /error, so it has no count.
prometheus "sum by (method, uri) ($REQUESTS{status!=\"429\"} and timestamp($REQUESTS) > $finished)" \
  | jq -c --slurpfile listed "$security/endpoints.json" -s '
      . as $counts | $listed[0] | map(.endpoint) - ["ANY /error"] | unique[] | split(" ") as [$method, $path]
      | {$method, $path, count: ([$counts[] | select(.metric == {method: $method, uri: $path}) | .value[1] | tonumber] | add // 0)}
    ' > "$work/attacks"
jq -r '"    \(.count) requests got as far as \(.method) \(.path)"' "$work/attacks" >&2
jq -c 'select(.count < 20) | {id: "hardly-attacked", risk: "Low", name: "Too few attacks got this far", method, path}' \
  "$work/attacks" >> "$work/findings"
{ prometheus "$REQUESTS{status=\"500\"} > 0 and timestamp($REQUESTS) > $started" || true; } \
  | jq -c '.metric | {id: "status-\(.status)", risk: "Low", name: "Answered \(.status)", method, path: .uri}' >> "$work/findings"

jq -n --slurpfile listed "$security/endpoints.json" --slurpfile accepted "$security/accepted-findings.json" \
  -f "$security/judge.jq" "$work/findings" > "$report/findings.json"
jq -r '
  (.findings[] | (if .accepted then "accepted" elif .risk == "Informational" then "info" else "FAIL" end)
    + "  \(.risk)  \(.id)  \(.on)  \(.name)"),
  (.unused[] | "FAIL  accepted-findings.json accepts \(.id) on \(.on // "every endpoint"), but the scan no longer finds it")
' "$report/findings.json"
echo "Reports: $report"
jq -e '.refused == [] and .unused == []' "$report/findings.json" >/dev/null || { echo "Scan: FAIL"; exit 1; }
echo "Scan: PASS"
