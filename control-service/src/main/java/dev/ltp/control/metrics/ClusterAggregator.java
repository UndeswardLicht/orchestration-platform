package dev.ltp.control.metrics;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every second, writes the cluster seconds that can be closed and the summaries of runs that ended
 * (US-10, {@link ClusterService}). Each run in its own transaction, so one broken run does not hold up
 * the others. KPI-4 counts on this: a summary is ready about a second after the last worker's report.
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

    @Scheduled(fixedDelay = 1000, initialDelay = 1000)
    void tick() {
        aggregate(clock.instant());
    }

    /** One pass at {@code now}; tests call it directly. */
    void aggregate(Instant at) {
        Instant now = at.truncatedTo(ChronoUnit.MICROS);
        for (long runId : cluster.runsToAggregate(now)) {
            try {
                cluster.aggregate(runId, now);
            } catch (RuntimeException e) {
                log.error("Aggregating run {} failed", runId, e);
            }
        }
    }
}
