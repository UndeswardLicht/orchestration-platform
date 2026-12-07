package dev.ltp.demo.verification;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Ownership file of the Demo Target ({@code demo.verification.*}, US-21).
 *
 * @param port second port that serves only {@code /.well-known/ltp-verification/<token>}, because the platform
 *     looks for the file on the standard ports (HTTP 80); {@code 0} switches it off. The file is also served on
 *     the main port, which the platform does not check.
 */
@Validated
@ConfigurationProperties("demo.verification")
public record VerificationProperties(@PositiveOrZero @Max(65535) int port) {}
