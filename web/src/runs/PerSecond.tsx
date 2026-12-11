import { LineChart } from '@mantine/charts'
import { Button, Collapse, Group, Pagination, Paper, Stack, Table, Text, Title } from '@mantine/core'
import { useDisclosure, useMediaQuery } from '@mantine/hooks'
import { useState } from 'react'
import { ReferenceArea, ReferenceLine } from 'recharts'
import { formatNumber, formatTime } from '../format.ts'
import type { ClusterSecond, MetricsSummary, RunSummary } from './api.ts'
import { formatMs, formatOffset, SECONDS_PER_PAGE } from './describe.ts'
import layout from '../styles/layout.module.css'

/** From Mantine's `sm` breakpoint on, the table; cards below (US-25). */
const WIDE = '(min-width: 48em)'

/** Seconds since the run's origin: when every worker had started, or its first second before that. */
function origin(run: RunSummary, seconds: ClusterSecond[]): number {
  const started = run.startedAt ? Math.floor(new Date(run.startedAt).getTime() / 1000) : undefined
  return started ?? Math.floor(new Date(seconds[0]!.second).getTime() / 1000)
}

const epoch = (iso: string) => Math.floor(new Date(iso).getTime() / 1000)

/**
 * The run second by second (sprint item 7, US-10): latency and throughput charts with the seconds that
 * the results leave out shaded, and every second as a table (the charts' text alternative). The latency
 * chart has the scenario baseline's p95 as a dashed line (US-11, RT-5): it comes with the run, so it
 * appears live as soon as a baseline is set.
 */
export function PerSecond({
  run,
  seconds,
  summary,
  baselineP95,
}: {
  run: RunSummary
  seconds: ClusterSecond[]
  summary: MetricsSummary | null | undefined
  /** The p95 of the scenario's baseline run; none when there is no baseline or this run is it. */
  baselineP95?: number | null
}) {
  const zero = origin(run, seconds)
  const data = seconds.map((second) => ({
    t: epoch(second.second) - zero,
    p50: second.p50 ?? null,
    p95: second.p95 ?? null,
    p99: second.p99 ?? null,
    requests: second.requests,
    failed: second.failed,
  }))
  const first = data[0]!.t
  const last = data[data.length - 1]!.t
  // The steady window the results count; shaded outside it
  const from = summary?.warmupLeftOut ? epoch(summary.from) - zero : undefined
  const to = summary?.warmupLeftOut ? epoch(summary.to) - zero : undefined
  const shading = (
    <>
      {from !== undefined && from > first && (
        <ReferenceArea
          x1={first}
          x2={from - 0.5}
          fill="var(--mantine-color-gray-3)"
          fillOpacity={0.5}
          ifOverflow="hidden"
        />
      )}
      {to !== undefined && to < last && (
        <ReferenceArea
          x1={to + 0.5}
          x2={last}
          fill="var(--mantine-color-gray-3)"
          fillOpacity={0.5}
          ifOverflow="hidden"
        />
      )}
    </>
  )
  const xAxisProps = {
    type: 'number' as const,
    domain: [first, last],
    tickFormatter: (value: number) => formatOffset(value),
    allowDecimals: false,
  }
  const peak = (key: 'p95' | 'requests') => Math.max(...data.map((point) => point[key] ?? 0))
  const window = summary?.warmupLeftOut
    ? ` Shaded: the warm-up and the seconds after the planned duration, which the results leave out.`
    : ''

  return (
    <Paper withBorder p="md" component="section" aria-labelledby="per-second-title">
      <Stack gap="sm">
        <Title order={3} size="h4" id="per-second-title">
          Second by second
        </Title>
        <Text size="xs" c="dimmed">
          Time since every worker had started. All workers' measurements are merged for every second.{window}
        </Text>

        <div
          role="img"
          aria-label={`Response times per second: p50, p95 and p99 in ms over ${data.length} seconds; highest p95 ${formatMs(peak('p95'))}${baselineP95 != null ? `; dashed line: the baseline's p95, ${formatMs(baselineP95)}` : ''}. Every value is in the table below.`}
        >
          <Text size="sm" fw={600} mb={4} aria-hidden>
            Response time (ms)
          </Text>
          <LineChart
            h={220}
            data={data}
            dataKey="t"
            series={[
              { name: 'p50', label: 'p50', color: 'teal.6' },
              { name: 'p95', label: 'p95', color: 'blue.6' },
              { name: 'p99', label: 'p99', color: 'grape.6' },
            ]}
            withLegend
            withDots={false}
            curveType="linear"
            connectNulls={false}
            xAxisProps={xAxisProps}
            valueFormatter={(value) => formatMs(value)}
            tooltipAnimationDuration={0}
          >
            {shading}
            {baselineP95 != null && (
              // The theme's text colour: 3:1 against the background in both themes (NFR-08), unlike any series
              <ReferenceLine
                y={baselineP95}
                stroke="var(--mantine-color-text)"
                strokeDasharray="6 4"
                ifOverflow="extendDomain"
                label={{
                  value: `Baseline p95 ${formatMs(baselineP95)}`,
                  position: 'insideTopRight',
                  fill: 'var(--mantine-color-text)',
                  fontSize: 12,
                }}
              />
            )}
          </LineChart>
        </div>

        <div
          role="img"
          aria-label={`Requests and failed requests per second over ${data.length} seconds; at most ${formatNumber(peak('requests'))} requests in a second. Every value is in the table below.`}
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
          >
            {shading}
          </LineChart>
        </div>

        <EverySecond data={data} seconds={seconds} />
      </Stack>
    </Paper>
  )
}

type Point = { t: number }

/** Names for Pagination's arrow buttons, which have no text (axe: button-name). */
const CONTROL_LABELS = { first: 'First page', previous: 'Previous page', next: 'Next page', last: 'Last page' } as const

function EverySecond({ data, seconds }: { data: Point[]; seconds: ClusterSecond[] }) {
  const [opened, { toggle }] = useDisclosure(false)
  const [page, setPage] = useState(1)
  const wide = useMediaQuery(WIDE, false, { getInitialValueInEffect: false })
  const pages = Math.max(1, Math.ceil(seconds.length / SECONDS_PER_PAGE))
  const current = Math.min(page, pages)
  const start = (current - 1) * SECONDS_PER_PAGE
  const rows = seconds.slice(start, start + SECONDS_PER_PAGE).map((second, i) => ({ second, t: data[start + i]!.t }))

  return (
    <Stack gap="xs">
      <Group>
        {/* default variant: the subtle one's hover background is below 4.5:1 (WCAG 2 AA) */}
        <Button
          variant="default"
          size="compact-sm"
          onClick={toggle}
          aria-expanded={opened}
          aria-controls="every-second"
        >
          {opened ? 'Hide every second' : `Show every second (${formatNumber(seconds.length)})`}
        </Button>
      </Group>
      <Collapse expanded={opened}>
        <Stack gap="xs" id="every-second">
          {wide ? <SecondsTable rows={rows} /> : <SecondsCards rows={rows} />}
          {pages > 1 && (
            <Group justify="center">
              <Pagination
                total={pages}
                value={current}
                onChange={setPage}
                size="sm"
                aria-label="Pages of seconds"
                getControlProps={(control) => ({ 'aria-label': CONTROL_LABELS[control] })}
                getItemProps={(page) => ({ 'aria-label': `Page ${page}` })}
              />
            </Group>
          )}
        </Stack>
      </Collapse>
    </Stack>
  )
}

type Row = { second: ClusterSecond; t: number }

function SecondsTable({ rows }: { rows: Row[] }) {
  return (
    <Table striped verticalSpacing={4} fz="sm" aria-label="Every second">
      <Table.Thead>
        <Table.Tr>
          <Table.Th>Time</Table.Th>
          <Table.Th ta="right">Workers</Table.Th>
          <Table.Th ta="right">Requests</Table.Th>
          <Table.Th ta="right">Failed</Table.Th>
          <Table.Th ta="right">VUs</Table.Th>
          <Table.Th ta="right">p50</Table.Th>
          <Table.Th ta="right">p95</Table.Th>
          <Table.Th ta="right">p99</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {rows.map(({ second, t }) => (
          <Table.Tr key={second.second}>
            <Table.Td>
              <time dateTime={second.second} title={formatTime(second.second)}>
                {formatOffset(t)}
              </time>
            </Table.Td>
            <Table.Td ta="right">{second.workers}</Table.Td>
            <Table.Td ta="right">{formatNumber(second.requests)}</Table.Td>
            <Table.Td ta="right">{formatNumber(second.failed)}</Table.Td>
            <Table.Td ta="right">{formatNumber(second.vus)}</Table.Td>
            <Table.Td ta="right">{formatMs(second.p50)}</Table.Td>
            <Table.Td ta="right">{formatMs(second.p95)}</Table.Td>
            <Table.Td ta="right">{formatMs(second.p99)}</Table.Td>
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  )
}

function SecondsCards({ rows }: { rows: Row[] }) {
  return (
    <Stack gap={4} component="ul" className={layout.plainList} aria-label="Every second">
      {rows.map(({ second, t }) => (
        <Paper key={second.second} withBorder p="xs" component="li">
          <Text size="sm">
            <time dateTime={second.second}>{formatOffset(t)}</time>: p95 {formatMs(second.p95)}, p99{' '}
            {formatMs(second.p99)}
          </Text>
          <Text size="xs" c="dimmed">
            {formatNumber(second.requests)} requests, {formatNumber(second.failed)} failed, {formatNumber(second.vus)}{' '}
            VUs, {second.workers} {second.workers === 1 ? 'worker' : 'workers'}
          </Text>
        </Paper>
      ))}
    </Stack>
  )
}
