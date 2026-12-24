import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'
import { endOfDay, startOfDay } from '../format.ts'

export type RunSummary = components['schemas']['RunSummary']
export type RunDetails = components['schemas']['RunDetails']
export type RunSegment = components['schemas']['RunSegment']
export type RunPage = components['schemas']['RunPage']
export type RunStatus = RunSummary['status']
export type SegmentStatus = RunSegment['status']
export type SegmentLoad = RunSegment['load']
export type ReportedMetrics = RunSegment['metrics']
export type SegmentAttempt = RunSegment['previousAttempts'][number]
export type MetricsSummary = NonNullable<RunDetails['summary']>
export type ClusterSecond = components['schemas']['ClusterSecond']
export type LoadProfile = components['schemas']['LoadProfile']
export type StartRunRequest = components['schemas']['StartRunRequest']
export type RunStarted = components['schemas']['RunStarted']

export const RUN_STATUSES: RunStatus[] = ['QUEUED', 'RUNNING', 'CANCELLING', 'COMPLETED', 'FAILED', 'CANCELLED']

export const RUNS_KEY = ['runs'] as const

/** Every page of every run list, whatever its filters. */
export const RUN_LISTS_KEY = [...RUNS_KEY, 'list'] as const

/** Which runs a list shows (US-18); every part is optional. Dates are local calendar days, `YYYY-MM-DD`. */
export interface RunListFilter {
  /** Only this scenario's runs, of any version: its history. */
  scenarioId?: number
  status?: RunStatus
  verdict?: NonNullable<RunSummary['verdict']>
  fromDay?: string
  toDay?: string
}

/**
 * Workers report every 2 s, so an active run is asked for as often (QUEUED → RUNNING shows within 2 s). The
 * run page reads this often only while its live stream (US-09) is unavailable.
 */
export const RUNS_REFRESH_MS = 2000

export const RUNS_PAGE_SIZE = 20

/** The run still occupies its workers and can change (a CANCELLING run until every worker stopped k6). */
export function isActive(status: RunStatus): boolean {
  return status === 'QUEUED' || status === 'RUNNING' || status === 'CANCELLING'
}

/** Cancel may be pressed (US-04): the run has not ended and is not being cancelled already. */
export function canBeCancelled(status: RunStatus): boolean {
  return status === 'QUEUED' || status === 'RUNNING'
}

function fail(response: Response, error: unknown, fallback: string): never {
  throw new ApiError(response.status, isProblem(error) ? error : undefined, fallback)
}

/** No retry for answers that will not change (404, 403); one retry for server or network trouble. */
function retryOnce(failureCount: number, error: Error): boolean {
  return failureCount < 1 && !(error instanceof ApiError && error.status < 500)
}

/**
 * One page of the run list, newest first. {@link useLiveRunLists} reads it again when a run starts, changes or
 * ends; `live` says whether it can. Otherwise the list reads itself while a listed run is active. In both cases it does
 * while an ended run waits for its verdict (US-13), so that the list shows it without a reload.
 */
export function useRuns(filter: RunListFilter, page: number, { live, enabled }: { live: boolean; enabled: boolean }) {
  return useQuery({
    queryKey: [...RUN_LISTS_KEY, filter, page],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/runs', {
        params: {
          query: {
            scenarioId: filter.scenarioId,
            status: filter.status,
            verdict: filter.verdict,
            from: filter.fromDay ? startOfDay(filter.fromDay) : undefined,
            to: filter.toDay ? endOfDay(filter.toDay) : undefined,
            page,
            size: RUNS_PAGE_SIZE,
          },
        },
      })
      if (!data) fail(response, error, `Could not load the runs (HTTP ${response.status}).`)
      return data
    },
    enabled,
    placeholderData: keepPreviousData,
    refetchInterval: (query) =>
      query.state.data?.items.some((run) => (isActive(run.status) ? !live : run.verdict === 'PENDING'))
        ? RUNS_REFRESH_MS
        : false,
    retry: retryOnce,
  })
}

/**
 * Whether a run's page should keep asking: while the run is active, and after its end until its summary
 * is final and its verdict stored. The summary and the last seconds are stored about a second after the run
 * ends (US-10), and the verdict a moment after that (US-13), so the answer that shows the end has neither yet.
 * A run that ended before verdicts existed has none (`null`) and is not asked for again.
 */
export function stillChanging(details: Pick<RunDetails, 'run' | 'summary'> | undefined): boolean {
  if (!details) return false
  return (
    isActive(details.run.status) ||
    (details.summary != null && !details.summary.done) ||
    details.run.verdict === 'PENDING'
  )
}

/**
 * One run with its segments. While it may change and `poll` is set (its live stream is unavailable), it is
 * read again every {@link RUNS_REFRESH_MS}; otherwise the stream keeps it up to date ({@link useRunLive}).
 */
export function useRun(id: number, poll = true) {
  return useQuery({
    queryKey: [...RUNS_KEY, id],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/runs/{id}', { params: { path: { id } } })
      if (!data) fail(response, error, `Could not load the run (HTTP ${response.status}).`)
      return data
    },
    refetchInterval: (query) => (poll && stillChanging(query.state.data) ? RUNS_REFRESH_MS : false),
    retry: retryOnce,
  })
}

/**
 * The run's cluster seconds (US-10), oldest first; read once, then extended by the live stream, or read
 * again along with the run while the stream is unavailable (`poll`). Not asked for while the run is QUEUED:
 * it has no seconds yet.
 */
export function useRunSeconds(id: number, details: Pick<RunDetails, 'run' | 'summary'> | undefined, poll = true) {
  const status = details?.run.status
  return useQuery({
    queryKey: [...RUNS_KEY, id, 'seconds'],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/runs/{id}/metrics', { params: { path: { id } } })
      if (!data) fail(response, error, `Could not load the run's seconds (HTTP ${response.status}).`)
      return data
    },
    enabled: status !== undefined && status !== 'QUEUED',
    refetchInterval: poll && stillChanging(details) ? RUNS_REFRESH_MS : false,
    retry: retryOnce,
  })
}

/**
 * Cancels the run (US-04). The answer is the run as CANCELLING; it is shown at once, and the run keeps
 * refreshing until every worker has stopped k6. After a refusal (the run ended meanwhile) the run is read
 * again, so the page shows why.
 */
export function useCancelRun(id: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (): Promise<RunSummary> => {
      const { data, error, response } = await api.POST('/api/v1/runs/{id}/cancel', { params: { path: { id } } })
      if (!data) fail(response, error, `Could not cancel the run (HTTP ${response.status}).`)
      return data
    },
    onSuccess: (run) => {
      queryClient.setQueryData<RunDetails>([...RUNS_KEY, id], (old) => (old ? { ...old, run } : old))
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: RUNS_KEY }),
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
