#!/usr/bin/env bash
# The whole local stack in one command: cluster, Postgres, Redis, Kafka, LGTM and core. See docs/deploy/LOCAL_CLUSTER.md.
set -euo pipefail

"$(dirname "$0")/cluster-up.sh"
"$(dirname "$0")/deploy-core.sh"
echo "Local stack ready. Check it: scripts/k8s/smoke.sh"
