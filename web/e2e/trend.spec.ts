import { expect, test } from '@playwright/test'
import { fakeApi, SAMPLE_SCENARIO_SCRIPT, type FakeRunInput } from './fakeApi.ts'

/** US-20: the p95 of a scenario's last runs with the baseline marked, at 360, 768 and 1280 px. */

const run = (hour: number, p95: number, changes: Partial<FakeRunInput> = {}): FakeRunInput => ({
  scenarioId: 1,
  status: 'COMPLETED',
  profile: { type: 'constant-vus', vus: 40 },
  workers: 2,
  durationSec: 120,
  createdAt: new Date(Date.UTC(2026, 10, 20, hour)).toISOString(),
  results: { p95 },
  ...changes,
})

test.beforeEach(async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    // Slowly worse from the baseline 100 on: only the last run is a FAIL. 103 had more load, 104 was cancelled
    runs: [
      run(0, 80),
      run(1, 82),
      run(2, 85),
      run(3, 120, { profile: { type: 'constant-vus', vus: 400 }, workers: 4 }),
      run(4, 60, { status: 'CANCELLED' }),
      ...Array.from({ length: 7 }, (_, i) => run(5 + i, 86)),
      run(12, 94),
    ],
    baselines: [100],
  })
})

test('a scenario with more than 5 runs shows the p95 of each run and the baseline', async ({ page }) => {
  await page.goto('/scenarios/1')
  const trend = page.getByRole('region', { name: 'p95 trend' })
  await expect(
    trend.getByText('Newest run #112: p95 94 ms, +17.5 % from the baseline (run #100, 80 ms).'),
  ).toBeVisible()
  const chart = trend.getByRole('img', { name: /^p95 in ms of the last 13 runs/ })
  await expect(chart).toBeVisible()

  // One mark per run; the baseline has the ring and the dashed line
  await expect(chart.locator('g[data-kind]')).toHaveCount(13)
  await expect(chart.locator('g[data-baseline=true]')).toHaveCount(1)
  await expect(chart.locator('.recharts-reference-line-line')).toHaveCount(1)
  await expect(chart.locator('g[data-kind=partial]')).toHaveCount(1)
  await expect(chart.locator('g[data-hollow=true]')).toHaveCount(1)
  await expect(chart.locator('g[data-kind=fail][data-hollow=false]')).toHaveCount(1)

  await trend.getByRole('button', { name: 'Show the values (13)' }).click()
  const rows = trend.getByRole('list', { name: /^p95 of every run/ }).getByRole('listitem')
  await expect(rows.first()).toContainText('Run #112')
  await expect(rows.filter({ hasText: 'Run #103' })).toContainText('Other load and number of workers than run #100')
  await rows.filter({ hasText: 'Run #104' }).getByRole('link').click()
  await expect(page).toHaveURL('/runs/104')
})

test('fewer runs are chosen and stay in the address; the baseline stays in the chart', async ({ page }) => {
  await page.goto('/scenarios/1')
  const trend = page.getByRole('region', { name: 'p95 trend' })
  await trend.getByRole('combobox', { name: 'Runs in the chart' }).click()
  await page.getByRole('option', { name: 'Last 10', exact: true }).click()
  await expect(page).toHaveURL('/scenarios/1?last=10')
  await page.reload()
  const chart = trend.getByRole('img', { name: /^p95 in ms of the last 10 runs/ })
  await expect(chart.locator('g[data-kind]')).toHaveCount(10)
  await expect(chart.locator('g[data-baseline=true]')).toHaveCount(0)
  await expect(chart.locator('.recharts-reference-line-line')).toHaveCount(1)
  await expect(trend.getByText('Baseline: run #100, 80 ms')).toBeVisible()
})

test('a point says which run it is', async ({ page }) => {
  await page.goto('/scenarios/1')
  const chart = page.getByRole('img', { name: /^p95 in ms of the last/ })
  await chart.scrollIntoViewIfNeeded()
  const mark = await chart.locator('g[data-kind=partial]').boundingBox()
  await page.mouse.move(mark!.x + mark!.width / 2, mark!.y + mark!.height / 2)
  await expect(chart.getByText('Run #104: 60 ms')).toBeVisible()
  await expect(chart.getByText('Cancelled: partial results')).toBeVisible()
})
