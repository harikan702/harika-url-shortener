package com.harika.shortener;

import static com.harika.shortener.WorkflowRun.Stage.*;
import static com.harika.shortener.WorkflowRun.State.*;
import static com.harika.shortener.WorkflowRun.TaskState.*;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.stereotype.Service;

/** Single-writer coordinator. Each advance executes one ready wave and persists its join. */
@Service
class WorkflowEngine {
    static final Map<WorkflowRun.Stage, List<WorkflowRun.Stage>> GRAPH;
    static {
        var graph = new EnumMap<WorkflowRun.Stage, List<WorkflowRun.Stage>>(WorkflowRun.Stage.class);
        graph.put(REQUIREMENTS, List.of());
        graph.put(DESIGN, List.of(REQUIREMENTS));
        graph.put(IMPLEMENTATION, List.of(DESIGN));
        graph.put(TEST, List.of(IMPLEMENTATION));
        graph.put(DOCUMENTATION, List.of(IMPLEMENTATION));
        graph.put(RELEASE, List.of(TEST, DOCUMENTATION));
        GRAPH = java.util.Collections.unmodifiableMap(graph);
    }

    record TaskResult(WorkflowRun.Stage stage, Map<String, String> artifacts, long durationMs, String error) { }
    private final WorkflowStore store;
    private final ArtifactBuilder builder;
    private final ModelAdvisor advisor;
    private final ExecutorService workers = Executors.newFixedThreadPool(2);

    WorkflowEngine(WorkflowStore store, ArtifactBuilder builder, ModelAdvisor advisor) {
        this.store = store; this.builder = builder; this.advisor = advisor;
    }

    @PreDestroy void close() { workers.shutdownNow(); }

    synchronized WorkflowRun create(WorkflowController.CreateRun input, String actor) {
        validatePolicy(input.blockedHosts());
        var run = new WorkflowRun();
        run.id = UUID.randomUUID().toString();
        run.scenario = input.scenario();
        run.requirement = input.requirement();
        run.expiry = input.expiry();
        run.blockedHosts = normalizedHosts(input.blockedHosts());
        run.injectedTestFailures = input.injectedTestFailures();
        if (run.scenario == WorkflowRun.Scenario.BROWNFIELD) {
            if (input.baselineRunId() == null) throw new IllegalArgumentException("Brownfield requires a released baseline run.");
            var baseline = store.get(input.baselineRunId());
            var release = baseline.releases.get(baseline.activeReleaseRevision);
            if (release == null) throw new IllegalArgumentException("Baseline has no active approved release.");
            run.baselineRunId = baseline.id;
            run.baselineSource = release.get("GeneratedShortener.java");
        }
        if (run.scenario == WorkflowRun.Scenario.AMBIGUOUS) run.state = WAITING_CLARIFICATION;
        store.save(run, actor, "RUN_CREATED", "scenario=" + run.scenario + "; requirement=" + run.requirement);
        return run;
    }

    synchronized WorkflowRun advance(String id, String actor) {
        var run = store.get(id);
        if (run.state != READY) throw new IllegalStateException("Run is " + run.state + "; resolve its gate before advancing.");
        // RUNNING survives a process interruption. Since tasks have no external writes, replay is safe.
        for (var entry : run.tasks.entrySet()) {
            if (entry.getValue().state == RUNNING) {
                entry.getValue().state = WorkflowRun.TaskState.FAILED;
                entry.getValue().error = "Interrupted before wave commit; safe replay.";
                if (run.firstFailureAt == null) run.firstFailureAt = Instant.now();
                store.save(run, "coordinator", "INTERRUPTED_TASK", entry.getKey().name());
            }
        }
        var ready = GRAPH.keySet().stream().filter(stage -> run.tasks.get(stage).state != PASSED)
                .filter(stage -> GRAPH.get(stage).stream().allMatch(parent -> run.tasks.get(parent).state == PASSED)).toList();
        if (ready.isEmpty()) throw new IllegalStateException("No executable tasks.");
        for (var stage : ready) {
            if (run.tasks.get(stage).attempts >= 3) {
                run.state = WorkflowRun.State.FAILED;
                store.save(run, "coordinator", "SAFE_STOP", "Retry budget exhausted at " + stage);
                return run;
            }
        }
        if (ready.contains(IMPLEMENTATION) && !run.implementationApproved) return waitForApproval(run, "IMPLEMENTATION");
        if (ready.contains(RELEASE) && !run.releaseApproved) return waitForApproval(run, "RELEASE");

        boolean inject = ready.contains(TEST) && run.injectedTestFailures > 0;
        if (inject) run.injectedTestFailures--;
        for (var stage : ready) {
            var task = run.tasks.get(stage);
            if (task.attempts > 0) run.retries++;
            task.attempts++;
            task.state = RUNNING;
        }
        store.save(run, actor, "WAVE_STARTED", "stages=" + ready + "; inputDigest=" + WorkflowStore.digest(store.encode(run.artifacts)));
        var futures = ready.stream().map(stage -> CompletableFuture.supplyAsync(() -> execute(run, stage, inject), workers)).toList();
        // Workers only read the snapshot; merge outputs after every worker has joined.
        var results = futures.stream().map(CompletableFuture::join).toList();
        for (var result : results) {
            var task = run.tasks.get(result.stage());
            task.durationMs += result.durationMs();
            task.error = result.error();
            task.state = result.error() == null ? PASSED : WorkflowRun.TaskState.FAILED;
            if (result.error() == null) run.artifacts.putAll(result.artifacts());
            else if (run.firstFailureAt == null) run.firstFailureAt = Instant.now();
            store.save(run, result.stage().name().toLowerCase() + "-agent", result.error() == null ? "TASK_PASSED" : "TASK_FAILED",
                    result.stage() + "; attempt=" + task.attempts + "; durationMs=" + result.durationMs()
                            + "; outputDigest=" + WorkflowStore.digest(store.encode(result.artifacts()))
                            + (result.error() == null ? "" : "; error=" + result.error()));
        }
        boolean exhausted = run.tasks.values().stream().anyMatch(task -> task.state == WorkflowRun.TaskState.FAILED && task.attempts >= 3);
        if (exhausted) run.state = WorkflowRun.State.FAILED;
        if (run.tasks.get(RELEASE).state == PASSED) {
            run.state = RELEASED;
            run.completedAt = Instant.now();
            run.activeReleaseRevision = run.revision;
            run.releases.put(run.revision, new LinkedHashMap<>(run.artifacts));
            if (run.firstFailureAt != null) run.recoveryMs = Duration.between(run.firstFailureAt, run.completedAt).toMillis();
        }
        store.save(run, "coordinator", exhausted ? "SAFE_STOP" : "WAVE_COMPLETED", "state=" + run.state);
        return run;
    }

    synchronized WorkflowRun clarify(String id, WorkflowController.Clarification input, String actor) {
        var run = store.get(id);
        if (run.state != WAITING_CLARIFICATION) throw new IllegalStateException("Run is not waiting for clarification.");
        validatePolicy(input.blockedHosts());
        run.clarification = input.answer();
        run.expiry = input.expiry();
        run.blockedHosts = normalizedHosts(input.blockedHosts());
        run.state = READY;
        store.save(run, actor, "REQUIREMENT_CLARIFIED", input.answer());
        return run;
    }

    synchronized WorkflowRun approve(String id, WorkflowController.Approval input, String actor) {
        var run = store.get(id);
        if (run.state != WAITING_APPROVAL || input.revision() != run.revision || !input.gate().equals(run.pendingApproval)) {
            throw new IllegalStateException("Approval must match the pending gate and current revision.");
        }
        if ("IMPLEMENTATION".equals(run.pendingApproval)) run.implementationApproved = true;
        else run.releaseApproved = true;
        run.pendingApproval = null;
        run.state = READY;
        store.save(run, actor, "APPROVED", "gate=" + input.gate() + "; reason=" + input.reason());
        return run;
    }

    synchronized WorkflowRun replan(String id, WorkflowController.Replan input, String actor) {
        var run = store.get(id);
        validatePolicy(input.blockedHosts());
        // Archive the superseded work for review, including incomplete and failed revisions.
        var history = new LinkedHashMap<String, String>();
        run.artifacts.forEach((name, content) -> { if (name.startsWith("history/")) history.put(name, content); });
        run.artifacts.forEach((name, content) -> { if (!name.startsWith("history/")) history.put("history/r" + run.revision + "/" + name, content); });
        run.artifacts = history;
        run.revision++;
        run.requirement = input.requirement();
        run.expiry = input.expiry();
        run.blockedHosts = normalizedHosts(input.blockedHosts());
        run.implementationApproved = false;
        run.releaseApproved = false;
        run.pendingApproval = null;
        run.completedAt = null;
        run.clarification = null;
        run.state = run.scenario == WorkflowRun.Scenario.AMBIGUOUS ? WAITING_CLARIFICATION : READY;
        for (var stage : GRAPH.keySet()) run.tasks.put(stage, new WorkflowRun.Task());
        store.save(run, actor, "REPLANNED", "All requirement-dependent tasks invalidated; previous approvals revoked; requirement=" + input.requirement());
        return run;
    }

    synchronized WorkflowRun stop(String id, String actor) {
        var run = store.get(id);
        if (run.state == RELEASED || run.state == ROLLED_BACK) throw new IllegalStateException("Use rollback for a released run.");
        run.state = STOPPED;
        run.pendingApproval = null;
        store.save(run, actor, "STOPPED", "No further waves allowed. Replan is required to resume.");
        return run;
    }

    synchronized WorkflowRun rollback(String id, WorkflowController.Rollback input, String actor) {
        var run = store.get(id);
        if (input.targetRevision() != 0 && !run.releases.containsKey(input.targetRevision())) {
            throw new IllegalArgumentException("Target must be a previously approved release or zero to withdraw.");
        }
        if (input.targetRevision() == run.activeReleaseRevision) throw new IllegalStateException("Target release is already active.");
        run.activeReleaseRevision = input.targetRevision();
        run.rollbacks++;
        run.state = ROLLED_BACK;
        run.pendingApproval = null;
        run.implementationApproved = false;
        run.releaseApproved = false;
        store.save(run, actor, "ROLLED_BACK", "activeRelease=" + input.targetRevision() + "; reason=" + input.reason());
        return run;
    }

    private WorkflowRun waitForApproval(WorkflowRun run, String gate) {
        run.state = WAITING_APPROVAL;
        run.pendingApproval = gate;
        store.save(run, "coordinator", "APPROVAL_REQUIRED", gate);
        return run;
    }

    private TaskResult execute(WorkflowRun run, WorkflowRun.Stage stage, boolean inject) {
        long start = System.nanoTime();
        try {
            Map<String, String> artifacts = switch (stage) {
                case REQUIREMENTS -> Map.of("requirements.md", "# Requirement\n\n" + run.requirement
                        + "\n\nClarification: " + (run.clarification == null ? "None supplied" : run.clarification)
                        + "\n\nScope: bounded Java domain component. Features: expiry=" + run.expiry + "; blockedHosts=" + run.blockedHosts
                        + "\n\nAcceptance: create and resolve links; exact click counts; reject invalid schemes; enforce selected expiry/domain rules.\n"
                        + "Assumptions: in-memory generated component; durable Spring API is the host; release means approved downloadable artifact, not production deployment.\n");
                case DESIGN -> {
                    var advice = advisor.review(run.artifacts.get("requirements.md"));
                    yield Map.of("design.md", "# Design review\n\nMode: " + advice.mode() + "\n\n" + advice.text()
                            + "\n\nDependencies: " + GRAPH + "\n\nImpacted symbols: GeneratedShortener.EXPIRY, BLOCKED, create, resolve; validation harness.\n"
                            + "Baseline: " + (run.baselineRunId == null ? "greenfield template" : run.baselineRunId + ", SHA-256 " + WorkflowStore.digest(run.baselineSource))
                            + "\nPolicy: no arbitrary shell, no model-authored executable code, no remote publication. Implementation and release require reviewer approval.\n");
                }
                case IMPLEMENTATION -> {
                    String source = builder.source(run);
                    var result = new LinkedHashMap<String, String>();
                    result.put("GeneratedShortener.java", source);
                    result.put("change-summary.md", "# Change\n\nExpiry enabled: " + run.expiry + "\nBlocked domains: " + run.blockedHosts
                            + "\nSource SHA-256: " + WorkflowStore.digest(source) + "\n"
                            + (run.baselineSource == null ? "New component.\n" : "Existing released component modified; only EXPIRY and BLOCKED constants are changed.\n"));
                    if (run.baselineSource != null) result.put("baseline/GeneratedShortener.java", run.baselineSource);
                    yield result;
                }
                case TEST -> {
                    if (inject) throw new IllegalStateException("Injected validation failure (demo control).");
                    yield builder.validate(run.artifacts.get("GeneratedShortener.java"), run.expiry, run.blockedHosts);
                }
                case DOCUMENTATION -> Map.of("README.md", "# Generated URL shortener component\n\nCompile with `javac --release 17 GeneratedShortener.java GeneratedShortenerTest.java`, then run `java GeneratedShortenerTest`.\n"
                        + "Instantiate GeneratedShortener; call create(url, expiresAt), resolve(code, now), and clicks(code). Timestamps are caller-supplied epoch milliseconds; zero disables expiry.\n"
                        + "Expiry=" + run.expiry + "; blocked domains=" + run.blockedHosts + ".\n"
                        + "In-memory storage and sequential IDs are deliberate component-demo limits. This artifact is not the persistent Spring HTTP service.\n"
                        + "Review requirements.md, design.md, change-summary.md and test-report.txt before release.\n");
                case RELEASE -> {
                    String source = run.artifacts.get("GeneratedShortener.java");
                    if (!run.releaseApproved || !run.artifacts.getOrDefault("test-report.txt", "").contains(WorkflowStore.digest(source))) {
                        throw new IllegalStateException("Release requires approval and validation for the exact source digest.");
                    }
                    yield Map.of("release.json", store.encode(Map.of("runId", run.id, "revision", run.revision,
                            "sourceSha256", WorkflowStore.digest(source), "status", "APPROVED_ARTIFACT", "deployment", "NONE")));
                }
            };
            return new TaskResult(stage, artifacts, Duration.ofNanos(System.nanoTime() - start).toMillis(), null);
        } catch (Exception e) {
            return new TaskResult(stage, Map.of(), Duration.ofNanos(System.nanoTime() - start).toMillis(), e.getMessage());
        }
    }

    private static void validatePolicy(List<String> hosts) {
        if (hosts != null && (hosts.size() > 25 || hosts.stream().anyMatch(host -> host == null || !host.matches("[a-zA-Z0-9][a-zA-Z0-9.-]{0,240}\\.[a-zA-Z]{2,20}")))) {
            throw new IllegalArgumentException("Supply at most 25 plain domain names, without URLs or wildcards.");
        }
    }

    private static List<String> normalizedHosts(List<String> hosts) {
        return hosts == null ? new ArrayList<>() : new ArrayList<>(hosts.stream().map(host -> host.toLowerCase(java.util.Locale.ROOT)).distinct().toList());
    }
}
