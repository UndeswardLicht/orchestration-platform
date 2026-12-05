// Cycle 2: retests of the defects that no manual case covers on its own (testing/execution/cycle-2.md).
//   DEF-04  /runs/new?scenario=abc, then Start run: "Choose a scenario." instead of "Must not be null."
//   DEF-08  a run whose requests all fail (closed port of the allowed host): warning above the results
//   HE-10   the audit log at 1 280 px: the login in the Who column stays on one line
// Records what it saw in retest.json and takes screenshots next to it; the verdict is in cycle-2.md.
//
//   cd web && node ../testing/execution/cycle-2/retest.mjs
//
// Needs the QA environment (sh testing/qa-env.sh up) and Playwright from web/.
import { execSync } from 'node:child_process'
import { createRequire } from 'node:module'
import { writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const { chromium } = createRequire(join(process.cwd(), 'package.json'))('@playwright/test')
const BASE = process.env.LTP_QA_URL ?? 'https://localhost:18543'
const password = execSync(`sh "${join(here, '..', '..', 'qa-env.sh')}" password`, { encoding: 'utf8' }).trim()
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

const browser = await chromium.launch()
const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport: { width: 1280, height: 900 } })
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
const shot = async (name) => (await page.screenshot({ path: join(here, `${name}.png`), fullPage: true }), `${name}.png`)
const result = { executedAt: new Date().toISOString() }

// DEF-04
await page.goto(BASE + '/runs/new?scenario=abc')
await page.getByRole('button', { name: 'Start run' }).click()
await sleep(1000)
result['DEF-04'] = {
  url: page.url(),
  scenarioError: await page.locator('.mantine-InputWrapper-error').allInnerTexts(),
  shot: await shot('DEF-04-retest'),
}

// DEF-08: every request goes to a port where nothing listens, so all of them fail
const script = ["import http from 'k6/http';", 'export default function () {', "  http.get(__ENV.BASE_URL + '/products');", '}', ''].join('\n')
const scenario = (await api('POST', '/api/v1/scenarios', { name: `Retest DEF-08 ${Date.now().toString(36)}`, script })).body.id
const started = await api('POST', '/api/v1/runs', {
  scenarioId: scenario,
  targetUrl: 'http://demo-target:9999',
  profile: { type: 'constant-vus', vus: 2 },
  durationSec: 20,
  workers: 1,
})
const runId = started.body.runId
let details
for (const until = Date.now() + 120_000; Date.now() < until; await sleep(2000)) {
  details = (await api('GET', `/api/v1/runs/${runId}`)).body
  if (['COMPLETED', 'FAILED', 'CANCELLED'].includes(details.run.status)) break
}
await page.goto(BASE + `/runs/${runId}`)
await page.getByRole('heading', { name: `Run #${runId}` }).waitFor()
await sleep(1500)
result['DEF-08'] = {
  runId,
  status: details.run.status,
  requests: details.summary?.requests,
  errorRate: details.summary?.errorRate,
  p95: details.summary?.p95,
  alerts: await page.getByRole('alert').allInnerTexts(),
  shot: await shot('DEF-08-retest'),
}

// HE-10
await page.goto(BASE + '/audit')
await page.getByRole('table').waitFor()
const who = page.locator('tbody tr td:nth-child(3)').first()
result['HE-10'] = {
  text: await who.innerText(),
  heightPx: (await who.boundingBox())?.height,
  lineHeightPx: await who.evaluate((el) => parseFloat(getComputedStyle(el).lineHeight) || null),
  whiteSpace: await who.evaluate((el) => getComputedStyle(el).whiteSpace),
  shot: await shot('HE-10-retest'),
}

writeFileSync(join(here, 'retest.json'), JSON.stringify(result, null, 1))
console.log(JSON.stringify(result, null, 1))
await browser.close()
