import { serverJar } from './support/server'
import { test, expect, type BrowserContext, type Page } from '@playwright/test'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm, writeFile, chmod } from 'node:fs/promises'
import { createServer } from 'node:net'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { once } from 'node:events'
import type { Approval, ManagedRun, Project, Session } from '../src/api'
import type { AccessCode, AccessDevice, AccessGateway, RemoteSession } from '../src/remoteAccess'

let controller:ChildProcess | undefined
let temporary:string, base:string, remote:string, controllerLog = ''
const contexts:BrowserContext[] = []
test.use({actionTimeout:10_000})

async function local<T>(path:string,body?:unknown):Promise<T> {
  const response = await fetch(base + '/api/v1' + path,body === undefined ? undefined : {
    method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)
  })
  if (!response.ok) throw new Error(response.status + ' ' + await response.text())
  return response.json()
}
async function freePort() {
  const server = createServer()
  server.listen(0,'127.0.0.1'); await once(server,'listening')
  const address = server.address()
  if (!address || typeof address === 'string') throw new Error('No fixture port')
  await new Promise<void>((resolve,reject) => server.close(error => error ? reject(error) : resolve()))
  return address.port
}
async function stop() {
  if (!controller || controller.exitCode !== null || controller.signalCode !== null) return
  const finished = once(controller,'exit')
  controller.kill('SIGTERM')
  const timer = setTimeout(() => controller?.kill('SIGKILL'),10_000)
  try { await finished } finally { clearTimeout(timer) }
}
async function navigate(page:Page,projectId:string,sessionId:string,runId:string) {
  await page.bringToFront()
  await page.locator('.remote-projects [data-project="' + projectId + '"]').click()
  await page.locator('.remote-sessions [data-session="' + sessionId + '"]').click()
  await page.locator('.remote-runs [data-run="' + runId + '"]').click()
  await expect(page.locator('.remote-run-detail')).toHaveAttribute('data-run',runId)
}
async function connect(page:Page,token:string) {
  await page.goto(remote)
  await expect(page.getByRole('heading',{name:'Connect this device',exact:true})).toBeVisible()
  await page.getByLabel('Pairing code',{exact:true}).fill(token)
  await page.getByRole('button',{name:'Connect securely',exact:true}).click()
  await expect(page.locator('.remote-device')).toBeVisible()
  await expect(page.locator('.remote-pair')).toHaveCount(0)
}
async function session(page:Page) {
  return page.evaluate(async () => (await fetch('/api/v1/access/session',{cache:'no-store'})).json()) as Promise<Extract<RemoteSession,{authenticated:true}>>
}
async function privateStorage(page:Page,values:string[]) {
  expect(await page.evaluate(secrets => {
    const retained = [...Object.values(localStorage),...Object.values(sessionStorage),document.cookie,location.href].join('\n')
    return secrets.some(secret => retained.includes(secret))
  },values)).toBe(false)
}

test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(),'execvori-access-browser-'))
  const keyStore = join(temporary,'access.p12'), passwordFile = join(temporary,'password.txt')
  await writeFile(passwordFile,'execvori-access-browser-fixture\n',{mode:0o600})
  execFileSync('keytool',['-genkeypair','-alias','access','-keyalg','RSA','-keysize','2048','-validity','2',
    '-dname','CN=localhost','-ext','SAN=ip:127.0.0.1,dns:localhost','-storetype','PKCS12','-keystore',keyStore,
    '-storepass','execvori-access-browser-fixture','-keypass','execvori-access-browser-fixture','-noprompt'],{stdio:'ignore'})
  await chmod(keyStore,0o600)
  const port = await freePort()
  remote = 'https://127.0.0.1:' + port
  const jar = serverJar
  controller = spawn('java',['-jar',jar,'--server.address=127.0.0.1','--server.port=0',
    '--execvori.database.path=' + join(temporary,'controller.db'),'--execvori.access.enabled=true',
    '--execvori.access.address=127.0.0.1','--execvori.access.port=' + port,'--execvori.access.origin=' + remote,
    '--execvori.access.key-store=' + keyStore,'--execvori.access.key-store-password-file=' + passwordFile],{stdio:['ignore','pipe','pipe']})
  controller.stdout?.on('data',chunk => { controllerLog = (controllerLog + chunk.toString()).slice(-1_048_576) })
  controller.stderr?.on('data',chunk => { controllerLog = (controllerLog + chunk.toString()).slice(-1_048_576) })
  const started = Date.now()
  while (Date.now()-started < 45_000) {
    if (controller.exitCode !== null) throw new Error('Access controller exited: ' + controllerLog)
    const localPort = controllerLog.match(/Netty started on port (\d+)/)?.[1]
    if (localPort) {
      base = 'http://127.0.0.1:' + localPort
      try { const gateway = await local<AccessGateway>('/access/gateway'); if (gateway.listening && gateway.tls && gateway.origin === remote) return }
      catch { /* Wait for this owned controller and HTTPS listener. */ }
    }
    await new Promise(resolve => setTimeout(resolve,100))
  }
  throw new Error('Access controller did not become ready: ' + controllerLog)
})
test.afterAll(async () => {
  await Promise.all(contexts.map(context => context.close()))
  await stop()
  if (temporary) await rm(temporary,{recursive:true,force:true})
})

test('paired devices enforce scoped roles, mobile approval/cancel, durable replay, revocation and logout over real TLS',async ({page,browser}) => {
  test.setTimeout(120_000)
  const errors:string[] = []
  page.on('pageerror',error => errors.push(error.message))
  const allowedPath = join(temporary,'allowed'), hiddenPath = join(temporary,'hidden')
  await mkdir(allowedPath); await mkdir(hiddenPath)
  const allowed = await local<Project>('/projects',{name:'Mobile supervised project',workspace:allowedPath})
  const hidden = await local<Project>('/projects',{name:'Private other project',workspace:hiddenPath})
  const allowedSession = await local<Session>('/sessions',{projectId:allowed.id,runtimeId:'stub'})
  const hiddenSession = await local<Session>('/sessions',{projectId:hidden.id,runtimeId:'stub'})
  const approvalRun = await local<ManagedRun>('/runs',{sessionId:allowedSession.id,prompt:'Review this exact mobile approval',scenario:'approval'})
  const hiddenRun = await local<ManagedRun>('/runs',{sessionId:hiddenSession.id,prompt:'Private task outside the granted project',scenario:'normal'})
  await expect.poll(async () => (await local<ManagedRun>('/runs/' + approvalRun.run.id)).run.state).toBe('WAITING_APPROVAL')
  const approval = (await local<Approval[]>('/runs/' + approvalRun.run.id + '/approvals'))[0]

  await page.goto(base)
  await page.getByRole('combobox',{name:/^(Language|语言)$/}).selectOption('en')
  await page.getByRole('combobox',{name:/^(Theme|主题)$/}).selectOption('gray')
  await page.getByRole('button',{name:'Remote access',exact:true}).click()
  let panel = page.locator('.access-panel')
  await expect(panel).toContainText(remote)
  await panel.getByRole('button',{name:'Pair a device',exact:true}).click()
  await panel.getByLabel('Device name',{exact:true}).fill('Phone operator')
  await panel.getByLabel('Permissions',{exact:true}).selectOption('OPERATOR')
  await panel.getByLabel(allowed.name,{exact:true}).check()
  await expect(panel.getByLabel(hidden.name,{exact:true})).not.toBeChecked()
  await panel.getByRole('button',{name:'Create pairing code',exact:true}).click()
  const token = await panel.getByLabel('Pairing code',{exact:true}).inputValue()
  expect(token.length).toBeGreaterThan(32)
  await privateStorage(page,[token])
  await panel.getByRole('button',{name:'Back to console',exact:true}).click()
  await page.getByRole('button',{name:'Remote access',exact:true}).click()
  panel = page.locator('.access-panel')
  await expect(panel.locator('.access-code')).toHaveCount(0)

  const operatorContext = await browser.newContext({ignoreHTTPSErrors:true,viewport:{width:390,height:844},locale:'en-US'})
  contexts.push(operatorContext)
  const operator = await operatorContext.newPage()
  const localInfoRequests: string[] = []
  operator.on('request',request => { if (new URL(request.url()).pathname === '/api/v1/system/info') localInfoRequests.push(request.url()) })
  operator.on('pageerror',error => errors.push(error.message))
  await connect(operator,token)
  await expect(operator.getByRole('button',{name:/^(About|关于)$/})).toHaveCount(0)
  const operatorSession = await session(operator)
  expect(operatorSession.device.role).toBe('OPERATOR')
  const cookie = (await operatorContext.cookies(remote)).find(value => value.name === '__Host-Execvori-Session')!
  expect(cookie).toMatchObject({secure:true,httpOnly:true,sameSite:'Strict',path:'/'})
  await privateStorage(operator,[token,cookie.value,operatorSession.csrfToken])
  await expect(operator.locator('.remote-projects')).toContainText(allowed.name)
  await expect(operator.locator('.remote-projects')).not.toContainText(hidden.name)
  expect(await operator.evaluate(async id => (await fetch('/api/v1/runs/' + id)).status,hiddenRun.run.id)).toBe(404)
  expect(await operator.evaluate(async () => (await fetch('/api/v1/access/devices')).status)).toBe(404)
  expect(await operator.evaluate(async () => (await fetch('/api/v1/workers')).status)).toBe(404)

  const viewerInvite = await local<AccessCode>('/access/invitations',{name:'Tablet viewer',role:'VIEWER',projectIds:[allowed.id],ttlSeconds:600,sessionSeconds:3600})
  const viewerContext = await browser.newContext({ignoreHTTPSErrors:true,viewport:{width:1024,height:768},locale:'en-US'})
  contexts.push(viewerContext)
  const viewer = await viewerContext.newPage()
  viewer.on('pageerror',error => errors.push(error.message))
  await connect(viewer,viewerInvite.token)
  await navigate(viewer,allowed.id,allowedSession.id,approvalRun.run.id)
  await expect(viewer.locator('.remote-approvals')).toContainText(approval.description)
  await expect(viewer.getByRole('button',{name:'Approve',exact:true})).toHaveCount(0)
  await expect(viewer.getByRole('button',{name:'Cancel run',exact:true})).toHaveCount(0)
  const viewerAuth = await session(viewer)
  const forbidden = await viewer.evaluate(async value => {
    const response = await fetch('/api/v1/approvals/' + value.id + '/decision',{method:'POST',headers:{'Content-Type':'application/json','X-Execvori-Remote':'1','X-Execvori-CSRF':value.csrf},body:JSON.stringify({approved:true})})
    return response.status
  },{id:approval.id,csrf:viewerAuth.csrfToken})
  expect(forbidden).toBe(403)
  await expect(viewer.locator('.remote-device')).toBeVisible()
  expect((await local<Approval[]>('/runs/' + approvalRun.run.id + '/approvals'))[0].status).toBe('PENDING')

  await navigate(operator,allowed.id,allowedSession.id,approvalRun.run.id)
  await expect(operator.locator('.remote-approvals')).toContainText(approval.description)
  operator.once('dialog',dialog => dialog.accept())
  await operator.getByRole('button',{name:'Approve',exact:true}).click()
  await expect(operator.locator('.remote-run-detail')).toHaveAttribute('data-state','SUCCEEDED')
  await expect(operator.locator('.remote-events')).toContainText('no model or tools were invoked')
  await expect(operator.locator('[data-connection]')).toHaveAttribute('data-connection','closed')
  const sequences = await operator.locator('.remote-events .event').evaluateAll(nodes => nodes.map(node => Number((node as HTMLElement).dataset.sequence)))
  expect(new Set(sequences).size).toBe(sequences.length)
  expect(sequences.every((value,index) => index === 0 || value === sequences[index-1]+1)).toBe(true)
  await operator.getByRole('combobox',{name:/^(Theme|主题)$/}).selectOption('gray')
  expect(await operator.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await operator.screenshot({path:test.info().outputPath('m9-mobile-approval-en.png'),fullPage:true})
  await operator.getByRole('combobox',{name:/^(Language|语言)$/}).selectOption('zh')
  await operator.getByRole('combobox',{name:/^(Theme|主题)$/}).selectOption('gray')
  await expect(operator.locator('.remote-console')).toContainText('可审批和取消任务')
  expect(await operator.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await operator.screenshot({path:test.info().outputPath('m9-mobile-approval-zh.png'),fullPage:true})
  await operator.getByRole('combobox',{name:/^(Language|语言)$/}).selectOption('en')
  await operator.reload()
  await expect(operator.locator('.remote-device')).toHaveAttribute('data-device',operatorSession.device.id)
  await navigate(operator,allowed.id,allowedSession.id,approvalRun.run.id)
  await expect(operator.locator('.remote-events')).toContainText('no model or tools were invoked')
  await privateStorage(operator,[token,cookie.value,operatorSession.csrfToken])

  const waitRun = await local<ManagedRun>('/runs',{sessionId:allowedSession.id,prompt:'Cancel this retained mobile task',scenario:'wait'})
  await expect.poll(async () => (await local<ManagedRun>('/runs/' + waitRun.run.id)).run.state).toBe('RUNNING')
  await operator.getByRole('button',{name:'Refresh',exact:true}).click()
  await operator.locator('.remote-runs [data-run="' + waitRun.run.id + '"]').click()
  operator.once('dialog',dialog => dialog.accept())
  await operator.getByRole('button',{name:'Cancel run',exact:true}).click()
  await expect(operator.locator('.remote-run-detail')).toHaveAttribute('data-state','CANCELED')

  const revokeRun = await local<ManagedRun>('/runs',{sessionId:allowedSession.id,prompt:'Sensitive run must disappear when device access ends',scenario:'wait'})
  await expect.poll(async () => (await local<ManagedRun>('/runs/' + revokeRun.run.id)).run.state).toBe('RUNNING')
  await operator.getByRole('button',{name:'Refresh',exact:true}).click()
  await operator.locator('.remote-runs [data-run="' + revokeRun.run.id + '"]').click()
  await expect(operator.locator('[data-connection]')).toHaveAttribute('data-connection','connected')
  await page.bringToFront()
  await panel.getByRole('button',{name:'Refresh access',exact:true}).click()
  const operatorRecord = panel.locator('.access-devices [data-device="' + operatorSession.device.id + '"]')
  await expect(operatorRecord).toBeVisible()
  page.once('dialog',dialog => dialog.accept())
  await operatorRecord.getByRole('button',{name:'Revoke device',exact:true}).click()
  await expect(operatorRecord).toHaveAttribute('data-revoked','true')
  await operator.bringToFront()
  await expect(operator.getByRole('heading',{name:'Connect this device',exact:true})).toBeVisible({timeout:10_000})
  await expect(operator.locator('.remote-run-detail')).toHaveCount(0)
  await expect(operator.locator('.remote-console')).not.toContainText(revokeRun.prompt)
  expect((await local<ManagedRun>('/runs/' + revokeRun.run.id)).run.state).toBe('RUNNING')
  await local('/runs/' + revokeRun.run.id + '/cancel',{})

  await viewer.bringToFront()
  let releaseLogout!:()=>void, logoutObserved!:()=>void
  const heldLogout = new Promise<void>(resolve => { releaseLogout = resolve })
  const logoutStarted = new Promise<void>(resolve => { logoutObserved = resolve })
  await viewer.route('**/api/v1/access/logout',async route => {
    // Keep the actual browser request (and its Fetch Metadata), rather than substituting
    // an APIRequestContext request whose headers do not represent a browser operation.
    logoutObserved(); await heldLogout; await route.continue()
  })
  await viewer.getByRole('button',{name:'Sign out',exact:true}).click()
  await logoutStarted
  await expect(viewer.getByRole('heading',{name:'Connect this device',exact:true})).toBeVisible()
  await expect(viewer.getByLabel('Pairing code',{exact:true})).toBeDisabled().finally(() => releaseLogout())
  await expect(viewer.getByLabel('Pairing code',{exact:true})).toBeEnabled()
  await expect(viewer.getByRole('status')).toHaveText('Signed out. Pair this device again to reconnect.')
  await expect(viewer.locator('.remote-run-detail')).toHaveCount(0)
  await expect.poll(async () => (await viewerContext.cookies(remote)).some(value => value.name === '__Host-Execvori-Session')).toBe(false)
  await viewer.reload()
  await expect(viewer.getByRole('heading',{name:'Connect this device',exact:true})).toBeVisible()
  expect((await local<AccessDevice[]>('/access/devices')).find(value => value.id === viewerAuth.device.id)?.revokedAt).toBeTruthy()
  await page.bringToFront()
  await page.getByRole('combobox',{name:/^(Language|语言)$/}).selectOption('zh')
  await expect(panel.getByRole('heading',{name:'远程访问',exact:true})).toBeVisible()
  await page.screenshot({path:test.info().outputPath('m9-access-devices-zh.png'),fullPage:true})
  expect(localInfoRequests).toEqual([])
  expect(errors).toEqual([])
})
