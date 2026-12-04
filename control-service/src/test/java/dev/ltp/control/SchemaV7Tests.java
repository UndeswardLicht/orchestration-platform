package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V7 migration (audit log, NFR-06) puts into the database itself: entries are never
 * changed, and deleted only by the retention job. Plain SQL on purpose, like {@link SchemaV1Tests}. Every
 * test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV7Tests {

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV3Tests rejections = new SchemaV3Tests();

    long entryId;

    @BeforeEach
    void anEntry() {
        entryId = jdbc.queryForObject(
                "insert into audit_log (action, actor_kind, actor, details) values ('run.started', 'USER', 'schema-v7',"
                        + " '{\"run\": 1}') returning id",
                Long.class);
    }

    @Test
    void migrationV7IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("7");
    }

    @Test
    void entriesCannotBeChanged() {
        rejected(() -> jdbc.update("update audit_log set actor = 'someone-else' where id = ?", entryId))
                .hasMessageContaining("the audit log is append-only (UPDATE");
    }

    @Test
    void entriesCannotBeDeletedOrTruncatedByOrdinaryStatements() {
        rejected(() -> jdbc.update("delete from audit_log where id = ?", entryId))
                .hasMessageContaining("the audit log is append-only (DELETE");
        rejected(() -> jdbc.execute("truncate audit_log")).hasMessageContaining("the audit log is append-only (TRUNCATE");
        assertThat(jdbc.queryForObject("select count(*) from audit_log where id = ?", Long.class, entryId)).isOne();
    }

    @Test
    void theRetentionJobsSwitchAllowsDeletesForTheRestOfItsTransactionOnly() {
        jdbc.execute("set local ltp.audit_purge = 'on'");
        assertThat(jdbc.update("delete from audit_log where id = ?", entryId)).isOne();

        jdbc.execute("set local ltp.audit_purge = 'off'");
        long another = jdbc.queryForObject(
                "insert into audit_log (action, actor_kind) values ('audit.purged', 'SYSTEM') returning id", Long.class);
        rejected(() -> jdbc.update("delete from audit_log where id = ?", another)).hasMessageContaining("append-only");
    }

    @Test
    void theSystemNamesNoActorAndEveryoneElseDoes() {
        assertThatCode(() -> jdbc.update("insert into audit_log (action, actor_kind) values ('audit.purged', 'SYSTEM')"))
                .doesNotThrowAnyException();
        rejected(() -> jdbc.update("insert into audit_log (action, actor_kind, actor) values ('audit.purged', 'SYSTEM', 'x')"))
                .hasMessageContaining("audit_log_actor_ck");
        rejected(() -> jdbc.update("insert into audit_log (action, actor_kind) values ('run.started', 'USER')"))
                .hasMessageContaining("audit_log_actor_ck");
        rejected(() -> jdbc.update("insert into audit_log (action, actor_kind) values ('auth.sign_in_failed', 'ANONYMOUS')"))
                .hasMessageContaining("audit_log_actor_ck");
        rejected(() -> jdbc.update("insert into audit_log (action, actor_kind, actor) values ('run.started', 'ROBOT', 'r2')"))
                .hasMessageContaining("actor_kind");
        rejected(() -> jdbc.update("insert into audit_log (action, actor_kind, actor) values ('run.started', 'USER', '')"))
                .hasMessageContaining("actor");
    }

    @ParameterizedTest
    @ValueSource(strings = {"run", "Run.started", "run.", ".started", "run started", "run.started!"})
    void anActionIsAreaDotVerbInLowerCase(String action) {
        rejected(() -> jdbc.update(
                        "insert into audit_log (action, actor_kind, actor) values (?, 'USER', 'schema-v7')", action))
                .hasMessageContaining("action");
    }

    @Test
    void detailsAreAJsonObjectThatKeepsItsKeyOrder() {
        rejected(() -> jdbc.update(
                        "insert into audit_log (action, actor_kind, actor, details) values ('run.started', 'USER', 'a', '[1]')"))
                .hasMessageContaining("details");
        long id = jdbc.queryForObject(
                "insert into audit_log (action, actor_kind, actor, details) values ('limits.changed', 'USER', 'a',"
                        + " '{\"maxRps\": \"1000->500\", \"k6Cpus\": \"1->2\"}') returning id",
                Long.class);
        assertThat(jdbc.queryForObject("select details::text from audit_log where id = ?", String.class, id))
                .isEqualTo("{\"maxRps\": \"1000->500\", \"k6Cpus\": \"1->2\"}");
    }

    private AbstractThrowableAssert<?, ? extends Throwable> rejected(Runnable statement) {
        rejections.jdbc = jdbc;
        return rejections.assertRejected(statement);
    }
}
