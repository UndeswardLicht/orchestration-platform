import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'

export type RunSummary = components['schemas']['RunSummary']
export type RunDetails = components['schemas']['RunDetails']
export type RunSegment = components['schemas']['RunSegment']
export type RunPage = components['schemas']['RunPage']
export type RunStatus = RunSummary['status']
export type SegmentStatus = RunSegment['status']
export type SegmentLoad = RunSegment['load']
export type ReportedMetrics = RunSegment['metrics']
export type MetricsSummary = NonNullable<RunDetails['summary']>
export type LoadProfile = components['schemas']['LoadProfile']
export type StartRunRequest = components['schemas']['StartRunRequest']
export type RunStarted = components['schemas']['RunStarted']

export const RUN_STATUSES: RunStatus[] = ['QUEUED', 'RUNNING', 'COMPLETED', 'FAILED']

export const RUNS_KEY = ['runs'] as const

/** Workers report every 2 s, so an active run is asked for as often (QUEUED → RUNNING shows within 2 s). */
export const RUNS_REFRESH_MS = 2000

export const RUNS_PAGE_SIZE = 20

/** The run still occupies its workers and can change. */
export function isActive(status: RunStatus): boolean {
  return status === 'QUEUED' || status === 'RUNNING'
}

function fail(response: Response, error: unknown, fallback: string): never {
  throw new ApiError(response.status, isProblem(error) ? error : undefined, fallback)
}

/** No retry for answers that will not change (404, 403); one retry for server or network trouble. */
function retryOnce(failureCount: number, error: Error): boolean {
  return failureCount < 1 && !(error instanceof ApiError && error.status < 500)
}

/** One page of the run list, newest first; refreshes while a listed run is active. */
export function useRuns(status: RunStatus | undefined, page: number) {
  return useQuery({
    queryKey: [...RUNS_KEY, 'list', status ?? 'ALL', page],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/runs', {
        params: { query: { status, page, size: RUNS_PAGE_SIZE } },
      })
      if (!data) fail(response, error, `Could not load the runs (HTTP ${response.status}).`)
      return data
    },
    placeholderData: keepPreviousData,
    refetchInterval: (query) =>
      query.state.data?.items.some((run) => isActive(run.status)) ? RUNS_REFRESH_MS : false,
    retry: retryOnce,
  })
}

/** One run with its segments; refreshes while it is active. */
export function useRun(id: number) {
  return useQuery({
    queryKey: [...RUNS_KEY, id],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/runs/{id}', { params: { path: { id } } })
      if (!data) fail(response, error, `Could not load the run (HTTP ${response.status}).`)
      return data
    },
    refetchInterval: (query) => (query.state.data && isActive(query.state.data.run.status) ? RUNS_REFRESH_MS : false),
    retry: retryOnce,
  })
}

export function useStartRun() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (request: StartRunRequest): Promise<RunStarted> => {
      const { data, error, response } = await api.POST('/api/v1/runs', { body: request })
      if (!data) fail(response, error, `Could not start the run (HTTP ${response.status}).`)
      return data
    },
    onSuccess: () => queryClient.invalidateQueries({ queryKey: RUNS_KEY }),
  })
}
