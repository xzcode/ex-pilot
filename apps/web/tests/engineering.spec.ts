import { setPreferences, openProjectTool, showRuntimeDetails } from './support/navigation'
import { serverJar } from './support/server'
import { rejectNextSubmissionCapability } from './support/submissions'
import { test, expect } from '@playwright/test'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises'
import { createServer, type Server } from 'node:http'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { once } from 'node:events'
import type { Project } from '../src/api'
import type { EngineeringExecution, EngineeringMilestone } from '../src/engineering'

let server: ChildProcess | undefined, ci: Server | undefined
let temporary: string, workspace: string, journal: string, base: string, head: string
let project: Project, log = ''
const ciRequests: { method: string; path: string; body: { source: string; evidence: string } }[] = []

test.use({actionTimeout:10_000})

async function api<T>(path: string, body?: unknown): Promise<T> {
  const response = await fetch(base + '/api/v1' + path, body === undefined ? undefined : {
    method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)
  })
  if (!response.ok) throw new Error(response.status + ' ' + await response.text())
  return response.json()
}
async function completedStages() {
  try { return (await readFile(journal,'utf8')).trim().split('\n').filter(Boolean) }
  catch (reason) { if ((reason as NodeJS.ErrnoException).code === 'ENOENT') return []; throw reason }
}

test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(), 'execvori-engineering-browser-'))
  workspace = join(temporary, 'workspace'); journal = join(temporary, 'observed-commands.txt')
  await mkdir(workspace)
  const config = join(temporary, 'gitconfig')
  await writeFile(config, '')
  const environment = {...process.env,GIT_CONFIG_NOSYSTEM:'1',GIT_CONFIG_GLOBAL:config,GIT_CONFIG_COUNT:'0'}
  execFileSync('git',['-C',workspace,'init'],{stdio:'ignore',env:environment})
  await writeFile(join(workspace,'source.txt'),'A controlled source snapshot for engineering acceptance.\n')
  execFileSync('git',['-C',workspace,'add','source.txt'],{stdio:'ignore',env:environment})
  execFileSync('git',['-C',workspace,'-c','user.name=Execvori engineering test','-c','user.email=test@example.invalid','commit','-m','Seed'],{stdio:'ignore',env:environment})
  head = execFileSync('git',['-C',workspace,'rev-parse','HEAD'],{encoding:'utf8',env:environment}).trim()
  const command = join(temporary,'actual-command.cjs')
  await writeFile(command, `const fs = require('node:fs');
const [stage, journal] = process.argv.slice(2);
fs.appendFileSync(journal, stage + '\\n');
console.log('ACTUAL ' + stage + ' completed in ' + process.cwd());
`)
  ci = createServer((request,response) => {
    let input = ''
    request.on('data', chunk => { input += chunk.toString() })
    request.on('end', () => {
      ciRequests.push({method:request.method ?? '',path:request.url ?? '',body:JSON.parse(input)})
      response.writeHead(202,{'Content-Type':'application/json'})
      response.end(JSON.stringify({accepted:true,privateResponse:'RESPONSE_BODY_MUST_NOT_ENTER_EVIDENCE'}))
    })
  })
  await new Promise<void>(done => ci!.listen(0,'127.0.0.1',done))
  const ciPort = (ci.address() as {port:number}).port
  const options = [
    '--server.address=127.0.0.1','--server.port=0','--execvori.database.path=' + join(temporary,'engineering.db'),
    '--execvori.engineering.enabled=true',
    '--execvori.engineering.profiles.delivery.name=Browser build test review',
    '--execvori.engineering.profiles.delivery.kind=PIPELINE',
    '--execvori.engineering.profiles.ci.name=Browser CI fixture',
    '--execvori.engineering.profiles.ci.kind=CI',
    '--execvori.engineering.profiles.ci.http.endpoint=http://127.0.0.1:' + ciPort + '/dispatch',
    '--execvori.engineering.profiles.ci.http.allow-loopback-http-test=true',
    '--execvori.engineering.profiles.ci.http.body={"source":"${sourceCommit}","evidence":"${evidenceSha256}"}',
    '--execvori.engineering.profiles.ci.http.timeout-seconds=10'
  ]
  for (const [index,stage] of ['BUILD','TEST','REVIEW'].entries()) {
    const prefix = '--execvori.engineering.profiles.delivery.steps[' + index + ']'
    options.push(prefix + '.stage=' + stage,prefix + '.timeout-seconds=10')
    for (const [argument,value] of [process.execPath,command,stage,journal].entries()) options.push(prefix + '.argv[' + argument + ']=' + value)
  }
  server = spawn('java',['-jar',serverJar,...options],{stdio:['ignore','pipe','pipe'],env:environment})
  server.stdout?.on('data',chunk => { log += chunk.toString() })
  server.stderr?.on('data',chunk => { log += chunk.toString() })
  const started = Date.now()
  while (Date.now() - started < 45_000) {
    if (server.exitCode !== null) throw new Error('Engineering server exited: ' + log)
    const port = log.match(/Netty started on port (\d+)/)?.[1]
    if (port) {
      base = 'http://127.0.0.1:' + port
      try {
        const response = await fetch(base + '/actuator/health')
        if (response.ok && (await response.json()).status === 'UP') break
      } catch { /* Wait for this test's owned server. */ }
    }
    await new Promise(done => setTimeout(done,150))
  }
  if (!base) throw new Error('Engineering server was not ready: ' + log)
  project = await api<Project>('/projects',{name:'Engineering browser acceptance',workspace})
  await api('/projects/' + project.id + '/execution-authorization',{workspace,authorized:true})
})

test.afterAll(async () => {
  if (server && server.exitCode === null && server.signalCode === null) {
    const done = once(server,'exit')
    server.kill('SIGTERM')
    const timeout = setTimeout(() => server?.kill('SIGKILL'),10_000)
    try { await done } finally { clearTimeout(timeout) }
  }
  if (ci) { ci.closeAllConnections(); await new Promise<void>(done => ci!.close(() => done())) }
  if (temporary) await rm(temporary,{recursive:true,force:true})
})

test('real engineering commands require each approval, retain a lost submission, and separate review, milestone and CI dispatch', async ({page},testInfo) => {
  test.setTimeout(120_000)
  const errors: string[] = [], submissions: {key:string | undefined;body:string | null}[] = []
  page.on('pageerror',error => errors.push(error.message))
  page.on('request',request => {
    if (request.method() === 'POST' && request.url().endsWith('/api/v1/engineering/executions')) submissions.push({key:request.headers()['idempotency-key'],body:request.postData()})
  })
  await page.goto(base)
  await setPreferences(page, { language: 'en' })
  await setPreferences(page, { theme: 'gray' })
  await page.locator('.sidebar .nav-item').filter({hasText:project.name}).first().click()
  await openProjectTool(page, 'engineering')
  const panel = page.locator('.engineering-panel')
  await panel.getByRole('button',{name:'New pipeline',exact:true}).click()
  await panel.getByLabel('Execution name',{exact:true}).fill('Browser verified delivery')
  // Native fetch keeps the real browser's origin metadata; discard only the accepted response.
  await page.evaluate(() => {
    const send = window.fetch.bind(window)
    const fixture = window as Window & {acceptedEngineeringId?:string}
    let discarded = false
    window.fetch = async (...arguments_) => {
      const response = await send(...arguments_)
      const input = arguments_[0], url = input instanceof Request ? input.url : String(input)
      if (!discarded && url.endsWith('/engineering/executions') && arguments_[1]?.method === 'POST' && response.ok) {
        discarded = true
        fixture.acceptedEngineeringId = (await response.clone().json()).id
        throw new TypeError('Synthetic response loss after durable engineering submission')
      }
      return response
    }
  })
  await panel.getByRole('button',{name:'Start pipeline',exact:true}).click()
  await expect.poll(() => page.evaluate(() => (window as Window & {acceptedEngineeringId?:string}).acceptedEngineeringId ?? '')).toMatch(/^[a-f0-9-]{36}$/)
  await expect(panel.locator('.engineering-pending')).toContainText('Engineering submission unconfirmed')
  const executionId = await page.evaluate(() => (window as Window & {acceptedEngineeringId?:string}).acceptedEngineeringId ?? '')
  expect(executionId).toMatch(/^[a-f0-9-]{36}$/)
  expect(await completedStages()).toEqual([])
  await page.reload()
  await page.locator('.sidebar .nav-item').filter({hasText:project.name}).first().click()
  await openProjectTool(page, 'engineering')
  await rejectNextSubmissionCapability(page, base + '/api/v1/engineering/executions',
    () => panel.getByRole('button',{name:'Check submission',exact:true}).click())
  await expect(panel.locator('.engineering-pending')).toContainText('Engineering submission unconfirmed')
  await panel.getByRole('button',{name:'Check submission',exact:true}).click()
  await expect(panel.locator('.engineering-detail')).toHaveAttribute('data-execution',executionId)
  expect((await api<EngineeringExecution[]>('/engineering/executions?projectId=' + project.id)).length).toBe(1)
  expect(submissions).toHaveLength(3)
  expect(submissions[0]).toEqual(submissions[1])
  expect(submissions[0]).toEqual(submissions[2])

  for (const [index,stage] of ['BUILD','TEST','REVIEW'].entries()) {
    const approval = panel.locator('.engineering-approval[data-status="PENDING"]')
    await expect(approval).toHaveCount(1)
    await expect(approval).toContainText(stage)
    expect(await completedStages()).toEqual(['BUILD','TEST','REVIEW'].slice(0,index))
    page.once('dialog',dialog => dialog.accept())
    await approval.getByRole('button',{name:'Approve',exact:true}).click()
    await expect.poll(completedStages).toEqual(['BUILD','TEST','REVIEW'].slice(0,index+1))
    const step = panel.locator('.engineering-step[data-step="step-' + (index+1) + '-' + stage.toLowerCase() + '"]')
    await expect(step).toHaveAttribute('data-state','completed')
    await expect(step).toContainText('ACTUAL ' + stage + ' completed')
    await expect(step).toContainText('Exit code: 0')
  }
  const detail = panel.locator('.engineering-detail')
  await expect(detail).toHaveAttribute('data-state','REVIEW_REQUIRED')
  await expect(panel.locator('.engineering-report')).toContainText('ACTUAL BUILD completed')
  const evidenceSha = (await panel.locator('.engineering-evidence-hash').textContent())!
  expect(evidenceSha).toMatch(/^[a-f0-9]{64}$/)
  expect((await api<EngineeringExecution>('/engineering/executions/' + executionId)).latestReview).toBeNull()
  expect(ciRequests).toEqual([])

  await panel.getByRole('button',{name:'New milestone',exact:true}).click()
  const milestoneForm = panel.locator('.engineering-milestone-form')
  await milestoneForm.getByLabel('Milestone name',{exact:true}).fill('Browser acceptance milestone')
  await milestoneForm.getByLabel('Acceptance criteria',{exact:true}).fill('Three actual commands passed; inspect their retained source and output.')
  await milestoneForm.getByRole('button',{name:'Create milestone',exact:true}).click()
  const milestone = panel.locator('.engineering-milestone').filter({hasText:'Browser acceptance milestone'})
  await expect(milestone).toHaveAttribute('data-state','OPEN')
  await milestone.getByRole('button',{name:'Accept milestone',exact:true}).click()
  const acceptance = panel.locator('.engineering-acceptance-form')
  await expect(acceptance.getByLabel('Reviewed pipeline',{exact:true}).locator('option')).toHaveCount(1)
  await expect(acceptance.getByRole('button',{name:'Accept milestone',exact:true})).toBeDisabled()
  await acceptance.getByRole('button',{name:'Close',exact:true}).click()

  const review = panel.locator('.engineering-review-form')
  await review.getByLabel('Review notes',{exact:true}).fill('Reviewed exact source and the three actual command exit codes and outputs.')
  await review.getByLabel('I reviewed this source snapshot and the retained execution evidence.',{exact:true}).check()
  await review.getByRole('button',{name:'Accept reviewed result',exact:true}).click()
  await expect(detail).toHaveAttribute('data-state','ACCEPTED')
  await milestone.getByRole('button',{name:'Accept milestone',exact:true}).click()
  await acceptance.getByLabel('Reviewed pipeline',{exact:true}).selectOption(executionId)
  await acceptance.getByLabel('Review notes',{exact:true}).fill('The reviewed pipeline satisfies this milestone.')
  await acceptance.getByLabel('I verified that this reviewed pipeline meets the milestone’s acceptance criteria.',{exact:true}).check()
  await acceptance.getByRole('button',{name:'Accept milestone',exact:true}).click()
  await expect(milestone).toHaveAttribute('data-state','ACCEPTED')
  const savedMilestones = await api<EngineeringMilestone[]>('/engineering/milestones?projectId=' + project.id)
  expect(savedMilestones).toHaveLength(1)
  expect(savedMilestones[0].acceptedExecutionId).toBe(executionId)
  expect(ciRequests).toEqual([])

  await page.reload()
  await page.locator('.sidebar .nav-item').filter({hasText:project.name}).first().click()
  await openProjectTool(page, 'engineering')
  await panel.locator('.engineering-list-item').filter({hasText:'Browser verified delivery'}).click()
  await expect(detail).toHaveAttribute('data-state','ACCEPTED')
  await expect(milestone).toHaveAttribute('data-state','ACCEPTED')
  await expect(panel.locator('.engineering-reviews')).toContainText('Reviewed exact source')

  await panel.getByRole('button',{name:'New integration action',exact:true}).click()
  await panel.getByLabel('Profile',{exact:true}).selectOption('ci')
  await panel.getByLabel('Execution name',{exact:true}).fill('Browser explicit CI')
  await panel.getByLabel('Reviewed pipeline',{exact:true}).selectOption(executionId)
  // Source verification precedes creation; wait for this reviewed CI receipt before asserting its approval UI.
  const [ciResponse]=await Promise.all([
    page.waitForResponse(response=>response.url()===base+'/api/v1/engineering/executions'
      && response.request().method()==='POST' && response.request().postDataJSON()?.profileId==='ci'
      && response.request().postDataJSON()?.sourceExecutionId===executionId,{timeout:30000}),
    panel.getByRole('button',{name:'Request integration action',exact:true}).click()
  ])
  expect(ciResponse.status()).toBe(200)
  const ciReceipt=await ciResponse.json() as EngineeringExecution
  expect(ciReceipt.profileId).toBe('ci');expect(ciReceipt.sourceExecutionId).toBe(executionId)
  expect(ciReceipt.projectId).toBe(project.id);expect(ciReceipt.kind).toBe('CI')
  await expect(detail).toHaveAttribute('data-execution',ciReceipt.id)
  const ciApproval = panel.locator('.engineering-approval[data-status="PENDING"]')
  await expect(ciApproval).toContainText('/dispatch')
  await expect(ciApproval).toContainText(evidenceSha)
  expect(ciRequests).toEqual([])
  page.once('dialog',dialog => dialog.accept())
  await ciApproval.getByRole('button',{name:'Approve',exact:true}).click()
  // The approved external request precedes persistence and the next UI polling cycle.
  await expect.poll(() => ciRequests.length).toBe(1)
  expect(ciRequests[0]).toEqual({method:'POST',path:'/dispatch',body:{source:head,evidence:evidenceSha}})
  await expect(detail).toHaveAttribute('data-run-state','SUCCEEDED')
  await expect(detail).toHaveAttribute('data-state','REVIEW_REQUIRED')
  await expect(panel.locator('.engineering-report')).not.toContainText('RESPONSE_BODY_MUST_NOT_ENTER_EVIDENCE')
  await expect(panel.locator('.engineering-review-form')).toContainText('does not prove that the remote job passed')
  await page.screenshot({path:testInfo.outputPath('m10-engineering-en-gray.png'),fullPage:true})

  await page.reload()
  await page.locator('.sidebar .nav-item').filter({hasText:project.name}).first().click()
  await openProjectTool(page, 'engineering')
  await panel.locator('.engineering-list-item').filter({hasText:'Browser explicit CI'}).click()
  await expect(detail).toHaveAttribute('data-state','REVIEW_REQUIRED')
  expect(ciRequests).toHaveLength(1)
  expect(await completedStages()).toEqual(['BUILD','TEST','REVIEW'])
  await page.locator('.sidebar .side-section').nth(1).locator('.nav-item').filter({hasText:'engineering'}).first().click()
  await showRuntimeDetails(page)
  await expect(page.locator('.engineering-session-note')).toContainText('Open engineering controls')
  await expect(page.locator('.composer form')).toHaveCount(0)
  await page.setViewportSize({width:390,height:844})
  await setPreferences(page, { language: 'zh' })
  await setPreferences(page, { theme: 'soft' })
  await openProjectTool(page, 'engineering')
  await expect(panel).toContainText('工程自动化')
  await expect(panel).toContainText('不代表远程任务通过或部署运行健康')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  await page.screenshot({path:testInfo.outputPath('m10-engineering-zh-soft-mobile.png'),fullPage:true})
  expect(errors).toEqual([])
})
