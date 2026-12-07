package dev.ltp.control.target;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** US-21 DNS method: the record's name and value, and what a wrong, missing or failed lookup says. */
class DnsTxtCheckTest {

    static final String TOKEN = "Ab3_-".repeat(8) + "xyz";

    @Test
    void theRightRecordAmongOthersVerifies() {
        CheckResult result = new DnsTxtCheck(name -> name.equals("_ltp-challenge.api.example.test")
                        ? List.of("v=spf1 -all", " ltp-verify=" + TOKEN + " ")
                        : List.of())
                .check("api.example.test", TOKEN);

        assertThat(result.foundBy()).isEqualTo(VerificationMethod.DNS);
    }

    @Test
    void aWrongTokenIsNamedWithoutShowingTheRecords() {
        CheckResult result = new DnsTxtCheck(name -> List.of("ltp-verify=old-token", "ltp-verify=" + TOKEN.toUpperCase()))
                .check("api.example.test", TOKEN);

        assertThat(result.error())
                .isEqualTo("DNS: 2 TXT records at _ltp-challenge.api.example.test, none is ltp-verify=<this target's token>");
    }

    @Test
    void noRecordAndAFailedLookupAreTold() {
        assertThat(new DnsTxtCheck(name -> List.of()).check("x.test", TOKEN).error())
                .isEqualTo("DNS: no TXT record at _ltp-challenge.x.test");
        assertThat(new DnsTxtCheck(name -> {
                            throw new TxtResolver.LookupFailed("no answer from the DNS server", null);
                        })
                        .check("x.test", TOKEN)
                        .error())
                .isEqualTo("DNS: lookup of _ltp-challenge.x.test failed (no answer from the DNS server)");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '\'', textBlock = """
            ltp-verify=abc            | ltp-verify=abc
            "ltp-verify=abc"          | ltp-verify=abc
            "ltp-verify=ab" "c"       | ltp-verify=abc
            "a b" "c"                 | a bc
            """)
    void jndiCharacterStringsAreJoined(String raw, String value) {
        assertThat(JndiTxtResolver.joinCharacterStrings(raw)).isEqualTo(value);
    }
}
