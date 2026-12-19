import { setPreferences, openSettings } from './support/navigation'
import { serverJar } from './support/server'
import { test, expect, type BrowserContext, type Page } from '@playwright/test'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm, writeFile, chmod } from 'node:fs/promises'
import { createServer } from 'node:net'
import { createServer as createHttpServer, type Server } from 'node:http'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { once } from 'node:events'
import type { Approval, Artifact, ManagedRun, Project, Session } from '../src/api'
import type { AccessCode, AccessDevice, AccessGateway, RemoteSession } from '../src/remoteAccess'
import type { RemoteTaskReceipt } from '../src/remoteTasks'

let controller:ChildProcess | undefined
let temporary:string, base:string, remote:string, controllerLog = ''
let model:Server | undefined
const modelRequests: {messages:{role:string;content?:string}[]}[] = [], fixtureErrors:string[] = []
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
  await tasksPage(page)
  await page.locator('.remote-projects [data-project="' + projectId + '"]').click()
  await page.locator('.remote-sessions [data-session="' + sessionId + '"]').click()
  await page.locator('.remote-runs [data-run="' + runId + '"]').click()
  await expect(page.locator('.remote-run-detail')).toHaveAttribute('data-run',runId)
}
async function tasksPage(page:Page) {
  const navigation = page.locator('.remote-mobile-nav')
  if (await navigation.isVisible()) await navigation.getByRole('button',{name:/^(Tasks|任务)$/}).click()
}
async function detailPage(page:Page,name:'Conversation'|'Results'|'Activity') {
  const mobile = page.locator('.remote-mobile-nav')
  const navigation = await mobile.isVisible() ? mobile : page.locator('.remote-detail-tabs')
  await navigation.getByRole('button',{name,exact:true}).click()
  await expect(page.locator('.remote-console')).toHaveAttribute('data-pane',name.toLowerCase())
}
async function checkTaskSearchLayout(page:Page) {
  const row = page.locator('.remote-search')
  await expect(row).toBeVisible()
  const layout = await row.evaluate(element => {
    const icon = element.querySelector('svg')!.getBoundingClientRect()
    const input = element.querySelector('input')!.getBoundingClientRect()
    return {iconRight:icon.right,inputLeft:input.left,centerDifference:Math.abs(icon.top+icon.height/2-input.top-input.height/2)}
  })
  expect(layout.inputLeft).toBeGreaterThanOrEqual(layout.iconRight)
  expect(layout.centerDifference).toBeLessThanOrEqual(2)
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
  // Owned loopback protocol fixture; no external provider or stored model credentials are used.
  model = createHttpServer(async (request,response) => {
    try {
      if (request.method !== 'POST' || request.url !== '/v1/chat/completions' || request.headers.authorization)
        throw new Error('Unexpected remote UI fixture request')
      const chunks:Buffer[] = []
      for await (const chunk of request) chunks.push(Buffer.from(chunk))
      const body = JSON.parse(Buffer.concat(chunks).toString('utf8'))
      if (body.model !== 'remote-mobile-fixture' || body.stream !== true) throw new Error('Expected streamed remote UI fixture request')
      modelRequests.push(body)
      const common = {id:'remote-ui-' + modelRequests.length,object:'chat.completion.chunk',created:1,model:body.model}
      const frames = [
        {...common,choices:[{index:0,delta:{role:'assistant',content:'Retained mobile fixture answer ' + modelRequests.length},finish_reason:null}]},
        {...common,choices:[{index:0,delta:{},finish_reason:'stop'}]},
        {...common,choices:[],usage:{prompt_tokens:20,completion_tokens:10,total_tokens:30}}
      ]
      response.writeHead(200,{'Content-Type':'text/event-stream','Cache-Control':'no-store'})
      response.end(frames.map(frame => 'data: ' + JSON.stringify(frame) + '\n\n').join('') + 'data: [DONE]\n\n')
    } catch(error) {
      fixtureErrors.push(error instanceof Error ? error.message : String(error))
      response.writeHead(500).end()
    }
  })
  model.listen(0,'127.0.0.1'); await once(model,'listening')
  const modelAddress = model.address()
  if (!modelAddress || typeof modelAddress === 'string') throw new Error('No remote model fixture port')
  const port = await freePort()
  remote = 'https://127.0.0.1:' + port
  const jar = serverJar
  controller = spawn('java',['-jar',jar,'--server.address=127.0.0.1','--server.port=0',
    '--execvori.database.path=' + join(temporary,'controller.db'),'--execvori.access.enabled=true',
    '--execvori.access.address=127.0.0.1','--execvori.access.port=' + port,'--execvori.access.origin=' + remote,
    '--execvori.access.key-store=' + keyStore,'--execvori.access.key-store-password-file=' + passwordFile,
    '--execvori.native-api.enabled=true','--execvori.native-api.endpoint=http://127.0.0.1:' + modelAddress.port + '/v1/chat/completions',
    '--execvori.native-api.model=remote-mobile-fixture','--execvori.native-api.allow-loopback-http=true',
    '--execvori.native-api.api-key-environment='],{stdio:['ignore','pipe','pipe']})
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
  if (model) await new Promise<void>(resolve => model!.close(() => resolve()))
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
  await setPreferences(page, { language: 'en' })
  await setPreferences(page, { theme: 'gray' })
  await openSettings(page, 'access')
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
  await openSettings(page, 'access')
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
  expect(operatorSession.device.allowTaskCreation).toBe(false)
  const cookie = (await operatorContext.cookies(remote)).find(value => value.name === '__Host-Execvori-Session')!
  expect(cookie).toMatchObject({secure:true,httpOnly:true,sameSite:'Strict',path:'/'})
  await privateStorage(operator,[token,cookie.value,operatorSession.csrfToken])
  await expect(operator.locator('.remote-projects')).toContainText(allowed.name)
  await expect(operator.locator('.remote-projects')).not.toContainText(hidden.name)
  expect(await operator.evaluate(async id => (await fetch('/api/v1/runs/' + id)).status,hiddenRun.run.id)).toBe(404)
  expect(await operator.evaluate(async () => (await fetch('/api/v1/access/devices')).status)).toBe(404)
  expect(await operator.evaluate(async () => (await fetch('/api/v1/workers')).status)).toBe(404)
  const taskForbidden = await operator.evaluate(async value => (await fetch('/api/v1/tasks',{method:'POST',
    headers:{'Content-Type':'application/json','X-Execvori-Remote':'1','X-Execvori-CSRF':value.csrf},
    body:JSON.stringify({sessionId:value.sessionId,prompt:'An old operator grant must not create work',requestId:crypto.randomUUID()})})).status,
    {csrf:operatorSession.csrfToken,sessionId:allowedSession.id})
  expect(taskForbidden).toBe(403)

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
  await tasksPage(operator)
  await operator.locator('.remote-runs [data-run="' + waitRun.run.id + '"]').click()
  operator.once('dialog',dialog => dialog.accept())
  await operator.getByRole('button',{name:'Cancel run',exact:true}).click()
  await expect(operator.locator('.remote-run-detail')).toHaveAttribute('data-state','CANCELED')

  const revokeRun = await local<ManagedRun>('/runs',{sessionId:allowedSession.id,prompt:'Sensitive run must disappear when device access ends',scenario:'wait'})
  await expect.poll(async () => (await local<ManagedRun>('/runs/' + revokeRun.run.id)).run.state).toBe('RUNNING')
  await operator.getByRole('button',{name:'Refresh',exact:true}).click()
  await tasksPage(operator)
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
  await setPreferences(page, { language: 'zh' })
  await expect(panel.getByRole('heading',{name:'远程访问',exact:true})).toBeVisible()
  await page.screenshot({path:test.info().outputPath('m9-access-devices-zh.png'),fullPage:true})
  expect(localInfoRequests).toEqual([])
  expect(errors).toEqual([])
})

test('a granted mobile device creates and reviews real tasks, keeps unknown submissions read-only, and restores original conversation text across devices',async ({browser}) => {
  test.setTimeout(120_000)
  const workspace = join(temporary,'mobile-tasks'), otherWorkspace = join(temporary,'other-tasks')
  await mkdir(workspace); await mkdir(otherWorkspace)
  execFileSync('git',['-C',workspace,'init'],{stdio:'ignore'})
  const project = await local<Project>('/projects',{name:'Cross-device task workspace',workspace})
  const other = await local<Project>('/projects',{name:'Another scoped workspace',workspace:otherWorkspace})
  const sourceSession = await local<Session>('/sessions',{projectId:project.id,runtimeId:'native-api'})
  const otherSession = await local<Session>('/sessions',{projectId:other.id,runtimeId:'stub'})
  const invitation = await local<AccessCode>('/access/invitations',{name:'Task-capable phone',role:'OPERATOR',
    allowTaskCreation:true,projectIds:[project.id,other.id],ttlSeconds:600,sessionSeconds:3600})
  const context = await browser.newContext({ignoreHTTPSErrors:true,viewport:{width:390,height:844},locale:'en-US'})
  contexts.push(context)
  const phone = await context.newPage(), errors:string[] = [], posts:{path:string;body:string|null}[] = [], reads:string[] = []
  phone.on('pageerror',error => errors.push(error.message))
  phone.on('request',request => {
    const path = new URL(request.url()).pathname
    if (request.method() === 'POST' && (path === '/api/v1/tasks' || path.endsWith('/follow-up'))) posts.push({path,body:request.postData()})
    if (request.method() === 'GET' && path.includes('/tasks/receipts/')) reads.push(request.url())
  })
  await connect(phone,invitation.token)
  expect((await session(phone)).device.allowTaskCreation).toBe(true)
  await phone.locator('.remote-projects [data-project="' + project.id + '"]').click()
  await phone.locator('.remote-sessions [data-session="' + sourceSession.id + '"]').click()
  await phone.getByRole('button',{name:'New task',exact:true}).click()
  const prompt = 'Check the current workspace and explain the result for this mobile task.'
  await phone.getByLabel('Task instructions',{exact:true}).fill(prompt)
  await tasksPage(phone)
  await detailPage(phone,'Conversation')
  await phone.goBack()
  await expect(phone.locator('.remote-console')).toHaveAttribute('data-pane','tasks')
  await phone.goForward()
  await expect(phone.getByLabel('Task instructions',{exact:true})).toHaveValue(prompt)
  const background = await context.newPage()
  await background.goto('about:blank'); await background.bringToFront()
  await phone.bringToFront()
  await expect(phone.getByLabel('Task instructions',{exact:true})).toHaveValue(prompt)
  await background.close()

  // A short WebView content area, comparable to space remaining around native chrome/keyboard.
  await phone.setViewportSize({width:390,height:448})
  await expect(phone.locator('.remote-console')).toHaveClass(/remote-compact/)
  const header = await phone.locator('.remote-topbar').evaluate(element => {
    const brand = element.querySelector('.brand')!.getBoundingClientRect()
    const tools = element.querySelector('.top-tools')!.getBoundingClientRect()
    return {brandRight:brand.right,toolsLeft:tools.left,centerDifference:Math.abs(brand.top+brand.height/2-tools.top-tools.height/2)}
  })
  expect(header.toolsLeft).toBeGreaterThanOrEqual(header.brandRight)
  expect(header.centerDifference).toBeLessThanOrEqual(2)
  await phone.getByLabel('Task instructions',{exact:true}).scrollIntoViewIfNeeded()
  await expect(phone.getByLabel('Task instructions',{exact:true})).toBeInViewport({ratio:1})
  await expect(phone.getByRole('button',{name:'Start task',exact:true})).toBeInViewport({ratio:1})
  expect(await phone.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await phone.screenshot({path:test.info().outputPath('dual-client-mobile-composer-short-en.png'),fullPage:true})

  // This explicit rejection occurs before insertion. The draft stays editable for a later user action.
  await phone.getByRole('button',{name:'Start task',exact:true}).click()
  await expect(phone.getByRole('alert')).toContainText(/authorize|授权/i)
  await expect(phone.locator('.remote-pending-submission')).toHaveCount(0)
  await expect(phone.getByLabel('Task instructions',{exact:true})).toHaveValue(prompt)
  await expect(phone.getByRole('button',{name:'Start task',exact:true})).toBeEnabled()
  expect(await local<ManagedRun[]>('/runs?sessionId=' + sourceSession.id)).toEqual([])
  expect(modelRequests).toHaveLength(0)
  await local('/projects/' + project.id + '/execution-authorization',{workspace,authorized:true})
  await phone.setViewportSize({width:390,height:844})

  // Discard the successful browser fetch response after the real HTTPS service has committed it.
  // The original request keeps browser Origin/Fetch Metadata/CSRF checks; no route response is mocked.
  await phone.evaluate(() => {
    const original = window.fetch.bind(window); let discarded = false
    window.fetch = async (...args) => {
      const response = await original(...args), input = args[0], url = input instanceof Request ? input.url : String(input)
      if (!discarded && url.endsWith('/api/v1/tasks') && args[1]?.method === 'POST' && response.ok) {
        discarded = true
        ;(window as Window & {acceptedRemoteTask?:RemoteTaskReceipt}).acceptedRemoteTask = await response.clone().json()
        throw new TypeError('Lost successful task submission response')
      }
      return response
    }
  })
  await phone.getByRole('button',{name:'Start task',exact:true}).click()
  await expect(phone.locator('.remote-pending-submission')).toBeVisible()
  // The banner also appears while POST is in flight. Wait for the unknown-result read action,
  // which becomes enabled only after the real successful response has been deliberately lost.
  await expect(phone.getByRole('button',{name:'Check submission result',exact:true})).toBeEnabled()
  const receipt = await phone.evaluate(() => (window as Window & {acceptedRemoteTask?:RemoteTaskReceipt}).acceptedRemoteTask!)
  expect(receipt.found).toBe(true)
  const source = receipt.attempt!
  await expect.poll(async () => (await local<ManagedRun>('/runs/' + source.run.id)).run.state).toBe('SUCCEEDED')
  await privateStorage(phone,[prompt,invitation.token,receipt.requestId])
  await tasksPage(phone)
  await expect(phone.getByRole('button',{name:'New task',exact:true})).toBeDisabled()
  await phone.locator('.remote-projects [data-project="' + other.id + '"]').click()
  await phone.locator('.remote-sessions [data-session="' + otherSession.id + '"]').click()
  await phone.getByRole('button',{name:'Check submission result',exact:true}).click()
  await expect(phone.locator('.remote-pending-submission')).toHaveCount(0)
  await expect(phone.locator('.remote-run-detail')).toHaveAttribute('data-run',source.run.id)
  await expect(phone.locator('.remote-task-location')).toContainText(project.name)
  await expect(phone.locator('.chat-user-text')).toHaveText(prompt)
  await expect(phone.locator('.chat-assistant')).toContainText('Retained mobile fixture answer 1')
  expect(posts.filter(item => item.path === '/api/v1/tasks')).toHaveLength(2)
  expect(JSON.parse(posts[0].body!).requestId).not.toBe(JSON.parse(posts[1].body!).requestId)
  expect(reads).toHaveLength(1)
  expect(modelRequests).toHaveLength(1)

  await tasksPage(phone)
  await checkTaskSearchLayout(phone)
  await phone.getByLabel('Search tasks on this page',{exact:true}).fill('no matching task')
  await expect(phone.locator('.remote-runs')).toContainText('No tasks match these filters.')
  await phone.getByRole('button',{name:'Clear task search',exact:true}).click()
  await phone.getByRole('navigation',{name:'Task filters',exact:true}).getByRole('button',{name:/^Finished/}).click()
  await expect(phone.locator('.remote-runs [data-run="' + source.run.id + '"]')).toBeVisible()
  await phone.locator('.remote-runs [data-run="' + source.run.id + '"]').click()
  await detailPage(phone,'Results')
  const retained = await local<Artifact[]>('/runs/' + source.run.id + '/artifacts')
  expect(retained.length).toBeGreaterThan(0)
  await phone.locator('.remote-artifacts [data-artifact="' + retained[0].id + '"]').click()
  await expect(phone.locator('.artifact-preview .hash')).toContainText(retained[0].sha256)
  await expect(phone.locator('.artifact-preview pre')).not.toBeEmpty()
  await detailPage(phone,'Activity')
  await expect(phone.locator('.remote-events')).toContainText('RUN_FINISHED')
  await phone.goBack()
  await expect(phone.locator('.remote-console')).toHaveAttribute('data-pane','results')
  await detailPage(phone,'Conversation')

  await phone.getByRole('button',{name:'Review a follow-up',exact:true}).click()
  const followup = phone.locator('.remote-composer[data-operation="follow-up"]')
  await expect(followup.locator('.remote-followup-context pre')).toContainText('Retained mobile fixture answer 1')
  await expect(followup.locator('.remote-context-fingerprint .hash')).toHaveText(/^[a-f0-9]{64}$/)
  const nextPrompt = 'Continue by summarizing the first result in one sentence.'
  await phone.getByLabel('Next task instructions',{exact:true}).fill(nextPrompt)
  await expect(phone.getByRole('button',{name:'Start follow-up task',exact:true})).toBeDisabled()
  await phone.getByLabel('I reviewed this context and want to use it for the new task.',{exact:true}).check()
  await detailPage(phone,'Activity')
  await detailPage(phone,'Conversation')
  await expect(phone.getByLabel('Next task instructions',{exact:true})).toHaveValue(nextPrompt)
  await expect(phone.getByLabel('I reviewed this context and want to use it for the new task.',{exact:true})).not.toBeChecked()
  await phone.getByLabel('I reviewed this context and want to use it for the new task.',{exact:true}).check()
  await phone.getByRole('button',{name:'Start follow-up task',exact:true}).click()
  await expect(phone.locator('.remote-composer')).toHaveCount(0)
  const nextId = (await phone.locator('.remote-run-detail').getAttribute('data-run'))!
  expect(nextId).not.toBe(source.run.id)
  await expect(phone.locator('.remote-run-detail')).toHaveAttribute('data-state','SUCCEEDED')
  const next = await local<ManagedRun>('/runs/' + nextId)
  expect(next.previousRunId).toBe(source.run.id)
  expect(next.prompt).toContain('Retained mobile fixture answer 1')
  await expect(phone.locator('.chat-user-text')).toHaveText(nextPrompt)
  expect(posts.filter(item => item.path.endsWith('/follow-up'))).toHaveLength(1)
  expect(modelRequests).toHaveLength(2)
  expect(modelRequests[1].messages.some(item => item.content?.includes('Retained mobile fixture answer 1'))).toBe(true)
  await privateStorage(phone,[prompt,nextPrompt,receipt.requestId])
  expect(await phone.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await phone.screenshot({path:test.info().outputPath('dual-client-mobile-conversation-en.png'),fullPage:true})

  await phone.reload()
  await expect(phone.locator('.remote-device')).toBeVisible()
  await navigate(phone,project.id,next.run.sessionId,next.run.id)
  await expect(phone.locator('.chat-user-text')).toHaveText(nextPrompt)
  await tasksPage(phone)
  await expect(phone.locator('.remote-runs [data-run="' + next.run.id + '"] b')).toHaveText(nextPrompt)
  await phone.getByRole('combobox',{name:/^(Language|语言)$/}).selectOption('zh')
  await checkTaskSearchLayout(phone)
  await phone.screenshot({path:test.info().outputPath('dual-client-mobile-tasks-zh.png'),fullPage:true})

  const webInvitation = await local<AccessCode>('/access/invitations',{name:'Web reviewer',role:'VIEWER',projectIds:[project.id],ttlSeconds:600,sessionSeconds:3600})
  const webContext = await browser.newContext({ignoreHTTPSErrors:true,viewport:{width:1280,height:900},locale:'en-US'})
  contexts.push(webContext)
  const web = await webContext.newPage()
  web.on('pageerror',error => errors.push(error.message))
  await connect(web,webInvitation.token)
  await navigate(web,project.id,next.run.sessionId,next.run.id)
  await expect(web.locator('.chat-user-text')).toHaveText(nextPrompt)
  await expect(web.locator('.remote-runs [data-run="' + next.run.id + '"] b')).toHaveText(nextPrompt)
  await expect(web.getByRole('button',{name:'New task',exact:true})).toBeDisabled()
  await expect(web.getByRole('button',{name:'Review a follow-up',exact:true})).toHaveCount(0)
  await checkTaskSearchLayout(web)
  await web.screenshot({path:test.info().outputPath('dual-client-web-conversation-en.png'),fullPage:true})
  expect(fixtureErrors).toEqual([])
  expect(errors).toEqual([])
})
