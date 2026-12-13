package dev.ltp.control.regression;

import dev.ltp.control.audit.Audit;
import dev.ltp.control.auth.AuthenticatedUser;
import dev.ltp.control.config.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Threshold rules of scenarios (US-12): add, change, delete and read them. A rule belongs to the scenario, like
 * its baseline (ADR-0030), and may exist before the first baseline. Decisions of 11 Dec: one rule per metric and
 * direction; the error rate only with a tolerance in percentage points; a scenario with a baseline keeps at least
 * one rule, so a quality gate never passes without a check; setting the first baseline of a scenario without
 * rules adds {@link Rule#DEFAULTS} ({@link #addDefaultsIfNone}).
 *
 * <p>Every change locks the scenario row first (as setting a baseline does), so two people cannot delete the
 * last two rules together, and the database's CHECKs, unique index and trigger are only the safety net. The
 * refusals here say what to do in plain words (testing R-3).
 */
@Service
public class RuleService {

    /** Audit action of a new rule, also of each default rule. */
    public static final String RULE_CREATED = "rule.created";

    /** Audit action of a changed rule. */
    public static final String RULE_UPDATED = "rule.updated";

    /** Audit action of a deleted rule. */
    public static final String RULE_DELETED = "rule.deleted";

    private static final Logger log = LoggerFactory.getLogger(RuleService.class);

    private static final String VIEW = """
            select r.id, r.scenario_id, r.metric, r.operator, r.tolerance_type, r.tolerance, r.confirm_runs,
                   c.login as created_by, r.created_at, u.login as updated_by, r.updated_at
            from rules r
            join users c on c.id = r.created_by
            left join users u on u.id = r.updated_by
            """;

    private final JdbcTemplate jdbc;
    private final Audit audit;
    private final Clock clock;

    RuleService(JdbcTemplate jdbc, Audit audit, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.clock = clock;
    }

    /**
     * What a client asks a rule to be. The fields are text so that a wrong value gets a message naming the
     * field instead of a parse error.
     */
    /** @param confirmRuns {@code null}: 1 for a new rule, unchanged for a changed one */
    public record RuleInput(String metric, String operator, String toleranceType, Double tolerance, Integer confirmRuns) {}

    /** The scenario's rules, oldest first. */
    @Transactional(readOnly = true)
    public List<RuleView> list(long scenarioId) {
        requireScenario(scenarioId);
        return jdbc.query(VIEW + " where r.scenario_id = ? order by r.created_at, r.id", RuleService::view, scenarioId);
    }

    /** One rule of the scenario. */
    @Transactional(readOnly = true)
    public RuleView get(long scenarioId, long ruleId) {
        requireScenario(scenarioId);
        return find(scenarioId, ruleId).orElseThrow(() -> noRule(scenarioId, ruleId));
    }

    /**
     * Adds a rule to the scenario.
     *
     * @throws ApiException 400 naming every wrong field; 404 for an unknown scenario; 409 if the scenario already
     *     has a rule for this metric and direction
     */
    @Transactional
    public RuleView create(long scenarioId, RuleInput input, AuthenticatedUser user) {
        lockScenario(scenarioId);
        Rule rule = validate(input, 1);
        refuseDuplicate(scenarioId, rule, null);
        long id = insert(scenarioId, rule, user, clock.instant());
        audit.record(RULE_CREATED, user.login(), details(id, scenarioId, rule, "default", false));
        log.info("Rule {} of scenario {}: {}", id, scenarioId, rule.described());
        return find(scenarioId, id).orElseThrow();
    }

    /**
     * Changes what a rule checks. Saving it unchanged changes nothing (and is not audited).
     *
     * @throws ApiException 400 naming every wrong field; 404 for an unknown scenario or rule; 409 if another rule of
     *     the scenario already has this metric and direction
     */
    @Transactional
    public RuleView update(long scenarioId, long ruleId, RuleInput input, AuthenticatedUser user) {
        lockScenario(scenarioId);
        RuleView current = find(scenarioId, ruleId).orElseThrow(() -> noRule(scenarioId, ruleId));
        Rule was = toRule(current);
        Rule rule = validate(input, current.confirmRuns());
        if (rule.equals(was)) {
            return current;
        }
        refuseDuplicate(scenarioId, rule, ruleId);
        jdbc.update("""
                        update rules set metric = ?, operator = ?, tolerance_type = ?, tolerance = ?, confirm_runs = ?,
                                         updated_by = ?, updated_at = ?
                        where id = ?""",
                rule.metric().name(), rule.operator().name(), rule.toleranceType().name(), rule.tolerance(),
                rule.confirmRuns(), user.id(), Timestamp.from(clock.instant()), ruleId);
        audit.record(RULE_UPDATED, user.login(), details(ruleId, scenarioId, rule, "was", was.described()));
        log.info("Rule {} of scenario {}: {} (was {})", ruleId, scenarioId, rule.described(), was.described());
        return find(scenarioId, ruleId).orElseThrow();
    }

    /**
     * Deletes a rule.
     *
     * @throws ApiException 404 for an unknown scenario or rule; 409 if it is the last rule of a scenario with a
     *     baseline
     */
    @Transactional
    public void delete(long scenarioId, long ruleId, AuthenticatedUser user) {
        lockScenario(scenarioId);
        RuleView current = find(scenarioId, ruleId).orElseThrow(() -> noRule(scenarioId, ruleId));
        Integer others = jdbc.queryForObject("select count(*) from rules where scenario_id = ? and id <> ?", Integer.class,
                scenarioId, ruleId);
        if (others != null && others == 0 && hasBaseline(scenarioId)) {
            throw ApiException.conflict("Rule " + ruleId + " (" + current.condition() + ") is the last rule of scenario "
                    + scenarioId + ", which has a baseline. A scenario with a baseline keeps at least one rule, so its "
                    + "runs are always checked: add another rule first, or change this one.");
        }
        jdbc.update("delete from rules where id = ?", ruleId);
        audit.record(RULE_DELETED, user.login(), details(ruleId, scenarioId, toRule(current), null, null));
        log.info("Rule {} of scenario {} deleted: {}", ruleId, scenarioId, current.condition());
    }

    /**
     * Adds {@link Rule#DEFAULTS} to a scenario that has no rules, as created by {@code user} at {@code at}; does
     * nothing if it has some. Called while a baseline is set, in the same transaction and under the same lock of
     * the scenario row (decision D-1 of 11 Dec).
     *
     * @return the rules added; empty if the scenario already had rules
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<RuleView> addDefaultsIfNone(long scenarioId, AuthenticatedUser user, Instant at) {
        Integer existing = jdbc.queryForObject("select count(*) from rules where scenario_id = ?", Integer.class, scenarioId);
        if (existing != null && existing > 0) {
            return List.of();
        }
        List<RuleView> added = Rule.DEFAULTS.stream()
                .map(rule -> {
                    long id = insert(scenarioId, rule, user, at);
                    audit.record(RULE_CREATED, user.login(), details(id, scenarioId, rule, "default", true));
                    return find(scenarioId, id).orElseThrow();
                })
                .toList();
        log.info("Scenario {} got the default rules with its first baseline: {}", scenarioId,
                added.stream().map(RuleView::condition).collect(Collectors.joining("; ")));
        return added;
    }

    /**
     * Checks every field of the input and turns it into a rule; all wrong fields are named at once.
     *
     * @param confirmRunsIfNone what {@code confirmRuns} is when the input leaves it out
     */
    static Rule validate(RuleInput input, int confirmRunsIfNone) {
        Map<String, String> errors = new LinkedHashMap<>();
        RuleMetric metric = parse(RuleMetric.class, input.metric(), "metric", errors);
        RuleOperator operator = parse(RuleOperator.class, input.operator(), "operator", errors);
        ToleranceType type = parse(ToleranceType.class, input.toleranceType(), "toleranceType", errors);
        if (metric == RuleMetric.ERROR_RATE && type == ToleranceType.PERCENT) {
            errors.put("toleranceType", "The error rate takes ABSOLUTE only: its tolerance is in percentage points "
                    + "(1 = baseline + 1 point). A percentage of a 0 % error rate would fail on any failed request.");
            type = null;
        }
        Double tolerance = input.tolerance();
        if (tolerance == null) {
            errors.put("tolerance", "Enter a tolerance: a number from 0 up.");
        } else if (!Double.isFinite(tolerance) || tolerance < 0) {
            errors.put("tolerance", "The tolerance must be a number from 0 up (0 = no worse than the baseline at all).");
        } else if (metric != null && type != null && tolerance > Rule.maxTolerance(metric, type)) {
            errors.put("tolerance", "The tolerance must be at most " + range(metric, type) + ".");
        }
        int confirmRuns = input.confirmRuns() == null ? confirmRunsIfNone : input.confirmRuns();
        if (confirmRuns < 1 || confirmRuns > Rule.MAX_CONFIRM_RUNS) {
            errors.put("confirmRuns", "Confirmation must be a whole number from 1 to " + Rule.MAX_CONFIRM_RUNS
                    + " (1 = the first broken run fails).");
        }
        if (!errors.isEmpty()) {
            throw ApiException.badRequest(errors);
        }
        return new Rule(metric, operator, type, tolerance, confirmRuns);
    }

    private static String range(RuleMetric metric, ToleranceType type) {
        if (type == ToleranceType.PERCENT) {
            return "1000 (percent of the baseline)";
        }
        return switch (metric) {
            case ERROR_RATE -> "100 (percentage points)";
            case RPS -> "1000000 (requests per second)";
            default -> "1000000 (ms)";
        };
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value, String field, Map<String, String> errors) {
        String allowed = Arrays.stream(type.getEnumConstants()).map(Enum::name).collect(Collectors.joining(", "));
        if (value == null || value.isBlank()) {
            errors.put(field, "Choose one of " + allowed + ".");
            return null;
        }
        try {
            return Enum.valueOf(type, value.trim());
        } catch (IllegalArgumentException e) {
            errors.put(field, "'" + value + "' is not one of " + allowed + ".");
            return null;
        }
    }

    private void refuseDuplicate(long scenarioId, Rule rule, Long except) {
        jdbc.query(VIEW + " where r.scenario_id = ? and r.metric = ? and r.operator = ? and r.id <> ?", RuleService::view,
                        scenarioId, rule.metric().name(), rule.operator().name(), except == null ? -1L : except)
                .stream()
                .findFirst()
                .ifPresent(existing -> {
                    throw ApiException.conflict("Scenario " + scenarioId + " already has a rule for " + rule.metric().label()
                            + " " + rule.operator().symbol() + ": rule " + existing.id() + " (" + existing.condition()
                            + "). Change that rule instead.");
                });
    }

    private long insert(long scenarioId, Rule rule, AuthenticatedUser user, Instant at) {
        Long id = jdbc.queryForObject("""
                        insert into rules (scenario_id, metric, operator, tolerance_type, tolerance, confirm_runs, created_by, created_at)
                        values (?, ?, ?, ?, ?, ?, ?, ?) returning id""",
                Long.class, scenarioId, rule.metric().name(), rule.operator().name(), rule.toleranceType().name(),
                rule.tolerance(), rule.confirmRuns(), user.id(), Timestamp.from(at));
        return id == null ? 0 : id;
    }

    private Optional<RuleView> find(long scenarioId, long ruleId) {
        return jdbc.query(VIEW + " where r.scenario_id = ? and r.id = ?", RuleService::view, scenarioId, ruleId).stream()
                .findFirst();
    }

    private boolean hasBaseline(long scenarioId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select from baselines where scenario_id = ? and active)", Boolean.class, scenarioId));
    }

    private void requireScenario(long scenarioId) {
        Integer found = jdbc.queryForObject("select count(*) from scenarios where id = ?", Integer.class, scenarioId);
        if (found == null || found == 0) {
            throw noScenario(scenarioId);
        }
    }

    private void lockScenario(long scenarioId) {
        if (jdbc.queryForList("select id from scenarios where id = ? for update", Long.class, scenarioId).isEmpty()) {
            throw noScenario(scenarioId);
        }
    }

    private static ApiException noScenario(long scenarioId) {
        return ApiException.notFound("No scenario with id " + scenarioId);
    }

    private static ApiException noRule(long scenarioId, long ruleId) {
        return ApiException.notFound("Scenario " + scenarioId + " has no rule with id " + ruleId);
    }

    private static Map<String, Object> details(long ruleId, long scenarioId, Rule rule, String key, Object value) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("rule", ruleId);
        details.put("scenario", scenarioId);
        details.put("condition", rule.described());
        if (key != null) {
            details.put(key, value);
        }
        return details;
    }

    private static Rule toRule(RuleView view) {
        return new Rule(view.metric(), view.operator(), view.toleranceType(), view.tolerance(), view.confirmRuns());
    }

    private static RuleView view(ResultSet rs, int n) throws SQLException {
        Timestamp updated = rs.getTimestamp("updated_at");
        RuleMetric metric = RuleMetric.valueOf(rs.getString("metric"));
        RuleOperator operator = RuleOperator.valueOf(rs.getString("operator"));
        ToleranceType type = ToleranceType.valueOf(rs.getString("tolerance_type"));
        double tolerance = rs.getDouble("tolerance");
        int confirmRuns = rs.getInt("confirm_runs");
        return new RuleView(
                rs.getLong("id"),
                rs.getLong("scenario_id"),
                metric,
                operator,
                type,
                tolerance,
                confirmRuns,
                new Rule(metric, operator, type, tolerance, confirmRuns).condition(),
                rs.getString("created_by"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getString("updated_by"),
                updated == null ? null : updated.toInstant());
    }
}
