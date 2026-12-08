import { render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { AppErrorBoundary } from './AppErrorBoundary.tsx'

function Broken(): never {
  throw new Error('provider failed')
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('AppErrorBoundary', () => {
  it('shows its children while nothing fails', () => {
    render(
      <AppErrorBoundary>
        <p>App</p>
      </AppErrorBoundary>,
    )
    expect(screen.getByText('App')).toBeInTheDocument()
  })

  it('shows a page of its own and logs the error when the app fails to render', () => {
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    render(
      <AppErrorBoundary>
        <Broken />
      </AppErrorBoundary>,
    )

    expect(screen.getByRole('heading', { name: 'LTP could not start' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Reload the page' })).toBeInTheDocument()
    expect(consoleError).toHaveBeenCalledWith(
      '[ltp]',
      'The app failed to render',
      expect.objectContaining({ error: expect.objectContaining({ message: 'provider failed' }) }),
    )
  })
})
