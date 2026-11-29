import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import { ADMIN, CSRF_TOKEN, DEVELOPER, json, signedInAs, VIEWER } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { LIMITS } from '../test/runs.ts'

async function setNumber(label: RegExp, value: string) {
  const user = userEvent.setup()
  const input = screen.getByRole('textbox', { name: label })
  await user.clear(input)
  await user.type(input, value)
}

describe('SettingsPage', () => {
  // US-22: an administrator sets the maximum request rate and duration per run; US-08: and the k6 resources
  it('lets an admin change the run limits', async () => {
    const api = signedInAs(ADMIN, {
      'GET /api/v1/settings/limits': () => json(200, LIMITS),
      'PUT /api/v1/settings/limits': async (request) => {
        const body = (await request.json()) as Record<string, number>
        return json(200, { ...body, updatedAt: '2026-11-30T08:00:00Z', updatedBy: 'admin' })
      },
    })
    renderRoute('/settings')
    const user = userEvent.setup()

    expect(await screen.findByRole('textbox', { name: /^Max requests per second/ })).toHaveValue('1 000')
    expect(screen.getByRole('heading', { name: 'Run limits' })).toBeInTheDocument()
    expect(screen.getByRole('textbox', { name: /^Max duration/ })).toHaveValue('1800')
    expect(screen.getByText('30 min')).toBeInTheDocument()
    expect(screen.getByRole('textbox', { name: /^k6 CPUs per worker/ })).toHaveValue('1')
    expect(screen.getByRole('textbox', { name: /^k6 memory per worker/ })).toHaveValue('512')
    expect(screen.getByRole('textbox', { name: /^Warm-up/ })).toHaveValue('10')
    expect(screen.getByText(/^Last changed by admin on /)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Save limits' })).toBeDisabled()

    await setNumber(/^Max requests per second/, '500')
    await setNumber(/^Max duration/, '900')
    await setNumber(/^k6 CPUs per worker/, '2.5')
    await setNumber(/^k6 memory per worker/, '1536')
    await setNumber(/^Warm-up/, '90')
    expect(screen.getByText('1 min 30 s, left out of the results')).toBeInTheDocument()
    expect(screen.getByText('15 min')).toBeInTheDocument()
    expect(screen.getByText('1.5 GB, no swap')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Save limits' }))

    expect(
      await screen.findByText(
        'At most 500 requests/s and 15 min per run; k6 gets 2.5 CPUs and 1.5 GB on each worker; warm-up 1 min 30 s. From the next run on.',
      ),
    ).toBeInTheDocument()
    const [put] = api.callsTo('PUT /api/v1/settings/limits')
    expect(put.headers.get('X-XSRF-TOKEN')).toBe(CSRF_TOKEN)
    expect(await put.json()).toEqual({ maxRps: 500, maxDurationSec: 900, k6Cpus: 2.5, k6MemoryMb: 1536, warmupSec: 90 })
    expect(screen.getByRole('textbox', { name: /^Max requests per second/ })).toHaveValue('500')
    expect(screen.getByRole('button', { name: 'Save limits' })).toBeDisabled()
  })

  it('refuses values out of range before sending', async () => {
    const api = signedInAs(ADMIN, { 'GET /api/v1/settings/limits': () => json(200, LIMITS) })
    renderRoute('/settings')
    const user = userEvent.setup()
    await screen.findByRole('textbox', { name: /^Max requests per second/ })

    await setNumber(/^Max requests per second/, '0')
    await setNumber(/^Max duration/, '5')
    await setNumber(/^k6 CPUs per worker/, '0.05')
    await setNumber(/^k6 memory per worker/, '100')
    await setNumber(/^Warm-up/, '601')
    await user.click(screen.getByRole('button', { name: 'Save limits' }))

    expect(screen.getByText('A whole number from 1 to 100 000.')).toBeInTheDocument()
    expect(screen.getByText('A whole number from 10 to 86 400.')).toBeInTheDocument()
    expect(screen.getByText('A number from 0.1 to 16, with at most two decimals.')).toBeInTheDocument()
    expect(screen.getByText('A whole number from 128 to 65 536.')).toBeInTheDocument()
    expect(screen.getByText('A whole number from 0 to 600.')).toBeInTheDocument()
    expect(api.callsTo('PUT /api/v1/settings/limits')).toHaveLength(0)
  })

  it('shows the field the server refused', async () => {
    signedInAs(ADMIN, {
      'GET /api/v1/settings/limits': () => json(200, LIMITS),
      'PUT /api/v1/settings/limits': () =>
        json(400, {
          status: 400,
          detail: 'Validation failed',
          errors: [{ field: 'maxRps', message: 'must be less than or equal to 100000' }],
        }),
    })
    renderRoute('/settings')
    const user = userEvent.setup()
    await screen.findByRole('textbox', { name: /^Max requests per second/ })

    await setNumber(/^Max requests per second/, '900')
    await user.click(screen.getByRole('button', { name: 'Save limits' }))

    expect(await screen.findByText('must be less than or equal to 100000')).toBeInTheDocument()
  })

  it.each([DEVELOPER, VIEWER])('shows the limits to a $role without a form', async (user) => {
    signedInAs(user, {
      'GET /api/v1/settings/limits': () => json(200, { ...LIMITS, updatedBy: null, updatedAt: '2026-11-20T00:00:00Z' }),
    })
    renderRoute('/settings')

    expect(await screen.findByText('1 000 per run')).toBeInTheDocument()
    expect(screen.getByText('30 min per run')).toBeInTheDocument()
    expect(screen.getByText('1 CPU per worker')).toBeInTheDocument()
    expect(screen.getByText('512 MB per worker')).toBeInTheDocument()
    expect(screen.getByText('10 s, left out of the results')).toBeInTheDocument()
    expect(screen.getByText('These are the defaults; no administrator has changed them yet.')).toBeInTheDocument()
    expect(screen.getByText('Only an administrator can change the limits.')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Save limits' })).not.toBeInTheDocument()
  })
})
