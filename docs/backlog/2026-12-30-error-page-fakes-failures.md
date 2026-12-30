# Anyone can make the service report failures of its own by calling `/error`
- **Found during:** 024
- **Location:** services/core/src/main/kotlin/dev/danya/tastebuds/core/platform/security/SecurityConfiguration.kt
  (`authorize("/error", permitAll)`)
- **Severity:** low
- **What:** `GET /error` from outside answers `500`, because Spring Boot's error page finds no error to describe. Its wide event then
  has `outcome=error`, like a real failure. The path is outside `/v1`, so no rate limit counts it.
- **Why it matters:** Once there are alarms on the rate of failures, one client can set them off whenever it wants, or hide a real
  failure among thousands of made-up ones.
- **Suggested fix:** Allow only the inner dispatch to the page (`dispatcherTypeMatchers(DispatcherType.ERROR)`), so that a call from
  outside gets the `401` of every unknown path. `EndpointAccessTest` then has to say `Nobody` for it.
