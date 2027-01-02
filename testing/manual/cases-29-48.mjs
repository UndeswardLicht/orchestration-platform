// Assisted execution of TC-29 to TC-48 (targets, egress, API tokens, baselines, rules, verdicts, the gate, run
// history, comparison, trend, errors in plain words). Loaded by capture.mjs, which holds the shared helpers; like
// there, a case only records what it saw. The verdict is the tester's.
//
// A case creates the preconditions it lacks (scenario, baseline, token), so each can run alone. TC-29 and TC-48
// remove the verified target, TC-42 and TC-43 slow the Demo Target down: they put it back even when they fail.
// TC-44 to TC-47 need the demo data (database/seed/demo-data.sql) in the QA database.
import { execFileSync, spawn } from 'node:child_process'
import { join } from 'node:path'

const TARGET = 'http://demo-target:8090'
const NARROW = { width: 360, height: 780 }
const WIDE = { width: 1280, height: 900 }
const NL = String.fromCharCode(10)
const script = (...lines) => ["import http from 'k6/http';", ...lines, ''].join(NL)
const GET_PRODUCTS = script('export default function () {', "  http.get(__ENV.BASE_URL + '/products');", '}')
const oneLine = (value) => value?.replace(/\s+/g, ' ').trim() ?? null

export function register(h) {
  const { tc, state, session, api, request, shot, text, sleep, messages, launch, tryStart, startAndGetRunId } = h
  const { BASE, root, stamp, adminPassword, userPassword } = h

  // ---- helpers ------------------------------------------------------------------------------------------
  const asDev = (options) => session(state.dev, userPassword, WIDE, options)
  const asViewer = (viewport = WIDE, options) => session(state.viewer, userPassword, viewport, options)
  const asAdmin = (options) => session('admin', adminPassword, WIDE, options)
  const main = (page) => page.getByRole('main')
  const region = (page, name) => page.getByRole('region', { name, exact: true })

  /** Calls the API as a script would: only the token, no cookie and no CSRF header (unless a cookie is given). */
  async function bearer(token, method, path, body, cookie) {
    const client = await request.newContext({ ignoreHTTPSErrors: true })
    const headers = { Authorization: `Bearer ${token}`, ...(cookie ? { Cookie: cookie } : {}) }
    const res = await client.fetch(BASE + path, { method, data: body, headers })
    const answer = { status: res.status(), location: res.headers().location, body: await res.json().catch(() => null) }
    await client.dispose()
    return answer
  }
  const refusal = (answer) => `${answer.status} ${answer.body?.detail ?? ''}`.trim()

  async function until(check, seconds, every = 500) {
    const end = Date.now() + seconds * 1000
    for (;;) {
      const value = await check()
      if (value || Date.now() > end) return value
      await sleep(every)
    }
  }
  /** Waits until `count` workers can take a run: those of the run before need a moment. */
  const freeWorkers = (page, count) =>
    until(async () => (await api(page, 'GET', '/api/v1/workers')).body.filter((w) => w.status === 'ONLINE').length >= count, 60)
  /** The run's details once it ended and has its verdict. */
  const ended = (page, runId, seconds = 180) =>
    until(async () => {
      const { body } = await api(page, 'GET', `/api/v1/runs/${runId}`)
      return ['COMPLETED', 'FAILED', 'CANCELLED'].includes(body.run.status) && body.run.verdict !== 'PENDING' && body
    }, seconds)
  const running = (page, runId) =>
    until(async () => (await api(page, 'GET', `/api/v1/runs/${runId}`)).body.run.status === 'RUNNING', 40)

  async function must(answer, status, what) {
    if (answer.status !== status) throw new Error(`${what}: ${answer.status} ${JSON.stringify(answer.body)}`)
    return answer.body
  }
  async function newScenario(page, name, source = GET_PRODUCTS) {
    const body = { name: `${name}-${stamp}`, script: source }
    return (await must(await api(page, 'POST', '/api/v1/scenarios', body), 201, `scenario ${name}`)).id
  }
  const newVersion = async (page, id, basedOnVersion, source) => {
    const answer = await api(page, 'POST', `/api/v1/scenarios/${id}/versions`, { script: source, basedOnVersion })
    if (answer.status >= 300) throw new Error(`version of scenario ${id}: ${refusal(answer)}`)
  }
  /** Starts a run through the API, for preconditions; the steps under test use the form. */
  async function startRun(page, scenarioId, { vus = 10, rate, duration = 20, workers = 2, version } = {}) {
    await freeWorkers(page, workers)
    const profile = rate
      ? { type: 'constant-arrival-rate', rate, preAllocatedVus: Math.ceil(rate / 4), maxVus: rate }
      : { type: 'constant-vus', vus }
    const body = { scenarioId, scenarioVersion: version ?? null, targetUrl: TARGET, profile, durationSec: duration, workers }
    return (await must(await api(page, 'POST', '/api/v1/runs', body), 202, 'start of a run')).runId
  }
  const finishedRun = async (page, scenarioId, options) => {
    const details = await ended(page, await startRun(page, scenarioId, options))
    if (!details) throw new Error('the run did not end in time')
    return details.run
  }
  const cancel = async (page, runId) => refusal(await api(page, 'POST', `/api/v1/runs/${runId}/cancel`))
  /** Starts a run on the form, as the steps say, once enough workers are free. */
  async function startOnForm(page, scenarioId, options) {
    await freeWorkers(page, options.workers)
    await launch(page, { target: TARGET, ...options, scenarioId })
    const runId = await startAndGetRunId(page)
    if (!runId) throw new Error(`the form did not start the run: ${(await messages(page)).join(' | ')}`)
    return runId
  }

  /** The newest audit entries of an action, as the audit page shows them (evidence) and as data (observation). */
  async function audit(action, name, count = 5) {
    const page = state.admin
    await page.goto(`${BASE}/audit?action=${action}`)
    await sleep(1000)
    const { body } = await api(page, 'GET', `/api/v1/admin/audit?action=${action}&size=${count}`)
    const entries = body.items.map(({ actor, actorKind, details }) => ({ actor, actorKind, details }))
    return { entries, shot: await shot(page, `${name}-${action.replace('.', '-')}`) }
  }
  /** The page at 360 px (US-25): a screenshot and by how many pixels it scrolls sideways (0 is right). */
  async function narrow(page, name) {
    await page.setViewportSize(NARROW)
    await sleep(700)
    const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)
    const taken = await shot(page, `${name}-360`)
    await page.setViewportSize(WIDE)
    await sleep(500)
    return { overflow, shot: taken }
  }
  async function dark(page, name) {
    await page.emulateMedia({ colorScheme: 'dark' })
    await sleep(500)
    const taken = await shot(page, `${name}-dark`)
    await page.emulateMedia({ colorScheme: 'light' })
    return taken
  }

  // ---- the QA stack: target verification, speed of the Demo Target ------------------------------------------
  const verifyDemoTarget = () =>
    execFileSync('sh', [join(root, 'testing', 'qa-env.sh'), 'verify'], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] })
      .trim().split(NL).at(-1)
  /** The Demo Target's admin API, called inside its container: the token never leaves it. */
  const demoAdmin = (path) =>
    execFileSync('docker', ['exec', 'ltp-qa-demo-target-1', 'sh', '-c',
      `wget -qO- --post-data= --header "X-Admin-Token: $(cat /run/secrets/DEMO_ADMIN_TOKEN)" "http://127.0.0.1:8090/admin/${path}"`],
      { encoding: 'utf8' }).trim()
  const k6Containers = () =>
    execFileSync('docker', ['ps', '--filter', 'label=ltp.managed=true', '--filter', 'network=ltp-qa-k6', '--format', '{{.Names}}'],
      { encoding: 'utf8' }).split(NL).filter(Boolean).length

  // ---- targets (US-21) ------------------------------------------------------------------------------------
  const targetCard = (page, host) => page.getByRole('listitem', { name: host, exact: true })
  async function addTarget(page, host) {
    // Left over from an earlier execution on the same stack
    const old = (await api(state.admin, 'GET', '/api/v1/targets')).body.find((t) => t.host === host)
    if (old) await api(state.admin, 'DELETE', `/api/v1/targets/${old.id}`)
    await page.goto(BASE + '/targets')
    await page.getByRole('textbox', { name: /^Host/ }).fill(host)
    await page.getByRole('button', { name: 'Add host' }).click()
    await targetCard(page, host).waitFor()
    return targetCard(page, host)
  }
  async function deleteDemoTarget(page) {
    await page.goto(BASE + '/targets')
    const card = targetCard(page, 'demo-target')
    await card.getByRole('button', { name: 'Delete' }).click()
    await sleep(1000)
    const confirmation = oneLine(await text(card.getByRole('alert')))
    await card.getByRole('button', { name: 'Delete target' }).click()
    await card.waitFor({ state: 'detached' })
    return confirmation
  }

  tc('TC-29', async () => {
    try {
      const deleted = await deleteDemoTarget(await asAdmin())
      const page = await asDev()
      const refused = await tryStart(page, { vus: 2, workers: 1, duration: 10, target: TARGET }, 'TC-29-refused')
      await page.getByRole('link', { name: 'Add it on the Targets page' }).click()
      const hostFilledIn = await page.getByRole('textbox', { name: /^Host/ }).inputValue()
      await page.getByRole('button', { name: 'Add host' }).click()
      const card = targetCard(page, 'demo-target')
      await card.waitFor()
      const [https, http, token, dnsName, dnsValue] = await card.locator('.mantine-Code-root').allInnerTexts()
      const pending = {
        card: oneLine(await text(card)), https, http, tokenLength: token.length, dnsName, dnsValue,
        copyButtons: await card.getByRole('button', { name: /^Copy/ }).count(), shot: await shot(page, 'TC-29-pending'),
      }
      demoAdmin(`verification-tokens?token=${token}`)
      await card.getByRole('button', { name: 'Verify now' }).click()
      await card.getByText('VERIFIED', { exact: true }).waitFor({ timeout: 20_000 })
      const verified = { card: oneLine(await text(card)), shot: await shot(page, 'TC-29-verified') }
      const accepted = await tryStart(page, { vus: 2, workers: 1, duration: 10, target: TARGET }, 'TC-29-accepted')
      const log = {}
      for (const action of ['target.deleted', 'target.created', 'target.verified', 'run.refused', 'run.started']) {
        log[action] = (await audit(action, 'TC-29', 1)).entries[0]
      }
      return { deleted, refused, hostFilledIn, pending, verified, accepted, audit: log }
    } finally {
      state.restored = verifyDemoTarget()
    }
  })

  tc('TC-30', async () => {
    const page = await asDev()
    const card = await addTarget(page, 'api.demo-target')
    await card.getByRole('button', { name: 'Verify now' }).click()
    await card.getByText('FAILED', { exact: true }).waitFor({ timeout: 20_000 })
    const both = { card: oneLine(await text(card)), shot: await shot(page, 'TC-30-verify') }
    await card.getByRole('button', { name: 'DNS only' }).click()
    await sleep(2500)
    const dns = { card: oneLine(await text(card)), shot: await shot(page, 'TC-30-dns-only') }
    // The Demo Target serves a token, but not one of this host
    demoAdmin(`verification-tokens?token=${'Qa'.repeat(21)}Q`)
    const other = await addTarget(page, 'qa-test.example.test')
    await other.getByRole('button', { name: 'Verify now' }).click()
    await other.getByText('FAILED', { exact: true }).waitFor({ timeout: 20_000 })
    const otherToken = { card: oneLine(await text(other)), shot: await shot(page, 'TC-30-other-token') }
    const runs = {}
    for (const [i, target] of ['http://api.demo-target:8090', 'https://qa-test.example.test'].entries()) {
      runs[target] = await tryStart(page, { vus: 2, workers: 1, duration: 10, target }, `TC-30-run-${i + 1}`)
    }
    return { both, dns, otherToken, runs }
  })

  tc('TC-31', async () => {
    // One host of the developer, one of the admin
    const dev = await asDev()
    await addTarget(dev, 'api.demo-target')
    await addTarget(state.admin, 'qa-admin.example.test')
    const viewer = await asViewer()
    await viewer.goto(BASE + '/targets')
    await viewer.getByRole('list', { name: 'Targets' }).waitFor()
    const viewerSees = {
      list: oneLine(await text(viewer.getByRole('list', { name: 'Targets' }))),
      buttons: await main(viewer).getByRole('button').count(),
      form: await viewer.getByRole('textbox', { name: /^Host/ }).count(),
      shot: await shot(viewer, 'TC-31-viewer'),
    }
    await dev.goto(BASE + '/targets')
    const foreign = targetCard(dev, 'qa-admin.example.test')
    await foreign.waitFor()
    const developerSees = {
      cardOfAdmin: oneLine(await text(foreign)), buttons: await foreign.getByRole('button').count(),
      ownCardButtons: await targetCard(dev, 'api.demo-target').getByRole('button').allInnerTexts(),
      shot: await shot(dev, 'TC-31-developer'),
    }
    const admin = state.admin
    await admin.goto(BASE + '/targets')
    const card = targetCard(admin, 'api.demo-target')
    await card.waitFor()
    const adminSees = { cardOfDeveloper: oneLine(await text(card)) }
    await card.getByRole('button', { name: 'Delete' }).click()
    adminSees.confirm = await shot(admin, 'TC-31-admin-delete')
    await card.getByRole('button', { name: 'Delete target' }).click()
    await card.waitFor({ state: 'detached' })
    adminSees.runAfterwards = await tryStart(dev, { vus: 2, workers: 1, duration: 10, target: 'http://api.demo-target:8090' }, 'TC-31-run')
    return { viewerSees, developerSees, adminSees }
  })

  // ---- egress control (T-06) ----------------------------------------------------------------------------------
  tc('TC-32', async () => {
    const page = await asDev()
    const id = await newScenario(page, 'qa-egress', script('export default function () {', "  http.get(__ENV.BASE_URL + '/');",
      "  if (__ITER >= 2) http.get('http://example.invalid/');", '}'))
    const load = { vus: 10, workers: 2, duration: 60 }
    const foreignId = await startOnForm(page, id, load)
    const foreign = await ended(page, foreignId, 90)
    await sleep(2000)
    const aborted = {
      runId: foreignId, status: foreign.run.status, reason: foreign.run.failureReason,
      secondsAfterStart: (Date.parse(foreign.run.finishedAt) - Date.parse(foreign.run.startedAt)) / 1000,
      segments: foreign.segments.map((s) => s.status), k6ContainersLeft: k6Containers(), shot: await shot(page, 'TC-32-aborted'),
    }
    await newVersion(page, id, 1, script('export default function () {', "  http.get(__ENV.BASE_URL + '/');", '}'))
    const ownId = await startOnForm(page, id, load)
    const own = await ended(page, ownId, 150)
    await sleep(1500)
    return {
      aborted, onlyTheTarget: { runId: ownId, status: own.run.status, shot: await shot(page, 'TC-32-completed') },
      audit: await audit('egress.violation', 'TC-32', 2),
    }
  })

  // ---- API tokens (US-24) ---------------------------------------------------------------------------------------
  const tokenCard = (page, name) => page.getByRole('list', { name: 'Your API tokens' }).getByRole('listitem', { name, exact: true })
  async function createToken(page, name) {
    await page.goto(BASE + '/tokens')
    await page.getByLabel('Name').fill(name)
    await page.getByRole('button', { name: 'Create token' }).click()
    return page.getByTestId('new-token').innerText()
  }
  /** A token of the developer for the API steps of the other cases. */
  async function devToken(page) {
    const answer = await api(page, 'POST', '/api/v1/tokens', { name: `qa-steps-${Date.now().toString(36)}`, expiry: 'DAYS_30' })
    return (await must(answer, 201, 'token')).value
  }

  tc('TC-33', async () => {
    const page = await asDev()
    await page.context().grantPermissions(['clipboard-read', 'clipboard-write'], { origin: BASE })
    const name = `qa-ci-${Date.now().toString(36)}`
    const token = await createToken(page, name)
    const panel = page.getByRole('status').filter({ hasText: 'created' })
    const shown = { text: oneLine(await text(panel)), wellFormed: /^ltp_[A-Za-z0-9_-]{43}$/.test(token) }
    await page.getByRole('button', { name: 'Copy the token' }).click()
    shown.copied = (await page.evaluate(() => navigator.clipboard.readText())) === token
    await page.getByRole('button', { name: 'I have copied it' }).click()
    await sleep(500)
    shown.panelLeft = await page.getByTestId('new-token').count()
    const fresh = { card: oneLine(await text(tokenCard(page, name))), shot: await shot(page, 'TC-33-created') }
    const me = await bearer(token, 'GET', '/api/v1/auth/me')
    await page.reload()
    await tokenCard(page, name).waitFor()
    const used = oneLine(await text(tokenCard(page, name)))
    await tokenCard(page, name).getByRole('button', { name: 'Revoke' }).click()
    await tokenCard(page, name).getByRole('button', { name: 'Revoke token' }).click()
    await tokenCard(page, name).getByText('REVOKED', { exact: true }).waitFor()
    const revoked = {
      card: oneLine(await text(tokenCard(page, name))), buttons: await tokenCard(page, name).getByRole('button').count(),
      call: refusal(await bearer(token, 'GET', '/api/v1/auth/me')), shot: await shot(page, 'TC-33-revoked'),
    }
    const log = { created: await audit('token.created', 'TC-33', 1), revoked: await audit('token.revoked', 'TC-33', 1) }
    state.revokedToken = token
    return { shown, fresh, me: { status: me.status, body: me.body }, used, revoked, audit: log, tokenInAuditLog: JSON.stringify(log).includes(token) }
  })

  tc('TC-34', async () => {
    const admin = await asAdmin()
    const adminName = `qa-admin-ci-${Date.now().toString(36)}`
    const adminToken = await createToken(admin, adminName)
    const host = `qa-token-${Date.now().toString(36)}.example.test`
    const asToken = {
      scenarios: (await bearer(adminToken, 'GET', '/api/v1/scenarios')).status,
      addTarget: (await bearer(adminToken, 'POST', '/api/v1/targets', { host })).status,
      limits: refusal(await bearer(adminToken, 'PUT', '/api/v1/settings/limits', (await api(admin, 'GET', '/api/v1/settings/limits')).body)),
      users: refusal(await bearer(adminToken, 'GET', '/api/v1/users')),
      audit: refusal(await bearer(adminToken, 'GET', '/api/v1/admin/audit')),
      tokens: refusal(await bearer(adminToken, 'GET', '/api/v1/tokens')),
      auditOfTarget: (await audit('target.created', 'TC-34', 1)).entries[0],
    }
    if (!state.revokedToken) {
      const { token, value } = (await api(admin, 'POST', '/api/v1/tokens', { name: `${adminName}-revoked`, expiry: 'DAYS_30' })).body
      await api(admin, 'DELETE', `/api/v1/tokens/${token.id}`)
      state.revokedToken = value
    }
    const cookie = (await admin.context().cookies()).map((c) => `${c.name}=${c.value}`).join('; ')
    const refused = {
      unknown: refusal(await bearer(`ltp_${'x'.repeat(43)}`, 'GET', '/api/v1/auth/me')),
      notAToken: refusal(await bearer('hello', 'GET', '/api/v1/auth/me')),
      revokedWithCookie: refusal(await bearer(state.revokedToken, 'GET', '/api/v1/auth/me', undefined, cookie)),
    }
    const viewer = await asViewer()
    await viewer.goto(BASE + '/tokens')
    await sleep(800)
    const viewerSees = {
      page: oneLine(await text(main(viewer))), form: await viewer.getByLabel('Name').count(),
      menu: await viewer.getByRole('navigation', { name: 'Main navigation' }).getByRole('link').allInnerTexts(),
      shot: await shot(viewer, 'TC-34-viewer'),
    }
    // A developer of its own: the demotion would take the rights of qa-dev from the later cases
    const login = `qa-demoted-${Date.now().toString(36)}`
    const user = await must(await api(admin, 'POST', '/api/v1/users', { login, password: userPassword, role: 'DEVELOPER' }), 201, 'user')
    const token = await devToken(await session(login, userPassword))
    const before = (await bearer(token, 'GET', '/api/v1/auth/me')).status
    await api(admin, 'PATCH', `/api/v1/users/${user.id}`, { role: 'VIEWER' })
    const demoted = { before, after: refusal(await bearer(token, 'GET', '/api/v1/auth/me')), audit: await audit('token.revoked', 'TC-34', 1) }
    return { asToken, refused, viewerSees, demoted }
  })

  // ---- baselines (US-11) ------------------------------------------------------------------------------------------
  const setBaseline = async (page, runId) =>
    must(await api(page, 'POST', `/api/v1/runs/${runId}/baseline`), 200, `baseline of run ${runId}`)
  async function setBaselineOnPage(page, runId, name) {
    await page.goto(`${BASE}/runs/${runId}`)
    await page.getByRole('button', { name: 'Set as baseline' }).click()
    const dialog = page.getByRole('dialog')
    await sleep(400)
    const words = oneLine(await text(dialog))
    const taken = name && (await shot(page, name))
    await dialog.getByRole('button', { name: 'Set as baseline' }).click()
    await dialog.waitFor({ state: 'hidden' })
    await sleep(600)
    return { dialog: words, shot: taken }
  }
  /** `qa-scenario` with run A of version 1 and run B of version 2, both COMPLETED. */
  async function baselineScenario(page) {
    if (state.baselines) return state.baselines
    const id = await newScenario(page, 'qa-scenario')
    const a = (await finishedRun(page, id)).id
    await newVersion(page, id, 1, GET_PRODUCTS.replace('/products', '/products/1'))
    const b = (await finishedRun(page, id)).id
    return (state.baselines = { id, a, b })
  }
  const flagged = async (page) =>
    (await page.getByRole('table', { name: 'Runs' }).getByRole('row').filter({ has: page.getByText('Baseline', { exact: true }) })
      .getByRole('link', { name: /^Run #/ }).allInnerTexts())
  const noteLine = (page) => text(main(page).getByText(/^(Baseline: |This run is the scenario's baseline|The scenario has no baseline yet)/))

  tc('TC-35', async () => {
    const page = await asDev()
    const { id, a, b } = await baselineScenario(page)
    await page.goto(`${BASE}/runs/${a}`)
    await sleep(1000)
    const before = await noteLine(page)
    const first = await setBaselineOnPage(page, a, 'TC-35-dialog-first')
    const runA = {
      note: await noteLine(page), badge: await main(page).getByText('Baseline', { exact: true }).count(),
      button: await page.getByRole('button', { name: 'Set as baseline' }).count(), shot: await shot(page, 'TC-35-run-a'),
    }
    await page.goto(BASE + '/runs')
    await sleep(1000)
    const listed = { flagged: await flagged(page), shot: await shot(page, 'TC-35-runs') }
    await page.goto(`${BASE}/runs/${b}`)
    await sleep(1200)
    const runB = {
      note: await noteLine(page), warning: oneLine(await text(page.getByRole('alert').filter({ hasText: 'another version' }))),
      dashedLine: await region(page, 'Second by second').locator('.recharts-reference-line').count(), shot: await shot(page, 'TC-35-run-b'),
    }
    const second = await setBaselineOnPage(page, b, 'TC-35-dialog-replace')
    await page.goto(`${BASE}/scenarios/${id}`)
    const history = region(page, 'Baselines').getByRole('listitem')
    await history.first().waitFor()
    const listOfScenario = { entries: (await history.allInnerTexts()).map(oneLine), shot: await shot(page, 'TC-35-scenario') }
    const c = await startRun(page, id, { duration: 60 })
    await running(page, c)
    await page.goto(`${BASE}/runs/${c}`)
    await sleep(4000)
    const noteBefore = await noteLine(page)
    const t0 = Date.now()
    await setBaseline(page, a)
    const note = await until(async () => { const n = await noteLine(page); return n !== noteBefore && n }, 15, 200)
    const live = {
      noteBefore, note, afterMs: Date.now() - t0,
      dashedLine: await region(page, 'Second by second').locator('.recharts-reference-line').count(), shot: await shot(page, 'TC-35-live'),
    }
    await cancel(page, c)
    return { runs: { a, b, c }, before, first, runA, listed, runB, second, listOfScenario, live, audit: await audit('baseline.set', 'TC-35', 3) }
  })

  tc('TC-36', async () => {
    const page = await asDev()
    const { id, a, b } = await baselineScenario(page)
    if (!(await api(page, 'GET', `/api/v1/scenarios/${id}/baselines`)).body.length) await setBaseline(page, a)
    // An error outside the default function ends the test (FAILED); one inside only ends an iteration
    await newVersion(page, id, 2, script("throw new Error('broken on purpose')", 'export default function () {}'))
    const failed = await finishedRun(page, id, { vus: 2, workers: 1, duration: 10, version: 3 })
    const cancelledId = await startRun(page, id, { duration: 60, version: 1 })
    await running(page, cancelledId)
    await sleep(8000)
    await cancel(page, cancelledId)
    await ended(page, cancelledId, 30)
    const runningId = await startRun(page, id, { duration: 90, workers: 1, version: 1 })
    await running(page, runningId)
    const count = async () => (await api(page, 'GET', `/api/v1/scenarios/${id}/baselines`)).body.length
    const entries = await count()
    const not = {}
    for (const [status, runId] of [['FAILED', failed.id], ['CANCELLED', cancelledId], ['RUNNING', runningId]]) {
      await page.goto(`${BASE}/runs/${runId}`)
      await sleep(1000)
      not[status] = {
        runId, status: (await api(page, 'GET', `/api/v1/runs/${runId}`)).body.run.status,
        button: await page.getByRole('button', { name: 'Set as baseline' }).count(), shot: await shot(page, `TC-36-${status}`),
        call: refusal(await api(page, 'POST', `/api/v1/runs/${runId}/baseline`)),
      }
    }
    await cancel(page, runningId)
    const auditCount = async () => (await api(state.admin, 'GET', '/api/v1/admin/audit?action=baseline.set&size=1')).body.total
    const active = (await api(page, 'GET', `/api/v1/scenarios/${id}/baselines`)).body.find((x) => x.active).runId
    const auditBefore = await auditCount()
    const again = { status: (await api(page, 'POST', `/api/v1/runs/${active}/baseline`)).status, entriesUnchanged: (await count()) === entries,
      newAuditEntries: (await auditCount()) - auditBefore }
    const viewer = await asViewer()
    await viewer.goto(`${BASE}/runs/${active}`)
    await sleep(1000)
    const viewerSees = { note: await noteLine(viewer), button: await viewer.getByRole('button', { name: 'Set as baseline' }).count(),
      shot: await shot(viewer, 'TC-36-viewer-run') }
    await viewer.goto(`${BASE}/scenarios/${id}`)
    await region(viewer, 'Baselines').getByRole('listitem').first().waitFor()
    viewerSees.scenario = (await region(viewer, 'Baselines').getByRole('listitem').allInnerTexts()).map(oneLine)
    viewerSees.call = refusal(await api(viewer, 'POST', `/api/v1/runs/${b}/baseline`))
    if (active === b) await setBaseline(page, a)
    const byAdmin = await setBaselineOnPage(await asAdmin(), b)
    const token = await devToken(page)
    const byToken = {
      set: (await bearer(token, 'POST', `/api/v1/runs/${a}/baseline`)).status,
      list: (await bearer(token, 'GET', `/api/v1/scenarios/${id}/baselines`)).body.map((x) => ({ run: x.runId, active: x.active })),
      audit: (await audit('baseline.set', 'TC-36', 1)).entries[0],
    }
    return { not, again, viewerSees, byAdmin: byAdmin.dialog, byToken }
  })

  // ---- threshold rules (US-12, US-14) ------------------------------------------------------------------------------
  const rulesOf = async (page, id) => (await api(page, 'GET', `/api/v1/scenarios/${id}/rules`)).body
  const P95 = { metric: 'P95', operator: 'LTE', toleranceType: 'PERCENT', tolerance: 10, confirmRuns: 1 }
  const ERRORS = { metric: 'ERROR_RATE', operator: 'LTE', toleranceType: 'ABSOLUTE', tolerance: 1, confirmRuns: 1 }
  /** Puts the scenario's rules back to the two defaults. */
  async function defaultRules(page, id) {
    const same = (x, y) => x.metric === y.metric && x.operator === y.operator
    for (const wanted of [P95, ERRORS]) {
      const have = (await rulesOf(page, id)).find((rule) => same(rule, wanted))
      if (!have) await must(await api(page, 'POST', `/api/v1/scenarios/${id}/rules`, wanted), 201, 'rule')
      else await must(await api(page, 'PUT', `/api/v1/scenarios/${id}/rules/${have.id}`, wanted), 200, 'rule')
    }
    for (const rule of await rulesOf(page, id)) {
      if (![P95, ERRORS].some((wanted) => same(rule, wanted))) await api(page, 'DELETE', `/api/v1/scenarios/${id}/rules/${rule.id}`)
    }
  }
  /** `qa-rules`: one COMPLETED run (10 VUs, 20 s), its baseline with the default rules if `withBaseline`. */
  async function rulesScenario(page, withBaseline = true) {
    if (!state.rules) {
      const id = await newScenario(page, 'qa-rules')
      state.rules = { id, run: (await finishedRun(page, id)).id }
    }
    const { id, run } = state.rules
    if (withBaseline && !(await api(page, 'GET', `/api/v1/scenarios/${id}/baselines`)).body.length) await setBaseline(page, run)
    return state.rules
  }
  const rulesSection = (page) => region(page, 'Threshold rules')
  const ruleItem = (page, name) => rulesSection(page).getByRole('listitem', { name, exact: true })
  const tolerance = (form) => form.getByRole('textbox', { name: /^Tolerance/ })
  const confirmation = (form) => form.getByRole('textbox', { name: /^Confirmation/ })
  const openScenario = async (page, id) => {
    await page.goto(`${BASE}/scenarios/${id}`)
    await rulesSection(page).waitFor()
    await sleep(1000)
  }
  async function chooseMetric(page, form, label) {
    await form.getByRole('combobox', { name: /^Metric/ }).click()
    await page.getByRole('option', { name: label }).click()
  }

  tc('TC-37', async () => {
    const page = await asDev()
    // Its own scenario if the shared one has a baseline already
    if (state.rules && (await api(page, 'GET', `/api/v1/scenarios/${state.rules.id}/baselines`)).body.length) state.rules = undefined
    const { id, run } = await rulesScenario(page, false)
    await openScenario(page, id)
    const before = { section: oneLine(await text(rulesSection(page))), shot: await shot(page, 'TC-37-no-rules') }
    const dialog = await setBaselineOnPage(page, run, 'TC-37-dialog')
    await openScenario(page, id)
    const items = async () => (await rulesSection(page).getByRole('listitem').allInnerTexts()).map(oneLine)
    const defaults = { rules: await items(), shot: await shot(page, 'TC-37-defaults') }
    await rulesSection(page).getByRole('button', { name: 'Add rule' }).click()
    const form = page.getByRole('dialog', { name: 'Add a rule' })
    await chooseMetric(page, form, 'Requests per second')
    const direction = await form.getByRole('combobox', { name: /^The run's value must be/ }).inputValue()
    await tolerance(form).fill('5')
    await sleep(300)
    const added = { direction, preview: oneLine(await text(form.getByText(/^Later runs must keep/))), shot: await shot(page, 'TC-37-form') }
    await form.getByRole('button', { name: 'Add the rule' }).click()
    await form.waitFor({ state: 'hidden' })
    await sleep(500)
    added.rules = await items()
    await ruleItem(page, 'p95 ≤ baseline + 10 %').getByRole('button', { name: 'Change' }).click()
    const change = page.getByRole('dialog', { name: 'Change the rule' })
    await tolerance(change).fill('15')
    await change.getByRole('button', { name: 'Save the rule' }).click()
    await change.waitFor({ state: 'hidden' })
    await sleep(500)
    const changed = { rule: oneLine(await text(ruleItem(page, 'p95 ≤ baseline + 15 %'))), shot: await shot(page, 'TC-37-changed') }
    return { before, dialog, defaults, added, changed,
      audit: { added: await audit('rule.created', 'TC-37', 3), changed: await audit('rule.updated', 'TC-37', 1) } }
  })

  tc('TC-38', async () => {
    const page = await asDev()
    const { id } = await rulesScenario(page)
    await openScenario(page, id)
    const open = async (metric) => {
      await rulesSection(page).getByRole('button', { name: 'Add rule' }).click()
      const form = page.getByRole('dialog', { name: 'Add a rule' })
      await chooseMetric(page, form, metric)
      return form
    }
    const submit = async (form, value, name) => {
      await tolerance(form).fill(value)
      const typed = await tolerance(form).inputValue()
      await form.getByRole('button', { name: 'Add the rule' }).click()
      await sleep(900)
      const stillOpen = await form.isVisible()
      return { typed, saved: !stillOpen, messages: stillOpen ? await form.locator('.mantine-InputWrapper-error, [role=alert]').allInnerTexts() : [],
        shot: await shot(page, name) }
    }
    let form = await open('p99 response time')
    const percent = {
      '-0.001': await submit(form, '-0.001', 'TC-38-percent-below'),
      '1000.001': await submit(form, '1000.001', 'TC-38-percent-above'),
      1000: await submit(form, '1000', 'TC-38-percent-max'),
    }
    form = await open('Error rate')
    const points = {
      choices: await form.getByRole('radiogroup').locator('label').allInnerTexts(),
      '100.001': await submit(form, '100.001', 'TC-38-points-above'),
      100: await submit(form, '100', 'TC-38-points-max'),
    }
    await form.getByRole('button', { name: 'Cancel' }).click()
    form = await open('p95 response time')
    const duplicate = await submit(form, '10', 'TC-38-duplicate')
    await form.getByRole('button', { name: 'Cancel' }).click()
    await form.waitFor({ state: 'hidden' })
    const items = rulesSection(page).getByRole('listitem')
    while ((await items.count()) > 1) {
      const left = await items.count()
      await items.last().getByRole('button', { name: 'Delete' }).click()
      await page.getByRole('dialog', { name: 'Delete the rule?' }).getByRole('button', { name: 'Delete' }).click()
      if (!(await until(async () => (await items.count()) < left, 10))) throw new Error('a rule was not deleted')
    }
    const last = {
      rule: oneLine(await text(items)), buttons: await items.first().getByRole('button').allInnerTexts(),
      why: await text(rulesSection(page).getByText(/^The last rule stays/)), shot: await shot(page, 'TC-38-last'),
    }
    const [{ id: lastId }] = await rulesOf(page, id)
    const path = `/api/v1/scenarios/${id}/rules`
    const byToken = refusal(await bearer(await devToken(page), 'DELETE', `${path}/${lastId}`))
    const viewer = await asViewer()
    await openScenario(viewer, id)
    const viewerSees = {
      rules: (await rulesSection(viewer).getByRole('listitem').allInnerTexts()).map(oneLine),
      buttons: await rulesSection(viewer).getByRole('button').count(), shot: await shot(viewer, 'TC-38-viewer'),
      post: refusal(await api(viewer, 'POST', path, { ...P95, metric: 'AVG' })),
      put: refusal(await api(viewer, 'PUT', `${path}/${lastId}`, P95)), delete: refusal(await api(viewer, 'DELETE', `${path}/${lastId}`)),
    }
    const admin = await asAdmin()
    await openScenario(admin, id)
    await rulesSection(admin).getByRole('button', { name: 'Change' }).click()
    const change = admin.getByRole('dialog', { name: 'Change the rule' })
    await tolerance(change).fill('20')
    await change.getByRole('button', { name: 'Save the rule' }).click()
    await change.waitFor({ state: 'hidden' })
    await sleep(500)
    return { percent, points, duplicate, last, byToken, viewerSees, byAdmin: oneLine(await text(rulesSection(admin).getByRole('listitem'))) }
  })

  // ---- verdicts (US-13) ----------------------------------------------------------------------------------------------
  const verdictPanel = (page) => region(page, 'Verdict')
  const verdictRows = async (page) =>
    (await verdictPanel(page).getByRole('row').or(verdictPanel(page).getByRole('listitem')).allInnerTexts()).map(oneLine)
  const seeRun = async (page, runId, name) => {
    await page.goto(`${BASE}/runs/${runId}`)
    await verdictPanel(page).waitFor()
    await sleep(1000)
    return { runId, badge: await text(main(page).getByText(/^Verdict: /i)), panel: oneLine(await text(verdictPanel(page))),
      rows: await verdictRows(page), shot: await shot(page, name) }
  }

  tc('TC-39', async () => {
    const page = await asDev()
    const { id } = await rulesScenario(page)
    await defaultRules(page, id)
    const runId = await startOnForm(page, id, { vus: 10, duration: 20, workers: 2 })
    await running(page, runId)
    await sleep(1500)
    const whileRunning = { badge: await text(main(page).getByText(/^Verdict: /i)), section: await verdictPanel(page).count(), shot: await shot(page, 'TC-39-running') }
    const seen = []
    const read = async () => {
      const status = await text(main(page).getByText(/^(RUNNING|COMPLETED|FAILED|CANCELLED)$/))
      const badge = await text(main(page).getByText(/^Verdict: /i))
      const comparing = (await page.getByText(/Comparing the run with its scenario/).count()) > 0
      const now = `${status} · ${badge}${comparing ? ' · comparing' : ''}`
      if (seen.at(-1)?.page !== now) seen.push({ page: now, at: Date.now() })
      return badge && !/pending/i.test(badge)
    }
    await until(read, 60, 100)
    const end = seen.find((s) => s.page.startsWith('COMPLETED'))?.at
    const { verdict } = (await api(page, 'GET', `/api/v1/runs/${runId}`)).body
    const result = await seeRun(page, runId, 'TC-39-verdict')
    await page.goto(BASE + '/runs')
    await sleep(1000)
    const row = oneLine(await text(page.getByRole('table', { name: 'Runs' }).getByRole('row').filter({ hasText: `Run #${runId}` })))
    const rule = (await rulesOf(page, id)).find((r) => r.metric === 'P95')
    await must(await api(page, 'PUT', `/api/v1/scenarios/${id}/rules/${rule.id}`, { ...P95, tolerance: 1000 }), 200, 'rule')
    const afterRuleChange = await seeRun(page, runId, 'TC-39-after-rule-change')
    await defaultRules(page, id)
    return {
      whileRunning, seen: seen.map((s) => ({ page: s.page, msAfterEndShown: end ? s.at - end : null })),
      verdict: { verdict: verdict.verdict, computedAt: verdict.computedAt, lastReportAt: verdict.lastReportAt },
      result, row, afterRuleChange,
    }
  })

  tc('TC-40', async () => {
    const page = await asDev()
    const { id, run } = await rulesScenario(page)
    // Step 4 needs the baseline of 10 VUs; TC-42 replaces it with one of the gate's load
    await setBaseline(page, run)
    await defaultRules(page, id)
    const fresh = await newScenario(page, 'qa-verdict')
    const noBaseline = await seeRun(page, (await finishedRun(page, fresh)).id, 'TC-40-no-baseline')
    const cancelledId = await startRun(page, id, { duration: 60 })
    await running(page, cancelledId)
    await cancel(page, cancelledId)
    await ended(page, cancelledId, 30)
    const cancelled = await seeRun(page, cancelledId, 'TC-40-cancelled')
    await newVersion(page, fresh, 1, script("throw new Error('broken on purpose')", 'export default function () {}'))
    const failed = await seeRun(page, (await finishedRun(page, fresh, { vus: 2, workers: 1, duration: 10 })).id, 'TC-40-failed')
    const rule = await must(await api(page, 'POST', `/api/v1/scenarios/${id}/rules`,
      { metric: 'RPS', operator: 'GTE', toleranceType: 'PERCENT', tolerance: 0, confirmRuns: 1 }), 201, 'rule')
    const slowId = (await finishedRun(page, id, { vus: 5 })).id
    const broken = await seeRun(page, slowId, 'TC-40-fail')
    const viewer = await asViewer()
    const viewerSees = { ...(await seeRun(viewer, slowId, 'TC-40-viewer')), narrow: await narrow(viewer, 'TC-40-viewer') }
    await must(await api(page, 'DELETE', `/api/v1/scenarios/${id}/rules/${rule.id}`), 204, 'delete of the rule')
    return { noBaseline, cancelled, failed, broken, viewerSees, afterDelete: (await seeRun(page, slowId, 'TC-40-after-delete')).badge }
  })

  // ---- CI: start by token, quality gate (US-15, US-16, US-14) -----------------------------------------------------------
  tc('TC-41', async () => {
    const page = await asDev()
    const { id } = await rulesScenario(page)
    const created = (await api(page, 'POST', '/api/v1/tokens', { name: `qa-ci-start-${Date.now().toString(36)}`, expiry: 'DAYS_90' })).body
    const body = { scenarioId: id, targetUrl: TARGET, profile: { type: 'constant-vus', vus: 4 }, durationSec: 60, workers: 2 }
    await freeWorkers(page, 2)
    const started = await bearer(created.value, 'POST', '/api/v1/runs', body)
    await must(started, 202, 'start by token')
    const runId = started.body.runId
    const { run } = (await bearer(created.value, 'GET', started.location)).body
    await page.goto(`${BASE}/runs/${runId}`)
    await sleep(1200)
    const startedBy = async () => oneLine(await text(main(page).getByText(/\((API token|web app)\) on/)))
    const onPage = { startedBy: await startedBy(), shot: await shot(page, 'TC-41-api-run') }
    await page.goto(BASE + '/runs')
    await sleep(800)
    onPage.inList = await page.getByRole('link', { name: `Run #${runId}`, exact: true }).count()
    const cancelled = { answer: (await bearer(created.value, 'POST', `/api/v1/runs/${runId}/cancel`)).status, status: (await ended(page, runId, 30)).run.status }
    const webId = await startOnForm(page, id, { vus: 4, duration: 60, workers: 2 })
    await sleep(1200)
    const web = { runId: webId, startedBy: await startedBy(), shot: await shot(page, 'TC-41-web-run') }
    await cancel(page, webId)
    const log = await audit('run.started', 'TC-41', 10)
    const entries = log.entries.filter((e) => [runId, webId].includes(e.details.run))
    await api(page, 'DELETE', `/api/v1/tokens/${created.token.id}`)
    const total = async () => (await api(page, 'GET', '/api/v1/runs?size=1')).body.total
    const before = await total()
    const revoked = { answer: refusal(await bearer(created.value, 'POST', '/api/v1/runs', body)), newRuns: (await total()) - before }
    return { started, read: { source: run.source, startedBy: run.startedBy }, onPage, cancelled, web, audit: { entries, shot: log.shot }, revoked }
  })

  /** Runs scripts/ltp-gate.sh as a pipeline does; `onStart(runId)` is called once it printed the run. */
  async function gate(token, args, onStart) {
    const env = { ...process.env, LTP_URL: BASE, LTP_INSECURE: '1', LTP_TOKEN: token, GITHUB_ACTIONS: '', GITHUB_STEP_SUMMARY: '' }
    const child = spawn('sh', ['scripts/ltp-gate.sh', ...args.map(String)], { cwd: root, env })
    const out = { exit: null, runId: null, stderr: '', stdout: '' }
    let side
    child.stdout.on('data', (chunk) => (out.stdout += chunk))
    child.stderr.on('data', (chunk) => {
      out.stderr += chunk
      const id = out.stderr.match(/^Run (\d+) started/m)?.[1]
      if (id && !out.runId) {
        out.runId = Number(id)
        side = Promise.resolve(onStart?.(out.runId)).catch((e) => (out.duringRun = `ERROR ${e}`))
      }
    })
    out.exit = await new Promise((resolve, reject) => child.on('error', reject).on('close', resolve))
    await side
    // One of the many "PENDING (RUNNING)" lines is enough
    const lines = out.stderr.trim().split(/\r?\n/)
    const pending = lines.filter((l) => l.includes('PENDING'))
    out.pending = { lines: pending.length, statuses: [...new Set(pending.map((l) => l.match(/\((\w+)\)/)?.[1]))] }
    out.stderr = lines.filter((l) => !l.includes('PENDING'))
    const json = out.stdout.trim()
    out.stdout = json.startsWith('{') ? JSON.parse(json) : json
    return out
  }
  /** `qa-rules` with a baseline of the gate's own load: runs of another load are not comparable. */
  async function gateScenario(page) {
    const { id } = await rulesScenario(page)
    if (!state.rules.gateBaseline) {
      state.rules.gateBaseline = (await finishedRun(page, id, { rate: 50, duration: 60 })).id
    }
    await setBaseline(page, state.rules.gateBaseline)
    await defaultRules(page, id)
    return id
  }
  const gateArgs = (id, ...more) => ['--scenario', id, '--target', TARGET, '--rate', 50, '--duration', 60, '--workers', 2, ...more]
  const gateRun = async (page, ...args) => {
    await freeWorkers(page, 2)
    return gate(...args)
  }

  tc('TC-42', async () => {
    const page = await asDev()
    demoAdmin('reset')
    const id = await gateScenario(page)
    const fresh = await newScenario(page, 'qa-gate')
    const token = await devToken(page)
    try {
      let live
      const good = await gateRun(page, token, gateArgs(id), async (runId) => {
        await page.goto(`${BASE}/runs/${runId}`)
        await sleep(8000)
        live = await shot(page, 'TC-42-running')
      })
      const goodPage = await seeRun(page, good.runId, 'TC-42-pass')
      demoAdmin('latency?factor=1.3')
      const slow = await gateRun(page, token, gateArgs(id))
      const slowPage = await seeRun(page, slow.runId, 'TC-42-fail')
      demoAdmin('reset')
      // Nothing is measured here, so both go at the same time, two workers each
      await freeWorkers(page, 4)
      const [fail, pass] = await Promise.all([gate(token, gateArgs(fresh)), gate(token, gateArgs(fresh, '--on-no-baseline', 'pass'))])
      const noBaseline = { fail, pass }
      const cancelled = await gateRun(page, token, gateArgs(id).map((a) => (a === 60 ? 120 : a)), async (runId) => {
        await page.goto(`${BASE}/runs/${runId}`)
        await sleep(20_000)
        await page.getByRole('button', { name: 'Cancel run' }).click()
        await page.getByRole('dialog').getByRole('button', { name: 'Cancel run' }).click()
      })
      const viewer = await asViewer()
      const read = async () => (await api(viewer, 'GET', `/api/v1/runs/${slow.runId}/gate`)).body
      const [first, second] = [await read(), await read()]
      const viewerReads = { answer: first, sameTwice: JSON.stringify(first) === JSON.stringify(second), sameAsScript: JSON.stringify(first) === JSON.stringify(slow.stdout) }
      return { good, live, goodPage, slow, slowPage, noBaseline, cancelled, viewerReads }
    } finally {
      demoAdmin('reset')
    }
  })

  tc('TC-43', async () => {
    const page = await asDev()
    demoAdmin('reset')
    const id = await gateScenario(page)
    const token = await devToken(page)
    await openScenario(page, id)
    await ruleItem(page, 'p95 ≤ baseline + 10 %').getByRole('button', { name: 'Change' }).click()
    const form = page.getByRole('dialog', { name: 'Change the rule' })
    const refused = {}
    for (const value of ['0', '6']) {
      await confirmation(form).fill(value)
      await form.getByRole('button', { name: 'Save the rule' }).click()
      await sleep(600)
      refused[value] = { messages: await form.locator('.mantine-InputWrapper-error').allInnerTexts(), open: await form.isVisible(),
        stored: (await rulesOf(page, id)).find((r) => r.metric === 'P95').confirmRuns, shot: await shot(page, `TC-43-confirmation-${value}`) }
    }
    await confirmation(form).fill('2')
    await sleep(300)
    const set = { form: oneLine(await text(form.getByText(/^Later runs must keep/))), dialogNarrow: await narrow(page, 'TC-43-dialog') }
    await form.getByRole('button', { name: 'Save the rule' }).click()
    await form.waitFor({ state: 'hidden' })
    await sleep(500)
    Object.assign(set, { listed: oneLine(await text(ruleItem(page, 'p95 ≤ baseline + 10 %'))), narrow: await narrow(page, 'TC-43-scenario'), dark: await dark(page, 'TC-43-scenario') })
    // The slow run of TC-42 broke the same rule: a run that keeps it ends that count (ADR-0034)
    const kept = await gateRun(page, token, gateArgs(id))
    try {
      demoAdmin('latency?factor=1.3')
      const first = await gateRun(page, token, gateArgs(id))
      const firstPage = { ...(await seeRun(page, first.runId, 'TC-43-warn')), dark: await dark(page, 'TC-43-warn') }
      const cancelledId = await startRun(page, id, { rate: 50, duration: 60 })
      await running(page, cancelledId)
      await sleep(10_000)
      await cancel(page, cancelledId)
      const cancelled = (await ended(page, cancelledId, 30)).run.verdict
      const second = await gateRun(page, token, gateArgs(id))
      const secondPage = { ...(await seeRun(page, second.runId, 'TC-43-fail')), dark: await dark(page, 'TC-43-fail') }
      const rule = (await rulesOf(page, id)).find((r) => r.metric === 'P95')
      await must(await api(page, 'PUT', `/api/v1/scenarios/${id}/rules/${rule.id}`, { ...P95, tolerance: 11, confirmRuns: 2 }), 200, 'rule')
      const third = await gateRun(page, token, gateArgs(id))
      const thirdPage = await seeRun(page, third.runId, 'TC-43-warn-again')
      await defaultRules(page, id)
      return { refused, set, kept, first, firstPage, cancelled, second, secondPage, third, thirdPage, audit: await audit('rule.updated', 'TC-43', 5) }
    } finally {
      demoAdmin('reset')
      await defaultRules(page, id)
    }
  })

  // ---- run history, comparison, trend, errors: on the demo data --------------------------------------------------------
  /** Demo times are UTC, so the browser is too. */
  const UTC = { timezoneId: 'UTC' }
  async function demo(page) {
    const { body } = await api(page, 'GET', '/api/v1/scenarios')
    const find = (name) => body.find((s) => s.name === `Demo: ${name}`)?.id
    const ids = { search: find('Search'), catalogue: find('Product catalogue'), checkout: find('Checkout'), smoke: find('Smoke test') }
    if (!ids.search) throw new Error('no demo data: load database/seed/demo-data.sql into the QA database first (testing/README.md)')
    const all = []
    for (let p = 0; ; p++) {
      const { items, total } = (await api(page, 'GET', `/api/v1/runs?size=100&page=${p}`)).body
      all.push(...items)
      if (!items.length || all.length >= total) break
    }
    const at = (scenarioId, time) => {
      const run = all.find((r) => r.scenarioId === scenarioId && r.createdAt.startsWith(time))
      if (!run) throw new Error(`no demo run at ${time}`)
      return run.id
    }
    return { ...ids, at }
  }
  const history = (page) => region(page, 'Run history')
  const runLinks = (scope) => scope.getByRole('link', { name: /^Run #/ }).allInnerTexts()
  async function choose(page, scope, label, option) {
    await scope.getByRole('combobox', { name: label, exact: true }).click()
    await page.getByRole('option', { name: option, exact: true }).click()
    await sleep(900)
  }

  tc('TC-44', async () => {
    const page = await asDev(UTC)
    const { search } = await demo(page)
    await page.goto(`${BASE}/scenarios/${search}`)
    const list = history(page)
    await list.getByRole('link', { name: /^Run #/ }).first().waitFor()
    const count = async () => oneLine(await text(list.getByRole('group', { name: 'Filters' }).getByRole('status')))
    const all = { count: await count(), runs: (await runLinks(list)).length, firstRow: oneLine(await text(list.getByRole('row').nth(1))), shot: await shot(page, 'TC-44-history') }
    const t0 = Date.now()
    await list.getByRole('combobox', { name: 'Verdict' }).click()
    await page.getByRole('option', { name: 'Fail', exact: true }).click()
    await list.getByText('6 runs', { exact: true }).waitFor()
    const failed = { ms: Date.now() - t0, count: await count(), rows: (await list.getByRole('row').allInnerTexts()).slice(1).map(oneLine), url: page.url().replace(BASE, ''),
      shot: await shot(page, 'TC-44-fail'), narrow: await narrow(page, 'TC-44-fail') }
    const from = list.getByLabel('From', { exact: true })
    const to = list.getByLabel('To', { exact: true })
    await from.fill('2026-11-29')
    await sleep(900)
    const since = { count: await count(), rows: (await list.getByRole('row').allInnerTexts()).slice(1).map(oneLine) }
    await to.fill('2026-11-28')
    await sleep(900)
    const wrongOrder = { messages: await list.locator('.mantine-InputWrapper-error').allInnerTexts(), runs: (await runLinks(list)).length, shot: await shot(page, 'TC-44-wrong-order') }
    await to.fill('2026-11-29')
    await sleep(900)
    const oneDay = await runLinks(list)
    await page.reload()
    await list.getByRole('link', { name: /^Run #/ }).first().waitFor()
    const reloaded = await runLinks(list)
    await list.getByRole('link', { name: /^Run #/ }).first().click()
    await page.waitForURL(/\/runs\/\d+$/)
    await page.goBack()
    await list.getByRole('link', { name: /^Run #/ }).first().waitFor()
    const back = await runLinks(list)
    await list.getByRole('button', { name: 'Clear filters' }).click()
    await choose(page, list, 'Status', 'Cancelled')
    const cancelled = { empty: await list.getByText('No runs match these filters').count(), shot: await shot(page, 'TC-44-none') }

    await page.goto(BASE + '/runs')
    await choose(page, main(page), 'Verdict', 'Fail')
    const everywhere = { rows: (await main(page).getByRole('row').allInnerTexts()).slice(1).map(oneLine), shot: await shot(page, 'TC-44-runs-fail') }
    await main(page).getByRole('button', { name: 'Clear filters' }).click()
    await sleep(800)
    // The second window
    const runId = await startRun(page, state.scenarioId, { vus: 2, workers: 1, duration: 10 })
    const seen = []
    await until(async () => {
      const row = main(page).getByRole('row').filter({ hasText: `Run #${runId}` })
      const now = (await row.count()) ? (await row.getByRole('cell').nth(1).innerText()) + ' · ' + (await row.getByRole('cell').nth(2).innerText()) : 'not in the list'
      if (seen.at(-1) !== now) seen.push(now)
      return /COMPLETED/.test(now) && !/pending|–/i.test(now)
    }, 60, 200)
    everywhere.newRun = { runId, seen }

    const viewer = await asViewer(WIDE, UTC)
    await viewer.goto(`${BASE}/scenarios/${search}?verdict=FAIL`)
    await history(viewer).getByRole('link', { name: /^Run #/ }).first().waitFor()
    const viewerSees = { rows: (await history(viewer).getByRole('row').allInnerTexts()).slice(1).map(oneLine), shot: await shot(viewer, 'TC-44-viewer'), narrow: await narrow(viewer, 'TC-44-viewer') }
    return { all, failed, since, wrongOrder, oneDay, reloaded, back, cancelled, everywhere, viewerSees }
  })

  tc('TC-45', async () => {
    const page = await asDev(UTC)
    const { search, catalogue, checkout, at } = await demo(page)
    const baselineRun = at(search, '2026-11-26T03:00')
    const slow = at(search, '2026-11-30T15:00')
    const compared = async (p, name) => {
      await region(p, 'Differences').waitFor()
      await sleep(900)
      return {
        url: p.url().replace(BASE, ''), warnings: (await p.getByRole('alert').allInnerTexts()).map(oneLine),
        differences: oneLine(await text(region(p, 'Differences'))), lines: await p.locator('.recharts-line-curve').count(),
        dashed: await p.locator('.recharts-line-curve[stroke-dasharray]').count(), shot: await shot(p, name),
      }
    }
    await page.goto(`${BASE}/scenarios/${search}`)
    const list = history(page)
    const box = (id) => list.getByRole('checkbox', { name: `Compare run #${id}`, exact: true })
    const bar = list.getByRole('group', { name: 'Compare two runs' })
    await box(slow).check()
    const ticked = { first: await text(bar.getByRole('status')) }
    await box(baselineRun).scrollIntoViewIfNeeded()
    await box(baselineRun).check()
    await sleep(400)
    ticked.second = await text(bar.getByRole('status'))
    ticked.locked = await list.getByRole('checkbox', { disabled: true }).count()
    ticked.barInView = await bar.getByRole('link', { name: 'Compare' }).evaluate((e) => { const r = e.getBoundingClientRect(); return r.top >= 0 && r.bottom <= window.innerHeight })
    await page.screenshot({ path: join(h.out, 'TC-45-bar.png') }) // the visible part only: the bar is sticky
    ticked.shot = 'TC-45-bar.png'
    ticked.narrow = await narrow(page, 'TC-45-history')
    await bar.getByRole('link', { name: 'Compare' }).click()
    const usual = { ...(await compared(page, 'TC-45-compare')), narrow: await narrow(page, 'TC-45-compare'), dark: await dark(page, 'TC-45-compare') }
    await page.getByRole('link', { name: 'Swap the runs' }).click()
    await sleep(800)
    const swapped = await compared(page, 'TC-45-swapped')
    await page.goto(`${BASE}/runs/${slow}`)
    await page.getByRole('link', { name: 'Compare with the baseline' }).click()
    const fromRun = { url: (await compared(page, 'TC-45-from-run')).url }
    const open = async (a, b, name) => {
      await page.goto(`${BASE}/runs/compare?a=${a}&b=${b}`)
      return compared(page, name)
    }
    const [v2, v3, stopped] = ['2026-12-01T09:00', '2026-12-01T10:15', '2026-12-02T14:00'].map((t) => at(catalogue, t))
    const otherSetup = (await open(v2, v3, 'TC-45-other-setup')).warnings
    const partial = (await open(v3, stopped, 'TC-45-partial')).warnings
    const refused = {}
    for (const [name, a, b] of [['noResults', at(checkout, '2026-12-01T11:00'), at(checkout, '2026-12-03T15:00')], ['otherScenario', slow, v3], ['sameRun', slow, slow]]) {
      await page.goto(`${BASE}/runs/compare?a=${a}&b=${b}`)
      await sleep(1500)
      refused[name] = { page: oneLine(await text(main(page))), shot: await shot(page, `TC-45-${name}`) }
    }
    const viewer = await asViewer(WIDE, UTC)
    await viewer.goto(`${BASE}/runs/compare?a=${baselineRun}&b=${slow}`)
    const viewerDifferences = await compared(viewer, 'TC-45-viewer')
    const viewerSees = {
      sameNumbers: viewerDifferences.differences === usual.differences, narrow: await narrow(viewer, 'TC-45-viewer'),
      sides: (await viewer.getByRole('region', { name: /: run #/ }).allInnerTexts()).map(oneLine),
    }
    return { ticked, usual, swapped, fromRun, otherSetup, partial, refused, viewerSees }
  })

  tc('TC-46', async () => {
    const page = await asDev(UTC)
    const { search, catalogue, smoke } = await demo(page)
    const trend = (p) => region(p, 'p95 trend')
    const chart = (p) => trend(p).getByRole('img', { name: /^p95 in ms/ })
    const marks = (p) => chart(p).locator('g[data-kind]').evaluateAll((all) => all.map((g) => `${g.dataset.kind}${g.dataset.hollow === 'true' ? ' hollow' : ''}${g.dataset.baseline === 'true' ? ' baseline' : ''}`))
    const see = async (p, name) => {
      await trend(p).scrollIntoViewIfNeeded()
      await chart(p).waitFor()
      await sleep(900)
      return {
        sentence: await text(trend(p).getByText(/^Newest run/)), label: await chart(p).getAttribute('aria-label'), marks: await marks(p),
        baselineLine: await chart(p).locator('.recharts-reference-line-line').count(),
        legend: (await trend(p).getByRole('list', { name: 'Marks in the chart' }).getByRole('listitem').allInnerTexts()).map(oneLine), shot: await shot(p, name),
      }
    }
    await page.goto(`${BASE}/scenarios/${catalogue}`)
    const five = { ...(await see(page, 'TC-46-catalogue')), narrow: await narrow(page, 'TC-46-catalogue'), dark: await dark(page, 'TC-46-catalogue') }
    await chart(page).scrollIntoViewIfNeeded()
    const mark = await chart(page).locator('g[data-kind=partial]').boundingBox()
    await page.mouse.move(mark.x + mark.width / 2, mark.y + mark.height / 2)
    await sleep(500)
    const tooltip = { text: oneLine(await text(chart(page).locator('.recharts-tooltip-wrapper'))), shot: 'TC-46-tooltip.png' }
    await page.screenshot({ path: join(h.out, tooltip.shot) })
    await trend(page).getByRole('button', { name: /^Show the values/ }).click()
    await sleep(500)
    const rows = trend(page).getByRole('list', { name: /^p95 of every run/ }).getByRole('listitem')
    const values = (await rows.allInnerTexts()).map(oneLine)
    await rows.first().getByRole('link').click()
    await page.waitForURL(/\/runs\/\d+$/)
    const opened = page.url().replace(BASE, '')
    await page.goBack()
    await chart(page).waitFor()

    await page.goto(`${BASE}/scenarios/${search}`)
    const twenty = await see(page, 'TC-46-search-20')
    await choose(page, trend(page), 'Runs in the chart', 'Last 10')
    await page.reload()
    const ten = { url: page.url().replace(BASE, ''), ...(await see(page, 'TC-46-search-10')) }
    await choose(page, history(page), 'Verdict', 'Fail')
    const filtered = { url: page.url().replace(BASE, ''), listed: (await runLinks(history(page))).length, chartUnchanged: (await marks(page)).join() === ten.marks.join() }
    await page.goto(`${BASE}/scenarios/${smoke}`)
    const noBaseline = await see(page, 'TC-46-smoke')

    const id = await newScenario(page, `qa-trend-${Date.now().toString(36)}`)
    await page.goto(`${BASE}/scenarios/${id}`)
    await sleep(1000)
    const empty = oneLine(await text(trend(page)))
    const runId = await startRun(page, id, { vus: 2, workers: 1, duration: 10 })
    const done = await ended(page, runId, 60)
    const appeared = await until(async () => (await chart(page).count()) > 0, 20, 200)
    const live = { appeared, secondsAfterEnd: (Date.now() - Date.parse(done.run.finishedAt)) / 1000, sentence: await text(trend(page).getByText(/^Newest run/)), shot: await shot(page, 'TC-46-live') }
    const viewer = await asViewer(WIDE, UTC)
    await viewer.goto(`${BASE}/scenarios/${catalogue}`)
    const viewerSees = { ...(await see(viewer, 'TC-46-viewer')), narrow: await narrow(viewer, 'TC-46-viewer') }
    return { five, tooltip, values, opened, twenty, ten, filtered, noBaseline, empty, live, viewerSees }
  })

  tc('TC-47', async () => {
    const page = await asDev(UTC)
    const { smoke, checkout, at } = await demo(page)
    const id = await newScenario(page, `qa-errors-${Date.now().toString(36)}`, script('const url = settings.url;', 'export default function () {', '  http.get(url);', '}'))
    const load = { vus: 1, workers: 1, duration: 10 }
    const box = async (p) => (await main(p).getByRole('alert').allInnerTexts()).map(oneLine)
    // The page is left open from the start on: the errors must appear without a reload
    const failedId = await startOnForm(page, id, load)
    await ended(page, failedId, 60)
    await sleep(2000)
    const loadError = { runId: failedId, alerts: await box(page), shot: await shot(page, 'TC-47-load-error'), narrow: await narrow(page, 'TC-47-load-error'), dark: await dark(page, 'TC-47-load-error') }
    await newVersion(page, id, 1, script('export default function () {', "  console.error('secret');", "  throw new Error('no items at ' + __ENV.BASE_URL + '/products?page=1');", '}'))
    const thrownId = await startOnForm(page, id, load)
    await ended(page, thrownId, 90)
    await sleep(2000)
    const thrown = { runId: thrownId, status: await text(main(page).getByText(/^(COMPLETED|FAILED)$/)), alerts: await box(page),
      secretShown: (await main(page).innerText()).includes('secret'), shot: await shot(page, 'TC-47-thrown'), narrow: await narrow(page, 'TC-47-thrown'), dark: await dark(page, 'TC-47-thrown') }
    const demoRuns = {}
    for (const [name, runId] of [['aborted', at(smoke, '2026-12-02T09:30')], ['threw', at(checkout, '2026-12-03T15:00')]]) {
      await page.goto(`${BASE}/runs/${runId}`)
      await sleep(1200)
      demoRuns[name] = { runId, alerts: await box(page), shot: await shot(page, `TC-47-demo-${name}`) }
    }
    await page.goto(BASE + '/targets')
    await page.getByRole('textbox', { name: /^Host/ }).fill('not a host')
    await page.getByRole('button', { name: 'Add host' }).click()
    await sleep(900)
    const badHost = { messages: await messages(page), shot: await shot(page, 'TC-47-host') }
    const badId = refusal(await api(page, 'GET', '/api/v1/runs/abc'))
    const viewer = await asViewer(WIDE, UTC)
    const viewerSees = {}
    for (const [name, runId] of [['loadError', failedId], ['thrown', thrownId]]) {
      await viewer.goto(`${BASE}/runs/${runId}`)
      await sleep(1200)
      viewerSees[name] = { alerts: await box(viewer), shot: await shot(viewer, `TC-47-viewer-${name}`), narrow: await narrow(viewer, `TC-47-viewer-${name}`) }
    }
    return { loadError, thrown, demoRuns, badHost, badId, viewerSees }
  })

  // ---- deleting a target cancels its runs (DEF-14) ------------------------------------------------------------------------
  tc('TC-48', async () => {
    const page = await asDev()
    const admin = await asAdmin()
    const load = { vus: 5, workers: 1, duration: 120 }
    try {
      const runId = await startOnForm(page, state.scenarioId, load)
      await running(page, runId)
      await sleep(5000)
      await admin.goto(BASE + '/targets')
      const card = targetCard(admin, 'demo-target')
      await card.getByRole('button', { name: 'Delete' }).click()
      await card.getByRole('list', { name: 'Tests that are cancelled' }).waitFor()
      const confirmation = { text: oneLine(await text(card.getByRole('alert'))), shot: await shot(admin, 'TC-48-confirm'), narrow: await narrow(admin, 'TC-48-confirm') }
      await card.getByRole('button', { name: 'Keep it' }).click()
      await sleep(1000)
      const kept = { run: (await api(page, 'GET', `/api/v1/runs/${runId}`)).body.run.status, target: await card.count() }
      await card.getByRole('button', { name: 'Delete' }).click()
      await sleep(800)
      const t0 = Date.now()
      await card.getByRole('button', { name: 'Delete target' }).click()
      const seen = []
      await until(async () => {
        const status = await text(main(page).getByText(/^(RUNNING|CANCELLING|CANCELLED|COMPLETED|FAILED)$/))
        if (seen.at(-1)?.status !== status) seen.push({ status, afterMs: Date.now() - t0 })
        return status === 'CANCELLED'
      }, 30, 100)
      await sleep(1500)
      const line = (p) => text(main(p).getByText(/^Cancelled /).first())
      const cancelled = { seen, line: await line(page), partial: await main(page).getByText(/partial/i).count(), shot: await shot(page, 'TC-48-cancelled') }
      await until(() => k6Containers() === 0, 12)
      const left = { k6Containers: k6Containers(), afterMs: Date.now() - t0 }
      const again = await tryStart(page, { ...load, target: TARGET, scenarioId: state.scenarioId }, 'TC-48-refused')
      const log = { deleted: (await audit('target.deleted', 'TC-48', 1)).entries[0], cancelled: (await audit('run.cancelled', 'TC-48', 1)).entries[0] }
      const viewer = await asViewer()
      await viewer.goto(`${BASE}/runs/${runId}`)
      await sleep(1200)
      const viewerSees = { line: await line(viewer), shot: await shot(viewer, 'TC-48-viewer') }
      verifyDemoTarget()
      const withoutRun = await deleteDemoTarget(admin)
      return { runId, confirmation, kept, cancelled, left, again, audit: log, viewerSees, withoutRun }
    } finally {
      state.restored = verifyDemoTarget()
    }
  })
}
