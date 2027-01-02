import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { openedStream } from '../test/eventSource.ts'
import { DEVELOPER, json, problem, signedInAs, VIEWER, type FakeRoutes } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { CHECKOUT_WITH_V2, NO_TREND } from '../test/scenarios.ts'
import type { Trend, TrendPoint } from '../trend/api.ts'
import { PointMark } from '../trend/PointMark.tsx'

const TREND = 'GET /api/v1/scenarios/12/trend'

const PAGE: FakeRoutes = {
  'GET /api/v1/scenarios/12': () => json(200, CHECKOUT_WITH_V2.details),
  'GET /api/v1/scenarios/12/versions': () => json(200, CHECKOUT_WITH_V2.versions),
  'GET /api/v1/scenarios/12/baselines': () => json(200, []),
  'GET /api/v1/scenarios/12/rules': () => json(200, []),
  'GET /api/v1/runs': () => json(200, { items: [], page: 0, size: 20, total: 0 }),
}

const point = (runId: number, p95: number, changes: Partial<TrendPoint> = {}): TrendPoint => ({
  runId,
  createdAt: `2026-12-0${runId - 99}T10:00:00Z`,
  scenarioVersion: 1,
  status: 'COMPLETED',
  verdict: 'PASS',
  p95,
  partial: false,
  differsIn: [],
  ...changes,
})

const FIVE: Trend = {
  scenarioId: 12,
  points: [
    point(100, 80, { verdict: 'NO_BASELINE' }),
    point(101, 82),
    point(102, 85, { verdict: 'WARN' }),
    point(103, 130, { status: 'CANCELLED', verdict: 'ERROR', partial: true, differsIn: ['LOAD', 'WORKERS'] }),
    point(104, 94, { verdict: 'FAIL', scenarioVersion: 2 }),
  ],
  baseline: { runId: 100, p95: 80 },
  referenceRunId: 100,
}

const region = () => screen.findByRole('region', { name: 'p95 trend' })

describe('ScenarioPage: p95 trend (US-20)', () => {
  // Acceptance criterion: a scenario with at least 5 runs → a chart of p95 per run with the baseline marked
  it('shows the p95 of every run and the baseline', async () => {
    const api = signedInAs(VIEWER, { ...PAGE, [TREND]: () => json(200, FIVE) })
    renderRoute('/scenarios/12')
    const trend = within(await region())

    expect(
      await trend.findByRole('img', {
        name: "p95 in ms of the last 5 runs, oldest first; lowest 80 ms, highest 130 ms; dashed line: the baseline's p95, 80 ms. Every value is in the list below.",
      }),
    ).toBeInTheDocument()
    expect(
      trend.getByText('Newest run #104: p95 94 ms, +17.5 % from the baseline (run #100, 80 ms).'),
    ).toBeInTheDocument()
    expect(
      within(trend.getByRole('list', { name: 'Marks in the chart' }))
        .getAllByRole('listitem')
        .map((item) => item.textContent),
    ).toEqual([
      'Baseline: run #100, 80 ms',
      'Verdict Warn',
      'Verdict Fail',
      'Cancelled or failed run, partial results',
      'Hollow: other load, duration, workers or target than run #100',
    ])
    expect(new URL(api.callsTo(TREND)[0]!.url).search).toBe('?last=20')
  })

  it('lists the values newest first, with links and notes', async () => {
    signedInAs(DEVELOPER, { ...PAGE, [TREND]: () => json(200, FIVE) })
    renderRoute('/scenarios/12')
    const trend = within(await region())
    await userEvent.setup().click(await trend.findByRole('button', { name: 'Show the values (5)' }))

    // The list unfolds in an animation frame after the click, so it is waited for
    const list = await trend.findByRole('list', { name: 'p95 of every run in the chart, newest first' })
    const rows = within(list).getAllByRole('listitem')
    expect(rows).toHaveLength(5)
    expect(rows[0]).toHaveTextContent(/^Run #10494 msVerdict: FailVersion 2 · /)
    expect(within(rows[0]!).getByRole('link', { name: 'Run #104' })).toHaveAttribute('href', '/runs/104')
    expect(rows[1]).toHaveTextContent(/Cancelled: partial results · Other load and number of workers than run #100$/)
    expect(rows[4]).toHaveTextContent(/BaselineVerdict: Not compared/)
    expect(trend.getByRole('button', { name: 'Hide the values' })).toHaveAttribute('aria-expanded', 'true')
  })

  it('explains only the marks it uses', async () => {
    signedInAs(VIEWER, {
      ...PAGE,
      [TREND]: () => json(200, { ...FIVE, points: [point(101, 82)], baseline: null, referenceRunId: 101 }),
    })
    renderRoute('/scenarios/12')
    const trend = within(await region())
    expect(
      await trend.findByRole('img', { name: /^p95 in ms of the last 1 run, .* highest 82 ms\. Every/ }),
    ).toBeVisible()
    expect(trend.queryByRole('listitem')).not.toBeInTheDocument()
  })

  it('shows more runs, and keeps the number in the address next to the other parameters', async () => {
    const api = signedInAs(VIEWER, { ...PAGE, [TREND]: () => json(200, FIVE) })
    const { router } = renderRoute('/scenarios/12?verdict=FAIL&last=7')
    const user = userEvent.setup()
    const size = await within(await region()).findByRole('combobox', { name: 'Runs in the chart' })
    expect(size).toHaveValue('Last 20')
    await user.click(size)
    await user.click(await screen.findByRole('option', { name: 'Last 100', hidden: true }))

    await waitFor(() => expect(router.state.location.search).toBe('?verdict=FAIL&last=100'))
    await waitFor(() => expect(new URL(api.callsTo(TREND).at(-1)!.url).search).toBe('?last=100'))
  })

  it('says so when there is no run with results yet, and when it cannot be loaded', async () => {
    signedInAs(VIEWER, { ...PAGE, [TREND]: () => json(200, NO_TREND) })
    const { unmount } = renderRoute('/scenarios/12')
    expect(await within(await region()).findByText(/^No run with results yet\./)).toBeInTheDocument()
    unmount()

    signedInAs(VIEWER, { ...PAGE, [TREND]: () => problem(404, 'No scenario with id 12') })
    renderRoute('/scenarios/12')
    expect(await within(await region()).findByRole('alert')).toHaveTextContent('No scenario with id 12')
  })

  // RT-1: a run that ends adds its point without a reload
  it('reads the trend again when a run ends', async () => {
    let answer = { ...FIVE, points: FIVE.points.slice(0, 4) }
    signedInAs(VIEWER, { ...PAGE, [TREND]: () => json(200, answer) })
    renderRoute('/scenarios/12')
    const trend = within(await region())
    expect(await trend.findByText(/^Newest run #103/)).toBeInTheDocument()

    const stream = await openedStream('/api/v1/live/overview/stream')
    stream.open()
    stream.emit('overview', { runs: [{ id: 104, status: 'RUNNING' }] })
    answer = FIVE
    stream.emit('overview', { runs: [] })

    expect(await trend.findByText(/^Newest run #104/)).toBeInTheDocument()
  })
})

describe('PointMark', () => {
  it('has a shape per kind, is hollow for another setup and has a ring for the baseline', () => {
    const shapes = (['usual', 'warn', 'fail', 'partial'] as const).map((kind) => {
      const { container } = render(
        <svg>
          <PointMark x={5} y={5} kind={kind} hollow={kind === 'usual'} baseline={kind === 'partial'} />
        </svg>,
      )
      return Array.from(container.querySelectorAll('g > *')).map((e) => `${e.tagName} ${e.getAttribute('fill')}`)
    })
    expect(shapes).toEqual([
      ['circle var(--mantine-color-body)'],
      ['path var(--mantine-color-orange-8)'],
      ['path var(--mantine-color-red-7)'],
      ['circle none', 'rect var(--mantine-color-gray-6)'],
    ])
  })
})
