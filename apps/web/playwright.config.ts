import { defineConfig } from '@playwright/test'

export default defineConfig({
  testDir: './tests',
  timeout: 90_000,
  workers: 1,
  reporter: 'list',
  use: { browserName: 'chromium', locale: 'en-US', screenshot: 'only-on-failure', trace: 'retain-on-failure' }
})
