import { test, expect } from '@playwright/test'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { once } from 'node:events'

let server: ChildProcess | undefined
let temporary: string
let base: string
let workspace: string
let log = ''

test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(), 'execvori-browser-'))
  workspace = join(temporary, 'workspace')
  await mkdir(workspace)
  execFileSync('git', ['-C', workspace, 'init'], {stdio:'ignore'})
  const jar = resolve('../../execvori-server/target/execvori-server-0.3.0-SNAPSHOT.jar')
  server = spawn('java', ['-jar', jar, '--server.address=127.0.0.1', '--server.port=0',
    '--execvori.database.path=' + join(temporary, 'browser.db')], { stdio: ['ignore','pipe','pipe'] })
  server.stdout?.on('data', chunk => { log += chunk.toString() })
  server.stderr?.on('data', chunk => { log += chunk.toString() })
  const started = Date.now()
  while (Date.now() - started < 45_000) {
    if (server.exitCode !== null) throw new Error('Server exited: ' + log)
    const port = log.match(/Netty started on port (\d+)/)?.[1]
    if (port) {
      base = 'http://127.0.0.1:' + port
      try {
        const response = await fetch(base + '/actuator/health')
        if (response.ok && (await response.json()).status === 'UP') return
      } catch { /* wait for startup */ }
    }
    await new Promise(resolve => setTimeout(resolve, 150))
  }
  throw new Error('Server not ready: ' + log)
})

test.afterAll(async () => {
  if (server && server.exitCode === null && server.signalCode === null) {
    const done = once(server, 'exit')
    server.kill('SIGTERM')
    const timeout = setTimeout(() => server?.kill('SIGKILL'), 10_000)
    try { await done } finally { clearTimeout(timeout) }
  }
  if (temporary) await rm(temporary, { recursive: true, force: true })
})

test('local browser creates project and session, approves, cancels and replays persisted history', async ({page}) => {
  const pageErrors: string[] = []
  page.on('pageerror', e => pageErrors.push(e.message))
  const response = await page.goto(base)
  expect(response?.ok()).toBeTruthy()
  expect(response?.headers()['content-security-policy']).toContain("frame-ancestors 'none'")
  await expect(page.getByRole('heading',{name:'Execvori EX'})).toBeVisible()
  await page.getByLabel('Language').selectOption('en')
  await page.getByLabel('Theme').selectOption('gray')
  await expect(page.locator('html')).toHaveAttribute('data-theme','gray')
  await page.getByRole('button',{name:'New project',exact:true}).first().click()
  await page.getByLabel('Project name').fill('Browser acceptance')
  await page.getByLabel('Absolute workspace path').fill(workspace)
  await page.getByRole('button',{name:'Create',exact:true}).click()
  await expect(page.locator('.project-head h2')).toHaveText('Browser acceptance')
  await expect(page.locator('.runtimes')).toContainText('claude-code')
  await expect(page.locator('.runtimes')).toContainText('opencode')
  await expect(page.getByRole('heading',{name:'Git worktrees'})).toHaveCount(0)
  await page.getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await page.locator('form.notice input').fill(workspace)
  await page.locator('form.notice').getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await expect(page.getByRole('heading',{name:'Git worktrees'})).toBeVisible()
  await page.getByRole('button',{name:'Inspect',exact:true}).click()
  await expect(page.locator('.worktree-row')).toContainText('Current')
  page.once('dialog', d => d.accept())
  await page.getByRole('button',{name:'Revoke grant',exact:true}).click()
  await expect(page.getByRole('heading',{name:'Git worktrees'})).toHaveCount(0)
  await page.getByRole('button',{name:'New session',exact:true}).first().click()
  await expect(page.locator('.form-stack select')).toHaveValue('stub')
  await page.getByRole('button',{name:'Create',exact:true}).click()
  await expect(page.getByPlaceholder('What should the agent do?')).toBeVisible()
  await page.getByPlaceholder('What should the agent do?').fill('Approval from browser')
  await page.getByLabel('Scenario').selectOption('approval')
  await page.getByRole('button',{name:'Start run',exact:true}).click()
  await expect(page.locator('.approval')).toContainText('PENDING',{timeout:15_000})
  // Reopen the browser while a durable approval is outstanding.
  await page.reload()
  await expect(page.locator('html')).toHaveAttribute('data-theme','gray')
  await page.getByRole('button',{name:/Browser acceptance/}).click()
  await page.getByRole('button',{name:/stub ·/}).click()
  await page.getByRole('button',{name:/Approval from browser/}).click()
  await expect(page.locator('.approval')).toContainText('PENDING')
  page.once('dialog', d => d.accept())
  await page.getByRole('button',{name:'Approve',exact:true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded',{timeout:15_000})
  await expect(page.locator('.event').filter({hasText:'RUN_FINISHED'})).toHaveCount(1)
  await page.getByPlaceholder('What should the agent do?').fill('Cancel from browser')
  await page.getByLabel('Scenario').selectOption('wait')
  await page.getByRole('button',{name:'Start run',exact:true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Running',{timeout:15_000})
  page.once('dialog', d => d.accept())
  await page.getByRole('button',{name:'Cancel run',exact:true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Canceled',{timeout:15_000})
  await expect(page.locator('.event').filter({hasText:'RUN_FINISHED'})).toHaveCount(1)
  await page.getByLabel('Language').selectOption('zh')
  await expect(page.getByRole('heading',{name:'项目',exact:true})).toBeVisible()
  expect(pageErrors).toEqual([])
})
