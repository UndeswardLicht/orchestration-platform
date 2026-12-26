import { expect, test } from '@playwright/test'
import { fakeApi, fakeWorker } from './fakeApi.ts'

const SCRIPT = "import http from 'k6/http';\nexport default function () {\n  http.get(__ENV.BASE_URL + '/');\n}\n"

// US-21 at every viewport: a run against a host nobody verified is refused; adding the host, publishing the
// token and verifying it lets the same run start
test('verifies a new host from the launch page, then starts a run against it', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout', scripts: [SCRIPT] }],
    workers: [fakeWorker(1, 'worker-1', 'ONLINE')],
    serving: ['shop.example.com'],
  })

  await page.goto('/runs/new?scenario=1')
  await expect(page.getByText('demo-target is a verified target.')).toBeVisible()
  await page.getByRole('textbox', { name: /^Target URL/ }).fill('https://shop.example.com/api')
  await expect(page.getByText(/^shop.example.com is not a verified target/)).toBeVisible()
  await page.getByRole('button', { name: 'Start run' }).click()
  await expect(page.getByText(/^Host 'shop.example.com' is not a verified target/)).toBeVisible()

  await page.getByRole('link', { name: 'Add it on the Targets page' }).click()
  await expect(page).toHaveURL(/\/targets\?host=shop.example.com$/)
  await expect(page.getByRole('textbox', { name: /^Host/ })).toHaveValue('shop.example.com')
  await page.getByRole('button', { name: 'Add host' }).click()

  const shop = page.getByRole('listitem', { name: 'shop.example.com' })
  await expect(shop.getByText('PENDING', { exact: true })).toBeVisible()
  await expect(shop.getByText(/^https:\/\/shop.example.com\/.well-known\/ltp-verification\//)).toBeVisible()
  await expect(shop.getByText('_ltp-challenge.shop.example.com', { exact: true })).toBeVisible()
  await shop.getByRole('button', { name: 'Verify now' }).click()
  await expect(shop.getByText('VERIFIED', { exact: true })).toBeVisible()
  await expect(shop.getByText('Verified. Runs may now load shop.example.com.')).toBeVisible()

  await page.goto('/runs/new?scenario=1')
  await page.getByRole('textbox', { name: /^Target URL/ }).fill('https://shop.example.com/api')
  await expect(page.getByText('shop.example.com is a verified target.')).toBeVisible()
  await page.getByRole('button', { name: 'Start run' }).click()
  await expect(page.getByRole('heading', { name: 'Run #100' })).toBeVisible()
})

test('reports a failed check and keeps the instructions', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, { signedIn: true })

  await page.goto('/targets')
  await page.getByRole('textbox', { name: /^Host/ }).fill('api.example.com')
  await page.getByRole('button', { name: 'Add host' }).click()
  const api = page.getByRole('listitem', { name: 'api.example.com' })
  await api.getByRole('button', { name: 'Verify now' }).click()

  await expect(api.getByText('FAILED', { exact: true })).toBeVisible()
  await expect(api.getByText(/^Not found\. HTTPS: connection refused or unreachable; HTTP: status 404/)).toBeVisible()
  await expect(api.getByText('_ltp-challenge.api.example.com', { exact: true })).toBeVisible()
})

// DEF-14 at every viewport: the confirmation names the test that is loading the host; deleting the target cancels it
test('cancels the running test of a deleted target', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout', scripts: [SCRIPT] }],
    workers: [fakeWorker(1, 'worker-1', 'ONLINE')],
    runs: [
      { scenarioId: 1, status: 'RUNNING', profile: { type: 'constant-vus', vus: 40 }, workers: 1, durationSec: 120 },
    ],
  })

  await page.goto('/targets')
  const target = page.getByRole('listitem', { name: 'demo-target' })
  await target.getByRole('button', { name: 'Delete' }).click()
  await expect(target.getByText('1 test is loading this host now. It is cancelled:')).toBeVisible()
  await expect(target.getByRole('link', { name: 'Run #100' })).toBeVisible()
  await target.getByRole('button', { name: 'Delete target' }).click()
  await expect(target).toBeHidden()

  await page.goto('/runs/100')
  await expect(page.getByText(/^Cancelled because its target demo-target was deleted by admin/)).toBeVisible()
  await expect(page.getByText('CANCELLED', { exact: true }).first()).toBeVisible({ timeout: 10_000 })
})
