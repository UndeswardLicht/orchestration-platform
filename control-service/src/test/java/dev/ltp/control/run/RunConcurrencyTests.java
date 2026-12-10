package dev.ltp.control.run;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.control.DatabaseOwner;
import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.UserRepository;
import dev.ltp.control.config.ApiException;
import dev.ltp.control.scenario.ScenarioService;
import dev.ltp.control.worker.WorkerService;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * US-03: two runs started at the same moment that each need every free worker. The worker row locks (and
 * the one-active-segment-per-worker index behind them) let exactly one start; the other gets 409 instead
 * of sharing a worker.
 *
 * <p>Not transactional: the starts must commit in their own transactions to meet at the locks. The runs,
 * segments and workers are deleted afterwards; the scenario stays (versions cannot be deleted), like in
 * {@code ScenarioVersionConcurrencyTests}.
 *
 * <p>The test decides which workers are free: it sets every other ONLINE worker (left by earlier tests in the
 * shared database) OFFLINE while it runs, and sets them back afterwards. Otherwise the heartbeat monitor,
 * which runs every second, could mark one of them LOST between counting the free workers and the starts, and
 * both starts were then refused (flaky in the full suite).
 */
@IntegrationTest
class RunConcurrencyTests {

    @Autowired
    RunService runService;

    @Autowired
    ScenarioService scenarioService;

    @Autowired
    WorkerService workerService;

    @Autowired
    FreeWorkers freeWorkers;

    @Autowired
    UserRepository users;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DatabaseOwner owner;

    @Test
    void twoStartsAtTheSameMomentNeverBookTheSameWorker() throws Exception {
        long adminId = users.findActiveByLogin(IntegrationTest.ADMIN_LOGIN).orElseThrow().getId();
        long scenarioId = scenarioService
                .create("concurrency-run-" + System.nanoTime(), null, "export default function () {}\n", adminId)
                .id();
        List<Long> parked = parkOtherOnlineWorkers();
        List<String> names = List.of("concurrency-worker-a-" + System.nanoTime(), "concurrency-worker-b-" + System.nanoTime());
        List<Object> results = new ArrayList<>();
        try {
            names.forEach(name -> workerService.register(name, 2, 4096, "0.1.0"));
            int free = names.size();
            assertThat(freeWorkers.count()).as("free workers: only this test's").isEqualTo(free);

            CountDownLatch go = new CountDownLatch(1);
            List<Callable<Object>> starts = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                starts.add(() -> {
                    go.await();
                    try {
                        return runService.start(
                                new RunService.StartRun(
                                        scenarioId, null, "http://demo-target:8090", new LoadProfile.ConstantVus(free), 30, free),
                                adminId,
                                RunSource.UI);
                    } catch (ApiException e) {
                        return e;
                    }
                });
            }
            try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
                List<Future<Object>> futures = starts.stream().map(pool::submit).toList();
                go.countDown();
                for (Future<Object> future : futures) {
                    results.add(future.get());
                }
            }

            assertThat(results).filteredOn(RunStarted.class::isInstance).hasSize(1);
            assertThat(results).filteredOn(ApiException.class::isInstance).singleElement().satisfies(refused ->
                    assertThat(((ApiException) refused).status()).isEqualTo(HttpStatus.CONFLICT));
            long runId = results.stream().filter(RunStarted.class::isInstance).map(r -> ((RunStarted) r).runId()).findFirst().orElseThrow();
            List<Long> booked = jdbc.queryForList("select worker_id from run_segments where run_id = ?", Long.class, runId);
            assertThat(booked).hasSize(free).doesNotHaveDuplicates();
        } finally {
            for (Object result : results) {
                if (result instanceof RunStarted started) {
                    owner.update("delete from run_segments where run_id = ?", started.runId());
                    owner.update("delete from runs where id = ?", started.runId());
                }
            }
            names.forEach(name -> owner.update("delete from workers where name = ?", name));
            parked.forEach(id -> owner.update("update workers set status = 'ONLINE' where id = ? and status = 'OFFLINE'", id));
        }
    }

    /** Sets every ONLINE worker OFFLINE and returns their ids; OFFLINE workers are neither free nor marked LOST. */
    private List<Long> parkOtherOnlineWorkers() {
        List<Long> online = jdbc.queryForList("select id from workers where status = 'ONLINE'", Long.class);
        List<Long> parked = new ArrayList<>();
        for (long id : online) {
            if (owner.update("update workers set status = 'OFFLINE' where id = ? and status = 'ONLINE'", id) == 1) {
                parked.add(id);
            }
        }
        return parked;
    }
}
