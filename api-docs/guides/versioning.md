# Versioning and deprecation

How the API changes over time without breaking the clients that use it.

## Two version numbers

| Number | Where | Now | Changes when |
|---|---|---|---|
| **Major version** | The path: `/api/v1` | `v1` | A change breaks existing clients |
| **Document version** | `info.version` of the [OpenAPI document](../reference/openapi.yaml), [semantic versioning](https://semver.org/) | `1.5.0` | Every released change of the API |

The document version is `MAJOR.MINOR.PATCH`, and its MAJOR always equals the path version:

| Part | Raised for | Examples |
|---|---|---|
| MAJOR | Breaking changes, which also get a new path `/api/v2` | Removing or renaming an endpoint or field, changing a field's type or meaning, a new required request field, a stricter validation rule, another status code for the same situation |
| MINOR | Additions that old clients can ignore | A new endpoint, a new optional request field or query parameter, a new field in an answer, a new value of an output-only enum, a new event in a live stream |
| PATCH | Documentation only | Better descriptions or examples, fixed typos; the behaviour is unchanged |

Clients must therefore ignore answer fields and stream events they do not know, and treat an unknown
status value like "other". The server ignores unknown request fields ([conventions](conventions.md#names-and-json)).

The Worker protocol (`/internal/v1`) follows the same rules. Workers and the Control Service are released
together, so a breaking change there needs no transition period.

## What a client can rely on

- Inside `/api/v1`, nothing a client already uses is removed or changes meaning.
- `operationId`s, schema names and `detail` texts are stable enough to log and search for, but they are
  not a contract. Branch on HTTP status, `errors[].field` and `limit.name`, not on `detail` text.
- The [drift test](documentation-strategy.md#how-the-reference-stays-true) keeps the committed document equal to what the
  server answers, so the document in a commit describes that commit's API.

## Deprecation policy

When something has to go:

1. **Announce.** The operation or field gets `deprecated: true` in the OpenAPI document and its
   description says what replaces it. The [changelog](../CHANGELOG.md) lists it under *Deprecated*.
2. **Signal at run time.** Answers of a deprecated operation carry the headers `Deprecation: true` and
   `Sunset: <date>` ([RFC 8594](https://www.rfc-editor.org/rfc/rfc8594)), plus a `Link` to its replacement.
3. **Keep it** for at least one minor release and at least 3 months after the announcement.
4. **Remove it** only in the next major version (`/api/v2`). The old major version keeps answering
   for at least 6 months after the new one is released; both are served side by side.

Nothing is deprecated in 1.5.0.

## Releasing a change

1. Change the controller and its annotations; raise `OpenApiConfig.API_VERSION` by the table above.
2. Regenerate the committed document and the Markdown reference
   ([documentation strategy](documentation-strategy.md#updating-the-reference)).
3. Add an entry to the [changelog](../CHANGELOG.md) under the new version, with the date and the
   category (*Added*, *Changed*, *Deprecated*, *Removed*, *Fixed*, *Security*).
4. The pipeline checks that the document, the reference and the lint rules agree; the review checks
   the version number against the change.
