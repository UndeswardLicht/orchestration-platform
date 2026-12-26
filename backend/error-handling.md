# Error handling

Every error of the public API is answered in one format, by one mechanism, with the right HTTP status,
and nothing internal leaks out. Bugs are logged with their stack trace under the request's correlation ID.

## The error body

[RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details, `Content-Type: application/problem+json`:

```json
{
  "type": "about:blank",
  "title": "Bad Request",
  "status": 400,
  "detail": "Validation failed",
  "instance": "/api/v1/runs",
  "correlationId": "4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61",
  "errors": [{"field": "size", "message": "must be between 1 and 100"}]
}
```

| Member | Always | Meaning |
|---|---|---|
| `status`, `title` | yes | HTTP status and its standard name |
| `detail` | yes | What went wrong, in words a user can act on |
| `instance` | yes | The path that was called |
| `correlationId` | yes | Names the request in the logs; the same value is in the `X-Correlation-Id` response header ([logging](logging.md)) |
| `errors` | validation only | One `{field, message}` per wrong field, so the UI shows each message next to its field |
| `limit` | run limits only | `{name, value, requested}` when a run asks for more than an administrator allows (US-22) |

## One mechanism, three entry points

```mermaid
flowchart TB
    req(["Request"]) --> f1["CorrelationIdFilter<br/>(first filter): names the request"]
    f1 --> sec{"Spring Security"}
    sec -->|"not signed in / no role / bad CSRF"| prw["ProblemResponseWriter<br/>401 · 403"]
    sec --> mvc["Controller → Service"]
    mvc -->|"ApiException<br/>(refused on purpose)"| h1["ApiExceptionHandler<br/>400 · 401 · 403 · 404 · 409 · 503"]
    mvc -->|"Spring MVC error<br/>(unknown path, wrong type, bad JSON)"| h2["ApiExceptionHandler<br/>(base class handlers) 4xx"]
    mvc -->|"anything else = bug"| h3["ApiExceptionHandler<br/>catch-all: log + 500"]
    prw & h1 & h2 & h3 --> body(["problem+json with correlationId"])
```

| Where | Class | Handles |
|---|---|---|
| Security filters | [`ProblemResponseWriter`](../control-service/src/main/java/dev/ltp/control/config/ProblemResponseWriter.java), used by `SecurityConfig` | `401` "Sign in first.", `401` after a role change ("Your access has changed. Sign in again."), `403` "Your role does not allow this action.", `403` missing or wrong CSRF token, and for API tokens (US-24) `401` with the reason (not a token, unknown, revoked, expired, owner may no longer use tokens) and `403` "API tokens have DEVELOPER rights at most. Sign in with your password for this action." MVC's exception handling does not run in filters, so they write the same body themselves |
| Controllers and services | [`ApiException`](../control-service/src/main/java/dev/ltp/control/config/ApiException.java) | Refusals the code decides: `badRequest(field, message)`, `limitExceeded(…)`, `unauthorized`, `forbidden`, `notFound`, `conflict`, `unavailable`. Services throw them; they never build HTTP responses |
| [`ApiExceptionHandler`](../control-service/src/main/java/dev/ltp/control/config/ApiExceptionHandler.java) (`@RestControllerAdvice`) | own handler | `ApiException` → its status, detail, field errors and extra members |
| | `handleMethodArgumentNotValid` | Bean Validation of request bodies (`@Valid`) → `400` with `errors` |
| | `handleTypeMismatch`, `handleHttpMessageNotReadable`, `handleMissingServletRequestParameter` | A path id or parameter of the wrong type, an unreadable body, a missing parameter → `400` in plain words, without class names (T-15) |
| | base class `ResponseEntityExceptionHandler` | Spring MVC's other errors: unknown path (`404`), wrong method (`405`), wrong media type (`415`), … |
| | catch-all `@ExceptionHandler(Exception.class)` | Everything else is a **bug**: logged at `ERROR` with method, path and stack trace; answered `500` with *"Something went wrong on the server. If it happens again, report the correlationId of this answer."* No exception message, class name or SQL reaches the client |

Two exceptions are not bugs and are passed through: Spring Security's own exceptions (a `@PreAuthorize`
refusal still answers `403` through `SecurityConfig`), and a client that went away while it was being
answered (a closed SSE stream): no answer, no error log.

## Status codes

| Code | When | Example `detail` |
|---|---|---|
| 400 | Invalid input: Bean Validation, business validation, run over an admin limit, unverified target | "Validation failed" + `errors` |
| 401 | Not signed in, session expired, session ended by a role change, wrong password; an API token that is malformed, unknown, revoked or expired (never falls back to the session) | "Sign in first." · "This API token was revoked. Create a new one on the API tokens page." |
| 403 | Role too low, not the owner of a target, missing CSRF token, an API token used for an admin or session-only action | "Your role does not allow this action." |
| 404 | Unknown id or path | "No run with id 481" |
| 409 | State conflict: name taken, no free worker, a newer scenario version exists, run already finished, a run that cannot be the baseline (not COMPLETED, results missing or partial), a second rule for the same metric and direction, deleting the last rule of a scenario with a baseline | "4 workers were requested, but only 2 are free (…)" |
| 503 | Too many open live streams | "Too many live streams are open (at most 1000). …" |
| 500 | A bug only | see above |

Every operation's possible codes, each with an example body, are in the OpenAPI document (Swagger UI at
`/swagger-ui.html`).

## Input validation

- Request bodies are records with Bean Validation annotations (`@NotBlank`, `@Size`, `@Min`, `@Max`,
  `@Pattern`, …) checked by `@Valid`; paging parameters have ranges (`size` 1–100 for runs, 1–200 for the
  audit log).
- The messages of the standard annotations are our own, in plain words
  ([`ValidationMessages.properties`](../control-service/src/main/resources/ValidationMessages.properties)): "must not be
  empty", "must have at most 100 characters". They are English whatever language the caller or the server prefers.
- Business rules are checked in the services: verified target host (US-21), run limits (US-22), scenario
  script size, login and password rules, URL schemes.
- SQL injection: the code never builds SQL from input. JPA queries and `JdbcClient` statements use bound
  parameters only.
- XSS: the API returns JSON only; the React UI escapes all text it renders. Scripts users upload are k6
  code that runs only inside resource-limited k6 containers, never in the browser or the Control Service.

## Worker side

The worker treats the Control Service's answers the same way on every call: `401`/`404` on a heartbeat →
register again; network errors → retry with back-off (1, 2, 4, 5 s); a refused end report is logged and
dropped; metrics that cannot be delivered are kept and resent, and counted as lost only after the retries.
Why a segment could not run is told in words for the person who started the run, with what to do next
([`PlainReasons`](../worker-service/src/main/java/dev/ltp/worker/runner/PlainReasons.java)); the exception itself goes to the
worker's log. When k6 ends, the worker reads the end of its log and reports only the errors that k6 logged itself
([`K6ErrorLines`](../worker-service/src/main/java/dev/ltp/worker/runner/K6ErrorLines.java)): never `console.*` output, which
may hold secrets, at most 10 messages and 4 000 characters. If the log cannot be read, the report goes without it.
A failure in one heartbeat never stops the agent loop (`WorkerAgentRunner`).

## Tests

| What | Test |
|---|---|
| Catch-all: `500`, no internal details, logged with stack trace; Security exceptions passed on; closed clients ignored | `ApiExceptionHandlerTest` |
| Own messages of the validation annotations, English in any locale; no class names in type and body errors | `ValidationMessagesTest`, `ApiExceptionHandlerTest`, `RunApiTests` |
| Reasons of the worker in plain words; the error lines read from real k6 logs | `PlainReasonsTest`, `K6ErrorLinesTest`, `K6ContainerRunnerTest` |
| `correlationId` in the bodies of Security refusals, API refusals and Spring MVC errors | `CorrelationIdTests` |
| Every operation refuses anonymous calls with `401` | `AllEndpointsRequireSignInTests` |
| Validation messages per field, limits, conflicts, `404`s | the API tests of each feature (`RunApiTests`, `ScenarioApiTests`, `TargetApiTests`, `UserManagementTests`, `LimitsApiTests`, …) and the Postman collection ([testing/api](../testing/api/README.md)) |
