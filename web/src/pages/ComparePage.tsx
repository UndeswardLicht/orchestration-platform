import { Alert, Anchor, Button, Center, Group, Loader, Paper, SimpleGrid, Stack, Text, Title } from '@mantine/core'
import { useMediaQuery } from '@mantine/hooks'
import { Link, useSearchParams } from 'react-router'
import { ApiError } from '../api/problem.ts'
import { BaselineBadge } from '../baselines/BaselineBadge.tsx'
import { comparePath, useComparison, type ComparedRun, type RunComparison } from '../compare/api.ts'
import { describeRefusal } from '../compare/describe.ts'
import { Differences } from '../compare/Differences.tsx'
import { P95Overlay } from '../compare/P95Overlay.tsx'
import { formatDateTime } from '../format.ts'
import { describeProfile, formatDuration } from '../runs/describe.ts'
import { ReassignedBadge, RunStatusBadge } from '../runs/StatusBadge.tsx'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'
import touch from '../styles/touch.module.css'
import { VerdictBadge } from '../verdicts/VerdictBadge.tsx'

/** Mantine's `md` breakpoint: the table of differences from here up, cards below (US-25). */
const WIDE = '(min-width: 62em)'

/** A run id from the address; 0 when it is missing or not one. */
function runId(value: string | null): number {
  return value && /^\d+$/.test(value) && Number.isSafeInteger(Number(value)) ? Number(value) : 0
}

/**
 * Two runs of one scenario side by side (US-19): what makes them hard to compare, every metric with the difference in
 * percent, and the p95 of both over time. `a` in the address is the reference, `b` is measured against it.
 */
export function ComparePage() {
  const [params] = useSearchParams()
  const a = runId(params.get('a'))
  const b = runId(params.get('b'))
  const valid = a > 0 && b > 0 && a !== b
  const query = useComparison(a, b, valid)

  if (valid && query.isPending) {
    return (
      <Center py="xl">
        <Loader aria-label="Comparing the runs" />
      </Center>
    )
  }
  if (query.data) return <Comparison comparison={query.data} />
  const refused = query.error instanceof ApiError && query.error.status < 500
  return (
    <Stack maw={1200}>
      <Anchor component={Link} to="/runs" size="sm" className={touch.link}>
        ← All runs
      </Anchor>
      <Title order={2}>Compare runs</Title>
      {query.error ? (
        <Alert
          color={refused ? 'yellow' : 'red'}
          title={refused ? 'These runs cannot be compared' : 'Could not compare the runs'}
          role="alert"
        >
          <Text size="sm" className={text.wrapAnywhere}>
            {query.error instanceof ApiError ? describeRefusal(query.error) : query.error.message}
          </Text>
        </Alert>
      ) : (
        <Text>Two different runs are needed.</Text>
      )}
      <Text size="sm">Open a scenario and tick two runs in its run history to compare them.</Text>
      {query.error && (
        <Group>
          <Button variant="default" loading={query.isFetching} onClick={() => void query.refetch()}>
            Try again
          </Button>
        </Group>
      )}
    </Stack>
  )
}

function Comparison({ comparison }: { comparison: RunComparison }) {
  const wide = useMediaQuery(WIDE, false, { getInitialValueInEffect: false })
  const { a, b, warnings } = comparison
  return (
    <Stack maw={1200}>
      <Anchor component={Link} to={`/scenarios/${b.run.scenarioId}`} size="sm" className={touch.link}>
        <span className={text.wrapAnywhere}>← {b.run.scenarioName}</span>
      </Anchor>
      <Group justify="space-between" gap="sm" wrap="wrap">
        <Title order={2}>Compare runs</Title>
        <Button component={Link} to={comparePath(b.run.id, a.run.id)} variant="default">
          Swap the runs
        </Button>
      </Group>
      <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="md">
        <Side side={a} role="Compared with" />
        <Side side={b} role="This run" />
      </SimpleGrid>
      {warnings.length > 0 && (
        // The theme darkens the pale yellow title (PALE_ALERT_TITLES), 4.5:1 in both themes (NFR-08)
        <Alert color="yellow" title="The differences may have other causes than the system">
          <Stack gap={4} component="ul" className={layout.plainList}>
            {warnings.map(({ message }) => (
              <Text key={message} size="sm" component="li" className={text.wrapAnywhere}>
                {message}
              </Text>
            ))}
          </Stack>
        </Alert>
      )}
      <Differences comparison={comparison} wide={wide} />
      <P95Overlay comparison={comparison} />
    </Stack>
  )
}

function Side({ side: { run }, role }: { side: ComparedRun; role: string }) {
  return (
    <Paper withBorder p="md" component="section" aria-label={`${role}: run #${run.id}`}>
      <Stack gap={4}>
        <Text size="xs" c="dimmed">
          {role}
        </Text>
        <Group gap="xs" wrap="wrap">
          <Anchor component={Link} to={`/runs/${run.id}`} fw={600} className={`${touch.link} ${text.nowrap}`}>
            Run #{run.id}
          </Anchor>
          <RunStatusBadge status={run.status} />
          {run.verdict && <VerdictBadge verdict={run.verdict} baseline={run.baseline} labelled />}
          {run.reassigned && <ReassignedBadge />}
          {run.baseline && <BaselineBadge />}
        </Group>
        <Text size="sm">
          Version {run.scenarioVersion}, {describeProfile(run.profile)} on {run.workers}{' '}
          {run.workers === 1 ? 'worker' : 'workers'}, {formatDuration(run.durationSec)}
        </Text>
        <Text size="sm" className={text.breakAll}>
          {run.targetUrl}
        </Text>
        <Text size="xs" c="dimmed" className={text.wrapAnywhere}>
          {formatDateTime(run.createdAt)} by {run.startedBy}
        </Text>
      </Stack>
    </Paper>
  )
}
