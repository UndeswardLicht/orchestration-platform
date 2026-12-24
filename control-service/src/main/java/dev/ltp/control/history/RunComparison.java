package dev.ltp.control.history;

import dev.ltp.control.regression.RuleMetric;
import dev.ltp.control.run.LoadProfile;
import dev.ltp.control.run.RunResults;
import dev.ltp.control.run.RunStatus;
import dev.ltp.control.run.RunSummary;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Two runs of one scenario side by side (US-19): what each measured, how far {@code b} is from {@code a}, what makes
 * them hard to compare, and the p95 of every second for one chart. {@link #of} is a pure function; the values are the
 * runs' own summaries over merged t-digests and are never averaged or computed again (RT-3).
 */
@Schema(description = "Two runs of one scenario side by side: `b` measured against `a`")
public record RunComparison(
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Side a,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Side b,
        @Schema(
                        description = "One entry per metric, always in this order: P95, P99, ERROR_RATE, RPS, AVG",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                List<Difference> metrics,
        @Schema(
                        description = "Why the differences may not come from the system under test; empty when the runs "
                                + "were set up the same way and both completed",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                List<Warning> warnings,
        @Schema(
                        description = "The p95 of both runs by elapsed second, for one chart. Every second at least one run "
                                + "has; seconds before every worker had started are left out",
                        requiredMode = Schema.RequiredMode.REQUIRED)
                List<Point> p95PerSecond) {

    /** From this difference on, in percent, a metric is better or worse; below it, it is about the same. */
    static final double NOTABLE_PCT = 5;

    /** The same for the error rate, as a share: 0.1 percentage points. */
    static final double NOTABLE_ERROR_RATE = 0.001;

    /** From this share of failed requests on, the response times say little about the system (DEF-08). */
    static final double MANY_FAILED = 0.1;

    /** Doubles such as 105 / 100 - 1 miss a limit by a hair; a value this close to it counts as on it. */
    private static final double EPSILON = 1e-9;

    private static final List<RuleMetric> METRICS =
            List.of(RuleMetric.P95, RuleMetric.P99, RuleMetric.ERROR_RATE, RuleMetric.RPS, RuleMetric.AVG);

    @Schema(name = "ComparedRun", description = "One of the two runs with what it measured")
    public record Side(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) RunSummary run,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) RunResults.Summary summary) {}

    @Schema(name = "MetricDifference", description = "One metric of both runs and how far `b` is from `a`")
    public record Difference(
            @Schema(
                            example = "P95",
                            description = "P95, P99 and AVG in ms, RPS in requests per second, ERROR_RATE as a share from 0 to 1",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    RuleMetric metric,
            @Schema(example = "77.4", nullable = true, description = "Value of run `a`; null if it measured none") Double a,
            @Schema(example = "88.9", nullable = true, description = "Value of run `b`; null if it measured none") Double b,
            @Schema(example = "11.5", nullable = true, description = "`b` - `a`, in the metric's unit; null if a value is missing")
                    Double diff,
            @Schema(
                            example = "14.86",
                            nullable = true,
                            description = "(`b` - `a`) / `a` * 100; null if a value is missing or `a` is 0")
                    Double diffPct,
            @Schema(
                            example = "WORSE",
                            description = "Whether `b` is better: `SAME` below 5 % (for the error rate below 0.1 percentage "
                                    + "points), as two equal runs differ by that much. Lower is better, except for RPS. "
                                    + "`UNKNOWN` if a value is missing",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    Change change) {}

    public enum Change {
        BETTER,
        WORSE,
        SAME,
        UNKNOWN
    }

    @Schema(name = "ComparisonWarning", description = "One reason why the two runs may not be comparable")
    public record Warning(
            @Schema(
                            example = "WORKERS",
                            description = "`NOT_COMPLETED` a run was cancelled or failed · `MANY_FAILED` a run had 10 % or more "
                                    + "failed requests · `SCENARIO_VERSION`, `LOAD`, `DURATION`, `WORKERS`, `TARGET` the runs "
                                    + "differ in it · `WARM_UP` other warm-up, or a run without steady seconds · `LIMITS` other "
                                    + "request rate cap or k6 container",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    Code code,
            @Schema(
                            example = "Run 481 ran on 4 workers, run 482 on 2.",
                            description = "The reason in plain words",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    String message) {}

    public enum Code {
        NOT_COMPLETED,
        MANY_FAILED,
        SCENARIO_VERSION,
        LOAD,
        DURATION,
        WORKERS,
        TARGET,
        WARM_UP,
        LIMITS
    }

    @Schema(name = "ComparedSecond", description = "The p95 of both runs in the same second of their load")
    public record Point(
            @Schema(example = "12", description = "Seconds since every worker had started", requiredMode = Schema.RequiredMode.REQUIRED)
                    int second,
            @Schema(example = "76.9", nullable = true, description = "p95 of run `a`, ms; null if it has none for this second")
                    Double a,
            @Schema(example = "87.2", nullable = true, description = "p95 of run `b`, ms; null if it has none for this second")
                    Double b) {}

    /** Compares {@code b} with {@code a}. The runs must have ended and have a summary each. */
    static RunComparison of(Side a, List<RunResults.Second> secondsA, Side b, List<RunResults.Second> secondsB) {
        return new RunComparison(
                a, b,
                METRICS.stream().map(metric -> difference(metric, value(metric, a.summary()), value(metric, b.summary()))).toList(),
                warnings(a, b),
                overlay(a.run(), secondsA, b.run(), secondsB));
    }

    private static Double value(RuleMetric metric, RunResults.Summary summary) {
        return switch (metric) {
            case P95 -> summary.p95();
            case P99 -> summary.p99();
            case AVG -> summary.mean();
            case ERROR_RATE -> summary.errorRate();
            case RPS -> summary.rps();
        };
    }

    static Difference difference(RuleMetric metric, Double a, Double b) {
        if (a == null || b == null) {
            return new Difference(metric, a, b, null, null, Change.UNKNOWN);
        }
        double diff = b - a;
        Double diffPct = a == 0 ? null : diff / a * 100;
        return new Difference(metric, a, b, diff, diffPct, change(metric, diff, diffPct));
    }

    private static Change change(RuleMetric metric, double diff, Double diffPct) {
        boolean notable;
        if (metric == RuleMetric.ERROR_RATE) {
            notable = Math.abs(diff) >= NOTABLE_ERROR_RATE - EPSILON;
        } else {
            // From 0 to anything has no percentage, but it is a difference
            notable = diffPct == null ? diff != 0 : Math.abs(diffPct) >= NOTABLE_PCT - EPSILON;
        }
        if (!notable) {
            return Change.SAME;
        }
        boolean higherIsBetter = metric == RuleMetric.RPS;
        return diff > 0 == higherIsBetter ? Change.BETTER : Change.WORSE;
    }

    // --- Warnings ------------------------------------------------------------------------------------

    private static List<Warning> warnings(Side a, Side b) {
        RunSummary runA = a.run();
        RunSummary runB = b.run();
        List<Warning> found = new ArrayList<>();
        for (Side side : List.of(a, b)) {
            if (side.run().status() != RunStatus.COMPLETED) {
                found.add(new Warning(Code.NOT_COMPLETED, "Run %d is %s: its results are partial."
                        .formatted(side.run().id(), side.run().status())));
            }
        }
        for (Side side : List.of(a, b)) {
            if (side.summary().requests() > 0 && side.summary().errorRate() >= MANY_FAILED) {
                found.add(new Warning(Code.MANY_FAILED, ("%d of %d requests of run %d failed. Its response times include "
                                + "them, so they say little about the system.")
                        .formatted(side.summary().failed(), side.summary().requests(), side.run().id())));
            }
        }
        if (runA.scenarioVersionId() != runB.scenarioVersionId()) {
            found.add(new Warning(Code.SCENARIO_VERSION, ("Run %d ran version %d of the script, run %d version %d. If the script "
                            + "changed what it requests, the numbers are not comparable.")
                    .formatted(runA.id(), runA.scenarioVersion(), runB.id(), runB.scenarioVersion())));
        }
        differ(found, Code.LOAD, runA, load(runA.profile()), runB, load(runB.profile()), "had a load of %s");
        differ(found, Code.DURATION, runA, runA.durationSec() + " s", runB, runB.durationSec() + " s", "was planned for %s");
        differ(found, Code.WORKERS, runA, workers(runA.workers()), runB, workers(runB.workers()), "ran on %s");
        if (!Objects.equals(runA.targetUrl(), runB.targetUrl())) {
            // Without the URLs: a VIEWER may not see all of them (RT-2)
            found.add(new Warning(Code.TARGET, "The two runs had different target URLs."));
        }
        differ(found, Code.WARM_UP, runA, recorded(runA.warmupSec(), " s"), runB, recorded(runB.warmupSec(), " s"),
                "had a warm-up of %s");
        for (Side side : List.of(a, b)) {
            if (!side.summary().warmupLeftOut()) {
                found.add(new Warning(Code.WARM_UP, "Run %d had no steady seconds: its numbers include the warm-up."
                        .formatted(side.run().id())));
            }
        }
        differ(found, Code.LIMITS, runA, recorded(runA.rpsLimit(), " requests/s"), runB, recorded(runB.rpsLimit(), " requests/s"),
                "had a request rate cap of %s");
        differ(found, Code.LIMITS, runA, container(runA.k6Cpus(), runA.k6MemoryMb()), runB,
                container(runB.k6Cpus(), runB.k6MemoryMb()), "gave each k6 container %s");
        return List.copyOf(found);
    }

    private static void differ(
            List<Warning> found, Code code, RunSummary a, String valueA, RunSummary b, String valueB, String sentence) {
        if (!valueA.equals(valueB)) {
            found.add(new Warning(code, "Run %d %s, run %d %s."
                    .formatted(a.id(), sentence.formatted(valueA), b.id(), sentence.formatted(valueB))));
        }
    }

    private static String load(LoadProfile profile) {
        return switch (profile) {
            case LoadProfile.ConstantVus p -> p.vus() + (p.vus() == 1 ? " VU" : " VUs");
            case LoadProfile.ConstantArrivalRate p ->
                    "%d iterations/s (%d to %d VUs)".formatted(p.rate(), p.preAllocatedVus(), p.effectiveMaxVus());
        };
    }

    private static String workers(int count) {
        return count + (count == 1 ? " worker" : " workers");
    }

    /** Runs from before a setting existed have no value for it. */
    private static String recorded(Integer value, String unit) {
        return value == null ? "unknown size" : value + unit;
    }

    private static String container(BigDecimal cpus, Integer memoryMb) {
        return cpus == null || memoryMb == null
                ? "resources that were not recorded"
                : "%s CPU and %d MB".formatted(cpus.stripTrailingZeros().toPlainString(), memoryMb);
    }

    // --- Overlay -------------------------------------------------------------------------------------

    private static List<Point> overlay(
            RunSummary a, List<RunResults.Second> secondsA, RunSummary b, List<RunResults.Second> secondsB) {
        TreeMap<Integer, Double[]> points = new TreeMap<>();
        place(points, 0, a, secondsA);
        place(points, 1, b, secondsB);
        return points.entrySet().stream()
                .map(entry -> new Point(entry.getKey(), entry.getValue()[0], entry.getValue()[1]))
                .toList();
    }

    private static void place(TreeMap<Integer, Double[]> points, int side, RunSummary run, List<RunResults.Second> seconds) {
        if (seconds.isEmpty()) {
            return;
        }
        // As on the run page: from when every worker had started, or the first second if that never happened
        Instant origin = run.startedAt() == null ? seconds.getFirst().second() : run.startedAt();
        for (RunResults.Second second : seconds) {
            int elapsed = Math.toIntExact(second.second().getEpochSecond() - origin.getEpochSecond());
            if (elapsed >= 0) {
                points.computeIfAbsent(elapsed, key -> new Double[2])[side] = second.p95();
            }
        }
    }
}
