import type { RunDetails, RunSummary } from '../runs/api.ts'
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
}

export const RUN_DETAILS: RunDetails = {
  run: RUN,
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
    partial: false,
    done: false,
  },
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
