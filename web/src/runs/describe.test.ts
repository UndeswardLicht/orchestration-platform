import { describe, expect, it } from 'vitest'
import { describeProfile, formatDuration, sharePerWorker } from './describe.ts'

describe('formatDuration', () => {
  it('reads like a test length', () => {
    expect(formatDuration(45)).toBe('45 s')
    expect(formatDuration(60)).toBe('1 min')
    expect(formatDuration(150)).toBe('2 min 30 s')
    expect(formatDuration(1800)).toBe('30 min')
    expect(formatDuration(3900)).toBe('1 h 5 min')
  })
})

describe('describeProfile', () => {
  it('names VUs or the arrival rate with its VU pool', () => {
    expect(describeProfile({ type: 'constant-vus', vus: 1 })).toBe('1 VU')
    expect(describeProfile({ type: 'constant-vus', vus: 200 })).toBe('200 VUs')
    expect(describeProfile({ type: 'constant-arrival-rate', rate: 400, preAllocatedVus: 50, maxVus: 100 })).toBe(
      '400 iterations/s (50–100 VUs)',
    )
    expect(describeProfile({ type: 'constant-arrival-rate', rate: 400, preAllocatedVus: 50, maxVus: null })).toBe(
      '400 iterations/s (50 VUs)',
    )
  })
})

describe('sharePerWorker', () => {
  // US-05: k6 gives every segment the floor or the ceiling of the share
  it('is exact or a ±1 range', () => {
    expect(sharePerWorker(400, 4)).toBe('100')
    expect(sharePerWorker(100, 3)).toBe('33–34')
    expect(sharePerWorker(1, 1)).toBe('1')
    // US-22: the request rate cap of each worker
    expect(sharePerWorker(1000, 3)).toBe('333–334')
    expect(sharePerWorker(2000, 1)).toBe('2 000')
  })
})
