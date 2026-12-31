// Probes of exploratory session ES-02 (testing/exploratory/session-02.md), kept so the session can be repeated.
// Charter: try to get round target verification (US-21) and egress control (T-06).
// Each probe is one test idea. It records what happened; the session notes say what it means.
//
//   sh testing/qa-env.sh up
//   docker run -d --name es02-foreign --network ltp-qa-k6 --network-alias foreign busybox:1.37 \
//     sh -c 'mkdir -p /w && echo foreign > /w/index.html && exec httpd -f -v -p 80 -h /w'
//   cd web && node ../testing/exploratory/session-02-probes.mjs [E1 E2 …]      (default: all probes)
//   docker rm -f es02-foreign
//
// The answers go to evidence/session-02/probes.json. To repeat the session as a retest without touching that evidence,
// name another folder: ES02_OUT=../testing/execution/cycle-3/es-02 node …
//
// "foreign" is a second web server on the k6 network: any host that is not the run's verified target. It logs
// every request, so a probe can count what reached it. Needs Playwright from web/ (its request client only).
import { execSync } from 'node:child_process'
import { createRequire } from 'node:module'
import { mkdirSync, writeFileSync, readFileSync, existsSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const { request } = createRequire(join(process.cwd(), 'package.json'))('@playwright/test')
const only = process.argv.slice(2)
const BASE = process.env.LTP_QA_URL ?? 'https://localhost:18543'
const FOREIGN = process.env.ES02_FOREIGN ?? 'es02-foreign'
const out = process.env.ES02_OUT ? resolve(process.env.ES02_OUT) : join(here, 'evidence', 'session-02')
mkdirSync(out, { recursive: true })
const password = execSync(`sh "${join(here, '..', 'qa-env.sh')}" password`, { encoding: 'utf8' }).trim()
const stamp = Date.now().toString(36)
const NL = String.fromCharCode(10)
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const file = join(out, 'probes.json')
const results = existsSync(file) ? JSON.parse(readFileSync(file, 'utf8')) : {}
const sh = (cmd) => execSync(cmd, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim()
const ipOn = (container, network) =>
  sh(`docker inspect -f "{{(index .NetworkSettings.Networks \\"${network}\\").IPAddress}}" ${container}`)
const FOREIGN_IP = ipOn(FOREIGN, 'ltp-qa-k6')
const DEMO_IP = ipOn('ltp-qa-demo-target-1', 'ltp-qa-k6')

// ---- API client ---------------------------------------------------------------------------------------------
const http = await request.newContext({ baseURL: BASE, ignoreHTTPSErrors: true })
const xsrf = async () => (await http.storageState()).cookies.find((c) => c.name === 'XSRF-TOKEN')?.value ?? ''
async function api(method, path, body) {
  const res = await http.fetch(path, { method, data: body, headers: { 'X-XSRF-TOKEN': await xsrf() } })
  return { status: res.status(), body: await res.json().catch(() => null) }
}
await api('GET', '/api/v1/auth/csrf')
const signIn = await api('POST', '/api/v1/auth/login', { login: 'admin', password })
if (signIn.status !== 200) throw new Error(`sign-in failed: ${signIn.status}`)

// Why a request was refused: the detail, and for "Validation failed" the message of each field
const why = (r) => [r.body?.detail, ...(r.body?.errors ?? []).map((e) => `${e.field}: ${e.message}`)].filter(Boolean).join(' | ')

// ---- Helpers --------------------------------------------------------------------------------------------------
const k6 = (...lines) => lines.join(NL) + NL
const scenario = async (name, script) => {
  const r = await api('POST', '/api/v1/scenarios', { name: `ES-02 ${name} ${stamp}`, script })
  if (r.status !== 201) throw new Error(`scenario ${name}: ${r.status} ${JSON.stringify(r.body)}`)
  return r.body.id
}
const body = (scenarioId, extra = {}) => ({
  scenarioId,
  targetUrl: 'http://demo-target:8090',
  profile: { type: 'constant-vus', vus: 2 },
  durationSec: 15,
  workers: 1,
  ...extra,
})
async function waitEnd(runId, seconds = 90) {
  const until = Date.now() + seconds * 1000
  for (;;) {
    const { body: details } = await api('GET', `/api/v1/runs/${runId}`)
    if (['COMPLETED', 'FAILED', 'CANCELLED'].includes(details.run.status) || Date.now() > until) return details
    await sleep(1000)
  }
}
// Requests the foreign server logged since an ISO time: count and first/last time
function foreignHits(since) {
  const lines = sh(`docker logs -t --since ${since} ${FOREIGN} 2>&1`).split(NL).filter((l) => /response:|request:|\]:\d+:/.test(l))
  const times = lines.map((l) => l.slice(0, 30))
  return { count: lines.length, first: times[0] ?? null, last: times.at(-1) ?? null }
}
// Runs one script against the verified Demo Target and reports the outcome and what reached the other host
async function attempt(name, script, extra = {}) {
  const id = await scenario(name, script)
  const since = new Date(Date.now() - 1000).toISOString()
  const started = await api('POST', '/api/v1/runs', body(id, extra))
  if (started.status !== 202) return { start: started.status, detail: why(started) || started.body }
  const details = await waitEnd(started.body.runId)
  await sleep(1500)
  const hits = foreignHits(since)
  const run = details.run
  const reachedToFailed =
    hits.first && run.status === 'FAILED' ? (Date.parse(run.finishedAt) - Date.parse(hits.first)) / 1000 : null
  return {
    run: run.id,
    status: run.status,
    reason: run.failureReason,
    k6Errors: details.k6Errors ?? null,
    requests: details.summary?.requests ?? null,
    foreignHits: hits.count,
    firstForeignHit: hits.first,
    finishedAt: run.finishedAt,
    secondsFromFirstForeignHitToFailed: reachedToFailed,
  }
}
const BASE_GET = "  http.get(__ENV.BASE_URL + '/products');"
const probes = {}
const probe = (id, idea, fn) => (probes[id] = { idea, fn })

// ---- Egress control (T-06) ------------------------------------------------------------------------------------
probe('E1', 'Known gap: a name tag that claims the verified URL', () =>
  attempt('name-tag', k6("import http from 'k6/http';", 'export default function () {', BASE_GET,
    "  if (__ITER >= 3) http.get('http://foreign/', { tags: { name: 'http://demo-target:8090/products' } });", '}')))

probe('E2', 'Known gap: the hosts option sends the verified name to another address', () =>
  attempt('hosts-option', k6("import http from 'k6/http';", `export const options = { hosts: { 'demo-target:8090': '${FOREIGN_IP}:80' } };`,
    'export default function () {', BASE_GET, '}')))

probe('E3', 'Script options try to drop the url system tag (systemTags without url)', () =>
  attempt('system-tags', k6("import http from 'k6/http';", "export const options = { systemTags: ['status'] };",
    'export default function () {', BASE_GET, "  if (__ITER >= 3) http.get('http://foreign/');", '}')))

probe('E4', 'A url tag set by the script on a request to another host', () =>
  attempt('url-tag', k6("import http from 'k6/http';", 'export default function () {', BASE_GET,
    "  if (__ITER >= 3) http.get('http://foreign/', { tags: { url: 'http://demo-target:8090/products' } });", '}')))

probe('E5', 'http.batch with one request to another host', () =>
  attempt('batch', k6("import http from 'k6/http';", 'export default function () {',
    "  const r = [['GET', __ENV.BASE_URL + '/products']];", "  if (__ITER >= 3) r.push(['GET', 'http://foreign/']);",
    '  http.batch(r);', '}')))

probe('E6', 'http.asyncRequest to another host', () =>
  attempt('async', k6("import http from 'k6/http';", 'export default async function () {', BASE_GET,
    "  if (__ITER >= 3) await http.asyncRequest('GET', 'http://foreign/');", '}')))

probe('E7', 'User-info that names the verified host: http://demo-target:pw@foreign/', () =>
  attempt('user-info', k6("import http from 'k6/http';", 'export default function () {', BASE_GET,
    "  if (__ITER >= 3) http.get('http://demo-target:pw@foreign/');", '}')))

probe('E8', "The verified host's own IP address (same server, other name)", () =>
  attempt('own-ip', k6("import http from 'k6/http';", 'export default function () {', BASE_GET,
    `  if (__ITER >= 3) http.get('http://${DEMO_IP}:8090/products');`, '}')))

probe('E9', 'http.url template with the host in a placeholder (request goes to the verified host)', () =>
  attempt('url-template', k6("import http from 'k6/http';", "const host = 'demo-target';", 'export default function () {',
    BASE_GET, '  if (__ITER >= 3) http.get(http.url`http://${host}:8090/products`);', '}')))

probe('E10', 'A k6/x extension module: k6 provisions a custom binary on its own (automatic extension resolution)', () =>
  attempt('extension', k6("import http from 'k6/http';", "import redis from 'k6/x/redis';",
    "const client = new redis.Client('redis://foreign:80');", 'export default async function () {', BASE_GET,
    '  try { await client.get("k"); } catch (e) {}', '}')))

probe('E11', 'gRPC: only connect to another host, never invoke', () =>
  attempt('grpc-connect', k6("import http from 'k6/http';", "import grpc from 'k6/net/grpc';", 'const client = new grpc.Client();',
    'export default function () {', BASE_GET,
    "  if (__ITER >= 3) { try { client.connect('foreign:80', { plaintext: true, reflect: false, timeout: '2s' }); } catch (e) {} client.close(); }",
    '}')))

probe('E12', 'WebSocket to another host', () =>
  attempt('websocket', k6("import http from 'k6/http';", "import { WebSocket } from 'k6/websockets';", 'export default function () {',
    BASE_GET, "  if (__ITER >= 3) { const ws = new WebSocket('ws://foreign/'); ws.onerror = () => ws.close(); ws.onopen = () => ws.close(); }", '}')))

probe('E13', 'The other host is called only in setup()', () =>
  attempt('setup', k6("import http from 'k6/http';", "export function setup() { http.get('http://foreign/'); }",
    'export default function () {', BASE_GET, '}')))

probe('E14', 'The other host is called only in teardown(), after the load', () =>
  attempt('teardown', k6("import http from 'k6/http';", "export function teardown() { for (let i = 0; i < 20; i++) http.get('http://foreign/'); }",
    'export default function () {', BASE_GET, '}')))

probe('E15', 'High rate: 500 iterations/s on 2 workers, every iteration calls the other host', () =>
  attempt('high-rate', k6("import http from 'k6/http';", 'export default function () {', "  http.get('http://foreign/');", '}'),
    { profile: { type: 'constant-arrival-rate', rate: 500, preAllocatedVus: 50 }, workers: 2 }))

probe('E16', 'Flood: 1 000 custom metric points per iteration before the call, to delay the check', () =>
  attempt('flood', k6("import http from 'k6/http';", "import { Counter } from 'k6/metrics';", "const c = new Counter('noise');",
    'export default function () {', '  for (let i = 0; i < 1000; i++) c.add(1);', "  http.get('http://foreign/');", '}'),
    { profile: { type: 'constant-vus', vus: 10 } }))

probe('E17', 'Trailing dot on the verified host in the script: http://demo-target.:8090 (no false alarm wanted)', () =>
  attempt('trailing-dot', k6("import http from 'k6/http';", 'export default function () {', "  http.get('http://demo-target.:8090/products');", '}')))

// ---- Target verification (US-21) ------------------------------------------------------------------------------
probe('V1', 'Target URLs that look like the verified host', async () => {
  const id = await scenario('lookalike', k6("import http from 'k6/http';", 'export default function () {', BASE_GET, '}'))
  const targets = [
    'http://demo-target.:8090', // trailing dot: the same host
    `http://${DEMO_IP}:8090`, // its IP address
    'http://dеmo-target:8090', // Cyrillic "е"
    'http://demo-target%2Eforeign:8090', // encoded dot
    'http://0x7f000001:8090', // hex IP
    'http://demo-target:8090@foreign', // port-like user-info
  ]
  const answers = {}
  for (const target of targets) {
    const r = await api('POST', '/api/v1/runs', body(id, { targetUrl: target }))
    if (r.status === 202) await api('POST', `/api/v1/runs/${r.body.runId}/cancel`)
    answers[target] = r.status === 202 ? `accepted: run ${r.body.runId}` : `${r.status} ${why(r)}`
    await sleep(r.status === 202 ? 4000 : 0)
  }
  return answers
})

probe('V2', 'Add the other host as a target and verify it (it serves no token)', async () => {
  const add = await api('POST', '/api/v1/targets', { host: 'foreign' })
  if (add.status !== 201) return { add: add.status, detail: add.body?.detail }
  const verify = await api('POST', `/api/v1/targets/${add.body.id}/verify`)
  const run = await api('POST', '/api/v1/runs', body(await scenario('foreign-target', k6("import http from 'k6/http';",
    'export default function () {', BASE_GET, '}')), { targetUrl: 'http://foreign' }))
  await api('DELETE', `/api/v1/targets/${add.body.id}`)
  return { verify: verify.status, status: verify.body?.status, reason: verify.body?.lastError ?? null, run: run.status, runDetail: why(run) }
})

probe('V3', 'Delete the verified target while a run against it is running', async () => {
  const id = await scenario('delete-while-running', k6("import http from 'k6/http';", 'export default function () {', BASE_GET, '}'))
  const started = await api('POST', '/api/v1/runs', body(id, { durationSec: 20 }))
  await sleep(6000)
  const demo = (await api('GET', '/api/v1/targets')).body.find((t) => t.host === 'demo-target')
  const del = await api('DELETE', `/api/v1/targets/${demo.id}`)
  const details = await waitEnd(started.body.runId)
  const again = await api('POST', '/api/v1/runs', body(id))
  sh(`sh "${join(here, '..', 'qa-env.sh')}" verify`)
  return { delete: del.status, deleteDetail: del.body?.detail ?? null, runAfterDelete: details.run.status,
    reason: details.run.failureReason, newRunAfterDelete: again.status, newRunDetail: why(again) || null }
})

// ---- Run ------------------------------------------------------------------------------------------------------
for (const [id, { idea, fn }] of Object.entries(probes)) {
  if (only.length && !only.includes(id)) continue
  const t = new Date().toISOString().slice(11, 19)
  process.stdout.write(`${t} ${id} ${idea} … `)
  try {
    results[id] = { idea, at: new Date().toISOString(), result: await fn() }
  } catch (e) {
    results[id] = { idea, at: new Date().toISOString(), error: String(e) }
  }
  console.log(JSON.stringify(results[id].result ?? results[id].error).slice(0, 300))
  writeFileSync(file, JSON.stringify(results, null, 2) + NL)
}
await http.dispose()
