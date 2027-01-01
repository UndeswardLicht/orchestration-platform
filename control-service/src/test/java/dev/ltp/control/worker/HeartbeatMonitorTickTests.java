package dev.ltp.control.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.ltp.control.IntegrationTest;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * US-06/US-07: the scheduled tick marks a silent worker LOST on its own, outside any test transaction, as
 * it runs in production. Found with the US-07 {@code docker kill} check: the tick called {@code markLost}
 * on the bean itself, so its {@code @Transactional} did not apply, the bulk update's flush failed every
 * second and a killed worker stayed BUSY. The other tests call {@code markLost} inside their own
 * transaction, which hid it. Not rolled back: the worker is left OFFLINE.
 */
@IntegrationTest
class HeartbeatMonitorTickTests {

    @Autowired
    HeartbeatMonitor monitor;

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void theScheduledTickMarksASilentWorkerLost() {
        long id = jdbc.queryForObject(
                "insert into workers (name, status, cpus, mem_mb, version, secret_hash, last_heartbeat_at)"
                        + " values (?, 'BUSY', 2, 4096, 'dev', 'hash', now() - interval '1 minute') returning id",
                Long.class, "it-tick-worker-" + System.nanoTime());
        try {
            // In the first 13 s after its first check the monitor marks nobody (DEF-17, HeartbeatMonitorTest)
            await().atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(500)).untilAsserted(() -> {
                monitor.tick();
                assertThat(jdbc.queryForObject("select status from workers where id = ?", String.class, id)).isEqualTo("LOST");
            });
        } finally {
            jdbc.update("update workers set status = 'OFFLINE' where id = ?", id);
        }
    }
}
