import { describe, expect, it } from 'vitest'
import { ApiError } from '../api/problem.ts'
import type { Change, MetricDifference } from './api.ts'
import { describeChanges, describeRefusal, showDifference, showValue } from './describe.ts'

const metric = (name: MetricDifference['metric'], a: number, b: number, change: Change = 'SAME'): MetricDifference => ({
  metric: name,
  a,
  b,
  diff: b - a,
  diffPct: a === 0 ? null : ((b - a) / a) * 100,
  change,
})

// US-19: values and differences in % for every metric
describe('showDifference', () => {
  it.each([
    [metric('P95', 100, 130), '+30 ms (+30 %)'],
    [metric('P99', 300, 285), '−15 ms (−5 %)'],
    [metric('RPS', 400, 380), '−20 req/s (−5 %)'],
    [metric('ERROR_RATE', 0.004, 0.008), '+0.4 pp (+100 %)'],
    [metric('ERROR_RATE', 0, 0.002), '+0.2 pp'],
    [metric('ERROR_RATE', 0, 0), '±0 pp'],
    [metric('P95', 80, 80), '±0 ms (±0 %)'],
  ])('%j is %s', (difference, shown) => {
    expect(showDifference(difference)).toBe(shown)
  })

  it('shows a dash for a run that measured nothing', () => {
    expect(showDifference({ metric: 'P95', a: 80, b: null, diff: null, diffPct: null, change: 'UNKNOWN' })).toBe('–')
    expect(showValue('P95', null)).toBe('–')
    expect(showValue('ERROR_RATE', 0)).toBe('0 %')
  })
})

describe('describeChanges', () => {
  const of = (...changes: Change[]) => describeChanges(changes.map((change) => metric('P95', 1, 1, change)))
  it.each([
    [of('SAME', 'SAME'), 'All 2 metrics are about the same.'],
    [of('WORSE', 'SAME', 'BETTER'), '1 of 3 metrics is worse, 1 is better.'],
    [of('WORSE', 'WORSE', 'SAME'), '2 of 3 metrics are worse, none is better.'],
    [of('BETTER', 'BETTER', 'SAME'), '2 of 3 metrics are better, none is worse.'],
    [of('UNKNOWN', 'SAME'), 'No metric is better or worse.'],
  ])('%s', (text, expected) => {
    expect(text).toBe(expected)
  })
})

describe('describeRefusal', () => {
  it('names both scenarios', () => {
    const message = "must be a run of the same scenario as 'a': run 481 is of 'Checkout: EU', run 490 of 'Search'"
    const error = new ApiError(400, { detail: 'Validation failed', errors: [{ field: 'b', message }] }, 'fallback')
    expect(describeRefusal(error)).toBe(
      "Only runs of one scenario can be compared: other scripts send other requests. Run 481 is of 'Checkout: EU', run 490 of 'Search'.",
    )
  })

  it("shows the server's reason for every other refusal", () => {
    expect(describeRefusal(new ApiError(404, { detail: 'No run with id 9' }, 'fallback'))).toBe('No run with id 9')
  })
})
