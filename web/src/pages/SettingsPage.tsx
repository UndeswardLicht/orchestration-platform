import { Alert, Button, Group, Loader, NumberInput, Paper, SimpleGrid, Stack, Text, Title } from '@mantine/core'
import { notifications } from '@mantine/notifications'
import { useState, type FormEvent } from 'react'
import { ApiError } from '../api/problem.ts'
import { useCurrentUser } from '../auth/session.ts'
import { formatDateTime, formatNumber } from '../format.ts'
import { formatDuration } from '../runs/describe.ts'
import { LIMIT_BOUNDS, useLimits, useUpdateLimits, type RunLimits } from '../settings/api.ts'

type Field = 'maxRps' | 'maxDurationSec'
type FieldErrors = Partial<Record<Field, string>>

interface Form {
  maxRps: number | string
  maxDurationSec: number | string
}

function validate(form: Form): FieldErrors {
  const errors: FieldErrors = {}
  for (const field of ['maxRps', 'maxDurationSec'] as const) {
    const value = form[field]
    const { min, max } = LIMIT_BOUNDS[field]
    if (typeof value !== 'number' || !Number.isInteger(value) || value < min || value > max) {
      errors[field] = `A whole number from ${formatNumber(min)} to ${formatNumber(max)}.`
    }
  }
  return errors
}

function serverFieldErrors(error: ApiError): FieldErrors {
  const errors: FieldErrors = {}
  for (const { field, message } of error.problem?.errors ?? []) {
    if (field === 'maxRps' || field === 'maxDurationSec') errors[field] = message
  }
  return errors
}

/**
 * Platform settings (US-22): the limits every run must respect. Everyone sees them; only an admin
 * changes them. Changes apply to runs started afterwards.
 */
export function SettingsPage() {
  const { data: user } = useCurrentUser()
  const limits = useLimits()

  return (
    <Stack maw={720}>
      <Title order={2}>Settings</Title>
      <Paper withBorder p="md">
        <Stack gap="sm">
          <Title order={3} size="h4">
            Run limits
          </Title>
          <Text size="sm">
            Every run must stay within these limits, so that one run cannot overload the system under test or the
            cluster. A run that asks for more is refused; k6 caps the request rate while the run is going and is
            stopped if it runs past its duration.
          </Text>
          {limits.isPending && <Loader size="sm" aria-label="Loading the limits" />}
          {limits.error && (
            <Alert color="red" role="alert">
              {limits.error.message}
            </Alert>
          )}
          {limits.data &&
            (user?.role === 'ADMIN' ? (
              // Remount on a new version, so the form starts from the saved values
              <LimitsForm key={limits.data.updatedAt} limits={limits.data} />
            ) : (
              <LimitsView limits={limits.data} />
            ))}
        </Stack>
      </Paper>
    </Stack>
  )
}

function LastChange({ limits }: { limits: RunLimits }) {
  return (
    <Text size="xs" c="dimmed">
      {limits.updatedBy
        ? `Last changed by ${limits.updatedBy} on ${formatDateTime(limits.updatedAt)}.`
        : 'These are the defaults; no administrator has changed them yet.'}
    </Text>
  )
}

function LimitsView({ limits }: { limits: RunLimits }) {
  return (
    <Stack gap="sm">
      <SimpleGrid cols={{ base: 1, xs: 2 }} component="dl" m={0} spacing="md">
        <Stack gap={2}>
          <Text size="xs" c="dimmed" component="dt">
            Max requests per second
          </Text>
          <Text size="sm" component="dd" m={0}>
            {formatNumber(limits.maxRps)} per run
          </Text>
        </Stack>
        <Stack gap={2}>
          <Text size="xs" c="dimmed" component="dt">
            Max duration
          </Text>
          <Text size="sm" component="dd" m={0}>
            {formatDuration(limits.maxDurationSec)} per run
          </Text>
        </Stack>
      </SimpleGrid>
      <LastChange limits={limits} />
      <Text size="sm" c="dimmed">
        Only an administrator can change the limits.
      </Text>
    </Stack>
  )
}

function LimitsForm({ limits }: { limits: RunLimits }) {
  const save = useUpdateLimits()
  const [form, setForm] = useState<Form>({ maxRps: limits.maxRps, maxDurationSec: limits.maxDurationSec })
  const [errors, setErrors] = useState<FieldErrors>({})
  const changed = form.maxRps !== limits.maxRps || form.maxDurationSec !== limits.maxDurationSec

  const update = (field: Field, value: number | string) => {
    setForm((current) => ({ ...current, [field]: value }))
    setErrors((current) => ({ ...current, [field]: undefined }))
  }

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const found = validate(form)
    setErrors(found)
    if (Object.keys(found).length > 0) return
    save.mutate(
      { maxRps: Number(form.maxRps), maxDurationSec: Number(form.maxDurationSec) },
      {
        onSuccess: (saved) =>
          notifications.show({
            color: 'green',
            title: 'Run limits saved',
            message: `At most ${formatNumber(saved.maxRps)} requests/s and ${formatDuration(saved.maxDurationSec)} per run, from the next run on.`,
          }),
        onError: (error) => {
          if (error instanceof ApiError) setErrors(serverFieldErrors(error))
        },
      },
    )
  }

  const formError =
    save.error && !(save.error instanceof ApiError && Object.keys(serverFieldErrors(save.error)).length > 0)
      ? save.error.message
      : undefined
  const duration = form.maxDurationSec

  return (
    <form onSubmit={handleSubmit} noValidate>
      <Stack gap="sm">
        {formError && (
          <Alert color="red" role="alert">
            {formError}
          </Alert>
        )}
        <SimpleGrid cols={{ base: 1, xs: 2 }}>
          <NumberInput
            label="Max requests per second"
            description="For the whole run; each worker gets an equal share"
            value={form.maxRps}
            onChange={(value) => update('maxRps', value)}
            error={errors.maxRps}
            min={LIMIT_BOUNDS.maxRps.min}
            max={LIMIT_BOUNDS.maxRps.max}
            allowDecimal={false}
            clampBehavior="none"
            thousandSeparator=" "
            withAsterisk
          />
          <NumberInput
            label="Max duration (seconds)"
            description={
              typeof duration === 'number' && Number.isInteger(duration) && duration > 0 ? formatDuration(duration) : ' '
            }
            value={form.maxDurationSec}
            onChange={(value) => update('maxDurationSec', value)}
            error={errors.maxDurationSec}
            min={LIMIT_BOUNDS.maxDurationSec.min}
            max={LIMIT_BOUNDS.maxDurationSec.max}
            allowDecimal={false}
            clampBehavior="none"
            withAsterisk
          />
        </SimpleGrid>
        <LastChange limits={limits} />
        <Group justify="flex-end">
          <Button type="submit" loading={save.isPending} disabled={!changed}>
            Save limits
          </Button>
        </Group>
        <Text size="xs" c="dimmed">
          Runs that are already going keep the limits they started with.
        </Text>
      </Stack>
    </form>
  )
}
