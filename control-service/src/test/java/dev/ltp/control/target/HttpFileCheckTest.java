package dev.ltp.control.target;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpConnectTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;

/** US-21 file method: which URLs are asked for, in which order, and what each answer means. */
class HttpFileCheckTest {

    static final String HOST = "api.example.test";
    static final String TOKEN = "T".repeat(43);

    final List<URI> asked = new ArrayList<>();

    @Test
    void httpsOnTheStandardPortFirstAndNothingElseWhenItHasTheToken() {
        CheckResult result = check(uri -> new WellKnownFetcher.Response(200, bytes(TOKEN)));

        assertThat(result.isFound()).isTrue();
        assertThat(result.foundBy()).isEqualTo(VerificationMethod.HTTP);
        assertThat(asked).containsExactly(URI.create("https://" + HOST + "/.well-known/ltp-verification/" + TOKEN));
    }

    @Test
    void thenPlainHttpOnTheStandardPort() {
        CheckResult result = check(uri -> {
            if (uri.getScheme().equals("https")) {
                throw new ConnectException("Connection refused");
            }
            return new WellKnownFetcher.Response(200, bytes("  " + TOKEN + "\r\n"));
        });

        assertThat(result.isFound()).as("white space around the token is ignored").isTrue();
        assertThat(asked).extracting(URI::getScheme).containsExactly("https", "http");
        assertThat(asked).extracting(URI::getPort).containsOnly(-1);
    }

    @Test
    void eachSchemeSaysWhatCameBackWithoutRepeatingTheContent() {
        CheckResult result = check(uri -> uri.getScheme().equals("https")
                ? new WellKnownFetcher.Response(200, bytes("<html>private dashboard</html>"))
                : new WellKnownFetcher.Response(500, bytes("stack trace")));

        assertThat(result.isFound()).isFalse();
        assertThat(result.error()).isEqualTo("HTTPS: the file does not contain this target's token; HTTP: status 500");
    }

    @Test
    void aRedirectIsReportedNotFollowed() {
        CheckResult result = check(uri -> new WellKnownFetcher.Response(307, new byte[0]));

        assertThat(result.error()).startsWith("HTTPS: redirect (status 307) not followed");
        assertThat(asked).hasSize(2);
    }

    @Test
    void contentLongerThan1KiBIsNotTheTokenEvenIfItStartsWithIt() {
        CheckResult result = check(uri -> new WellKnownFetcher.Response(200, bytes(TOKEN + " ".repeat(1000))));

        assertThat(result.isFound()).isFalse();
        assertThat(result.error()).contains("longer than 1024 bytes");
    }

    @Test
    void connectionFailuresAreNamed() {
        assertThat(HttpFileCheck.describe(new HttpConnectTimeoutException("HTTP connect timed out"))).isEqualTo("no answer within 5 s");
        assertThat(HttpFileCheck.describe(new ConnectException("x"))).isEqualTo("connection refused or unreachable");
        IOException unresolved = new ConnectException("x");
        unresolved.initCause(new UnresolvedAddressException());
        assertThat(HttpFileCheck.describe(unresolved)).isEqualTo("host name not found");
        assertThat(HttpFileCheck.describe(new UnknownHostException("x"))).isEqualTo("host name not found");
        assertThat(HttpFileCheck.describe(new SSLHandshakeException("PKIX"))).startsWith("TLS failed");
        assertThat(HttpFileCheck.describe(new IOException("reset"))).isEqualTo("connection failed");
    }

    private CheckResult check(Fetch fetch) {
        WellKnownFetcher fetcher = uri -> {
            asked.add(uri);
            return fetch.get(uri);
        };
        return new HttpFileCheck(fetcher).check(HOST, TOKEN);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    interface Fetch {
        WellKnownFetcher.Response get(URI uri) throws IOException;
    }
}
