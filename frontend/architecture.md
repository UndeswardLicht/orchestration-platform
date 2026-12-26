# Front-end architecture

The web UI is a single-page application in `web/`: React 19, TypeScript, Vite, Mantine. It talks only to
the Control Service's REST API and its server-sent event (SSE) streams, through the same origin (Caddy in
production, Vite's proxy in development).

## Approach

**Component-based, organised by feature, with the server as the single source of truth.**

- **Feature folders.** Everything for one domain sits together: its API hooks and types (`api.ts`), its
  components and its helpers. Pages put features together. This is close to Feature-Sliced Design:
  `pages → features → shared (api, components, styles, logging)`, and imports only go in that direction.
- **Server state in one cache.** Data that comes from the server (scenarios, runs, workers, the signed-in
  user) is not copied into a store of our own. It lives in the TanStack Query cache, keyed by what it is
  (`['runs', 481]`). Pages read it with hooks; changes invalidate or update the cache; live streams write
  into the same cache.
- **Local state stays local.** Form fields, open dialogs and toggles are `useState` in the component that
  owns them. Filters and page numbers live in the URL, so a filtered list can be bookmarked and shared.

No micro frontends and no BFF: one small team, one API, one deployable image.

## Architecture diagram

```mermaid
flowchart TB
  subgraph Browser["Browser: single-page app"]
    main["main.tsx<br/>AppErrorBoundary · global error logging"]
    providers["AppProviders<br/>QueryClient (global error handler) · MantineProvider · Notifications"]
    router["router.tsx<br/>routes · errorElement"]
    subgraph Shell["Layout"]
      auth["RequireAuth<br/>session check, 401 → login"]
      layout["AppLayout<br/>header · navigation · burger below 768 px"]
    end
    subgraph Pages["pages/"]
      p1["ScenariosPage · ScenarioPage · NewScenarioPage"]
      p2["RunsPage · LaunchRunPage · RunPage · LiveOverviewPage"]
      p3["TargetsPage · WorkersPage · SettingsPage · TokensPage · AuditPage · LoginPage"]
    end
    subgraph Features["feature folders"]
      f1["scenarios/<br/>api.ts · ScriptEditor · VersionPicker · UnsavedChangesGuard"]
      f2["runs/<br/>api.ts · live.ts · Results · PerSecond · LiveNow · K6Errors · StatusBadge"]
      f3["baselines/ · rules/ · verdicts/ · live/ · targets/ · workers/ · settings/ · tokens/ · audit/ · auth/"]
    end
    subgraph Shared["shared"]
      api["api/<br/>client.ts (openapi-fetch + CSRF + 401 middleware)<br/>schema.d.ts (generated) · problem.ts · globalErrors.ts"]
      sse["live/useEventStream.ts<br/>EventSource with reconnect"]
      cache[("TanStack Query cache<br/>server state")]
      shared["components/ · styles/ · logging/ · theme.ts · format.ts"]
    end
  end
  cs["Control Service<br/>REST /api/v1 · SSE streams"]

  main --> providers --> router --> auth --> layout --> Pages
  Pages --> Features
  Features -- "useQuery / useMutation" --> cache
  cache -- "queryFn" --> api
  Features -- "live updates" --> sse
  sse -- "setQueryData" --> cache
  api -- "fetch, session cookie, X-XSRF-TOKEN" --> cs
  sse -- "EventSource, session cookie" --> cs
```

## Project structure

| Folder | Kind (review term) | Contents |
|---|---|---|
| `src/pages/` | Containers / pages | One component per route; reads data through feature hooks; decides the layout for 360, 768 and 1280 px |
| `src/components/` | Shared components | `RouteErrorPage`, `AppErrorBoundary` |
| `src/layout/` | Layout components | `AppLayout` (header, navigation, burger menu) |
| `src/scenarios/`, `src/runs/`, `src/baselines/`, `src/rules/`, `src/verdicts/`, `src/compare/`, `src/trend/`, `src/live/`, `src/targets/`, `src/workers/`, `src/settings/`, `src/tokens/`, `src/audit/`, `src/auth/` | Feature modules | `api.ts` = the feature's **service** (query and mutation hooks) and **data models** (types taken from the generated schema); the feature's reusable components (`ScriptEditor`, `VersionPicker`, `Results`, `PerSecond`, `StatusBadge`, `SetBaseline`, `BaselineHistory`, `RulesPanel`, `RuleForm`, `VerdictBadge`, `VerdictPanel`, `Differences`, `P95Overlay`, `P95Trend`, `LiveStatus`, ...) and pure helpers (`describe.ts`, `live.ts`) |
| `src/api/` | Services: API layer | `client.ts` (the one fetch wrapper), `schema.d.ts` (types generated from OpenAPI), `problem.ts` (error body, `ApiError`), `globalErrors.ts` (global error handler) |
| `src/styles/` | Styles | Shared CSS modules (`text`, `layout`, `theme`); a component's own rules sit next to it as `<Component>.module.css` |
| `src/logging/` | Services | `logger.ts` |
| `src/test/` | Tests | Fake API, render helper, test data |
| `e2e/` | Tests | Playwright end-to-end tests with a fake API |

Data models are not written by hand: `npm run api:gen` generates `schema.d.ts` from the committed OpenAPI
document ([`api-docs/reference/openapi.yaml`](../api-docs/reference/openapi.yaml), kept equal to the code by a
backend test; no running server needed), and each feature's `api.ts` names the types it uses
(`export type RunSummary = components['schemas']['RunSummary']`). When the API changes, the build fails
where the UI no longer fits.

## Routes

React Router (`src/router.tsx`), 15 routes plus "not found":

| Path | Page | Who |
|---|---|---|
| `/login` | Sign in | everybody |
| `/` | → `/scenarios` | signed in |
| `/scenarios`, `/scenarios/new`, `/scenarios/:id` | List, create, details with versions, script editor, baseline history, threshold rules, p95 trend and run history | signed in; changes: Developer, Admin |
| `/runs`, `/runs/new`, `/runs/:id` | List with filters (status, verdict, dates) and pages, start a run, run with live results and its baseline | signed in; start, cancel, set as baseline: Developer, Admin |
| `/runs/compare?a=&b=` | Two runs of one scenario side by side: differences in %, warnings, p95 of both over time | signed in |
| `/live` | All active runs, live | signed in |
| `/targets` | Targets and their verification | signed in; changes: Developer, Admin |
| `/workers` | Workers and capacity | signed in |
| `/settings` | Run limits | signed in; changes: Admin |
| `/tokens` | API tokens for CI: create (shown once), list by prefix, revoke | Developer, Admin (a Viewer sees why there are none) |
| `/audit` | Audit log with filters and pages | Admin |
| `*` | Not found | signed in |

Every route except `/login` is wrapped in `RequireAuth`. Pages are grouped under one parent route with an
`errorElement`, so an error inside a page replaces only the page and the navigation stays usable.

## State management

| State | Where | Examples |
|---|---|---|
| Server data | TanStack Query cache | scenarios, runs, run seconds, baselines, rules, workers, targets, limits, API tokens (never the token itself), audit pages |
| Signed-in user | TanStack Query cache, key `['session']` | login, role; reset on sign-out and on any 401 |
| Live updates | SSE → `setQueryData` into the same cache | run status, summary, every second of a run, the live overview |
| Filters, pages | URL search parameters (`useSearchParams`) | `/runs?status=RUNNING&page=2`, `/audit?actor=dana&from=2026-12-01` |
| Form fields, dialogs | `useState` in the component | launch-run form, script draft, confirm dialogs |
| Screen size | `useMediaQuery` | table at ≥ 768 px, cards below |

**Why there is no Redux, Zustand or similar.** Almost all state in LTP is server state: it belongs to
the Control Service, several users change it, and it must be fresh. A client store would hold a second
copy and need code to load, refresh and invalidate it. TanStack Query already provides that: caching by
key, de-duplication of equal requests, refresh intervals, retries, invalidation after a change, and
loading and error state for every query. What is left (form fields, toggles) is local to one component.
Live updates go into the same cache, so every component that shows a run sees the stream's data without
knowing about the stream. A global store would add a layer without removing any of this code.

**Asynchronous chains.** Starting a run is an example: the mutation posts the run, invalidates the run
lists, the app navigates to the run, the run query loads it, the run's SSE stream opens while the run is
active and pushes status and per-second metrics into the cache, and when the summary is final the stream
closes. If the stream fails, the query falls back to reading every 2 s.

## API layer

- **One client** (`api/client.ts`): `openapi-fetch` typed against `schema.d.ts`, so paths, parameters
  and bodies are checked by the compiler. Session cookie (`credentials: 'include'`), same origin.
- **Middleware** on every call:
  - CSRF: adds `X-XSRF-TOKEN` to every change (POST, PUT, PATCH, DELETE) and fetches the token first if
    the cookie is missing;
  - session end: a 401 from any call outside `/auth/` tells `RequireAuth`, which sends the user to the
    login page with the server's reason and back to the same page afterwards.
- **Hooks per feature** (`*/api.ts`) wrap the client in `useQuery` / `useMutation`, turn non-2xx answers
  into `ApiError` (status, RFC 9457 body, correlation ID) and choose retries (none for 4xx).

Details of the endpoints, schemas and examples: [API used by the web UI](api.md).

## Error handling

| Layer | What it catches | What the user sees |
|---|---|---|
| `api/globalErrors.ts` (QueryClient caches) | every failed query and mutation | 403, 5xx, no connection and unexpected errors: a toast; 5xx shows the correlation ID to report. 401: login page. 404 and validation errors: shown by the page, no toast |
| Pages | their own queries and mutations | loader or skeleton while loading; an inline message in place of the data; "not found" for a missing item; field errors next to form fields |
| `RouteErrorPage` (router `errorElement`) | an error while rendering a page | "Something went wrong" with "Reload" and "Go to the start page"; navigation stays |
| `AppErrorBoundary` (around everything) | an error in the providers or router | a plain page with "Reload" (no Mantine, which may be what failed) |
| `installGlobalErrorLogging` | uncaught errors and rejected promises | nothing; logged |

The toast does not repeat the page's text: it says what kind of failure it is and what to do. Mantine
shows one toast per kind at a time, so a list refreshing every 2 s against a stopped server does not stack
toasts.

## Logging

`logging/logger.ts` writes `debug`, `info`, `warn` and `error` entries to the browser console with the
prefix `[ltp]` and a context object (`status`, `correlationId`, query key, error). Debug entries appear
only in development. Every failed API call is logged with its correlation ID, which is the same ID as in
the Control Service's log line ([backend logging](../backend/logging.md)). There is deliberately no
endpoint that collects browser logs: the server already logs every failed call, and an endpoint open to
every browser would need its own protection.

## Styling

- **Mantine** components and theme (`theme.ts`): colours, radius, contrast fixes for WCAG AA in one place.
- **Mantine style props** (`p`, `mt`, `maw`, `c`) for spacing and sizes from the theme scale.
- **CSS modules** for everything else: shared rules in `src/styles/` (text wrapping for long URLs and IDs,
  plain lists), a component's own rules next to it (`AuditPage.module.css`). Class names are local to the
  module, so rules cannot leak between components.
- **No inline `style` attributes.** States are expressed as data attributes (`data-error`, `data-marked`)
  that the CSS module styles.

## Code quality

- TypeScript `strict`, `noUnusedLocals`, `noUnusedParameters`; no `any` in the source (unknown JSON is
  `unknown` and narrowed).
- **oxlint** (`npm run lint`, warnings fail the build) instead of ESLint: the same rule families
  (correctness, React hooks, TypeScript), about 50–100× faster, no plugin set to maintain.
- **Prettier** (`npm run format`); CI fails on unformatted files.
- No tokens or passwords in the code: the session is an HttpOnly cookie the script never sees; the CSRF
  token is read from its cookie at run time.

## Tests

| Kind | Tool | Count | Examples |
|---|---|---|---|
| Unit and component | Vitest + Testing Library + jsdom, fake `fetch` (`src/test/fakeApi.ts`) | 29 files, 253 tests | `client.test.ts` (CSRF, 401 middleware), `globalErrors.test.ts`, `RouteErrorPage.test.tsx`, `logger.test.ts`, `useEventStream.test.ts`, one test file per page with forms, validation, filters and states |
| End-to-end | Playwright, fake API in the browser (`e2e/fakeApi.ts`) | 2 268 runs on 8 projects (phone to desktop, landscape, zoom 200 %, dark, large text) | sign-in, scenarios, start and cancel a run, compare two runs, p95 trend, live view, baselines, threshold rules, targets, workers, limits, API tokens, audit, error toasts |
| Accessibility | axe-core in Playwright | every page at 360, 768, 1280 px | `responsive.spec.ts`, `errors.spec.ts` |

Run them: `cd web && npm run test` and `npx playwright test`.
