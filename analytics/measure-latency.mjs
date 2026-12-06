// Measures the real-time path of US-09 end to end (analytics/README.md#measurements), as NFR-01's check
// asks: a 10-minute run on 4 workers, watched in a real browser through Caddy with EventSource, as the run
// page does. For every pushed second:
//   worker → browser   received in the browser − first worker report of that second (NFR-01: ≤ 2 s)
//   server             emittedAt − first worker report (closing rule + aggregation + hub)
//   transport          received in the browser − emittedAt (Caddy, TLS, HTTP/2, browser)
// It also counts `second-updated` events (seconds written again after a late report), the overview pushes,
// and reports the stream's response headers (no compression, no buffering by the proxy).
// Docker Desktop and the browser read the same host clock; a drift of a few ms is within the noise.
//
//   cd web && node ../analytics/measure-latency.mjs [clients] [durationSec]
//
// Needs the QA environment (sh testing/qa-env.sh up) and Playwright from web/. Writes the summary (over all
// clients) and the first client's samples to analytics/results/latency-<timestamp>.json.
import { execSync } from 'node:child_process'
import { mkdirSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const { chromium } = createRequire(join(process.cwd(), 'package.json'))('@playwright/test')
const BASE = process.env.LTP_QA_URL ?? 'https://localhost:18543'
const CLIENTS = Number(process.argv[2] ?? 20)
const DURATION = Number(process.argv[3] ?? 600)
const password = execSync(`sh "${join(here, '..', 'testing', 'qa-env.sh')}" password`, { encoding: 'utf8' }).trim()
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

const browser = await chromium.launch()
const context = await browser.newContext({ ignoreHTTPSErrors: true })
const page = await context.newPage()
await page.goto(BASE + '/login')
await page.getByLabel('Login').fill('admin')
await page.getByLabel('Password', { exact: true }).fill(password)
await page.getByRole('button', { name: /sign in/i }).click()
await page.waitForURL((url) => !url.pathname.startsWith('/login'))

async function api(method, path, body) {
  const xsrf = (await context.cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value
  const res = await page.request.fetch(BASE + path, { method, data: body, headers: { 'X-XSRF-TOKEN': xsrf ?? '' } })
  return { status: res.status(), body: await res.json().catch(() => null) }
}

const workers = (await api('GET', '/api/v1/workers')).body.filter((w) => w.status === 'ONLINE').length
if (workers < 4) throw new Error(`Needs 4 ONLINE workers, found ${workers}`)
const script = ["import http from 'k6/http';", 'export default function () {', "  http.get(__ENV.BASE_URL + '/');", '}', ''].join('\n')
const scenario = (await api('POST', '/api/v1/scenarios', { name: `Latency ${Date.now().toString(36)}`, script })).body.id
const started = await api('POST', '/api/v1/runs', {
  scenarioId: scenario,
  targetUrl: 'http://demo-target:8090',
  profile: { type: 'constant-vus', vus: 20 },
  durationSec: DURATION,
  workers: 4,
})
if (started.status !== 202) throw new Error(`Run not started: ${JSON.stringify(started.body)}`)
const runId = started.body.runId

// The stream's response headers: what Caddy passes on (no Content-Encoding, no buffering)
const headers = await page.evaluate(async (runId) => {
  const abort = new AbortController()
  const res = await fetch(`/api/v1/runs/${runId}/stream`, { signal: abort.signal })
  const picked = Object.fromEntries(
    ['content-type', 'content-encoding', 'cache-control', 'x-accel-buffering'].map((h) => [h, res.headers.get(h)]),
  )
  abort.abort()
  return { status: res.status, ...picked }
}, runId)

// `clients` run streams and one overview stream, opened in the page as the UI opens them
await page.evaluate(
  ({ runId, clients }) => {
    const log = (window.__ltp = { seconds: [], updated: 0, statuses: 0, overview: [], summaryAt: null, opened: 0 })
    for (let i = 0; i < clients; i++) {
      const source = new EventSource(`/api/v1/runs/${runId}/stream`)
      source.onopen = () => (log.opened += 1)
      source.addEventListener('second', (e) => {
        const data = JSON.parse(e.data)
        log.seconds.push({
          client: i,
          second: data.metrics.second,
          receivedAt: Date.now(),
          workerReportedAt: Date.parse(data.workerReportedAt),
          closedAt: Date.parse(data.closedAt),
          emittedAt: Date.parse(data.emittedAt),
          workers: data.metrics.workers,
        })
      })
      source.addEventListener('second-updated', () => (log.updated += 1))
      source.addEventListener('status', () => (log.statuses += 1))
      source.addEventListener('summary', () => {
        log.summaryAt ??= Date.now()
        source.close()
      })
    }
    const overview = new EventSource('/api/v1/live/overview/stream')
    overview.addEventListener('overview', (e) => {
      const data = JSON.parse(e.data)
      log.overview.push({ receivedAt: Date.now(), at: Date.parse(data.at), rps: data.last10s.rps })
    })
  },
  { runId, clients: CLIENTS },
)

for (const until = Date.now() + (DURATION + 120) * 1000; Date.now() < until; await sleep(1000)) {
  if (await page.evaluate(() => window.__ltp.summaryAt !== null)) break
}
await sleep(2000)
const log = await page.evaluate(() => window.__ltp)
await browser.close()

const percentile = (values, p) => {
  const sorted = [...values].sort((a, b) => a - b)
  return sorted[Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1)]
}
const stats = (values) => ({
  n: values.length,
  p50: percentile(values, 50),
  p95: percentile(values, 95),
  max: Math.max(...values),
})
const samples = log.seconds
const overviewGaps = log.overview.slice(1).map((o, i) => o.receivedAt - log.overview[i].receivedAt)
const summary = {
  executedAt: new Date().toISOString(),
  base: BASE,
  runId,
  workers: 4,
  durationSec: DURATION,
  clients: CLIENTS,
  streamsOpened: log.opened,
  streamHeaders: headers,
  secondsPerClient: samples.length / CLIENTS,
  secondUpdatedEvents: log.updated,
  statusEvents: log.statuses,
  summaryReceived: log.summaryAt !== null,
  delayMs: {
    workerToBrowser: stats(samples.map((s) => s.receivedAt - s.workerReportedAt)),
    server: stats(samples.map((s) => s.emittedAt - s.workerReportedAt)),
    transport: stats(samples.map((s) => s.receivedAt - s.emittedAt)),
  },
  secondsWithFewerWorkers: new Set(samples.filter((s) => s.workers < 4).map((s) => s.second)).size,
  overview: { events: log.overview.length, gapMs: overviewGaps.length ? stats(overviewGaps) : null },
  nfr01Met: percentile(samples.map((s) => s.receivedAt - s.workerReportedAt), 95) <= 2000,
}
mkdirSync(join(here, 'results'), { recursive: true })
const file = join(here, 'results', `latency-${summary.executedAt.replace(/[:.]/g, '-')}.json`)
// The summary covers every client; the file keeps the first client's samples only, so it stays small
const kept = samples.filter((s) => s.client === 0)
writeFileSync(file, JSON.stringify({ summary, samples: kept, overview: log.overview }) + '\n')
console.log(JSON.stringify(summary, null, 2))
console.log(`Samples: ${file}`)
