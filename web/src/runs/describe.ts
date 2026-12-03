import { formatNumber } from '../format.ts'
import type { LoadProfile, ReportedMetrics, RunStatus, SegmentLoad, SegmentStatus } from './api.ts'

/** Seconds as people read a test length: "45 s", "2 min", "2 min 30 s", "1 h 5 min". */
export function formatDuration(seconds: number): string {
  if (seconds < 60) return `${seconds} s`
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  const rest = seconds % 60
  const parts = [hours > 0 ? `${hours} h` : '', minutes > 0 ? `${minutes} min` : '', rest > 0 ? `${rest} s` : '']
  return parts.filter(Boolean).join(' ')
}

function vus(count: number): string {
  return `${formatNumber(count)} ${count === 1 ? 'VU' : 'VUs'}`
}

function vuRange(low: number, high: number): string {
  return low === high ? vus(low) : `${formatNumber(low)}–${formatNumber(high)} VUs`
}

/** The load of the whole run: "200 VUs" or "400 iterations/s (100–200 VUs)". */
export function describeProfile(profile: LoadProfile): string {
  if ('rate' in profile) {
    const max = profile.maxVus ?? profile.preAllocatedVus
    return `${formatNumber(profile.rate)} iterations/s (${vuRange(profile.preAllocatedVus, max)})`
  }
  return vus(profile.vus)
}

/** What one worker runs (US-05): "100 VUs" or "2.5 iterations/s (2–3 VUs)". */
export function describeSegmentLoad(load: SegmentLoad): string {
  if ('rate' in load) return `${formatRate(load.rate)} iterations/s (${vuRange(load.preAllocatedVus, load.maxVus)})`
  return vus(load.vus)
}

/**
 * What a worker reported so far (T-05), in two parts: "58 s · peak 100 VUs" and "5 812 requests, 3 failed".
 * `null` while nothing has arrived.
 */
export function describeReported(metrics: ReportedMetrics): { main: string; counts: string } | null {
  if (metrics.seconds === 0) return null
  return {
    main: `${formatNumber(metrics.seconds)} s · peak ${vus(metrics.peakVus)}`,
    counts: `${formatNumber(metrics.requests)} ${metrics.requests === 1 ? 'request' : 'requests'}, ${formatNumber(metrics.failed)} failed`,
  }
}

/** Seconds per page of the per-second table (sprint item 7). */
export const SECONDS_PER_PAGE = 60

/** "0:07", "1:05", "1:00:00": time since every worker had started (sprint item 7). */
export function formatOffset(seconds: number): string {
  const sign = seconds < 0 ? '−' : ''
  const abs = Math.abs(seconds)
  const h = Math.floor(abs / 3600)
  const m = Math.floor((abs % 3600) / 60)
  const s = String(abs % 60).padStart(2, '0')
  return h > 0 ? `${sign}${h}:${String(m).padStart(2, '0')}:${s}` : `${sign}${m}:${s}`
}

/** A response time: "4.27 ms", "77.4 ms", "302 ms", "1 210 ms"; "–" if there is none. */
export function formatMs(ms: number | null | undefined): string {
  if (ms == null) return '–'
  const digits = ms < 10 ? 2 : ms < 100 ? 1 : 0
  return `${formatNumber(Number(ms.toFixed(digits)))} ms`
}

/** A share from 0 to 1 as a percentage: "0 %", "0.2 %", "12.35 %". */
export function formatPercent(share: number): string {
  return `${formatNumber(Math.round(share * 10_000) / 100)} %`
}

/** An iteration rate with at most two decimals: "100", "2.5", "333.33". */
export function formatRate(rate: number): string {
  return formatNumber(Math.round(rate * 100) / 100)
}

/**
 * The arrival rate of each of `workers` (US-05). k6 does not round it: every segment starts `rate / workers`
 * iterations per second on average, so 10/s on 4 workers is 2.5/s each.
 */
export function ratePerWorker(rate: number, workers: number): string {
  if (workers < 1 || rate < 1) return '–'
  return formatRate(rate / workers)
}

/**
 * What each of `workers` gets when k6 execution segments split a whole number `total` (VUs, or the request
 * cap) (US-05): "100" or "33–34". k6 gives the first `total % workers` segments the ceiling, the rest the floor.
 */
export function sharePerWorker(total: number, workers: number): string {
  if (workers < 1 || total < 1) return '–'
  const low = Math.floor(total / workers)
  const high = Math.ceil(total / workers)
  return low === high ? formatNumber(low) : `${formatNumber(low)}–${formatNumber(high)}`
}

export const RUN_STATUS_HINT: Record<RunStatus, string> = {
  QUEUED: 'Waiting until every worker has started k6',
  RUNNING: 'Every worker is generating load',
  COMPLETED: 'Every worker finished normally',
  FAILED: 'Stopped early; the reason is shown on the run',
  CANCELLING: 'Cancelled; the workers are stopping k6 (at most 10 s)',
  CANCELLED: 'Cancelled by a user; every worker stopped k6',
}

export const SEGMENT_STATUS_HINT: Record<SegmentStatus, string> = {
  ASSIGNED: 'Given to the worker; k6 has not started yet',
  RUNNING: 'k6 runs on the worker',
  FINISHED: 'k6 ended normally',
  FAILED: 'k6 failed, did not start, or the run stopped',
  CANCELLED: 'The run was cancelled and the worker stopped k6',
}
