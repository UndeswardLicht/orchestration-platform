import { defineConfig, devices } from '@playwright/test'

/** NFR-08: every e2e test runs at 360, 768 and 1280 px. */
const viewports = [
  { name: 'mobile-360', width: 360, height: 740 },
  { name: 'tablet-768', width: 768, height: 1024 },
  { name: 'desktop-1280', width: 1280, height: 800 },
]

/**
 * Adaptive UI: the layout checks of every page (responsive.spec.ts) also run on touch screens turned to
 * landscape, at 200 % browser zoom, in the dark theme and with a doubled system text size.
 */
const layoutVariants = [
  // A phone (19.5:9) and a tablet (4:3) held sideways, with touch input
  { name: 'phone-landscape-844', use: { viewport: { width: 844, height: 390 }, hasTouch: true, isMobile: true } },
  { name: 'tablet-landscape-1024', use: { viewport: { width: 1024, height: 768 }, hasTouch: true, isMobile: true } },
  // Browser zoom 200 % on a 1280 × 800 screen: half the CSS pixels at twice the density
  { name: 'desktop-zoom-200', use: { viewport: { width: 640, height: 400 }, deviceScaleFactor: 2 } },
  // The dark theme, which the app uses when the system is set to dark: contrast is checked again
  { name: 'dark-1280', use: { viewport: { width: 1280, height: 800 }, colorScheme: 'dark' as const } },
  // The browser's default text size doubled (32 px): rem sizes and em breakpoints grow with it
  { name: 'large-text-1280', use: { viewport: { width: 1280, height: 800 } }, metadata: { defaultFontSize: 32 } },
]

export default defineConfig({
  testDir: './e2e',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 1 : 0,
  // CI: annotations on the run page and a blob report per part (--shard); the job test-e2e merges the parts
  // into the HTML report and the JUnit XML of the test summary
  reporter: process.env.CI ? [['github'], ['blob']] : 'list',
  // Eight projects share the machine; a page under that load can need more than the default 5 s
  expect: { timeout: 10_000 },
  use: {
    baseURL: process.env.LTP_WEB_URL ?? 'http://localhost:5173',
    trace: 'on-first-retry',
  },
  projects: [
    ...viewports.map(({ name, width, height }) => ({
      name,
      use: { ...devices['Desktop Chrome'], viewport: { width, height } },
    })),
    ...layoutVariants.map(({ name, use, metadata }) => ({
      name,
      testMatch: 'responsive.spec.ts',
      use: { ...devices['Desktop Chrome'], ...use },
      metadata,
    })),
  ],
  // LTP_E2E_BUILT=1 (CI): serve the built dist/ instead of the dev server: a page loads a few bundles instead
  // of hundreds of modules, and the tests check what is deployed
  webServer: process.env.LTP_WEB_URL
    ? undefined
    : {
        command: process.env.LTP_E2E_BUILT ? 'npm run preview -- --port 5173 --strictPort' : 'npm run dev',
        url: 'http://localhost:5173',
        reuseExistingServer: !process.env.CI,
      },
})
