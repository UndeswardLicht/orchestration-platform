import {
  ActionIcon,
  Alert,
  Box,
  Button,
  Group,
  Loader,
  NavLink,
  Notification,
  NumberInput,
  Pagination,
  Paper,
  PasswordInput,
  SegmentedControl,
  Select,
  SimpleGrid,
  Stack,
  Table,
  Text,
  TextInput,
  Title,
  useMantineTheme,
} from '@mantine/core'
import type { ReactNode } from 'react'
import { failureToast } from '../api/globalErrors.ts'
import { ApiError } from '../api/problem.ts'
import { LiveStatus } from '../live/LiveStatus.tsx'
import { RUN_STATUSES } from '../runs/api.ts'
import { ReassignedBadge, RunStatusBadge, SegmentStatusBadge } from '../runs/StatusBadge.tsx'
import { RuleStatusBadge, VerdictBadge } from '../verdicts/VerdictBadge.tsx'
import classes from './ComponentSheet.module.css'

/**
 * The component library of the Adaptive UI mockups (adaptive-ui/README.md): the app's own components and
 * theme, each in the states a user can meet. Not part of the app: `npm run mockups` opens it from the dev
 * server (`/mockups/components.html`) and screenshots every section at desktop and phone size. Hover and
 * focus are forced by the screenshot script on the elements marked `data-force`.
 */
export function ComponentSheet() {
  const theme = useMantineTheme()
  const serverError = failureToast(
    new ApiError(500, { status: 500, correlationId: '4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61' }, 'HTTP 500'),
  )!
  const forbidden = failureToast(new ApiError(403, { status: 403 }, 'HTTP 403'))!

  return (
    <Stack gap="xl" p="md" className={classes.sheet}>
      <Section
        id="colours"
        title="Colours"
        note="Mantine palette; text on every background keeps at least 4.5:1 (WCAG AA)"
      >
        <SimpleGrid cols={{ base: 2, sm: 4 }}>
          {[
            ['Primary (indigo 7)', 'indigo', 7, 'Buttons, links, active navigation'],
            ['Text', 'dark', 7, 'Body text, badge labels'],
            ['Dimmed text (gray 7)', 'gray', 7, 'Hints, secondary text'],
            ['Border (gray 3)', 'gray', 3, 'Cards, inputs, tables'],
            ['Running (blue)', 'blue', 1, 'RUNNING badge background'],
            ['Completed (green)', 'green', 1, 'COMPLETED badge background'],
            ['Failed / error (red)', 'red', 8, 'Errors, destructive buttons'],
            ['Warning (yellow, orange)', 'orange', 1, 'Cancelled, warnings'],
          ].map(([label, colour, shade, use]) => (
            <Specimen key={label as string} label={label as string}>
              <Box className={classes.swatch} bg={`${colour}.${shade}`} />
              <Text size="xs" c="dimmed">
                {theme.colors[colour as string][shade as number]} · {use}
              </Text>
            </Specimen>
          ))}
        </SimpleGrid>
      </Section>

      <Section
        id="typography"
        title="Typography"
        note="System font stack; sizes in rem, so they follow the user's text size"
      >
        <Stack gap="xs">
          <Title order={1} size="h3">
            H1 · LTP (header)
          </Title>
          <Title order={2}>H2 · Page title</Title>
          <Title order={3}>H3 · Section title</Title>
          <Title order={4}>H4 · Card title</Title>
          <Text size="md">Body (md, 1rem): the run uses 4 workers for 2 min.</Text>
          <Text size="sm">Small (sm, 0.875rem): tables, cards, form descriptions.</Text>
          <Text size="xs" c="dimmed">
            Extra small (xs, 0.75rem), dimmed: hints and timestamps.
          </Text>
        </Stack>
      </Section>

      <Section id="buttons" title="Buttons" note="Touch screens and widths under 768 px: at least 44 px high">
        <StateGrid
          states={['Default', 'Hover', 'Focus (keyboard)', 'Pressed', 'Disabled', 'Loading']}
          rows={[
            ['Primary', (force) => <Button {...force}>Start run</Button>],
            [
              'Secondary',
              (force) => (
                <Button variant="default" {...force}>
                  Edit script
                </Button>
              ),
            ],
            [
              'Light',
              (force) => (
                <Button variant="light" {...force}>
                  Verify now
                </Button>
              ),
            ],
            [
              'Destructive',
              (force) => (
                <Button color="red" {...force}>
                  Cancel run
                </Button>
              ),
            ],
          ]}
        />
      </Section>

      <Section id="inputs" title="Form fields" note="Label above, description below, error in red under the field">
        <SimpleGrid cols={{ base: 1, sm: 3 }}>
          <Specimen label="Default">
            <TextInput label="Target URL" placeholder="http://demo-target:8090" description="A verified host" />
          </Specimen>
          <Specimen label="Filled">
            <TextInput label="Target URL" defaultValue="http://demo-target:8090" description="A verified host" />
          </Specimen>
          <Specimen label="Focus">
            <TextInput
              label="Target URL"
              defaultValue="http://demo-target:8090"
              description="A verified host"
              data-force="focus focus-visible"
            />
          </Specimen>
          <Specimen label="Error">
            <TextInput
              label="Workers"
              defaultValue="9"
              error="Only 4 workers are free"
              description="Each runs a share of the load"
            />
          </Specimen>
          <Specimen label="Disabled">
            <TextInput label="Scenario version" defaultValue="3 (latest)" disabled />
          </Specimen>
          <Specimen label="Required">
            <TextInput label="Name" placeholder="Checkout API" required />
          </Specimen>
          <Specimen label="Select">
            <Select label="Status" data={['All', ...RUN_STATUSES]} defaultValue="All" />
          </Specimen>
          <Specimen label="Number">
            <NumberInput label="Max requests per second" defaultValue={1000} />
          </Specimen>
          <Specimen label="Password">
            <PasswordInput label="Password" defaultValue="correct-horse" />
          </Specimen>
          <Specimen label="Segmented control">
            <SegmentedControl data={['Virtual users', 'Arrival rate']} defaultValue="Virtual users" />
          </Specimen>
        </SimpleGrid>
      </Section>

      <Section id="badges" title="Status badges" note="Pale background, dark text: 4.5:1 or more for every status">
        <Stack gap="sm">
          <Specimen label="Run status">
            <Group gap="xs">
              {RUN_STATUSES.map((status) => (
                <RunStatusBadge key={status} status={status} />
              ))}
            </Group>
          </Specimen>
          <Specimen label="Segment status">
            <Group gap="xs">
              {(['ASSIGNED', 'RUNNING', 'FINISHED', 'FAILED', 'LOST'] as const).map((status) => (
                <SegmentStatusBadge key={status} status={status} />
              ))}
              <ReassignedBadge />
            </Group>
          </Specimen>
          <Specimen label="Verdict (dot: not a status); WARN keeps yellow in both themes for US-14">
            <Group gap="xs">
              {(['PENDING', 'PASS', 'WARN', 'FAIL', 'NO_BASELINE', 'ERROR'] as const).map((verdict) => (
                <VerdictBadge key={verdict} verdict={verdict} />
              ))}
            </Group>
          </Specimen>
          <Specimen label="Rule result">
            <Group gap="xs">
              {(['PASS', 'WARN', 'FAIL'] as const).map((status) => (
                <RuleStatusBadge key={status} status={status} />
              ))}
            </Group>
          </Specimen>
          <Specimen label="Live data">
            <Stack gap="xs">
              <LiveStatus state="live" fallback="" />
              <LiveStatus state="connecting" fallback="" />
              <LiveStatus state="reconnecting" fallback="The page reads the run every 2 s meanwhile." />
            </Stack>
          </Specimen>
        </Stack>
      </Section>

      <Section
        id="feedback"
        title="Messages"
        note="Inline alerts in the page; toasts for 403, server errors and lost connections"
      >
        <SimpleGrid cols={{ base: 1, sm: 2 }}>
          <Specimen label="Alert · information">
            <Alert color="blue" title="No scenario yet">
              A run executes a scenario. Create one first.
            </Alert>
          </Specimen>
          <Specimen label="Alert · warning">
            <Alert color="yellow" title="No free worker">
              Every worker is busy, lost or stopped.
            </Alert>
          </Specimen>
          <Specimen label="Alert · error">
            <Alert color="red" title="Could not load the runs">
              The Control Service did not answer.
            </Alert>
          </Specimen>
          <Specimen label="Alert · success (shown once)">
            <Alert color="green" title='Token "nightly smoke" created'>
              Copy it now and store it as a secret of your pipeline. It is shown only this once.
            </Alert>
          </Specimen>
          <Specimen label="Alert · attention">
            <Alert color="orange" title="Not every worker confirmed that k6 stopped">
              Worker worker-3 was lost.
            </Alert>
          </Specimen>
          <Specimen label="Toast · server error">
            <Notification title={serverError.title} color={serverError.color} withBorder>
              {serverError.message}
            </Notification>
          </Specimen>
          <Specimen label="Toast · not allowed">
            <Notification title={forbidden.title} color={forbidden.color} withBorder>
              {forbidden.message}
            </Notification>
          </Specimen>
        </SimpleGrid>
      </Section>

      <Section id="navigation" title="Navigation" note="Side bar from 768 px; behind the burger button below">
        <StateGrid
          states={['Default', 'Hover', 'Focus (keyboard)', 'Active (current page)']}
          rows={[
            [
              'Menu item',
              (force, state) => (
                <NavLink href="#runs" label="Runs" active={state === 'Active (current page)'} {...force} />
              ),
            ],
            [
              'Icon button',
              (force) => (
                <ActionIcon variant="subtle" color="gray" aria-label="Copy" {...force}>
                  ⧉
                </ActionIcon>
              ),
            ],
          ]}
        />
        <Specimen label="Pagination">
          <Pagination total={5} defaultValue={2} size="sm" />
        </Specimen>
      </Section>

      <Section id="data" title="Data display" note="Tables from 768 px; the same data as cards below">
        <SimpleGrid cols={{ base: 1, sm: 2 }}>
          <Specimen label="Table (tablet, desktop)">
            <Table striped withTableBorder>
              <Table.Thead>
                <Table.Tr>
                  <Table.Th>Run</Table.Th>
                  <Table.Th>Status</Table.Th>
                  <Table.Th>Workers</Table.Th>
                </Table.Tr>
              </Table.Thead>
              <Table.Tbody>
                <Table.Tr>
                  <Table.Td>#103</Table.Td>
                  <Table.Td>
                    <RunStatusBadge status="RUNNING" />
                  </Table.Td>
                  <Table.Td>4</Table.Td>
                </Table.Tr>
                <Table.Tr>
                  <Table.Td>#102</Table.Td>
                  <Table.Td>
                    <RunStatusBadge status="COMPLETED" />
                  </Table.Td>
                  <Table.Td>2</Table.Td>
                </Table.Tr>
              </Table.Tbody>
            </Table>
          </Specimen>
          <Specimen label="Card (phone)">
            <Paper withBorder p="md">
              <Group justify="space-between">
                <Text fw={600}>Run #103</Text>
                <RunStatusBadge status="RUNNING" />
              </Group>
              <Text size="sm">Checkout API v3 · 4 workers · 400 VUs for 10 min</Text>
            </Paper>
          </Specimen>
          <Specimen label="Loading">
            <Group>
              <Loader aria-label="Loading runs" />
              <Text size="sm">Shown while a page loads its data</Text>
            </Group>
          </Specimen>
        </SimpleGrid>
      </Section>
    </Stack>
  )
}

function Section({ id, title, note, children }: { id: string; title: string; note: string; children: ReactNode }) {
  return (
    <Paper withBorder p="md" component="section" data-section={id} aria-labelledby={`${id}-title`}>
      <Title order={2} size="h3" id={`${id}-title`}>
        {title}
      </Title>
      <Text size="sm" c="dimmed" mb="md">
        {note}
      </Text>
      {children}
    </Paper>
  )
}

function Specimen({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className={classes.specimen}>
      <Text size="xs" fw={700} tt="uppercase" c="dimmed" className={classes.label}>
        {label}
      </Text>
      {children}
    </div>
  )
}

type Force = { 'data-force'?: string; disabled?: boolean; loading?: boolean }

/** Pseudo-classes the screenshot script forces for each state. */
const FORCED: Record<string, string> = {
  Hover: 'hover',
  'Focus (keyboard)': 'focus focus-visible',
  Pressed: 'hover active',
}

function forceFor(state: string): Force {
  if (state === 'Disabled') return { disabled: true }
  if (state === 'Loading') return { loading: true }
  return FORCED[state] ? { 'data-force': FORCED[state] } : {}
}

/** One row per component, each state labelled: three or more per line on wide screens, two on phones. */
function StateGrid({
  states,
  rows,
}: {
  states: string[]
  rows: [string, (force: Force, state: string) => ReactNode][]
}) {
  return (
    <Stack gap="lg">
      {rows.map(([name, render]) => (
        <Stack key={name} gap="xs">
          <Text size="sm" fw={600}>
            {name}
          </Text>
          <SimpleGrid cols={{ base: 2, sm: 3, md: states.length }}>
            {states.map((state) => (
              <Specimen key={state} label={state}>
                <div>{render(forceFor(state), state)}</div>
              </Specimen>
            ))}
          </SimpleGrid>
        </Stack>
      ))}
    </Stack>
  )
}
