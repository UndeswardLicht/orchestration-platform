package dev.ltp.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.ltp.demo.simulation.DefaultProfiles;
import dev.ltp.demo.simulation.DemoTargetProperties;
import dev.ltp.demo.simulation.Knobs;
import dev.ltp.demo.simulation.SimulatedWork;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The Demo Target's HTTP API (T-04). Response times are recorded instead of slept, so the tests run
 * fast; {@code SimulatedWorkTest} checks the real sleep.
 */
@SpringBootTest(properties = "demo.admin-token=" + DemoTargetApiTests.TOKEN)
@AutoConfigureMockMvc
@Import(DemoTargetApiTests.RecordingSleeper.class)
class DemoTargetApiTests {

    static final String TOKEN = "test-admin-token";

    @TestConfiguration
    static class RecordingSleeper {
        static final List<Duration> SLEPT = new CopyOnWriteArrayList<>();

        @Bean
        @Primary
        SimulatedWork.Sleeper recordingSleeper() {
            return SLEPT::add;
        }
    }

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    @Autowired
    Knobs knobs;

    @Autowired
    DemoTargetProperties properties;

    @AfterEach
    void resetKnobs() {
        knobs.reset();
        RecordingSleeper.SLEPT.clear();
    }

    // --- Endpoints under load ------------------------------------------------------------------------

    @Test
    void rootAnswersAfterItsSimulatedResponseTime() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ok"));

        assertThat(RecordingSleeper.SLEPT).hasSize(1).allMatch(Duration::isPositive);
    }

    @Test
    void productsListsTheFixedCatalogue() throws Exception {
        mvc.perform(get("/products"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(20))
                .andExpect(jsonPath("$[0].id").value(1))
                .andExpect(jsonPath("$[0].name").value("Mechanical keyboard"))
                .andExpect(jsonPath("$[0].priceCents").value(990));
    }

    @Test
    void oneProductByIdAnd404ForAnUnknownOne() throws Exception {
        mvc.perform(get("/products/3")).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("USB-C hub"));
        mvc.perform(get("/products/21"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("No product with id 21"));
    }

    @Test
    void checkoutAddsUpTheOrderWithoutStoringIt() throws Exception {
        checkout("{\"items\": [{\"productId\": 1, \"quantity\": 2}, {\"productId\": 2, \"quantity\": 1}]}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.totalCents").value(2 * 990 + 2240))
                .andExpect(jsonPath("$.items").value(3))
                .andExpect(jsonPath("$.orderId").isNotEmpty());
    }

    @Test
    void checkoutRefusesEmptyOrdersUnknownProductsAndBadQuantities() throws Exception {
        checkout("{\"items\": []}").andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(startsWith("items:")));
        checkout("{\"items\": [{\"productId\": 99, \"quantity\": 1}]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("No product with id 99"));
        checkout("{\"items\": [{\"productId\": 1, \"quantity\": 0}]}").andExpect(status().isBadRequest());
    }

    @Test
    void injectedErrorsAnswer500WithAReason() throws Exception {
        admin(post("/admin/errors").param("rate", "1")).andExpect(status().isOk()).andExpect(jsonPath("$.errorRate").value(1.0));

        mvc.perform(get("/products"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("Simulated failure (error rate)"));
        mvc.perform(get("/")).andExpect(status().isInternalServerError());
    }

    // --- Admin ---------------------------------------------------------------------------------------

    @Test
    void injectedLatencyMultipliesTheNextResponseTimes() throws Exception {
        admin(post("/admin/latency").param("factor", "1.2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.latencyFactor").value(1.2));

        assertThat(knobs.current().latencyFactor()).isEqualTo(1.2);
    }

    @Test
    void resetReturnsToTheConfiguredValues() throws Exception {
        admin(post("/admin/latency").param("factor", "2"));
        admin(post("/admin/errors").param("rate", "0.5"));

        admin(post("/admin/reset"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.latencyFactor").value(1.0))
                .andExpect(jsonPath("$.errorRate").value(0.0));
    }

    @Test
    void settingsShowTheKnobsAndTheConfiguredProfiles() throws Exception {
        admin(get("/admin/settings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.latencyFactor").value(1.0))
                .andExpect(jsonPath("$.endpoints.products.base.medianMs").value(40.0))
                .andExpect(jsonPath("$.endpoints.products.tailProbability").value(0.02))
                .andExpect(jsonPath("$.tail.latency.medianMs").value(300.0))
                // The token itself is never shown
                .andExpect(jsonPath("$.adminToken").doesNotExist());
    }

    @Test
    void adminEndpointsNeedTheToken() throws Exception {
        List<MockHttpServletRequestBuilder> requests = List.of(
                post("/admin/latency").param("factor", "1.2"),
                post("/admin/errors").param("rate", "0.1"),
                post("/admin/reset"),
                get("/admin/settings"));
        for (MockHttpServletRequestBuilder request : requests) {
            mvc.perform(request).andExpect(status().isUnauthorized());
            mvc.perform(request.header("X-Admin-Token", TOKEN + "-wrong"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.detail").value("Missing or wrong X-Admin-Token header"));
        }
        assertThat(knobs.current()).isEqualTo(new Knobs.Values(1.0, 0.0));
    }

    @Test
    void adminValuesOutsideTheLimitsAre400() throws Exception {
        admin(post("/admin/latency").param("factor", "0.05"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("factor: must be between 0.1 and 10"));
        admin(post("/admin/latency").param("factor", "11")).andExpect(status().isBadRequest());
        admin(post("/admin/latency")).andExpect(status().isBadRequest());
        admin(post("/admin/errors").param("rate", "1.5"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("rate: must be between 0 and 1"));
        admin(post("/admin/errors").param("rate", "-0.1")).andExpect(status().isBadRequest());

        assertThat(knobs.current()).isEqualTo(new Knobs.Values(1.0, 0.0));
    }

    // --- Settings, health and documentation ----------------------------------------------------------

    @Test
    void applicationYmlHoldsTheDocumentedDefaults() {
        DemoTargetProperties documented = DefaultProfiles.properties();

        assertThat(properties.endpoints()).isEqualTo(documented.endpoints());
        assertThat(properties.tail()).isEqualTo(documented.tail());
        assertThat(properties.latencyFactor()).isEqualTo(1.0);
        assertThat(properties.errorRate()).isEqualTo(0.0);
    }

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    @Test
    void everyEndpointIsDocumentedWithAnExample() throws Exception {
        String spec = mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString();
        JsonNode paths = jsonMapper.readTree(spec).path("paths");

        assertThat(paths.propertyNames())
                .contains(
                        "/", "/products", "/products/{id}", "/checkout",
                        "/admin/latency", "/admin/errors", "/admin/reset", "/admin/settings",
                        "/admin/verification-tokens", "/.well-known/ltp-verification/{token}");
        for (Map.Entry<String, JsonNode> path : paths.properties()) {
            for (Map.Entry<String, JsonNode> operation : path.getValue().properties()) {
                String success = path.getKey().equals("/checkout") ? "201" : "200";
                JsonNode content = operation.getValue().path("responses").path(success).path("content");
                // springdoc writes one example as "example", several as "examples", under the media type it picks
                boolean documented = content.valueStream()
                        .anyMatch(media -> media.has("example") || !media.path("examples").isEmpty());
                assertThat(documented)
                        .as(operation.getKey().toUpperCase() + " " + path.getKey() + " has an example")
                        .isTrue();
            }
        }
    }

    ResultActions admin(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Admin-Token", TOKEN));
    }

    ResultActions checkout(String body) throws Exception {
        return mvc.perform(post("/checkout").contentType(MediaType.APPLICATION_JSON).content(body));
    }
}
