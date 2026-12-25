import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { openedStream } from '../test/eventSource.ts'
import { DEVELOPER, json, problem, signedInAs, VIEWER, type FakeRoutes } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { RUN } from '../test/runs.ts'
import { CHECKOUT_V1, CHECKOUT_WITH_V2, NO_TREND } from '../test/scenarios.ts'
import type { RunSummary } from './api.ts'

const RUNS = 'GET /api/v1/runs'
const STREAM = '/api/v1/live/overview/stream'

const FAILED_RUN: RunSummary = { ...RUN, id: 482, scenarioVersion: 2, status: 'COMPLETED', verdict: 'FAIL' }

const page = (items: RunSummary[], total = items.length) => json(200, { items, page: 0, size: 20, total })

/** The scenario page around the history: version 2 is the latest. */
const SCENARIO: FakeRoutes = {
  'GET /api/v1/scenarios/12': () => json(200, CHECKOUT_WITH_V2.details),
  'GET /api/v1/scenarios/12/versions': () => json(200, CHECKOUT_WITH_V2.versions),
  'GET /api/v1/scenarios/12/versions/1': () => json(200, CHECKOUT_V1),
  'GET /api/v1/scenarios/12/baselines': () => json(200, []),
  'GET /api/v1/scenarios/12/rules': () => json(200, []),
  'GET /api/v1/scenarios/12/trend': () => json(200, NO_TREND),
}

const lastQuery = (api: ReturnType<typeof signedInAs>) => new URL(api.callsTo(RUNS).at(-1)!.url).searchParams

const overview = (...runs: { id: number; status: string }[]) => ({ runs })

afterEach(() => {
  vi.useRealTimers()
})

describe('Run history of a scenario (US-18)', () => {
  // Acceptance criterion: open the history, filter by verdict FAIL, only failed runs are listed
  it("lists the scenario's runs and filters them by verdict FAIL", async () => {
    const api = signedInAs(DEVELOPER, {
      ...SCENARIO,
      [RUNS]: (request) =>
        page(new URL(request.url).searchParams.get('verdict') === 'FAIL' ? [FAILED_RUN] : [FAILED_RUN, RUN]),
    })
    const { router } = renderRoute('/scenarios/12')
    const user = userEvent.setup()
    const history = within(await screen.findByRole('region', { name: 'Run history' }))
    const list = await history.findByRole('list', { name: 'Run history' })
    expect(within(list).getAllByRole('listitem')).toHaveLength(2)
    expect(lastQuery(api).get('scenarioId')).toBe('12')

    await user.click(history.getByRole('combobox', { name: 'Verdict' }))
    await user.click(await screen.findByRole('option', { name: 'Fail', hidden: true }))

    expect(await history.findByText('1 run')).toBeInTheDocument()
    const rows = within(history.getByRole('list', { name: 'Run history' })).getAllByRole('listitem')
    expect(rows).toHaveLength(1)
    expect(within(rows[0]!).getByRole('link', { name: 'Run #482' })).toHaveAttribute('href', '/runs/482')
    expect(within(rows[0]!).getByText('Version 2')).toBeInTheDocument()
    expect(router.state.location.search).toBe('?verdict=FAIL')
    expect(lastQuery(api).get('scenarioId')).toBe('12')
  })

  it('keeps the filters when another version is shown, and the version when the filters are cleared', async () => {
    signedInAs(DEVELOPER, { ...SCENARIO, [RUNS]: () => page([]) })
    const { router } = renderRoute('/scenarios/12?version=1&verdict=FAIL')
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Show the latest version' }))
    expect(router.state.location.search).toBe('?verdict=FAIL')

    await router.navigate('/scenarios/12?version=1&verdict=FAIL&page=2')
    await screen.findByText('You are viewing version 1. The latest is version 2.')
    await user.click(await screen.findByRole('button', { name: 'Clear filters' }))
    expect(router.state.location.search).toBe('?version=1')
    expect(await screen.findByText('No runs yet')).toBeInTheDocument()
  })
})

describe('Run list filters (US-18)', () => {
  it('reads every filter from the address and asks for whole local days', async () => {
    const api = signedInAs(VIEWER, { [RUNS]: () => page([FAILED_RUN]) })
    renderRoute('/runs?status=COMPLETED&verdict=FAIL&from=2026-12-01&to=2026-12-03&page=2')

    expect(await screen.findByText('1 run')).toBeInTheDocument()
    const query = lastQuery(api)
    expect(Object.fromEntries(query)).toEqual({
      status: 'COMPLETED',
      verdict: 'FAIL',
      from: new Date(2026, 11, 1).toISOString(),
      // The 3rd is included: up to midnight starting the 4th
      to: new Date(2026, 11, 4).toISOString(),
      page: '1',
      size: '20',
    })
  })

  it('ignores values it does not know', async () => {
    const api = signedInAs(VIEWER, { [RUNS]: () => page([RUN]) })
    renderRoute('/runs?status=SLEEPING&verdict=BROKEN&from=yesterday&page=-3')

    await screen.findByText('1 run')
    expect(Object.fromEntries(lastQuery(api))).toEqual({ page: '0', size: '20' })
    expect(screen.queryByRole('button', { name: 'Clear filters' })).not.toBeInTheDocument()
  })

  it('names days in the wrong order at the field and lists nothing', async () => {
    const api = signedInAs(VIEWER, { [RUNS]: () => page([RUN]) })
    renderRoute('/runs?to=2026-12-01')
    await screen.findByRole('list', { name: 'Runs' })
    const calls = api.callsTo(RUNS).length

    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-12-02' } })

    expect(await screen.findByText('Must not be before "From".')).toBeInTheDocument()
    expect(screen.queryByRole('list', { name: 'Runs' })).not.toBeInTheDocument()
    expect(api.callsTo(RUNS)).toHaveLength(calls)
  })

  it('starts on page 1 with a new filter, and offers the way back from a page past the end', async () => {
    signedInAs(VIEWER, {
      [RUNS]: (request) => (new URL(request.url).searchParams.get('page') === '0' ? page([RUN], 21) : page([], 21)),
    })
    const { router } = renderRoute('/runs?page=3&status=RUNNING')
    const user = userEvent.setup()

    expect(await screen.findByText('There is no page 3 any more')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Show the newest runs' }))
    expect(router.state.location.search).toBe('?status=RUNNING')

    await user.click(await screen.findByRole('button', { name: '2' }))
    expect(router.state.location.search).toBe('?status=RUNNING&page=2')
    fireEvent.change(screen.getByLabelText('From'), { target: { value: '2026-12-01' } })
    await waitFor(() => expect(router.state.location.search).toBe('?status=RUNNING&from=2026-12-01'))
  })

  it('shows why the runs could not be loaded', async () => {
    signedInAs(VIEWER, { [RUNS]: () => problem(400, 'Validation failed') })
    renderRoute('/runs')
    expect(await screen.findByText('Could not load the runs')).toBeInTheDocument()
  })
})

// RT-1: what happens to runs reaches the list through the live overview stream
describe('Run list, live', () => {
  it('reads the list again when a run starts or changes, not for every event', async () => {
    let items = [FAILED_RUN]
    const api = signedInAs(VIEWER, { [RUNS]: () => page(items) })
    renderRoute('/runs')
    await screen.findByText('1 run')
    const stream = await openedStream(STREAM)
    stream.open()
    stream.emit('overview', overview())
    stream.emit('overview', overview())
    expect(api.callsTo(RUNS)).toHaveLength(1)

    items = [{ ...RUN, id: 483, status: 'QUEUED' }, FAILED_RUN]
    stream.emit('overview', overview({ id: 483, status: 'QUEUED' }))
    expect(await screen.findByText('QUEUED')).toBeInTheDocument()

    items = [{ ...RUN, id: 483 }, FAILED_RUN]
    stream.emit('overview', overview({ id: 483, status: 'RUNNING' }))
    expect(await screen.findByText('RUNNING')).toBeInTheDocument()
    expect(api.callsTo(RUNS)).toHaveLength(3)
  })

  // The run is not in the FAIL list when it ends: its verdict comes about a second later
  it('shows a run that has just failed its rules in the list filtered by FAIL', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    let items: RunSummary[] = []
    signedInAs(VIEWER, { [RUNS]: () => page(items) })
    renderRoute('/runs?verdict=FAIL')
    await screen.findByText('No runs match these filters')
    const stream = await openedStream(STREAM)
    stream.open()
    stream.emit('overview', overview({ id: 482, status: 'RUNNING' }))
    stream.emit('overview', overview())
    items = [FAILED_RUN]

    await vi.advanceTimersByTimeAsync(2100)
    expect(await screen.findByRole('link', { name: 'Run #482' })).toBeInTheDocument()
  })

  it('does not delay the verdict of a run when another one ends right after it', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    let items: RunSummary[] = []
    signedInAs(VIEWER, { [RUNS]: () => page(items) })
    renderRoute('/runs?verdict=FAIL')
    await screen.findByText('No runs match these filters')
    const stream = await openedStream(STREAM)
    stream.open()
    stream.emit('overview', overview({ id: 482, status: 'RUNNING' }, { id: 483, status: 'RUNNING' }))
    stream.emit('overview', overview({ id: 483, status: 'RUNNING' }))
    await vi.advanceTimersByTimeAsync(1500)
    stream.emit('overview', overview())
    await vi.advanceTimersByTimeAsync(100)
    items = [FAILED_RUN]

    // 2 s after the first run ended, not after the second
    await vi.advanceTimersByTimeAsync(700)
    expect(screen.getByRole('link', { name: 'Run #482' })).toBeInTheDocument()
  })

  it('polls a listed active run only while the stream is unavailable', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true })
    const api = signedInAs(VIEWER, { [RUNS]: () => page([RUN]) })
    renderRoute('/runs')
    await screen.findByText('RUNNING')
    const stream = await openedStream(STREAM)
    stream.open()
    await vi.advanceTimersByTimeAsync(5000)
    expect(api.callsTo(RUNS)).toHaveLength(1)

    stream.fail({ giveUp: true })
    await vi.advanceTimersByTimeAsync(4100)
    expect(api.callsTo(RUNS).length).toBeGreaterThanOrEqual(2)
  })
})
