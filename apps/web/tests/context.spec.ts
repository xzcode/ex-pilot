import { setPreferences, openProjectTool } from './support/navigation'
import { serverJar } from './support/server'
import { test, expect } from '@playwright/test'
import { spawn, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm, writeFile, access } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { once } from 'node:events'
import { createHash } from 'node:crypto'

// Inspect real local sources while execution is disabled. An MCP process would leave a marker.
let server: ChildProcess | undefined
let temporary: string, workspace: string, marker: string, base: string
let log = ''

test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(), 'execvori-context-browser-'))
  workspace = join(temporary, 'workspace')
  marker = join(temporary, 'mcp-started')
  await mkdir(join(workspace, 'src'), {recursive: true})
  await mkdir(join(workspace, '.execvori', 'skills', 'review'), {recursive: true})
  await writeFile(join(workspace, 'AGENTS.md'), 'Root fixture guidance: review the requested change.\n')
  await writeFile(join(workspace, 'src', 'AGENTS.md'), 'Scoped fixture guidance: preserve existing names.\n')
  const skill = '---\nname: review\ndescription: Review this synthetic fixture\nmetadata:\n  version: "1.2.3"\n---\nCompare the requested change with its tests.\n'
  await writeFile(join(workspace, '.execvori', 'skills', 'review', 'SKILL.md'), skill)
  const digest = createHash('sha256').update(skill).digest('hex')
  const command = join(temporary, 'must-not-start.cjs')
  await writeFile(command, 'require("node:fs").writeFileSync(process.argv[2], "started")\n')
  const jar = serverJar
  server = spawn('java', ['-jar', jar, '--server.address=127.0.0.1', '--server.port=0',
    '--execvori.database.path=' + join(temporary, 'context.db'),
    '--execvori.native-api.context.repository-instructions=true',
    '--execvori.native-api.context.skills.review.version=1.2.3',
    '--execvori.native-api.context.skills.review.sha256=' + digest,
    '--execvori.native-api.mcp.servers.local.argv[0]=' + process.execPath,
    '--execvori.native-api.mcp.servers.local.argv[1]=' + command,
    '--execvori.native-api.mcp.servers.local.argv[2]=' + marker,
    '--execvori.native-api.mcp.servers.local.allowed-tools[0]=read_note',
    '--execvori.native-api.mcp.servers.local.environment[0]=EX_M6_BROWSER_FIXTURE'],
  {stdio: ['ignore', 'pipe', 'pipe'], env: {...process.env, EX_M6_BROWSER_FIXTURE: 'VALUE_MUST_NOT_APPEAR'}})
  server.stdout?.on('data', chunk => { log += chunk.toString() })
  server.stderr?.on('data', chunk => { log += chunk.toString() })
  const started = Date.now()
  while (Date.now() - started < 45_000) {
    if (server.exitCode !== null) throw new Error('Context server exited: ' + log)
    const port = log.match(/Netty started on port (\d+)/)?.[1]
    if (port) {
      base = 'http://127.0.0.1:' + port
      try {
        const response = await fetch(base + '/actuator/health')
        if (response.ok && (await response.json()).status === 'UP') return
      } catch { /* wait for owned server startup */ }
    }
    await new Promise(resolve => setTimeout(resolve, 150))
  }
  throw new Error('Context server was not ready: ' + log)
})

test.afterAll(async () => {
  if (server && server.exitCode === null && server.signalCode === null) {
    const done = once(server, 'exit')
    server.kill('SIGTERM')
    const timeout = setTimeout(() => server?.kill('SIGKILL'), 10_000)
    try { await done } finally { clearTimeout(timeout) }
  }
  if (temporary) await rm(temporary, {recursive: true, force: true})
})

test('authorized context preview displays pinned sources without starting MCP and clears on revocation', async ({page}, testInfo) => {
  const pageErrors: string[] = []
  const requests: string[] = []
  page.on('pageerror', error => pageErrors.push(error.message))
  page.on('request', request => { if (request.url().includes('/runtime-context')) requests.push(request.method()) })
  await page.goto(base)
  await setPreferences(page, { language: 'en' })
  await page.getByRole('button', {name: 'New project', exact: true}).first().click()
  await page.getByLabel('Project name').fill('M6 source inspection')
  await page.getByLabel('Absolute workspace path').fill(workspace)
  await page.getByRole('button', {name: 'Create', exact: true}).click()
  await expect(page.locator('.context-panel')).toHaveCount(0)
  expect(requests).toEqual([])
  await openProjectTool(page, 'workspace')
  await page.getByRole('button', {name: 'Authorize workspace', exact: true}).click()
  await page.locator('form.notice input').fill(workspace)
  await page.locator('form.notice').getByRole('button', {name: 'Authorize workspace', exact: true}).click()
  await openProjectTool(page, 'context')
  const panel = page.locator('.context-panel')
  await expect(panel).toBeVisible()
  expect(requests).toEqual([])
  await page.getByRole('button', {name: 'Inspect context', exact: true}).click()
  await expect(panel.locator('.context-snapshot code')).toHaveText(/^[a-f0-9]{64}$/)
  await expect(panel).toContainText('src/AGENTS.md')
  await expect(panel).toContainText('review · 1.2.3')
  await expect(panel).toContainText('read_note')
  await expect(panel).toContainText('EX_M6_BROWSER_FIXTURE')
  await expect(panel).not.toContainText('VALUE_MUST_NOT_APPEAR')
  await expect(panel).not.toContainText('Scoped fixture guidance')
  await expect(panel).not.toContainText('must-not-start.cjs')
  await expect(panel).toContainText('actual discovery occurs during execution')
  const digest = await panel.locator('.context-snapshot code').textContent()
  await expect(access(marker)).rejects.toThrow()
  await writeFile(join(workspace, 'src', 'AGENTS.md'), 'Scoped fixture guidance changed for the refresh check.\n')
  await page.getByRole('button', {name: 'Inspect context', exact: true}).click()
  await expect(panel.locator('.context-snapshot code')).not.toHaveText(digest!)
  await expect(panel.locator('.context-snapshot code')).toHaveText(/^[a-f0-9]{64}$/)
  expect(requests).toEqual(['GET', 'GET'])
  await setPreferences(page, { language: 'zh' })
  await expect(panel).toContainText('仓库指令、技能与 MCP')
  await expect(panel).toContainText('用户明确提出的任务')
  await page.screenshot({path: testInfo.outputPath('m6-context-preview-zh.png'), fullPage: true})
  await openProjectTool(page, 'workspace')
  page.once('dialog', dialog => dialog.accept())
  await page.getByRole('button', {name: '撤销授权', exact: true}).click()
  await expect(panel).toHaveCount(0)
  await expect(access(marker)).rejects.toThrow()
  expect(pageErrors).toEqual([])
})
