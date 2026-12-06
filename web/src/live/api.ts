import { useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'
import { isStreaming, useEventStream } from './useEventStream.ts'

export type LiveOverview = components['schemas']['LiveOverview']
export type LiveActiveRun = components['schemas']['LiveActiveRun']
export type LiveWindow = components['schemas']['LiveWindow']

export const OVERVIEW_KEY = ['live', 'overview'] as const

/** How often the overview is read while its stream is unavailable. */
export const OVERVIEW_REFRESH_MS = 5000

/**
 * The live overview (US-09): read once, then replaced by every `overview` event of the stream. Only while
 * the stream is unavailable is it read again every {@link OVERVIEW_REFRESH_MS}.
 */
export function useLiveOverview() {
  const queryClient = useQueryClient()
  const stream = useEventStream('/api/v1/live/overview/stream', true, {
    overview: (data) => queryClient.setQueryData<LiveOverview>(OVERVIEW_KEY, data as LiveOverview),
  })
  const streaming = isStreaming(stream.state)
  const query = useQuery({
    queryKey: OVERVIEW_KEY,
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/live/overview')
      if (!data) {
        throw new ApiError(
          response.status,
          isProblem(error) ? error : undefined,
          `Could not load the overview (HTTP ${response.status}).`,
        )
      }
      return data
    },
    refetchInterval: streaming ? false : OVERVIEW_REFRESH_MS,
    retry: 1,
  })
  return { query, state: stream.state }
}
