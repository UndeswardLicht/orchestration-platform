package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V4 migration (k6 container resources, US-08) puts into the database itself. Plain SQL on
 * purpose, like {@link SchemaV1Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV4Tests {

    static final String HASH = "{bcrypt}$2a$10$abcdefghijklmnopqrstuv";

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV3Tests rejections = new SchemaV3Tests();

    @Test
    void migrationV4IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class))
                .contains("4");
        assertThat(jdbc.queryForList(
                        "select column_name from information_schema.columns where table_name = 'runs'", String.class))
                .contains("k6_cpus", "k6_mem_mb");
    }

    @Test
    void aRunHasBothK6ResourcesInRangeOrNeither() {
        String insert = insertRun();

        assertThatCode(() -> jdbc.update(insert.formatted("1.00", "512"))).doesNotThrowAnyException();
        assertThatCode(() -> jdbc.update(insert.formatted("0.1", "128"))).doesNotThrowAnyException();
        assertThatCode(() -> jdbc.update(insert.formatted("16", "65536"))).doesNotThrowAnyException();
        assertThatCode(() -> jdbc.update(insert.formatted("null", "null"))).as("runs from before V4").doesNotThrowAnyException();
        for (String[] wrong : new String[][] {{"1", "null"}, {"null", "512"}, {"0.05", "512"}, {"16.5", "512"}, {"1", "127"}, {"1", "65537"}}) {
            rejected(() -> jdbc.update(insert.formatted(wrong[0], wrong[1]))).hasMessageContaining("runs_k6_limits_ck");
        }
    }

    @ParameterizedTest
    @CsvSource({"k6_cpu, 0.1", "k6_cpu, 1.0", "k6_cpu, 2.5", "k6_cpu, 16", "k6_cpu, 0.25", "k6_mem_mb, 128", "k6_mem_mb, 65536"})
    void k6ResourcesInRangeAreAccepted(String key, String value) {
        assertThatCode(() -> jdbc.update("update settings set value = ? where key = ?", value, key)).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @CsvSource({
        "k6_cpu, 0", "k6_cpu, 0.05", "k6_cpu, 16.5", "k6_cpu, 1.255", "k6_cpu, abc", "k6_cpu, -1", "k6_cpu, ''", "k6_cpu, 1e1",
        "k6_mem_mb, 127", "k6_mem_mb, 65537", "k6_mem_mb, 512MB", "k6_mem_mb, 1.5"
    })
    void k6ResourcesThatAreNotANumberInRangeAreRejected(String key, String value) {
        rejected(() -> jdbc.update("update settings set value = ? where key = ?", value, key))
                .hasMessageContaining("settings_limits_ck");
    }

    @Test
    void theV3RulesStillHold() {
        rejected(() -> jdbc.update("update settings set value = '100001' where key = 'max_rps'")).hasMessageContaining("settings_limits_ck");
        rejected(() -> jdbc.update("update settings set value = '9' where key = 'max_duration_sec'")).hasMessageContaining("settings_limits_ck");
    }

    @Test
    void theDefaultsFromV1PassTheNewRule() {
        assertThat(jdbc.queryForList("select value from settings where key in ('k6_cpu', 'k6_mem_mb') order by key", String.class))
                .hasSize(2);
        assertThatCode(() -> jdbc.update("update settings set value = value where key in ('k6_cpu', 'k6_mem_mb')"))
                .doesNotThrowAnyException();
    }

    private org.assertj.core.api.AbstractThrowableAssert<?, ? extends Throwable> rejected(Runnable statement) {
        rejections.jdbc = jdbc;
        return rejections.assertRejected(statement);
    }

    private String insertRun() {
        long userId = jdbc.queryForObject(
                "insert into users (login, password_hash, role) values ('schema-v4-user', ?, 'DEVELOPER') returning id",
                Long.class, HASH);
        long scenarioId = jdbc.queryForObject(
                "insert into scenarios (name, created_by) values ('Schema v4 scenario', ?) returning id", Long.class, userId);
        long versionId = jdbc.queryForObject(
                "insert into scenario_versions (scenario_id, version, script, sha256, created_by)"
                        + " values (?, 1, 'export default function () {}', ?, ?) returning id",
                Long.class, scenarioId, "a".repeat(64), userId);
        return "insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec,"
                + " worker_count, rps_limit, k6_cpus, k6_mem_mb, status, started_by, source)"
                + " values (" + versionId + ", 'http://demo-target:8090', 'demo-target', 'constant-vus', 10, 30, 2, 1000, %s, %s,"
                + " 'QUEUED', " + userId + ", 'UI')";
    }
}
