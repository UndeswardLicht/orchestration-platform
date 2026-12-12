package dev.ltp.control;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Database roles and privileges (V10, deploy/postgres/initdb/10-ltp-roles.sh): the application runs as
 * {@code ltp_app}, which is no superuser and may do exactly what the Control Service needs; Flyway's objects
 * belong to {@code ltp_owner}; {@code ltp_readonly} reads without secrets or personal data. Not
 * transactional: every refused statement fails before it changes anything.
 */
@IntegrationTest
class SchemaV10Tests {

    static final List<String> PRIVILEGES =
            List.of("SELECT", "INSERT", "UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER");

    /** The privileges of the application, table by table. A new table must be added here with its grants. */
    static final Map<String, Set<String>> APP = Map.ofEntries(
            entry("users", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("settings", Set.of("SELECT", "UPDATE")),
            entry("scenarios", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("scenario_versions", Set.of("SELECT", "INSERT")),
            entry("workers", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("runs", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("run_segments", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("run_segment_attempts", Set.of("SELECT", "INSERT")),
            entry("metric_points", Set.of("SELECT", "INSERT")),
            entry("run_metrics", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("run_summary", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("audit_log", Set.of("SELECT", "INSERT", "DELETE")),
            entry("targets", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("api_tokens", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("baselines", Set.of("SELECT", "INSERT", "UPDATE")),
            entry("rules", Set.of("SELECT", "INSERT", "UPDATE", "DELETE")),
            entry("verdicts", Set.of("SELECT", "INSERT")),
            entry("verdict_rule_results", Set.of("SELECT", "INSERT")));

    /** Columns the read-only role must not see: secrets and personal data. */
    static final Map<String, List<String>> HIDDEN_FROM_READERS = Map.of(
            "users", List.of("login", "email", "password_hash"),
            "workers", List.of("secret_hash"),
            "audit_log", List.of("actor", "ip", "details"),
            "targets", List.of("token", "created_by", "deleted_by"),
            "api_tokens", List.of("token_hash", "user_id", "name"),
            "baselines", List.of("set_by"),
            "rules", List.of("created_by", "updated_by"));

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PostgreSQLContainer postgres;

    @Test
    void migrationV10IsApplied() throws Exception {
        try (Connection superuser = postgres.createConnection("");
                Statement statement = superuser.createStatement();
                ResultSet applied = statement.executeQuery(
                        "select version from flyway_schema_history where success order by installed_rank")) {
            List<String> versions = new ArrayList<>();
            while (applied.next()) {
                versions.add(applied.getString(1));
            }
            assertThat(versions).contains("10");
        }
    }

    @Test
    void theApplicationConnectsAsLtpAppWhichIsNoSuperuser() {
        assertThat(jdbc.queryForObject("select current_user", String.class)).isEqualTo("ltp_app");
        assertThat(jdbc.queryForMap(
                        "select rolsuper, rolcreaterole, rolcreatedb, rolbypassrls from pg_roles where rolname = current_user"))
                .containsOnly(
                        entry("rolsuper", false),
                        entry("rolcreaterole", false),
                        entry("rolcreatedb", false),
                        entry("rolbypassrls", false));
    }

    @Test
    void noLtpLoginIsPrivilegedAndAllPasswordsAreScramHashes() throws Exception {
        try (Connection superuser = postgres.createConnection("");
                Statement statement = superuser.createStatement();
                ResultSet roles = statement.executeQuery("""
                        select rolname, rolcanlogin, rolsuper or rolcreaterole or rolcreatedb or rolreplication or rolbypassrls,
                               coalesce(rolpassword like 'SCRAM-SHA-256$%', false)
                        from pg_authid where rolname like 'ltp\\_%' order by rolname""")) {
            Map<String, List<Boolean>> found = new TreeMap<>();
            while (roles.next()) {
                found.put(roles.getString(1), List.of(roles.getBoolean(2), roles.getBoolean(3), roles.getBoolean(4)));
            }
            // login, privileged, SCRAM password
            assertThat(found).containsExactly(
                    entry("ltp_app", List.of(true, false, true)),
                    entry("ltp_app_read", List.of(false, false, false)),
                    entry("ltp_app_write", List.of(false, false, false)),
                    entry("ltp_migrator", List.of(true, false, true)),
                    entry("ltp_owner", List.of(false, false, false)),
                    entry("ltp_readonly", List.of(true, false, true)));
        }
    }

    @Test
    void flywayCreatedEveryTableAsTheOwnerRole() {
        assertThat(jdbc.queryForList(
                        "select tablename from pg_tables where schemaname = 'public' and tableowner <> 'ltp_owner'",
                        String.class))
                .isEmpty();
        assertThat(jdbc.queryForList(
                        "select proname from pg_proc where pronamespace = 'public'::regnamespace and pg_get_userbyid(proowner) <> 'ltp_owner'",
                        String.class))
                .isEmpty();
    }

    @Test
    void theApplicationHasExactlyThePrivilegesItNeeds() {
        List<String> tables = tables();
        assertThat(tables)
                .as("every table needs a decision on its grants (V10 and this test)")
                .containsExactlyInAnyOrderElementsOf(union(APP.keySet(), "flyway_schema_history"));

        Map<String, Set<String>> granted = new TreeMap<>();
        for (String table : tables) {
            Set<String> privileges = privileges("ltp_app", table);
            if (!privileges.isEmpty()) {
                granted.put(table, privileges);
            }
        }
        assertThat(granted).isEqualTo(new TreeMap<>(APP));
    }

    @Test
    void theReadOnlyRoleReadsEveryTableButNoSecretsOrPersonalData() {
        for (String table : APP.keySet()) {
            assertThat(privileges("ltp_readonly", table)).as(table).isSubsetOf("SELECT");
            assertThat(jdbc.queryForObject(
                            "select has_any_column_privilege('ltp_readonly', ?, 'SELECT')", Boolean.class, "public." + table))
                    .as(table)
                    .isTrue();
        }
        HIDDEN_FROM_READERS.forEach((table, columns) -> columns.forEach(column -> assertThat(jdbc.queryForObject(
                        "select has_column_privilege('ltp_readonly', ?, ?, 'SELECT')", Boolean.class, "public." + table, column))
                .as(table + "." + column)
                .isFalse()));
        assertThat(privileges("ltp_readonly", "flyway_schema_history")).isEmpty();
    }

    @Test
    void theApplicationCannotChangeTheSchema() {
        assertDenied(() -> jdbc.execute("create table it_not_allowed (id integer)"));
        assertDenied(() -> jdbc.execute("alter table runs add column it_not_allowed integer"));
        assertDenied(() -> jdbc.execute("drop table audit_log"));
    }

    @Test
    void theApplicationCannotDeleteHistoryOrChangeWhatNeverChanges() {
        assertDenied(() -> jdbc.update("delete from runs where id = -1"));
        assertDenied(() -> jdbc.update("delete from users where id = -1"));
        assertDenied(() -> jdbc.update("update scenario_versions set script = script where id = -1"));
        assertDenied(() -> jdbc.update("update audit_log set action = action where id = -1"));
        assertDenied(() -> jdbc.update("update metric_points set reqs = reqs where run_id = -1"));
        assertDenied(() -> jdbc.update("insert into settings (key, value) values ('it_not_allowed', '1')"));
        assertDenied(() -> jdbc.execute("truncate audit_log"));
        assertDenied(() -> jdbc.queryForList("select version from flyway_schema_history", String.class));
    }

    @Test
    void theReadOnlyLoginReadsButCannotWriteOrSeeHashes() throws Exception {
        try (Connection readonly = DriverManager.getConnection(
                        postgres.getJdbcUrl(), "ltp_readonly", TestcontainersConfiguration.READONLY_PASSWORD);
                Statement statement = readonly.createStatement()) {
            try (ResultSet runs = statement.executeQuery("select count(*) from runs")) {
                assertThat(runs.next()).isTrue();
            }
            try (ResultSet users = statement.executeQuery("select id, role from users")) {
                assertThat(users.next()).isTrue();
            }
            assertDenied(() -> statement.executeQuery("select password_hash from users"));
            assertDenied(() -> statement.executeQuery("select * from workers"));
            assertDenied(() -> statement.executeUpdate("update settings set value = value"));
            assertDenied(() -> statement.executeUpdate("delete from audit_log"));
        }
    }

    private List<String> tables() {
        return jdbc.queryForList("select tablename from pg_tables where schemaname = 'public'", String.class);
    }

    private Set<String> privileges(String role, String table) {
        Set<String> granted = new TreeSet<>();
        for (String privilege : PRIVILEGES) {
            if (Boolean.TRUE.equals(jdbc.queryForObject(
                    "select has_table_privilege(?, ?, ?)", Boolean.class, role, "public." + table, privilege))) {
                granted.add(privilege);
            }
        }
        return granted;
    }

    private static Set<String> union(Set<String> names, String another) {
        Set<String> all = new TreeSet<>(names);
        all.add(another);
        return all;
    }

    /** Refused for lack of a privilege (SQLSTATE 42501: "permission denied" or "must be owner"). */
    private static void assertDenied(ThrowingCallable statement) {
        assertThatThrownBy(statement).satisfies(e -> assertThat(sqlState(e)).isEqualTo("42501"));
    }

    private static String sqlState(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql) {
                return sql.getSQLState();
            }
        }
        return null;
    }
}
