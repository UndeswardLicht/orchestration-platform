import { Alert, Anchor, Badge, Group, Loader, Paper, Stack, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import { formatDateTime } from '../format.ts'
import { formatMs, formatPercent, formatRate } from '../runs/describe.ts'
import layout from '../styles/layout.module.css'
import touch from '../styles/touch.module.css'
import { useBaselines } from './api.ts'

/** The scenario's baselines (US-11): the active one, then the ones it replaced. One list at every width. */
export function BaselineHistory({ scenarioId }: { scenarioId: number }) {
  const baselines = useBaselines(scenarioId)
  return (
    <Paper withBorder p="md" component="section" aria-labelledby="baselines-title">
      <Stack gap="sm">
        <Title order={3} size="h4" id="baselines-title">
          Baselines
        </Title>
        {baselines.isPending ? (
          <Loader size="sm" aria-label="Loading the baselines" />
        ) : baselines.isError ? (
          <Alert color="red" title="Could not load the baselines">
            {baselines.error.message}
          </Alert>
        ) : baselines.data.length === 0 ? (
          <Text size="sm" c="dimmed">
            No baseline yet. Open a completed run of this scenario and choose Set as baseline: later runs are compared
            with it.
          </Text>
        ) : (
          <Stack gap="xs" component="ul" className={layout.plainList} aria-label="Baselines, newest first">
            {baselines.data.map((baseline) => (
              <Paper key={baseline.id} withBorder p="xs" component="li">
                <Group gap="xs" wrap="wrap">
                  <Anchor component={Link} to={`/runs/${baseline.runId}`} size="sm" fw={600} className={touch.link}>
                    Run #{baseline.runId}
                  </Anchor>
                  <Text size="sm">version {baseline.scenarioVersion}</Text>
                  {baseline.active ? (
                    <Badge variant="light" color="violet">
                      Active
                    </Badge>
                  ) : (
                    <Badge variant="light" color="gray">
                      Replaced
                    </Badge>
                  )}
                </Group>
                <Text size="sm">
                  p95 {formatMs(baseline.p95)} · p99 {formatMs(baseline.p99)} · {formatRate(baseline.rps)} req/s ·{' '}
                  {formatPercent(baseline.errorRate)} failed
                </Text>
                <Text size="xs" c="dimmed">
                  Set by {baseline.setBy} on {formatDateTime(baseline.setAt)}
                  {baseline.replacedAt ? `; replaced on ${formatDateTime(baseline.replacedAt)}` : ''}
                </Text>
              </Paper>
            ))}
          </Stack>
        )}
      </Stack>
    </Paper>
  )
}
