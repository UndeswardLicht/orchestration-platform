package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.sql.Savepoint;
import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V3 migration (run limits, US-22) puts into the database itself. Plain SQL on purpose,
 * like {@link SchemaV1Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV3Tests {

    static final String HASH = "{bcrypt}$2a$10$abcdefghijklmnopqrstuv";

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void migrationV3IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class))
                .contains("3");
        assertThat(jdbc.queryForList(
                        "select column_name from information_schema.columns where table_name = 'runs'", String.class))
                .contains("rps_limit");
    }

    @Test
    void eachWorkerOfARunNeedsAtLeastOneRequestPerSecondOfItsLimit() {
        long userId = jdbc.queryForObject(
                "insert into users (login, password_hash, role) values ('schema-v3-user', ?, 'DEVELOPER') returning id",
                Long.class, HASH);
        long scenarioId = jdbc.queryForObject(
                "insert into scenarios (name, created_by) values ('Schema v3 scenario', ?) returning id", Long.class, userId);
        long versionId = jdbc.queryForObject(
                "insert into scenario_versions (scenario_id, version, script, sha256, created_by)"
                        + " values (?, 1, 'export default function () {}', ?, ?) returning id",
                Long.class, scenarioId, "a".repeat(64), userId);
        String insert = "insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec,"
                + " worker_count, rps_limit, status, started_by, source)"
                + " values (" + versionId + ", 'http://demo-target:8090', 'demo-target', 'constant-vus', 10, 30, 4, %s,"
                + " 'QUEUED', " + userId + ", 'UI')";

        assertThatCode(() -> jdbc.update(insert.formatted("4"))).doesNotThrowAnyException();
        assertThatCode(() -> jdbc.update(insert.formatted("null"))).as("runs from before the limits").doesNotThrowAnyException();
        assertRejected(() -> jdbc.update(insert.formatted("3"))).hasMessageContaining("runs_rps_limit_ck");
    }

    @ParameterizedTest
    @CsvSource({"max_rps, 1", "max_rps, 100000", "max_duration_sec, 10", "max_duration_sec, 86400"})
    void limitsInRangeAreAccepted(String key, String value) {
        assertThatCode(() -> jdbc.update("update settings set value = ? where key = ?", value, key))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({
        "max_rps, 0", "max_rps, 100001", "max_rps, abc", "max_rps, -5", "max_rps, 1.5", "max_rps, ''",
        "max_duration_sec, 9", "max_duration_sec, 86401", "max_duration_sec, 30m"
    })
    void limitsThatAreNotANumberInRangeAreRejected(String key, String value) {
        assertRejected(() -> jdbc.update("update settings set value = ? where key = ?", value, key))
                .hasMessageContaining("settings_limits_ck");
    }

    @Test
    void otherSettingsAreNotChecked() {
        // k6_cpu and k6_mem_mb are checked since V4 (SchemaV4Tests)
        assertThatCode(() -> jdbc.update("update settings set value = '15' where key = 'warmup_sec'")).doesNotThrowAnyException();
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
        assertThat(rejection).as("the database should reject the statement").isNotNull();
        return assertThat(rejection);
    }
}
