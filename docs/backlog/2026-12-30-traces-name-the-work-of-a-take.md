# Traces contain the id of the work that somebody saves a take on
- **Found during:** 024
- **Location:** Spring's observation of HTTP requests (default convention), every request to `/v1/me/takes/{mediaId}`
- **Severity:** medium
- **What:** The span of a request has the attribute `http.url` with the full path, for example
  `/v1/me/takes/169fdf7f-e7b5-4758-98fe-982c782dc13c`. Seen in the spans that `TakesIntegrationTest` records. The wide event has only
  the route and is fine.
- **Why it matters:** Whoever can read traces sees which works people save, read and delete takes on, and when. Requests that
  come shortly after each other, or with the same trace id from the app, show several favourites of one person. The plan of
  021 says that no id of a favourite is in a trace, and this breaks it for the requests before the match.
- **Suggested fix:** An own `ServerRequestObservationConvention` bean that leaves out `http.url`, and a check in
  `TakesIntegrationTest` that no span contains the id of the work.
