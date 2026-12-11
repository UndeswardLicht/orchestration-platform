import { Badge } from '@mantine/core'

export const BASELINE_HINT = "The scenario's baseline: later runs of the scenario are compared with this run"

/** The run is its scenario's active baseline (US-11). */
export function BaselineBadge() {
  return (
    <Badge variant="light" color="violet" title={BASELINE_HINT}>
      Baseline
    </Badge>
  )
}
