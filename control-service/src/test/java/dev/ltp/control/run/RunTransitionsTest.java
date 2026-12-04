package dev.ltp.control.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** US-03, US-04, US-07: the explicit transition tables of runs and segments, checked cell by cell. */
class RunTransitionsTest {

    @Test
    void runTransitions() {
        assertAllowedExactly(RunStatus.QUEUED, EnumSet.of(RunStatus.RUNNING, RunStatus.FAILED, RunStatus.CANCELLING));
        assertAllowedExactly(RunStatus.RUNNING, EnumSet.of(RunStatus.COMPLETED, RunStatus.FAILED, RunStatus.CANCELLING));
        // A cancelled run always ends CANCELLED, whatever its workers report meanwhile
        assertAllowedExactly(RunStatus.CANCELLING, EnumSet.of(RunStatus.CANCELLED));
        assertAllowedExactly(RunStatus.COMPLETED, EnumSet.noneOf(RunStatus.class));
        assertAllowedExactly(RunStatus.FAILED, EnumSet.noneOf(RunStatus.class));
        assertAllowedExactly(RunStatus.CANCELLED, EnumSet.noneOf(RunStatus.class));
    }

    @Test
    void segmentTransitions() {
        // -> ASSIGNED: reissued to another worker as the next attempt (US-07); -> LOST: not reissued
        assertSegmentAllowedExactly(SegmentStatus.ASSIGNED, EnumSet.of(
                SegmentStatus.ASSIGNED, SegmentStatus.RUNNING, SegmentStatus.FINISHED, SegmentStatus.FAILED,
                SegmentStatus.CANCELLED, SegmentStatus.LOST));
        assertSegmentAllowedExactly(SegmentStatus.RUNNING, EnumSet.of(
                SegmentStatus.ASSIGNED, SegmentStatus.FINISHED, SegmentStatus.FAILED, SegmentStatus.CANCELLED,
                SegmentStatus.LOST));
        assertSegmentAllowedExactly(SegmentStatus.FINISHED, EnumSet.noneOf(SegmentStatus.class));
        assertSegmentAllowedExactly(SegmentStatus.FAILED, EnumSet.noneOf(SegmentStatus.class));
        assertSegmentAllowedExactly(SegmentStatus.CANCELLED, EnumSet.noneOf(SegmentStatus.class));
        assertSegmentAllowedExactly(SegmentStatus.LOST, EnumSet.noneOf(SegmentStatus.class));
    }

    @Test
    void aForbiddenTransitionThrows() {
        assertThatThrownBy(() -> RunTransitions.check(RunStatus.COMPLETED, RunStatus.RUNNING))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A run cannot change from COMPLETED to RUNNING");
        assertThatThrownBy(() -> RunTransitions.check(SegmentStatus.FINISHED, SegmentStatus.FAILED))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void activeStatusesHoldTheirWorkers() {
        assertThat(EnumSet.allOf(RunStatus.class).stream().filter(RunStatus::isActive))
                .as("a CANCELLING run keeps its workers until they confirm the stop")
                .containsExactly(RunStatus.QUEUED, RunStatus.RUNNING, RunStatus.CANCELLING);
        assertThat(EnumSet.allOf(SegmentStatus.class).stream().filter(SegmentStatus::isActive))
                .containsExactly(SegmentStatus.ASSIGNED, SegmentStatus.RUNNING);
    }

    private static void assertAllowedExactly(RunStatus from, Set<RunStatus> allowed) {
        for (RunStatus to : RunStatus.values()) {
            assertThat(RunTransitions.allowed(from, to)).as(from + " -> " + to).isEqualTo(allowed.contains(to));
        }
    }

    private static void assertSegmentAllowedExactly(SegmentStatus from, Set<SegmentStatus> allowed) {
        for (SegmentStatus to : SegmentStatus.values()) {
            assertThat(RunTransitions.allowed(from, to)).as(from + " -> " + to).isEqualTo(allowed.contains(to));
        }
    }
}
