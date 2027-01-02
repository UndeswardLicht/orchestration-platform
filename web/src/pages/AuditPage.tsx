import {
  Alert,
  Anchor,
  Badge,
  Box,
  Button,
  Center,
  Group,
  Loader,
  Pagination,
  Paper,
  Select,
  SimpleGrid,
  Stack,
  Table,
  Text,
  TextInput,
  Title,
} from '@mantine/core'
import { useMediaQuery } from '@mantine/hooks'
import { Fragment, useState, type ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router'
import {
  actionLabel,
  AUDIT_PAGE_SIZE,
  isWarning,
  useAuditActions,
  useAuditLog,
  type AuditEntry,
  type AuditFilter,
} from '../audit/api.ts'
import { useCurrentUser } from '../auth/session.ts'
import { formatDateTime } from '../format.ts'
import classes from './AuditPage.module.css'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'
import touch from '../styles/touch.module.css'

/** Mantine's `md` breakpoint: the table from here up, cards below (US-25), as on the runs page. */
const WIDE = '(min-width: 62em)'

const ALL = 'ALL'

/** A server timestamp, e.g. when an API token expires. */
const INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?Z$/

const DAY = /^\d{4}-\d{2}-\d{2}$/

/**
 * The audit log for admins (NFR-06): who started or was refused a run, changed limits or users, or
 * failed to sign in; newest first, 50 per page. Filters live in the address, so a filtered view can be
 * shared or reloaded. Clicking a login filters by it.
 */
export function AuditPage() {
  const { data: user } = useCurrentUser()
  if (user && user.role !== 'ADMIN') {
    return (
      <Stack>
        <Title order={2}>Audit log</Title>
        <Alert color="gray" title="Administrators only">
          The audit log lists sign-ins, run starts and setting changes of every user, so only administrators can see it.
        </Alert>
      </Stack>
    )
  }
  return <AuditLog />
}

function AuditLog() {
  const [searchParams, setSearchParams] = useSearchParams()
  const filter: AuditFilter = {
    action: searchParams.get('action') ?? undefined,
    actor: searchParams.get('actor') ?? undefined,
    fromDay: DAY.test(searchParams.get('from') ?? '') ? searchParams.get('from')! : undefined,
    toDay: DAY.test(searchParams.get('to') ?? '') ? searchParams.get('to')! : undefined,
  }
  const page = Math.max(1, Number(searchParams.get('page')) || 1)
  const entries = useAuditLog(filter, page - 1)
  const actions = useAuditActions()
  const wide = useMediaQuery(WIDE, false, { getInitialValueInEffect: false })

  const setFilter = (next: Partial<AuditFilter> & { page?: number }) => {
    const merged = { ...filter, ...next }
    const params = new URLSearchParams()
    if (merged.action) params.set('action', merged.action)
    if (merged.actor) params.set('actor', merged.actor)
    if (merged.fromDay) params.set('from', merged.fromDay)
    if (merged.toDay) params.set('to', merged.toDay)
    if (next.page && next.page > 1) params.set('page', String(next.page))
    setSearchParams(params)
  }
  const filtered = Boolean(filter.action || filter.actor || filter.fromDay || filter.toDay)
  const badRange = Boolean(filter.fromDay && filter.toDay && filter.fromDay > filter.toDay)

  const actionOptions = [
    { value: ALL, label: 'All actions' },
    ...[...new Set([...(actions.data ?? []), ...(filter.action ? [filter.action] : [])])]
      .sort()
      .map((value) => ({ value, label: actionLabel(value) })),
  ]
  const pages = entries.data ? Math.max(1, Math.ceil(entries.data.total / AUDIT_PAGE_SIZE)) : 1

  return (
    <Stack>
      <Stack gap={4}>
        <Title order={2}>Audit log</Title>
        <Text size="sm" c="dimmed">
          Run starts, refusals, cancellations and replaced workers; changes of baselines, rules, targets, API tokens,
          limits and users; and failed sign-ins. Entries older than the retention period (90 days unless an
          administrator changed it) are deleted.
        </Text>
      </Stack>

      <Paper withBorder p="sm">
        <SimpleGrid cols={{ base: 1, xs: 2, md: 4 }} spacing="sm">
          <Select
            label="Action"
            data={actionOptions}
            value={filter.action ?? ALL}
            onChange={(value) => setFilter({ action: !value || value === ALL ? undefined : value, page: 1 })}
            allowDeselect={false}
          />
          <ActorField
            key={filter.actor ?? ''}
            value={filter.actor ?? ''}
            onApply={(actor) => setFilter({ actor: actor || undefined, page: 1 })}
          />
          <TextInput
            label="From"
            type="date"
            value={filter.fromDay ?? ''}
            onChange={(event) => setFilter({ fromDay: event.currentTarget.value || undefined, page: 1 })}
          />
          <TextInput
            label="To"
            type="date"
            value={filter.toDay ?? ''}
            onChange={(event) => setFilter({ toDay: event.currentTarget.value || undefined, page: 1 })}
            error={badRange ? 'Must not be before "From".' : undefined}
          />
        </SimpleGrid>
        {filtered && (
          <Group justify="flex-end" mt="sm">
            <Button variant="subtle" size="xs" onClick={() => setSearchParams(new URLSearchParams())}>
              Clear filters
            </Button>
          </Group>
        )}
      </Paper>

      {entries.isPending && !badRange && (
        <Center py="xl">
          <Loader aria-label="Loading the audit log" />
        </Center>
      )}

      {entries.isError && !badRange && (
        <Alert color="red" title="Could not load the audit log">
          {entries.error.message}
        </Alert>
      )}

      {entries.data?.items.length === 0 && !badRange && (
        <Paper withBorder p="xl">
          <Text fw={600} ta="center">
            {filtered ? 'No entries match these filters' : 'No entries yet'}
          </Text>
        </Paper>
      )}

      {entries.data && entries.data.items.length > 0 && !badRange && (
        <>
          <Text size="sm" c="dimmed">
            {entries.data.total} {entries.data.total === 1 ? 'entry' : 'entries'}
          </Text>
          {wide ? (
            <AuditTable entries={entries.data.items} onActor={(actor) => setFilter({ actor, page: 1 })} />
          ) : (
            <AuditCards entries={entries.data.items} onActor={(actor) => setFilter({ actor, page: 1 })} />
          )}
          {pages > 1 && (
            <Center>
              <Pagination total={pages} value={page} onChange={(next) => setFilter({ page: next })} size="sm" />
            </Center>
          )}
        </>
      )}
    </Stack>
  )
}

/**
 * The login filter, applied on Enter or when the field loses focus, not on every key. Keyed by the
 * applied login, so it starts over when the filter changes elsewhere (a click on a login, "Clear").
 */
function ActorField({ value, onApply }: { value: string; onApply: (actor: string) => void }) {
  const [text, setText] = useState(value)
  const apply = () => {
    if (text.trim() !== value) onApply(text.trim())
  }
  return (
    <TextInput
      label="User (exact login)"
      value={text}
      onChange={(event) => setText(event.currentTarget.value)}
      onBlur={apply}
      onKeyDown={(event) => {
        if (event.key === 'Enter') apply()
      }}
    />
  )
}

function ActionBadge({ action }: { action: string }) {
  // Pale background with dark text keeps 4.5:1 contrast (NFR-08), as the status badges do
  return (
    <Badge variant="light" color={isWarning(action) ? 'red' : 'gray'} title={action} tt="none">
      {actionLabel(action)}
    </Badge>
  )
}

/** Who acted: a login (a link that filters by it), "System", or a tried login marked as not signed in. */
function Actor({ entry, onActor }: { entry: AuditEntry; onActor: (actor: string) => void }) {
  if (entry.actorKind === 'SYSTEM' || !entry.actor) {
    return <Text size="sm">System</Text>
  }
  const actor = entry.actor
  return (
    <Text size="sm" component="span" className={text.wrapAnywhere}>
      <Anchor
        component="button"
        type="button"
        size="sm"
        ta="left"
        className={`${text.wrapAnywhere} ${touch.link}`}
        onClick={() => onActor(actor)}
        title={`Only entries of ${actor}`}
      >
        {actor}
      </Anchor>
      {entry.actorKind === 'ANONYMOUS' && ' (not signed in)'}
      {entry.actorKind === 'TOKEN' && ' (API token)'}
    </Text>
  )
}

/** A change stored as "old->new" that did not change anything, e.g. "1800->1800". */
const unchanged = (value: unknown) => typeof value === 'string' && /^(.+)->\1$/.test(value)

/** The facts as "key value" pairs; a run id links to the run. Unchanged "old->new" values are left out (HE-09). */
function Details({ details }: { details: AuditEntry['details'] }) {
  const pairs = Object.entries(details).filter(([, value]) => !unchanged(value))
  if (pairs.length === 0) return <Text size="sm">—</Text>
  return (
    <Box component="dl" className={classes.details}>
      {pairs.map(([key, value]) => (
        <Group key={key} gap={4} wrap="nowrap" className={layout.maxFull}>
          <Text size="sm" c="dimmed" component="dt">
            {key}
          </Text>
          <Text size="sm" component="dd" m={0} className={text.wrapAnywhere}>
            {renderValue(key, value)}
          </Text>
        </Group>
      ))}
    </Box>
  )
}

function renderValue(key: string, value: unknown): ReactNode {
  if (key === 'run' && typeof value === 'number') {
    return (
      <Anchor component={Link} to={`/runs/${value}`} size="sm" className={touch.link}>
        #{value}
      </Anchor>
    )
  }
  if (value === null || value === undefined) return '—'
  // In the reader's time zone, like the Time column (HE-26)
  if (typeof value === 'string' && INSTANT.test(value)) return <time dateTime={value}>{formatDateTime(value)}</time>
  return typeof value === 'object' ? JSON.stringify(value) : String(value)
}

/**
 * An address that may break after each colon: an IPv6 address is one long word and otherwise kept the
 * Address column wide enough to push the table past the page at 1024 px.
 */
function IpAddress({ ip }: { ip: string }) {
  const parts = ip.split(':')
  return parts.map((part, index) => (
    <Fragment key={index}>
      {part}
      {index < parts.length - 1 && (
        <>
          :<wbr />
        </>
      )}
    </Fragment>
  ))
}

function AuditTable({ entries, onActor }: { entries: AuditEntry[]; onActor: (actor: string) => void }) {
  return (
    <Table striped verticalSpacing="sm" aria-label="Audit entries">
      <Table.Thead>
        <Table.Tr>
          <Table.Th>Time</Table.Th>
          <Table.Th>Action</Table.Th>
          <Table.Th>Who</Table.Th>
          <Table.Th>Address</Table.Th>
          <Table.Th>Details</Table.Th>
        </Table.Tr>
      </Table.Thead>
      <Table.Tbody>
        {entries.map((entry) => (
          <Table.Tr key={entry.id}>
            <Table.Td className={text.nowrap}>{formatDateTime(entry.at)}</Table.Td>
            <Table.Td>
              <ActionBadge action={entry.action} />
            </Table.Td>
            {/* HE-10: keeps short logins whole (AuditPage.module.css) */}
            <Table.Td className={classes.actorCell}>
              <Actor entry={entry} onActor={onActor} />
            </Table.Td>
            <Table.Td className={text.wrapAnywhere}>{entry.ip ? <IpAddress ip={entry.ip} /> : '—'}</Table.Td>
            <Table.Td>
              <Details details={entry.details} />
            </Table.Td>
          </Table.Tr>
        ))}
      </Table.Tbody>
    </Table>
  )
}

function AuditCards({ entries, onActor }: { entries: AuditEntry[]; onActor: (actor: string) => void }) {
  return (
    <Stack gap="sm" component="ul" className={layout.plainList} aria-label="Audit entries">
      {entries.map((entry) => (
        <Paper key={entry.id} withBorder p="md" component="li">
          <Stack gap={6}>
            <Group justify="space-between" wrap="wrap" gap="xs">
              <ActionBadge action={entry.action} />
              <Text size="xs" c="dimmed">
                {formatDateTime(entry.at)}
              </Text>
            </Group>
            <Group gap={6} wrap="wrap">
              <Actor entry={entry} onActor={onActor} />
              {entry.ip && (
                <Text size="xs" c="dimmed">
                  from <IpAddress ip={entry.ip} />
                </Text>
              )}
            </Group>
            <Details details={entry.details} />
          </Stack>
        </Paper>
      ))}
    </Stack>
  )
}
