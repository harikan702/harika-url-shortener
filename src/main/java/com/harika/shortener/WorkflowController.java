package com.harika.shortener;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/runs")
@Tag(name = "Engineering workflows")
class WorkflowController {
    record CreateRun(@NotNull WorkflowRun.Scenario scenario, @NotBlank @Size(max = 4000) String requirement,
                     boolean expiry, List<String> blockedHosts, String baselineRunId,
                     @Min(0) @Max(3) int injectedTestFailures) { }
    record Clarification(@NotBlank @Size(max = 4000) String answer, boolean expiry, List<String> blockedHosts) { }
    record Approval(@Min(1) int revision, @NotBlank String gate, @NotBlank @Size(max = 1000) String reason) { }
    record Replan(@NotBlank @Size(max = 4000) String requirement, boolean expiry, List<String> blockedHosts) { }
    record Rollback(@Min(0) int targetRevision, @NotBlank @Size(max = 1000) String reason) { }

    private final WorkflowEngine engine;
    private final WorkflowStore store;
    WorkflowController(WorkflowEngine engine, WorkflowStore store) { this.engine = engine; this.store = store; }

    @PostMapping
    @Operation(summary = "Create a greenfield, brownfield or ambiguous engineering run")
    ResponseEntity<WorkflowRun> create(@Valid @RequestBody CreateRun input, Principal user) {
        var run = engine.create(input, user.getName());
        return ResponseEntity.created(java.net.URI.create("/api/runs/" + run.id)).body(run);
    }

    @GetMapping List<WorkflowRun> list() { return store.all(); }
    @GetMapping("/{id}") WorkflowRun get(@PathVariable String id) { return store.get(id); }
    @GetMapping("/graph") Map<WorkflowRun.Stage, List<WorkflowRun.Stage>> graph() { return WorkflowEngine.GRAPH; }

    @PostMapping("/{id}/advance")
    @Operation(summary = "Execute one ready graph wave, then persist the join")
    WorkflowRun advance(@PathVariable String id, Principal user) { return engine.advance(id, user.getName()); }

    @PostMapping("/{id}/clarify")
    WorkflowRun clarify(@PathVariable String id, @Valid @RequestBody Clarification input, Principal user) {
        return engine.clarify(id, input, user.getName());
    }

    @PostMapping("/{id}/approve")
    @Operation(summary = "Approve the exact pending gate and revision (reviewer only)")
    WorkflowRun approve(@PathVariable String id, @Valid @RequestBody Approval input, Principal user) {
        return engine.approve(id, input, user.getName());
    }

    @PostMapping("/{id}/replan")
    WorkflowRun replan(@PathVariable String id, @Valid @RequestBody Replan input, Principal user) {
        return engine.replan(id, input, user.getName());
    }

    @PostMapping("/{id}/stop")
    WorkflowRun stop(@PathVariable String id, Principal user) { return engine.stop(id, user.getName()); }

    @PostMapping("/{id}/rollback")
    WorkflowRun rollback(@PathVariable String id, @Valid @RequestBody Rollback input, Principal user) {
        return engine.rollback(id, input, user.getName());
    }

    @GetMapping("/{id}/events")
    List<WorkflowStore.AuditEvent> events(@PathVariable String id) { store.get(id); return store.events(id); }

    @GetMapping("/{id}/audit-verification")
    Map<String, Boolean> verify(@PathVariable String id) { return Map.of("valid", store.verify(id)); }

    @GetMapping("/metrics")
    Map<String, Object> metrics() {
        var runs = store.all();
        long released = runs.stream().filter(run -> run.state == WorkflowRun.State.RELEASED).count();
        long failed = runs.stream().filter(run -> run.state == WorkflowRun.State.FAILED).count();
        var recovered = runs.stream().filter(run -> run.recoveryMs != null).toList();
        var completed = runs.stream().filter(run -> run.completedAt != null).toList();
        return Map.of("totalRuns", runs.size(), "releasedRuns", released, "failedRuns", failed,
                "terminalSuccessRate", released + failed == 0 ? 0 : (double) released / (released + failed),
                "retries", runs.stream().mapToInt(run -> run.retries).sum(),
                "rollbacks", runs.stream().mapToInt(run -> run.rollbacks).sum(),
                "meanRecoveryMs", recovered.stream().mapToLong(run -> run.recoveryMs).average().orElse(0),
                "meanEndToEndMs", completed.stream().mapToLong(run -> Duration.between(run.createdAt, run.completedAt).toMillis()).average().orElse(0),
                "measuredAt", Instant.now());
    }

    @GetMapping(value = "/{id}/artifacts", produces = "application/zip")
    @Operation(summary = "Download the active approved release, or current candidate with candidate=true")
    ResponseEntity<byte[]> artifacts(@PathVariable String id, @RequestParam(defaultValue = "false") boolean candidate) throws java.io.IOException {
        var run = store.get(id);
        Map<String, String> files = candidate ? run.artifacts : run.releases.get(run.activeReleaseRevision);
        if (files == null) throw new IllegalStateException("No active release. Use candidate=true to review work in progress.");
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return ResponseEntity.ok().header("Content-Disposition", "attachment; filename=harika-" + id + (candidate ? "-candidate" : "-r" + run.activeReleaseRevision) + ".zip").body(bytes.toByteArray());
    }
}
