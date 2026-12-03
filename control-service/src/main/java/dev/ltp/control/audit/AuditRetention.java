package dev.ltp.control.audit;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes audit entries older than {@code ltp.audit.retention} (90 days by default), a minute after the
 * start and every 6 hours, so a machine that is not running at night still gets cleaned up. The table
 * refuses deletes unless the transaction first sets {@code ltp.audit_purge} (V7), so this job is the only
 * code that can delete. A purge that deleted anything is itself an entry.
 */
@Component
public class AuditRetention {

    private static final Logger log = LoggerFactory.getLogger(AuditRetention.class);

    private final JdbcClient jdbc;
    private final AuditProperties properties;
    private final Audit audit;
    private final Clock clock;
    private final TransactionTemplate tx;

    AuditRetention(
            JdbcClient jdbc, AuditProperties properties, Audit audit, Clock clock, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    @Scheduled(initialDelay = 1, fixedDelay = 360, timeUnit = TimeUnit.MINUTES)
    void tick() {
        purge(clock.instant());
    }

    /**
     * Deletes the entries older than the retention at {@code now}; returns how many. One transaction (the
     * caller's if there is one), because {@code SET LOCAL} only lasts until its end.
     */
    public int purge(Instant now) {
        Integer deleted = tx.execute(status -> purgeInTransaction(now));
        return deleted == null ? 0 : deleted;
    }

    private int purgeInTransaction(Instant now) {
        Instant cutoff = now.minus(properties.retention());
        jdbc.sql("set local ltp.audit_purge = 'on'").update();
        int deleted = jdbc.sql("delete from audit_log where at < :cutoff")
                .param("cutoff", Timestamp.from(cutoff))
                .update();
        jdbc.sql("set local ltp.audit_purge = 'off'").update();
        if (deleted > 0) {
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("deleted", deleted);
            details.put("olderThan", cutoff.toString());
            details.put("retentionDays", properties.retention().toDays());
            audit.recordSystem("audit.purged", details);
            log.info("Deleted {} audit entries older than {}", deleted, cutoff);
        }
        return deleted;
    }
}
