package dev.ltp.control.history;

import dev.ltp.control.auth.Role;
import dev.ltp.control.config.ApiException;
import dev.ltp.control.run.RunDetails;
import dev.ltp.control.run.RunMasking;
import dev.ltp.control.run.RunService;
import dev.ltp.control.run.RunSummary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads two runs and compares them (US-19). Only ended runs of one scenario with stored results are compared: a run
 * that is still going changes every second, and other scripts send other requests (author decisions, 24 Dec 2026).
 * A cancelled or failed run with results is compared, with a warning.
 */
@Service
class RunComparisonService {

    private final RunService runs;

    RunComparisonService(RunService runs) {
        this.runs = runs;
    }

    /**
     * Run {@code b} against run {@code a}, with logins and target URLs as {@code role} may see them.
     *
     * @throws ApiException 400 for the same run twice or runs of two scenarios; 404 for an unknown run; 409 for a run
     *     that has not ended or has no results
     */
    @Transactional(readOnly = true)
    public RunComparison compare(long a, long b, Role role) {
        if (a == b) {
            throw ApiException.badRequest("b", "must be another run than 'a'");
        }
        RunDetails first = runs.get(a);
        RunDetails second = runs.get(b);
        if (first.run().scenarioId() != second.run().scenarioId()) {
            throw ApiException.badRequest("b", "must be a run of the same scenario as 'a': run %d is of '%s', run %d of '%s'"
                    .formatted(a, first.run().scenarioName(), b, second.run().scenarioName()));
        }
        refuseWithoutResults(first);
        refuseWithoutResults(second);
        RunComparison compared = RunComparison.of(side(first), runs.seconds(a), side(second), runs.seconds(b));
        // Masked after comparing: the warning about different targets needs the full URLs
        return new RunComparison(masked(compared.a(), role), masked(compared.b(), role), compared.metrics(),
                compared.warnings(), compared.p95PerSecond());
    }

    private static void refuseWithoutResults(RunDetails details) {
        RunSummary run = details.run();
        if (run.status().isActive()) {
            throw ApiException.conflict("Run %d is still %s; it can be compared once it has ended.".formatted(run.id(), run.status()));
        }
        if (details.summary() == null) {
            throw ApiException.conflict("Run %d has no results to compare: no worker reported any seconds.".formatted(run.id()));
        }
        if (!details.summary().done()) {
            throw ApiException.conflict("The results of run %d are still being computed; try again in a few seconds.".formatted(run.id()));
        }
    }

    private static RunComparison.Side side(RunDetails details) {
        return new RunComparison.Side(details.run(), details.summary());
    }

    private static RunComparison.Side masked(RunComparison.Side side, Role role) {
        return new RunComparison.Side(RunMasking.mask(side.run(), role), side.summary());
    }
}
