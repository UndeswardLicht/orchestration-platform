import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { CSRF_TOKEN, DEVELOPER, json, problem, signedInAs, VIEWER, type FakeRoutes } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { LIMITS, onlineWorker, RUN_DETAILS } from '../test/runs.ts'
import { CHECKOUT } from '../test/scenarios.ts'
import { DEMO_TARGET, failed, PENDING_TARGET } from '../test/targets.ts'

const VERSIONS = [
  { id: 32, version: 2, sha256: 'b'.repeat(64), createdBy: 'dana', createdAt: '2026-11-27T10:15:00Z' },
  { id: 31, version: 1, sha256: 'a'.repeat(64), createdBy: 'dana', createdAt: '2026-11-26T09:30:00Z' },
]

function launchApi(routes: FakeRoutes = {}, workers = [onlineWorker(3), onlineWorker(4)]) {
  return signedInAs(DEVELOPER, {
    'GET /api/v1/scenarios': () => json(200, [{ ...CHECKOUT, latestVersion: 2 }]),
    'GET /api/v1/scenarios/12/versions': () => json(200, VERSIONS),
    'GET /api/v1/workers': () => json(200, workers),
    'GET /api/v1/settings/limits': () => json(200, LIMITS),
    'GET /api/v1/targets': () => json(200, [DEMO_TARGET, failed(PENDING_TARGET)]),
    'POST /api/v1/runs': () => json(202, { runId: 481, status: 'QUEUED' }),
    'GET /api/v1/runs/481': () =>
      json(200, { ...RUN_DETAILS, run: { ...RUN_DETAILS.run, status: 'QUEUED', startedAt: null } }),
    ...routes,
  })
}

async function setNumber(label: RegExp, value: string) {
  const user = userEvent.setup()
  const input = screen.getByRole('textbox', { name: label })
  await user.clear(input)
  await user.type(input, value)
}

describe('LaunchRunPage', () => {
  // US-03: configure and start a run → it is QUEUED and the app shows it
  it('starts a run of the chosen scenario on the free workers and opens it', async () => {
    const api = launchApi()
    const { router } = renderRoute('/runs/new?scenario=12')
    const user = userEvent.setup()

    expect(await screen.findByDisplayValue('Checkout API')).toBeInTheDocument()
    expect(await screen.findByDisplayValue('Latest (v2)')).toBeInTheDocument()
    expect(screen.getByRole('textbox', { name: /Target URL/ })).toHaveValue('http://demo-target:8090')
    expect(await screen.findByText('2 free now')).toBeInTheDocument()
    await setNumber(/^Workers/, '2')
    await setNumber(/^Virtual users/, '200')
    expect(
      screen.getByText('Each worker runs 100 VUs for 1 min. k6 caps each worker at 500 requests/s.'),
    ).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Start run' }))

    expect(await screen.findByRole('heading', { name: 'Run #481' })).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/runs/481')
    const [post] = api.callsTo('POST /api/v1/runs')
    expect(post.headers.get('X-XSRF-TOKEN')).toBe(CSRF_TOKEN)
    expect(await post.json()).toEqual({
      scenarioId: 12,
      scenarioVersion: null,
      targetUrl: 'http://demo-target:8090',
      profile: { type: 'constant-vus', vus: 200 },
      durationSec: 60,
      workers: 2,
    })
  })

  it('sends an arrival-rate profile and a pinned version', async () => {
    const api = launchApi()
    renderRoute('/runs/new?scenario=12')
    const user = userEvent.setup()
    await screen.findByDisplayValue('Latest (v2)')

    await user.click(screen.getByRole('combobox', { name: 'Version' }))
    await user.click(await screen.findByRole('option', { name: 'v1', hidden: true }))
    await user.click(screen.getByText('Arrival rate'))
    await setNumber(/^Iterations per second/, '400')
    await setNumber(/^Prepared VUs/, '20')
    await setNumber(/^Duration/, '90')
    expect(
      screen.getByText(
        'Each worker starts 400 iterations/s with 20 VUs prepared for 1 min 30 s. k6 caps each worker at 1 000 requests/s.',
      ),
    ).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Start run' }))

    await screen.findByRole('heading', { name: 'Run #481' })
    expect(await api.callsTo('POST /api/v1/runs')[0].json()).toEqual({
      scenarioId: 12,
      scenarioVersion: 1,
      targetUrl: 'http://demo-target:8090',
      profile: { type: 'constant-arrival-rate', rate: 400, preAllocatedVus: 20, maxVus: null },
      durationSec: 90,
      workers: 1,
    })
  })

  it('checks the fields before sending: each worker needs a VU', async () => {
    const api = launchApi()
    renderRoute('/runs/new?scenario=12')
    const user = userEvent.setup()
    await screen.findByDisplayValue('Checkout API')

    await setNumber(/^Workers/, '3')
    await setNumber(/^Virtual users/, '2')
    await user.clear(screen.getByRole('textbox', { name: /Target URL/ }))
    await user.type(screen.getByRole('textbox', { name: /Target URL/ }), 'demo-target')
    await user.click(screen.getByRole('button', { name: 'Start run' }))

    expect(screen.getByText('At least 3, one per worker.')).toBeInTheDocument()
    expect(screen.getByText(/Start with http:\/\/ or https:\/\//)).toBeInTheDocument()
    expect(api.callsTo('POST /api/v1/runs')).toHaveLength(0)
  })

  // Defects of test cycle 1 (testing/execution/defects.md)
  it('DEF-02: keeps a duration of 0 and refuses it, instead of changing it to 1 s and starting', async () => {
    const api = launchApi()
    renderRoute('/runs/new?scenario=12')
    const user = userEvent.setup()
    await screen.findByDisplayValue('Checkout API')

    await setNumber(/^Duration/, '0')
    await user.click(screen.getByRole('textbox', { name: /Target URL/ }))
    expect(screen.getByRole('textbox', { name: /^Duration/ })).toHaveValue('0')
    await user.click(screen.getByRole('button', { name: 'Start run' }))

    expect(screen.getByText('At least 1 second.')).toBeInTheDocument()
    expect(api.callsTo('POST /api/v1/runs')).toHaveLength(0)
  })

  it('DEF-03: warns in the preview when there are fewer VUs than workers', async () => {
    launchApi()
    renderRoute('/runs/new?scenario=12')
    await screen.findByDisplayValue('Checkout API')

    await setNumber(/^Workers/, '4')
    await setNumber(/^Virtual users/, '3')

    expect(
      screen.getByText('Every worker needs at least one VU: use at least 4 VUs, or fewer workers.'),
    ).toBeInTheDocument()
    expect(screen.queryByText(/^Each worker runs/)).not.toBeInTheDocument()
    await setNumber(/^Virtual users/, '4')
    expect(screen.queryByText(/^Every worker needs/)).not.toBeInTheDocument()
  })

  it('DEF-04: treats a scenario parameter that is not a number as no scenario chosen', async () => {
    const api = launchApi()
    renderRoute('/runs/new?scenario=abc')
    const user = userEvent.setup()
    await screen.findByText('2 free now')

    await user.click(screen.getByRole('button', { name: 'Start run' }))

    expect(screen.getByText('Choose a scenario.')).toBeInTheDocument()
    expect(api.callsTo('POST /api/v1/runs')).toHaveLength(0)
  })

  it('DEF-05: says "1 VU", not "1 VUs"', async () => {
    launchApi()
    renderRoute('/runs/new?scenario=12')
    await screen.findByDisplayValue('Checkout API')

    await setNumber(/^Workers/, '2')
    await setNumber(/^Virtual users/, '2')

    expect(screen.getByText(/^Each worker runs 1 VU for 1 min\./)).toBeInTheDocument()
  })

  // US-22: the limits are shown before the start, and the form refuses what the server would refuse
  it('shows the limits per run and the request rate cap of each worker', async () => {
    launchApi({}, [onlineWorker(3), onlineWorker(4), onlineWorker(5)])
    renderRoute('/runs/new?scenario=12')

    expect(
      await screen.findByText(
        'Limits per run, set by an administrator: at most 1 000 requests/s and 30 min; k6 gets 1 CPU and 512 MB on each worker.',
      ),
    ).toBeInTheDocument()
    expect(screen.getByText('1 min · at most 30 min')).toBeInTheDocument()
    await setNumber(/^Workers/, '3')
    await setNumber(/^Virtual users/, '30')

    expect(
      screen.getByText('Each worker runs 10 VUs for 1 min. k6 caps each worker at 333–334 requests/s.'),
    ).toBeInTheDocument()
  })

  it('refuses a rate or a duration over the limits before sending', async () => {
    const api = launchApi()
    renderRoute('/runs/new?scenario=12')
    const user = userEvent.setup()
    await screen.findByText(/Limits per run/)

    await user.click(screen.getByText('Arrival rate'))
    await setNumber(/^Iterations per second/, '2000')
    await setNumber(/^Duration/, '1801')
    await user.click(screen.getByRole('button', { name: 'Start run' }))

    expect(
      screen.getByText(
        'At most 1 000: every iteration sends at least one request, and the limit is 1 000 requests/s per run.',
      ),
    ).toBeInTheDocument()
    expect(screen.getByText('At most 1 800 s (30 min), the limit per run.')).toBeInTheDocument()
    expect(api.callsTo('POST /api/v1/runs')).toHaveLength(0)
  })

  it('shows the limit the server named at the field', async () => {
    // The limits could not be loaded, so only the Control Service checks them
    launchApi({
      'GET /api/v1/settings/limits': () => problem(500, 'Unavailable'),
      'POST /api/v1/runs': () =>
        json(400, {
          status: 400,
          detail:
            'The run asks for 2000 requests/s, more than the limit of 1000 requests/s per run set by an administrator.',
          errors: [
            {
              field: 'profile.rate',
              message:
                'must be at most 1000 iterations/s: every iteration sends at least one request, and an administrator allows at most 1000 requests/s per run',
            },
          ],
          limit: { name: 'max_rps', value: 1000, requested: 2000 },
        }),
    })
    renderRoute('/runs/new?scenario=12')
    const user = userEvent.setup()
    await screen.findByDisplayValue('Checkout API')

    await user.click(screen.getByText('Arrival rate'))
    await setNumber(/^Iterations per second/, '2000')
    await user.click(screen.getByRole('button', { name: 'Start run' }))

    expect(await screen.findByText(/^Must be at most 1000 iterations\/s/)).toBeInTheDocument()
    expect(screen.queryByText(/Limits per run/)).not.toBeInTheDocument()
  })

  it('shows why the server refused the target next to the field', async () => {
    launchApi({
      'POST /api/v1/runs': () =>
        json(400, {
          status: 400,
          detail: 'Validation failed',
          errors: [
            {
              field: 'targetUrl',
              message:
                "host 'example.com' is not a verified target. Add it on the Targets page, publish its token as a file or DNS record to prove you control it, verify it, then start the run again.",
            },
          ],
        }),
    })
    const { router } = renderRoute('/runs/new?scenario=12')
    const user = userEvent.setup()
    await screen.findByDisplayValue('Checkout API')

    await user.clear(screen.getByRole('textbox', { name: /Target URL/ }))
    await user.type(screen.getByRole('textbox', { name: /Target URL/ }), 'https://example.com')
    await user.click(screen.getByRole('button', { name: 'Start run' }))

    expect(await screen.findByText(/^Host 'example.com' is not a verified target/)).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/runs/new')
  })

  // US-21: whether the host may be loaded shows before the start, with a way to the Targets page
  it('tells whether the host of the URL is a verified target', async () => {
    launchApi()
    const { router } = renderRoute('/runs/new?scenario=12')
    const user = userEvent.setup()
    const url = await screen.findByRole('textbox', { name: /Target URL/ })

    expect(await screen.findByText('demo-target is a verified target.')).toBeInTheDocument()

    await user.clear(url)
    await user.type(url, 'https://API.example.com:8443/v1')
    expect(await screen.findByText(/^api.example.com is added but not verified yet/)).toBeInTheDocument()

    await user.clear(url)
    await user.type(url, 'http://shop.example.com')
    expect(await screen.findByText(/^shop.example.com is not a verified target/)).toBeInTheDocument()
    await user.click(screen.getByRole('link', { name: 'Add it on the Targets page' }))
    expect(router.state.location.pathname).toBe('/targets')
    expect(router.state.location.search).toBe('?host=shop.example.com')
  })

  it('shows a worker shortage at the workers field', async () => {
    const detail =
      '2 workers were requested, but only 1 is free (ONLINE and not running another test). Start more workers or ask for fewer.'
    launchApi({ 'POST /api/v1/runs': () => problem(409, detail) })
    renderRoute('/runs/new?scenario=12')
    const user = userEvent.setup()
    await screen.findByDisplayValue('Checkout API')

    await setNumber(/^Workers/, '2')
    await user.click(screen.getByRole('button', { name: 'Start run' }))

    expect(await screen.findByText(detail)).toBeInTheDocument()
  })

  it('warns when no worker is free', async () => {
    launchApi({}, [onlineWorker(3, 'BUSY'), onlineWorker(4, 'LOST')])
    renderRoute('/runs/new?scenario=12')

    expect(await screen.findByText('No free worker')).toBeInTheDocument()
    expect(screen.getByText('0 free now')).toBeInTheDocument()
  })

  // US-08: the Control Service only books workers whose machine can give k6 its CPUs and memory
  it('does not count workers too small for the k6 resources as free', async () => {
    launchApi({ 'GET /api/v1/settings/limits': () => json(200, { ...LIMITS, k6Cpus: 4, k6MemoryMb: 8192 }) }, [
      onlineWorker(3),
      { ...onlineWorker(4), cpus: 8, memMb: 16384 },
    ])
    renderRoute('/runs/new?scenario=12')

    expect(await screen.findByText('1 free now (1 more too small for k6)')).toBeInTheDocument()
    expect(screen.getByText(/; k6 gets 4 CPUs and 8 GB on each worker\.$/)).toBeInTheDocument()
  })

  it('says why no worker is free when all are too small', async () => {
    launchApi({ 'GET /api/v1/settings/limits': () => json(200, { ...LIMITS, k6Cpus: 4, k6MemoryMb: 8192 }) })
    renderRoute('/runs/new?scenario=12')

    expect(await screen.findByText('No free worker')).toBeInTheDocument()
    expect(
      screen.getByText(/^The online workers have fewer CPUs or less memory than the 4 CPUs and 8 GB k6 gets\./),
    ).toBeInTheDocument()
    expect(screen.getByText('0 free now (2 more too small for k6)')).toBeInTheDocument()
  })

  it('asks for a scenario first', async () => {
    const api = launchApi()
    renderRoute('/runs/new')
    const user = userEvent.setup()
    await screen.findByText('2 free now')

    await user.click(screen.getByRole('button', { name: 'Start run' }))

    expect(screen.getByText('Choose a scenario.')).toBeInTheDocument()
    expect(api.callsTo('GET /api/v1/scenarios/0/versions')).toHaveLength(0)
  })

  it('points to creating a scenario when there is none', async () => {
    launchApi({ 'GET /api/v1/scenarios': () => json(200, []) })
    renderRoute('/runs/new')

    expect(await screen.findByRole('link', { name: 'Create your first scenario' })).toHaveAttribute(
      'href',
      '/scenarios/new',
    )
  })

  it('tells a viewer that the role cannot start runs', async () => {
    signedInAs(VIEWER)
    renderRoute('/runs/new')

    expect(await screen.findByText('Your role (VIEWER) can view runs but not start them.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Start run' })).not.toBeInTheDocument()
  })
})
