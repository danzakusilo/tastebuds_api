# The role ArchUnit rules don't cover functional endpoints
- **Found during:** 014 (review round 1, spec gaps)
- **Location:** services/core/src/test/kotlin/dev/danya/tastebuds/core/ArchitectureTest.kt (`controllers exist only in
  the api role`)
- **Severity:** low
- **What:** The rules check that every `@Controller`/`@RestController` runs only in the api role and every `@Scheduled` class
  only in the worker role. Functional endpoints (`RouterFunction` beans) would serve HTTP in the worker role without
  failing a rule. None exist today.
- **Why it matters:** A router function would expose endpoints in the worker pods.
- **Suggested fix:** If the project adopts functional endpoints, extend the api-role rule to `RouterFunction` bean methods.
  Kafka isn't a dependency yet; with the first `@KafkaListener`, add it to the worker-role rule.
