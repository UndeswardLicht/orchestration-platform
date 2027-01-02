import { Paper, SimpleGrid, Stack, Text, Title } from '@mantine/core'
import { formatNumber, formatTime } from '../format.ts'
import { formatMs, formatPercent, formatRate } from './describe.ts'
import type { LiveSecond } from './live.ts'
import layout from '../styles/layout.module.css'

/** Seconds between two ISO times, one decimal. */
function secondsBetween(from: string | null | undefined, to: string): string | null {
  if (!from) return null
  const ms = new Date(to).getTime() - new Date(from).getTime()
  return Number.isFinite(ms) ? (Math.max(0, ms) / 1000).toFixed(1) : null
}

/**
 * The run right now (US-09): the last 10 seconds of all workers together, pushed once a second; in a run's
 * first seconds the window is as long as the run so far, and the tiles say so (HE-19). Requests/s
 * and the error rate are sums over the window; p95 comes from the window's merged digests, never from
 * averaged percentiles. The line under the tiles says how old the values are.
 */
export function LiveNow({ latest, workers }: { latest: LiveSecond; workers: number }) {
  const window = latest.last10s
  const second = latest.metrics
  const delay = secondsBetween(latest.workerReportedAt, latest.emittedAt)
  const last = `last ${window?.seconds ?? 10} s`
  const tiles: [string, string, string][] = [
    ['Requests/s', window ? formatRate(window.rps) : '–', last],
    ['p95', formatMs(window?.p95), `${last}, all workers merged`],
    [
      'Error rate',
      window?.errorRate == null ? '–' : formatPercent(window.errorRate),
      window ? `${formatNumber(window.failed)} failed in ${window.seconds} s` : last,
    ],
    ['VUs', formatNumber(second.vus), `${second.workers} of ${workers} workers reported`],
  ]
  return (
    <Paper withBorder p="md" component="section" aria-labelledby="live-now-title">
      <Stack gap="sm">
        <Title order={3} size="h4" id="live-now-title">
          Now
        </Title>
        <SimpleGrid cols={{ base: 2, sm: 4 }} spacing="sm" component="dl" m={0}>
          {tiles.map(([label, value, hint]) => (
            <Paper key={label} withBorder p="sm" radius="sm">
              <Text size="xs" c="dimmed" component="dt">
                {label}
              </Text>
              <dd className={layout.flush}>
                <Text fw={700} size="lg" component="span" display="block" data-testid={`live-${label}`}>
                  {value}
                </Text>
                <Text size="xs" c="dimmed" component="span" display="block">
                  {hint}
                </Text>
              </dd>
            </Paper>
          ))}
        </SimpleGrid>
        <Text size="xs" c="dimmed">
          Up to the second <time dateTime={second.second}>{formatTime(second.second)}</time>
          {delay !== null && `, sent ${delay} s after the first worker reported it`}.
        </Text>
      </Stack>
    </Paper>
  )
}
