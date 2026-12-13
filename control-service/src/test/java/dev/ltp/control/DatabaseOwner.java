package dev.ltp.control;

import dev.ltp.control.metrics.ClusterService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Test clean-up that the application's database role may not do, such as deleting users or runs: runs the
 * statement as {@code ltp_owner}. Only the test database lets the application's login switch to that role
 * (src/test/resources/db/initdb/20-test-owner-switch.sql); in production it cannot.
 */
public class DatabaseOwner {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    DatabaseOwner(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
    }

    /** {@link JdbcTemplate#update} as ltp_owner, in the caller's transaction if there is one, else in its own. */
    public int update(String sql, Object... args) {
        Integer updated = tx.execute(status -> {
            jdbc.execute("set local role ltp_owner");
            int count = jdbc.update(sql, args);
            jdbc.execute("reset role");
            return count;
        });
        return updated == null ? 0 : updated;
    }

    /**
     * Deletes a run a test made over committed data, with its worker seconds, cluster seconds, summary, segments
     * and (by cascade) its verdict. One transaction holding the aggregator's lock on the run: the background pass
     * stores a summary for any ended run that has none, so deleting the rows one by one let a pass in between
     * store the summary again, and the run could not be deleted.
     */
    public void deleteRun(long runId) {
        tx.executeWithoutResult(status -> {
            jdbc.execute("set local role ltp_owner");
            jdbc.query("select pg_advisory_xact_lock(?, ?)", rs -> {}, ClusterService.LOCK_SPACE, (int) runId);
            for (String table : new String[] {"metric_points", "run_metrics", "run_summary"}) {
                jdbc.update("delete from " + table + " where run_id = ?", runId);
            }
            jdbc.update("delete from run_segment_attempts where run_segment_id in (select id from run_segments where run_id = ?)", runId);
            jdbc.update("delete from run_segments where run_id = ?", runId);
            jdbc.update("delete from runs where id = ?", runId);
            jdbc.execute("reset role");
        });
    }
}
