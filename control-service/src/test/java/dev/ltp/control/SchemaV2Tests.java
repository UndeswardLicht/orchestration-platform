package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.sql.Savepoint;
import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V2 migration (runs, US-03) puts into the database itself. Plain SQL on purpose, like
 * {@link SchemaV1Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV2Tests {

    static final String HASH = "{bcrypt}$2a$10$abcdefghijklmnopqrstuv";

    @Autowired
    JdbcTemplate jdbc;

    long userId;
    long versionId;
    long workerId;

    @BeforeEach
    void createVersionAndWorker() {
        userId = jdbc.queryForObject(
                "insert into users (login, password_hash, role) values ('schema-v2-user', ?, 'DEVELOPER') returning id",
                Long.class, HASH);
        long scenarioId = jdbc.queryForObject(
                "insert into scenarios (name, created_by) values ('Schema v2 scenario', ?) returning id", Long.class, userId);
        versionId = jdbc.queryForObject(
                "insert into scenario_versions (scenario_id, version, script, sha256, created_by)"
                        + " values (?, 1, 'export default function () {}', ?, ?) returning id",
                Long.class, scenarioId, "a".repeat(64), userId);
        workerId = insertWorker("schema-v2-worker");
    }

    @Test
    void migrationV2IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class))
                .contains("2");
        assertThat(jdbc.queryForList(
                        "select table_name from information_schema.tables where table_schema = 'public'", String.class))
                .contains("runs", "run_segments");
    }

    @Test
    void eachProfileTypeHasExactlyItsOwnFields() {
        assertThatCode(() -> insertRun("'constant-vus'", "10", "null", "null", "null")).doesNotThrowAnyException();
        assertThatCode(() -> insertRun("'constant-arrival-rate'", "null", "400", "50", "100")).doesNotThrowAnyException();

        assertRejected(() -> insertRun("'constant-vus'", "null", "null", "null", "null"))
                .hasMessageContaining("runs_profile_fields_ck");
        assertRejected(() -> insertRun("'constant-vus'", "10", "400", "null", "null"))
                .hasMessageContaining("runs_profile_fields_ck");
        assertRejected(() -> insertRun("'constant-arrival-rate'", "null", "400", "null", "null"))
                .hasMessageContaining("runs_profile_fields_ck");
        assertRejected(() -> insertRun("'ramping-vus'", "10", "null", "null", "null"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertRejected(() -> insertRun("'constant-arrival-rate'", "null", "400", "50", "10"))
                .as("maxVus below preAllocatedVus")
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void onlyAFailedRunHasAFailureReason() {
        long runId = insertRun("'constant-vus'", "10", "null", "null", "null");

        assertRejected(() -> jdbc.update("update runs set status = 'FAILED', finished_at = now() where id = ?", runId))
                .hasMessageContaining("runs_failure_reason_ck");
        assertRejected(() -> jdbc.update("update runs set failure_reason = 'x' where id = ?", runId))
                .hasMessageContaining("runs_failure_reason_ck");
        assertThatCode(() -> jdbc.update(
                        "update runs set status = 'FAILED', failure_reason = 'x', finished_at = now() where id = ?", runId))
                .doesNotThrowAnyException();
    }

    @Test
    void aRunningRunHasAStartAndAnEndedRunAnEnd() {
        long runId = insertRun("'constant-vus'", "10", "null", "null", "null");

        assertRejected(() -> jdbc.update("update runs set status = 'RUNNING' where id = ?", runId))
                .hasMessageContaining("runs_started_ck");
        assertRejected(() -> jdbc.update("update runs set status = 'COMPLETED', started_at = now() where id = ?", runId))
                .hasMessageContaining("runs_finished_ck");
    }

    @Test
    void targetUrlMustBeHttpAndTheHostLowerCase() {
        assertRejected(() -> jdbc.update(runInsert("'ftp://demo-target'", "'demo-target'")))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertRejected(() -> jdbc.update(runInsert("'http://Demo-Target'", "'Demo-Target'")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void aWorkerHoldsAtMostOneActiveSegment() {
        long first = insertRun("'constant-vus'", "10", "null", "null", "null");
        long second = insertRun("'constant-vus'", "10", "null", "null", "null");
        insertSegment(first, "ASSIGNED");

        assertRejected(() -> insertSegment(second, "RUNNING"))
                .hasMessageContaining("run_segments_one_active_per_worker_uq");

        jdbc.update("update run_segments set status = 'FINISHED', finished_at = now() where run_id = ?", first);
        assertThatCode(() -> insertSegment(second, "ASSIGNED")).doesNotThrowAnyException();
    }

    @Test
    void segmentPositionsAreUniquePerRun() {
        long runId = insertRun("'constant-vus'", "10", "null", "null", "null");
        insertSegment(runId, "FINISHED");
        long other = insertWorker("schema-v2-worker-2");

        assertRejected(() -> jdbc.update(
                        "insert into run_segments (run_id, idx, segment, sequence, worker_id, status, assigned_at)"
                                + " values (?, 0, '0:1', '0,1', ?, 'ASSIGNED', now())",
                        runId, other))
                .hasMessageContaining("run_segments_run_idx_uq");
    }

    // --- helpers ----------------------------------------------------------------------------------

    long insertRun(String type, String vus, String rate, String preAllocated, String maxVus) {
        return jdbc.queryForObject(
                "insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, rate,"
                        + " pre_allocated_vus, max_vus, duration_sec, worker_count, status, started_by, source)"
                        + " values (" + versionId + ", 'http://demo-target:8090', 'demo-target', " + type + ", " + vus
                        + ", " + rate + ", " + preAllocated + ", " + maxVus + ", 30, 1, 'QUEUED', " + userId
                        + ", 'UI') returning id",
                Long.class);
    }

    String runInsert(String url, String host) {
        return "insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec,"
                + " worker_count, status, started_by, source) values (" + versionId + ", " + url + ", " + host
                + ", 'constant-vus', 10, 30, 1, 'QUEUED', " + userId + ", 'UI')";
    }

    void insertSegment(long runId, String status) {
        boolean ended = status.equals("FINISHED") || status.equals("FAILED");
        jdbc.update(
                "insert into run_segments (run_id, idx, segment, sequence, worker_id, status, assigned_at, finished_at)"
                        + " values (?, 0, '0:1', '0,1', ?, ?, now(), " + (ended ? "now()" : "null") + ")",
                runId, workerId, status);
    }

    long insertWorker(String name) {
        return jdbc.queryForObject(
                "insert into workers (name, status, cpus, mem_mb, version, secret_hash, last_heartbeat_at)"
                        + " values (?, 'ONLINE', 2, 4096, 'dev', 'hash', now()) returning id",
                Long.class, name);
    }

    /** Runs a statement the database should reject, inside a savepoint (see {@link SchemaV1Tests}). */
    AbstractThrowableAssert<?, ? extends Throwable> assertRejected(Runnable statement) {
        DataAccessException rejection = jdbc.execute((ConnectionCallback<DataAccessException>) con -> {
            Savepoint savepoint = con.setSavepoint();
            try {
                statement.run();
                con.releaseSavepoint(savepoint);
                return null;
            } catch (DataAccessException e) {
                con.rollback(savepoint);
                return e;
            }
        });
        return assertThat(rejection).as("the database should reject the statement").isNotNull();
    }
}
