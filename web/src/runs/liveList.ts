import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useRef } from 'react'
import type { LiveOverview } from '../live/api.ts'
import { isStreaming, useEventStream } from '../live/useEventStream.ts'
import { RUN_LISTS_KEY } from './api.ts'

/**
 * When the list is read again after a run ended. The overview shows the end, but not the verdict, which is stored
 * about a second later, or 10 s later for a run that measured nothing (VerdictService.SUMMARY_WAIT). A list
 * filtered by verdict does not hold the run before that, so it cannot wait for it by looking at its own rows.
 */
export const AFTER_END_MS = [2000, 6000, 12_000]

/**
 * Keeps the run lists up to date (RT-1) through the overview's live stream (US-09), which names every active run:
 * a run that starts, changes its status or ends changes that set, and the lists are read again. Returns whether
 * the stream can be trusted; while it cannot, the list reads itself every 2 s as long as something may change.
 */
export function useLiveRunLists(): boolean {
  const queryClient = useQueryClient()
  const active = useRef<Map<number, string> | null>(null)
  const timers = useRef<ReturnType<typeof setTimeout>[]>([])

  useEffect(() => () => timers.current.forEach(clearTimeout), [])

  const read = () => void queryClient.invalidateQueries({ queryKey: RUN_LISTS_KEY })

  const stream = useEventStream('/api/v1/live/overview/stream', true, {
    overview: (data) => {
      const before = active.current
      const now = new Map((data as LiveOverview).runs.map((run) => [run.id, run.status as string]))
      active.current = now
      // The first event is only the starting point: the list was read as the page opened
      if (before === null) return
      const ended = [...before.keys()].some((id) => !now.has(id))
      const changed = ended || [...now].some(([id, status]) => before.get(id) !== status)
      if (changed) read()
      if (ended) {
        // Added to those of a run that ended just before: its verdict must not wait longer
        timers.current.push(...AFTER_END_MS.map((delay) => setTimeout(read, delay)))
      }
    },
  })
  return isStreaming(stream.state)
}
