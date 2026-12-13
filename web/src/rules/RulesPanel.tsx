import { Alert, Button, Group, Loader, Modal, Paper, Stack, Text, Title } from '@mantine/core'
import { useState } from 'react'
import { canChange } from '../auth/roles.ts'
import { useCurrentUser } from '../auth/session.ts'
import { useBaselines } from '../baselines/api.ts'
import { formatDateTime } from '../format.ts'
import layout from '../styles/layout.module.css'
import { useDeleteRule, useRules, type Rule } from './api.ts'
import classes from './RulesPanel.module.css'
import { confirmation, describeTolerance, metricLabel, showCondition } from './describe.ts'
import { RuleForm } from './RuleForm.tsx'

/**
 * The scenario's threshold rules (US-12): what every later run must keep compared with the baseline. One list of
 * cards at every width. Developers and admins add, change and delete rules; the last rule of a scenario with a
 * baseline cannot be deleted (decision of 11 Dec), so the button is not offered for it.
 */
export function RulesPanel({ scenarioId }: { scenarioId: number }) {
  const rules = useRules(scenarioId)
  const baselines = useBaselines(scenarioId)
  const { data: user } = useCurrentUser()
  const mayChange = canChange(user)
  const [adding, setAdding] = useState(false)
  const [editing, setEditing] = useState<Rule>()
  const [deleting, setDeleting] = useState<Rule>()
  const hasBaseline = baselines.data?.some((baseline) => baseline.active) ?? false
  const keepsLast = hasBaseline && rules.data?.length === 1

  return (
    <Paper withBorder p="md" component="section" aria-labelledby="rules-title">
      <Stack gap="sm">
        <Group justify="space-between" gap="sm" wrap="wrap">
          <Title order={3} size="h4" id="rules-title">
            Threshold rules
          </Title>
          {mayChange && (
            <Button variant="light" onClick={() => setAdding(true)}>
              Add rule
            </Button>
          )}
        </Group>
        <Text size="sm" c="dimmed">
          Every run of this scenario is compared with its baseline: each rule says how far it may be from it.
        </Text>
        {rules.isPending ? (
          <Loader size="sm" aria-label="Loading the rules" />
        ) : rules.isError ? (
          <Alert color="red" title="Could not load the rules">
            {rules.error.message}
          </Alert>
        ) : (
          <>
            {baselines.isSuccess && !hasBaseline && (
              // A hint, not news: role "note" instead of Mantine's default "alert", which screen readers announce
              <Alert color="blue" variant="light" role="note">
                No baseline yet, so runs cannot be checked: set a completed run as the baseline.{' '}
                {rules.data.length === 0
                  ? 'If the scenario still has no rules then, it gets two: p95 ≤ baseline + 10 % and error rate ≤ baseline + 1 percentage point.'
                  : 'These rules apply from then on.'}
              </Alert>
            )}
            {rules.data.length === 0 ? (
              <Text size="sm">No rules yet.</Text>
            ) : (
              <Stack gap="xs" component="ul" className={layout.plainList} aria-label="Threshold rules">
                {rules.data.map((rule) => (
                  <Paper key={rule.id} withBorder p="xs" component="li" aria-label={showCondition(rule)}>
                    <Group justify="space-between" gap="xs" wrap="wrap">
                      <Stack gap={2} className={classes.text}>
                        <Text fw={600}>{showCondition(rule)}</Text>
                        <Text size="sm">
                          {metricLabel(rule.metric)} {rule.operator === 'LTE' ? 'at most' : 'at least'} the baseline{' '}
                          {rule.operator === 'LTE' ? 'plus' : 'minus'}{' '}
                          {describeTolerance(rule.metric, rule.toleranceType, rule.tolerance)}.{' '}
                          {confirmation(rule.confirmRuns)}.
                        </Text>
                        <Text size="xs" c="dimmed">
                          Added by {rule.createdBy} on {formatDateTime(rule.createdAt)}
                          {rule.updatedBy && rule.updatedAt
                            ? `; changed by ${rule.updatedBy} on ${formatDateTime(rule.updatedAt)}`
                            : ''}
                        </Text>
                      </Stack>
                      {mayChange && (
                        <Group gap="xs">
                          <Button size="xs" variant="default" onClick={() => setEditing(rule)}>
                            Change
                          </Button>
                          {!keepsLast && (
                            <Button size="xs" variant="default" color="red" onClick={() => setDeleting(rule)}>
                              Delete
                            </Button>
                          )}
                        </Group>
                      )}
                    </Group>
                  </Paper>
                ))}
              </Stack>
            )}
            {mayChange && keepsLast && (
              <Text size="xs" c="dimmed">
                The last rule stays while the scenario has a baseline, so its runs are always checked. Change it, or add
                another rule first.
              </Text>
            )}
          </>
        )}
      </Stack>
      {adding && <RuleForm scenarioId={scenarioId} opened onClose={() => setAdding(false)} />}
      {editing && (
        <RuleForm
          key={editing.id}
          scenarioId={scenarioId}
          rule={editing}
          opened
          onClose={() => setEditing(undefined)}
        />
      )}
      {deleting && <DeleteRule scenarioId={scenarioId} rule={deleting} onClose={() => setDeleting(undefined)} />}
    </Paper>
  )
}

function DeleteRule({ scenarioId, rule, onClose }: { scenarioId: number; rule: Rule; onClose: () => void }) {
  const remove = useDeleteRule(scenarioId)
  return (
    <Modal
      opened
      onClose={onClose}
      title="Delete the rule?"
      centered
      closeButtonProps={{ 'aria-label': 'Close without deleting' }}
    >
      <Stack gap="sm">
        <Text size="sm">
          Later runs are no longer checked against <strong>{showCondition(rule)}</strong>. Verdicts of earlier runs keep
          it.
        </Text>
        {remove.isError && (
          <Alert color="red" role="alert">
            {remove.error.message}
          </Alert>
        )}
        <Group justify="flex-end" gap="sm">
          <Button variant="default" onClick={onClose}>
            Keep it
          </Button>
          <Button color="red" loading={remove.isPending} onClick={() => remove.mutate(rule.id, { onSuccess: onClose })}>
            Delete
          </Button>
        </Group>
      </Stack>
    </Modal>
  )
}
