import { expect, test } from '@playwright/test'
import { fakeApi, fakeWorker, SAMPLE_SCENARIO_SCRIPT } from './fakeApi.ts'

// US-03 at every viewport: start a run from the scenario page; it is QUEUED, turns RUNNING without
// reloading, shows each worker's share of the load (US-05), and appears in the run list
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
  // US-05: each of the 2 segments runs half of the 400 VUs and half of the 1 000 requests/s cap
  const segments = page.getByLabel('Segments')
  await expect(segments).toContainText(/200 VUs.*at most 500 requests\/s.*200 VUs.*at most 500 requests\/s/)
  // T-05: each worker's reported metrics, peak VUs from k6
  await expect(segments).toContainText(/12 s · peak 200 VUs.*12 s · peak 200 VUs/)
  // US-10: results so far, from the merged digests
  const results = page.getByRole('region', { name: 'Results' })
  await expect(results.getByText('So far')).toBeVisible()
  await expect(results).toContainText('p95')
  await expect(results).toContainText('77.4 ms')
  // Sprint item 7: the run second by second, and every second in a paged list
  const perSecond = page.getByRole('region', { name: 'Second by second' })
  await expect(perSecond.getByRole('img', { name: /^Response times per second/ })).toBeVisible()
  await expect(perSecond.locator('.recharts-line')).toHaveCount(5)
  await perSecond.getByRole('button', { name: 'Show every second (70)' }).click()
  await expect(perSecond.getByLabel('Every second')).toContainText('−0:01')
  await perSecond.getByRole('button', { name: 'Page 2' }).click()
  await expect(perSecond.getByLabel('Every second')).toContainText('1:08')

  await page.getByRole('link', { name: '← All runs' }).click()
  await expect(page.getByRole('link', { name: 'Run #100' })).toBeVisible()
  await expect(page.getByText('400 VUs on 2 workers, 1 min')).toBeVisible()
})
