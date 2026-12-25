import { Badge, Group, Paper, Stack, Table, Text, Title } from '@mantine/core'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'
import type { Change, RunComparison } from './api.ts'
import { CHANGE_COLOR, CHANGE_LABEL, describeChanges, METRIC_LABEL, showDifference, showValue } from './describe.ts'

function ChangeBadge({ change }: { change: Change }) {
  return (
    <Badge variant="dot" color={CHANGE_COLOR[change]}>
      {CHANGE_LABEL[change]}
    </Badge>
  )
}

/** Every metric of both runs with the difference and its direction: a table from `md` up, cards below (US-25). */
export function Differences({ comparison, wide }: { comparison: RunComparison; wide: boolean }) {
  const { a, b, metrics } = comparison
  return (
    <Paper withBorder p="md" component="section" aria-labelledby="differences-title">
      <Stack gap="sm">
        <Title order={3} size="h4" id="differences-title">
          Differences
        </Title>
        <Text size="sm">
          Run #{b.run.id} compared with run #{a.run.id}: {describeChanges(metrics)}
        </Text>
        {wide ? <DifferenceTable comparison={comparison} /> : <DifferenceCards comparison={comparison} />}
        <Text size="xs" c="dimmed">
          Better or worse counts from 5 % on, for the error rate from 0.1 percentage points (pp) on: smaller differences
          are normal between two equal runs. Percentiles come from all workers&apos; merged measurements. This is not a
          verdict: the scenario&apos;s threshold rules are not used here.
        </Text>
      </Stack>
    </Paper>
  )
}

function DifferenceTable({ comparison: { a, b, metrics } }: { comparison: RunComparison }) {
  return (
    <Table striped verticalSpacing="sm" aria-label="Differences">
      <Table.Thead>
        <Table.Tr>
          <Table.Th>Metric</Table.Th>
          <Table.Th ta="right">Run #{a.run.id}</Table.Th>
          <Table.Th ta="right">Run #{b.run.id}</Table.Th>
          <Table.Th ta="right">Difference</Table.Th>
          <Table.Th>Run #{b.run.id} is</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {metrics.map((metric) => (
          <Table.Tr key={metric.metric}>
            <Table.Th scope="row">{METRIC_LABEL[metric.metric]}</Table.Th>
            <Table.Td ta="right">{showValue(metric.metric, metric.a)}</Table.Td>
            <Table.Td ta="right">{showValue(metric.metric, metric.b)}</Table.Td>
            <Table.Td ta="right">{showDifference(metric)}</Table.Td>
            <Table.Td>
              <ChangeBadge change={metric.change} />
            </Table.Td>
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  )
}

function DifferenceCards({ comparison: { a, b, metrics } }: { comparison: RunComparison }) {
  return (
    <Stack gap="xs" component="ul" className={layout.plainList} aria-label="Differences">
      {metrics.map((metric) => (
        <Paper key={metric.metric} withBorder p="sm" component="li">
          <Stack gap={4}>
            <Group justify="space-between" gap="xs">
              <Text fw={600}>{METRIC_LABEL[metric.metric]}</Text>
              <ChangeBadge change={metric.change} />
            </Group>
            <Text size="sm" className={text.wrapAnywhere}>
              Run #{a.run.id}: {showValue(metric.metric, metric.a)}
            </Text>
            <Text size="sm" className={text.wrapAnywhere}>
              Run #{b.run.id}: {showValue(metric.metric, metric.b)}
            </Text>
            <Text size="sm" fw={600} className={text.wrapAnywhere}>
              Difference: {showDifference(metric)}
            </Text>
          </Stack>
        </Paper>
      ))}
    </Stack>
  )
}
