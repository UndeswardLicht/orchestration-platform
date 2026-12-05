import { expect, test } from '@playwright/test'
import { fakeApi, fakeWorker, SAMPLE_SCENARIO_SCRIPT } from './fakeApi.ts'

// US-22 at every viewport: the admin lowers the limits; the Launch page shows them and refuses a run
// over them before it is sent. US-08: the k6 resources are set on the same page
test('an admin sets the run limits and the Launch page enforces them', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    workers: [fakeWorker(1, 'worker-1', 'ONLINE'), fakeWorker(2, 'worker-2', 'ONLINE')],
  })

  await page.goto('/settings')
  const maxRps = page.getByRole('textbox', { name: /^Max requests per second/ })
  await expect(maxRps).toHaveValue('1 000')
  await maxRps.fill('500')
  await page.getByRole('textbox', { name: /^Max duration/ }).fill('600')
  await page.getByRole('textbox', { name: /^k6 CPUs per worker/ }).fill('0.5')
  await page.getByRole('textbox', { name: /^k6 memory per worker/ }).fill('256')
  await page.getByRole('button', { name: 'Save limits' }).click()
  await expect(
    page.getByText(
      'At most 500 requests/s and 10 min per run; k6 gets 0.5 CPUs and 256 MB on each worker; warm-up 10 s. From the next run on.',
    ),
  ).toBeVisible()

  await page.goto('/runs/new?scenario=1')
  await expect(
    page.getByText(
      'Limits per run, set by an administrator: at most 500 requests/s and 10 min; k6 gets 0.5 CPUs and 256 MB on each worker.',
    ),
  ).toBeVisible()
  await page.getByRole('textbox', { name: /^Workers/ }).fill('2')
  await expect(page.getByText(/k6 caps each worker at 250 requests\/s\./)).toBeVisible()
  await page.getByText('Arrival rate').click()
  await page.getByRole('textbox', { name: /^Iterations per second/ }).fill('2000')
  await page.getByRole('textbox', { name: /^Duration/ }).fill('900')
  await page.getByRole('button', { name: 'Start run' }).click()

  await expect(page.getByText(/^At most 500: every iteration sends at least one request/)).toBeVisible()
  await expect(page.getByText('At most 600 s (10 min), the limit per run.')).toBeVisible()
  await expect(page).toHaveURL(/\/runs\/new/)
})
