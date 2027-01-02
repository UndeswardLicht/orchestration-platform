import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { CreatedToken, TokenView } from '../tokens/api.ts'
import { ADMIN, CSRF_TOKEN, DEVELOPER, json, noContent, problem, signedInAs, VIEWER } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'

const VALUE = 'ltp_4fQ9xZ2bK7mN1pR8sT3vW6yA0cE5gH2jL9nQ4rU7wXz'

const ACTIVE: TokenView = {
  id: 12,
  name: 'GitHub Actions: checkout-service',
  prefix: 'ltp_4fQ9xZ2b',
  status: 'ACTIVE',
  createdAt: '2026-12-10T09:00:00Z',
  expiresAt: '2027-03-10T09:00:00Z',
  lastUsedAt: '2026-12-10T09:42:00Z',
  revokedAt: null,
}

const REVOKED: TokenView = {
  id: 9,
  name: 'old laptop script',
  prefix: 'ltp_Tk2m8QvA',
  status: 'REVOKED',
  createdAt: '2026-11-20T15:00:00Z',
  expiresAt: null,
  lastUsedAt: null,
  revokedAt: '2026-12-09T17:30:00Z',
}

/** The list as the server holds it; mutations below change it like the Control Service would. */
function tokensApi(user = DEVELOPER, initial: TokenView[] = [ACTIVE, REVOKED], routes = {}) {
  let list = initial
  const api = signedInAs(user, {
    'GET /api/v1/tokens': () => json(200, list),
    ...routes,
  })
  return {
    ...api,
    set: (next: TokenView[]) => {
      list = next
    },
  }
}

function card(name: string) {
  return screen.getByRole('listitem', { name })
}

describe('TokensPage', () => {
  // US-24: create → the token is shown once, with a copy button, and the list shows only its prefix
  it('creates a token, shows it once with a copy button and lists it by its prefix', async () => {
    const fresh: TokenView = { ...ACTIVE, id: 13, name: 'nightly smoke', expiresAt: null, lastUsedAt: null }
    const api = tokensApi(DEVELOPER, [ACTIVE], {
      'POST /api/v1/tokens': () => {
        api.set([fresh, ACTIVE])
        return json(201, { value: VALUE, token: fresh } satisfies CreatedToken)
      },
    })
    renderRoute('/tokens')
    const user = userEvent.setup()

    await user.type(await screen.findByRole('textbox', { name: /^Name/ }), '  nightly smoke ')
    await user.click(screen.getByRole('combobox', { name: /^Expires after/ }))
    await user.click(await screen.findByRole('option', { name: 'No expiry', hidden: true }))
    await user.click(screen.getByRole('button', { name: 'Create token' }))

    expect(await screen.findByTestId('new-token')).toHaveTextContent(VALUE)
    expect(screen.getByText(/It is shown only this once/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Copy the token' })).toBeInTheDocument()
    // HE-23: what to do with it in a pipeline
    expect(screen.getByText('scripts/ltp-gate.sh')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'API documentation' })).toHaveAttribute('href', '/swagger-ui/index.html')
    const [post] = api.callsTo('POST /api/v1/tokens')
    expect(post.headers.get('X-XSRF-TOKEN')).toBe(CSRF_TOKEN)
    expect(await post.json()).toEqual({ name: 'nightly smoke', expiry: 'NEVER' })

    const listed = await screen.findByRole('listitem', { name: 'nightly smoke' })
    expect(within(listed).getByText('ltp_4fQ9xZ2b…')).toBeInTheDocument()
    expect(within(listed).getByText(/never expires · never used/)).toBeInTheDocument()
    expect(within(listed).queryByText(VALUE)).not.toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'I have copied it' }))
    expect(screen.queryByTestId('new-token')).not.toBeInTheDocument()
    expect(screen.queryByText(VALUE)).not.toBeInTheDocument()
  })

  it('offers 90 days by default and sends it', async () => {
    const api = tokensApi(DEVELOPER, [], {
      'POST /api/v1/tokens': () => json(201, { value: VALUE, token: ACTIVE } satisfies CreatedToken),
    })
    renderRoute('/tokens')
    const user = userEvent.setup()

    expect(await screen.findByRole('combobox', { name: /^Expires after/ })).toHaveValue('90 days')
    expect(screen.getByRole('button', { name: 'Create token' })).toBeDisabled()
    await user.type(screen.getByRole('textbox', { name: /^Name/ }), 'ci')
    await user.click(screen.getByRole('button', { name: 'Create token' }))

    await screen.findByTestId('new-token')
    expect(await api.callsTo('POST /api/v1/tokens')[0].json()).toEqual({ name: 'ci', expiry: 'DAYS_90' })
  })

  it('shows the server’s field error next to the name', async () => {
    tokensApi(DEVELOPER, [], {
      'POST /api/v1/tokens': () =>
        json(400, {
          type: 'about:blank',
          status: 400,
          detail: 'Validation failed',
          errors: [{ field: 'name', message: 'must have at most 100 characters' }],
        }),
    })
    renderRoute('/tokens')
    const user = userEvent.setup()

    await user.type(await screen.findByRole('textbox', { name: /^Name/ }), 'x')
    await user.click(screen.getByRole('button', { name: 'Create token' }))

    expect(await screen.findByText('Must have at most 100 characters.')).toBeInTheDocument()
    expect(screen.queryByTestId('new-token')).not.toBeInTheDocument()
  })

  it('limits the name to 100 characters while typing', async () => {
    tokensApi(DEVELOPER, [])
    renderRoute('/tokens')
    expect(await screen.findByRole('textbox', { name: /^Name/ })).toHaveAttribute('maxlength', '100')
  })

  // US-24 AC (UI part): revoke asks first, then the token is listed as REVOKED and cannot be revoked again
  it('revokes a token after a confirmation', async () => {
    const api = tokensApi(DEVELOPER, [ACTIVE, REVOKED], {
      'DELETE /api/v1/tokens/12': () => {
        api.set([{ ...ACTIVE, status: 'REVOKED', revokedAt: '2026-12-10T10:00:00Z' }, REVOKED])
        return noContent()
      },
    })
    renderRoute('/tokens')
    const user = userEvent.setup()

    const active = await screen.findByRole('listitem', { name: ACTIVE.name })
    expect(within(active).getByText('ACTIVE')).toBeInTheDocument()
    expect(within(card(REVOKED.name)).queryByRole('button', { name: 'Revoke' })).not.toBeInTheDocument()

    await user.click(within(active).getByRole('button', { name: 'Revoke' }))
    expect(within(card(ACTIVE.name)).getByText(/gets 401 from its next call on/)).toBeInTheDocument()
    await user.click(within(card(ACTIVE.name)).getByRole('button', { name: 'Keep it' }))
    expect(api.callsTo('DELETE /api/v1/tokens/12')).toHaveLength(0)

    await user.click(within(card(ACTIVE.name)).getByRole('button', { name: 'Revoke' }))
    await user.click(within(card(ACTIVE.name)).getByRole('button', { name: 'Revoke token' }))

    expect(await within(card(ACTIVE.name)).findByText('REVOKED')).toBeInTheDocument()
    expect(api.callsTo('DELETE /api/v1/tokens/12')[0].headers.get('X-XSRF-TOKEN')).toBe(CSRF_TOKEN)
    expect(within(card(ACTIVE.name)).queryByRole('button', { name: 'Revoke' })).not.toBeInTheDocument()
  })

  it('shows when a token expired, was last used and was revoked', async () => {
    tokensApi(DEVELOPER, [{ ...ACTIVE, status: 'EXPIRED', expiresAt: '2026-12-01T09:00:00Z' }, REVOKED])
    renderRoute('/tokens')

    const expired = await screen.findByRole('listitem', { name: ACTIVE.name })
    expect(within(expired).getByText('EXPIRED')).toBeInTheDocument()
    expect(within(expired).getByText(/expired .* · last used/)).toBeInTheDocument()
    expect(within(expired).queryByRole('button', { name: 'Revoke' })).not.toBeInTheDocument()
    expect(within(card(REVOKED.name)).getByText(/never expires · never used · revoked/)).toBeInTheDocument()
  })

  it('explains what to do when there are no tokens yet', async () => {
    tokensApi(ADMIN, [])
    renderRoute('/tokens')
    expect(await screen.findByText('No API tokens yet')).toBeInTheDocument()
  })

  it('offers to try again when the list does not load', async () => {
    let fail = true
    signedInAs(DEVELOPER, {
      'GET /api/v1/tokens': () => (fail ? problem(500, 'boom') : json(200, [ACTIVE])),
    })
    renderRoute('/tokens')
    const user = userEvent.setup()

    expect(await screen.findByText('Could not load your API tokens')).toBeInTheDocument()
    fail = false
    await user.click(screen.getByRole('button', { name: 'Try again' }))
    expect(await screen.findByRole('listitem', { name: ACTIVE.name })).toBeInTheDocument()
  })

  it('tells a viewer that viewers have no tokens, without asking the server', async () => {
    const api = tokensApi(VIEWER)
    renderRoute('/tokens')

    expect(await screen.findByText('No API tokens for viewers')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Create token' })).not.toBeInTheDocument()
    expect(api.callsTo('GET /api/v1/tokens')).toHaveLength(0)
  })

  it('is in the navigation for developers and admins, not for viewers', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/scenarios': () => json(200, []) })
    const developer = renderRoute('/scenarios')
    expect(await screen.findByRole('link', { name: 'API tokens' })).toHaveAttribute('href', '/tokens')
    developer.unmount()

    signedInAs(ADMIN, { 'GET /api/v1/scenarios': () => json(200, []) })
    const admin = renderRoute('/scenarios')
    expect(await screen.findByRole('link', { name: 'API tokens' })).toBeInTheDocument()
    admin.unmount()

    signedInAs(VIEWER, { 'GET /api/v1/scenarios': () => json(200, []) })
    renderRoute('/scenarios')
    expect(await screen.findByRole('link', { name: 'Settings' })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'API tokens' })).not.toBeInTheDocument()
  })
})
