import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'
import { formatMemory } from '../format.ts'

export type RunLimits = components['schemas']['LimitsResponse']
export type UpdateLimitsRequest = components['schemas']['UpdateLimitsRequest']

export const LIMITS_KEY = ['settings', 'limits'] as const

/** Bounds the Control Service accepts for the limits (`RunLimits` there). */
export const LIMIT_BOUNDS = {
  maxRps: { min: 1, max: 100_000 },
  maxDurationSec: { min: 10, max: 86_400 },
  k6Cpus: { min: 0.1, max: 16 },
  k6MemoryMb: { min: 128, max: 65_536 },
  warmupSec: { min: 0, max: 600 },
} as const

/** What each k6 container gets (US-08): "1 CPU and 512 MB", "2.5 CPUs and 1.5 GB". */
export function describeK6Resources(cpus: number, memoryMb: number): string {
  return `${cpus} ${cpus === 1 ? 'CPU' : 'CPUs'} and ${formatMemory(memoryMb)}`
}

/** Whether a worker's host can give k6 these resources; the Control Service only books workers that can. */
export function fitsK6(
  worker: { cpus: number; memMb: number },
  limits: Pick<RunLimits, 'k6Cpus' | 'k6MemoryMb'>,
): boolean {
  return worker.cpus >= limits.k6Cpus && worker.memMb >= limits.k6MemoryMb
}

function fail(response: Response, error: unknown, fallback: string): never {
  throw new ApiError(response.status, isProblem(error) ? error : undefined, fallback)
}

/** The run limits (US-22) and k6 container resources (US-08); every signed-in user may read them. */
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
