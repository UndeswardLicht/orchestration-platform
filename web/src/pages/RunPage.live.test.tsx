import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { RunDetails } from '../runs/api.ts'
import type { LiveSecond } from '../runs/live.ts'
import { FakeEventSource, openedStream, stream } from '../test/eventSource.ts'
import { DEVELOPER, json, signedInAs } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { RUN, RUN_DETAILS, SECONDS } from '../test/runs.ts'

const STREAM = '/api/v1/runs/481/stream'

/** The second after the last of SECONDS, as the server pushes it (US-09). */
const LIVE_SECOND: LiveSecond = {
  metrics: {
    second: '2026-11-30T10:01:12Z',
    workers: 2,
    requests: 410,
    failed: 1,
    vus: 200,
    p50: 40,
    p95: 80.5,
    p99: 310,
    mean: 48,
  },
  segments: [
    { index: 0, requests: 205, failed: 1 },
    { index: 1, requests: 205, failed: 0 },
  ],
  workerReportedAt: '2026-11-30T10:01:13.150Z',
  closedAt: '2026-11-30T10:01:13.900Z',
  emittedAt: '2026-11-30T10:01:13.950Z',
  last10s: { seconds: 10, requests: 4012, failed: 4, rps: 401.2, errorRate: 0.001, p95: 79.3 },
}

const FINISHED: RunDetails = {
  ...RUN_DETAILS,
  // Its summary is final and its verdict stored (US-13)
  run: { ...RUN, status: 'COMPLETED', finishedAt: '2026-11-30T10:02:03Z', verdict: 'PASS' },
  summary: { ...RUN_DETAILS.summary!, done: true },
}

function routes() {
  return signedInAs(DEVELOPER, {
    'GET /api/v1/runs/481': () => json(200, RUN_DETAILS),
    'GET /api/v1/runs/481/metrics': () => json(200, SECONDS),
  })
}

/** The page itself: the navigation has a "Live" link too. */
const page = () => within(screen.getByRole('main'))

const tile = (label: string) => screen.getByTestId(`live-${label}`)

describe('RunPage live (US-09)', () => {
  it('shows each second the server pushes, without reloading the page', async () => {
    const api = routes()
    renderRoute('/runs/481')
    const source = await openedStream(STREAM)
    expect(await screen.findByText('Connecting…')).toBeInTheDocument()

    source.open()
    expect(await page().findByText('Live')).toBeInTheDocument()
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()

    source.emit('second', LIVE_SECOND, '1764496872')
    const now = await screen.findByRole('region', { name: 'Now' })
    expect(tile('Requests/s')).toHaveTextContent('401.2')
    // p95 of the window's merged digests, as the server computed it
    expect(tile('p95')).toHaveTextContent('79.3 ms')
    expect(tile('Error rate')).toHaveTextContent('0.1 %')
    expect(tile('VUs')).toHaveTextContent('200')
    expect(within(now).getByText('2 of 2 workers reported')).toBeInTheDocument()
    expect(within(now).getByText(/sent 0\.8 s after the first worker reported it/)).toBeInTheDocument()
    // The new second went into the charts and the table: 70 read + 1 pushed
    await waitFor(() =>
      expect(screen.getByRole('img', { name: /^Response times per second: .* over 71 seconds/ })).toBeInTheDocument(),
    )
    // Nothing was read again: the stream brought the data
    expect(api.callsTo('GET /api/v1/runs/481')).toHaveLength(1)
    expect(api.callsTo('GET /api/v1/runs/481/metrics')).toHaveLength(1)
  })

  it('replaces a second that was written again with a late report', async () => {
    routes()
    renderRoute('/runs/481')
    const source = await openedStream(STREAM)
    source.open()
    source.emit('second', LIVE_SECOND, '1764496872')
    await screen.findByRole('region', { name: 'Now' })

    source.emit('second-updated', {
      ...LIVE_SECOND,
      metrics: { ...LIVE_SECOND.metrics, requests: 450 },
      last10s: { ...LIVE_SECOND.last10s!, rps: 405.2 },
    })
    await waitFor(() => expect(tile('Requests/s')).toHaveTextContent('405.2'))
    // Still 71 seconds: the second was replaced, not added
    expect(screen.getByRole('img', { name: /^Response times per second: .* over 71 seconds/ })).toBeInTheDocument()
  })

  it('shows a new status as soon as the server sends it', async () => {
    routes()
    renderRoute('/runs/481')
    const source = await openedStream(STREAM)
    source.open()
    await page().findByText('Live')

    source.emit('status', { ...RUN_DETAILS, run: { ...RUN, status: 'CANCELLING' } })
    expect((await screen.findAllByText('CANCELLING')).length).toBeGreaterThan(0)
    expect(source.closed).toBe(false)
  })

  it('shows the final results with the summary and ends the stream', async () => {
    routes()
    renderRoute('/runs/481')
    const source = await openedStream(STREAM)
    source.open()
    await screen.findByText('So far')

    source.emit('summary', FINISHED)
    expect((await screen.findAllByText('COMPLETED')).length).toBeGreaterThan(0)
    await waitFor(() => expect(screen.queryByText('So far')).not.toBeInTheDocument())
    expect(source.closed).toBe(true)
    expect(page().queryByText('Live')).not.toBeInTheDocument()
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('says that live data is unavailable when the server refuses the stream, and reads the run meanwhile', async () => {
    const api = routes()
    renderRoute('/runs/481')
    const source = await openedStream(STREAM)

    source.fail({ giveUp: true })
    const alert = await screen.findByRole('alert')
    expect(within(alert).getByText('Live data is unavailable')).toBeInTheDocument()
    expect(within(alert).getByText(/Until then the page reads the run every 2 s/)).toBeInTheDocument()

    // The fallback: the run is read again (every 2 s), and the stream is opened again (after 2 s)
    await waitFor(() => expect(api.callsTo('GET /api/v1/runs/481').length).toBeGreaterThan(1))
    await waitFor(() => expect(FakeEventSource.instances.filter((s) => s.url === STREAM)).toHaveLength(2))

    stream(STREAM)!.open()
    await waitFor(() => expect(screen.queryByRole('alert')).not.toBeInTheDocument())
    expect(page().getByText('Live')).toBeInTheDocument()
  })

  // DEF-18: a restart of the Control Service emptied the page
  it('keeps the run and its seconds on the page when a later read fails', async () => {
    let away = false
    const api = signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => (away ? new Response('Bad gateway', { status: 502 }) : json(200, RUN_DETAILS)),
      'GET /api/v1/runs/481/metrics': () => (away ? new Response('Bad gateway', { status: 502 }) : json(200, SECONDS)),
    })
    renderRoute('/runs/481')
    const source = await openedStream(STREAM)
    expect(await screen.findByRole('img', { name: /^Response times per second/ })).toBeInTheDocument()

    away = true
    source.fail({ giveUp: true })
    // Both tries of the first read have failed once the next read starts
    await waitFor(() => expect(api.callsTo('GET /api/v1/runs/481').length).toBeGreaterThanOrEqual(4), {
      timeout: 9_000,
    })

    expect(screen.getByText('Live data is unavailable')).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Run #481' })).toBeInTheDocument()
    expect(screen.getByRole('img', { name: /^Response times per second/ })).toBeInTheDocument()
    expect(screen.queryByText('Could not load the run')).not.toBeInTheDocument()
    expect(screen.queryByText('Could not load the seconds')).not.toBeInTheDocument()
  }, 12_000)

  // HE-19
  it('says how long the window is in the first seconds of a run', async () => {
    routes()
    renderRoute('/runs/481')
    const source = await openedStream(STREAM)
    source.open()

    source.emit('second', { ...LIVE_SECOND, last10s: { ...LIVE_SECOND.last10s!, seconds: 4 } }, '1764496872')
    const now = await screen.findByRole('region', { name: 'Now' })
    expect(within(now).getByText('last 4 s')).toBeInTheDocument()
    expect(within(now).getByText('last 4 s, all workers merged')).toBeInTheDocument()
    expect(within(now).getByText('4 failed in 4 s')).toBeInTheDocument()
  })

  it('says so while the browser reconnects a broken stream', async () => {
    routes()
    renderRoute('/runs/481')
    const source = await openedStream(STREAM)
    source.open()

    source.fail({ giveUp: false })
    const alert = await screen.findByRole('alert')
    expect(within(alert).getByText(/The connection to the server was lost\. Reconnecting…/)).toBeInTheDocument()
  })

  it('opens no stream for a run that can no longer change', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, FINISHED),
      'GET /api/v1/runs/481/metrics': () => json(200, SECONDS),
    })
    renderRoute('/runs/481')

    expect((await screen.findAllByText('COMPLETED')).length).toBeGreaterThan(0)
    expect(stream(STREAM)).toBeUndefined()
    expect(page().queryByText('Live')).not.toBeInTheDocument()
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })
})
