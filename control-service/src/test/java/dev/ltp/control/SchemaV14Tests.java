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
 * The rules the V14 migration (threshold rules, US-12) puts into the database itself: the enums and the
 * tolerance ranges (boundary values), error rate in points only, one rule per metric and direction, a scenario
 * with a baseline keeps at least one rule, and a rule stays on its scenario. Plain SQL on purpose, like
 * {@link SchemaV13Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV14Tests {

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV2Tests v2 = new SchemaV2Tests();
    BaselineFixture fixture;
    long scenarioId;

    @BeforeEach
    void aScenario() {
        v2.jdbc = jdbc;
        v2.createVersionAndWorker();
        fixture = new BaselineFixture(jdbc);
        scenarioId = fixture.scenario(v2.userId);
    }

    @Test
    void migrationV14IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("14");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'rules'", String.class))
                .as("one rule per metric and direction, and every foreign key indexed")
                .contains("rules_metric_uq", "rules_created_by_idx", "rules_updated_by_idx");
    }

    @Test
    void metricOperatorAndToleranceTypeAreTheEnumsOfTheApi() {
        v2.assertRejected(() -> insert("P90", "LTE", "PERCENT", 10)).hasMessageContaining("rules_metric_ck");
        v2.assertRejected(() -> insert("P95", "LT", "PERCENT", 10)).hasMessageContaining("rules_operator_ck");
        v2.assertRejected(() -> insert("P95", "LTE", "RATIO", 10)).hasMessageContaining("rules_tolerance_type_ck");
        for (String metric : new String[] {"P95", "P99", "AVG", "RPS"}) {
            assertThatCode(() -> insert(metric, "LTE", "PERCENT", 10)).as(metric).doesNotThrowAnyException();
        }
    }

    /** Boundary values of the tolerance per kind (TS-6): 0 and the maximum are allowed, one step beyond is not. */
    @ParameterizedTest(name = "{0} {1} {2}: {3}")
    @CsvSource({
        "P95, PERCENT, 0, true",
        "P95, PERCENT, 1000, true",
        "P95, PERCENT, -0.001, false",
        "P95, PERCENT, 1000.001, false",
        "P99, ABSOLUTE, 1000000, true",
        "P99, ABSOLUTE, 1000000.001, false",
        "RPS, ABSOLUTE, -1, false",
        "ERROR_RATE, ABSOLUTE, 0, true",
        "ERROR_RATE, ABSOLUTE, 100, true",
        "ERROR_RATE, ABSOLUTE, 100.001, false",
        "ERROR_RATE, PERCENT, 10, false",
        "AVG, ABSOLUTE, NaN, false",
        "AVG, ABSOLUTE, Infinity, false"
    })
    void theToleranceStaysInItsRange(String metric, String type, double tolerance, boolean allowed) {
        if (allowed) {
            assertThatCode(() -> insert(metric, "LTE", type, tolerance)).doesNotThrowAnyException();
        } else {
            v2.assertRejected(() -> insert(metric, "LTE", type, tolerance)).hasMessageContaining("rules_");
        }
    }

    @Test
    void oneRulePerMetricAndDirectionPerScenario() {
        insert("P95", "LTE", "PERCENT", 10);
        assertThatCode(() -> insert("P95", "GTE", "PERCENT", 50)).as("the other direction").doesNotThrowAnyException();

        v2.assertRejected(() -> insert("P95", "LTE", "ABSOLUTE", 20)).hasMessageContaining("rules_metric_uq");

        long other = fixture.scenario(v2.userId);
        assertThatCode(() -> insert(other, "P95", "LTE", "PERCENT", 10)).as("another scenario").doesNotThrowAnyException();
    }

    @Test
    void confirmRunsIsOneByDefaultAndAtMostFive() {
        long id = insert("P95", "LTE", "PERCENT", 10);
        assertThat(jdbc.queryForObject("select confirm_runs from rules where id = ?", Integer.class, id)).isEqualTo(1);

        assertThatCode(() -> jdbc.update("update rules set confirm_runs = 5 where id = ?", id)).doesNotThrowAnyException();
        v2.assertRejected(() -> jdbc.update("update rules set confirm_runs = 0 where id = ?", id)).hasMessageContaining("rules_confirm_runs_ck");
        v2.assertRejected(() -> jdbc.update("update rules set confirm_runs = 6 where id = ?", id)).hasMessageContaining("rules_confirm_runs_ck");
    }

    @Test
    void aChangeSaysWhoAndWhenAndARuleStaysOnItsScenario() {
        long id = insert("P95", "LTE", "PERCENT", 10);

        v2.assertRejected(() -> jdbc.update("update rules set tolerance = 20, updated_at = now() where id = ?", id))
                .hasMessageContaining("rules_updated_ck");
        v2.assertRejected(() -> jdbc.update(
                        "update rules set tolerance = 20, updated_by = ?, updated_at = created_at - interval '1 second' where id = ?",
                        v2.userId, id))
                .hasMessageContaining("rules_order_ck");
        assertThatCode(() -> jdbc.update("update rules set tolerance = 20, updated_by = ?, updated_at = now() where id = ?", v2.userId, id))
                .doesNotThrowAnyException();

        long other = fixture.scenario(v2.userId);
        v2.assertRejected(() -> jdbc.update("update rules set scenario_id = ? where id = ?", other, id)).hasMessageContaining("keeps its id");
        v2.assertRejected(() -> jdbc.update("update rules set created_at = created_at - interval '1 day' where id = ?", id))
                .hasMessageContaining("keeps its id");
    }

    @Test
    void aScenarioWithABaselineKeepsAtLeastOneRuleOneWithoutMayHaveNone() {
        long first = insert("P95", "LTE", "PERCENT", 10);
        long second = insert("ERROR_RATE", "LTE", "ABSOLUTE", 1);
        assertThatCode(() -> jdbc.update("delete from rules where id = ?", first)).as("no baseline yet").doesNotThrowAnyException();
        long third = insert("P99", "LTE", "PERCENT", 10);

        setBaseline();

        assertThatCode(() -> jdbc.update("delete from rules where id = ?", second)).as("one is left").doesNotThrowAnyException();
        v2.assertRejected(() -> jdbc.update("delete from rules where id = ?", third)).hasMessageContaining("keeps at least one rule");
    }

    long insert(String metric, String operator, String type, double tolerance) {
        return insert(scenarioId, metric, operator, type, tolerance);
    }

    long insert(long scenario, String metric, String operator, String type, double tolerance) {
        return jdbc.queryForObject("""
                        insert into rules (scenario_id, metric, operator, tolerance_type, tolerance, created_by)
                        values (?, ?, ?, ?, ?, ?) returning id""",
                Long.class, scenario, metric, operator, type, tolerance, v2.userId);
    }

    void setBaseline() {
        long run = fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.COMPLETE, 80);
        jdbc.update("insert into baselines (scenario_id, run_id, set_by) values (?, ?, ?)", scenarioId, run, v2.userId);
    }
}
