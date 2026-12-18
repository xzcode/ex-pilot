import { setPreferences, openSettings, openProjectTool, showInspector, showRuntimeDetails } from './support/navigation'
import { serverJar } from './support/server'
import { rejectNextSubmissionCapability } from './support/submissions'
import { test, expect } from '@playwright/test'
import { spawn, execFileSync, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm, writeFile, readFile } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { resolve, join } from 'node:path'
import { once } from 'node:events'
import { createServer, type Server } from 'node:http'

// A loopback protocol fixture exercises the native harness, real files and real browser controls.
// It does not call a provider, and its completion text is not an independent model acceptance.
let server: ChildProcess | undefined
let model: Server | undefined
let temporary: string
let workspace: string
let base: string
let endpoint: string
let log = ''
const requests: Array<{messages: Array<{role: string; content?: string; tool_call_id?: string}>}> = []
const fixtureErrors: string[] = []
const resultText = 'Verified by the local browser fixture.\n'

test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(), 'execvori-native-browser-'))
  const gitConfig = join(temporary, 'gitconfig')
  await writeFile(gitConfig, '')
  const env = { ...process.env, GIT_CONFIG_NOSYSTEM: '1', GIT_CONFIG_GLOBAL: gitConfig, GIT_CONFIG_COUNT: '0' }
  workspace = join(temporary, 'workspace')
  await mkdir(workspace)
  execFileSync('git', ['-C', workspace, 'init'], {stdio: 'ignore', env})
  model = createServer(async (request, response) => {
    try {
      if (request.method !== 'POST' || request.url !== '/v1/chat/completions' || request.headers.authorization) {
        throw new Error('Unexpected fixture request route or authorization header')
      }
      const chunks: Buffer[] = []
      for await (const chunk of request) chunks.push(Buffer.from(chunk))
      const body = JSON.parse(Buffer.concat(chunks).toString('utf8'))
      if (body.model !== 'native-browser-fixture' || body.stream !== true || body.stream_options?.include_usage !== true) {
        throw new Error('Expected streamed fixture model request and usage')
      }
      requests.push(body)
      if (requests.length > 2) throw new Error('Unexpected repeated model request')
      const first = requests.length === 1
      const common = {id: 'browser-fixture-' + requests.length, object: 'chat.completion.chunk', created: 1, model: body.model}
      const delta = first
        ? {role: 'assistant', tool_calls: [{index: 0, id: 'browser-write', type: 'function', function: {
          name: 'write_file', arguments: JSON.stringify({path: 'native-result.txt', content: resultText})
        }}]}
        : {role: 'assistant', content: 'The approved file was written by the local native harness.'}
      const frames = [
        {...common, choices: [{index: 0, delta, finish_reason: null}]},
        {...common, choices: [{index: 0, delta: {}, finish_reason: first ? 'tool_calls' : 'stop'}]},
        {...common, choices: [], usage: {prompt_tokens: 20, completion_tokens: 10, total_tokens: 30}}
      ]
      response.writeHead(200, {'Content-Type': 'text/event-stream', 'Cache-Control': 'no-store'})
      response.end(frames.map(frame => 'data: ' + JSON.stringify(frame) + '\n\n').join('') + 'data: [DONE]\n\n')
    } catch (error) {
      fixtureErrors.push(error instanceof Error ? error.message : String(error))
      response.writeHead(500).end()
    }
  })
  model.listen(0, '127.0.0.1')
  await once(model, 'listening')
  const address = model.address()
  if (!address || typeof address === 'string') throw new Error('Fixture did not acquire a loopback port')
  endpoint = 'http://127.0.0.1:' + address.port + '/v1/chat/completions'
  const jar = serverJar
  server = spawn('java', ['-jar', jar, '--server.address=127.0.0.1', '--server.port=0',
    '--execvori.database.path=' + join(temporary, 'browser.db'), '--execvori.native-api.enabled=true',
    '--execvori.native-api.endpoint=' + endpoint, '--execvori.native-api.model=native-browser-fixture',
    '--execvori.native-api.allow-loopback-http=true', '--execvori.native-api.api-key-environment='],
  {stdio: ['ignore', 'pipe', 'pipe'], env})
  server.stdout?.on('data', chunk => { log += chunk.toString() })
  server.stderr?.on('data', chunk => { log += chunk.toString() })
  const started = Date.now()
  while (Date.now() - started < 45_000) {
    if (server.exitCode !== null) throw new Error('Native browser server exited: ' + log)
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
  throw new Error('Native browser server not ready: ' + log)
})

test.afterAll(async () => {
  if (server && server.exitCode === null && server.signalCode === null) {
    const done = once(server, 'exit')
    server.kill('SIGTERM')
    const timeout = setTimeout(() => server?.kill('SIGKILL'), 10_000)
    try { await done } finally { clearTimeout(timeout) }
  }
  if (model) await new Promise<void>(resolve => model!.close(() => resolve()))
  if (temporary) await rm(temporary, {recursive: true, force: true})
})

test('native browser pauses after an approved write, resumes once after a lost response, and replays usage', async ({page}) => {
  const statuses = await (await fetch(base + '/api/v1/runtimes/status')).json()
  const native = statuses.find((runtime: {id: string}) => runtime.id === 'native-api')
  if (!native?.available) {
    expect(native?.available).toBe(false)
    expect(native?.message).toContain('POSIX')
    test.skip(true, 'Observed unavailable POSIX SecureDirectoryStream file profile; no native execution claimed.')
  }
  const pageErrors: string[] = []
  page.on('pageerror', error => pageErrors.push(error.message))
  await page.goto(base)
  await setPreferences(page, { language: 'en' })
  // Runtime diagnostics now live in Agent workbench, not the project sidebar.
  await openSettings(page, 'workbench')
  await page.locator('.runtimes > summary').click()
  await expect(page.locator('.runtime-row').filter({hasText: 'native-api'})).toContainText(endpoint)
  await page.getByTestId('open-settings').click()
  await expect(page.locator('.settings-navigation')).not.toBeVisible()
  await page.getByRole('button', {name: 'New project', exact: true}).first().click()
  await page.getByLabel('Project name').fill('Native browser acceptance')
  await page.getByLabel('Absolute workspace path').fill(workspace)
  await page.getByRole('button', {name: 'Create', exact: true}).click()
  await openProjectTool(page, 'workspace')
  await page.getByRole('button', {name: 'Authorize workspace', exact: true}).click()
  await page.locator('form.notice input').fill(workspace)
  await page.locator('form.notice').getByRole('button', {name: 'Authorize workspace', exact: true}).click()
  await page.getByRole('button', {name: 'New session', exact: true}).first().click()
  await page.locator('.form-stack').getByRole('combobox').selectOption('native-api')
  await page.getByRole('button', {name: 'Create', exact: true}).click()
  await showRuntimeDetails(page)
  await expect(page.locator('.composer')).toContainText('sends your prompt and tool results')
  await page.getByPlaceholder('What should the agent do?').fill('Write the synthetic native browser result')
  await page.getByRole('button', {name: 'Start run', exact: true}).click()
  await expect(page.locator('.approval')).toHaveAttribute('data-status','PENDING', {timeout: 15_000})
  await expect(page.locator('.approval')).toContainText('native-result.txt')
  await expect(page.locator('.approval')).toContainText(resultText.trim())
  await expect(readFile(join(workspace, 'native-result.txt'), 'utf8')).rejects.toThrow()
  await showInspector(page)
  const sourceRunId = (await page.locator('.run-detail .inspector-overview > .detail-meta code').textContent())!
  await page.getByRole('button', {name: 'Pause at checkpoint', exact: true}).click()
  await expect(page.locator('.checkpoint-panel')).toContainText('Pause requested')
  await expect(page.getByRole('button', {name: 'Pause at checkpoint', exact: true})).toBeDisabled()
  page.once('dialog', dialog => dialog.accept())
  await page.getByRole('button', {name: 'Approve', exact: true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Paused', {timeout: 15_000})
  expect(await readFile(join(workspace, 'native-result.txt'), 'utf8')).toEqual(resultText)
  expect(requests).toHaveLength(1)
  const paused = await (await fetch(base + '/api/v1/runs/' + sourceRunId + '/checkpoint')).json()
  expect(paused.checkpoint.revision).toBeGreaterThan(0)
  expect(paused.pendingOperation).toBeNull()
  expect(paused.recoverable).toBe(false)
  expect(paused.checkpoint.content).toBeUndefined()
  await expect(page.getByRole('button', {name: 'Resume from checkpoint', exact: true})).toBeDisabled()
  await page.getByLabel('I have verified that the provider and all child tools from this run have stopped.').check()
  await page.getByRole('button', {name: 'Reconcile stopped execution', exact: true}).click()
  await expect(page.locator('.checkpoint-panel .section-title')).toContainText('Ready to resume')
  await expect(page.getByRole('button', {name: 'Resume from checkpoint', exact: true})).toBeDisabled()
  await page.getByLabel('I have reviewed the current workspace and want to continue from this checkpoint.').check()

  // Deliver the first resume request to the actual server, then discard only its response.
  // Reloading and explicitly checking that submission must return the same child attempt.
  const resumeRequests: Array<{key: string | undefined; body: string | null}> = []
  let resumedRunId = ''
  page.on('request', request => {
    if (request.method() === 'POST' && request.url().endsWith('/runs/' + sourceRunId + '/resume')) {
      resumeRequests.push({key:request.headers()['idempotency-key'], body:request.postData()})
    }
  })
  await page.evaluate(sourceId => {
    const send = window.fetch.bind(window)
    const fixture = window as Window & {acceptedResumeId?: string}
    let discarded = false
    window.fetch = async (...arguments_) => {
      // Keep the real browser transport and Fetch Metadata; only the application's response is lost.
      const response = await send(...arguments_)
      const input = arguments_[0]
      const url = input instanceof Request ? input.url : String(input)
      if (!discarded && url.endsWith('/runs/' + sourceId + '/resume') && response.ok) {
        discarded = true
        fixture.acceptedResumeId = (await response.clone().json()).run.id
        throw new TypeError('Synthetic response loss after the server accepted the resume request')
      }
      return response
    }
  }, sourceRunId)
  await page.getByRole('button', {name: 'Resume from checkpoint', exact: true}).click()
  await expect(page.locator('.pending-submission')).toContainText('Submission response unconfirmed')
  resumedRunId = await page.evaluate(() => (window as Window & {acceptedResumeId?: string}).acceptedResumeId ?? '')
  expect(resumedRunId).toMatch(/^[0-9a-f-]{36}$/)
  // Polling may already know the accepted child while the original response remains unconfirmed.
  // Both legitimate views must prevent a second resume; reading the matching child is not another submission.
  await expect.poll(()=>page.locator('.checkpoint-panel').evaluate((panel,childId)=>{
    const resume=panel.querySelectorAll<HTMLButtonElement>('.checkpoint-resume button')
    const continuation=Array.from(panel.querySelectorAll('button')).filter(button=>
      button.textContent?.trim()==='Open continuation · '+childId.slice(0,8))
    return resume.length===1 ? resume[0]!.disabled : resume.length===0&&continuation.length===1
  },resumedRunId)).toBe(true)
  await expect(page.locator('.checkpoint-resume button:enabled')).toHaveCount(0)
  await expect(page.locator('.pending-submission')).toBeVisible()
  await page.reload()
  await expect(page.locator('.pending-submission')).toBeVisible()
  await rejectNextSubmissionCapability(page, base + '/api/v1/runs/' + sourceRunId + '/resume',
    () => page.getByRole('button', {name: 'Check submission', exact: true}).click())
  await expect(page.locator('.pending-submission')).toBeVisible()
  await page.getByRole('button', {name: 'Check submission', exact: true}).click()
  await expect(page.locator('.pending-submission')).toHaveCount(0)
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded', {timeout: 15_000})
  await expect(page.locator('.run-detail .inspector-overview > .detail-meta code')).toHaveText(resumedRunId)
  await showInspector(page, 'activity')
  await expect(page.locator('.event').filter({hasText: 'MODEL_USAGE'})).toHaveCount(1)
  await expect(page.locator('.event').filter({hasText: 'MODEL_USAGE'})).toContainText('"cumulativeTokens": 60')
  await expect(page.locator('.event').filter({hasText: 'RUN_RESUMED'})).toHaveCount(1)
  await expect(page.locator('.event').filter({hasText: 'RUN_FINISHED'})).toHaveCount(1)
  await expect(page.locator('.approval')).toHaveCount(0)
  expect(await readFile(join(workspace, 'native-result.txt'), 'utf8')).toEqual(resultText)
  expect(requests).toHaveLength(2)
  expect(resumeRequests).toHaveLength(3)
  expect(resumeRequests[0].key).toMatch(/^[0-9a-f-]{36}$/)
  expect(resumeRequests[0]).toEqual(resumeRequests[1])
  expect(resumeRequests[0]).toEqual(resumeRequests[2])
  const sourceApprovals = await (await fetch(base + '/api/v1/runs/' + sourceRunId + '/approvals')).json()
  expect(sourceApprovals).toHaveLength(1)
  expect(sourceApprovals[0].status).toBe('APPROVED')
  const sourceCheckpoint = await (await fetch(base + '/api/v1/runs/' + sourceRunId + '/checkpoint')).json()
  expect(sourceCheckpoint.resumedRunId).toBe(resumedRunId)
  expect(sourceCheckpoint.recoverable).toBe(false)
  expect(requests[1].messages.some(message => message.role === 'tool' && message.tool_call_id === 'browser-write'
    && message.content?.includes('native-result.txt'))).toBe(true)
  expect(fixtureErrors).toEqual([])
  await page.reload()
  await page.getByRole('button', {name: /Native browser acceptance/}).click()
  await page.getByRole('button', {name: /native-api ·/}).click()
  await page.locator('.run-item').filter({hasText:resumedRunId.slice(0,8)}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded')
  await showInspector(page, 'activity')
  await expect(page.locator('.event').filter({hasText: 'MODEL_USAGE'})).toHaveCount(1)
  await page.screenshot({path: test.info().outputPath('native-checkpoint-resume-result.png'), fullPage: true})
  expect(pageErrors).toEqual([])
})
