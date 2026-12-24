import { Button, Group, Text } from '@mantine/core'
import { Link } from 'react-router'
import type { RunSummary } from '../runs/api.ts'
import layout from '../styles/layout.module.css'
import { comparePath } from './api.ts'

/** What the choice needs to know of a run; it may be on another page of the list. */
export type ChosenRun = Pick<RunSummary, 'id' | 'createdAt'>

/**
 * Says which runs of the list are chosen and opens their comparison (US-19). The run requested first is the
 * reference, whichever was ticked first; the page can swap them. Once a run is chosen the bar stays in view while the
 * list scrolls, so that Compare is at hand below twenty cards on a phone.
 */
export function CompareSelection({ selected, onClear }: { selected: ChosenRun[]; onClear: () => void }) {
  const [older, newer] = [...selected]
    .sort((a, b) => Date.parse(a.createdAt) - Date.parse(b.createdAt) || a.id - b.id)
    .map((run) => run.id)
  return (
    <Group
      justify="space-between"
      gap="sm"
      role="group"
      aria-label="Compare two runs"
      className={older === undefined ? undefined : layout.stickyBar}
    >
      <Text size="sm" role="status">
        {older === undefined
          ? 'Tick two runs to compare them.'
          : newer === undefined
            ? `Run #${older} is chosen. Tick another run to compare it with.`
            : `Runs #${older} and #${newer} are chosen.`}
      </Text>
      {older !== undefined && (
        <Group gap="xs">
          <Button variant="subtle" size="xs" onClick={onClear}>
            Clear selection
          </Button>
          {newer !== undefined && (
            <Button component={Link} to={comparePath(older, newer)} size="xs">
              Compare
            </Button>
          )}
        </Group>
      )}
    </Group>
  )
}
