import type { Baseline } from '../baselines/api.ts'
import type { ClusterSecond, RunDetails, RunSummary } from '../runs/api.ts'
import type { RunVerdict } from '../verdicts/describe.ts'
import type { RunLimits } from '../settings/api.ts'
import type { WorkerSummary } from '../workers/api.ts'

export const RUN: RunSummary = {
  id: 481,
  scenarioId: 12,
  scenarioName: 'Checkout API',
  scenarioVersion: 1,
  scenarioVersionId: 31,
  targetUrl: 'http://demo-target:8090',
  profile: { type: 'constant-vus', vus: 200 },
  durationSec: 120,
  workers: 2,
  rpsLimit: 1000,
  k6Cpus: 1,
  k6MemoryMb: 512,
  warmupSec: 10,
  status: 'RUNNING',
  failureReason: null,
  startedBy: 'dana',
  source: 'UI',
  createdAt: '2026-11-30T10:00:00Z',
  startedAt: '2026-11-30T10:00:03Z',
  finishedAt: null,
  reassigned: false,
  baseline: false,
  verdict: 'PENDING',
}

export const RUN_DETAILS: RunDetails = {
  run: RUN,
  cancelledWithTarget: false,
  segments: [
    {
      index: 0,
      segment: '0:1/2',
      workerId: 3,
      workerName: 'worker-1',
      attempt: 1,
      status: 'RUNNING',
      assignedAt: '2026-11-30T10:00:00Z',
      startedAt: '2026-11-30T10:00:02Z',
      finishedAt: null,
      exitCode: null,
      load: { type: 'constant-vus', vus: 100 },
      rpsLimit: 500,
      metrics: { seconds: 58, requests: 5812, failed: 3, peakVus: 100, lastSecond: '2026-11-30T10:01:00Z' },
      previousAttempts: [],
    },
    {
      index: 1,
      segment: '1/2:1',
      workerId: 4,
      workerName: 'worker-2',
      attempt: 1,
      status: 'RUNNING',
      assignedAt: '2026-11-30T10:00:00Z',
      startedAt: '2026-11-30T10:00:03Z',
      finishedAt: null,
      exitCode: null,
      load: { type: 'constant-vus', vus: 100 },
      rpsLimit: 500,
      metrics: { seconds: 0, requests: 0, failed: 0, peakVus: 0, lastSecond: null },
      previousAttempts: [],
    },
  ],
  summary: {
    p50: 38.24,
    p95: 77.41,
    p99: 301.9,
    mean: 47.08,
    max: 1210.5,
    rps: 398.6,
    errorRate: 0.002,
    requests: 19930,
    failed: 40,
    seconds: 50,
    from: '2026-11-30T10:00:13Z',
    to: '2026-11-30T10:01:02Z',
    warmupSec: 10,
    warmupLeftOut: true,
    gapSeconds: 0,
    partial: false,
    done: false,
  },
}

/** US-11: the active baseline of the run's scenario, an earlier run of the same version. */
export const BASELINE: Baseline = {
  id: 7,
  scenarioId: 12,
  runId: 455,
  scenarioVersion: 1,
  active: true,
  setBy: 'dana',
  setAt: '2026-11-29T09:00:00Z',
  replacedAt: null,
  p95: 70.2,
  p99: 280,
  rps: 395.5,
  errorRate: 0.001,
}

/**
 * US-07: RUN_DETAILS after worker-2 was lost 45 s in: worker-5 runs segment 2 as attempt 2, and the 5 s until it
 * reported are left out of the results.
 */
export const REASSIGNED_DETAILS: RunDetails = {
  run: { ...RUN, reassigned: true },
  cancelledWithTarget: false,
  segments: [
    RUN_DETAILS.segments[0]!,
    {
      ...RUN_DETAILS.segments[1]!,
      workerId: 7,
      workerName: 'worker-5',
      attempt: 2,
      assignedAt: '2026-11-30T10:00:48Z',
      startedAt: '2026-11-30T10:00:51Z',
      previousAttempts: [
        {
          attempt: 1,
          workerId: 4,
          workerName: 'worker-2',
          assignedAt: '2026-11-30T10:00:00Z',
          startedAt: '2026-11-30T10:00:03Z',
          endedAt: '2026-11-30T10:00:48Z',
          endedBecause: 'LOST',
        },
      ],
    },
  ],
  summary: { ...RUN_DETAILS.summary!, gapSeconds: 5 },
}

/** The defaults of the Control Service (NFR-06), changed once by the admin. */
export const LIMITS: RunLimits = {
  maxRps: 1000,
  maxDurationSec: 1800,
  k6Cpus: 1,
  k6MemoryMb: 512,
  warmupSec: 10,
  updatedAt: '2026-11-29T09:15:00Z',
  updatedBy: 'admin',
}

export function onlineWorker(id: number, status: WorkerSummary['status'] = 'ONLINE'): WorkerSummary {
  return {
    id,
    name: `worker-${id}`,
    status,
    cpus: 2,
    memMb: 4096,
    version: '0.1.0',
    lastHeartbeatAt: new Date().toISOString(),
    registeredAt: '2026-11-27T08:00:00Z',
  }
}

/**
 * 70 cluster seconds of RUN, from one second before its start (10:00:03): a slower warm-up, then steady.
 * Sprint item 7.
 */
export const SECONDS: ClusterSecond[] = Array.from({ length: 70 }, (_, i) => ({
  second: new Date(Date.parse('2026-11-30T10:00:02Z') + i * 1000).toISOString().replace('.000Z', 'Z'),
  workers: 2,
  requests: 400 + (i % 5),
  failed: i === 30 ? 2 : 0,
  vus: 200,
  p50: i < 10 ? 60 : 38,
  p95: i < 10 ? 140 : 77,
  p99: i < 10 ? 420 : 300,
  mean: i < 10 ? 70 : 47,
}))

/**
 * US-13: the verdict of run 481 against the baseline run 455 under the two default rules: p95 10.3 % above
 * the baseline (broken), the error rate 0.1 percentage points above it (kept); stored 0.8 s after the last report.
 */
export const VERDICT_FAIL: RunVerdict = {
  verdict: 'FAIL',
  reason: null,
  baselineId: 7,
  baselineRunId: 455,
  lastReportAt: '2026-11-30T10:02:04Z',
  computedAt: '2026-11-30T10:02:04.800Z',
  rules: [
    {
      ruleId: 1,
      metric: 'P95',
      operator: 'LTE',
      toleranceType: 'PERCENT',
      tolerance: 10,
      condition: 'p95 <= baseline + 10 %',
      baseline: 70.2,
      actual: 77.41,
      limit: 77.22,
      diff: 7.21,
      diffPct: 10.27,
      status: 'FAIL',
      confirmRuns: 1,
      inARow: 1,
    },
    {
      ruleId: 2,
      metric: 'ERROR_RATE',
      operator: 'LTE',
      toleranceType: 'ABSOLUTE',
      tolerance: 1,
      condition: 'error rate <= baseline + 1 pp',
      baseline: 0.001,
      actual: 0.002,
      limit: 0.011,
      diff: 0.001,
      diffPct: 100,
      status: 'PASS',
      confirmRuns: 1,
      inARow: 0,
    },
  ],
}

/**
 * The same run under a p95 rule that fails only on 2 runs in a row (US-14): the first broken run warns.
 */
export const VERDICT_WARN: RunVerdict = {
  ...VERDICT_FAIL,
  verdict: 'WARN',
  rules: [{ ...VERDICT_FAIL.rules[0]!, status: 'WARN', confirmRuns: 2, inARow: 1 }, VERDICT_FAIL.rules[1]!],
}
