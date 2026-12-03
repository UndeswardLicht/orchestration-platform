import { expect, test } from '@playwright/test'
import { fakeApi, type FakeAuditEntry } from './fakeApi.ts'

const ENTRIES: FakeAuditEntry[] = [
  {
    id: 3,
    at: '2026-12-03T10:15:30Z',
    action: 'run.refused',
    actorKind: 'USER',
    actor: 'dana',
    ip: '203.0.113.7',
    details: { reason: 'max_rps', requested: 2000, limit: 1000 },
  },
  {
    id: 2,
    at: '2026-12-03T10:14:00Z',
    action: 'limits.changed',
    actorKind: 'USER',
    actor: 'admin',
    ip: '203.0.113.1',
    details: { maxRps: '1000->500' },
  },
  {
    id: 1,
    at: '2026-12-03T10:13:00Z',
    action: 'run.started',
    actorKind: 'USER',
    actor: 'dana',
    ip: '203.0.113.7',
    details: { run: 101, host: 'demo-target' },
  },
]

// NFR-06 at every viewport: an admin finds who was refused a run, by action and by login
test('an admin filters the audit log by action and by login', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, { signedIn: true, audit: ENTRIES })

  await page.goto('/audit')
  await expect(page.getByText('3 entries')).toBeVisible()

  await page.getByRole('combobox', { name: 'Action' }).click()
  await page.getByRole('option', { name: 'Run refused' }).click()
  await expect(page.getByText('1 entry')).toBeVisible()
  await expect(page.getByText('max_rps')).toBeVisible()
  await expect(page).toHaveURL(/\?action=run\.refused$/)

  await page.getByRole('button', { name: 'Clear filters' }).click()
  await expect(page.getByText('3 entries')).toBeVisible()

  await page.getByRole('button', { name: 'dana' }).first().click()
  await expect(page.getByText('2 entries')).toBeVisible()
  await expect(page).toHaveURL(/\?actor=dana$/)
  await expect(page.getByRole('link', { name: '#101' })).toHaveAttribute('href', '/runs/101')
})
