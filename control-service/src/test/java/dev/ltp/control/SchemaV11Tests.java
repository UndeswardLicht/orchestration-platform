package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V11 migration (target ownership verification, US-21) puts into the database itself. Plain
 * SQL on purpose, like {@link SchemaV9Tests}; user, version and runs come from {@link SchemaV2Tests}'
 * helpers. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV11Tests {

    static final String TOKEN = "Ab3_-".repeat(8) + "xyz";

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV2Tests v2 = new SchemaV2Tests();

    @BeforeEach
    void aUserAndAVersion() {
        v2.jdbc = jdbc;
        v2.createVersionAndWorker();
    }

    @Test
    void migrationV11IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("11");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'targets'", String.class))
                .as("every foreign key is indexed, and one live target per host")
                .contains("targets_host_live_uq", "targets_created_by_idx", "targets_deleted_by_idx");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'runs'", String.class))
                .contains("runs_target_idx");
    }

    @Test
    void aHostIsLowerCaseWithoutSchemePortOrPath() {
        assertThatCode(() -> insert("api.schema-v11.test", TOKEN)).doesNotThrowAnyException();
        assertThatCode(() -> insert("10.0.0.5", token('b'))).doesNotThrowAnyException();
        for (String host : new String[] {"Api.schema-v11.test", "http://x.test", "x.test:8090", "x.test/path", "a@x.test", "", "-x.test", "x.test."}) {
            v2.assertRejected(() -> insert(host, token('c'))).as(host).hasMessageContaining("targets_host_check");
        }
    }

    @Test
    void theTokenIs43Base64UrlCharactersAndUnique() {
        insert("one.schema-v11.test", TOKEN);

        v2.assertRejected(() -> insert("two.schema-v11.test", TOKEN)).hasMessageContaining("targets_token_key");
        v2.assertRejected(() -> insert("two.schema-v11.test", "short")).hasMessageContaining("targets_token_check");
        v2.assertRejected(() -> insert("two.schema-v11.test", "=".repeat(43))).hasMessageContaining("targets_token_check");
    }

    @Test
    void oneLiveTargetPerHostButADeletedHostMayBeAddedAgain() {
        long first = insert("same.schema-v11.test", TOKEN);

        v2.assertRejected(() -> insert("same.schema-v11.test", token('d'))).hasMessageContaining("targets_host_live_uq");

        v2.assertRejected(() -> jdbc.update("update targets set deleted_at = now() where id = ?", first))
                .as("who deleted it is recorded")
                .hasMessageContaining("targets_deleted_ck");
        jdbc.update("update targets set deleted_at = now(), deleted_by = ? where id = ?", v2.userId, first);
        assertThatCode(() -> insert("same.schema-v11.test", token('d'))).doesNotThrowAnyException();
    }

    @Test
    void aVerifiedTargetNamesItsMethodAndWasChecked() {
        long id = insert("verified.schema-v11.test", TOKEN);

        v2.assertRejected(() -> jdbc.update("update targets set verified_at = now(), last_check_at = now() where id = ?", id))
                .hasMessageContaining("targets_verified_ck");
        v2.assertRejected(() -> jdbc.update("update targets set verified_at = now(), verified_by_method = 'HTTP' where id = ?", id))
                .hasMessageContaining("targets_checked_ck");
        v2.assertRejected(() -> jdbc.update(
                        "update targets set verified_at = now(), verified_by_method = 'FTP', last_check_at = now() where id = ?", id))
                .hasMessageContaining("targets_verified_by_method_check");
        assertThatCode(() -> jdbc.update(
                        "update targets set verified_at = now(), verified_by_method = 'DNS', last_check_at = now() where id = ?", id))
                .doesNotThrowAnyException();
    }

    @Test
    void aRunsTargetHasTheRunsHost() {
        long demo = insert("schema-v11-demo", TOKEN);
        long other = insert("other.schema-v11.test", token('e'));
        long run = jdbc.queryForObject(
                v2.runInsert("'http://schema-v11-demo:8090'", "'schema-v11-demo'") + " returning id", Long.class);

        assertThatCode(() -> jdbc.update("update runs set target_id = ? where id = ?", demo, run)).doesNotThrowAnyException();
        v2.assertRejected(() -> jdbc.update("update runs set target_id = ? where id = ?", other, run))
                .hasMessageContaining("runs_target_fk");
        v2.assertRejected(() -> jdbc.update("update runs set target_id = -1 where id = ?", run))
                .hasMessageContaining("runs_target_fk");
        assertThatCode(() -> jdbc.update("update runs set target_id = null where id = ?", run))
                .as("runs from before US-21 have no target")
                .doesNotThrowAnyException();
    }

    private long insert(String host, String token) {
        return jdbc.queryForObject(
                "insert into targets (host, token, created_by) values (?, ?, ?) returning id", Long.class, host, token, v2.userId);
    }

    private static String token(char c) {
        return String.valueOf(c).repeat(43);
    }
}
