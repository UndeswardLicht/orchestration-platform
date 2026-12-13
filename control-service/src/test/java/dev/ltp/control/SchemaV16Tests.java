package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V16 migration (confirmation before FAIL, US-14) puts into the database itself: a rule result keeps
 * how many runs in a row its rule needed and on how many it was broken, consistent with its status (PASS 0, WARN
 * fewer than needed, FAIL all of them), the verdict follows its results (FAIL if one failed, else WARN if one
 * warned, else PASS), and the results stay insert-only. Plain SQL on purpose, like {@link SchemaV15Tests}. Every
 * test is rolled back; the verdict check, which waits for the commit, is made immediate where it is tested.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV16Tests {

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV2Tests v2 = new SchemaV2Tests();
    BaselineFixture fixture;
    long scenarioId;
    long baselineId;
    long runId;

    @BeforeEach
    void aScenarioWithABaselineAndACompletedRun() {
        v2.jdbc = jdbc;
        v2.createVersionAndWorker();
        fixture = new BaselineFixture(jdbc);
        scenarioId = fixture.scenario(v2.userId);
        long baselineRun = fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.COMPLETE, 80);
        baselineId = fixture.baseline(scenarioId, baselineRun, v2.userId);
        runId = fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.COMPLETE, 100);
    }

    @Test
    void migrationV16IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("16");
        List<Map<String, Object>> columns = jdbc.queryForList("""
                select column_name, is_nullable, column_default from information_schema.columns
                where table_name = 'verdict_rule_results' and column_name in ('confirm_runs', 'in_a_row')
                order by column_name""");
        assertThat(columns).extracting(column -> column.get("column_name")).containsExactly("confirm_runs", "in_a_row");
        assertThat(columns).as("required, and written by the application: no default")
                .allSatisfy(column -> {
                    assertThat(column.get("is_nullable")).isEqualTo("NO");
                    assertThat(column.get("column_default")).isNull();
                });
        assertThat(jdbc.queryForList("select tgname from pg_trigger where tgrelid = 'verdict_rule_results'::regclass", String.class))
                .contains("verdict_rule_results_statuses_check", "verdict_rule_results_insert_only");
        assertThat(jdbc.queryForObject("""
                        select tgenabled from pg_trigger where tgname = 'verdict_rule_results_insert_only'""", String.class))
                .as("the guard lifted for the one-time fill is on again").isEqualTo("O");
    }

    /** Status, needed runs and runs in a row agree (TS-6 boundaries: 1 and 5 runs, 0 and N in a row). */
    @ParameterizedTest(name = "{0} {1} of {2}: allowed {3}")
    @CsvSource({
        "PASS, 0, 1, true",
        "PASS, 0, 5, true",
        "PASS, 1, 2, false",
        "WARN, 1, 2, true",
        "WARN, 4, 5, true",
        "WARN, 0, 2, false",
        "WARN, 2, 2, false",
        "WARN, 1, 1, false",
        "FAIL, 1, 1, true",
        "FAIL, 5, 5, true",
        "FAIL, 1, 2, false",
        "FAIL, 0, 1, false"
    })
    void theStatusAgreesWithTheCount(String status, int inARow, int confirmRuns, boolean allowed) {
        insertVerdict(runId, "FAIL");
        double actual = status.equals("PASS") ? 85 : 100;
        if (allowed) {
            assertThatCode(() -> result(runId, "P95", actual, status, confirmRuns, inARow)).doesNotThrowAnyException();
        } else {
            v2.assertRejected(() -> result(runId, "P95", actual, status, confirmRuns, inARow))
                    .hasMessageContaining("verdict_rule_results_confirmation_ck");
        }
    }

    @Test
    void theNeededRunsAreOneToFiveAndTheCountAtMostThat() {
        insertVerdict(runId, "FAIL");
        v2.assertRejected(() -> result(runId, "P95", 100, "FAIL", 0, 0))
                .hasMessageContaining("verdict_rule_results_confirm_runs_ck");
        v2.assertRejected(() -> result(runId, "P95", 100, "FAIL", 6, 6))
                .hasMessageContaining("verdict_rule_results_confirm_runs_ck");
        v2.assertRejected(() -> result(runId, "P95", 100, "FAIL", 2, 3)).as("more in a row than needed")
                .hasMessageContaining("verdict_rule_results_confirmation_ck");
        v2.assertRejected(() -> result(runId, "P95", 85, "PASS", 1, -1))
                .hasMessageContaining("verdict_rule_results_confirmation_ck");
        v2.assertRejected(() -> jdbc.update("""
                        insert into verdict_rule_results (run_id, rule_id, metric, operator, tolerance_type, tolerance, baseline_value,
                                                          actual_value, limit_value, status)
                        values (?, 1, 'P95', 'LTE', 'PERCENT', 10, 80, 100, 88, 'FAIL')""", runId))
                .as("the application writes both").hasMessageContaining("null value");
    }

    /** The verdict follows its rule results, whatever order they come in (the check waits for the commit). */
    @ParameterizedTest(name = "{0} with {1}: allowed {2}")
    @CsvSource({
        "PASS, PASS PASS, true",
        "WARN, WARN PASS, true",
        "WARN, PASS WARN, true",
        "FAIL, WARN FAIL, true",
        "FAIL, FAIL PASS, true",
        "PASS, WARN PASS, false",
        "FAIL, WARN PASS, false",
        "WARN, WARN FAIL, false",
        "WARN, PASS PASS, false",
        "FAIL, PASS PASS, false"
    })
    void theVerdictFollowsItsRuleResults(String verdict, String statuses, boolean allowed) {
        insertVerdict(runId, verdict);
        String[] each = statuses.split(" ");
        result(runId, "P95", each[0].equals("PASS") ? 85 : 100, each[0], each[0].equals("WARN") ? 2 : 1, inARow(each[0]));
        resultRps(runId, each[1]);
        if (allowed) {
            assertThatCode(this::checkNow).doesNotThrowAnyException();
        } else {
            v2.assertRejected(this::checkNow).hasMessageContaining("but its rule results give");
        }
    }

    @Test
    void theConfirmationOfAResultNeverChanges() {
        insertVerdict(runId, "WARN");
        result(runId, "P95", 100, "WARN", 2, 1);

        v2.assertRejected(() -> jdbc.update("update verdict_rule_results set in_a_row = 2, status = 'FAIL' where run_id = ?", runId))
                .hasMessageContaining("insert-only");
        v2.assertRejected(() -> jdbc.update("update verdict_rule_results set confirm_runs = 3 where run_id = ?", runId))
                .hasMessageContaining("insert-only");
    }

    void checkNow() {
        jdbc.execute("set constraints verdict_rule_results_statuses_check immediate");
    }

    static int inARow(String status) {
        return status.equals("PASS") ? 0 : 1;
    }

    void insertVerdict(long run, String verdict) {
        jdbc.update("insert into verdicts (run_id, verdict, baseline_id, last_report_at) values (?, ?, ?, now())",
                run, verdict, baselineId);
    }

    /** "p95 <= baseline + 10 %" against a baseline of 80: the limit is 88. */
    void result(long run, String metric, double actual, String status, int confirmRuns, int inARow) {
        jdbc.update("""
                        insert into verdict_rule_results (run_id, rule_id, metric, operator, tolerance_type, tolerance, baseline_value,
                                                          actual_value, limit_value, diff_pct, status, confirm_runs, in_a_row)
                        values (?, 1, ?, 'LTE', 'PERCENT', 10, 80, ?, 88, ?, ?, ?, ?)""",
                run, metric, actual, (actual - 80) / 80 * 100, status, confirmRuns, inARow);
    }

    /** "rps >= baseline - 5 %" against a baseline of 400: the limit is 380. */
    void resultRps(long run, String status) {
        double actual = status.equals("PASS") ? 400 : 300;
        jdbc.update("""
                        insert into verdict_rule_results (run_id, rule_id, metric, operator, tolerance_type, tolerance, baseline_value,
                                                          actual_value, limit_value, diff_pct, status, confirm_runs, in_a_row)
                        values (?, 2, 'RPS', 'GTE', 'PERCENT', 5, 400, ?, 380, ?, ?, ?, ?)""",
                run, actual, (actual - 400) / 400 * 100, status, status.equals("WARN") ? 2 : 1, inARow(status));
    }
}
