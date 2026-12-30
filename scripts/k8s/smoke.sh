#!/usr/bin/env bash
# Checks the exit criterion of Phase 1 (docs/PLAN.md §11) in the running local cluster: core serves requests, issues and
# limits anonymous sessions, and its wide events and traces arrive in LGTM. Prints PASS or FAIL per check and stops at the
# first failure. Never prints a response body, because one of them holds a session token.
set -euo pipefail

for tool in curl jq; do
  command -v "$tool" >/dev/null || { echo "error: '$tool' is required but not installed" >&2; exit 1; }
done
# shellcheck source=scripts/k8s/env.sh
source "$(dirname "$0")/env.sh"

API=http://127.0.0.1:18080
API_MANAGEMENT=http://127.0.0.1:18081
WORKER_MANAGEMENT=http://127.0.0.1:18082
LOKI=http://127.0.0.1:13100
TEMPO=http://127.0.0.1:13200

start_ns="$(date +%s)000000000"
work="$(mktemp -d)"
# Job control gives each forward its own process group, see port-forward.sh.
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

check=""
pass() { echo "PASS $check"; }
fail() { echo "FAIL $check: $1"; exit 1; }

# forward <namespace> <target> <ports...>
forward() {
  local namespace="$1" target="$2"
  shift 2
  kube -n "$namespace" port-forward --address 127.0.0.1 --pod-running-timeout=20s "$target" "$@" \
    > "$work/forward-${target##*/}-$1.log" 2>&1 &
  pids+=("$!")
}

# request <curl arguments...>: sets curl_exit, status and body, and writes the headers to $work/headers. Ignores the
# user's curlrc (only when -q comes first) and proxy settings, because a proxy would see the session token.
request() {
  local answer
  curl_exit=0
  answer="$(curl -q --noproxy '*' -sS --max-time 10 -D "$work/headers" -w '\n%{http_code}' "$@" 2>/dev/null)" || curl_exit=$?
  status="${answer##*$'\n'}"
  body="${answer%$'\n'*}"
}

# The token goes through a pipe, because other users of the machine can see the arguments of a process.
request_with_token() {
  request -K <(printf 'header = "Authorization: Bearer %s"\n' "$token") "$@"
}

# Reads the last body with jq. A pipe, because bash 3.2 writes the input of <<< to a file, and the body can hold the token.
jq_body() { printf '%s' "$body" | jq "$@"; }

expect_status() {
  (( curl_exit == 0 )) || fail "curl exit $curl_exit"
  [[ "$status" == "$1" ]] || fail "status $status"
}
expect_json() {
  jq_body -e "$1" >/dev/null 2>&1 || fail "$1 is false"
}

# expect_database_user <api|worker>: health only says that some login works, so ask Postgres who is connected from its pods.
expect_database_user() {
  local ips primary users
  ips="$(kube -n "$NAMESPACE" get pod -l "app.kubernetes.io/instance=tastebuds-core,app.kubernetes.io/component=$1" \
    -o jsonpath='{range .items[*]}{.status.podIP}{","}{end}')" || fail "kubectl can't list the pods"
  primary="$(kube -n "$NAMESPACE" get pod -l cnpg.io/cluster=tastebuds-db,cnpg.io/instanceRole=primary -o name)" \
    || fail "kubectl can't list the pods"
  users="$(kube -n "$NAMESPACE" exec "$primary" -c postgres -- psql -d tastebuds -tAc \
    "select string_agg(distinct usename, ',') from pg_stat_activity where host(client_addr) = any (string_to_array('$ips', ','))")" \
    || fail "Postgres doesn't say who is connected"
  [[ "$users" == tastebuds_app ]] || fail "connected as '$users'"
}

# within_a_minute <command...>: repeats it every 3 s until it succeeds.
within_a_minute() {
  local deadline=$((SECONDS + 60))
  until "$@"; do
    (( SECONDS < deadline )) || return 1
    sleep 3
  done
}

# After a failed deploy the old pods keep serving, and every other check would pass.
check="the newest version is rolled out"
for deployment in tastebuds-core-api tastebuds-core-worker; do
  kube -n "$NAMESPACE" rollout status "deployment/$deployment" --timeout=10s >&2 || fail "$deployment is not rolled out"
done
pass

check="port-forward"
forward "$NAMESPACE" svc/tastebuds-core-api 18080:80
forward "$NAMESPACE" deploy/tastebuds-core-api 18081:8081
forward "$NAMESPACE" deploy/tastebuds-core-worker 18082:8081
forward observability deploy/lgtm 13100:3100 13200:3200
urls=("$API/v1/meta" "$API_MANAGEMENT/actuator/health/liveness" "$WORKER_MANAGEMENT/actuator/health/liveness" "$LOKI/ready")
deadline=$((SECONDS + 30))
for url in "${urls[@]}"; do
  while true; do
    request "$url"
    if (( curl_exit == 0 )) && [[ "$url" != "$LOKI/ready" || "$status" == 200 ]]; then break; fi
    if (( SECONDS >= deadline )); then
      cat "$work"/forward-*.log >&2
      fail "$url did not answer in 30 s"
    fi
    sleep 1
  done
done
pass

check="migration job succeeded"
job=job/tastebuds-core-migrate
[[ -n "$(kube -n "$NAMESPACE" get "$job" --ignore-not-found -o name)" ]] || fail "job not found"
succeeded="$(kube -n "$NAMESPACE" get "$job" -o jsonpath='{.status.succeeded}')"
[[ "$succeeded" == 1 ]] || fail "succeeded is '$succeeded'"
kube -n "$NAMESPACE" logs "$job" | grep '^{' \
  | jq -es 'any(.message == "wide_event" and .job.name == "migrate" and .outcome == "success")' >/dev/null \
  || fail "no wide_event line with job.name migrate and outcome success"
pass

check="meta is served"
request "$API/v1/meta"
expect_status 200
expect_json '.service == "tastebuds-core"'
expect_json '.role == "API"'
pass

check="runtime role reaches the database and redis"
request "$API_MANAGEMENT/actuator/health"
expect_status 200
expect_json '.status == "UP"'
expect_database_user api
pass

check="worker reaches the database"
request "$WORKER_MANAGEMENT/actuator/health"
expect_status 200
expect_json '.status == "UP"'
expect_database_user worker
pass

check="anonymous session is issued"
request -X POST "$API/v1/sessions/anonymous"
expect_status 201
expect_json '.tokenType == "Bearer"'
token="$(jq_body -r '.token // empty')"
[[ "$token" == tba1.* ]] || fail "token does not start with tba1."
pass

# No source is asked about a text without letters and digits, so this reads only our own catalog tables.
check="media search reads the catalog"
request_with_token -G "$API/v1/media/search" --data-urlencode 'q=!!!' --data-urlencode 'kind=BOOK'
expect_status 200
expect_json '.items | type == "array"'
pass

check="the session is rate-limited"
for (( i = 1; i <= 40; i++ )); do
  request_with_token "$API/v1/meta"
  (( curl_exit == 0 )) || fail "curl exit $curl_exit"
  [[ "$status" == 200 ]] || break
done
(( i <= 40 )) || fail "no 429 in 40 requests"
[[ "$status" == 429 ]] || fail "status $status at request $i"
(( i <= 25 )) || fail "429 at request $i, expected at most 25"
grep -qi '^retry-after:' "$work/headers" || fail "no Retry-After header"
content_type="$(sed -n 's/^[Cc]ontent-[Tt]ype: *//p' "$work/headers" | tr -d '\r')"
[[ "$content_type" == application/problem+json* ]] || fail "Content-Type '$content_type'"
pass

# loki_has <query>: whether Loki has an entry since the start of this run.
loki_has() {
  request -G "$LOKI/loki/api/v1/query_range" --data-urlencode "query=$1" --data-urlencode "start=$start_ns" \
    --data-urlencode "end=$(date +%s)999999999" --data-urlencode limit=20 --data-urlencode direction=backward
  (( curl_exit == 0 )) && [[ "$status" == 200 ]] && jq_body -e '.data.result | length > 0' >/dev/null 2>&1
}
wide_events='{service_name="tastebuds-core"} |= "wide_event"'

check="wide events reach Loki"
within_a_minute loki_has "$wide_events | http_route=\"/v1/meta\" | principal_tier=\"anon\"" \
  || fail "no entry for query (a) in 60 s"
trace_id="$(jq_body -r '[.data.result[].stream.trace_id // empty][0] // empty')"
[[ -n "$trace_id" ]] || fail "no trace_id in the entries of query (a)"
within_a_minute loki_has "$wide_events | rate_limit_limited_by=\"session\"" || fail "no entry for query (b) in 60 s"
pass

# A session of its own, because the one above has used up its limit. The works are invented and deleted again.
check="a text travels through Kafka and changes the picks"
primary="$(kube -n "$NAMESPACE" get pod -l cnpg.io/cluster=tastebuds-db,cnpg.io/instanceRole=primary -o name)"
psql() { kube -n "$NAMESPACE" exec "$primary" -c postgres -- psql -d tastebuds -qtAc "$1"; }
favourite=00000000-0000-4000-8000-000000000001
other=00000000-0000-4000-8000-000000000002
psql "insert into core.media (id, kind, title, creators, tags, popularity, search_title, search_titles, search_text)
  select id::uuid, 'FILM', title, '{}', '{romantic comedy,feel good}', 0, title, title, title
  from (values ('$favourite', 'smoke one'), ('$other', 'smoke two')) work (id, title) on conflict do nothing" \
  || fail "can't add works"
vibes_are_there() { [[ "$(psql "select count(*) from core.media_vibe where media_id in ('$favourite', '$other') and version > 0")" == 2 ]]; }
within_a_minute vibes_are_there || fail "the worker has not computed how the works feel in 60 s"
request -X POST "$API/v1/sessions/anonymous"
expect_status 201
token="$(jq_body -r '.token // empty')"
request_with_token -X PUT "$API/v1/me/takes/$favourite" -H 'Content-Type: application/json' \
  -d "{\"text\": \"So warm, and so funny ($start_ns)\"}"
expect_status 200
request_with_token -X POST "$API/v1/matches/quick" -H 'Content-Type: application/json' -d "{\"mediaIds\": [\"$favourite\"]}"
expect_status 200
expect_json '.status == "REFINING"'
match="$(jq_body -r .id)"
for (( i = 1; i <= 13; i++ )); do
  sleep 2
  request_with_token "$API/v1/matches/$match"
  expect_status 200
  jq_body -e '.status == "REFINING"' >/dev/null || break
done
expect_json '.status == "REFINED" and (.picks | length > 0)'
request_with_token -X DELETE "$API/v1/me/takes/$favourite"
expect_status 204
request_with_token "$API/v1/matches/$match"
expect_json '.status == "SKIPPED"'
psql "delete from core.take where media_id = '$favourite'; delete from core.media where id in ('$favourite', '$other')" || fail "can't delete the works again"
within_a_minute loki_has "$wide_events | work_kind=\"message\" | matching_refinement=\"refined\"" || fail "no wide event of the worker in 60 s"
pass

tempo_has_trace() {
  request "$TEMPO/api/traces/$trace_id"
  (( curl_exit == 0 )) && [[ "$status" == 200 ]]
}
check="the request trace is in Tempo"
if ! within_a_minute tempo_has_trace; then
  if (( curl_exit != 0 )); then fail "curl exit $curl_exit after 60 s"; fi
  fail "status $status after 60 s"
fi
pass

echo "Phase 1 exit criterion: PASS"
