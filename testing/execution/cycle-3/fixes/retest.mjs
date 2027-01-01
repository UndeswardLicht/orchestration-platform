// Cycle 3: retests of the fixes that no manual case or ES-03 probe covers on its own (testing/execution/cycle-3.md).
//   DEF-15        the run chart in the dark theme: colour of the shading, screenshot
//   DEF-16        25 sign-outs with a page open: ERROR lines in the Control Service's log
//   HE-19 … HE-29 what the changed screens say, screenshots at 1 280 and 360 px
// Writes retest.json and the screenshots next to it. Restarts nothing.
//
//   sh testing/qa-env.sh up, then the demo data (testing/README.md)
//   cd web && node ../testing/execution/cycle-3/fixes/retest.mjs
import { execSync } from 'node:child_process'
import { createRequire } from 'node:module'
import { writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const { chromium } = createRequire(join(process.cwd(), 'package.json'))('@playwright/test')
const BASE = process.env.LTP_QA_URL ?? 'https://localhost:18543'
const sh = (cmd) => execSync(cmd, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'], maxBuffer: 1e9 }).trim()
const password = sh(`sh "${join(here, '..', '..', '..', 'qa-env.sh')}" password`)
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const oneLine = (text) => text.replace(/\s+/g, ' ').trim()
const result = { executedAt: new Date().toISOString() }

const browser = await chromium.launch()
async function signedIn(options = {}) {
  const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport: { width: 1280, height: 900 }, ...options })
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
const shot = async (page, name) => (await page.screenshot({ path: join(here, `${name}.png`), fullPage: true }), `${name}.png`)

// ---- DEF-16: first, while nothing else uses the stack ---------------------------------------------------------------
const since = new Date().toISOString()
const signOuts = 25
for (let i = 0; i < signOuts; i++) {
  const page = await signedIn()
  await page.goto(BASE + '/live')
  await page.getByText('Live', { exact: true }).first().waitFor()
  await page.getByRole('button', { name: /sign out/i }).click()
  await page.waitForURL(/\/login/)
  await page.context().close()
}
await sleep(2000)
const lines = sh(`docker logs --since ${since} ltp-qa-control-1 2>&1`).split('\n')
result['DEF-16'] = { signOuts, errorLines: lines.filter((l) => l.includes('"ERROR"') || l.includes('AuthorizationDenied')).length }

// ---- A new scenario: first run, baseline, and a run that breaks a rule ------------------------------------------------
const page = await signedIn()
const script = ["import http from 'k6/http';", 'export default function () {', "  http.get(__ENV.BASE_URL + '/products');", '}', ''].join('\n')
const scenario = (await api(page, 'POST', '/api/v1/scenarios', { name: `Retest cycle 3 ${Date.now().toString(36)}`, script })).body.id
async function start(durationSec, rate) {
  const started = await api(page, 'POST', '/api/v1/runs', {
    scenarioId: scenario, targetUrl: 'http://demo-target:8090', durationSec, workers: 1,
    profile: { type: 'constant-arrival-rate', rate, preAllocatedVus: 20, maxVus: 40 },
  })
  if (started.status !== 202) throw new Error(`start: ${started.status} ${JSON.stringify(started.body)}`)
  return started.body.runId
}
async function ended(id) {
  for (;;) {
    const d = (await api(page, 'GET', `/api/v1/runs/${id}`)).body
    if (['COMPLETED', 'FAILED', 'CANCELLED'].includes(d.run.status) && d.run.verdict !== 'PENDING') return d
    await sleep(500)
  }
}
// HE-19: what the tile says in the first seconds of a run with a constant rate
const first = await start(20, 50)
await page.goto(`${BASE}/runs/${first}`)
const now = page.getByRole('region', { name: 'Now' })
await now.waitFor()
const said = []
for (const until = Date.now() + 14_000; Date.now() < until; await sleep(200)) {
  const text = oneLine(await now.innerText().catch(() => ''))
  if (text && said.at(-1) !== text) said.push(text)
}
result['HE-19'] = { rate: 50, said }
await ended(first)
const baseline = await api(page, 'POST', `/api/v1/runs/${first}/baseline`, {})
const slower = await start(20, 20) // less than half the requests/s: breaks a rule on throughput
await api(page, 'POST', `/api/v1/scenarios/${scenario}/rules`, { metric: 'RPS', operator: 'GTE', toleranceType: 'PERCENT', tolerance: 5, confirmRuns: 1 })
const broken = await ended(slower)
result.runs = { first, slower, baselineStatus: baseline.status, verdict: broken.run.verdict }

// ---- HE-20, 21, 22, 24, 29 and DEF-15: the screens -------------------------------------------------------------------
const views = [
  ['1280', { viewport: { width: 1280, height: 900 } }],
  ['360', { viewport: { width: 360, height: 800 } }],
  ['dark', { viewport: { width: 1280, height: 900 }, colorScheme: 'dark' }],
]
result.screens = Object.fromEntries(await Promise.all(views.map(async ([name, options]) => {
  const p = await signedIn(options)
  const seen = {}
  await p.goto(`${BASE}/scenarios/${scenario}`)
  await p.getByRole('link', { name: `Run #${slower}` }).first().waitFor()
  await sleep(1200)
  seen.badges = (await p.locator('.mantine-Badge-root').allInnerTexts()).map(oneLine)
  seen.editorPx = Math.round((await p.locator('.cm-editor').first().boundingBox()).height)
  seen.historyAtScreens = Math.round(((await p.getByRole('link', { name: `Run #${slower}` }).first().boundingBox()).y / options.viewport.height) * 10) / 10
  // HE-29: no badge covers the link of its card
  seen.badgeOverLink = await p.evaluate(() => {
    const links = [...document.querySelectorAll('a')].filter((a) => /^Run #/.test(a.textContent) && a.offsetParent)
    const badges = [...document.querySelectorAll('.mantine-Badge-root')].filter((b) => b.offsetParent)
    const hit = (a, b) => a.left < b.right - 1 && b.left < a.right - 1 && a.top < b.bottom - 1 && b.top < a.bottom - 1
    return links.flatMap((l) => badges.filter((b) => hit(l.getBoundingClientRect(), b.getBoundingClientRect()))).length
  })
  seen.scrollsSideways = await p.evaluate(() => document.documentElement.scrollWidth > innerWidth)
  await shot(p, `scenario-${name}`)
  await p.goto(`${BASE}/runs/${slower}`)
  await p.locator('.recharts-reference-area-rect, .recharts-reference-area path').first().waitFor()
  await sleep(1200)
  seen.shading = await p.evaluate(() => {
    const area = document.querySelector('.recharts-reference-area-rect, .recharts-reference-area path')
    return { fill: getComputedStyle(area).fill, opacity: getComputedStyle(area).fillOpacity, page: getComputedStyle(document.body).backgroundColor }
  })
  seen.chartHeading = oneLine((await p.getByText(/Baseline p95/).allInnerTexts()).join(' | '))
  await shot(p, `run-${name}`)
  await p.context().close()
  return [name, seen]
})))

// ---- HE-23, 26, 27: texts ---------------------------------------------------------------------------------------------
await page.goto(`${BASE}/tokens`)
await page.getByRole('textbox', { name: /^Name/ }).fill(`retest ${Date.now().toString(36)}`)
await page.getByRole('button', { name: 'Create token' }).click()
const fresh = page.getByTestId('new-token')
await fresh.waitFor()
await page.evaluate(() => { // the token itself never goes into the evidence
  const walk = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT)
  while (walk.nextNode()) walk.currentNode.data = walk.currentNode.data.replace(/ltp_[A-Za-z0-9_-]{12,}/g, 'ltp_(hidden)')
})
result['HE-23'] = oneLine((await page.getByText('scripts/ltp-gate.sh').locator('..').innerText()))
await shot(page, 'token-new')
const docs = await page.request.get(BASE + (await page.getByRole('link', { name: 'API documentation' }).getAttribute('href')))
result['HE-23 link'] = docs.status()
await page.getByRole('button', { name: 'I have copied it' }).click()
await page.goto(`${BASE}/audit`)
await page.getByRole('table').getByText('expiresAt').first().waitFor()
result['HE-26'] = (await page.getByRole('table').getByRole('row').allInnerTexts()).map(oneLine).filter((r) => r.includes('expiresAt'))
await shot(page, 'audit')
await page.goto(`${BASE}/runs`)
await page.getByRole('combobox', { name: 'Status' }).click()
result['HE-27'] = (await page.getByRole('option').allInnerTexts()).map(oneLine)

writeFileSync(join(here, 'retest.json'), JSON.stringify(result, null, 1) + '\n')
console.log(JSON.stringify(result, null, 1))
await browser.close()
