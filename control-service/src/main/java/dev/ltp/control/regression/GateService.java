package dev.ltp.control.regression;

import dev.ltp.control.config.ApiException;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The quality gate of a run (US-16): a read of the run's stored verdict (US-13), nothing stored of its own.
 *
 * <p>The gate follows {@code runs.verdict}: {@code PENDING} while the run goes and until its verdict is stored,
 * then that verdict, with the broken rules from {@code verdict_rule_results}. A run that ended before automatic
 * verdicts existed ({@code runs.verdict} is NULL, V15) was never compared, so its gate is {@code ERROR}: a
 * pipeline must not pass without a check (decision of 12 Dec).
 */
@Service
public class GateService {

    /** Why the gate of a run from before automatic verdicts is ERROR. */
    static final String BEFORE_VERDICTS = "The run ended before automatic verdicts existed, so it was never compared "
            + "with a baseline. Start a new run.";

    private record RunState(String status, Verdict verdict) {}

    private final JdbcTemplate jdbc;
    private final VerdictService verdicts;

    GateService(JdbcTemplate jdbc, VerdictService verdicts) {
        this.jdbc = jdbc;
        this.verdicts = verdicts;
    }

    /**
     * The run's gate.
     *
     * @param runUrl the run's page in the web app, for the answer
     * @throws ApiException 404 if there is no such run
     */
    @Transactional(readOnly = true)
    public GateView gate(long runId, String runUrl) {
        RunState run = jdbc.query("select status, verdict from runs where id = ?",
                        (rs, n) -> new RunState(rs.getString("status"),
                                rs.getString("verdict") == null ? null : Verdict.valueOf(rs.getString("verdict"))),
                        runId)
                .stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("No run with id " + runId));

        if (run.verdict() == null) {
            return new GateView(runId, Verdict.ERROR, run.status(), BEFORE_VERDICTS, null, 0, List.of(), runUrl, null);
        }
        if (run.verdict() == Verdict.PENDING) {
            return new GateView(runId, Verdict.PENDING, run.status(), pendingReason(run.status()), null, 0, List.of(),
                    runUrl, null);
        }
        // runs.verdict and the verdict row are written in one transaction (VerdictService#store), so it is there
        VerdictView verdict = verdicts.view(runId)
                .orElseThrow(() -> new IllegalStateException("Run " + runId + " has verdict " + run.verdict() + " but no verdict row"));
        List<GateView.ViolatedRule> violated = verdict.rules().stream()
                .filter(rule -> rule.status() != RuleStatus.PASS)
                .map(GateView.ViolatedRule::of)
                .toList();
        return new GateView(
                runId,
                verdict.verdict(),
                run.status(),
                reason(verdict, violated),
                verdict.verdict().compared() ? verdict.baselineRunId() : null,
                verdict.rules().size(),
                violated,
                runUrl,
                verdict.computedAt());
    }

    private static String pendingReason(String status) {
        return switch (status) {
            case "QUEUED", "RUNNING", "CANCELLING" -> "The run is " + status + ". Ask again in a few seconds.";
            default -> "The run is " + status + "; its verdict is being computed. Ask again in a few seconds.";
        };
    }

    /** The stored reason for NO_BASELINE and ERROR; a count and the broken rules for a compared run. */
    static String reason(VerdictView verdict, List<GateView.ViolatedRule> violated) {
        if (!verdict.verdict().compared()) {
            return verdict.reason();
        }
        int checked = verdict.rules().size();
        if (violated.isEmpty()) {
            return checked == 1 ? "The rule was kept" : "All " + checked + " rules kept";
        }
        String broken = violated.size() + " of " + checked + " " + rules(checked) + " broken: "
                + String.join("; ", violated.stream().map(GateView.ViolatedRule::described).toList());
        return verdict.verdict() == Verdict.WARN ? "Not confirmed yet: " + broken : broken;
    }

    private static String rules(int count) {
        return count == 1 ? "rule" : "rules";
    }
}
