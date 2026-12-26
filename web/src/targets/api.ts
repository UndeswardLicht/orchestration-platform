import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'
import { RUNS_KEY, type RunSummary } from '../runs/api.ts'

export type TargetView = components['schemas']['TargetView']
export type TargetStatus = TargetView['status']
export type TargetProof = NonNullable<TargetView['proof']>
export type VerificationMethod = NonNullable<TargetView['verifiedBy']>

export const TARGETS_KEY = ['targets'] as const

const ACTIVE_RUNS_REFRESH_MS = 5000

function fail(response: Response, error: unknown, fallback: string): never {
  throw new ApiError(response.status, isProblem(error) ? error : undefined, fallback)
}

/** Every live target, sorted by host (US-21). Every signed-in role may read the list. */
export function useTargets() {
  return useQuery({
    queryKey: TARGETS_KEY,
    queryFn: async (): Promise<TargetView[]> => {
      const { data, error, response } = await api.GET('/api/v1/targets')
      if (!data) fail(response, error, `Could not load the targets (HTTP ${response.status}).`)
      return data
    },
    retry: false,
  })
}

/** Adds a host; the answer carries its token. A host that is already added answers 409 with its target id. */
export function useCreateTarget() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (host: string): Promise<TargetView> => {
      const { data, error, response } = await api.POST('/api/v1/targets', { body: { host } })
      if (!data) fail(response, error, `Could not add the host (HTTP ${response.status}).`)
      return data
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: TARGETS_KEY }),
  })
}

/**
 * Looks for the token now (file over HTTPS, then HTTP, then DNS; or one method only). A check that does not
 * find it is not an error: the answer is the target with status FAILED and the reason in `lastError`.
 */
export function useVerifyTarget() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async ({ id, method }: { id: number; method?: VerificationMethod }): Promise<TargetView> => {
      const { data, error, response } = await api.POST('/api/v1/targets/{id}/verify', {
        params: { path: { id }, query: method ? { method } : {} },
      })
      if (!data) fail(response, error, `Could not check the host (HTTP ${response.status}).`)
      return data
    },
    onSuccess: (target) =>
      queryClient.setQueryData<TargetView[]>(TARGETS_KEY, (old) => old?.map((t) => (t.id === target.id ? target : t))),
    onSettled: () => queryClient.invalidateQueries({ queryKey: TARGETS_KEY }),
  })
}

/**
 * The QUEUED and RUNNING runs against a host, which deleting its target cancels (DEF-14). Read while the
 * confirmation is open, and again every few seconds, because runs start and end meanwhile.
 */
export function useRunsLoading(host: string) {
  return useQuery({
    queryKey: [...RUNS_KEY, 'loading', host],
    queryFn: async (): Promise<RunSummary[]> => {
      const pages = await Promise.all(
        (['RUNNING', 'QUEUED'] as const).map(async (status) => {
          const { data, error, response } = await api.GET('/api/v1/runs', {
            params: { query: { status, page: 0, size: 100 } },
          })
          if (!data) fail(response, error, `Could not load the runs (HTTP ${response.status}).`)
          return data.items
        }),
      )
      return pages.flat().filter((run) => hostOf(run.targetUrl) === host)
    },
    refetchInterval: ACTIVE_RUNS_REFRESH_MS,
    retry: false,
  })
}

/** Removes the target: its active runs are cancelled, ended ones keep their results, new ones are refused. */
export function useDeleteTarget() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (id: number): Promise<void> => {
      const { error, response } = await api.DELETE('/api/v1/targets/{id}', { params: { path: { id } } })
      if (!response.ok) fail(response, error, `Could not delete the target (HTTP ${response.status}).`)
    },
    onSettled: () => {
      void queryClient.invalidateQueries({ queryKey: RUNS_KEY })
      return queryClient.invalidateQueries({ queryKey: TARGETS_KEY })
    },
  })
}

/** The full URLs the platform asks for, in its order: HTTPS on 443 first, then HTTP on 80. */
export function fileUrls(host: string, proof: TargetProof): string[] {
  return [`https://${host}${proof.filePath}`, `http://${host}${proof.filePath}`]
}

/**
 * The host of a target URL, as the Control Service compares it: lower-case, without scheme, port and path.
 * Undefined when the text is not a URL yet.
 */
export function hostOf(url: string): string | undefined {
  try {
    const host = new URL(url.trim()).hostname.toLowerCase()
    return host === '' ? undefined : host
  } catch {
    return undefined
  }
}
