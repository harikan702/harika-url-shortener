# Harika URL Shortener

A Java 17 / Spring Boot service with durable short links and a governed engineering workflow. The workflow turns a requirement and explicit feature choices into a reviewed Java component, compiles it, checks its behavior, and publishes a versioned artifact bundle.

## Run locally

Install a **JDK 17 or newer**, then run from this directory:

```powershell
.\run.cmd
```

The launcher downloads Maven if needed, runs the tests, builds the executable JAR, and starts the application. Initial setup requires internet access. Maven and its dependency cache stay inside this project.

- Swagger UI: http://localhost:8080/swagger-ui/index.html
- OpenAPI: http://localhost:8080/v3/api-docs
- Health: http://localhost:8080/actuator/health
- Database: `data/harika.mv.db`, created automatically by Flyway on first startup

Click **Authorize** in Swagger. Local accounts:

| User | Default local password | Permissions |
|---|---|---|
| `author` | `local-author-change-me` | Manage links, create and advance workflows, clarify, replan, stop |
| `reviewer` | `local-reviewer-change-me` | Read artifacts, approve gates, roll back releases |

Override `AUTHOR_PASSWORD` and `REVIEWER_PASSWORD` before sharing an environment. The default listener is loopback only. These demonstration accounts do not represent production identity management. Swagger authorization must be switched to reviewer for approvals, then back to author to advance.

To build separately:

```powershell
.\mvnw.cmd verify
java -jar target\harika-url-shortener-1.0.0.jar
```

On Linux/macOS with Maven installed: `mvn verify`, then the same `java -jar` command.

## Try a short link

In Swagger, call `POST /api/links` as author:

```json
{
  "destination": "https://example.com/guide",
  "alias": "harika-guide",
  "expiresAt": null
}
```

Open the returned `shortUrl`. `GET /api/links/{code}` returns the click count and last access time. `HEAD /s/{code}` checks a redirect without counting a click. `DELETE /api/links/{code}` disables a link. Unknown links return 404; expired or disabled links return 410; conflicting aliases return 409. Destinations must be HTTP(S) URLs with public-style domain names, without embedded credentials or literal IP addresses. The service never fetches target URLs.

## Demonstrate the engineering workflow

```powershell
powershell -ExecutionPolicy Bypass -File scripts\demo.ps1
```

The script runs greenfield, brownfield and ambiguous scenarios. It prints candidate artifacts and pauses for a human approval at each gate. The greenfield run deliberately fails validation once to demonstrate bounded recovery. The brownfield run modifies the exact source from the first approved release. The ambiguous run waits for a concrete domain policy.

The same steps are exposed in Swagger:

1. Create a run with `POST /api/runs`.
2. Call `/advance` to execute one ready graph wave. Repeat until a gate or terminal state is reached.
3. For `WAITING_CLARIFICATION`, supply `/clarify` with an answer and explicit feature choices.
4. For `WAITING_APPROVAL`, inspect the candidate, then use reviewer credentials with `/approve`. Supply the current `revision`, exact `pendingApproval`, and a reason.
5. Advance as author until `RELEASED`. Download `/artifacts`; inspect `/events` and `/audit-verification`.

Example greenfield request:

```json
{
  "scenario": "GREENFIELD",
  "requirement": "Build a URL shortener with redirects and aggregate click counts",
  "expiry": false,
  "blockedHosts": [],
  "injectedTestFailures": 1
}
```

`/replan` starts a new revision, invalidates dependent work and revokes prior approvals. It preserves the active approved release while the replacement is being reviewed. `/rollback` switches to an earlier approved revision, or revision zero to withdraw the release. Neither action deploys software or changes existing short links.

## What the agents do

| Agent | Responsibility | Evidence |
|---|---|---|
| Requirements | Record intent, clarification, explicit feature choices and acceptance criteria | `requirements.md` |
| Design | Identify the component, impacted symbols, baseline and risks | `design.md` |
| Implementation | Generate a bounded Java component or modify a released baseline | `GeneratedShortener.java`, change summary |
| Validation | Compile the actual source and execute behavior checks | `test-report.txt` tied to a source digest |
| Documentation | Produce setup and usage instructions in parallel with validation | Artifact `README.md` |
| Release | Require successful dependencies, exact-source validation and reviewer approval | `release.json`, versioned ZIP |

The default mode uses deterministic agents for repeatability and needs no model credentials. It is a **bounded workflow prototype**, not an autonomous coding agent capable of arbitrary repository changes. The generated component uses in-memory storage; the hosting Spring API uses the persistent database. Generated artifacts are never dynamically installed into the running API.

Optional model-assisted design review is available through an OpenAI-compatible chat completion endpoint:

```powershell
$env:AGENT_URL = 'https://your-approved-provider.example/v1/chat/completions'
$env:AGENT_MODEL = 'your-model-name'
$env:AGENT_API_KEY = 'your-key'
```

Configure a provider only if it is appropriate to send the requirement text to that provider. Model responses are advisory: they cannot approve a gate, execute a command or supply executable code. Timeouts and invalid responses produce a recorded deterministic fallback. The model adapter has a 5-second connection timeout and a 20-second request timeout. Credentials are read from the environment and are never included in artifacts.

## Separate PostgreSQL database

The default H2 database is already isolated to this directory. For PostgreSQL, install Docker and run:

```powershell
$env:HARIKA_DB_PASSWORD = 'choose-a-local-password'
docker compose up -d --wait
$env:DB_URL = 'jdbc:postgresql://localhost:5434/harika_url_shortener'
$env:DB_USER = 'harika'
$env:DB_PASSWORD = $env:HARIKA_DB_PASSWORD
.\run.cmd
```

Compose creates a dedicated database and volume, exposed only on loopback port 5434. Flyway applies the same schema. `docker compose down` stops PostgreSQL and preserves data. Do not add `-v` unless you intend to delete this project's database volume. The PostgreSQL configuration is provided separately from the default H2 validation path.

## Project layout

```text
src/main/java/com/harika/shortener/  API, persistence, workflow and policy code
src/main/resources/db/migration/   Versioned database schema
src/test/java/com/harika/shortener/ API and orchestration tests
scripts/                          Windows build/run and interactive demo
docs/                             Architecture, scenario guide, decisions and verification
```

See [architecture](docs/architecture.md), [scenario walkthrough](docs/scenarios.md), [engineering decisions](docs/decisions.md), and [verification](docs/verification.md). CI runs `mvn verify`; it does not deploy or publish releases.
