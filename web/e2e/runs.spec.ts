import { expect, test } from '@playwright/test'
import { fakeApi, fakeWorker, SAMPLE_SCENARIO_SCRIPT } from './fakeApi.ts'

// US-03 at every viewport: start a run from the scenario page; it is QUEUED, turns RUNNING without
// reloading, and appears in the run list
test('starts a run from a scenario and follows it from QUEUED to RUNNING', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    workers: [fakeWorker(1, 'worker-1', 'ONLINE'), fakeWorker(2, 'worker-2', 'ONLINE')],
  })

  await page.goto('/scenarios/1')
  await page.getByRole('link', { name: 'Start run' }).click()
  await expect(page.getByText('2 free now')).toBeVisible()
  await expect(page.getByRole('combobox', { name: /^Scenario/ })).toHaveValue('Checkout API')
  await page.getByRole('textbox', { name: /^Workers/ }).fill('2')
  await page.getByRole('textbox', { name: /^Virtual users/ }).fill('400')
  await expect(page.getByText('Each worker runs 200 VUs for 1 min.')).toBeVisible()
  await page.getByRole('button', { name: 'Start run' }).click()

  await expect(page.getByRole('heading', { name: 'Run #100' })).toBeVisible()
  await expect(page.getByText('QUEUED', { exact: true })).toBeVisible()
  // The page asks every 2 s while the run is active
  await expect(page.getByText('RUNNING', { exact: true }).first()).toBeVisible({ timeout: 10_000 })

  await page.getByRole('link', { name: '← All runs' }).click()
  await expect(page.getByRole('link', { name: 'Run #100' })).toBeVisible()
  await expect(page.getByText('400 VUs on 2 workers, 1 min')).toBeVisible()
})
