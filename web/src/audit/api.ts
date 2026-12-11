import { keepPreviousData, useQuery } from '@tanstack/react-query'
import { api } from '../api/client.ts'
import { ApiError, isProblem } from '../api/problem.ts'
import type { components } from '../api/schema'

export type AuditEntry = components['schemas']['AuditEntry']
export type AuditPage = components['schemas']['AuditPage']
export type ActorKind = AuditEntry['actorKind']

export const AUDIT_KEY = ['audit'] as const

export const AUDIT_PAGE_SIZE = 50

/** Filters of the audit page; every one is optional. Dates are local calendar days, `YYYY-MM-DD`. */
export interface AuditFilter {
  action?: string
  actor?: string
  fromDay?: string
  toDay?: string
}

/**
 * Readable names of the actions the platform writes; an unknown action is shown as it is.
 * `labels.test.ts` fails when the Control Service writes an action that is missing here.
 */
export const ACTION_LABEL: Record<string, string> = {
  'audit.purged': 'Old entries deleted',
  'auth.sign_in_failed': 'Sign-in failed',
  'baseline.set': 'Baseline set',
  'egress.violation': 'Script called another host',
  'limits.changed': 'Limits changed',
  'rule.created': 'Rule added',
  'rule.deleted': 'Rule deleted',
  'rule.updated': 'Rule changed',
  'run.cancelled': 'Run cancelled',
  'run.failed': 'Run failed',
  'run.reassigned': 'Worker replaced',
  'run.refused': 'Run refused',
  'run.started': 'Run started',
  'target.created': 'Target added',
  'target.deleted': 'Target deleted',
  'target.verification_failed': 'Target not verified',
  'target.verified': 'Target verified',
  'token.created': 'API token created',
  'token.revoked': 'API token revoked',
  'user.created': 'User created',
  'user.role_changed': 'Role changed',
}

export function actionLabel(action: string): string {
  return ACTION_LABEL[action] ?? action
}

/** Refusals, failures and a script that called another host (T-06) stand out; everything else is neutral. */
export function isWarning(action: string): boolean {
  return (
    action.endsWith('.refused') ||
    action.endsWith('_failed') ||
    action.endsWith('.failed') ||
    action === 'egress.violation'
  )
}

/** The start of a local day as an instant: `2026-12-01` → midnight of 1 Dec where the user is. */
export function startOfDay(day: string): string | undefined {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day)
  if (!match) return undefined
  return new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3])).toISOString()
}

/** The end of a local day as an exclusive instant: `2026-12-03` → midnight starting 4 Dec. */
export function endOfDay(day: string): string | undefined {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day)
  if (!match) return undefined
  return new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3]) + 1).toISOString()
}

function fail(response: Response, error: unknown, fallback: string): never {
  throw new ApiError(response.status, isProblem(error) ? error : undefined, fallback)
}

/** One page of the audit log, newest first (admins only). */
export function useAuditLog(filter: AuditFilter, page: number) {
  return useQuery({
    queryKey: [...AUDIT_KEY, 'list', filter, page],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/admin/audit', {
        params: {
          query: {
            action: filter.action || undefined,
            actor: filter.actor || undefined,
            from: filter.fromDay ? startOfDay(filter.fromDay) : undefined,
            to: filter.toDay ? endOfDay(filter.toDay) : undefined,
            page,
            size: AUDIT_PAGE_SIZE,
          },
        },
      })
      if (!data) fail(response, error, `Could not load the audit log (HTTP ${response.status}).`)
      return data
    },
    placeholderData: keepPreviousData,
    retry: false,
  })
}

/** Every action that has entries, for the filter. */
export function useAuditActions() {
  return useQuery({
    queryKey: [...AUDIT_KEY, 'actions'],
    queryFn: async () => {
      const { data, error, response } = await api.GET('/api/v1/admin/audit/actions')
      if (!data) fail(response, error, `Could not load the actions (HTTP ${response.status}).`)
      return data
    },
    retry: false,
  })
}
