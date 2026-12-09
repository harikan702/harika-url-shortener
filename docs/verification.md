# Verification

Verified locally on December 9, 2026 with Java 17, Maven 3.9.9 and Spring Boot 3.5.16.

## Automated suite

Command: `mvnw.cmd -o -q verify` after the initial dependency download.

| Suite | Tests | Failures | Errors |
|---|---:|---:|---:|
| LinkApiTest | 16 | 0 | 0 |
| WorkflowEngineTest | 11 | 0 | 0 |
| ModelAdvisorTest | 3 | 0 | 0 |
| Total | 30 | 0 | 0 |

The tests cover real Basic-auth credentials, author/reviewer access, Swagger and health, URL validation, alias conflicts, expired/disabled links, HEAD semantics and 100 concurrent redirect increments. Workflow tests cover all three scenarios, actual Java compilation, parallel-wave scheduling, retries, safe stop, stale-approval rejection, replanning, rollback, interrupted-task recovery and audit tamper detection. The model adapter is checked against a local HTTP fixture for both success and fallback.

An initial live smoke test exposed a missing password-encoding identifier. The configuration was corrected, and a regression test now exercises actual Basic authentication rather than only mocked principals.

## Packaged application

The executable JAR was started on loopback port 8080 with its own file-backed H2 database. HTTP checks verified:

- Health status UP, Swagger HTML and the generated OpenAPI contract.
- A 302 redirect with the expected destination and a durable click count.
- A released greenfield run after one injected validation failure and one retry.
- A released brownfield run using the approved greenfield baseline and adding expiry.
- A released ambiguous run after an explicit domain-policy clarification.
- Valid audit chains for all three released runs.
- Downloading a release ZIP and independently compiling and running its exported Java tests.
- Restarting the packaged application and confirming that link analytics, three approved releases, their audit chains and a pending implementation approval survived in the file database.

The automated HTTP acceptance fixture supplies both demonstration identities to exercise the gates. The interactive `demo.ps1` script instead pauses for a human at each approval.

## Not verified

- PostgreSQL runtime: Docker was not available in the development environment. Compose configuration and portable migrations are supplied, but this is not a claim of a PostgreSQL integration-test pass.
- A real external model provider: no provider credentials were used. Only offline mode and the local HTTP adapter fixtures were tested.
- GitHub Actions: the workflow file is prepared; a hosted CI run requires publishing the repository.
- Load or penetration testing: no throughput, latency percentile, coverage percentage or security-certification claim is made.

The API contract in `openapi.json` was exported from the running application. Test reports are recreated under `target/surefire-reports` on every build.
