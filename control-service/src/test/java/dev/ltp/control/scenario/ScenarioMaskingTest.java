package dev.ltp.control.scenario;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.control.auth.Role;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** T-18: what a VIEWER may not see of a scenario: the logins of its author and of each version's author. */
class ScenarioMaskingTest {

    static final Instant AT = Instant.parse("2026-12-10T09:00:00Z");
    static final ScenarioDetails.Version VERSION = new ScenarioDetails.Version(31, 2, "script", "ab12", "vera", AT);
    static final ScenarioDetails DETAILS = new ScenarioDetails(12, "Checkout", "Pay", "dana", AT, VERSION);
    static final ScenarioSummary SUMMARY = new ScenarioSummary(12, "Checkout", "Pay", 2, "dana", AT, AT);
    static final ScenarioVersionSummary VERSION_SUMMARY = new ScenarioVersionSummary(31, 2, "ab12", "vera", AT);

    @Test
    void aViewerSeesOnlyTheFirstLetterOfEveryAuthorAndEverythingElseUnchanged() {
        assertThat(ScenarioMasking.mask(SUMMARY, Role.VIEWER))
                .isEqualTo(new ScenarioSummary(12, "Checkout", "Pay", 2, "d***", AT, AT));
        assertThat(ScenarioMasking.mask(DETAILS, Role.VIEWER)).isEqualTo(new ScenarioDetails(
                12, "Checkout", "Pay", "d***", AT, new ScenarioDetails.Version(31, 2, "script", "ab12", "v***", AT)));
        assertThat(ScenarioMasking.mask(VERSION, Role.VIEWER).createdBy()).isEqualTo("v***");
        assertThat(ScenarioMasking.mask(VERSION_SUMMARY, Role.VIEWER))
                .isEqualTo(new ScenarioVersionSummary(31, 2, "ab12", "v***", AT));
        assertThat(ScenarioMasking.maskScenarios(List.of(SUMMARY), Role.VIEWER))
                .extracting(ScenarioSummary::createdBy)
                .containsExactly("d***");
        assertThat(ScenarioMasking.maskVersions(List.of(VERSION_SUMMARY), Role.VIEWER))
                .extracting(ScenarioVersionSummary::createdBy)
                .containsExactly("v***");
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"DEVELOPER", "ADMIN"})
    void developersAndAdminsSeeTheSameObjects(Role role) {
        assertThat(ScenarioMasking.mask(SUMMARY, role)).isSameAs(SUMMARY);
        assertThat(ScenarioMasking.mask(DETAILS, role)).isSameAs(DETAILS);
        assertThat(ScenarioMasking.mask(VERSION, role)).isSameAs(VERSION);
        assertThat(ScenarioMasking.mask(VERSION_SUMMARY, role)).isSameAs(VERSION_SUMMARY);
        List<ScenarioSummary> list = List.of(SUMMARY);
        assertThat(ScenarioMasking.maskScenarios(list, role)).isSameAs(list);
    }
}
