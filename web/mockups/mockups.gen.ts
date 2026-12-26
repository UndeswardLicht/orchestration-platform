import { test, type Browser, type Page } from '@playwright/test'
import { execSync } from 'node:child_process'
import { mkdirSync, writeFileSync } from 'node:fs'
import { dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import {
  fakeApi,
  fakeWorker,
  SAMPLE_SCENARIO_SCRIPT,
  type FakeAuditEntry,
  type FakeRunInput,
  type FakeTarget,
  type FakeToken,
} from '../e2e/fakeApi.ts'

/**
 * Builds the Adaptive UI mockups (adaptive-ui/mockups/ltp-adaptive-ui-mockups.pdf) from the real app: every
 * screen at phone, tablet and desktop size, the states a user meets, landscape, the dark theme and the
 * component library, each page labelled. The app runs on Vite's dev server against the e2e fake API, so the
 * PDF always shows the current UI. Run: `npm run mockups`.
 */

const OUTPUT = resolve(dirname(fileURLToPath(import.meta.url)), '../../adaptive-ui/mockups/ltp-adaptive-ui-mockups.pdf')

interface Device {
  label: string
  width: number
  height: number
  touch: boolean
  /** Longer pages are cut after this many viewport heights; the caption says so. */
  maxScreens: number
}

const PHONE: Device = { label: 'Phone', width: 360, height: 740, touch: true, maxScreens: 2.2 }
const TABLET: Device = { label: 'Tablet', width: 768, height: 1024, touch: true, maxScreens: 1.6 }
const DESKTOP: Device = { label: 'Desktop', width: 1280, height: 800, touch: false, maxScreens: 1.6 }
const PHONE_LANDSCAPE: Device = { label: 'Phone, landscape', width: 844, height: 390, touch: true, maxScreens: 2.5 }
const TABLET_LANDSCAPE: Device = { label: 'Tablet, landscape', width: 1024, height: 768, touch: true, maxScreens: 1.6 }
const ALL = [PHONE, TABLET, DESKTOP]

const SCENARIOS = [
  {
    name: 'Checkout API',
    description: 'Browse the catalogue, add three items to the cart and pay by card.',
    scripts: [
      SAMPLE_SCENARIO_SCRIPT,
      SAMPLE_SCENARIO_SCRIPT.replace("'/'", "'/cart'"),
      SAMPLE_SCENARIO_SCRIPT.replace("'/'", "'/pay'"),
    ],
  },
  { name: 'Search', description: 'Full-text search with filters.', scripts: [SAMPLE_SCENARIO_SCRIPT] },
  { name: 'Sign in and profile', scripts: [SAMPLE_SCENARIO_SCRIPT, SAMPLE_SCENARIO_SCRIPT.replace("'/'", "'/me'")] },
]

const WORKERS = [
  fakeWorker(1, 'worker-1', 'BUSY'),
  fakeWorker(2, 'worker-2', 'BUSY'),
  fakeWorker(3, 'worker-3', 'ONLINE'),
  fakeWorker(4, 'worker-4', 'LOST', 125),
]

/**
 * Run ids start at 100: #100 running, #101 completed, #102 failed, #103 cancelled; #104 (version 2) is the
 * baseline of the first scenario (US-11), #105 a completed run of its latest version, #106 one that broke the
 * p95 rule against that baseline (US-13).
 */
const RUNS: FakeRunInput[] = [
  { scenarioId: 1, status: 'RUNNING', profile: { type: 'constant-vus', vus: 400 }, workers: 2, durationSec: 600 },
  { scenarioId: 2, status: 'COMPLETED', profile: { type: 'constant-vus', vus: 100 }, workers: 2, durationSec: 120 },
  {
    scenarioId: 3,
    status: 'FAILED',
    profile: { type: 'constant-arrival-rate', rate: 400, preAllocatedVus: 50, maxVus: 100 },
    workers: 2,
    durationSec: 90,
    failureReason: "k6 on worker 'worker-2' (segment 2 of 2) ended with exit code 107: the script threw an error",
    k6Errors: 'ReferenceError: settings is not defined\n  at script.js:4:18(11)',
  },
  {
    scenarioId: 1,
    status: 'CANCELLED',
    profile: { type: 'constant-vus', vus: 40 },
    workers: 1,
    durationSec: 300,
    cancelledBy: 'dana',
  },
  {
    scenarioId: 1,
    status: 'COMPLETED',
    profile: { type: 'constant-vus', vus: 400 },
    workers: 2,
    durationSec: 600,
    version: 2,
  },
  { scenarioId: 1, status: 'COMPLETED', profile: { type: 'constant-vus', vus: 400 }, workers: 2, durationSec: 600 },
  {
    scenarioId: 1,
    status: 'COMPLETED',
    profile: { type: 'constant-vus', vus: 400 },
    workers: 2,
    durationSec: 600,
    results: { p95: 90, errorRate: 0.004 },
  },
]

/** S21: a run a day of scenario 1, a little slower each time; one with more load, one cancelled. */
const TREND_RUNS: FakeRunInput[] = [78, 79, 77, 80, 81, 118, 82, 84, 52, 85, 86, 88, 89, 93].map((p95, day) => ({
  scenarioId: 1,
  status: day === 8 ? 'CANCELLED' : 'COMPLETED',
  profile: { type: 'constant-vus', vus: day === 5 ? 800 : 400 },
  workers: day === 5 ? 4 : 2,
  durationSec: 600,
  createdAt: new Date(Date.UTC(2026, 10, 20 + day, 9)).toISOString(),
  results: { p95 },
}))

const TARGETS: FakeTarget[] = [
  { host: 'demo-target', status: 'VERIFIED' },
  { host: 'shop.example.com', status: 'VERIFIED' },
  { host: 'api.example.com', status: 'PENDING' },
  {
    host: 'staging.example.com',
    status: 'FAILED',
    lastError: 'DNS: no TXT record at _ltp-challenge.staging.example.com',
  },
]

const AUDIT: FakeAuditEntry[] = [
  {
    id: 4,
    at: '2026-12-03T10:15:30Z',
    action: 'run.started',
    actorKind: 'USER',
    actor: 'dana',
    ip: '203.0.113.7',
    details: { run: 100, scenario: 1, version: 3, host: 'demo-target', workers: 2 },
  },
  {
    id: 3,
    at: '2026-12-03T10:14:00Z',
    action: 'run.refused',
    actorKind: 'USER',
    actor: 'dana',
    ip: '203.0.113.7',
    details: { reason: 'host_unknown', host: 'staging.example.com' },
  },
  {
    id: 2,
    at: '2026-12-03T10:13:00Z',
    action: 'auth.sign_in_failed',
    actorKind: 'ANONYMOUS',
    actor: 'omar',
    ip: '203.0.113.9',
    details: { reason: 'bad_credentials' },
  },
  {
    id: 1,
    at: '2026-12-03T09:00:00Z',
    action: 'limits.changed',
    actorKind: 'USER',
    actor: 'admin',
    ip: '203.0.113.2',
    details: { maxRps: '1000->2000' },
  },
]

const TOKENS: FakeToken[] = [
  { name: 'old laptop script', status: 'REVOKED', expiresAt: null },
  { name: 'GitHub Actions: checkout-service', lastUsedAt: '2026-12-03T15:00:00Z' },
  { name: 'nightly smoke', expiresAt: null },
]

const FULL = {
  signedIn: true,
  scenarios: SCENARIOS,
  workers: WORKERS,
  runs: RUNS,
  audit: AUDIT,
  targets: TARGETS,
  tokens: TOKENS,
  baselines: [104],
}

interface Screen {
  id: string
  title: string
  description: string
  path: string
  api?: Parameters<typeof fakeApi>[2]
  devices?: Device[]
  dark?: boolean
  /** Waits until the page shows what the mockup is about. */
  ready: (page: Page) => Promise<unknown>
  /** Changes the page after it is ready (opens a dialog, fills a form...). */
  prepare?: (page: Page) => Promise<unknown>
  /** The section a long page is shown from; without it, from the top. */
  from?: (page: Page) => ReturnType<Page['locator']>
}

interface Group {
  title: string
  intro: string
  screens: Screen[]
}

const visible = (locator: ReturnType<Page['locator']>) => locator.first().waitFor({ state: 'visible' })

const runLive = (page: Page) => visible(page.locator('.recharts-line'))

const GROUPS: Group[] = [
  {
    title: 'Screens',
    intro: 'Every page of the app with typical data, signed in as an administrator (who sees every page).',
    screens: [
      {
        id: 'S01',
        title: 'Sign in',
        description: 'The only page without a session. After signing in, the user returns to the page they asked for.',
        path: '/login',
        api: { signedIn: false },
        ready: (page) => visible(page.getByRole('button', { name: 'Sign in' })),
      },
      {
        id: 'S02',
        title: 'Scenarios',
        description: 'All k6 scenarios with their latest version. Table from 768 px, cards on phones.',
        path: '/scenarios',
        api: FULL,
        ready: (page) => visible(page.getByRole('link', { name: 'Search' })),
      },
      {
        id: 'S03',
        title: 'Scenario: details and versions',
        description:
          'Versions are never changed; the version list sits beside the script from 768 px, a drop-down above it below. Below the script, the baselines (US-11) and the threshold rules (US-12).',
        path: '/scenarios/1',
        api: FULL,
        ready: (page) => visible(page.getByRole('button', { name: 'Edit script' })),
      },
      {
        id: 'S04',
        title: 'Scenario: editing a new version',
        description: 'The code editor with Save as version 4. Leaving with unsaved changes asks first.',
        path: '/scenarios/1',
        api: FULL,
        ready: (page) => visible(page.getByRole('button', { name: 'Edit script' })),
        prepare: async (page) => {
          await page.getByRole('button', { name: 'Edit script' }).click()
          await visible(page.getByRole('button', { name: 'Save as version 4' }))
        },
      },
      {
        id: 'S05',
        title: 'New scenario',
        description: 'Name, description and the script: typed, from the sample, or uploaded as a .js file.',
        path: '/scenarios/new',
        api: FULL,
        ready: (page) => visible(page.getByRole('button', { name: 'Create scenario' })),
      },
      {
        id: 'S06',
        title: 'Runs',
        description: 'Every run, newest first, with a status filter and pages. Table from 992 px, cards below.',
        path: '/runs',
        api: FULL,
        ready: (page) => visible(page.getByRole('link', { name: 'Run #101' })),
      },
      {
        id: 'S07',
        title: 'Start a run',
        description:
          'Scenario, target, load profile, duration and workers; shows free workers and each worker’s share.',
        path: '/runs/new?scenario=1',
        api: FULL,
        ready: (page) => visible(page.getByText(/free now/)),
      },
      {
        id: 'S08',
        title: 'Run: live',
        description:
          'A running run: status, live tiles, response times per second with the baseline’s p95 as a dashed line, and each worker’s segment.',
        path: '/runs/100',
        api: FULL,
        ready: runLive,
      },
      {
        id: 'S09',
        title: 'Run: results',
        description:
          'A completed run with its final percentiles, merged from every worker’s t-digest. Its scenario has no baseline, so the verdict says why the run was not compared and how to set one (US-13).',
        path: '/runs/101',
        api: FULL,
        ready: (page) => visible(page.getByRole('region', { name: 'Results' })),
      },
      {
        id: 'S10',
        title: 'Live overview',
        description: 'Every active run and the cluster’s throughput of the last minute, pushed by the server.',
        path: '/live',
        api: FULL,
        ready: (page) => visible(page.getByRole('heading', { name: 'Last minute' })),
      },
      {
        id: 'S11',
        title: 'Targets',
        description: 'Hosts that may be load-tested, and how to prove ownership of a new one (DNS record or file).',
        path: '/targets',
        api: FULL,
        ready: (page) => visible(page.getByRole('listitem', { name: 'shop.example.com' })),
      },
      {
        id: 'S12',
        title: 'Workers',
        description: 'Every worker with its status, last heartbeat and resources, and the free capacity.',
        path: '/workers',
        api: FULL,
        ready: (page) => visible(page.getByText('worker-4')),
      },
      {
        id: 'S13',
        title: 'Settings',
        description: 'Run limits; administrators change them, other roles read them.',
        path: '/settings',
        api: FULL,
        ready: (page) => visible(page.getByRole('textbox', { name: /^Max requests per second/ })),
      },
      {
        id: 'S14',
        title: 'Audit log',
        description: 'Who did what and when, filtered by action, user and dates. Administrators only.',
        path: '/audit',
        api: FULL,
        ready: (page) => visible(page.getByText(/4 entries/)),
      },
      {
        id: 'S15',
        title: 'API tokens',
        description:
          'Tokens for CI pipelines: a new one is shown once with a copy button; the list shows only prefixes. Developers and admins.',
        path: '/tokens',
        api: FULL,
        ready: (page) => visible(page.getByRole('listitem', { name: 'nightly smoke' })),
        prepare: async (page) => {
          await page.getByRole('textbox', { name: /^Name/ }).fill('GitLab CI: search-service')
          await page.getByRole('button', { name: 'Create token' }).click()
          await visible(page.getByTestId('new-token'))
        },
      },
      {
        id: 'S16',
        title: 'Run: set as baseline',
        description:
          'A completed run becomes the scenario’s baseline after asking; the warning says that the baseline ran another script version. Developers and admins.',
        path: '/runs/105',
        api: FULL,
        ready: (page) => visible(page.getByRole('button', { name: 'Set as baseline' })),
        prepare: async (page) => {
          await page.getByRole('button', { name: 'Set as baseline' }).click()
          await visible(page.getByRole('dialog'))
          await page.waitForTimeout(400)
        },
      },
      {
        id: 'S17',
        title: 'Scenario: add a threshold rule',
        description:
          'How far a run may be from the baseline: metric, direction, tolerance in percent or absolute (the error rate in percentage points), with the condition as it will be checked. The first baseline brings p95 and error-rate rules. Developers and admins.',
        path: '/scenarios/1',
        api: FULL,
        ready: (page) => visible(page.getByRole('listitem', { name: 'p95 ≤ baseline + 10 %' })),
        prepare: async (page) => {
          await page.getByRole('button', { name: 'Add rule' }).click()
          const dialog = page.getByRole('dialog', { name: 'Add a rule' })
          await dialog.getByRole('combobox', { name: /^Metric/ }).click()
          await page.getByRole('option', { name: 'Requests per second' }).click()
          await dialog.getByRole('textbox', { name: /^Tolerance/ }).fill('5')
          await visible(dialog.getByText('rps ≥ baseline - 5 %'))
          await page.waitForTimeout(400)
        },
      },
      {
        id: 'S18',
        title: 'Run: verdict',
        description:
          'An ended run compared with its scenario’s baseline by the threshold rules (US-13): the verdict in the header and the run list, and each rule with the baseline value, the actual value, the limit, the difference and its status. A table from 992 px, a card per rule below. Computed once, about a second after the end.',
        path: '/runs/106',
        api: FULL,
        ready: (page) => visible(page.getByText('1 of 2 rules was broken.', { exact: false })),
      },
      {
        id: 'S19',
        title: 'Scenario: run history',
        description:
          'The runs of a scenario, whichever version they ran, filtered by status, verdict and dates (US-18); the filters are kept in the address. The runs page has the same list for all scenarios. A table from 992 px, a card per run below; new runs and verdicts appear by themselves.',
        path: '/scenarios/1?status=COMPLETED',
        api: FULL,
        ready: (page) =>
          visible(page.getByRole('region', { name: 'Run history' }).getByRole('link', { name: 'Run #106' })),
        from: (page) => page.getByRole('region', { name: 'Run history' }),
      },
      {
        id: 'S20',
        title: 'Compare two runs',
        description:
          'Two runs of one scenario (US-19), ticked in its run history or opened from a run’s page against the baseline: each metric with both values, the difference in percent and whether it is better or worse, reasons why the runs may not be comparable, and the p95 of both over time. A table from 992 px, a card per metric below.',
        path: '/runs/compare?a=104&b=106',
        api: FULL,
        ready: async (page) => {
          await visible(page.getByRole('heading', { name: 'Differences' }))
          await visible(page.locator('.recharts-line').first())
        },
      },
      {
        id: 'S21',
        title: 'Scenario: p95 trend',
        description:
          'The p95 of a scenario’s last runs with the baseline as a dashed line (US-20), so that slow degradation shows before a run fails. Each verdict has its own shape; a hollow point ran with another load, duration, number of workers or target, a square one did not complete. The same values as a list below. New runs appear by themselves.',
        path: '/scenarios/1',
        api: { ...FULL, runs: TREND_RUNS, baselines: [100] },
        ready: async (page) => {
          await visible(page.getByText('Newest run #113', { exact: false }))
          await visible(page.locator('g[data-kind]').first())
        },
        from: (page) => page.getByRole('region', { name: 'p95 trend' }),
      },
      {
        id: 'S22',
        title: 'Run: why it failed',
        description:
          'A failed run says why in words and shows what k6 reported, with the script line (T-15). A run that k6 ended normally although its script threw errors gets the same lines in an orange note, because its results may be useless.',
        path: '/runs/102',
        api: FULL,
        ready: (page) => visible(page.getByLabel('Errors reported by k6')),
      },
    ],
  },
  {
    title: 'States',
    intro: 'What the user sees while data loads, when there is none, when something fails, and in dialogs.',
    screens: [
      {
        id: 'T01',
        title: 'Navigation menu open',
        description: 'Below 768 px the navigation sits behind the burger button in the header, always one tap away.',
        path: '/runs',
        api: FULL,
        devices: [PHONE],
        ready: (page) => visible(page.getByRole('link', { name: 'Run #101' })),
        prepare: async (page) => {
          await page.getByRole('button', { name: 'Toggle navigation' }).click()
          await visible(page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'Runs' }))
          await page.waitForTimeout(400)
        },
      },
      {
        id: 'T02',
        title: 'Loading',
        description: 'A loader in place of the data while the page waits for the server.',
        path: '/runs',
        api: FULL,
        ready: async (page) => visible(page.locator('.mantine-Loader-root')),
      },
      {
        id: 'T03',
        title: 'Empty',
        description: 'No data yet: a short explanation and the next step.',
        path: '/runs',
        api: { signedIn: true },
        ready: (page) => visible(page.getByRole('link', { name: 'Start your first run' })),
      },
      {
        id: 'T04',
        title: 'Form errors',
        description: 'Wrong values are named at the field, before anything is sent.',
        path: '/runs/new?scenario=1',
        api: FULL,
        ready: (page) => visible(page.getByText(/free now/)),
        prepare: async (page) => {
          await page.getByRole('textbox', { name: /^Workers/ }).fill('9')
          await page.getByRole('textbox', { name: /^Virtual users/ }).fill('0')
          await page.getByRole('button', { name: 'Start run' }).click()
          await visible(page.locator('.mantine-InputWrapper-error'))
        },
      },
      {
        id: 'T05',
        title: 'Server error',
        description: 'A toast with the reference to report; the page keeps its own message.',
        path: '/workers',
        api: FULL,
        ready: (page) => visible(page.getByText('Server error')),
      },
      {
        id: 'T06',
        title: 'Confirmation dialog',
        description: 'Cancelling a run asks first; the destructive button is red.',
        path: '/runs/100',
        api: FULL,
        ready: (page) => visible(page.getByRole('button', { name: 'Cancel run' })),
        prepare: async (page) => {
          await page.getByRole('button', { name: 'Cancel run' }).click()
          await visible(page.getByRole('dialog'))
          await page.waitForTimeout(400)
        },
      },
      {
        id: 'T07',
        title: 'Page not found',
        description: 'An unknown address, inside the app: the navigation stays.',
        path: '/no/such/page',
        api: FULL,
        ready: (page) => visible(page.getByRole('heading', { name: 'Page not found' })),
      },
      {
        id: 'T08',
        title: 'Delete a target',
        description: 'The confirmation names the tests that are loading the host, because deleting it cancels them.',
        path: '/targets',
        api: FULL,
        ready: (page) => visible(page.getByRole('listitem', { name: 'demo-target' })),
        prepare: async (page) => {
          const target = page.getByRole('listitem', { name: 'demo-target' })
          await target.getByRole('button', { name: 'Delete' }).click()
          await visible(target.getByRole('list', { name: 'Tests that are cancelled' }))
        },
        from: (page) => page.getByRole('listitem', { name: 'demo-target' }),
      },
    ],
  },
  {
    title: 'Orientation',
    intro: 'The same screens on a phone and a tablet held sideways: the layout follows the width, not the device.',
    screens: [
      {
        id: 'O01',
        title: 'Runs, landscape',
        description:
          'At 844 px the phone gets the side navigation of a tablet; runs stay cards until 992 px, a table on the tablet.',
        path: '/runs',
        api: FULL,
        devices: [PHONE_LANDSCAPE, TABLET_LANDSCAPE],
        ready: (page) => visible(page.getByRole('link', { name: 'Run #101' })),
      },
      {
        id: 'O02',
        title: 'Run: live, landscape',
        description: 'Charts take the full width; the page scrolls, nothing overlaps.',
        path: '/runs/100',
        api: FULL,
        devices: [PHONE_LANDSCAPE, TABLET_LANDSCAPE],
        ready: runLive,
      },
      {
        id: 'O03',
        title: 'Start a run, landscape',
        description: 'Form fields side by side where they fit.',
        path: '/runs/new?scenario=1',
        api: FULL,
        devices: [PHONE_LANDSCAPE, TABLET_LANDSCAPE],
        ready: (page) => visible(page.getByText(/free now/)),
      },
    ],
  },
  {
    title: 'Dark theme',
    intro: 'The app follows the system’s light or dark setting; the same palette in dark shades, still 4.5:1.',
    screens: [
      {
        id: 'D01',
        title: 'Run: live, dark',
        description: 'Charts, badges and tiles in the dark theme.',
        path: '/runs/100',
        api: FULL,
        dark: true,
        ready: runLive,
      },
      {
        id: 'D02',
        title: 'Scenario, dark',
        description:
          'Badges, buttons and texts in the dark palette; the code editor stays light, as its dark colours fall below 4.5:1.',
        path: '/scenarios/1',
        api: FULL,
        dark: true,
        ready: (page) => visible(page.getByRole('button', { name: 'Edit script' })),
      },
    ],
  },
]

/** The sections of the component library page (src/mockups/ComponentSheet.tsx). */
const LIBRARY_SECTIONS = ['colours', 'typography', 'buttons', 'inputs', 'badges', 'feedback', 'navigation', 'data']

interface Shot {
  device: Device
  data: string
  width: number
  /** Where on the page the picture starts, in px. */
  top: number
  height: number
  pageHeight: number
}

async function openPage(browser: Browser, baseURL: string, device: Device, dark: boolean) {
  const context = await browser.newContext({
    baseURL,
    viewport: { width: device.width, height: device.height },
    hasTouch: device.touch,
    isMobile: device.touch,
    colorScheme: dark ? 'dark' : 'light',
    reducedMotion: 'reduce',
  })
  return context.newPage()
}

async function capture(browser: Browser, baseURL: string, screen: Screen, device: Device): Promise<Shot> {
  const page = await openPage(browser, baseURL, device, screen.dark ?? false)
  await fakeApi(page, baseURL, screen.api ?? { signedIn: true })
  // State screens: the API answers late or fails
  if (screen.id === 'T02') await page.route('**/api/v1/runs?**', () => undefined)
  if (screen.id === 'T05') {
    await page.route('**/api/v1/workers', (route) =>
      route.fulfill({
        status: 500,
        contentType: 'application/problem+json',
        json: { status: 500, detail: 'Something went wrong on the server.', correlationId: '4f6c1b2e-0d1a-4c9e' },
      }),
    )
  }
  await page.goto(screen.path)
  await screen.ready(page)
  await screen.prepare?.(page)
  // Charts and transitions settle; a fixed header is drawn where the page was scrolled to, so back to the top
  await page.evaluate(() => window.scrollTo(0, 0))
  await page.waitForTimeout(800)
  const pageHeight = await page.evaluate(() => document.documentElement.scrollHeight)
  const section = await screen.from?.(page).boundingBox()
  const top = section ? Math.max(0, Math.floor(section.y) - 16) : 0
  const height = Math.min(pageHeight - top, Math.round(device.height * device.maxScreens))
  const buffer = await page.screenshot({
    type: 'jpeg',
    quality: 85,
    fullPage: true,
    clip: { x: 0, y: top, width: device.width, height },
  })
  await page.context().close()
  const shown = screen.dark ? { ...device, label: `${device.label}, dark theme` } : device
  return { device: shown, data: buffer.toString('base64'), width: device.width, top, height, pageHeight }
}

/** Forces hover, focus and pressed looks on the library's specimens marked `data-force`. */
async function forceStates(page: Page) {
  const cdp = await page.context().newCDPSession(page)
  await cdp.send('DOM.enable')
  await cdp.send('CSS.enable')
  const { root } = await cdp.send('DOM.getDocument', { depth: -1 })
  const { nodeIds } = await cdp.send('DOM.querySelectorAll', { nodeId: root.nodeId, selector: '[data-force]' })
  for (const nodeId of nodeIds) {
    const { attributes } = await cdp.send('DOM.getAttributes', { nodeId })
    const forced = attributes[attributes.indexOf('data-force') + 1]!.split(' ')
    await cdp.send('CSS.forcePseudoState', { nodeId, forcedPseudoClasses: forced })
  }
}

async function captureLibrary(browser: Browser, baseURL: string, device: Device, dark: boolean) {
  const page = await openPage(browser, baseURL, device, dark)
  await page.goto(`/mockups/components.html${dark ? '?scheme=dark' : ''}`)
  await visible(page.locator('[data-section="data"]'))
  await forceStates(page)
  await page.waitForTimeout(300)
  const shots = new Map<string, Shot>()
  for (const section of LIBRARY_SECTIONS) {
    const element = page.locator(`[data-section="${section}"]`)
    const box = (await element.boundingBox())!
    const buffer = await element.screenshot({ type: 'jpeg', quality: 90 })
    shots.set(section, {
      device: dark ? { ...device, label: `${device.label}, dark theme` } : device,
      data: buffer.toString('base64'),
      width: Math.round(box.width),
      top: 0,
      height: Math.round(box.height),
      pageHeight: Math.round(box.height),
    })
  }
  await page.context().close()
  return shots
}

// ---------------------------------------------------------------------------------------------- PDF

/** A3 landscape, 12 mm margins: the area left for one row of screenshots under the page's heading. */
const ROW_WIDTH_MM = 396
const ROW_HEIGHT_MM = 230
const GAP_MM = 8

const escape = (text: string) =>
  text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;')

function caption(shot: Shot) {
  const size = `${shot.device.width} × ${shot.device.height} px${shot.device.touch ? ', touch' : ', mouse'}`
  const shown = shot.top ? `${shot.top} to ${shot.top + shot.height}` : `top ${shot.height}`
  const cut = shot.height < shot.pageHeight ? ` · ${shown} of ${shot.pageHeight} px shown` : ''
  return `<b>${escape(shot.device.label)}</b> · ${size}${cut}`
}

const figure = (shot: Shot, width: number, height: number) =>
  `<figure style="width:${width.toFixed(1)}mm"><img src="data:image/jpeg;base64,${shot.data}" style="height:${height.toFixed(1)}mm"><figcaption>${caption(shot)}</figcaption></figure>`

/** Space under an image for its caption. */
const CAPTION_MM = 9

/**
 * A library page: the desktop light and dark variants one above the other, the phone variant beside them as
 * large as the page's height allows.
 */
function libraryLayout(light: Shot, dark: Shot, phone: Shot) {
  const phoneRatio = phone.width / phone.height
  const phoneHeight = Math.min(ROW_HEIGHT_MM - CAPTION_MM, 110 / phoneRatio)
  const phoneWidth = phoneHeight * phoneRatio
  const desktopRatio = light.width / light.height
  const columnWidth = Math.min(
    ROW_WIDTH_MM - phoneWidth - GAP_MM,
    ((ROW_HEIGHT_MM - 2 * CAPTION_MM - GAP_MM) / 2) * desktopRatio,
  )
  const desktopHeight = columnWidth / desktopRatio
  return `<div class="row"><div class="column" style="width:${columnWidth.toFixed(1)}mm">${figure(light, columnWidth, desktopHeight)}${figure(dark, columnWidth, desktopHeight)}</div>${figure(phone, phoneWidth, phoneHeight)}</div>`
}

/** All shots of one row at the same height, as large as the page allows. */
function row(shots: Shot[], maxHeight = ROW_HEIGHT_MM) {
  const ratios = shots.map((shot) => shot.width / shot.height)
  const free = ROW_WIDTH_MM - GAP_MM * (shots.length - 1)
  const height = Math.min(maxHeight, free / ratios.reduce((sum, ratio) => sum + ratio, 0))
  return `<div class="row">${shots.map((shot, index) => figure(shot, height * ratios[index]!, height)).join('')}</div>`
}

function buildDocument(groups: { group: Group; shots: Shot[][] }[], library: Map<string, Shot>[], version: string) {
  const today = new Date().toISOString().slice(0, 10)
  const contents = groups
    .map(
      ({ group }) =>
        `<li><b>${escape(group.title)}</b>: ${group.screens.map((screen) => `${screen.id} ${escape(screen.title)}`).join(' · ')}</li>`,
    )
    .join('')
  const pages = groups
    .flatMap(({ group, shots }) =>
      group.screens.map(
        (screen, index) => `<section class="page">
          <header><span class="group">${escape(group.title)}</span><h2>${screen.id} · ${escape(screen.title)}</h2>
          <p>${escape(screen.description)} <span class="path">${escape(screen.path)}</span></p></header>
          ${row(shots[index]!)}</section>`,
      ),
    )
    .join('')
  const [desktop, phone, dark] = library
  const libraryPages = LIBRARY_SECTIONS.map(
    (section, index) => `<section class="page">
      <header><span class="group">Component library</span><h2>L${String(index + 1).padStart(2, '0')} · ${escape(section[0]!.toUpperCase() + section.slice(1))}</h2>
      <p>The app’s own components and theme. Desktop with a mouse, phone with touch (controls at least 44 px), and the dark theme.</p></header>
      ${libraryLayout(desktop!.get(section)!, dark!.get(section)!, phone!.get(section)!)}</section>`,
  ).join('')

  return `<!doctype html><html lang="en"><head><meta charset="utf-8"><title>LTP Adaptive UI mockups</title><style>
    @page { size: A3 landscape; margin: 12mm; }
    * { box-sizing: border-box; }
    body { margin: 0; font: 11pt/1.45 system-ui, sans-serif; color: #1a1b1e; }
    .page { break-after: page; height: 273mm; overflow: hidden; }
    header { height: 30mm; }
    header h2 { margin: 1mm 0 2mm; font-size: 20pt; }
    header p { margin: 0; max-width: 300mm; }
    .group { text-transform: uppercase; letter-spacing: .08em; font-size: 9pt; font-weight: 700; color: #3b5bdb; }
    .path { font-family: ui-monospace, monospace; font-size: 9pt; color: #495057; margin-left: 2mm; }
    .row { display: flex; gap: ${GAP_MM}mm; align-items: flex-start; }
    .column { display: flex; flex-direction: column; gap: ${GAP_MM}mm; }
    figure { margin: 0; }
    img { display: block; width: 100%; border: 0.3mm solid #ced4da; border-radius: 1.5mm; object-fit: contain; object-position: top left; }
    figcaption { font-size: 8.5pt; color: #495057; margin-top: 1.5mm; }
    .cover h1 { font-size: 34pt; margin: 30mm 0 4mm; }
    .cover table { border-collapse: collapse; margin: 6mm 0; }
    .cover td, .cover th { border: 0.3mm solid #ced4da; padding: 1.5mm 4mm; text-align: left; }
    .cover li { margin-bottom: 2mm; }
  </style></head><body>
  <section class="page cover">
    <span class="group">LTP · Distributed load testing platform</span>
    <h1>Adaptive UI mockups</h1>
    <p>Screenshots of the working web app, generated ${today} from version ${escape(version)} by <code>npm run mockups</code>
    (web/mockups/mockups.gen.ts). Every screen in three device variants; states, orientation, dark theme and the
    component library with the states of interactive elements.</p>
    <table><tr><th>Variant</th><th>Viewport (CSS px)</th><th>Input</th><th>Layout</th></tr>
      <tr><td>Phone</td><td>360 × 740</td><td>touch</td><td>one column, cards, navigation behind the burger, controls ≥ 44 px</td></tr>
      <tr><td>Tablet</td><td>768 × 1024</td><td>touch</td><td>side navigation, tables, controls ≥ 44 px</td></tr>
      <tr><td>Desktop</td><td>1280 × 800</td><td>mouse</td><td>side navigation, tables, two columns where useful</td></tr>
      <tr><td>Phone, landscape</td><td>844 × 390</td><td>touch</td><td>as a tablet, controls ≥ 44 px</td></tr>
      <tr><td>Tablet, landscape</td><td>1024 × 768</td><td>touch</td><td>as a desktop, controls ≥ 44 px</td></tr>
    </table>
    <p>Long pages are shown from the top, or from the section the page is about; the caption gives the shown part and the full height.
    Data is sample data from the test fake API. Design decisions: adaptive-ui/README.md.</p>
    <h2>Contents</h2><ul>${contents}<li><b>Component library</b>: ${LIBRARY_SECTIONS.map((section, index) => `L${String(index + 1).padStart(2, '0')} ${section}`).join(' · ')}</li></ul>
  </section>
  ${pages}${libraryPages}</body></html>`
}

test('build the mockups PDF', async ({ browser, baseURL }) => {
  test.setTimeout(20 * 60_000)
  const groups = []
  for (const group of GROUPS) {
    const shots: Shot[][] = []
    for (const screen of group.screens) {
      const row: Shot[] = []
      for (const device of screen.devices ?? ALL) row.push(await capture(browser, baseURL!, screen, device))
      shots.push(row)
    }
    groups.push({ group, shots })
  }
  const library = [
    await captureLibrary(browser, baseURL!, DESKTOP, false),
    await captureLibrary(browser, baseURL!, PHONE, false),
    await captureLibrary(browser, baseURL!, DESKTOP, true),
  ]
  const version = execSync('git describe --always --dirty', { encoding: 'utf8' }).trim()

  const page = await browser.newPage()
  await page.setContent(buildDocument(groups, library, version), { waitUntil: 'load' })
  mkdirSync(dirname(OUTPUT), { recursive: true })
  writeFileSync(OUTPUT, await page.pdf({ preferCSSPageSize: true, printBackground: true }))
  // MOCKUPS_PREVIEW=<folder>: also every PDF page as a PNG, to look at without a PDF viewer
  const preview = process.env.MOCKUPS_PREVIEW
  if (preview) {
    mkdirSync(preview, { recursive: true })
    await page.emulateMedia({ media: 'print' })
    await page.setViewportSize({ width: 1587, height: 1123 })
    const sections = page.locator('section.page')
    for (let index = 0; index < (await sections.count()); index++) {
      await sections.nth(index).screenshot({ path: resolve(preview, `page-${String(index + 1).padStart(2, '0')}.png`) })
    }
  }
  await page.close()
})
