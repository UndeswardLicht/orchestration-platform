import { Alert, Button, Group, Loader, NumberInput, Paper, SimpleGrid, Stack, Text, Title } from '@mantine/core'
import { notifications } from '@mantine/notifications'
import { useState, type FormEvent, type ReactNode } from 'react'
import { ApiError, sentence } from '../api/problem.ts'
import { useCurrentUser } from '../auth/session.ts'
import { formatDateTime, formatMemory, formatNumber, formatRequestRate } from '../format.ts'
import { formatDuration } from '../runs/describe.ts'
import { describeK6Resources, LIMIT_BOUNDS, useLimits, useUpdateLimits, type RunLimits } from '../settings/api.ts'

type Field = 'maxRps' | 'maxDurationSec' | 'k6Cpus' | 'k6MemoryMb' | 'warmupSec'
type FieldErrors = Partial<Record<Field, string>>
type Form = Record<Field, number | string>

const FIELDS: Field[] = ['maxRps', 'maxDurationSec', 'k6Cpus', 'k6MemoryMb', 'warmupSec']

function validate(form: Form): FieldErrors {
  const errors: FieldErrors = {}
  for (const field of FIELDS) {
    const value = form[field]
    const { min, max } = LIMIT_BOUNDS[field]
    if (field === 'k6Cpus') {
      const twoDecimals = typeof value === 'number' && Math.abs(Math.round(value * 100) - value * 100) < 1e-9
      if (typeof value !== 'number' || !twoDecimals || value < min || value > max) {
        errors[field] = `A number from ${min} to ${max}, with at most two decimals.`
      }
    } else if (typeof value !== 'number' || !Number.isInteger(value) || value < min || value > max) {
      errors[field] = `A whole number from ${formatNumber(min)} to ${formatNumber(max)}.`
    }
  }
  return errors
}

function serverFieldErrors(error: ApiError): FieldErrors {
  const errors: FieldErrors = {}
  for (const { field, message } of error.problem?.errors ?? []) {
    if ((FIELDS as string[]).includes(field)) errors[field as Field] = sentence(message)
  }
  return errors
}

/**
 * Platform settings: the limits every run must respect (US-22), the CPU and memory of each k6 container
 * (US-08) and the warm-up left out of a run's results (US-10). Everyone sees them; only an admin changes
 * them. Changes apply to runs started afterwards.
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
            cluster. A run that asks for more is refused; k6 caps the request rate while the run is going and is stopped
            if it runs past its duration. Each worker runs k6 in its own container with the CPU and memory below, so a
            test cannot overload the worker's machine. The results of a run leave out its warm-up: the first seconds
            after every worker started, while the system under test settles.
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

function Value({ label, children }: { label: string; children: ReactNode }) {
  return (
    <Stack gap={2}>
      <Text size="xs" c="dimmed" component="dt">
        {label}
      </Text>
      <Text size="sm" component="dd" m={0}>
        {children}
      </Text>
    </Stack>
  )
}

function LimitsView({ limits }: { limits: RunLimits }) {
  return (
    <Stack gap="sm">
      <SimpleGrid cols={{ base: 1, xs: 2 }} component="dl" m={0} spacing="md">
        <Value label="Max requests per second">{formatNumber(limits.maxRps)} per run</Value>
        <Value label="Max duration">{formatDuration(limits.maxDurationSec)} per run</Value>
        <Value label="k6 CPUs">
          {limits.k6Cpus} {limits.k6Cpus === 1 ? 'CPU' : 'CPUs'} per worker
        </Value>
        <Value label="k6 memory">{formatMemory(limits.k6MemoryMb)} per worker</Value>
        <Value label="Warm-up">
          {limits.warmupSec === 0 ? 'None' : `${formatDuration(limits.warmupSec)}, left out of the results`}
        </Value>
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
  const [form, setForm] = useState<Form>({
    maxRps: limits.maxRps,
    maxDurationSec: limits.maxDurationSec,
    k6Cpus: limits.k6Cpus,
    k6MemoryMb: limits.k6MemoryMb,
    warmupSec: limits.warmupSec,
  })
  const [errors, setErrors] = useState<FieldErrors>({})
  const changed = FIELDS.some((field) => form[field] !== limits[field])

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
      {
        maxRps: Number(form.maxRps),
        maxDurationSec: Number(form.maxDurationSec),
        k6Cpus: Number(form.k6Cpus),
        k6MemoryMb: Number(form.k6MemoryMb),
        warmupSec: Number(form.warmupSec),
      },
      {
        onSuccess: (saved) =>
          notifications.show({
            color: 'green',
            title: 'Run limits saved',
            message:
              `At most ${formatRequestRate(saved.maxRps)} and ${formatDuration(saved.maxDurationSec)} per run; ` +
              `k6 gets ${describeK6Resources(saved.k6Cpus, saved.k6MemoryMb)} on each worker; warm-up ${formatDuration(saved.warmupSec)}. ` +
              'From the next run on.',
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
  const memory = form.k6MemoryMb
  const warmup = form.warmupSec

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
              typeof duration === 'number' && Number.isInteger(duration) && duration > 0
                ? formatDuration(duration)
                : ' '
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
          <NumberInput
            label="k6 CPUs per worker"
            description="CPU limit of each k6 container, e.g. 0.5 or 2"
            value={form.k6Cpus}
            onChange={(value) => update('k6Cpus', value)}
            error={errors.k6Cpus}
            min={LIMIT_BOUNDS.k6Cpus.min}
            max={LIMIT_BOUNDS.k6Cpus.max}
            decimalScale={2}
            step={0.5}
            clampBehavior="none"
            withAsterisk
          />
          <NumberInput
            label="k6 memory per worker (MB)"
            description={
              typeof memory === 'number' && Number.isInteger(memory) && memory >= 1024
                ? `${formatMemory(memory)}, no swap`
                : 'Memory limit of each k6 container, no swap'
            }
            value={form.k6MemoryMb}
            onChange={(value) => update('k6MemoryMb', value)}
            error={errors.k6MemoryMb}
            min={LIMIT_BOUNDS.k6MemoryMb.min}
            max={LIMIT_BOUNDS.k6MemoryMb.max}
            allowDecimal={false}
            clampBehavior="none"
            thousandSeparator=" "
            withAsterisk
          />
          <NumberInput
            label="Warm-up (seconds)"
            description={
              typeof warmup === 'number' && Number.isInteger(warmup) && warmup >= 60
                ? `${formatDuration(warmup)}, left out of the results`
                : 'Left out of the results, after every worker started'
            }
            value={form.warmupSec}
            onChange={(value) => update('warmupSec', value)}
            error={errors.warmupSec}
            min={LIMIT_BOUNDS.warmupSec.min}
            max={LIMIT_BOUNDS.warmupSec.max}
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
          Runs that are already going keep the limits they started with. Workers whose machine has fewer CPUs or less
          memory than k6 gets are not used for runs.
        </Text>
      </Stack>
    </form>
  )
}
