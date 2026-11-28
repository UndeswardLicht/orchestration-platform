package dev.ltp.control.admin;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

/**
 * US-22: an administrator sets the maximum request rate and duration per run; every signed-in user can
 * read them. Every test is rolled back, so the defaults (1 000 requests/s, 30 min) stay.
 */
@IntegrationTest
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class LimitsApiTests {

    static final String URL = "/api/v1/settings/limits";

    @Autowired
    MockMvc mvc;

    @Autowired
    UserService userService;

    @Autowired
    JdbcTemplate jdbc;

    MockHttpSession admin;

    @BeforeEach
    void signIn() throws Exception {
        admin = login(mvc, IntegrationTest.ADMIN_LOGIN, IntegrationTest.ADMIN_PASSWORD);
    }

    @Test
    void theDefaultsAre1000RequestsPerSecondAnd30MinutesAndEveryRoleCanReadThem() throws Exception {
        jdbc.update("update settings set value = '1000', updated_by = null where key = 'max_rps'");
        jdbc.update("update settings set value = '1800', updated_by = null where key = 'max_duration_sec'");

        mvc.perform(get(URL).session(signInAs(Role.VIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxRps").value(1000))
                .andExpect(jsonPath("$.maxDurationSec").value(1800))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.updatedBy").isEmpty());
        mvc.perform(get(URL).session(signInAs(Role.DEVELOPER))).andExpect(status().isOk());
    }

    @Test
    void anAdminChangesTheLimitsAndTheChangeIsAudited(CapturedOutput output) throws Exception {
        jdbc.update("update settings set value = '1000' where key = 'max_rps'");
        jdbc.update("update settings set value = '1800' where key = 'max_duration_sec'");

        update(admin, "{\"maxRps\": 500, \"maxDurationSec\": 900}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxRps").value(500))
                .andExpect(jsonPath("$.maxDurationSec").value(900))
                .andExpect(jsonPath("$.updatedBy").value(IntegrationTest.ADMIN_LOGIN));

        mvc.perform(get(URL).session(signInAs(Role.VIEWER)))
                .andExpect(jsonPath("$.maxRps").value(500))
                .andExpect(jsonPath("$.maxDurationSec").value(900))
                .andExpect(jsonPath("$.updatedBy").value(IntegrationTest.ADMIN_LOGIN));
        assertThat(jdbc.queryForList("select value from settings where key in ('max_rps', 'max_duration_sec') order by key",
                        String.class))
                .containsExactly("900", "500");
        assertThat(output.getOut())
                .contains("action=limits.changed user=" + IntegrationTest.ADMIN_LOGIN + " maxRps=1000->500 maxDurationSec=1800->900");
    }

    @Test
    void onlyAnAdminMayChangeTheLimits() throws Exception {
        String before = jdbc.queryForObject("select value from settings where key = 'max_rps'", String.class);

        update(signInAs(Role.DEVELOPER), "{\"maxRps\": 5000, \"maxDurationSec\": 900}").andExpect(status().isForbidden());
        update(signInAs(Role.VIEWER), "{\"maxRps\": 5000, \"maxDurationSec\": 900}").andExpect(status().isForbidden());

        assertThat(jdbc.queryForObject("select value from settings where key = 'max_rps'", String.class)).isEqualTo(before);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "{\"maxDurationSec\": 900}                    | maxRps",
        "{\"maxRps\": 0, \"maxDurationSec\": 900}      | maxRps",
        "{\"maxRps\": 100001, \"maxDurationSec\": 900} | maxRps",
        "{\"maxRps\": 500}                            | maxDurationSec",
        "{\"maxRps\": 500, \"maxDurationSec\": 9}      | maxDurationSec",
        "{\"maxRps\": 500, \"maxDurationSec\": 86401}  | maxDurationSec"
    })
    void valuesOutOfRangeAreRejectedNamingTheField(String body, String field) throws Exception {
        update(admin, body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value(field));
    }

    @Test
    void signedOutUsersCannotReadTheLimits() throws Exception {
        mvc.perform(get(URL)).andExpect(status().isUnauthorized());
    }

    MockHttpSession signInAs(Role role) throws Exception {
        String login = TEST_LOGIN_PREFIX + role.name().toLowerCase() + "-" + System.nanoTime();
        userService.create(login, null, PASSWORD, role);
        return login(mvc, login, PASSWORD);
    }

    ResultActions update(MockHttpSession session, String body) throws Exception {
        return mvc.perform(put(URL).session(session).with(browserCsrf()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
