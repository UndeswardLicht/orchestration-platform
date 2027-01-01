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
  Loader,
  Paper,
  Select,
  Stack,
  Text,
  TextInput,
  Title,
  Tooltip,
} from '@mantine/core'
import { useState, type FormEvent } from 'react'
import { fieldMessage } from '../api/problem.ts'
import { canChange } from '../auth/roles.ts'
import { useCurrentUser } from '../auth/session.ts'
import { formatDateTime } from '../format.ts'
import {
  DEFAULT_EXPIRY,
  EXPIRY_OPTIONS,
  MAX_NAME,
  useCreateToken,
  useRevokeToken,
  useTokens,
  type CreatedToken,
  type TokenExpiry,
  type TokenStatus,
  type TokenView,
} from '../tokens/api.ts'
import classes from './TokensPage.module.css'
import layout from '../styles/layout.module.css'
import text from '../styles/text.module.css'

/** A pale background in the status color with dark text: at least 4.5:1 contrast (NFR-08), like targets. */
const STATUS_COLOR: Record<TokenStatus, string> = {
  ACTIVE: 'green',
  EXPIRED: 'gray',
  REVOKED: 'red',
}

const STATUS_HINT: Record<TokenStatus, string> = {
  ACTIVE: 'Signs in',
  EXPIRED: 'Past its expiry date; no longer signs in',
  REVOKED: 'Revoked; no longer signs in',
}

/**
 * API tokens for CI (US-24): a pipeline sends `Authorization: Bearer ltp_...` instead of a password. Developers
 * and admins create their own tokens here, see each one once, and revoke them. A token acts as its owner with
 * DEVELOPER rights at most. Viewers have no tokens.
 */
export function TokensPage() {
  const { data: user } = useCurrentUser()
  const mayUse = canChange(user)
  const tokens = useTokens(mayUse)
  const [created, setCreated] = useState<CreatedToken>()

  return (
    <Stack>
      <Title order={2}>API tokens</Title>
      <Text size="sm" maw={720}>
        Scripts and CI pipelines call the API with a token instead of your password. A token acts as you, with developer
        rights at most: it can start runs and read results, but cannot manage users, limits, the audit log or tokens.
        Revoke it when a pipeline no longer needs it.
      </Text>

      {!mayUse && user && (
        <Alert color="gray" title="No API tokens for viewers">
          <Text size="sm">Ask an administrator for the developer role if a pipeline of yours needs to start runs.</Text>
        </Alert>
      )}

      {mayUse && <CreateToken onCreated={setCreated} />}
      {created && <NewToken created={created} onDone={() => setCreated(undefined)} />}

      {mayUse && tokens.isPending && (
        <Center py="xl">
          <Loader aria-label="Loading API tokens" />
        </Center>
      )}

      {tokens.isError && (
        <Alert color="red" title="Could not load your API tokens">
          <Stack gap="xs" align="flex-start">
            <Text size="sm">{tokens.error.message}</Text>
            <Button size="xs" variant="default" onClick={() => void tokens.refetch()}>
              Try again
            </Button>
          </Stack>
        </Alert>
      )}

      {tokens.data?.length === 0 && <EmptyState />}

      {tokens.data && tokens.data.length > 0 && (
        <Stack gap="sm" component="ul" className={layout.plainList} aria-label="Your API tokens">
          {tokens.data.map((token) => (
            <TokenCard key={token.id} token={token} marked={token.id === created?.token.id} />
          ))}
        </Stack>
      )}
    </Stack>
  )
}

function CreateToken({ onCreated }: { onCreated: (created: CreatedToken) => void }) {
  const [name, setName] = useState('')
  const [expiry, setExpiry] = useState<TokenExpiry>(DEFAULT_EXPIRY)
  const create = useCreateToken()

  function submit(event: FormEvent) {
    event.preventDefault()
    create.mutate(
      { name: name.trim(), expiry },
      {
        onSuccess: (created) => {
          setName('')
          setExpiry(DEFAULT_EXPIRY)
          onCreated(created)
        },
      },
    )
  }

  const fieldError = fieldMessage(create.error, 'name')

  return (
    <Paper withBorder p="md" component="form" onSubmit={submit} aria-label="Create an API token">
      <Stack gap="xs">
        <Group align="flex-start" gap="sm" wrap="wrap">
          <TextInput
            label="Name"
            description="What the token is for, e.g. the pipeline that uses it"
            placeholder="GitHub Actions: checkout-service"
            value={name}
            onChange={(event) => setName(event.currentTarget.value)}
            maxLength={MAX_NAME}
            error={fieldError}
            className={classes.nameInput}
            required
          />
          <Select
            label="Expires after"
            description="A shorter life limits a leak"
            data={EXPIRY_OPTIONS}
            value={expiry}
            onChange={(value) => setExpiry((value as TokenExpiry | null) ?? DEFAULT_EXPIRY)}
            allowDeselect={false}
            className={classes.expirySelect}
          />
        </Group>
        <Group>
          <Button type="submit" loading={create.isPending} disabled={name.trim() === ''}>
            Create token
          </Button>
        </Group>
        {create.isError && !fieldError && (
          <Alert color="red" role="alert">
            <Text size="sm" className={text.wrapAnywhere}>
              {create.error.message}
            </Text>
          </Alert>
        )}
      </Stack>
    </Paper>
  )
}

/** The token itself, once: the server keeps only its hash, so it cannot show it again. */
function NewToken({ created, onDone }: { created: CreatedToken; onDone: () => void }) {
  return (
    <Alert color="green" title={`Token "${created.token.name}" created`} role="status">
      <Stack gap="xs">
        <Text size="sm" fw={600}>
          Copy it now and store it as a secret of your pipeline. It is shown only this once.
        </Text>
        <Group gap={4} wrap="nowrap" align="flex-start">
          <Code block className={classes.tokenValue} data-testid="new-token">
            {created.value}
          </Code>
          <CopyButton value={created.value}>
            {({ copied, copy }) => (
              <Tooltip label={copied ? 'Copied' : 'Copy'} withArrow>
                <ActionIcon variant="default" size="lg" onClick={copy} aria-label="Copy the token">
                  <Text size="xs" fw={700} aria-hidden>
                    {copied ? '✓' : '⧉'}
                  </Text>
                </ActionIcon>
              </Tooltip>
            )}
          </CopyButton>
        </Group>
        <Text size="sm">
          Send it with every call:{' '}
          <Code className={text.wrapAnywhere}>Authorization: Bearer {created.token.prefix}…</Code>. No cookie and no
          CSRF header needed.
        </Text>
        <Text size="sm">
          For a pipeline, use the ready script <Code className={text.wrapAnywhere}>scripts/ltp-gate.sh</Code> from the
          LTP repository: it starts a run, waits for its verdict and fails the build if the run does not pass. Every
          call is described in the{' '}
          {/* The colour of the text: the link blue is only 4.3:1 on the green panel (NFR-08) */}
          <Anchor href="/swagger-ui/index.html" target="_blank" rel="noreferrer" inherit c="inherit" underline="always">
            API documentation
          </Anchor>
          .
        </Text>
        <Group>
          <Button size="xs" variant="default" onClick={onDone}>
            I have copied it
          </Button>
        </Group>
      </Stack>
    </Alert>
  )
}

/** A first-time user sees what to do. */
function EmptyState() {
  return (
    <Paper withBorder p="xl">
      <Stack align="center" gap="sm" ta="center">
        <Text fw={600}>No API tokens yet</Text>
        <Text size="sm" maw={480}>
          Create one for each pipeline or script that calls the API, so you can revoke them one by one.
        </Text>
      </Stack>
    </Paper>
  )
}

function TokenCard({ token, marked }: { token: TokenView; marked: boolean }) {
  const titleId = `token-${token.id}`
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
            {token.name}
          </Text>
          <Badge variant="light" color={STATUS_COLOR[token.status]} title={STATUS_HINT[token.status]}>
            {token.status}
          </Badge>
        </Group>
        <Text size="sm">
          <Code>{token.prefix}…</Code>
        </Text>
        <Text size="sm" c="dimmed">
          Created {formatDateTime(token.createdAt)} ·{' '}
          {token.expiresAt
            ? `${token.status === 'EXPIRED' ? 'expired' : 'expires'} ${formatDateTime(token.expiresAt)}`
            : 'never expires'}{' '}
          · {token.lastUsedAt ? `last used ${formatDateTime(token.lastUsedAt)}` : 'never used'}
          {token.revokedAt && ` · revoked ${formatDateTime(token.revokedAt)}`}
        </Text>
        {token.status === 'ACTIVE' && <Revoke token={token} />}
      </Stack>
    </Paper>
  )
}

function Revoke({ token }: { token: TokenView }) {
  const revoke = useRevokeToken()
  const [confirming, setConfirming] = useState(false)

  if (!confirming) {
    return (
      <Group>
        <Button size="xs" variant="outline" color="var(--mantine-color-error)" onClick={() => setConfirming(true)}>
          Revoke
        </Button>
      </Group>
    )
  }
  return (
    <Alert color="red" title={`Revoke "${token.name}"?`} p="xs">
      <Stack gap="xs" align="flex-start">
        <Text size="sm">
          Every pipeline that uses this token gets 401 from its next call on. This cannot be undone: create a new token
          if you need one again.
        </Text>
        <Group gap="xs">
          <Button size="xs" color="red.9" loading={revoke.isPending} onClick={() => revoke.mutate(token.id)}>
            Revoke token
          </Button>
          <Button size="xs" variant="default" onClick={() => setConfirming(false)}>
            Keep it
          </Button>
        </Group>
        {revoke.isError && (
          <Text size="sm" fw={600} role="alert">
            {revoke.error.message}
          </Text>
        )}
      </Stack>
    </Alert>
  )
}
