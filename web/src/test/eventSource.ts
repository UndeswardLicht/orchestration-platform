import { act, waitFor } from '@testing-library/react'

type Listener = (event: MessageEvent<string>) => void

/**
 * A stand-in for the browser's EventSource (US-09), which jsdom lacks. A new stream stays `connecting`
 * until a test opens it, so pages that do not care about live data behave as while the stream opens.
 * Tests drive a stream with {@link FakeEventSource.open}, {@link FakeEventSource.emit} and
 * {@link FakeEventSource.fail}; {@link stream} finds the newest one for a URL.
 */
export class FakeEventSource {
  static readonly CONNECTING = 0
  static readonly OPEN = 1
  static readonly CLOSED = 2
  static instances: FakeEventSource[] = []

  readonly CONNECTING = 0
  readonly OPEN = 1
  readonly CLOSED = 2
  readyState = FakeEventSource.CONNECTING
  onopen: ((event: Event) => void) | null = null
  onerror: ((event: Event) => void) | null = null
  onmessage: Listener | null = null
  readonly withCredentials = false
  private readonly listeners = new Map<string, Set<Listener>>()

  readonly url: string

  constructor(url: string) {
    this.url = url
    FakeEventSource.instances.push(this)
  }

  addEventListener(name: string, listener: Listener) {
    const set = this.listeners.get(name) ?? new Set()
    set.add(listener)
    this.listeners.set(name, set)
  }

  removeEventListener(name: string, listener: Listener) {
    this.listeners.get(name)?.delete(listener)
  }

  close() {
    this.readyState = FakeEventSource.CLOSED
  }

  get closed(): boolean {
    return this.readyState === FakeEventSource.CLOSED
  }

  /** The server accepted the stream. */
  open() {
    act(() => {
      this.readyState = FakeEventSource.OPEN
      this.onopen?.(new Event('open'))
    })
  }

  /** The server pushed an event with JSON data. */
  emit(name: string, data: unknown, id?: string) {
    this.emitRaw(name, JSON.stringify(data), id)
  }

  /** The server pushed an event with this exact text as data. */
  emitRaw(name: string, data: string, id?: string) {
    act(() => {
      const event = new MessageEvent(name, { data, lastEventId: id ?? '' })
      for (const listener of this.listeners.get(name) ?? []) listener(event)
    })
  }

  /** The connection broke: the browser reconnects by itself, or gives up (an error answer, no server). */
  fail({ giveUp }: { giveUp: boolean }) {
    act(() => {
      this.readyState = giveUp ? FakeEventSource.CLOSED : FakeEventSource.CONNECTING
      this.onerror?.(new Event('error'))
    })
  }
}

/** The newest stream opened for `url`. */
export function stream(url: string): FakeEventSource | undefined {
  return FakeEventSource.instances.filter((source) => source.url === url).at(-1)
}

/** Waits until the page opened a stream for `url` and returns it. */
export function openedStream(url: string): Promise<FakeEventSource> {
  return waitFor(() => {
    const source = stream(url)
    if (!source || source.closed) throw new Error(`No open stream for ${url}`)
    return source
  })
}

export function installEventSource() {
  globalThis.EventSource = FakeEventSource as unknown as typeof EventSource
}

export function resetEventSources() {
  for (const source of FakeEventSource.instances) source.close()
  FakeEventSource.instances = []
}
