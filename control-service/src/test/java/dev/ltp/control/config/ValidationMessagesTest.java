package dev.ltp.control.config;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * T-15 (R-3), O-1: the built-in constraints speak plain English, whatever the language of the server. A new constraint in a request body needs a line in {@code
 * ValidationMessages.properties} and a row here.
 */
class ValidationMessagesTest {

    record Body(
            @NotNull String notNull,
            @NotBlank String notBlank,
            @Size(max = 200) String atMost,
            @Size(min = 12, max = 72) String fromTo,
            @Min(1) Integer min,
            @Max(100_000) Integer max,
            @DecimalMin("0.1") BigDecimal decimalMin,
            @DecimalMax("64") BigDecimal decimalMax,
            @Digits(integer = 2, fraction = 2) BigDecimal digits,
            @Email String email) {}

    private final Locale before = Locale.getDefault();

    @AfterEach
    void restoreLocale() {
        Locale.setDefault(before);
    }

    @ParameterizedTest
    @CsvSource({"en", "de", "ru"})
    void everyConstraintIsExplainedInPlainEnglish(String language) {
        Locale.setDefault(Locale.forLanguageTag(language));
        Body wrong = new Body(null, " ", "x".repeat(201), "short", 0, 100_001, new BigDecimal("0.01"),
                new BigDecimal("65"), new BigDecimal("1.234"), "nobody");

        try (var factory = Validation.buildDefaultValidatorFactory()) {
            Validator validator = factory.getValidator();
            assertThat(validator.validate(wrong))
                    .extracting(violation -> violation.getPropertyPath() + " " + violation.getMessage())
                    .containsExactlyInAnyOrder(
                            "notNull is required",
                            "notBlank must not be empty",
                            "atMost must have at most 200 characters",
                            "fromTo must have 12 to 72 characters",
                            "min must be at least 1",
                            "max must be at most 100000",
                            "decimalMin must be at least 0.1",
                            "decimalMax must be at most 64",
                            "digits must have at most 2 digits after the decimal point and 2 before it",
                            "email must be an e-mail address, such as dana@example.org");
        }
    }
}
