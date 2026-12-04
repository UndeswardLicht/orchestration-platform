package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V5 migration (per-second metrics, T-05) puts into the database itself. Plain SQL on
 * purpose, like {@link SchemaV1Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV5Tests {

    static final String HASH = "{bcrypt}$2a$10$abcdefghijklmnopqrstuv";

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV3Tests rejections = new SchemaV3Tests();

    long runId;
    long segmentId;

    @BeforeEach
    void aRunWithOneSegment() {
        long userId = jdbc.queryForObject(
                "insert into users (login, password_hash, role) values ('schema-v5-user', ?, 'DEVELOPER') returning id",
                Long.class, HASH);
        long scenarioId = jdbc.queryForObject(
                "insert into scenarios (name, created_by) values ('Schema v5 scenario', ?) returning id", Long.class, userId);
        long versionId = jdbc.queryForObject(
                "insert into scenario_versions (scenario_id, version, script, sha256, created_by)"
                        + " values (?, 1, 'export default function () {}', ?, ?) returning id",
                Long.class, scenarioId, "a".repeat(64), userId);
        runId = jdbc.queryForObject(
                "insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count,"
                        + " rps_limit, k6_cpus, k6_mem_mb, status, started_by, source)"
                        + " values (?, 'http://demo-target:8090', 'demo-target', 'constant-vus', 10, 30, 1, 1000, 1, 512,"
                        + " 'QUEUED', ?, 'UI') returning id",
                Long.class, versionId, userId);
        long workerId = jdbc.queryForObject(
                "insert into workers (name, status, cpus, mem_mb, version, secret_hash, last_heartbeat_at, registered_at)"
                        + " values ('schema-v5-worker', 'BUSY', 2, 4096, '0.1.0', 'x', now(), now()) returning id",
                Long.class);
        segmentId = jdbc.queryForObject(
                "insert into run_segments (run_id, idx, segment, sequence, worker_id, status, assigned_at)"
                        + " values (?, 0, '0:1', '0,1', ?, 'ASSIGNED', now()) returning id",
                Long.class, runId, workerId);
    }

    @Test
    void migrationV5IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("5");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'metric_points'", String.class))
                .contains("metric_points_pkey", "metric_points_run_second_idx");
    }

    @Test
    void oneRowPerSegmentAttemptAndSecond() {
        assertThatCode(() -> insert(1, "'2026-11-30T10:00:07Z'", "'\\x01'", 1, 0, 1)).doesNotThrowAnyException();
        assertThatCode(() -> insert(1, "'2026-11-30T10:00:08Z'", "'\\x01'", 1, 0, 1)).doesNotThrowAnyException();
        assertThatCode(() -> insert(2, "'2026-11-30T10:00:07Z'", "'\\x01'", 1, 0, 1)).as("another attempt").doesNotThrowAnyException();
        rejected(() -> insert(1, "'2026-11-30T10:00:07Z'", "'\\x01'", 1, 0, 1)).hasMessageContaining("metric_points_pkey");
    }

    @Test
    void theRulesOfARow() {
        rejected(() -> insert(1, "'2026-11-30T10:00:07.5Z'", "'\\x01'", 1, 0, 1)).as("a whole second").hasMessageContaining("check");
        rejected(() -> insert(1, "'2026-11-30T10:00:07Z'", "''", 1, 0, 1)).as("an empty digest").hasMessageContaining("check");
        rejected(() -> insert(1, "'2026-11-30T10:00:07Z'", "'\\x01'", -1, 0, 1)).hasMessageContaining("check");
        rejected(() -> insert(1, "'2026-11-30T10:00:07Z'", "'\\x01'", 1, -1, 1)).hasMessageContaining("check");
        rejected(() -> insert(1, "'2026-11-30T10:00:07Z'", "'\\x01'", 1, 0, -1)).hasMessageContaining("check");
        rejected(() -> insert(0, "'2026-11-30T10:00:07Z'", "'\\x01'", 1, 0, 1)).hasMessageContaining("check");
        rejected(() -> jdbc.update("insert into metric_points (run_segment_id, attempt, second, run_id, digest, reqs, failed, vus)"
                        + " values (999999999, 1, '2026-11-30T10:00:07Z', ?, '\\x01', 1, 0, 1)", runId))
                .as("an unknown segment").hasMessageContaining("fkey");
    }

    private void insert(int attempt, String second, String digest, long reqs, long failed, int vus) {
        jdbc.update("insert into metric_points (run_segment_id, attempt, second, run_id, digest, reqs, failed, vus)"
                + " values (?, ?, " + second + ", ?, " + digest + "::bytea, ?, ?, ?)", segmentId, attempt, runId, reqs, failed, vus);
    }

    private AbstractThrowableAssert<?, ? extends Throwable> rejected(Runnable statement) {
        rejections.jdbc = jdbc;
        return rejections.assertRejected(statement);
    }
}
