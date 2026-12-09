# Demonstration scenarios

Use `scripts/demo.ps1` for the three primary scenarios, or Swagger for manual control. Keep the response from each advance visible: it shows task states, attempts, artifacts and pending approvals.

## Greenfield

Create a GREENFIELD run for redirects and click counts, with `injectedTestFailures: 1`. Advance requirements and design, then advance once more to reach the implementation approval. Review the normalized requirement and design; switch to reviewer and approve revision 1 / IMPLEMENTATION. Switch to author and advance implementation, then the parallel validation/documentation wave.

Validation fails deliberately while documentation passes. Advance again: only validation retries. It compiles the generated source and checks redirect and policy behavior. Advance to the release gate, inspect `test-report.txt`, approve RELEASE as reviewer, then advance as author. The approved ZIP contains source, rationale, validation and release metadata.

## Brownfield

Create a BROWNFIELD run with `baselineRunId` set to the greenfield ID, `expiry: true`, and a requirement to reject expired links at the exact timestamp boundary. The engine reads the approved baseline source, identifies the affected symbols, modifies its expiry constant and validates the new behavior. Compare `baseline/GeneratedShortener.java` with the candidate. Existing redirect and click-count behavior is rechecked.

This intentionally scopes brownfield reasoning to a known Java component. It does not claim arbitrary repository discovery, AST transformations or multi-service dependency analysis.

## Ambiguous requirement

Create an AMBIGUOUS run with “Prevent abuse.” The engine refuses to execute it until clarified. Supply `/clarify` with an explicit policy such as blocking `malware.test` and its subdomains, without fetching destinations. Set `blockedHosts: ["malware.test"]`. The answer is preserved in the requirement artifact and event history; validation exercises both the domain and a subdomain.

The structured feature choices are authoritative. Free-text prose is not silently interpreted as permission to add arbitrary functionality. A model can advise on ambiguity; a human supplies the bounded policy.

## Replan and rollback

After a greenfield release, call `/replan` with a new requirement and `expiry: true`. Revision increments; tasks reset; previous approvals no longer apply; revision 1 stays active. Demonstrate that approving revision 1 now returns 409. Complete revision 2. As reviewer, call `/rollback` with `targetRevision: 1` and a reason. Download `/artifacts` to confirm the original approved source is active again. Use zero to withdraw the active artifact entirely.

Rollback changes the artifact pointer only. It does not roll back link data, database migrations or a running deployment.

## Safe stop and restart

Set `injectedTestFailures: 3` on a fresh run. After three failed validation attempts, state becomes FAILED and release remains blocked. `/stop` also prevents additional waves. `/replan` is the explicit path to resuming stopped or failed work, with new approvals.

For persistence, pause at an approval gate, stop the Java process, restart with the same database and read the run by ID. It must remain paused at the same gate. An interrupted RUNNING task can be replayed because task side effects are confined to temporary files and uncommitted local results.
