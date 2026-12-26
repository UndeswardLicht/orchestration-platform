# LTP API documentation

The REST API of LTP, the distributed load testing platform: store k6 scripts as versioned scenarios, prove
ownership of the hosts you load, start runs split over many workers, follow them live and read the
results. Everything the web app does goes through this API, and so can your scripts and CI jobs.

**Version 1.13.0** · base path `/api/v1` · OpenAPI 3.0.1 · JSON · session cookie + CSRF, or an API token ·
[changelog](CHANGELOG.md)

## Start here

| I want to… | Read |
|---|---|
| Make my first call in 5 minutes | [Getting started](guides/getting-started.md) |
| Script a whole load test: sign in → scenario → target → run → results | [Tutorial](guides/tutorial-first-load-test.md) and its runnable [examples](examples/) |
| Look up an operation, a parameter or a field | [API reference](reference/README.md) · [data models](reference/data-models.md) · Swagger UI on a running stack (`/swagger-ui.html`) |
| Understand sessions, CSRF, roles, what viewers see | [Authentication and security](guides/authentication.md) |
| Know what an error means and how to recover | [Errors](guides/errors.md) |
| Page, filter, retry safely, follow live streams, know the limits | [Conventions](guides/conventions.md) |
| See how the API fits into the system | [Architecture](architecture.md) |
| Know what changed and what will | [Changelog](CHANGELOG.md) · [versioning and deprecation](guides/versioning.md) |
| Maintain these docs | [Documentation strategy](guides/documentation-strategy.md) |

## Contents

```text
api-docs/
├── README.md                     this page
├── CHANGELOG.md                  versions, planned changes
├── architecture.md               system context, request flows, resources, modules, worker contract
├── guides/                       written by hand
│   ├── getting-started.md        stack, health, Swagger UI, sign in with curl, first calls
│   ├── tutorial-first-load-test.md
│   ├── authentication.md         sessions, CSRF, roles, masking, worker credentials, security checklist
│   ├── errors.md                 error body, status codes, catalogue with recovery, client handling
│   ├── conventions.md            naming, JSON, dates, pagination, filters, SSE, idempotency, limits
│   ├── versioning.md             version numbers, compatibility rules, deprecation policy
│   └── documentation-strategy.md tools, standards, naming, formatting, checks, known gaps
├── reference/                    generated from the code, do not edit
│   ├── openapi.yaml              the contract
│   ├── README.md                 every operation
│   ├── authentication.md … worker-protocol-internal.md   one page per tag
│   └── data-models.md            every schema
├── schemas/                      generated: one JSON Schema per data model
├── examples/                     runnable clients (bash + curl + jq, PowerShell 7)
└── scripts/, package.json, redocly.yaml   tooling: lint, generators
```

## Resources at a glance

| Resource | Operations | Role to change |
|---|---|---|
| [Authentication](reference/authentication.md) | CSRF token, sign in, sign out, who am I | — |
| [API tokens](reference/api-tokens.md) | List, create, revoke your own tokens for scripts and CI | DEVELOPER |
| [Scenarios](reference/scenarios.md) | List, create, get, save a version, list and get versions | DEVELOPER |
| [Targets](reference/targets.md) | List, add, get, verify, delete | DEVELOPER (own), ADMIN |
| [Runs](reference/runs.md) | Start, list, get, metrics per second, compare two, p95 trend, cancel | DEVELOPER |
| [Baselines](reference/baselines.md) | Make a run its scenario's baseline, list a scenario's baselines | DEVELOPER |
| [Rules](reference/rules.md) | List, add, get, change, delete a scenario's threshold rules | DEVELOPER |
| [Quality gate](reference/quality-gate.md) | A run's gate for a CI pipeline: PASS, FAIL … and the broken rules | — |
| [Live](reference/live.md) | Stream a run, overview snapshot, stream the overview | — |
| [Workers](reference/workers.md) | List | — |
| [Users](reference/users.md) | List, create, change role | ADMIN |
| [Settings](reference/settings.md) | Get and change run limits | ADMIN |
| [Audit log](reference/audit-log.md) | List entries, list actions | ADMIN (read) |
| [Worker protocol (internal)](reference/worker-protocol-internal.md) | Register, heartbeat, script, metrics, finish, deregister | workers only |

Every operation needs a signed-in user with at least the VIEWER role, except the authentication calls.

## Try it

| Where | How |
|---|---|
| Swagger UI | `https://<host>/swagger-ui.html`: sign in on the web app in the same browser, then **Try it out** |
| QA stack (sandbox with 4 workers and a verified demo target) | `sh testing/qa-env.sh up`, then `https://localhost:18543` ([testing](../testing/README.md)) |
| Postman | Import [`testing/api/ltp.postman_collection.json`](../testing/api/ltp.postman_collection.json): every operation with its tests |
| A script | [`examples/first-load-test.sh`](examples/first-load-test.sh), [`examples/first-load-test.ps1`](examples/first-load-test.ps1) |

## Keeping it true

The contract is generated from the code and checked on every pull request:

```sh
cd api-docs && npm ci
npm run lint        # Redocly: the document is valid and follows the rules
npm run reference   # rebuild reference/*.md and schemas/*.json from openapi.yaml
npm run check       # both, and fail if the committed files differ
```

`OpenApiDocumentTests` (`mvn verify`) fails when `reference/openapi.yaml` differs from what the server
generates, or when an operation lacks examples, error answers or descriptions. Details and the regeneration
command: [documentation strategy](guides/documentation-strategy.md#how-the-reference-stays-true).

## Review criteria

How this folder meets the API documentation requirements.

### Minimum

| Requirement | Where |
|---|---|
| Structured reference: endpoints, parameters, request and response formats, authentication, errors | [Reference](reference/README.md) (every operation: parameters, bodies, all status codes with examples), [authentication](guides/authentication.md), [errors](guides/errors.md) |
| Specification in an industry standard, validated, version-controlled | [`reference/openapi.yaml`](reference/openapi.yaml), OpenAPI 3.0.1; Redocly CLI `recommended-strict` (`npm run lint`, pipeline job "API docs"); equal to the code (`OpenApiDocumentTests`) |
| Every endpoint: sample requests and responses, status codes, error messages, data models | Reference pages; enforced by `OpenApiDocumentTests` (example on every body, 401/403/500 everywhere they can happen) and Redocly (`operation-4xx-response`); [data models](reference/data-models.md), [schemas](schemas/) |
| Typical and edge cases | Named examples per operation (e.g. both profiles of a run, CSRF vs role refusal, limit exceeded, stale version); [error catalogue](guides/errors.md#error-catalogue) |
| Getting started guide, step-by-step tutorial with authentication | [Getting started](guides/getting-started.md), [tutorial](guides/tutorial-first-load-test.md), [runnable examples](examples/) |
| Architecture overview: system context, request flow, modules and resources | [Architecture](architecture.md) |
| Developer-accessible format | This Markdown repository + Swagger UI on every stack |
| Documentation strategy: tools, standards, naming, versioning, formatting, gaps | [Documentation strategy](guides/documentation-strategy.md), [versioning](guides/versioning.md) |
| Consistent folder structure | `reference/`, `guides/`, `examples/`, `schemas/` ([contents](#contents)) |

### Maximum

| Requirement | Where |
|---|---|
| Conceptual guides, best practices, tutorials, onboarding, release notes, versioning | [Guides](guides/), [changelog](CHANGELOG.md), [versioning](guides/versioning.md), [security checklist](guides/authentication.md#security-checklist-for-clients), [rules for scripts](guides/errors.md#handling-errors-in-a-client) |
| Complex request flows | [Run flow](architecture.md#a-distributed-run-from-start-to-live-results), [live streams](guides/conventions.md#live-streams), [concurrent changes](guides/conventions.md#concurrent-changes) |
| Pagination, rate limits, idempotency | [Conventions](guides/conventions.md#pagination) |
| Authentication and authorization deep dive | [Authentication and security](guides/authentication.md) |
| Error taxonomy | [Errors](guides/errors.md#status-codes) |
| Versioning strategy | [Versioning and deprecation](guides/versioning.md) |
| Sequence, component and dependency diagrams; request lifecycle | [Architecture](architecture.md), [sessions](guides/authentication.md#sessions), [docs pipeline](guides/documentation-strategy.md#code-first-checked-by-tests) |
| Cross-service contracts | [Worker contract](architecture.md#contract-between-the-control-service-and-the-workers), [worker protocol reference](reference/worker-protocol-internal.md) |
| Linting, schema validation | Redocly CLI with own rules; drift and completeness tests; JSON Schemas |
| Auto-generated examples and docs | Reference and schemas generated from the code; web types generated from the contract |
| Sandbox | QA stack (`testing/qa-env.sh`); Swagger UI **Try it out** |
| Contract tests, mock server | Postman/Newman tests of every operation against the deployed stack; no Pact or mock server yet ([known gaps](guides/documentation-strategy.md#known-gaps)) |
