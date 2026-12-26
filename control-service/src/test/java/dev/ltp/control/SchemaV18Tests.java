package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ltp.control.baseline.BaselineFixture;
import dev.ltp.control.baseline.BaselineFixture.Results;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The V18 migration (T-15): {@code runs.k6_errors}, what k6 logged as errors. Plain SQL on purpose, like {@link
 * SchemaV17Tests}. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV18Tests {

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV2Tests v2 = new SchemaV2Tests();
    long run;

    @BeforeEach
    void aCompletedRun() {
        v2.jdbc = jdbc;
        v2.createVersionAndWorker();
        BaselineFixture fixture = new BaselineFixture(jdbc);
        run = fixture.run(fixture.scenario(v2.userId), 1, v2.userId, "COMPLETED", Results.COMPLETE, 80);
    }

    @Test
    void migrationV18IsAppliedAndExistingRunsHaveNoErrors() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("18");
        assertThat(errors()).isNull();
    }

    /** k6 ends normally when the script throws in its iterations, so not only FAILED runs have errors. */
    @Test
    void aCompletedRunTakesErrorsUpTo4000Characters() {
        set("x".repeat(4000));
        assertThat(errors()).hasSize(4000);

        assertThatThrownBy(() -> set("x".repeat(4001))).isInstanceOf(DataIntegrityViolationException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", " \n\t"})
    void noErrorsIsNullAndNeverABlankText(String blank) {
        assertThatThrownBy(() -> set(blank))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("runs_k6_errors_ck");
    }

    private void set(String errors) {
        jdbc.update("update runs set k6_errors = ? where id = ?", errors, run);
    }

    private String errors() {
        return jdbc.queryForObject("select k6_errors from runs where id = ?", String.class, run);
    }
}
