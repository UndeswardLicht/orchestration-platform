import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { RunDetails } from '../runs/api.ts'
import { openedStream } from '../test/eventSource.ts'
import { ADMIN, DEVELOPER, VIEWER, json, problem, signedInAs } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { BASELINE, REASSIGNED_DETAILS, RUN, RUN_DETAILS, SECONDS } from '../test/runs.ts'

const COMPLETED = { ...RUN, status: 'COMPLETED' as const, finishedAt: '2026-11-30T10:02:04Z' }
const FINAL = { ...RUN_DETAILS.summary!, done: true }
/** A completed run with final, complete results, and the scenario's baseline (run 455). */
const DONE: RunDetails = { ...RUN_DETAILS, run: COMPLETED, summary: FINAL, baseline: BASELINE }
const SET = 'POST /api/v1/runs/481/baseline'

// US-11: Set as baseline on the run page; the role checks are the Control Service's, the button follows them
describe('RunPage baseline', () => {
  it('makes a completed run the baseline after asking, replacing the current one', async () => {
    let state = DONE
    const api = signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, state),
      [SET]: () => {
        const baseline = { ...BASELINE, id: 8, runId: 481, setAt: '2026-11-30T10:05:00Z' }
        state = { ...DONE, run: { ...COMPLETED, baseline: true }, baseline }
        return json(200, baseline)
      },
    })
    renderRoute('/runs/481')
    const user = userEvent.setup()

    expect(await screen.findByText(/^Baseline:/)).toHaveTextContent(
      'Baseline: run #455 (version 1, p95 70.2 ms), set by dana on',
    )
    await user.click(screen.getByRole('button', { name: 'Set as baseline' }))
    const dialog = await screen.findByRole('dialog', { name: 'Make run #481 the baseline?' })
    expect(dialog).toHaveTextContent(
      'Later runs of Checkout API, of every version, are compared with this run (version 1).',
    )
    expect(dialog).toHaveTextContent(
      "It replaces the current baseline, run #455 (version 1), which stays in the scenario's history.",
    )
    await user.click(within(dialog).getByRole('button', { name: 'Keep the current one' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(api.callsTo(SET)).toHaveLength(0)

    await user.click(screen.getByRole('button', { name: 'Set as baseline' }))
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Set as baseline' }))

    expect(await screen.findByText(/^This run is the scenario's baseline \(set by dana on /)).toBeInTheDocument()
    expect(screen.getByText('Baseline', { exact: true })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Set as baseline' })).not.toBeInTheDocument()
    expect(api.callsTo(SET)).toHaveLength(1)
  })

  it('says when the scenario has no baseline yet, also in the confirmation, with the default rules it brings', async () => {
    signedInAs(ADMIN, { 'GET /api/v1/runs/481': () => json(200, { ...DONE, baseline: null }) })
    renderRoute('/runs/481')
    const user = userEvent.setup()

    expect(await screen.findByText('The scenario has no baseline yet.')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Set as baseline' }))
    const dialog = await screen.findByRole('dialog')
    expect(dialog).toHaveTextContent('The scenario has no baseline yet;')
    // US-12, D-1: a first baseline brings the default rules when the scenario has none
    expect(dialog).toHaveTextContent('p95 ≤ baseline + 10 % and error rate ≤ baseline + 1 percentage point')
  })

  it('warns in the confirmation about many failed requests and a lost worker', async () => {
    const failing = { ...FINAL, errorRate: 0.25 }
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () =>
        json(200, { ...REASSIGNED_DETAILS, run: { ...COMPLETED, reassigned: true }, summary: failing, baseline: null }),
    })
    renderRoute('/runs/481')
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Set as baseline' }))
    const dialog = await screen.findByRole('dialog')
    expect(within(dialog).getByText('25 % of its requests failed')).toBeInTheDocument()
    expect(within(dialog).getByText('A worker was lost during this run')).toBeInTheDocument()
  })

  it('shows why the Control Service refused', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, DONE),
      [SET]: () => problem(409, 'Run 481 has partial results, so it cannot be the baseline.'),
    })
    renderRoute('/runs/481')
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Set as baseline' }))
    const dialog = await screen.findByRole('dialog')
    await user.click(within(dialog).getByRole('button', { name: 'Set as baseline' }))
    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Run 481 has partial results')
  })

  it('offers it only to developers and admins, and only for a completed run with complete, final results', async () => {
    signedInAs(VIEWER, {
      'GET /api/v1/runs/481': () => json(200, { ...DONE, baseline: { ...BASELINE, setBy: 'd***' } }),
    })
    const viewer = renderRoute('/runs/481')
    // A viewer reads the baseline with the login masked (RT-2)
    expect(await screen.findByText(/^Baseline:/)).toHaveTextContent('set by d***')
    expect(screen.queryByRole('button', { name: 'Set as baseline' })).not.toBeInTheDocument()
    viewer.unmount()

    const cases: RunDetails[] = [
      { ...DONE, run: RUN }, // running
      { ...DONE, summary: { ...FINAL, done: false } }, // results not stored yet
      { ...DONE, summary: { ...FINAL, partial: true } },
      { ...DONE, summary: null }, // measured nothing
      { ...DONE, run: { ...COMPLETED, status: 'FAILED' } },
    ]
    for (const details of cases) {
      signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, details) })
      const page = renderRoute('/runs/481')
      expect(await screen.findByRole('heading', { name: 'Run #481' })).toBeInTheDocument()
      expect(screen.queryByRole('button', { name: 'Set as baseline' })).not.toBeInTheDocument()
      page.unmount()
    }
  })

  it('warns when the baseline ran another version of the script', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, { ...DONE, run: { ...COMPLETED, scenarioVersion: 3 } }),
    })
    const page = renderRoute('/runs/481')
    expect(await screen.findByText('The baseline ran another version of the script')).toBeInTheDocument()
    expect(screen.getByText(/This run is version 3, the baseline version 1/)).toBeInTheDocument()
    page.unmount()

    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, DONE) })
    renderRoute('/runs/481')
    expect(await screen.findByText(/^Baseline:/)).toBeInTheDocument()
    expect(screen.queryByText('The baseline ran another version of the script')).not.toBeInTheDocument()
  })

  // RT-1, RT-5: the baseline arrives with the run's status event and draws its p95 into the chart
  it('shows a baseline set meanwhile from the live stream, with its p95 in the chart', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, RUN_DETAILS),
      'GET /api/v1/runs/481/metrics': () => json(200, SECONDS),
    })
    renderRoute('/runs/481')

    expect(await screen.findByText('The scenario has no baseline yet.')).toBeInTheDocument()
    const chart = await screen.findByRole('img', { name: /^Response times per second/ })
    expect(chart).not.toHaveAccessibleName(/baseline/)

    const source = await openedStream('/api/v1/runs/481/stream')
    source.open()
    source.emit('status', { ...RUN_DETAILS, baseline: BASELINE })

    expect(await screen.findByText(/^Baseline:/)).toHaveTextContent('run #455')
    await waitFor(() => expect(chart).toHaveAccessibleName(/dashed line: the baseline's p95, 70\.2 ms/))
  })
})
