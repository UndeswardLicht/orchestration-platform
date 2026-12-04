package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V6 migration (cluster seconds, run summary, warm-up; US-10) puts into the database itself.
 * Plain SQL on purpose, like {@link SchemaV1Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV6Tests {

    static final String HASH = "{bcrypt}$2a$10$abcdefghijklmnopqrstuv";

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV3Tests rejections = new SchemaV3Tests();

    long runId;

    @BeforeEach
    void aRun() {
        long userId = jdbc.queryForObject(
                "insert into users (login, password_hash, role) values ('schema-v6-user', ?, 'DEVELOPER') returning id",
                Long.class, HASH);
        long scenarioId = jdbc.queryForObject(
                "insert into scenarios (name, created_by) values ('Schema v6 scenario', ?) returning id", Long.class, userId);
        long versionId = jdbc.queryForObject(
                "insert into scenario_versions (scenario_id, version, script, sha256, created_by)"
                        + " values (?, 1, 'export default function () {}', ?, ?) returning id",
                Long.class, scenarioId, "a".repeat(64), userId);
        runId = jdbc.queryForObject(
                "insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count,"
                        + " rps_limit, k6_cpus, k6_mem_mb, warmup_sec, status, started_by, source)"
                        + " values (?, 'http://demo-target:8090', 'demo-target', 'constant-vus', 10, 30, 1, 1000, 1, 512, 10,"
                        + " 'QUEUED', ?, 'UI') returning id",
                Long.class, versionId, userId);
    }

    @Test
    void migrationV6IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("6");
        assertThat(jdbc.queryForList("select column_name from information_schema.columns where table_name = 'runs'", String.class))
                .contains("warmup_sec");
    }

    @Test
    void aRunsWarmUpIsZeroToTenMinutesOrUnknown() {
        assertThatCode(() -> jdbc.update("update runs set warmup_sec = 0 where id = ?", runId)).doesNotThrowAnyException();
        assertThatCode(() -> jdbc.update("update runs set warmup_sec = 600 where id = ?", runId)).doesNotThrowAnyException();
        assertThatCode(() -> jdbc.update("update runs set warmup_sec = null where id = ?", runId)).doesNotThrowAnyException();
        rejected(() -> jdbc.update("update runs set warmup_sec = 601 where id = ?", runId)).hasMessageContaining("warmup_sec");
    }

    @ParameterizedTest
    @CsvSource({"0, true", "10, true", "600, true", "601, false", "-1, false", "1.5, false", "abc, false"})
    void theWarmUpSettingIsAWholeNumberFromZeroToSixHundred(String value, boolean accepted) {
        Runnable update = () -> jdbc.update("update settings set value = ? where key = 'warmup_sec'", value);
        if (accepted) {
            assertThatCode(update::run).doesNotThrowAnyException();
        } else {
            rejected(update).hasMessageContaining("settings_limits_ck");
        }
    }

    @Test
    void oneClusterRowPerRunAndWholeSecond() {
        String insert = "insert into run_metrics (run_id, second, workers, reqs, failed, vus, digest, updated_at)"
                + " values (?, %s, 1, 10, 0, 5, '\\x01'::bytea, now())";
        assertThatCode(() -> jdbc.update(insert.formatted("'2026-11-30T10:00:07Z'"), runId)).doesNotThrowAnyException();
        rejected(() -> jdbc.update(insert.formatted("'2026-11-30T10:00:07Z'"), runId)).hasMessageContaining("run_metrics_pkey");
        rejected(() -> jdbc.update(insert.formatted("'2026-11-30T10:00:08.5Z'"), runId)).hasMessageContaining("check");
    }

    @Test
    void aSummaryIsOnePerRunWithAnErrorRateFromZeroToOne() {
        String insert = "insert into run_summary (run_id, window_from, window_to, seconds, warmup_left_out, reqs, failed, rps,"
                + " error_rate, digest, partial, points, computed_at)"
                + " values (?, '2026-11-30T10:00:10Z', '2026-11-30T10:00:29Z', 20, true, 100, 1, 5, %s, '\\x01'::bytea, false, 20, now())";
        rejected(() -> jdbc.update(insert.formatted("1.5"), runId)).hasMessageContaining("check");
        assertThatCode(() -> jdbc.update(insert.formatted("0.01"), runId)).doesNotThrowAnyException();
        rejected(() -> jdbc.update(insert.formatted("0.01"), runId)).hasMessageContaining("run_summary_pkey");
    }

    private AbstractThrowableAssert<?, ? extends Throwable> rejected(Runnable statement) {
        rejections.jdbc = jdbc;
        return rejections.assertRejected(statement);
    }
}
