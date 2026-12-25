# Front-end

The web UI of LTP: a single-page application in [`web/`](../web) for writing k6 scenarios, starting
distributed load tests, following them live and reading their results. This folder explains how it is
built and maps every criterion of the front-end review to where it is met and how to check it.

| Document | Contents |
|---|---|
| [Architecture](architecture.md) | Approach, architecture diagram, project structure, routes, state management (and why no Redux), API layer, error handling, logging, styling, tests |
| [User flows](user-flows.md) | Navigation diagram, the main flows step by step, what each role sees |
| [API used by the web UI](api.md) | Conventions, every endpoint the UI calls, data schemas, request and response examples, live streams |

## Tech stack and why

| Part | Choice | Why |
|---|---|---|
| Framework | React 19 + TypeScript | The largest ecosystem for charts, code editors and testing; TypeScript catches API mismatches at build time |
| Bundler, dev server | Vite | Fast start and rebuild; proxies `/api` to the Control Service like Caddy does in production |
| UI kit | Mantine 9 (+ `@mantine/charts` on Recharts, `@mantine/notifications`) | Responsive layout (AppShell, burger menu, breakpoints), accessible form inputs, tables, charts and toasts in one kit; theming in one file |
| Server state | TanStack Query | Caching, refresh, retries and invalidation for data owned by the server, which is almost all state here ([why no Redux](architecture.md#state-management)) |
| Routing | React Router | Nested routes with a shared layout, error elements, URL search parameters for filters |
| API client | `openapi-fetch` + `openapi-typescript` | Types generated from the server's OpenAPI description; one typed fetch wrapper with middleware |
| Live updates | Native `EventSource` (SSE) | One-way server push, reconnects by itself, works with the session cookie; no extra library |
| Code editor | CodeMirror 6 | k6 scripts with JavaScript highlighting |
| Lint, format | oxlint, Prettier | oxlint covers the ESLint rule families we need (correctness, React hooks, TypeScript) and is much faster; Prettier for one code style |
| Tests | Vitest + Testing Library, Playwright + axe-core | Vitest shares Vite's config; Playwright runs every test at 360, 768 and 1280 px with an accessibility check |

All libraries are free and open source.

## Criteria

**How to check everything at once:**

```
cd web
npm ci
npm run format:check && npm run lint && npm run typecheck
npm run test
npx playwright test
npm run dev      # http://localhost:5173 (with the Control Service on :8080), or the full stack at https://localhost
```

The pipeline runs the same steps on every push ([CI/CD](../cicd/README.md), stages 1–3).

Legend: ✅ met · ◐ partly · ✗ not done

### Minimum

| Criterion | | Where | How to verify |
|---|---|---|---|
| SPA with a modern framework | ✅ | React 19, one `index.html`, client-side routing | `web/src/main.tsx` |
| **Documentation:** architecture diagram | ✅ | [Diagram](architecture.md#architecture-diagram): modules, components, routes, state | |
| Architecture approach | ✅ | [Approach](architecture.md#approach): component-based, feature folders, server state in a query cache | |
| API documentation the client works with | ✅ | [api.md](api.md): endpoints, schemas, examples; full reference in Swagger UI | `/swagger-ui.html` |
| User flows / navigation diagram | ✅ | [user-flows.md](user-flows.md) | |
| Tech stack justification | ✅ | [Above](#tech-stack-and-why) | |
| Components, pages, services | ✅ | `pages/`, `components/`, `layout/`, feature folders with `api.ts` hooks ([structure](architecture.md#project-structure)) | |
| Routing, 3–4 routes or more | ✅ | 13 routes + "not found" ([routes](architecture.md#routes)) | `src/router.tsx` |
| Local + global state, or why no global store | ✅ | `useState`, URL parameters, TanStack Query cache; [reasoning](architecture.md#state-management) | |
| Folders for components, pages, services, models, styles | ✅ | [Project structure](architecture.md#project-structure); models generated in `api/schema.d.ts` | |
| Real API or mock server | ✅ | Real Control Service; fake API in unit and e2e tests | |
| Typed data interfaces | ✅ | Generated from OpenAPI (`npm run api:gen`) | `src/api/schema.d.ts` |
| Centralised request handling | ✅ | `src/api/client.ts`: one fetch wrapper with CSRF and session-end middleware | `client.test.ts` |
| Error handling and loading states | ✅ | [Error handling](architecture.md#error-handling); a loader on every page while data loads, buttons show progress while a change is sent | page tests |
| Bundler | ✅ | Vite | `npm run build` |
| Component-based UI, reusable and layout components, UI library | ✅ | `AppLayout`, `ScriptEditor`, `VersionPicker`, `Results`, `PerSecond`, `StatusBadge`, `LiveStatus`, error pages; Mantine | |
| Forms, validation | ✅ | Controlled forms: sign in, new scenario, launch run, limits, add target; checked before sending, server field errors at the field | `LaunchRunPage.test.tsx`, `NewScenarioPage.test.tsx`, `SettingsPage.test.tsx` |
| Tables / lists | ✅ | Runs, workers, live runs, segments, audit (table from 768 px, cards below) | |
| Filtering / search / sorting | ✅ | Runs (all, or one scenario's history) by status, verdict and dates; audit by action, user and dates; both paged, filters in the URL | `RunList.test.tsx`, `RunsPage.test.tsx`, `AuditPage.test.tsx` |
| Responsive (desktop + mobile) | ✅ | Every e2e test at 360, 768 and 1280 px; no sideways scrolling | `e2e/responsive.spec.ts` |
| Clean code, linter + formatter | ✅ | oxlint (warnings fail), Prettier, TypeScript strict | `npm run lint`, `npm run format:check` |
| Basic logging | ✅ | `src/logging/logger.ts`: failed API calls with correlation ID, render errors, uncaught errors ([logging](architecture.md#logging)) | `logger.test.ts`; browser console |
| Global error handler | ✅ | QueryClient caches (`api/globalErrors.ts`), router `errorElement`, `AppErrorBoundary` | `globalErrors.test.ts`, `RouteErrorPage.test.tsx`, `AppErrorBoundary.test.tsx` |
| Clear error messages (toast) | ✅ | Mantine toasts: "Not allowed", "Server error" (with the reference to report), "No connection" | `e2e/errors.spec.ts` |
| 401 / 403 / 404 / 500 handled | ✅ | 401 → login with reason and return; 403 → toast; 404 → "not found" page or item; 500 → toast + inline message | `RequireAuth.test.tsx`, `globalErrors.test.ts`, `e2e/errors.spec.ts` |
| Loading states for all async operations | ✅ | Loaders for every query, `loading` on every submit button, "connecting" state for live streams | page tests |
| Unit tests, at least 3 components or services | ✅ | 36 files, 370 tests | `npm run test` |
| Integration / e2e tests | ✅ | Playwright: every flow at 3 widths, every page state on 8 projects (2 220 runs) | `npx playwright test` |
| No inline styles without a reason | ✅ | None: CSS modules in `src/styles/` and next to components ([styling](architecture.md#styling)) | `grep -rn "style={" web/src` finds nothing |
| Not one component for everything | ✅ | 13 pages and about 15 other components | `web/src` |
| No tokens or passwords in code | ✅ | HttpOnly session cookie; CSRF token read at run time | |
| No `any` | ✅ | None; unknown JSON is `unknown` | `grep -rnE ": any[^a-z]|as any|<any>" web/src --include=*.ts --include=*.tsx` finds nothing |

### Maximum (2–3 directions needed)

| Direction | | What is done | Gap |
|---|---|---|---|
| 1. Advanced architecture | ◐ | Feature modules with one-way imports; typed API layer generated from OpenAPI | Lazy loading of routes |
| 2. Advanced state management | ◐ | Async chains: mutation → invalidation → navigation → query → SSE stream into the cache → close on final summary, with polling fallback | No Redux Toolkit or signals, by choice ([why](architecture.md#state-management)) |
| 3. Performance | ✗ | — | Code splitting, bundle analysis, Lighthouse ≥ 90 |
| 4. Advanced UI/UX | ◐ | Charts (response times and throughput per second, live), WCAG: ARIA labels, keyboard use, contrast checked by axe on every page; dark theme follows the system | Theme switch, animations |
