import { describe, expect, it } from 'vitest'
import { stillChanging } from '../runs/api.ts'
import { RUN, RUN_DETAILS } from '../test/runs.ts'
import { describeDelay, describeOutcome, describeStreak, formatDiff, formatValue } from './describe.ts'

describe('verdict values', () => {
  it.each([
    ['P95', 77.41, '77.4 ms'],
    ['AVG', 7.214, '7.21 ms'],
    ['RPS', 398.6, '398.6 req/s'],
    ['ERROR_RATE', 0.0123, '1.23 %'],
  ] as const)('shows %s %s as %s', (metric, value, shown) => {
    expect(formatValue(metric, value)).toBe(shown)
  })

  it.each([
    [{ metric: 'P95', diff: 7.21, diffPct: 10.27 }, '+7.21 ms (+10.3 %)'],
    [{ metric: 'RPS', diff: -3.5, diffPct: -0.88 }, '−3.5 req/s (−0.9 %)'],
    [{ metric: 'P99', diff: 0, diffPct: 0 }, '±0 ms (±0 %)'],
    // A baseline of 0 has no percentage
    [{ metric: 'AVG', diff: 12, diffPct: null }, '+12 ms'],
    // The error rate in percentage points, like its rules
    [{ metric: 'ERROR_RATE', diff: 0.001, diffPct: 100 }, '+0.1 pp'],
    [{ metric: 'ERROR_RATE', diff: -0.0125, diffPct: -50 }, '−1.25 pp'],
  ] as const)('shows the difference %o as %s', (result, shown) => {
    expect(formatDiff(result)).toBe(shown)
  })

  it.each([
    [['PASS'], 'The rule was kept.'],
    [['FAIL'], 'The rule was broken.'],
    [['PASS', 'PASS', 'PASS'], 'All 3 rules were kept.'],
    [['FAIL', 'PASS'], '1 of 2 rules was broken.'],
    [['FAIL', 'PASS', 'WARN'], '2 of 3 rules were broken.'],
  ] as const)('sums up %o as %s', (statuses, shown) => {
    expect(describeOutcome(statuses.map((status) => ({ status })))).toBe(shown)
  })

  // US-14: confirmation before FAIL
  it.each([
    ['PASS', 2, 0, undefined],
    ['FAIL', 1, 1, undefined],
    ['WARN', 2, 1, '1 of 2 runs in a row: fails if the next run breaks it too'],
    ['WARN', 5, 2, '2 of 5 runs in a row: fails if the next 3 runs break it too'],
    ['FAIL', 2, 2, '2 of 2 runs in a row'],
  ] as const)('a %s rule asking for %i runs, broken on %i: %s', (status, confirmRuns, inARow, shown) => {
    expect(describeStreak({ status, confirmRuns, inARow })).toBe(shown)
  })

  // KPI-4: the verdict within 5 s of the last worker report
  it('says how soon after the last worker report the verdict was computed', () => {
    expect(describeDelay({ lastReportAt: '2026-11-30T10:02:04Z', computedAt: '2026-11-30T10:02:04.840Z' })).toBe(
      '0.8 s after the last worker report',
    )
    expect(describeDelay({ lastReportAt: null, computedAt: '2026-11-30T10:02:04Z' })).toBeUndefined()
  })
})

// US-13: the run page keeps reading an ended run until its verdict is stored
describe('stillChanging', () => {
  const ended = { ...RUN, status: 'COMPLETED' as const }
  const final = { ...RUN_DETAILS.summary!, done: true }

  it.each([
    ['a running run', { run: RUN, summary: RUN_DETAILS.summary }, true],
    ['an ended run whose summary is not final', { run: ended, summary: RUN_DETAILS.summary }, true],
    ['an ended run whose verdict is not stored yet', { run: ended, summary: final }, true],
    ['an ended run with its verdict', { run: { ...ended, verdict: 'PASS' as const }, summary: final }, false],
    ['a run that ended before verdicts', { run: { ...ended, verdict: null }, summary: final }, false],
    ['a run without seconds, with its verdict', { run: { ...ended, verdict: 'ERROR' as const }, summary: null }, false],
  ])('%s', (_name, details, changing) => {
    expect(stillChanging(details)).toBe(changing)
  })
})
