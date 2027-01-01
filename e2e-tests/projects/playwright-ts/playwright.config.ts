import { defineConfig } from '@playwright/test';

// A test project as a user would have it. Its failures are intended. It is started by the end-to-end tests.
export default defineConfig({
  testDir: 'tests',
  retries: 1,
  workers: 2,
  reporter: [
    ['list'],
    ['report-playwright', { meta: { Shop: 'demo' } }],
    ...(process.env.JSON_REPORT ? [['json', { outputFile: process.env.JSON_REPORT }] as const] : []),
  ],
  globalSetup: process.env.BROKEN_SETUP ? './broken-setup.ts' : undefined,
  use: {
    screenshot: 'only-on-failure',
    video: process.env.VIDEO ? 'retain-on-failure' : 'off',
    trace: process.env.VIDEO ? 'retain-on-failure' : 'off',
  },
  projects: [
    { name: 'chromium', use: { browserName: 'chromium' }, testMatch: /cart/ },
    { name: 'webkit', use: { browserName: 'webkit' }, testMatch: /cart/ },
    { name: 'api', testMatch: /api/ },
  ],
});
