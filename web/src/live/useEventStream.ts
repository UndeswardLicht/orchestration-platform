import { useCallback, useEffect, useRef, useState } from 'react'

/**
 * Where a live stream stands:
 * - `connecting`: opening, nothing received yet;
 * - `live`: open, events arrive as the server pushes them;
 * - `reconnecting`: the connection broke and the browser is opening it again (it resumes with `Last-Event-ID`);
 * - `unavailable`: the server refused the stream or the browser gave up; reopened after a pause;
 * - `closed`: not needed (the data is final) or not wanted.
 */
export type StreamState = 'connecting' | 'live' | 'reconnecting' | 'unavailable' | 'closed'

/** Pauses before reopening a stream the browser gave up on: 2, 4, 8, then every 15 s. */
export const RETRY_DELAYS_MS = [2000, 4000, 8000, 15000]

export type StreamHandlers = Record<string, (data: unknown) => void>

/** Whether the page can trust the stream for fresh data (no reading needed). */
export function isStreaming(state: StreamState): boolean {
  return state === 'live' || state === 'connecting'
}

/**
 * Opens a server-sent-event stream (US-09) while `enabled` and calls the handler of each event name with
 * its parsed JSON data. The session cookie authenticates, as for every other call. The browser reconnects
 * by itself after a broken connection; if it gives up (an error answer, the server is down), the stream is
 * reopened after {@link RETRY_DELAYS_MS}. `close` ends it for good, for example when the server sent the
 * last event.
 */
export function useEventStream(url: string, enabled: boolean, handlers: StreamHandlers) {
  // The state belongs to the URL it was reached on: another URL starts at `connecting`, without a reset in the effect
  const [status, setStatus] = useState<{ url: string; state: StreamState }>({ url, state: 'connecting' })
  const [attempt, setAttempt] = useState(0)
  const [lastEventAt, setLastEventAt] = useState<number | null>(null)
  const handlersRef = useRef(handlers)
  const sourceRef = useRef<EventSource | null>(null)
  const closedRef = useRef(false)
  // Times in a row the browser gave up; picks the pause before the next try
  const failuresRef = useRef(0)

  useEffect(() => {
    handlersRef.current = handlers
  })

  const close = useCallback(() => {
    closedRef.current = true
    sourceRef.current?.close()
    sourceRef.current = null
    setStatus({ url, state: 'closed' })
  }, [url])

  // Every event name the handlers know, as a stable key, so a new handler object does not reopen the stream
  const names = Object.keys(handlers).sort().join(',')

  useEffect(() => {
    if (!enabled || !supported()) return
    closedRef.current = false
    const setState = (state: StreamState) => setStatus({ url, state })
    const source = new EventSource(url)
    sourceRef.current = source
    let retry: ReturnType<typeof setTimeout> | undefined

    source.onopen = () => {
      failuresRef.current = 0
      setState('live')
    }
    source.onerror = () => {
      if (closedRef.current) return
      if (source.readyState === EventSource.CLOSED) {
        // The browser gave up (an error answer such as 401, 404 or 503, or no server): try again later
        setState('unavailable')
        const delay = RETRY_DELAYS_MS[Math.min(failuresRef.current, RETRY_DELAYS_MS.length - 1)]
        failuresRef.current += 1
        retry = setTimeout(() => setAttempt((n) => n + 1), delay)
      } else {
        setState('reconnecting')
      }
    }
    for (const name of names.split(',').filter(Boolean)) {
      source.addEventListener(name, (event) => {
        setState('live')
        setLastEventAt(Date.now())
        let data: unknown
        try {
          data = JSON.parse((event as MessageEvent<string>).data)
        } catch {
          return
        }
        handlersRef.current[name]?.(data)
      })
    }

    return () => {
      clearTimeout(retry)
      source.close()
      if (sourceRef.current === source) sourceRef.current = null
    }
    // `attempt` reopens the stream after the browser gave up
  }, [url, enabled, names, attempt])

  // Derived rather than set in the effect: a disabled stream is closed, and a browser without EventSource never streams
  const state = status.url === url ? status.state : 'connecting'
  const shown: StreamState = !enabled ? 'closed' : supported() ? state : 'unavailable'
  return { state: shown, lastEventAt, close }
}

function supported(): boolean {
  return typeof EventSource !== 'undefined'
}
