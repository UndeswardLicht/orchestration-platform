import {
  Alert,
  Anchor,
  Button,
  Center,
  Group,
  Loader,
  Modal,
  Paper,
  SimpleGrid,
  Stack,
  Table,
  Text,
  Title,
} from '@mantine/core'
import { useMediaQuery } from '@mantine/hooks'
import { useState, type ReactNode } from 'react'
import { Link, useParams } from 'react-router'
import { ApiError } from '../api/problem.ts'
import { canChange } from '../auth/roles.ts'
import { useCurrentUser } from '../auth/session.ts'
import { formatDateTime, formatRequestRate } from '../format.ts'
import { comparePath } from '../compare/api.ts'
import { LiveStatus } from '../live/LiveStatus.tsx'
import {
  canBeCancelled,
  isActive,
  useCancelRun,
  useRun,
  useRunSeconds,
  type RunSegment,
  type RunSummary,
} from '../runs/api.ts'
import { describeK6Resources } from '../settings/api.ts'
import {
  describePreviousAttempts,
  describeProfile,
  describeReassignment,
  describeReported,
  describeSegmentLoad,
  formatDuration,
  ratePerWorker,
  sharePerWorker,
  vusPerWorker,
} from '../runs/describe.ts'
import { useRunLive } from '../runs/live.ts'
import { LiveNow } from '../runs/LiveNow.tsx'
import { BaselineBadge } from '../baselines/BaselineBadge.tsx'
import { BaselineNote } from '../baselines/BaselineNote.tsx'
import { SetBaseline } from '../baselines/SetBaseline.tsx'
import { RunFailure, ScriptErrors } from '../runs/K6Errors.tsx'
import { PerSecond } from '../runs/PerSecond.tsx'
import { Results } from '../runs/Results.tsx'
import { ReassignedBadge, RunStatusBadge, SegmentStatusBadge } from '../runs/StatusBadge.tsx'
import { VerdictBadge } from '../verdicts/VerdictBadge.tsx'
import { VerdictPanel } from '../verdicts/VerdictPanel.tsx'
import { hostOf } from '../targets/api.ts'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'
import touch from '../styles/touch.module.css'

/** Mantine's `md` breakpoint: the segment table from here up, cards below (US-25). */
const WIDE = '(min-width: 62em)'

/**
 * One run (US-03): status, what it measured (US-10) with a chart and table of every second (sprint item 7),
 * every parameter, and which worker runs which segment
 * with its share of the load (US-05). Developers and admins can cancel it while it is QUEUED or RUNNING
 * (US-04). While the run can change, its live stream (US-09) pushes every change and every second; only
 * while the stream is unavailable is the run read again every 2 s. Once the run has ended, its verdict (US-13)
 * follows by the same way, about a second after its results.
 */
export function RunPage() {
  const id = Number(useParams().id)
  return Number.isSafeInteger(id) && id > 0 ? <RunView id={id} /> : <NotFound />
}

function NotFound() {
  return (
    <Stack>
      <Title order={2}>Run not found</Title>
      <Text>There is no run at this address. It may have a different id.</Text>
      <BackLink />
    </Stack>
  )
}

function BackLink() {
  return (
    <Anchor component={Link} to="/runs" size="sm" className={touch.link}>
      ← All runs
    </Anchor>
  )
}

function RunView({ id }: { id: number }) {
  // Read again only while the live stream is unavailable; set from the stream's state below
  const [poll, setPoll] = useState(false)
  const query = useRun(id, poll)
  const seconds = useRunSeconds(id, query.data, poll)
  const live = useRunLive(id, query.data)
  if (poll === live.streaming) setPoll(!live.streaming)
  const wide = useMediaQuery(WIDE, false, { getInitialValueInEffect: false })

  if (query.isPending) {
    return (
      <Center py="xl">
        <Loader aria-label="Loading the run" />
      </Center>
    )
  }
  if (query.isError && query.error instanceof ApiError && query.error.status === 404) return <NotFound />
  // A later read that fails keeps what the page shows (DEF-18); the live status says that it may be old
  if (!query.data) {
    return (
      <Stack>
        <BackLink />
        <Alert color="red" title="Could not load the run">
          {query.error?.message}
        </Alert>
      </Stack>
    )
  }

  const { run, segments, summary, baseline, verdict } = query.data
  return (
    <Stack maw={1200}>
      <BackLink />
      <Group justify="space-between" gap="sm" wrap="wrap">
        <Group gap="sm" wrap="wrap">
          <Title order={2}>Run #{run.id}</Title>
          <RunStatusBadge status={run.status} />
          {run.verdict && <VerdictBadge verdict={run.verdict} baseline={run.baseline} labelled />}
          {run.reassigned && <ReassignedBadge />}
          {run.baseline && <BaselineBadge />}
        </Group>
        <Group gap="sm">
          {/* US-19: once the results are final; the baseline is the reference */}
          {baseline && !run.baseline && summary?.done && (
            <Button component={Link} to={comparePath(baseline.runId, run.id)} variant="default">
              Compare with the baseline
            </Button>
          )}
          <SetBaseline run={run} summary={summary} current={baseline} />
          <CancelRun run={run} />
        </Group>
      </Group>
      <StatusLine run={run} withTarget={query.data.cancelledWithTarget} />
      <BaselineNote run={run} baseline={baseline} />
      <LiveStatus
        state={live.state}
        fallback="Until then the page reads the run every 2 s; values may be a few seconds old."
      />

      {run.status === 'FAILED' && run.failureReason && (
        <RunFailure reason={run.failureReason} errors={query.data.k6Errors} />
      )}

      <ScriptErrors status={run.status} errors={query.data.k6Errors} />

      {run.status === 'CANCELLED' && run.failureReason && (
        // Orange alerts get a darker title from the theme (NFR-08)
        <Alert color="orange" title="Not every worker confirmed that k6 stopped">
          <Text size="sm" className={text.wrapAnywhere}>
            {run.failureReason}
          </Text>
        </Alert>
      )}

      {run.reassigned && <Reassignment segments={segments} />}

      {live.latest && (run.status === 'RUNNING' || run.status === 'CANCELLING') && (
        <LiveNow latest={live.latest} workers={run.workers} />
      )}
      {!isActive(run.status) && <VerdictPanel run={run} verdict={verdict} wide={wide} />}
      <Results run={run} summary={summary} />
      {seconds.data && seconds.data.length > 0 && (
        <PerSecond
          run={run}
          seconds={seconds.data}
          summary={summary}
          baselineP95={run.baseline ? undefined : baseline?.p95}
        />
      )}
      {seconds.error && !seconds.data && (
        <Alert color="yellow" title="Could not load the seconds">
          {seconds.error.message}
        </Alert>
      )}

      <Parameters run={run} />

      <Title order={3} size="h4">
        Segments
      </Title>
      {wide ? <SegmentTable segments={segments} /> : <SegmentCards segments={segments} />}
    </Stack>
  )
}

/**
 * The Cancel button (US-04) with a confirmation, for developers and admins while the run is QUEUED or
 * RUNNING. The Control Service checks the role again; a run that ended meanwhile is refused (409) and the
 * page then shows its real status.
 */
function CancelRun({ run }: { run: RunSummary }) {
  const { data: user } = useCurrentUser()
  const [asking, setAsking] = useState(false)
  const cancel = useCancelRun(run.id)

  if (!canChange(user) || !canBeCancelled(run.status)) return null
  const close = () => {
    setAsking(false)
    cancel.reset()
  }
  return (
    <>
      {/* The theme's error red keeps 4.5:1 in both themes (NFR-08); Mantine's default red is lighter */}
      <Button variant="outline" color="var(--mantine-color-error)" onClick={() => setAsking(true)}>
        Cancel run
      </Button>
      <Modal
        opened={asking}
        onClose={close}
        title={`Cancel run #${run.id}?`}
        centered
        closeButtonProps={{ 'aria-label': 'Close without cancelling' }}
      >
        <Stack gap="sm">
          <Text size="sm">
            Every worker stops k6 within 10 s. What was measured until then is kept and marked as partial. A cancelled
            run cannot be resumed; start it again to repeat it.
          </Text>
          {cancel.isError && (
            <Alert color="red" role="alert">
              {cancel.error.message}
            </Alert>
          )}
          <Group justify="flex-end" gap="sm">
            <Button variant="default" onClick={close}>
              Keep running
            </Button>
            <Button
              color="red.9"
              loading={cancel.isPending}
              onClick={() => cancel.mutate(undefined, { onSuccess: close })}
            >
              Cancel run
            </Button>
          </Group>
        </Stack>
      </Modal>
    </>
  )
}

/** What happened to the run's lost workers (US-07). */
function Reassignment({ segments }: { segments: RunSegment[] }) {
  return (
    // Cyan alerts get a darker title from the theme (NFR-08)
    <Alert color="cyan" title="A worker was replaced during this run">
      <Stack gap={4}>
        {describeReassignment(segments).map((line) => (
          <Text key={line} size="sm" className={text.wrapAnywhere}>
            {line}
          </Text>
        ))}
        <Text size="sm">
          The lost worker's seconds are kept. Seconds in which it was missing are left out of the results, so they do
          not show as lower load.
        </Text>
      </Stack>
    </Alert>
  )
}

function StatusLine({ run, withTarget }: { run: RunSummary; withTarget: boolean }) {
  const by = `${run.cancelledBy ?? 'a user'} ${run.cancelRequestedAt ? formatDateTime(run.cancelRequestedAt) : ''}`
  // DEF-14: nobody pressed Cancel; the host may no longer be loaded
  const cancelled = withTarget
    ? `Cancelled because its target ${hostOf(run.targetUrl)} was deleted by ${by}`
    : `Cancelled by ${by}`
  const text: Record<RunSummary['status'], string> = {
    QUEUED: 'Waiting until every worker has started k6.',
    RUNNING: `Every worker is generating load since ${run.startedAt ? formatDateTime(run.startedAt) : '–'}.`,
    CANCELLING: `${cancelled}. Waiting until every worker has stopped k6 (at most 10 s).`,
    COMPLETED: `Finished ${run.finishedAt ? formatDateTime(run.finishedAt) : ''}.`,
    FAILED: `Stopped ${run.finishedAt ? formatDateTime(run.finishedAt) : ''}.`,
    CANCELLED: `${cancelled}. Stopped ${run.finishedAt ? formatDateTime(run.finishedAt) : ''}.`,
  }
  return (
    <Text size="sm" aria-live={isActive(run.status) ? 'polite' : undefined}>
      {text[run.status]}
    </Text>
  )
}

function Parameter({ label, children }: { label: string; children: ReactNode }) {
  return (
    <Stack gap={2}>
      <Text size="xs" c="dimmed" component="dt">
        {label}
      </Text>
      <Text size="sm" component="dd" m={0} className={text.wrapAnywhere}>
        {children}
      </Text>
    </Stack>
  )
}

/** Everything needed to repeat the run exactly (KPI-5). */
function Parameters({ run }: { run: RunSummary }) {
  const perWorker =
    'rate' in run.profile
      ? `${ratePerWorker(run.profile.rate, run.workers)} iterations/s each`
      : `${vusPerWorker(run.profile.vus, run.workers)} each`
  return (
    <Paper withBorder p="md">
      <SimpleGrid cols={{ base: 1, xs: 2, md: 3 }} component="dl" m={0} spacing="md">
        <Parameter label="Scenario">
          <Anchor
            component={Link}
            to={`/scenarios/${run.scenarioId}?version=${run.scenarioVersion}`}
            className={touch.link}
          >
            {run.scenarioName} v{run.scenarioVersion}
          </Anchor>
        </Parameter>
        <Parameter label="Target">{run.targetUrl}</Parameter>
        <Parameter label="Load">{describeProfile(run.profile)}</Parameter>
        <Parameter label="Workers">
          {run.workers} ({perWorker})
        </Parameter>
        <Parameter label="Duration">{formatDuration(run.durationSec)}</Parameter>
        <Parameter label="Request rate cap">
          {run.rpsLimit == null
            ? 'None (started before the limits)'
            : `${formatRequestRate(run.rpsLimit)} (${sharePerWorker(run.rpsLimit, run.workers)} per worker)`}
        </Parameter>
        <Parameter label="k6 container">
          {run.k6Cpus == null || run.k6MemoryMb == null
            ? "The worker's own defaults (started before this setting)"
            : `${describeK6Resources(run.k6Cpus, run.k6MemoryMb)} on each worker`}
        </Parameter>
        <Parameter label="Warm-up">
          {run.warmupSec == null
            ? 'Not recorded (started before this setting)'
            : run.warmupSec === 0
              ? 'None'
              : `${formatDuration(run.warmupSec)}, left out of the results`}
        </Parameter>
        <Parameter label="Started by">
          {run.startedBy} ({run.source === 'API' ? 'API token' : 'web app'}) on {formatDateTime(run.createdAt)}
        </Parameter>
      </SimpleGrid>
    </Paper>
  )
}

function time(iso: string | null | undefined) {
  return iso ? <time dateTime={iso}>{formatDateTime(iso)}</time> : '–'
}

/** What the worker reported so far (T-05); percentiles come with the cluster view (US-10). */
function Reported({ segment }: { segment: RunSegment }) {
  const reported = describeReported(segment.metrics)
  if (!reported) return <>–</>
  return (
    <>
      {reported.main}
      <Text size="xs" c="dimmed">
        {reported.counts}
      </Text>
    </>
  )
}

/** The workers that ran the segment before it was reissued (US-07), with its attempt number. */
function Earlier({ segment }: { segment: RunSegment }) {
  const earlier = describePreviousAttempts(segment)
  if (!earlier) return null
  return (
    <Text size="xs" c="dimmed" className={text.wrapWords}>
      Attempt {segment.attempt}. {earlier}
    </Text>
  )
}

function reportedLine(segment: RunSegment) {
  const reported = describeReported(segment.metrics)
  return reported ? `Reported ${reported.main} · ${reported.counts}` : 'No metrics reported yet'
}

function SegmentTable({ segments }: { segments: RunSegment[] }) {
  return (
    <Table striped verticalSpacing="sm" aria-label="Segments">
      <Table.Thead>
        <Table.Tr>
          <Table.Th>#</Table.Th>
          <Table.Th>Segment</Table.Th>
          <Table.Th>Worker</Table.Th>
          <Table.Th>Load</Table.Th>
          <Table.Th>Reported</Table.Th>
          <Table.Th>Status</Table.Th>
          <Table.Th>Started</Table.Th>
          <Table.Th>Ended</Table.Th>
          <Table.Th>Exit code</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {segments.map((segment) => (
          <Table.Tr key={segment.index}>
            <Table.Td>{segment.index + 1}</Table.Td>
            <Table.Td>{segment.segment}</Table.Td>
            <Table.Td className={text.breakAll}>
              {segment.workerName}
              <Earlier segment={segment} />
            </Table.Td>
            <Table.Td>
              {describeSegmentLoad(segment.load)}
              {segment.rpsLimit != null && (
                <Text size="xs" c="dimmed">
                  at most {formatRequestRate(segment.rpsLimit)}
                </Text>
              )}
            </Table.Td>
            <Table.Td>
              <Reported segment={segment} />
            </Table.Td>
            <Table.Td>
              <SegmentStatusBadge status={segment.status} />
            </Table.Td>
            <Table.Td>{time(segment.startedAt)}</Table.Td>
            <Table.Td>{time(segment.finishedAt)}</Table.Td>
            <Table.Td>{segment.exitCode ?? '–'}</Table.Td>
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  )
}

function SegmentCards({ segments }: { segments: RunSegment[] }) {
  return (
    <Stack gap="sm" component="ul" className={layout.plainList} aria-label="Segments">
      {segments.map((segment) => (
        <Paper key={segment.index} withBorder p="md" component="li">
          <Stack gap={4}>
            <Group justify="space-between" wrap="nowrap" gap="xs">
              <Text fw={600}>
                Segment {segment.index + 1} ({segment.segment})
              </Text>
              <SegmentStatusBadge status={segment.status} />
            </Group>
            <Text size="sm" className={text.breakAll}>
              Worker {segment.workerName}
            </Text>
            <Earlier segment={segment} />
            <Text size="sm">
              Load {describeSegmentLoad(segment.load)}
              {segment.rpsLimit != null && `, at most ${formatRequestRate(segment.rpsLimit)}`}
            </Text>
            <Text size="sm">{reportedLine(segment)}</Text>
            <Text size="sm">
              Started {time(segment.startedAt)} · ended {time(segment.finishedAt)}
              {segment.exitCode !== null && segment.exitCode !== undefined && ` · exit code ${segment.exitCode}`}
            </Text>
          </Stack>
        </Paper>
      ))}
    </Stack>
  )
}
