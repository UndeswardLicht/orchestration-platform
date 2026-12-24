import { expect, test } from '@playwright/test'
import { fakeApi, SAMPLE_SCENARIO_SCRIPT, type FakeRunInput } from './fakeApi.ts'

/** US-18: a scenario's run history with filters, at 360, 768 and 1280 px. */

const run = (scenarioId: number, hour: number, p95: number): FakeRunInput => ({
  scenarioId,
  status: 'COMPLETED',
  profile: { type: 'constant-vus', vus: 40 },
  workers: 2,
  durationSec: 120,
  createdAt: new Date(Date.UTC(2026, 10, 20, hour)).toISOString(),
  results: { p95 },
})

// Run 100 is the baseline (p95 77 ms); then 23 runs, every fifth much slower: 105, 110, 115 and 120 FAIL. Run 124 is
// a slow run of the other scenario.
const RUNS = [
  run(1, 0, 77),
  ...Array.from({ length: 23 }, (_, i) => run(1, i + 1, (i + 1) % 5 === 0 ? 130 : 78)),
  run(2, 30, 130),
]

test('a scenario with more than 20 runs, filtered by verdict FAIL, lists only its failed runs, newest first', async ({
  page,
  baseURL,
}) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [
      { name: 'Checkout', scripts: [SAMPLE_SCENARIO_SCRIPT] },
      { name: 'Search', scripts: [SAMPLE_SCENARIO_SCRIPT] },
    ],
    runs: RUNS,
    baselines: [100],
  })
  await page.goto('/scenarios/1')
  const history = page.getByRole('region', { name: 'Run history' })
  const links = history.getByRole('link', { name: /^Run #/ })
  await expect(history.getByText('24 runs')).toBeVisible()
  await expect(links).toHaveCount(20)

  // The second page, then a filter: it starts on page 1 again
  await history.getByRole('button', { name: '2', exact: true }).click()
  await expect(links).toHaveCount(4)
  await history.getByRole('combobox', { name: 'Verdict' }).click()
  await page.getByRole('option', { name: 'Fail', exact: true }).click()

  await expect(links).toHaveText(['Run #120', 'Run #115', 'Run #110', 'Run #105'])
  await expect(page).toHaveURL('/scenarios/1?verdict=FAIL')

  // The address holds the filters: a reload shows the same list
  await page.reload()
  await expect(links).toHaveText(['Run #120', 'Run #115', 'Run #110', 'Run #105'])

  await history.getByLabel('To', { exact: true }).fill('2026-11-19')
  await expect(history.getByText('No runs match these filters')).toBeVisible()
  await history.getByRole('button', { name: 'Clear filters' }).click()
  await expect(history.getByText('24 runs')).toBeVisible()
})
