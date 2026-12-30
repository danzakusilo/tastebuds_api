# The build doesn't check that what it downloads is what it was before
- **Found during:** 024
- **Location:** gradle/ (no `verification-metadata.xml`), gradle/wrapper/gradle-wrapper.properties (no `distributionSha256Sum`),
  services/core/Dockerfile (both base images by tag, not by digest)
- **Severity:** medium
- **What:** The lockfiles fix the versions of libraries, but not their content. The same goes for Gradle itself and for the
  base images, whose tags move on purpose. docs/PLAN.md §8.5 plans dependency verification, but no phase or task has it.
- **Why it matters:** If a library, plugin or image is replaced under the same name, the build uses it without a word. Plugins run
  on the machines of developers and in CI.
- **Suggested fix:** `./gradlew --write-verification-metadata sha256`, the checksum of the Gradle distribution, and digests in the
  Dockerfile. Renovate can update all three; check first that it does so for the verification file.
