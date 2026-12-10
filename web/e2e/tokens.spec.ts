import { expect, test } from '@playwright/test'
import { fakeApi } from './fakeApi.ts'

// US-24 at every viewport: create a token for CI, see it once and copy it, then revoke it after a confirmation
test('creates an API token, shows it once, then revokes it', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, { signedIn: true, tokens: [{ name: 'old laptop script', status: 'REVOKED' }] })

  await page.goto('/scenarios')
  // On phones the navigation is behind the burger
  const burger = page.getByRole('button', { name: 'Toggle navigation' })
  await expect(page.getByRole('heading', { name: 'Scenarios' })).toBeVisible()
  if (await burger.isVisible()) await burger.click()
  await page.getByRole('navigation', { name: 'Main navigation' }).getByRole('link', { name: 'API tokens' }).click()
  await expect(page.getByRole('heading', { name: 'API tokens' })).toBeVisible()

  await page.getByRole('textbox', { name: /^Name/ }).fill('GitHub Actions: checkout-service')
  await page.getByRole('button', { name: 'Create token' }).click()

  const value = page.getByTestId('new-token')
  await expect(value).toHaveText(/^ltp_[0-9A-Za-z]{43}$/)
  await expect(page.getByText('It is shown only this once', { exact: false })).toBeVisible()
  const card = page.getByRole('listitem', { name: 'GitHub Actions: checkout-service' })
  await expect(card.getByText('ACTIVE', { exact: true })).toBeVisible()
  await expect(card.getByText(/^ltp_E2e00002…$/)).toBeVisible()

  await page.getByRole('button', { name: 'I have copied it' }).click()
  await expect(value).toHaveCount(0)

  await card.getByRole('button', { name: 'Revoke' }).click()
  await card.getByRole('button', { name: 'Revoke token' }).click()
  await expect(card.getByText('REVOKED', { exact: true })).toBeVisible()
  await expect(card.getByRole('button', { name: 'Revoke' })).toHaveCount(0)
})

test('cannot create a token with a blank name', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, { signedIn: true })
  await page.goto('/tokens')

  await expect(page.getByText('No API tokens yet')).toBeVisible()
  await page.getByRole('textbox', { name: /^Name/ }).fill('   ')
  await expect(page.getByRole('button', { name: 'Create token' })).toBeDisabled()
})
