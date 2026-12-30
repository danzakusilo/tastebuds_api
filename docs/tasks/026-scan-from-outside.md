# 026: CI starts the real service and attacks it from outside

- **Status:** BUILDING
- **Serves:** Phase 1, "ZAP baseline in CI" (docs/PLAN.md §8.6 and §11). This finishes Phase 1 apart from Kafka, which comes with its first use (022).

## Why
Our tests run inside the service. Nothing yet notices when the image doesn't start in a cluster, or when an answer lacks a protection that
is only visible from outside.

## What will be different
- A workflow boots the local cluster in CI, runs the smoke test, and then lets OWASP ZAP, a free scanner, go through the API.
- It fails on findings above a set level. Its report is kept with the run.

## Decisions
- **When:** every night on main if main has changed since the last run, by hand, and on pull requests that touch the deployment files, the scripts, or the
  workflow. Not on every pull request, because it takes several minutes and rarely says anything new.
- **What ZAP does:** the passive baseline, plus an active scan of our own endpoints with an anonymous session, only against the cluster inside
  the same CI job. It never leaves the runner: the media sources are switched to addresses that don't answer, so that no
  outside service gets requests from a scanner.
- **ZAP needs to know the endpoints.** We have no OpenAPI file yet, so a short list in the repository names them, and the scan fails when an
  endpoint of the service is missing there.
- **Findings we accept** are in one file, each with a reason. An unused entry fails the run.
- All images and actions are pinned like the others (016). The job has read rights only and no secrets.

## Not in this change
Generating the OpenAPI file, load tests, scanning the web app.

## Allowed paths
- `docs/tasks/README.md`
- `docs/PLAN.md`
- `docs/deploy/**`
- `docs/security/**`
- `docs/backlog/**`
- `SECURITY.md`
- `.github/workflows/**`
- `scripts/k8s/**`
- `scripts/security/**`
- `deploy/k3d/**`
- `deploy/k8s/local/**`

## How we know it works
- The same scan runs on a developer's machine with one command and gives the same result.
- A missing security header, an endpoint that isn't on the list, and an accepted finding that no longer occurs each make it fail.
- No request leaves the cluster for the internet while the scan runs.
