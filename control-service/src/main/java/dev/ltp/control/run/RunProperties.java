package dev.ltp.control.run;

import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Run settings of the Control Service ({@code ltp.runs.*}, US-03).
 *
 * @param allowedHosts hosts a run may target until target verification exists (US-21, Sprint 3), exact
 *     host names ignoring case; decision D1 of the Sprint 2 plan. Default {@code demo-target}.
 * @param startTimeout a run whose workers have not all started k6 within this time after it was
 *     created fails
 * @param finishGrace a RUNNING run fails if its workers have not reported the end this long after
 *     {@code started + duration} (k6 lets iterations finish up to 30 s after the duration)
 */
@Validated
@ConfigurationProperties("ltp.runs")
public record RunProperties(
        @NotNull List<String> allowedHosts, @NotNull Duration startTimeout, @NotNull Duration finishGrace) {

    public RunProperties {
        allowedHosts = allowedHosts == null
                ? List.of()
                : allowedHosts.stream()
                        .map(String::strip)
                        .filter(host -> !host.isEmpty())
                        .map(host -> host.toLowerCase(Locale.ROOT))
                        .toList();
    }

    boolean isAllowed(String host) {
        return allowedHosts.contains(host.toLowerCase(Locale.ROOT));
    }
}
