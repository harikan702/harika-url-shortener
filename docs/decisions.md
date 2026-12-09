# Engineering decisions and limits

## Java 17 and Spring Boot

Java 17 matches the available JDK and provides records, a standard HTTP client and the compiler API. Spring Boot supplies HTTP, validation, security, JDBC and operational health checks. The code uses constructor injection and keeps controllers thin. Direct JDBC makes the atomic analytics update and workflow transaction boundary explicit.

## Database isolation

The default file database lives under this project's `data` directory and is ignored by Git. A dedicated PostgreSQL database and Compose volume are available for a deployment-style setup. No existing database, repository remote or credentials are reused.

## Explicit workflow rather than a prompt chain

The graph, current task state, retry counters, gate approvals, artifacts and event lineage are stored independently of an LLM conversation. A model can fail or be absent without losing the workflow. Parallel test/documentation work, dependency joins, retry branches, revision invalidation and release rollback make the state transitions observable.

## Bounded generation

The implementation agent produces a small Java domain component from trusted templates and explicit feature flags. The optional model reviews requirements/design; it does not write executable source. This sacrifices open-ended coding capability in exchange for reproducible validation and a defensible execution boundary. Expanding to a coding agent would require a disposable workspace/container, resource limits, patch review, a constrained tool interface and additional approval policies.

The persistent Spring service and the generated component have different purposes. The component demonstrates requirement-to-artifact orchestration; the service demonstrates practical API engineering. A generated release is downloadable, not hot-loaded into the running service.

## Known limits

- Single application instance; workflow mutations serialize. No distributed worker leasing.
- Requests advance work synchronously, one wave at a time. There is no background task queue or mid-wave cancellation.
- Workflow snapshots include artifact text; list and metrics endpoints scan all runs. Large-scale use needs pagination, retention, object storage and SQL aggregates.
- Aggregate click counts only. No per-day, referrer or device analytics; no visitor tracking.
- No rate limiter, idempotency keys, response cache or distributed cache in this version. Keep it local until abuse and capacity controls are implemented.
- Destination validation rejects local-style hosts and literal IPs, but is not a phishing detector or DNS-based network policy.
- Local Basic-auth accounts are demonstration identities, not independent organizational approvers. Use SSO and authorization policy for production.
- Audit chaining provides tamper evidence within the retained chain, not immutable audit storage or a compliance certification.
- The generated component has in-memory storage and sequential IDs. The real HTTP service uses secure random codes and durable SQL storage.
- Test failure injection is an explicit, bounded demonstration input. It cannot bypass validation or approval.
- No production release, external Git push or cloud hosting has been performed.

## AI assistance and ownership

This project was developed with AI assistance. Offline workflow agents are deterministic role-specific components. The model adapter, when configured, provides advisory design reasoning. Generated files and prose still require engineering review. The presenter should be able to explain the graph, concurrency, persistence boundaries, retry policy, approval binding and limitations without relying on generated claims.
