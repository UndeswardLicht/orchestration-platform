import { screen, waitFor, within } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'
import type { RunDetails, RunSummary } from '../runs/api.ts'
import { openedStream } from '../test/eventSource.ts'
import { DEVELOPER, VIEWER, json, signedInAs } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { BASELINE, RUN, RUN_DETAILS, SECONDS, VERDICT_FAIL, VERDICT_WARN } from '../test/runs.ts'
import type { RunVerdict } from '../verdicts/describe.ts'

const narrowScreen = window.matchMedia

function wideScreen() {
  window.matchMedia = (query: string) => ({ ...narrowScreen(query), matches: true })
}

afterEach(() => {
  window.matchMedia = narrowScreen
})

const COMPLETED = { ...RUN, status: 'COMPLETED' as const, finishedAt: '2026-11-30T10:02:04Z' }
const FINAL = { ...RUN_DETAILS.summary!, done: true }
/** Run 481 ended with final results; its verdict is not stored yet. */
const ENDED: RunDetails = { ...RUN_DETAILS, run: COMPLETED, summary: FINAL, baseline: BASELINE }

function withVerdict(verdict: RunVerdict, run: RunSummary = COMPLETED): RunDetails {
  return { ...ENDED, run: { ...run, verdict: verdict.verdict }, verdict }
}

function showRun(details: RunDetails, user = DEVELOPER) {
  signedInAs(user, {
    'GET /api/v1/runs/481': () => json(200, details),
    'GET /api/v1/runs/481/metrics': () => json(200, SECONDS),
  })
  renderRoute('/runs/481')
}

describe('RunPage verdict', () => {
  // US-13 acceptance criterion: each rule shows baseline value, actual value and status
  it('shows the verdict with each rule: baseline value, actual value, limit, difference and status', async () => {
    wideScreen()
    showRun(withVerdict(VERDICT_FAIL))

    const panel = await screen.findByRole('region', { name: 'Verdict' })
    // In the header, and in the panel's title
    const badges = screen.getAllByTitle('At least one threshold rule was broken compared with the baseline')
    expect(badges.map((badge) => badge.textContent)).toEqual(['Verdict: Fail', 'Fail'])
    expect(panel).toHaveTextContent(
      'At least one threshold rule was broken compared with the baseline: 1 of 2 rules was broken.',
    )
    expect(within(panel).getByRole('link', { name: 'run #455' })).toHaveAttribute('href', '/runs/455')
    const rows = within(within(panel).getByRole('table', { name: 'Threshold rules checked' })).getAllByRole('row')
    expect(rows.map((row) => row.textContent)).toEqual([
      'RuleBaseline valueActual valueLimitDifferenceStatus',
      'p95 ≤ baseline + 10 %70.2 ms77.4 ms≤ 77.2 ms+7.21 ms (+10.3 %)Broken',
      'error rate ≤ baseline + 1 pp0.1 %0.2 %≤ 1.1 %+0.1 ppKept',
    ])
    // KPI-4
    expect(panel).toHaveTextContent(/Computed .*, 0\.8 s after the last worker report\.$/)
  })

  // US-14 acceptance criterion: the first broken run of a rule that asks for 2 runs in a row warns, not fails
  it('shows WARN for a rule broken on fewer runs in a row than it asks for, and how many are left', async () => {
    wideScreen()
    showRun(withVerdict(VERDICT_WARN))

    const panel = await screen.findByRole('region', { name: 'Verdict' })
    const badges = screen.getAllByTitle('A threshold rule was broken, but not on enough runs in a row yet to fail')
    expect(badges.map((badge) => badge.textContent)).toEqual(['Verdict: Warn', 'Warn'])
    const rows = within(within(panel).getByRole('table', { name: 'Threshold rules checked' })).getAllByRole('row')
    expect(rows[1]).toHaveTextContent(
      'p95 ≤ baseline + 10 %70.2 ms77.4 ms≤ 77.2 ms+7.21 ms (+10.3 %)WarnBroken on 1 of 2 runs in a row: fails if the next run breaks it too',
    )
    expect(rows[2]).toHaveTextContent(/Kept$/)
  })

  it('shows the count on the narrow cards too, and none for a rule that fails at once', async () => {
    showRun(withVerdict(VERDICT_WARN))

    const list = await screen.findByRole('list', { name: 'Threshold rules checked' })
    const [p95, errors] = within(list).getAllByRole('listitem')
    expect(p95).toHaveTextContent(/Broken on 1 of 2 runs in a row: fails if the next run breaks it too$/)
    expect(errors).not.toHaveTextContent('in a row')
  })

  // US-25: cards below md
  it('shows one card per rule on narrow screens', async () => {
    showRun(withVerdict(VERDICT_FAIL))

    const list = await screen.findByRole('list', { name: 'Threshold rules checked' })
    const [p95, errors] = within(list).getAllByRole('listitem')
    expect(p95).toHaveTextContent(
      'p95 ≤ baseline + 10 %BrokenBaseline value 70.2 ms · actual value 77.4 msLimit ≤ 77.2 ms · difference +7.21 ms (+10.3 %)',
    )
    expect(errors).toHaveTextContent('error rate ≤ baseline + 1 ppKept')
  })

  // RT-1: the verdict reaches the open page through the run's live stream
  it('waits for the verdict after the end and shows it when the stream brings it', async () => {
    showRun(ENDED)

    const panel = await screen.findByRole('region', { name: 'Verdict' })
    expect(panel).toHaveTextContent("Comparing the run with its scenario's baseline…")
    expect(screen.getByText('Verdict: Pending')).toBeInTheDocument()

    const source = await openedStream('/api/v1/runs/481/stream')
    source.open()
    const pass: RunVerdict = {
      ...VERDICT_FAIL,
      verdict: 'PASS',
      rules: VERDICT_FAIL.rules.map((rule) => ({ ...rule, status: 'PASS' as const, limit: 80 })),
    }
    source.emit('summary', withVerdict(pass))

    await waitFor(() =>
      expect(panel).toHaveTextContent(
        'Every threshold rule was kept compared with the baseline: All 2 rules were kept.',
      ),
    )
    expect(screen.getByText('Verdict: Pass')).toBeInTheDocument()
  })

  it('says why a run without a baseline was not compared, and how to set one', async () => {
    showRun(
      withVerdict({
        verdict: 'NO_BASELINE',
        reason:
          'The scenario has no baseline yet, so there is nothing to compare with. Set a COMPLETED run as its baseline; the runs after it are compared with it.',
        baselineId: null,
        baselineRunId: null,
        lastReportAt: '2026-11-30T10:02:04Z',
        computedAt: '2026-11-30T10:02:05Z',
        rules: [],
      }),
    )

    const panel = await screen.findByRole('region', { name: 'Verdict' })
    expect(screen.getByText('Verdict: No baseline')).toBeInTheDocument()
    expect(panel).toHaveTextContent('The scenario has no baseline yet, so there is nothing to compare with.')
    expect(panel).toHaveTextContent(
      'To compare the runs of Checkout API, a developer or admin opens a completed run of it and chooses Set as baseline (this run can be the one).',
    )
    expect(within(panel).getByRole('link', { name: 'threshold rules' })).toHaveAttribute('href', '/scenarios/12')
    expect(within(panel).queryByRole('table')).not.toBeInTheDocument()
    expect(within(panel).queryByRole('list')).not.toBeInTheDocument()
  })

  it('says why a cancelled run is ERROR', async () => {
    const cancelled = { ...COMPLETED, status: 'CANCELLED' as const, cancelledBy: 'dana' }
    showRun(
      withVerdict(
        {
          verdict: 'ERROR',
          reason:
            'The run was CANCELLED, so it is not compared with the baseline. Only a COMPLETED run gets PASS or FAIL.',
          baselineId: null,
          baselineRunId: null,
          lastReportAt: '2026-11-30T10:02:04Z',
          computedAt: '2026-11-30T10:02:05Z',
          rules: [],
        },
        cancelled,
      ),
    )

    const panel = await screen.findByRole('region', { name: 'Verdict' })
    expect(screen.getByText('Verdict: Error')).toBeInTheDocument()
    expect(panel).toHaveTextContent('The run was CANCELLED, so it is not compared with the baseline.')
    expect(panel).not.toHaveTextContent('Set as baseline')
  })

  // Decision of 11 Dec: runs that ended before verdicts existed get none
  it('says that a run from before verdicts has none', async () => {
    showRun({ ...ENDED, run: { ...COMPLETED, verdict: null }, verdict: null })

    const panel = await screen.findByRole('region', { name: 'Verdict' })
    expect(panel).toHaveTextContent(
      'No verdict: this run ended before runs were compared with their baseline automatically.',
    )
    expect(screen.queryByText(/^Verdict: /)).not.toBeInTheDocument()
  })

  it('shows no verdict panel while the run is going, only that it is pending', async () => {
    showRun(RUN_DETAILS)

    expect(
      await screen.findByTitle('The run is compared with its baseline about a second after it ends'),
    ).toHaveTextContent('Verdict: Pending')
    expect(screen.queryByRole('region', { name: 'Verdict' })).not.toBeInTheDocument()
  })

  // RT-2: a viewer sees the same verdict (it holds no logins)
  it('shows a viewer the same verdict', async () => {
    showRun(withVerdict(VERDICT_FAIL), VIEWER)

    const list = await screen.findByRole('list', { name: 'Threshold rules checked' })
    expect(within(list).getAllByRole('listitem')).toHaveLength(2)
  })
})
