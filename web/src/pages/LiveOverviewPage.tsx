import { LineChart } from '@mantine/charts'
import { Alert, Anchor, Center, Group, Loader, Paper, SimpleGrid, Stack, Table, Text, Title } from '@mantine/core'
import { useMediaQuery } from '@mantine/hooks'
import type { ReactNode } from 'react'
import { Link } from 'react-router'
import { formatNumber, formatTime } from '../format.ts'
import { useLiveOverview, type LiveActiveRun, type LiveOverview, type LiveWindow } from '../live/api.ts'
import { LiveStatus } from '../live/LiveStatus.tsx'
import { RunStatusBadge } from '../runs/StatusBadge.tsx'
import { formatMs, formatPercent, formatRate } from '../runs/describe.ts'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'
import touch from '../styles/touch.module.css'

/** Mantine's `md` breakpoint: the runs table from here up, cards below (US-25). */
const WIDE = '(min-width: 62em)'

const epoch = (iso: string) => Math.floor(new Date(iso).getTime() / 1000)

/**
 * The whole platform right now (US-09): workers, active runs and the load all runs put on their targets,
 * over the last 10 and 60 seconds. The server pushes a new overview twice a second while anything changes;
 * the page never reloads. Every role may look; a viewer sees logins masked.
 */
export function LiveOverviewPage() {
  const { query, state } = useLiveOverview()
  const overview = query.data

  return (
    <Stack>
      <Group justify="space-between" align="center" gap="sm">
        <Title order={2}>Live overview</Title>
        <LiveStatus state={state} fallback="Until then the page reads the overview every 5 s." />
      </Group>

      {query.isPending && (
        <Center py="xl">
          <Loader aria-label="Loading the overview" />
        </Center>
      )}

      {query.isError && !overview && (
        <Alert color="red" title="Could not load the overview">
          <Text size="sm">{query.error.message}</Text>
        </Alert>
      )}

      {overview && <Overview overview={overview} />}
    </Stack>
  )
}

function Overview({ overview }: { overview: LiveOverview }) {
  const { workers } = overview
  const runs = overview.runs.filter((run) => run.status !== 'QUEUED').length
  const queued = overview.runs.length - runs
  return (
    <>
      <Text size="xs" c="dimmed">
        Up to the second <time dateTime={overview.upTo}>{formatTime(overview.upTo)}</time>, all runs together.
      </Text>
      <SimpleGrid cols={{ base: 2, sm: 4 }} spacing="sm" component="dl" m={0}>
        <Tile label="Workers" value={formatNumber(workers.online + workers.busy)}>
          {workers.busy} busy, {workers.online} free
          {workers.lost > 0 && `, ${workers.lost} lost`}
        </Tile>
        <Tile label="Active runs" value={formatNumber(runs)}>
          {queued > 0 ? `${queued} queued` : 'none queued'}
        </Tile>
        <WindowTiles window={overview.last10s} />
      </SimpleGrid>
      <Last60s window={overview.last60s} eventsPerSecond={overview.eventsPerSecond} />
      <History overview={overview} />
      <ActiveRuns runs={overview.runs} />
    </>
  )
}

function Tile({ label, value, children }: { label: string; value: string; children: ReactNode }) {
  return (
    <Paper withBorder p="sm" radius="sm">
      <Text size="xs" c="dimmed" component="dt">
        {label}
      </Text>
      <dd className={layout.flush}>
        <Text fw={700} size="lg" component="span" display="block" data-testid={`live-${label}`}>
          {value}
        </Text>
        <Text size="xs" c="dimmed" component="span" display="block">
          {children}
        </Text>
      </dd>
    </Paper>
  )
}

function WindowTiles({ window }: { window: LiveWindow }) {
  return (
    <>
      <Tile label="Requests/s" value={formatRate(window.rps)}>
        last {window.seconds} s, p95 {formatMs(window.p95)}
      </Tile>
      <Tile label="Error rate" value={window.errorRate == null ? '–' : formatPercent(window.errorRate)}>
        {formatNumber(window.failed)} failed in {window.seconds} s
      </Tile>
    </>
  )
}

function Last60s({ window, eventsPerSecond }: { window: LiveWindow; eventsPerSecond: number }) {
  return (
    <Text size="sm">
      Last {window.seconds} s: {formatNumber(window.requests)} requests ({formatRate(window.rps)}/s),{' '}
      {window.errorRate == null ? 'no errors to count' : `${formatPercent(window.errorRate)} failed`}, p95{' '}
      {formatMs(window.p95)}. The server handles {formatRate(eventsPerSecond)} live events per second.
    </Text>
  )
}

/** The 60 seconds up to `upTo`: throughput and p95, two charts on their own axes (never a dual axis). */
function History({ overview }: { overview: LiveOverview }) {
  const end = epoch(overview.upTo)
  const data = overview.history.map((point) => ({
    t: epoch(point.second) - end,
    requests: point.requests,
    failed: point.failed,
    p95: point.p95 ?? null,
  }))
  if (data.every((point) => point.requests === 0)) {
    return (
      <Paper withBorder p="md">
        <Text size="sm" c="dimmed">
          No requests in the last minute. The charts appear when a run sends load.
        </Text>
      </Paper>
    )
  }
  const xAxisProps = {
    type: 'number' as const,
    domain: [data[0]?.t ?? -59, 0],
    tickFormatter: (value: number) => (value === 0 ? 'now' : `${value} s`),
    allowDecimals: false,
  }
  const peakRequests = Math.max(...data.map((point) => point.requests))
  const peakP95 = Math.max(...data.map((point) => point.p95 ?? 0))
  return (
    <Paper withBorder p="md" component="section" aria-labelledby="live-history-title">
      <Stack gap="sm">
        <Title order={3} size="h4" id="live-history-title">
          Last minute
        </Title>
        <div
          role="img"
          aria-label={`Requests and failed requests per second over the last ${data.length} seconds; at most ${formatNumber(peakRequests)} in a second.`}
        >
          <Text size="sm" fw={600} mb={4} aria-hidden>
            Requests per second
          </Text>
          <LineChart
            h={160}
            data={data}
            dataKey="t"
            series={[
              { name: 'requests', label: 'Requests', color: 'indigo.6' },
              { name: 'failed', label: 'Failed', color: 'red.7' },
            ]}
            withLegend
            withDots={false}
            curveType="linear"
            xAxisProps={xAxisProps}
            valueFormatter={(value) => formatNumber(value)}
            tooltipAnimationDuration={0}
          />
        </div>
        <div
          role="img"
          aria-label={`p95 response time per second over the last ${data.length} seconds, all runs merged; highest ${formatMs(peakP95)}.`}
        >
          <Text size="sm" fw={600} mb={4} aria-hidden>
            p95 response time (ms)
          </Text>
          <LineChart
            h={160}
            data={data}
            dataKey="t"
            series={[{ name: 'p95', label: 'p95', color: 'blue.6' }]}
            withDots={false}
            curveType="linear"
            connectNulls={false}
            xAxisProps={xAxisProps}
            valueFormatter={(value) => formatMs(value)}
            tooltipAnimationDuration={0}
          />
        </div>
      </Stack>
    </Paper>
  )
}

function ActiveRuns({ runs }: { runs: LiveActiveRun[] }) {
  const wide = useMediaQuery(WIDE, false, { getInitialValueInEffect: false })
  return (
    <Paper withBorder p="md" component="section" aria-labelledby="live-runs-title">
      <Stack gap="sm">
        <Title order={3} size="h4" id="live-runs-title">
          Active runs
        </Title>
        {runs.length === 0 ? (
          <Text size="sm" c="dimmed">
            No run is queued or running.{' '}
            <Anchor component={Link} to="/runs/new">
              Launch a run
            </Anchor>
          </Text>
        ) : wide ? (
          <RunTable runs={runs} />
        ) : (
          <RunCards runs={runs} />
        )}
      </Stack>
    </Paper>
  )
}

function newest(run: LiveActiveRun): string {
  if (run.requests == null) return 'no second yet'
  const errors = run.errorRate == null ? '' : `, ${formatPercent(run.errorRate)} failed`
  return `${formatNumber(run.requests)} req/s${errors}, p95 ${formatMs(run.p95)}`
}

function RunLink({ run }: { run: LiveActiveRun }) {
  return (
    <Anchor component={Link} to={`/runs/${run.id}`} fw={600} className={`${text.breakWord} ${touch.link}`}>
      #{run.id} {run.scenarioName}
    </Anchor>
  )
}

function RunTable({ runs }: { runs: LiveActiveRun[] }) {
  return (
    <Table striped verticalSpacing="sm" aria-label="Active runs">
      <Table.Thead>
        <Table.Tr>
          <Table.Th>Run</Table.Th>
          <Table.Th>Status</Table.Th>
          <Table.Th>Target</Table.Th>
          <Table.Th>Workers</Table.Th>
          <Table.Th>Started by</Table.Th>
          <Table.Th>Newest second</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {runs.map((run) => (
          <Table.Tr key={run.id}>
            <Table.Td>
              <RunLink run={run} />
            </Table.Td>
            <Table.Td>
              <RunStatusBadge status={run.status} />
            </Table.Td>
            <Table.Td className={text.breakAll}>{run.target}</Table.Td>
            <Table.Td>{run.workers}</Table.Td>
            <Table.Td>{run.startedBy}</Table.Td>
            <Table.Td>{newest(run)}</Table.Td>
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  )
}

function RunCards({ runs }: { runs: LiveActiveRun[] }) {
  return (
    <Stack gap="sm" component="ul" className={layout.plainList} aria-label="Active runs">
      {runs.map((run) => (
        <Paper key={run.id} withBorder p="sm" component="li">
          <Stack gap={4}>
            <Group justify="space-between" wrap="nowrap" gap="xs" align="flex-start">
              <RunLink run={run} />
              <RunStatusBadge status={run.status} />
            </Group>
            <Text size="sm" className={text.breakAll}>
              {run.target}
            </Text>
            <Text size="sm">
              {run.workers} {run.workers === 1 ? 'worker' : 'workers'}, started by {run.startedBy}
            </Text>
            <Text size="sm">{newest(run)}</Text>
          </Stack>
        </Paper>
      ))}
    </Stack>
  )
}
