# A request that a limit refuses still writes an event and a trace
- **Found during:** review of 024
- **Location:** libs/observability/src/main/kotlin/dev/danya/tastebuds/observability/WideEventFilter.kt and Spring's observation of
  requests, which both run before `RateLimitFilter`; `management.tracing.sampling.probability: 1.0` in application.yaml
- **Severity:** medium
- **What:** Each request writes a wide event and a full trace, whatever its answer is. A client over its limit gets 429 and goes on
  writing both, as fast as we can answer. The same is true for paths outside `/v1`, which have no limit. A limit there would
  change nothing about it.
- **Why it matters:** One client can fill the storage for logs and traces, or cost us a lot when somebody else stores them, and
  a real attack is hard to find among so much noise.
- **Suggested fix:** Limit requests before they reach the service, in the ingress or at Cloudflare. Let the collector keep only a
  small share of the traces that end in 401, 403, 404 or 429. Not the events, or only with a count of those left out.
