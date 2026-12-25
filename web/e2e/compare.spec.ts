import { expect, test } from '@playwright/test'
import { fakeApi, SAMPLE_SCENARIO_SCRIPT, type FakeRunInput } from './fakeApi.ts'

/** US-19: two runs compared, from the run history and from the run page, at 360, 768 and 1280 px. */

const run = (scenarioId: number, results: FakeRunInput['results']): FakeRunInput => ({
  scenarioId,
  status: 'COMPLETED',
  profile: { type: 'constant-vus', vus: 40 },
  workers: 2,
  durationSec: 60,
  results,
})

test.beforeEach(async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [
      { name: 'Checkout', scripts: [SAMPLE_SCENARIO_SCRIPT] },
      { name: 'Search', scripts: [SAMPLE_SCENARIO_SCRIPT] },
    ],
    // 100 is the baseline; 101 is slower with more errors and less throughput
    runs: [
      run(1, { p95: 100, p99: 300, errorRate: 0.004, rps: 400 }),
      run(1, { p95: 130, p99: 306, errorRate: 0.008, rps: 360 }),
      run(2, {}),
    ],
    baselines: [100],
  })
})

test('two runs ticked in the history are compared: values and differences in percent per metric', async ({ page }) => {
  await page.goto('/scenarios/1')
  const history = page.getByRole('region', { name: 'Run history' })
  // The newer one first: the older run is the reference all the same
  await history.getByRole('checkbox', { name: 'Compare run #101' }).check()
  await history.getByRole('checkbox', { name: 'Compare run #100' }).check()
  // The bar stays in view while the list scrolls: no way back up on a phone
  const compare = history.getByRole('link', { name: 'Compare', exact: true })
  await history.getByRole('checkbox', { name: 'Compare run #100' }).scrollIntoViewIfNeeded()
  await expect(compare).toBeInViewport()
  await compare.click()

  await expect(page).toHaveURL('/runs/compare?a=100&b=101')
  const differences = page.getByRole('region', { name: 'Differences' })
  await expect(differences).toContainText('Run #101 compared with run #100: 3 of 5 metrics are worse, none is better.')
  const metric = (name: string) =>
    differences.getByRole('row').or(differences.getByRole('listitem')).filter({ hasText: name })
  for (const [name, a, b, difference, change] of [
    ['p95', '100 ms', '130 ms', '+30 ms (+30 %)', 'Worse'],
    ['p99', '300 ms', '306 ms', '+6 ms (+2 %)', 'About the same'],
    ['Error rate', '0.4 %', '0.8 %', '+0.4 pp (+100 %)', 'Worse'],
    ['Requests per second', '400 req/s', '360 req/s', '−40 req/s (−10 %)', 'Worse'],
  ] as const) {
    for (const value of [a, b, difference, change]) await expect(metric(name)).toContainText(value)
  }
  await expect(page.getByRole('img', { name: /^p95 per second in ms of both runs/ })).toBeVisible()

  await page.getByRole('link', { name: 'Swap the runs' }).click()
  await expect(differences).toContainText('Run #100 compared with run #101: 3 of 5 metrics are better, none is worse.')
})

test('a run is compared with the baseline from its page', async ({ page }) => {
  await page.goto('/runs/101')
  await page.getByRole('link', { name: 'Compare with the baseline' }).click()
  await expect(page).toHaveURL('/runs/compare?a=100&b=101')
  await expect(
    page.getByRole('region', { name: 'Compared with: run #100' }).getByText('Baseline', { exact: true }),
  ).toBeVisible()
})

test('runs of two scenarios are refused with the reason', async ({ page }) => {
  await page.goto('/runs/compare?a=100&b=102')
  await expect(page.getByRole('alert')).toContainText("Run 100 is of 'Checkout', run 102 of 'Search'.")
})
