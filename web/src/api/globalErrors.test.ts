import { screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { json, problem, signedInAs, VIEWER } from '../test/fakeApi.ts'
import { renderRoute } from '../test/render.tsx'
import { classifyFailure, failureToast, reportFailure } from './globalErrors.ts'
import { ApiError } from './problem.ts'

const REFERENCE = '4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61'

const apiError = (status: number, correlationId?: string) =>
  new ApiError(status, { status, detail: `HTTP ${status}`, correlationId }, `HTTP ${status}`)

afterEach(() => {
  vi.restoreAllMocks()
})

describe('classifyFailure', () => {
  it.each([
    [apiError(401), 'session'],
    [apiError(403), 'forbidden'],
    [apiError(404), 'not-found'],
    [apiError(400), 'invalid'],
    [apiError(409), 'invalid'],
    [apiError(500), 'server'],
    [apiError(503), 'server'],
    [new TypeError('Failed to fetch'), 'network'],
    [new TypeError('NetworkError when attempting to fetch resource.'), 'network'],
    [new TypeError('Load failed'), 'network'],
    [new TypeError("Cannot read properties of undefined (reading 'id')"), 'unexpected'],
    ['a string', 'unexpected'],
  ])('%s is %s', (error, kind) => {
    expect(classifyFailure(error)).toBe(kind)
  })
})

describe('failureToast', () => {
  it('has no toast for failures the page shows itself', () => {
    expect(failureToast(apiError(401))).toBeUndefined()
    expect(failureToast(apiError(404))).toBeUndefined()
    expect(failureToast(apiError(400))).toBeUndefined()
  })

  it('quotes the correlation ID of a server error, and tells to wait when the server is down', () => {
    expect(failureToast(apiError(500, REFERENCE))?.message).toBe(
      `The Control Service could not finish this request. Try again; if it keeps failing, report this reference: ${REFERENCE}`,
    )
    expect(failureToast(apiError(500))?.message).toBe('The Control Service could not finish this request. Try again.')
    expect(failureToast(apiError(502))?.message).toBe(
      'The Control Service is not available right now. Try again in a minute.',
    )
  })
})

describe('reportFailure', () => {
  it('logs every failure with its kind, status and correlation ID', () => {
    const error = vi.spyOn(console, 'error').mockImplementation(() => {})
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {})
    const info = vi.spyOn(console, 'info').mockImplementation(() => {})

    reportFailure(apiError(500, REFERENCE), 'query', ['runs'])
    reportFailure(apiError(409), 'mutation')
    reportFailure(apiError(401), 'query', ['workers'], { globalErrors: false })

    expect(error).toHaveBeenCalledWith(
      '[ltp]',
      'API call failed',
      expect.objectContaining({
        source: 'query',
        key: ['runs'],
        kind: 'server',
        status: 500,
        correlationId: REFERENCE,
      }),
    )
    expect(warn).toHaveBeenCalledWith('[ltp]', 'API call failed', expect.objectContaining({ kind: 'invalid' }))
    expect(info).toHaveBeenCalledWith('[ltp]', 'API call failed', expect.objectContaining({ kind: 'session' }))
  })
})

describe('global error toasts', () => {
  it('shows a server error with the reference to report, next to the page message', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    signedInAs(VIEWER, {
      'GET /api/v1/workers': () =>
        json(500, { status: 500, detail: 'Something went wrong on the server.', correlationId: REFERENCE }),
    })
    renderRoute('/workers')

    expect(await screen.findByText('Server error')).toBeInTheDocument()
    expect(screen.getByText(new RegExp(`report this reference: ${REFERENCE}`))).toBeInTheDocument()
    // The page keeps its own message in place of the list
    expect(screen.getByText('Could not load the workers')).toBeInTheDocument()
  })

  it('says when the role does not allow a call', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {})
    signedInAs(VIEWER, { 'GET /api/v1/workers': () => problem(403, 'Access Denied') })
    renderRoute('/workers')

    expect(await screen.findByText('Not allowed')).toBeInTheDocument()
    expect(screen.getByText('Your role does not allow this. Ask an administrator if you need it.')).toBeInTheDocument()
  })

  it('says when the Control Service does not answer', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    const answers = signedInAs(VIEWER)
    const fetchMock = vi.mocked(globalThis.fetch)
    const realAnswer = fetchMock.getMockImplementation()!
    fetchMock.mockImplementation(async (input, init) => {
      const request = input instanceof Request ? input : new Request(input, init)
      if (new URL(request.url).pathname === '/api/v1/workers') throw new TypeError('Failed to fetch')
      return realAnswer(input, init)
    })
    renderRoute('/workers')

    expect(await screen.findByText('No connection')).toBeInTheDocument()
    expect(answers.callsTo('GET /api/v1/auth/me')).toHaveLength(1)
  })

  it('shows no toast for a missing item: the page says it', async () => {
    vi.spyOn(console, 'warn').mockImplementation(() => {})
    signedInAs(VIEWER, { 'GET /api/v1/runs/7': () => problem(404, 'No run with id 7') })
    renderRoute('/runs/7')

    expect(await screen.findByRole('heading', { name: 'Run not found' })).toBeInTheDocument()
    expect(screen.queryByText('Server error')).not.toBeInTheDocument()
    expect(screen.queryByText('Not allowed')).not.toBeInTheDocument()
  })
})
