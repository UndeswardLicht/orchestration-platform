import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'

export type TokenView = components['schemas']['TokenView']
export type TokenStatus = TokenView['status']
export type CreatedToken = components['schemas']['CreatedToken']
export type TokenExpiry = NonNullable<components['schemas']['CreateTokenRequest']['expiry']>

export const TOKENS_KEY = ['tokens'] as const

/** The lifetimes the Control Service offers, in the order of the form; 90 days is the default. */
export const EXPIRY_OPTIONS: { value: TokenExpiry; label: string }[] = [
  { value: 'DAYS_30', label: '30 days' },
  { value: 'DAYS_90', label: '90 days' },
  { value: 'DAYS_365', label: '1 year' },
  { value: 'NEVER', label: 'No expiry' },
]

export const DEFAULT_EXPIRY: TokenExpiry = 'DAYS_90'

/** `api_tokens.name` holds at most 100 characters. */
export const MAX_NAME = 100

function fail(response: Response, error: unknown, fallback: string): never {
  throw new ApiError(response.status, isProblem(error) ? error : undefined, fallback)
}

/** Your own API tokens, newest first, revoked and expired ones included (US-24). DEVELOPER and ADMIN only. */
export function useTokens(enabled: boolean) {
  return useQuery({
    queryKey: TOKENS_KEY,
    queryFn: async (): Promise<TokenView[]> => {
      const { data, error, response } = await api.GET('/api/v1/tokens')
      if (!data) fail(response, error, `Could not load your API tokens (HTTP ${response.status}).`)
      return data
    },
    enabled,
    retry: false,
  })
}

/** Creates a token. The answer's `value` is the token itself: shown once, never stored by the server. */
export function useCreateToken() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (body: { name: string; expiry: TokenExpiry }): Promise<CreatedToken> => {
      const { data, error, response } = await api.POST('/api/v1/tokens', { body })
      if (!data) fail(response, error, `Could not create the token (HTTP ${response.status}).`)
      return data
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: TOKENS_KEY }),
  })
}

/** Revokes one of your tokens; the next call with it answers 401. Revoking twice changes nothing. */
export function useRevokeToken() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (id: number): Promise<void> => {
      const { error, response } = await api.DELETE('/api/v1/tokens/{id}', { params: { path: { id } } })
      if (!response.ok) fail(response, error, `Could not revoke the token (HTTP ${response.status}).`)
    },
    onSettled: () => queryClient.invalidateQueries({ queryKey: TOKENS_KEY }),
  })
}
