package com.harika.shortener;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class WorkflowRun {
    public enum Scenario { GREENFIELD, BROWNFIELD, AMBIGUOUS }
    public enum State { READY, WAITING_CLARIFICATION, WAITING_APPROVAL, FAILED, STOPPED, RELEASED, ROLLED_BACK }
    public enum TaskState { PENDING, RUNNING, PASSED, FAILED }
    public enum Stage { REQUIREMENTS, DESIGN, IMPLEMENTATION, TEST, DOCUMENTATION, RELEASE }

    public static class Task {
        public TaskState state = TaskState.PENDING;
        public int attempts;
        public long durationMs;
        public String error;
    }

    public String id;
    public Scenario scenario;
    public String requirement;
    public String clarification;
    public String baselineRunId;
    public String baselineSource;
    public boolean expiry;
    public List<String> blockedHosts = new ArrayList<>();
    public int revision = 1;
    public State state = State.READY;
    public String pendingApproval;
    public boolean implementationApproved;
    public boolean releaseApproved;
    public Instant createdAt = Instant.now();
    public Instant completedAt;
    public Instant firstFailureAt;
    public Long recoveryMs;
    public int retries;
    public int rollbacks;
    public int injectedTestFailures;
    public int activeReleaseRevision;
    public Map<Stage, Task> tasks = new LinkedHashMap<>();
    public Map<String, String> artifacts = new LinkedHashMap<>();
    public Map<Integer, Map<String, String>> releases = new LinkedHashMap<>();

    public WorkflowRun() {
        for (Stage stage : Stage.values()) tasks.put(stage, new Task());
    }
}
