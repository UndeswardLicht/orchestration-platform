package dev.ltp.control.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** US-03: the explicit transition tables of runs and segments, checked cell by cell. */
class RunTransitionsTest {

    @Test
    void runTransitions() {
        assertAllowedExactly(RunStatus.QUEUED, EnumSet.of(RunStatus.RUNNING, RunStatus.FAILED));
        assertAllowedExactly(RunStatus.RUNNING, EnumSet.of(RunStatus.COMPLETED, RunStatus.FAILED));
        assertAllowedExactly(RunStatus.COMPLETED, EnumSet.noneOf(RunStatus.class));
        assertAllowedExactly(RunStatus.FAILED, EnumSet.noneOf(RunStatus.class));
    }

    @Test
    void segmentTransitions() {
        assertSegmentAllowedExactly(
                SegmentStatus.ASSIGNED, EnumSet.of(SegmentStatus.RUNNING, SegmentStatus.FINISHED, SegmentStatus.FAILED));
        assertSegmentAllowedExactly(SegmentStatus.RUNNING, EnumSet.of(SegmentStatus.FINISHED, SegmentStatus.FAILED));
        assertSegmentAllowedExactly(SegmentStatus.FINISHED, EnumSet.noneOf(SegmentStatus.class));
        assertSegmentAllowedExactly(SegmentStatus.FAILED, EnumSet.noneOf(SegmentStatus.class));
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
                .containsExactly(RunStatus.QUEUED, RunStatus.RUNNING);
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
