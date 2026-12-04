package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V9 migration (reassign the work of a lost worker, US-07) puts into the database itself.
 * Plain SQL on purpose, like {@link SchemaV8Tests}; the runs and segments come from {@link SchemaV2Tests}'
 * helpers. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV9Tests {

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV2Tests v2 = new SchemaV2Tests();

    long runId;
    long segmentId;

    @BeforeEach
    void aRunWithASegment() {
        v2.jdbc = jdbc;
        v2.createVersionAndWorker();
        runId = v2.insertRun("'constant-vus'", "10", "null", "null", "null");
        v2.insertSegment(runId, "RUNNING");
        segmentId = jdbc.queryForObject("select id from run_segments where run_id = ?", Long.class, runId);
    }

    @Test
    void migrationV9IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("9");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'run_segment_attempts'", String.class))
                .as("both foreign keys are indexed: run_segment_id leads the primary key")
                .contains("run_segment_attempts_pkey", "run_segment_attempts_worker_idx");
    }

    @Test
    void aRunIsNotReassignedUntilItLosesAWorkerAndASummaryHasNoGapUntilThen() {
        assertThat(jdbc.queryForObject("select reassigned from runs where id = ?", Boolean.class, runId)).isFalse();
        assertThat(jdbc.queryForObject(
                        "select column_default from information_schema.columns"
                                + " where table_name = 'run_summary' and column_name = 'gap_seconds'",
                        String.class))
                .as("summaries from before V9 have no gap")
                .isEqualTo("0");
    }

    @Test
    void aLostSegmentHasAnEndAndFreesItsWorker() {
        v2.assertRejected(() -> jdbc.update("update run_segments set status = 'LOST' where id = ?", segmentId))
                .hasMessageContaining("run_segments_finished_ck");

        jdbc.update("update run_segments set status = 'LOST', finished_at = now() where id = ?", segmentId);

        long next = v2.insertRun("'constant-vus'", "10", "null", "null", "null");
        assertThatCode(() -> v2.insertSegment(next, "ASSIGNED"))
                .as("the worker's partial unique index only counts ASSIGNED and RUNNING")
                .doesNotThrowAnyException();
        v2.assertRejected(() -> jdbc.update("update run_segments set status = 'GONE', finished_at = null where id = ?", segmentId))
                .hasMessageContaining("run_segments_status_check");
    }

    @Test
    void anEarlierAttemptIsKeptOncePerSegmentAndAttempt() {
        insertAttempt(1, "'LOST'", "now() - interval '20 seconds'", "now() - interval '18 seconds'", "now()");

        v2.assertRejected(() -> insertAttempt(1, "'OFFLINE'", "now()", "null", "now()"))
                .hasMessageContaining("run_segment_attempts_pkey");
        assertThatCode(() -> insertAttempt(2, "'RESTARTED'", "now()", "null", "now()")).doesNotThrowAnyException();
    }

    @Test
    void anEarlierAttemptSaysWhyItEndedAndItsTimesAreInOrder() {
        v2.assertRejected(() -> insertAttempt(1, "'CRASHED'", "now()", "null", "now()"))
                .hasMessageContaining("run_segment_attempts_ended_because_check");
        v2.assertRejected(() -> insertAttempt(0, "'LOST'", "now()", "null", "now()"))
                .hasMessageContaining("run_segment_attempts_attempt_check");
        v2.assertRejected(() -> insertAttempt(1, "'LOST'", "now()", "null", "now() - interval '1 second'"))
                .hasMessageContaining("run_segment_attempts_order_ck");
        v2.assertRejected(() -> insertAttempt(1, "'LOST'", "now()", "now() - interval '1 second'", "now()"))
                .as("started before it was assigned")
                .hasMessageContaining("run_segment_attempts_order_ck");
    }

    private void insertAttempt(int attempt, String why, String assignedAt, String startedAt, String endedAt) {
        jdbc.update("insert into run_segment_attempts (run_segment_id, attempt, worker_id, assigned_at, started_at, ended_at,"
                + " ended_because) values (?, ?, ?, " + assignedAt + ", " + startedAt + ", " + endedAt + ", " + why + ")",
                segmentId, attempt, v2.workerId);
    }
}
