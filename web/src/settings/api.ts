import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'

export type RunLimits = components['schemas']['LimitsResponse']
export type UpdateLimitsRequest = components['schemas']['UpdateLimitsRequest']

export const LIMITS_KEY = ['settings', 'limits'] as const

/** Bounds the Control Service accepts for the limits (`RunLimits` there). */
export const LIMIT_BOUNDS = {
  maxRps: { min: 1, max: 100_000 },
  maxDurationSec: { min: 10, max: 86_400 },
} as const

function fail(response: Response, error: unknown, fallback: string): never {
  throw new ApiError(response.status, isProblem(error) ? error : undefined, fallback)
}

/** The run limits (US-22); every signed-in user may read them. */
export function useLimits() {
  return useQuery({
    queryKey: LIMITS_KEY,
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/settings/limits')
      if (!data) fail(response, error, `Could not load the run limits (HTTP ${response.status}).`)
      return data
    },
    retry: false,
  })
}

/** An admin changes the limits; the answer replaces the cached limits. */
export function useUpdateLimits() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (request: UpdateLimitsRequest): Promise<RunLimits> => {
      const { data, error, response } = await api.PUT('/api/v1/settings/limits', { body: request })
      if (!data) fail(response, error, `Could not save the run limits (HTTP ${response.status}).`)
      return data
    },
    onSuccess: (limits) => queryClient.setQueryData(LIMITS_KEY, limits),
  })
}
