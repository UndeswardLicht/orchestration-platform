import { act, renderHook } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { FakeEventSource, stream } from '../test/eventSource.ts'
import { RETRY_DELAYS_MS, useEventStream } from './useEventStream.ts'

const URL = '/api/v1/runs/481/stream'

describe('useEventStream', () => {
  afterEach(() => {
    vi.useRealTimers()
  })

  it('opens no stream while it is not wanted', () => {
    const { result } = renderHook(() => useEventStream(URL, false, { status: () => {} }))
    expect(result.current.state).toBe('closed')
    expect(stream(URL)).toBeUndefined()
  })

  it('is live once the server accepts it and hands every event its parsed data', () => {
    const status = vi.fn()
    const { result } = renderHook(() => useEventStream(URL, true, { status }))
    expect(result.current.state).toBe('connecting')

    stream(URL)!.open()
    expect(result.current.state).toBe('live')

    stream(URL)!.emit('status', { run: { id: 481 } })
    expect(status).toHaveBeenCalledWith({ run: { id: 481 } })
    expect(result.current.lastEventAt).not.toBeNull()
  })

  it('ignores an event whose data is not JSON', () => {
    const status = vi.fn()
    renderHook(() => useEventStream(URL, true, { status }))
    const source = stream(URL)!
    source.open()
    source.emitRaw('status', 'not json')
    expect(status).not.toHaveBeenCalled()
  })

  it('says it is reconnecting while the browser opens a broken stream again', () => {
    const { result } = renderHook(() => useEventStream(URL, true, { second: () => {} }))
    stream(URL)!.open()

    stream(URL)!.fail({ giveUp: false })
    expect(result.current.state).toBe('reconnecting')

    // The browser reconnected by itself and resumed with Last-Event-ID
    stream(URL)!.open()
    expect(result.current.state).toBe('live')
    expect(FakeEventSource.instances).toHaveLength(1)
  })

  it('is unavailable when the browser gives up, and opens the stream again after a pause', () => {
    vi.useFakeTimers()
    const { result } = renderHook(() => useEventStream(URL, true, { second: () => {} }))

    stream(URL)!.fail({ giveUp: true })
    expect(result.current.state).toBe('unavailable')

    act(() => vi.advanceTimersByTime(RETRY_DELAYS_MS[0]! - 1))
    expect(FakeEventSource.instances).toHaveLength(1)
    act(() => vi.advanceTimersByTime(1))
    expect(FakeEventSource.instances).toHaveLength(2)
    // Still unavailable until the new stream opens
    expect(result.current.state).toBe('unavailable')

    // A second refusal waits longer
    stream(URL)!.fail({ giveUp: true })
    act(() => vi.advanceTimersByTime(RETRY_DELAYS_MS[1]! - 1))
    expect(FakeEventSource.instances).toHaveLength(2)
    act(() => vi.advanceTimersByTime(1))
    expect(FakeEventSource.instances).toHaveLength(3)

    stream(URL)!.open()
    expect(result.current.state).toBe('live')
  })

  it('stays closed once closed, as after the last event', () => {
    const { result } = renderHook(() => useEventStream(URL, true, { summary: () => {} }))
    const source = stream(URL)!
    source.open()

    act(() => result.current.close())
    expect(result.current.state).toBe('closed')
    expect(source.closed).toBe(true)
  })

  it('opens a new stream for another URL and starts it at connecting', () => {
    const { result, rerender } = renderHook(({ url }) => useEventStream(url, true, { status: () => {} }), {
      initialProps: { url: URL },
    })
    stream(URL)!.open()
    expect(result.current.state).toBe('live')

    rerender({ url: '/api/v1/runs/482/stream' })
    expect(result.current.state).toBe('connecting')
    expect(stream(URL)!.closed).toBe(true)
    expect(stream('/api/v1/runs/482/stream')!.closed).toBe(false)
  })
})
