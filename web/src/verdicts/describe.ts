import { formatNumber } from '../format.ts'
import type { RunDetails, RunSummary } from '../runs/api.ts'
import { formatMs, formatPercent, formatRate } from '../runs/describe.ts'

export type Verdict = NonNullable<RunSummary['verdict']>
export type RunVerdict = NonNullable<RunDetails['verdict']>
export type RuleResult = RunVerdict['rules'][number]

/** The words of a verdict (US-13); Mantine shows badge text in capitals. */
export const VERDICT_LABEL: Record<Verdict, string> = {
  PENDING: 'Pending',
  PASS: 'Pass',
  WARN: 'Warn',
  FAIL: 'Fail',
  NO_BASELINE: 'No baseline',
  ERROR: 'Error',
}

/** What each verdict means, as the badge's tooltip and the panel's first line. */
export const VERDICT_HINT: Record<Verdict, string> = {
  PENDING: 'The run is compared with its baseline about a second after it ends',
  PASS: 'Every threshold rule was kept compared with the baseline',
  WARN: 'A threshold rule was broken, but not on enough runs in a row yet to fail',
  FAIL: 'At least one threshold rule was broken compared with the baseline',
  NO_BASELINE: 'The scenario had no baseline, so the run was not compared',
  ERROR: 'The run could not be compared: it did not complete, or it measured nothing to compare',
}

/** "Not compared" instead of "No baseline" for the run that is the baseline itself (HE-20). */
export function verdictLabel(verdict: Verdict, baseline = false): string {
  return baseline && verdict === 'NO_BASELINE' ? 'Not compared' : VERDICT_LABEL[verdict]
}

/** NO_BASELINE of the run that became the baseline afterwards. */
export const FIRST_BASELINE_HINT = 'The scenario had no baseline when this run ended; later runs are compared with it'

/**
 * The dot's colour. WARN keeps its own colour (yellow) in both themes for US-14, apart from FAIL's red and
 * ERROR's orange. The text is the theme's text colour (theme.ts), so every verdict keeps 4.5:1 (NFR-08).
 */
export const VERDICT_COLOR: Record<Verdict, string> = {
  PENDING: 'blue',
  PASS: 'green',
  WARN: 'yellow',
  FAIL: 'red',
  NO_BASELINE: 'gray',
  ERROR: 'orange',
}

/** PASS, WARN and FAIL come from comparing the run with the baseline; they have one result per rule. */
export function compared(verdict: Verdict): boolean {
  return verdict === 'PASS' || verdict === 'WARN' || verdict === 'FAIL'
}

/** A value of the run summary in its unit: "77.4 ms", "398.6 req/s", "0.2 %" (the error rate is a share). */
export function formatValue(metric: RuleResult['metric'], value: number): string {
  if (metric === 'ERROR_RATE') return formatPercent(value)
  if (metric === 'RPS') return `${formatRate(value)} req/s`
  return formatMs(value)
}

const sign = (value: number) => (value > 0 ? '+' : value < 0 ? '−' : '±')

/**
 * How far the run was from the baseline: "+7.2 ms (+10.3 %)", "−3.5 req/s (−0.9 %)", "+0.1 pp" for the error
 * rate (percentage points, like its rules), "±0 ms" when equal. No percentage when the baseline was 0.
 */
export function formatDiff(result: Pick<RuleResult, 'metric' | 'diff' | 'diffPct'>): string {
  if (result.metric === 'ERROR_RATE') {
    return `${sign(result.diff)}${formatNumber(Math.round(Math.abs(result.diff) * 10_000) / 100)} pp`
  }
  const value = `${sign(result.diff)}${formatValue(result.metric, Math.abs(result.diff))}`
  if (result.diffPct == null) return value
  return `${value} (${formatPercentDiff(result.diffPct)})`
}

/** A difference in percent with its sign: "+10.3 %", "−0.9 %", "±0 %". */
export function formatPercentDiff(diffPct: number): string {
  return `${sign(diffPct)}${formatNumber(Math.round(Math.abs(diffPct) * 10) / 10)} %`
}

/** "All 3 rules were kept.", "The rule was kept.", "1 of 2 rules was broken.", "2 of 3 rules were broken." */
export function describeOutcome(rules: Pick<RuleResult, 'status'>[]): string {
  const broken = rules.filter((rule) => rule.status !== 'PASS').length
  if (broken === 0) return rules.length === 1 ? 'The rule was kept.' : `All ${rules.length} rules were kept.`
  if (rules.length === 1) return 'The rule was broken.'
  return `${broken} of ${rules.length} rules ${broken === 1 ? 'was' : 'were'} broken.`
}

/**
 * For a broken rule that asks for more than one run (US-14): on how many runs in a row it was broken, e.g. "1 of 2
 * runs in a row: fails if the next run breaks it too" or "2 of 2 runs in a row". `undefined` when the rule was kept
 * or fails at once.
 */
export function describeStreak(rule: Pick<RuleResult, 'status' | 'confirmRuns' | 'inARow'>): string | undefined {
  if (rule.status === 'PASS' || rule.confirmRuns <= 1) return undefined
  const count = `${rule.inARow} of ${rule.confirmRuns} runs in a row`
  if (rule.status === 'FAIL') return count
  const left = rule.confirmRuns - rule.inARow
  return left === 1
    ? `${count}: fails if the next run breaks it too`
    : `${count}: fails if the next ${left} runs break it too`
}

/**
 * How soon the verdict followed the run's last worker report (KPI-4: at most 5 s), e.g. "0.8 s after the last
 * worker report"; `undefined` when no worker reported.
 */
export function describeDelay(verdict: Pick<RunVerdict, 'computedAt' | 'lastReportAt'>): string | undefined {
  if (!verdict.lastReportAt) return undefined
  const ms = Math.max(0, Date.parse(verdict.computedAt) - Date.parse(verdict.lastReportAt))
  return `${formatNumber(Math.round(ms / 100) / 10)} s after the last worker report`
}
