package dev.ltp.control;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The API reference (api-docs/) is only as good as the OpenAPI document. These tests keep the committed
 * copy equal to what the code generates, and every operation and schema documented the same way, so a new
 * endpoint without examples or descriptions fails the build.
 *
 * <p>After changing an endpoint, rewrite the committed copy with {@code ./mvnw -pl control-service -am
 * test -Dtest=OpenApiDocumentTests -Dsurefire.failIfNoSpecifiedTests=false -Dltp.openapi.write=true}.
 */
@IntegrationTest
class OpenApiDocumentTests {

    /** The committed document, relative to the module directory (Maven's working directory for tests). */
    static final Path COMMITTED = Path.of("..", "api-docs", "reference", "openapi.yaml");

    static final Set<String> HTTP_METHODS = Set.of("get", "post", "put", "patch", "delete");

    /** The worker protocol has its own credentials; its 401 and 403 are documented per operation. */
    static final String INTERNAL = "/internal/";

    @Autowired
    MockMvc mvc;

    @Autowired
    JsonMapper jsonMapper;

    JsonNode document;

    @BeforeEach
    void readDocument() throws Exception {
        document = jsonMapper.readTree(
                mvc.perform(get("/v3/api-docs")).andReturn().getResponse().getContentAsString());
    }

    @Test
    void theCommittedDocumentEqualsTheGeneratedOne() throws Exception {
        String generated = normalize(mvc.perform(get("/v3/api-docs.yaml"))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
        if (Boolean.getBoolean("ltp.openapi.write")) {
            Files.createDirectories(COMMITTED.getParent());
            Files.writeString(COMMITTED, generated, StandardCharsets.UTF_8);
        }

        assertThat(COMMITTED).as("api-docs/reference/openapi.yaml").exists();
        assertThat(normalize(Files.readString(COMMITTED, StandardCharsets.UTF_8)))
                .as("api-docs/reference/openapi.yaml differs from the code; rewrite it with "
                        + "-Dltp.openapi.write=true (see the class comment)")
                .isEqualTo(generated);
    }

    @Test
    void everyOperationHasANameSummaryDescriptionAndExamples() {
        List<String> problems = new ArrayList<>();
        forEachOperation((name, operation) -> {
            String id = operation.path("operationId").asString("");
            if (id.isEmpty() || id.matches(".*_\\d+$")) {
                problems.add(name + ": operationId '" + id + "' is missing or generated");
            }
            if (operation.path("summary").asString("").isBlank()) {
                problems.add(name + ": no summary");
            }
            if (operation.path("description").asString("").isBlank()) {
                problems.add(name + ": no description");
            }
            for (JsonNode parameter : operation.path("parameters")) {
                if (parameter.path("description").asString("").isBlank()) {
                    problems.add(name + ": parameter '" + parameter.path("name").asString() + "' has no description");
                }
            }
            if (operation.has("requestBody") && !hasExamples(operation.path("requestBody").path("content"))) {
                problems.add(name + ": request body without an example");
            }
            for (Map.Entry<String, JsonNode> response : operation.path("responses").properties()) {
                JsonNode content = response.getValue().path("content");
                if (!content.isMissingNode() && !content.isEmpty() && !hasExamples(content)) {
                    problems.add(name + ": response " + response.getKey() + " without an example");
                }
            }
        });
        assertThat(problems).isEmpty();
    }

    @Test
    void everyOperationDocumentsTheAnswersItCanAlwaysGive() {
        List<String> problems = new ArrayList<>();
        forEachOperation((name, operation) -> {
            JsonNode responses = operation.path("responses");
            if (!responses.has("500")) {
                problems.add(name + ": no 500");
            }
            boolean isPublic = operation.has("security") && operation.path("security").isEmpty();
            if (!name.contains(INTERNAL) && !isPublic && !responses.has("401")) {
                problems.add(name + ": signed-in operation without 401");
            }
            if (!name.contains(INTERNAL) && !name.startsWith("GET ") && !responses.has("403")) {
                problems.add(name + ": change without 403 (CSRF)");
            }
            for (Map.Entry<String, JsonNode> response : responses.properties()) {
                if (response.getKey().startsWith("4") || response.getKey().startsWith("5")) {
                    JsonNode content = response.getValue().path("content");
                    if (!content.isEmpty() && !content.has("application/problem+json")) {
                        problems.add(name + ": error " + response.getKey() + " not documented as application/problem+json");
                    }
                }
            }
        });
        assertThat(problems).isEmpty();
    }

    @Test
    void everySchemaAndFieldHasADescription() {
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, JsonNode> schema : document.path("components").path("schemas").properties()) {
            if (schema.getValue().path("description").asString("").isBlank()) {
                problems.add(schema.getKey() + ": no description");
            }
            for (Map.Entry<String, JsonNode> field : fields(schema.getValue()).properties()) {
                JsonNode value = field.getValue();
                // A $ref can have no siblings in OpenAPI 3.0: the referenced schema carries the description
                boolean onlyReference = value.has("$ref") && value.size() == 1;
                if (!onlyReference && value.path("description").asString("").isBlank()) {
                    problems.add(schema.getKey() + "." + field.getKey() + ": no description");
                }
            }
        }
        assertThat(problems).isEmpty();
    }

    /** Fields of a schema; a subtype ({@code allOf: [parent, {properties}]}) keeps them in its second part. */
    private static JsonNode fields(JsonNode schema) {
        if (schema.has("properties")) {
            return schema.path("properties");
        }
        for (JsonNode part : schema.path("allOf")) {
            if (part.has("properties")) {
                return part.path("properties");
            }
        }
        return schema.path("properties");
    }

    private static boolean hasExamples(JsonNode content) {
        if (content.isMissingNode() || content.isEmpty()) {
            return false;
        }
        for (JsonNode media : content) {
            if (!media.has("example") && !media.has("examples")) {
                return false;
            }
        }
        return true;
    }

    private void forEachOperation(java.util.function.BiConsumer<String, JsonNode> check) {
        for (Map.Entry<String, JsonNode> path : document.path("paths").properties()) {
            for (Map.Entry<String, JsonNode> operation : path.getValue().properties()) {
                if (HTTP_METHODS.contains(operation.getKey())) {
                    check.accept(operation.getKey().toUpperCase() + " " + path.getKey(), operation.getValue());
                }
            }
        }
    }

    /** Line endings and a final newline do not count as a difference (Windows checkouts, editors). */
    private static String normalize(String text) {
        return text.replace("\r\n", "\n").strip() + "\n";
    }
}
