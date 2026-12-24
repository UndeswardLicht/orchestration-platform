package dev.ltp.control.run;

import dev.ltp.control.regression.Verdict;
import java.time.Instant;

/**
 * Which runs the run list shows (US-03 status filter, US-18 history filters). Every part is optional; {@code null}
 * means "any".
 *
 * @param scenarioId only the runs of this scenario, of any of its versions (its history)
 * @param status only runs in this status
 * @param verdict only runs with this verdict
 * @param from only runs requested at or after this time
 * @param to only runs requested before this time
 */
public record RunFilter(Long scenarioId, RunStatus status, Verdict verdict, Instant from, Instant to) {

    /** No filter: every run. */
    public static RunFilter none() {
        return new RunFilter(null, null, null, null, null);
    }
}
