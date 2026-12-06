package dev.ltp.control.live;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The live bus (US-09): PostgreSQL {@code NOTIFY} on the channel {@value #CHANNEL}. Every Control Service
 * instance listens ({@link LiveListener}) and feeds its own clients, so a client may be connected to any
 * instance.
 *
 * <p>Sent inside a transaction, a signal is delivered when the transaction commits, and never if it rolls
 * back: subscribers never hear of data they cannot read yet. Sent outside one, it goes out at once.
 * PostgreSQL also folds identical signals of one transaction into one.
 */
@Component
public class LiveBus {

    public static final String CHANNEL = "ltp_live";

    private static final Logger log = LoggerFactory.getLogger(LiveBus.class);

    private final JdbcTemplate jdbc;

    LiveBus(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Sends the signal. Inside a transaction a failure is thrown (the data and its signal stay together);
     * outside one it is logged: the change is already committed, and a client catches up when it reconnects.
     */
    public void send(LiveSignal signal) {
        try {
            jdbc.query("select pg_notify(?, ?)", rs -> {}, CHANNEL, signal.encode());
        } catch (DataAccessException e) {
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                throw e;
            }
            log.warn("Could not send live signal {}: {}", signal.encode(), e.getMessage());
        }
    }
}
