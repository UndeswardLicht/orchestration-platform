import { Badge, type BadgeProps } from '@mantine/core'
import {
  FIRST_BASELINE_HINT,
  VERDICT_COLOR,
  VERDICT_HINT,
  type RuleResult,
  type Verdict,
  verdictLabel,
} from './describe.ts'

/**
 * The run's verdict (US-13) as a dot badge, so it does not look like the run's status next to it. `labelled`
 * adds the word "Verdict" where no column header says it (the run page, the run cards).
 *
 * FAIL and WARN are filled: they are what a reader looks for, and a dot was weaker than the green status
 * (HE-21). The run that is the `baseline` itself reads "Not compared", because "No baseline" next to its
 * Baseline badge looked like a contradiction (HE-20).
 */
export function VerdictBadge({
  verdict,
  labelled = false,
  baseline = false,
}: {
  verdict: Verdict
  labelled?: boolean
  baseline?: boolean
}) {
  const first = baseline && verdict === 'NO_BASELINE'
  const label = verdictLabel(verdict, baseline)
  return (
    <Badge {...LOOK[verdict]} title={first ? FIRST_BASELINE_HINT : VERDICT_HINT[verdict]}>
      {labelled ? `Verdict: ${label}` : label}
    </Badge>
  )
}

/** White on red.9 is 5.5:1 and black on yellow.5 about 13:1, in both themes (NFR-08). */
const LOOK: Record<Verdict, Pick<BadgeProps, 'variant' | 'color' | 'c'>> = {
  PENDING: { variant: 'dot', color: VERDICT_COLOR.PENDING },
  PASS: { variant: 'dot', color: VERDICT_COLOR.PASS },
  WARN: { variant: 'filled', color: 'yellow.5', c: 'black' },
  FAIL: { variant: 'filled', color: 'red.9' },
  NO_BASELINE: { variant: 'dot', color: VERDICT_COLOR.NO_BASELINE },
  ERROR: { variant: 'dot', color: VERDICT_COLOR.ERROR },
}

const RULE_COLOR: Record<RuleResult['status'], string> = { PASS: 'green', WARN: 'yellow', FAIL: 'red' }
const RULE_LABEL: Record<RuleResult['status'], string> = { PASS: 'Kept', WARN: 'Warn', FAIL: 'Broken' }

/** How one rule came out (US-13). */
export function RuleStatusBadge({ status }: { status: RuleResult['status'] }) {
  return (
    <Badge variant="light" color={RULE_COLOR[status]}>
      {RULE_LABEL[status]}
    </Badge>
  )
}
