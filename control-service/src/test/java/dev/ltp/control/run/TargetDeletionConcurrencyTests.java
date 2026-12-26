package dev.ltp.control.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ltp.control.DatabaseOwner;
import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.auth.User;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.target.TargetService;
import dev.ltp.control.worker.WorkerService;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * DEF-14, the race: a target is deleted while a run against it is being started but not saved yet. The delete waits
 * for the start and then cancels that run too; otherwise it would load a host that nobody allows any more.
 *
 * <p>Not transactional: both must commit to meet at the target's row lock. What it made is deleted afterwards,
 * except the scenario (versions cannot be deleted).
 */
@IntegrationTest
class TargetDeletionConcurrencyTests {

    @Autowired
    RunService runService;

    @Autowired
    TargetService targetService;

    @Autowired
    ScenarioService scenarioService;

    @Autowired
    WorkerService workerService;

    @Autowired
    UserRepository users;

    @Autowired
    UserDetailsService userDetails;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DatabaseOwner owner;

    @Autowired
    PlatformTransactionManager transactions;

    @Test
    void aRunBeingStartedWhileItsTargetIsDeletedIsCancelledToo() throws Exception {
        User admin = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow();
        AuthenticatedUser signedIn = (AuthenticatedUser) userDetails.loadUserByUsername(IntegrationTest.ADMIN_LOGIN);
        long scenarioId = scenarioService
                .create("concurrency-def14-" + System.nanoTime(), null, "export default function () {}\n", admin.getId())
                .id();
        String host = "race-" + System.nanoTime() + ".def14.test";
        long targetId = jdbc.queryForObject("""
                insert into targets (host, token, created_by, created_at, verified_at, verified_by_method, last_check_at)
                values (?, rpad(?, 43, 'x'), ?, now(), now(), 'HTTP', now()) returning id""",
                Long.class, host, Long.toString(System.nanoTime()), admin.getId());
        String workerName = "concurrency-def14-worker-" + System.nanoTime();
        workerService.register(workerName, 2, 4096, "0.1.0");
        AtomicReference<Long> runId = new AtomicReference<>();
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> delete = new TransactionTemplate(transactions).execute(status -> {
                runId.set(runService.start(
                        new RunService.StartRun(scenarioId, null, "http://" + host, new LoadProfile.ConstantVus(1), 30, 1),
                        admin.getId(),
                        RunSource.UI).runId());
                Future<?> started = pool.submit(() -> targetService.delete(targetId, signedIn));
                await().atMost(Duration.ofSeconds(10)).until(this::aStatementWaitsForATarget);
                assertThat(started).as("the delete waits until the run is saved").isNotDone();
                return started;
            });
            delete.get(10, TimeUnit.SECONDS);

            assertThat(runService.get(runId.get())).satisfies(details -> {
                assertThat(details.run().status()).isIn(RunStatus.CANCELLING, RunStatus.CANCELLED);
                assertThat(details.cancelledWithTarget()).isTrue();
            });
        } finally {
            if (runId.get() != null) {
                owner.deleteRun(runId.get());
            }
            owner.update("delete from targets where id = ?", targetId);
            owner.update("delete from workers where name = ?", workerName);
        }
    }

    private boolean aStatementWaitsForATarget() {
        return jdbc.queryForObject(
                "select count(*) from pg_stat_activity where wait_event_type = 'Lock' and query like '%from targets%'", Integer.class)
                > 0;
    }
}
