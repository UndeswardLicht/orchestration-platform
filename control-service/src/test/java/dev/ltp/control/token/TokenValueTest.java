package dev.ltp.control.token;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** US-24: the token format (BVA on length and characters), base62 encoding and hashing. */
class TokenValueTest {

    @Test
    void aTokenIsLtpAnd43Base62CharactersAndEveryTokenIsNew() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            String token = TokenValue.generate();
            assertThat(token).hasSize(47).matches(TokenValue.FORMAT);
            assertThat(TokenValue.looksLikeToken(token)).isTrue();
            assertThat(seen.add(token)).isTrue();
        }
    }

    @Test
    void base62KeepsLeadingZerosAndCoversTheWholeRangeOf32Bytes() {
        assertThat(TokenValue.base62(new byte[32])).isEqualTo("0".repeat(43));
        byte[] one = new byte[32];
        one[31] = 61;
        assertThat(TokenValue.base62(one)).isEqualTo("0".repeat(42) + "z");
        one[31] = 62;
        assertThat(TokenValue.base62(one)).isEqualTo("0".repeat(41) + "10");
        byte[] max = new byte[32];
        java.util.Arrays.fill(max, (byte) 0xff);
        // 2^256 - 1 still fits in 43 base62 digits, and decoding gives the same number back
        assertThat(TokenValue.base62(max)).hasSize(43);
        assertThat(decode(TokenValue.base62(max))).isEqualTo(new java.math.BigInteger(1, max));
        byte[] random = new byte[32];
        new java.util.Random(24).nextBytes(random);
        assertThat(decode(TokenValue.base62(random))).isEqualTo(new java.math.BigInteger(1, random));
    }

    @Test
    void theHashIsTheLowerCaseHexSha256AndThePrefixTheFirst12Characters() {
        String token = "ltp_" + "0".repeat(43);
        assertThat(TokenValue.hash("abc")).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(TokenValue.hash(token)).matches("^[0-9a-f]{64}$");
        assertThat(TokenValue.prefix(token)).isEqualTo("ltp_00000000");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "ltp_012345678901234567890123456789012345678901",   // 42 characters after ltp_
        "ltp_01234567890123456789012345678901234567890123", // 44
        "LTP_0123456789012345678901234567890123456789012",  // prefix in upper case
        "ltp-0123456789012345678901234567890123456789012",  // wrong separator
        "ltp_012345678901234567890123456789012345678901_",  // base64url character
        "ltp_01234567890123456789012345678901234567890 1",  // space
        ""
    })
    void anythingElseIsNotAToken(String text) {
        assertThat(TokenValue.looksLikeToken(text)).isFalse();
    }

    @Test
    void nullIsNotAToken() {
        assertThat(TokenValue.looksLikeToken(null)).isFalse();
    }

    private static java.math.BigInteger decode(String base62) {
        String digits = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz";
        java.math.BigInteger value = java.math.BigInteger.ZERO;
        for (char c : base62.toCharArray()) {
            value = value.multiply(java.math.BigInteger.valueOf(62)).add(java.math.BigInteger.valueOf(digits.indexOf(c)));
        }
        return value;
    }
}
