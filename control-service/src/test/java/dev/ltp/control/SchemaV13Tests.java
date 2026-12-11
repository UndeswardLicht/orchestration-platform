package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V13 migration (baselines, US-11) puts into the database itself: one active baseline per
 * scenario, only a COMPLETED run of the same scenario with complete results, and history that cannot be
 * rewritten. Plain SQL on purpose, like {@link SchemaV12Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV13Tests {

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
    void migrationV13IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("13");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'baselines'", String.class))
                .as("one active per scenario, and every foreign key indexed")
                .contains("baselines_active_uq", "baselines_scenario_idx", "baselines_run_idx", "baselines_set_by_idx");
    }

    @Test
    void aScenarioHasAtMostOneActiveBaselineButAnyNumberOfReplacedOnes() {
        long first = insert(completedRun());
        jdbc.update("update baselines set active = false, replaced_at = now() where id = ?", first);
        insert(completedRun());

        v2.assertRejected(() -> insert(completedRun())).hasMessageContaining("baselines_active_uq");

        long otherScenario = fixture.scenario(v2.userId);
        assertThatCode(() -> insert(otherScenario, fixture.run(otherScenario, 1, v2.userId, "COMPLETED", Results.COMPLETE, 70)))
                .as("another scenario has its own")
                .doesNotThrowAnyException();
    }

    @Test
    void onlyACompletedRunOfTheSameScenarioWithCompleteResultsCanBeABaseline() {
        v2.assertRejected(() -> insert(fixture.run(scenarioId, 1, v2.userId, "FAILED", Results.COMPLETE, 80)))
                .hasMessageContaining("is not COMPLETED");
        v2.assertRejected(() -> insert(fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.NONE, 80)))
                .hasMessageContaining("no summary");
        v2.assertRejected(() -> insert(fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.PARTIAL, 80)))
                .hasMessageContaining("partial true");

        long otherScenario = fixture.scenario(v2.userId);
        long runOfOther = fixture.run(otherScenario, 1, v2.userId, "COMPLETED", Results.COMPLETE, 80);
        v2.assertRejected(() -> insert(runOfOther)).hasMessageContaining("is not a run of scenario");
    }

    @Test
    void historyCannotBeRewrittenOnlyTheActiveBaselineReplaced() {
        long id = insert(completedRun());
        long other = completedRun();

        v2.assertRejected(() -> jdbc.update("update baselines set run_id = ? where id = ?", other, id)).hasMessageContaining("history");
        v2.assertRejected(() -> jdbc.update("update baselines set set_at = set_at - interval '1 day' where id = ?", id))
                .hasMessageContaining("history");
        v2.assertRejected(() -> jdbc.update("update baselines set active = false where id = ?", id))
                .as("a replaced baseline says when")
                .hasMessageContaining("baselines_replaced_ck");
        v2.assertRejected(() -> jdbc.update("update baselines set active = false, replaced_at = set_at - interval '1 second' where id = ?", id))
                .hasMessageContaining("baselines_order_ck");

        assertThatCode(() -> jdbc.update("update baselines set active = false, replaced_at = now() where id = ?", id))
                .doesNotThrowAnyException();
        v2.assertRejected(() -> jdbc.update("update baselines set active = true, replaced_at = null where id = ?", id))
                .as("a replaced baseline does not come back; set the run again instead")
                .hasMessageContaining("history");
        v2.assertRejected(() -> jdbc.update("delete from baselines where id = ?", id)).hasMessageContaining("history");
    }

    long completedRun() {
        return fixture.run(scenarioId, 1, v2.userId, "COMPLETED", Results.COMPLETE, 80);
    }

    long insert(long runId) {
        return insert(scenarioId, runId);
    }

    long insert(long scenario, long runId) {
        return jdbc.queryForObject("insert into baselines (scenario_id, run_id, set_by) values (?, ?, ?) returning id", Long.class,
                scenario, runId, v2.userId);
    }
}
