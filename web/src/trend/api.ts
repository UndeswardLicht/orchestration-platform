import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'
import { RUN_LISTS_KEY, RUNS_REFRESH_MS } from '../runs/api.ts'

export type Trend = components['schemas']['Trend']
export type TrendPoint = components['schemas']['TrendPoint']

/** How many runs the chart can show; the Control Service takes 1 to 100. */
export const TREND_SIZES = [10, 20, 50, 100]
export const DEFAULT_TREND_SIZE = 20

/** How often the trend is read again while the live stream is unavailable. */
const WITHOUT_STREAM_MS = 10_000

/**
 * The p95 of the scenario's last runs (US-20). Its key is one of the run lists', so everything that reads those again
 * also reads the trend: a run that ends, its verdict a moment later, a new baseline. A point without its verdict yet is
 * asked for until it has one, as in the run list.
 */
export function useTrend(scenarioId: number, last: number, live: boolean) {
  return useQuery({
    queryKey: [...RUN_LISTS_KEY, 'trend', scenarioId, last],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/scenarios/{id}/trend', {
        params: { path: { id: scenarioId }, query: { last } },
      })
      if (!data) {
        throw new ApiError(
          response.status,
          isProblem(error) ? error : undefined,
          `Could not load the trend (HTTP ${response.status}).`,
        )
      }
      return data
    },
    // The old line stays while more or fewer runs are read, but never another scenario's
    placeholderData: (previous) => (previous?.scenarioId === scenarioId ? previous : undefined),
    refetchInterval: (query) =>
      query.state.data?.points.some((point) => point.verdict === 'PENDING')
        ? RUNS_REFRESH_MS
        : live
          ? false
          : WITHOUT_STREAM_MS,
    retry: (failures, error) => failures < 1 && !(error instanceof ApiError && error.status < 500),
  })
}
