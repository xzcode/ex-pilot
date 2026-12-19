import { expect, type Page } from '@playwright/test'

const projectNames = {
  conversation: /^(Conversation|对话)$/,
  workspace: /^(Workspace|工作区)$/,
  context: /^(Instructions, skills & MCP|仓库指令、技能与 MCP)$/,
  workflows: /^(Agent workflows|多 Agent 工作流)$/,
  engineering: /^(Build & delivery|构建与交付)$/,
  harness: /^(Project memory & context|项目记忆与上下文)$/,
  collaboration: /^(Agent collaboration|Agent 协作)$/
} as const
const settingsNames = {
  appearance: /^(Appearance|外观)$/,
  workbench: /^(Agent workbench|Agent 工作台)$/,
  workers: /^(Remote workers|远程 Worker)$/,
  access: /^(Remote access|远程访问)$/,
  teams: /^(Teams & resources|团队与资源)$/
} as const
type ProjectTool = keyof typeof projectNames
type SettingsPage = keyof typeof settingsNames

export async function showSidebar(page: Page) {
  const sidebar = page.locator('.sidebar')
  const toggle = page.locator('.topbar').getByRole('button', { name: /^(Toggle project sidebar|显示或隐藏项目侧栏)$/ })
  // The console chooses and loads its local/remote entry asynchronously. Wait for
  // the actual control before reading state, or a missing sidebar can be mistaken
  // for a collapsed one and the first click closes the newly mounted desktop pane.
  await expect(toggle).toBeVisible()
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  if (await toggle.getAttribute('aria-expanded') !== 'true') await toggle.click()
  await expect(toggle).toHaveAttribute('aria-expanded', 'true')
  await expect(sidebar).toBeVisible()
}

export async function hideSidebar(page: Page) {
  // Allow the browser's resize event and Vue's resulting layout update to finish.
  // Otherwise an automatic mobile collapse can race a click and reopen the sidebar.
  await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
  const toggle = page.locator('.topbar').getByRole('button', { name: /^(Toggle project sidebar|显示或隐藏项目侧栏)$/ })
  if (await toggle.getAttribute('aria-expanded') === 'true') await toggle.click()
  await expect(page.locator('.sidebar')).not.toBeVisible()
}

export async function openProjectTool(page: Page, tool: ProjectTool) {
  const menu=page.getByTestId('open-project-tools')
  if(await menu.getAttribute('aria-expanded')!=='true')await menu.click()
  await page.getByTestId('project-tools-menu').getByRole('button', { name: projectNames[tool] }).click()
}

export async function openSettings(page: Page, section: SettingsPage = 'appearance') {
  const navigation = page.locator('.settings-navigation')
  if (!await navigation.isVisible()) await page.getByTestId('open-settings').click()
  await navigation.getByRole('button', { name: settingsNames[section] }).click()
}

export async function openAppearance(page: Page) {
  await page.getByTestId('open-appearance').click()
  const dialog = page.getByRole('dialog', { name: /^(Appearance|外观)$/ })
  await expect(dialog).toBeVisible()
  return dialog
}

export async function closeAppearance(page: Page) {
  const dialog = page.getByRole('dialog', { name: /^(Appearance|外观)$/ })
  await dialog.getByRole('button', { name: /^(Close|关闭)$/ }).click()
  await expect(dialog).toHaveCount(0)
}

// Exercise the appearance shortcut without leaving the current project or settings page.
// No Vue state or browser storage is used to bypass the actual preference controls.
export async function setPreferences(page: Page, preferences: { language?: string; theme?: string }) {
  if (!await page.locator('.remote-console').isVisible()) {
    const dialog = await openAppearance(page)
    if (preferences.language) await dialog.getByTestId('language-preference').selectOption(preferences.language)
    if (preferences.theme) await dialog.getByTestId('theme-preference').selectOption(preferences.theme)
    await closeAppearance(page)
  } else {
    // The separate authenticated remote console keeps its inline preference controls.
    if (preferences.language) await page.getByTestId('language-preference').selectOption(preferences.language)
    if (preferences.theme) await page.getByTestId('theme-preference').selectOption(preferences.theme)
  }
}

export async function showInspector(page: Page, tab: 'overview' | 'activity' | 'artifacts' = 'overview') {
  // Keep project navigation closed before operating the mobile execution overlay.
  if ((page.viewportSize()?.width ?? 1280) <= 760) await hideSidebar(page)
  const inspector = page.locator('.execution-inspector')
  if (!await inspector.isVisible()) {
    await page.locator('.conversation-head').getByRole('button', { name: /^(Toggle execution details|显示或隐藏执行详情)$/ }).click()
  }
  const names = { overview: /^(Overview|概览)$/, activity: /^(Activity log|执行日志)$/, artifacts: /^(Output files|输出文件)\s*\d*$/ }
  await inspector.locator('.inspector-tabs').getByRole('button', { name: names[tab] }).click()
  await expect(inspector).toBeVisible()
}

export async function showRuntimeDetails(page: Page) {
  const details = page.locator('.composer-runtime-details')
  if (await details.getAttribute('open') === null) await details.locator(':scope > summary').click()
}
