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
  const jar = resolve('../../execvori-server/target/execvori-server-0.3.0-SNAPSHOT.jar')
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

test('native browser approves a real synthetic file and replays model usage and completion', async ({page}) => {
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
  await page.getByLabel('Language').selectOption('en')
  await expect(page.locator('.runtime-row').filter({hasText: 'native-api'})).toContainText(endpoint)
  await page.getByRole('button', {name: 'New project', exact: true}).first().click()
  await page.getByLabel('Project name').fill('Native browser acceptance')
  await page.getByLabel('Absolute workspace path').fill(workspace)
  await page.getByRole('button', {name: 'Create', exact: true}).click()
  await page.getByRole('button', {name: 'Authorize workspace', exact: true}).click()
  await page.locator('form.notice input').fill(workspace)
  await page.locator('form.notice').getByRole('button', {name: 'Authorize workspace', exact: true}).click()
  await page.getByRole('button', {name: 'New session', exact: true}).first().click()
  await page.locator('.form-stack').getByRole('combobox').selectOption('native-api')
  await page.getByRole('button', {name: 'Create', exact: true}).click()
  await expect(page.locator('.composer')).toContainText('sends your prompt and tool results')
  await page.getByPlaceholder('What should the agent do?').fill('Write the synthetic native browser result')
  await page.getByRole('button', {name: 'Start run', exact: true}).click()
  await expect(page.locator('.approval')).toContainText('PENDING', {timeout: 15_000})
  await expect(page.locator('.approval')).toContainText('native-result.txt')
  await expect(page.locator('.approval')).toContainText(resultText.trim())
  await expect(readFile(join(workspace, 'native-result.txt'), 'utf8')).rejects.toThrow()
  page.once('dialog', dialog => dialog.accept())
  await page.getByRole('button', {name: 'Approve', exact: true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded', {timeout: 15_000})
  await expect(page.locator('.event').filter({hasText: 'MODEL_USAGE'})).toHaveCount(2)
  await expect(page.locator('.event').filter({hasText: 'RUN_FINISHED'})).toHaveCount(1)
  expect(await readFile(join(workspace, 'native-result.txt'), 'utf8')).toEqual(resultText)
  expect(requests).toHaveLength(2)
  expect(requests[1].messages.some(message => message.role === 'tool' && message.tool_call_id === 'browser-write'
    && message.content?.includes('native-result.txt'))).toBe(true)
  expect(fixtureErrors).toEqual([])
  await page.reload()
  await page.getByRole('button', {name: /Native browser acceptance/}).click()
  await page.getByRole('button', {name: /native-api ·/}).click()
  await page.getByRole('button', {name: /Write the synthetic native browser result/}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded')
  await expect(page.locator('.event').filter({hasText: 'MODEL_USAGE'})).toHaveCount(2)
  await page.screenshot({path: test.info().outputPath('native-console-approval-result.png'), fullPage: true})
  expect(pageErrors).toEqual([])
})
