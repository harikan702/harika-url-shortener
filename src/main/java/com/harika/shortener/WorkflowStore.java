package com.harika.shortener;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class WorkflowStore {
    record AuditEvent(long sequence, String at, String actor, String type, String details,
                      String previousHash, String hash) { }
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    WorkflowStore(JdbcTemplate jdbc, ObjectMapper mapper) { this.jdbc = jdbc; this.mapper = mapper; }

    WorkflowRun get(String id) {
        var values = jdbc.query("SELECT snapshot FROM workflow_run WHERE id=?", (r, n) -> decode(r.getString(1)), id);
        if (values.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Run not found.");
        return values.get(0);
    }

    List<WorkflowRun> all() {
        return jdbc.query("SELECT snapshot FROM workflow_run ORDER BY updated_at DESC", (r, n) -> decode(r.getString(1)));
    }

    @Transactional
    public void save(WorkflowRun run, String actor, String type, String detail) {
        String snapshot = encode(run);
        int changed = jdbc.update("UPDATE workflow_run SET snapshot=?,updated_at=? WHERE id=?", snapshot, OffsetDateTime.now(), run.id);
        if (changed == 0) jdbc.update("INSERT INTO workflow_run(id,snapshot,updated_at) VALUES (?,?,?)", run.id, snapshot, OffsetDateTime.now());
        var events = events(run.id);
        String previous = events.isEmpty() ? "0".repeat(64) : events.get(events.size() - 1).hash();
        long sequence = events.size() + 1L;
        String at = Instant.now().toString();
        String details = "revision=" + run.revision + "; " + detail;
        String hash = digest(encode(List.of(run.id, sequence, at, actor, type, details, previous)));
        jdbc.update("INSERT INTO workflow_event(run_id,sequence_no,happened_at,actor,event_type,details,previous_hash,event_hash) VALUES (?,?,?,?,?,?,?,?)",
                run.id, sequence, at, actor, type, details, previous, hash);
    }

    List<AuditEvent> events(String id) {
        return jdbc.query("SELECT * FROM workflow_event WHERE run_id=? ORDER BY sequence_no", (r, n) -> new AuditEvent(
                r.getLong("sequence_no"), r.getString("happened_at"), r.getString("actor"), r.getString("event_type"),
                r.getString("details"), r.getString("previous_hash"), r.getString("event_hash")), id);
    }

    boolean verify(String id) {
        get(id);
        String previous = "0".repeat(64);
        long sequence = 1;
        for (var e : events(id)) {
            String expected = digest(encode(List.of(id, e.sequence(), e.at(), e.actor(), e.type(), e.details(), previous)));
            if (e.sequence() != sequence++ || !e.previousHash().equals(previous) || !expected.equals(e.hash())) return false;
            previous = e.hash();
        }
        return true;
    }

    String encode(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot serialize workflow.", e); }
    }

    private WorkflowRun decode(String json) {
        try { return mapper.readValue(json, WorkflowRun.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Cannot read stored workflow.", e); }
    }

    static String digest(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
