import { Paper, Stack, Text, Title } from '@mantine/core'
import { RunList } from './RunList.tsx'

/** The scenario's run history (US-18): the runs of all its versions, with filters. */
export function RunHistory({ scenarioId, live }: { scenarioId: number; live: boolean }) {
  return (
    <Paper withBorder p="md" component="section" aria-labelledby="history-title">
      <Stack gap="sm">
        <Title order={3} size="h4" id="history-title">
          Run history
        </Title>
        <RunList
          label="Run history"
          live={live}
          scenarioId={scenarioId}
          whenEmpty={
            <Text size="sm" c="dimmed">
              Every run of this scenario is listed here, whichever version it ran.
            </Text>
          }
        />
      </Stack>
    </Paper>
  )
}
