package com.harika.shortener;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:workflows;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class WorkflowEngineTest {
    @Autowired WorkflowEngine engine;
    @Autowired WorkflowStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    WorkflowRun create(int failures) {
        return engine.create(new WorkflowController.CreateRun(WorkflowRun.Scenario.GREENFIELD,
                "Create a URL shortener", false, List.of(), null, failures), "author");
    }

    WorkflowRun finish(WorkflowRun run) {
        for (int i = 0; i < 20; i++) {
            if (run.state == WorkflowRun.State.RELEASED || run.state == WorkflowRun.State.FAILED) return run;
            if (run.state == WorkflowRun.State.WAITING_APPROVAL) {
                run = engine.approve(run.id, new WorkflowController.Approval(run.revision, run.pendingApproval, "Reviewed artifacts and validation"), "reviewer");
            } else run = engine.advance(run.id, "author");
        }
        throw new AssertionError("Workflow did not reach a terminal state");
    }

    @Test void greenfieldCompilesTestsAndReleasesWithAuditTrail() {
        var run = finish(create(0));
        assertThat(run.state).isEqualTo(WorkflowRun.State.RELEASED);
        assertThat(run.artifacts.get("test-report.txt")).contains("PASS: Java 17 compilation");
        assertThat(run.activeReleaseRevision).isEqualTo(1);
        assertThat(store.verify(run.id)).isTrue();
        assertThat(store.events(run.id).stream().filter(e -> e.type().equals("APPROVED"))).hasSize(2);
        assertThat(store.events(run.id)).anyMatch(e -> e.type().equals("WAVE_STARTED") && e.details().contains("[TEST, DOCUMENTATION]"));
    }

    @Test void brownfieldUsesAReleasedSourceAndAddsExpiry() {
        var baseline = finish(create(0));
        var change = engine.create(new WorkflowController.CreateRun(WorkflowRun.Scenario.BROWNFIELD,
                "Add expiry at the exact timestamp boundary", true, List.of(), baseline.id, 0), "author");
        change = finish(change);
        assertThat(change.state).isEqualTo(WorkflowRun.State.RELEASED);
        assertThat(change.artifacts.get("baseline/GeneratedShortener.java")).isEqualTo(baseline.artifacts.get("GeneratedShortener.java"));
        assertThat(change.artifacts.get("GeneratedShortener.java")).contains("EXPIRY = true");
        assertThat(baseline.artifacts.get("GeneratedShortener.java")).contains("EXPIRY = false");
    }

    @Test void ambiguousRequirementCannotExecuteUntilClarified() {
        var run = engine.create(new WorkflowController.CreateRun(WorkflowRun.Scenario.AMBIGUOUS,
                "Prevent abuse", false, List.of(), null, 0), "author");
        String id = run.id;
        assertThatThrownBy(() -> engine.advance(id, "author")).isInstanceOf(IllegalStateException.class);
        run = engine.clarify(id, new WorkflowController.Clarification("Block malware.test and its subdomains; do not fetch destinations", false, List.of("malware.test")), "author");
        run = finish(run);
        assertThat(run.state).isEqualTo(WorkflowRun.State.RELEASED);
        assertThat(run.artifacts.get("test-report.txt")).contains("1 entries, including subdomains");
    }

    @Test void retriesOnlyFailedTaskAndTracksRecovery() {
        var run = finish(create(1));
        assertThat(run.state).isEqualTo(WorkflowRun.State.RELEASED);
        assertThat(run.retries).isEqualTo(1);
        assertThat(run.tasks.get(WorkflowRun.Stage.TEST).attempts).isEqualTo(2);
        assertThat(run.tasks.get(WorkflowRun.Stage.DOCUMENTATION).attempts).isEqualTo(1);
        assertThat(run.recoveryMs).isNotNull();
    }

    @Test void exhaustedRetriesSafeStopWithoutRelease() {
        var run = finish(create(3));
        assertThat(run.state).isEqualTo(WorkflowRun.State.FAILED);
        assertThat(run.tasks.get(WorkflowRun.Stage.TEST).attempts).isEqualTo(3);
        assertThat(run.releases).isEmpty();
        assertThatThrownBy(() -> engine.advance(run.id, "author")).isInstanceOf(IllegalStateException.class);
    }

    @Test void replanInvalidatesApprovalsAndPreservesPreviousRelease() {
        var run = finish(create(0));
        String id = run.id;
        run = engine.replan(id, new WorkflowController.Replan("Add expiration", true, List.of()), "author");
        assertThat(run.revision).isEqualTo(2);
        assertThat(run.implementationApproved).isFalse();
        assertThat(run.releaseApproved).isFalse();
        assertThat(run.activeReleaseRevision).isEqualTo(1);
        assertThat(run.artifacts).containsKey("history/r1/GeneratedShortener.java");
        engine.advance(id, "author");
        engine.advance(id, "author");
        engine.advance(id, "author");
        assertThatThrownBy(() -> engine.approve(id, new WorkflowController.Approval(1, "IMPLEMENTATION", "Stale approval"), "reviewer"))
                .isInstanceOf(IllegalStateException.class);
        run = finish(store.get(id));
        assertThat(run.activeReleaseRevision).isEqualTo(2);
        run = engine.rollback(id, new WorkflowController.Rollback(1, "Return to known-good release"), "reviewer");
        assertThat(run.state).isEqualTo(WorkflowRun.State.ROLLED_BACK);
        assertThat(run.activeReleaseRevision).isEqualTo(1);
        assertThat(run.releases.get(1).get("GeneratedShortener.java")).contains("EXPIRY = false");
    }

    @Test void stoppedRunCannotAdvance() {
        var run = create(0);
        engine.stop(run.id, "author");
        assertThatThrownBy(() -> engine.advance(run.id, "author")).isInstanceOf(IllegalStateException.class);
    }

    @Test void persistedInterruptedTaskIsReplayedWithinBudget() {
        var run = create(0);
        run.tasks.get(WorkflowRun.Stage.REQUIREMENTS).state = WorkflowRun.TaskState.RUNNING;
        run.tasks.get(WorkflowRun.Stage.REQUIREMENTS).attempts = 1;
        store.save(run, "test", "INTERRUPTION_FIXTURE", "Simulate process exit before join");
        run = finish(store.get(run.id));
        assertThat(run.state).isEqualTo(WorkflowRun.State.RELEASED);
        assertThat(run.retries).isEqualTo(1);
    }

    @Test void auditVerificationDetectsEditedEvents() {
        var run = create(0);
        assertThat(store.verify(run.id)).isTrue();
        jdbc.update("UPDATE workflow_event SET details='altered' WHERE run_id=? AND sequence_no=1", run.id);
        assertThat(store.verify(run.id)).isFalse();
    }

    @Test void authorCannotApproveAndCandidatesAreDownloadable() throws Exception {
        var run = create(0);
        mvc.perform(post("/api/runs/" + run.id + "/approve").with(user("author").roles("AUTHOR"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1,\"gate\":\"IMPLEMENTATION\",\"reason\":\"Self approve\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/runs/" + run.id + "/artifacts").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/runs/" + run.id + "/artifacts?candidate=true").with(user("reviewer").roles("REVIEWER")))
                .andExpect(status().isOk()).andExpect(content().contentType("application/zip"));
    }

    @Test void policyRejectsCodeInjectionThroughDomainNames() {
        assertThatThrownBy(() -> engine.create(new WorkflowController.CreateRun(WorkflowRun.Scenario.GREENFIELD,
                "Bad policy", false, List.of("example.com\"; System.exit(0);"), null, 0), "author"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
