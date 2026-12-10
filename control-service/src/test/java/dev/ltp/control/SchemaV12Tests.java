package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * The rules the V12 migration (API tokens, US-24) puts into the database itself. Plain SQL on purpose, like
 * {@link SchemaV11Tests}; the user comes from {@link SchemaV2Tests}' helpers. Every test is rolled back.
 */
@IntegrationTest
@Transactional
@AsDatabaseOwner
class SchemaV12Tests {

    static final String HASH = "0123456789abcdef".repeat(4);

    @Autowired
    JdbcTemplate jdbc;

    final SchemaV2Tests v2 = new SchemaV2Tests();

    @BeforeEach
    void aUser() {
        v2.jdbc = jdbc;
        v2.createVersionAndWorker();
    }

    @Test
    void migrationV12IsApplied() {
        assertThat(jdbc.queryForList("select version from flyway_schema_history where success", String.class)).contains("12");
        assertThat(jdbc.queryForList("select indexname from pg_indexes where tablename = 'api_tokens'", String.class))
                .as("every foreign key is indexed, and the hash is unique")
                .contains("api_tokens_user_idx", "api_tokens_token_hash_key");
    }

    @Test
    void theHashIs64LowerCaseHexCharactersAndUnique() {
        assertThatCode(() -> insert(HASH, "ltp_Abcd1234")).doesNotThrowAnyException();

        v2.assertRejected(() -> insert(HASH, "ltp_Abcd1234")).hasMessageContaining("api_tokens_token_hash_key");
        v2.assertRejected(() -> insert(HASH.toUpperCase().replace('0', '1'), "ltp_Abcd1234")).hasMessageContaining("api_tokens_token_hash_check");
        v2.assertRejected(() -> insert(HASH.substring(1), "ltp_Abcd1234")).hasMessageContaining("api_tokens_token_hash_check");
        v2.assertRejected(() -> insert("ltp_" + "a".repeat(43), "ltp_Abcd1234"))
                .as("the token itself is never stored")
                .hasMessageContaining("api_tokens_token_hash_check");
    }

    @Test
    void thePrefixIsLtpAnd8Base62Characters() {
        assertThatCode(() -> insert(hash('1'), "ltp_00000000")).doesNotThrowAnyException();
        for (String prefix : new String[] {"ltp_0000000", "LTP_00000000", "ltp_0000000_", "abc_00000000", ""}) {
            v2.assertRejected(() -> insert(hash('2'), prefix)).as(prefix).hasMessageContaining("api_tokens_prefix_check");
        }
        v2.assertRejected(() -> insert(hash('2'), "ltp_000000000")).hasMessageContaining("value too long");
    }

    @Test
    void aTokenHasANameAndItsTimesComeAfterItsCreation() {
        v2.assertRejected(() -> jdbc.update(
                        "insert into api_tokens (user_id, name, token_hash, prefix) values (?, '  ', ?, 'ltp_Abcd1234')", v2.userId, hash('3')))
                .hasMessageContaining("api_tokens_name_check");
        long id = insert(hash('4'), "ltp_Abcd1234");

        v2.assertRejected(() -> jdbc.update("update api_tokens set expires_at = created_at where id = ?", id))
                .hasMessageContaining("api_tokens_expires_ck");
        v2.assertRejected(() -> jdbc.update("update api_tokens set last_used_at = created_at - interval '1 second' where id = ?", id))
                .hasMessageContaining("api_tokens_used_ck");
        v2.assertRejected(() -> jdbc.update("update api_tokens set revoked_at = created_at - interval '1 second' where id = ?", id))
                .hasMessageContaining("api_tokens_revoked_ck");
        assertThatCode(() -> jdbc.update(
                        "update api_tokens set expires_at = created_at + interval '90 days', last_used_at = created_at, revoked_at = created_at where id = ?",
                        id))
                .doesNotThrowAnyException();
    }

    @Test
    void aTokenBelongsToAUser() {
        v2.assertRejected(() -> jdbc.update(
                        "insert into api_tokens (user_id, name, token_hash, prefix) values (-1, 'x', ?, 'ltp_Abcd1234')", hash('5')))
                .hasMessageContaining("api_tokens_user_id_fkey");
    }

    private long insert(String hash, String prefix) {
        return jdbc.queryForObject(
                "insert into api_tokens (user_id, name, token_hash, prefix) values (?, 'CI', ?, ?) returning id",
                Long.class, v2.userId, hash, prefix);
    }

    private static String hash(char c) {
        return String.valueOf(c).repeat(64);
    }
}
