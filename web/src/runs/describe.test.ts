import { describe, expect, it } from 'vitest'
import {
  describeProfile,
  describeReported,
  describeSegmentLoad,
  formatDuration,
  formatMs,
  formatOffset,
  formatPercent,
  formatRate,
  ratePerWorker,
  sharePerWorker,
} from './describe.ts'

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

describe('formatOffset', () => {
  // Sprint item 7: time since every worker had started
  it('reads like a stopwatch', () => {
    expect(formatOffset(0)).toBe('0:00')
    expect(formatOffset(7)).toBe('0:07')
    expect(formatOffset(65)).toBe('1:05')
    expect(formatOffset(3600)).toBe('1:00:00')
    expect(formatOffset(-1)).toBe('−0:01')
  })
})

describe('formatMs and formatPercent', () => {
  // US-10: the results tiles
  it('show response times and error rates as people read them', () => {
    expect(formatMs(4.2731)).toBe('4.27 ms')
    expect(formatMs(77.41)).toBe('77.4 ms')
    expect(formatMs(301.9)).toBe('302 ms')
    expect(formatMs(1210.5)).toBe('1\u00a0211 ms')
    expect(formatMs(null)).toBe('–')
    expect(formatPercent(0)).toBe('0 %')
    expect(formatPercent(0.002)).toBe('0.2 %')
    expect(formatPercent(0.12345)).toBe('12.35 %')
    expect(formatPercent(1)).toBe('100 %')
  })
})

describe('describeReported', () => {
  // T-05: what a worker reported so far
  it('sums up the reported seconds, or says nothing arrived', () => {
    expect(describeReported({ seconds: 58, requests: 5812, failed: 3, peakVus: 100, lastSecond: '2026-11-30T10:01:00Z' })).toEqual({
      main: '58 s · peak 100 VUs',
      counts: '5 812 requests, 3 failed',
    })
    expect(describeReported({ seconds: 1, requests: 1, failed: 0, peakVus: 1, lastSecond: '2026-11-30T10:01:00Z' })).toEqual({
      main: '1 s · peak 1 VU',
      counts: '1 request, 0 failed',
    })
    expect(describeReported({ seconds: 0, requests: 0, failed: 0, peakVus: 0, lastSecond: null })).toBeNull()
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
