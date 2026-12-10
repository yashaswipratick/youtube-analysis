package com.youtube.analytics.service.progress;

import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.PreparedStatement;
import com.datastax.oss.driver.api.core.cql.Row;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.DependsOn;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Cassandra store for the creator's progress history, partitioned by owner and kind. */
@Repository
@DependsOn("cassandraSchemaInitializer")
public class ProgressStore {

    /** MANUAL_REACH: impressions and click-through rate typed in from YouTube Studio, per video. */
    public enum Kind { SPEAKING, CHECKUP, WEEK, WEEK_ACTIONS, MANUAL_REACH }

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final CqlSession session;
    private final ObjectMapper mapper;
    private final PreparedStatement upsert;
    private final PreparedStatement list;
    private final PreparedStatement get;
    private final PreparedStatement deletePartition;

    public ProgressStore(CqlSession session, ObjectMapper mapper) {
        this.session = session;
        this.mapper = mapper;
        this.upsert = session.prepare("""
                INSERT INTO "youtube_analytics".progress_record_by_owner (owner_id, kind, subject_id, payload, recorded_at)
                VALUES (?, ?, ?, ?, ?)
                """);
        this.list = session.prepare("""
                SELECT subject_id, payload, recorded_at FROM "youtube_analytics".progress_record_by_owner
                WHERE owner_id=? AND kind=?
                """);
        this.get = session.prepare("""
                SELECT payload, recorded_at FROM "youtube_analytics".progress_record_by_owner
                WHERE owner_id=? AND kind=? AND subject_id=?
                """);
        this.deletePartition = session.prepare("""
                DELETE FROM "youtube_analytics".progress_record_by_owner WHERE owner_id=? AND kind=?
                """);
    }

    public void save(String ownerId, Kind kind, String subjectId, Map<String, Object> payload) {
        require(ownerId, subjectId);
        session.execute(upsert.bind(ownerId, kind.name(), subjectId, write(payload), Instant.now()));
    }

    /** Every snapshot of one kind; each map carries its subjectId and recordedAt. */
    public List<Map<String, Object>> list(String ownerId, Kind kind) {
        require(ownerId, "-");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Row row : session.execute(list.bind(ownerId, kind.name()))) {
            Map<String, Object> m = read(row.getString("payload"));
            m.put("subjectId", row.getString("subject_id"));
            Instant at = row.getInstant("recorded_at");
            m.put("recordedAt", at == null ? null : at.toString());
            out.add(m);
        }
        return out;
    }

    public Optional<Map<String, Object>> get(String ownerId, Kind kind, String subjectId) {
        require(ownerId, subjectId);
        Row row = session.execute(get.bind(ownerId, kind.name(), subjectId)).one();
        return row == null ? Optional.empty() : Optional.of(read(row.getString("payload")));
    }

    public void deleteAllForOwner(String ownerId) {
        require(ownerId, "-");
        for (Kind kind : Kind.values()) session.execute(deletePartition.bind(ownerId, kind.name()));
    }

    private static void require(String ownerId, String subjectId) {
        if (ownerId == null || ownerId.isBlank()) throw new IllegalArgumentException("owner is required");
        if (subjectId == null || subjectId.isBlank() || subjectId.length() > 200) throw new IllegalArgumentException("invalid subject id");
    }

    private String write(Map<String, Object> payload) {
        try { return mapper.writeValueAsString(payload); }
        catch (JsonProcessingException e) { throw new IllegalStateException("Could not store progress snapshot", e); }
    }

    private Map<String, Object> read(String json) {
        try { return json == null ? new LinkedHashMap<>() : mapper.readValue(json, MAP_TYPE); }
        catch (JsonProcessingException e) { return new LinkedHashMap<>(); }
    }
}
