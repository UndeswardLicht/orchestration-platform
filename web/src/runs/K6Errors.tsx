import { Alert, Code, Stack, Text } from '@mantine/core'
import text from '../styles/text.module.css'
import type { RunStatus } from './api.ts'

/** What k6 logged as errors (T-15): script line and message, wrapped so that it never scrolls sideways. */
function ErrorLines({ errors }: { errors: string }) {
  return (
    <Code block className={`${text.preWrap} ${text.wrapAnywhere}`} aria-label="Errors reported by k6">
      {errors}
    </Code>
  )
}

/** Why the run failed: the reason in words and, if k6 said more, its error lines with the script line. */
export function RunFailure({ reason, errors }: { reason: string; errors: string | null | undefined }) {
  return (
    <Alert color="red" title="The run failed" role="alert">
      <Stack gap="xs">
        <Text size="sm" className={text.wrapAnywhere}>
          {reason}
        </Text>
        {errors && (
          <>
            <Text size="sm" fw={600}>
              What k6 reported
            </Text>
            <ErrorLines errors={errors} />
          </>
        )}
      </Stack>
    </Alert>
  )
}

/**
 * A run that ended without failing although its script threw errors: k6 only gives up the iteration, not the test,
 * so the results may hold much less work than the scenario describes.
 */
export function ScriptErrors({ status, errors }: { status: RunStatus; errors: string | null | undefined }) {
  if (!errors || (status !== 'COMPLETED' && status !== 'CANCELLED')) return null
  return (
    // Orange alerts get a darker title from the theme (NFR-08)
    <Alert color="orange" title="The script threw errors">
      <Stack gap="xs">
        <Text size="sm">
          k6 stops an iteration at an error and goes on with the next one, so this run did not fail, but its results may
          not show what the scenario is meant to test. Correct the script, then run it again.
        </Text>
        <ErrorLines errors={errors} />
      </Stack>
    </Alert>
  )
}
