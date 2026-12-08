import { Button, Code, Group, Stack, Text, Title } from '@mantine/core'
import { useEffect } from 'react'
import { isRouteErrorResponse, Link, useLocation, useRouteError } from 'react-router'
import { logger } from '../logging/logger.ts'

/**
 * The router's error element: shown in place of a page that threw while rendering. Inside the app
 * layout the navigation stays usable, so the user can leave the broken page; any navigation clears
 * the error. The error goes to the console through the logger; its text is shown only in development.
 */
export function RouteErrorPage() {
  const error = useRouteError()
  const { pathname } = useLocation()

  useEffect(() => {
    logger.error('Page failed to render', { path: pathname, error })
  }, [error, pathname])

  if (isRouteErrorResponse(error) && error.status === 404) {
    return (
      <Stack gap="xs" p="md">
        <Title order={2}>Page not found</Title>
        <Text c="dimmed">The page you are looking for does not exist.</Text>
        <Group>
          <Button component={Link} to="/" variant="default">
            Go to the start page
          </Button>
        </Group>
      </Stack>
    )
  }

  return (
    <Stack gap="sm" p="md" role="alert">
      <Title order={2}>Something went wrong</Title>
      <Text>This page ran into an error and cannot be shown. Reload it; if it happens again, report what you did.</Text>
      <Group>
        <Button onClick={() => window.location.reload()}>Reload the page</Button>
        <Button component={Link} to="/" variant="default">
          Go to the start page
        </Button>
      </Group>
      {import.meta.env.DEV && <Code block>{describe(error)}</Code>}
    </Stack>
  )
}

function describe(error: unknown): string {
  if (isRouteErrorResponse(error)) return `${error.status} ${error.statusText}`
  if (error instanceof Error) return error.stack ?? error.message
  return String(error)
}
