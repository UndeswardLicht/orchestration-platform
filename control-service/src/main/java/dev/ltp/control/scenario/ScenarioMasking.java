package dev.ltp.control.scenario;

import dev.ltp.control.auth.LoginMasking;
import dev.ltp.control.auth.Role;
import java.util.List;

/**
 * What a VIEWER may not see of a scenario: who created it and who saved each version. Logins are personal
 * data, and a VIEWER sees them masked everywhere ({@code dana} → {@code d***}), as on runs, the live view and
 * targets ({@link LoginMasking}). Applied to every read of a scenario: the list, the details, the version list
 * and one version.
 *
 * <p>DEVELOPERs and ADMINs see the full login: they write scenarios and need to know whom to ask about a
 * change. Saving a version is not open to a VIEWER, so its answer is never masked.
 */
public final class ScenarioMasking {

    private ScenarioMasking() {}

    public static ScenarioSummary mask(ScenarioSummary scenario, Role role) {
        if (!LoginMasking.masks(role)) {
            return scenario;
        }
        return new ScenarioSummary(
                scenario.id(),
                scenario.name(),
                scenario.description(),
                scenario.latestVersion(),
                LoginMasking.mask(scenario.createdBy()),
                scenario.createdAt(),
                scenario.updatedAt());
    }

    public static ScenarioDetails mask(ScenarioDetails scenario, Role role) {
        if (!LoginMasking.masks(role)) {
            return scenario;
        }
        return new ScenarioDetails(
                scenario.id(),
                scenario.name(),
                scenario.description(),
                LoginMasking.mask(scenario.createdBy()),
                scenario.createdAt(),
                mask(scenario.latestVersion(), role));
    }

    public static ScenarioDetails.Version mask(ScenarioDetails.Version version, Role role) {
        if (!LoginMasking.masks(role)) {
            return version;
        }
        return new ScenarioDetails.Version(
                version.id(),
                version.version(),
                version.script(),
                version.sha256(),
                LoginMasking.mask(version.createdBy()),
                version.createdAt());
    }

    public static ScenarioVersionSummary mask(ScenarioVersionSummary version, Role role) {
        if (!LoginMasking.masks(role)) {
            return version;
        }
        return new ScenarioVersionSummary(
                version.id(), version.version(), version.sha256(), LoginMasking.mask(version.createdBy()), version.createdAt());
    }

    /** The scenario list as {@code role} may see it. */
    public static List<ScenarioSummary> maskScenarios(List<ScenarioSummary> scenarios, Role role) {
        return LoginMasking.masks(role) ? scenarios.stream().map(s -> mask(s, role)).toList() : scenarios;
    }

    /** The version list as {@code role} may see it. */
    public static List<ScenarioVersionSummary> maskVersions(List<ScenarioVersionSummary> versions, Role role) {
        return LoginMasking.masks(role) ? versions.stream().map(v -> mask(v, role)).toList() : versions;
    }
}
