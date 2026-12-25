import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { RunComparison } from '../compare/api.ts'
import type { RunDetails } from '../runs/api.ts'
import { DEVELOPER, json, problem, signedInAs, VIEWER } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { BASELINE, RUN, RUN_DETAILS } from '../test/runs.ts'
import { CHECKOUT_WITH_V2, NO_TREND } from '../test/scenarios.ts'

const COMPARE = 'GET /api/v1/runs/compare'
const DONE = { ...RUN, status: 'COMPLETED' as const, finishedAt: '2026-11-30T10:02:04Z', verdict: 'PASS' as const }
const SUMMARY = { ...RUN_DETAILS.summary!, done: true }

const COMPARISON: RunComparison = {
  a: { run: { ...DONE, id: 455, baseline: true }, summary: SUMMARY },
  b: { run: { ...DONE, workers: 1, verdict: 'FAIL' }, summary: SUMMARY },
  metrics: [
    { metric: 'P95', a: 100, b: 130, diff: 30, diffPct: 30, change: 'WORSE' },
    { metric: 'P99', a: 300, b: 306, diff: 6, diffPct: 2, change: 'SAME' },
    { metric: 'ERROR_RATE', a: 0.004, b: 0.008, diff: 0.004, diffPct: 100, change: 'WORSE' },
    { metric: 'RPS', a: 400, b: 440, diff: 40, diffPct: 10, change: 'BETTER' },
    { metric: 'AVG', a: null, b: 40, diff: null, diffPct: null, change: 'UNKNOWN' },
  ],
  warnings: [{ code: 'WORKERS', message: 'Run 455 ran on 2 workers, run 481 ran on 1 worker.' }],
  p95PerSecond: [
    { second: 0, a: 140, b: null },
    { second: 1, a: 100, b: 131 },
    { second: 2, a: null, b: 129 },
  ],
}

describe('ComparePage (US-19)', () => {
  // Acceptance criterion: per-metric values and differences in % for p95, p99, error rate and RPS
  it('shows both values and the difference in percent of every metric', async () => {
    const api = signedInAs(DEVELOPER, { [COMPARE]: () => json(200, COMPARISON) })
    renderRoute('/runs/compare?a=455&b=481')

    const list = await screen.findByRole('list', { name: 'Differences' })
    expect(
      within(list)
        .getAllByRole('listitem')
        .map((item) => item.textContent),
    ).toEqual([
      'p95WorseRun #455: 100 msRun #481: 130 msDifference: +30 ms (+30 %)',
      'p99About the sameRun #455: 300 msRun #481: 306 msDifference: +6 ms (+2 %)',
      'Error rateWorseRun #455: 0.4 %Run #481: 0.8 %Difference: +0.4 pp (+100 %)',
      'Requests per secondBetterRun #455: 400 req/sRun #481: 440 req/sDifference: +40 req/s (+10 %)',
      'MeanNot measuredRun #455: –Run #481: 40 msDifference: –',
    ])
    expect(
      screen.getByText('Run #481 compared with run #455: 2 of 5 metrics are worse, 1 is better.'),
    ).toBeInTheDocument()
    expect(new URL(api.callsTo(COMPARE)[0]!.url).search).toBe('?a=455&b=481')
  })

  it('shows the two runs, the warnings and the p95 of both over time', async () => {
    signedInAs(VIEWER, { [COMPARE]: () => json(200, COMPARISON) })
    renderRoute('/runs/compare?a=455&b=481')

    const before = within(await screen.findByRole('region', { name: 'Compared with: run #455' }))
    expect(before.getByRole('link', { name: 'Run #455' })).toHaveAttribute('href', '/runs/455')
    expect(before.getByText('Baseline', { exact: true })).toBeInTheDocument()
    const after = within(screen.getByRole('region', { name: 'This run: run #481' }))
    expect(after.getByText('Verdict: Fail')).toBeInTheDocument()

    const warning = screen.getByRole('alert')
    expect(warning).toHaveTextContent('Run 455 ran on 2 workers, run 481 ran on 1 worker.')
    expect(
      screen.getByRole('img', {
        name: 'p95 per second in ms of both runs over 3 seconds; highest: run #455 140 ms (dashed), run #481 131 ms. Every value is on the page of each run.',
      }),
    ).toBeInTheDocument()
    expect(screen.getByText(/The first seconds are the warm-up/)).toBeInTheDocument()
    expect(screen.getByRole('link', { name: '← Checkout API' })).toHaveAttribute('href', '/scenarios/12')
  })

  it('does not say the warm-up is left out when a run was too short for that', async () => {
    const short = { ...COMPARISON, b: { ...COMPARISON.b, summary: { ...SUMMARY, warmupLeftOut: false } } }
    signedInAs(DEVELOPER, { [COMPARE]: () => json(200, short) })
    renderRoute('/runs/compare?a=455&b=481')
    expect(await screen.findByText(/^Response time in ms by the time/)).not.toHaveTextContent('leave out')
  })

  it('swaps the runs', async () => {
    const api = signedInAs(DEVELOPER, { [COMPARE]: () => json(200, { ...COMPARISON, warnings: [], p95PerSecond: [] }) })
    const { router } = renderRoute('/runs/compare?a=455&b=481')

    await userEvent.setup().click(await screen.findByRole('link', { name: 'Swap the runs' }))

    expect(router.state.location.search).toBe('?a=481&b=455')
    await screen.findByText('Neither run has seconds to draw.')
    expect(new URL(api.callsTo(COMPARE).at(-1)!.url).search).toBe('?a=481&b=455')
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  it('says why runs of two scenarios cannot be compared', async () => {
    const message = "must be a run of the same scenario as 'a': run 455 is of 'Checkout API', run 490 of 'Search'"
    signedInAs(DEVELOPER, {
      [COMPARE]: () => json(400, { status: 400, detail: 'Validation failed', errors: [{ field: 'b', message }] }),
    })
    renderRoute('/runs/compare?a=455&b=490')

    expect(await screen.findByRole('alert')).toHaveTextContent(
      "These runs cannot be comparedOnly runs of one scenario can be compared: other scripts send other requests. Run 455 is of 'Checkout API', run 490 of 'Search'.",
    )
  })

  it('offers to try again while a run is still going', async () => {
    let ended = false
    signedInAs(DEVELOPER, {
      [COMPARE]: () =>
        ended ? json(200, COMPARISON) : problem(409, 'Run 481 is still RUNNING; it can be compared once it has ended.'),
    })
    renderRoute('/runs/compare?a=455&b=481')
    expect(await screen.findByRole('alert')).toHaveTextContent('Run 481 is still RUNNING')

    ended = true
    await userEvent.setup().click(screen.getByRole('button', { name: 'Try again' }))
    expect(await screen.findByRole('list', { name: 'Differences' })).toBeInTheDocument()
  })

  it.each(['', '?a=455', '?a=455&b=455', '?a=first&b=481', '?a=0&b=481'])(
    'asks for two different runs at /runs/compare%s without calling the server',
    async (search) => {
      const api = signedInAs(DEVELOPER, { [COMPARE]: () => json(200, COMPARISON) })
      renderRoute(`/runs/compare${search}`)

      expect(await screen.findByText('Two different runs are needed.')).toBeInTheDocument()
      expect(api.callsTo(COMPARE)).toHaveLength(0)
    },
  )
})

describe('The ways to the comparison (US-19)', () => {
  const page = (...runs: object[]) => json(200, { items: runs, page: 0, size: 20, total: runs.length })
  const scenario = {
    'GET /api/v1/scenarios/12': () => json(200, CHECKOUT_WITH_V2.details),
    'GET /api/v1/scenarios/12/versions': () => json(200, CHECKOUT_WITH_V2.versions),
    'GET /api/v1/scenarios/12/baselines': () => json(200, []),
    'GET /api/v1/scenarios/12/rules': () => json(200, []),
    'GET /api/v1/scenarios/12/trend': () => json(200, NO_TREND),
  }

  it('compares two runs ticked in the run history, the older one as the reference', async () => {
    signedInAs(VIEWER, {
      ...scenario,
      'GET /api/v1/runs': () =>
        page({ ...DONE, id: 484, status: 'RUNNING' }, { ...DONE, id: 483 }, { ...DONE, id: 482 }, DONE),
    })
    renderRoute('/scenarios/12')
    const user = userEvent.setup()
    const history = within(await screen.findByRole('region', { name: 'Run history' }))
    const tick = (id: number) => history.getByRole('checkbox', { name: `Compare run #${id}` })

    expect(await history.findByText('Tick two runs to compare them.')).toBeInTheDocument()
    expect(tick(484)).toBeDisabled()
    await user.click(tick(483))
    expect(history.getByText('Run #483 is chosen. Tick another run to compare it with.')).toBeInTheDocument()
    expect(history.queryByRole('link', { name: 'Compare' })).not.toBeInTheDocument()
    await user.click(tick(481))

    expect(history.getByText('Runs #481 and #483 are chosen.')).toBeInTheDocument()
    expect(tick(482)).toBeDisabled()
    expect(history.getByRole('link', { name: 'Compare' })).toHaveAttribute('href', '/runs/compare?a=481&b=483')

    // Unticking one makes room for another
    await user.click(tick(481))
    expect(tick(482)).toBeEnabled()
    await user.click(history.getByRole('button', { name: 'Clear selection' }))
    expect(history.getByText('Tick two runs to compare them.')).toBeInTheDocument()
  })

  it('takes the run requested first as the reference, whatever its id', async () => {
    signedInAs(VIEWER, {
      ...scenario,
      'GET /api/v1/runs': () => page(DONE, { ...DONE, id: 490, createdAt: '2026-11-29T10:00:00Z' }),
    })
    renderRoute('/scenarios/12')
    const user = userEvent.setup()
    await user.click(await screen.findByRole('checkbox', { name: 'Compare run #481' }))
    await user.click(screen.getByRole('checkbox', { name: 'Compare run #490' }))
    expect(screen.getByRole('link', { name: 'Compare' })).toHaveAttribute('href', '/runs/compare?a=490&b=481')
  })

  it('offers no comparison in the list of every scenario', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs': () => page(DONE, { ...DONE, id: 482 }) })
    renderRoute('/runs')
    await screen.findByRole('list', { name: 'Runs' })
    expect(screen.queryByRole('checkbox')).not.toBeInTheDocument()
  })

  it('compares an ended run with the baseline from its page', async () => {
    let details: RunDetails = { ...RUN_DETAILS, run: DONE, summary: SUMMARY, baseline: BASELINE }
    signedInAs(VIEWER, { 'GET /api/v1/runs/481': () => json(200, details) })
    const view = renderRoute('/runs/481')
    expect(await screen.findByRole('link', { name: 'Compare with the baseline' })).toHaveAttribute(
      'href',
      '/runs/compare?a=455&b=481',
    )
    view.unmount()

    details = { ...details, run: { ...DONE, baseline: true } }
    renderRoute('/runs/481')
    await screen.findByText(/^This run is the scenario's baseline/)
    expect(screen.queryByRole('link', { name: 'Compare with the baseline' })).not.toBeInTheDocument()
  })
})
