import { setPreferences, openProjectTool } from './support/navigation'
import { serverJar } from './support/server'
import { rejectNextSubmissionCapability } from './support/submissions'
import { test, expect } from '@playwright/test'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { once } from 'node:events'
import type { ManagedWorktree, Project, Workflow } from '../src/api'

let server: ChildProcess | undefined
let temporary: string, base: string, fixtureEnv: NodeJS.ProcessEnv
let log = ''

async function api<T>(path: string, body?: unknown): Promise<T> {
  const response = await fetch(base + '/api/v1' + path, body === undefined ? undefined : {
    method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)
  })
  if (!response.ok) throw new Error(response.status + ' ' + await response.text())
  return response.json()
}
async function fixture(name: string, authorizeFirst = true) {
  const root = join(temporary, name)
  await mkdir(root)
  execFileSync('git', ['-C', root, 'init'], {stdio:'ignore',env:fixtureEnv})
  await writeFile(join(root, 'shared.txt'), 'Shared baseline.\n')
  execFileSync('git', ['-C', root, 'add', 'shared.txt'], {stdio:'ignore',env:fixtureEnv})
  execFileSync('git', ['-C', root, '-c', 'user.name=Execvori workflow test', '-c', 'user.email=test@example.invalid', 'commit', '-m', 'Seed'], {stdio:'ignore',env:fixtureEnv})
  const project = await api<Project>('/projects', {name,workspace:root})
  await api('/projects/' + project.id + '/execution-authorization', {workspace:root,authorized:true})
  const worktrees: ManagedWorktree[] = []
  for (let index = 0; index < 3; index++) {
    const workspace = join(temporary, name + '-agent-' + index)
    const worktree = await api<ManagedWorktree>('/projects/' + project.id + '/managed-worktrees', {
      name:name + ' agent ' + index, workspace, branch:name + '/agent-' + index, baseRef:'HEAD', runtimeId:'stub'
    })
    if (index !== 0 || authorizeFirst) await api('/projects/' + worktree.projectId + '/execution-authorization', {workspace,authorized:true})
    worktrees.push(worktree)
  }
  return {project,worktrees}
}

test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(), 'execvori-workflow-browser-'))
  const gitConfig = join(temporary, 'gitconfig')
  await writeFile(gitConfig, '')
  fixtureEnv = {...process.env, GIT_CONFIG_NOSYSTEM:'1', GIT_CONFIG_GLOBAL:gitConfig, GIT_CONFIG_COUNT:'0'}
  const jar = serverJar
  server = spawn('java', ['-jar', jar, '--server.address=127.0.0.1', '--server.port=0',
    '--execvori.database.path=' + join(temporary, 'workflows.db'), '--execvori.execution.max-concurrency=4'],
  {stdio:['ignore','pipe','pipe'],env:fixtureEnv})
  server.stdout?.on('data', chunk => { log += chunk.toString() })
  server.stderr?.on('data', chunk => { log += chunk.toString() })
  const started = Date.now()
  while (Date.now() - started < 45_000) {
    if (server.exitCode !== null) throw new Error('Workflow server exited: ' + log)
    const port = log.match(/Netty started on port (\d+)/)?.[1]
    if (port) {
      base = 'http://127.0.0.1:' + port
      try { const response = await fetch(base + '/actuator/health'); if (response.ok && (await response.json()).status === 'UP') return }
      catch { /* Wait for this test's own server. */ }
    }
    await new Promise(resolve => setTimeout(resolve, 150))
  }
  throw new Error('Workflow server was not ready: ' + log)
})

test.afterAll(async () => {
  if (server && server.exitCode === null && server.signalCode === null) {
    const done = once(server, 'exit')
    server.kill('SIGTERM')
    const timeout = setTimeout(() => server?.kill('SIGKILL'), 10_000)
    try { await done } finally { clearTimeout(timeout) }
  }
  if (temporary) await rm(temporary, {recursive:true,force:true})
})

test('graph form, durable submission, dependency approval and captured overlap history use the real service', async ({page}) => {
  const {project,worktrees} = await fixture('browser-team', false)
  const pageErrors: string[] = []
  page.on('pageerror', error => pageErrors.push(error.message))
  await page.goto(base)
  await setPreferences(page, { language: 'en' })
  await setPreferences(page, { theme: 'gray' })
  await page.locator('.sidebar .nav-item').filter({hasText:project.name}).first().click()
  await openProjectTool(page, 'workflows')
  const panel = page.locator('.workflow-panel')
  await panel.getByRole('button', {name:'New workflow',exact:true}).click()
  await panel.getByLabel('Workflow name', {exact:true}).fill('Three agent delivery')
  await panel.getByLabel('Maximum parallel agents', {exact:true}).fill('2')
  const drafts = panel.locator('.workflow-draft-node')
  await expect(drafts).toHaveCount(2)
  await drafts.nth(0).getByLabel('Task key',{exact:true}).fill('build')
  await drafts.nth(0).getByLabel('Worktree and session',{exact:true}).selectOption(worktrees[0].sessionId)
  await drafts.nth(0).getByLabel('Task instructions',{exact:true}).fill('Synthetic build task requiring approval')
  await drafts.nth(1).getByLabel('Task key',{exact:true}).fill('docs')
  await drafts.nth(1).getByLabel('Worktree and session',{exact:true}).selectOption(worktrees[1].sessionId)
  await drafts.nth(1).getByLabel('Task instructions',{exact:true}).fill('Synthetic documentation task')
  await panel.getByRole('button', {name:'Add agent task',exact:true}).click()
  await drafts.nth(2).getByLabel('Task key',{exact:true}).fill('verify')
  await drafts.nth(2).getByLabel('Worktree and session',{exact:true}).selectOption(worktrees[2].sessionId)
  await drafts.nth(2).getByLabel('Task instructions',{exact:true}).fill('Synthetic dependency task; not independent verification')
  await drafts.nth(2).getByLabel('build',{exact:true}).check()
  await drafts.nth(2).getByLabel('docs',{exact:true}).check()
  await expect(panel.getByRole('button',{name:'Create and run',exact:true})).toBeDisabled()
  await drafts.nth(0).getByRole('button',{name:'Open workspace to authorize',exact:true}).click()
  await expect(page.locator('.conversation-head')).toContainText('Not authorized')
  await openProjectTool(page, 'workspace')
  await page.getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await page.locator('form.notice input').fill(worktrees[0].workspace)
  await page.locator('form.notice').getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await page.getByRole('button',{name:'Back to workflow',exact:true}).click()
  await expect(panel.getByLabel('Workflow name',{exact:true})).toHaveValue('Three agent delivery')
  await expect(drafts.nth(0).getByLabel('Task instructions',{exact:true})).toHaveValue('Synthetic build task requiring approval')
  await drafts.nth(0).getByLabel('Scenario',{exact:true}).selectOption('approval')
  await drafts.nth(0).getByLabel('verify',{exact:true}).check()
  await expect(panel).toContainText('Dependencies must not form a cycle')
  await expect(panel.getByRole('button',{name:'Create and run',exact:true})).toBeDisabled()
  await drafts.nth(0).getByLabel('verify',{exact:true}).uncheck()
  await expect(panel.getByRole('button',{name:'Create and run',exact:true})).toBeEnabled()

  // Preserve the real browser's Fetch Metadata and discard only the accepted application response.
  // A Playwright API-request replay is a different transport and must not bypass the origin gate.
  const submissions: {key: string | undefined; body: string | null}[] = []
  page.on('request', request => {
    if (request.method() === 'POST' && request.url().endsWith('/api/v1/workflows')) {
      submissions.push({key:request.headers()['idempotency-key'], body:request.postData()})
    }
  })
  await page.evaluate(() => {
    const send = window.fetch.bind(window)
    const fixture = window as Window & {acceptedWorkflowId?: string}
    let discarded = false
    window.fetch = async (...arguments_) => {
      const response = await send(...arguments_)
      const input = arguments_[0], url = input instanceof Request ? input.url : String(input)
      if (!discarded && url.endsWith('/workflows') && response.ok && arguments_[1]?.method === 'POST') {
        discarded = true
        fixture.acceptedWorkflowId = (await response.clone().json()).id
        throw new TypeError('Synthetic response loss after durable workflow creation')
      }
      return response
    }
  })
  await panel.getByRole('button',{name:'Create and run',exact:true}).click()
  await expect(panel.locator('.workflow-pending')).toContainText('Workflow submission unconfirmed')
  const createdId = await page.evaluate(() => (window as Window & {acceptedWorkflowId?: string}).acceptedWorkflowId ?? '')
  expect(createdId).toMatch(/^[a-f0-9-]{36}$/)
  await page.getByRole('button',{name:'Agent collaboration',exact:true}).click()
  await expect(page.locator('.collaboration-panel')).toContainText('Resolve the pending execution submission before starting collaboration work')
  await expect(page.locator('.collaboration-panel').getByRole('button',{name:'Generate task plan',exact:true})).toBeDisabled()
  await page.locator('.pending-collaboration').getByRole('button',{name:'Open workflow',exact:true}).click()
  await expect(panel.locator('.workflow-pending')).toBeVisible()
  await page.reload()
  await page.locator('.sidebar .nav-item').filter({hasText:project.name}).first().click()
  await openProjectTool(page, 'workflows')
  await rejectNextSubmissionCapability(page, base + '/api/v1/workflows',
    () => panel.getByRole('button',{name:'Check submission',exact:true}).click())
  await expect(panel.locator('.workflow-pending')).toContainText('Workflow submission unconfirmed')
  await panel.getByRole('button',{name:'Check submission',exact:true}).click()
  await expect(panel.locator('.workflow-detail')).toHaveAttribute('data-workflow', createdId)
  expect((await api<Workflow[]>('/workflows?projectId=' + project.id)).length).toBe(1)
  expect(submissions).toHaveLength(3)
  expect(submissions[0]).toEqual(submissions[1])
  expect(submissions[0]).toEqual(submissions[2])
  const verify = panel.locator('.workflow-node[data-node="verify"]')
  await expect(verify).toHaveAttribute('data-state','QUEUED')
  await expect(verify).toContainText('Waiting for successful dependencies')
  await expect(panel.locator('.workflow-node[data-node="docs"]')).toHaveAttribute('data-state','SUCCEEDED')
  await panel.locator('.workflow-node[data-node="build"]').getByRole('button',{name:/Open task/}).click()
  await expect(page.locator('.approval')).toHaveAttribute('data-status','PENDING')
  page.once('dialog', dialog => dialog.accept())
  await page.getByRole('button',{name:'Approve',exact:true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded')
  await page.getByRole('button',{name:'Back to workflow',exact:true}).click()
  await expect(panel.locator('.workflow-detail')).toHaveAttribute('data-state','REVIEW_REQUIRED')
  await expect(verify).toHaveAttribute('data-state','SUCCEEDED')
  await expect(panel).toContainText('Finished runs still need review')

  // These are controlled test edits in isolated repositories, not model-authored changes.
  await writeFile(join(worktrees[0].workspace,'shared.txt'), 'First fixture change.\n')
  await writeFile(join(worktrees[1].workspace,'shared.txt'), 'Second fixture change.\n')
  await panel.getByRole('button',{name:'Capture evidence',exact:true}).click()
  await expect(panel.locator('.workflow-report')).toContainText('shared.txt')
  await expect(panel.locator('.workflow-report')).toContainText(/overlap/i)
  const firstReport = await panel.locator('.workflow-report').textContent()
  const firstDigest = (await panel.locator('.workflow-evidence-meta .hash').textContent())!.replace('SHA-256: ','')
  expect(firstDigest).toMatch(/^[a-f0-9]{64}$/)
  await writeFile(join(worktrees[1].workspace,'later.txt'), 'A later snapshot has separate evidence.\n')
  await panel.getByRole('button',{name:'Capture evidence',exact:true}).click()
  await expect(panel.locator('.workflow-report')).toContainText('later.txt')
  await panel.getByRole('button',{name:'Saved reports',exact:true}).click()
  await expect(panel.locator('.workflow-history-item')).toHaveCount(2)
  await panel.locator('.workflow-history-item').filter({hasText:firstDigest.slice(0,16)}).click()
  await expect(panel.locator('.workflow-report')).toHaveText(firstReport!)
  await setPreferences(page, { language: 'zh' })
  await expect(panel.getByRole('heading',{name:'多 Agent 工作流',exact:true})).toBeVisible()
  await expect(panel).toContainText('已保存快照')
  await page.screenshot({path:test.info().outputPath('m7-workflow-evidence-zh.png'),fullPage:true})
  expect(pageErrors).toEqual([])
})

test('canceling a real workflow keeps dependent tasks from starting and remains visible after reload', async ({page}) => {
  const {project,worktrees} = await fixture('browser-cancel')
  const graph = await api<Workflow>('/workflows', {projectId:project.id,name:'Cancel a dependency graph',maxConcurrency:1,nodes:[
    {key:'waiting',sessionId:worktrees[0].sessionId,prompt:'Wait until canceled',scenario:'wait',dependsOn:[]},
    {key:'after',sessionId:worktrees[1].sessionId,prompt:'Must never start',scenario:'normal',dependsOn:['waiting']}
  ]})
  await page.goto(base)
  await setPreferences(page, { language: 'en' })
  await page.locator('.sidebar .nav-item').filter({hasText:project.name}).first().click()
  await openProjectTool(page, 'workflows')
  const panel = page.locator('.workflow-panel')
  await panel.locator('.workflow-list-item').filter({hasText:graph.name}).click()
  await expect(panel.locator('.workflow-node[data-node="waiting"]')).toHaveAttribute('data-state','RUNNING')
  await expect(panel.locator('.workflow-node[data-node="after"]')).toHaveAttribute('data-state','QUEUED')
  await panel.getByRole('button',{name:'Cancel workflow',exact:true}).click()
  await expect(panel.locator('.workflow-detail')).toHaveAttribute('data-state','CANCELED')
  await page.reload()
  await page.locator('.sidebar .nav-item').filter({hasText:project.name}).first().click()
  await openProjectTool(page, 'workflows')
  await panel.locator('.workflow-list-item').filter({hasText:graph.name}).click()
  await expect(panel.locator('.workflow-detail')).toHaveAttribute('data-state','CANCELED')
  const after = graph.nodes.find(node => node.key === 'after')!
  const events = await api<{events:{type:string,payload:{current?:string}}[]}>('/runs/' + after.runId + '/events?limit=100')
  expect(events.events.some(event => event.type === 'STATE_CHANGED' && event.payload.current === 'RUNNING')).toBe(false)
  await panel.locator('.workflow-node[data-node="after"]').getByRole('button',{name:/Open task/}).click()
  await expect(page.getByRole('button',{name:'Retry',exact:true})).toBeDisabled()
  await expect(page.locator('.run-detail')).toContainText('Workflow attempts cannot be retried or resumed independently')
})
