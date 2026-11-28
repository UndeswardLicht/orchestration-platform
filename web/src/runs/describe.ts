import { formatNumber } from '../format.ts'
import type { LoadProfile, RunStatus, SegmentStatus } from './api.ts'

/** Seconds as people read a test length: "45 s", "2 min", "2 min 30 s", "1 h 5 min". */
export function formatDuration(seconds: number): string {
  if (seconds < 60) return `${seconds} s`
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  const rest = seconds % 60
  const parts = [hours > 0 ? `${hours} h` : '', minutes > 0 ? `${minutes} min` : '', rest > 0 ? `${rest} s` : '']
  return parts.filter(Boolean).join(' ')
}

/** The load of the whole run: "200 VUs" or "400 iterations/s (100–200 VUs)". */
export function describeProfile(profile: LoadProfile): string {
  if ('rate' in profile) {
    const max = profile.maxVus ?? profile.preAllocatedVus
    const vus = max === profile.preAllocatedVus ? `${max} VUs` : `${profile.preAllocatedVus}–${max} VUs`
    return `${profile.rate} iterations/s (${vus})`
  }
  return `${profile.vus} ${profile.vus === 1 ? 'VU' : 'VUs'}`
}

/**
 * What each of `workers` gets when k6 execution segments split `total` (US-05): "100" or "33–34". k6
 * gives every segment the floor or the ceiling of the share.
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
}

export const SEGMENT_STATUS_HINT: Record<SegmentStatus, string> = {
  ASSIGNED: 'Given to the worker; k6 has not started yet',
  RUNNING: 'k6 runs on the worker',
  FINISHED: 'k6 ended normally',
  FAILED: 'k6 failed, did not start, or the run stopped',
}
