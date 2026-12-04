import { Badge } from '@mantine/core'
import type { RunStatus, SegmentStatus } from './api.ts'
import { REASSIGNED_HINT, RUN_STATUS_HINT, SEGMENT_STATUS_HINT } from './describe.ts'

/**
 * A pale background in the status color with dark text, as on the workers page: every status keeps
 * 4.5:1 contrast (NFR-08). The text color is set on its own: in Mantine 9 a light badge with a shaded
 * color (such as green.9) gets that color as background and text alike, which hid the label.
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
    <Badge variant="light" color={COLOR[status]} c="dark.7" title={RUN_STATUS_HINT[status]}>
      {status}
    </Badge>
  )
}

/** A worker was lost during the run and replaced, or its segment ended LOST (US-07). */
export function ReassignedBadge() {
  return (
    <Badge variant="light" color="cyan" c="dark.7" title={REASSIGNED_HINT}>
      Reassigned
    </Badge>
  )
}

export function SegmentStatusBadge({ status }: { status: SegmentStatus }) {
  return (
    <Badge variant="light" color={COLOR[status]} c="dark.7" title={SEGMENT_STATUS_HINT[status]}>
      {status}
    </Badge>
  )
}
