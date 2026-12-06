import { expect, test, type Page } from '@playwright/test'
import { fakeApi, fakeWorker, SAMPLE_SCENARIO_SCRIPT, type FakeRunInput, type FakeWorker } from './fakeApi.ts'

const RUNNING: FakeRunInput = {
  scenarioId: 1,
  status: 'RUNNING',
  profile: { type: 'constant-vus', vus: 40 },
  workers: 2,
  durationSec: 120,
}

const breakStreams = (page: Page) =>
  page.evaluate(() => (window as unknown as { __ltpLive: { fail: () => void } }).__ltpLive.fail())

// US-09 at every viewport: the platform right now, updated by the server's pushes without reloading
test('shows the platform live and follows changes without reloading', async ({ page, baseURL }) => {
  let workers: FakeWorker[] = [fakeWorker(1, 'worker-1', 'BUSY'), fakeWorker(2, 'worker-2', 'BUSY')]
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    runs: [RUNNING],
    workers: () => workers,
  })

  await page.goto('/scenarios')
  // On phones the navigation is behind the burger
  const burger = page.getByRole('button', { name: 'Toggle navigation' })
  await expect(page.getByRole('heading', { name: 'Scenarios' })).toBeVisible()
  if (await burger.isVisible()) await burger.click()
  await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'Live' }).click()
  await expect(page.getByRole('heading', { name: 'Live overview' })).toBeVisible()
  const main = page.getByRole('main')
  await expect(main.getByText('Live', { exact: true })).toBeVisible()
  await expect(main.getByTestId('live-Workers')).toHaveText('2')
  await expect(main.getByTestId('live-Active runs')).toHaveText('1')
  await expect(main.getByTestId('live-Requests/s')).toContainText('40')
  await expect(
    main.getByRole('img', { name: /^Requests and failed requests per second over the last 60 seconds/ }),
  ).toBeVisible()
  await expect(main.getByRole('img', { name: /^p95 response time per second/ })).toBeVisible()

  // A worker registers: the next push shows it, no reload and no button
  workers = [...workers, fakeWorker(3, 'worker-3', 'ONLINE')]
  await expect(main.getByTestId('live-Workers')).toHaveText('3', { timeout: 10_000 })
  await expect(main.getByText('2 busy, 1 free')).toBeVisible()

  await main.getByRole('link', { name: '#100 Checkout API' }).click()
  await expect(page.getByRole('heading', { name: 'Run #100' })).toBeVisible()
  // The run's own stream: its newest second with the last 10 s of all workers together
  const now = page.getByRole('region', { name: 'Now' })
  await expect(now).toBeVisible({ timeout: 10_000 })
  await expect(now.getByTestId('live-VUs')).toHaveText('40')
  await expect(now).toContainText('2 of 2 workers reported')
  await expect(now).toContainText(/sent 0\.9 s after the first worker reported it/)
})

// US-09: a lost connection is said, never shown as current data; the page reconnects by itself
test('says that live data is unavailable while the connection is lost, then goes on', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    runs: [RUNNING],
    workers: [fakeWorker(1, 'worker-1', 'BUSY'), fakeWorker(2, 'worker-2', 'BUSY')],
  })

  await page.goto('/live')
  const main = page.getByRole('main')
  await expect(main.getByText('Live', { exact: true })).toBeVisible()

  await breakStreams(page)
  const alert = page.getByRole('alert')
  await expect(alert).toContainText('Live data is unavailable')
  await expect(alert).toContainText('Until then the page reads the overview every 5 s.')
  // The last values stay, with the warning above them
  await expect(main.getByTestId('live-Active runs')).toHaveText('1')

  // The stream is opened again after 2 s
  await expect(alert).toBeHidden({ timeout: 10_000 })
  await expect(main.getByText('Live', { exact: true })).toBeVisible()
})

test('reads the run while the server refuses its stream', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    runs: [{ ...RUNNING, status: 'QUEUED' }],
    live: 'refused',
  })

  await page.goto('/runs/100')
  await expect(page.getByRole('alert')).toContainText('Live data is unavailable')
  await expect(page.getByRole('alert')).toContainText('Until then the page reads the run every 2 s')
  // Without a stream the page reads the run, so QUEUED still turns RUNNING without reloading (US-03)
  await expect(page.getByText('RUNNING', { exact: true }).first()).toBeVisible({ timeout: 10_000 })
})
