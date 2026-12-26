import { Alert, Button, Group, Modal, NumberInput, SegmentedControl, Select, Stack, Text } from '@mantine/core'
import { useState, type FormEvent } from 'react'
import { ApiError, sentence } from '../api/problem.ts'
import { useSaveRule, type Rule, type RuleMetric, type RuleOperator, type ToleranceType } from './api.ts'
import {
  MAX_CONFIRM_RUNS,
  METRICS,
  OPERATORS,
  confirmRunsError,
  confirmation,
  naturalOperator,
  previewCondition,
  toleranceError,
  toleranceTypes,
  toleranceUnit,
} from './describe.ts'

interface Draft {
  metric: RuleMetric
  operator: RuleOperator
  toleranceType: ToleranceType
  tolerance: number | string
  confirmRuns: number | string
}

type Field = keyof Draft

const NEW_RULE: Draft = { metric: 'P95', operator: 'LTE', toleranceType: 'PERCENT', tolerance: 10, confirmRuns: 1 }

/**
 * Adds a threshold rule or changes one (US-12), in a dialog. The form checks the tolerance like the Control
 * Service does; the server's field errors and its 409 (a rule for this metric and direction exists) are shown
 * in the form as well. Choosing a metric picks its usual direction (throughput at least, the rest at most) and,
 * for the error rate, the only tolerance type it takes: percentage points. Confirmation (US-14) says on how many
 * runs in a row the rule must be broken before a run fails; until then a broken run gets a warning.
 */
export function RuleForm({
  scenarioId,
  rule,
  opened,
  onClose,
}: {
  scenarioId: number
  /** The rule to change; undefined to add one. */
  rule?: Rule
  opened: boolean
  onClose: () => void
}) {
  const [draft, setDraft] = useState<Draft>(rule ? { ...rule } : NEW_RULE)
  const [errors, setErrors] = useState<Partial<Record<Field, string>>>({})
  const save = useSaveRule(scenarioId)

  function close() {
    save.reset()
    setErrors({})
    setDraft(rule ? { ...rule } : NEW_RULE)
    onClose()
  }

  /** Changes one field and drops its error: the message was about the value that is gone. */
  function change<K extends Field>(field: K, value: Draft[K]) {
    setDraft({ ...draft, [field]: value })
    setErrors({ ...errors, [field]: undefined })
  }

  function chooseMetric(metric: RuleMetric) {
    const types = toleranceTypes(metric)
    setDraft({
      ...draft,
      metric,
      operator: naturalOperator(metric),
      toleranceType: types.includes(draft.toleranceType) ? draft.toleranceType : types[0]!,
    })
    setErrors({})
  }

  function submit(event: FormEvent) {
    event.preventDefault()
    const problems = {
      tolerance: toleranceError(draft.metric, draft.toleranceType, draft.tolerance),
      confirmRuns: confirmRunsError(draft.confirmRuns),
    }
    if (problems.tolerance || problems.confirmRuns) {
      setErrors(problems)
      return
    }
    setErrors({})
    save.mutate(
      {
        ruleId: rule?.id,
        body: {
          metric: draft.metric,
          operator: draft.operator,
          toleranceType: draft.toleranceType,
          tolerance: Number(draft.tolerance),
          confirmRuns: Number(draft.confirmRuns),
        },
      },
      {
        onSuccess: close,
        onError: (error) => {
          const fields = error instanceof ApiError ? (error.problem?.errors ?? []) : []
          setErrors(Object.fromEntries(fields.map((e) => [e.field, sentence(e.message)])))
        },
      },
    )
  }

  const tolerance = typeof draft.tolerance === 'number' ? draft.tolerance : undefined
  const conflict = save.error instanceof ApiError && save.error.status !== 400 ? save.error.message : undefined
  const title = rule ? 'Change the rule' : 'Add a rule'
  return (
    <Modal
      opened={opened}
      onClose={close}
      title={title}
      centered
      closeButtonProps={{ 'aria-label': 'Close without saving' }}
    >
      <form onSubmit={submit} noValidate>
        <Stack gap="sm">
          <Select
            label="Metric"
            description="A number of the run's results, without the warm-up"
            data={METRICS.map(({ value, label }) => ({ value, label }))}
            value={draft.metric}
            onChange={(value) => value && chooseMetric(value as RuleMetric)}
            error={errors.metric}
            allowDeselect={false}
            withAsterisk
          />
          <Select
            label="The run's value must be"
            data={OPERATORS}
            value={draft.operator}
            onChange={(value) => value && change('operator', value as RuleOperator)}
            error={errors.operator}
            allowDeselect={false}
            withAsterisk
          />
          <Stack gap={4}>
            <Text size="sm" fw={500} id="tolerance-type-label">
              Tolerance in
            </Text>
            <SegmentedControl
              aria-labelledby="tolerance-type-label"
              value={draft.toleranceType}
              onChange={(value) => change('toleranceType', value as ToleranceType)}
              data={toleranceTypes(draft.metric).map((type) => ({
                value: type,
                label:
                  type === 'PERCENT' ? 'Percent' : draft.metric === 'ERROR_RATE' ? 'Percentage points' : 'Absolute',
              }))}
              fullWidth
            />
            {errors.toleranceType && (
              <Text size="xs" c="red" role="alert">
                {errors.toleranceType}
              </Text>
            )}
          </Stack>
          <NumberInput
            label="Tolerance"
            description={`${toleranceUnit(draft.metric, draft.toleranceType)}; 0 = no worse than the baseline at all`}
            value={draft.tolerance}
            onChange={(value) => change('tolerance', value)}
            error={errors.tolerance}
            min={0}
            clampBehavior="none"
            decimalScale={3}
            withAsterisk
          />
          <NumberInput
            label="Confirmation (runs in a row)"
            description="How many runs in a row must break the rule before a run fails; until then a broken run gets a warning. A run that keeps the rule, a new baseline or a change of what the rule checks starts the count again; runs that were not compared are skipped."
            value={draft.confirmRuns}
            onChange={(value) => change('confirmRuns', value)}
            error={errors.confirmRuns}
            min={1}
            max={MAX_CONFIRM_RUNS}
            clampBehavior="none"
            allowDecimal={false}
            allowNegative={false}
            withAsterisk
          />
          {tolerance !== undefined && !errors.tolerance && (
            <Text size="sm">
              Later runs must keep:{' '}
              <strong>{previewCondition(draft.metric, draft.operator, draft.toleranceType, tolerance)}</strong>
              {typeof draft.confirmRuns === 'number' && !errors.confirmRuns && (
                <>. {confirmation(draft.confirmRuns)}.</>
              )}
            </Text>
          )}
          {conflict && (
            <Alert color="red" role="alert">
              {conflict}
            </Alert>
          )}
          <Group justify="flex-end" gap="sm">
            <Button variant="default" onClick={close}>
              Cancel
            </Button>
            <Button type="submit" loading={save.isPending}>
              {rule ? 'Save the rule' : 'Add the rule'}
            </Button>
          </Group>
        </Stack>
      </form>
    </Modal>
  )
}
