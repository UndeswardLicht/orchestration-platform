import { describe, expect, it } from 'vitest'
import { describeProfile, describeSegmentLoad, formatDuration, formatRate, ratePerWorker, sharePerWorker } from './describe.ts'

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

describe('ratePerWorker', () => {
  // US-05: k6 does not round an arrival rate; every segment starts rate / workers per second on average
  it('is the exact average with at most two decimals', () => {
    expect(ratePerWorker(400, 4)).toBe('100')
    expect(ratePerWorker(10, 4)).toBe('2.5')
    expect(ratePerWorker(1000, 3)).toBe('333.33')
    expect(ratePerWorker(4000, 1)).toBe('4 000')
    expect(ratePerWorker(10, 0)).toBe('–')
    expect(formatRate(2 / 3)).toBe('0.67')
  })
})

describe('describeSegmentLoad', () => {
  it('names what one worker runs', () => {
    expect(describeSegmentLoad({ type: 'constant-vus', vus: 100 })).toBe('100 VUs')
    expect(describeSegmentLoad({ type: 'constant-vus', vus: 1 })).toBe('1 VU')
    expect(describeSegmentLoad({ type: 'constant-arrival-rate', rate: 2.5, preAllocatedVus: 2, maxVus: 3 })).toBe(
      '2.5 iterations/s (2–3 VUs)',
    )
    expect(describeSegmentLoad({ type: 'constant-arrival-rate', rate: 1250, preAllocatedVus: 1, maxVus: 1 })).toBe(
      '1 250 iterations/s (1 VU)',
    )
  })
})
