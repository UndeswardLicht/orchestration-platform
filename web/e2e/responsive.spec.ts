import AxeBuilder from '@axe-core/playwright'
import { expect, test, type Page } from '@playwright/test'
import {
  fakeApi,
  fakeWorker,
  SAMPLE_SCENARIO_SCRIPT,
  type FakeAuditEntry,
  type FakeRuleInput,
  type FakeRunInput,
  type FakeTarget,
  type FakeToken,
  type FakeWorker,
} from './fakeApi.ts'

/**
 * Long texts and several versions, so the layout checks also cover wrapping at 360 px. The latest
 * script is taller than the editor at every viewport, so the axe check always meets a scrolling editor.
 */
const SCENARIOS = [
  {
    name: 'Checkout API with a rather long scenario name that has to wrap on phones',
    description: 'Browse the catalogue, add three items to the cart, pay by card and wait for the receipt e-mail.',
    scripts: [
      SAMPLE_SCENARIO_SCRIPT,
      SAMPLE_SCENARIO_SCRIPT.replace("'/'", "'/cart'"),
      SAMPLE_SCENARIO_SCRIPT.replace("'/'", "'/pay'") +
        `// ${'a-very-long-comment-without-spaces-'.repeat(6)}\n` +
        Array.from({ length: 40 }, (_, step) => `// step ${step + 1}\n`).join(''),
    ],
  },
  { name: 'Search', scripts: [SAMPLE_SCENARIO_SCRIPT] },
]

/** Every status, and a long container-ID-like name, so wrapping and badge contrast are checked too. */
const WORKERS: FakeWorker[] = [
  fakeWorker(1, 'worker-1', 'ONLINE'),
  fakeWorker(2, 'worker-2', 'BUSY'),
  fakeWorker(3, '3f9c2a7b1e4d-a-rather-long-worker-name-from-a-container-host-name', 'LOST', 125),
  fakeWorker(4, 'worker-4', 'OFFLINE', 3 * 3600),
]

/**
 * A running, a failed and a cancelled run with long texts (target, failure reason, the workers that did
 * not confirm the stop), and a completed run in which a worker was replaced (US-07), on the scenarios above.
 */
const RUNS: FakeRunInput[] = [
  {
    scenarioId: 1,
    status: 'RUNNING',
    profile: { type: 'constant-vus', vus: 400 },
    workers: 4,
    durationSec: 600,
    targetUrl: 'http://demo-target:8090/a-rather-long-base-path/that-has-to-wrap-on-phones?with=query&and=more',
  },
  {
    scenarioId: 2,
    status: 'FAILED',
    profile: { type: 'constant-arrival-rate', rate: 400, preAllocatedVus: 50, maxVus: 100 },
    workers: 2,
    durationSec: 90,
    // T-06: the longest reason, with a foreign host that has no spaces to wrap at
    failureReason:
      "The script sent a request to 'a-rather-long-host-name-for-the-checkout-service.staging.eu-central-1.example.com', which is not this run's verified target host 'demo-target', so worker '3f9c2a7b1e4d-a-rather-long-worker-name-from-a-container-host-name' stopped k6 (segment 2 of 2) and the run was aborted. A redirect to another host counts too: start the run against the host it redirects to, or set redirects: 0 in the script",
    // T-15: a stack with a URL that has no spaces to wrap at
    k6Errors:
      'GoError: Get "http://a-rather-long-host-name-for-the-checkout-service.staging.eu-central-1.example.com/checkout?with=a-query-without-any-spaces": timeout\n  at go.k6.io/k6/v2/internal/js/modules/k6.(*K6).Fail-fm (native)\n  at default (script.js:12:106(28))',
  },
  {
    scenarioId: 1,
    status: 'CANCELLED',
    profile: { type: 'constant-vus', vus: 40 },
    workers: 2,
    durationSec: 120,
    cancelledBy: 'someone-typing-a-very-long-login-name-without-any-spaces-at-all',
    failureReason:
      "Not confirmed within 10 s that k6 stopped on worker '3f9c2a7b1e4d-a-rather-long-worker-name-from-a-container-host-name' (lost). A worker that comes back is told to stop it; k6 also stops at the run's time limit.",
  },
  {
    scenarioId: 1,
    status: 'COMPLETED',
    profile: { type: 'constant-vus', vus: 40 },
    workers: 2,
    durationSec: 120,
    reassigned: true,
    k6Errors: "TypeError: Cannot read property 'id' of undefined\n  at default (script.js:7:31(24))",
  },
  // US-11: an older version's run, the scenario's baseline; 103 was the baseline before it
  {
    scenarioId: 1,
    status: 'COMPLETED',
    profile: { type: 'constant-vus', vus: 40 },
    workers: 2,
    durationSec: 120,
    version: 1,
  },
  // US-13: compared with the baseline 104, it breaks three of the rules below: a verdict with every metric
  {
    scenarioId: 1,
    status: 'COMPLETED',
    profile: { type: 'constant-vus', vus: 40 },
    workers: 2,
    durationSec: 120,
    results: { p99: 290, errorRate: 0.004, rps: 372.5 },
  },
]

/** US-11: run 103 was the baseline of scenario 1, then run 104 (version 1) replaced it. */
const BASELINES = [103, 104]

/**
 * US-12: every metric, both directions, the largest tolerances and a fraction, so the longest conditions wrap at
 * 360 px; one rule asks for 3 runs in a row (US-14).
 */
const RULES: FakeRuleInput[] = [
  { scenarioId: 1, metric: 'P95', operator: 'LTE', toleranceType: 'PERCENT', tolerance: 1000 },
  { scenarioId: 1, metric: 'AVG', operator: 'LTE', toleranceType: 'ABSOLUTE', tolerance: 1_000_000 },
  { scenarioId: 1, metric: 'ERROR_RATE', operator: 'LTE', toleranceType: 'ABSOLUTE', tolerance: 0.125 },
  // US-14: throughput fails only on 3 runs in a row, so run 105 shows a WARN row with its count (both themes)
  { scenarioId: 1, metric: 'RPS', operator: 'GTE', toleranceType: 'PERCENT', tolerance: 5, confirmRuns: 3 },
  { scenarioId: 1, metric: 'P99', operator: 'GTE', toleranceType: 'ABSOLUTE', tolerance: 0 },
]

/**
 * Every status, the creator's own host (token and instructions shown), a colleague's host, a verified host
 * whose re-check failed, and long host names, so wrapping of tokens and errors is checked at 360 px too.
 */
const TARGETS: FakeTarget[] = [
  { host: 'demo-target', status: 'VERIFIED' },
  {
    host: 'a-rather-long-host-name-for-the-checkout-service.staging.eu-central-1.example.com',
    status: 'FAILED',
    lastError:
      "HTTPS: TLS failed (certificate not trusted or no HTTPS on port 443); HTTP: the file does not contain this target's token; DNS: 2 TXT records at _ltp-challenge.a-rather-long-host-name-for-the-checkout-service.staging.eu-central-1.example.com, none is ltp-verify=<this target's token>",
  },
  { host: 'api.example.com', status: 'PENDING' },
  { host: 'colleagues-host.example.com', status: 'PENDING', createdBy: 'omar', canManage: false },
  { host: 'shop.example.com', status: 'VERIFIED', lastError: 'HTTPS: status 404; HTTP: status 404' },
]

/** A name of 100 characters without spaces: the longest the API allows, and the hardest to wrap (US-24). */
const LONG_TOKEN_NAME =
  'GitHubActions:checkout-service-release-pipeline-for-the-eu-central-1-staging-cluster-and-more'.padEnd(100, 'x')

/** Every status, never-expiring and never-used tokens, and the longest name, so wrapping is checked at 360 px. */
const TOKENS: FakeToken[] = [
  { name: 'old laptop script', status: 'REVOKED', expiresAt: null },
  { name: 'one-week trial', status: 'EXPIRED', expiresAt: '2026-11-27T09:00:00Z', lastUsedAt: '2026-11-26T09:00:00Z' },
  { name: LONG_TOKEN_NAME, lastUsedAt: '2026-12-03T15:00:00Z' },
  { name: 'nightly smoke', expiresAt: null },
]

/** Every kind of actor, an IPv6 address and a long tried login, so wrapping is checked at 360 px too. */
const AUDIT: FakeAuditEntry[] = [
  {
    id: 5,
    at: '2026-12-03T10:16:00Z',
    action: 'egress.violation',
    actorKind: 'SYSTEM',
    actor: null,
    ip: null,
    details: {
      run: 101,
      segment: 2,
      worker: '3f9c2a7b1e4d-a-rather-long-worker-name-from-a-container-host-name',
      host: 'a-rather-long-host-name-for-the-checkout-service.staging.eu-central-1.example.com',
      target: 'demo-target',
    },
  },
  {
    id: 4,
    at: '2026-12-03T10:15:30Z',
    action: 'run.refused',
    actorKind: 'USER',
    actor: 'dana',
    ip: '2001:db8:85a3:0000:0000:8a2e:0370:7334',
    details: { reason: 'host_unknown', host: 'a-rather-long-host-name.that-nobody-verified.example.com' },
  },
  {
    id: 3,
    at: '2026-12-03T10:14:00Z',
    action: 'run.started',
    actorKind: 'USER',
    actor: 'dana',
    ip: '203.0.113.7',
    details: {
      run: 101,
      scenario: 2,
      version: 1,
      host: 'demo-target',
      profile: 'constant-vus',
      durationSec: 90,
      workers: 2,
    },
  },
  {
    id: 2,
    at: '2026-12-03T10:13:00Z',
    action: 'auth.sign_in_failed',
    actorKind: 'ANONYMOUS',
    actor: 'someone-typing-a-very-long-login-name-without-any-spaces-at-all',
    ip: '203.0.113.9',
    details: { reason: 'bad_credentials' },
  },
  {
    id: 1,
    at: '2026-12-03T03:00:00Z',
    action: 'audit.purged',
    actorKind: 'SYSTEM',
    actor: null,
    ip: null,
    details: { deleted: 12, olderThan: '2026-09-04T03:00:00Z', retentionDays: 90 },
  },
]

interface PageCase {
  title: string
  path: string
  signedIn: boolean
  withScenarios?: boolean
  withWorkers?: boolean
  withRuns?: boolean
  withAudit?: boolean
  /** The threshold rules above (US-12); without them a scenario with a baseline has the default rules. */
  withRules?: boolean
  /** The targets above instead of the Demo Target alone; [] for none. */
  targets?: FakeTarget[]
  /** The admin's API tokens (US-24). */
  tokens?: FakeToken[]
  /** Shown once the page has loaded its data. */
  ready: (page: Page) => ReturnType<Page['getByRole']>
  /** Brings the page into the state to check, after it is ready. */
  prepare?: (page: Page) => Promise<void>
}

const heading = (page: Page) => page.getByRole('heading', { level: 2 })

// Grows with the key pages of NFR-08: launch, live, verdict, compare, history
const PAGES: PageCase[] = [
  { title: '/login', path: '/login', signedIn: false, ready: heading },
  {
    title: '/scenarios (empty)',
    path: '/scenarios',
    signedIn: true,
    ready: (page) => page.getByRole('link', { name: 'Create your first scenario' }),
  },
  {
    title: '/scenarios (list)',
    path: '/scenarios',
    signedIn: true,
    withScenarios: true,
    ready: (page) => page.getByRole('link', { name: 'Search' }),
  },
  {
    title: '/scenarios/new',
    path: '/scenarios/new',
    signedIn: true,
    ready: (page) => page.getByRole('button', { name: 'Create scenario' }),
  },
  {
    title: '/scenarios/1',
    path: '/scenarios/1',
    signedIn: true,
    withScenarios: true,
    ready: (page) => page.getByRole('button', { name: 'Edit script' }),
  },
  {
    // US-11: the baseline history, the active one and the one it replaced
    title: '/scenarios/1 (baselines)',
    path: '/scenarios/1',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('region', { name: 'Baselines' }).getByRole('link', { name: 'Run #104' }),
  },
  {
    // US-18: the history below the script, with every status and verdict, long targets and all filters set
    title: '/scenarios/1 (run history)',
    path: '/scenarios/1?from=2026-11-01&to=2026-12-31',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    withRules: true,
    ready: (page) => page.getByRole('region', { name: 'Run history' }).getByRole('link', { name: 'Run #100' }),
  },
  {
    // US-12: rules with the longest conditions; a developer may change and delete them
    title: '/scenarios/1 (rules)',
    path: '/scenarios/1',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    withRules: true,
    ready: (page) => page.getByRole('listitem', { name: 'avg ≤ baseline + 1000000 ms' }),
  },
  {
    // US-12: the form, with an error and the preview of the condition
    title: '/scenarios/1 (rule form)',
    path: '/scenarios/1',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('listitem', { name: 'p95 ≤ baseline + 10 %' }),
    prepare: async (page) => {
      await page
        .getByRole('listitem', { name: 'p95 ≤ baseline + 10 %' })
        .getByRole('button', { name: 'Change' })
        .click()
      const dialog = page.getByRole('dialog', { name: 'Change the rule' })
      await dialog.getByRole('textbox', { name: /^Tolerance/ }).fill('1000.5')
      await dialog.getByRole('button', { name: 'Save the rule' }).click()
      await expect(dialog.getByText('The tolerance must be at most 1,000 % of the baseline.')).toBeVisible()
    },
  },
  {
    title: '/scenarios/1 (old version)',
    path: '/scenarios/1?version=1',
    signedIn: true,
    withScenarios: true,
    ready: (page) => page.getByText('You are viewing version 1. The latest is version 3.'),
  },
  {
    title: '/scenarios/1 (editing)',
    path: '/scenarios/1',
    signedIn: true,
    withScenarios: true,
    ready: (page) => page.getByRole('button', { name: 'Edit script' }),
    prepare: async (page) => {
      await page.getByRole('button', { name: 'Edit script' }).click()
      await expect(page.getByRole('button', { name: 'Save as version 4' })).toBeVisible()
    },
  },
  {
    title: '/runs (empty)',
    path: '/runs',
    signedIn: true,
    ready: (page) => page.getByRole('link', { name: 'Start your first run' }),
  },
  {
    title: '/runs (list)',
    path: '/runs',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('link', { name: 'Run #101' }),
  },
  {
    // US-18: days in the wrong order, named at the field
    title: '/runs (wrong dates)',
    path: '/runs?verdict=NO_BASELINE&from=2026-12-03&to=2026-12-01',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByText('Must not be before "From".'),
  },
  {
    title: '/runs/new',
    path: '/runs/new?scenario=1',
    signedIn: true,
    withScenarios: true,
    withWorkers: true,
    ready: (page) => page.getByText('1 free now'),
  },
  {
    title: '/runs/new (arrival rate)',
    path: '/runs/new?scenario=1',
    signedIn: true,
    withScenarios: true,
    withWorkers: true,
    ready: (page) => page.getByText('1 free now'),
    prepare: async (page) => {
      await page.getByText('Arrival rate').click()
      await expect(page.getByRole('textbox', { name: /^Iterations per second/ })).toBeVisible()
    },
  },
  {
    title: '/runs/100',
    path: '/runs/100',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByText('Segment', { exact: false }).first(),
  },
  {
    // US-09: the live tiles, filled by the first pushed second
    title: '/runs/100 (live)',
    path: '/runs/100',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('region', { name: 'Now' }),
  },
  {
    // Sprint item 7: the charts drawn and every second listed (table from 768 px, cards below)
    title: '/runs/100 (every second)',
    path: '/runs/100',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('button', { name: /^Show every second/ }),
    prepare: async (page) => {
      await expect(page.locator('.recharts-line').first()).toBeVisible()
      await page.getByRole('button', { name: /^Show every second/ }).click()
      await expect(page.getByLabel('Every second')).toBeVisible()
    },
  },
  {
    title: '/runs/101 (failed)',
    path: '/runs/101',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByLabel('Errors reported by k6'),
  },
  {
    title: '/runs/103 (script errors)',
    path: '/runs/103',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByText('The script threw errors', { exact: true }),
  },
  {
    // US-04: the confirmation, with its red buttons
    title: '/runs/100 (cancel dialog)',
    path: '/runs/100',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('button', { name: 'Cancel run' }),
    prepare: async (page) => {
      await page.getByRole('button', { name: 'Cancel run' }).click()
      await expect(page.getByRole('dialog', { name: 'Cancel run #100?' })).toBeVisible()
    },
  },
  {
    // US-11: the confirmation, with the baseline it replaces and the warning about the lost worker
    title: '/runs/103 (set as baseline)',
    path: '/runs/103',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('button', { name: 'Set as baseline' }),
    prepare: async (page) => {
      await page.getByRole('button', { name: 'Set as baseline' }).click()
      await expect(page.getByRole('dialog', { name: 'Make run #103 the baseline?' })).toBeVisible()
    },
  },
  {
    // US-13: the verdict with all five rules, the longest conditions and values (table from md, cards below)
    title: '/runs/105 (verdict)',
    path: '/runs/105',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    withRules: true,
    ready: (page) => page.getByText('3 of 5 rules were broken.', { exact: false }),
  },
  {
    // US-19: two warnings, long target and login, every direction (table from md, cards below)
    title: '/runs/compare',
    path: '/runs/compare?a=102&b=105',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('heading', { name: 'Differences' }),
    prepare: async (page) => {
      await expect(page.locator('.recharts-line').first()).toBeVisible()
    },
  },
  {
    // US-19: runs of two scenarios, refused with a long scenario name
    title: '/runs/compare (two scenarios)',
    path: '/runs/compare?a=101&b=105',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByText('These runs cannot be compared'),
  },
  {
    // US-19: two runs ticked in the history, the others locked
    title: '/scenarios/1 (runs chosen)',
    path: '/scenarios/1',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('checkbox', { name: 'Compare run #103' }),
    prepare: async (page) => {
      await page.getByRole('checkbox', { name: 'Compare run #103' }).check()
      await page.getByRole('checkbox', { name: 'Compare run #105' }).check()
      await expect(page.getByRole('link', { name: 'Compare', exact: true })).toBeVisible()
    },
  },
  {
    // US-20: the chart with partial, broken and differently set up runs, its legend and every value
    title: '/scenarios/1 (trend values)',
    path: '/scenarios/1?last=100',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('button', { name: /^Show the values/ }),
    prepare: async (page) => {
      await expect(page.locator('g[data-kind]').first()).toBeVisible()
      await page.getByRole('button', { name: /^Show the values/ }).click()
      await expect(
        page
          .getByRole('list', { name: /^p95 of every run/ })
          .getByRole('link')
          .first(),
      ).toBeVisible()
      // The list unfolds
      await page.waitForTimeout(400)
    },
  },
  {
    title: '/runs/102 (cancelled)',
    path: '/runs/102',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByText('Not every worker confirmed that k6 stopped'),
  },
  {
    // US-07: the Reassigned badge, the explanation and the segment's earlier worker
    title: '/runs/103 (reassigned)',
    path: '/runs/103',
    signedIn: true,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByText('A worker was replaced during this run'),
  },
  {
    // US-21: the host of the URL is not a verified target, with the link to the Targets page
    title: '/runs/new (host not verified)',
    path: '/runs/new?scenario=1',
    signedIn: true,
    withScenarios: true,
    withWorkers: true,
    ready: (page) => page.getByText('1 free now'),
    prepare: async (page) => {
      await page
        .getByRole('textbox', { name: /^Target URL/ })
        .fill('https://a-rather-long-host-name.that-nobody-verified.example.com/api')
      await expect(page.getByRole('link', { name: 'Add it on the Targets page' })).toBeVisible()
    },
  },
  {
    title: '/targets (empty)',
    path: '/targets',
    signedIn: true,
    targets: [],
    ready: (page) => page.getByText('No targets yet'),
  },
  {
    title: '/targets (list)',
    path: '/targets',
    signedIn: true,
    targets: TARGETS,
    ready: (page) => page.getByRole('listitem', { name: 'shop.example.com' }),
  },
  {
    title: '/targets (delete confirmation)',
    path: '/targets',
    signedIn: true,
    targets: TARGETS,
    withScenarios: true,
    withRuns: true,
    ready: (page) => page.getByRole('listitem', { name: 'demo-target' }),
    prepare: async (page) => {
      await page.getByRole('listitem', { name: 'demo-target' }).getByRole('button', { name: 'Delete' }).click()
      await expect(page.getByRole('button', { name: 'Delete target' })).toBeVisible()
      // DEF-14: the tests that the deletion cancels
      await expect(page.getByRole('list', { name: 'Tests that are cancelled' })).toBeVisible()
    },
  },
  {
    title: '/tokens (empty)',
    path: '/tokens',
    signedIn: true,
    ready: (page) => page.getByText('No API tokens yet'),
  },
  {
    title: '/tokens (list, long names)',
    path: '/tokens',
    signedIn: true,
    tokens: TOKENS,
    ready: (page) => page.getByRole('listitem', { name: 'nightly smoke' }),
  },
  {
    title: '/tokens (new token shown once)',
    path: '/tokens',
    signedIn: true,
    tokens: TOKENS,
    ready: (page) => page.getByRole('listitem', { name: 'nightly smoke' }),
    prepare: async (page) => {
      await page.getByRole('textbox', { name: /^Name/ }).fill(LONG_TOKEN_NAME.slice(0, 100))
      await page.getByRole('button', { name: 'Create token' }).click()
      await expect(page.getByTestId('new-token')).toBeVisible()
    },
  },
  {
    title: '/tokens (revoke confirmation)',
    path: '/tokens',
    signedIn: true,
    tokens: TOKENS,
    ready: (page) => page.getByRole('listitem', { name: 'nightly smoke' }),
    prepare: async (page) => {
      await page.getByRole('listitem', { name: 'nightly smoke' }).getByRole('button', { name: 'Revoke' }).click()
      await expect(page.getByRole('button', { name: 'Revoke token' })).toBeVisible()
    },
  },
  {
    title: '/settings',
    path: '/settings',
    signedIn: true,
    ready: (page) => page.getByRole('textbox', { name: /^Max requests per second/ }),
  },
  {
    title: '/audit (empty)',
    path: '/audit',
    signedIn: true,
    ready: (page) => page.getByText('No entries yet'),
  },
  {
    title: '/audit (list)',
    path: '/audit',
    signedIn: true,
    withAudit: true,
    ready: (page) => page.getByText('5 entries'),
  },
  {
    title: '/live',
    path: '/live',
    signedIn: true,
    withScenarios: true,
    withWorkers: true,
    withRuns: true,
    ready: (page) => page.getByRole('heading', { name: 'Last minute' }),
  },
  {
    title: '/live (stream lost)',
    path: '/live',
    signedIn: true,
    withScenarios: true,
    withWorkers: true,
    withRuns: true,
    ready: (page) => page.getByRole('heading', { name: 'Last minute' }),
    prepare: async (page) => {
      await page.evaluate(() => (window as unknown as { __ltpLive: { fail: () => void } }).__ltpLive.fail())
      await expect(page.getByRole('alert')).toBeVisible()
    },
  },
  {
    title: '/workers (empty)',
    path: '/workers',
    signedIn: true,
    ready: (page) => page.getByText('No workers yet'),
  },
  {
    title: '/workers (list)',
    path: '/workers',
    signedIn: true,
    withWorkers: true,
    ready: (page) => page.getByText('worker-4'),
  },
]

async function open(page: Page, baseURL: string | undefined, pageCase: PageCase) {
  const {
    path,
    signedIn,
    withScenarios,
    withWorkers,
    withRuns,
    withAudit,
    withRules,
    targets,
    tokens,
    ready,
    prepare,
  } = pageCase
  await fakeApi(page, baseURL!, {
    signedIn,
    scenarios: withScenarios ? SCENARIOS : [],
    workers: withWorkers ? WORKERS : [],
    runs: withRuns ? RUNS : [],
    baselines: withRuns ? BASELINES : [],
    audit: withAudit ? AUDIT : [],
    rules: withRules ? RULES : [],
    ...(targets && { targets }),
    ...(tokens && { tokens }),
  })
  await page.goto(path)
  await expect(ready(page)).toBeVisible()
  await prepare?.(page)
}

/** WCAG 2.5.5 and the Adaptive UI review: 44 × 44 CSS px for every control on a touch or narrow screen. */
const MIN_TARGET_PX = 44

/** Where the app makes its controls touch-sized (styles/touch.module.css). */
const TOUCH_LAYOUT = '(pointer: coarse), (max-width: 47.99em)'

// The large-text project: Chrome's default font size raised, as a user does in the browser or system
// settings. Unlike a font size set on the page, this also moves the `em` breakpoints of the layout.
test.beforeEach(async ({ page }, testInfo) => {
  const defaultFontSize = testInfo.project.metadata.defaultFontSize as number | undefined
  if (defaultFontSize) {
    const cdp = await page.context().newCDPSession(page)
    await cdp.send('Page.setFontSizes', { fontSizes: { standard: defaultFontSize, fixed: defaultFontSize - 3 } })
  }
})

for (const pageCase of PAGES) {
  test.describe(pageCase.title, () => {
    test('has no horizontal scrolling', async ({ page, baseURL }) => {
      await open(page, baseURL, pageCase)
      const overflow = await page.evaluate(
        () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
      )
      expect(overflow).toBeLessThanOrEqual(0)
    })

    // axe reports text in exactly its background's color as "cannot tell", not as a violation
    test('shows the text of every badge', async ({ page, baseURL }) => {
      await open(page, baseURL, pageCase)
      const hidden = await page
        .locator('.mantine-Badge-root')
        .evaluateAll((badges) =>
          badges
            .filter((badge) => getComputedStyle(badge).color === getComputedStyle(badge).backgroundColor)
            .map((badge) => badge.textContent),
        )
      expect(hidden).toEqual([])
      // DEF-10: a long neighbour (e.g. a target URL) squeezed a column until its badge read "CANCE..." or "v"
      const cut = await page
        .locator('.mantine-Badge-label')
        .evaluateAll((labels) =>
          labels.filter((label) => label.scrollWidth > label.clientWidth).map((label) => label.textContent),
        )
      expect(cut).toEqual([])
    })

    test('has touch targets of at least 44 × 44 px', async ({ page, baseURL }) => {
      await open(page, baseURL, pageCase)
      const root = await page.evaluate(() => parseFloat(getComputedStyle(document.documentElement).fontSize))
      test.skip(!(await page.evaluate((query) => matchMedia(query).matches, TOUCH_LAYOUT)), 'mouse on a wide screen')
      // 44 px at the default 16 px text size; more when the user chose larger text
      const minimum = (MIN_TARGET_PX * root) / 16
      const small = await page.evaluate((min) => {
        const controls = document.querySelectorAll<HTMLElement>(
          'button, a[href], input:not([type="hidden"]), select, textarea, [role="button"], [role="tab"], [role="checkbox"], [role="radio"], [role="switch"]',
        )
        const tooSmall: string[] = []
        for (const control of Array.from(controls)) {
          const style = getComputedStyle(control)
          let box = control.getBoundingClientRect()
          if (box.width === 0 || box.height === 0 || style.visibility === 'hidden') continue
          // WCAG exception: a link inside a sentence; its size is set by the line of text
          const parentText = control.parentElement?.textContent?.trim() ?? ''
          if (control.tagName === 'A' && style.display === 'inline' && parentText !== control.textContent?.trim()) {
            continue
          }
          // A password field's input sits in a framed box with the eye button; the box is what a finger hits
          const frame = control.closest('.mantine-PasswordInput-input')
          if (frame) box = frame.getBoundingClientRect()
          // A checkbox or radio is pressed through its label as well: the label is the target
          const label =
            control.closest('label') ?? (control.id ? document.querySelector(`label[for="${control.id}"]`) : null)
          if (label && control.matches('input[type="checkbox"], input[type="radio"]')) {
            box = label.getBoundingClientRect()
          }
          // Rounding: 43.99 px is 44 px
          if (box.width < min - 0.5 || box.height < min - 0.5) {
            const name =
              control.getAttribute('aria-label') ||
              control.textContent?.trim().slice(0, 40) ||
              `.${Array.from(control.classList).find((name) => name.startsWith('mantine-') || name.startsWith('cm-')) ?? control.className}`
            tooSmall.push(
              `${control.tagName.toLowerCase()} "${name}" ${Math.round(box.width)}×${Math.round(box.height)}`,
            )
          }
        }
        return tooSmall
      }, minimum)
      expect(small).toEqual([])
    })

    // Found in the Sprint 4 exit demo: the baseline link in the verdict's sentence had the 44 px style of links
    // that stand on their own, so below 768 px it broke the line ("run #1 , under the rules")
    test('keeps every link inside a sentence on its line', async ({ page, baseURL }) => {
      await open(page, baseURL, pageCase)
      const notInline = await page.locator('p a[href]').evaluateAll((links) =>
        links
          .filter((link) => link.parentElement?.textContent?.trim() !== link.textContent?.trim())
          .filter((link) => getComputedStyle(link).display !== 'inline')
          .map((link) => `"${link.textContent?.trim()}" is ${getComputedStyle(link).display}`),
      )
      expect(notInline).toEqual([])
    })

    test('keeps the main navigation reachable', async ({ page, baseURL }) => {
      test.skip(!pageCase.signedIn, 'the login page has no navigation')
      await open(page, baseURL, pageCase)
      const navigation = page.getByRole('navigation', { name: 'Main navigation' })
      const burger = page.getByRole('button', { name: 'Toggle navigation' })
      if (await burger.isVisible()) {
        // A dialog (cancel, delete) covers the page on purpose; it is closed first, as a user would
        if (await page.getByRole('dialog').isVisible()) await page.keyboard.press('Escape')
        await burger.click()
      }
      await expect(navigation.getByRole('link', { name: 'Runs' })).toBeInViewport()
    })

    test('has no WCAG 2 AA violations', async ({ page, baseURL }) => {
      await open(page, baseURL, pageCase)
      const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa']).analyze()
      expect(results.violations).toEqual([])
    })
  })
}
