import { Badge } from '@mantine/core'
import type { RunStatus, SegmentStatus } from './api.ts'
import { RUN_STATUS_HINT, SEGMENT_STATUS_HINT } from './describe.ts'

/** Dark text on a light badge, as on the workers page: every status keeps 4.5:1 contrast (NFR-08). */
const COLOR: Record<RunStatus | SegmentStatus, string> = {
  QUEUED: 'gray',
  ASSIGNED: 'gray',
  RUNNING: 'blue.9',
  COMPLETED: 'green.9',
  FINISHED: 'green.9',
  FAILED: 'red.9',
}

export function RunStatusBadge({ status }: { status: RunStatus }) {
  return (
    <Badge variant="light" color={COLOR[status]} title={RUN_STATUS_HINT[status]}>
      {status}
    </Badge>
  )
}

export function SegmentStatusBadge({ status }: { status: SegmentStatus }) {
  return (
    <Badge variant="light" color={COLOR[status]} title={SEGMENT_STATUS_HINT[status]}>
      {status}
    </Badge>
  )
}
