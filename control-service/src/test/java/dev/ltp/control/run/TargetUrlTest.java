package dev.ltp.control.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.ltp.control.config.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TargetUrlTest {

    @Test
    void keepsTheUrlAndTakesTheLowerCaseHost() {
        TargetUrl target = TargetUrl.parse("  HTTP://Demo-Target:8090/api?x=1 ");

        assertThat(target.url()).isEqualTo("http://Demo-Target:8090/api?x=1");
        assertThat(target.host()).isEqualTo("demo-target");
    }

    @Test
    void acceptsHttps() {
        assertThat(TargetUrl.parse("https://shop.example.org").host()).isEqualTo("shop.example.org");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "", " ", "demo-target:8090", "ftp://demo-target/", "file:///etc/passwd", "http:///path",
        "http://user:secret@demo-target:8090", "http://demo-target:8090/#top", "http://demo target/"
    })
    void rejectsUrlsThatAreNotPlainHttpTargets(String url) {
        assertThatThrownBy(() -> TargetUrl.parse(url))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.fieldErrors()).containsKey("targetUrl"));
    }

    @Test
    void rejectsTooLongUrls() {
        assertThatThrownBy(() -> TargetUrl.parse("http://demo-target/" + "a".repeat(2048)))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.fieldErrors().get("targetUrl"))
                        .contains("2048"));
    }
}
