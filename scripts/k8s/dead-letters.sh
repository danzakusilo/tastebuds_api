#!/usr/bin/env bash
# Shows the messages that the worker has put aside in the local cluster because it couldn't work on them, or sends them again.
# See docs/deploy/LOCAL_CLUSTER.md.
set -euo pipefail

usage() { echo "usage: $0 show|repeat [topic]   (default topic: matching.recompute-requested)" >&2; exit 2; }
action="${1:-}"
topic="${2:-matching.recompute-requested}"
[[ "$action" == show || "$action" == repeat ]] || usage
[[ "$topic" =~ ^[a-z.-]+$ ]] || usage

# shellcheck source=scripts/k8s/env.sh
source "$(dirname "$0")/env.sh"

# A group remembers what has been sent again, so `repeat` sends every message once. `show` starts at the beginning every time.
aside() {
  kube -n "$NAMESPACE" exec tastebuds-broker-0 -c kafka -- bin/kafka-console-consumer.sh \
    --bootstrap-server localhost:9092 --topic "$topic.dlq" --timeout-ms 10000 "$@" 2>/dev/null
}

if [[ "$action" == show ]]; then
  # The headers say where it comes from and which exception it was. They hold no message of the exception.
  aside --from-beginning --formatter-property print.timestamp=true --formatter-property print.key=true \
    --formatter-property print.headers=true || true
  exit
fi

messages="$(aside --group dead-letters-repeat --command-property auto.offset.reset=earliest \
  --formatter-property print.key=true || true)"
[[ -n "$messages" ]] || { echo "Nothing to send again."; exit; }
printf '%s\n' "$messages" | kube -n "$NAMESPACE" exec -i tastebuds-broker-0 -c kafka -- bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic "$topic" --reader-property parse.key=true
echo "Sent again: $(printf '%s\n' "$messages" | wc -l) of $topic."
