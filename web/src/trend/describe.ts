import { formatMs } from '../runs/describe.ts'
import { formatPercentDiff } from '../verdicts/describe.ts'
import type { Trend, TrendPoint } from './api.ts'

/** What a point's shape and colour say. A run that did not complete is never compared, so the kinds exclude each other. */
export type PointKind = 'usual' | 'warn' | 'fail' | 'partial'

export function kindOf(point: Pick<TrendPoint, 'partial' | 'verdict'>): PointKind {
  if (point.partial) return 'partial'
  if (point.verdict === 'FAIL') return 'fail'
  if (point.verdict === 'WARN') return 'warn'
  return 'usual'
}

const SETUP_LABEL: Record<TrendPoint['differsIn'][number], string> = {
  LOAD: 'load',
  DURATION: 'duration',
  WORKERS: 'number of workers',
  TARGET: 'target',
}

/** "load", "load and target", "load, duration and target". */
function join(words: string[]): string {
  return words.length < 2 ? words.join() : `${words.slice(0, -1).join(', ')} and ${words.at(-1)}`
}

/** What to know before reading the point as part of the trend; empty for a run like the reference that completed. */
export function notes(point: TrendPoint, referenceRunId: number | null | undefined): string[] {
  const found: string[] = []
  if (point.partial) found.push(`${point.status === 'CANCELLED' ? 'Cancelled' : 'Failed'}: partial results`)
  if (point.differsIn.length > 0) {
    found.push(`Other ${join(point.differsIn.map((part) => SETUP_LABEL[part]))} than run #${referenceRunId}`)
  }
  return found
}

/**
 * The newest run in words: "Newest run #105: p95 94 ms, +17.5 % from the baseline (run #100, 80 ms)." Without a
 * baseline value, or when the newest run is the baseline, there is nothing to measure it against.
 */
export function describeNewest({ points, baseline }: Pick<Trend, 'points' | 'baseline'>): string {
  const newest = points.at(-1)
  if (!newest) return ''
  const value = `Newest run #${newest.runId}: p95 ${formatMs(newest.p95)}`
  if (!baseline) return `${value}. The scenario has no baseline to measure it against.`
  if (newest.runId === baseline.runId) return `${value}. It is the baseline.`
  if (baseline.p95 == null) return `${value}. The baseline (run #${baseline.runId}) measured no response time.`
  const reference = `the baseline (run #${baseline.runId}, ${formatMs(baseline.p95)})`
  // From 0 there is no percentage
  if (baseline.p95 === 0) return `${value}; ${reference} for comparison.`
  return `${value}, ${formatPercentDiff((newest.p95 / baseline.p95 - 1) * 100)} from ${reference}.`
}
