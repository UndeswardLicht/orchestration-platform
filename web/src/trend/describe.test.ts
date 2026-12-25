import { describe, expect, it } from 'vitest'
import type { TrendPoint } from './api.ts'
import { describeNewest, kindOf, notes } from './describe.ts'

const POINT: TrendPoint = {
  runId: 105,
  createdAt: '2026-12-02T10:00:00Z',
  scenarioVersion: 3,
  status: 'COMPLETED',
  verdict: 'PASS',
  p95: 94,
  partial: false,
  differsIn: [],
}

describe('the trend in words (US-20)', () => {
  it.each([
    [{ verdict: 'PASS' as const }, 'usual'],
    [{ verdict: 'NO_BASELINE' as const }, 'usual'],
    [{ verdict: null }, 'usual'],
    [{ verdict: 'WARN' as const }, 'warn'],
    [{ verdict: 'FAIL' as const }, 'fail'],
    [{ verdict: 'ERROR' as const, partial: true }, 'partial'],
    [{ verdict: 'ERROR' as const }, 'usual'],
  ])('%o is drawn as %s', (changes, kind) => {
    expect(kindOf({ ...POINT, ...changes })).toBe(kind)
  })

  it('notes partial results and every other setting', () => {
    expect(notes(POINT, 100)).toEqual([])
    expect(notes({ ...POINT, partial: true, status: 'CANCELLED' }, 100)).toEqual(['Cancelled: partial results'])
    expect(notes({ ...POINT, partial: true, status: 'FAILED', differsIn: ['LOAD'] }, 100)).toEqual([
      'Failed: partial results',
      'Other load than run #100',
    ])
    expect(notes({ ...POINT, differsIn: ['LOAD', 'TARGET'] }, 100)).toEqual(['Other load and target than run #100'])
    expect(notes({ ...POINT, differsIn: ['LOAD', 'DURATION', 'WORKERS', 'TARGET'] }, 100)).toEqual([
      'Other load, duration, number of workers and target than run #100',
    ])
  })

  it('measures the newest run against the baseline', () => {
    const points = [{ ...POINT, runId: 104, p95: 500 }, POINT]
    expect(describeNewest({ points, baseline: { runId: 100, p95: 80 } })).toBe(
      'Newest run #105: p95 94 ms, +17.5 % from the baseline (run #100, 80 ms).',
    )
    expect(describeNewest({ points, baseline: { runId: 100, p95: 188 } })).toBe(
      'Newest run #105: p95 94 ms, −50 % from the baseline (run #100, 188 ms).',
    )
  })

  it('says why there is no percentage', () => {
    const points = [POINT]
    expect(describeNewest({ points, baseline: null })).toBe(
      'Newest run #105: p95 94 ms. The scenario has no baseline to measure it against.',
    )
    expect(describeNewest({ points, baseline: { runId: 105, p95: 94 } })).toBe(
      'Newest run #105: p95 94 ms. It is the baseline.',
    )
    expect(describeNewest({ points, baseline: { runId: 100, p95: null } })).toBe(
      'Newest run #105: p95 94 ms. The baseline (run #100) measured no response time.',
    )
    expect(describeNewest({ points, baseline: { runId: 100, p95: 0 } })).toBe(
      'Newest run #105: p95 94 ms; the baseline (run #100, 0 ms) for comparison.',
    )
    expect(describeNewest({ points: [], baseline: null })).toBe('')
  })
})
