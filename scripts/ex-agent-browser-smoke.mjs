// Opt-in browser part of ex-agent-service-smoke.py. Uses the actual packaged backend and Rust service.
import { createRequire } from 'node:module';
import { join } from 'node:path';

const require = createRequire(new URL('../apps/web/package.json', import.meta.url));
const { chromium, expect } = require('@playwright/test');
const [base, session, run, evidence] = process.argv.slice(2);
if (!base || !session || !run || !evidence) throw new Error('Expected the private test server, session, run and evidence directory');
const browser = await chromium.launch(process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH
  ? { executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH } : {});
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 }, locale: 'en-US' });
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  page.on('dialog', async dialog => {
    if (dialog.type() !== 'confirm') throw new Error('Unexpected browser dialog');
    await dialog.accept();
  });
  await page.goto(base);
  await page.locator('.sidebar .nav-item').filter({ hasText: 'EX Agent API acceptance' }).click();
  await page.locator('.sidebar .nav-item').filter({ hasText: session.slice(0, 8) }).click();
  await expect(page.getByTestId('composer-agent-kind')).toHaveValue('ex-agent-api');
  await expect(page.getByTestId('composer-model')).toHaveValue('ex-agent-api');
  await page.locator('.run-item').filter({ hasText: 'EX Agent integration success' }).click();
  await expect(page.locator('.chat-user-text')).toHaveText('EX Agent integration success');
  const approval = page.locator('.approval[data-status="PENDING"]');
  await expect(approval).toContainText('office_write_report');
  await expect(approval).toContainText('success.md');
  await expect(approval).toContainText('fingerprint');
  await expect(approval).toContainText('environment_id');
  await page.screenshot({ path: join(evidence, 'ex-agent-approval.png'), fullPage: true });
  await page.getByRole('button', { name: 'Approve', exact: true }).click();
  await expect(page.locator('.chat-workspace')).toHaveAttribute('data-run-state', 'SUCCEEDED', { timeout: 25000 });
  await expect(page.locator('.chat-workspace')).toContainText('The reviewed report is saved.');
  await page.screenshot({ path: join(evidence, 'ex-agent-completed.png'), fullPage: true });
  await page.setViewportSize({ width: 390, height: 844 });
  await page.screenshot({ path: join(evidence, 'ex-agent-mobile.png'), fullPage: true });
  expect(errors).toEqual([]);
  console.log('PASS real packaged browser selects EX Agent, reviews the exact action and observes Rust completion');
} finally {
  await browser.close();
}
