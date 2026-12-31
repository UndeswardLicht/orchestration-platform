// Screenshots of the second heuristic evaluation (testing/heuristic-evaluation.md#cycle-3-the-screens-since-5-december):
// the pages and moments that the cycle 3 evidence does not show, at 1280 and 360 px.
//
//   sh testing/qa-env.sh up, then load the demo data (testing/README.md#reproduce)
//   cd web && node ../testing/heuristic-walk-2.mjs
//
// It takes pictures and notes texts; the evaluator judges them.
import { execSync } from 'node:child_process'
import { createRequire } from 'node:module'
import { mkdirSync, writeFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const here = dirname(fileURLToPath(import.meta.url))
const { chromium } = createRequire(join(process.cwd(), 'package.json'))('@playwright/test')
const BASE = process.env.LTP_QA_URL ?? 'https://localhost:18543'
const out = join(here, 'manual', 'evidence', 'heuristics-2')
mkdirSync(out, { recursive: true })
const password = execSync(`sh "${join(here, 'qa-env.sh')}" password`, { encoding: 'utf8' }).trim()
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))
const stamp = Date.now().toString(36)
const notes = {}
const browser = await chromium.launch()

async function open(width, height) {
  const context = await browser.newContext({ ignoreHTTPSErrors: true, viewport: { width, height }, hasTouch: width < 768 })
  const page = await context.newPage()
  await page.goto(`${BASE}/login`)
  await page.getByLabel('Login').fill('admin')
  await page.getByLabel('Password', { exact: true }).fill(password)
  await page.getByRole('button', { name: /sign in/i }).click()
  await page.waitForURL((u) => !u.pathname.startsWith('/login'))
  return page
}
const shot = (page, name) => page.screenshot({ path: join(out, `${name}.png`), fullPage: true })
async function api(page, method, path, body) {
  const xsrf = (await page.context().cookies()).find((c) => c.name === 'XSRF-TOKEN')?.value ?? ''
  const res = await page.request.fetch(BASE + path, { method, data: body, headers: { 'X-XSRF-TOKEN': xsrf } })
  if (!res.ok()) throw new Error(`${method} ${path}: ${res.status()} ${await res.text()}`)
  return res.json().catch(() => null)
}
const wide = await open(1280, 900)
const phone = await open(360, 740)

// T10 token: the panel that shows the new token once. The value is blacked out before the picture.
for (const [page, name] of [[wide, 'token-new'], [phone, 'token-new-360']]) {
  await page.goto(`${BASE}/tokens`)
  await page.getByRole('textbox', { name: /^Name/ }).fill(`walk-${stamp}-${name}`)
  await page.getByRole('button', { name: 'Create token' }).click()
  const panel = page.getByRole('status').filter({ hasText: 'created' })
  await panel.waitFor()
  notes[name] = (await panel.innerText()).replace(/ltp_[A-Za-z0-9_-]{43}/g, 'ltp_<masked>')
  await page.evaluate(() => {
    const walk = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT)
    for (let n = walk.nextNode(); n; n = walk.nextNode()) n.data = n.data.replace(/ltp_[A-Za-z0-9_-]{43}/, 'ltp_' + 'x'.repeat(43))
    document.querySelectorAll('input').forEach((i) => { if (/^ltp_/.test(i.value)) i.value = 'ltp_' + 'x'.repeat(43) })
  })
  await shot(page, name)
}
// T12 live overview while a run goes, and the first seconds of a run ("Now" next to "Results")
const scenario = await api(wide, 'POST', '/api/v1/scenarios', {
  name: `Walk ${stamp}`, script: "import http from 'k6/http';\nexport default function () {\n  http.get(__ENV.BASE_URL + '/products');\n}\n" })
const { runId } = await api(wide, 'POST', '/api/v1/runs', { scenarioId: scenario.id, targetUrl: 'http://demo-target:8090', durationSec: 40,
  workers: 2, profile: { type: 'constant-arrival-rate', rate: 50, preAllocatedVus: 12, maxVus: 50 } })
await wide.goto(`${BASE}/runs/${runId}`)
await phone.goto(`${BASE}/live`)
const region = (page, name) => page.locator('section, [class*=Paper]').filter({ has: page.getByRole('heading', { name, exact: true }) }).first()
const seen = []
const from = Date.now()
while (Date.now() - from < 22_000) {
  const now = (await region(wide, 'Now').innerText().catch(() => '')).replace(/\s+/g, ' ').match(/Requests\/s ([\d.\u202f\u00a0 ]+)/)?.[1]
  const results = (await region(wide, 'Results').innerText().catch(() => '')).replace(/\s+/g, ' ').match(/Requests\/s ([\d.\u202f\u00a0 ]+)/)?.[1]
  if (now || results) seen.push({ after: Math.round((Date.now() - from) / 100) / 10, now, results })
  if (seen.length === 3) await shot(wide, 'run-first-seconds')
  await sleep(1000)
}
notes.nowAndResults = seen
await shot(phone, 'live-360')
await wide.goto(`${BASE}/live`)
await sleep(2500)
await shot(wide, 'live')
// T9 targets, T13 rules with an unsaved change, the script editor at 360 px opened directly (no resize), the run list
for (const [page, w] of [[wide, ''], [phone, '-360']]) {
  await page.goto(`${BASE}/targets`)
  await sleep(1200)
  await shot(page, `targets${w}`)
  await page.goto(`${BASE}/scenarios/1`)
  await sleep(2000)
  await page.locator('.cm-editor').first().scrollIntoViewIfNeeded()
  notes[`editor${w}`] = await page.evaluate(() => {
    const box = (e) => Math.round(e.getBoundingClientRect().top)
    const gutter = [...document.querySelectorAll('.cm-lineNumbers .cm-gutterElement')].filter((e) => e.offsetHeight > 0).map((e) => `${e.textContent}@${box(e)}`)
    return { gutter, lines: [...document.querySelectorAll('.cm-line')].map((e, i) => `${i + 1}@${box(e)}`) }
  })
  await shot(page, `scenario${w}`)
  const history = page.getByRole('heading', { name: 'Run history' })
  notes[`screensToHistory${w}`] = await history.evaluate((e) => Math.round((10 * (e.getBoundingClientRect().top + scrollY)) / innerHeight) / 10)
  await page.goto(`${BASE}/runs`)
  await sleep(1200)
  await shot(page, `runs${w}`)
}
writeFileSync(join(out, 'notes.json'), JSON.stringify(notes, null, 1) + '\n')
console.log(JSON.stringify(notes, null, 1))
await browser.close()
