import {
  Alert,
  Anchor,
  Button,
  Center,
  Checkbox,
  Group,
  Loader,
  Pagination,
  Paper,
  Select,
  SimpleGrid,
  Stack,
  Table,
  Text,
  TextInput,
} from '@mantine/core'
import { useMediaQuery } from '@mantine/hooks'
import { useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { BaselineBadge } from '../baselines/BaselineBadge.tsx'
import { CompareSelection, type ChosenRun } from '../compare/CompareSelection.tsx'
import { formatDateTime } from '../format.ts'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'
import touch from '../styles/touch.module.css'
import { VERDICT_LABEL } from '../verdicts/describe.ts'
import { VerdictBadge } from '../verdicts/VerdictBadge.tsx'
import { isActive, RUN_STATUSES, RUNS_PAGE_SIZE, useRuns, type RunStatus, type RunSummary } from './api.ts'
import { describeProfile, formatDuration } from './describe.ts'
import { useRunFilter, VERDICTS } from './filter.ts'
import { ReassignedBadge, RunStatusBadge } from './StatusBadge.tsx'

/** Mantine's `md` breakpoint: the table from here up, cards below (US-25), as on the workers page. */
const WIDE = '(min-width: 62em)'

const ALL = 'ALL'

interface RunListProps {
  /** Names the table or list, e.g. for screen readers. */
  label: string
  /** What {@link useLiveRunLists} says on the page: new and changed runs are pushed, so the list need not ask. */
  live: boolean
  /** Only this scenario's runs (its history, US-18); without it the runs of every scenario. */
  scenarioId?: number
  /** Shown when there is no run at all, below "No runs yet". */
  whenEmpty?: ReactNode
}

/**
 * Runs, newest first, 20 per page, filtered by status, verdict and the day they were requested (US-18). Used by the
 * runs page and by a scenario's run history. The filters live in the address. New, changed and ended runs appear
 * without a reload (RT-1). In a scenario's history two runs can be ticked and compared (US-19): only runs of one
 * scenario are comparable. The choice survives filters and pages, so an old run can be compared with a new one.
 */
export function RunList({ label, live, scenarioId, whenEmpty }: RunListProps) {
  const { filter, page, filtered, badRange, setFilter, setPage, clear } = useRunFilter()
  const runs = useRuns({ ...filter, scenarioId }, page - 1, { live, enabled: !badRange })
  const wide = useMediaQuery(WIDE, false, { getInitialValueInEffect: false })

  const [selected, setSelected] = useState<ChosenRun[]>([])
  const selection: Selection | undefined =
    scenarioId === undefined
      ? undefined
      : {
          selected,
          toggle: ({ id, createdAt }) =>
            setSelected((runs) =>
              runs.some((run) => run.id === id)
                ? runs.filter((run) => run.id !== id)
                : [...runs, { id, createdAt }].slice(0, 2),
            ),
        }

  // With days in the wrong order the last answer would still be shown: it does not belong to these filters
  const data = badRange ? undefined : runs.data
  const pages = data ? Math.ceil(data.total / RUNS_PAGE_SIZE) : 0
  const rows = data && { runs: data.items, label, withScenario: scenarioId === undefined, selection }

  return (
    <Stack>
      <Stack gap="xs" role="group" aria-label="Filters">
        <SimpleGrid cols={{ base: 1, xs: 2, md: 4 }} spacing="sm">
          <Select
            label="Status"
            data={[
              { value: ALL, label: 'All statuses' },
              ...RUN_STATUSES.map((value) => ({ value, label: statusWord(value) })),
            ]}
            value={filter.status ?? ALL}
            onChange={(value) => setFilter({ status: value === ALL ? undefined : (value as RunStatus) })}
            allowDeselect={false}
          />
          <Select
            label="Verdict"
            data={[
              { value: ALL, label: 'All verdicts' },
              ...VERDICTS.map((value) => ({ value, label: VERDICT_LABEL[value] })),
            ]}
            value={filter.verdict ?? ALL}
            onChange={(value) => setFilter({ verdict: VERDICTS.find((verdict) => verdict === value) })}
            allowDeselect={false}
          />
          <TextInput
            label="From"
            type="date"
            value={filter.fromDay ?? ''}
            onChange={(event) => setFilter({ fromDay: event.currentTarget.value })}
          />
          <TextInput
            label="To"
            type="date"
            value={filter.toDay ?? ''}
            onChange={(event) => setFilter({ toDay: event.currentTarget.value })}
            error={badRange ? 'Must not be before "From".' : undefined}
          />
        </SimpleGrid>
        {(data || filtered) && (
          <Group justify="space-between" gap="sm">
            <Text size="sm" c="dimmed" role="status">
              {data && data.total > 0 ? `${data.total} ${data.total === 1 ? 'run' : 'runs'}` : ''}
            </Text>
            {filtered && (
              <Button variant="subtle" size="xs" onClick={clear}>
                Clear filters
              </Button>
            )}
          </Group>
        )}
      </Stack>

      {runs.isPending && !badRange && (
        <Center py="xl">
          <Loader aria-label="Loading runs" />
        </Center>
      )}

      {runs.isError && !badRange && (
        <Alert color="red" title="Could not load the runs">
          {runs.error.message}
        </Alert>
      )}

      {data?.items.length === 0 && (
        <Paper withBorder p="xl">
          <Stack align="center" gap="sm" ta="center">
            <Text fw={600}>
              {data.total > 0
                ? `There is no page ${page} any more`
                : filtered
                  ? 'No runs match these filters'
                  : 'No runs yet'}
            </Text>
            {data.total > 0 ? (
              <Button variant="default" onClick={() => setPage(1)}>
                Show the newest runs
              </Button>
            ) : (
              !filtered && whenEmpty
            )}
          </Stack>
        </Paper>
      )}

      {rows && rows.runs.length > 0 && (
        <>
          {selection && (data.total > 1 || selected.length > 0) && (
            <CompareSelection selected={selected} onClear={() => setSelected([])} />
          )}
          {wide ? <RunTable {...rows} /> : <RunCards {...rows} />}
          {pages > 1 && (
            <Center>
              <Pagination total={pages} value={page} onChange={setPage} size="sm" />
            </Center>
          )}
        </>
      )}
    </Stack>
  )
}

interface RowsProps {
  runs: RunSummary[]
  label: string
  /** The scenario's name in each row; a scenario's own history shows only the version. */
  withScenario: boolean
  /** Ticking runs to compare them; none where the list holds runs of several scenarios. */
  selection?: Selection
}

interface Selection {
  selected: ChosenRun[]
  toggle: (run: ChosenRun) => void
}

/** Ticks the run for a comparison: not while it goes, and not a third one. The label around it is the touch target. */
function CompareCheckbox({ run, selection, text }: { run: RunSummary; selection: Selection; text?: string }) {
  const checked = selection.selected.some((chosen) => chosen.id === run.id)
  return (
    <label className={touch.check}>
      <Checkbox
        size="xs"
        aria-label={`Compare run #${run.id}`}
        checked={checked}
        disabled={!checked && (isActive(run.status) || selection.selected.length >= 2)}
        onChange={() => selection.toggle(run)}
      />
      {text && (
        <Text size="xs" component="span">
          {text}
        </Text>
      )}
    </label>
  )
}

function RunLink({ run }: { run: RunSummary }) {
  return (
    <Anchor component={Link} to={`/runs/${run.id}`} fw={600} className={`${touch.link} ${text.nowrap}`}>
      Run #{run.id}
    </Anchor>
  )
}

/** "Cancelled" for CANCELLED, like the verdicts in the filter next to it (HE-27). */
function statusWord(status: RunStatus): string {
  return status.charAt(0) + status.slice(1).toLowerCase()
}

function load(run: RunSummary): string {
  return `${describeProfile(run.profile)} on ${run.workers} ${run.workers === 1 ? 'worker' : 'workers'}, ${formatDuration(run.durationSec)}`
}

function RunTable({ runs, label, withScenario, selection }: RowsProps) {
  return (
    <Table striped verticalSpacing="sm" aria-label={label}>
      <Table.Thead>
        <Table.Tr>
          {selection && <Table.Th>Compare</Table.Th>}
          <Table.Th>Run</Table.Th>
          <Table.Th>Status</Table.Th>
          <Table.Th>Verdict</Table.Th>
          <Table.Th>{withScenario ? 'Scenario' : 'Version'}</Table.Th>
          <Table.Th>Load</Table.Th>
          <Table.Th>Target</Table.Th>
          <Table.Th>Started</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {runs.map((run) => (
          <Table.Tr key={run.id}>
            {selection && (
              <Table.Td>
                <CompareCheckbox run={run} selection={selection} />
              </Table.Td>
            )}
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
            <Table.Td>{run.verdict ? <VerdictBadge verdict={run.verdict} baseline={run.baseline} /> : '–'}</Table.Td>
            <Table.Td className={text.wrapAnywhere}>
              {withScenario ? `${run.scenarioName} v${run.scenarioVersion}` : `v${run.scenarioVersion}`}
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

function RunCards({ runs, label, withScenario, selection }: RowsProps) {
  return (
    <Stack gap="sm" component="ul" className={layout.plainList} aria-label={label}>
      {runs.map((run) => (
        <Paper key={run.id} withBorder p="md" component="li">
          <Stack gap={4}>
            {/* The badges go below the link when both do not fit in one line (HE-29) */}
            <Group justify="space-between" wrap="wrap" gap="xs">
              <RunLink run={run} />
              <Group gap={4} wrap="wrap">
                <RunStatusBadge status={run.status} />
                {run.verdict && <VerdictBadge verdict={run.verdict} baseline={run.baseline} labelled />}
                {run.reassigned && <ReassignedBadge />}
                {run.baseline && <BaselineBadge />}
              </Group>
            </Group>
            <Text size="sm" className={text.wrapAnywhere}>
              {withScenario ? `${run.scenarioName} v${run.scenarioVersion}` : `Version ${run.scenarioVersion}`}
            </Text>
            <Text size="sm">{load(run)}</Text>
            <Text size="sm" className={text.breakAll}>
              {run.targetUrl}
            </Text>
            <Group justify="space-between" gap="xs">
              <Text size="xs" c="dimmed">
                {formatDateTime(run.createdAt)} by {run.startedBy}
              </Text>
              {selection && <CompareCheckbox run={run} selection={selection} text="Compare" />}
            </Group>
          </Stack>
        </Paper>
      ))}
    </Stack>
  )
}
