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
  /** For CANCELLING and CANCELLED. */
  cancelledBy?: string
  /** US-07: the last worker was lost 20 s after the start and an extra worker took its segment over. */
  reassigned?: boolean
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

interface FakeApiOptions {
  signedIn: boolean
  /** Audit log entries, newest first. */
  audit?: FakeAuditEntry[]
  /** Runs that exist from the start; they refer to `scenarios` by position (1, 2, ...). */
  runs?: FakeRunInput[]
  /** Scenarios that exist from the start. */
  scenarios?: FakeScenarioInput[]
  /** What GET /api/v1/workers answers; a function is asked on every call (the page refreshes every 2 s). */
  workers?: FakeWorker[] | (() => FakeWorker[])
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
  { signedIn, scenarios = [], workers = [], runs = [], audit = [] }: FakeApiOptions,
) {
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
    scenarioVersion: saved.find((scenario) => scenario.id === run.scenarioId)?.versions.length ?? 1,
    createdAt: CREATED_AT,
    startedAt: run.status === 'QUEUED' ? null : CREATED_AT,
    reads: 0,
    cancelRequestedAt: run.cancelledBy ? CREATED_AT : undefined,
  }))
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
          p95: 77.41,
          p99: 301.9,
          mean: 47.08,
          max: 1210.5,
          rps: 400,
          errorRate: 0.002,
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
  const runDetails = (run: FakeRun) => ({
    run: runSummary(run),
    summary: runResults(run),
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

      switch (key) {
        case 'GET /api/v1/runs': {
          const status = new URL(request.url()).searchParams.get('status')
          const items = [...storedRuns]
            .reverse()
            .filter((run) => !status || run.status === status)
            .map(runSummary)
          return route.fulfill({ json: { items, page: 0, size: 20, total: items.length } })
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
