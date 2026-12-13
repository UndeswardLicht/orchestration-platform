package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V15 migration (verdicts, US-13) puts into the database itself: the verdict enums, a verdict only
 * for an ended run (ERROR for one that did not COMPLETE), a compared verdict has the scenario's active baseline
 * and no reason, rule results only for a compared verdict and consistent with their limit, verdicts and rule
 * results are insert-only, and {@code runs.verdict} is set once from PENDING to the stored verdict. Plain SQL on
 * purpose, like {@link SchemaV14Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV15Tests {

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV2Tests v2 = new SchemaV2Tests();
    BaselineFixture fixture;
    long scenarioId;
    long baselineRun;
    long baselineId;
    long runId;

    @BeforeEach
    void aScenarioWithABaselineAndACompletedRun() {
        v2.jdbc = jdbc;
        v2.createVersionAndWorker();
        fixture = new BaselineFixture(jdbc);
        scenarioId = fixture.scenario(v2.userId);
        baselineRun = fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.COMPLETE, 80);
        baselineId = fixture.baseline(scenarioId, baselineRun, v2.userId);
        runId = fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.COMPLETE, 100);
    }

    @Test
    void migrationV15IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("15");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename in ('runs', 'verdicts')", String.class))
                .as("the verdict pass's partial index, and every foreign key indexed")
                .contains("runs_verdict_pending_idx", "verdicts_pkey", "verdicts_baseline_idx");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'verdict_rule_results'", String.class))
                .contains("verdict_rule_results_rule_uq");
    }

    @Test
    void aNewRunStartsPendingAndNeverWithAVerdict() {
        assertThat(verdictOf(runId)).isEqualTo("PENDING");

        long withoutVerdict = jdbc.queryForObject("""
                        insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count,
                                          status, started_by, source, verdict)
                        select scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count, 'QUEUED',
                               started_by, source, null from runs where id = ? returning id""",
                Long.class, runId);
        assertThat(verdictOf(withoutVerdict)).as("NULL: a run that ended before verdicts existed").isNull();

        v2.assertRejected(() -> jdbc.update("""
                        insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count,
                                          status, started_by, source, verdict)
                        select scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count, 'QUEUED',
                               started_by, source, 'PASS' from runs where id = ?""", runId))
                .hasMessageContaining("starts with verdict PENDING");
    }

    @Test
    void theVerdictsAreTheEnumsOfTheApi() {
        v2.assertRejected(() -> insert(runId, "INCONCLUSIVE", null, "unknown")).hasMessageContaining("verdicts_verdict_ck");
        v2.assertRejected(() -> insert(runId, "PENDING", null, "computing")).as("PENDING is never stored")
                .hasMessageContaining("verdicts_verdict_ck");
        v2.assertRejected(() -> jdbc.update("update runs set verdict = 'MAYBE' where id = ?", runId))
                .as("the trigger refuses it first").hasMessageContaining("is set once");
        assertThat(jdbc.queryForObject(
                        "select pg_get_constraintdef(oid) from pg_constraint where conname = 'runs_verdict_ck'", String.class))
                .as("and the CHECK behind it")
                .contains("PENDING", "PASS", "WARN", "FAIL", "NO_BASELINE", "ERROR");
        for (String verdict : new String[] {"PASS", "WARN", "FAIL"}) {
            long run = fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.COMPLETE, 90);
            assertThatCode(() -> insert(run, verdict, baselineId, null)).as(verdict).doesNotThrowAnyException();
        }
        long run = fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.COMPLETE, 90);
        assertThatCode(() -> insert(run, "ERROR", baselineId, "The run measured no requests")).doesNotThrowAnyException();
    }

    @Test
    void aComparedVerdictHasTheBaselineAndNoReasonTheOthersAReason() {
        v2.assertRejected(() -> insert(runId, "PASS", null, null)).hasMessageContaining("verdicts_compared_ck");
        v2.assertRejected(() -> insert(runId, "FAIL", baselineId, "slower")).hasMessageContaining("verdicts_compared_ck");
        v2.assertRejected(() -> insert(runId, "NO_BASELINE", baselineId, "none")).hasMessageContaining("verdicts_compared_ck");
        v2.assertRejected(() -> insert(runId, "NO_BASELINE", null, null)).hasMessageContaining("verdicts_compared_ck");
        v2.assertRejected(() -> insert(runId, "ERROR", null, "")).hasMessageContaining("verdicts_reason_ck");
        assertThatCode(() -> insert(runId, "NO_BASELINE", null, "The scenario has no baseline yet")).doesNotThrowAnyException();
    }

    @Test
    void onlyAnEndedRunGetsAVerdictAndOneThatDidNotCompleteGetsError() {
        long running = fixture.run(scenarioId, 1, v2.userId, "RUNNING", Results.NONE, 0);
        v2.assertRejected(() -> insert(running, "ERROR", null, "x")).hasMessageContaining("has not ended");

        long failed = fixture.run(scenarioId, 1, v2.userId, "FAILED", Results.PARTIAL, 90);
        v2.assertRejected(() -> insert(failed, "PASS", baselineId, null)).hasMessageContaining("its verdict is ERROR");
        assertThatCode(() -> insert(failed, "ERROR", null, "The run FAILED")).doesNotThrowAnyException();

        long cancelled = fixture.run(scenarioId, 1, v2.userId, "CANCELLED", Results.NONE, 0);
        v2.assertRejected(() -> insert(cancelled, "NO_BASELINE", null, "x")).hasMessageContaining("its verdict is ERROR");
        assertThatCode(() -> insert(cancelled, "ERROR", null, "The run was CANCELLED")).doesNotThrowAnyException();
    }

    @Test
    void theBaselineWasTheActiveOneOfTheRunsOwnScenarioWhenTheVerdictWasComputed() {
        long otherScenario = fixture.scenario(v2.userId);
        long otherBaseline = fixture.baseline(otherScenario,
                fixture.run(otherScenario, 1, v2.userId, "COMPLETED", Results.COMPLETE, 80), v2.userId);
        v2.assertRejected(() -> insert(runId, "PASS", otherBaseline, null)).hasMessageContaining("was not the active baseline");
        v2.assertRejected(() -> insertAt(runId, "PASS", baselineId, "1 hour")).as("before the baseline was set")
                .hasMessageContaining("was not the active baseline");

        // A scenario whose first baseline was set two hours ago and replaced now
        long scenario = fixture.scenario(v2.userId);
        long first = jdbc.queryForObject("""
                        insert into baselines (scenario_id, run_id, set_by, set_at)
                        values (?, ?, ?, now() - interval '2 hours') returning id""",
                Long.class, scenario, fixture.run(scenario, 1, v2.userId, "COMPLETED", Results.COMPLETE, 80), v2.userId);
        long replacing = fixture.baseline(scenario, fixture.run(scenario, 1, v2.userId, "COMPLETED", Results.COMPLETE, 70),
                v2.userId);
        long run = fixture.run(scenario, 1, v2.userId, "COMPLETED", Results.COMPLETE, 90);
        v2.assertRejected(() -> insert(run, "PASS", first, null)).as("replaced before the verdict")
                .hasMessageContaining("was not the active baseline");
        long earlier = fixture.run(scenario, 1, v2.userId, "COMPLETED", Results.COMPLETE, 90);
        assertThatCode(() -> insertAt(earlier, "PASS", first, "1 hour")).as("history: active then, replaced since")
                .doesNotThrowAnyException();
        assertThatCode(() -> insert(run, "PASS", replacing, null)).doesNotThrowAnyException();
    }

    @Test
    void ruleResultsOnlyForAComparedVerdict() {
        long notCompared = fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.COMPLETE, 90);
        insert(notCompared, "ERROR", baselineId, "The run measured no requests");
        v2.assertRejected(() -> result(notCompared, "P95", "LTE", 80, 90, 88, "FAIL")).hasMessageContaining("has no rule results");

        insert(runId, "FAIL", baselineId, null);
        assertThatCode(() -> result(runId, "P95", "LTE", 80, 100, 88, "FAIL")).doesNotThrowAnyException();
        v2.assertRejected(() -> result(runId, "P95", "LTE", 80, 85, 88, "PASS")).as("one result per metric and direction")
                .hasMessageContaining("verdict_rule_results_rule_uq");
    }

    /** The status agrees with the stored numbers (TS-6 boundary: exactly at the limit is PASS). */
    @ParameterizedTest(name = "{0} actual {1} limit {2}: {3} allowed {4}")
    @CsvSource({
        "LTE, 88,     88, PASS, true",
        "LTE, 88,     88, FAIL, false",
        "LTE, 88.001, 88, PASS, false",
        "LTE, 88.001, 88, FAIL, true",
        "LTE, 88.001, 88, WARN, true",
        "GTE, 380,   380, PASS, true",
        "GTE, 379.9, 380, PASS, false",
        "GTE, 379.9, 380, FAIL, true",
        "GTE, 400,   380, WARN, false"
    })
    void theStatusAgreesWithTheLimit(String operator, double actual, double limit, String status, boolean allowed) {
        insert(runId, "FAIL", baselineId, null);
        String metric = operator.equals("LTE") ? "P95" : "RPS";
        if (allowed) {
            assertThatCode(() -> result(runId, metric, operator, 80, actual, limit, status)).doesNotThrowAnyException();
        } else {
            v2.assertRejected(() -> result(runId, metric, operator, 80, actual, limit, status))
                    .hasMessageContaining("verdict_rule_results_status_limit_ck");
        }
    }

    @Test
    void theRuleCopyKeepsTheEnumsOfTheRules() {
        insert(runId, "FAIL", baselineId, null);
        v2.assertRejected(() -> jdbc.update("""
                        insert into verdict_rule_results (run_id, rule_id, metric, operator, tolerance_type, tolerance, baseline_value,
                                                          actual_value, limit_value, status, confirm_runs, in_a_row)
                        values (?, 1, 'P90', 'LTE', 'PERCENT', 10, 80, 90, 88, 'FAIL', 1, 1)""", runId))
                .hasMessageContaining("verdict_rule_results_metric_ck");
        v2.assertRejected(() -> jdbc.update("""
                        insert into verdict_rule_results (run_id, rule_id, metric, operator, tolerance_type, tolerance, baseline_value,
                                                          actual_value, limit_value, status, confirm_runs, in_a_row)
                        values (?, 1, 'P95', 'LTE', 'PERCENT', -1, 80, 90, 88, 'FAIL', 1, 1)""", runId))
                .hasMessageContaining("verdict_rule_results_tolerance_ck");
        v2.assertRejected(() -> jdbc.update("""
                        insert into verdict_rule_results (run_id, rule_id, metric, operator, tolerance_type, tolerance, baseline_value,
                                                          actual_value, limit_value, status, confirm_runs, in_a_row)
                        values (?, 1, 'P95', 'LTE', 'PERCENT', 10, 80, 'NaN', 88, 'FAIL', 1, 1)""", runId))
                .hasMessageContaining("verdict_rule_results_values_ck");
    }

    @Test
    void verdictsAndRuleResultsAreInsertOnly() {
        insert(runId, "FAIL", baselineId, null);
        result(runId, "P95", "LTE", 80, 100, 88, "FAIL");
        // V16's check of the verdict against its results waits for the commit; a TRUNCATE refuses to wait
        jdbc.execute("set constraints all immediate");

        v2.assertRejected(() -> jdbc.update("update verdicts set verdict = 'PASS' where run_id = ?", runId)).hasMessageContaining("insert-only");
        v2.assertRejected(() -> jdbc.update("delete from verdicts where run_id = ?", runId)).hasMessageContaining("insert-only");
        v2.assertRejected(() -> jdbc.update("update verdict_rule_results set status = 'PASS', actual_value = 80 where run_id = ?", runId))
                .hasMessageContaining("insert-only");
        v2.assertRejected(() -> jdbc.update("delete from verdict_rule_results where run_id = ?", runId)).hasMessageContaining("insert-only");
        v2.assertRejected(() -> jdbc.execute("truncate verdict_rule_results")).hasMessageContaining("insert-only");
        v2.assertRejected(() -> jdbc.execute("truncate verdicts cascade")).hasMessageContaining("insert-only");
    }

    @Test
    void theRunsVerdictIsSetOnceFromPendingToTheStoredVerdict() {
        v2.assertRejected(() -> jdbc.update("update runs set verdict = 'PASS' where id = ?", runId)).as("nothing stored yet")
                .hasMessageContaining("is set once");

        insert(runId, "FAIL", baselineId, null);
        v2.assertRejected(() -> jdbc.update("update runs set verdict = 'PASS' where id = ?", runId)).as("not the stored one")
                .hasMessageContaining("is set once");
        assertThatCode(() -> jdbc.update("update runs set verdict = 'FAIL' where id = ?", runId)).doesNotThrowAnyException();

        v2.assertRejected(() -> jdbc.update("update runs set verdict = 'PENDING' where id = ?", runId)).hasMessageContaining("is set once");
        v2.assertRejected(() -> jdbc.update("update runs set verdict = null where id = ?", runId)).hasMessageContaining("is set once");
        assertThatCode(() -> jdbc.update("update runs set failure_reason = null where id = ?", runId))
                .as("other changes of the run are not affected")
                .doesNotThrowAnyException();
    }

    @Test
    void aVerdictGoesOnlyWithItsRun() {
        insert(runId, "FAIL", baselineId, null);
        result(runId, "P95", "LTE", 80, 100, 88, "FAIL");
        jdbc.update("update runs set verdict = 'FAIL' where id = ?", runId);

        jdbc.update("delete from run_summary where run_id = ?", runId);
        jdbc.update("delete from runs where id = ?", runId);

        assertThat(jdbc.queryForObject("select count(*) from verdicts where run_id = ?", Integer.class, runId)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from verdict_rule_results where run_id = ?", Integer.class, runId)).isZero();
    }

    String verdictOf(long run) {
        return jdbc.queryForObject("select verdict from runs where id = ?", String.class, run);
    }

    void insert(long run, String verdict, Long baseline, String reason) {
        jdbc.update("insert into verdicts (run_id, verdict, baseline_id, reason, last_report_at) values (?, ?, ?, ?, now())",
                run, verdict, baseline, reason);
    }

    /** A verdict computed {@code ago} (an interval such as {@code 1 hour}) before now. */
    void insertAt(long run, String verdict, Long baseline, String ago) {
        jdbc.update("insert into verdicts (run_id, verdict, baseline_id, computed_at) values (?, ?, ?, now() - ?::interval)",
                run, verdict, baseline, ago);
    }

    /** A rule result; its confirmation (V16, US-14) as the status needs it: WARN 1 of 2 runs, FAIL 1 of 1. */
    void result(long run, String metric, String operator, double baseline, double actual, double limit, String status) {
        jdbc.update("""
                        insert into verdict_rule_results (run_id, rule_id, metric, operator, tolerance_type, tolerance, baseline_value,
                                                          actual_value, limit_value, diff_pct, status, confirm_runs, in_a_row)
                        values (?, 1, ?, ?, 'PERCENT', 10, ?, ?, ?, ?, ?, ?, ?)""",
                run, metric, operator, baseline, actual, limit, (actual - baseline) / baseline * 100, status,
                status.equals("WARN") ? 2 : 1, status.equals("PASS") ? 0 : 1);
    }
}
