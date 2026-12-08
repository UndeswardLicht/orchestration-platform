import { notifications, type NotificationData } from '@mantine/notifications'
import { MutationCache, QueryCache, QueryClient } from '@tanstack/react-query'
import { logger, type LogLevel } from '../logging/logger.ts'
import { ApiError } from './problem.ts'

/**
 * The app's global error handler for API calls. Every failed query and mutation passes through the
 * QueryClient's caches (`createQueryClient`), so this is the one place that logs failures and decides
 * which ones get a toast:
 *
 * | Answer | Kind | Toast | Shown where |
 * |---|---|---|---|
 * | 401 | session | no | `RequireAuth` sends the user to the login page with the reason |
 * | 403 | forbidden | yes | everywhere: the role does not allow the action |
 * | 404 | not-found | no | the page shows "not found" in place of the item |
 * | other 4xx | invalid | no | the form shows the server's message next to the fields |
 * | 5xx | server | yes | everywhere, with the correlation ID to report |
 * | no answer | network | yes | everywhere |
 * | anything else | unexpected | yes | a bug in the app; the full error goes to the console |
 *
 * Pages still show their own inline message for the failures that get a toast, so the toast does not
 * repeat the server's text: it says what kind of trouble it is and what to do.
 */
export type FailureKind = 'session' | 'forbidden' | 'not-found' | 'invalid' | 'server' | 'network' | 'unexpected'

/** Set `meta: { globalErrors: false }` on a query or mutation whose page shows every failure itself. */
export interface ErrorMeta extends Record<string, unknown> {
  globalErrors?: boolean
}

declare module '@tanstack/react-query' {
  interface Register {
    queryMeta: ErrorMeta
    mutationMeta: ErrorMeta
  }
}

/** What browsers throw when a request gets no answer (Chrome, Firefox, Safari). */
const NO_ANSWER = /failed to fetch|networkerror|load failed|network request failed/i

/** Answers of the reverse proxy (Caddy) when the Control Service is down or restarting. */
const UNAVAILABLE = new Set([502, 503, 504])

export function classifyFailure(error: unknown): FailureKind {
  if (error instanceof ApiError) {
    if (error.status === 401) return 'session'
    if (error.status === 403) return 'forbidden'
    if (error.status === 404) return 'not-found'
    if (error.status >= 500) return 'server'
    return 'invalid'
  }
  if (error instanceof TypeError && NO_ANSWER.test(error.message)) return 'network'
  return 'unexpected'
}

const LOG_LEVEL: Record<FailureKind, LogLevel> = {
  session: 'info',
  forbidden: 'warn',
  'not-found': 'warn',
  invalid: 'warn',
  server: 'error',
  network: 'error',
  unexpected: 'error',
}

function serverMessage(error: unknown): string {
  if (error instanceof ApiError && UNAVAILABLE.has(error.status)) {
    return 'The Control Service is not available right now. Try again in a minute.'
  }
  const reference = error instanceof ApiError ? error.correlationId : undefined
  const advice = 'The Control Service could not finish this request. Try again'
  return reference === undefined ? `${advice}.` : `${advice}; if it keeps failing, report this reference: ${reference}`
}

/** The toast for a failure, or `undefined` when the page alone shows it. */
export function failureToast(error: unknown): NotificationData | undefined {
  switch (classifyFailure(error)) {
    case 'forbidden':
      return {
        title: 'Not allowed',
        message: 'Your role does not allow this. Ask an administrator if you need it.',
        color: 'orange',
        autoClose: 6000,
      }
    case 'server':
      return { title: 'Server error', message: serverMessage(error), color: 'red', autoClose: 10_000 }
    case 'network':
      return {
        title: 'No connection',
        message: 'The Control Service did not answer. Check your connection; the page tries again by itself.',
        color: 'red',
        autoClose: 10_000,
      }
    case 'unexpected':
      return {
        title: 'Something went wrong',
        message: 'The app ran into an error. Reload the page; if it happens again, report what you did.',
        color: 'red',
        autoClose: 10_000,
      }
    default:
      return undefined
  }
}

/**
 * Logs a failed API call and shows its toast. One toast per kind at a time: Mantine ignores a toast
 * whose ID is already shown, so a list refreshing every 2 s against a stopped server does not stack them.
 */
export function reportFailure(error: unknown, source: 'query' | 'mutation', key?: unknown, meta?: ErrorMeta) {
  const kind = classifyFailure(error)
  const context = {
    source,
    key,
    kind,
    status: error instanceof ApiError ? error.status : undefined,
    correlationId: error instanceof ApiError ? error.correlationId : undefined,
    message: error instanceof Error ? error.message : String(error),
    // The stack of a bug; an API answer has nothing more to show
    error: kind === 'unexpected' ? error : undefined,
  }
  logger[LOG_LEVEL[kind]]('API call failed', context)
  if (meta?.globalErrors === false) return
  const toast = failureToast(error)
  if (toast) notifications.show({ id: `failure-${kind}`, ...toast })
}

/** The app's QueryClient: global error handling, one retry, no refetch on window focus. */
export function createQueryClient(): QueryClient {
  return new QueryClient({
    queryCache: new QueryCache({
      onError: (error, query) => reportFailure(error, 'query', query.queryKey, query.meta),
    }),
    mutationCache: new MutationCache({
      onError: (error, _variables, _context, mutation) =>
        reportFailure(error, 'mutation', mutation.options.mutationKey, mutation.meta),
    }),
    defaultOptions: { queries: { retry: 1, refetchOnWindowFocus: false } },
  })
}
