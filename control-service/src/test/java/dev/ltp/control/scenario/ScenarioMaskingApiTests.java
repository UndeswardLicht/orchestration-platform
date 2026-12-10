package dev.ltp.control.scenario;

import static dev.ltp.control.BrowserCsrf.browserCsrf;
import static dev.ltp.control.auth.AuthTestSupport.PASSWORD;
import static dev.ltp.control.auth.AuthTestSupport.TEST_LOGIN_PREFIX;
import static dev.ltp.control.auth.AuthTestSupport.login;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.control.IntegrationTest;
import dev.ltp.control.auth.LoginMasking;
import dev.ltp.control.auth.Role;
import dev.ltp.control.auth.UserService;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * T-18 (DEF-11): a VIEWER sees the authors of scenarios and versions masked ({@code d***}) on every read
 * endpoint; a DEVELOPER and an ADMIN see the full login. The scenario is created by a developer and its
 * version 2 saved by an admin, so the scenario's author and the version's author are different people.
 *
 * <p>Transactional: scenario versions cannot be deleted, so every test is rolled back.
 */
@IntegrationTest
@Transactional
class ScenarioMaskingApiTests {

    static final String V1 = "import http from 'k6/http';\nexport default function () { http.get(__ENV.BASE_URL); }\n";
    static final String V2 = "import http from 'k6/http';\nexport default function () { http.get(__ENV.BASE_URL + '/x'); }\n";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    UserService userService;

    String author;
    String editor;
    long id;

    @BeforeEach
    void scenarioByADeveloperWithAVersionByAnAdmin() throws Exception {
        author = newUser(Role.DEVELOPER);
        editor = newUser(Role.ADMIN);
        String created = mvc.perform(post("/api/v1/scenarios")
                        .session(login(mvc, author, PASSWORD))
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("name", "Masked " + System.nanoTime(), "script", V1))))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        id = jsonMapper.readTree(created).path("id").asLong();
        mvc.perform(post("/api/v1/scenarios/" + id + "/versions")
                        .session(login(mvc, editor, PASSWORD))
                        .with(browserCsrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("script", V2, "basedOnVersion", 1))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version.createdBy").value(editor));
    }

    @Test
    void aViewerSeesTheAuthorsMaskedInTheListTheDetailsTheVersionListAndAVersion() throws Exception {
        MockHttpSession viewer = login(mvc, newUser(Role.VIEWER), PASSWORD);
        String maskedAuthor = LoginMasking.mask(author);
        String maskedEditor = LoginMasking.mask(editor);

        mvc.perform(get("/api/v1/scenarios").session(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == " + id + ")].createdBy").value(maskedAuthor))
                .andExpect(jsonPath("$[*].createdBy", everyItem(matchesPattern("^.\\*\\*\\*$"))));
        mvc.perform(get("/api/v1/scenarios/" + id).session(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.createdBy").value(maskedAuthor))
                .andExpect(jsonPath("$.latestVersion.createdBy").value(maskedEditor))
                .andExpect(jsonPath("$.latestVersion.script").value(V2));
        mvc.perform(get("/api/v1/scenarios/" + id + "/versions").session(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].createdBy").value(maskedEditor))
                .andExpect(jsonPath("$[1].createdBy").value(maskedAuthor))
                .andExpect(jsonPath("$[*].createdBy", not(hasItem(author))));
        mvc.perform(get("/api/v1/scenarios/" + id + "/versions/1").session(viewer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.createdBy").value(maskedAuthor))
                .andExpect(jsonPath("$.script").value(V1));
    }

    @ParameterizedTest
    @EnumSource(value = Role.class, names = {"DEVELOPER", "ADMIN"})
    void developersAndAdminsSeeTheFullLogins(Role role) throws Exception {
        MockHttpSession session = login(mvc, newUser(role), PASSWORD);

        mvc.perform(get("/api/v1/scenarios").session(session))
                .andExpect(jsonPath("$[?(@.id == " + id + ")].createdBy").value(author));
        mvc.perform(get("/api/v1/scenarios/" + id).session(session))
                .andExpect(jsonPath("$.createdBy").value(author))
                .andExpect(jsonPath("$.latestVersion.createdBy").value(editor));
        mvc.perform(get("/api/v1/scenarios/" + id + "/versions").session(session))
                .andExpect(jsonPath("$[0].createdBy").value(editor))
                .andExpect(jsonPath("$[1].createdBy").value(author));
        mvc.perform(get("/api/v1/scenarios/" + id + "/versions/2").session(session))
                .andExpect(jsonPath("$.createdBy").value(editor));
    }

    String newUser(Role role) {
        String login = TEST_LOGIN_PREFIX + role.name().toLowerCase() + "-" + System.nanoTime();
        userService.create(login, null, PASSWORD, role);
        return login;
    }
}
