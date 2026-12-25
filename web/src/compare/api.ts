import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'
import { RUNS_KEY } from '../runs/api.ts'

export type RunComparison = components['schemas']['RunComparison']
export type MetricDifference = components['schemas']['MetricDifference']
export type ComparedRun = components['schemas']['ComparedRun']
export type Change = MetricDifference['change']

/** The address of the comparison of run `b` with run `a`. */
export function comparePath(a: number, b: number): string {
  return `/runs/compare?a=${a}&b=${b}`
}

/** Run `b` measured against run `a` (US-19). Both have ended, so the answer does not change by itself. */
export function useComparison(a: number, b: number, enabled: boolean) {
  return useQuery({
    queryKey: [...RUNS_KEY, 'compare', a, b],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/runs/compare', { params: { query: { a, b } } })
      if (!data) {
        throw new ApiError(
          response.status,
          isProblem(error) ? error : undefined,
          `Could not compare the runs (HTTP ${response.status}).`,
        )
      }
      return data
    },
    enabled,
    // A refusal (400, 404, 409) says why; asking again at once changes nothing
    retry: (failures, error) => failures < 1 && !(error instanceof ApiError && error.status < 500),
  })
}
