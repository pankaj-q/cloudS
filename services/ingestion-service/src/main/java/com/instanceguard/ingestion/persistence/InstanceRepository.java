package com.instanceguard.ingestion.persistence;

import com.instanceguard.ingestion.domain.Instance;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;

@Repository
public class InstanceRepository {

    private static final TypeReference<Map<String, String>> TAGS_TYPE = new TypeReference<>() {
    };

    private final JdbcClient jdbcClient;
    private final JsonMapper jsonMapper;

    public InstanceRepository(JdbcClient jdbcClient, JsonMapper jsonMapper) {
        this.jdbcClient = jdbcClient;
        this.jsonMapper = jsonMapper;
    }

    /** Idempotent registration: inserts or replaces metadata while preserving {@code registered_at}. */
    public Instance upsert(String instanceId, String hostname, String region, String os,
                           Map<String, String> tags, Instant now) {
        String tagsJson = jsonMapper.writeValueAsString(tags);
        OffsetDateTime timestamp = OffsetDateTime.ofInstant(now, ZoneOffset.UTC);
        return jdbcClient.sql("""
                        INSERT INTO ingestion.instances
                            (instance_id, hostname, region, os, tags, registered_at, last_seen_at, updated_at)
                        VALUES (:instanceId, :hostname, :region, :os, CAST(:tags AS jsonb), :now, :now, :now)
                        ON CONFLICT (instance_id) DO UPDATE SET
                            hostname     = EXCLUDED.hostname,
                            region       = EXCLUDED.region,
                            os           = EXCLUDED.os,
                            tags         = EXCLUDED.tags,
                            updated_at   = EXCLUDED.updated_at
                        RETURNING instance_id, hostname, region, os, tags, registered_at, last_seen_at
                        """)
                .param("instanceId", instanceId)
                .param("hostname", hostname)
                .param("region", region)
                .param("os", os)
                .param("tags", tagsJson)
                .param("now", timestamp)
                .query(this::mapRow)
                .single();
    }

    public Optional<Instance> findById(String instanceId) {
        return jdbcClient.sql("""
                        SELECT instance_id, hostname, region, os, tags, registered_at, last_seen_at
                        FROM ingestion.instances
                        WHERE instance_id = :instanceId
                        """)
                .param("instanceId", instanceId)
                .query(this::mapRow)
                .optional();
    }

    public boolean exists(String instanceId) {
        return jdbcClient.sql("SELECT EXISTS (SELECT 1 FROM ingestion.instances WHERE instance_id = :instanceId)")
                .param("instanceId", instanceId)
                .query(Boolean.class)
                .single();
    }

    private Instance mapRow(ResultSet rs, int rowNum) throws SQLException {
        String tagsJson = rs.getString("tags");
        Map<String, String> tags = tagsJson == null ? Map.of() : jsonMapper.readValue(tagsJson, TAGS_TYPE);
        return new Instance(
                rs.getString("instance_id"),
                rs.getString("hostname"),
                rs.getString("region"),
                rs.getString("os"),
                tags,
                rs.getObject("registered_at", OffsetDateTime.class).toInstant(),
                rs.getObject("last_seen_at", OffsetDateTime.class).toInstant());
    }
}
