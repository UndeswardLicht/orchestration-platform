// Probes of exploratory session ES-03 (testing/exploratory/session-03.md), kept so the session can be repeated.
// Charter: restart the Control Service at bad moments; ask the gate, and change baseline and rules, while a run goes.
// Each probe is one test idea. It records what happened; the session notes say what it means.
//
//   sh testing/qa-env.sh up
//   cd web && node ../testing/exploratory/session-03-probes.mjs [R1 G1 …]      (default: all probes, about 20 min)
//
// It restarts only the container of the Control Service: the database of the QA stack is in memory. The answers go to
// evidence/session-03/probes.json, or to the folder ES03_OUT. Needs Playwright from web/, Docker, and sh, curl, jq (R7).
import { execSync, spawn } from 'node:child_process'
import { createRequire } from 'node:module'
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const { chromium, request } = createRequire(join(process.cwd(), 'package.json'))('@playwright/test')
const only = process.argv.slice(2)
const BASE = process.env.LTP_QA_URL ?? 'https://localhost:18543'
const CONTROL = 'ltp-qa-control-1'
const TARGET = 'http://demo-target:8090'
const out = process.env.ES03_OUT ? resolve(process.env.ES03_OUT) : join(here, 'evidence', 'session-03')
mkdirSync(out, { recursive: true })
const file = join(out, 'probes.json')
const results = existsSync(file) ? JSON.parse(readFileSync(file, 'utf8')) : {}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const sh = (cmd) => execSync(cmd, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] }).trim()
const password = sh(`sh "${join(here, '..', 'qa-env.sh')}" password`)
const stamp = Date.now().toString(36)
const ENDED = ['COMPLETED', 'FAILED', 'CANCELLED']
const seconds = (from, to = Date.now()) => Math.round((to - from) / 100) / 10

// ---- API client: signs in again when the session is gone, and says so -------------------------------------------
const http = await request.newContext({ baseURL: BASE, ignoreHTTPSErrors: true })
let signIns = 0
async function call(method, path, body) {
  const xsrf = (await http.storageState()).cookies.find((c) => c.name === 'XSRF-TOKEN')?.value ?? ''
  const res = await http.fetch(path, { method, data: body, headers: { 'X-XSRF-TOKEN': xsrf }, timeout: 10_000 }).catch((e) => e)
  if (res instanceof Error) return { status: 0, body: null }
  return { status: res.status(), body: await res.json().catch(() => null) }
}
async function signIn() {
  await call('GET', '/api/v1/auth/csrf')
  const answer = await call('POST', '/api/v1/auth/login', { login: 'admin', password })
  if (answer.status === 200) signIns++
  return answer.status
}
async function api(method, path, body) {
  const answer = await call(method, path, body)
  if (answer.status !== 401) return answer
  await signIn()
  return call(method, path, body)
}
if ((await signIn()) !== 200) throw new Error('sign-in failed')
const why = (r) => [r.body?.detail, ...(r.body?.errors ?? []).map((e) => `${e.field}: ${e.message}`)].filter(Boolean).join(' | ')

// ---- Helpers --------------------------------------------------------------------------------------------------------
const SCRIPT = "import http from 'k6/http';\nexport default function () {\n  http.get(__ENV.BASE_URL + '/products');\n}\n"
const scenario = async (name) => {
  const r = await api('POST', '/api/v1/scenarios', { name: `ES-03 ${name} ${stamp}`, script: SCRIPT })
  if (r.status !== 201) throw new Error(`scenario: ${r.status} ${why(r)}`)
  return r.body.id
}
const details = async (id) => (await api('GET', `/api/v1/runs/${id}`)).body
async function start(scenarioId, durationSec, workers = 2) {
  const until = Date.now() + 90_000
  for (;;) {
    const r = await api('POST', '/api/v1/runs', {
      scenarioId, targetUrl: TARGET, durationSec, workers,
      profile: { type: 'constant-arrival-rate', rate: 20, preAllocatedVus: 5, maxVus: 20 },
    })
    if (r.status === 202) return r.body.runId
    if (r.status !== 409 || Date.now() > until) throw new Error(`start: ${r.status} ${why(r)}`)
    await sleep(1000)
  }
}
/** Waits for one of the states; every status it saw on the way, with the seconds since the call. */
async function waitFor(id, states, limit = 240) {
  const from = Date.now()
  const seen = []
  for (;;) {
    const d = await details(id)
    const now = d?.run ? `${d.run.status}/${d.run.verdict}` : 'no answer'
    if (seen.at(-1)?.state !== now) seen.push({ state: now, after: seconds(from) })
    if (d?.run && states.includes(d.run.status)) return { d, seen }
    if (seconds(from) > limit) return { d, seen, timeout: true }
    await sleep(250)
  }
}
async function verdict(id, limit = 30) {
  const from = Date.now()
  for (;;) {
    const d = await details(id)
    if ((d?.run && d.run.verdict !== 'PENDING') || seconds(from) > limit) return d
    await sleep(500)
  }
}
/** Restarts the Control Service (`docker restart`, as a deployment does), or stops it for `down` more seconds. */
async function restart({ down = 0, crash = false } = {}) {
  const at = Date.now()
  sh(`docker ${crash ? 'kill' : 'stop'} ${CONTROL}`)
  const stopped = Date.now()
  await sleep(down * 1000)
  sh(`docker start ${CONTROL}`)
  for (;;) {
    if ((await call('GET', '/api/v1/auth/csrf')).status < 500 && sh(`docker inspect -f "{{.State.Health.Status}}" ${CONTROL}`) === 'healthy') break
    if ((await call('GET', '/api/v1/auth/me')).status === 401) break
    await sleep(250)
  }
  return { at: new Date(at).toISOString(), stopSec: seconds(at, stopped), downSec: seconds(at) }
}
/** What the services logged about it: workers given up, segments moved, results lost. */
function logged(since) {
  const lines = (name) => sh(`docker logs --since ${since} ${name} 2>&1 || true`).split('\n').flatMap((l) => {
    try { return [JSON.parse(l)] } catch { return [] }
  }).filter((l) => ['WARN', 'ERROR'].includes(l.log?.level))
  const short = (l) => `${l['@timestamp'].slice(11, 19)} ${l.log.level} ${String(l.message).slice(0, 260)}`
  const control = lines(CONTROL).filter((l) => !/SpringDoc|initSql/.test(l.message)).map(short)
  const workers = [1, 2, 3, 4].flatMap((n) => lines(`ltp-qa-worker-${n}`).map((l) => `w${n} ${short(l)}`))
    .filter((l) => !/Heartbeat of worker|Trying again/.test(l))
  return { control, workers }
}
const outcome = async (id) => {
  const d = await verdict(id)
  const all = (await api('GET', `/api/v1/runs/${id}/metrics`)).body
  const s = d.summary ?? {}
  return {
    run: id, status: d.run.status, verdict: d.run.verdict, reason: d.run.failureReason ?? null, note: d.run.note ?? null,
    reassigned: d.run.reassigned ?? null, plannedSec: d.run.durationSec,
    lastedSec: d.run.startedAt && d.run.finishedAt ? seconds(Date.parse(d.run.startedAt), Date.parse(d.run.finishedAt)) : null,
    segments: (d.segments ?? []).map((g) => `${g.status} attempt ${g.attempt ?? 1} ${g.workerName ?? g.worker ?? ''}`),
    summary: { reqs: s.reqs, rps: s.rps, p95: s.p95, seconds: s.seconds ?? s.durationSec },
    metricsKeys: all && !Array.isArray(all) ? Object.keys(all) : null,
  }
}

async function signedInPage(browser) {
  const page = await (await browser.newContext({ ignoreHTTPSErrors: true, viewport: { width: 1280, height: 900 } })).newPage()
  await page.goto(`${BASE}/login`)
  await page.getByLabel('Login').fill('admin')
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: /sign in/i }).click()
  await page.waitForURL((u) => !u.pathname.startsWith('/login'))
  return page
}

const probes = {}
const probe = (id, title, fn) => (probes[id] = { title, fn })

probe('R0', 'How long is the Control Service away, with nothing running and no page open; do sign-ins survive?', async () => {
  const before = (await call('GET', '/api/v1/auth/me')).status
  const r = await restart()
  const after = (await call('GET', '/api/v1/auth/me')).status
  await sleep(4000)
  const workers = (await api('GET', '/api/v1/workers')).body
  return { restart: r, me: { before, after }, workers: workers.map((w) => w.status), log: logged(r.at) }
})
probe('R1', 'Restart in the middle of a 60 s run on 2 of 4 workers, with the run page and the live overview open', async () => {
  const browser = await chromium.launch()
  const page = await signedInPage(browser)
  const context = page.context()
  const id = await start(await scenario('R1'), 60)
  await page.goto(`${BASE}/runs/${id}`)
  const live = await context.newPage()
  await live.goto(`${BASE}/live`)
  await waitFor(id, ['RUNNING'])
  await sleep(15_000)
  const watch = []
  const look = async () => {
    for (const [name, p] of [['run', page], ['live', live]]) {
      const state = `${new URL(p.url()).pathname} | ${(await p.locator('[role=alert], [role=status]').allInnerTexts().catch(() => [])).join(' / ').replace(/\s+/g, ' ').slice(0, 260)}`
      if (watch.filter((w) => w.page === name).at(-1)?.state !== state) watch.push({ page: name, after: seconds(from), state })
    }
  }
  const from = Date.now()
  let going = true
  const watching = (async () => { while (going) { await look(); await sleep(300) } })()
  const shots = sleep(6000).then(async () => {
    await page.screenshot({ path: join(out, 'R1-run-page-while-down.png'), fullPage: true })
    await live.screenshot({ path: join(out, 'R1-live-while-down.png'), fullPage: true })
  })
  const r = await restart()
  await shots
  const { seen } = await waitFor(id, ENDED)
  await sleep(3000)
  await page.screenshot({ path: join(out, 'R1-run-page-after.png'), fullPage: true })
  await live.screenshot({ path: join(out, 'R1-live-after.png'), fullPage: true })
  going = false
  await watching
  await browser.close()
  return { restart: r, seen, outcome: await outcome(id), pages: watch, log: logged(r.at) }
})
probe('R2', 'The Control Service is away for 25 s more (a slow deployment) in the middle of a 90 s run', async () => {
  const id = await start(await scenario('R2'), 90)
  await waitFor(id, ['RUNNING'])
  await sleep(12_000)
  const r = await restart({ down: 25 })
  const { seen } = await waitFor(id, ENDED)
  return { restart: r, seen, outcome: await outcome(id), log: logged(r.at) }
})
probe('R3', 'k6 ends while the Control Service is away: a 20 s run with a baseline and a rule, stopped at second 14, back 25 s later', async () => {
  const { id, first } = await withBaseline('R3')
  const run = await start(id, 20)
  await waitFor(run, ['RUNNING'])
  await sleep(14_000)
  const r = await restart({ down: 25 })
  const { seen } = await waitFor(run, ENDED)
  const result = await outcome(run)
  const browser = await chromium.launch()
  const page = await signedInPage(browser)
  await page.goto(`${BASE}/runs/${run}`)
  await sleep(2500)
  await page.screenshot({ path: join(out, 'R3-run-page.png'), fullPage: true })
  const alerts = (await page.locator('[role=alert]').allInnerTexts()).map((t) => t.replace(/\s+/g, ' '))
  await browser.close()
  return { restart: r, seen, outcome: result, normalRun: (await outcome(first)).summary, gate: await gateOf(run), alerts, log: logged(r.at) }
})
probe('R4', 'Kill the service in the half second between COMPLETED and the verdict (up to 5 tries to hit it)', async () => {
  const { id } = await withBaseline('R4')
  const tries = []
  for (let i = 0; i < 5; i++) {
    const run = await start(id, 15)
    let d
    do { d = await details(run); await sleep(20) } while (!ENDED.includes(d?.run?.status))
    const r = await restart({ crash: true })
    await verdict(run)
    const gate = (await api('GET', `/api/v1/runs/${run}/gate`)).body
    const hit = Date.parse(gate.decidedAt) > Date.parse(r.at) + r.stopSec * 1000
    tries.push({ run, seenAtKill: `${d.run.status}/${d.run.verdict}`, killedAt: r.at, decidedAt: gate.decidedAt, decidedAfterRestart: hit, gate: gate.gate })
    if (hit) break
  }
  return { tries }
})
probe('R5', 'Restart right after Start run, while the run is QUEUED', async () => {
  const id = await start(await scenario('R5'), 30)
  const r = await restart()
  const { seen } = await waitFor(id, ENDED)
  return { restart: r, seen, outcome: await outcome(id), log: logged(r.at) }
})
probe('R6', 'Cancel a run and restart in the same second', async () => {
  const id = await start(await scenario('R6'), 60)
  await waitFor(id, ['RUNNING'])
  await sleep(5000)
  const cancel = (await api('POST', `/api/v1/runs/${id}/cancel`)).status
  const r = await restart()
  const { seen } = await waitFor(id, ENDED)
  const left = sh('docker ps --format "{{.Names}} {{.Image}}"').split('\n').filter((l) => /grafana\/k6/.test(l))
  return { cancel, restart: r, seen, outcome: await outcome(id), k6Left: left, log: logged(r.at) }
})
probe('R7', 'A pipeline waits with ltp-gate.sh (its default of 5 s between calls) while the Control Service restarts', async () => {
  const token = (await api('POST', '/api/v1/tokens', { name: `es-03-${stamp}`, expiry: 'DAYS_30' })).body.value
  const id = await scenario('R7')
  const gate = spawn('sh', [join(here, '..', '..', 'scripts', 'ltp-gate.sh'), '--scenario', id, '--target', TARGET, '--rate', 20,
    '--duration', 45, '--workers', 2, '--on-no-baseline', 'pass'].map(String), { env: { ...process.env, LTP_URL: BASE, LTP_TOKEN: token, LTP_INSECURE: '1' } })
  const from = Date.now()
  const lines = []
  gate.stderr.on('data', (d) => lines.push(`${seconds(from)} s: ${String(d).trim()}`))
  const exit = new Promise((r) => gate.on('close', r))
  await sleep(20_000)
  const r = await restart()
  return { exit: await exit, restart: r, lines, log: logged(r.at) }
})
probe('R8', 'The Control Service is killed (kill -9, no clean shutdown) in the middle of a 60 s run', async () => {
  const id = await start(await scenario('R8'), 60)
  await waitFor(id, ['RUNNING'])
  await sleep(15_000)
  const r = await restart({ crash: true })
  const { seen } = await waitFor(id, ENDED)
  return { restart: r, seen, outcome: await outcome(id), log: logged(r.at) }
})
const P95 = { metric: 'P95', operator: 'LTE', toleranceType: 'PERCENT', tolerance: 10, confirmRuns: 1 }
const ERRORS = { metric: 'ERROR_RATE', operator: 'LTE', toleranceType: 'ABSOLUTE', tolerance: 0.5, confirmRuns: 1 }
async function withBaseline(name) {
  const id = await scenario(name)
  const first = await start(id, 20, 1)
  await waitFor(first, ENDED)
  await verdict(first)
  const set = await api('POST', `/api/v1/runs/${first}/baseline`)
  // The first baseline of a scenario creates the two default rules (US-12)
  const rules = (await api('GET', `/api/v1/scenarios/${id}/rules`)).body
  const rule = (metric) => rules.find((x) => x.metric === metric)?.id
  return { id, first, set: set.status, p95: rule('P95'), errors: rule('ERROR_RATE') }
}
const gateOf = async (id) => {
  const r = await api('GET', `/api/v1/runs/${id}/gate`)
  return r.status === 200 ? `200 ${r.body.gate} (${r.body.runStatus}): ${r.body.reason}` : `${r.status} ${why(r)}`
}
probe('R9', 'Four restarts of 8 s and more in one 170 s run on 2 of 4 workers: is a busy worker taken for lost?', async () => {
  const id = await start(await scenario('R9'), 170)
  await waitFor(id, ['RUNNING'])
  const from = new Date().toISOString()
  const rounds = []
  for (let i = 0; i < 4; i++) {
    await sleep(8000)
    const r = await restart({ down: 6 })
    // How many k6 containers load the target at the same time: more than 2 means a segment runs twice
    let most = 0
    for (let n = 0; n < 24; n++) {
      most = Math.max(most, sh('docker ps --format "{{.Image}}"').split('\n').filter((l) => /grafana\/k6/.test(l)).length)
      await sleep(250)
    }
    const d = await details(id)
    rounds.push({ downSec: r.downSec, k6AtOnce: most, attempts: d.segments.map((g) => g.attempt) })
  }
  const { seen } = await waitFor(id, ENDED)
  return { rounds, seen, outcome: await outcome(id), log: logged(from) }
})
probe('R10', 'An ordinary restart (no extra wait) that begins 4 s before the end of a 20 s run, three times', async () => {
  const { id, first } = await withBaseline('R10')
  const tries = []
  for (let i = 0; i < 3; i++) {
    const run = await start(id, 20)
    await waitFor(run, ['RUNNING'])
    await sleep(16_000)
    const r = await restart()
    await waitFor(run, ENDED)
    const o = await outcome(run)
    tries.push({ run, downSec: r.downSec, status: o.status, verdict: o.verdict, reassigned: o.reassigned, segments: o.segments,
      secondsCounted: o.summary.seconds, lost: logged(r.at).workers.filter((l) => /are lost|end of segment/.test(l)) })
  }
  return { normalRun: (await outcome(first)).summary.seconds, tries }
})
// Added with the fix of DEF-17: longer than the workers keep trying (2 min), so these seconds are really gone
probe('R11', 'k6 ends while the Control Service is away, and it stays away for 3 min: more than the workers wait', async () => {
  const { id } = await withBaseline('R11')
  const run = await start(id, 20)
  await waitFor(run, ['RUNNING'])
  await sleep(14_000)
  const r = await restart({ down: 180 })
  const { seen } = await waitFor(run, ENDED)
  const result = await outcome(run)
  const browser = await chromium.launch()
  const page = await signedInPage(browser)
  await page.goto(`${BASE}/runs/${run}`)
  await sleep(2500)
  await page.screenshot({ path: join(out, 'R11-run-page.png'), fullPage: true })
  const alerts = (await page.locator('[role=alert]').allInnerTexts()).map((t) => t.replace(/\s+/g, ' '))
  await browser.close()
  return { restart: r, seen, outcome: result, gate: await gateOf(run), alerts, log: logged(r.at) }
})
probe('G1', 'Ask the gate at odd moments: right after the start, while RUNNING, while CANCELLING, right at the end; and for wrong ids', async () => {
  const { id, first } = await withBaseline('G1')
  const run = await start(id, 20, 1)
  const seen = []
  const from = Date.now()
  for (;;) {
    const g = await gateOf(run)
    if (seen.at(-1)?.gate !== g) seen.push({ after: seconds(from), gate: g })
    if (!g.includes('PENDING') || seconds(from) > 60) break
    await sleep(50)
  }
  const cancelled = await start(id, 60, 1)
  await waitFor(cancelled, ['RUNNING'])
  await api('POST', `/api/v1/runs/${cancelled}/cancel`)
  const whileCancelling = await gateOf(cancelled)
  await waitFor(cancelled, ENDED)
  await verdict(cancelled)
  const wrong = {}
  for (const x of ['0', '-1', '99999', 'abc', '1.5', '99999999999999999999']) wrong[x] = await gateOf(x)
  return { firstRun: await gateOf(first), seen, whileCancelling, cancelled: await gateOf(cancelled), wrong }
})
probe('B1', 'Set another run as the baseline while a run of the scenario goes', async () => {
  const { id, first } = await withBaseline('B1')
  const second = await start(id, 20, 1)
  await waitFor(second, ENDED)
  await verdict(second)
  const run = await start(id, 20, 1)
  await waitFor(run, ['RUNNING'])
  const itself = await api('POST', `/api/v1/runs/${run}/baseline`)
  const change = await api('POST', `/api/v1/runs/${second}/baseline`)
  await waitFor(run, ENDED)
  return { first, second, runningRunAsBaseline: `${itself.status} ${why(itself)}`, change: change.status, gate: (await verdict(run), await api('GET', `/api/v1/runs/${run}/gate`)).body }
})
probe('B2', 'Change, add and delete rules while a run goes; the verdict must use the rules as they are at the end', async () => {
  const { id, p95, errors } = await withBaseline('B2')
  const run = await start(id, 20, 1)
  await waitFor(run, ['RUNNING'])
  const put = await api('PUT', `/api/v1/scenarios/${id}/rules/${p95}`, { ...P95, tolerance: 400 })
  const del = await api('DELETE', `/api/v1/scenarios/${id}/rules/${errors}`)
  await waitFor(run, ENDED)
  const d = await verdict(run)
  const none = await start(id, 20, 1)
  await waitFor(none, ['RUNNING'])
  const deleted = []
  for (const rule of (await api('GET', `/api/v1/scenarios/${id}/rules`)).body) {
    const x = await api('DELETE', `/api/v1/scenarios/${id}/rules/${rule.id}`)
    deleted.push(`${rule.metric} ${x.status} ${why(x)}`)
  }
  await waitFor(none, ENDED)
  await verdict(none)
  return { put: put.status, putWhy: why(put), del: del.status, verdict: d.run.verdict, gate: await gateOf(run), deleted, allRulesDeleted: await gateOf(none) }
})
probe('B3', 'Set the baseline and change a rule again and again, at the same moment, while a run ends', async () => {
  const { id, first, errors } = await withBaseline('B3')
  const run = await start(id, 20, 1)
  await waitFor(run, ['RUNNING'])
  await sleep(17_000)
  const codes = {}
  const until = Date.now() + 9000
  let n = 0
  while (Date.now() < until) {
    const answers = await Promise.all([
      api('POST', `/api/v1/runs/${first}/baseline`),
      api('PUT', `/api/v1/scenarios/${id}/rules/${errors}`, { ...ERRORS, tolerance: 0.5 + (n++ % 5) / 10 }),
    ])
    answers.forEach((a, i) => { const k = `${['baseline', 'rule'][i]} ${a.status}`; codes[k] = (codes[k] ?? 0) + 1 })
  }
  await waitFor(run, ENDED)
  await verdict(run)
  const history = (await api('GET', `/api/v1/scenarios/${id}/baselines`)).body.length
  return { codes, baselineHistory: history, gate: await gateOf(run) }
})

async function run(id) {
  const { title, fn } = probes[id]
  const at = new Date().toISOString()
  const before = signIns
  let result, error
  try { result = await fn() } catch (e) { error = String(e.stack ?? e).slice(0, 600) }
  results[id] = { title, at, tookSec: seconds(Date.parse(at)), signedInAgain: signIns - before, ...(error ? { error } : { result }) }
  writeFileSync(file, JSON.stringify(results, null, 1) + '\n')
  console.log(`${at.slice(11, 19)} ${id} ${title}\n   ${error ?? JSON.stringify(result).slice(0, 2600)}`)
}
const chosen = Object.keys(probes).filter((id) => !only.length || only.includes(id))
// A restart needs the stack for itself; the gate, baseline and rule probes only read and write their own scenario
for (const id of chosen.filter((id) => id.startsWith('R'))) await run(id)
await Promise.all(chosen.filter((id) => !id.startsWith('R')).map(run))
await http.dispose()
