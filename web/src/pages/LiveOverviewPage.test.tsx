import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { LiveOverview } from '../live/api.ts'
import { openedStream } from '../test/eventSource.ts'
import { DEVELOPER, VIEWER, json, signedInAs } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'

const STREAM = '/api/v1/live/overview/stream'
const UP_TO = Date.parse('2026-11-30T10:00:17Z')

const OVERVIEW: LiveOverview = {
  at: '2026-11-30T10:00:20.104Z',
  upTo: '2026-11-30T10:00:17Z',
  workers: { online: 1, busy: 2, lost: 1, offline: 3 },
  runs: [
    {
      id: 481,
      scenarioName: 'Checkout API',
      status: 'RUNNING',
      workers: 2,
      startedBy: 'dana',
      target: 'http://demo-target:8090',
      startedAt: '2026-11-30T10:00:03Z',
      durationSec: 120,
      lastSecond: '2026-11-30T10:00:17Z',
      requests: 398,
      errorRate: 0.0025,
      p95: 77.4,
    },
    {
      id: 482,
      scenarioName: 'Search',
      status: 'QUEUED',
      workers: 4,
      startedBy: 'dana',
      target: 'http://demo-target:8090',
      startedAt: null,
      durationSec: 60,
      lastSecond: null,
      requests: null,
      errorRate: null,
      p95: null,
    },
  ],
  last10s: { seconds: 10, requests: 3981, failed: 8, rps: 398.1, errorRate: 0.002, p95: 77.9 },
  last60s: { seconds: 60, requests: 23400, failed: 30, rps: 390, errorRate: 0.00128, p95: 80.2 },
  eventsPerSecond: 6.4,
  history: Array.from({ length: 60 }, (_, i) => ({
    second: new Date(UP_TO - (59 - i) * 1000).toISOString().replace('.000Z', 'Z'),
    requests: i < 14 ? 0 : 398,
    failed: i === 40 ? 2 : 0,
    p95: i < 14 ? null : 77,
  })),
}

const IDLE: LiveOverview = {
  ...OVERVIEW,
  workers: { online: 2, busy: 0, lost: 0, offline: 0 },
  runs: [],
  last10s: { seconds: 10, requests: 0, failed: 0, rps: 0, errorRate: null, p95: null },
  last60s: { seconds: 60, requests: 0, failed: 0, rps: 0, errorRate: null, p95: null },
  history: OVERVIEW.history.map((point) => ({ ...point, requests: 0, failed: 0, p95: null })),
}

const page = () => within(screen.getByRole('main'))
const tile = (label: string) => screen.getByTestId(`live-${label}`)

describe('LiveOverviewPage (US-09)', () => {
  it('is in the navigation for every role', async () => {
    signedInAs(VIEWER, { 'GET /api/v1/live/overview': () => json(200, OVERVIEW) })
    renderRoute('/runs')
    const nav = await screen.findByRole('navigation', { name: 'Main navigation' })
    expect(within(nav).getByRole('link', { name: 'Live' })).toHaveAttribute('href', '/live')
  })

  it('shows workers, active runs and the load of all runs together', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/live/overview': () => json(200, OVERVIEW) })
    renderRoute('/live')

    expect(await screen.findByRole('heading', { name: 'Live overview' })).toBeInTheDocument()
    await waitFor(() => expect(tile('Workers')).toHaveTextContent('3'))
    expect(page().getByText('2 busy, 1 free, 1 lost')).toBeInTheDocument()
    expect(tile('Active runs')).toHaveTextContent('1')
    expect(page().getByText('1 queued')).toBeInTheDocument()
    expect(tile('Requests/s')).toHaveTextContent('398.1')
    expect(page().getByText('last 10 s, p95 77.9 ms')).toBeInTheDocument()
    expect(tile('Error rate')).toHaveTextContent('0.2 %')
    expect(
      page().getByText(/^Last 60 s: 23 400 requests \(390\/s\), 0\.13 % failed, p95 80\.2 ms\./),
    ).toBeInTheDocument()
    expect(
      page().getByRole('img', { name: /^Requests and failed requests per second over the last 60 seconds/ }),
    ).toBeInTheDocument()
    expect(page().getByRole('img', { name: /^p95 response time per second .* highest 77 ms/ })).toBeInTheDocument()

    const runs = page().getByRole('list', { name: 'Active runs' })
    const [running, queued] = within(runs).getAllByRole('listitem')
    expect(within(running!).getByRole('link', { name: '#481 Checkout API' })).toHaveAttribute('href', '/runs/481')
    expect(within(running!).getByText('398 req/s, 0.25 % failed, p95 77.4 ms')).toBeInTheDocument()
    expect(within(running!).getByText('2 workers, started by dana')).toBeInTheDocument()
    expect(within(queued!).getByText('no second yet')).toBeInTheDocument()
  })

  it('replaces the overview with every one the server pushes, without reading it again', async () => {
    const api = signedInAs(DEVELOPER, { 'GET /api/v1/live/overview': () => json(200, OVERVIEW) })
    renderRoute('/live')
    const source = await openedStream(STREAM)
    source.open()
    expect(await page().findByText('Live', { selector: 'span' })).toBeInTheDocument()
    await waitFor(() => expect(tile('Requests/s')).toHaveTextContent('398.1'))

    source.emit('overview', {
      ...OVERVIEW,
      runs: [{ ...OVERVIEW.runs[0]!, status: 'CANCELLING' }],
      last10s: { ...OVERVIEW.last10s, rps: 512.4 },
    })
    await waitFor(() => expect(tile('Requests/s')).toHaveTextContent('512.4'))
    expect(page().getByText('CANCELLING')).toBeInTheDocument()
    expect(page().getByText('none queued')).toBeInTheDocument()
    expect(api.callsTo('GET /api/v1/live/overview')).toHaveLength(1)
  })

  it('says that live data is unavailable when the stream is lost, and reads the overview meanwhile', async () => {
    const api = signedInAs(DEVELOPER, { 'GET /api/v1/live/overview': () => json(200, OVERVIEW) })
    renderRoute('/live')
    const source = await openedStream(STREAM)
    source.open()

    source.fail({ giveUp: true })
    const alert = await screen.findByRole('alert')
    expect(within(alert).getByText('Live data is unavailable')).toBeInTheDocument()
    expect(within(alert).getByText(/Until then the page reads the overview every 5 s\./)).toBeInTheDocument()
    await waitFor(() => expect(api.callsTo('GET /api/v1/live/overview').length).toBeGreaterThan(1), {
      timeout: 8000,
    })
  })

  it('says when nothing runs', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/live/overview': () => json(200, IDLE) })
    renderRoute('/live')

    expect(await screen.findByText(/^No run is queued or running\./)).toBeInTheDocument()
    expect(page().getByRole('link', { name: 'Launch a run' })).toHaveAttribute('href', '/runs/new')
    expect(page().getByText(/^No requests in the last minute\./)).toBeInTheDocument()
    expect(tile('Error rate')).toHaveTextContent('–')
    expect(page().getByText(/no errors to count/)).toBeInTheDocument()
  })
})
