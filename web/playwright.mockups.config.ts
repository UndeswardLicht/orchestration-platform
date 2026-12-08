import { defineConfig, devices } from '@playwright/test'

/** `npm run mockups`: builds adaptive-ui/mockups/ltp-adaptive-ui-mockups.pdf from the running dev server. */
export default defineConfig({
  testDir: './mockups',
  testMatch: 'mockups.gen.ts',
  reporter: 'list',
  use: { ...devices['Desktop Chrome'], baseURL: process.env.LTP_WEB_URL ?? 'http://localhost:5173' },
  webServer: process.env.LTP_WEB_URL
    ? undefined
    : { command: 'npm run dev', url: 'http://localhost:5173', reuseExistingServer: true },
})
