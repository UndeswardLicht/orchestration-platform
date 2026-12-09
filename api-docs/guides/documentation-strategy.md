# Documentation strategy

How the API documentation is made, kept true and organised, and what it does not cover yet.

## Goals and readers

| Reader | Needs | Starts at |
|---|---|---|
| A developer writing a script or CI job | Sign in, start a run, read results, handle errors | [Getting started](getting-started.md), [tutorial](tutorial-first-load-test.md) |
| A front-end developer | Every operation, field and error; generated types | [Reference](../reference/README.md), Swagger UI |
| A reviewer or maintainer | How the API is built and changed | [Architecture](../architecture.md), this page, [versioning](versioning.md) |

The documentation must be **true** (it describes the code of the same commit), **complete** (every
operation, parameter, field and error), **runnable** (every example was run against a real stack) and
**found where developers look** (the repository and the running server).

## Code first, checked by tests

```mermaid
flowchart LR
    A["Controllers and DTOs<br/>@Operation, @Schema, examples"] --> B["springdoc<br/>+ StandardResponses"]
    B -->|"GET /v3/api-docs.yaml"| C["reference/openapi.yaml<br/>(committed)"]
    B --> S["Swagger UI<br/>/swagger-ui.html"]
    C --> L["Redocly lint"]
    C --> M["build-reference.mjs<br/>→ reference/*.md, schemas/*.json"]
    C --> T["openapi-typescript<br/>→ web/src/api/schema.d.ts"]
    D["OpenApiDocumentTests"] -.->|"equal?"| C
    D -.->|"every operation has<br/>examples, errors, descriptions"| B
```

The annotations on the controllers are the single source. The API is written first, documented in the
same change, and everything else is generated from it:

- **springdoc-openapi** builds the OpenAPI 3.0 document at run time. `StandardResponses` (an
  `OpenApiCustomizer`) adds what every operation shares: the 401, the CSRF 403 on changes, the 500, the
  problem-details schema and its media type, so no controller can forget them.
- **`reference/openapi.yaml`** is the committed copy, readable in reviews and usable without a running
  server (code generators, Postman import, Redocly).
- **Markdown reference and JSON Schemas**: `scripts/build-reference.mjs` writes one page per tag, a data
  model page and one JSON Schema file per model from the YAML. Nothing in `reference/` or `schemas/` is
  edited by hand.
- **Swagger UI** at `/swagger-ui.html` on every running stack, for trying calls with the browser's session.
- **Guides** (this folder) are written by hand; they explain what a reference cannot: order of calls,
  why, and recovery.

### How the reference stays true

| Check | Where | Fails when |
|---|---|---|
| `OpenApiDocumentTests.theCommittedDocumentEqualsTheGeneratedOne` | `mvn verify` | The YAML differs from what the server generates (an annotation changed without regenerating) |
| `…everyOperationHasANameSummaryDescriptionAndExamples` | `mvn verify` | An operation has no explicit `operationId`, summary or description; a parameter has no description; a body has no example |
| `…everyOperationDocumentsTheAnswersItCanAlwaysGive` | `mvn verify` | 500, 401 (signed-in operations), 403 (changes) or `application/problem+json` is missing |
| `…everySchemaAndFieldHasADescription` | `mvn verify` | A schema or a field has no description |
| `npm run lint` (Redocly, `recommended-strict` + own rules) | Pipeline, `api-docs` step | See [linting](#linting) |
| `npm run reference` + `check-generated.mjs` | Pipeline, `api-docs` step | `reference/*.md` or `schemas/*.json` was not regenerated |
| `npm run api:gen` + `check-generated.mjs` | Pipeline, `api-docs` step | `web/src/api/schema.d.ts` was not regenerated |
| `tsc -b` | Pipeline, web step | The web app uses a field or operation the API does not have |
| Postman/Newman collection | [testing/api](../../testing/api/README.md) | An answer differs from the documented status or body |
| Example scripts | Run by hand against the QA stack before a release | A guide's flow no longer works |

### Updating the reference

After changing an annotation:

```sh
# 1. Write the generated document over the committed one (starts the app in a test)
./mvnw -pl control-service -am test -Dtest=OpenApiDocumentTests -Dsurefire.failIfNoSpecifiedTests=false -Dltp.openapi.write=true
# 2. Lint it and rebuild the Markdown reference
cd api-docs && npm ci && npm run lint && npm run reference
# 3. Regenerate the web app's types
cd ../web && npm run api:gen
```

Commit the YAML, `reference/`, `schemas/` and `schema.d.ts` with the code change.

## Tools

| Tool | Version | Used for |
|---|---|---|
| springdoc-openapi | 3.2.1 (swagger-core 3.0.0) | Generating OpenAPI 3.0.1 from the code; Swagger UI |
| Redocly CLI | 2.88.0, pinned in `api-docs/package.json` | Lint, bundle to JSON for the generator |
| Node.js script `build-reference.mjs` | Node 24 (as the web app) | Markdown reference and JSON Schemas, no dependencies |
| openapi-typescript | as in `web/package.json` | TypeScript types of the web app |
| Mermaid | rendered by GitHub | Diagrams in Markdown |
| Postman + Newman | as in `testing/api` | Executable examples of every operation |

## Standards

- **OpenAPI 3.0.1** for the contract; [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) problem details for
  errors; [RFC 3339](https://www.rfc-editor.org/rfc/rfc3339) / ISO-8601 UTC for times;
  [server-sent events](https://html.spec.whatwg.org/multipage/server-sent-events.html) for live data;
  [semantic versioning](https://semver.org/) for the document version;
  [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) for the changelog.
- Every operation has: an explicit camelCase `operationId`, a summary (imperative, at most ~6 words), a
  description (behaviour, side effects, who may call it), a tag, a description and example for every
  parameter, an example for every request and response body, and every status code it can answer.
- Every schema and field has a description, its limits (`minLength`, `maximum`, enums) and an example;
  nullable fields say so.
- Every example is realistic and consistent across the document: run 481, scenario 12 "Checkout API",
  user `dana`, host `api.example.com`; times in December 2026.

## Naming conventions

| Item | Rule | Example |
|---|---|---|
| Paths | `/api/v1/` + plural nouns, lower case, hyphens; actions as `POST …/{verb}` | `/api/v1/runs/{id}/cancel` |
| operationId | camelCase verb + noun: `list`, `get`, `create`, `update`, `delete`, or a domain verb | `listRuns`, `startRun`, `verifyTarget` |
| Tags | Plural noun or area, Title case; internal ones end with "(internal)" | `Runs`, `Worker protocol (internal)` |
| Schemas | PascalCase noun; suffix by role: `…Request`, `…Summary` (in lists), `…Details` (one item), `…Page` | `StartRunRequest`, `RunSummary`, `RunPage` |
| Fields | camelCase, unit in the name when not obvious | `durationSec`, `memMb` |
| Files in `api-docs` | kebab-case `.md`; reference pages named after their tag | `tutorial-first-load-test.md`, `worker-protocol-internal.md` |

Wider rules for the API itself: [conventions](conventions.md).

## Formatting rules

- Markdown as GitHub renders it; one `#` title per page, `##` sections, `###` operations in the reference.
- Lines up to about 110 characters in hand-written pages; tables for anything with more than two parallel
  facts; Mermaid for diagrams (no images that cannot be diffed).
- Code blocks name their language (`sh`, `powershell`, `json`, `http`, `text`). Shell examples use
  variables (`$BASE`, `$JAR`) and never contain a real password.
- Values in angle brackets vary: `<login>`. Field names, paths and values in back-ticks.
- Generated files start with `<!-- Generated by … Do not edit. -->`.
- Plain, short sentences; the second person for instructions ("send the token"); no marketing words.
- Links are relative so they work in a clone and on GitHub.

## Folder structure

```text
api-docs/
├── README.md                     start page, table of contents, criteria
├── CHANGELOG.md                  every API version, newest first; planned changes
├── architecture.md               system context, request flows, resources and modules
├── guides/                       hand-written
│   ├── getting-started.md
│   ├── tutorial-first-load-test.md
│   ├── authentication.md
│   ├── errors.md
│   ├── conventions.md
│   ├── versioning.md
│   └── documentation-strategy.md (this page)
├── reference/                    generated, do not edit
│   ├── openapi.yaml              the contract (OpenAPI 3.0.1)
│   ├── README.md                 operation index
│   ├── <tag>.md                  one page per tag
│   └── data-models.md            every schema
├── schemas/                      generated, do not edit
│   ├── README.md                 what the files are and how to use them
│   └── <Model>.schema.json       one JSON Schema 2020-12 per data model
├── examples/                     runnable clients
│   ├── first-load-test.sh
│   └── first-load-test.ps1
├── scripts/                      build-reference.mjs (YAML → Markdown, JSON Schema), check-generated.mjs
├── redocly.yaml                  lint rules
├── .redocly.lint-ignore.yaml     deliberate exceptions
└── package.json                  pinned tools, npm scripts
```

## Linting

`npm run lint` runs Redocly's `recommended-strict` set (every warning is an error) plus:

| Rule | Why |
|---|---|
| `operation-operationId`, `operation-summary`, `operation-description` | Every operation is named and explained |
| `operation-4xx-response` | Every operation documents how it can fail |
| `tag-description`, `info-license` | The document explains its groups and its terms of use |
| `no-server-example.com` | No placeholder server |
| `rule/camel-case-fields` | Field names follow the convention |

Exceptions are listed, with their reason, in `.redocly.lint-ignore.yaml`: `GET /auth/csrf` has no 4xx
answer, and the two live streams have examples in the raw event format, which OpenAPI 3.0 cannot
validate.

## Known gaps

What the documentation (or the API it documents) does not do yet, and why:

| Gap | Effect | Plan |
|---|---|---|
| OpenAPI 3.0 cannot describe server-sent events | The stream operations' schema covers one event's data; event names are in the description and example | OpenAPI 3.2 `itemSchema` once springdoc supports it |
| Roles are not machine-readable | The required role is in each 403's description and in [authentication](authentication.md#roles), not in `security` | An `x-required-role` extension |
| No API tokens | Scripts sign in with a password and keep a cookie | US-24 ([changelog](../CHANGELOG.md#planned)) |
| No mock server | Clients test against the QA stack (`testing/qa-env.sh`) | Prism from the committed YAML; the examples are complete enough for it |
| No contract tests on the consumer side | The web app's types come from the document; behaviour is covered by Postman/Newman and Playwright | Pact if a second client appears |
| No rate limiting and no `Idempotency-Key` | Documented as such in [conventions](conventions.md#limits) | With API tokens |
| Problem `type` is always `about:blank` | Clients branch on status and fields | Problem type URIs in a minor version |
| Scenario authors are not masked for viewers | `createdBy` of a scenario is visible to a VIEWER | Mask it like runs and targets |
| Script syntax is not checked when saved | A broken script fails at run time | Validate with `k6 inspect` on save |
| Docs are published only in the repository and Swagger UI | No hosted portal | Enough for the team's size |
| Guides are checked by hand | A guide can fall behind the API | The example scripts are the guides' flows and are run before a release |
