import { Alert, Anchor, Text } from '@mantine/core'
import { Link } from 'react-router'
import { formatDateTime } from '../format.ts'
import type { RunSummary } from '../runs/api.ts'
import { formatMs } from '../runs/describe.ts'
import type { Baseline } from './api.ts'

/**
 * Which baseline the run is compared with (US-11), and a warning when the baseline ran another version of
 * the script: the baseline belongs to the scenario, so the two runs may not measure the same thing.
 */
export function BaselineNote({ run, baseline }: { run: RunSummary; baseline: Baseline | null | undefined }) {
  if (!baseline) {
    return (
      <Text size="sm" c="dimmed">
        The scenario has no baseline yet.
      </Text>
    )
  }
  const setLine = `set by ${baseline.setBy} on ${formatDateTime(baseline.setAt)}`
  if (run.baseline) {
    return <Text size="sm">This run is the scenario's baseline ({setLine}): later runs are compared with it.</Text>
  }
  return (
    <>
      <Text size="sm">
        Baseline: {/* Underlined: a link inside a sentence needs more than its colour (WCAG 1.4.1) */}
        <Anchor component={Link} to={`/runs/${baseline.runId}`} underline="always">
          run #{baseline.runId}
        </Anchor>{' '}
        (version {baseline.scenarioVersion}, p95 {formatMs(baseline.p95)}), {setLine}.
      </Text>
      {baseline.scenarioVersion !== run.scenarioVersion && (
        // The theme darkens the pale yellow title (PALE_ALERT_TITLES), 4.5:1 in both themes (NFR-08)
        <Alert color="yellow" title="The baseline ran another version of the script">
          This run is version {run.scenarioVersion}, the baseline version {baseline.scenarioVersion}. If the script
          changed what it requests, the two are not comparable.
        </Alert>
      )}
    </>
  )
}
