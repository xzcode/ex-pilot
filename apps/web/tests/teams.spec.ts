import { test, expect, type BrowserContext, type Page } from '@playwright/test'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm, writeFile, chmod } from 'node:fs/promises'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { once } from 'node:events'
import { serverJar } from './support/server'
import type { ManagedRun, Project, Session } from '../src/api'
import type { AccessCode, AccessGateway } from '../src/remoteAccess'
import type { Team, TeamMember, TeamUsageReport } from '../src/teamServices'

let server:ChildProcess | undefined
let temporary:string, base:string, remote:string, log = ''
let project:Project
const contexts:BrowserContext[] = []
const initialPolicy = {allowedRuntimeIds:['stub'],maxActiveRuns:0,remoteOperatorAllowed:false,maxSessionSeconds:3600}
test.use({actionTimeout:10_000})

async function api<T>(path:string,body?:unknown):Promise<T> {
  const response = await fetch(base + '/api/v1' + path,body === undefined ? undefined : {
    method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)
  })
  if (!response.ok) throw new Error(path + ': ' + response.status + ' ' + await response.text())
  return response.json()
}
async function freePort() {
  const listener = createServer()
  listener.listen(0,'127.0.0.1'); await once(listener,'listening')
  const address = listener.address()
  if (!address || typeof address === 'string') throw new Error('No fixture listener port')
  await new Promise<void>((resolve,reject) => listener.close(error => error ? reject(error) : resolve()))
  return address.port
}
async function pair(page:Page,token:string) {
  await page.goto(remote)
  await page.getByLabel('Pairing code',{exact:true}).fill(token)
  await page.getByRole('button',{name:'Connect securely',exact:true}).click()
  await expect(page.locator('.remote-device')).toBeVisible()
}
async function privateStorage(page:Page,token:string) {
  expect(await page.evaluate(secret => [...Object.values(localStorage),...Object.values(sessionStorage),document.cookie,location.href].some(value => value.includes(secret)),token)).toBe(false)
}
async function openTeams(page:Page) {
  await page.goto(base)
  await page.getByRole('combobox',{name:/^(Language|语言)$/}).selectOption('en')
  await page.getByRole('combobox',{name:'Theme',exact:true}).selectOption('gray')
  await page.getByRole('button',{name:'Teams & resources',exact:true}).click()
  await expect(page.locator('.teams-panel')).toBeVisible()
  await expect(page.locator('.access-panel')).toHaveCount(0)
  await expect(page.locator('.remote-panel')).toHaveCount(0)
}

test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(),'execvori-team-browser-'))
  const store = join(temporary,'human-access.p12'), password = join(temporary,'human-password.txt')
  await writeFile(password,'execvori-team-browser-fixture\n',{mode:0o600})
  execFileSync('keytool',['-genkeypair','-alias','human','-keyalg','RSA','-keysize','2048','-validity','2',
    '-dname','CN=localhost','-ext','SAN=ip:127.0.0.1,dns:localhost','-storetype','PKCS12','-keystore',store,
    '-storepass','execvori-team-browser-fixture','-keypass','execvori-team-browser-fixture','-noprompt'],{stdio:'ignore'})
  await chmod(store,0o600)
  const port = await freePort()
  remote = 'https://127.0.0.1:' + port
  server = spawn('java',['-jar',serverJar,'--server.address=127.0.0.1','--server.port=0',
    '--execvori.database.path=' + join(temporary,'teams.db'),'--execvori.access.enabled=true',
    '--execvori.access.address=127.0.0.1','--execvori.access.port=' + port,'--execvori.access.origin=' + remote,
    '--execvori.access.key-store=' + store,'--execvori.access.key-store-password-file=' + password],{stdio:['ignore','pipe','pipe']})
  server.stdout?.on('data',chunk => { log = (log + chunk.toString()).slice(-1_048_576) })
  server.stderr?.on('data',chunk => { log = (log + chunk.toString()).slice(-1_048_576) })
  const started = Date.now()
  let ready = false
  while (Date.now()-started < 45_000) {
    if (server.exitCode !== null) throw new Error('Team fixture server exited: ' + log)
    const localPort = log.match(/Netty started on port (\d+)/)?.[1]
    if (localPort) {
      base = 'http://127.0.0.1:' + localPort
      try {
        const gateway = await api<AccessGateway>('/access/gateway')
        if (gateway.listening && gateway.tls && gateway.origin === remote) { ready = true; break }
      } catch { /* Wait for the owned controller and real HTTPS listener. */ }
    }
    await new Promise(resolve => setTimeout(resolve,100))
  }
  if (!ready) throw new Error('Team fixture server not ready: ' + log)
  const workspace = join(temporary,'project-before-assignment')
  await mkdir(workspace)
  project = await api<Project>('/projects',{name:'Product workspace',workspace})
  const session = await api<Session>('/sessions',{projectId:project.id,runtimeId:'stub'})
  const historical = await api<ManagedRun>('/runs',{sessionId:session.id,prompt:'Completed before team assignment',scenario:'normal'})
  await expect.poll(async () => (await api<ManagedRun>('/runs/' + historical.run.id)).run.state).toBe('SUCCEEDED')
})
test.afterAll(async () => {
  await Promise.all(contexts.map(context => context.close()))
  if (server && server.exitCode === null && server.signalCode === null) {
    const stopped = once(server,'exit')
    server.kill('SIGTERM')
    const deadline = setTimeout(() => server?.kill('SIGKILL'),10_000)
    try { await stopped } finally { clearTimeout(deadline) }
  }
  if (temporary) await rm(temporary,{recursive:true,force:true})
})

test('real team management scopes paired devices, retains observed usage, and revokes old access across policy changes',async ({page,browser},testInfo) => {
  test.setTimeout(120_000)
  const errors:string[] = []
  page.on('pageerror',error => errors.push(error.message))
  const legacyCode = await api<AccessCode>('/access/invitations',{name:'Before team management',role:'VIEWER',projectIds:[project.id],ttlSeconds:600,sessionSeconds:3600})
  const pendingLegacyCode = await api<AccessCode>('/access/invitations',{name:'Unused legacy invitation',role:'VIEWER',projectIds:[project.id],ttlSeconds:600,sessionSeconds:3600})
  const oldContext = await browser.newContext({ignoreHTTPSErrors:true,locale:'en-US'})
  contexts.push(oldContext)
  const oldDevice = await oldContext.newPage()
  await pair(oldDevice,legacyCode.token)
  await openTeams(page)
  const panel = page.locator('.teams-panel')
  await panel.getByRole('button',{name:'New team',exact:true}).click()
  await panel.getByLabel('Team name',{exact:true}).fill('Product team')
  await panel.getByRole('button',{name:'Create team',exact:true}).click()
  await expect(panel.locator('.teams-detail h2')).toHaveText('Product team')
  const teamId = (await panel.locator('.teams-detail').getAttribute('data-team'))!
  expect((await api<Team>('/teams/' + teamId)).policy).toEqual(initialPolicy)
  await expect(panel.getByLabel('Choose a project',{exact:true})).toHaveAccessibleName('Choose a project')
  await expect(panel.getByLabel('Choose a registered worker',{exact:true})).toHaveAccessibleName('Choose a registered worker')
  await panel.getByLabel('Choose a project',{exact:true}).selectOption(project.id)
  await panel.getByLabel('I have reviewed the project scope and the access that will be revoked.',{exact:true}).check()
  await panel.getByRole('button',{name:'Assign project',exact:true}).click()
  await expect(panel.locator('.teams-resource-list [data-project="' + project.id + '"]')).toContainText(project.name)
  await expect(panel.locator('.teams-success')).toContainText('Paired devices revoked: 1')
  expect(await oldDevice.evaluate(async () => (await fetch('/api/v1/projects')).status)).toBe(401)
  await oldDevice.reload()
  await expect(oldDevice.getByRole('heading',{name:'Connect this device',exact:true})).toBeVisible()
  expect(await oldDevice.evaluate(async token => (await fetch('/api/v1/access/pair',{
    method:'POST',headers:{'Content-Type':'application/json','X-Execvori-Remote':'1'},body:JSON.stringify({token})
  })).status,pendingLegacyCode.token)).toBe(401)

  await panel.getByRole('button',{name:'Register member',exact:true}).click()
  const memberForm = panel.locator('.teams-members > form').filter({has:page.getByLabel('Member name',{exact:true})})
  await memberForm.getByLabel('Member name',{exact:true}).fill('Project reviewers')
  await expect(memberForm.getByLabel('Device role',{exact:true})).toHaveAccessibleName('Device role')
  await memberForm.getByLabel('Device role',{exact:true}).selectOption('VIEWER')
  await memberForm.getByLabel(project.name,{exact:true}).check()
  await memberForm.getByRole('button',{name:'Register member',exact:true}).click()
  const member = panel.locator('.teams-member').filter({hasText:'Project reviewers'})
  await expect(member).toBeVisible()
  await member.getByRole('button',{name:'Create pairing invitation',exact:true}).click()
  await panel.getByLabel('Device invitation name',{exact:true}).fill('Browser reviewer')
  await panel.getByRole('button',{name:'Create invitation',exact:true}).click()
  const token = (await panel.locator('[data-team-token]').textContent())!
  expect(token.length).toBeGreaterThanOrEqual(32)
  await privateStorage(page,token)
  const reviewerContext = await browser.newContext({ignoreHTTPSErrors:true,viewport:{width:390,height:844},locale:'en-US'})
  contexts.push(reviewerContext)
  const reviewer = await reviewerContext.newPage()
  await pair(reviewer,token)
  await expect(reviewer.locator('.remote-projects')).toContainText(project.name)
  await expect(reviewer.getByRole('button',{name:'Teams & resources',exact:true})).toHaveCount(0)
  expect(await reviewer.evaluate(async () => (await fetch('/api/v1/teams')).status)).toBe(404)
  await privateStorage(reviewer,token)
  await panel.getByRole('button',{name:'Hide pairing code',exact:true}).click()
  await expect(panel.locator('[data-team-token]')).toHaveCount(0)

  const session = await api<Session>('/sessions',{projectId:project.id,runtimeId:'stub'})
  const run = await api<ManagedRun>('/runs',{sessionId:session.id,prompt:'A recorded team fixture task without reported model tokens',scenario:'normal'})
  await expect.poll(async () => (await api<ManagedRun>('/runs/' + run.run.id)).run.state).toBe('SUCCEEDED')
  await panel.getByRole('button',{name:'Load usage',exact:true}).click()
  await expect(panel.locator('[data-usage-runs]')).toHaveText('1')
  await expect(panel.locator('[data-usage-tokens]')).toHaveText('Not reported')
  await expect(panel.locator('.teams-usage-row[data-run="' + run.run.id + '"]')).toContainText('Succeeded')
  await expect(panel.locator('.teams-usage')).toContainText('This is not a cloud bill.')
  const from = new Date(Date.now()-86400000).toISOString(), to = new Date(Date.now()+86400000).toISOString()
  const report = await api<TeamUsageReport>('/teams/' + teamId + '/usage?from=' + encodeURIComponent(from) + '&to=' + encodeURIComponent(to) + '&limit=20&offset=0')
  expect(report).toMatchObject({runCount:1,reportedRunCount:0,notReportedRunCount:1,tokenStatus:'NOT_REPORTED',totalTokens:null})
  expect(report.rows.map(value => value.runId)).toEqual([run.run.id])

  await panel.getByRole('button',{name:'Edit policy',exact:true}).click()
  await expect(panel.getByLabel('Team status',{exact:true})).toHaveAccessibleName('Team status')
  await panel.getByLabel('Team status',{exact:true}).selectOption('SUSPENDED')
  await panel.getByRole('button',{name:'Save policy',exact:true}).click()
  await expect(panel.locator('.teams-detail > .section-title .pill')).toHaveText('Suspended')
  await expect(panel.locator('.teams-success')).toContainText('Paired devices revoked: 1')
  await expect(member.getByRole('button',{name:'Create pairing invitation',exact:true})).toBeDisabled()
  expect(await reviewer.evaluate(async () => (await fetch('/api/v1/projects')).status)).toBe(401)
  await reviewer.reload()
  await expect(reviewer.getByRole('heading',{name:'Connect this device',exact:true})).toBeVisible()
  await panel.getByRole('button',{name:'Edit policy',exact:true}).click()
  await panel.getByLabel('Team status',{exact:true}).selectOption('ACTIVE')
  await panel.getByRole('button',{name:'Save policy',exact:true}).click()
  await expect(panel.locator('.teams-detail > .section-title .pill')).toHaveText('Active')
  expect(await reviewer.evaluate(async () => (await fetch('/api/v1/projects')).status)).toBe(401)
  await expect.poll(async () => panel.locator('.teams-audit-list article').count()).toBeGreaterThanOrEqual(6)
  await expect(panel.locator('.teams-audit-list')).toContainText('Team status changed')
  await expect(page.getByRole('alert')).toHaveCount(0)
  await page.screenshot({path:testInfo.outputPath('m12-team-en-gray.png'),fullPage:true})
  await page.getByRole('combobox',{name:'Language',exact:true}).selectOption('zh')
  await page.getByRole('combobox',{name:'主题',exact:true}).selectOption('soft')
  await page.setViewportSize({width:390,height:844})
  await expect(panel.getByRole('heading',{name:'执行与访问策略',exact:true})).toBeVisible()
  await expect(panel.getByLabel('选择项目',{exact:true})).toHaveAccessibleName('选择项目')
  await expect(panel.getByLabel('选择已登记 Worker',{exact:true})).toHaveAccessibleName('选择已登记 Worker')
  await expect(panel.locator('[data-usage-tokens]')).toHaveText('未报告')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  expect(await panel.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
  await page.screenshot({path:testInfo.outputPath('m12-team-zh-soft-mobile.png'),fullPage:true})
  expect(errors).toEqual([])
})

test('team console ignores delayed real reads and clears codes and cached data after an injected 401',async ({page}) => {
  const errors:string[] = []
  page.on('pageerror',error => errors.push(error.message))
  const firstTeam = await api<Team>('/teams',{name:'Delayed team',policy:initialPolicy})
  let secondTeam = await api<Team>('/teams',{name:'Current team',policy:initialPolicy})
  const workspace = join(temporary,'current-team-project')
  await mkdir(workspace)
  const currentProject = await api<Project>('/projects',{name:'Current scoped project',workspace})
  await api('/teams/' + secondTeam.id + '/projects',{projectId:currentProject.id,expectedRevision:secondTeam.revision})
  secondTeam = await api<Team>('/teams/' + secondTeam.id)
  const currentMember = await api<TeamMember>('/teams/' + secondTeam.id + '/members',{name:'Current reviewer',role:'VIEWER',projectIds:[currentProject.id],expectedRevision:secondTeam.revision})
  await openTeams(page)
  const panel = page.locator('.teams-panel')
  await expect(panel.locator('.teams-list-item[data-team="' + firstTeam.id + '"]')).toBeVisible()
  // Keep the real backend response, but deliberately ignore cancellation for this one transport.
  // That forces the component's identity guard to handle an obsolete successful response.
  await page.evaluate(id => {
    const original = window.fetch.bind(window)
    const fixture = window as Window & {teamReadCaptured?:boolean;teamReadReleased?:boolean;releaseTeamRead?:()=>void}
    let held = false
    window.fetch = async (input,init) => {
      const url = input instanceof Request ? input.url : String(input)
      if (!held && new URL(url,location.href).pathname === '/api/v1/teams/' + id) {
        held = true
        const response = await original(input,{...init,signal:undefined})
        fixture.teamReadCaptured = true
        await new Promise<void>(resolve => { fixture.releaseTeamRead = resolve })
        fixture.teamReadReleased = true
        return response
      }
      return original(input,init)
    }
  },firstTeam.id)
  await panel.locator('.teams-list-item[data-team="' + firstTeam.id + '"]').click()
  await expect.poll(() => page.evaluate(() => !!(window as Window & {teamReadCaptured?:boolean}).teamReadCaptured)).toBe(true)
  await panel.locator('.teams-list-item[data-team="' + secondTeam.id + '"]').click()
  await expect(panel.locator('.teams-detail')).toHaveAttribute('data-team',secondTeam.id)
  await page.evaluate(() => (window as Window & {releaseTeamRead?:()=>void}).releaseTeamRead?.())
  await expect.poll(() => page.evaluate(() => !!(window as Window & {teamReadReleased?:boolean}).teamReadReleased)).toBe(true)
  await expect(panel.locator('.teams-detail h2')).toHaveText('Current team')
  await expect(panel.locator('.teams-detail')).not.toContainText('Delayed team')
  await panel.locator('.teams-member[data-member="' + currentMember.id + '"]').getByRole('button',{name:'Create pairing invitation',exact:true}).click()
  await panel.getByRole('button',{name:'Create invitation',exact:true}).click()
  const token = (await panel.locator('[data-team-token]').textContent())!
  await privateStorage(page,token)
  await page.evaluate(id => {
    const original = window.fetch.bind(window)
    const fixture = window as Window & {usageReadCaptured?:boolean;usageReadReleased?:boolean;releaseUsageRead?:()=>void}
    let held = false
    window.fetch = async (input,init) => {
      const url = input instanceof Request ? input.url : String(input)
      if (!held && new URL(url,location.href).pathname === '/api/v1/teams/' + id + '/usage') {
        held = true
        const response = await original(input,{...init,signal:undefined})
        fixture.usageReadCaptured = true
        await new Promise<void>(resolve => { fixture.releaseUsageRead = resolve })
        fixture.usageReadReleased = true
        return response
      }
      return original(input,init)
    }
  },secondTeam.id)
  await panel.getByRole('button',{name:'Load usage',exact:true}).click()
  await expect.poll(() => page.evaluate(() => !!(window as Window & {usageReadCaptured?:boolean}).usageReadCaptured)).toBe(true)
  await page.route('**/api/v1/teams/' + secondTeam.id + '/audit?*',route => route.fulfill({
    status:401,contentType:'application/json',body:JSON.stringify({message:'Injected expired access response'})
  }),{times:1})
  await panel.locator('.teams-audit').getByRole('button',{name:'Refresh',exact:true}).click()
  const accessAlert = panel.getByRole('alert')
  await expect(accessAlert.locator('span')).toHaveText('Access is no longer available. Team details and pairing codes have been cleared. Refresh to check access again.')
  await expect(accessAlert.getByRole('button',{name:'Close',exact:true})).toBeVisible()
  await expect(accessAlert.getByRole('button',{name:'Close',exact:true})).toBeEnabled()
  await expect(panel.locator('.teams-detail')).toHaveCount(0)
  await expect(panel.locator('.teams-list-item')).toHaveCount(0)
  await expect(panel.locator('[data-team-token]')).toHaveCount(0)
  await page.evaluate(() => (window as Window & {releaseUsageRead?:()=>void}).releaseUsageRead?.())
  await expect.poll(() => page.evaluate(() => !!(window as Window & {usageReadReleased?:boolean}).usageReadReleased)).toBe(true)
  await expect(panel.locator('.teams-detail')).toHaveCount(0)
  await expect(panel.locator('.teams-list-item')).toHaveCount(0)
  await expect(panel).not.toContainText(token)
  expect(errors).toEqual([])
})
