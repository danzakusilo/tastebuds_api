# 024: Written down who could attack what, and tests that no endpoint forgets to ask whose data it is

- **Status:** BUILDING
- **Serves:** Phase 1, "Threat model v1, BOLA test harness" (docs/PLAN.md §8 and §11)

## Why
The most common serious hole in an API is an endpoint that hands out someone else's data when you change an id. We test this by
hand for each endpoint today, so the first one that forgets it stays unnoticed. And the reasons behind our protections are
spread over many files, so nobody can see what is missing.

## What will be different
- `docs/security/THREAT_MODEL.md` says for each part of the system what is worth attacking, by whom, what we do against it, and
  what is still open.
- A test knows every endpoint of the running service and who may use it. A new endpoint fails the build until its access is
  stated there, and one with an id in its path until it says how to try it with a stranger's session.

## Decisions
- **The list is checked against Spring's own mappings,** not against a list kept by hand, so that nothing can be left out.
  Actuator endpoints belong to it.
- **For each endpoint the same questions, asked over HTTP:** without a session, with an expired one, with a forged one, and, where data
  belongs to someone, with a stranger's. The stranger gets the same answer as for data that doesn't exist, down to the
  body, and changes nothing.
- **The threat model describes what is there now** and names a file or test for each protection. What a later phase brings is
  listed as open, with its phase. No protection is claimed without a place in the code. Privacy between users counts as an
  asset of its own, including what can be concluded from counts and picks.
- **Real gaps found on the way** go to `docs/backlog/` with their weight. A serious one is reported at once.
- Tests that this one makes superfluous are deleted.

## Not in this change
Scanning from outside (ZAP, a later task), accounts, changes to how the service behaves.

## Allowed paths
- `docs/tasks/README.md`
- `docs/PLAN.md`
- `docs/security/**`
- `docs/backlog/**`
- `SECURITY.md`
- `CLAUDE.md`
- `services/core/src/test/**`

## How we know it works
- Removing the owner from a query of takes, or the rule for one endpoint, makes the test fail with a message that names the endpoint.
- Adding an endpoint without stating its access makes it fail too.
- Someone new to the project can tell from the threat model what an attacker with free anonymous sessions can and can't do.
