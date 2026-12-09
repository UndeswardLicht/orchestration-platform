package dev.ltp.worker.tailer;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * T-06: which requests k6 reported count as going to another host than the run's verified one. The url
 * values are as k6 v2.4.0 writes them (checked in the T-06 spike): host case kept, user-info masked.
 */
class EgressCheckTest {

    final EgressCheck check = new EgressCheck("demo-target");

    @Test
    void theVerifiedHostIsAllowedOnAnyPortSchemeAndPathAndInAnyCase() {
        assertThat(check.foreignHost("http_reqs", "http://demo-target:8090/cart?id=1")).isEmpty();
        assertThat(check.foreignHost("http_reqs", "https://demo-target/")).isEmpty();
        assertThat(check.foreignHost("http_reqs", "http://DEMO-Target./x")).as("case and trailing dot").isEmpty();
        assertThat(check.foreignHost("http_reqs", "http://****:****@demo-target/x")).as("user-info").isEmpty();
        assertThat(check.foreignHost("ws_sessions", "wss://demo-target:8443/ws")).isEmpty();
        assertThat(check.foreignHost("grpc_req_duration", "demo-target:9000/shop.Cart/Add")).isEmpty();
    }

    @Test
    void anyOtherHostIsForeign() {
        assertThat(check.foreignHost("http_reqs", "http://api.example.org/items")).contains("api.example.org");
        assertThat(check.foreignHost("http_reqs", "https://API.Example.org:8443")).contains("api.example.org");
        assertThat(check.foreignHost("http_reqs", "http://****:****@other:80/")).contains("other");
        assertThat(check.foreignHost("ws_sessions", "ws://chat.example.org/ws")).contains("chat.example.org");
        assertThat(check.foreignHost("grpc_req_duration", "grpc.example.org:443/shop.Cart/Add"))
                .contains("grpc.example.org");
    }

    @Test
    void aSubDomainOrTheHostsIpAddressIsAnotherHost() {
        // Same rules as the target verification (US-21): each host name is verified on its own
        assertThat(check.foreignHost("http_reqs", "http://api.demo-target/")).contains("api.demo-target");
        assertThat(check.foreignHost("http_reqs", "http://demo-target.evil.example/")).contains("demo-target.evil.example");
        assertThat(check.foreignHost("http_reqs", "http://172.19.0.2:8090/")).contains("172.19.0.2");
        assertThat(check.foreignHost("http_reqs", "http://[::1]:8090/")).contains("::1");
    }

    @Test
    void anIpAddressTargetAllowsExactlyThatAddress() {
        EgressCheck ip = new EgressCheck("203.0.113.10");

        assertThat(ip.foreignHost("http_reqs", "http://203.0.113.10:8080/")).isEmpty();
        assertThat(ip.foreignHost("http_reqs", "http://203.0.113.11/")).contains("203.0.113.11");
    }

    @Test
    void aUrlThatNamesNoHostCannotBeChecked() {
        // The script's own name tag replaces the url, e.g. name: 'GET /cart'
        assertThat(check.foreignHost("http_reqs", "GET /cart")).isEmpty();
        assertThat(check.foreignHost("http_reqs", "api.example.org/items")).as("no scheme: a name, not a URL").isEmpty();
        assertThat(check.foreignHost("http_reqs", "")).isEmpty();
        assertThat(check.foreignHost("http_reqs", null)).isEmpty();
        assertThat(check.foreignHost("http_reqs", "http:///path")).as("empty host").isEmpty();
    }

    @Test
    void aTemplateUrlStillNamesItsHost() {
        // http.url`…${id}` keeps the template text in the url tag
        assertThat(check.foreignHost("http_reqs", "http://other/5-${}")).contains("other");
        assertThat(check.foreignHost("http_reqs", "http://demo-target/items/${}")).isEmpty();
    }

    @Test
    void aVeryLongHostIsCutToTheLengthOfADnsName() {
        assertThat(check.foreignHost("http_reqs", "http://" + "a".repeat(400) + "/"))
                .hasValueSatisfying(host -> assertThat(host).hasSize(EgressCheck.MAX_HOST));
    }

    @Test
    void theAllowedHostIsComparedInLowerCaseWithoutTrailingDot() {
        assertThat(new EgressCheck("Demo-Target.").allowedHost()).isEqualTo("demo-target");
    }
}
