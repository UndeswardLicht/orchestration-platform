import { Badge } from '@mantine/core'
import { VERDICT_COLOR, VERDICT_HINT, VERDICT_LABEL, type RuleResult, type Verdict } from './describe.ts'

/**
 * The run's verdict (US-13) as a dot badge, so it does not look like the run's status next to it. `labelled`
 * adds the word "Verdict" where no column header says it (the run page, the run cards).
 */
export function VerdictBadge({ verdict, labelled = false }: { verdict: Verdict; labelled?: boolean }) {
  return (
    <Badge variant="dot" color={VERDICT_COLOR[verdict]} title={VERDICT_HINT[verdict]}>
      {labelled ? `Verdict: ${VERDICT_LABEL[verdict]}` : VERDICT_LABEL[verdict]}
    </Badge>
  )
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
