import { expect, test } from '@playwright/test'
import { fakeApi, SAMPLE_SCENARIO_SCRIPT } from './fakeApi.ts'

const SCRIPTS = [SAMPLE_SCENARIO_SCRIPT, SAMPLE_SCENARIO_SCRIPT.replace("'/'", "'/cart'")]
const vus = { type: 'constant-vus', vus: 40 } as const

// US-11 acceptance criterion at every viewport: a COMPLETED run becomes the only active baseline of its
// scenario after a confirmation, and the previous baseline stays in the history
test('sets a completed run as the baseline and keeps the previous one in the history', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: SCRIPTS }],
    runs: [
      { scenarioId: 1, status: 'COMPLETED', profile: vus, workers: 2, durationSec: 60, version: 1 },
      { scenarioId: 1, status: 'COMPLETED', profile: vus, workers: 2, durationSec: 60 },
    ],
    baselines: [100],
  })

  await page.goto('/runs/101')
  await expect(page.getByRole('heading', { name: 'Run #101' })).toBeVisible()
  await expect(page.getByText(/^Baseline: run #100 \(version 1, p95 77\.4 ms\)/)).toBeVisible()
  // The baseline belongs to the scenario: a run of another version is warned about
  await expect(page.getByText('The baseline ran another version of the script')).toBeVisible()
  // RT-5: the baseline's p95 as a dashed line in the response-time chart
  const perSecond = page.getByRole('region', { name: 'Second by second' })
  await expect(perSecond.getByRole('img', { name: /dashed line: the baseline's p95, 77\.4 ms/ })).toBeVisible()
  await expect(perSecond.locator('.recharts-reference-line')).toHaveCount(1)

  await page.getByRole('button', { name: 'Set as baseline' }).click()
  const dialog = page.getByRole('dialog', { name: 'Make run #101 the baseline?' })
  await expect(dialog).toContainText(
    "It replaces the current baseline, run #100 (version 1), which stays in the scenario's history.",
  )
  await dialog.getByRole('button', { name: 'Set as baseline' }).click()

  await expect(dialog).toBeHidden()
  await expect(page.getByText('Baseline', { exact: true })).toBeVisible()
  await expect(page.getByText(/^This run is the scenario's baseline \(set by admin on /)).toBeVisible()
  await expect(page.getByRole('button', { name: 'Set as baseline' })).toBeHidden()
  // Its own p95 is no reference for itself
  await expect(perSecond.locator('.recharts-reference-line')).toHaveCount(0)

  await page.goto('/scenarios/1')
  const history = page.getByRole('list', { name: 'Baselines, newest first' }).getByRole('listitem')
  await expect(history).toHaveCount(2)
  await expect(history.nth(0)).toContainText('Run #101')
  await expect(history.nth(0)).toContainText('Active')
  await expect(history.nth(1)).toContainText('Run #100')
  await expect(history.nth(1)).toContainText('Replaced')

  await page.goto('/runs')
  const flagged = page.getByText('Baseline', { exact: true })
  await expect(flagged).toHaveCount(1)
})

// RT-1, RT-5: a running run's page gets a baseline set elsewhere through its live stream, without reloading
test('shows a new baseline on a running run live', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: SCRIPTS }],
    runs: [
      { scenarioId: 1, status: 'COMPLETED', profile: vus, workers: 2, durationSec: 60 },
      { scenarioId: 1, status: 'RUNNING', profile: vus, workers: 2, durationSec: 600 },
    ],
  })

  await page.goto('/runs/101')
  await expect(page.getByText('The scenario has no baseline yet.')).toBeVisible()
  // As another user would, in another tab
  await page.evaluate(() => fetch('/api/v1/runs/100/baseline', { method: 'POST' }))
  await expect(page.getByText(/^Baseline: run #100 \(version 2, p95 77\.4 ms\)/)).toBeVisible({ timeout: 10_000 })
  await expect(page.getByRole('region', { name: 'Second by second' }).locator('.recharts-reference-line')).toHaveCount(
    1,
  )
  // A running run cannot be the baseline
  await expect(page.getByRole('button', { name: 'Set as baseline' })).toBeHidden()
})

// Only COMPLETED runs with complete results are offered; a cancelled run's results are partial
test('offers no baseline for a cancelled run', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, {
    signedIn: true,
    scenarios: [{ name: 'Checkout API', scripts: SCRIPTS }],
    runs: [{ scenarioId: 1, status: 'CANCELLED', profile: vus, workers: 2, durationSec: 60, cancelledBy: 'admin' }],
  })

  await page.goto('/runs/100')
  await expect(page.getByText('Partial: the run did not complete')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Set as baseline' })).toHaveCount(0)
})
