package dev.ltp.control.regression;

import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.auth.Role;
import dev.ltp.control.regression.RuleService.RuleInput;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.net.URI;
import java.util.List;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Threshold rules (US-12): limits relative to the scenario's baseline, e.g. "p95 ≤ baseline + 10 %", that the
 * verdict of every run checks (US-13). Every role reads (logins masked for a VIEWER); DEVELOPER and ADMIN add,
 * change and delete them, also with an API token, as for baselines.
 */
@RestController
@RequestMapping("/api/v1/scenarios/{id}/rules")
@Tag(name = "Rules", description = "Threshold rules: how far a run may be from its scenario's baseline")
class RuleController {

    static final String P95_EXAMPLE = """
            {"id": 31, "scenarioId": 12, "metric": "P95", "operator": "LTE", "toleranceType": "PERCENT", "tolerance": 10,
             "confirmRuns": 2, "condition": "p95 <= baseline + 10 %", "createdBy": "dana", "createdAt": "2026-12-11T09:30:00Z",
             "updatedBy": null, "updatedAt": null}""";

    static final String ERROR_RATE_EXAMPLE = """
            {"id": 32, "scenarioId": 12, "metric": "ERROR_RATE", "operator": "LTE", "toleranceType": "ABSOLUTE", "tolerance": 1,
             "confirmRuns": 1, "condition": "error rate <= baseline + 1 pp", "createdBy": "dana", "createdAt": "2026-12-11T09:30:00Z",
             "updatedBy": null, "updatedAt": null}""";

    static final String RPS_CHANGED_EXAMPLE = """
            {"id": 33, "scenarioId": 12, "metric": "RPS", "operator": "GTE", "toleranceType": "PERCENT", "tolerance": 5,
             "confirmRuns": 1, "condition": "rps >= baseline - 5 %", "createdBy": "dana", "createdAt": "2026-12-11T10:00:00Z",
             "updatedBy": "omar", "updatedAt": "2026-12-12T08:15:00Z"}""";

    static final String VIEWER_EXAMPLE = """
            {"id": 33, "scenarioId": 12, "metric": "RPS", "operator": "GTE", "toleranceType": "PERCENT", "tolerance": 5,
             "confirmRuns": 1, "condition": "rps >= baseline - 5 %", "createdBy": "d***", "createdAt": "2026-12-11T10:00:00Z",
             "updatedBy": "o***", "updatedAt": "2026-12-12T08:15:00Z"}""";

    private static final String VALIDATION_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/scenarios/12/rules", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "metric", "message": "'P90' is not one of P95, P99, AVG, ERROR_RATE, RPS."},
                        {"field": "tolerance", "message": "The tolerance must be a number from 0 up (0 = no worse than the baseline at all)."}]}""";

    private static final String CONFIRM_RUNS_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/scenarios/12/rules", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "confirmRuns", "message": "Confirmation must be a whole number from 1 to 5 (1 = the first broken run fails)."}]}""";

    private static final String RANGE_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/scenarios/12/rules", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "tolerance", "message": "The tolerance must be at most 1000 (percent of the baseline)."}]}""";

    private static final String ERROR_RATE_PERCENT_EXAMPLE = """
            {"type": "about:blank", "title": "Bad Request", "status": 400, "detail": "Validation failed",
             "instance": "/api/v1/scenarios/12/rules", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
             "errors": [{"field": "toleranceType", "message": "The error rate takes ABSOLUTE only: its tolerance is in percentage points (1 = baseline + 1 point). A percentage of a 0 % error rate would fail on any failed request."}]}""";

    private static final String FORBIDDEN_EXAMPLE = """
            {"type": "about:blank", "title": "Forbidden", "status": 403,
             "detail": "Your role does not allow this action.", "instance": "/api/v1/scenarios/12/rules", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String SCENARIO_NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404, "detail": "No scenario with id 12",
             "instance": "/api/v1/scenarios/12/rules", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String RULE_NOT_FOUND_EXAMPLE = """
            {"type": "about:blank", "title": "Not Found", "status": 404, "detail": "Scenario 12 has no rule with id 31",
             "instance": "/api/v1/scenarios/12/rules/31", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String DUPLICATE_EXAMPLE = """
            {"type": "about:blank", "title": "Conflict", "status": 409,
             "detail": "Scenario 12 already has a rule for p95 <=: rule 31 (p95 <= baseline + 10 %). Change that rule instead.",
             "instance": "/api/v1/scenarios/12/rules", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    private static final String LAST_RULE_EXAMPLE = """
            {"type": "about:blank", "title": "Conflict", "status": 409,
             "detail": "Rule 31 (p95 <= baseline + 10 %) is the last rule of scenario 12, which has a baseline. A scenario with a baseline keeps at least one rule, so its runs are always checked: add another rule first, or change this one.",
             "instance": "/api/v1/scenarios/12/rules/31", "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61"}""";

    @Schema(name = "RuleRequest", description = "What a threshold rule checks")
    record RuleRequest(
            @Schema(
                            description = "Which number of the run's summary to check",
                            allowableValues = {"P95", "P99", "AVG", "ERROR_RATE", "RPS"},
                            example = "P95",
                            requiredMode = RequiredMode.REQUIRED)
                    String metric,
            @Schema(
                            description = "`LTE`: the run's value must be at most baseline + tolerance (latency, errors); "
                                    + "`GTE`: at least baseline − tolerance (throughput)",
                            allowableValues = {"LTE", "GTE"},
                            example = "LTE",
                            requiredMode = RequiredMode.REQUIRED)
                    String operator,
            @Schema(
                            description = "`PERCENT` of the baseline value, or `ABSOLUTE` in the metric's unit (ms, "
                                    + "requests per second, percentage points). The error rate takes `ABSOLUTE` only",
                            allowableValues = {"PERCENT", "ABSOLUTE"},
                            example = "PERCENT",
                            requiredMode = RequiredMode.REQUIRED)
                    String toleranceType,
            @Schema(
                            description = "From 0 (no worse than the baseline) to 1000 for `PERCENT`, 100 percentage points "
                                    + "for the error rate, 1000000 ms or requests per second otherwise",
                            example = "10",
                            minimum = "0",
                            maximum = "1000000",
                            requiredMode = RequiredMode.REQUIRED)
                    Double tolerance,
            @Schema(
                            description = "On how many runs in a row the rule must be broken before a run FAILs (US-14): 1 "
                                    + "fails the first broken run; 2 to 5 give WARN until then. Runs that could not be "
                                    + "compared (`ERROR`, `NO_BASELINE`) are skipped; a new baseline or a change of what "
                                    + "the rule checks starts the count again. Left out: 1 for a new rule, unchanged when "
                                    + "changing a rule",
                            example = "2",
                            minimum = "1",
                            maximum = "5",
                            nullable = true)
                    Integer confirmRuns) {

        RuleInput input() {
            return new RuleInput(metric, operator, toleranceType, tolerance, confirmRuns);
        }
    }

    private final RuleService rules;

    RuleController(RuleService rules) {
        this.rules = rules;
    }

    @GetMapping
    @Operation(
            operationId = "listRules",
            summary = "List a scenario's rules",
            description = "The scenario's threshold rules, oldest first; empty if it has none. Every run of the scenario is "
                    + "checked against all of them and the scenario's baseline (US-13). Every role may read; for a "
                    + "VIEWER, logins are masked (`d***`).")
    @ApiResponse(
            responseCode = "200",
            description = "The rules",
            content = @Content(
                    array = @ArraySchema(schema = @Schema(implementation = RuleView.class)),
                    examples = {
                        @ExampleObject(
                                name = "defaults",
                                summary = "The two default rules a first baseline brings",
                                value = "[" + P95_EXAMPLE + ", " + ERROR_RATE_EXAMPLE + "]"),
                        @ExampleObject(name = "viewer", summary = "As a viewer sees a changed rule", value = "[" + VIEWER_EXAMPLE + "]"),
                        @ExampleObject(name = "none", summary = "A scenario without rules", value = "[]")
                    }))
    @ApiResponse(
            responseCode = "404",
            description = "No such scenario",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = SCENARIO_NOT_FOUND_EXAMPLE)))
    List<RuleView> list(
            @Parameter(description = "Scenario id", example = "12") @PathVariable long id,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return rules.list(id).stream().map(rule -> rule.shownTo(user.role())).toList();
    }

    @GetMapping("/{ruleId}")
    @Operation(
            operationId = "getRule",
            summary = "Get a rule",
            description = "One threshold rule of the scenario. Every role may read; for a VIEWER, logins are masked.")
    @ApiResponse(
            responseCode = "200",
            description = "The rule",
            content = @Content(
                    schema = @Schema(implementation = RuleView.class),
                    examples = {
                        @ExampleObject(name = "p95", summary = "A latency rule", value = P95_EXAMPLE),
                        @ExampleObject(name = "changed", summary = "A throughput rule someone changed", value = RPS_CHANGED_EXAMPLE)
                    }))
    @ApiResponse(
            responseCode = "404",
            description = "No such scenario, or the scenario has no rule with this id",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = RULE_NOT_FOUND_EXAMPLE)))
    RuleView get(
            @Parameter(description = "Scenario id", example = "12") @PathVariable long id,
            @Parameter(description = "Rule id", example = "31") @PathVariable long ruleId,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return rules.get(id, ruleId).shownTo(user.role());
    }

    @PostMapping
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "createRule",
            summary = "Add a rule",
            description = "Adds a threshold rule to the scenario: the run's `metric` must be `LTE` baseline + tolerance or "
                    + "`GTE` baseline − tolerance. Rules may be added before the scenario has a baseline; its runs then get "
                    + "the verdict NO_BASELINE. One rule per metric and direction: change the existing one instead of adding "
                    + "a second. A scenario that gets its first baseline without rules gets two default rules "
                    + "(`p95 <= baseline + 10 %`, `error rate <= baseline + 1 pp`). With `confirmRuns` N above 1, a run that "
                    + "breaks the rule gets WARN until N runs in a row have broken it, and only then FAIL (US-14). "
                    + "DEVELOPER or ADMIN, also with an API token; audited as `rule.created`.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    content = @Content(
                            schema = @Schema(implementation = RuleRequest.class),
                            examples = {
                                @ExampleObject(
                                        name = "p95-percent",
                                        summary = "p95 at most 10 % above the baseline",
                                        value = "{\"metric\": \"P95\", \"operator\": \"LTE\", \"toleranceType\": \"PERCENT\", \"tolerance\": 10}"),
                                @ExampleObject(
                                        name = "confirmed",
                                        summary = "p95 at most 10 % above, failing only on 2 runs in a row (US-14)",
                                        value = "{\"metric\": \"P95\", \"operator\": \"LTE\", \"toleranceType\": \"PERCENT\", \"tolerance\": 10, \"confirmRuns\": 2}"),
                                @ExampleObject(
                                        name = "error-rate-points",
                                        summary = "Error rate at most 1 percentage point above the baseline",
                                        value = "{\"metric\": \"ERROR_RATE\", \"operator\": \"LTE\", \"toleranceType\": \"ABSOLUTE\", \"tolerance\": 1}"),
                                @ExampleObject(
                                        name = "rps-at-least",
                                        summary = "Throughput at least 5 % below the baseline",
                                        value = "{\"metric\": \"RPS\", \"operator\": \"GTE\", \"toleranceType\": \"PERCENT\", \"tolerance\": 5}"),
                                @ExampleObject(
                                        name = "strict",
                                        summary = "Smallest tolerance: p99 no worse than the baseline at all",
                                        value = "{\"metric\": \"P99\", \"operator\": \"LTE\", \"toleranceType\": \"ABSOLUTE\", \"tolerance\": 0}"),
                                @ExampleObject(
                                        name = "widest",
                                        summary = "Largest percentage: ten times the baseline",
                                        value = "{\"metric\": \"AVG\", \"operator\": \"LTE\", \"toleranceType\": \"PERCENT\", \"tolerance\": 1000}")
                            })))
    @ApiResponse(
            responseCode = "201",
            description = "Added; `Location` is the rule's URL",
            content = @Content(
                    schema = @Schema(implementation = RuleView.class),
                    examples = @ExampleObject(value = P95_EXAMPLE)))
    @ApiResponse(
            responseCode = "400",
            description = "A field is missing or wrong; `errors` names every wrong field. Nothing is saved",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = {
                        @ExampleObject(name = "fields", summary = "Unknown metric, negative tolerance", value = VALIDATION_EXAMPLE),
                        @ExampleObject(name = "range", summary = "Tolerance above the maximum (1000.001 %)", value = RANGE_EXAMPLE),
                        @ExampleObject(name = "error-rate-percent", summary = "Error rate with a percentage", value = ERROR_RATE_PERCENT_EXAMPLE),
                        @ExampleObject(name = "confirm-runs", summary = "Confirmation outside 1 to 5", value = CONFIRM_RUNS_EXAMPLE)
                    }))
    @ApiResponse(
            responseCode = "403",
            description = "Viewers cannot add rules",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such scenario",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = SCENARIO_NOT_FOUND_EXAMPLE)))
    @ApiResponse(
            responseCode = "409",
            description = "The scenario already has a rule for this metric and direction",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = DUPLICATE_EXAMPLE)))
    ResponseEntity<RuleView> create(
            @Parameter(description = "Scenario id", example = "12") @PathVariable long id,
            @RequestBody RuleRequest body,
            @AuthenticationPrincipal AuthenticatedUser user) {
        RuleView created = rules.create(id, body.input(), user);
        return ResponseEntity.created(URI.create("/api/v1/scenarios/" + id + "/rules/" + created.id()))
                .body(created.shownTo(user.role()));
    }

    @PutMapping("/{ruleId}")
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "updateRule",
            summary = "Change a rule",
            description = "Replaces what the rule checks (the four fields; `confirmRuns` stays as it is when left out). "
                    + "Verdicts of earlier runs keep the rule as it was when they were computed. Changing what the rule "
                    + "checks starts its count of broken runs in a row again; changing only `confirmRuns` does not "
                    + "(US-14). Saving it unchanged changes nothing. DEVELOPER or ADMIN, also with an API "
                    + "token; audited as `rule.updated` with what the rule was.",
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(
                    content = @Content(
                            schema = @Schema(implementation = RuleRequest.class),
                            examples = {
                                @ExampleObject(
                                        name = "wider",
                                        summary = "Widen the p95 tolerance to 15 %",
                                        value = "{\"metric\": \"P95\", \"operator\": \"LTE\", \"toleranceType\": \"PERCENT\", \"tolerance\": 15}"),
                                @ExampleObject(
                                        name = "confirm",
                                        summary = "Keep 10 %, but fail only on 3 runs in a row",
                                        value = "{\"metric\": \"P95\", \"operator\": \"LTE\", \"toleranceType\": \"PERCENT\", \"tolerance\": 10, \"confirmRuns\": 3}")
                            })))
    @ApiResponse(
            responseCode = "200",
            description = "The changed rule",
            content = @Content(
                    schema = @Schema(implementation = RuleView.class),
                    examples = @ExampleObject(value = RPS_CHANGED_EXAMPLE)))
    @ApiResponse(
            responseCode = "400",
            description = "A field is missing or wrong; `errors` names every wrong field. The rule stays as it was",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = RANGE_EXAMPLE)))
    @ApiResponse(
            responseCode = "403",
            description = "Viewers cannot change rules",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such scenario, or the scenario has no rule with this id",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = RULE_NOT_FOUND_EXAMPLE)))
    @ApiResponse(
            responseCode = "409",
            description = "Another rule of the scenario already has this metric and direction",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = DUPLICATE_EXAMPLE)))
    RuleView update(
            @Parameter(description = "Scenario id", example = "12") @PathVariable long id,
            @Parameter(description = "Rule id", example = "31") @PathVariable long ruleId,
            @RequestBody RuleRequest body,
            @AuthenticationPrincipal AuthenticatedUser user) {
        return rules.update(id, ruleId, body.input(), user).shownTo(user.role());
    }

    @DeleteMapping("/{ruleId}")
    @PreAuthorize(Role.IS_DEVELOPER)
    @Operation(
            operationId = "deleteRule",
            summary = "Delete a rule",
            description = "Removes the rule; later runs are no longer checked against it, earlier verdicts keep it. The last "
                    + "rule of a scenario with a baseline cannot be deleted: change it, or add another rule first. "
                    + "DEVELOPER or ADMIN, also with an API token; audited as `rule.deleted`.")
    @ApiResponse(responseCode = "204", description = "Deleted")
    @ApiResponse(
            responseCode = "403",
            description = "Viewers cannot delete rules",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = FORBIDDEN_EXAMPLE)))
    @ApiResponse(
            responseCode = "404",
            description = "No such scenario, or the scenario has no rule with this id",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = RULE_NOT_FOUND_EXAMPLE)))
    @ApiResponse(
            responseCode = "409",
            description = "It is the last rule of a scenario with a baseline; nothing is deleted",
            content = @Content(
                    mediaType = "application/problem+json",
                    schema = @Schema(implementation = ProblemDetail.class),
                    examples = @ExampleObject(value = LAST_RULE_EXAMPLE)))
    ResponseEntity<Void> delete(
            @Parameter(description = "Scenario id", example = "12") @PathVariable long id,
            @Parameter(description = "Rule id", example = "31") @PathVariable long ruleId,
            @AuthenticationPrincipal AuthenticatedUser user) {
        rules.delete(id, ruleId, user);
        return ResponseEntity.noContent().build();
    }
}
