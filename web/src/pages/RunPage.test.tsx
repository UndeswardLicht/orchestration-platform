import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { RunDetails } from '../runs/api.ts'
import { DEVELOPER, VIEWER, json, problem, signedInAs } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { formatTime } from '../format.ts'
import { REASSIGNED_DETAILS, RUN, RUN_DETAILS, SECONDS } from '../test/runs.ts'
import { openedStream } from '../test/eventSource.ts'

const STREAM = '/api/v1/runs/481/stream'

describe('RunPage', () => {
  it('shows every parameter of the run and which worker runs which segment', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, RUN_DETAILS) })
    renderRoute('/runs/481')

    expect(await screen.findByRole('heading', { name: 'Run #481' })).toBeInTheDocument()
    expect(screen.getAllByText('RUNNING').length).toBeGreaterThan(0)
    expect(screen.getByRole('link', { name: 'Checkout API v1' })).toHaveAttribute('href', '/scenarios/12?version=1')
    expect(screen.getByText('http://demo-target:8090')).toBeInTheDocument()
    expect(screen.getByText('200 VUs')).toBeInTheDocument()
    expect(screen.getByText('2 (100 VUs each)')).toBeInTheDocument()
    expect(screen.getByText('2 min')).toBeInTheDocument()
    // US-22: the limit the run started with, split over its workers
    expect(screen.getByText('1 000 requests/s (500 per worker)')).toBeInTheDocument()
    // US-08: the k6 resources the run started with
    expect(screen.getByText('1 CPU and 512 MB on each worker')).toBeInTheDocument()
    expect(screen.getByText('10 s, left out of the results')).toBeInTheDocument()

    const segments = screen.getByRole('list', { name: 'Segments' })
    const [first, second] = within(segments).getAllByRole('listitem')
    expect(within(first!).getByText('Segment 1 (0:1/2)')).toBeInTheDocument()
    expect(within(first!).getByText('Worker worker-1')).toBeInTheDocument()
    // US-05: each worker's share of the load and of the request cap
    expect(within(first!).getByText('Load 100 VUs, at most 500 requests/s')).toBeInTheDocument()
    // T-05: what each worker reported so far
    expect(within(first!).getByText('Reported 58 s · peak 100 VUs · 5 812 requests, 3 failed')).toBeInTheDocument()
    expect(within(second!).getByText('No metrics reported yet')).toBeInTheDocument()
    expect(within(second!).getByText('Segment 2 (1/2:1)')).toBeInTheDocument()
  })

  // US-05: k6 gives the first workers the remainder; an arrival rate is not rounded
  it('shows the exact share of every segment', async () => {
    const segment = RUN_DETAILS.segments[0]!
    const details: RunDetails = {
      run: { ...RUN, profile: { type: 'constant-arrival-rate', rate: 10, preAllocatedVus: 6, maxVus: 10 }, workers: 4 },
      cancelledWithTarget: false,
      segments: [
        {
          ...segment,
          index: 0,
          segment: '0:1/4',
          load: { type: 'constant-arrival-rate', rate: 2.5, preAllocatedVus: 2, maxVus: 3 },
          rpsLimit: 250,
        },
        {
          ...segment,
          index: 3,
          segment: '3/4:1',
          load: { type: 'constant-arrival-rate', rate: 2.5, preAllocatedVus: 1, maxVus: 2 },
          rpsLimit: null,
        },
      ],
    }
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, details) })
    renderRoute('/runs/481')

    expect(await screen.findByText('4 (2.5 iterations/s each)')).toBeInTheDocument()
    const [first, last] = within(screen.getByRole('list', { name: 'Segments' })).getAllByRole('listitem')
    expect(within(first!).getByText('Load 2.5 iterations/s (2–3 VUs), at most 250 requests/s')).toBeInTheDocument()
    expect(within(last!).getByText('Load 2.5 iterations/s (1–2 VUs)')).toBeInTheDocument()
  })

  // US-10: the run's numbers from all workers' merged digests, over its steady seconds
  it('shows the results so far while the run is going', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, RUN_DETAILS) })
    renderRoute('/runs/481')

    const results = await screen.findByRole('region', { name: 'Results' })
    expect(within(results).getByText('So far')).toBeInTheDocument()
    const tile = (label: string) => within(results).getByText(label).parentElement!
    expect(within(tile('p95')).getByText('77.4 ms')).toBeInTheDocument()
    expect(within(tile('p99')).getByText('302 ms')).toBeInTheDocument()
    expect(within(tile('Median')).getByText('38.2 ms')).toBeInTheDocument()
    expect(within(tile('Requests/s')).getByText('398.6')).toBeInTheDocument()
    expect(within(tile('Error rate')).getByText('0.2 %')).toBeInTheDocument()
    expect(within(tile('Error rate')).getByText('40 failed')).toBeInTheDocument()
    expect(within(tile('Slowest')).getByText('1 211 ms')).toBeInTheDocument()
    expect(
      within(results).getByText(/^Over 50 s, .* The first 10 s after every worker had started \(warm-up\)/),
    ).toBeInTheDocument()
    expect(within(results).queryByText(/^Partial/)).not.toBeInTheDocument()
  })

  // DEF-08: a run whose requests all failed looked like a fast, good run (green, p95 0 ms)
  it.each([
    [0, false],
    [0.099, false],
    [0.1, true],
    [1, true],
  ])('warns when a share of %s of the requests failed: %s', async (errorRate, warns) => {
    const failed = Math.round(errorRate * 1000)
    const details: RunDetails = {
      ...RUN_DETAILS,
      summary: { ...RUN_DETAILS.summary!, errorRate, requests: 1000, failed },
    }
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, details) })
    renderRoute('/runs/481')

    const results = await screen.findByRole('region', { name: 'Results' })
    const warning = within(results).queryByText(/of the requests failed$/)
    if (warns) {
      expect(warning).toBeInTheDocument()
      // the default text matcher turns the no-break space of "1 000" into a plain space
      expect(
        within(results).getByText(/ of 1 000 requests failed\. The response times below include/),
      ).toBeInTheDocument()
    } else {
      expect(warning).not.toBeInTheDocument()
    }
  })

  it('marks the results of a failed run as partial', async () => {
    const failed: RunDetails = {
      ...RUN_DETAILS,
      run: { ...RUN, status: 'FAILED', failureReason: 'k6 on worker', finishedAt: '2026-11-30T10:00:20Z' },
      summary: { ...RUN_DETAILS.summary!, done: true, partial: true, warmupLeftOut: false },
    }
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, failed) })
    renderRoute('/runs/481')

    const results = await screen.findByRole('region', { name: 'Results' })
    expect(within(results).getByText('Partial: the run did not complete')).toBeInTheDocument()
    expect(within(results).queryByText('So far')).not.toBeInTheDocument()
    expect(
      within(results).getByText(/The run ended before its warm-up was over, so all its seconds are counted\./),
    ).toBeInTheDocument()
  })

  // Found in the Sprint 3 exit demo: during its warm-up a running run said it had ended
  it('says the warm-up is not over yet while a run is in its first seconds', async () => {
    const early: RunDetails = {
      ...RUN_DETAILS,
      summary: { ...RUN_DETAILS.summary!, done: false, warmupLeftOut: false },
    }
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, early) })
    renderRoute('/runs/481')

    const results = await screen.findByRole('region', { name: 'Results' })
    expect(within(results).getByText('So far')).toBeInTheDocument()
    expect(
      within(results).getByText(/The warm-up is not over yet, so every second so far is counted\./),
    ).toBeInTheDocument()
    expect(within(results).queryByText(/The run ended/)).not.toBeInTheDocument()
  })

  // Found in the Sprint 2 exit demo: the final summary is stored just after the run ends
  it('keeps following after the end until the results are final', async () => {
    const ended = { ...RUN, status: 'COMPLETED' as const, finishedAt: '2026-11-30T10:02:04Z' }
    const notYet: RunDetails = { ...RUN_DETAILS, run: ended }
    const final: RunDetails = { ...RUN_DETAILS, run: ended, summary: { ...RUN_DETAILS.summary!, done: true } }
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, notYet),
      'GET /api/v1/runs/481/metrics': () => json(200, SECONDS),
    })
    renderRoute('/runs/481')

    const results = await screen.findByRole('region', { name: 'Results' })
    expect(within(results).getByText('So far')).toBeInTheDocument()
    // US-09: the server pushes the final summary over the run's live stream
    const source = await openedStream(STREAM)
    source.open()
    source.emit('summary', final)
    await waitFor(() => expect(within(results).queryByText('So far')).not.toBeInTheDocument())
  })

  it('says why a queued run has no results yet', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/482': () =>
        json(200, { ...RUN_DETAILS, run: { ...RUN, id: 482, status: 'QUEUED', startedAt: null }, summary: null }),
    })
    renderRoute('/runs/482')

    const results = await screen.findByRole('region', { name: 'Results' })
    expect(within(results).getByText(/^Results appear once every worker has started k6/)).toBeInTheDocument()
  })

  // Sprint item 7: latency and throughput charts, and every second as a table (their text alternative)
  it('shows the run second by second, with every second in a paged list', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, RUN_DETAILS),
      'GET /api/v1/runs/481/metrics': () => json(200, SECONDS),
    })
    renderRoute('/runs/481')
    const user = userEvent.setup()

    const section = await screen.findByRole('region', { name: 'Second by second' })
    expect(
      within(section).getByRole('img', {
        name: /^Response times per second: p50, p95 and p99 in ms over 70 seconds; highest p95 140 ms/,
      }),
    ).toBeInTheDocument()
    expect(
      within(section).getByRole('img', {
        name: /^Requests and failed requests per second over 70 seconds; at most 404 requests/,
      }),
    ).toBeInTheDocument()
    expect(
      within(section).getByText(/Shaded: the warm-up and the seconds after the planned duration/),
    ).toBeInTheDocument()

    const toggle = within(section).getByRole('button', { name: 'Show every second (70)' })
    expect(toggle).toHaveAttribute('aria-expanded', 'false')
    await user.click(toggle)
    expect(within(section).getByRole('button', { name: 'Hide every second' })).toHaveAttribute('aria-expanded', 'true')

    // Phone layout in jsdom: one card per second, 60 a page; time since every worker had started. The list unfolds
    // in an animation frame after the click, so it is waited for
    const list = await within(section).findByRole('list', { name: 'Every second' })
    const items = within(list).getAllByRole('listitem')
    expect(items).toHaveLength(60)
    expect(items[0]).toHaveTextContent('−0:01: p95 140 ms, p99 420 ms')
    expect(items[0]).toHaveTextContent('400 requests, 0 failed, 200 VUs, 2 workers')
    expect(items[31]).toHaveTextContent('0:30: p95 77 ms, p99 300 ms')
    expect(items[30]).toHaveTextContent('0:29:')
    expect(items[30]).toHaveTextContent('2 failed')

    await user.click(within(section).getByRole('button', { name: 'Page 2' }))
    const second = within(within(section).getByRole('list', { name: 'Every second' })).getAllByRole('listitem')
    expect(second).toHaveLength(10)
    expect(second[9]).toHaveTextContent('1:08:')
  })

  it('shows no chart while no second is written', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, RUN_DETAILS),
      'GET /api/v1/runs/481/metrics': () => json(200, []),
    })
    renderRoute('/runs/481')
    expect(await screen.findByRole('heading', { name: 'Run #481' })).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: 'Second by second' })).not.toBeInTheDocument()
  })

  it('says when the seconds cannot be loaded', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, RUN_DETAILS),
      'GET /api/v1/runs/481/metrics': () => json(500, { status: 500, detail: 'Database down' }),
    })
    renderRoute('/runs/481')

    expect(await screen.findByText('Could not load the seconds', {}, { timeout: 8000 })).toBeInTheDocument()
  })

  // US-03 acceptance criterion as the user sees it: QUEUED changes to RUNNING without reloading
  it('follows a queued run until it is running', async () => {
    const queued: RunDetails = { ...RUN_DETAILS, run: { ...RUN, status: 'QUEUED', startedAt: null } }
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, queued),
      'GET /api/v1/runs/481/metrics': () => json(200, SECONDS),
    })
    renderRoute('/runs/481')

    expect(await screen.findByText(/^Waiting until every worker has started k6/)).toBeInTheDocument()
    // US-09: the server pushes the new status over the run's live stream
    const source = await openedStream(STREAM)
    source.open()
    source.emit('status', RUN_DETAILS)
    expect(await screen.findByText(/^Every worker is generating load since/)).toBeInTheDocument()
  })

  it('shows why a run failed', async () => {
    const reason = "k6 on worker 'worker-2' (segment 2 of 2) ended with exit code 107: the script threw an error"
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () =>
        json(200, {
          ...RUN_DETAILS,
          run: { ...RUN, status: 'FAILED', failureReason: reason, finishedAt: '2026-11-30T10:00:40Z' },
        }),
    })
    renderRoute('/runs/481')

    const alert = await screen.findByRole('alert')
    expect(within(alert).getByText('The run failed')).toBeInTheDocument()
    expect(within(alert).getByText(reason)).toBeInTheDocument()
  })

  // DEF-14: nobody pressed Cancel, so the page says what happened
  it('says that a run was cancelled because its target was deleted', async () => {
    const run = {
      ...RUN,
      status: 'CANCELLED' as const,
      cancelledBy: 'dana',
      cancelRequestedAt: '2026-11-30T10:01:10Z',
      finishedAt: '2026-11-30T10:01:15Z',
    }
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, { ...RUN_DETAILS, run, cancelledWithTarget: true }),
    })
    renderRoute('/runs/481')

    expect(
      await screen.findByText(/^Cancelled because its target demo-target was deleted by dana .*Stopped /),
    ).toBeInTheDocument()
  })

  // T-15 (R-2)
  const K6_ERRORS = 'ReferenceError: settings is not defined\n  at script.js:2:11(11)'

  it('shows the script line and message that k6 reported for a failed run', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () =>
        json(200, {
          ...RUN_DETAILS,
          run: { ...RUN, status: 'FAILED', failureReason: 'exit code 107' },
          k6Errors: K6_ERRORS,
        }),
    })
    renderRoute('/runs/481')

    const alert = await screen.findByRole('alert')
    expect(within(alert).getByText('What k6 reported')).toBeInTheDocument()
    expect(within(alert).getByLabelText('Errors reported by k6').textContent).toBe(K6_ERRORS)
    expect(screen.queryByText('The script threw errors')).not.toBeInTheDocument()
  })

  it('explains the errors of a script in a run that k6 ended normally', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () =>
        json(200, { ...RUN_DETAILS, run: { ...RUN, status: 'COMPLETED' }, k6Errors: K6_ERRORS }),
    })
    renderRoute('/runs/481')

    expect(await screen.findByText('The script threw errors')).toBeInTheDocument()
    expect(screen.getByText(/this run did not fail, but its results may not show/)).toBeInTheDocument()
    expect(screen.getByLabelText('Errors reported by k6').textContent).toBe(K6_ERRORS)
    expect(screen.queryByText('The run failed')).not.toBeInTheDocument()
  })

  it.each(['RUNNING', 'COMPLETED'] as const)(
    'says nothing about script errors of a %s run without any',
    async (status) => {
      signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, { ...RUN_DETAILS, run: { ...RUN, status } }) })
      renderRoute('/runs/481')

      expect(await screen.findByRole('heading', { name: 'Run #481' })).toBeInTheDocument()
      expect(screen.queryByLabelText('Errors reported by k6')).not.toBeInTheDocument()
      expect(screen.queryByText('What k6 reported')).not.toBeInTheDocument()
    },
  )

  // US-04 acceptance criterion as the user sees it: Cancel, then CANCELLING, then CANCELLED without reloading
  it('cancels a running run after asking, and follows it until every worker has stopped', async () => {
    const cancelling = {
      ...RUN,
      status: 'CANCELLING' as const,
      cancelledBy: 'dana',
      cancelRequestedAt: '2026-11-30T10:01:10Z',
    }
    const cancelled = { ...cancelling, status: 'CANCELLED' as const, finishedAt: '2026-11-30T10:01:15Z' }
    let state: 'running' | 'cancelling' = 'running'
    const api = signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, { ...RUN_DETAILS, run: state === 'running' ? RUN : cancelling }),
      'POST /api/v1/runs/481/cancel': () => {
        state = 'cancelling'
        return json(202, cancelling)
      },
    })
    renderRoute('/runs/481')
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Cancel run' }))
    const dialog = await screen.findByRole('dialog', { name: 'Cancel run #481?' })
    expect(within(dialog).getByText(/Every worker stops k6 within 10 s/)).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Keep running' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(api.callsTo('POST /api/v1/runs/481/cancel')).toHaveLength(0)

    await user.click(screen.getByRole('button', { name: 'Cancel run' }))
    await user.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Cancel run' }))

    expect(
      await screen.findByText(/^Cancelled by dana .*Waiting until every worker has stopped k6/),
    ).toBeInTheDocument()
    expect(screen.getAllByText('CANCELLING').length).toBeGreaterThan(0)
    expect(screen.queryByRole('button', { name: 'Cancel run' })).not.toBeInTheDocument()
    expect(api.callsTo('POST /api/v1/runs/481/cancel')).toHaveLength(1)

    // US-09: the server pushes the end over the run's live stream once every worker has stopped
    const source = await openedStream(STREAM)
    source.open()
    source.emit('status', { ...RUN_DETAILS, run: cancelled })
    expect(await screen.findByText(/^Cancelled by dana .*Stopped /)).toBeInTheDocument()
    expect(screen.getAllByText('CANCELLED').length).toBeGreaterThan(0)
  })

  it('says why a cancel was refused', async () => {
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () => json(200, RUN_DETAILS),
      'POST /api/v1/runs/481/cancel': () =>
        problem(409, 'Run 481 has already ended (COMPLETED); only a QUEUED or RUNNING run can be cancelled.'),
    })
    renderRoute('/runs/481')
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'Cancel run' }))
    const dialog = await screen.findByRole('dialog')
    await user.click(within(dialog).getByRole('button', { name: 'Cancel run' }))

    expect(await within(dialog).findByRole('alert')).toHaveTextContent('Run 481 has already ended (COMPLETED)')
  })

  it('offers Cancel only to developers and admins, and only while the run is queued or running', async () => {
    signedInAs(VIEWER, { 'GET /api/v1/runs/481': () => json(200, RUN_DETAILS) })
    const viewer = renderRoute('/runs/481')
    expect(await screen.findByRole('heading', { name: 'Run #481' })).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Cancel run' })).not.toBeInTheDocument()
    viewer.unmount()

    const completed = { ...RUN, status: 'COMPLETED' as const, finishedAt: '2026-11-30T10:02:04Z' }
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, { ...RUN_DETAILS, run: completed }) })
    renderRoute('/runs/481')
    expect(await screen.findByText(/^Finished/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Cancel run' })).not.toBeInTheDocument()
  })

  it('names the workers that did not confirm the stop', async () => {
    const note = "Not confirmed within 10 s that k6 stopped on worker 'worker-2' (lost)."
    signedInAs(DEVELOPER, {
      'GET /api/v1/runs/481': () =>
        json(200, {
          ...RUN_DETAILS,
          run: {
            ...RUN,
            status: 'CANCELLED',
            failureReason: note,
            cancelledBy: 'vera',
            cancelRequestedAt: '2026-11-30T10:01:10Z',
            finishedAt: '2026-11-30T10:01:21Z',
          },
        }),
    })
    renderRoute('/runs/481')

    expect(await screen.findByText('Not every worker confirmed that k6 stopped')).toBeInTheDocument()
    expect(screen.getByText(note)).toBeInTheDocument()
    expect(screen.getByText(/^Cancelled by vera/)).toBeInTheDocument()
  })

  // US-07: a lost worker's segment was given to another worker
  it('says which worker took over and that the gap is left out of the results', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, REASSIGNED_DETAILS) })
    renderRoute('/runs/481')

    expect(await screen.findByText('A worker was replaced during this run')).toBeInTheDocument()
    // The badge's hint is on its root, around the label
    expect(screen.getByText('Reassigned').closest('[title]')).toHaveAttribute(
      'title',
      expect.stringContaining('given to another worker'),
    )
    const lostAt = formatTime('2026-11-30T10:00:48Z')
    expect(
      screen.getByText(
        `Segment 2: worker-2 was lost (no heartbeat) at ${lostAt}; worker-5 took over for the time left.`,
      ),
    ).toBeInTheDocument()

    const [first, second] = within(screen.getByRole('list', { name: 'Segments' })).getAllByRole('listitem')
    expect(within(second!).getByText('Worker worker-5')).toBeInTheDocument()
    expect(
      within(second!).getByText(`Attempt 2. Before: worker-2, lost (no heartbeat) at ${lostAt}`),
    ).toBeInTheDocument()
    expect(within(first!).queryByText(/^Attempt/)).not.toBeInTheDocument()

    const results = screen.getByRole('region', { name: 'Results' })
    expect(
      within(results).getByText(/5 s in which a lost worker had not been replaced yet are left out too\./),
    ).toBeInTheDocument()
  })

  it('shows a segment that ended early because its worker was lost near the end', async () => {
    const details: RunDetails = {
      ...RUN_DETAILS,
      run: { ...RUN, status: 'COMPLETED', reassigned: true, finishedAt: '2026-11-30T10:02:04Z' },
      segments: [
        { ...RUN_DETAILS.segments[0]!, status: 'FINISHED', finishedAt: '2026-11-30T10:02:04Z' },
        { ...RUN_DETAILS.segments[1]!, status: 'LOST', finishedAt: '2026-11-30T10:01:55Z' },
      ],
    }
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, details) })
    renderRoute('/runs/481')

    expect(
      await screen.findByText(/^Segment 2: worker-2 was lost at .*, so this part ended early\.$/),
    ).toBeInTheDocument()
    expect(screen.getByText('LOST').closest('[title]')).toHaveAttribute('title', expect.stringContaining('ended early'))
    expect(screen.getByText('Reassigned')).toBeInTheDocument()
  })

  // US-15: a pipeline starts runs with an API token; the run says so
  it.each([
    ['UI', 'web app'],
    ['API', 'API token'],
  ] as const)('says a run with source %s was started from the %s', async (source, label) => {
    const details: RunDetails = { ...RUN_DETAILS, run: { ...RUN, source } }
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, details) })
    renderRoute('/runs/481')

    expect(await screen.findByText(new RegExp(`^dana \\(${label}\\) on `))).toBeInTheDocument()
  })

  it('says when there is no such run', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/9': () => problem(404, 'No run with id 9') })
    renderRoute('/runs/9')

    expect(await screen.findByRole('heading', { name: 'Run not found' })).toBeInTheDocument()
  })
})
