#!/usr/bin/env bash
# Attacks the api in the running local cluster from outside, with OWASP ZAP and an anonymous session, and fails on every
# finding that accepted-findings.json doesn't accept. Empties the catalog and the takes of the cluster first.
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
rm -rf "$report"
mkdir -p "$report"
work="$(mktemp -d)"
is_reconfigured=""
cleanup() {
  step "Undoing the settings of the scan"
  kube delete namespace security-scan --ignore-not-found >&2 || true
  kube delete networkpolicy --all-namespaces --field-selector metadata.name=no-internet >&2 || true
  if [[ -n "$is_reconfigured" ]]; then
    helm_local -n "$NAMESPACE" rollback tastebuds-core --wait --timeout 12m >&2 \
      || echo "error: core still has the settings of the scan. Run scripts/k8s/deploy-core.sh" >&2
  fi
  rm -rf "$work"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

step "Closing the way to the internet"
kube apply -f "$manifests/zap.yaml" >&2
for namespace in $(kube get namespaces -o jsonpath='{.items[*].metadata.name}'); do
  [[ "$namespace" == security-scan ]] || kube -n "$namespace" apply -f "$manifests/no-internet.yaml" >&2
done
# An address and not a name, because CoreDNS could still remember a name.
is_closed_for() { [[ "$(kube "$@" -- sh -c '(nc -z -w 3 1.1.1.1 443 || curl -s -m 3 https://1.1.1.1) >/dev/null 2>&1 && echo open || echo closed')" == closed ]]; }
kube -n security-scan wait --for=condition=Ready pod/zap --timeout=1260s >&2 || { show_state security-scan; die "ZAP didn't start"; }
retry 10 3 is_closed_for -n "$NAMESPACE" exec deployment/redis || die "the pods of the service can reach the internet"
retry 10 3 is_closed_for -n security-scan exec zap || die "ZAP can reach the internet"
# A policy doesn't end connections that are open already, and Grafana downloads its plugins for a minute after its start.
# Connections that leave the cluster have a translated source address. The command fails when there are none.
docker exec "k3d-$CLUSTER_NAME-server-0" conntrack -D --src-nat >/dev/null 2>&1 || true
docker exec "k3d-$CLUSTER_NAME-server-0" conntrack -L --src-nat >/dev/null || die "can't see the open connections of the cluster"

step "Settings for the scan: high rate limits, no media sources"
is_reconfigured=yes
helm_local upgrade tastebuds-core "$root/deploy/helm/tastebuds-core" --namespace "$NAMESPACE" --reuse-values \
  -f "$root/deploy/k3d/scan-values.yaml" --wait --timeout 12m >&2
api_pod="$(kube -n "$NAMESPACE" get pod -l app.kubernetes.io/instance=tastebuds-core,app.kubernetes.io/component=api \
  --sort-by=.metadata.creationTimestamp -o name | tail -n 1)"

step "Is every endpoint of the service in endpoints.json?"
kube -n "$NAMESPACE" logs "$api_pod" | grep '^{' \
  | jq -r 'select(.log.logger == "_org.springframework.web.servlet.HandlerMapping.Mappings") | .message' \
  | jq -Rnr --slurpfile listed "$security/endpoints.json" -f "$security/compare-endpoints.jq" >&2 \
  || die "endpoints.json doesn't match the endpoints of the service"

step "Two works for the takes"
primary="$(kube -n "$NAMESPACE" get pod -l cnpg.io/cluster=tastebuds-db,cnpg.io/instanceRole=primary -o name)"
kube -n "$NAMESPACE" exec -i "$primary" -c postgres -- psql -d tastebuds -v ON_ERROR_STOP=1 -q < "$security/seed.sql" >&2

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
zap zap.sh -cmd -silent -Xmx1g -autorun /zap/wrk/plan.yaml >&2 || die "ZAP reported problems with the scan itself"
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
