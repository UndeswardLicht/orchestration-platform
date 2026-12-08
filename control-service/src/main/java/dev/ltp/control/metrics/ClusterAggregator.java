package dev.ltp.control.metrics;

import dev.ltp.common.logging.Correlation;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every 250 ms, writes the cluster seconds that can be closed and the summaries of runs that ended
 * (US-10, {@link ClusterService}). Each run in its own transaction, so one broken run does not hold up
 * the others. KPI-4 counts on this: a summary is ready about a second after the last worker's report.
 *
 * <p>A second that every worker reported is closed at once after the last batch ({@link IngestAggregation});
 * this pass closes the others when their grace runs out (1 s after the first report), so a live value is at
 * most about 1.25 s behind the first worker's report (NFR-01: 2 s).
 */
@Component
class ClusterAggregator {

    private static final Logger log = LoggerFactory.getLogger(ClusterAggregator.class);

    private final ClusterService cluster;
    private final Clock clock;

    ClusterAggregator(ClusterService cluster, Clock clock) {
        this.cluster = cluster;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 250, initialDelay = 1000)
    void tick() {
        aggregate(clock.instant());
    }

    /** One pass at {@code now}; tests call it directly. */
    void aggregate(Instant at) {
        Instant now = at.truncatedTo(ChronoUnit.MICROS);
        for (long runId : cluster.runsToAggregate(now)) {
            try (Correlation.Scope run = Correlation.put(Correlation.RUN_ID, runId)) {
                cluster.aggregate(runId, now);
            } catch (RuntimeException e) {
                log.error("Aggregating run {} failed", runId, e);
            }
        }
    }
}
