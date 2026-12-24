package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The V17 migration (run history, US-18) adds only indexes: one for a scenario's runs of one verdict, newest first,
 * and one for all runs of one verdict. These tests check that both exist as documented (database/indexes.md) and
 * that PostgreSQL uses them for the queries they were made for.
 * Plain SQL on purpose, like {@link SchemaV16Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV17Tests {

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV2Tests v2 = new SchemaV2Tests();
    BaselineFixture fixture;

    @BeforeEach
    void users() {
        v2.jdbc = jdbc;
        v2.createVersionAndWorker();
        fixture = new BaselineFixture(jdbc);
    }

    @Test
    void migrationV17IsAppliedAndAddsTheTwoIndexes() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("17");
        List<Map<String, Object>> indexes = jdbc.queryForList("""
                select indexname, indexdef from pg_indexes
                where tablename = 'runs' and indexname in ('runs_version_verdict_created_idx', 'runs_verdict_created_idx')
                order by indexname""");
        assertThat(indexes).extracting(index -> index.get("indexname"))
                .containsExactly("runs_verdict_created_idx", "runs_version_verdict_created_idx");
        assertThat(indexes).extracting(index -> index.get("indexdef")).containsExactly(
                "CREATE INDEX runs_verdict_created_idx ON public.runs USING btree (verdict, created_at DESC)",
                "CREATE INDEX runs_version_verdict_created_idx ON public.runs USING btree (scenario_version_id, verdict, created_at DESC)");
    }

    @Test
    void theIndexesOfTheOtherHistoryPathsAreStillThere() {
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'runs'", String.class))
                .as("a scenario's history without a verdict (V2), all runs (V2), the verdict pass (V15)")
                .contains("runs_scenario_version_created_idx", "runs_created_idx", "runs_verdict_pending_idx");
    }

    /**
     * One scenario among twenty with 200 runs each, one in five FAIL, with fresh statistics: the history's query for
     * FAIL reads the scenario's own entries of the new index. (Where one scenario holds a large share of all runs,
     * PostgreSQL may walk the verdict index instead, which is as fast there.) Sequential scans are switched off for
     * the plan only, so that it does not depend on how small the test database is.
     */
    @Test
    void aScenariosRunsOfOneVerdictAreReadThroughTheNewIndex() {
        long scenario = twentyScenariosWithRuns();

        assertThat(plan("""
                select r.id from runs r join scenario_versions v on v.id = r.scenario_version_id
                where v.scenario_id = %d and r.verdict = 'FAIL'
                order by r.created_at desc, r.id desc limit 20""".formatted(scenario)))
                .contains("runs_version_verdict_created_idx");
    }

    @Test
    void theRunsOfAllScenariosWithOneVerdictAreReadThroughTheVerdictIndex() {
        twentyScenariosWithRuns();

        assertThat(plan("select r.id from runs r where r.verdict = 'NO_BASELINE' order by r.created_at desc, r.id desc limit 20"))
                .contains("runs_verdict_created_idx");
    }

    /** Returns the first of the twenty scenarios. */
    long twentyScenariosWithRuns() {
        long first = 0;
        for (int i = 0; i < 20; i++) {
            long scenario = fixture.scenario(v2.userId);
            manyRuns(scenario, baseline(scenario));
            first = i == 0 ? scenario : first;
        }
        jdbc.execute("analyze runs, scenario_versions, scenarios");
        return first;
    }

    String plan(String query) {
        jdbc.execute("set local enable_seqscan = off");
        return String.join("\n", jdbc.queryForList("explain " + query, String.class));
    }

    long baseline(long scenario) {
        long run = fixture.run(scenario, 1, v2.userId, "COMPLETED", Results.COMPLETE, 80);
        jdbc.update("insert into verdicts (run_id, verdict, reason) values (?, 'NO_BASELINE', 'No baseline yet.')", run);
        jdbc.update("update runs set verdict = 'NO_BASELINE' where id = ?", run);
        return fixture.baseline(scenario, run, v2.userId);
    }

    void manyRuns(long scenario, long baselineId) {
        jdbc.update("""
                insert into runs (scenario_version_id, target_url, target_host, profile_type, vus, duration_sec, worker_count,
                                  status, started_by, source, created_at, started_at, finished_at)
                select v.id, 'http://demo-target:8090', 'demo-target', 'constant-vus', 10, 30, 1, 'COMPLETED', ?, 'UI',
                       now() - make_interval(mins => n), now() - make_interval(mins => n), now() - make_interval(mins => n)
                from scenario_versions v cross join generate_series(1, 200) as n
                where v.scenario_id = ? and v.version = 1""", v2.userId, scenario);
        jdbc.update("""
                insert into verdicts (run_id, verdict, baseline_id)
                select r.id, case when r.id % 5 = 0 then 'FAIL' else 'PASS' end, ?
                from runs r join scenario_versions v on v.id = r.scenario_version_id
                where v.scenario_id = ? and r.verdict = 'PENDING'""", baselineId, scenario);
        jdbc.update("""
                update runs r set verdict = d.verdict from verdicts d, scenario_versions v
                where d.run_id = r.id and v.id = r.scenario_version_id and v.scenario_id = ? and r.verdict = 'PENDING'""",
                scenario);
    }
}
