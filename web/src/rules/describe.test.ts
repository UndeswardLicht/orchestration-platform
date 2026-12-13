import { describe, expect, it } from 'vitest'
import {
  confirmRunsError,
  confirmation,
  describeTolerance,
  maxTolerance,
  naturalOperator,
  previewCondition,
  showCondition,
  toleranceError,
  toleranceTypes,
  toleranceUnit,
} from './describe.ts'

describe('rule descriptions (US-12)', () => {
  // US-14
  it.each([
    [1, 'Fails the first run that breaks it'],
    [2, 'Fails on 2 runs in a row; the first gives a warning'],
    [5, 'Fails on 5 runs in a row; the first 4 give a warning'],
  ])('describes confirmation on %i run(s)', (runs, shown) => {
    expect(confirmation(runs)).toBe(shown)
  })

  it.each([0, 6, 1.5, ''])('refuses confirmation %j', (runs) => {
    expect(confirmRunsError(runs)).toBe(
      'Confirmation must be a whole number from 1 to 5 (1 = the first broken run fails).',
    )
  })

  it.each([1, 5])('takes confirmation %i', (runs) => {
    expect(confirmRunsError(runs)).toBeUndefined()
  })

  it('shows the server condition with mathematical signs', () => {
    expect(showCondition({ condition: 'p95 <= baseline + 10 %' })).toBe('p95 ≤ baseline + 10 %')
    expect(showCondition({ condition: 'rps >= baseline - 5 %' })).toBe('rps ≥ baseline - 5 %')
  })

  it('previews a rule as the server will write it', () => {
    expect(previewCondition('P95', 'LTE', 'PERCENT', 10)).toBe('p95 ≤ baseline + 10 %')
    expect(previewCondition('ERROR_RATE', 'LTE', 'ABSOLUTE', 1)).toBe('error rate ≤ baseline + 1 pp')
    expect(previewCondition('RPS', 'GTE', 'ABSOLUTE', 20)).toBe('rps ≥ baseline - 20 req/s')
    expect(previewCondition('AVG', 'LTE', 'ABSOLUTE', 50)).toBe('avg ≤ baseline + 50 ms')
  })

  it('checks throughput at least and everything else at most by default', () => {
    expect(naturalOperator('RPS')).toBe('GTE')
    expect(naturalOperator('P99')).toBe('LTE')
    expect(naturalOperator('ERROR_RATE')).toBe('LTE')
  })

  it('offers the error rate in percentage points only', () => {
    expect(toleranceTypes('ERROR_RATE')).toEqual(['ABSOLUTE'])
    expect(toleranceTypes('P95')).toEqual(['PERCENT', 'ABSOLUTE'])
    expect(toleranceUnit('ERROR_RATE', 'ABSOLUTE')).toBe('percentage points')
    expect(toleranceUnit('P95', 'PERCENT')).toBe('% of the baseline')
  })

  it.each([
    ['ERROR_RATE', 'ABSOLUTE', 1, '1 percentage point'],
    ['ERROR_RATE', 'ABSOLUTE', 0, '0 percentage points'],
    ['ERROR_RATE', 'ABSOLUTE', 0.5, '0.5 percentage points'],
    ['ERROR_RATE', 'ABSOLUTE', 2, '2 percentage points'],
    ['P95', 'PERCENT', 1, '1 % of the baseline'],
    ['P95', 'ABSOLUTE', 1, '1 ms'],
    ['RPS', 'ABSOLUTE', 1, '1 req/s'],
  ] as const)('writes %s %s %s as "%s"', (metric, type, tolerance, text) => {
    expect(describeTolerance(metric, type, tolerance)).toBe(text)
  })

  // Boundary values, the same as the Control Service and the database (TS-6)
  it.each([
    ['P95', 'PERCENT', 0, undefined],
    ['P95', 'PERCENT', 1000, undefined],
    ['P95', 'PERCENT', 1000.001, 'The tolerance must be at most 1,000 % of the baseline.'],
    ['ERROR_RATE', 'ABSOLUTE', 100, undefined],
    ['ERROR_RATE', 'ABSOLUTE', 100.001, 'The tolerance must be at most 100 percentage points.'],
    ['RPS', 'ABSOLUTE', 1_000_000, undefined],
    ['RPS', 'ABSOLUTE', 1_000_001, 'The tolerance must be at most 1,000,000 req/s.'],
    ['P99', 'ABSOLUTE', -0.001, 'The tolerance must be a number from 0 up.'],
    ['P99', 'ABSOLUTE', '', 'Enter a tolerance: a number from 0 up.'],
  ] as const)('%s %s %s → %s', (metric, type, tolerance, message) => {
    expect(toleranceError(metric, type, tolerance)).toBe(message)
  })

  it('knows the largest tolerance of each kind', () => {
    expect(maxTolerance('AVG', 'PERCENT')).toBe(1000)
    expect(maxTolerance('ERROR_RATE', 'ABSOLUTE')).toBe(100)
    expect(maxTolerance('P95', 'ABSOLUTE')).toBe(1_000_000)
  })
})
