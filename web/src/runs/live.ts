import { useQueryClient } from '@tanstack/react-query'
import { useState } from 'react'
import type { components } from '../api/schema'
import { isStreaming, useEventStream } from '../live/useEventStream.ts'
import { RUNS_KEY, stillChanging, type ClusterSecond, type RunDetails } from './api.ts'

export type LiveSecond = components['schemas']['LiveSecond']
export type LiveWindow = components['schemas']['LiveWindow']

/** Puts a second into the run's seconds, replacing one with the same time; keeps them in time order. */
export function upsertSecond(seconds: ClusterSecond[] | undefined, second: ClusterSecond): ClusterSecond[] {
  const list = seconds ?? []
  const at = list.findIndex((s) => s.second >= second.second)
  if (at === -1) return [...list, second]
  if (list[at]!.second === second.second) return [...list.slice(0, at), second, ...list.slice(at + 1)]
  return [...list.slice(0, at), second, ...list.slice(at)]
}

/**
 * The run's live stream (US-09) while it can still change: `status` and `summary` replace the run as
 * `GET /api/v1/runs/{id}` would answer, `second` and `second-updated` go into its seconds. The page reads
 * the same query cache as without the stream, so tiles, charts and the segment list update in place. The
 * stream ends with the final summary, or when a run ended without any second.
 *
 * Returns the stream's state, so the page can fall back to reading while it is unavailable, and the
 * newest second with its rolling 10-second window for the live tiles.
 */
export function useRunLive(id: number, details: RunDetails | undefined) {
  const queryClient = useQueryClient()
  const [latest, setLatest] = useState<LiveSecond | null>(null)
  const enabled = details !== undefined && stillChanging(details)

  const stream = useEventStream(`/api/v1/runs/${id}/stream`, enabled, {
    status: (data) => {
      const run = data as RunDetails
      queryClient.setQueryData<RunDetails>([...RUNS_KEY, id], run)
      if (!stillChanging(run)) stream.close()
    },
    summary: (data) => {
      queryClient.setQueryData<RunDetails>([...RUNS_KEY, id], data as RunDetails)
      stream.close()
    },
    second: (data) => {
      const second = data as LiveSecond
      queryClient.setQueryData<ClusterSecond[]>([...RUNS_KEY, id, 'seconds'], (old) =>
        upsertSecond(old, second.metrics),
      )
      setLatest((current) => (current && current.metrics.second > second.metrics.second ? current : second))
    },
    'second-updated': (data) => {
      const second = data as LiveSecond
      queryClient.setQueryData<ClusterSecond[]>([...RUNS_KEY, id, 'seconds'], (old) =>
        upsertSecond(old, second.metrics),
      )
      setLatest((current) => (current && current.metrics.second === second.metrics.second ? second : current))
    },
  })

  return { state: stream.state, streaming: isStreaming(stream.state), latest, lastEventAt: stream.lastEventAt }
}
