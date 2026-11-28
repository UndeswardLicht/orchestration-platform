import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { CSRF_TOKEN, DEVELOPER, json, problem, signedInAs, VIEWER, type FakeRoutes } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { onlineWorker, RUN_DETAILS } from '../test/runs.ts'
import { CHECKOUT } from '../test/scenarios.ts'

const VERSIONS = [
  { id: 32, version: 2, sha256: 'b'.repeat(64), createdBy: 'dana', createdAt: '2026-11-27T10:15:00Z' },
  { id: 31, version: 1, sha256: 'a'.repeat(64), createdBy: 'dana', createdAt: '2026-11-26T09:30:00Z' },
]

function launchApi(routes: FakeRoutes = {}, workers = [onlineWorker(3), onlineWorker(4)]) {
  return signedInAs(DEVELOPER, {
    'GET /api/v1/scenarios': () => json(200, [{ ...CHECKOUT, latestVersion: 2 }]),
    'GET /api/v1/scenarios/12/versions': () => json(200, VERSIONS),
    'GET /api/v1/workers': () => json(200, workers),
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
    expect(screen.getByText('Each worker runs 100 VUs for 1 min.')).toBeInTheDocument()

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
    expect(screen.getByText('Each worker starts 400 iterations/s with 20 VUs prepared for 1 min 30 s.')).toBeInTheDocument()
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

  it('shows why the server refused the target next to the field', async () => {
    launchApi({
      'POST /api/v1/runs': () =>
        json(400, {
          status: 400,
          detail: 'Validation failed',
          errors: [
            {
              field: 'targetUrl',
              message: "host 'example.com' may not be load-tested. Allowed for now: demo-target. An administrator can add hosts (LTP_RUN_ALLOWED_HOSTS)",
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

    expect(await screen.findByText(/^Host 'example.com' may not be load-tested/)).toBeInTheDocument()
    expect(router.state.location.pathname).toBe('/runs/new')
  })

  it('shows a worker shortage at the workers field', async () => {
    const detail = '2 workers were requested, but only 1 is free (ONLINE and not running another test). Start more workers or ask for fewer.'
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

    expect(await screen.findByRole('link', { name: 'Create your first scenario' })).toHaveAttribute('href', '/scenarios/new')
  })

  it('tells a viewer that the role cannot start runs', async () => {
    signedInAs(VIEWER)
    renderRoute('/runs/new')

    expect(await screen.findByText('Your role (VIEWER) can view runs but not start them.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Start run' })).not.toBeInTheDocument()
  })
})
