# Schemas

One [JSON Schema 2020-12](https://json-schema.org/draft/2020-12/schema) file per data model of the API
(`<Name>.schema.json`), generated from [`../reference/openapi.yaml`](../reference/openapi.yaml) by
`npm run reference`. Do not edit them: change the code's annotations and regenerate
([documentation strategy](../guides/documentation-strategy.md#updating-the-reference)).

| Need | Use |
|---|---|
| Read a model with its field descriptions | [Data models](../reference/data-models.md) |
| Validate a request or an answer in a test or a script | These files, with any 2020-12 validator (they reference each other by file name) |
| Generate client types | [`../reference/openapi.yaml`](../reference/openapi.yaml) (the web app: `npm run api:gen`) |

What the conversion from OpenAPI 3.0 changes: `$ref` points to the sibling file, `nullable: true` becomes a
`"null"` type, `example` becomes `examples`. `discriminator` is kept as an annotation; validators use the
`oneOf` and each kind's `type` enum.

Main models:

| Model | Used in |
|---|---|
| [StartRunRequest](StartRunRequest.schema.json), [LoadProfile](LoadProfile.schema.json) | `POST /api/v1/runs` |
| [RunDetails](RunDetails.schema.json), [RunSummary](RunSummary.schema.json), [RunPage](RunPage.schema.json) | Runs |
| [ClusterSecond](ClusterSecond.schema.json), [LiveSecond](LiveSecond.schema.json) | Run metrics, live stream |
| [ScenarioDetails](ScenarioDetails.schema.json), [TargetView](TargetView.schema.json) | Scenarios, targets |
| [ProblemDetail](ProblemDetail.schema.json) | Every error ([errors](../guides/errors.md)) |
