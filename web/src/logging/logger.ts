/**
 * The web app's logger. Every entry goes to the browser console with the `[ltp]` prefix and a context
 * object (status, correlation ID, query key, ...), so an error a user reports can be matched with the
 * Control Service's log line through its correlation ID. Debug entries are written only in development.
 *
 * There is no server endpoint for browser logs on purpose: the server already logs every failed call
 * with the same correlation ID (backend/logging.md), and a log endpoint open to every browser would be
 * one more thing to protect from abuse.
 */
export type LogLevel = 'debug' | 'info' | 'warn' | 'error'

export type LogContext = Record<string, unknown>

const ORDER: Record<LogLevel, number> = { debug: 0, info: 1, warn: 2, error: 3 }

const PREFIX = '[ltp]'

let minimumLevel: LogLevel = import.meta.env.DEV ? 'debug' : 'info'

/** Entries below this level are dropped; for tests. */
export function setMinimumLevel(level: LogLevel) {
  minimumLevel = level
}

function write(level: LogLevel, message: string, context?: LogContext) {
  if (ORDER[level] < ORDER[minimumLevel]) return
  if (context === undefined) {
    console[level](PREFIX, message)
  } else {
    console[level](PREFIX, message, context)
  }
}

export const logger = {
  debug: (message: string, context?: LogContext) => write('debug', message, context),
  info: (message: string, context?: LogContext) => write('info', message, context),
  warn: (message: string, context?: LogContext) => write('warn', message, context),
  error: (message: string, context?: LogContext) => write('error', message, context),
}

/**
 * Logs errors nobody caught: an exception in an event handler or timer, and a rejected promise nobody
 * waited for. Errors while rendering are caught by the error pages instead (`components/`).
 */
export function installGlobalErrorLogging(target: Window = window): () => void {
  const onError = (event: ErrorEvent) =>
    logger.error('Uncaught error', {
      message: event.message,
      file: event.filename,
      line: event.lineno,
      error: event.error,
    })
  const onRejection = (event: PromiseRejectionEvent) =>
    logger.error('Unhandled promise rejection', { reason: event.reason })
  target.addEventListener('error', onError)
  target.addEventListener('unhandledrejection', onRejection)
  return () => {
    target.removeEventListener('error', onError)
    target.removeEventListener('unhandledrejection', onRejection)
  }
}
