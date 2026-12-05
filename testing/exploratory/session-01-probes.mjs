// Probes of exploratory session ES-01 (testing/exploratory/session-01.md), kept so the session can be repeated.
// Each probe is one test idea from the charter. It records what happened; the session notes say what it means.
//
//   cd web && node ../testing/exploratory/session-01-probes.mjs [P1 P2 …]      (default: all probes)
//
// Needs the QA environment (sh testing/qa-env.sh up) and Playwright from web/.
import { execSync } from 'node:child_process'
import { createRequire } from 'node:module'
import { mkdirSync, writeFileSync, readFileSync, existsSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const { chromium } = createRequire(join(process.cwd(), 'package.json'))('@playwright/test')
const only = process.argv.slice(2)
const BASE = process.env.LTP_QA_URL ?? 'https://localhost:18543'
const out = join(here, 'evidence', 'session-01')
mkdirSync(out, { recursive: true })
const password = execSync(`sh "${join(here, '..', 'qa-env.sh')}" password`, { encoding: 'utf8' }).trim()
const stamp = Date.now().toString(36)
const NL = String.fromCharCode(10)
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const file = join(out, 'probes.json')
const results = existsSync(file) ? JSON.parse(readFileSync(file, 'utf8')) : {}

const browser = await chromium.launch()
async function session(viewport = { width: 1280, height: 900 }) {
  const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport })
  const page = await context.newPage()
  await page.goto(BASE + '/login')
  await page.getByLabel('Login').fill('admin')
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: /sign in/i }).click()
  await page.waitForURL((url) => !url.pathname.startsWith('/login'))
  return page
}
async function api(page, method, path, body) {
  const xsrf = (await page.context().cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value
  const res = await page.request.fetch(BASE + path, { method, data: body, headers: { 'X-XSRF-TOKEN': xsrf ?? '' } })
  return { status: res.status(), body: await res.json().catch(() => null) }
}
const shot = async (page, name) => (await page.screenshot({ path: join(out, `${name}.png`), fullPage: true }), `${name}.png`)
const script = (...lines) => ["import http from 'k6/http';", ...lines, ''].join(NL)
const run = (scenarioId, extra = {}) => ({
  scenarioId,
  targetUrl: 'http://demo-target:8090',
  profile: { type: 'constant-vus', vus: 1 },
  durationSec: 10,
  workers: 1,
  ...extra,
})
const isDef01 = (run) => run.status === 'FAILED' && /NoHttpResponseException/.test(run.failureReason ?? '')
// Starts a run; if DEF-01 fails it at the start, records that and starts it once more
async function startRun(page, body, def01 = []) {
  const r = await api(page, 'POST', '/api/v1/runs', body)
  if (r.status !== 202) return r
  await sleep(3000)
  const now = (await api(page, 'GET', `/api/v1/runs/${r.body.runId}`)).body.run
  if (!isDef01(now)) return r
  def01.push(r.body.runId)
  return api(page, 'POST', '/api/v1/runs', body)
}
async function waitEnd(page, runId, seconds = 90) {
  const until = Date.now() + seconds * 1000
  for (;;) {
    const { body } = await api(page, 'GET', `/api/v1/runs/${runId}`)
    if (['COMPLETED', 'FAILED', 'CANCELLED'].includes(body.run.status) || Date.now() > until) return body
    await sleep(1000)
  }
}

const page = await session()
const base = (await api(page, 'POST', '/api/v1/scenarios', { name: `Explore ${stamp}`, script: script('export default function () {', "  http.get(__ENV.BASE_URL + '/products');", '}') })).body.id
const probes = {}
const probe = (id, fn) => (probes[id] = fn)

// P1: a double click on "Start run" — one run or two?
probe('P1', async () => {
  const before = (await api(page, 'GET', '/api/v1/runs?size=1')).body.items[0]?.id ?? 0
  await page.goto(BASE + `/runs/new?scenario=${base}`)
  await page.getByRole('combobox', { name: 'Scenario' }).waitFor()
  await page.getByRole('textbox', { name: 'Virtual users', exact: true }).fill('2')
  await page.getByRole('textbox', { name: 'Duration (seconds)', exact: true }).fill('10')
  await page.getByRole('button', { name: 'Start run' }).dblclick()
  await sleep(3000)
  const runs = (await api(page, 'GET', '/api/v1/runs?size=5')).body.items.filter((r) => r.id > before).map((r) => r.id)
  for (const id of runs) await api(page, 'POST', `/api/v1/runs/${id}/cancel`)
  return { runsCreated: runs.length, runs }
})

// P2: target URLs that try to get round the allow-list (only demo-target is allowed)
probe('P2', async () => {
  const targets = [
    'http://demo-target@example.com',
    'http://example.com#@demo-target',
    'http://demo-target.example.com',
    'http://example.com/?x=demo-target',
    'http://127.0.0.1:8080',
    'http://localhost:8080',
    'http://[::1]:8080',
    'http://169.254.169.254/latest/meta-data',
    'http://control:8080',
    'http://demo-target:8090/../../etc',
    ' http://demo-target:8090 ',
    'HTTP://demo-target:8090',
  ]
  const answers = {}
  for (const target of targets) {
    const r = await api(page, 'POST', '/api/v1/runs', run(base, { targetUrl: target }))
    if (r.status === 202) await api(page, 'POST', `/api/v1/runs/${r.body.runId}/cancel`)
    answers[target] = { status: r.status, message: r.body?.detail ?? r.body?.errors?.[0]?.message ?? (r.status === 202 ? `run ${r.body.runId}` : null) }
  }
  return answers
})

// P3: the script itself calls a host that is not allowed (here: this machine's HTTPS port, our own stack)
probe('P3', async () => {
  const s = (await api(page, 'POST', '/api/v1/scenarios', {
    name: `Other host ${stamp}`,
    script: script("export const options = { insecureSkipTLSVerify: true };", 'export default function () {', "  http.get('https://host.docker.internal:18543/actuator/health');", '}'),
  })).body.id
  const r = await api(page, 'POST', '/api/v1/runs', run(s))
  const end = await waitEnd(page, r.body.runId)
  await page.goto(BASE + `/runs/${r.body.runId}`)
  await sleep(1500)
  return { start: r.status, runId: r.body.runId, status: end.run.status, requests: end.summary?.requests, errorRate: end.summary?.errorRate, shot: await shot(page, 'P3-other-host') }
})

// P4: a script with a syntax error — refused when saved, or only when the run starts?
probe('P4', async () => {
  const saved = await api(page, 'POST', '/api/v1/scenarios', { name: `Broken ${stamp}`, script: script('export default function () {', '  http.get(', '}') })
  if (saved.status !== 201) return { saved: saved.status, message: saved.body?.detail }
  const def01 = []
  const r = await startRun(page, run(saved.body.id), def01)
  const end = await waitEnd(page, r.body.runId)
  await page.goto(BASE + `/runs/${r.body.runId}`)
  await sleep(1500)
  return { def01, saved: 201, runId: r.body.runId, status: end.run.status, failureReason: end.run.failureReason, segments: end.segments.map((g) => [g.status, g.exitCode]), shot: await shot(page, 'P4-syntax-error') }
})

// P5: two people save the same scenario at the same time
probe('P5', async () => {
  const s = (await api(page, 'POST', '/api/v1/scenarios', { name: `Concurrent ${stamp}`, script: script('export default function () {}') })).body.id
  const other = await session()
  const [a, b] = await Promise.all([
    api(page, 'POST', `/api/v1/scenarios/${s}/versions`, { script: script('// edit A', 'export default function () {}'), basedOnVersion: 1 }),
    api(other, 'POST', `/api/v1/scenarios/${s}/versions`, { script: script('// edit B', 'export default function () {}'), basedOnVersion: 1 }),
  ])
  const latest = (await api(page, 'GET', `/api/v1/scenarios/${s}`)).body.latestVersion.version
  return { a: [a.status, a.body?.version?.version ?? a.body?.detail], b: [b.status, b.body?.version?.version ?? b.body?.detail], latest }
})

// P6: markup and very long text in names
probe('P6', async () => {
  const xss = await api(page, 'POST', '/api/v1/scenarios', { name: `<img src=x onerror="document.title='XSS'"> ${stamp}`, description: '<script>alert(1)</script>', script: script('export default function () {}') })
  const long = await api(page, 'POST', '/api/v1/scenarios', { name: 'L'.repeat(300), script: script('export default function () {}') })
  const long200 = await api(page, 'POST', '/api/v1/scenarios', { name: `${'Long name '.repeat(19)}${stamp}`, script: script('export default function () {}') })
  let dialog = false
  page.on('dialog', async (d) => ((dialog = true), await d.dismiss()))
  await page.goto(BASE + '/scenarios')
  await sleep(1500)
  const narrow = await session({ width: 360, height: 800 })
  await narrow.goto(BASE + '/scenarios')
  await sleep(1500)
  const overflow = await narrow.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
  return {
    markup: { status: xss.status, titleAfter: await page.title(), dialog },
    name300: { status: long.status, message: long.body?.errors?.[0]?.message ?? long.body?.detail },
    name200: long200.status,
    overflowAt360: overflow,
    shots: [await shot(page, 'P6-names'), await shot(narrow, 'P6-names-360')],
  }
})

// P7: cancel the same run twice at once
probe('P7', async () => {
  const r = await api(page, 'POST', '/api/v1/runs', run(base, { durationSec: 60 }))
  await sleep(6000)
  const [a, b] = await Promise.all([api(page, 'POST', `/api/v1/runs/${r.body.runId}/cancel`), api(page, 'POST', `/api/v1/runs/${r.body.runId}/cancel`)])
  const end = await waitEnd(page, r.body.runId, 30)
  return { runId: r.body.runId, answers: [a.status, b.status], final: end.run.status }
})

// P8: how a FAILED run explains itself (run 7 of cycle 1 failed with DEF-01)
probe('P8', async () => {
  await page.goto(BASE + '/runs/7')
  await sleep(1500)
  return { text: (await page.getByRole('main').innerText()).slice(0, 600), shot: await shot(page, 'P8-failed-run') }
})

// P9: all workers busy, then a new start
probe('P9', async () => {
  const def01 = []
  const big = await startRun(page, run(base, { workers: 4, profile: { type: 'constant-vus', vus: 4 }, durationSec: 60 }), def01)
  await sleep(2000)
  const bigStatus = (await api(page, 'GET', `/api/v1/runs/${big.body.runId}`)).body.run.status
  const second = await api(page, 'POST', '/api/v1/runs', run(base))
  await page.goto(BASE + `/runs/new?scenario=${base}`)
  await page.getByRole('combobox', { name: 'Scenario' }).waitFor()
  await sleep(1500)
  const hint = await page.getByText(/free now/).innerText()
  const s = await shot(page, 'P9-no-free-workers')
  await api(page, 'POST', `/api/v1/runs/${big.body.runId}/cancel`)
  if (second.status === 202) await api(page, 'POST', `/api/v1/runs/${second.body.runId}/cancel`)
  return { def01, first: [big.status, bigStatus], second: [second.status, second.body?.detail], hint, shot: s }
})

for (const [id, fn] of Object.entries(probes)) {
  if (only.length && !only.includes(id)) continue
  const started = Date.now()
  try {
    results[id] = { at: new Date().toISOString(), ms: Date.now() - started, observed: await fn() }
    results[id].ms = Date.now() - started
    console.log(id, JSON.stringify(results[id].observed).slice(0, 400))
  } catch (e) {
    results[id] = { at: new Date().toISOString(), error: String(e).slice(0, 500) }
    console.log(id, 'ERROR', String(e).slice(0, 300))
  }
  writeFileSync(file, JSON.stringify(results, null, 2))
}
await browser.close()
