import type { Rule, RuleMetric, RuleOperator, ToleranceType } from './api.ts'

/** The metrics in the order of the form, with the words the form uses. */
export const METRICS: { value: RuleMetric; label: string; unit: string }[] = [
  { value: 'P95', label: 'p95 response time', unit: 'ms' },
  { value: 'P99', label: 'p99 response time', unit: 'ms' },
  { value: 'AVG', label: 'Mean response time', unit: 'ms' },
  { value: 'ERROR_RATE', label: 'Error rate', unit: 'percentage points' },
  { value: 'RPS', label: 'Requests per second', unit: 'req/s' },
]

export const OPERATORS: { value: RuleOperator; label: string }[] = [
  { value: 'LTE', label: 'at most (≤)' },
  { value: 'GTE', label: 'at least (≥)' },
]

/** Same limits as the Control Service (`Rule.maxTolerance`, DB CHECK `rules_tolerance_ck`). */
export const MAX_PERCENT = 1000
export const MAX_POINTS = 100
export const MAX_ABSOLUTE = 1_000_000
/** Most runs in a row a rule may ask for before FAIL (US-14). */
export const MAX_CONFIRM_RUNS = 5

export function metricLabel(metric: RuleMetric): string {
  return METRICS.find((m) => m.value === metric)?.label ?? metric
}

/** Unit of an ABSOLUTE tolerance of the metric: ms, req/s, or percentage points for the error rate. */
export function absoluteUnit(metric: RuleMetric): string {
  return METRICS.find((m) => m.value === metric)?.unit ?? ''
}

/** The direction a metric is usually checked in: throughput must not drop, the rest must not grow. */
export function naturalOperator(metric: RuleMetric): RuleOperator {
  return metric === 'RPS' ? 'GTE' : 'LTE'
}

/** Which tolerance types the metric takes: the error rate only points (decision of 11 Dec). */
export function toleranceTypes(metric: RuleMetric): ToleranceType[] {
  return metric === 'ERROR_RATE' ? ['ABSOLUTE'] : ['PERCENT', 'ABSOLUTE']
}

export function maxTolerance(metric: RuleMetric, type: ToleranceType): number {
  if (type === 'PERCENT') return MAX_PERCENT
  return metric === 'ERROR_RATE' ? MAX_POINTS : MAX_ABSOLUTE
}

/** The tolerance's unit as the form and the list show it. */
export function toleranceUnit(metric: RuleMetric, type: ToleranceType): string {
  return type === 'PERCENT' ? '% of the baseline' : absoluteUnit(metric)
}

/**
 * The tolerance with its unit, as a sentence says it: "10 % of the baseline", "200 ms", "1 percentage point",
 * "0.5 percentage points". Only the error rate's unit is a word that has a singular.
 */
export function describeTolerance(metric: RuleMetric, type: ToleranceType, tolerance: number): string {
  const unit = toleranceUnit(metric, type)
  return `${tolerance} ${tolerance === 1 && unit === 'percentage points' ? 'percentage point' : unit}`
}

/** The Control Service's condition (`p95 <= baseline + 10 %`) with the mathematical signs, also the minus. */
export function showCondition(rule: Pick<Rule, 'condition'>): string {
  return rule.condition.replace('<=', '≤').replace('>=', '≥').replace('baseline - ', 'baseline − ')
}

/** The same condition for a rule that is still a form, e.g. `p95 ≤ baseline + 10 %`. */
export function previewCondition(metric: RuleMetric, operator: RuleOperator, type: ToleranceType, tolerance: number) {
  const name = { P95: 'p95', P99: 'p99', AVG: 'avg', ERROR_RATE: 'error rate', RPS: 'rps' }[metric]
  const unit = type === 'PERCENT' ? '%' : metric === 'ERROR_RATE' ? 'pp' : absoluteUnit(metric)
  return `${name} ${operator === 'LTE' ? '≤' : '≥'} baseline ${operator === 'LTE' ? '+' : '−'} ${tolerance} ${unit}`
}

/**
 * When a broken rule fails a run (US-14), in words: "Fails the first run that breaks it" or "Fails on 2 runs in a
 * row; the first gives a warning".
 */
export function confirmation(confirmRuns: number): string {
  if (confirmRuns <= 1) return 'Fails the first run that breaks it'
  const warned = confirmRuns === 2 ? 'the first gives a warning' : `the first ${confirmRuns - 1} give a warning`
  return `Fails on ${confirmRuns} runs in a row; ${warned}`
}

/** Checks the confirmation like the Control Service does; `undefined` when it is fine. */
export function confirmRunsError(confirmRuns: number | string): string | undefined {
  if (
    typeof confirmRuns !== 'number' ||
    !Number.isInteger(confirmRuns) ||
    confirmRuns < 1 ||
    confirmRuns > MAX_CONFIRM_RUNS
  )
    return `Confirmation must be a whole number from 1 to ${MAX_CONFIRM_RUNS} (1 = the first broken run fails).`
  return undefined
}

/**
 * Checks a tolerance like the Control Service does, so the form can say what is wrong before sending it.
 * `undefined` when it is fine.
 */
export function toleranceError(
  metric: RuleMetric,
  type: ToleranceType,
  tolerance: number | string,
): string | undefined {
  if (tolerance === '' || typeof tolerance === 'string') return 'Enter a tolerance: a number from 0 up.'
  if (!Number.isFinite(tolerance) || tolerance < 0) return 'The tolerance must be a number from 0 up.'
  const max = maxTolerance(metric, type)
  if (tolerance > max)
    return `The tolerance must be at most ${max.toLocaleString('en-US')} ${toleranceUnit(metric, type)}.`
  return undefined
}
