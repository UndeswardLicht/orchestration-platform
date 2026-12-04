package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.assertj.core.api.AbstractThrowableAssert;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V8 migration (cancel a run, US-04) puts into the database itself. Plain SQL on purpose,
 * like {@link SchemaV1Tests}; the runs and segments come from {@link SchemaV2Tests}' helpers. Every test
 * is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV8Tests {

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV2Tests v2 = new SchemaV2Tests();

    long runId;

    @BeforeEach
    void aQueuedRun() {
        v2.jdbc = jdbc;
        v2.createVersionAndWorker();
        runId = v2.insertRun("'constant-vus'", "10", "null", "null", "null");
    }

    @Test
    void migrationV8IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("8");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'runs'", String.class))
                .as("the new foreign key is indexed, and the watchdog's lookup too")
                .contains("runs_cancelled_by_idx", "runs_cancelling_idx");
    }

    @Test
    void aCancellingRunNamesWhoCancelledAndWhenEvenBeforeItStarted() {
        rejected(() -> jdbc.update("update runs set status = 'CANCELLING' where id = ?", runId))
                .hasMessageContaining("runs_cancel_ck");
        rejected(() -> jdbc.update(
                        "update runs set status = 'CANCELLING', cancelled_by = ? where id = ?", v2.userId, runId))
                .hasMessageContaining("runs_cancel_ck");

        assertThatCode(() -> cancelling(runId)).as("a QUEUED run has no start yet").doesNotThrowAnyException();
    }

    @Test
    void onlyACancelledOrCancellingRunNamesWhoCancelled() {
        rejected(() -> jdbc.update(
                        "update runs set cancelled_by = ?, cancel_requested_at = now() where id = ?", v2.userId, runId))
                .as("still QUEUED")
                .hasMessageContaining("runs_cancel_ck");
    }

    @Test
    void aCancelledRunHasAnEndAndMayNameTheWorkersThatDidNotConfirm() {
        cancelling(runId);
        rejected(() -> jdbc.update("update runs set failure_reason = 'x' where id = ?", runId))
                .as("CANCELLING has no reason yet")
                .hasMessageContaining("runs_failure_reason_ck");
        rejected(() -> jdbc.update("update runs set status = 'CANCELLED' where id = ?", runId))
                .hasMessageContaining("runs_finished_ck");

        assertThatCode(() -> jdbc.update("update runs set status = 'CANCELLED', finished_at = now() where id = ?", runId))
                .doesNotThrowAnyException();
        assertThatCode(() -> jdbc.update("update runs set failure_reason = 'Not confirmed by worker w2' where id = ?", runId))
                .doesNotThrowAnyException();
    }

    @Test
    void aFailedRunStillNeedsItsReasonAndOtherStatusesHaveNone() {
        rejected(() -> jdbc.update("update runs set status = 'FAILED', finished_at = now() where id = ?", runId))
                .hasMessageContaining("runs_failure_reason_ck");
        rejected(() -> jdbc.update(
                        "update runs set status = 'COMPLETED', started_at = now(), finished_at = now(), failure_reason = 'x'"
                                + " where id = ?",
                        runId))
                .hasMessageContaining("runs_failure_reason_ck");
    }

    @Test
    void unknownStatusesAreStillRejected() {
        rejected(() -> jdbc.update("update runs set status = 'CANCELED', started_at = now() where id = ?", runId))
                .hasMessageContaining("runs_status_check");
        v2.insertSegment(runId, "ASSIGNED");
        rejected(() -> jdbc.update("update run_segments set status = 'CANCELLING' where run_id = ?", runId))
                .hasMessageContaining("run_segments_status_check");
    }

    @Test
    void aCancelledSegmentHasAnEndAndFreesItsWorker() {
        v2.insertSegment(runId, "RUNNING");
        rejected(() -> jdbc.update("update run_segments set status = 'CANCELLED' where run_id = ?", runId))
                .hasMessageContaining("run_segments_finished_ck");

        jdbc.update("update run_segments set status = 'CANCELLED', finished_at = now(), exit_code = 105 where run_id = ?", runId);

        long next = v2.insertRun("'constant-vus'", "10", "null", "null", "null");
        assertThatCode(() -> v2.insertSegment(next, "ASSIGNED"))
                .as("the worker's partial unique index only counts ASSIGNED and RUNNING")
                .doesNotThrowAnyException();
    }

    private void cancelling(long id) {
        jdbc.update(
                "update runs set status = 'CANCELLING', cancelled_by = ?, cancel_requested_at = now() where id = ?",
                v2.userId, id);
    }

    private AbstractThrowableAssert<?, ? extends Throwable> rejected(Runnable statement) {
        return v2.assertRejected(statement);
    }
}
