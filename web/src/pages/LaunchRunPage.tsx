import {
  Alert,
  Anchor,
  Button,
  Group,
  NumberInput,
  SegmentedControl,
  Select,
  SimpleGrid,
  Stack,
  Text,
  TextInput,
  Title,
} from '@mantine/core'
import { notifications } from '@mantine/notifications'
import { useState, type FormEvent } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'
import { ApiError } from '../api/problem.ts'
import { canChange } from '../auth/roles.ts'
import { useCurrentUser } from '../auth/session.ts'
import { formatNumber } from '../format.ts'
import { useStartRun, type StartRunRequest } from '../runs/api.ts'
import { formatDuration, ratePerWorker, sharePerWorker, vusPerWorker } from '../runs/describe.ts'
import { useScenarios, useScenarioVersions } from '../scenarios/api.ts'
import { describeK6Resources, fitsK6, useLimits, type RunLimits } from '../settings/api.ts'
import { hostOf, useTargets } from '../targets/api.ts'
import { useWorkers } from '../workers/api.ts'
import text from '../styles/text.module.css'
import touch from '../styles/touch.module.css'

/** The Demo Target of the demo deployment, verified as a target when the stack starts (NFR-07, US-21). */
export const DEMO_TARGET_URL = 'http://demo-target:8090'

const LATEST = 'latest'

type ProfileType = 'constant-vus' | 'constant-arrival-rate'
type Field =
  'scenario' | 'version' | 'targetUrl' | 'vus' | 'rate' | 'preAllocatedVus' | 'maxVus' | 'durationSec' | 'workers'
type FieldErrors = Partial<Record<Field, string>>

/** Request fields of the Control Service → form fields. */
const SERVER_FIELDS: Record<string, Field> = {
  scenarioId: 'scenario',
  scenarioVersion: 'version',
  targetUrl: 'targetUrl',
  'profile.vus': 'vus',
  'profile.rate': 'rate',
  'profile.preAllocatedVus': 'preAllocatedVus',
  'profile.maxVus': 'maxVus',
  durationSec: 'durationSec',
  workers: 'workers',
}

interface Form {
  scenario: string | null
  version: string
  targetUrl: string
  profileType: ProfileType
  vus: number | string
  rate: number | string
  preAllocatedVus: number | string
  maxVus: number | string
  durationSec: number | string
  workers: number | string
}

// The number fields do not clamp (clampBehavior="none"): clamping on blur silently turned a duration of 0
// into 1 s and started the run (DEF-02). validate() names every value out of range instead.
const isWhole = (value: number | string) => typeof value === 'number' && Number.isInteger(value) && value >= 1

/** `?scenario=` from a link; anything but a whole number counts as no choice (DEF-04: it reached the API as null). */
const scenarioParam = (value: string | null) => (value !== null && /^[1-9]\d*$/.test(value) ? value : null)

/** Checks the form; with the administrator's `limits` (US-22) also what the Control Service would refuse. */
function validate(form: Form, limits: RunLimits | undefined): FieldErrors {
  const errors: FieldErrors = {}
  const workers = Number(form.workers)
  if (form.scenario === null) errors.scenario = 'Choose a scenario.'
  if (form.targetUrl.trim() === '') errors.targetUrl = 'Enter the URL of the system to test.'
  else if (!/^https?:\/\/[^/\s]+/i.test(form.targetUrl.trim())) {
    errors.targetUrl = 'Start with http:// or https://, for example ' + DEMO_TARGET_URL + '.'
  }
  if (!isWhole(form.workers)) errors.workers = 'At least 1 worker.'
  if (!isWhole(form.durationSec)) errors.durationSec = 'At least 1 second.'
  const atLeastWorkers = (value: number | string): string | undefined => {
    if (!isWhole(value)) return 'At least 1.'
    if (isWhole(form.workers) && Number(value) < workers) return `At least ${workers}, one per worker.`
    return undefined
  }
  if (limits && isWhole(form.durationSec) && Number(form.durationSec) > limits.maxDurationSec) {
    errors.durationSec = `At most ${formatNumber(limits.maxDurationSec)} s (${formatDuration(limits.maxDurationSec)}), the limit per run.`
  }
  if (limits && isWhole(form.workers) && workers > limits.maxRps) {
    errors.workers = `At most ${formatNumber(limits.maxRps)}, so each worker gets at least 1 request/s of the limit.`
  }
  if (form.profileType === 'constant-vus') {
    errors.vus = atLeastWorkers(form.vus)
  } else {
    if (!isWhole(form.rate)) errors.rate = 'At least 1 per second.'
    else if (limits && Number(form.rate) > limits.maxRps) {
      errors.rate = `At most ${formatNumber(limits.maxRps)}: every iteration sends at least one request, and the limit is ${formatNumber(limits.maxRps)} requests/s per run.`
    }
    errors.preAllocatedVus = atLeastWorkers(form.preAllocatedVus)
    if (form.maxVus !== '' && (!isWhole(form.maxVus) || Number(form.maxVus) < Number(form.preAllocatedVus))) {
      errors.maxVus = 'At least the prepared VUs, or empty.'
    }
  }
  return Object.fromEntries(Object.entries(errors).filter(([, message]) => message !== undefined))
}

function sentence(message: string): string {
  const text = message.charAt(0).toUpperCase() + message.slice(1)
  return /[.!?]$/.test(text) ? text : `${text}.`
}

/** Field errors from the server: `errors[]` of a 400, or the worker shortage of a 409. */
function serverFieldErrors(error: ApiError): FieldErrors {
  if (error.status === 409) return { workers: error.message }
  const errors: FieldErrors = {}
  for (const { field, message } of error.problem?.errors ?? []) {
    const formField = SERVER_FIELDS[field]
    if (formField) errors[formField] = sentence(message)
  }
  return errors
}

function toRequest(form: Form): StartRunRequest {
  const profile: StartRunRequest['profile'] =
    form.profileType === 'constant-vus'
      ? { type: 'constant-vus', vus: Number(form.vus) }
      : {
          type: 'constant-arrival-rate',
          rate: Number(form.rate),
          preAllocatedVus: Number(form.preAllocatedVus),
          maxVus: form.maxVus === '' ? null : Number(form.maxVus),
        }
  return {
    scenarioId: Number(form.scenario),
    scenarioVersion: form.version === LATEST ? null : Number(form.version),
    targetUrl: form.targetUrl.trim(),
    profile,
    durationSec: Number(form.durationSec),
    workers: Number(form.workers),
  }
}

/**
 * Launch a test (US-03, wireframe B.4): scenario and version, target URL, load profile, duration and
 * number of workers, with the free capacity and the split per worker shown before the start.
 */
export function LaunchRunPage() {
  const { data: user } = useCurrentUser()

  if (!canChange(user)) {
    return (
      <Stack>
        <Title order={2}>Start a run</Title>
        <Alert color="yellow">Your role ({user?.role}) can view runs but not start them.</Alert>
        <Anchor component={Link} to="/runs" className={touch.link}>
          Back to runs
        </Anchor>
      </Stack>
    )
  }
  return <LaunchForm />
}

function LaunchForm() {
  const navigate = useNavigate()
  const [searchParams] = useSearchParams()
  const scenarios = useScenarios()
  const workersQuery = useWorkers()
  const limits = useLimits()
  const start = useStartRun()
  const [form, setForm] = useState<Form>(() => ({
    scenario: scenarioParam(searchParams.get('scenario')),
    version: LATEST,
    targetUrl: DEMO_TARGET_URL,
    profileType: 'constant-vus',
    vus: 10,
    rate: 50,
    preAllocatedVus: 10,
    maxVus: '',
    durationSec: 60,
    workers: 1,
  }))
  const [errors, setErrors] = useState<FieldErrors>({})
  const versions = useScenarioVersions(Number(form.scenario), form.scenario !== null)

  const update = <K extends keyof Form>(key: K, value: Form[K]) => {
    setForm((current) => ({ ...current, [key]: value }))
    setErrors((current) => ({ ...current, [key === 'profileType' ? 'vus' : key]: undefined }))
  }

  // US-08: the Control Service only books workers whose machine can give k6 its CPUs and memory
  const online = workersQuery.data?.filter((worker) => worker.status === 'ONLINE')
  const free = online && limits.data ? online.filter((worker) => fitsK6(worker, limits.data)).length : online?.length
  const tooSmall = online && free !== undefined ? online.length - free : 0
  const selectedScenario = scenarios.data?.find((scenario) => String(scenario.id) === form.scenario)

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const found = validate(form, limits.data)
    setErrors(found)
    if (Object.keys(found).length > 0) return
    start.mutate(toRequest(form), {
      onSuccess: (started) => {
        notifications.show({
          color: 'green',
          title: `Run #${started.runId} started`,
          message: 'It is QUEUED until every worker has started k6.',
        })
        void navigate(`/runs/${started.runId}`)
      },
      onError: (error) => {
        if (error instanceof ApiError) setErrors(serverFieldErrors(error))
      },
    })
  }

  const formError =
    start.error && !(start.error instanceof ApiError && Object.keys(serverFieldErrors(start.error)).length > 0)
      ? start.error.message
      : undefined

  if (scenarios.data?.length === 0) {
    return (
      <Stack>
        <Title order={2}>Start a run</Title>
        <Alert color="blue">
          A run executes a scenario.{' '}
          <Anchor component={Link} to="/scenarios/new">
            Create your first scenario
          </Anchor>{' '}
          first.
        </Alert>
      </Stack>
    )
  }

  const workers = Number(form.workers)
  const vusField = form.profileType === 'constant-vus' ? form.vus : form.preAllocatedVus
  // DEF-03: fewer VUs than workers would leave a worker without a VU; say so instead of "0–1 VUs"
  const tooFewVus = isWhole(form.workers) && isWhole(vusField) && Number(vusField) < workers
  const split =
    isWhole(form.workers) &&
    !tooFewVus &&
    (form.profileType === 'constant-vus'
      ? isWhole(form.vus) && `Each worker runs ${vusPerWorker(Number(form.vus), workers)}`
      : isWhole(form.rate) &&
        isWhole(form.preAllocatedVus) &&
        `Each worker starts ${ratePerWorker(Number(form.rate), workers)} iterations/s with ${vusPerWorker(Number(form.preAllocatedVus), workers)} prepared`)
  const cap =
    limits.data && isWhole(form.workers) && workers <= limits.data.maxRps
      ? ` k6 caps each worker at ${sharePerWorker(limits.data.maxRps, workers)} requests/s.`
      : ''
  const duration = Number(form.durationSec)

  return (
    <form onSubmit={handleSubmit} noValidate>
      <Stack maw={720}>
        <Anchor component={Link} to="/runs" size="sm" className={touch.link}>
          ← All runs
        </Anchor>
        <Title order={2}>Start a run</Title>

        {formError && (
          <Alert color="red" role="alert">
            {formError}
          </Alert>
        )}

        {limits.data && (
          <Text size="sm" c="dimmed">
            Limits per run, set by an administrator: at most {formatNumber(limits.data.maxRps)} requests/s and{' '}
            {formatDuration(limits.data.maxDurationSec)}; k6 gets{' '}
            {describeK6Resources(limits.data.k6Cpus, limits.data.k6MemoryMb)} on each worker.
          </Text>
        )}

        <SimpleGrid cols={{ base: 1, xs: 2 }}>
          <Select
            label="Scenario"
            placeholder={scenarios.isPending ? 'Loading…' : 'Choose a scenario'}
            data={(scenarios.data ?? []).map((scenario) => ({ value: String(scenario.id), label: scenario.name }))}
            value={form.scenario}
            onChange={(value) => {
              update('scenario', value)
              update('version', LATEST)
            }}
            error={errors.scenario}
            searchable
            withAsterisk
          />
          <Select
            label="Version"
            data={[
              {
                value: LATEST,
                label: selectedScenario ? `Latest (v${selectedScenario.latestVersion})` : 'Latest',
              },
              ...(form.scenario !== null && versions.data
                ? versions.data.map((version) => ({ value: String(version.version), label: `v${version.version}` }))
                : []),
            ]}
            value={form.version}
            onChange={(value) => update('version', value ?? LATEST)}
            error={errors.version}
            allowDeselect={false}
            disabled={form.scenario === null}
          />
        </SimpleGrid>

        <TextInput
          label="Target URL"
          description="Passed to the script as __ENV.BASE_URL. Its host must be a verified target."
          value={form.targetUrl}
          onChange={(event) => update('targetUrl', event.currentTarget.value)}
          error={errors.targetUrl}
          withAsterisk
        />
        <TargetHint url={form.targetUrl} />

        <Stack gap={6}>
          <Text size="sm" fw={500} id="profile-label">
            Load profile
          </Text>
          <SegmentedControl
            aria-labelledby="profile-label"
            value={form.profileType}
            onChange={(value) => update('profileType', value as ProfileType)}
            data={[
              { value: 'constant-vus', label: 'Virtual users' },
              { value: 'constant-arrival-rate', label: 'Arrival rate' },
            ]}
            fullWidth
          />
          {form.profileType === 'constant-vus' ? (
            <NumberInput
              label="Virtual users"
              description="Loop the script for the whole duration; shared by all workers"
              value={form.vus}
              onChange={(value) => update('vus', value)}
              error={errors.vus}
              min={1}
              clampBehavior="none"
              allowDecimal={false}
              withAsterisk
            />
          ) : (
            <SimpleGrid cols={{ base: 1, xs: 3 }}>
              <NumberInput
                label="Iterations per second"
                value={form.rate}
                onChange={(value) => update('rate', value)}
                error={errors.rate}
                min={1}
                clampBehavior="none"
                allowDecimal={false}
                withAsterisk
              />
              <NumberInput
                label="Prepared VUs"
                value={form.preAllocatedVus}
                onChange={(value) => update('preAllocatedVus', value)}
                error={errors.preAllocatedVus}
                min={1}
                clampBehavior="none"
                allowDecimal={false}
                withAsterisk
              />
              <NumberInput
                label="Max VUs"
                description="Empty: the prepared VUs"
                value={form.maxVus}
                onChange={(value) => update('maxVus', value)}
                error={errors.maxVus}
                min={1}
                clampBehavior="none"
                allowDecimal={false}
              />
            </SimpleGrid>
          )}
        </Stack>

        <SimpleGrid cols={{ base: 1, xs: 2 }}>
          <NumberInput
            label="Duration (seconds)"
            description={
              isWhole(form.durationSec)
                ? formatDuration(duration) +
                  (limits.data ? ` · at most ${formatDuration(limits.data.maxDurationSec)}` : '')
                : ' '
            }
            value={form.durationSec}
            onChange={(value) => update('durationSec', value)}
            error={errors.durationSec}
            min={1}
            clampBehavior="none"
            allowDecimal={false}
            withAsterisk
          />
          <NumberInput
            label="Workers"
            description={
              free === undefined
                ? 'Checking free workers…'
                : `${free} free now` + (tooSmall > 0 ? ` (${tooSmall} more too small for k6)` : '')
            }
            value={form.workers}
            onChange={(value) => update('workers', value)}
            error={errors.workers}
            min={1}
            clampBehavior="none"
            allowDecimal={false}
            withAsterisk
          />
        </SimpleGrid>

        {free === 0 && (
          <Alert color="yellow" title="No free worker">
            {tooSmall > 0 && limits.data
              ? `The online workers have fewer CPUs or less memory than the ${describeK6Resources(limits.data.k6Cpus, limits.data.k6MemoryMb)} k6 gets. `
              : 'Every worker is busy, lost or stopped. '}
            <Anchor component={Link} to="/workers">
              See the workers
            </Anchor>
            .
          </Alert>
        )}

        {tooFewVus ? (
          <Text size="sm" c="var(--mantine-color-error)" aria-live="polite">
            Every worker needs at least one VU: use at least {formatNumber(workers)} VUs, or fewer workers.
          </Text>
        ) : (
          split && (
            <Text size="sm" aria-live="polite">
              {split} for {formatDuration(duration || 0)}.{cap}
            </Text>
          )
        )}

        <Group justify="flex-end" gap="sm">
          <Button component={Link} to="/runs" variant="subtle">
            Cancel
          </Button>
          <Button type="submit" loading={start.isPending}>
            Start run
          </Button>
        </Group>
        <Text size="xs" c="dimmed">
          The run is QUEUED until every worker has started k6, then RUNNING. If a worker does not start within 30 s, or
          k6 still runs 60 s after the duration, the run fails with the reason.
        </Text>
      </Stack>
    </form>
  )
}

/**
 * Whether the URL's host may be loaded (US-21), before the start: the Control Service refuses a host that is
 * not a verified target. Links to the Targets page with the host filled in.
 */
function TargetHint({ url }: { url: string }) {
  const targets = useTargets()
  const host = hostOf(url)
  if (!host || !targets.data) return null
  const target = targets.data.find((t) => t.host === host)
  const link = (
    <Anchor component={Link} to={`/targets?host=${encodeURIComponent(host)}`} size="sm" underline="always">
      {target ? 'Open it on the Targets page' : 'Add it on the Targets page'}
    </Anchor>
  )
  if (target?.status === 'VERIFIED') {
    return (
      <Text size="sm" mt={-8} className={text.breakAll}>
        {host} is a verified target.
      </Text>
    )
  }
  return (
    <Text size="sm" mt={-8} c="var(--mantine-color-error)" className={text.breakWord}>
      {target
        ? `${host} is added but not verified yet, so runs against it are refused. `
        : `${host} is not a verified target, so runs against it are refused. `}
      {link}
    </Text>
  )
}
