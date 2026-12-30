# The scan from outside

Our tests run inside the service. This scan looks at it as a stranger would: it starts from the finished image in the local
Kubernetes cluster, sends requests over the network, and lets [OWASP ZAP](https://www.zaproxy.org), a free scanner, attack every
endpoint with an anonymous session.

```bash
scripts/k8s/up.sh           # the local cluster, see docs/deploy/LOCAL_CLUSTER.md
scripts/security/scan.sh    # about two minutes; the first time it downloads ZAP
```

Afterwards the scan puts the normal settings back and removes what it has put in: two works, the takes and matches of its own
session, and what the made-up language model was asked about them. Your own data in the local cluster stays. This takes about half a minute, and also happens when you stop the scan with
Ctrl+C or close the terminal. After a `kill -9`, run `scripts/k8s/up.sh`, which restores the cluster. The next scan removes the data.

The workflow `scan` does the same on GitHub: every night when main has changed since the last good scan, by hand, and on pull
requests that change the deployment, the scripts or the workflow. It needs no secrets. The reports are kept with the run for 14 days.

## What it checks

1. **The list is complete.** `endpoints.json` has to name every endpoint that Spring logs when the service starts, and no others.
2. **Every answer has the security headers** that `missing-headers.jq` lists. ZAP doesn't look for most of them in JSON.
3. **ZAP finds nothing new**, first by reading the answers and then by attacking the endpoints.
4. **The attacks arrived:** at least 20 requests got past the login and the rate limits to each endpoint.
5. **No attack made the service fail**, so no `500` and no restart. ZAP doesn't report those itself.

A finding of risk Low or higher fails the scan. Informational ones are only shown, because some of them change from run to run.

## When it fails

- **`endpoints.json doesn't match`:** add a request for the new endpoint, or remove the entry of the old one. An entry has the
  endpoint as Spring names it, an address, and the status it has to answer. `"session": true` sends an anonymous session, and `body`
  sends JSON. An endpoint can have several requests, and they are sent in the order of the file. `seed.sql` creates the two works that
  they use, and `remove.sql` removes everything that depends on them. A request can't use a value from an earlier answer, so
  `GET /v1/matches/{id}` is only tried with a made-up id.
- **A finding (`FAIL` with a risk):** `build/scan/zap.html` explains those of ZAP. Fix it. If it is no problem, or a known one that
  waits in the backlog, add it to `accepted-findings.json` with the reason.
- **`the scan no longer finds it`:** remove the entry from `accepted-findings.json`. Somebody probably fixed it.

## Nothing leaves the cluster

While the scan runs, network policies stop every pod from reaching anything outside the cluster. The script tries it before it goes
on, and ends the connections that were open already, for example those of Grafana, which downloads plugins when it starts. ZAP
itself reaches only the api and the name server of the cluster. The media sources point to an address where nothing listens, so
a search that would ask them answers `503`. The rate limits are far higher than usual, because they would stop a scanner within
a second. One limit stays: a session gets one match at a time, so ZAP sends one request after the other.

## What it doesn't cover

- TLS and the ingress: the local cluster has none.
- Whether one person can read the data of another. ZAP has one session and can't know whose data it sees.
- What happens with the answers of the media sources, and the rate limits themselves. Our tests cover both.
