import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'

export type TargetView = components['schemas']['TargetView']
export type TargetStatus = TargetView['status']
export type TargetProof = NonNullable<TargetView['proof']>
export type VerificationMethod = NonNullable<TargetView['verifiedBy']>

export const TARGETS_KEY = ['targets'] as const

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

/** Removes the target; runs that used it keep their history, new runs against the host are refused. */
export function useDeleteTarget() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (id: number): Promise<void> => {
      const { error, response } = await api.DELETE('/api/v1/targets/{id}', { params: { path: { id } } })
      if (!response.ok) fail(response, error, `Could not delete the target (HTTP ${response.status}).`)
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: TARGETS_KEY }),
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
