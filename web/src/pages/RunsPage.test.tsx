import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it } from 'vitest'
import { DEVELOPER, json, signedInAs, VIEWER } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { RUN } from '../test/runs.ts'

const narrowScreen = window.matchMedia

function wideScreen() {
  window.matchMedia = (query: string) => ({ ...narrowScreen(query), matches: true })
}

afterEach(() => {
  window.matchMedia = narrowScreen
})

const FAILED = {
  ...RUN,
  id: 480,
  status: 'FAILED' as const,
  profile: { type: 'constant-arrival-rate' as const, rate: 400, preAllocatedVus: 50, maxVus: 100 },
  workers: 1,
  durationSec: 45,
  failureReason: 'k6 ended with exit code 107',
}

const page = (items: unknown[]) => json(200, { items, page: 0, size: 20, total: items.length })

describe('RunsPage', () => {
  // US-03: a started run appears in the run list with its status
  it('lists runs newest first with status, scenario, load and target', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs': () => page([RUN, FAILED]) })
    renderRoute('/runs')

    const list = await screen.findByRole('list', { name: 'Runs' })
    const [first, second] = within(list).getAllByRole('listitem')
    expect(within(first!).getByRole('link', { name: 'Run #481' })).toHaveAttribute('href', '/runs/481')
    expect(within(first!).getByText('RUNNING')).toBeInTheDocument()
    expect(within(first!).getByText('Checkout API v1')).toBeInTheDocument()
    expect(within(first!).getByText('200 VUs on 2 workers, 2 min')).toBeInTheDocument()
    expect(within(first!).getByText('http://demo-target:8090')).toBeInTheDocument()
    expect(within(second!).getByText('FAILED')).toBeInTheDocument()
    expect(within(second!).getByText('400 iterations/s (50–100 VUs) on 1 worker, 45 s')).toBeInTheDocument()
  })

  // US-07
  it('marks runs in which a worker was replaced', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs': () => page([{ ...RUN, reassigned: true }, FAILED]) })
    renderRoute('/runs')

    const [first, second] = within(await screen.findByRole('list', { name: 'Runs' })).getAllByRole('listitem')
    expect(within(first!).getByText('Reassigned')).toBeInTheDocument()
    expect(within(second!).queryByText('Reassigned')).not.toBeInTheDocument()
  })

  it('shows a table on wide screens', async () => {
    wideScreen()
    signedInAs(DEVELOPER, { 'GET /api/v1/runs': () => page([RUN]) })
    renderRoute('/runs')

    const table = await screen.findByRole('table', { name: 'Runs' })
    const rows = within(table).getAllByRole('row')
    expect(rows[0]!.textContent).toBe('RunStatusVerdictScenarioLoadTargetStarted')
    expect(rows[1]!.textContent).toMatch(
      /^Run #481RUNNINGPendingCheckout API v1200 VUs on 2 workers, 2 minhttp:\/\/demo-target:8090.* by dana$/,
    )
  })

  // US-13: the verdict of each run; none for a run that ended before verdicts existed
  it("shows each run's verdict", async () => {
    wideScreen()
    const old = { ...FAILED, id: 470, status: 'COMPLETED' as const, failureReason: null, verdict: null }
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs': () =>
        page([{ ...RUN, status: 'COMPLETED', verdict: 'FAIL' }, { ...FAILED, verdict: 'ERROR' }, old]),
    })
    renderRoute('/runs')

    const rows = within(await screen.findByRole('table', { name: 'Runs' })).getAllByRole('row')
    const verdicts = rows.slice(1).map((row) => within(row).getAllByRole('cell')[2]!.textContent)
    expect(verdicts).toEqual(['Fail', 'Error', '–'])
    expect(
      within(rows[1]!).getByTitle('At least one threshold rule was broken compared with the baseline'),
    ).toHaveTextContent('Fail')
  })

  it('names the verdict on the cards of narrow screens', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs': () => page([{ ...RUN, status: 'COMPLETED', verdict: 'PASS' }]) })
    renderRoute('/runs')

    const [card] = within(await screen.findByRole('list', { name: 'Runs' })).getAllByRole('listitem')
    expect(within(card!).getByText('Verdict: Pass')).toBeInTheDocument()
  })

  it('filters by status', async () => {
    const api = signedInAs(DEVELOPER, { 'GET /api/v1/runs': () => page([]) })
    const { router } = renderRoute('/runs')
    const user = userEvent.setup()
    expect(await screen.findByText('No runs yet')).toBeInTheDocument()

    await user.click(screen.getByRole('combobox', { name: 'Status' }))
    await user.click(await screen.findByRole('option', { name: 'FAILED', hidden: true }))

    expect(await screen.findByText('No runs match these filters')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Start your first run' })).not.toBeInTheDocument()
    expect(router.state.location.search).toBe('?status=FAILED')
    const last = api.callsTo('GET /api/v1/runs').at(-1)!
    expect(new URL(last.url).searchParams.get('status')).toBe('FAILED')
  })

  it('offers developers to start a run', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs': () => page([]) })
    renderRoute('/runs')

    expect(await screen.findByRole('link', { name: 'Start your first run' })).toHaveAttribute('href', '/runs/new')
    expect(screen.getByRole('link', { name: 'Start run' })).toHaveAttribute('href', '/runs/new')
  })

  it('offers viewers no start', async () => {
    signedInAs(VIEWER, { 'GET /api/v1/runs': () => page([]) })
    renderRoute('/runs')

    expect(await screen.findByText('No runs yet')).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Start run' })).not.toBeInTheDocument()
  })
})
