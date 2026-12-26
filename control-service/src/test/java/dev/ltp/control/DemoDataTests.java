package dev.ltp.control;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tdunning.math.stats.Centroid;
import com.tdunning.math.stats.TDigest;
import dev.ltp.common.digest.DigestCodec;
import dev.ltp.control.metrics.ClusterService;
import dev.ltp.control.regression.Measured;
import dev.ltp.control.regression.RegressionDetector;
import dev.ltp.control.regression.RegressionDetector.Check;
import dev.ltp.control.regression.RegressionDetector.Decision;
import dev.ltp.control.regression.RegressionDetector.Earlier;
import dev.ltp.control.regression.RegressionDetector.Ended;
import dev.ltp.control.regression.Rule;
import dev.ltp.control.regression.RuleMetric;
import dev.ltp.control.regression.RuleOperator;
import dev.ltp.control.regression.ToleranceType;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Savepoint;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.assertj.core.api.SoftAssertions;
import org.assertj.core.data.Percentage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.annotation.Transactional;

/**
 * The demo and test data (database/seed/demo-data.sql, database/test-data.md): it loads with the application's
 * privileges, covers the edge cases it promises, and its metrics are what the application itself computes
 * from the raw rows. Each test loads it in its own transaction, which is rolled back.
 */
@IntegrationTest
@Transactional
class DemoDataTests {

    static final Path SEED = Path.of("..", "database", "seed", "demo-data.sql");

    /** Rows the script adds, table by table. {@code settings} is reference data that migrations fill. */
    static final Map<String, Integer> ROWS = Map.ofEntries(
            entry("users", 6),
            entry("scenarios", 4),
            entry("scenario_versions", 7),
            entry("workers", 4),
            entry("runs", 30),
            entry("run_segments", 37),
            entry("run_segment_attempts", 1),
            entry("metric_points", 722),
            entry("run_metrics", 585),
            entry("run_summary", 28),
            entry("audit_log", 64),
            entry("targets", 8),
            entry("api_tokens", 5),
            entry("baselines", 3),
            entry("rules", 7),
            entry("verdicts", 29),
            entry("verdict_rule_results", 46));

    /** After every demo run ended, so the application closes all their seconds. */
    static final Instant LATER = Instant.parse("2026-12-04T00:00:00Z");

    /**
     * How far the application's percentiles may be from the script's, in samples. The script computes exact
     * percentiles (percentile_cont); the application estimates them from t-digests, which interpolate
     * differently between samples. Where samples are sparse, as in a slow tail, neighbouring samples can be far
     * apart in milliseconds, so the estimate is checked by rank: it must lie between the samples this many
     * places below and above the exact percentile.
     */
    static final int NEIGHBOURS = 2;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DataSource dataSource;

    @Autowired
    ClusterService cluster;

    @Test
    void loadsWithTheApplicationsPrivilegesAndFillsEveryTable() {
        Map<String, Integer> before = counts();

        load();

        Map<String, Integer> added = new LinkedHashMap<>();
        counts().forEach((table, count) -> added.put(table, count - before.get(table)));
        assertThat(added).containsExactlyInAnyOrderEntriesOf(ROWS);
        List<String> tables = jdbc.queryForList("""
                select table_name from information_schema.tables
                where table_schema = 'public' and table_type = 'BASE TABLE'
                  and table_name not in ('flyway_schema_history', 'settings')""", String.class);
        assertThat(ROWS.keySet()).as("every table gets rows").containsExactlyInAnyOrderElementsOf(tables);
    }

    @Test
    void loadsOnlyOnce() throws Exception {
        load();
        Map<String, Integer> loaded = counts();
        Connection connection = DataSourceUtils.getConnection(dataSource);
        Savepoint savepoint = connection.setSavepoint();

        assertThatThrownBy(() -> ScriptUtils.executeSqlScript(connection, new FileSystemResource(SEED)))
                .hasStackTraceContaining("users_login_uq");

        connection.rollback(savepoint);
        assertThat(counts()).isEqualTo(loaded);
    }

    @Test
    void coversTheEdgeCases() {
        load();
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("users of every role", """
                select count(distinct role) = 3 from users where lower(login) like 'demo-%'""");
        cases.put("a user without e-mail, login in mixed case", """
                select exists (select from users where login = 'Demo-Viewer' and email is null)""");
        cases.put("a deleted user who wrote a scenario and started runs", """
                select exists (select from users u where login = 'demo-former-developer' and deleted_at is not null
                    and exists (select from scenarios s where s.created_by = u.id)
                    and exists (select from runs r where r.started_by = u.id))""");
        cases.put("a login used again after its account was deleted", """
                select count(*) = 2 and count(deleted_at) = 1 from users where login = 'demo-reused'""");
        cases.put("a scenario without description", """
                select exists (select from scenarios where name like 'Demo:%' and description is null)""");
        cases.put("a later version with the same script as an earlier one", """
                select exists (select from scenario_versions a join scenario_versions b
                    on b.scenario_id = a.scenario_id and b.sha256 = a.sha256 and b.version > a.version + 1
                    join scenarios s on s.id = a.scenario_id where s.name like 'Demo:%')""");
        cases.put("workers OFFLINE and LOST", """
                select count(distinct status) = 2 from workers where name like 'demo-worker-%'""");
        cases.put("runs COMPLETED, FAILED and CANCELLED", """
                select count(distinct r.status) = 3 from runs r join users u on u.id = r.started_by
                where u.login like 'demo-%'""");
        cases.put("both load profiles and both sources", """
                select count(distinct r.profile_type) = 2 and count(distinct r.source) = 2
                from runs r join users u on u.id = r.started_by where u.login like 'demo-%'""");
        cases.put("a run that failed before it started, without metrics", """
                select exists (select from runs r join users u on u.id = r.started_by where u.login like 'demo-%'
                    and r.status = 'FAILED' and r.started_at is null
                    and not exists (select from metric_points m where m.run_id = r.id))""");
        cases.put("a run cancelled by another user", """
                select exists (select from runs r join users u on u.id = r.started_by where u.login like 'demo-%'
                    and r.status = 'CANCELLED' and r.cancelled_by <> r.started_by)""");
        cases.put("a run whose segment moved to another worker", """
                select exists (select from run_segment_attempts a join run_segments s on s.id = a.run_segment_id
                    join workers w on w.id = a.worker_id
                    where w.name like 'demo-worker-%' and a.ended_because = 'LOST' and s.attempt = 2
                    and s.worker_id <> a.worker_id)""");
        cases.put("a run whose only segment ended LOST", """
                select exists (select from run_segments s join workers w on w.id = s.worker_id
                    join runs r on r.id = s.run_id
                    where w.name like 'demo-worker-%' and s.status = 'LOST' and r.status = 'COMPLETED')""");
        cases.put("k6's errors of a failed run and of a completed one", """
                select count(distinct r.status) = 2 from runs r join users u on u.id = r.started_by
                where u.login like 'demo-%' and r.k6_errors like '%script.js:%' and r.status in ('FAILED', 'COMPLETED')""");
        cases.put("a run from before the limits existed", """
                select exists (select from runs r join users u on u.id = r.started_by where u.login like 'demo-%'
                    and r.rps_limit is null and r.k6_cpus is null and r.warmup_sec is null)""");
        cases.put("a second without requests", """
                select exists (select from run_metrics m join runs r on r.id = m.run_id
                    join users u on u.id = r.started_by where u.login like 'demo-%' and m.reqs = 0 and m.p50 is null)""");
        cases.put("summaries without warm-up left out, with gaps, and partial", """
                select bool_or(not s.warmup_left_out) and bool_or(s.gap_seconds > 0) and bool_or(s.partial)
                from run_summary s join runs r on r.id = s.run_id join users u on u.id = r.started_by
                where u.login like 'demo-%'""");
        cases.put("audit entries by users, the system, anonymous callers and API tokens", """
                select count(distinct actor_kind) = 4 from audit_log
                where actor like 'demo-%' or actor_kind = 'SYSTEM' or actor = 'Demo-Viewer'""");
        cases.put("a refused run, a cancelled one, and reassignments in the audit log", """
                select count(distinct action) = 3 from audit_log
                where action in ('run.refused', 'run.cancelled', 'run.reassigned')""");

        cases.put("targets verified by file and by DNS, never checked, failed, by a deleted user, an IP address", """
                select count(distinct verified_by_method) = 2 and bool_or(last_check_at is null)
                    and bool_or(verified_at is null and last_error is not null) and bool_or(host ~ '^[0-9.]+$')
                    and bool_or(exists (select from users u where u.id = created_by and u.deleted_at is not null))
                from targets where host like 'demo-%' or host = '10.20.30.40'""");
        cases.put("a verified target whose later re-check failed stays verified", """
                select exists (select from targets where host like 'demo-%' and verified_at is not null
                    and last_error is not null and last_check_at > verified_at)""");
        cases.put("a host deleted and added again", """
                select count(*) = 2 and count(deleted_at) = 1 from targets where host = 'demo-readded.example.test'""");
        cases.put("API tokens active, never expiring, revoked, expired, and of a deleted user", """
                select bool_or(revoked_at is null and expires_at > now()) and bool_or(expires_at is null)
                    and bool_or(revoked_at is not null) and bool_or(revoked_at is null and expires_at < now())
                    and bool_or(exists (select from users u where u.id = user_id and u.deleted_at is not null))
                from api_tokens where prefix like 'ltp_Demo%'""");
        cases.put("two scenarios with an active baseline, one of them after a replaced one of another version, and scenarios without", """
                select count(*) filter (where b.active) = 2 and count(*) filter (where not b.active) = 1
                    and count(distinct r.scenario_version_id) = 3
                    and (select count(*) from scenarios where name like 'Demo:%') - count(distinct b.scenario_id) = 2
                from baselines b join runs r on r.id = b.run_id join users u on u.id = b.set_by
                where u.login like 'demo-%'""");
        cases.put("rules: the defaults of a baseline, a changed one, prepared ones without a baseline, both edge tolerances", """
                select count(*) filter (where b.id is not null) = 5 and count(*) filter (where b.id is null) = 2
                    and bool_or(ru.updated_at is not null) and bool_or(ru.tolerance = 0)
                    and bool_or(ru.tolerance = 1000000) and bool_or(ru.operator = 'GTE')
                    and bool_or(exists (select from users u where u.id = ru.created_by and u.deleted_at is not null))
                from rules ru join scenarios s on s.id = ru.scenario_id
                left join baselines b on b.scenario_id = ru.scenario_id and b.active
                where s.name like 'Demo:%'""");
        cases.put("verdicts PASS, WARN, FAIL, NO_BASELINE and ERROR; a run from before verdicts has none, none is PENDING", """
                select count(distinct v.verdict) = 5 and count(*) filter (where r.verdict is null) = 1
                    and count(*) filter (where r.verdict = 'PENDING') = 0
                    and count(*) filter (where v.verdict is distinct from r.verdict) = 0
                from runs r join users u on u.id = r.started_by left join verdicts v on v.run_id = r.id
                where u.login like 'demo-%'""");
        cases.put("a verdict against a baseline replaced since, and a rule copy that differs from today's rule", """
                select bool_or(not b.active) and bool_or(vr.tolerance <> ru.tolerance)
                from verdict_rule_results vr join verdicts v on v.run_id = vr.run_id join baselines b on b.id = v.baseline_id
                join rules ru on ru.id = vr.rule_id join users u on u.id = b.set_by
                where u.login like 'demo-%'""");
        cases.put("confirmation: rules asking for 1, 2 and 5 runs; a WARN result, the first of its streak", """
                select (select array_agg(distinct ru.confirm_runs order by ru.confirm_runs) = '{1,2,5}'
                        from rules ru join scenarios s on s.id = ru.scenario_id where s.name like 'Demo:%')
                    and bool_or(vr.status = 'WARN' and vr.in_a_row = 1 and vr.confirm_runs = 2)
                    and bool_and(vr.status <> 'FAIL' or vr.in_a_row = vr.confirm_runs)
                from verdict_rule_results vr join runs r on r.id = vr.run_id join users u on u.id = r.started_by
                where u.login like 'demo-%'""");
        cases.put("a run history of 20 runs with 6 FAIL among PASS, two of them in a row (US-18)", """
                select count(*) = 20 and count(*) filter (where r.verdict = 'FAIL') = 6
                    and count(*) filter (where r.verdict = 'PASS') = 13
                from runs r join scenario_versions v on v.id = r.scenario_version_id join scenarios s on s.id = v.scenario_id
                where s.name = 'Demo: Search'""");
        cases.put("runs of a deleted target keep it, older runs have none", """
                select bool_or(t.deleted_at is not null) and bool_or(r.target_id is null)
                from runs r join users u on u.id = r.started_by left join targets t on t.id = r.target_id
                where u.login like 'demo-%'""");

        SoftAssertions softly = new SoftAssertions();
        cases.forEach((name, sql) -> softly.assertThat(jdbc.queryForObject(sql, Boolean.class)).as(name).isTrue());
        softly.assertAll();
    }

    @Test
    void everyDigestHoldsItsRequests() {
        load();
        String runs = demoRunList();
        SoftAssertions softly = new SoftAssertions();
        for (String table : List.of("metric_points", "run_metrics", "run_summary")) {
            jdbc.query("select digest, reqs from " + table + " where run_id in (" + runs + ")", rs -> {
                TDigest digest = DigestCodec.fromBytes(rs.getBytes("digest"));
                softly.assertThat(digest.size()).as(table + " digest weight").isEqualTo(rs.getLong("reqs"));
                if (digest.size() > 0) {
                    // t-digest keeps the smallest and the largest sample alone; merging relies on it
                    List<Centroid> centroids = new ArrayList<>(digest.centroids());
                    softly.assertThat(centroids.getFirst().count()).as(table + " first centroid").isEqualTo(1);
                    softly.assertThat(centroids.getLast().count()).as(table + " last centroid").isEqualTo(1);
                }
            });
        }
        jdbc.query("select digest, max from run_summary where run_id in (" + runs + ")", rs -> {
            softly.assertThat(DigestCodec.fromBytes(rs.getBytes("digest")).getMax()).as("summary max").isEqualTo(rs.getDouble("max"));
        });
        softly.assertAll();
    }

    @Test
    void theMetricsAreWhatTheApplicationComputesFromTheRawRows() {
        load();
        String runs = demoRunList();
        String seconds = """
                select run_id, second, workers, reqs, failed, vus, p50, p95, p99, mean, digest
                from run_metrics where run_id in (%s) order by run_id, second""".formatted(runs);
        String summaries = """
                select run_id, window_from, window_to, seconds, warmup_left_out, gap_seconds, reqs, failed, rps, error_rate,
                       p50, p95, p99, mean, max, partial, points, digest
                from run_summary where run_id in (%s) order by run_id""".formatted(runs);
        List<Map<String, Object>> seededSeconds = jdbc.queryForList(seconds);
        List<Map<String, Object>> seededSummaries = jdbc.queryForList(summaries);

        // Only the raw layer stays; the application rebuilds the other two from it
        jdbc.execute("set local role ltp_owner");
        jdbc.update("delete from run_summary where run_id in (" + runs + ")");
        jdbc.update("delete from run_metrics where run_id in (" + runs + ")");
        jdbc.execute("reset role");
        for (long run : demoRuns()) {
            cluster.aggregate(run, LATER);
        }

        SoftAssertions softly = new SoftAssertions();
        compare(softly, "second", seededSeconds, jdbc.queryForList(seconds));
        compare(softly, "summary", seededSummaries, jdbc.queryForList(summaries));
        softly.assertAll();
    }

    /**
     * Every demo verdict is what the application's detector decides from the stored summaries, with the
     * baseline the verdict names, its copies of the rules and the results of the runs compared before it against
     * the same baseline (US-14): verdict, reason, limits, statuses and counts of broken runs in a row.
     */
    @Test
    void theVerdictsAreWhatTheApplicationDecides() {
        load();
        SoftAssertions softly = new SoftAssertions();
        jdbc.query("""
                        select v.run_id, r.status, v.verdict, v.reason, v.baseline_id, b.run_id as baseline_run
                        from verdicts v join runs r on r.id = v.run_id left join baselines b on b.id = v.baseline_id
                        where v.run_id in (%s) order by v.run_id""".formatted(demoRunList()),
                rs -> {
                    long run = rs.getLong("run_id");
                    Long baselineRun = (Long) rs.getObject("baseline_run");
                    List<Map<String, Object>> results = jdbc.queryForList(
                            "select * from verdict_rule_results where run_id = ? order by id", run);
                    List<Rule> rules = results.stream()
                            .map(row -> new Rule(
                                    RuleMetric.valueOf((String) row.get("metric")),
                                    RuleOperator.valueOf((String) row.get("operator")),
                                    ToleranceType.valueOf((String) row.get("tolerance_type")),
                                    ((Number) row.get("tolerance")).doubleValue(),
                                    ((Number) row.get("confirm_runs")).intValue()))
                            .toList();
                    List<List<Earlier>> earlier = earlier(run, (Long) rs.getObject("baseline_id"));
                    List<Integer> brokenBefore = new ArrayList<>();
                    for (int i = 0; i < rules.size(); i++) {
                        brokenBefore.add(RegressionDetector.brokenInARow(
                                ((Number) results.get(i).get("rule_id")).longValue(), rules.get(i), earlier));
                    }
                    Decision decision = RegressionDetector.decide(
                            Ended.valueOf(rs.getString("status")),
                            measured(run),
                            baselineRun == null ? null : measured(baselineRun),
                            rules,
                            brokenBefore);
                    softly.assertThat(decision.verdict().name()).as("verdict of run " + run).isEqualTo(rs.getString("verdict"));
                    softly.assertThat(decision.reason()).as("reason of run " + run).isEqualTo(rs.getString("reason"));
                    softly.assertThat(decision.checks()).as("rule results of run " + run).hasSameSizeAs(results);
                    for (int i = 0; i < Math.min(results.size(), decision.checks().size()); i++) {
                        Check check = decision.checks().get(i);
                        Map<String, Object> row = results.get(i);
                        String label = "run " + run + " " + check.rule().condition();
                        softly.assertThat(((Number) row.get("limit_value")).doubleValue()).as(label + ": limit")
                                .isCloseTo(check.limit(), Percentage.withPercentage(1e-9));
                        softly.assertThat(row.get("status")).as(label + ": status").isEqualTo(check.status().name());
                        softly.assertThat(((Number) row.get("in_a_row")).intValue()).as(label + ": in a row")
                                .isEqualTo(check.inARow());
                        softly.assertThat(((Number) row.get("baseline_value")).doubleValue()).as(label + ": baseline")
                                .isEqualTo(check.baseline());
                        softly.assertThat(((Number) row.get("actual_value")).doubleValue()).as(label + ": actual")
                                .isEqualTo(check.actual());
                    }
                });
        softly.assertAll();
    }

    /** The rule results of the runs compared before {@code runId} against the same baseline, newest first. */
    private List<List<Earlier>> earlier(long runId, Long baselineId) {
        if (baselineId == null) {
            return List.of();
        }
        Map<Long, List<Earlier>> byRun = new LinkedHashMap<>();
        jdbc.query("""
                        select vr.* from verdict_rule_results vr join verdicts v on v.run_id = vr.run_id
                        where v.baseline_id = ? and vr.run_id < ? order by vr.run_id desc, vr.id""",
                (ResultSet row) -> {
                    byRun.computeIfAbsent(row.getLong("run_id"), id -> new ArrayList<>()).add(new Earlier(
                            row.getLong("rule_id"),
                            new Rule(RuleMetric.valueOf(row.getString("metric")),
                                    RuleOperator.valueOf(row.getString("operator")),
                                    ToleranceType.valueOf(row.getString("tolerance_type")),
                                    row.getDouble("tolerance"),
                                    row.getInt("confirm_runs")),
                            !"PASS".equals(row.getString("status"))));
                },
                baselineId, runId);
        return List.copyOf(byRun.values());
    }

    private Measured measured(long runId) {
        return jdbc.query("select p95, p99, mean, rps, error_rate, reqs from run_summary where run_id = ?",
                        (rs, n) -> new Measured(
                                (Double) rs.getObject("p95"), (Double) rs.getObject("p99"), (Double) rs.getObject("mean"),
                                rs.getDouble("rps"), rs.getDouble("error_rate"), rs.getLong("reqs")),
                        runId)
                .stream().findFirst().orElse(Measured.NONE);
    }

    /**
     * Same rows, and in each every column equal; except fractions (equal up to rounding) and percentiles
     * (within {@link #NEIGHBOURS} samples of the exact one). Digests are compared by what they give.
     */
    private static void compare(SoftAssertions softly, String what, List<Map<String, Object>> seeded,
            List<Map<String, Object>> computed) {
        softly.assertThat(computed).as(what + " rows").hasSameSizeAs(seeded);
        for (int i = 0; i < Math.min(seeded.size(), computed.size()); i++) {
            Map<String, Object> application = computed.get(i);
            Map<String, Object> seed = seeded.get(i);
            String row = what + " of run " + application.get("run_id")
                    + (application.containsKey("second") ? " at " + application.get("second") : "");
            double[] samples = samples((byte[]) seed.get("digest"));
            for (String column : new TreeSet<>(application.keySet())) {
                Object expected = application.get(column);
                Object actual = seed.get(column);
                String label = row + ": " + column;
                if (column.equals("digest")) {
                    continue;
                }
                // A second without requests has no percentiles and no mean, on both sides
                if (expected == null || actual == null) {
                    softly.assertThat(actual).as(label).isEqualTo(expected);
                    continue;
                }
                switch (column) {
                    case "p50", "p95", "p99" -> {
                        double q = Integer.parseInt(column.substring(1)) / 100.0;
                        softly.assertThat(((Number) expected).doubleValue())
                                .as(label + " of the application, seeded " + actual)
                                .isBetween(neighbour(samples, q, -NEIGHBOURS), neighbour(samples, q, NEIGHBOURS));
                    }
                    case "mean", "rps", "error_rate" -> softly.assertThat(((Number) actual).doubleValue()).as(label)
                            .isCloseTo(((Number) expected).doubleValue(), Percentage.withPercentage(1e-6));
                    default -> softly.assertThat(actual).as(label).isEqualTo(expected);
                }
            }
        }
    }

    /**
     * Every request a seeded digest holds, by response time. The script writes each response time as a
     * centroid of its own, so the digest's bytes (t-digest small encoding) are the exact samples.
     */
    private static double[] samples(byte[] digest) {
        ByteBuffer bytes = ByteBuffer.wrap(digest);
        assertThat(bytes.getInt()).as("small encoding").isEqualTo(2);
        bytes.position(4 + 8 + 8 + 4 + 2 + 2); // min, max, compression, array sizes
        List<Double> samples = new ArrayList<>();
        for (int centroids = bytes.getShort(), i = 0; i < centroids; i++) {
            float weight = bytes.getFloat();
            float mean = bytes.getFloat();
            for (int n = 0; n < weight; n++) {
                samples.add((double) mean);
            }
        }
        return samples.stream().mapToDouble(Double::doubleValue).toArray();
    }

    /**
     * The sample {@code places} below (negative) or above the exact {@code q} percentile (placed as percentile_cont
     * places it), then on to the next different response time. Many requests share a response time, and t-digest
     * interpolates between the means of merged centroids, so its estimate may fall between two response times.
     */
    private static double neighbour(double[] samples, double q, int places) {
        double position = q * (samples.length - 1);
        int step = places < 0 ? -1 : 1;
        int index = Math.clamp((places < 0 ? (int) Math.floor(position) : (int) Math.ceil(position)) + places,
                0, samples.length - 1);
        double value = samples[index];
        while (index + step >= 0 && index + step < samples.length && samples[index] == value) {
            index += step;
        }
        return samples[index];
    }

    private void load() {
        ScriptUtils.executeSqlScript(DataSourceUtils.getConnection(dataSource), new FileSystemResource(SEED));
        assertThat(jdbc.queryForObject("select current_user", String.class)).as("the script writes as").isEqualTo("ltp_app_write");
        // The checks that wait for the commit (V16: each verdict agrees with its rule results) run now, as the
        // test is rolled back instead
        jdbc.execute("set constraints all immediate");
        jdbc.execute("reset role");
    }

    private Map<String, Integer> counts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String table : ROWS.keySet()) {
            counts.put(table, jdbc.queryForObject("select count(*) from " + table, Integer.class));
        }
        return counts;
    }

    private List<Long> demoRuns() {
        return new ArrayList<>(jdbc.queryForList("""
                select r.id from runs r join users u on u.id = r.started_by
                where u.login like 'demo-%' order by r.created_at""", Long.class));
    }

    private String demoRunList() {
        return demoRuns().stream().map(String::valueOf).collect(Collectors.joining(","));
    }
}
