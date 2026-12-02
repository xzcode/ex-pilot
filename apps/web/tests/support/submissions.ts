import { expect, type Page } from '@playwright/test'

/** Let the real browser and origin gate reject one stale capability, without replaying a request. */
export async function rejectNextSubmissionCapability(page: Page, url: string, check: () => Promise<void>) {
  await page.route(url, route => route.continue({
    headers: { ...route.request().headers(), 'x-execvori-token': 'expired-submission-fixture-capability' }
  }), { times: 1 })
  const response = page.waitForResponse(value => value.url() === url && value.request().method() === 'POST')
  await check()
  expect((await response).status()).toBe(403)
}
