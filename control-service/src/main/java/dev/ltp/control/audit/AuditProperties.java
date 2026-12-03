package dev.ltp.control.audit;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Audit log settings ({@code ltp.audit.*}).
 *
 * @param retention entries older than this are deleted (decision D2 of the Sprint 3 plan: 90 days, as the
 *     GDPR note in the project overview suggests); at least one day
 */
@Validated
@ConfigurationProperties("ltp.audit")
public record AuditProperties(@NotNull Duration retention) {

    public AuditProperties {
        if (retention != null && retention.compareTo(Duration.ofDays(1)) < 0) {
            throw new IllegalArgumentException("ltp.audit.retention (" + retention + ") must be at least 1 day");
        }
    }
}
