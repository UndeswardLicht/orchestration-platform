package dev.ltp.control.regression;

import dev.ltp.common.logging.Correlation;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Every half second, computes the verdicts that are due (US-13, {@link VerdictService}). A run's summary is
 * stored about a second after its end, so its verdict follows within about 1.5 s of the last worker report
 * (KPI-4: 5 s). Each run in its own transaction, with its id in the log context, so one broken run does not hold
 * up the others.
 */
@Component
class VerdictWatch {

    private static final Logger log = LoggerFactory.getLogger(VerdictWatch.class);

    private final VerdictService verdicts;
    private final Clock clock;

    VerdictWatch(VerdictService verdicts, Clock clock) {
        this.verdicts = verdicts;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 500, initialDelay = 1000)
    void tick() {
        check(clock.instant());
    }

    /** One pass at {@code now}; tests call it directly. */
    void check(Instant at) {
        Instant now = at.truncatedTo(ChronoUnit.MICROS);
        for (long runId : verdicts.pending()) {
            try (Correlation.Scope run = Correlation.put(Correlation.RUN_ID, runId)) {
                verdicts.decide(runId, now);
            } catch (RuntimeException e) {
                log.error("Computing the verdict of run {} failed", runId, e);
            }
        }
    }
}
