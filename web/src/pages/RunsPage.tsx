import {
  Alert,
  Anchor,
  Button,
  Center,
  Group,
  Loader,
  Pagination,
  Paper,
  Select,
  Stack,
  Table,
  Text,
  Title,
} from '@mantine/core'
import { useMediaQuery } from '@mantine/hooks'
import { Link, useSearchParams } from 'react-router'
import { canChange } from '../auth/roles.ts'
import { useCurrentUser } from '../auth/session.ts'
import { formatDateTime } from '../format.ts'
import { RUN_STATUSES, RUNS_PAGE_SIZE, useRuns, type RunStatus, type RunSummary } from '../runs/api.ts'
import { describeProfile, formatDuration } from '../runs/describe.ts'
import { BaselineBadge } from '../baselines/BaselineBadge.tsx'
import { ReassignedBadge, RunStatusBadge } from '../runs/StatusBadge.tsx'
import { VerdictBadge } from '../verdicts/VerdictBadge.tsx'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'
import touch from '../styles/touch.module.css'

/** Mantine's `md` breakpoint: the table from here up, cards below (US-25), as on the workers page. */
const WIDE = '(min-width: 62em)'

const ALL = 'ALL'

/**
 * The run list (US-03): every run, newest first, with its status. Refreshes every 2 s while a listed run
 * is QUEUED, RUNNING or CANCELLING, so a started run visibly turns RUNNING. Filter by status; 20 runs per page.
 */
export function RunsPage() {
  const { data: user } = useCurrentUser()
  const [searchParams, setSearchParams] = useSearchParams()
  const statusParam = searchParams.get('status')
  const status = RUN_STATUSES.includes(statusParam as RunStatus) ? (statusParam as RunStatus) : undefined
  const page = Math.max(1, Number(searchParams.get('page')) || 1)
  const runs = useRuns(status, page - 1)
  const wide = useMediaQuery(WIDE, false, { getInitialValueInEffect: false })

  const setFilter = (next: { status?: string; page?: number }) => {
    const params = new URLSearchParams()
    const nextStatus = next.status ?? status ?? ALL
    if (nextStatus !== ALL) params.set('status', nextStatus)
    if (next.page && next.page > 1) params.set('page', String(next.page))
    setSearchParams(params)
  }

  const pages = runs.data ? Math.max(1, Math.ceil(runs.data.total / RUNS_PAGE_SIZE)) : 1

  return (
    <Stack>
      <Group justify="space-between" align="flex-end" wrap="wrap" gap="sm">
        <Title order={2}>Runs</Title>
        <Group gap="sm" wrap="wrap">
          <Select
            aria-label="Status"
            data={[{ value: ALL, label: 'All statuses' }, ...RUN_STATUSES.map((value) => ({ value, label: value }))]}
            value={status ?? ALL}
            onChange={(value) => setFilter({ status: value ?? ALL, page: 1 })}
            allowDeselect={false}
            w={160}
          />
          {canChange(user) && (
            <Button component={Link} to="/runs/new">
              Start run
            </Button>
          )}
        </Group>
      </Group>

      {runs.isPending && (
        <Center py="xl">
          <Loader aria-label="Loading runs" />
        </Center>
      )}

      {runs.isError && (
        <Alert color="red" title="Could not load the runs">
          {runs.error.message}
        </Alert>
      )}

      {runs.data?.items.length === 0 && (
        <Paper withBorder p="xl">
          <Stack align="center" gap="sm" ta="center">
            <Text fw={600}>{status ? `No ${status} runs` : 'No runs yet'}</Text>
            {!status && canChange(user) && (
              <Anchor component={Link} to="/runs/new" className={touch.link}>
                Start your first run
              </Anchor>
            )}
          </Stack>
        </Paper>
      )}

      {runs.data && runs.data.items.length > 0 && (
        <>
          {wide ? <RunTable runs={runs.data.items} /> : <RunCards runs={runs.data.items} />}
          {pages > 1 && (
            <Center>
              <Pagination total={pages} value={page} onChange={(next) => setFilter({ page: next })} size="sm" />
            </Center>
          )}
        </>
      )}
    </Stack>
  )
}

function RunLink({ run }: { run: RunSummary }) {
  return (
    <Anchor component={Link} to={`/runs/${run.id}`} fw={600} className={touch.link}>
      Run #{run.id}
    </Anchor>
  )
}

function load(run: RunSummary): string {
  return `${describeProfile(run.profile)} on ${run.workers} ${run.workers === 1 ? 'worker' : 'workers'}, ${formatDuration(run.durationSec)}`
}

function RunTable({ runs }: { runs: RunSummary[] }) {
  return (
    <Table striped verticalSpacing="sm" aria-label="Runs">
      <Table.Thead>
        <Table.Tr>
          <Table.Th>Run</Table.Th>
          <Table.Th>Status</Table.Th>
          <Table.Th>Verdict</Table.Th>
          <Table.Th>Scenario</Table.Th>
          <Table.Th>Load</Table.Th>
          <Table.Th>Target</Table.Th>
          <Table.Th>Started</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {runs.map((run) => (
          <Table.Tr key={run.id}>
            <Table.Td>
              <RunLink run={run} />
            </Table.Td>
            <Table.Td>
              <Group gap={4} wrap="wrap">
                <RunStatusBadge status={run.status} />
                {run.reassigned && <ReassignedBadge />}
                {run.baseline && <BaselineBadge />}
              </Group>
            </Table.Td>
            <Table.Td>{run.verdict ? <VerdictBadge verdict={run.verdict} /> : '–'}</Table.Td>
            <Table.Td className={text.wrapAnywhere}>
              {run.scenarioName} v{run.scenarioVersion}
            </Table.Td>
            <Table.Td>{load(run)}</Table.Td>
            <Table.Td className={text.breakAll}>{run.targetUrl}</Table.Td>
            <Table.Td>
              {formatDateTime(run.createdAt)} by {run.startedBy}
            </Table.Td>
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  )
}

function RunCards({ runs }: { runs: RunSummary[] }) {
  return (
    <Stack gap="sm" component="ul" className={layout.plainList} aria-label="Runs">
      {runs.map((run) => (
        <Paper key={run.id} withBorder p="md" component="li">
          <Stack gap={4}>
            <Group justify="space-between" wrap="nowrap" gap="xs">
              <RunLink run={run} />
              <Group gap={4} wrap="wrap" justify="flex-end">
                <RunStatusBadge status={run.status} />
                {run.verdict && <VerdictBadge verdict={run.verdict} labelled />}
                {run.reassigned && <ReassignedBadge />}
                {run.baseline && <BaselineBadge />}
              </Group>
            </Group>
            <Text size="sm" className={text.wrapAnywhere}>
              {run.scenarioName} v{run.scenarioVersion}
            </Text>
            <Text size="sm">{load(run)}</Text>
            <Text size="sm" className={text.breakAll}>
              {run.targetUrl}
            </Text>
            <Text size="xs" c="dimmed">
              {formatDateTime(run.createdAt)} by {run.startedBy}
            </Text>
          </Stack>
        </Paper>
      ))}
    </Stack>
  )
}
