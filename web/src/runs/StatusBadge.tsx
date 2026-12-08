import { Badge } from '@mantine/core'
import type { RunStatus, SegmentStatus } from './api.ts'
import { REASSIGNED_HINT, RUN_STATUS_HINT, SEGMENT_STATUS_HINT } from './describe.ts'

/**
 * A tint of the status color behind the theme's text color (set for every light badge in theme.ts), as on
 * the workers page: every status keeps 4.5:1 contrast in both themes (NFR-08).
 */
const COLOR: Record<RunStatus | SegmentStatus, string> = {
  QUEUED: 'gray',
  ASSIGNED: 'gray',
  RUNNING: 'blue',
  COMPLETED: 'green',
  FINISHED: 'green',
  FAILED: 'red',
  CANCELLING: 'yellow',
  CANCELLED: 'orange',
  LOST: 'grape',
}

export function RunStatusBadge({ status }: { status: RunStatus }) {
  return (
    <Badge variant="light" color={COLOR[status]} title={RUN_STATUS_HINT[status]}>
      {status}
    </Badge>
  )
}

/** A worker was lost during the run and replaced, or its segment ended LOST (US-07). */
export function ReassignedBadge() {
  return (
    <Badge variant="light" color="cyan" title={REASSIGNED_HINT}>
      Reassigned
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
