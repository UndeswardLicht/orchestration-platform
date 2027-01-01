import { LineChart } from '@mantine/charts'
import { Alert, Anchor, Button, Collapse, Group, Loader, Paper, Select, Stack, Text, Title } from '@mantine/core'
import { useDisclosure } from '@mantine/hooks'
import type { ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router'
import { ReferenceLine } from 'recharts'
import { BaselineBadge } from '../baselines/BaselineBadge.tsx'
import { formatDateTime } from '../format.ts'
import { formatMs } from '../runs/describe.ts'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'
import touch from '../styles/touch.module.css'
import { verdictLabel } from '../verdicts/describe.ts'
import { VerdictBadge } from '../verdicts/VerdictBadge.tsx'
import { DEFAULT_TREND_SIZE, TREND_SIZES, useTrend, type Trend, type TrendPoint } from './api.ts'
import { describeNewest, kindOf, notes } from './describe.ts'
import { PointMark } from './PointMark.tsx'

/**
 * How the p95 of the scenario changed over its last runs, with the baseline as a line (US-20): slow degradation shows
 * even if no single run fails. How many runs is in the address (`last`), next to the run history's filters, which do
 * not change the chart. `live`: the run lists' stream works, and brings new runs here too.
 */
export function P95Trend({ scenarioId, live }: { scenarioId: number; live: boolean }) {
  const [params, setParams] = useSearchParams()
  const asked = Number(params.get('last'))
  const last = TREND_SIZES.includes(asked) ? asked : DEFAULT_TREND_SIZE
  const trend = useTrend(scenarioId, last, live)

  function show(size: number) {
    setParams((current) => {
      const next = new URLSearchParams(current)
      if (size === DEFAULT_TREND_SIZE) next.delete('last')
      else next.set('last', String(size))
      return next
    })
  }

  return (
    <Paper withBorder p="md" component="section" aria-labelledby="trend-title">
      <Stack gap="sm">
        <Group justify="space-between" align="flex-end" gap="sm">
          <Title order={3} size="h4" id="trend-title">
            p95 trend
          </Title>
          <Select
            label="Runs in the chart"
            size="sm"
            w={160}
            allowDeselect={false}
            data={TREND_SIZES.map((size) => ({ value: String(size), label: `Last ${size}` }))}
            value={String(last)}
            onChange={(value) => show(Number(value))}
          />
        </Group>
        {trend.isPending ? (
          <Loader size="sm" aria-label="Loading the trend" />
        ) : trend.isError ? (
          <Alert color="red" title="Could not load the trend">
            {trend.error.message}
          </Alert>
        ) : trend.data.points.length === 0 ? (
          <Text size="sm" c="dimmed">
            No run with results yet. Every run that ends adds a point here: its 95th percentile of the response time.
          </Text>
        ) : (
          <>
            <Text size="sm">{describeNewest(trend.data)}</Text>
            <TrendChart trend={trend.data} />
            <TrendLegend trend={trend.data} />
            <EveryRun trend={trend.data} />
          </>
        )}
      </Stack>
    </Paper>
  )
}

function TrendChart({ trend: { points, baseline, referenceRunId } }: { trend: Trend }) {
  const values = points.map((point) => point.p95)
  const baselineP95 = baseline?.p95
  return (
    <div
      role="img"
      aria-label={`p95 in ms of the last ${points.length} ${points.length === 1 ? 'run' : 'runs'}, oldest first; lowest ${formatMs(Math.min(...values))}, highest ${formatMs(Math.max(...values))}${baselineP95 != null ? `; dashed line: the baseline's p95, ${formatMs(baselineP95)}` : ''}. Every value is in the list below.`}
    >
      <LineChart
        h={240}
        data={points}
        dataKey="runId"
        series={[{ name: 'p95', label: 'p95', color: 'blue.6' }]}
        curveType="linear"
        // Runs one after the other, whatever the time between them
        xAxisProps={{ tickFormatter: (id: number) => `#${id}`, minTickGap: 12, padding: { left: 12, right: 12 } }}
        yAxisProps={{ width: 64 }}
        valueFormatter={(value) => formatMs(value)}
        lineProps={{
          dot: ({ cx, cy, payload }: { cx?: number; cy?: number; payload: TrendPoint }) =>
            cx === undefined || cy === undefined ? (
              <g key={payload.runId} />
            ) : (
              <PointMark
                key={payload.runId}
                x={cx}
                y={cy}
                kind={kindOf(payload)}
                hollow={payload.differsIn.length > 0}
                baseline={payload.runId === baseline?.runId}
              />
            ),
        }}
        tooltipAnimationDuration={0}
        tooltipProps={{
          content: ({ payload }) => {
            const point = payload?.[0]?.payload as TrendPoint | undefined
            return point ? (
              <PointTooltip point={point} referenceRunId={referenceRunId} baseline={point.runId === baseline?.runId} />
            ) : null
          },
        }}
      >
        {baselineP95 != null && (
          // As in the run's own chart: the theme's text colour, 3:1 in both themes (NFR-08)
          <ReferenceLine
            y={baselineP95}
            stroke="var(--mantine-color-text)"
            strokeDasharray="6 4"
            ifOverflow="extendDomain"
          />
        )}
      </LineChart>
    </div>
  )
}

function PointTooltip({
  point,
  referenceRunId,
  baseline,
}: {
  point: TrendPoint
  referenceRunId: Trend['referenceRunId']
  baseline: boolean
}) {
  return (
    <Paper withBorder shadow="md" px="sm" py="xs" maw={260}>
      <Text size="sm" fw={600}>
        Run #{point.runId}: {formatMs(point.p95)}
      </Text>
      <Text size="xs">
        Version {point.scenarioVersion}
        {point.verdict && ` · verdict: ${verdictLabel(point.verdict, baseline)}`}
      </Text>
      <Text size="xs">{formatDateTime(point.createdAt)}</Text>
      {notes(point, referenceRunId).map((note) => (
        <Text key={note} size="xs">
          {note}
        </Text>
      ))}
    </Paper>
  )
}

/** Explains only the marks that are in the chart. */
function TrendLegend({ trend: { points, baseline, referenceRunId } }: { trend: Trend }) {
  const kinds = new Set(points.map(kindOf))
  const hollow = points.some((point) => point.differsIn.length > 0)
  const mark = (props: Omit<Parameters<typeof PointMark>[0], 'x' | 'y'>) => <PointMark x={11} y={11} {...props} />
  return (
    <Group component="ul" gap="0.25rem 1rem" className={layout.plainList} aria-label="Marks in the chart">
      {baseline?.p95 != null && (
        <LegendItem
          icon={<path d="M0 11h22" stroke="var(--mantine-color-text)" strokeWidth={2} strokeDasharray="6 4" />}
        >
          Baseline: run #{baseline.runId}, {formatMs(baseline.p95)}
        </LegendItem>
      )}
      {kinds.has('warn') && <LegendItem icon={mark({ kind: 'warn' })}>Verdict Warn</LegendItem>}
      {kinds.has('fail') && <LegendItem icon={mark({ kind: 'fail' })}>Verdict Fail</LegendItem>}
      {kinds.has('partial') && (
        <LegendItem icon={mark({ kind: 'partial' })}>Cancelled or failed run, partial results</LegendItem>
      )}
      {hollow && (
        <LegendItem icon={mark({ kind: 'usual', hollow: true })}>
          Hollow: other load, duration, workers or target than run #{referenceRunId}
        </LegendItem>
      )}
    </Group>
  )
}

function LegendItem({ icon, children }: { icon: ReactNode; children: ReactNode }) {
  return (
    <Group component="li" gap={6} wrap="nowrap">
      <svg width={22} height={22} aria-hidden className={layout.noShrink}>
        {icon}
      </svg>
      <Text size="xs" component="span">
        {children}
      </Text>
    </Group>
  )
}

/** The points as a list, newest first: the chart's text alternative, with links to the runs. */
function EveryRun({ trend: { points, baseline, referenceRunId } }: { trend: Trend }) {
  const [opened, { toggle }] = useDisclosure(false)
  return (
    <Stack gap="xs">
      <Group>
        <Button
          variant="default"
          size="compact-sm"
          onClick={toggle}
          aria-expanded={opened}
          aria-controls="trend-values"
        >
          {opened ? 'Hide the values' : `Show the values (${points.length})`}
        </Button>
      </Group>
      <Collapse expanded={opened}>
        <Stack
          gap={4}
          id="trend-values"
          component="ul"
          className={layout.plainList}
          aria-label="p95 of every run in the chart, newest first"
        >
          {points.toReversed().map((point) => (
            <Paper key={point.runId} withBorder p="xs" component="li">
              <Group gap="xs">
                <Anchor component={Link} to={`/runs/${point.runId}`} size="sm" fw={600} className={touch.link}>
                  Run #{point.runId}
                </Anchor>
                <Text size="sm">{formatMs(point.p95)}</Text>
                {point.runId === baseline?.runId && <BaselineBadge />}
                {point.verdict && (
                  <VerdictBadge verdict={point.verdict} baseline={point.runId === baseline?.runId} labelled />
                )}
              </Group>
              <Text size="xs" c="dimmed" className={text.wrapAnywhere}>
                {[
                  `Version ${point.scenarioVersion}`,
                  formatDateTime(point.createdAt),
                  ...notes(point, referenceRunId),
                ].join(' · ')}
              </Text>
            </Paper>
          ))}
        </Stack>
      </Collapse>
    </Stack>
  )
}
