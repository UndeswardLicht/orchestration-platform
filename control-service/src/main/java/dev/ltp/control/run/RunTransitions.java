package dev.ltp.control.run;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The explicit transition tables of runs and segments (US-03). Every status change goes through {@link
 * #check}; any other change is a bug and throws.
 *
 * <pre>
 * Run:     QUEUED     -> RUNNING | FAILED | CANCELLING
 *          RUNNING    -> COMPLETED | FAILED | CANCELLING
 *          CANCELLING -> CANCELLED
 * Segment: ASSIGNED   -> ASSIGNED | RUNNING | FINISHED | FAILED | CANCELLED | LOST
 *          RUNNING    -> ASSIGNED | FINISHED | FAILED | CANCELLED | LOST
 * </pre>
 *
 * A segment may go from ASSIGNED straight to FINISHED: a very short k6 run can end before the worker's
 * next heartbeat reports that it started. → ASSIGNED is a reissue (US-07): the worker was lost, and the
 * segment starts over as a new attempt on another worker. A CANCELLING run always ends CANCELLED (US-04), whatever its
 * workers report meanwhile.
 */
public final class RunTransitions {

    private static final Map<RunStatus, Set<RunStatus>> RUN = new EnumMap<>(RunStatus.class);
    private static final Map<SegmentStatus, Set<SegmentStatus>> SEGMENT = new EnumMap<>(SegmentStatus.class);

    static {
        RUN.put(RunStatus.QUEUED, EnumSet.of(RunStatus.RUNNING, RunStatus.FAILED, RunStatus.CANCELLING));
        RUN.put(RunStatus.RUNNING, EnumSet.of(RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLING));
        RUN.put(RunStatus.CANCELLING, EnumSet.of(RunStatus.CANCELLED));
        RUN.put(RunStatus.COMPLETED, EnumSet.noneOf(RunStatus.class));
        RUN.put(RunStatus.FAILED, EnumSet.noneOf(RunStatus.class));
        RUN.put(RunStatus.CANCELLED, EnumSet.noneOf(RunStatus.class));

        SEGMENT.put(SegmentStatus.ASSIGNED, EnumSet.of(
                SegmentStatus.ASSIGNED, SegmentStatus.RUNNING, SegmentStatus.FINISHED, SegmentStatus.FAILED,
                SegmentStatus.CANCELLED, SegmentStatus.LOST));
        SEGMENT.put(SegmentStatus.RUNNING, EnumSet.of(
                SegmentStatus.ASSIGNED, SegmentStatus.FINISHED, SegmentStatus.FAILED, SegmentStatus.CANCELLED,
                SegmentStatus.LOST));
        SEGMENT.put(SegmentStatus.FINISHED, EnumSet.noneOf(SegmentStatus.class));
        SEGMENT.put(SegmentStatus.FAILED, EnumSet.noneOf(SegmentStatus.class));
        SEGMENT.put(SegmentStatus.CANCELLED, EnumSet.noneOf(SegmentStatus.class));
        SEGMENT.put(SegmentStatus.LOST, EnumSet.noneOf(SegmentStatus.class));
    }

    private RunTransitions() {}

    public static boolean allowed(RunStatus from, RunStatus to) {
        return RUN.get(from).contains(to);
    }

    public static boolean allowed(SegmentStatus from, SegmentStatus to) {
        return SEGMENT.get(from).contains(to);
    }

    static void check(RunStatus from, RunStatus to) {
        if (!allowed(from, to)) {
            throw new IllegalStateException("A run cannot change from " + from + " to " + to);
        }
    }

    static void check(SegmentStatus from, SegmentStatus to) {
        if (!allowed(from, to)) {
            throw new IllegalStateException("A segment cannot change from " + from + " to " + to);
        }
    }
}
