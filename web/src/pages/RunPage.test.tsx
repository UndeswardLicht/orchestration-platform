import { screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { RunDetails } from '../runs/api.ts'
import { DEVELOPER, json, problem, signedInAs } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { RUN, RUN_DETAILS } from '../test/runs.ts'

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

  // US-03 acceptance criterion as the user sees it: QUEUED changes to RUNNING without reloading
  it('follows a queued run until it is running', async () => {
    let calls = 0
    const queued: RunDetails = { ...RUN_DETAILS, run: { ...RUN, status: 'QUEUED', startedAt: null } }
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/481': () => json(200, calls++ === 0 ? queued : RUN_DETAILS) })
    renderRoute('/runs/481')

    expect(await screen.findByText(/^Waiting until every worker has started k6/)).toBeInTheDocument()
    expect(await screen.findByText(/^Every worker is generating load since/, {}, { timeout: 4000 })).toBeInTheDocument()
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

  it('says when there is no such run', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/runs/9': () => problem(404, 'No run with id 9') })
    renderRoute('/runs/9')

    expect(await screen.findByRole('heading', { name: 'Run not found' })).toBeInTheDocument()
  })
})
