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
 * US-22: an administrator sets the maximum request rate and duration per run; US-08: and the CPU and
 * memory of each k6 container. Every signed-in user can read them. Every test is rolled back, so the
 * defaults (1 000 requests/s, 30 min, 1 CPU, 512 MB) stay.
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
    void theDefaultsAre1000RequestsPerSecond30Minutes1CpuAnd512MbAndEveryRoleCanReadThem() throws Exception {
        resetToDefaults();

        mvc.perform(get(URL).session(signInAs(Role.VIEWER)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxRps").value(1000))
                .andExpect(jsonPath("$.maxDurationSec").value(1800))
                .andExpect(jsonPath("$.k6Cpus").value(1))
                .andExpect(jsonPath("$.k6MemoryMb").value(512))
                .andExpect(jsonPath("$.warmupSec").value(10))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty())
                .andExpect(jsonPath("$.updatedBy").isEmpty());
        mvc.perform(get(URL).session(signInAs(Role.DEVELOPER))).andExpect(status().isOk());
    }

    @Test
    void anAdminChangesTheLimitsAndTheChangeIsAudited(CapturedOutput output) throws Exception {
        resetToDefaults();

        update(admin, "{\"maxRps\": 500, \"maxDurationSec\": 900, \"k6Cpus\": 2.50, \"k6MemoryMb\": 1024, \"warmupSec\": 15}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.maxRps").value(500))
                .andExpect(jsonPath("$.maxDurationSec").value(900))
                .andExpect(jsonPath("$.k6Cpus").value(2.5))
                .andExpect(jsonPath("$.k6MemoryMb").value(1024))
                .andExpect(jsonPath("$.warmupSec").value(15))
                .andExpect(jsonPath("$.updatedBy").value(IntegrationTest.ADMIN_LOGIN));

        mvc.perform(get(URL).session(signInAs(Role.VIEWER)))
                .andExpect(jsonPath("$.maxRps").value(500))
                .andExpect(jsonPath("$.maxDurationSec").value(900))
                .andExpect(jsonPath("$.k6Cpus").value(2.5))
                .andExpect(jsonPath("$.k6MemoryMb").value(1024))
                .andExpect(jsonPath("$.updatedBy").value(IntegrationTest.ADMIN_LOGIN));
        assertThat(jdbc.queryForList(
                        "select value from settings where key in ('max_rps', 'max_duration_sec', 'k6_cpu', 'k6_mem_mb', 'warmup_sec')"
                                + " order by key",
                        String.class))
                .as("k6_cpu, k6_mem_mb, max_duration_sec, max_rps, warmup_sec; 2.50 is stored as 2.5")
                .containsExactly("2.5", "1024", "900", "500", "15");
        assertThat(output.getOut()).contains("action=limits.changed user=" + IntegrationTest.ADMIN_LOGIN
                + " maxRps=1000->500 maxDurationSec=1800->900 k6Cpus=1->2.5 k6MemoryMb=512->1024 warmupSec=10->15");
    }

    @Test
    void onlyAnAdminMayChangeTheLimits() throws Exception {
        String before = jdbc.queryForObject("select value from settings where key = 'max_rps'", String.class);

        update(signInAs(Role.DEVELOPER), body("5000", "900", "8", "8192")).andExpect(status().isForbidden());
        update(signInAs(Role.VIEWER), body("5000", "900", "8", "8192")).andExpect(status().isForbidden());

        assertThat(jdbc.queryForObject("select value from settings where key = 'max_rps'", String.class)).isEqualTo(before);
    }

    /** A missing value is {@code -}. */
    @ParameterizedTest(name = "{0} {1} {2} {3} {4} -> {5}")
    @CsvSource(delimiter = '|', value = {
        "- | 900 | 1 | 512 | 10 | maxRps",
        "0 | 900 | 1 | 512 | 10 | maxRps",
        "100001 | 900 | 1 | 512 | 10 | maxRps",
        "500 | - | 1 | 512 | 10 | maxDurationSec",
        "500 | 9 | 1 | 512 | 10 | maxDurationSec",
        "500 | 86401 | 1 | 512 | 10 | maxDurationSec",
        "500 | 900 | - | 512 | 10 | k6Cpus",
        "500 | 900 | 0.05 | 512 | 10 | k6Cpus",
        "500 | 900 | 16.5 | 512 | 10 | k6Cpus",
        "500 | 900 | 1.255 | 512 | 10 | k6Cpus",
        "500 | 900 | 1 | - | 10 | k6MemoryMb",
        "500 | 900 | 1 | 127 | 10 | k6MemoryMb",
        "500 | 900 | 1 | 65537 | 10 | k6MemoryMb",
        "500 | 900 | 1 | 512 | - | warmupSec",
        "500 | 900 | 1 | 512 | -1 | warmupSec",
        "500 | 900 | 1 | 512 | 601 | warmupSec"
    })
    void valuesOutOfRangeAreRejectedNamingTheField(
            String rps, String duration, String cpus, String memory, String warmup, String field) throws Exception {
        String before = jdbc.queryForObject("select value from settings where key = 'max_rps'", String.class);

        update(admin, body(rps, duration, cpus, memory, warmup))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value(field));

        assertThat(jdbc.queryForObject("select value from settings where key = 'max_rps'", String.class)).isEqualTo(before);
    }

    @Test
    void theSmallestAndLargestK6ResourcesAreAccepted() throws Exception {
        update(admin, body("500", "900", "0.1", "128", "0")).andExpect(status().isOk()).andExpect(jsonPath("$.k6Cpus").value(0.1));
        update(admin, body("500", "900", "16", "65536", "600"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.k6MemoryMb").value(65536))
                .andExpect(jsonPath("$.warmupSec").value(600));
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

    /** The five values as JSON, warm-up 10 s; {@code -} leaves one out. */
    static String body(String maxRps, String maxDurationSec, String k6Cpus, String k6MemoryMb) {
        return body(maxRps, maxDurationSec, k6Cpus, k6MemoryMb, "10");
    }

    static String body(String maxRps, String maxDurationSec, String k6Cpus, String k6MemoryMb, String warmupSec) {
        StringBuilder json = new StringBuilder("{");
        String[][] fields = {
            {"maxRps", maxRps}, {"maxDurationSec", maxDurationSec}, {"k6Cpus", k6Cpus}, {"k6MemoryMb", k6MemoryMb},
            {"warmupSec", warmupSec}
        };
        for (String[] field : fields) {
            if (!"-".equals(field[1])) {
                json.append(json.length() > 1 ? ", " : "").append('"').append(field[0]).append("\": ").append(field[1]);
            }
        }
        return json.append('}').toString();
    }

    void resetToDefaults() {
        jdbc.update("update settings set value = '1000', updated_by = null where key = 'max_rps'");
        jdbc.update("update settings set value = '1800', updated_by = null where key = 'max_duration_sec'");
        jdbc.update("update settings set value = '1.0', updated_by = null where key = 'k6_cpu'");
        jdbc.update("update settings set value = '512', updated_by = null where key = 'k6_mem_mb'");
        jdbc.update("update settings set value = '10', updated_by = null where key = 'warmup_sec'");
    }

    ResultActions update(MockHttpSession session, String body) throws Exception {
        return mvc.perform(put(URL).session(session).with(browserCsrf()).contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
