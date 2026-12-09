# Architecture

The application has two responsibilities: serve persistent short links and coordinate reviewable engineering work. Controllers validate HTTP inputs; the link service owns link behavior; the workflow engine owns state transitions; JDBC stores links, run snapshots and audit events. Flyway owns schema changes.

```mermaid
flowchart TD
  R[Requirements] --> D[Design]
  D --> A{Implementation approval}
  A --> I[Implementation]
  I --> T[Compile and test]
  I --> DOC[Documentation]
  T --> JOIN{All dependencies passed}
  DOC --> JOIN
  JOIN --> RA{Release approval}
  RA --> REL[Approved artifact]
  T -->|Failure, budget remains| T
  T -->|Third failure| STOP[Safe stop]
  R -->|Ambiguous input| C[Human clarification]
  C --> R
  REL -->|Requirement change| R
  REL -->|Reviewer rollback| OLD[Prior approved revision]
```

## Scheduling and recovery

The dependency map in `WorkflowEngine.GRAPH` determines eligibility. A task needs every parent to pass; implementation and release also need an approval for the current revision. Each advance request executes one ready wave. Test and documentation run on separate worker threads, and results are merged only after both finish. Failed test work does not invalidate successful documentation.

Each task gets at most three attempts. The coordinator saves RUNNING before executing workers, then saves outcomes and the wave result. After a process interruption, a persisted RUNNING task is marked interrupted and safely replayed within the same budget. Tasks have no external side effects: generated source stays in the snapshot, compiler files live in a temporary directory, and release only updates a local artifact pointer. This makes replay practical without claiming exactly-once execution.

The coordinator uses a single in-process writer lock. Read APIs remain available, while mutation requests serialize. Stop takes effect between waves, not halfway through a compiler invocation. The supported deployment is one application instance. A distributed scheduler would require database leases, fencing tokens, optimistic concurrency and durable queues.

## Replanning and lineage

A requirement change increments the revision, archives previous candidate artifacts, resets all graph nodes and revokes both approvals. Since every node depends transitively on the requirement, invalidating the entire graph is appropriate. The previous approved release remains active until a replacement is approved. Brownfield work takes the source from a specified active approved baseline and records its digest.

Every state transition appends an actor, timestamp, revision, event type and detail. Task events include attempt number, elapsed time and output digest. Hash chaining detects edits and gaps in the stored event sequence. It does **not** prevent a database administrator from rewriting a whole chain or deleting the tail. Production audit evidence would need an independently stored signed checkpoint and append-only storage.

## Data and reliability

`short_link` stores the destination, expiry, disabled state and aggregate analytics. A conditional SQL update increments clicks atomically; no read-modify-write counter exists. This favors correct, durable counts over peak redirect throughput. Redirects send `Cache-Control: no-store` so clients do not bypass counting or expiry checks through cached permanent redirects. No visitor IP, user agent or referrer is retained.

`workflow_run` stores a JSON snapshot. `workflow_event` stores the hash chain. Snapshot and event writes share a database transaction. H2 is the zero-setup local path; PostgreSQL is configured through environment variables. Neither database is shared with another project.

## Security boundaries

- Author and reviewer have different roles; authors cannot call approval or rollback endpoints.
- Approvals bind to the exact revision and pending gate. Replanning invalidates them.
- Model output is advisory text. Only trusted Java templates are compiled; domain values have a strict character and size whitelist.
- There is no shell tool, arbitrary file path input, Git mutation, production deployment or external publication in the workflow.
- The API does not fetch destinations. Domain syntax checks do not guarantee a safe destination or protect a browser against malicious public sites or DNS changes.
- The local API uses Basic authentication, stateless sessions and no cookies. Use HTTPS and proper identity management before exposing it beyond loopback. CSRF is disabled for the API; a production browser application needs a separate session/CSRF design.

## Metrics

`GET /api/runs/metrics` reports counts, retries, rollbacks, mean recovery time and mean end-to-end latency. Terminal success rate is released / (released + failed), using current states; pending, stopped and rolled-back runs are excluded. Recovery time runs from the first observed task failure to successful release, including operator delay. End-to-end latency includes approval wait time. These are workflow metrics, not an HTTP performance benchmark.
