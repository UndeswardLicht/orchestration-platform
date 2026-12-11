import { expect, test } from '@playwright/test'
import { fakeApi, SAMPLE_SCENARIO_SCRIPT } from './fakeApi.ts'

const vus = { type: 'constant-vus', vus: 40 } as const

// US-12 acceptance criteria at every viewport: the first baseline brings the default rules; a valid rule is saved
// and attached to the scenario, an invalid one is refused with a message; the last rule of a scenario with a
// baseline stays
test('defines threshold rules on a scenario', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    runs: [{ scenarioId: 1, status: 'COMPLETED', profile: vus, workers: 2, durationSec: 60 }],
  })

  await page.goto('/scenarios/1')
  const section = page.getByRole('region', { name: 'Threshold rules' })
  await expect(section.getByText(/^No baseline yet, so runs cannot be checked/)).toBeVisible()
  await expect(section.getByText('No rules yet.')).toBeVisible()

  // D-1: the first baseline of a scenario without rules brings two
  await page.goto('/runs/100')
  await page.getByRole('button', { name: 'Set as baseline' }).click()
  const confirm = page.getByRole('dialog', { name: 'Make run #100 the baseline?' })
  await expect(confirm).toContainText('p95 ≤ baseline + 10 % and error rate ≤ baseline + 1 percentage point')
  await confirm.getByRole('button', { name: 'Set as baseline' }).click()
  await expect(confirm).toBeHidden()

  await page.goto('/scenarios/1')
  const rules = section.getByRole('listitem')
  await expect(rules).toHaveCount(2)
  await expect(section.getByRole('listitem', { name: 'p95 ≤ baseline + 10 %' })).toBeVisible()
  await expect(section.getByRole('listitem', { name: 'error rate ≤ baseline + 1 pp' })).toBeVisible()

  // A valid rule is saved; a tolerance out of range is refused before it is sent
  await section.getByRole('button', { name: 'Add rule' }).click()
  const form = page.getByRole('dialog', { name: 'Add a rule' })
  await form.getByRole('combobox', { name: /^Metric/ }).click()
  await page.getByRole('option', { name: 'Requests per second' }).click()
  await expect(form.getByRole('combobox', { name: /^The run's value must be/ })).toHaveValue('at least (≥)')
  const tolerance = form.getByRole('textbox', { name: /^Tolerance/ })
  await tolerance.fill('1001')
  await form.getByRole('button', { name: 'Add the rule' }).click()
  await expect(form.getByText('The tolerance must be at most 1,000 % of the baseline.')).toBeVisible()
  await tolerance.fill('5')
  await expect(form.getByText('rps ≥ baseline - 5 %')).toBeVisible()
  await form.getByRole('button', { name: 'Add the rule' }).click()
  await expect(form).toBeHidden()
  await expect(section.getByRole('listitem', { name: 'rps ≥ baseline - 5 %' })).toBeVisible()

  // A second rule for the same metric and direction is refused by the server, with the reason
  await section.getByRole('button', { name: 'Add rule' }).click()
  await form.getByRole('button', { name: 'Add the rule' }).click()
  await expect(form.getByRole('alert')).toContainText('already has a rule for p95 <=')
  await form.getByRole('button', { name: 'Cancel' }).click()

  // Changing a rule
  await section.getByRole('listitem', { name: 'p95 ≤ baseline + 10 %' }).getByRole('button', { name: 'Change' }).click()
  const change = page.getByRole('dialog', { name: 'Change the rule' })
  await change.getByRole('textbox', { name: /^Tolerance/ }).fill('15')
  await change.getByRole('button', { name: 'Save the rule' }).click()
  await expect(change).toBeHidden()
  const changed = section.getByRole('listitem', { name: 'p95 ≤ baseline + 15 %' })
  await expect(changed).toContainText(/changed by admin on/)

  // Deleting down to one rule: the last one has no Delete button while the scenario has a baseline
  for (const name of ['rps ≥ baseline - 5 %', 'error rate ≤ baseline + 1 pp']) {
    await section.getByRole('listitem', { name }).getByRole('button', { name: 'Delete' }).click()
    const confirmDelete = page.getByRole('dialog', { name: 'Delete the rule?' })
    await confirmDelete.getByRole('button', { name: 'Delete' }).click()
    await expect(confirmDelete).toBeHidden()
  }
  await expect(rules).toHaveCount(1)
  await expect(changed.getByRole('button', { name: 'Delete' })).toBeHidden()
  await expect(section.getByText(/^The last rule stays while the scenario has a baseline/)).toBeVisible()
})
