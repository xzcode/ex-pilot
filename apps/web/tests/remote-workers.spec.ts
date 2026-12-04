import { hideSidebar, setPreferences, openSettings } from './support/navigation'
import { serverJar } from './support/server'
import { test, expect } from '@playwright/test'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm, writeFile, chmod } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { once } from 'node:events'
import type { ManagedRun, Project, RemoteBinding, RemoteWorker, WorkerGateway, WorkerLease } from '../src/api'

let controller: ChildProcess | undefined, worker: ChildProcess | undefined
let temporary: string, base: string, jar: string
let controllerLog = '', workerLog = ''

async function api<T>(path: string, body?: unknown): Promise<T> {
  const response = await fetch(base + '/api/v1' + path, body === undefined ? undefined : {
    method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(body)
  })
  if (!response.ok) throw new Error(response.status + ' ' + await response.text())
  return response.json()
}
async function stop(process: ChildProcess | undefined) {
  if (!process || process.exitCode !== null || process.signalCode !== null) return
  const done = once(process, 'exit')
  process.kill('SIGTERM')
  const timeout = setTimeout(() => process.kill('SIGKILL'), 10_000)
  try { await done } finally { clearTimeout(timeout) }
}

test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(), 'execvori-remote-browser-'))
  jar = serverJar
  const keyStore = join(temporary,'worker-listener.p12'), passwordFile = join(temporary,'keystore-password.txt')
  await writeFile(passwordFile, 'execvori-browser-test-only\n', {mode:0o600})
  execFileSync('keytool', ['-genkeypair','-alias','worker-listener','-keyalg','RSA','-keysize','2048',
    '-validity','2','-dname','CN=localhost','-ext','SAN=ip:127.0.0.1','-storetype','PKCS12',
    '-keystore',keyStore,'-storepass','execvori-browser-test-only','-keypass','execvori-browser-test-only','-noprompt'], {stdio:'ignore'})
  await chmod(keyStore,0o600)
  controller = spawn('java', ['-jar', jar, '--server.address=127.0.0.1', '--server.port=0',
    '--execvori.database.path=' + join(temporary,'controller.db'), '--execvori.remote.enabled=true',
    '--execvori.remote.address=127.0.0.1', '--execvori.remote.port=0',
    '--execvori.remote.key-store=' + keyStore, '--execvori.remote.key-store-password-file=' + passwordFile,
    '--execvori.remote.lease-seconds=10'], {stdio:['ignore','pipe','pipe']})
  controller.stdout?.on('data', chunk => { controllerLog += chunk.toString() })
  controller.stderr?.on('data', chunk => { controllerLog += chunk.toString() })
  const start = Date.now()
  while (Date.now() - start < 45_000) {
    if (controller.exitCode !== null) throw new Error('Remote controller exited: ' + controllerLog)
    const port = controllerLog.match(/Netty started on port (\d+)/)?.[1]
    if (port) {
      base = 'http://127.0.0.1:' + port
      try {
        const info = await api<WorkerGateway>('/workers/gateway')
        if (info.enabled && info.listening && info.port > 0) return
      } catch { /* Wait for the owned server and worker listener. */ }
    }
    await new Promise(resolve => setTimeout(resolve,150))
  }
  throw new Error('Remote controller did not become ready: ' + controllerLog)
})

test.afterAll(async () => {
  await stop(worker)
  await stop(controller)
  if (temporary) await rm(temporary,{recursive:true,force:true})
})

test('worker enrollment, project binding, real worker execution and revocation stay distinct in the bilingual console', async ({page}) => {
  const anchor = join(temporary,'local-project'), workspace = join(temporary,'worker-checkout')
  await mkdir(anchor); await mkdir(workspace)
  const project = await api<Project>('/projects', {name:'Remote browser project',workspace:anchor})
  await api('/projects/' + project.id + '/execution-authorization', {workspace:anchor,authorized:true})
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.goto(base)
  await setPreferences(page, { language: 'en' })
  await setPreferences(page, { theme: 'gray' })
  await page.locator('.sidebar .nav-item').filter({hasText:project.name}).click()
  await openSettings(page, 'workers')
  const panel = page.locator('.remote-panel')
  await expect(panel).toContainText('Listening')
  await panel.getByRole('button',{name:'Register a worker',exact:true}).click()
  await panel.getByLabel('Worker name',{exact:true}).fill('Browser test worker')
  await panel.getByRole('button',{name:'Create enrollment token',exact:true}).click()
  const token = await panel.getByLabel('Enrollment token',{exact:true}).inputValue()
  expect(token.length).toBeGreaterThan(32)
  expect(await page.evaluate(value => [...Object.values(localStorage),...Object.values(sessionStorage)].some(item => String(item).includes(value)), token)).toBe(false)
  const gateway = await api<WorkerGateway>('/workers/gateway')
  const tokenFile = join(temporary,'enrollment-token.txt'), config = join(temporary,'worker.json')
  await writeFile(tokenFile, token + '\n', {mode:0o600})
  expect(gateway.tls).toBe(true)
  expect(gateway.certificateSha256).toMatch(/^[a-f0-9]{64}$/)
  await writeFile(config, JSON.stringify({controller:'https://127.0.0.1:' + gateway.port,
    serverCertificateSha256:gateway.certificateSha256, stateDirectory:join(temporary,'worker-private-state'), enrollmentTokenFile:tokenFile,
    workspaces:{demo:{path:workspace,runtimes:['stub']}}}), {mode:0o600})
  worker = spawn('java', ['-jar',jar,'worker','--config',config],{stdio:['ignore','pipe','pipe']})
  worker.stdout?.on('data',chunk => { workerLog += chunk.toString() })
  worker.stderr?.on('data',chunk => { workerLog += chunk.toString() })
  await expect.poll(async () => {
    if (worker?.exitCode !== null) throw new Error('Worker exited before enrollment: ' + workerLog)
    return (await api<RemoteWorker[]>('/workers')).find(value => value.name === 'Browser test worker')?.bootId
  }, {timeout:30_000}).toBeTruthy()
  const identity = (await api<RemoteWorker[]>('/workers')).find(value => value.name === 'Browser test worker')!
  await panel.getByRole('button',{name:'Back to project',exact:true}).click()
  await openSettings(page, 'workers')
  await expect(panel.locator('.remote-token')).toHaveCount(0)
  await panel.locator('.remote-worker-item[data-worker="' + identity.id + '"]').click()
  await expect(panel.locator('.remote-worker-detail>.section-title')).toContainText('Online')
  await expect(panel.locator('.remote-catalog')).toContainText(workspace)
  await expect(panel.locator('.remote-binding')).toContainText('files are not automatically copied or synchronized')
  await panel.locator('.remote-binding').getByLabel('Worker workspace',{exact:true}).selectOption('demo')
  await panel.locator('.remote-binding').getByLabel('Worker runtime',{exact:true}).selectOption('stub')
  await panel.getByRole('button',{name:'Save binding',exact:true}).click()
  await expect(panel.getByRole('status')).toContainText('Binding saved')
  const binding = await api<RemoteBinding>('/projects/' + project.id + '/remote-binding')
  expect(binding.workerId).toBe(identity.id)
  expect(binding.workspaceId).toBe('demo')
  await panel.getByRole('button',{name:'Create remote session',exact:true}).click()
  await expect(page.locator('.composer')).toContainText('remote')
  await page.getByPlaceholder('What should the agent do?').fill('Run the real remote worker with a deterministic local stub')
  await page.getByRole('button',{name:'Start run',exact:true}).click()
  await expect(page.locator('.run-detail>.section-title').first()).toContainText('Succeeded',{timeout:30_000})
  await expect(page.locator('.chat-transcript')).toContainText('no model or tools were invoked')
  const leases = await api<WorkerLease[]>('/worker-leases?workerId=' + identity.id)
  expect(leases).toHaveLength(1)
  expect(leases[0].state).toBe('FINISHED')
  const runId = leases[0].runId
  expect((await api<ManagedRun>('/runs/' + runId)).run.state).toBe('SUCCEEDED')
  await openSettings(page, 'workers')
  const lease = panel.locator('.remote-lease[data-lease="' + leases[0].id + '"]')
  await expect(lease).toHaveAttribute('data-state','FINISHED')
  await expect(lease).toContainText('Stopped processes confirmed')
  await lease.getByRole('button',{name:'Open run',exact:true}).click()
  // Settings retain the hidden workspace DOM; its old status is not navigation completion.
  const openedRun = page.locator('.run-detail')
  await expect(openedRun).toBeVisible()
  await expect(openedRun.locator('.detail-meta>code').first()).toHaveText(runId)
  await expect(page.locator('.run-detail>.section-title').first()).toContainText('Succeeded')
  await openSettings(page, 'workers')
  page.once('dialog', dialog => dialog.accept())
  await panel.getByRole('button',{name:'Revoke worker',exact:true}).click()
  await expect(panel.locator('.remote-worker-detail')).toHaveAttribute('data-revoked','true')
  await expect(panel).toContainText('Revocation alone does not confirm that remote processes have stopped')
  await expect(panel.getByRole('button',{name:'Create remote session',exact:true})).toBeDisabled()
  await setPreferences(page, { language: 'zh' })
  await expect(panel.getByRole('heading',{name:'远程 Worker',exact:true})).toBeVisible()
  await expect(panel).toContainText('撤销身份本身不能证明远程进程已经停止')
  await page.screenshot({path:test.info().outputPath('m8-remote-worker-zh.png'),fullPage:true})
  await page.setViewportSize({width:390,height:844})
  await hideSidebar(page)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  expect(errors).toEqual([])
})
