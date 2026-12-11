import { Alert, Badge, Group, Paper, SimpleGrid, Stack, Text, Title } from '@mantine/core'
import { formatNumber, formatTime } from '../format.ts'
import type { MetricsSummary, RunSummary } from './api.ts'
import { formatDuration, formatMs, formatPercent, formatRate } from './describe.ts'
import layout from '../styles/layout.module.css'

/**
 * What the run measured (US-10): percentiles of all workers' merged t-digests over the steady seconds,
 * never an average of the workers' own percentiles. "So far" while the run is going.
 */
export function Results({ run, summary }: { run: RunSummary; summary: MetricsSummary | null | undefined }) {
  return (
    <Paper withBorder p="md" component="section" aria-labelledby="results-title">
      <Stack gap="sm">
        <Group gap="xs" wrap="wrap">
          <Title order={3} size="h4" id="results-title">
            Results
          </Title>
          {summary && !summary.done && <Badge variant="light">So far</Badge>}
          {summary?.partial && (
            // Dark text: Mantine's light orange is below 4.5:1 (WCAG 2 AA)
            <Badge variant="light" color="orange">
              Partial: the run did not complete
            </Badge>
          )}
        </Group>
        {summary && <FailedRequestsWarning summary={summary} />}
        {summary ? <Tiles summary={summary} /> : <Text size="sm">{waiting(run)}</Text>}
        {summary && <Window summary={summary} />}
      </Stack>
    </Paper>
  )
}

function waiting(run: RunSummary) {
  if (run.status === 'QUEUED') return 'Results appear once every worker has started k6 and reported its first seconds.'
  if (run.status === 'RUNNING') return 'Waiting for the first seconds from the workers.'
  if (run.status === 'CANCELLING') return 'Cancelled; waiting for the last seconds from the workers.'
  return 'No worker reported any seconds, so there are no results.'
}

/** From this share of failed requests on, the run page warns that the numbers do not describe the system. */
export const FAILED_WARNING_RATE = 0.1

/**
 * DEF-08: k6 times a failed connection as about 0 ms, so a run whose requests all failed showed a green
 * COMPLETED and a p95 of 0 ms. The warning puts the failures first.
 */
function FailedRequestsWarning({ summary }: { summary: MetricsSummary }) {
  if (summary.requests === 0 || summary.errorRate < FAILED_WARNING_RATE) return null
  return (
    <Alert color="red" variant="light" title={`${formatPercent(summary.errorRate)} of the requests failed`}>
      {formatNumber(summary.failed)} of {formatNumber(summary.requests)} requests failed. The response times below
      include the failed ones, so they say little about the system. Check that the target answers and that the script
      calls the right addresses.
    </Alert>
  )
}

function Tiles({ summary }: { summary: MetricsSummary }) {
  const tiles: [string, string, string?][] = [
    ['p95', formatMs(summary.p95), '95 % of requests were faster'],
    ['p99', formatMs(summary.p99), '99 % of requests were faster'],
    ['Median', formatMs(summary.p50)],
    ['Mean', formatMs(summary.mean)],
    ['Requests/s', formatRate(summary.rps)],
    ['Error rate', formatPercent(summary.errorRate), `${formatNumber(summary.failed)} failed`],
    ['Requests', formatNumber(summary.requests)],
    ['Slowest', formatMs(summary.max)],
  ]
  return (
    <SimpleGrid cols={{ base: 2, sm: 4 }} spacing="sm" component="dl" m={0}>
      {tiles.map(([label, value, hint]) => (
        <Paper key={label} withBorder p="sm" radius="sm">
          <Text size="xs" c="dimmed" component="dt">
            {label}
          </Text>
          {/* The hint belongs to the value: a <dl> holds only <dt>/<dd> pairs */}
          <dd className={layout.flush}>
            <Text fw={700} size="lg" component="span" display="block">
              {value}
            </Text>
            {hint && (
              <Text size="xs" c="dimmed" component="span" display="block">
                {hint}
              </Text>
            )}
          </dd>
        </Paper>
      ))}
    </SimpleGrid>
  )
}

function Window({ summary }: { summary: MetricsSummary }) {
  const span = `${formatDuration(summary.seconds)}, ${formatTime(summary.from)}–${formatTime(summary.to)}`
  const why = summary.warmupLeftOut
    ? summary.warmupSec
      ? ` The first ${formatDuration(summary.warmupSec)} after every worker had started (warm-up) and the seconds after the planned duration are left out.`
      : ' The seconds after the planned duration are left out.'
    : summary.done
      ? ' The run ended before its warm-up was over, so all its seconds are counted.'
      : // Found in the Sprint 3 exit demo: a running run said it had ended during its first seconds
        ' The warm-up is not over yet, so every second so far is counted.'
  // US-07: the seconds between a lost worker and its replacement would show as lower load
  const gap =
    summary.gapSeconds > 0
      ? ` ${formatDuration(summary.gapSeconds)} in which a lost worker had not been replaced yet ${summary.gapSeconds === 1 ? 'is' : 'are'} left out too.`
      : ''
  return (
    <Text size="xs" c="dimmed">
      Over {span}.{why}
      {gap} Percentiles come from all workers' merged measurements, not from averaging per worker.
    </Text>
  )
}
