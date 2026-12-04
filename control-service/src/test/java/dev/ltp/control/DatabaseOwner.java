package dev.ltp.control;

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
}
