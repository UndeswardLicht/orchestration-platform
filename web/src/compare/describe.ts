import type { ApiError } from '../api/problem.ts'
import { formatDiff, formatPercentDiff, formatValue } from '../verdicts/describe.ts'
import type { Change, MetricDifference } from './api.ts'

export const METRIC_LABEL: Record<MetricDifference['metric'], string> = {
  P95: 'p95',
  P99: 'p99',
  AVG: 'Mean',
  ERROR_RATE: 'Error rate',
  RPS: 'Requests per second',
}

export const CHANGE_LABEL: Record<Change, string> = {
  BETTER: 'Better',
  WORSE: 'Worse',
  SAME: 'About the same',
  UNKNOWN: 'Not measured',
}

/** The dot's colour, as the verdicts use it; the word next to it says the same (WCAG 1.4.1). */
export const CHANGE_COLOR: Record<Change, string> = {
  BETTER: 'green',
  WORSE: 'red',
  SAME: 'gray',
  UNKNOWN: 'gray',
}

/** A run's value in its unit; "–" if it measured none. */
export function showValue(metric: MetricDifference['metric'], value: number | null | undefined): string {
  return value == null ? '–' : formatValue(metric, value)
}

/**
 * How far run B is from run A, always with the percentage when there is one: "+7.2 ms (+10.3 %)", "+0.4 pp (+100 %)".
 * No percentage when A measured 0; "–" when a value is missing.
 */
export function showDifference({ metric, diff, diffPct }: MetricDifference): string {
  if (diff == null) return '–'
  const difference = formatDiff({ metric, diff, diffPct })
  // Rules on the error rate count in percentage points only, so formatDiff leaves its percentage out
  return metric === 'ERROR_RATE' && diffPct != null ? `${difference} (${formatPercentDiff(diffPct)})` : difference
}

const count = (metrics: MetricDifference[], change: Change) => metrics.filter((m) => m.change === change).length

/** "3 of 5 metrics are worse, 1 is better.", "All 5 metrics are about the same." */
export function describeChanges(metrics: MetricDifference[]): string {
  const worse = count(metrics, 'WORSE')
  const better = count(metrics, 'BETTER')
  if (count(metrics, 'SAME') === metrics.length) return `All ${metrics.length} metrics are about the same.`
  if (worse === 0 && better === 0) return 'No metric is better or worse.'
  const be = (n: number) => (n === 1 ? 'is' : 'are')
  if (worse === 0) return `${better} of ${metrics.length} metrics ${be(better)} better, none is worse.`
  const rest = better === 0 ? 'none is better' : `${better} ${be(better)} better`
  return `${worse} of ${metrics.length} metrics ${be(worse)} worse, ${rest}.`
}

/** Why the server refused to compare, in words for the page. */
export function describeRefusal(error: ApiError): string {
  const message = error.problem?.errors?.[0]?.message
  if (error.status !== 400 || !message) return error.message
  // "must be a run of the same scenario as 'a': run 481 is of 'Checkout API', run 490 of 'Search'"
  const names = message.split(/: (?=run )/)[1]
  const why = names ? ` ${names[0]!.toUpperCase()}${names.slice(1)}.` : ''
  return `Only runs of one scenario can be compared: other scripts send other requests.${why}`
}
