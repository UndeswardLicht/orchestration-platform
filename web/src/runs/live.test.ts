import { describe, expect, it } from 'vitest'
import { SECONDS } from '../test/runs.ts'
import type { ClusterSecond } from './api.ts'
import { upsertSecond } from './live.ts'

const at = (iso: string, requests = 1): ClusterSecond => ({ ...SECONDS[0]!, second: iso, requests })

describe('upsertSecond', () => {
  it('starts the list when there is none yet', () => {
    expect(upsertSecond(undefined, at('2026-11-30T10:00:02Z'))).toEqual([at('2026-11-30T10:00:02Z')])
  })

  it('appends a newer second', () => {
    const list = [at('2026-11-30T10:00:02Z'), at('2026-11-30T10:00:03Z')]
    expect(upsertSecond(list, at('2026-11-30T10:00:04Z')).map((s) => s.second)).toEqual([
      '2026-11-30T10:00:02Z',
      '2026-11-30T10:00:03Z',
      '2026-11-30T10:00:04Z',
    ])
  })

  it('replaces a second that was written again with a late report', () => {
    const list = [at('2026-11-30T10:00:02Z', 1), at('2026-11-30T10:00:03Z', 1)]
    const updated = upsertSecond(list, at('2026-11-30T10:00:02Z', 5))
    expect(updated.map((s) => s.requests)).toEqual([5, 1])
    // The cache is never changed in place
    expect(list[0]!.requests).toBe(1)
  })

  it('keeps the seconds in time order when one arrives late', () => {
    const list = [at('2026-11-30T10:00:02Z'), at('2026-11-30T10:00:04Z')]
    expect(upsertSecond(list, at('2026-11-30T10:00:03Z')).map((s) => s.second)).toEqual([
      '2026-11-30T10:00:02Z',
      '2026-11-30T10:00:03Z',
      '2026-11-30T10:00:04Z',
    ])
  })
})
