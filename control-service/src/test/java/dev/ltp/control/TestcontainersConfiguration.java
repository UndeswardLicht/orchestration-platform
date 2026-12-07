package dev.ltp.control;

import dev.ltp.control.target.FakeTargetNetwork;
import java.nio.file.Path;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * Real PostgreSQL for integration tests (same image as deploy/docker-compose.yml), with the same database
 * roles as production: the container runs deploy/postgres/initdb/10-ltp-roles.sh on start, Flyway migrates
 * as {@code ltp_migrator} and the application connects as {@code ltp_app}. The container's own superuser is
 * used by no test except {@link SchemaV10Tests}, which reads what only a superuser may see.
 *
 * <p>Target ownership checks (US-21) never reach the real network: {@link FakeTargetNetwork} answers them.
 * The run tests start runs against {@code demo-target}, so it is a verified target from the start.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    static final String MIGRATOR_PASSWORD = "it-migrator-password";
    static final String APP_PASSWORD = "it-app-password";
    static final String READONLY_PASSWORD = "it-readonly-password";

    /** Maven and the IDE run the tests in the module folder. */
    static final Path ROLES_SCRIPT = Path.of("..", "deploy", "postgres", "initdb", "10-ltp-roles.sh");

    @Bean
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer(DockerImageName.parse("postgres:18.7-alpine"))
                .withEnv("LTP_DB_MIGRATOR_PASSWORD", MIGRATOR_PASSWORD)
                .withEnv("LTP_DB_APP_PASSWORD", APP_PASSWORD)
                .withEnv("LTP_DB_READONLY_PASSWORD", READONLY_PASSWORD)
                .withCopyFileToContainer(
                        MountableFile.forHostPath(ROLES_SCRIPT, 0755), "/docker-entrypoint-initdb.d/10-ltp-roles.sh")
                .withCopyFileToContainer(
                        MountableFile.forClasspathResource("db/initdb/20-test-owner-switch.sql"),
                        "/docker-entrypoint-initdb.d/20-test-owner-switch.sql");
    }

    /** The two logins of application.yml, instead of the container's superuser. */
    @Bean
    DynamicPropertyRegistrar databaseLogins(PostgreSQLContainer postgres) {
        return registry -> {
            registry.add("spring.datasource.url", postgres::getJdbcUrl);
            registry.add("spring.datasource.username", () -> "ltp_app");
            registry.add("spring.datasource.password", () -> APP_PASSWORD);
            registry.add("spring.flyway.user", () -> "ltp_migrator");
            registry.add("spring.flyway.password", () -> MIGRATOR_PASSWORD);
        };
    }

    @Bean
    @Primary
    FakeTargetNetwork fakeTargetNetwork() {
        return new FakeTargetNetwork();
    }

    /** Token of the verified {@code demo-target} that the run tests load (43 base64url characters). */
    public static final String DEMO_TARGET_TOKEN = "integration-test-demo-target-token-xxxxxxxx";

    /**
     * {@code demo-target}, added by the admin and verified, once per test context (after {@code AdminSeeder}
     * created the admin). Committed, like the admin: tests must not delete it.
     */
    @Bean
    ApplicationListener<ApplicationReadyEvent> verifiedDemoTarget(JdbcTemplate jdbc) {
        return event -> jdbc.update("""
                insert into targets (host, token, created_by, created_at, verified_at, verified_by_method, last_check_at)
                select 'demo-target', ?, id, now(), now(), 'HTTP', now() from users
                where login = ? and deleted_at is null
                on conflict (host) where deleted_at is null do nothing""",
                DEMO_TARGET_TOKEN, IntegrationTest.ADMIN_LOGIN);
    }

    @Bean
    DatabaseOwner databaseOwner(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new DatabaseOwner(jdbc, transactions);
    }
}
