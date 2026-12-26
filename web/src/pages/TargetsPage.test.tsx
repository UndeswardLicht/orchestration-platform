import { screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'
import type { RunSummary } from '../runs/api.ts'
import type { TargetView } from '../targets/api.ts'
import { ADMIN, CSRF_TOKEN, DEVELOPER, json, noContent, problem, signedInAs, VIEWER } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { RUN } from '../test/runs.ts'
import { DEMO_TARGET, FAILED_ERROR, failed, PENDING_TARGET, proof, TOKEN, verified } from '../test/targets.ts'

/** The list as the server holds it; mutations below change it like the Control Service would. */
function targetsApi(user = DEVELOPER, initial: TargetView[] = [DEMO_TARGET, PENDING_TARGET], routes = {}) {
  let list = initial
  const api = signedInAs(user, {
    'GET /api/v1/targets': () => json(200, list),
    ...routes,
  })
  return {
    ...api,
    set: (next: TargetView[]) => {
      list = next
    },
  }
}

function card(host: string) {
  return screen.getByRole('listitem', { name: host })
}

describe('TargetsPage', () => {
  // US-21 AC: add a host → the token and both ways to publish it are shown
  it('adds a host and shows the token with the file addresses and the DNS record to publish', async () => {
    const created = { ...PENDING_TARGET, id: 9, host: 'shop.example.com', proof: proof('shop.example.com') }
    const api = targetsApi(DEVELOPER, [DEMO_TARGET], {
      'POST /api/v1/targets': () => {
        api.set([DEMO_TARGET, created])
        return json(201, created)
      },
    })
    renderRoute('/targets')
    const user = userEvent.setup()

    await user.type(await screen.findByRole('textbox', { name: /^Host/ }), 'https://Shop.example.com/cart')
    await user.click(screen.getByRole('button', { name: 'Add host' }))

    expect(await screen.findByText(/^Added shop.example.com/)).toBeInTheDocument()
    const [post] = api.callsTo('POST /api/v1/targets')
    expect(post.headers.get('X-XSRF-TOKEN')).toBe(CSRF_TOKEN)
    expect(await post.json()).toEqual({ host: 'https://Shop.example.com/cart' })

    const shop = await screen.findByRole('listitem', { name: 'shop.example.com' })
    expect(within(shop).getByText('PENDING')).toBeInTheDocument()
    expect(within(shop).getByText(`https://shop.example.com/.well-known/ltp-verification/${TOKEN}`)).toBeInTheDocument()
    expect(within(shop).getByText(`http://shop.example.com/.well-known/ltp-verification/${TOKEN}`)).toBeInTheDocument()
    expect(within(shop).getByText(TOKEN)).toBeInTheDocument()
    expect(within(shop).getByText('_ltp-challenge.shop.example.com')).toBeInTheDocument()
    expect(within(shop).getByText(`ltp-verify=${TOKEN}`)).toBeInTheDocument()
    expect(within(shop).getByRole('button', { name: 'Copy file content (the token)' })).toBeInTheDocument()
  })

  // US-21 AC: a failed check says what was found; publishing the token and checking again verifies the host
  it('shows why a check failed, then verifies the host', async () => {
    const api = targetsApi(DEVELOPER, [DEMO_TARGET, PENDING_TARGET], {
      'POST /api/v1/targets/7/verify': () => {
        const answer = api.callsTo('POST /api/v1/targets/7/verify').length === 1 ? failed() : verified()
        api.set([DEMO_TARGET, answer])
        return json(200, answer)
      },
    })
    renderRoute('/targets')
    const user = userEvent.setup()

    await user.click(await within(await findCard('api.example.com')).findByRole('button', { name: 'Verify now' }))
    expect(await within(card('api.example.com')).findByText('FAILED')).toBeInTheDocument()
    expect(
      within(card('api.example.com')).getByText(new RegExp(FAILED_ERROR.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'))),
    ).toBeInTheDocument()

    await user.click(within(card('api.example.com')).getByRole('button', { name: 'Verify now' }))
    expect(await within(card('api.example.com')).findByText('VERIFIED')).toBeInTheDocument()
    expect(within(card('api.example.com')).getByText(/verified on .* by DNS record/)).toBeInTheDocument()
    expect(within(card('api.example.com')).queryByText(TOKEN)).not.toBeInTheDocument()
    expect(within(card('api.example.com')).queryByRole('button', { name: 'File only' })).not.toBeInTheDocument()

    const calls = api.callsTo('POST /api/v1/targets/7/verify')
    expect(calls).toHaveLength(2)
    expect(new URL(calls[0].url).search).toBe('')
  })

  it('checks one method only when asked', async () => {
    const api = targetsApi(DEVELOPER, [PENDING_TARGET], {
      'POST /api/v1/targets/7/verify': () => {
        api.set([failed()])
        return json(200, failed())
      },
    })
    renderRoute('/targets')
    const user = userEvent.setup()

    await user.click(await within(await findCard('api.example.com')).findByRole('button', { name: 'File only' }))
    await within(card('api.example.com')).findByText('FAILED')
    await user.click(within(card('api.example.com')).getByRole('button', { name: 'DNS only' }))

    await expect.poll(() => api.callsTo('POST /api/v1/targets/7/verify').length).toBe(2)
    const [file, dns] = api.callsTo('POST /api/v1/targets/7/verify')
    expect(new URL(file.url).searchParams.get('method')).toBe('HTTP')
    expect(new URL(dns.url).searchParams.get('method')).toBe('DNS')
  })

  // D13: a failed re-check of a verified host only reports the error
  it('keeps a verified host verified when a re-check fails', async () => {
    targetsApi(ADMIN, [{ ...verified(PENDING_TARGET, 'HTTP'), lastError: 'HTTPS: status 404; HTTP: status 404' }])
    renderRoute('/targets')

    const target = await findCard('api.example.com')
    expect(within(target).getByText('VERIFIED')).toBeInTheDocument()
    expect(
      within(target).getByText(/The latest re-check failed; the host stays verified\. HTTPS: status 404/),
    ).toBeInTheDocument()
    expect(within(target).getByRole('button', { name: 'Check again' })).toBeInTheDocument()
  })

  it('explains a host that is already added', async () => {
    const detail =
      "Host 'demo-target' is already added (target 1). Verify it there, or ask the user who added it or an administrator."
    targetsApi(DEVELOPER, [DEMO_TARGET], { 'POST /api/v1/targets': () => problem(409, detail) })
    renderRoute('/targets')
    const user = userEvent.setup()

    await user.type(await screen.findByRole('textbox', { name: /^Host/ }), 'demo-target')
    await user.click(screen.getByRole('button', { name: 'Add host' }))

    expect(await screen.findByRole('alert')).toHaveTextContent(detail)
  })

  it('shows a wrong host next to the field', async () => {
    targetsApi(DEVELOPER, [], {
      'POST /api/v1/targets': () =>
        json(400, {
          status: 400,
          detail: 'Validation failed',
          errors: [{ field: 'host', message: 'is not a host name or IPv4 address' }],
        }),
    })
    renderRoute('/targets')
    const user = userEvent.setup()

    await user.type(await screen.findByRole('textbox', { name: /^Host/ }), 'bad_host!')
    await user.click(screen.getByRole('button', { name: 'Add host' }))

    expect(await screen.findByText('Is not a host name or IPv4 address.')).toBeInTheDocument()
    expect(screen.getByRole('textbox', { name: /^Host/ })).toHaveAttribute('aria-invalid', 'true')
  })

  // US-21 rights: the creator or an admin manages; a colleague sees the status but not the token
  it('shows another user’s host without its token or actions', async () => {
    targetsApi(DEVELOPER, [DEMO_TARGET, { ...PENDING_TARGET, createdBy: 'omar', canManage: false, proof: null }])
    renderRoute('/targets')

    const other = await findCard('api.example.com')
    expect(within(other).getByText(/Added by omar/)).toBeInTheDocument()
    expect(
      within(other).getByText(/Only the user who added this host, or an administrator, can verify it/),
    ).toBeInTheDocument()
    expect(within(other).queryByRole('button')).not.toBeInTheDocument()
    expect(within(card('demo-target')).queryByRole('button')).not.toBeInTheDocument()
  })

  it('lets a viewer read the list with masked logins, without the form', async () => {
    targetsApi(VIEWER, [{ ...DEMO_TARGET, createdBy: 'a***' }])
    renderRoute('/targets')

    expect(await screen.findByText(/Added by a\*\*\*/)).toBeInTheDocument()
    expect(screen.queryByRole('textbox', { name: /^Host/ })).not.toBeInTheDocument()
    expect(within(screen.getByRole('list', { name: 'Targets' })).queryByRole('button')).toBeNull()
  })

  // DEF-14: deleting a target cancels the tests that load it, so the confirmation names them first
  it('names the tests that a deletion cancels, and only those', async () => {
    const page = (...items: RunSummary[]) => json(200, { items, page: 0, size: 100, total: items.length })
    const on = (id: number, targetUrl: string): RunSummary => ({ ...RUN, id, targetUrl, startedBy: 'dana' })
    targetsApi(DEVELOPER, [DEMO_TARGET, PENDING_TARGET], {
      'GET /api/v1/runs': (request: Request) =>
        new URL(request.url).searchParams.get('status') === 'RUNNING'
          ? page(on(12, 'https://API.example.com:8443/shop'), on(13, 'http://demo-target:8090'))
          : page(on(14, 'http://api.example.com')),
    })
    renderRoute('/targets')
    const target = await findCard('api.example.com')
    await userEvent.setup().click(within(target).getByRole('button', { name: 'Delete' }))

    expect(
      await within(target).findByText('2 tests are loading this host now. They are cancelled:'),
    ).toBeInTheDocument()
    const listed = within(target).getByRole('list', { name: 'Tests that are cancelled' })
    expect(within(listed).getAllByRole('listitem')).toHaveLength(2)
    expect(within(listed).getByRole('link', { name: 'Run #12' })).toHaveAttribute('href', '/runs/12')
    expect(within(listed).getAllByText(/started by dana/)).toHaveLength(2)
    expect(within(listed).queryByText(/#13/)).not.toBeInTheDocument()
  })

  it('says so when no test is loading the host, and warns when it cannot tell', async () => {
    let status = 200
    targetsApi(DEVELOPER, [PENDING_TARGET], {
      'GET /api/v1/runs': () =>
        status === 200 ? json(200, { items: [], page: 0, size: 100, total: 0 }) : problem(status, 'Broken'),
    })
    const first = renderRoute('/targets')
    const user = userEvent.setup()
    await user.click(within(await findCard('api.example.com')).getByRole('button', { name: 'Delete' }))
    expect(await screen.findByText('No test is loading this host now.')).toBeInTheDocument()
    first.unmount()

    status = 500
    renderRoute('/targets')
    await user.click(within(await findCard('api.example.com')).getByRole('button', { name: 'Delete' }))
    expect(await screen.findByText('Tests that are loading this host now are cancelled.')).toBeInTheDocument()
  })

  it('deletes a target only after a confirmation', async () => {
    const api = targetsApi(DEVELOPER, [DEMO_TARGET, PENDING_TARGET], {
      'DELETE /api/v1/targets/7': () => {
        api.set([DEMO_TARGET])
        return noContent()
      },
    })
    renderRoute('/targets')
    const user = userEvent.setup()

    const target = await findCard('api.example.com')
    await user.click(within(target).getByRole('button', { name: 'Delete' }))
    await user.click(within(target).getByRole('button', { name: 'Keep it' }))
    expect(api.callsTo('DELETE /api/v1/targets/7')).toHaveLength(0)

    await user.click(within(target).getByRole('button', { name: 'Delete' }))
    expect(within(target).getByText(/New runs against this host are refused/)).toBeInTheDocument()
    await user.click(within(target).getByRole('button', { name: 'Delete target' }))

    await expect.poll(() => screen.queryByRole('listitem', { name: 'api.example.com' })).toBeNull()
    expect(api.callsTo('DELETE /api/v1/targets/7')).toHaveLength(1)
  })

  it('fills in a host that came from the launch page', async () => {
    targetsApi(DEVELOPER, [DEMO_TARGET])
    renderRoute('/targets?host=shop.example.com')

    expect(await screen.findByRole('textbox', { name: /^Host/ })).toHaveValue('shop.example.com')
  })

  it('marks an added host that came from the launch page instead of filling it in again', async () => {
    targetsApi(DEVELOPER, [DEMO_TARGET, PENDING_TARGET])
    renderRoute('/targets?host=api.example.com')

    await findCard('api.example.com')
    expect(screen.getByRole('textbox', { name: /^Host/ })).toHaveValue('')
  })

  // NFR-07: a first-time user sees what to do
  it('explains what targets are when there is none', async () => {
    targetsApi(VIEWER, [])
    renderRoute('/targets')

    expect(await screen.findByText('No targets yet')).toBeInTheDocument()
    expect(screen.getByText(/Ask one to add and verify yours/)).toBeInTheDocument()
  })

  it('says when the list cannot be loaded', async () => {
    signedInAs(DEVELOPER, { 'GET /api/v1/targets': () => problem(500, 'Database unavailable') })
    renderRoute('/targets')

    expect(await screen.findByText('Could not load the targets')).toBeInTheDocument()
    expect(screen.getByText('Database unavailable')).toBeInTheDocument()
  })
})

async function findCard(host: string) {
  return screen.findByRole('listitem', { name: host })
}
