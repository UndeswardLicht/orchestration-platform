import { expect, test } from '@playwright/test'
import { fakeApi, SAMPLE_SCENARIO_SCRIPT } from './fakeApi.ts'

const vus = { type: 'constant-vus', vus: 40 } as const

// US-13 acceptance criterion at every viewport: a run that ended is compared with its scenario's baseline, and
// each rule shows the baseline value, the actual value and the status
test('shows the verdict of a run with each rule: baseline value, actual value and status', async ({
  page,
  baseURL,
}) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    runs: [
      { scenarioId: 1, status: 'COMPLETED', profile: vus, workers: 2, durationSec: 60 },
      // p95 about 16 % above the baseline's 77.4 ms: beyond the default 10 %
      { scenarioId: 1, status: 'COMPLETED', profile: vus, workers: 2, durationSec: 60, results: { p95: 90 } },
    ],
    // Run 100 is the baseline; with it the scenario got the two default rules (D-1)
    baselines: [100],
  })

  await page.goto('/runs/101')
  await expect(page.getByText('Verdict: Fail')).toBeVisible()
  const panel = page.getByRole('region', { name: 'Verdict' })
  await expect(panel).toContainText(
    'At least one threshold rule was broken compared with the baseline: 1 of 2 rules was broken.',
  )
  await expect(panel.getByRole('link', { name: 'run #100' })).toBeVisible()
  // A table from md up, cards below (US-25): the same words either way
  const p95 = panel.getByRole('row').or(panel.getByRole('listitem')).filter({ hasText: 'p95 ≤ baseline + 10 %' })
  await expect(p95).toContainText('77.4 ms')
  await expect(p95).toContainText('90 ms')
  await expect(p95).toContainText('Broken')
  const errors = panel
    .getByRole('row')
    .or(panel.getByRole('listitem'))
    .filter({ hasText: 'error rate ≤ baseline + 1 pp' })
  await expect(errors).toContainText('0.2 %')
  await expect(errors).toContainText('Kept')
  // KPI-4
  await expect(panel).toContainText('0.8 s after the last worker report')

  await page.goto('/runs')
  // Only the rows: the verdict filter offers the same words
  const runs = page.getByRole('table', { name: 'Runs' }).or(page.getByRole('list', { name: 'Runs' }))
  await expect(runs.getByText(/^(Verdict: )?Fail$/)).toBeVisible()
  // The baseline run itself had none to be compared with (HE-20)
  await expect(runs.getByText(/^(Verdict: )?Not compared$/)).toBeVisible()
})

// US-14 acceptance criterion: a rule with confirmation on 2 runs; the first violating run is WARN, and only the
// second consecutive violation gives FAIL. A cancelled run in between is skipped.
test('warns on the first run that breaks a rule asking for 2 runs in a row, and fails on the second', async ({
  page,
  baseURL,
}) => {
  const slower = {
    scenarioId: 1,
    status: 'COMPLETED',
    profile: vus,
    workers: 2,
    durationSec: 60,
    results: { p95: 90 },
  } as const
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    runs: [
      { scenarioId: 1, status: 'COMPLETED', profile: vus, workers: 2, durationSec: 60 },
      slower,
      { scenarioId: 1, status: 'CANCELLED', profile: vus, workers: 2, durationSec: 60, cancelledBy: 'admin' },
      slower,
    ],
    baselines: [100],
    rules: [{ scenarioId: 1, metric: 'P95', operator: 'LTE', toleranceType: 'PERCENT', tolerance: 10, confirmRuns: 2 }],
  })

  await page.goto('/runs/101')
  await expect(page.getByText('Verdict: Warn')).toBeVisible()
  const first = page.getByRole('region', { name: 'Verdict' })
  await expect(first).toContainText(
    'A threshold rule was broken, but not on enough runs in a row yet to fail: The rule was broken.',
  )
  await expect(first).toContainText('Broken on 1 of 2 runs in a row: fails if the next run breaks it too')

  await page.goto('/runs/103')
  await expect(page.getByText('Verdict: Fail')).toBeVisible()
  await expect(page.getByRole('region', { name: 'Verdict' })).toContainText('Broken on 2 of 2 runs in a row')

  await page.goto('/runs')
  const runs = page.getByRole('table', { name: 'Runs' }).or(page.getByRole('list', { name: 'Runs' }))
  await expect(runs.getByText(/^(Verdict: )?Warn$/)).toBeVisible()
  await expect(runs.getByText(/^(Verdict: )?Fail$/)).toBeVisible()
})

// A run without a baseline says how to get one; a run that did not complete is ERROR
test('says why a run was not compared', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: [SAMPLE_SCENARIO_SCRIPT] }],
    runs: [
      { scenarioId: 1, status: 'COMPLETED', profile: vus, workers: 2, durationSec: 60 },
      { scenarioId: 1, status: 'CANCELLED', profile: vus, workers: 2, durationSec: 60, cancelledBy: 'admin' },
    ],
  })

  await page.goto('/runs/101')
  await expect(page.getByText('Verdict: Error')).toBeVisible()
  await expect(page.getByRole('region', { name: 'Verdict' })).toContainText(
    'The run was CANCELLED, so it is not compared with the baseline.',
  )

  await page.goto('/runs/100')
  await expect(page.getByText('Verdict: No baseline')).toBeVisible()
  const panel = page.getByRole('region', { name: 'Verdict' })
  await expect(panel).toContainText('The scenario has no baseline yet, so there is nothing to compare with.')
  await expect(panel).toContainText('chooses Set as baseline (this run can be the one)')
  await panel.getByRole('link', { name: 'threshold rules' }).click()
  await expect(page.getByRole('heading', { name: 'Checkout API' })).toBeVisible()
})
