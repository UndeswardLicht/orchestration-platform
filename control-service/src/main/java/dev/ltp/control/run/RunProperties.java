package dev.ltp.control.run;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Run settings of the Control Service ({@code ltp.runs.*}, US-03).
 *
 * @param allowedHosts hosts a run may target until target verification exists (US-21, Sprint 3), exact
 *     host names ignoring case; decision D1 of the Sprint 2 plan. Default {@code demo-target}.
 * @param startTimeout a run whose workers have not all started k6 within this time after it was
 *     created fails
 * @param stopGrace the worker stops k6 this long after the planned duration if it still runs (US-22):
 *     covers k6's 30 s graceful stop of the last iterations plus setup and teardown. A stopped run fails.
 * @param finishGrace a RUNNING run fails if its workers have not reported the end this long after
 *     {@code started + duration}; the Control Service's backstop behind {@code stopGrace}, so it must be
 *     longer
 * @param cancelTimeout a CANCELLING run becomes CANCELLED this long after Cancel was pressed even if not
 *     every worker confirmed that k6 stopped (US-04); the run then names those workers
 * @param reissueWait how long after a worker was lost its segment may wait for a free worker before the
 *     run fails (US-07, NFR-04: 30 s)
 * @param reissueMinLeft a segment whose worker was lost with less than this left until the run's planned
 *     end is not reissued: it ends LOST and the run completes without it (US-07, D6b)
 * @param maxReissues how often one segment may be reissued; the next loss fails the run
 */
@Validated
@ConfigurationProperties("ltp.runs")
public record RunProperties(
        @NotNull List<String> allowedHosts,
        @NotNull Duration startTimeout,
        @NotNull Duration stopGrace,
        @NotNull Duration finishGrace,
        @NotNull Duration cancelTimeout,
        @NotNull Duration reissueWait,
        @NotNull Duration reissueMinLeft,
        @PositiveOrZero int maxReissues) {

    public RunProperties {
        if (stopGrace != null && finishGrace != null && finishGrace.compareTo(stopGrace.plusSeconds(10)) < 0) {
            throw new IllegalArgumentException("ltp.runs.finish-grace (" + finishGrace + ") must be at least 10 s longer than "
                    + "ltp.runs.stop-grace (" + stopGrace + "), so the worker's own stop is reported first");
        }
        allowedHosts = allowedHosts == null
                ? List.of()
                : allowedHosts.stream()
                        .map(String::strip)
                        .filter(host -> !host.isEmpty())
                        .map(host -> host.toLowerCase(Locale.ROOT))
                        .toList();
    }

    boolean isAllowed(String host) {
        return allowedHosts.contains(host.toLowerCase(Locale.ROOT));
    }
}
