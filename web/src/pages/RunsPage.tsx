import { Anchor, Button, Group, Stack, Title } from '@mantine/core'
import { Link } from 'react-router'
import { canChange } from '../auth/roles.ts'
import { useCurrentUser } from '../auth/session.ts'
import { RunList } from '../runs/RunList.tsx'
import touch from '../styles/touch.module.css'

/** The runs of every scenario (US-03), newest first, with the filters of the run history (US-18). */
export function RunsPage() {
  const { data: user } = useCurrentUser()
  const mayStart = canChange(user)
  return (
    <Stack>
      <Group justify="space-between" align="flex-end" wrap="wrap" gap="sm">
        <Title order={2}>Runs</Title>
        {mayStart && (
          <Button component={Link} to="/runs/new">
            Start run
          </Button>
        )}
      </Group>
      <RunList
        label="Runs"
        whenEmpty={
          mayStart && (
            <Anchor component={Link} to="/runs/new" className={touch.link}>
              Start your first run
            </Anchor>
          )
        }
      />
    </Stack>
  )
}
