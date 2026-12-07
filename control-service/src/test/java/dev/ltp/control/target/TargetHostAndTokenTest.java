package dev.ltp.control.target;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ltp.control.config.ApiException;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** US-21: what a target's host is, and what its token looks like. */
class TargetHostAndTokenTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            api.example.com                     | api.example.com
            '  API.Example.COM '                | api.example.com
            demo-target                         | demo-target
            10.20.30.40                         | 10.20.30.40
            https://Api.Example.com:8443/x?y=1  | api.example.com
            http://demo-target:8090             | demo-target
            """)
    void aHostIsLowerCaseWithoutSchemePortOrPath(String raw, String host) {
        assertThat(TargetHost.parse(raw)).isEqualTo(host);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "api.example.com:443", "api.example.com/path", "[::1]", "http://[::1]:80/", "a_b.test",
        "-a.test", "a-.test", "a..test", ".a.test", "a.test.", "user@a.test", "http://u:p@a.test/", "ftp:/x"})
    void anythingElseIsRejectedNamingTheField(String raw) {
        assertThatThrownBy(() -> TargetHost.parse(raw))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.fieldErrors()).containsKey("host"));
    }

    @Test
    void aLabelHasAtMost63AndAHostAtMost253Characters() {
        assertThat(TargetHost.parse("a".repeat(63) + ".test")).hasSize(68);
        assertThatThrownBy(() -> TargetHost.parse("a".repeat(64) + ".test")).isInstanceOf(ApiException.class);
        String longest = ("a".repeat(49) + ".").repeat(5) + "abc";
        assertThat(longest).hasSize(253);
        assertThat(TargetHost.parse(longest)).isEqualTo(longest);
        assertThatThrownBy(() -> TargetHost.parse(longest + "d")).isInstanceOf(ApiException.class);
    }

    @Test
    void tokensAre43Base64UrlCharactersAndDoNotRepeat() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String token = TargetToken.generate();
            assertThat(token).matches("[A-Za-z0-9_-]{43}");
            assertThat(seen.add(token)).isTrue();
        }
        assertThat(TargetToken.filePath("t")).isEqualTo("/.well-known/ltp-verification/t");
        assertThat(TargetToken.dnsName("api.example.com")).isEqualTo("_ltp-challenge.api.example.com");
        assertThat(TargetToken.txtValue("t")).isEqualTo("ltp-verify=t");
    }
}
