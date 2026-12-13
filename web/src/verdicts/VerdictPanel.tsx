import { Anchor, Group, Loader, Paper, Stack, Table, Text, Title } from '@mantine/core'
import { Link } from 'react-router'
import { formatDateTime } from '../format.ts'
import { showCondition } from '../rules/describe.ts'
import type { RunSummary } from '../runs/api.ts'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'
import touch from '../styles/touch.module.css'
import {
  compared,
  describeDelay,
  describeOutcome,
  describeStreak,
  formatDiff,
  formatValue,
  VERDICT_HINT,
  type RuleResult,
  type RunVerdict,
} from './describe.ts'
import { RuleStatusBadge, VerdictBadge } from './VerdictBadge.tsx'

/**
 * The verdict of an ended run (US-13): the run compared with its scenario's baseline by the threshold rules,
 * computed once about a second after the end. Each rule shows the baseline's and the run's value, the limit,
 * the difference and whether it was kept: a table from `md` up, cards below (US-25). The page shows it once the
 * run has ended; until the verdict is stored, the live stream keeps the page reading, so it arrives by itself.
 */
export function VerdictPanel({
  run,
  verdict,
  wide,
}: {
  run: RunSummary
  verdict: RunVerdict | null | undefined
  wide: boolean
}) {
  return (
    <Paper withBorder p="md" component="section" aria-labelledby="verdict-title">
      <Stack gap="sm">
        <Group gap="xs" wrap="wrap">
          <Title order={3} size="h4" id="verdict-title">
            Verdict
          </Title>
          {run.verdict && <VerdictBadge verdict={run.verdict} />}
        </Group>
        <Body run={run} verdict={verdict} wide={wide} />
      </Stack>
    </Paper>
  )
}

function Body({ run, verdict, wide }: { run: RunSummary; verdict: RunVerdict | null | undefined; wide: boolean }) {
  if (!run.verdict) {
    return (
      <Text size="sm">No verdict: this run ended before runs were compared with their baseline automatically.</Text>
    )
  }
  if (run.verdict === 'PENDING' || !verdict) {
    return (
      <Group gap="xs" wrap="nowrap">
        <Loader size="xs" aria-hidden />
        <Text size="sm" aria-live="polite">
          Comparing the run with its scenario&apos;s baseline…
        </Text>
      </Group>
    )
  }
  if (!compared(verdict.verdict)) {
    return (
      <>
        <Text size="sm" aria-live="polite" className={text.wrapWords}>
          {verdict.reason}
        </Text>
        {verdict.verdict === 'NO_BASELINE' && <HowToSetABaseline run={run} />}
        <Computed verdict={verdict} />
      </>
    )
  }
  return (
    <>
      <Text size="sm" aria-live="polite">
        {VERDICT_HINT[verdict.verdict]}: {describeOutcome(verdict.rules)}
      </Text>
      {verdict.baselineRunId != null && (
        <Text size="sm">
          Compared with the baseline,{' '}
          <Anchor component={Link} to={`/runs/${verdict.baselineRunId}`} className={touch.link} underline="always">
            run #{verdict.baselineRunId}
          </Anchor>
          , under the rules as they were then.
        </Text>
      )}
      {wide ? <ResultTable rules={verdict.rules} /> : <ResultCards rules={verdict.rules} />}
      <Computed verdict={verdict} />
    </>
  )
}

/** NO_BASELINE: what to do so that the next runs are compared. */
function HowToSetABaseline({ run }: { run: RunSummary }) {
  return (
    <Text size="sm" className={text.wrapWords}>
      To compare the runs of {run.scenarioName}, a developer or admin opens a completed run of it and chooses{' '}
      <strong>Set as baseline</strong>
      {run.status === 'COMPLETED' ? ' (this run can be the one)' : ''}. The scenario then gets two default rules if it
      has none; see its{' '}
      <Anchor component={Link} to={`/scenarios/${run.scenarioId}`} className={touch.link} underline="always">
        threshold rules
      </Anchor>
      .
    </Text>
  )
}

/** When the verdict was computed, and how soon after the last worker report (KPI-4). */
function Computed({ verdict }: { verdict: RunVerdict }) {
  const delay = describeDelay(verdict)
  return (
    <Text size="xs" c="dimmed">
      Computed <time dateTime={verdict.computedAt}>{formatDateTime(verdict.computedAt)}</time>
      {delay ? `, ${delay}` : ''}.
    </Text>
  )
}

/** Confirmation (US-14): on how many runs in a row a broken rule was broken, when it asks for more than one. */
function Streak({ rule }: { rule: RuleResult }) {
  const streak = describeStreak(rule)
  return streak ? (
    <Text size="xs" c="dimmed" mt={4} className={text.wrapWords}>
      Broken on {streak}
    </Text>
  ) : null
}

function ResultTable({ rules }: { rules: RuleResult[] }) {
  return (
    <Table striped verticalSpacing="sm" aria-label="Threshold rules checked">
      <Table.Thead>
        <Table.Tr>
          <Table.Th>Rule</Table.Th>
          <Table.Th>Baseline value</Table.Th>
          <Table.Th>Actual value</Table.Th>
          <Table.Th>Limit</Table.Th>
          <Table.Th>Difference</Table.Th>
          <Table.Th>Status</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {rules.map((rule) => (
          <Table.Tr key={rule.ruleId}>
            <Table.Td>{showCondition(rule)}</Table.Td>
            <Table.Td>{formatValue(rule.metric, rule.baseline)}</Table.Td>
            <Table.Td>{formatValue(rule.metric, rule.actual)}</Table.Td>
            <Table.Td>
              {rule.operator === 'LTE' ? '≤ ' : '≥ '}
              {formatValue(rule.metric, rule.limit)}
            </Table.Td>
            <Table.Td>{formatDiff(rule)}</Table.Td>
            <Table.Td>
              <RuleStatusBadge status={rule.status} />
              <Streak rule={rule} />
            </Table.Td>
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  )
}

function ResultCards({ rules }: { rules: RuleResult[] }) {
  return (
    <Stack gap="sm" component="ul" className={layout.plainList} aria-label="Threshold rules checked">
      {rules.map((rule) => (
        <Paper key={rule.ruleId} withBorder p="sm" component="li">
          <Stack gap={4}>
            <Group justify="space-between" wrap="nowrap" gap="xs" align="flex-start">
              <Text fw={600} size="sm" className={text.wrapWords}>
                {showCondition(rule)}
              </Text>
              <RuleStatusBadge status={rule.status} />
            </Group>
            <Text size="sm">
              Baseline value {formatValue(rule.metric, rule.baseline)} · actual value{' '}
              {formatValue(rule.metric, rule.actual)}
            </Text>
            <Text size="sm">
              Limit {rule.operator === 'LTE' ? '≤' : '≥'} {formatValue(rule.metric, rule.limit)} · difference{' '}
              {formatDiff(rule)}
            </Text>
            <Streak rule={rule} />
          </Stack>
        </Paper>
      ))}
    </Stack>
  )
}
