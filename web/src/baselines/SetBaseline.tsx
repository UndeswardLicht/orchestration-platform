import { Alert, Button, Group, Modal, Stack, Text } from '@mantine/core'
import { useState } from 'react'
import { canChange } from '../auth/roles.ts'
import { useCurrentUser } from '../auth/session.ts'
import type { MetricsSummary, RunSummary } from '../runs/api.ts'
import { formatPercent } from '../runs/describe.ts'
import { FAILED_WARNING_RATE } from '../runs/Results.tsx'
import { canBeBaseline, useSetBaseline, type Baseline } from './api.ts'

/**
 * "Set as baseline" (US-11) with a confirmation, for developers and admins on a COMPLETED run with complete
 * results that is not the baseline already. The confirmation names the baseline it replaces and warns when
 * the run had many failed requests or lost a worker. The Control Service checks role and run again.
 */
export function SetBaseline({
  run,
  summary,
  current,
}: {
  run: RunSummary
  summary: MetricsSummary | null | undefined
  current: Baseline | null | undefined
}) {
  const { data: user } = useCurrentUser()
  const [asking, setAsking] = useState(false)
  const set = useSetBaseline(run)

  if (!canChange(user) || run.baseline || !canBeBaseline(run, summary)) return null
  const close = () => {
    setAsking(false)
    set.reset()
  }
  const failing = summary != null && summary.errorRate >= FAILED_WARNING_RATE
  return (
    <>
      <Button variant="default" onClick={() => setAsking(true)}>
        Set as baseline
      </Button>
      <Modal
        opened={asking}
        onClose={close}
        title={`Make run #${run.id} the baseline?`}
        centered
        closeButtonProps={{ 'aria-label': 'Close without setting the baseline' }}
      >
        <Stack gap="sm">
          <Text size="sm">
            Later runs of {run.scenarioName}, of every version, are compared with this run (version{' '}
            {run.scenarioVersion}).{' '}
            {current
              ? `It replaces the current baseline, run #${current.runId} (version ${current.scenarioVersion}), which stays in the scenario's history.`
              : 'The scenario has no baseline yet; if it has no threshold rules either, it also gets two: p95 ≤ baseline + 10 % and error rate ≤ baseline + 1 percentage point.'}{' '}
            A baseline can be replaced later, but not removed.
          </Text>
          {failing && (
            <Alert color="yellow" title={`${formatPercent(summary.errorRate)} of its requests failed`}>
              Failed requests are timed too, so a run with many of them is a weak reference: later runs may look better
              or worse than they are.
            </Alert>
          )}
          {run.reassigned && (
            <Alert color="yellow" title="A worker was lost during this run">
              Its results leave out the seconds with fewer workers. Check that they still describe the system.
            </Alert>
          )}
          {set.isError && (
            <Alert color="red" role="alert">
              {set.error.message}
            </Alert>
          )}
          <Group justify="flex-end" gap="sm">
            <Button variant="default" onClick={close}>
              Keep the current one
            </Button>
            <Button loading={set.isPending} onClick={() => set.mutate(undefined, { onSuccess: close })}>
              Set as baseline
            </Button>
          </Group>
        </Stack>
      </Modal>
    </>
  )
}
