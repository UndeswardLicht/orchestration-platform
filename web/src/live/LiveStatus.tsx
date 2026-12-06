import { Alert, Badge, Group, Text } from '@mantine/core'
import type { StreamState } from './useEventStream.ts'

/**
 * How fresh the page's data is (US-09): a "Live" badge while the stream is open, and a warning when it is
 * lost, so nobody reads old values as current. `fallback` says what the page does meanwhile.
 */
export function LiveStatus({ state, fallback }: { state: StreamState; fallback: string }) {
  if (state === 'closed') return null
  if (state === 'live' || state === 'connecting') {
    return (
      <Group gap={6} wrap="nowrap">
        <Badge
          variant="dot"
          color={state === 'live' ? 'teal.8' : 'gray.7'}
          // Dark text on the light background keeps 4.5:1 (NFR-08)
          c="dark.7"
          aria-live="polite"
        >
          {state === 'live' ? 'Live' : 'Connecting…'}
        </Badge>
        <Text size="xs" c="dimmed">
          {state === 'live' ? 'Updates as the workers report.' : 'Opening the live stream.'}
        </Text>
      </Group>
    )
  }
  return (
    // Dark title, as on the other orange alerts: Mantine's orange title on the light background is too pale (NFR-08)
    <Alert
      color="orange"
      role="alert"
      title="Live data is unavailable"
      styles={{ title: { color: 'var(--mantine-color-dark-7)' } }}
    >
      <Text size="sm">
        {state === 'reconnecting'
          ? 'The connection to the server was lost. Reconnecting…'
          : 'The server does not send live data right now. Trying again…'}{' '}
        {fallback}
      </Text>
    </Alert>
  )
}
