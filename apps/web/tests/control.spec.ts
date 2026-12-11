import { setPreferences, openProjectTool, showInspector, openSettings } from './support/navigation'
import { serverJar } from './support/server'
import { test, expect } from '@playwright/test'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm, writeFile, access } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { once } from 'node:events'

let server: ChildProcess | undefined
let temporary: string
let base: string
let workspace: string
let managedSource: string
let fixtureEnv: NodeJS.ProcessEnv
let log = ''

test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(), 'execvori-browser-'))
  const gitConfig = join(temporary, 'gitconfig')
  await writeFile(gitConfig, '')
  fixtureEnv = { ...process.env, GIT_CONFIG_NOSYSTEM: '1', GIT_CONFIG_GLOBAL: gitConfig, GIT_CONFIG_COUNT: '0' }
  workspace = join(temporary, 'workspace')
  await mkdir(workspace)
  execFileSync('git', ['-C', workspace, 'init'], {stdio:'ignore',env:fixtureEnv})
  managedSource = join(temporary, 'managed-source')
  await mkdir(managedSource)
  execFileSync('git', ['-C', managedSource, 'init'], {stdio:'ignore',env:fixtureEnv})
  await writeFile(join(managedSource, 'README.md'), '# Browser worktree acceptance\n')
  execFileSync('git', ['-C', managedSource, 'add', 'README.md'], {stdio:'ignore',env:fixtureEnv})
  execFileSync('git', ['-C', managedSource, '-c', 'user.name=Execvori test', '-c', 'user.email=test@example.invalid', 'commit', '-m', 'Seed'], {stdio:'ignore',env:fixtureEnv})
  const jar = serverJar
  server = spawn('java', ['-jar', jar, '--server.address=127.0.0.1', '--server.port=0',
    '--execvori.database.path=' + join(temporary, 'browser.db')], { stdio: ['ignore','pipe','pipe'], env: fixtureEnv })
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
  await expect(page.getByRole('heading',{name:'EX Pilot'})).toBeVisible()
  await setPreferences(page, { language: 'en' })
  await setPreferences(page, { theme: 'gray' })
  await expect(page.locator('html')).toHaveAttribute('data-theme','gray')
  await page.getByRole('button',{name:'New project',exact:true}).first().click()
  await page.getByLabel('Project name').fill('Browser acceptance')
  await page.getByLabel('Absolute workspace path').fill(workspace)
  await page.getByRole('button',{name:'Create',exact:true}).click()
  await expect(page.locator('.conversation-head h2')).toHaveText('Browser acceptance')
  await openSettings(page,'workbench')
  await page.locator('.runtimes > summary').click()
  await expect(page.locator('.runtimes')).toContainText('claude-code')
  await expect(page.locator('.runtimes')).toContainText('opencode')
  await expect(page.locator('.runtimes')).toContainText('native-api')
  await expect(page.getByRole('heading',{name:'Git worktrees'})).toHaveCount(0)
  await openProjectTool(page, 'workspace')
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
  const sessionDialog=page.getByRole('dialog',{name:'New session'})
  await expect(sessionDialog.locator('option[value="stub"]')).toHaveCount(0)
  await sessionDialog.getByLabel('Show developer simulation runtime',{exact:true}).check()
  await sessionDialog.locator('select').selectOption('stub')
  await page.getByRole('button',{name:'Create',exact:true}).click()
  await expect(page.getByPlaceholder('What should the agent do?')).toBeVisible()
  await page.getByPlaceholder('What should the agent do?').fill('Approval from browser')
  await page.getByLabel('Scenario').selectOption('approval')
  await page.getByRole('button',{name:'Start run',exact:true}).click()
  await expect(page.locator('.approval')).toHaveAttribute('data-status','PENDING',{timeout:15_000})
  // Reopen the browser while a durable approval is outstanding.
  await page.reload()
  await expect(page.locator('html')).toHaveAttribute('data-theme','gray')
  await page.getByRole('button',{name:/Browser acceptance/}).click()
  await page.getByRole('button',{name:/stub ·/}).click()
  await page.getByRole('button',{name:/Approval from browser/}).click()
  await expect(page.locator('.approval')).toHaveAttribute('data-status','PENDING')
  page.once('dialog', d => d.accept())
  await page.getByRole('button',{name:'Approve',exact:true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded',{timeout:15_000})
  await showInspector(page, 'activity')
  await expect(page.locator('.event').filter({hasText:'RUN_FINISHED'})).toHaveCount(1)
  await page.getByPlaceholder('What should the agent do?').fill('Cancel from browser')
  await page.getByLabel('Scenario').selectOption('wait')
  await page.getByRole('button',{name:'Start run',exact:true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Running',{timeout:15_000})
  page.once('dialog', d => d.accept())
  await page.getByRole('button',{name:'Cancel run',exact:true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Canceled',{timeout:15_000})
  await expect(page.locator('.run-item.active')).toContainText('Canceled')
  await showInspector(page, 'activity')
  await expect(page.locator('.event').filter({hasText:'RUN_FINISHED'})).toHaveCount(1)
  await page.screenshot({path:test.info().outputPath('console-overview.png'),fullPage:true})
  await setPreferences(page, { language: 'zh' })
  await expect(page.getByRole('heading',{name:'项目',exact:true})).toBeVisible()
  expect(pageErrors).toEqual([])
})

test('managed worktree has its own grant and session, keeps history, and refuses dirty cleanup', async ({page}) => {
  const checkout = join(temporary, 'browser-managed-task')
  await page.goto(base)
  await setPreferences(page, { language: 'en' })
  await page.getByRole('button',{name:'New project',exact:true}).first().click()
  await page.getByLabel('Project name',{exact:true}).fill('Managed source')
  await page.getByLabel('Absolute workspace path').fill(managedSource)
  await page.getByRole('button',{name:'Create',exact:true}).click()
  await openProjectTool(page, 'workspace')
  await page.getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await page.locator('form.notice input').fill(managedSource)
  await page.locator('form.notice').getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await page.getByRole('button',{name:'New worktree',exact:true}).click()
  await page.getByLabel('Worktree project name',{exact:true}).fill('Browser task workspace')
  await page.getByLabel('New branch',{exact:true}).fill('feature/browser-task')
  await page.getByLabel('New workspace path',{exact:true}).fill(checkout)
  await page.getByRole('button',{name:'Create worktree',exact:true}).click()
  await expect(page.locator('.conversation-head h2')).toHaveText('Browser task workspace')
  await expect(page.locator('.conversation-head')).toContainText('Not authorized')
  await expect(page.getByPlaceholder('What should the agent do?')).toBeVisible()
  await openProjectTool(page, 'workspace')
  await page.getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await page.locator('form.notice input').fill(checkout)
  await page.locator('form.notice').getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await openProjectTool(page, 'conversation')
  await page.getByPlaceholder('What should the agent do?').fill('Worktree session history')
  await page.getByRole('button',{name:'Start run',exact:true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded',{timeout:15_000})
  await page.reload()
  await page.getByRole('button',{name:/Browser task workspace/}).click()
  await page.getByRole('button',{name:/stub ·/}).click()
  await page.getByRole('button',{name:/Worktree session history/}).click()
  await showInspector(page, 'activity')
  await expect(page.locator('.event').filter({hasText:'RUN_FINISHED'})).toHaveCount(1)
  await writeFile(join(checkout, 'untracked.txt'), 'Keep this work.\n')
  await page.getByRole('button',{name:/Managed source/}).click()
  await openProjectTool(page, 'workspace')
  await page.getByRole('button',{name:'Inspect',exact:true}).click()
  const managed = page.locator('.managed-worktree').filter({hasText:'feature/browser-task'})
  await expect(managed).toHaveAttribute('data-state','READY')
  await page.screenshot({path:test.info().outputPath('managed-worktrees.png'),fullPage:true})
  await managed.getByRole('button',{name:'Remove worktree',exact:true}).click()
  await page.getByLabel('Type the exact worktree path to remove it').fill(checkout)
  await page.getByRole('button',{name:'Remove clean worktree',exact:true}).click()
  await expect(page.getByRole('alert')).toContainText(/dirty|untracked|clean|uncommitted/i)
  await access(join(checkout, 'untracked.txt'))
  await rm(join(checkout, 'untracked.txt'))
  await page.getByRole('button',{name:'Remove clean worktree',exact:true}).click()
  await expect(managed).toHaveAttribute('data-state','REMOVED')
  await expect(access(checkout)).rejects.toThrow()
  execFileSync('git', ['-C', managedSource, 'show-ref', '--verify', 'refs/heads/feature/browser-task'], {stdio:'ignore',env:fixtureEnv})
  await managed.getByRole('button',{name:'Open session',exact:true}).click()
  await page.getByRole('button',{name:/Worktree session history/}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded')
})
