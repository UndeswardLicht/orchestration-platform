import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'

export type Rule = components['schemas']['Rule']
export type RuleRequest = components['schemas']['RuleRequest']
export type RuleMetric = Rule['metric']
export type RuleOperator = Rule['operator']
export type ToleranceType = Rule['toleranceType']

export const RULES_KEY = ['rules'] as const

function fail(response: Response, error: unknown, fallback: string): never {
  throw new ApiError(response.status, isProblem(error) ? error : undefined, fallback)
}

/** The scenario's threshold rules (US-12), oldest first. */
export function useRules(scenarioId: number) {
  return useQuery({
    queryKey: [...RULES_KEY, scenarioId],
    queryFn: async (): Promise<Rule[]> => {
      const { data, error, response } = await api.GET('/api/v1/scenarios/{id}/rules', {
        params: { path: { id: scenarioId } },
      })
      if (!data) fail(response, error, `Could not load the rules (HTTP ${response.status}).`)
      return data
    },
    retry: (failureCount, error) => failureCount < 1 && !(error instanceof ApiError && error.status < 500),
  })
}

/**
 * Adds a rule (`ruleId` undefined) or changes one. A 400 names the wrong fields (`problem.errors`), a 409 says
 * that the scenario already has a rule for this metric and direction; the form shows both.
 */
export function useSaveRule(scenarioId: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async ({ ruleId, body }: { ruleId?: number; body: RuleRequest }): Promise<Rule> => {
      const { data, error, response } =
        ruleId === undefined
          ? await api.POST('/api/v1/scenarios/{id}/rules', { params: { path: { id: scenarioId } }, body })
          : await api.PUT('/api/v1/scenarios/{id}/rules/{ruleId}', {
              params: { path: { id: scenarioId, ruleId } },
              body,
            })
      if (!data) fail(response, error, `Could not save the rule (HTTP ${response.status}).`)
      return data
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: [...RULES_KEY, scenarioId] }),
  })
}

/** Deletes a rule. The last rule of a scenario with a baseline is refused with 409 and the reason. */
export function useDeleteRule(scenarioId: number) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (ruleId: number): Promise<void> => {
      const { error, response } = await api.DELETE('/api/v1/scenarios/{id}/rules/{ruleId}', {
        params: { path: { id: scenarioId, ruleId } },
      })
      if (!response.ok) fail(response, error, `Could not delete the rule (HTTP ${response.status}).`)
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: [...RULES_KEY, scenarioId] }),
  })
}
