import type { Page } from '@playwright/test'

/**
 * Fake Control Service answers for the e2e tests. CI runs these tests against the Vite dev server only,
 * with no backend, so every `/api` call is answered here in the browser. Sign-in, `me`, sign-out,
 * scenarios and their versions behave like the real endpoints, and the worker list comes from the
 * options. Started runs are kept: a run is QUEUED when started and RUNNING from its second read on, as
 * if every worker had started k6 by then (US-03). A cancelled run is CANCELLING and CANCELLED from its
 * second read on, as if every worker had stopped k6 by then (US-04). The run limits (US-22) start at the defaults and can be
 * changed; a start over them is refused like the real one. Any other call gets 404, so a missing fake
 * shows up.
 */
export const ADMIN = { id: 1, login: 'admin', role: 'ADMIN' }

export const FAKE_PASSWORD = 'correct-horse-battery-staple'

export const SAMPLE_SCENARIO_SCRIPT =
  "import http from 'k6/http';\nexport default function () {\n  http.get(__ENV.BASE_URL + '/');\n}\n"

interface FakeScenarioInput {
  name: string
  description?: string
  /** Version 1, 2, ... in order. */
  scripts: string[]
}

interface FakeScenario {
  id: number
  name: string
  description?: string
  versions: { version: number; script: string }[]
}

export interface FakeWorker {
  id: number
  name: string
  status: 'ONLINE' | 'BUSY' | 'LOST' | 'OFFLINE'
  cpus: number
  memMb: number
  version: string
  lastHeartbeatAt: string
  registeredAt: string
}

type FakeProfile =
  | { type: 'constant-vus'; vus: number }
  | { type: 'constant-arrival-rate'; rate: number; preAllocatedVus: number; maxVus: number | null }

export interface FakeRunInput {
  scenarioId: number
  status: 'QUEUED' | 'RUNNING' | 'CANCELLING' | 'COMPLETED' | 'FAILED' | 'CANCELLED'
  profile: FakeProfile
  workers: number
  durationSec: number
  targetUrl?: string
  /** For FAILED: why; for CANCELLED: the workers that did not confirm the stop. */
  failureReason?: string
  /** T-15: what k6 logged as errors. */
  k6Errors?: string
  /** DEF-14: cancelled because its target was deleted. */
  withTarget?: boolean
  /** For CANCELLING and CANCELLED. */
  cancelledBy?: string
  /** US-07: the last worker was lost 20 s after the start and an extra worker took its segment over. */
  reassigned?: boolean
  /** The scenario version it ran; by default the scenario's latest. */
  version?: number
  /** US-13: what it measured instead of the usual numbers, e.g. to break a rule against the baseline. */
  results?: Partial<Record<'p95' | 'p99' | 'mean' | 'rps' | 'errorRate', number>>
  /** US-18: when it was requested; by default every run at the same time. */
  createdAt?: string
}

interface FakeRun extends FakeRunInput {
  id: number
  scenarioVersion: number
  targetUrl: string
  createdAt: string
  startedAt: string | null
  reads: number
  cancelRequestedAt?: string
}

/** An audit log entry as the Control Service lists it (admins only). */
export interface FakeAuditEntry {
  id: number
  at: string
  action: string
  actorKind: 'USER' | 'ANONYMOUS' | 'SYSTEM' | 'TOKEN'
  actor: string | null
  ip: string | null
  details: Record<string, unknown>
}

/** A target (US-21) as it exists from the start; ids are given by position (1, 2, ...). */
export interface FakeTarget {
  host: string
  status?: 'PENDING' | 'FAILED' | 'VERIFIED'
  createdBy?: string
  /** Whether the signed-in admin may verify and delete it; false shows it as a colleague's host would. */
  canManage?: boolean
  lastError?: string | null
}

/** An API token of the signed-in admin (US-24); the list never holds the token itself. */
export interface FakeToken {
  name: string
  status?: 'ACTIVE' | 'EXPIRED' | 'REVOKED'
  /** Null: never expires. By default 90 days after creation. */
  expiresAt?: string | null
  lastUsedAt?: string | null
}

/** The Demo Target, verified when the stack starts (as in deploy/smoke/verify-demo-target.sh). */
export const DEMO_TARGET: FakeTarget = { host: 'demo-target', status: 'VERIFIED' }

interface FakeApiOptions {
  signedIn: boolean
  /** Targets that exist from the start; by default the verified Demo Target. */
  targets?: FakeTarget[]
  /** Hosts that serve their token, so "Verify now" finds it; every other check fails. */
  serving?: string[]
  /** Audit log entries, newest first. */
  audit?: FakeAuditEntry[]
  /** Runs that exist from the start; they refer to `scenarios` by position (1, 2, ...). */
  runs?: FakeRunInput[]
  /** Scenarios that exist from the start. */
  scenarios?: FakeScenarioInput[]
  /** What GET /api/v1/workers answers; a function is asked on every call (the page refreshes every 2 s). */
  workers?: FakeWorker[] | (() => FakeWorker[])
  /** US-09: whether the live streams open (the default) or the server refuses them. */
  live?: 'stream' | 'refused'
  /** US-24: the admin's API tokens from the start. */
  tokens?: FakeToken[]
  /** US-11: ids of runs (100, 101, ...) that were made the baseline, in order; the last of a scenario is active. */
  baselines?: number[]
  /** US-12: rules that exist from the start; a scenario without any gets the defaults with its first baseline. */
  rules?: FakeRuleInput[]
}

/** A threshold rule (US-12); `scenarioId` refers to `scenarios` by position (1, 2, ...). */
export interface FakeRuleInput {
  scenarioId: number
  metric: 'P95' | 'P99' | 'AVG' | 'ERROR_RATE' | 'RPS'
  operator: 'LTE' | 'GTE'
  toleranceType: 'PERCENT' | 'ABSOLUTE'
  tolerance: number
  /** US-14: on how many runs in a row it must be broken before a run fails; 1 when left out. */
  confirmRuns?: number
}

/** How often the fake stream reads what it pushes: as often as the page read before it had a stream. */
const STREAM_EVERY_MS = 2000

/**
 * The browser's EventSource, replaced before the app loads (US-09). Vite's dev server has no stream to
 * offer, so a stream to `/api/v1/runs/{id}/stream` reads the run every {@link STREAM_EVERY_MS} through the
 * fake API and pushes it as `status`, or as `summary` once its results are final; `/api/v1/live/overview/stream`
 * pushes `overview` the same way. `window.__ltpLive.fail()` breaks every open stream as a lost connection
 * would. Runs in the page, so it uses nothing from this module.
 */
function installFakeEventSource({ refused, every }: { refused: boolean; every: number }) {
  const sources: FakeEventSource[] = []
  class FakeEventSource extends EventTarget {
    static readonly CONNECTING = 0
    static readonly OPEN = 1
    static readonly CLOSED = 2
    readonly url: string
    readonly withCredentials = false
    readyState = 0
    onopen: ((event: Event) => void) | null = null
    onerror: ((event: Event) => void) | null = null
    onmessage: ((event: MessageEvent) => void) | null = null
    private timer: ReturnType<typeof setTimeout> | undefined

    constructor(url: string) {
      super()
      this.url = new URL(url, location.href).pathname
      sources.push(this)
      setTimeout(() => this.start(), 50)
    }

    private start() {
      if (this.readyState === 2) return
      const run = /^\/api\/v1\/runs\/(\d+)\/stream$/.exec(this.url)
      const overview = this.url === '/api/v1/live/overview/stream'
      if (refused || (!run && !overview)) return this.fail()
      this.readyState = 1
      this.onopen?.(new Event('open'))
      const read = async () => {
        if (this.readyState !== 1) return
        const response = await fetch(run ? `/api/v1/runs/${run[1]}` : '/api/v1/live/overview')
        if (!response.ok) return this.fail()
        const data = await response.json()
        if (this.readyState !== 1) return
        if (overview) this.emit('overview', data)
        else {
          this.emit(data.summary?.done ? 'summary' : 'status', data)
          if (run && (data.run.status === 'RUNNING' || data.run.status === 'CANCELLING')) await this.second(run[1]!)
        }
        this.timer = setTimeout(read, every)
      }
      // The page has just read it; the first push comes as the next read would have
      this.timer = setTimeout(read, overview ? 0 : every)
    }

    /** The run's newest second with its last 10 seconds, as the server pushes each closed second. */
    private async second(id: string) {
      const response = await fetch(`/api/v1/runs/${id}/metrics`)
      if (!response.ok || this.readyState !== 1) return
      const seconds = (await response.json()) as { requests: number; failed: number; p95: number | null }[]
      const window = seconds.slice(-10)
      const requests = window.reduce((sum, second) => sum + second.requests, 0)
      const failed = window.reduce((sum, second) => sum + second.failed, 0)
      const now = Date.now()
      this.emit('second', {
        metrics: seconds.at(-1),
        segments: [],
        workerReportedAt: new Date(now - 900).toISOString(),
        closedAt: new Date(now - 100).toISOString(),
        emittedAt: new Date(now).toISOString(),
        last10s: {
          seconds: window.length,
          requests,
          failed,
          rps: requests / window.length,
          errorRate: requests > 0 ? failed / requests : null,
          p95: Math.max(...window.map((second) => second.p95 ?? 0)),
        },
      })
    }

    emit(name: string, data: unknown) {
      this.dispatchEvent(new MessageEvent(name, { data: JSON.stringify(data) }))
    }

    fail() {
      clearTimeout(this.timer)
      this.readyState = 2
      this.onerror?.(new Event('error'))
    }

    close() {
      clearTimeout(this.timer)
      this.readyState = 2
    }
  }
  Object.assign(window, {
    EventSource: FakeEventSource,
    __ltpLive: { fail: () => sources.filter((source) => source.readyState === 1).forEach((source) => source.fail()) },
  })
}

/** A worker as the Control Service lists it, with a heartbeat `secondsAgo` before now. */
export function fakeWorker(id: number, name: string, status: FakeWorker['status'], secondsAgo = 1): FakeWorker {
  return {
    id,
    name,
    status,
    cpus: 2,
    memMb: 4096,
    version: '0.1.0',
    lastHeartbeatAt: new Date(Date.now() - secondsAgo * 1000).toISOString(),
    registeredAt: '2026-11-27T08:00:00Z',
  }
}

const CREATED_AT = '2026-11-26T09:30:00Z'

/** Not a real SHA-256; the UI only shows it. */
const fakeHash = (script: string) =>
  [...script]
    .reduce((hash, c) => (hash * 31 + c.charCodeAt(0)) >>> 0, 7)
    .toString(16)
    .padStart(64, '0')

const fraction = (n: number, d: number) => (n === 0 ? '0' : n === d ? '1' : `${n}/${d}`)

export async function fakeApi(
  page: Page,
  baseURL: string,
  {
    signedIn,
    scenarios = [],
    workers = [],
    runs = [],
    audit = [],
    live = 'stream',
    targets = [DEMO_TARGET],
    serving = [],
    tokens = [],
    baselines = [],
    rules = [],
  }: FakeApiOptions,
) {
  await page.addInitScript(installFakeEventSource, { refused: live === 'refused', every: STREAM_EVERY_MS })
  let user: typeof ADMIN | null = signedIn ? ADMIN : null
  const saved: FakeScenario[] = scenarios.map(({ scripts, ...scenario }, index) => ({
    id: index + 1,
    ...scenario,
    versions: scripts.map((script, v) => ({ version: v + 1, script })),
  }))
  const storedRuns: FakeRun[] = runs.map((run, index) => ({
    targetUrl: 'http://demo-target:8090',
    ...run,
    id: 100 + index,
    scenarioVersion: run.version ?? saved.find((scenario) => scenario.id === run.scenarioId)?.versions.length ?? 1,
    createdAt: run.createdAt ?? CREATED_AT,
    startedAt: run.status === 'QUEUED' ? null : (run.createdAt ?? CREATED_AT),
    reads: 0,
    cancelRequestedAt: run.cancelledBy ? CREATED_AT : undefined,
  }))
  // US-11: one active baseline per scenario; a new one replaces it, and the replaced one stays
  const storedBaselines: {
    id: number
    scenarioId: number
    runId: number
    setAt: string
    replacedAt: string | null
  }[] = []
  // US-12: rules in the order they were added; changed ones carry who changed them
  type StoredRule = FakeRuleInput & { id: number; createdAt: string; updatedAt: string | null }
  const storedRules: StoredRule[] = rules.map((rule, index) => ({
    ...rule,
    id: index + 1,
    createdAt: CREATED_AT,
    updatedAt: null,
  }))
  const addRule = (rule: FakeRuleInput, at: string): StoredRule => {
    const entry = { ...rule, id: Math.max(0, ...storedRules.map((r) => r.id)) + 1, createdAt: at, updatedAt: null }
    storedRules.push(entry)
    return entry
  }
  const setBaseline = (run: FakeRun, at: string) => {
    const current = storedBaselines.find((b) => b.scenarioId === run.scenarioId && b.replacedAt === null)
    if (current?.runId === run.id) return current
    if (current) current.replacedAt = at
    // D-1: a scenario without rules gets the defaults with its baseline
    if (!storedRules.some((rule) => rule.scenarioId === run.scenarioId)) {
      addRule(
        { scenarioId: run.scenarioId, metric: 'P95', operator: 'LTE', toleranceType: 'PERCENT', tolerance: 10 },
        at,
      )
      addRule(
        { scenarioId: run.scenarioId, metric: 'ERROR_RATE', operator: 'LTE', toleranceType: 'ABSOLUTE', tolerance: 1 },
        at,
      )
    }
    const entry = {
      id: storedBaselines.length + 1,
      scenarioId: run.scenarioId,
      runId: run.id,
      setAt: at,
      replacedAt: null,
    }
    storedBaselines.push(entry)
    return entry
  }
  baselines.forEach((id, index) => {
    const run = storedRuns.find((candidate) => candidate.id === id)
    if (run) setBaseline(run, new Date(Date.parse(CREATED_AT) + (index + 1) * 60_000).toISOString())
  })
  const activeBaseline = (scenarioId: number) =>
    storedBaselines.find((b) => b.scenarioId === scenarioId && b.replacedAt === null)
  const fakeToken = (id: number) => `e2e-token-${id}-`.padEnd(43, 'x')
  // US-24: tokens are listed newest first; the value of a new token is `ltp_` + 43 characters, shown once
  const NINETY_DAYS = 90 * 24 * 3600 * 1000
  let storedTokens = tokens.map((token, index) => ({
    id: index + 1,
    name: token.name,
    prefix: `ltp_E2e${String(index + 1).padStart(5, '0')}`,
    status: token.status ?? 'ACTIVE',
    createdAt: CREATED_AT,
    expiresAt:
      token.expiresAt === undefined ? new Date(Date.parse(CREATED_AT) + NINETY_DAYS).toISOString() : token.expiresAt,
    lastUsedAt: token.lastUsedAt ?? null,
    revokedAt: token.status === 'REVOKED' ? CREATED_AT : null,
  }))
  type StoredToken = (typeof storedTokens)[number]
  let storedTargets = targets.map((target, index) => ({
    id: index + 1,
    host: target.host,
    status: target.status ?? 'PENDING',
    createdBy: target.createdBy ?? ADMIN.login,
    canManage: target.canManage ?? true,
    lastError: target.lastError ?? null,
    verifiedBy: target.status === 'VERIFIED' ? ('HTTP' as 'HTTP' | 'DNS') : null,
    checkedAt: target.status && target.status !== 'PENDING' ? CREATED_AT : null,
  }))
  type StoredTarget = (typeof storedTargets)[number]
  const targetView = (target: StoredTarget) => ({
    id: target.id,
    host: target.host,
    status: target.status,
    createdBy: target.createdBy,
    createdAt: CREATED_AT,
    verifiedAt: target.status === 'VERIFIED' ? (target.checkedAt ?? CREATED_AT) : null,
    verifiedBy: target.verifiedBy,
    lastCheckAt: target.checkedAt,
    lastError: target.lastError,
    canManage: target.canManage,
    proof: target.canManage
      ? {
          token: fakeToken(target.id),
          filePath: `/.well-known/ltp-verification/${fakeToken(target.id)}`,
          dnsName: `_ltp-challenge.${target.host}`,
          dnsValue: `ltp-verify=${fakeToken(target.id)}`,
        }
      : null,
  })
  const hostOf = (url: string) => {
    try {
      return new URL(url).hostname.toLowerCase()
    } catch {
      return ''
    }
  }
  let limits = {
    maxRps: 1000,
    maxDurationSec: 1800,
    k6Cpus: 1,
    k6MemoryMb: 512,
    warmupSec: 10,
    updatedAt: CREATED_AT,
    updatedBy: null as string | null,
  }
  await page.context().addCookies([{ name: 'XSRF-TOKEN', value: 'e2e-csrf-token', url: baseURL }])

  const problem = (status: number, detail: string) => ({
    status,
    contentType: 'application/problem+json',
    body: JSON.stringify({ type: 'about:blank', status, detail }),
  })
  const latestOf = (scenario: FakeScenario) => scenario.versions[scenario.versions.length - 1]
  const version = (scenario: FakeScenario, v: { version: number; script: string }) => ({
    id: scenario.id * 100 + v.version,
    version: v.version,
    script: v.script,
    sha256: fakeHash(v.script),
    createdBy: ADMIN.login,
    createdAt: CREATED_AT,
  })
  const summary = (scenario: FakeScenario) => ({
    id: scenario.id,
    name: scenario.name,
    description: scenario.description ?? null,
    latestVersion: latestOf(scenario).version,
    createdBy: ADMIN.login,
    createdAt: CREATED_AT,
    updatedAt: CREATED_AT,
  })
  const details = (scenario: FakeScenario) => ({
    id: scenario.id,
    name: scenario.name,
    description: scenario.description ?? null,
    createdBy: ADMIN.login,
    createdAt: CREATED_AT,
    latestVersion: version(scenario, latestOf(scenario)),
  })

  const ended = (run: FakeRun) => run.status === 'COMPLETED' || run.status === 'FAILED' || run.status === 'CANCELLED'
  const runSummary = (run: FakeRun) => ({
    id: run.id,
    scenarioId: run.scenarioId,
    scenarioName: saved.find((scenario) => scenario.id === run.scenarioId)?.name ?? 'Unknown',
    scenarioVersion: run.scenarioVersion,
    scenarioVersionId: run.scenarioId * 100 + run.scenarioVersion,
    targetUrl: run.targetUrl,
    profile: run.profile,
    durationSec: run.durationSec,
    workers: run.workers,
    rpsLimit: 1000,
    k6Cpus: 1,
    k6MemoryMb: 512,
    warmupSec: 10,
    status: run.status,
    failureReason: run.failureReason ?? null,
    startedBy: ADMIN.login,
    source: 'UI',
    createdAt: run.createdAt,
    startedAt: run.startedAt,
    finishedAt: ended(run) ? CREATED_AT : null,
    cancelledBy: run.cancelledBy ?? null,
    cancelRequestedAt: run.cancelRequestedAt ?? null,
    reassigned: run.reassigned ?? false,
    baseline: activeBaseline(run.scenarioId)?.runId === run.id,
    verdict: verdictOf(run)?.verdict ?? 'PENDING',
  })
  // US-05: k6's split, as the Control Service computes it (SegmentMath, SegmentLoad)
  const share = (total: number, index: number, workers: number) =>
    Math.floor(total / workers) + (index < total % workers ? 1 : 0)
  const segmentLoad = (profile: FakeProfile, index: number, workers: number) =>
    'rate' in profile
      ? {
          type: 'constant-arrival-rate',
          rate: profile.rate / workers,
          preAllocatedVus: share(profile.preAllocatedVus, index, workers),
          maxVus: share(profile.maxVus ?? profile.preAllocatedVus, index, workers),
        }
      : { type: 'constant-vus', vus: share(profile.vus, index, workers) }
  const segmentStatus = {
    QUEUED: 'ASSIGNED',
    RUNNING: 'RUNNING',
    CANCELLING: 'RUNNING',
    COMPLETED: 'FINISHED',
    FAILED: 'FAILED',
    CANCELLED: 'CANCELLED',
  } as const
  /** ISO of the whole second {@code offset} seconds after the run's start. */
  const atSecond = (run: FakeRun, offset: number) =>
    new Date(Math.floor(new Date(run.startedAt ?? CREATED_AT).getTime() / 1000) * 1000 + offset * 1000)
      .toISOString()
      .replace('.000Z', 'Z')
  // Sprint item 7: 70 cluster seconds from just before the start, with a slower warm-up
  const clusterSeconds = (run: FakeRun) =>
    Array.from({ length: 70 }, (_, i) => ({
      second: atSecond(run, i - 1),
      workers: run.workers,
      requests: 400 + (i % 5),
      failed: i === 30 ? 2 : 0,
      vus: 'vus' in run.profile ? run.profile.vus : run.profile.preAllocatedVus,
      p50: i < 10 ? 60 : 38,
      p95: i < 10 ? 140 : 77 + (i % 3),
      p99: i < 10 ? 420 : 300 + (i % 7),
      mean: i < 10 ? 70 : 47,
    }))
  // US-10: a run that has started shows results of its first seconds
  const runResults = (run: FakeRun) =>
    run.status === 'QUEUED'
      ? null
      : {
          p50: 38.24,
          p95: run.results?.p95 ?? 77.41,
          p99: run.results?.p99 ?? 301.9,
          mean: run.results?.mean ?? 47.08,
          max: 1210.5,
          rps: run.results?.rps ?? 400,
          errorRate: run.results?.errorRate ?? 0.002,
          requests: 4800,
          failed: 10,
          seconds: 12,
          from: atSecond(run, 11),
          to: atSecond(run, 59),
          warmupSec: 10,
          warmupLeftOut: true,
          gapSeconds: run.reassigned ? 5 : 0,
          partial: run.status === 'FAILED' || run.status === 'CANCELLED',
          done: ended(run),
        }
  const comparison = (a: FakeRun, b: FakeRun) => {
    const [was, now] = [runResults(a)!, runResults(b)!]
    const compared = (metric: 'P95' | 'P99' | 'ERROR_RATE' | 'RPS' | 'AVG') => {
      const key = ({ P95: 'p95', P99: 'p99', AVG: 'mean', ERROR_RATE: 'errorRate', RPS: 'rps' } as const)[metric]
      const diff = now[key] - was[key]
      const diffPct = was[key] === 0 ? null : (diff / was[key]) * 100
      const notable = metric === 'ERROR_RATE' ? Math.abs(diff) >= 0.001 - 1e-9 : Math.abs(diffPct ?? 100) >= 5 - 1e-9
      const change = !notable ? 'SAME' : diff > 0 === (metric === 'RPS') ? 'BETTER' : 'WORSE'
      return { metric, a: was[key], b: now[key], diff, diffPct, change }
    }
    const warnings = [a, b]
      .filter((run) => run.status !== 'COMPLETED')
      .map((run) => ({ code: 'NOT_COMPLETED', message: `Run ${run.id} is ${run.status}: its results are partial.` }))
    if (a.scenarioVersion !== b.scenarioVersion) {
      warnings.push({
        code: 'SCENARIO_VERSION',
        message: `Run ${a.id} ran version ${a.scenarioVersion} of the script, run ${b.id} version ${b.scenarioVersion}. If the script changed what it requests, the numbers are not comparable.`,
      })
    }
    // Both runs have the same shape of seconds; b's are scaled to what it measured
    const secondsOfA = clusterSeconds(a).slice(1)
    const secondsOfB = clusterSeconds(b).slice(1)
    return {
      a: { run: runSummary(a), summary: was },
      b: { run: runSummary(b), summary: now },
      metrics: (['P95', 'P99', 'ERROR_RATE', 'RPS', 'AVG'] as const).map(compared),
      warnings,
      p95PerSecond: secondsOfA.map((second, i) => ({
        second: i,
        a: (second.p95 * was.p95) / 77.41,
        b: (secondsOfB[(i * 7) % secondsOfB.length]!.p95 * now.p95) / 77.41,
      })),
    }
  }
  // US-20: the ended runs with results, oldest first, against the baseline or the newest one (Trend.of)
  const trend = (scenarioId: number, last: number) => {
    const active = storedBaselines.find((entry) => entry.scenarioId === scenarioId && entry.replacedAt === null)
    const baseline = storedRuns.find((run) => run.id === active?.runId)
    const points = storedRuns
      .filter((run) => run.scenarioId === scenarioId && ended(run))
      .sort((a, b) => Date.parse(a.createdAt) - Date.parse(b.createdAt) || a.id - b.id)
      .slice(-last)
    const reference = baseline ?? points.at(-1)
    return {
      scenarioId,
      points: points.map((run) => ({
        runId: run.id,
        createdAt: run.createdAt,
        scenarioVersion: run.scenarioVersion,
        status: run.status,
        verdict: runSummary(run).verdict,
        p95: runResults(run)!.p95,
        partial: run.status !== 'COMPLETED',
        differsIn: [
          ...(JSON.stringify(run.profile) === JSON.stringify(reference!.profile) ? [] : ['LOAD']),
          ...(run.durationSec === reference!.durationSec ? [] : ['DURATION']),
          ...(run.workers === reference!.workers ? [] : ['WORKERS']),
          ...(run.targetUrl === reference!.targetUrl ? [] : ['TARGET']),
        ],
      })),
      baseline: baseline ? { runId: baseline.id, p95: runResults(baseline)!.p95 } : null,
      referenceRunId: reference?.id ?? null,
    }
  }
  const baselineView = (entry: (typeof storedBaselines)[number]) => {
    const run = storedRuns.find((candidate) => candidate.id === entry.runId)!
    const results = runResults(run)!
    return {
      id: entry.id,
      scenarioId: entry.scenarioId,
      runId: entry.runId,
      scenarioVersion: run.scenarioVersion,
      active: entry.replacedAt === null,
      setBy: ADMIN.login,
      setAt: entry.setAt,
      replacedAt: entry.replacedAt,
      p95: results.p95,
      p99: results.p99,
      rps: results.rps,
      errorRate: results.errorRate,
    }
  }
  // US-12: the condition as the Control Service writes it (Rule.condition)
  const condition = (rule: FakeRuleInput) => {
    const name = { P95: 'p95', P99: 'p99', AVG: 'avg', ERROR_RATE: 'error rate', RPS: 'rps' }[rule.metric]
    const unit =
      rule.toleranceType === 'PERCENT'
        ? '%'
        : { P95: 'ms', P99: 'ms', AVG: 'ms', ERROR_RATE: 'pp', RPS: 'req/s' }[rule.metric]
    const [sign, side] = rule.operator === 'LTE' ? ['<=', '+'] : ['>=', '-']
    return `${name} ${sign} baseline ${side} ${rule.tolerance} ${unit}`
  }
  const ruleView = (rule: StoredRule) => ({
    id: rule.id,
    scenarioId: rule.scenarioId,
    metric: rule.metric,
    operator: rule.operator,
    toleranceType: rule.toleranceType,
    tolerance: rule.tolerance,
    confirmRuns: rule.confirmRuns ?? 1,
    condition: condition(rule),
    createdBy: ADMIN.login,
    createdAt: rule.createdAt,
    updatedBy: rule.updatedAt ? ADMIN.login : null,
    updatedAt: rule.updatedAt,
  })
  const fieldProblem = (field: string, message: string) => ({
    status: 400,
    contentType: 'application/problem+json',
    json: { type: 'about:blank', status: 400, detail: 'Validation failed', errors: [{ field, message }] },
  })
  // US-13: the verdict, as the Control Service decides it (RegressionDetector), computed once when the run is first
  // seen ended: against the scenario's active baseline if that is an earlier run, by the rules of that moment
  const verdicts = new Map<number, ReturnType<typeof decide>>()
  const METRIC_KEY = { P95: 'p95', P99: 'p99', AVG: 'mean', ERROR_RATE: 'errorRate', RPS: 'rps' } as const
  const decide = (run: FakeRun) => {
    const common = {
      lastReportAt: CREATED_AT,
      computedAt: new Date(Date.parse(CREATED_AT) + 800).toISOString(),
      baselineId: null as number | null,
      baselineRunId: null as number | null,
      reason: null as string | null,
    }
    if (run.status !== 'COMPLETED') {
      const reason = `${run.status === 'FAILED' ? 'The run FAILED' : 'The run was CANCELLED'}, so it is not compared with the baseline. Only a COMPLETED run gets PASS or FAIL.`
      return { ...common, verdict: 'ERROR' as const, reason, rules: [] }
    }
    const baseline = activeBaseline(run.scenarioId)
    if (!baseline || baseline.runId >= run.id) {
      const reason =
        'The scenario has no baseline yet, so there is nothing to compare with. Set a COMPLETED run as its baseline; the runs after it are compared with it.'
      return { ...common, verdict: 'NO_BASELINE' as const, reason, rules: [] }
    }
    const was = runResults(storedRuns.find((candidate) => candidate.id === baseline.runId)!)!
    const now = runResults(run)!
    // US-14: the compared runs before this one against the same baseline, newest first; runs that were not
    // compared are skipped. A result counts while it broke the same rule, unchanged (condition), in a row.
    const earlier = storedRuns
      .filter((other) => other.scenarioId === run.scenarioId && other.id < run.id && ended(other))
      .sort((a, b) => b.id - a.id)
      .map((other) => verdictOf(other)!)
      .filter((other) => other.baselineId === baseline.id)
    const brokenBefore = (rule: StoredRule) => {
      let count = 0
      for (const other of earlier) {
        if (count >= (rule.confirmRuns ?? 1) - 1) break
        const same = other.rules.find((result) => result.ruleId === rule.id && result.condition === condition(rule))
        if (!same || same.status === 'PASS') break
        count++
      }
      return count
    }
    const results = storedRules
      .filter((rule) => rule.scenarioId === run.scenarioId)
      .map((rule) => {
        const base = was[METRIC_KEY[rule.metric]]
        const actual = now[METRIC_KEY[rule.metric]]
        const room =
          rule.toleranceType === 'PERCENT'
            ? (base * rule.tolerance) / 100
            : rule.metric === 'ERROR_RATE'
              ? rule.tolerance / 100
              : rule.tolerance
        const limit = rule.operator === 'LTE' ? base + room : base - room
        const kept = rule.operator === 'LTE' ? actual <= limit : actual >= limit
        const confirmRuns = rule.confirmRuns ?? 1
        const inARow = kept ? 0 : Math.min(brokenBefore(rule) + 1, confirmRuns)
        return {
          ruleId: rule.id,
          metric: rule.metric,
          operator: rule.operator,
          toleranceType: rule.toleranceType,
          tolerance: rule.tolerance,
          condition: condition(rule),
          baseline: base,
          actual,
          limit,
          diff: actual - base,
          diffPct: base === 0 ? null : ((actual - base) / base) * 100,
          status: kept ? ('PASS' as const) : inARow >= confirmRuns ? ('FAIL' as const) : ('WARN' as const),
          confirmRuns,
          inARow,
        }
      })
    const verdict = results.some((result) => result.status === 'FAIL')
      ? ('FAIL' as const)
      : results.some((result) => result.status === 'WARN')
        ? ('WARN' as const)
        : ('PASS' as const)
    return { ...common, verdict, baselineId: baseline.id, baselineRunId: baseline.runId, rules: results }
  }
  const verdictOf = (run: FakeRun) => {
    if (!ended(run)) return null
    if (!verdicts.has(run.id)) verdicts.set(run.id, decide(run))
    return verdicts.get(run.id)!
  }
  const runDetails = (run: FakeRun) => ({
    run: runSummary(run),
    verdict: verdictOf(run),
    baseline: activeBaseline(run.scenarioId) ? baselineView(activeBaseline(run.scenarioId)!) : null,
    summary: runResults(run),
    k6Errors: ended(run) ? (run.k6Errors ?? null) : null,
    cancelledWithTarget: run.withTarget ?? false,
    segments: Array.from({ length: run.workers }, (_, index) => {
      // US-07: the last segment moved to an extra worker 20 s after the start
      const moved = run.reassigned === true && index === run.workers - 1
      const worker = moved ? run.workers + 1 : index + 1
      return {
        index,
        segment: `${fraction(index, run.workers)}:${fraction(index + 1, run.workers)}`,
        workerId: worker,
        workerName: `worker-${worker}`,
        attempt: moved ? 2 : 1,
        status: segmentStatus[run.status],
        assignedAt: moved ? atSecond(run, 20) : run.createdAt,
        startedAt: moved ? atSecond(run, 23) : run.startedAt,
        finishedAt: null,
        exitCode: null,
        load: segmentLoad(run.profile, index, run.workers),
        rpsLimit: share(1000, index, run.workers),
        // T-05: a RUNNING or ended run has reported its first seconds
        metrics:
          run.status === 'QUEUED'
            ? { seconds: 0, requests: 0, failed: 0, peakVus: 0, lastSecond: null }
            : {
                seconds: 12,
                requests: 1200,
                failed: 0,
                peakVus:
                  'rate' in run.profile
                    ? share(run.profile.preAllocatedVus, index, run.workers)
                    : share(run.profile.vus, index, run.workers),
                lastSecond: CREATED_AT,
              },
        previousAttempts: moved
          ? [
              {
                attempt: 1,
                workerId: index + 1,
                workerName: `worker-${index + 1}`,
                assignedAt: run.createdAt,
                startedAt: run.startedAt,
                endedAt: atSecond(run, 20),
                endedBecause: 'LOST',
              },
            ]
          : [],
      }
    }),
  })

  // Only the Control Service paths: a glob like **/api/** would also catch Vite's /src/api/*.ts modules
  // US-09: the platform right now, from the stored runs and the workers; 400 requests a second per running run
  const liveOverview = () => {
    const list = typeof workers === 'function' ? workers() : workers
    const count = (status: FakeWorker['status']) => list.filter((worker) => worker.status === status).length
    const active = storedRuns.filter((run) => !ended(run))
    const loaded = active.filter((run) => run.status !== 'QUEUED').length
    const upTo = Math.floor(Date.now() / 1000) - 1
    const iso = (epoch: number) => new Date(epoch * 1000).toISOString().replace('.000Z', 'Z')
    const history = Array.from({ length: 60 }, (_, i) => {
      const t = upTo - 59 + i
      return {
        second: iso(t),
        requests: loaded * (400 + (t % 5)),
        failed: loaded > 0 && t % 20 === 0 ? 1 : 0,
        p95: loaded > 0 ? 77 + (t % 3) : null,
      }
    })
    const window = (seconds: number) => {
      const points = history.slice(-seconds)
      const requests = points.reduce((sum, point) => sum + point.requests, 0)
      const failed = points.reduce((sum, point) => sum + point.failed, 0)
      return {
        seconds,
        requests,
        failed,
        rps: requests / seconds,
        errorRate: requests > 0 ? failed / requests : null,
        p95: requests > 0 ? 78 : null,
      }
    }
    return {
      at: new Date().toISOString(),
      upTo: iso(upTo),
      workers: { online: count('ONLINE'), busy: count('BUSY'), lost: count('LOST'), offline: count('OFFLINE') },
      runs: active.map((run) => {
        const going = run.status !== 'QUEUED'
        return {
          id: run.id,
          scenarioName: runSummary(run).scenarioName,
          status: run.status,
          workers: run.workers,
          startedBy: ADMIN.login,
          target: new URL(run.targetUrl).origin,
          startedAt: run.startedAt,
          durationSec: run.durationSec,
          lastSecond: going ? iso(upTo) : null,
          requests: going ? 400 : null,
          errorRate: going ? 0 : null,
          p95: going ? 77 : null,
        }
      }),
      last10s: window(10),
      last60s: window(60),
      eventsPerSecond: loaded * 1 + 2,
      history,
    }
  }

  await page.route(
    (url) => url.pathname.startsWith('/api/'),
    async (route) => {
      const request = route.request()
      const path = new URL(request.url()).pathname
      const key = `${request.method()} ${path}`

      const match = /^(GET|POST) \/api\/v1\/scenarios\/(\d+)(\/versions(?:\/(\d+))?)?$/.exec(key)
      if (match) {
        const [, method, id, versionsPath, versionNumber] = match
        const scenario = saved.find((candidate) => candidate.id === Number(id))
        if (!scenario) return route.fulfill(problem(404, `No scenario with id ${id}`))
        if (method === 'GET' && !versionsPath) return route.fulfill({ json: details(scenario) })
        if (method === 'GET' && versionNumber === undefined) {
          return route.fulfill({
            json: [...scenario.versions].reverse().map((v) => {
              const { script: _script, ...rest } = version(scenario, v)
              return rest
            }),
          })
        }
        if (method === 'GET') {
          const found = scenario.versions.find((v) => v.version === Number(versionNumber))
          return route.fulfill(
            found ? { json: version(scenario, found) } : problem(404, `Scenario ${id} has no version ${versionNumber}`),
          )
        }
        if (method === 'POST' && versionNumber === undefined) {
          const body = request.postDataJSON() as { script: string; basedOnVersion: number }
          const latest = latestOf(scenario)
          if (body.script === latest.script)
            return route.fulfill({ json: { created: false, version: version(scenario, latest) } })
          if (body.basedOnVersion !== latest.version) {
            return route.fulfill(
              problem(
                409,
                `Your changes are based on version ${body.basedOnVersion}, but version ${latest.version} is the latest. Load it and apply your changes again.`,
              ),
            )
          }
          const next = { version: latest.version + 1, script: body.script }
          scenario.versions.push(next)
          return route.fulfill({ status: 201, json: { created: true, version: version(scenario, next) } })
        }
      }

      const secondsMatch = /^GET \/api\/v1\/runs\/(\d+)\/metrics$/.exec(key)
      if (secondsMatch) {
        const run = storedRuns.find((candidate) => candidate.id === Number(secondsMatch[1]))
        if (!run) return route.fulfill(problem(404, `No run with id ${secondsMatch[1]}`))
        return route.fulfill({ json: run.status === 'QUEUED' ? [] : clusterSeconds(run) })
      }

      // US-19: run b measured against run a, as the Control Service compares them (RunComparison)
      if (key === 'GET /api/v1/runs/compare') {
        const query = new URL(request.url()).searchParams
        const [a, b] = ['a', 'b'].map((name) => storedRuns.find((run) => run.id === Number(query.get(name))))
        if (!a || !b) return route.fulfill(problem(404, `No run with id ${query.get(a ? 'b' : 'a')}`))
        if (a.scenarioId !== b.scenarioId) {
          const [ofA, ofB] = [runSummary(a).scenarioName, runSummary(b).scenarioName]
          return route.fulfill(
            fieldProblem(
              'b',
              `must be a run of the same scenario as 'a': run ${a.id} is of '${ofA}', run ${b.id} of '${ofB}'`,
            ),
          )
        }
        const active = [a, b].find((run) => !ended(run))
        if (active) {
          return route.fulfill(
            problem(409, `Run ${active.id} is still ${active.status}; it can be compared once it has ended.`),
          )
        }
        return route.fulfill({ json: comparison(a, b) })
      }

      const runMatch = /^GET \/api\/v1\/runs\/(\d+)$/.exec(key)
      if (runMatch) {
        const run = storedRuns.find((candidate) => candidate.id === Number(runMatch[1]))
        if (!run) return route.fulfill(problem(404, `No run with id ${runMatch[1]}`))
        run.reads += 1
        if (run.status === 'QUEUED' && run.reads >= 2) {
          run.status = 'RUNNING'
          run.startedAt = new Date().toISOString()
        }
        if (run.status === 'CANCELLING' && run.reads >= 2) run.status = 'CANCELLED'
        return route.fulfill({ json: runDetails(run) })
      }

      // US-11: a COMPLETED run becomes the baseline; again → unchanged; any other status → 409
      const baselineMatch = /^POST \/api\/v1\/runs\/(\d+)\/baseline$/.exec(key)
      if (baselineMatch) {
        const run = storedRuns.find((candidate) => candidate.id === Number(baselineMatch[1]))
        if (!run) return route.fulfill(problem(404, `No run with id ${baselineMatch[1]}`))
        if (run.status !== 'COMPLETED') {
          return route.fulfill(
            problem(409, `Run ${run.id} is ${run.status}; only a COMPLETED run can be the baseline.`),
          )
        }
        return route.fulfill({ json: baselineView(setBaseline(run, new Date().toISOString())) })
      }
      const baselinesMatch = /^GET \/api\/v1\/scenarios\/(\d+)\/baselines$/.exec(key)
      if (baselinesMatch) {
        const id = Number(baselinesMatch[1])
        if (!saved.some((scenario) => scenario.id === id))
          return route.fulfill(problem(404, `No scenario with id ${id}`))
        const list = storedBaselines
          .filter((b) => b.scenarioId === id)
          .sort((a, b) => Number(a.replacedAt !== null) - Number(b.replacedAt !== null) || b.id - a.id)
        return route.fulfill({ json: list.map(baselineView) })
      }

      const trendMatch = /^GET \/api\/v1\/scenarios\/(\d+)\/trend$/.exec(key)
      if (trendMatch) {
        const id = Number(trendMatch[1])
        if (!saved.some((scenario) => scenario.id === id))
          return route.fulfill(problem(404, `No scenario with id ${id}`))
        return route.fulfill({ json: trend(id, Number(new URL(request.url()).searchParams.get('last') ?? 20)) })
      }

      // US-12: list, add, change, delete; one rule per metric and direction; the last rule stays with a baseline
      const rulesMatch = /^(GET|POST) \/api\/v1\/scenarios\/(\d+)\/rules$/.exec(key)
      const ruleMatch = /^(GET|PUT|DELETE) \/api\/v1\/scenarios\/(\d+)\/rules\/(\d+)$/.exec(key)
      if (rulesMatch || ruleMatch) {
        const scenarioId = Number((rulesMatch ?? ruleMatch)![2])
        if (!saved.some((scenario) => scenario.id === scenarioId))
          return route.fulfill(problem(404, `No scenario with id ${scenarioId}`))
        const ofScenario = storedRules.filter((rule) => rule.scenarioId === scenarioId)
        if (rulesMatch?.[1] === 'GET') return route.fulfill({ json: ofScenario.map(ruleView) })
        const rule = ruleMatch ? ofScenario.find((r) => r.id === Number(ruleMatch[3])) : undefined
        if (ruleMatch && !rule) {
          return route.fulfill(problem(404, `Scenario ${scenarioId} has no rule with id ${ruleMatch[3]}`))
        }
        if (ruleMatch?.[1] === 'GET') return route.fulfill({ json: ruleView(rule!) })
        if (ruleMatch?.[1] === 'DELETE') {
          if (ofScenario.length === 1 && activeBaseline(scenarioId)) {
            return route.fulfill(
              problem(
                409,
                `Rule ${rule!.id} (${condition(rule!)}) is the last rule of scenario ${scenarioId}, which has a baseline. ` +
                  'A scenario with a baseline keeps at least one rule, so its runs are always checked: add another rule first, or change this one.',
              ),
            )
          }
          storedRules.splice(storedRules.indexOf(rule!), 1)
          return route.fulfill({ status: 204 })
        }
        const body = request.postDataJSON() as Omit<FakeRuleInput, 'scenarioId'>
        const max = body.toleranceType === 'PERCENT' ? 1000 : body.metric === 'ERROR_RATE' ? 100 : 1_000_000
        if (!(body.tolerance >= 0 && body.tolerance <= max)) {
          return route.fulfill(fieldProblem('tolerance', `The tolerance must be a number from 0 up to ${max}.`))
        }
        if (
          body.confirmRuns !== undefined &&
          !(Number.isInteger(body.confirmRuns) && body.confirmRuns >= 1 && body.confirmRuns <= 5)
        ) {
          return route.fulfill(
            fieldProblem(
              'confirmRuns',
              'Confirmation must be a whole number from 1 to 5 (1 = the first broken run fails).',
            ),
          )
        }
        const twin = ofScenario.find(
          (r) => r.metric === body.metric && r.operator === body.operator && r.id !== rule?.id,
        )
        if (twin) {
          return route.fulfill(
            problem(
              409,
              `Scenario ${scenarioId} already has a rule for ${condition(twin).split(' baseline')[0]}: rule ${twin.id} (${condition(twin)}). Change that rule instead.`,
            ),
          )
        }
        if (rule) {
          Object.assign(rule, body, { updatedAt: new Date().toISOString() })
          return route.fulfill({ json: ruleView(rule) })
        }
        return route.fulfill({
          status: 201,
          json: ruleView(addRule({ ...body, scenarioId }, new Date().toISOString())),
        })
      }

      // US-04: QUEUED or RUNNING → CANCELLING; repeated → unchanged; ended → 409
      const cancelMatch = /^POST \/api\/v1\/runs\/(\d+)\/cancel$/.exec(key)
      if (cancelMatch) {
        const run = storedRuns.find((candidate) => candidate.id === Number(cancelMatch[1]))
        if (!run) return route.fulfill(problem(404, `No run with id ${cancelMatch[1]}`))
        if (run.status === 'QUEUED' || run.status === 'RUNNING') {
          run.status = 'CANCELLING'
          run.cancelledBy = ADMIN.login
          run.cancelRequestedAt = new Date().toISOString()
          run.reads = 0
        } else if (run.status !== 'CANCELLING') {
          return route.fulfill(
            problem(
              409,
              `Run ${run.id} has already ended (${run.status}); only a QUEUED or RUNNING run can be cancelled.`,
            ),
          )
        }
        return route.fulfill({ status: 202, json: runSummary(run) })
      }

      // US-24: only the user's own tokens; revoking twice changes nothing
      const tokenMatch = /^DELETE \/api\/v1\/tokens\/(\d+)$/.exec(key)
      if (tokenMatch) {
        const token = storedTokens.find((candidate) => candidate.id === Number(tokenMatch[1]))
        if (!token) return route.fulfill(problem(404, `No API token of yours with id ${tokenMatch[1]}`))
        if (token.status !== 'REVOKED') {
          token.status = 'REVOKED'
          token.revokedAt = new Date().toISOString()
        }
        return route.fulfill({ status: 204 })
      }

      // US-21: the file is found only on hosts in `serving`; a failed re-check keeps a verified host verified
      const targetMatch = /^(POST|DELETE) \/api\/v1\/targets\/(\d+)(\/verify)?$/.exec(key)
      if (targetMatch) {
        const [, method, id, verify] = targetMatch
        const target = storedTargets.find((candidate) => candidate.id === Number(id))
        if (!target) return route.fulfill(problem(404, `No target with id ${id}`))
        if (method === 'DELETE' && !verify) {
          storedTargets = storedTargets.filter((candidate) => candidate !== target)
          // DEF-14: the active runs against its host are cancelled
          for (const run of storedRuns) {
            if (
              (run.status !== 'QUEUED' && run.status !== 'RUNNING') ||
              new URL(run.targetUrl).hostname !== target.host
            )
              continue
            run.status = 'CANCELLING'
            run.cancelledBy = ADMIN.login
            run.cancelRequestedAt = new Date().toISOString()
            run.withTarget = true
            run.reads = 0
          }
          return route.fulfill({ status: 204 })
        }
        target.checkedAt = new Date().toISOString()
        if (serving.includes(target.host)) {
          if (target.status !== 'VERIFIED') target.verifiedBy = 'HTTP'
          target.status = 'VERIFIED'
          target.lastError = null
        } else {
          if (target.status !== 'VERIFIED') target.status = 'FAILED'
          target.lastError = `HTTPS: connection refused or unreachable; HTTP: status 404; DNS: no TXT record at _ltp-challenge.${target.host}`
        }
        return route.fulfill({ json: targetView(target) })
      }

      switch (key) {
        case 'GET /api/v1/tokens':
          return route.fulfill({ json: [...storedTokens].reverse() })
        case 'POST /api/v1/tokens': {
          const body = request.postDataJSON() as { name?: string; expiry?: string }
          const name = (body.name ?? '').trim()
          if (name === '' || name.length > 100) {
            return route.fulfill({
              status: 400,
              contentType: 'application/problem+json',
              json: {
                type: 'about:blank',
                title: 'Bad Request',
                status: 400,
                detail: 'Validation failed',
                errors: [
                  { field: 'name', message: name === '' ? 'must not be empty' : 'must have at most 100 characters' },
                ],
              },
            })
          }
          const id = Math.max(0, ...storedTokens.map((candidate) => candidate.id)) + 1
          const value = `ltp_E2e${String(id).padStart(5, '0')}`.padEnd(47, 'k')
          const days = { DAYS_30: 30, DAYS_90: 90, DAYS_365: 365, NEVER: 0 }[body.expiry ?? 'DAYS_90'] ?? 90
          const now = new Date()
          const created: StoredToken = {
            id,
            name,
            prefix: value.slice(0, 12),
            status: 'ACTIVE',
            createdAt: now.toISOString(),
            expiresAt: days === 0 ? null : new Date(now.getTime() + days * 24 * 3600 * 1000).toISOString(),
            lastUsedAt: null,
            revokedAt: null,
          }
          storedTokens.push(created)
          return route.fulfill({ status: 201, json: { value, token: created } })
        }
        case 'GET /api/v1/targets':
          return route.fulfill({
            json: [...storedTargets].sort((a, b) => a.host.localeCompare(b.host)).map(targetView),
          })
        case 'POST /api/v1/targets': {
          const raw = (request.postDataJSON() as { host: string }).host.trim()
          const host = raw.includes('://') ? hostOf(raw) : raw.toLowerCase()
          const existing = storedTargets.find((candidate) => candidate.host === host)
          if (existing) {
            return route.fulfill(
              problem(
                409,
                `Host '${host}' is already added (target ${existing.id}). Verify it there, or ask the user who added it or an administrator.`,
              ),
            )
          }
          const created: StoredTarget = {
            id: Math.max(0, ...storedTargets.map((candidate) => candidate.id)) + 1,
            host,
            status: 'PENDING',
            createdBy: ADMIN.login,
            canManage: true,
            lastError: null,
            verifiedBy: null,
            checkedAt: null,
          }
          storedTargets.push(created)
          return route.fulfill({ status: 201, json: targetView(created) })
        }
        case 'GET /api/v1/runs': {
          // US-18: the filters combine; `from` is included, `to` is not
          const query = new URL(request.url()).searchParams
          const [scenarioId, status, verdict, from, to] = ['scenarioId', 'status', 'verdict', 'from', 'to'].map(
            (name) => query.get(name),
          )
          const number = Number(query.get('page') ?? 0)
          const size = Number(query.get('size') ?? 20)
          const items = [...storedRuns]
            .reverse()
            .map(runSummary)
            .filter(
              (run) =>
                (!scenarioId || run.scenarioId === Number(scenarioId)) &&
                (!status || run.status === status) &&
                (!verdict || run.verdict === verdict) &&
                (!from || Date.parse(run.createdAt) >= Date.parse(from)) &&
                (!to || Date.parse(run.createdAt) < Date.parse(to)),
            )
          return route.fulfill({
            json: { items: items.slice(number * size, (number + 1) * size), page: number, size, total: items.length },
          })
        }
        case 'POST /api/v1/runs': {
          const body = request.postDataJSON() as {
            scenarioId: number
            scenarioVersion: number | null
            targetUrl: string
            profile: FakeProfile
            durationSec: number
            workers: number
          }
          const scenario = saved.find((candidate) => candidate.id === body.scenarioId)
          if (!scenario) return route.fulfill(problem(404, `No scenario with id ${body.scenarioId}`))
          const host = hostOf(body.targetUrl)
          const target = storedTargets.find((candidate) => candidate.host === host)
          if (target?.status !== 'VERIFIED') {
            const message = target
              ? `host '${host}' is added (target ${target.id}) but not verified yet. Publish its token as a file or DNS record and verify it on the Targets page.`
              : `host '${host}' is not a verified target. Add it on the Targets page, publish its token as a file or DNS record to prove you control it, verify it, then start the run again.`
            return route.fulfill({
              status: 400,
              contentType: 'application/problem+json',
              body: JSON.stringify({
                status: 400,
                detail: 'Validation failed',
                errors: [{ field: 'targetUrl', message }],
              }),
            })
          }
          if (body.durationSec > limits.maxDurationSec) {
            return route.fulfill({
              status: 400,
              contentType: 'application/problem+json',
              body: JSON.stringify({
                status: 400,
                detail: 'The run is longer than the limit per run set by an administrator.',
                errors: [{ field: 'durationSec', message: `must be at most ${limits.maxDurationSec} s` }],
                limit: { name: 'max_duration_sec', value: limits.maxDurationSec, requested: body.durationSec },
              }),
            })
          }
          const run: FakeRun = {
            ...body,
            status: 'QUEUED',
            id: 100 + storedRuns.length,
            scenarioVersion: body.scenarioVersion ?? latestOf(scenario).version,
            createdAt: new Date().toISOString(),
            startedAt: null,
            reads: 0,
          }
          storedRuns.push(run)
          return route.fulfill({ status: 202, json: { runId: run.id, status: run.status } })
        }
        case 'GET /api/v1/auth/csrf':
          return route.fulfill({ status: 204 })
        case 'GET /api/v1/auth/me':
          return route.fulfill(user ? { json: user } : problem(401, 'Sign in first.'))
        case 'POST /api/v1/auth/login': {
          const body = request.postDataJSON() as { login?: string; password?: string }
          if (body.login !== ADMIN.login || body.password !== FAKE_PASSWORD) {
            return route.fulfill(problem(401, 'Invalid login or password'))
          }
          user = ADMIN
          return route.fulfill({ json: ADMIN })
        }
        case 'POST /api/v1/auth/logout':
          user = null
          return route.fulfill({ status: 204 })
        case 'GET /api/v1/settings/limits':
          return route.fulfill({ json: limits })
        case 'PUT /api/v1/settings/limits': {
          const body = request.postDataJSON() as {
            maxRps: number
            maxDurationSec: number
            k6Cpus: number
            k6MemoryMb: number
            warmupSec: number
          }
          limits = { ...body, updatedAt: new Date().toISOString(), updatedBy: ADMIN.login }
          return route.fulfill({ json: limits })
        }
        case 'GET /api/v1/workers':
          return route.fulfill({ json: typeof workers === 'function' ? workers() : workers })
        case 'GET /api/v1/live/overview':
          return route.fulfill({ json: liveOverview() })
        case 'GET /api/v1/admin/audit': {
          const query = new URL(request.url()).searchParams
          const action = query.get('action')
          const actor = query.get('actor')?.toLowerCase()
          const size = Number(query.get('size') ?? 50)
          const number = Number(query.get('page') ?? 0)
          const items = audit.filter(
            (entry) => (!action || entry.action === action) && (!actor || entry.actor?.toLowerCase() === actor),
          )
          return route.fulfill({
            json: { items: items.slice(number * size, (number + 1) * size), page: number, size, total: items.length },
          })
        }
        case 'GET /api/v1/admin/audit/actions':
          return route.fulfill({ json: [...new Set(audit.map((entry) => entry.action))].sort() })
        case 'GET /api/v1/scenarios':
          return route.fulfill({ json: [...saved].sort((a, b) => a.name.localeCompare(b.name)).map(summary) })
        case 'POST /api/v1/scenarios': {
          const body = request.postDataJSON() as { name: string; description?: string; script: string }
          if (saved.some((scenario) => scenario.name.toLowerCase() === body.name.toLowerCase())) {
            return route.fulfill(problem(409, `A scenario named '${body.name}' already exists`))
          }
          const created: FakeScenario = {
            id: saved.length + 1,
            name: body.name,
            description: body.description,
            versions: [{ version: 1, script: body.script }],
          }
          saved.push(created)
          return route.fulfill({ status: 201, json: summary(created) })
        }
        default:
          return route.fulfill(problem(404, `No fake answer for ${key}`))
      }
    },
  )
}
