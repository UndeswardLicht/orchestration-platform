package dev.ltp.control.config;

import dev.ltp.common.logging.Correlation;
import dev.ltp.common.protocol.WorkerProtocol;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.tags.Tag;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.stereotype.Component;

/**
 * Answers every operation can give, added to the OpenAPI document once instead of on each controller
 * method: 401 (not signed in), 403 for a missing CSRF token on changes, 500 (a bug). Also describes the
 * real error body, which Spring's {@code ProblemDetail} class does not show (its extra members are flat
 * JSON fields, not a {@code properties} object), and puts every error under {@code
 * application/problem+json}, the type the server sends.
 */
@Component
class StandardResponses implements OpenApiCustomizer {

    static final String PROBLEM = "ProblemDetail";
    static final String PROBLEM_JSON = org.springframework.http.MediaType.APPLICATION_PROBLEM_JSON_VALUE;
    static final String EXAMPLE_CORRELATION_ID = "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61";

    /** Tags in reading order: sign in, prepare, run, watch, administer; the workers' protocol last. */
    static final List<String> TAG_ORDER = List.of(
            "Authentication",
            "Scenarios",
            "Targets",
            "Runs",
            "Live",
            "Workers",
            "Users",
            "Settings",
            "Audit log",
            "Worker protocol (internal)");

    private static final List<PathItem.HttpMethod> CHANGES = List.of(
            PathItem.HttpMethod.POST, PathItem.HttpMethod.PUT, PathItem.HttpMethod.PATCH, PathItem.HttpMethod.DELETE);

    @Override
    public void customise(OpenAPI api) {
        describeProblem(api.getComponents());
        separateKinds(api.getComponents());
        describeDiscriminators(api.getComponents());
        allowNullInNullableEnums(api.getComponents());
        if (api.getTags() != null) {
            api.getTags().sort(Comparator.comparingInt(StandardResponses::tagRank));
        }
        api.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
            ApiResponses responses = operation.getResponses();
            quoteTextParameterExamples(operation);
            moveProblemsToProblemJson(responses);
            if (path.startsWith(WorkerProtocol.BASE_PATH)) {
                ensure(responses, "500", "Unexpected server error (a bug); retried by the worker", serverError(path));
                return;
            }
            if (!isPublic(operation)) {
                ensure(responses, "401", "Not signed in, or the session has ended", problem(401, "Unauthorized", "Sign in first.", path));
            }
            if (CHANGES.contains(method)) {
                addCsrfRefusal(responses, path);
            }
            ensure(responses, "500", "Unexpected server error (a bug); quote the correlationId when reporting it", serverError(path));
        }));
    }

    private static int tagRank(Tag tag) {
        int rank = TAG_ORDER.indexOf(tag.getName());
        return rank < 0 ? TAG_ORDER.size() : rank;
    }

    /** An operation that declares an empty security list ({@code @SecurityRequirements}) needs no sign-in. */
    private static boolean isPublic(Operation operation) {
        return operation.getSecurity() != null && operation.getSecurity().isEmpty();
    }

    /**
     * Every change needs the CSRF token, the sign-in included. An operation that already documents a 403
     * (a role refusal) gets the CSRF answer as a second example of it.
     */
    private static void addCsrfRefusal(ApiResponses responses, String path) {
        Map<String, Object> csrf = problem(
                403,
                "Forbidden",
                "Missing or invalid CSRF token. Send the XSRF-TOKEN cookie value in the " + SecurityConfig.CSRF_HEADER
                        + " header.",
                path);
        ApiResponse existing = responses.get("403");
        if (existing == null) {
            ensure(responses, "403", "Missing or invalid CSRF token", csrf);
            return;
        }
        String refusal = existing.getDescription();
        existing.setDescription(refusal + "; or a missing or invalid CSRF token");
        MediaType media = existing.getContent() == null ? null : existing.getContent().get(PROBLEM_JSON);
        if (media == null) {
            existing.setContent(problemContent(csrf));
            return;
        }
        Map<String, Example> examples = new LinkedHashMap<>();
        if (media.getExample() != null) {
            examples.put("refused", new Example().summary(refusal).value(media.getExample()));
        } else if (media.getExamples() != null) {
            examples.putAll(media.getExamples());
        }
        examples.put("csrf", new Example().summary("No CSRF token").value(csrf));
        // A new media type: setting the single example to null would still write "example: null"
        existing.getContent().addMediaType(PROBLEM_JSON, new MediaType().schema(media.getSchema()).examples(examples));
    }

    /**
     * A header or query parameter is text even when its example looks like a number (Last-Event-ID); the
     * example must then be written as a string, or it does not match its schema.
     */
    private static void quoteTextParameterExamples(Operation operation) {
        if (operation.getParameters() == null) {
            return;
        }
        operation.getParameters().forEach(parameter -> {
            Schema<?> schema = parameter.getSchema();
            Object example = parameter.getExample();
            // springdoc may hold a parsed JSON number (not java.lang.Number) here
            if (schema != null && "string".equals(schema.getType()) && example != null && !(example instanceof String)) {
                parameter.setExample(example.toString());
            }
        });
    }

    /** Adds the answer, or fills in the body of a documented one that has none. */
    private static void ensure(ApiResponses responses, String code, String description, Map<String, Object> example) {
        ApiResponse existing = responses.get(code);
        if (existing == null) {
            responses.addApiResponse(code, new ApiResponse().description(description).content(problemContent(example)));
        } else if (existing.getContent() == null || existing.getContent().isEmpty()) {
            existing.setContent(problemContent(example));
        }
    }

    /** Error bodies documented under another media type are moved to the one the server sends. */
    private static void moveProblemsToProblemJson(ApiResponses responses) {
        responses.forEach((code, response) -> {
            Content content = response.getContent();
            if (content == null || content.containsKey(PROBLEM_JSON)) {
                return;
            }
            content.entrySet().stream()
                    .filter(entry -> entry.getValue().getSchema() != null
                            && ("#/components/schemas/" + PROBLEM).equals(entry.getValue().getSchema().get$ref()))
                    .findFirst()
                    .ifPresent(entry -> {
                        content.remove(entry.getKey());
                        content.addMediaType(PROBLEM_JSON, entry.getValue());
                    });
        });
    }

    private static Content problemContent(Map<String, Object> example) {
        return new Content()
                .addMediaType(
                        PROBLEM_JSON,
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/" + PROBLEM)).example(example));
    }

    private static Map<String, Object> serverError(String path) {
        return problem(500, "Internal Server Error", ApiExceptionHandler.INTERNAL_ERROR_DETAIL, path);
    }

    static Map<String, Object> problem(int status, String title, String detail, String path) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "about:blank");
        body.put("title", title);
        body.put("status", status);
        body.put("detail", detail);
        body.put("instance", path.replaceAll("\\{[^}]+}", "1"));
        body.put(ApiExceptionHandler.CORRELATION_ID, EXAMPLE_CORRELATION_ID);
        return body;
    }

    /**
     * A load profile or segment load is one of several kinds, told apart by {@code type}. springdoc puts
     * {@code type} on the parent next to its {@code oneOf}, so a body of one kind also seems to match the
     * others. Each kind gets its own {@code type} with its one value instead, and the parent is only the
     * choice between them (OpenAPI's discriminated {@code oneOf}).
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void separateKinds(Components components) {
        components.getSchemas().forEach((name, schema) -> {
            if (schema.getOneOf() == null
                    || schema.getDiscriminator() == null
                    || schema.getDiscriminator().getMapping() == null) {
                return;
            }
            String property = schema.getDiscriminator().getPropertyName();
            schema.getDiscriminator().getMapping().forEach((kind, reference) -> {
                Schema subtype = components.getSchemas().get(reference.substring(reference.lastIndexOf('/') + 1));
                if (subtype == null) {
                    return;
                }
                Map<String, Schema> fields = new LinkedHashMap<>();
                fields.put(property, new StringSchema()._enum(List.of(kind)).description("Kind: always " + kind));
                if (subtype.getProperties() != null) {
                    fields.putAll(subtype.getProperties());
                }
                subtype.setProperties(fields);
                List<String> required = new ArrayList<>(List.of(property));
                if (subtype.getRequired() != null) {
                    ((List<String>) subtype.getRequired()).stream().filter(field -> !field.equals(property)).forEach(required::add);
                }
                subtype.setRequired(required);
            });
            schema.setProperties(null);
            schema.setRequired(null);
            schema.setType(null);
        });
    }

    /** In OpenAPI 3.0 a nullable field with an enum must list null among its values, or null is invalid. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void allowNullInNullableEnums(Components components) {
        components.getSchemas().values().forEach(schema -> {
            List<Schema> parts = new ArrayList<>();
            parts.add(schema);
            if (schema.getAllOf() != null) {
                parts.addAll(schema.getAllOf());
            }
            parts.stream()
                    .filter(part -> part.getProperties() != null)
                    .flatMap(part -> ((Map<String, Schema>) part.getProperties()).values().stream())
                    .filter(field -> Boolean.TRUE.equals(field.getNullable())
                            && field.getEnum() != null
                            && !field.getEnum().contains(null))
                    .forEach(field -> field.getEnum().add(null));
        });
    }

    /**
     * The {@code type} field of a worker command comes from Jackson's type information, not from a record
     * field, so it has no description of its own.
     */
    @SuppressWarnings("rawtypes")
    private static void describeDiscriminators(Components components) {
        components.getSchemas().values().forEach(schema -> {
            if (schema.getDiscriminator() == null || schema.getDiscriminator().getMapping() == null) {
                return;
            }
            String property = schema.getDiscriminator().getPropertyName();
            Schema field = schema.getProperties() == null ? null : (Schema) schema.getProperties().get(property);
            if (field != null && field.getDescription() == null) {
                List<String> kinds = List.copyOf(schema.getDiscriminator().getMapping().keySet());
                field.setDescription("Kind: " + String.join(" or ", kinds));
                field.setEnum(null);
                kinds.forEach(field::addEnumItemObject);
            }
        });
    }

    /** The error body as the server writes it (ApiExceptionHandler, ProblemResponseWriter). */
    @SuppressWarnings("rawtypes")
    private static void describeProblem(Components components) {
        Schema fieldProblem = new ObjectSchema()
                .description("One wrong request field")
                .addProperty("field", new StringSchema().description("Name of the field").example("durationSec"))
                .addProperty("message", new StringSchema().description("What is wrong with it").example("must be at most 600 s (10 min), the longest run an administrator allows"))
                .required(List.of("field", "message"));
        Schema limit = new ObjectSchema()
                .description("The administrator's limit that the request went over (US-22)")
                .addProperty("name", new StringSchema().description("Name of the limit: max_duration_sec or max_rps").example("max_duration_sec"))
                .addProperty("value", new IntegerSchema().description("The limit's current value").example(600))
                .addProperty("requested", new IntegerSchema().description("What the request asked for").example(900))
                .required(List.of("name", "value", "requested"));
        Schema problem = new ObjectSchema()
                .description("Error answer: RFC 9457 problem details, sent as application/problem+json. Show `detail` "
                        + "to the user; fix the fields in `errors`; quote `correlationId` when reporting a problem.")
                .addProperty("type", new StringSchema().description("Always about:blank: `status` tells the kind of problem").example("about:blank"))
                .addProperty("title", new StringSchema().description("Standard name of the HTTP status").example("Bad Request"))
                .addProperty("status", new IntegerSchema().description("HTTP status code, the same as the answer's").example(400))
                .addProperty("detail", new StringSchema().description("What went wrong, in words a user can act on").example("Validation failed"))
                .addProperty("instance", new StringSchema().description("The path that was called").example("/api/v1/runs"))
                .addProperty(
                        ApiExceptionHandler.CORRELATION_ID,
                        new StringSchema()
                                .description("Names this request in the server's logs; the same value as the "
                                        + Correlation.HEADER + " header")
                                .example(EXAMPLE_CORRELATION_ID))
                .addProperty(
                        "errors",
                        new ArraySchema()
                                .items(fieldProblem)
                                .description("Validation errors only (400): one item per wrong field"))
                .addProperty("limit", limit.description("Run limits only (400): the limit the run went over"))
                .required(List.of("type", "title", "status", "detail", "instance"));
        components.addSchemas(PROBLEM, problem);
    }
}
