import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createMemoryRouter, Link, Outlet, RouterProvider } from 'react-router'
import { AppProviders } from '../AppProviders.tsx'
import { RouteErrorPage } from './RouteErrorPage.tsx'

function Broken(): never {
  throw new Error('render failed')
}

/** Like the app's route tree: a layout with navigation, and pages under an error element of their own. */
function renderAt(path: string) {
  const router = createMemoryRouter(
    [
      {
        path: '/',
        element: (
          <>
            <nav>
              <Link to="/fine">Fine page</Link>
            </nav>
            <Outlet />
          </>
        ),
        errorElement: <RouteErrorPage />,
        children: [
          {
            errorElement: <RouteErrorPage />,
            children: [
              { path: 'broken', element: <Broken /> },
              { path: 'fine', element: <p>All good</p> },
            ],
          },
        ],
      },
    ],
    { initialEntries: [path] },
  )
  render(
    <AppProviders>
      <RouterProvider router={router} />
    </AppProviders>,
  )
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('RouteErrorPage', () => {
  it('replaces a failing page, logs the error and keeps the navigation working', async () => {
    const consoleError = vi.spyOn(console, 'error').mockImplementation(() => {})
    renderAt('/broken')

    expect(await screen.findByRole('heading', { name: 'Something went wrong' })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Reload the page' })).toBeInTheDocument()
    expect(consoleError).toHaveBeenCalledWith(
      '[ltp]',
      'Page failed to render',
      expect.objectContaining({ path: '/broken', error: expect.objectContaining({ message: 'render failed' }) }),
    )

    await userEvent.click(screen.getByRole('link', { name: 'Fine page' }))
    expect(await screen.findByText('All good')).toBeInTheDocument()
    expect(screen.queryByText('Something went wrong')).not.toBeInTheDocument()
  })

  it('says "not found" for a path no route matches', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => {})
    renderAt('/nowhere/at/all')

    expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Go to the start page' })).toHaveAttribute('href', '/')
  })
})
