package dev.ltp.worker.runner;

import static org.assertj.core.api.Assertions.assertThat;

import dev.ltp.common.protocol.WorkerProtocol;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * T-15 (R-2): what the user sees of k6's log. The lines are the real output of the pinned k6 2.4.0 for broken
 * scripts; {@link K6ContainerRunnerTest} checks that k6 still writes them so.
 */
class K6ErrorLinesTest {

    static final String TIME = "time=\"2026-12-26T08:34:12Z\" ";
    static final String DIR = "file:///k6-io/run-12/seg-40-a1/";

    @Test
    void aScriptErrorIsShownWithItsLineAndWithoutTheContainersPath() {
        assertThat(K6ErrorLines.of(TIME + "level=error msg=\"ReferenceError: settings is not defined\\n\\tat " + DIR
                + "script.js:2:11(11)\\n\" hint=\"script exception\" source=stacktrace\n"))
                .isEqualTo("ReferenceError: settings is not defined\n  at script.js:2:11(11)");
    }

    @Test
    void aSyntaxErrorIsShownWithItsLine() {
        assertThat(K6ErrorLines.of(TIME + "level=error msg=\"could not initialize '/k6-io/run-12/seg-40-a1/entry.js': "
                + "could not load JS test '" + DIR + "entry.js': " + DIR + "script.js: Line 2:71 Unexpected token } "
                + "(and 1 more errors)\""))
                .isEqualTo("could not initialize 'entry.js': could not load JS test 'entry.js': script.js: Line 2:71 "
                        + "Unexpected token } (and 1 more errors)");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        // what the script prints is not k6's error, even at this level, and may hold a secret
        "level=error msg=\"token abc\" source=console",
        "level=info msg=hello source=console",
        // the results count failed requests
        "level=warning msg=\"Request Failed\" error=\"Get \\\"http://shop/?token=abc\\\": connection refused\"",
        // the run already says that the worker stopped k6
        "level=error msg=\"test run was aborted because k6 received a 'terminated' signal\"",
        // exit code 99, a normal end
        "level=error msg=\"thresholds on metrics 'http_req_failed, checks' have been crossed\"",
        "level=error msg=\"\"",
    })
    void whatIsNotAnErrorOfK6IsLeftOut(String line) {
        assertThat(K6ErrorLines.of(TIME + line)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "\n\n", "no fields here", "level=error", "level=error msg=\"", "=", "level", "\\"})
    void aLogWithoutAReadableErrorGivesNothing(String log) {
        assertThat(K6ErrorLines.of(log)).isNull();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            level=error msg=plain                                      | plain
            level=fatal msg="no flags"                                 | no flags
            level=error msg="a \\"quoted\\" \\\\ word"                 | a "quoted" \\ word
            level=error msg="gr\\u00fc\\xdf \\U0001F600"                | grüß 😀
            level=error msg="could not write" error="disk full"        | could not write: disk full
            level=error error="disk full"                              | disk full
            level=error msg="\\x1b[31mred\\x1b[0m\\x00 end"            | red end
            level=error msg="cut off in the mid                        | cut off in the mid
            """)
    void theValueIsReadAsGoWroteIt(String line, String expected) {
        assertThat(K6ErrorLines.of(line)).isEqualTo(expected);
    }

    /** A script that throws in every iteration logs the same error again and again. */
    @Test
    void eachDifferentErrorIsShownOnceAndOnlyTheLastTen() {
        String log = IntStream.range(0, 3000)
                .mapToObj(i -> "level=error msg=\"error " + i % 12 + "\"")
                .collect(Collectors.joining("\n"));

        assertThat(K6ErrorLines.of(log).lines()).hasSize(10).startsWith("error 2").endsWith("error 11");
    }

    @Test
    void longErrorsAreCutToWhatTheProtocolTakes() {
        String one = "level=error msg=\"" + "x".repeat(5000) + "\"";
        assertThat(K6ErrorLines.of(one)).hasSize(K6ErrorLines.MAX_MESSAGE_LENGTH).endsWith("x…");

        String ten = IntStream.range(0, 10)
                .mapToObj(i -> "level=error msg=\"" + i + "😀".repeat(2000) + "\"")
                .collect(Collectors.joining("\n"));
        assertThat(K6ErrorLines.of(ten).length()).isBetween(WorkerProtocol.MAX_K6_ERRORS - 1, WorkerProtocol.MAX_K6_ERRORS);
        assertThat(K6ErrorLines.of(ten)).endsWith("😀…");
    }

    /** One line of a megabyte with many escapes: read once, without recursion. */
    @Test
    void aHugeLineIsReadQuickly() {
        assertThat(K6ErrorLines.of("level=error msg=\"" + "\\n\\\"".repeat(250_000) + "\"")).isNotNull();
    }
}
