import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it } from 'vitest'
import type { AuditEntry } from '../audit/api.ts'
import { endOfDay, formatDateTime, startOfDay } from '../format.ts'
import { ADMIN, DEVELOPER, json, signedInAs } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'

const narrowScreen = window.matchMedia

function wideScreen() {
  window.matchMedia = (query: string) => ({ ...narrowScreen(query), matches: true })
}

afterEach(() => {
  window.matchMedia = narrowScreen
})

const REFUSED: AuditEntry = {
  id: 812,
  at: '2026-12-03T10:15:30Z',
  action: 'run.refused',
  actorKind: 'USER',
  actor: 'dana',
  ip: '203.0.113.7',
  details: { reason: 'max_rps', requested: 2000, limit: 1000 },
}

const STARTED: AuditEntry = {
  id: 811,
  at: '2026-12-03T10:14:00Z',
  action: 'run.started',
  actorKind: 'USER',
  actor: 'dana',
  ip: '203.0.113.7',
  details: { run: 481, host: 'demo-target' },
}

const SIGN_IN_FAILED: AuditEntry = {
  id: 810,
  at: '2026-12-03T10:13:00Z',
  action: 'auth.sign_in_failed',
  actorKind: 'ANONYMOUS',
  actor: 'dnaa',
  ip: '203.0.113.7',
  details: { reason: 'bad_credentials' },
}

const PURGED: AuditEntry = {
  id: 809,
  at: '2026-12-03T03:00:00Z',
  action: 'audit.purged',
  actorKind: 'SYSTEM',
  actor: null,
  ip: null,
  details: { deleted: 12 },
}

const page = (items: AuditEntry[], total = items.length) => json(200, { items, page: 0, size: 50, total })

const actions = () => json(200, ['audit.purged', 'auth.sign_in_failed', 'run.refused', 'run.started'])

describe('AuditPage', () => {
  it('lists entries newest first with action, who, address and details', async () => {
    signedInAs(ADMIN, {
      'GET /api/v1/admin/audit': () => page([REFUSED, STARTED, SIGN_IN_FAILED, PURGED]),
      'GET /api/v1/admin/audit/actions': actions,
    })
    renderRoute('/audit')

    const list = await screen.findByRole('list', { name: 'Audit entries' })
    const [refused, started, failed, purged] = within(list).getAllByRole('listitem')
    expect(within(refused!).getByText('Run refused')).toBeInTheDocument()
    expect(within(refused!).getByRole('button', { name: 'dana' })).toBeInTheDocument()
    expect(within(refused!).getByText('from 203.0.113.7')).toBeInTheDocument()
    expect(within(refused!).getByText('reason')).toBeInTheDocument()
    expect(within(refused!).getByText('max_rps')).toBeInTheDocument()
    expect(within(refused!).getByText('2000')).toBeInTheDocument()
    expect(within(started!).getByRole('link', { name: '#481' })).toHaveAttribute('href', '/runs/481')
    expect(within(failed!).getByText('Sign-in failed')).toBeInTheDocument()
    expect(within(failed!).getByText(/\(not signed in\)/)).toBeInTheDocument()
    expect(within(purged!).getByText('System')).toBeInTheDocument()
    expect(within(purged!).getByText('Old entries deleted')).toBeInTheDocument()
    expect(screen.getByText('4 entries')).toBeInTheDocument()
  })

  it('shows a table on wide screens', async () => {
    wideScreen()
    signedInAs(ADMIN, {
      'GET /api/v1/admin/audit': () => page([REFUSED]),
      'GET /api/v1/admin/audit/actions': actions,
    })
    renderRoute('/audit')

    const table = await screen.findByRole('table', { name: 'Audit entries' })
    const rows = within(table).getAllByRole('row')
    expect(rows[0]!.textContent).toBe('TimeActionWhoAddressDetails')
    expect(rows[1]!.textContent).toMatch(/Run refuseddana203\.0\.113\.7reasonmax_rpsrequested2000limit1000$/)
  })

  it('shows only the limits that changed, and does not break a login (HE-09, HE-10)', async () => {
    wideScreen()
    const changed: AuditEntry = {
      id: 813,
      at: '2026-12-03T10:16:00Z',
      action: 'limits.changed',
      actorKind: 'USER',
      actor: 'admin',
      ip: '203.0.113.7',
      details: { maxRps: '1000->500', maxDurationSec: '1800->1800', k6Cpus: '1->1' },
    }
    signedInAs(ADMIN, {
      'GET /api/v1/admin/audit': () => page([changed]),
      'GET /api/v1/admin/audit/actions': actions,
    })
    renderRoute('/audit')

    const table = await screen.findByRole('table', { name: 'Audit entries' })
    const row = within(table).getAllByRole('row')[1]!
    expect(row.textContent).toMatch(/maxRps1000->500$/)
    expect(within(row).queryByText('maxDurationSec')).not.toBeInTheDocument()
    expect(within(row).getByRole('button', { name: 'admin' }).closest('td')).toHaveStyle({ minWidth: '12ch' })
  })

  it('shows timestamps in the details in local time, like the Time column (HE-26)', async () => {
    const created: AuditEntry = {
      id: 814,
      at: '2026-12-31T17:10:51Z',
      action: 'token.created',
      actorKind: 'USER',
      actor: 'admin',
      ip: null,
      details: { name: 'ci', expiresAt: '2027-03-31T17:10:51.591922Z' },
    }
    signedInAs(ADMIN, {
      'GET /api/v1/admin/audit': () => page([created]),
      'GET /api/v1/admin/audit/actions': actions,
    })
    renderRoute('/audit')

    expect(await screen.findByText(formatDateTime('2027-03-31T17:10:51.591922Z'))).toBeInTheDocument()
    expect(screen.queryByText(/591922Z/)).not.toBeInTheDocument()
  })

  it('filters by action, and the filter is in the address', async () => {
    const api = signedInAs(ADMIN, {
      'GET /api/v1/admin/audit': () => page([]),
      'GET /api/v1/admin/audit/actions': actions,
    })
    const { router } = renderRoute('/audit')
    const user = userEvent.setup()
    expect(await screen.findByText('No entries yet')).toBeInTheDocument()

    await user.click(screen.getByRole('combobox', { name: 'Action' }))
    await user.click(await screen.findByRole('option', { name: 'Run refused', hidden: true }))

    expect(await screen.findByText('No entries match these filters')).toBeInTheDocument()
    expect(router.state.location.search).toBe('?action=run.refused')
    const last = api.callsTo('GET /api/v1/admin/audit').at(-1)!
    expect(new URL(last.url).searchParams.get('action')).toBe('run.refused')
  })

  it('filters by a login typed in or clicked, and clears the filters', async () => {
    const api = signedInAs(ADMIN, {
      'GET /api/v1/admin/audit': () => page([REFUSED]),
      'GET /api/v1/admin/audit/actions': actions,
    })
    const { router } = renderRoute('/audit')
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: 'dana' }))
    expect(router.state.location.search).toBe('?actor=dana')
    expect(screen.getByRole('textbox', { name: 'User (exact login)' })).toHaveValue('dana')

    const field = screen.getByRole('textbox', { name: 'User (exact login)' })
    await user.clear(field)
    await user.type(field, 'vera{Enter}')
    expect(router.state.location.search).toBe('?actor=vera')
    expect(new URL(api.callsTo('GET /api/v1/admin/audit').at(-1)!.url).searchParams.get('actor')).toBe('vera')

    await user.click(screen.getByRole('button', { name: 'Clear filters' }))
    expect(router.state.location.search).toBe('')
    expect(screen.getByRole('textbox', { name: 'User (exact login)' })).toHaveValue('')
  })

  it('sends whole local days as the time range', async () => {
    const api = signedInAs(ADMIN, {
      'GET /api/v1/admin/audit': () => page([]),
      'GET /api/v1/admin/audit/actions': actions,
    })
    renderRoute('/audit?from=2026-12-01&to=2026-12-03')
    await screen.findByText('No entries match these filters')

    const query = new URL(api.callsTo('GET /api/v1/admin/audit').at(-1)!.url).searchParams
    expect(query.get('from')).toBe(startOfDay('2026-12-01'))
    expect(query.get('to')).toBe(endOfDay('2026-12-03'))
    expect(new Date(query.get('to')!).getTime() - new Date(query.get('from')!).getTime()).toBeGreaterThanOrEqual(
      3 * 24 * 3600 * 1000 - 3600 * 1000,
    )
  })

  it('pages through 50 entries at a time', async () => {
    const api = signedInAs(ADMIN, {
      'GET /api/v1/admin/audit': () => page([REFUSED], 120),
      'GET /api/v1/admin/audit/actions': actions,
    })
    const { router } = renderRoute('/audit')
    const user = userEvent.setup()

    await user.click(await screen.findByRole('button', { name: '3' }))

    expect(router.state.location.search).toBe('?page=3')
    const query = new URL(api.callsTo('GET /api/v1/admin/audit').at(-1)!.url).searchParams
    expect(query.get('page')).toBe('2')
    expect(query.get('size')).toBe('50')
  })

  it('tells other roles that only administrators see it, without asking the server', async () => {
    const api = signedInAs(DEVELOPER)
    renderRoute('/audit')

    expect(await screen.findByText('Administrators only')).toBeInTheDocument()
    expect(api.callsTo('GET /api/v1/admin/audit')).toHaveLength(0)
  })

  it('is in the navigation for admins only', async () => {
    signedInAs(ADMIN, { 'GET /api/v1/scenarios': () => json(200, []) })
    const admin = renderRoute('/scenarios')
    expect(await screen.findByRole('link', { name: 'Audit log' })).toHaveAttribute('href', '/audit')
    admin.unmount()

    signedInAs(DEVELOPER, { 'GET /api/v1/scenarios': () => json(200, []) })
    renderRoute('/scenarios')
    expect(await screen.findByRole('link', { name: 'Settings' })).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: 'Audit log' })).not.toBeInTheDocument()
  })
})
