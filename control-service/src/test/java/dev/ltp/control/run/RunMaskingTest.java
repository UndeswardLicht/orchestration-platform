package dev.ltp.control.run;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.control.auth.Role;
import dev.ltp.control.regression.Verdict;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What a VIEWER may not see of a run (US-09 masking), in the REST answers and the live stream. */
class RunMaskingTest {

    static RunSummary run(String startedBy, String cancelledBy, String targetUrl) {
        return new RunSummary(481, 12, "Checkout API", 3, 31, targetUrl, new LoadProfile.ConstantVus(200), 120, 4, 1000,
                null, 512, 10, RunStatus.CANCELLING, null, startedBy, RunSource.UI, Instant.parse("2026-11-30T10:00:00Z"),
                Instant.parse("2026-11-30T10:00:03Z"), null, cancelledBy, Instant.parse("2026-11-30T10:01:10Z"), false, false,
                Verdict.PENDING);
    }

    @Test
    void aViewerSeesNeitherWhoStartedNorWhoCancelledNorTheQueryOfTheTarget() {
        RunSummary masked = RunMasking.mask(run("dana", "vera", "https://shop.example:8443/api?token=s3cret#x"), Role.VIEWER);

        assertThat(masked.startedBy()).isEqualTo("d***");
        assertThat(masked.cancelledBy()).isEqualTo("v***");
        assertThat(masked.targetUrl()).isEqualTo("https://shop.example:8443/api");
        assertThat(masked).usingRecursiveComparison()
                .ignoringFields("startedBy", "cancelledBy", "targetUrl")
                .isEqualTo(run("dana", "vera", "https://shop.example:8443/api?token=s3cret#x"));
    }

    @Test
    void developersAndAdminsSeeEverything() {
        RunSummary run = run("dana", "vera", "https://shop.example/api?token=s3cret");
        assertThat(RunMasking.mask(run, Role.DEVELOPER)).isSameAs(run);
        assertThat(RunMasking.mask(run, Role.ADMIN)).isSameAs(run);
    }

    @Test
    void detailsAndPagesAreMaskedToo() {
        RunSummary run = run("dana", null, "http://demo-target:8090");
        RunDetails details = new RunDetails(run, List.of(), null, null, null);
        RunPage page = new RunPage(List.of(run), 0, 20, 1);

        assertThat(RunMasking.mask(details, Role.VIEWER).run().startedBy()).isEqualTo("d***");
        assertThat(RunMasking.mask(details, Role.VIEWER).run().cancelledBy()).isNull();
        assertThat(RunMasking.mask(page, Role.VIEWER).items()).singleElement()
                .satisfies(item -> assertThat(item.startedBy()).isEqualTo("d***"));
        assertThat(RunMasking.mask(page, Role.VIEWER).total()).isEqualTo(1);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "NULL", textBlock = """
            http://demo-target:8090                     | http://demo-target:8090
            http://demo-target:8090/                    | http://demo-target:8090/
            https://shop.example/a/b?x=1&y=2            | https://shop.example/a/b
            https://user:pw@shop.example/a              | https://shop.example/a
            http://[::1]:8080/x?q                       | http://[::1]:8080/x
            not a url                                   | (hidden)
            /relative/only                              | (hidden)
            NULL                                        | NULL
            """)
    void theTargetKeepsSchemeHostPortAndPath(String url, String expected) {
        assertThat(RunMasking.targetUrl(url)).isEqualTo(expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "NULL", textBlock = """
            dana          | d***
            a             | a***
            ü-user        | ü***
            NULL          | NULL
            """)
    void aLoginKeepsOnlyItsFirstLetter(String login, String expected) {
        assertThat(RunMasking.login(login)).isEqualTo(expected);
    }
}
