// Assisted execution of the manual test cases (testing/manual/test-cases.md) on the QA environment.
//
// It follows the steps of each case in a real Chromium, takes the screenshots that serve as evidence and
// writes what it saw (texts, statuses, timings) to evidence/<cycle>/observations.json. It does NOT decide
// pass/fail: the tester compares each observation and screenshot with the expected result and records
// the verdict in testing/execution/<cycle>.md. That keeps these cases manual in judgement while making
// their execution repeatable for the retest cycle.
//
//   cd web && node ../testing/manual/capture.mjs cycle-1 [TC-07 TC-09 …]      (default: all cases, in the order given)
//
// TC-01 to TC-28 are here, TC-29 to TC-48 in cases-29-48.mjs. Cases that stop a worker, remove the verified target or
// slow the Demo Target down put it back themselves. TC-44 to TC-47 need the demo data (testing/README.md#reproduce).
// Needs: the QA environment (sh testing/qa-env.sh up), Docker CLI, Playwright from web/, and sh, curl and jq (TC-42, TC-43).
import { execSync } from 'node:child_process'
import { createRequire } from 'node:module'
import { mkdirSync, writeFileSync, readFileSync, existsSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import { register } from './cases-29-48.mjs'

const here = dirname(fileURLToPath(import.meta.url))
// Playwright is a dependency of web/, so it is loaded from there (run this script with web/ as the working folder)
const { chromium, request } = createRequire(join(process.cwd(), 'package.json'))('@playwright/test')
const cycle = process.argv[2] ?? 'cycle-1'
const only = process.argv.slice(3)
const BASE = process.env.LTP_QA_URL ?? 'https://localhost:18543'
const out = join(here, 'evidence', cycle)
mkdirSync(out, { recursive: true })

const sh = (cmd) => execSync(cmd, { encoding: 'utf8', env: { ...process.env, MSYS_NO_PATHCONV: '1' } }).trim()
const adminPassword = process.env.LTP_ADMIN_PASSWORD ?? sh(`sh "${join(here, '..', 'qa-env.sh')}" password`)
const userPassword = 'qa-' + Math.random().toString(36).slice(2) + Math.random().toString(36).slice(2)
const stamp = Date.now().toString(36)
const results = existsSync(join(out, 'observations.json')) ? JSON.parse(readFileSync(join(out, 'observations.json'), 'utf8')) : {}

const browser = await chromium.launch()
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

// ---- helpers -------------------------------------------------------------------------------------------
async function session(login, password, viewport = { width: 1280, height: 900 }, options = {}) {
  const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport, ...options })
  const page = await context.newPage()
  state.lastPage = page
  await signIn(page, login, password)
  await page.waitForURL((url) => !url.pathname.startsWith('/login'))
  return page
}
async function signIn(page, login, password) {
  await page.goto(BASE + '/login')
  await page.getByLabel('Login').fill(login)
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: /sign in/i }).click()
}
async function shot(page, name) {
  await page.screenshot({ path: join(out, `${name}.png`), fullPage: true })
  return `${name}.png`
}
const text = async (locator) => ((await locator.count()) ? (await locator.first().innerText()).trim() : null)
async function api(page, method, path, body) {
  const xsrf = (await page.context().cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value
  const res = await page.request.fetch(BASE + path, { method, data: body, headers: { 'X-XSRF-TOKEN': xsrf ?? '' } })
  return { status: res.status(), body: await res.json().catch(() => null) }
}
async function waitStatus(page, runId, states, seconds) {
  const started = Date.now()
  for (;;) {
    const { body } = await api(page, 'GET', `/api/v1/runs/${runId}`)
    if (states.includes(body.run.status) || Date.now() - started > seconds * 1000) return { run: body, ms: Date.now() - started }
    await sleep(500)
  }
}
async function launch(page, { vus, rate, duration, workers, target, scenarioId = state.scenarioId }) {
  await page.goto(BASE + `/runs/new?scenario=${scenarioId}`)
  await page.getByRole('combobox', { name: 'Scenario' }).waitFor()
  const field = (name) => page.getByRole('textbox', { name, exact: true })
  if (target !== undefined) await field('Target URL').fill(target)
  if (rate !== undefined) {
    await page.getByText('Arrival rate', { exact: true }).click()
    await field('Iterations per second').fill(String(rate))
  } else if (vus !== undefined) await field('Virtual users').fill(String(vus))
  if (duration !== undefined) await field('Duration (seconds)').fill(String(duration))
  if (workers !== undefined) await field('Workers').fill(String(workers))
}
async function startAndGetRunId(page) {
  await page.getByRole('button', { name: 'Start run' }).click()
  await page.waitForURL(/\/runs\/\d+$/, { timeout: 10_000 }).catch(() => {})
  const m = page.url().match(/\/runs\/(\d+)$/)
  return m ? Number(m[1]) : null
}
const messages = (page) => page.locator('.mantine-InputWrapper-error, [role=alert]').allInnerTexts()
const containerOf = (workerName) => sh(`docker ps -a --filter id=${workerName} --format "{{.Names}}"`)

const state = {}
const cases = {}
const tc = (id, fn) => (cases[id] = fn)

// ---- set-up (TC preconditions) ----------------------------------------------------------------------------
async function setUp() {
  const admin = await session('admin', adminPassword)
  for (const [login, role] of [['qa-dev', 'DEVELOPER'], ['qa-viewer', 'VIEWER']]) {
    const r = await api(admin, 'POST', '/api/v1/users', { login: `${login}-${stamp}`, password: userPassword, role })
    if (r.status !== 201) throw new Error(`could not create ${login}: ${r.status}`)
  }
  // A scenario and a finished run for cases that run without TC-07 / TC-15 before them
  state.scenarioName = `Manual base ${stamp}`
  const script = ["import http from 'k6/http';", 'export default function () {', "  http.get(__ENV.BASE_URL + '/products');", '}', ''].join(String.fromCharCode(10))
  state.scenarioId = (await api(admin, 'POST', '/api/v1/scenarios', { name: state.scenarioName, script })).body.id
  state.runId = (await api(admin, 'GET', '/api/v1/runs?status=COMPLETED&size=1')).body.items[0]?.id
  state.dev = `qa-dev-${stamp}`
  state.viewer = `qa-viewer-${stamp}`
  state.admin = admin
}

// ---- cases ------------------------------------------------------------------------------------------------
tc('TC-01', async () => {
  const page = await session('admin', adminPassword)
  await page.waitForURL(/\/scenarios/)
  await page.getByText('ADMIN', { exact: true }).waitFor()
  return { url: page.url(), header: await text(page.getByRole('banner')), menu: await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link').allInnerTexts(), shot: await shot(page, 'TC-01-signed-in') }
})
tc('TC-02', async () => {
  const context = await browser.newContext({ ignoreHTTPSErrors: true })
  const page = await context.newPage()
  await signIn(page, 'admin', 'wrong-password')
  await sleep(800)
  const wrongPassword = await messages(page)
  const s1 = await shot(page, 'TC-02-wrong-password')
  await signIn(page, 'nobody', 'whatever-password')
  await sleep(800)
  const unknownLogin = await messages(page)
  await page.goto(BASE + '/runs')
  await sleep(800)
  return { wrongPassword, unknownLogin, urlAfterOpeningRuns: page.url(), shots: [s1, await shot(page, 'TC-02-no-session')] }
})
tc('TC-03', async () => {
  const page = await session(state.viewer, userPassword)
  await page.waitForURL(/\/scenarios/)
  const scenarioButtons = await page.getByRole('main').getByRole('button').allInnerTexts()
  const scenarioLinks = await page.getByRole('main').getByRole('link').allInnerTexts()
  const s1 = await shot(page, 'TC-03-viewer-scenarios')
  await page.goto(BASE + `/scenarios/${state.scenarioId ?? 1}`)
  await sleep(1000)
  const scenarioPage = { buttons: await page.getByRole('main').getByRole('button').allInnerTexts(), links: await page.getByRole('main').getByRole('link').allInnerTexts() }
  const s2 = await shot(page, 'TC-03-viewer-scenario')
  // Step 3: the list and a run that goes, which a developer could cancel
  const dev = await session(state.dev, userPassword)
  const profile = { type: 'constant-vus', vus: 2 }
  const started = await api(dev, 'POST', '/api/v1/runs', { scenarioId: state.scenarioId, targetUrl: 'http://demo-target:8090', profile, durationSec: 60, workers: 1 })
  const runId = started.body.runId
  await waitStatus(dev, runId, ['RUNNING'], 30)
  await page.goto(BASE + '/runs')
  await sleep(1000)
  const runs = { firstRow: (await text(page.getByRole('table', { name: 'Runs' }).getByRole('row').nth(1)))?.replace(/\s+/g, ' '), startLinks: await page.getByRole('main').getByRole('link', { name: /start/i }).count() }
  const s3 = await shot(page, 'TC-03-viewer-runs')
  await page.goto(BASE + `/runs/${runId}`)
  await sleep(1500)
  const run = { buttons: await page.getByRole('main').getByRole('button').allInnerTexts(), startedBy: await text(page.getByRole('main').getByText(/\((API token|web app)\) on/)) }
  const s4 = await shot(page, 'TC-03-viewer-run')
  await api(dev, 'POST', `/api/v1/runs/${runId}/cancel`)
  await page.goto(BASE + '/runs/new')
  await sleep(1000)
  return { scenarioButtons, scenarioLinks, scenarioPage, runs, run, launchPage: await text(page.getByRole('main')), shots: [s1, s2, s3, s4, await shot(page, 'TC-03-viewer-launch')] }
})
tc('TC-04', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + '/settings')
  await sleep(1000)
  return { limits: await text(page.getByRole('main')), fields: await page.getByRole('main').getByRole('textbox').count(), buttons: await page.getByRole('main').getByRole('button').allInnerTexts(), menu: await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link').allInnerTexts(), shot: await shot(page, 'TC-04-developer-settings') }
})
tc('TC-05', async () => {
  const context = await browser.newContext({ ignoreHTTPSErrors: true })
  const page = await context.newPage()
  await page.goto(BASE + '/runs/1')
  await sleep(1000)
  const before = page.url()
  await page.getByLabel('Login').fill('admin')
  await page.getByLabel('Password', { exact: true }).fill(adminPassword)
  await page.getByRole('button', { name: /sign in/i }).click()
  await sleep(1500)
  return { urlWithoutSession: before, urlAfterSignIn: page.url(), shot: await shot(page, 'TC-05-after-sign-in') }
})
tc('TC-06', async () => {
  const page = await session('admin', adminPassword)
  await page.waitForURL(/\/scenarios/)
  // A page with data to go back to
  await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'Runs' }).click()
  await page.waitForURL(/\/runs$/)
  await page.getByRole('button', { name: 'Sign out' }).click()
  await sleep(1000)
  const afterSignOut = page.url()
  await page.goBack()
  await sleep(1500)
  return { afterSignOut, afterBack: page.url(), page: await text(page.locator('body')), shot: await shot(page, 'TC-06-after-back') }
})
tc('TC-07', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + '/scenarios/new')
  state.scenarioName = `Manual TC-07 ${stamp}`
  await page.getByLabel('Name').fill(state.scenarioName)
  await page.getByRole('button', { name: 'Use sample script' }).click()
  const inserted = await page.getByRole('textbox', { name: 'k6 script' }).innerText()
  await page.getByRole('button', { name: 'Create scenario' }).click()
  await page.waitForURL(/\/scenarios$/)
  await sleep(800)
  const row = (await page.getByRole('row', { name: new RegExp(state.scenarioName) }).innerText()).replace(/\s+/g, ' ')
  const s1 = await shot(page, 'TC-07-list')
  await page.getByRole('link', { name: state.scenarioName }).click()
  await page.waitForURL(/\/scenarios\/\d+/)
  state.scenarioId = Number(page.url().match(/scenarios\/(\d+)/)[1])
  await sleep(800)
  const shown = await page.getByRole('textbox', { name: /Script of version/ }).innerText()
  return { afterCreate: '/scenarios (list)', row, scenarioId: state.scenarioId, heading: await text(page.getByRole('heading', { level: 2 })), scriptUnchanged: inserted === shown, shots: [s1, await shot(page, 'TC-07-opened')] }
})
tc('TC-08', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + '/scenarios/new')
  await page.getByLabel('Name').fill('   ')
  await page.getByRole('button', { name: 'Use sample script' }).click()
  await page.getByRole('button', { name: 'Create scenario' }).click()
  await sleep(800)
  const blank = { url: page.url(), messages: await messages(page) }
  const s1 = await shot(page, 'TC-08-blank-name')
  await page.getByLabel('Name').fill(state.scenarioName.toUpperCase())
  await page.getByRole('button', { name: 'Create scenario' }).click()
  await sleep(1200)
  return { blank, duplicate: { url: page.url(), messages: await messages(page) }, shots: [s1, await shot(page, 'TC-08-duplicate')] }
})
tc('TC-09', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + `/scenarios/${state.scenarioId}`)
  await page.getByRole('button', { name: 'Edit script' }).click()
  const editor = page.getByRole('textbox', { name: /script/i }).first()
  const original = await editor.innerText()
  await editor.fill(original.replace(/\/products(?!\/)/, '/products/1'))
  const save = page.getByRole('button', { name: /save/i }).first()
  const saveLabel = await save.innerText()
  await save.click()
  await sleep(1500)
  const afterSave = await text(page.getByRole('main'))
  const s1 = await shot(page, 'TC-09-version-2')
  await page.getByRole('button', { name: /^v1/ }).click()
  await sleep(1000)
  const v1 = await page.getByRole('textbox', { name: /Script of version 1/ }).innerText().catch(() => null)
  return { saveLabel, v2Shown: /v2/.test(afterSave), v1EqualsOriginal: v1 === original, v1ReadOnly: await page.getByRole('textbox', { name: /Script of version 1/ }).getAttribute('aria-readonly').catch(() => null), shots: [s1, await shot(page, 'TC-09-version-1')] }
})
tc('TC-10', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + `/scenarios/${state.scenarioId}`)
  await page.getByRole('button', { name: 'Edit script' }).click()
  await sleep(500)
  const save = page.getByRole('button', { name: /save/i }).first()
  const enabled = await save.isEnabled()
  if (enabled) await save.click()
  await sleep(1200)
  return { saveEnabledWithoutChange: enabled, after: (await text(page.getByRole('main')))?.slice(0, 400), shot: await shot(page, 'TC-10-unchanged') }
})
tc('TC-11', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + `/scenarios/${state.scenarioId}`)
  await page.getByRole('button', { name: 'Edit script' }).click()
  await page.getByRole('textbox', { name: /script/i }).first().press('End')
  await page.keyboard.type('\n// unsaved change')
  await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'Runs' }).click()
  await sleep(800)
  const dialog = await text(page.getByRole('dialog'))
  const s1 = await shot(page, 'TC-11-guard')
  await page.getByRole('button', { name: 'Keep editing' }).click()
  await sleep(500)
  return { url: page.url(), dialog, textKept: (await page.getByRole('textbox', { name: /script/i }).first().innerText()).includes('// unsaved change'), shot: s1 }
})
tc('TC-12', async () => {
  const page = await session('admin', adminPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + '/workers')
  await sleep(1000)
  const first = await page.getByRole('table', { name: 'Workers' }).getByRole('row').allInnerTexts()
  const s1 = await shot(page, 'TC-12-workers')
  // The page says "just now" both times; the times behind it must move on
  const heartbeats = async () => (await api(page, 'GET', '/api/v1/workers')).body.map((w) => `${w.name} ${w.lastHeartbeatAt}`)
  const before = await heartbeats()
  await sleep(5000)
  return { heartbeats: { before, after5s: await heartbeats() }, summary: await text(page.getByRole('main').locator('p').first()), first, later: await page.getByRole('table', { name: 'Workers' }).getByRole('row').allInnerTexts(), shot: s1 }
})
tc('TC-13', async () => {
  const page = await session('admin', adminPassword)
  await page.waitForURL(/\/scenarios/)
  const container = 'ltp-qa-worker-4'
  const name = sh(`docker inspect -f "{{.Config.Hostname}}" ${container}`)
  sh(`docker stop ${container}`)
  const stoppedAt = Date.now()
  await page.goto(BASE + '/workers')
  let status = null
  while (Date.now() - stoppedAt < 25_000) {
    status = (await api(page, 'GET', '/api/v1/workers')).body.find((w) => w.name === name)?.status
    if (status !== 'ONLINE') break
    await sleep(500)
  }
  const lostAfterMs = Date.now() - stoppedAt
  await page.reload()
  await sleep(800)
  const s1 = await shot(page, 'TC-13-stopped')
  sh(`docker start ${container}`)
  const startedAt = Date.now()
  let back = null
  while (Date.now() - startedAt < 90_000) {
    const workers = (await api(page, 'GET', '/api/v1/workers')).body
    back = workers.filter((w) => w.name === name)
    if (back.some((w) => w.status === 'ONLINE')) break
    await sleep(1000)
  }
  await page.reload()
  await sleep(800)
  return { worker: name, statusAfterStop: status, lostAfterMs, entriesWithThatName: back.length, statusAfterStart: back.map((w) => w.status), onlineAfterMs: Date.now() - startedAt, shots: [s1, await shot(page, 'TC-13-back')] }
})
tc('TC-14', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  const preview = async (vus) => {
    await launch(page, { vus, workers: 4, duration: 30 })
    await sleep(600)
    return { vus, text: await text(page.getByText(/^(Each worker|Every worker needs|\d+ workers? )/)), messages: await messages(page), startEnabled: await page.getByRole('button', { name: 'Start run' }).isEnabled() }
  }
  const r3 = await preview(3)
  const s1 = await shot(page, 'TC-14-3-vus')
  await page.getByRole('button', { name: 'Start run' }).click()
  await sleep(800)
  r3.afterStart = { url: page.url(), messages: await messages(page) }
  const r4 = await preview(4)
  const r400 = await preview(400)
  return { r3, r4, r400, shots: [s1, await shot(page, 'TC-14-400-vus')] }
})
tc('TC-15', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await launch(page, { vus: 40, duration: 30, workers: 4 })
  const t0 = Date.now()
  state.runId = await startAndGetRunId(page)
  const seen = []
  let last = null
  while (Date.now() - t0 < 90_000) {
    const status = await text(page.getByText(/^(QUEUED|RUNNING|COMPLETED|FAILED|CANCELLED|CANCELLING)$/))
    if (status !== last) { seen.push({ status, afterMs: Date.now() - t0 }); last = status }
    if (status === 'RUNNING' && !state.shotRunning) { state.shotRunning = await shot(page, 'TC-15-running') }
    if (['COMPLETED', 'FAILED', 'CANCELLED'].includes(status)) break
    await sleep(500)
  }
  // The verdict follows a moment after the end; the page shows it without a reload
  const badge = () => text(page.getByText(/^Verdict: /).first())
  const verdicts = [await badge()]
  for (let i = 0; i < 20 && /pending/i.test(verdicts.at(-1) ?? 'pending'); i++) {
    await sleep(500)
    const now = await badge()
    if (now !== verdicts.at(-1)) verdicts.push(now)
  }
  const s2 = await shot(page, 'TC-15-completed')
  await page.goto(BASE + '/runs')
  await sleep(800)
  return { runId: state.runId, statusesWithoutReload: seen, verdicts, firstRow: (await page.getByRole('table', { name: 'Runs' }).getByRole('row').nth(1).innerText()).replace(/\s+/g, ' '), shots: [state.shotRunning, s2, await shot(page, 'TC-15-list')] }
})
tc('TC-16', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + `/runs/${state.runId}`)
  await sleep(1500)
  const { body } = await api(page, 'GET', `/api/v1/runs/${state.runId}`)
  return { results: (await text(page.getByRole('region', { name: 'Results' })))?.replace(/\s+/g, ' '), segments: body.segments.map((s) => `${s.segment} ${s.status} exit=${s.exitCode} requests=${s.metrics.requests}`), sumOfWorkers: body.segments.reduce((a, s) => a + s.metrics.requests, 0), total: body.summary.requests, shot: await shot(page, 'TC-16-results') }
})
async function tryStart(page, opts, name) {
  await launch(page, opts)
  await sleep(400)
  // What the form says about the target's host before the start (US-21)
  const hint = await text(page.getByText(/(is|is not) a verified target|is added but not verified yet/))
  await page.getByRole('button', { name: 'Start run' }).click()
  await sleep(1200)
  const r = { input: opts, hint, url: page.url(), messages: await messages(page), shot: await shot(page, name) }
  if (/\/runs\/\d+$/.test(page.url())) {
    r.runId = Number(page.url().match(/(\d+)$/)[1])
    r.cancel = (await api(page, 'POST', `/api/v1/runs/${r.runId}/cancel`)).status
  }
  return r
}
tc('TC-17', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  return {
    over: await tryStart(page, { vus: 4, workers: 2, duration: 1801 }, 'TC-17-1801'),
    zero: await tryStart(page, { vus: 4, workers: 2, duration: 0 }, 'TC-17-0'),
    atLimit: await tryStart(page, { vus: 4, workers: 2, duration: 1800 }, 'TC-17-1800'),
  }
})
tc('TC-18', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  const r = { r2000: await tryStart(page, { rate: 2000, workers: 2, duration: 30 }, 'TC-18-2000') }
  await sleep(3000) // the cancelled run of TC-17 frees its workers
  r.r1001 = await tryStart(page, { rate: 1001, workers: 2, duration: 30 }, 'TC-18-1001')
  r.r1000 = await tryStart(page, { rate: 1000, workers: 2, duration: 30 }, 'TC-18-1000')
  return r
})
tc('TC-19', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await sleep(8000) // workers of the cancelled runs are free again
  const r = {}
  for (const [i, target] of ['http://example.com', 'ftp://demo-target', 'demo-target:8090', 'http://DEMO-TARGET:8090'].entries()) {
    r[target] = await tryStart(page, { vus: 2, workers: 1, duration: 10, target }, `TC-19-${i + 1}`)
    if (r[target].runId) await sleep(8000)
  }
  return r
})
tc('TC-20', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await sleep(5000)
  const five = await tryStart(page, { vus: 5, workers: 5, duration: 10 }, 'TC-20-5-workers')
  await launch(page, { vus: 4, workers: 4, duration: 10 })
  await sleep(600)
  return { five, fourPreview: await text(page.getByText(/Each worker/)) }
})
tc('TC-21', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await sleep(3000)
  await launch(page, { vus: 4, workers: 2, duration: 120 })
  const runId = await startAndGetRunId(page)
  await waitStatus(page, runId, ['RUNNING'], 30)
  await page.reload()
  await sleep(1000)
  const s1 = await shot(page, 'TC-21-running')
  const t0 = Date.now()
  await page.getByRole('button', { name: /cancel/i }).first().click()
  await sleep(300)
  const confirm = page.getByRole('dialog').getByRole('button', { name: /cancel run|yes|confirm/i })
  if (await confirm.count()) await confirm.first().click()
  const { run, ms } = await waitStatus(page, runId, ['CANCELLED', 'FAILED', 'COMPLETED'], 20)
  await page.reload()
  await sleep(1000)
  const workers = (await api(page, 'GET', '/api/v1/workers')).body.map((w) => w.status)
  return { runId, status: run.run.status, cancelledBy: run.run.cancelledBy, msFromClick: Date.now() - t0, msServer: new Date(run.run.finishedAt) - new Date(run.run.cancelRequestedAt), workers, page: (await text(page.getByRole('main')))?.slice(0, 300), shots: [s1, await shot(page, 'TC-21-cancelled')] }
})
tc('TC-22', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await sleep(3000)
  await launch(page, { vus: 4, workers: 2, duration: 90 })
  const runId = await startAndGetRunId(page)
  await waitStatus(page, runId, ['RUNNING'], 30)
  const before = (await api(page, 'GET', `/api/v1/runs/${runId}`)).body
  const victim = before.segments[0].workerName
  const container = containerOf(victim)
  sh(`docker kill ${container}`)
  const killedAt = Date.now()
  let lostAfterMs = null, reissuedAfterMs = null
  while (Date.now() - killedAt < 60_000 && reissuedAfterMs === null) {
    const w = (await api(page, 'GET', '/api/v1/workers')).body.find((x) => x.name === victim)
    if (lostAfterMs === null && w?.status === 'LOST') lostAfterMs = Date.now() - killedAt
    const seg = (await api(page, 'GET', `/api/v1/runs/${runId}`)).body.segments[0]
    if (seg.attempt > 1) reissuedAfterMs = Date.now() - killedAt
    await sleep(500)
  }
  await page.reload()
  await sleep(1000)
  const s1 = await shot(page, 'TC-22-reassigned')
  const { run } = await waitStatus(page, runId, ['COMPLETED', 'FAILED', 'CANCELLED'], 150)
  sh(`docker start ${container}`)
  await page.reload()
  await sleep(1000)
  return { runId, victim, container, lostAfterMs, reissuedAfterMs, final: run.run.status, reassigned: run.run.reassigned, failureReason: run.run.failureReason, segment0: run.segments.find((s) => s.index === 0), shots: [s1, await shot(page, 'TC-22-completed')] }
})
tc('TC-23', async () => {
  const page = await session(state.dev, userPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + '/runs')
  const counts = {}
  for (const status of ['COMPLETED', 'CANCELLED', 'All statuses']) {
    await page.getByRole('combobox', { name: 'Status' }).click()
    await page.getByRole('option', { name: status }).click()
    await sleep(1000)
    const rows = await page.getByRole('table', { name: 'Runs' }).getByRole('row').allInnerTexts()
    counts[status] = { rows: rows.length - 1, statuses: [...new Set(rows.slice(1).map((r) => r.split(/\s+/).find((w) => /^[A-Z]{6,}$/.test(w))))] }
    if (status === 'CANCELLED') await shot(page, 'TC-23-cancelled')
  }
  return { counts }
})
tc('TC-24', async () => {
  const page = state.admin
  await page.goto(BASE + '/settings')
  await page.getByLabel('Max requests per second').fill('500')
  await page.getByRole('button', { name: 'Save limits' }).click()
  await sleep(1200)
  const saved = await shot(page, 'TC-24-saved')
  const dev = await session(state.dev, userPassword)
  await dev.waitForURL(/\/scenarios/)
  await sleep(4000)
  const r600 = await tryStart(dev, { rate: 600, workers: 2, duration: 30 }, 'TC-24-600')
  // Run 1 is the smoke test's, started under the default limit of 1 000
  const older = (await api(dev, 'GET', '/api/v1/runs/1')).body.run.rpsLimit
  await page.goto(BASE + '/settings')
  await page.getByLabel('Max requests per second').fill('1000')
  await page.getByRole('button', { name: 'Save limits' }).click()
  await sleep(1000)
  return { savedShot: saved, r600, olderRunLimit: older, restored: (await api(page, 'GET', '/api/v1/settings/limits')).body.maxRps }
})
tc('TC-25', async () => {
  const page = state.admin
  const r = {}
  for (const [label, value, name] of [['Max requests per second', '0', 'rps-0'], ['Max requests per second', '100001', 'rps-100001'], ['Max requests per second', '1', 'rps-1'], ['Max requests per second', '100000', 'rps-100000'], ['Max duration (seconds)', '9', 'duration-9']]) {
    await page.goto(BASE + '/settings')
    await page.getByLabel(label).fill(value)
    await page.getByRole('button', { name: 'Save limits' }).click()
    await sleep(1000)
    r[`${label}=${value}`] = { messages: await messages(page), saveEnabled: await page.getByRole('button', { name: 'Save limits' }).isEnabled(), stored: (await api(page, 'GET', '/api/v1/settings/limits')).body, shot: await shot(page, `TC-25-${name}`) }
  }
  const limits = (await api(page, 'GET', '/api/v1/settings/limits')).body
  await api(page, 'PUT', '/api/v1/settings/limits', { ...limits, maxRps: 1000, maxDurationSec: 1800 })
  return r
})
tc('TC-26', async () => {
  const page = state.admin
  const r = {}
  for (const action of ['run.refused', 'limits.changed']) {
    await page.goto(BASE + `/audit`)
    await sleep(800)
    await page.getByRole('combobox', { name: 'Action' }).click()
    await page.getByRole('option', { name: action === 'run.refused' ? /refused/i : /limits changed/i }).first().click()
    await sleep(1000)
    r[action] = { firstRows: (await page.getByRole('main').innerText()).split('\n').slice(0, 25), shot: await shot(page, `TC-26-${action}`) }
  }
  return r
})
tc('TC-27', async () => {
  const page = await session(state.dev, userPassword, { width: 360, height: 780 })
  await page.waitForURL(/\/scenarios/)
  const overflow = async () => page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)
  await page.getByRole('button', { name: /toggle navigation/i }).click()
  await sleep(500)
  const s1 = await shot(page, 'TC-27-menu')
  await page.goto(BASE + '/runs/new')
  await sleep(1000)
  const launchOverflow = await overflow()
  const s2 = await shot(page, 'TC-27-launch')
  await page.goto(BASE + `/runs/${state.runId}`)
  await sleep(1500)
  return { launchOverflow, runOverflow: await overflow(), shots: [s1, s2, await shot(page, 'TC-27-run')] }
})
tc('TC-28', async () => {
  const page = await session('admin', adminPassword)
  await page.waitForURL(/\/scenarios/)
  await page.goto(BASE + '/does-not-exist')
  await sleep(800)
  const unknown = await text(page.getByRole('main'))
  const s1 = await shot(page, 'TC-28-unknown')
  await page.goto(BASE + '/runs/999999')
  await sleep(1200)
  return { unknown, run: await text(page.getByRole('main')), shots: [s1, await shot(page, 'TC-28-run')] }
})
register({ tc, state, session, api, request, shot, text, sleep, messages, launch, tryStart, startAndGetRunId,
  BASE, out, root: join(here, '..', '..'), stamp, adminPassword, userPassword })

// ---- run ----------------------------------------------------------------------------------------------------
const unknown = only.filter((id) => !cases[id])
if (unknown.length) throw new Error(`no such case: ${unknown.join(', ')}`)
// An API token is shown once and then never again; the evidence keeps only its prefix
const withoutTokens = (json) => json.replace(/(ltp_[A-Za-z0-9_-]{8})[A-Za-z0-9_-]{35}/g, '$1…')
await setUp()
for (const id of only.length ? only : Object.keys(cases)) {
  const t0 = Date.now()
  try {
    results[id] = { executedAt: new Date().toISOString(), durationMs: 0, observed: await cases[id]() }
  } catch (e) {
    results[id] = { executedAt: new Date().toISOString(), error: String(e).split('\n')[0] }
    if (state.lastPage) await shot(state.lastPage, `${id}-error`).catch(() => {})
  }
  results[id].durationMs = Date.now() - t0
  console.log(id, results[id].error ? 'ERROR ' + results[id].error : 'done', `${Math.round(results[id].durationMs / 1000)} s`)
  writeFileSync(join(out, 'observations.json'), withoutTokens(JSON.stringify(results, null, 2)))
  // Open pages keep live streams; only the admin's stays for the next case
  for (const context of browser.contexts()) if (context !== state.admin.context()) await context.close()
}
await browser.close()
