import { LineChart } from '@mantine/charts'
import { Paper, Stack, Text, Title } from '@mantine/core'
import { formatMs, formatOffset } from '../runs/describe.ts'
import type { RunComparison } from './api.ts'

/**
 * The p95 of both runs over the same time axis: seconds since every worker of the run had started (US-19). Blue and
 * orange are far apart for colour-blind readers and 3:1 on both themes' backgrounds; the reference is dashed as well.
 */
export function P95Overlay({ comparison: { a, b, p95PerSecond } }: { comparison: RunComparison }) {
  const [first, last] = [p95PerSecond[0], p95PerSecond.at(-1)]
  // A run shorter than its warm-up counts every second; the page then warns about it
  const warmupLeftOut = a.summary?.warmupLeftOut && b.summary?.warmupLeftOut
  const peak = (side: 'a' | 'b') => Math.max(...p95PerSecond.map((point) => point[side] ?? 0))
  return (
    <Paper withBorder p="md" component="section" aria-labelledby="overlay-title">
      <Stack gap="sm">
        <Title order={3} size="h4" id="overlay-title">
          p95 second by second
        </Title>
        {!first || !last ? (
          <Text size="sm">Neither run has seconds to draw.</Text>
        ) : (
          <>
            <Text size="xs" c="dimmed">
              Response time in ms by the time since every worker had started.
              {warmupLeftOut && ' The first seconds are the warm-up, which the numbers above leave out.'}
            </Text>
            <div
              role="img"
              aria-label={`p95 per second in ms of both runs over ${last.second - first.second + 1} seconds; highest: run #${a.run.id} ${formatMs(peak('a'))} (dashed), run #${b.run.id} ${formatMs(peak('b'))}. Every value is on the page of each run.`}
            >
              <LineChart
                h={260}
                data={p95PerSecond}
                dataKey="second"
                series={[
                  { name: 'a', label: `Run #${a.run.id}`, color: 'orange.8', strokeDasharray: '6 4' },
                  { name: 'b', label: `Run #${b.run.id}`, color: 'blue.6' },
                ]}
                withLegend
                withDots={false}
                curveType="linear"
                connectNulls={false}
                xAxisProps={{
                  type: 'number',
                  domain: [first.second, last.second],
                  tickFormatter: (value: number) => formatOffset(value),
                  allowDecimals: false,
                }}
                valueFormatter={(value) => formatMs(value)}
                tooltipProps={{ labelFormatter: (value) => formatOffset(Number(value)) }}
                tooltipAnimationDuration={0}
              />
            </div>
          </>
        )}
      </Stack>
    </Paper>
  )
}
