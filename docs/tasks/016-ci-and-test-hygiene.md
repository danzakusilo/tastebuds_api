# 016 — Pin GitHub Actions to commits, make `@WithMockUser` work, stop ignoring `docs/build/`

- **Status:** HANDOFF
- **Phase:** 1
- **Planned by:** claude-opus-5-6 on 2026-12-26
- **Depends on:** none

## Goal
Three small backlog items, fixed together because each is a few lines and none touches production code:
1. **Actions.** The CI workflows name third-party actions by version tag. The owner of an action can move a tag to other
   code at any time, and that code would then run in our CI. Each action is pinned to the exact commit it uses today.
   Closes `docs/backlog/2026-11-15-pin-github-actions.md`.
2. **Security tests.** `@WithMockUser` is meant to run a test as a signed-in user, but it has no effect on the `MockMvc`
   that Spring Boot configures, so such a test runs signed out and can pass for the wrong reason. Adding Boot's security
   test starter fixes that, and `ErrorResponsesIntegrationTest` no longer needs its hand-built `MockMvc`. Closes
   `docs/backlog/2026-11-18-boot4-security-test-glue.md`.
3. **Ignored docs.** The `build/` rule in `.gitignore` also hides new files in `docs/build/` from `git status` and from
   the task scope check. Closes `docs/backlog/2026-11-18-gitignore-build-hides-docs-build.md`.

## Non-goals
- Any change under `services/core/src/main/`, to other test classes, or to other dependencies.
- Upgrading an action. The pins are the commits that today's tags point to (§1), even if a newer release exists when the
  task runs.
- A CI check that rejects unpinned actions, GitHub repository settings, `renovate.json`, or setting up Renovate.
- Pinning container images, or tools that an action downloads while it runs.
- The shellcheck notes that actionlint prints for the `scope` job in `ci.yml` (they exist today).
- The unused generated user (`2026-11-18-unused-generated-security-user.md`) and the lock command that rewrites a
  comment in `build-logic/gradle.lockfile` (`2026-11-20-root-lock-command-rewrites-build-logic-header.md`). See §2.2.

## Decisions
### Decision 1: actions are pinned by hand now, without waiting for Renovate
- **Size:** local
- **Why:** The backlog item expected Renovate to open the pinning PRs. On 2026-12-26 the repository has no Renovate PR,
  branch or issue, so nothing would pin them.
- **Rejected:** waiting for Renovate, which leaves the risk open for an unknown time.
- **Wrong if:** nothing updates the pins afterwards. A pinned action gets no fixes until someone changes the commit, so
  Renovate (already configured to do this) or a person has to keep them current.
- **Challenge:** not challenged

### Decision 2: the comment after each commit names the full version (`# v7.0.1`), not the major tag (`# v7`)
- **Size:** local
- **Why:** A full version tag normally stays where it is, so a reviewer can check the pin against it later. `v7` moves
  with each release.
- **Rejected:** `# v7`, which is closer to the current text but stops matching the commit at the next release.
- **Wrong if:** an action stops publishing full version tags.
- **Challenge:** not challenged

### Decision 3: `docs/build/` is re-included with one line; the folder is not moved
- **Size:** local
- **Why:** `!/docs/build/` is enough and matches the exceptions already in the file.
- **Rejected:** the backlog's `/build/` plus `**/build/`, because `**/build/` matches the same folders as `build/` and
  still needs the exception; and moving the doc, which breaks existing links to it.
- **Wrong if:** a tool starts writing generated files to `docs/build/`.
- **Challenge:** not challenged

## Allowed paths
- `.github/workflows/ci.yml`
- `.github/workflows/codeql.yml`
- `.gitignore`
- `services/core/build.gradle.kts`
- `services/core/gradle.lockfile`
- `services/core/src/test/kotlin/dev/danya/tastebuds/core/platform/web/ErrorResponsesIntegrationTest.kt`
- `docs/backlog/2026-11-15-pin-github-actions.md`
- `docs/backlog/2026-11-18-boot4-security-test-glue.md`
- `docs/backlog/2026-11-18-gitignore-build-hides-docs-build.md`

The three backlog files are deleted.

## Design notes

### 1. Action pins
Replace the reference on every `uses:` line (20 lines: 15 in `ci.yml`, 5 in `codeql.yml`). Change nothing else in the
workflows.

| Today | Lines | Becomes |
|---|---|---|
| `actions/checkout@v7` | 8 | `actions/checkout@3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1` |
| `actions/setup-java@v6` | 3 | `actions/setup-java@d1374f8ac74474200d16ef8ecee22c7ae7a51880 # v6.3.0` |
| `gradle/actions/setup-gradle@v6` | 3 | `gradle/actions/setup-gradle@e8fca55a592a1b6a1217db26eec54c8faaf5aceb # v6.5.0` |
| `actions/upload-artifact@v7` | 1 | `actions/upload-artifact@cf430e030ddbb5b0abf93d22962f4752f3646cd9 # v7.0.2` |
| `aquasecurity/trivy-action@v0.36.0` | 2 | `aquasecurity/trivy-action@ed142fd0673e97e23eac54620cfb913e5ce36c25 # v0.36.0` |
| `gitleaks/gitleaks-action@v3` | 1 | `gitleaks/gitleaks-action@e0c47f4f8be36e29cdc102c57e68cb5cbf0e8d1e # v3.0.0` |
| `github/codeql-action/init@v4` | 1 | `github/codeql-action/init@536ab0cf61cdc964bbc218ac93b5274e7c297b2c # v4.39.7` |
| `github/codeql-action/analyze@v4` | 1 | `github/codeql-action/analyze@536ab0cf61cdc964bbc218ac93b5274e7c297b2c # v4.39.7` |

For `gradle`, `trivy-action` and `codeql-action` the tag is a separate git object with its own hash. The table has the
hash of the commit behind it (the `^{}` line of `git ls-remote`), which is the one to use.

### 2. Security test starter
**2.1 Dependency.** In `services/core/build.gradle.kts` replace
`testImplementation("org.springframework.security:spring-security-test")` with
`testImplementation("org.springframework.boot:spring-boot-starter-security-test")`. The Spring Boot BOM sets the version.
The starter brings `spring-security-test` with it.

**2.2 Lockfile.** Run both commands from `docs/build/DEPENDENCY_LOCKING.md`, in that order. `services/core/gradle.lockfile`
gains exactly two lines (`spring-boot-security-test` and `spring-boot-starter-security-test`, both 4.1.4, test
configurations only). The first command also changes a comment in `build-logic/gradle.lockfile`, which is outside the
allowed paths; the second command changes it back. Check that `git status` does not list that file at the end.

**2.3 `ErrorResponsesIntegrationTest`.**
- Remove the `context` parameter, the hand-built `mockMvc` property with its comment, and the four imports only they use
  (`springSecurity`, `DefaultMockMvcBuilder`, `MockMvcBuilders`, `WebApplicationContext`).
- Rename `productionMockMvc` to `mockMvc`; all five tests use it:
  ```kotlin
  /** Boot's MockMvc: every Filter in production order, and `@WithMockUser` reaches the stateless security chain. */
  @Autowired private val mockMvc: MockMvc,
  ```
- In the two tests that expect 403 and 401 from inside a controller, also assert that the controller method was reached:
  `match(handler().methodName("accessDenied"))` and `match(handler().methodName("authenticationFailure"))`, with
  `import org.springframework.test.web.servlet.result.MockMvcResultMatchers.handler` (Kotlin's MockMvc DSL has no
  `handler { }` block). This matters most for the 401 test: a signed-out request also gets 401, so without this line the
  test passes even when `@WithMockUser` does nothing.
- Test names, the other assertions and `ThrowingController` stay as they are.

### 3. `.gitignore`
Add `!/docs/build/` directly after `!**/src/test/**/build/`. It must come after the `build/` line, because the last
matching rule wins. No other line changes.

## Assumptions verified
Checked on 2026-12-26 in a scratch clone of `origin/main` (`837289a`) with all three changes applied. Checked again on
2026-12-30 on `b173c11`, after the update to Spring Boot 4.1.4: the tags, `@WithMockUser` and the handler assertion with both
dependencies, the lockfiles, `.gitignore`, actionlint and `./gradlew check`. Only the version in §2.2 had changed.

| Claim | How checked |
|---|---|
| Each commit in §1 is the one today's tag points to, and the full version tag points to it too | `git ls-remote` for each action; the AC 2 script printed 8 `ok` lines |
| The pinned composite action has no unpinned actions inside | Read `action.yaml` of `trivy-action` and of the `setup-trivy` it calls: all their `uses:` are commits. The other actions run on Node and call none |
| The workflows are still valid | `rhysd/actionlint:1.7.7`: only shellcheck notes on the `scope` job's script, which this task does not change |
| `@WithMockUser` has no effect today | New test class with the old dependency: the 403 and 500 tests get 401 |
| The 401 test passes today for the wrong reason, and the handler assertion catches it | Old dependency: passes without the assertion, fails with `Not a HandlerMethod: null` with it |
| The starter fixes it | New dependency: all five tests pass |
| The starter does not change which filters run or their order | Printed the filters of Boot's `MockMvc` with both dependencies: the same seven, in the same order |
| Lockfile effects in §2.2 | Ran both commands and read the diff |
| `!/docs/build/` shows new files there and nothing else | A new file in `docs/build/` appears in `git status`; `build/` in the root, `services/core`, `libs/observability` and `build-logic` stays ignored |
| Nothing else breaks | `./gradlew check koverXmlReport` and `scripts/agentic/scope_test.sh` pass |

Not checked: the pinned workflows have not run on GitHub. The PR's own CI run is that check (AC 3).

## Acceptance criteria
1. Every action is pinned to a commit with a full version comment. This prints nothing (today it prints 20 lines):
   ```bash
   grep -nE '^[[:space:]]*(- )?uses:' .github/workflows/*.yml | grep -vE 'uses: [A-Za-z0-9._/-]+@[0-9a-f]{40} # v[0-9]+\.[0-9]+\.[0-9]+$'
   ```
2. Every pinned commit is the one its version tag points to. This prints 8 lines, all starting with `ok`:
   ```bash
   grep -hoE 'uses: [^@]+@[0-9a-f]{40} # v[0-9.]+' .github/workflows/*.yml | sort -u | while read -r _ ref _ tag; do
     repo="$(cut -d/ -f1,2 <<<"${ref%@*}")"
     sha="$(git ls-remote "https://github.com/$repo" "refs/tags/$tag" "refs/tags/$tag^{}" | sort -k2 | tail -1 | cut -f1)"
     [[ "$sha" == "${ref#*@}" ]] && echo "ok $ref $tag" || echo "MISMATCH $ref $tag"
   done
   ```
3. The workflow diff changes only the 20 `uses:` lines. After the PR is opened, all its `ci` and `codeql` jobs pass (the
   reviewer marks this part "pending PR"; the human confirms it before merging).
4. `services/core/build.gradle.kts` has the starter and no longer names `spring-security-test`. The lockfile diff is the
   two added lines of §2.2, and `build-logic/gradle.lockfile` is unchanged.
5. `ErrorResponsesIntegrationTest` has one `MockMvc`, the autowired one, and does not mention `MockMvcBuilders`.
6. `git check-ignore -q --no-index docs/build/NEW.md` exits 1 (today 0), and
   `git check-ignore --no-index build/x services/core/build/x libs/observability/build/x build-logic/build/x` prints all
   four paths.
7. The three backlog files are deleted.

## Required tests
- `ErrorResponsesIntegrationTest` (integration, all on Boot's `MockMvc`):
  - `unauthenticated requests get a 401 problem with a bearer challenge` (negative; no user, unchanged)
  - `access denied inside a controller becomes a 403 problem, not a 500` (negative; also asserts that `accessDenied` was
    reached, so a 403 from the URL rules cannot satisfy it)
  - `authentication failures inside a controller become a 401 problem, not a 500` (also asserts that
    `authenticationFailure` was reached)
  - `unexpected errors stay a generic 500 problem without the message` (unchanged)
  - `oversized bodies are rejected with 413 before authentication` (unchanged)
- No new test class. These tests are the guard for the dependency: with the old one, three of them fail.
- The workflow and `.gitignore` changes are covered by the commands in AC 1, 2 and 6.

## Quality gates
- `./gradlew check` passes (ktlint, detekt, unit + integration tests, ArchUnit, Spring Modulith verification).
- No production code changes, so the 80% coverage rule for new code does not apply; the global floor (70%) does.
- No new dependency except the one in §2.1.

## Review log
<!-- Appended by the run-task orchestrator. One entry per round: verdict + numbered findings + resolution. -->
