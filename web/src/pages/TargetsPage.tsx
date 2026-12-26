import {
  ActionIcon,
  Alert,
  Anchor,
  Badge,
  Button,
  Center,
  Code,
  CopyButton,
  Group,
  List,
  Loader,
  Paper,
  Stack,
  Text,
  TextInput,
  Title,
  Tooltip,
} from '@mantine/core'
import { useState, type FormEvent } from 'react'
import { Link, useSearchParams } from 'react-router'
import { fieldMessage } from '../api/problem.ts'
import { canChange } from '../auth/roles.ts'
import { useCurrentUser } from '../auth/session.ts'
import { formatDateTime } from '../format.ts'
import {
  fileUrls,
  hostOf,
  useCreateTarget,
  useDeleteTarget,
  useRunsLoading,
  useTargets,
  useVerifyTarget,
  type TargetProof,
  type TargetStatus,
  type TargetView,
  type VerificationMethod,
} from '../targets/api.ts'
import classes from './TargetsPage.module.css'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'

/** A pale background in the status color with dark text: at least 4.5:1 contrast (NFR-08), like the workers. */
const STATUS_COLOR: Record<TargetStatus, string> = {
  VERIFIED: 'green',
  PENDING: 'gray',
  FAILED: 'red',
}

const STATUS_HINT: Record<TargetStatus, string> = {
  VERIFIED: 'Runs may load this host',
  PENDING: 'Not checked yet',
  FAILED: 'Checked; the token was not found',
}

const METHOD_TEXT: Record<VerificationMethod, string> = {
  HTTP: 'file',
  DNS: 'DNS record',
}

/** Tokens and addresses wrap anywhere instead of widening the page at 360 px (US-25). */

/** Text with long host names breaks inside a word only where it has to. */

/**
 * Target ownership verification (US-21): a run may load only a host whose owner proved control of it, by
 * serving a token as a file or publishing it as a DNS TXT record. Everyone sees the list; developers add
 * hosts; the user who added a host, or an admin, verifies and deletes it. `?host=` (from the launch page)
 * fills in the form and marks that host's card.
 */
export function TargetsPage() {
  const { data: user } = useCurrentUser()
  const targets = useTargets()
  const [params] = useSearchParams()
  const wanted = hostOf(`http://${params.get('host') ?? ''}`)
  const known = wanted ? targets.data?.find((t) => t.host === wanted) : undefined
  const mayAdd = canChange(user)

  return (
    <Stack>
      <Title order={2}>Targets</Title>
      <Text size="sm" maw={720}>
        A run may load only a host whose owner has proven control of it. Add the host, publish its token as a file on
        the host or as a DNS TXT record, then verify it. Verification does not expire.
      </Text>

      {/* After the list: a host from the launch page is filled in only if it is not added yet */}
      {mayAdd && !targets.isPending && <AddTarget initialHost={known ? '' : (wanted ?? '')} />}

      {targets.isPending && (
        <Center py="xl">
          <Loader aria-label="Loading targets" />
        </Center>
      )}

      {targets.isError && (
        <Alert color="red" title="Could not load the targets">
          <Stack gap="xs" align="flex-start">
            <Text size="sm">{targets.error.message}</Text>
            <Button size="xs" variant="default" onClick={() => void targets.refetch()}>
              Try again
            </Button>
          </Stack>
        </Alert>
      )}

      {targets.data?.length === 0 && <EmptyState mayAdd={mayAdd} />}

      {targets.data && targets.data.length > 0 && (
        <Stack gap="sm" component="ul" className={layout.plainList} aria-label="Targets">
          {targets.data.map((target) => (
            <TargetCard key={target.id} target={target} marked={target.id === known?.id} />
          ))}
        </Stack>
      )}
    </Stack>
  )
}

function AddTarget({ initialHost }: { initialHost: string }) {
  const [host, setHost] = useState(initialHost)
  const create = useCreateTarget()
  const [added, setAdded] = useState<string>()

  function submit(event: FormEvent) {
    event.preventDefault()
    setAdded(undefined)
    create.mutate(host, {
      onSuccess: (target) => {
        setHost('')
        setAdded(target.host)
      },
    })
  }

  const fieldError = fieldMessage(create.error, 'host')

  return (
    <Paper withBorder p="md" component="form" onSubmit={submit} aria-label="Add a host">
      <Stack gap="xs">
        <Group align="flex-end" gap="sm" wrap="wrap">
          <TextInput
            label="Host"
            description="Host name or IPv4 address; a URL is fine. A sub-domain needs a target of its own."
            placeholder="api.example.com"
            value={host}
            onChange={(event) => setHost(event.currentTarget.value)}
            error={fieldError}
            className={classes.hostInput}
            required
          />
          <Button type="submit" loading={create.isPending} disabled={host.trim() === ''}>
            Add host
          </Button>
        </Group>
        {create.isError && !fieldError && (
          <Alert color="red" role="alert">
            <Text size="sm" className={text.wrapAnywhere}>
              {create.error.message}
            </Text>
          </Alert>
        )}
        {added && (
          <Text size="sm" role="status" className={text.wrapAnywhere}>
            Added {added}. Publish its token as shown below, then press Verify now.
          </Text>
        )}
      </Stack>
    </Paper>
  )
}

/** NFR-07: a first-time user sees what to do. */
function EmptyState({ mayAdd }: { mayAdd: boolean }) {
  return (
    <Paper withBorder p="xl">
      <Stack align="center" gap="sm" ta="center">
        <Text fw={600}>No targets yet</Text>
        <Text size="sm" maw={480}>
          {mayAdd
            ? 'Add the host of the system you want to load test. You get a token to publish on it; once verified, runs may load it.'
            : 'A developer adds the hosts runs may load. Ask one to add and verify yours.'}
        </Text>
      </Stack>
    </Paper>
  )
}

function TargetCard({ target, marked }: { target: TargetView; marked: boolean }) {
  const titleId = `target-${target.id}`
  return (
    <Paper
      withBorder
      p="md"
      component="li"
      aria-labelledby={titleId}
      className={classes.card}
      data-marked={marked || undefined}
    >
      <Stack gap="xs">
        <Group justify="space-between" wrap="nowrap" gap="xs" align="flex-start">
          <Text fw={600} id={titleId} className={text.wrapAnywhere}>
            {target.host}
          </Text>
          <Badge variant="light" color={STATUS_COLOR[target.status]} title={STATUS_HINT[target.status]}>
            {target.status}
          </Badge>
        </Group>
        <Text size="sm" c="dimmed">
          Added by {target.createdBy} on {formatDateTime(target.createdAt)}
          {target.verifiedAt &&
            ` · verified on ${formatDateTime(target.verifiedAt)}${target.verifiedBy ? ` by ${METHOD_TEXT[target.verifiedBy]}` : ''}`}
          {target.lastCheckAt && ` · last checked ${formatDateTime(target.lastCheckAt)}`}
        </Text>

        {target.lastError && (
          <Alert color={target.status === 'VERIFIED' ? 'yellow' : 'red'} p="xs">
            <Text size="sm" className={text.wrapAnywhere}>
              {target.status === 'VERIFIED' ? 'The latest re-check failed; the host stays verified. ' : 'Not found. '}
              {target.lastError}
            </Text>
          </Alert>
        )}

        {target.proof && target.status !== 'VERIFIED' && <Instructions host={target.host} proof={target.proof} />}

        {target.canManage ? (
          <Actions target={target} />
        ) : (
          target.status !== 'VERIFIED' && (
            <Text size="sm">Only the user who added this host, or an administrator, can verify it.</Text>
          )
        )}
      </Stack>
    </Paper>
  )
}

/** How to prove control: either of the two, with the exact text to copy. */
function Instructions({ host, proof }: { host: string; proof: TargetProof }) {
  const [https, http] = fileUrls(host, proof)
  return (
    <Stack gap="xs">
      <Text size="sm" fw={600}>
        Prove that you control {host}: publish one of the two
      </Text>
      <Text size="sm">
        File: serve the token, and nothing else, at one of these addresses (HTTPS on port 443 is tried first, then HTTP
        on port 80; redirects are not followed).
      </Text>
      <Copyable label="File address (HTTPS)" value={https} />
      <Copyable label="File address (HTTP)" value={http} />
      <Copyable label="File content (the token)" value={proof.token} />
      <Text size="sm">Or DNS: a TXT record with this name and value.</Text>
      <Copyable label="TXT record name" value={proof.dnsName} />
      <Copyable label="TXT record value" value={proof.dnsValue} />
    </Stack>
  )
}

function Copyable({ label, value }: { label: string; value: string }) {
  return (
    <div>
      <Text size="xs" c="dimmed">
        {label}
      </Text>
      <Group gap={4} wrap="nowrap" align="flex-start">
        <Code block className={classes.copyValue}>
          {value}
        </Code>
        <CopyButton value={value}>
          {({ copied, copy }) => (
            <Tooltip label={copied ? 'Copied' : 'Copy'} withArrow>
              <ActionIcon variant="default" size="lg" onClick={copy} aria-label={`Copy ${label.toLowerCase()}`}>
                <Text size="xs" fw={700} aria-hidden>
                  {copied ? '✓' : '⧉'}
                </Text>
              </ActionIcon>
            </Tooltip>
          )}
        </CopyButton>
      </Group>
    </div>
  )
}

/** Which tests the deletion ends, before it is confirmed (DEF-14): they may be someone else's. */
function RunsToCancel({ host }: { host: string }) {
  const runs = useRunsLoading(host)
  if (runs.isPending) {
    return <Text size="sm">Looking for tests that load this host…</Text>
  }
  if (runs.isError) {
    return (
      <Text size="sm" fw={600}>
        Tests that are loading this host now are cancelled.
      </Text>
    )
  }
  if (runs.data.length === 0) {
    return <Text size="sm">No test is loading this host now.</Text>
  }
  return (
    <div>
      <Text size="sm" fw={600}>
        {runs.data.length === 1
          ? '1 test is loading this host now. It is cancelled:'
          : `${runs.data.length} tests are loading this host now. They are cancelled:`}
      </Text>
      <List size="sm" aria-label="Tests that are cancelled">
        {runs.data.map((run) => (
          <List.Item key={run.id} className={text.wrapAnywhere}>
            {/* The link blue on the red of the confirmation has less than 4.5:1 contrast (NFR-08) */}
            <Anchor component={Link} to={`/runs/${run.id}`} inherit c="inherit" underline="always">
              Run #{run.id}
            </Anchor>{' '}
            of {run.scenarioName}, started by {run.startedBy}
          </List.Item>
        ))}
      </List>
    </div>
  )
}

function Actions({ target }: { target: TargetView }) {
  const verify = useVerifyTarget()
  const remove = useDeleteTarget()
  const [confirming, setConfirming] = useState(false)

  const check = (method?: VerificationMethod) => verify.mutate({ id: target.id, method })

  return (
    <Stack gap="xs">
      <Group gap="xs" wrap="wrap">
        <Button size="xs" onClick={() => check()} loading={verify.isPending && !verify.variables?.method}>
          {target.status === 'VERIFIED' ? 'Check again' : 'Verify now'}
        </Button>
        {target.status !== 'VERIFIED' && (
          <>
            <Button
              size="xs"
              variant="default"
              onClick={() => check('HTTP')}
              loading={verify.isPending && verify.variables?.method === 'HTTP'}
            >
              File only
            </Button>
            <Button
              size="xs"
              variant="default"
              onClick={() => check('DNS')}
              loading={verify.isPending && verify.variables?.method === 'DNS'}
            >
              DNS only
            </Button>
          </>
        )}
        {!confirming && (
          <Button size="xs" variant="outline" color="var(--mantine-color-error)" onClick={() => setConfirming(true)}>
            Delete
          </Button>
        )}
      </Group>

      {verify.isSuccess && verify.data.status === 'VERIFIED' && !verify.data.lastError && (
        <Text size="sm" role="status">
          Verified. Runs may now load {target.host}.
        </Text>
      )}
      {verify.isError && (
        <Alert color="red" role="alert" p="xs">
          <Text size="sm">{verify.error.message}</Text>
        </Alert>
      )}

      {confirming && (
        <Alert color="red" title={`Delete ${target.host}?`} p="xs">
          <Stack gap="xs" align="flex-start">
            <RunsToCancel host={target.host} />
            <Text size="sm">
              New runs against this host are refused until it is added and verified again (with a new token). Past runs
              keep their results.
            </Text>
            <Group gap="xs">
              <Button size="xs" color="red.9" loading={remove.isPending} onClick={() => remove.mutate(target.id)}>
                Delete target
              </Button>
              <Button size="xs" variant="default" onClick={() => setConfirming(false)}>
                Keep it
              </Button>
            </Group>
            {remove.isError && (
              <Text size="sm" fw={600} role="alert">
                {remove.error.message}
              </Text>
            )}
          </Stack>
        </Alert>
      )}
    </Stack>
  )
}
