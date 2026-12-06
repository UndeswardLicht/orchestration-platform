package dev.ltp.control.metrics;

import dev.ltp.control.metrics.MetricsService.MetricsAccepted;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Aggregates a run right after a worker batch for it is committed (US-09, sprint 3 decision D7: close on
 * ingest). The second that the batch completes is then written, and announced on the live bus, a few
 * milliseconds after the last worker's report instead of at the next {@link ClusterAggregator} pass.
 *
 * <p>Runs on its own virtual thread, so the worker's request does not wait for the merge, and in its own
 * transaction (the batch's transaction has ended). {@link ClusterService#aggregate} locks the run, so this
 * and the regular pass never write the same run at once.
 */
@Component
class IngestAggregation {

    private static final Logger log = LoggerFactory.getLogger(IngestAggregation.class);

    private final ClusterService cluster;
    private final Clock clock;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    IngestAggregation(ClusterService cluster, Clock clock) {
        this.cluster = cluster;
        this.clock = clock;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onAccepted(MetricsAccepted accepted) {
        try {
            executor.execute(() -> aggregate(accepted.runId()));
        } catch (RejectedExecutionException e) {
            // Shutting down: the regular pass would have written the seconds anyway
            log.debug("Not aggregating run {} after its batch: shutting down", accepted.runId());
        }
    }

    private void aggregate(long runId) {
        try {
            cluster.aggregate(runId, clock.instant());
        } catch (RuntimeException e) {
            log.warn("Aggregating run {} after a worker batch failed; the next regular pass retries", runId, e);
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
