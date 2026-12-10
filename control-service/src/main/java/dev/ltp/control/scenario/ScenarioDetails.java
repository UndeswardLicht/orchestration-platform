package dev.ltp.control.scenario;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;

/** One scenario with its newest version and script (US-01; US-02 adds the list of versions). */
@Schema(description = "A scenario with its newest version")
public record ScenarioDetails(
        @Schema(description = "Id of the scenario", example = "12", requiredMode = Schema.RequiredMode.REQUIRED) long id,
        @Schema(description = "Name, unique ignoring case", example = "Checkout API", requiredMode = Schema.RequiredMode.REQUIRED) String name,
        @Schema(description = "Free text, if any", example = "Browse, add to cart, pay", nullable = true) String description,
        @Schema(description = "Login of the user who created the scenario (masked for viewers: `d***`)", example = "dana", requiredMode = Schema.RequiredMode.REQUIRED) String createdBy,
        @Schema(description = "When the scenario was created", example = "2026-11-26T09:30:00Z", requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Version latestVersion) {

    /** One immutable version of the script. */
    @Schema(name = "ScenarioVersionDetails", description = "One immutable version of a scenario's script")
    public record Version(
            @Schema(example = "31", description = "Id of the version (runs reference it)",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    long id,
            @Schema(description = "Version number within the scenario, from 1", example = "1", requiredMode = Schema.RequiredMode.REQUIRED) int version,
            @Schema(description = "The k6 script (JavaScript); never changes once saved", 
                            example = "import http from 'k6/http';\nexport default function () {\n"
                                    + "  http.get(__ENV.BASE_URL + '/');\n}\n",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    String script,
            @Schema(
                            example = "b5af96aa2912f2e473d65d41c193309718c093667197a98c99048d97b482a240",
                            description = "SHA-256 of the script (UTF-8), lower-case hex",
                            requiredMode = Schema.RequiredMode.REQUIRED)
                    String sha256,
            @Schema(description = "Login of the user who saved this version (masked for viewers: `d***`)", example = "dana", requiredMode = Schema.RequiredMode.REQUIRED) String createdBy,
            @Schema(description = "When this version was saved", example = "2026-11-26T09:30:00Z", requiredMode = Schema.RequiredMode.REQUIRED)
                    Instant createdAt) {

        static Version of(ScenarioVersion version) {
            return new Version(
                    version.getId(),
                    version.getVersion(),
                    version.getScript(),
                    version.getSha256(),
                    version.getCreatedBy().getLogin(),
                    version.getCreatedAt());
        }
    }

    static ScenarioDetails of(Scenario scenario, ScenarioVersion latest) {
        return new ScenarioDetails(
                scenario.getId(),
                scenario.getName(),
                scenario.getDescription(),
                scenario.getCreatedBy().getLogin(),
                scenario.getCreatedAt(),
                Version.of(latest));
    }
}
