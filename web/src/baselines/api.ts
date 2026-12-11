import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'
import { RULES_KEY } from '../rules/api.ts'
import { RUNS_KEY, type MetricsSummary, type RunDetails, type RunSummary } from '../runs/api.ts'

export type Baseline = components['schemas']['Baseline']

export const BASELINES_KEY = ['baselines'] as const

function fail(response: Response, error: unknown, fallback: string): never {
  throw new ApiError(response.status, isProblem(error) ? error : undefined, fallback)
}

/**
 * A run may become its scenario's baseline (US-11): COMPLETED, with final results that are complete. The
 * Control Service checks the same and refuses anything else with 409.
 */
export function canBeBaseline(run: RunSummary, summary: MetricsSummary | null | undefined): boolean {
  return run.status === 'COMPLETED' && summary != null && summary.done && !summary.partial
}

/** The scenario's baselines: the active one first, then the ones it replaced, newest first. */
export function useBaselines(scenarioId: number) {
  return useQuery({
    queryKey: [...BASELINES_KEY, scenarioId],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/scenarios/{id}/baselines', {
        params: { path: { id: scenarioId } },
      })
      if (!data) fail(response, error, `Could not load the baselines (HTTP ${response.status}).`)
      return data
    },
    retry: (failureCount, error) => failureCount < 1 && !(error instanceof ApiError && error.status < 500),
  })
}

/**
 * Makes the run its scenario's baseline. The answer is shown on the run at once; the run list, the other
 * runs, the scenario's history and its rules (a first baseline may bring the default rules, US-12) are read again.
 */
export function useSetBaseline(run: RunSummary) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (): Promise<Baseline> => {
      const { data, error, response } = await api.POST('/api/v1/runs/{id}/baseline', {
        params: { path: { id: run.id } },
      })
      if (!data) fail(response, error, `Could not set the baseline (HTTP ${response.status}).`)
      return data
    },
    onSuccess: (baseline) => {
      queryClient.setQueryData<RunDetails>([...RUNS_KEY, run.id], (old) =>
        old ? { ...old, run: { ...old.run, baseline: true }, baseline } : old,
      )
    },
    onSettled: () =>
      Promise.all([
        queryClient.invalidateQueries({ queryKey: RUNS_KEY }),
        queryClient.invalidateQueries({ queryKey: [...BASELINES_KEY, run.scenarioId] }),
        queryClient.invalidateQueries({ queryKey: [...RULES_KEY, run.scenarioId] }),
      ]),
  })
}
