import AxeBuilder from '@axe-core/playwright'
import { expect, test } from '@playwright/test'
import { fakeApi } from './fakeApi.ts'

const REFERENCE = '4f6c1b2e-0d1a-4c9e-9a51-2f0e3c7d8b61'

// FE review, global error handling: a 500 shows a toast with the reference to report, the page keeps its
// own message and the navigation, the error goes to the console, and the toast passes the axe check
test('a server error shows a toast with its correlation ID and is logged', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, { signedIn: true })
  // Routes added later win over the fake API's
  await page.route('**/api/v1/workers', (route) =>
    route.fulfill({
      status: 500,
      contentType: 'application/problem+json',
      json: {
        type: 'about:blank',
        status: 500,
        detail: 'Something went wrong on the server.',
        correlationId: REFERENCE,
      },
    }),
  )
  const logged: string[] = []
  page.on('console', (message) => {
    if (message.type() === 'error') logged.push(message.text())
  })

  await page.goto('/workers')

  const toast = page.getByRole('alert').filter({ hasText: 'Server error' })
  await expect(toast).toBeVisible()
  await expect(toast).toContainText(`report this reference: ${REFERENCE}`)
  await expect(page.getByText('Could not load the workers')).toBeVisible()
  expect(logged.some((line) => line.includes('[ltp] API call failed'))).toBe(true)

  const results = await new AxeBuilder({ page }).withTags(['wcag2a', 'wcag2aa']).analyze()
  expect(results.violations).toEqual([])
})

test('a refused call says that the role does not allow it', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, { signedIn: true })
  await page.route('**/api/v1/workers', (route) =>
    route.fulfill({
      status: 403,
      contentType: 'application/problem+json',
      json: { type: 'about:blank', status: 403, detail: 'Access Denied' },
    }),
  )

  await page.goto('/workers')

  await expect(page.getByRole('alert').filter({ hasText: 'Not allowed' })).toContainText(
    'Your role does not allow this.',
  )
})

test('an unknown address shows "not found" inside the app', async ({ page, baseURL }) => {
  await fakeApi(page, baseURL!, { signedIn: true })

  await page.goto('/no/such/page')

  await expect(page.getByRole('heading', { name: 'Page not found' })).toBeVisible()
  await expect(page.getByRole('navigation', { name: 'Main navigation' })).toBeAttached()
})
