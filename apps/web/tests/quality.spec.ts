import { hideSidebar, openAppearance, closeAppearance, setPreferences } from './support/navigation'
import { test, expect, type Locator, type Page } from '@playwright/test'
import { spawn, type ChildProcess } from 'node:child_process'
import { mkdtemp, mkdir, rm } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { once } from 'node:events'
import { serverJar } from './support/server'
import type { Session } from '../src/api'

let server: ChildProcess | undefined
let temporary: string, base: string, workspace: string
let session: Session, log = ''

async function api<T>(path: string, body?: unknown): Promise<T> {
  const response = await fetch(base + '/api/v1' + path, body === undefined ? {} : {
    method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)
  })
  if (!response.ok) throw new Error('Fixture API failed: ' + path + ' ' + response.status)
  return response.json()
}
test.beforeAll(async () => {
  temporary = await mkdtemp(join(tmpdir(),'execvori-quality-browser-'))
  workspace = join(temporary,'private-workspace')
  await mkdir(workspace)
  server = spawn('java',['-jar',serverJar,'--server.address=127.0.0.1','--server.port=0','--execvori.database.path=' + join(temporary,'quality.db')],{stdio:['ignore','pipe','pipe']})
  server.stdout?.on('data',chunk => { log += chunk.toString() })
  server.stderr?.on('data',chunk => { log += chunk.toString() })
  const started = Date.now()
  let ready = false
  while (Date.now() - started < 45_000) {
    if (server.exitCode !== null) throw new Error('Server exited: ' + log)
    const port = log.match(/Netty started on port (\d+)/)?.[1]
    if (port) {
      base = 'http://127.0.0.1:' + port
      try { const health = await fetch(base + '/actuator/health'); if (health.ok && (await health.json()).status === 'UP') { ready = true; break } } catch { /* startup */ }
    }
    await new Promise(resolve => setTimeout(resolve,150))
  }
  if (!ready) throw new Error('Server not ready: ' + log)
  const project = await api<{id:string}>('/projects',{name:'Quality workspace',workspace})
  session = await api<Session>('/sessions',{projectId:project.id,runtimeId:'stub'})
})
test.afterAll(async () => {
  if (server && server.exitCode === null && server.signalCode === null) {
    const done = once(server,'exit')
    server.kill('SIGTERM')
    const timeout = setTimeout(() => server?.kill('SIGKILL'),10_000)
    try { await done } finally { clearTimeout(timeout) }
  }
  if (temporary) await rm(temporary,{recursive:true,force:true})
})

test('system language order, live changes, explicit overrides and appearance synchronize without sharing authentication', async ({browser}) => {
  const context = await browser.newContext({locale:'zh-HK',colorScheme:'dark'})
  await context.addInitScript(() => Object.defineProperty(navigator,'languages',{configurable:true,get:() => ['fr-FR','zh-HK','en-US']}))
  const page = await context.newPage(), second = await context.newPage()
  const errors: string[] = []
  page.on('pageerror',error => errors.push(error.message))
  try {
    await page.goto(base); await second.goto(base)
    await expect(page.locator('html')).toHaveAttribute('lang','zh-CN')
    await openAppearance(page)
    await expect(page.getByRole('combobox',{name:'语言',exact:true})).toHaveValue('system')
    await closeAppearance(page)
    await expect(page.locator('html')).toHaveAttribute('data-theme','system')
    expect(await page.evaluate(() => getComputedStyle(document.documentElement).colorScheme)).toBe('dark')
    await page.getByRole('button',{name:/Quality workspace/}).click()
    const chineseDate = await page.evaluate(value => new Intl.DateTimeFormat('zh-CN',{dateStyle:'medium',timeStyle:'medium'}).format(new Date(value)),session.createdAt)
    await expect(page.locator('.sidebar .nav-item').filter({hasText:'stub ·'})).toContainText(chineseDate)
    await setPreferences(page, { language: 'en' })
    await expect(second.locator('html')).toHaveAttribute('lang','en')
    const englishDate = await page.evaluate(value => new Intl.DateTimeFormat('en-US',{dateStyle:'medium',timeStyle:'medium'}).format(new Date(value)),session.createdAt)
    await expect(page.locator('.sidebar .nav-item').filter({hasText:'stub ·'})).toContainText(englishDate)
    await setPreferences(page, { theme: 'black' })
    await expect(second.locator('html')).toHaveAttribute('data-theme','black')
    await page.reload()
    await openAppearance(page)
    await expect(page.getByRole('combobox',{name:'Language',exact:true})).toHaveValue('en')
    await closeAppearance(page)
    await expect(page.locator('html')).toHaveAttribute('data-theme','black')
    await page.evaluate(() => { Object.defineProperty(navigator,'languages',{configurable:true,get:() => ['zh-CN']}); window.dispatchEvent(new Event('languagechange')) })
    await expect(page.locator('html')).toHaveAttribute('lang','en')
    await setPreferences(page, { language: 'system' })
    await expect(page.locator('html')).toHaveAttribute('lang','zh-CN')
    await page.evaluate(() => { Object.defineProperty(navigator,'languages',{configurable:true,get:() => ['en-GB','zh-CN']}); window.dispatchEvent(new Event('languagechange')) })
    await expect(page.locator('html')).toHaveAttribute('lang','en')
    expect(await page.evaluate(() => Object.keys(localStorage).sort())).toEqual(['execvori.locale','execvori.theme'])
    await second.evaluate(() => localStorage.clear())
    await expect(page.locator('html')).toHaveAttribute('data-theme','system')
    await page.emulateMedia({colorScheme:'light'})
    expect(await page.evaluate(() => getComputedStyle(document.documentElement).colorScheme)).toBe('light')
    await second.evaluate(() => { localStorage.setItem('execvori.locale','unsupported'); localStorage.setItem('execvori.theme','unsupported') })
    await openAppearance(page)
    await expect(page.getByRole('combobox',{name:'Language',exact:true})).toHaveValue('system')
    await expect(page.getByRole('combobox',{name:'Theme',exact:true})).toHaveValue('system')
    await closeAppearance(page)
    expect(errors).toEqual([])
  } finally { await context.close() }
})

test('blocked browser storage keeps preferences usable for the current page', async ({browser}) => {
  const context = await browser.newContext({locale:'en-US'})
  await context.addInitScript(() => {
    Storage.prototype.getItem = () => { throw new DOMException('Storage blocked','SecurityError') }
    Storage.prototype.setItem = () => { throw new DOMException('Storage blocked','SecurityError') }
  })
  const page = await context.newPage(), errors: string[] = []
  page.on('pageerror',error => errors.push(error.message))
  try {
    await page.goto(base)
    await setPreferences(page, { language: 'zh' })
    await expect(page.getByRole('heading',{name:'项目',exact:true})).toBeVisible()
    await setPreferences(page, { theme: 'black' })
    await expect(page.locator('html')).toHaveAttribute('data-theme','black')
    await page.reload()
    await openAppearance(page)
    await expect(page.getByRole('combobox',{name:'Language',exact:true})).toHaveValue('system')
    await closeAppearance(page)
    expect(errors).toEqual([])
  } finally { await context.close() }
})

function luminance(color: string) {
  if (!/^#(?:[0-9a-f]{3}|[0-9a-f]{6})$/i.test(color) || ![4,7].includes(color.length)) throw new Error('Unsupported theme color: ' + color)
  const value = color.slice(1)
  const hex = value.length === 3 ? [...value].map(channel => channel + channel).join('') : value
  const channels = [0,2,4].map(offset => parseInt(hex.slice(offset,offset+2),16)/255).map(value => value <= .04045 ? value/12.92 : ((value+.055)/1.055)**2.4)
  return channels[0]*.2126 + channels[1]*.7152 + channels[2]*.0722
}
function contrast(a: string,b: string) { const x=luminance(a), y=luminance(b); return (Math.max(x,y)+.05)/(Math.min(x,y)+.05) }
async function checkTheme(page: Page) {
  const colors = await page.evaluate(() => {
    const style=getComputedStyle(document.documentElement)
    return Object.fromEntries(['ink','muted','accent','accent-ink','warning','danger','panel','side','selected'].map(key => [key,style.getPropertyValue('--'+key).trim()]))
  })
  for (const text of ['ink','muted','accent','warning','danger']) for (const background of ['panel','side','selected']) {
    expect(contrast(colors[text],colors[background]),text + ' on ' + background).toBeGreaterThanOrEqual(4.5)
  }
  expect(contrast(colors['accent-ink'],colors.accent),'primary button text').toBeGreaterThanOrEqual(4.5)
}

async function checkAboutControls(dialog:Locator) {
  // Do not scroll the controls into view: the header/footer must stay fully visible on their own.
  const controls=dialog.locator('.about-heading button, .about-actions button')
  await expect(controls).toHaveCount(3)
  for(const control of await controls.all()) {
    await expect(control).toBeInViewport({ratio:1})
  }
}

test('local product information is fetched on demand, copies only declared metadata and stays usable in four themes and Chinese mobile', async ({page,context}) => {
  const errors: string[] = [], requests: string[] = []
  page.on('pageerror',error => errors.push(error.message))
  page.on('request',request => { if (new URL(request.url()).pathname === '/api/v1/system/info') requests.push(request.url()) })
  await context.grantPermissions(['clipboard-read','clipboard-write'])
  await page.goto(base)
  const about = page.getByRole('button',{name:'About',exact:true})
  await expect(about).toBeVisible()
  expect(requests).toHaveLength(0)
  await about.focus(); await page.keyboard.press('Enter')
  let dialog = page.getByRole('dialog',{name:'About EX Pilot',exact:true})
  await expect(dialog.locator('[data-info="version"]')).toContainText('0.17.0')
  await expect(dialog.locator('[data-info="data"]')).toContainText('v14')
  await checkAboutControls(dialog)
  expect(requests).toHaveLength(1)
  await expect(dialog.getByRole('button',{name:'Close About',exact:true})).toBeFocused()
  await page.keyboard.press('Shift+Tab')
  await expect(dialog.getByRole('button',{name:'Refresh',exact:true})).toBeFocused()
  await page.keyboard.press('Tab')
  await expect(dialog.getByRole('button',{name:'Close About',exact:true})).toBeFocused()
  // The actual server response is retained, with an extra field that must never be copied.
  await page.route('**/api/v1/system/info',async route => {
    const response=await route.fetch(), json=await response.json()
    await route.fulfill({response,json:{...json,workspacePath:workspace,credential:'must-not-copy-this-fixture-secret'}})
  },{times:1})
  await dialog.getByRole('button',{name:'Refresh',exact:true}).click()
  await expect(dialog.getByRole('button',{name:'Copy diagnostic summary',exact:true})).toBeEnabled()
  await dialog.getByRole('button',{name:'Copy diagnostic summary',exact:true}).click()
  await expect(dialog.getByRole('status')).toHaveText('Diagnostic summary copied')
  const copied = await page.evaluate(() => navigator.clipboard.readText())
  const metadata = JSON.parse(copied)
  expect(Object.keys(metadata).sort()).toEqual(['buildRevision','channel','database','javaVersion','milestone','osArchitecture','osName','product','updates','version'])
  expect(metadata.database.compatibility).toBe('CURRENT')
  expect(metadata.updates).toEqual({mode:'MANUAL',signed:false})
  expect(copied).not.toContain(workspace)
  expect(copied).not.toContain('must-not-copy-this-fixture-secret')
  await page.keyboard.press('Escape')
  await expect(dialog).toHaveCount(0)
  await expect(about).toBeFocused()
  for (const theme of ['black','gray','white','soft']) {
    await setPreferences(page, { theme })
    await checkTheme(page)
    await about.click()
    dialog = page.getByRole('dialog',{name:'About EX Pilot',exact:true})
    await expect(dialog.locator('[data-info="data"]')).toContainText('v14')
    await checkAboutControls(dialog)
    await page.screenshot({path:test.info().outputPath('m11-about-en-' + theme + '.png'),fullPage:true})
    await page.keyboard.press('Escape')
  }
  await setPreferences(page, { language: 'zh' })
  await page.setViewportSize({width:390,height:844})
  await hideSidebar(page)
  await page.getByRole('button',{name:'关于',exact:true}).click()
  dialog = page.getByRole('dialog',{name:'关于 EX Pilot',exact:true})
  await expect(dialog.locator('[data-info="data"]')).toContainText('与当前应用兼容')
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  expect(await dialog.evaluate(element => element.scrollWidth <= element.clientWidth)).toBe(true)
  await checkAboutControls(dialog)
  await dialog.locator('.about-summary summary').click()
  await dialog.locator('.about-content').evaluate(element=>{element.scrollTop=element.scrollHeight})
  await checkAboutControls(dialog)
  await dialog.locator('.about-content').evaluate(element=>{element.scrollTop=0})
  await page.screenshot({path:test.info().outputPath('m11-about-zh-soft-mobile.png'),fullPage:true})
  await dialog.getByRole('button',{name:'关闭关于窗口',exact:true}).click()
  await expect(page.getByRole('button',{name:'关于',exact:true})).toBeFocused()
  expect(errors).toEqual([])
})

test('failed or malformed product metadata stays a visible retryable read error', async ({page}) => {
  const errors: string[] = []
  page.on('pageerror',error => errors.push(error.message))
  await page.goto(base)
  await page.route('**/api/v1/system/info',route => route.fulfill({status:503,contentType:'application/json',body:'{}'}),{times:1})
  await page.getByRole('button',{name:'About',exact:true}).click()
  const dialog=page.getByRole('dialog',{name:'About EX Pilot',exact:true})
  await expect(dialog.getByRole('alert')).toContainText('could not be loaded')
  await expect(dialog.getByRole('button',{name:'Copy diagnostic summary',exact:true})).toBeDisabled()
  await page.route('**/api/v1/system/info',route => route.fulfill({status:200,contentType:'application/json',body:'{"product":"malformed"}'}),{times:1})
  await dialog.getByRole('button',{name:'Refresh',exact:true}).click()
  await expect(dialog.getByRole('alert')).toContainText('could not be loaded')
  await expect(dialog.getByRole('button',{name:'Copy diagnostic summary',exact:true})).toBeDisabled()
  await dialog.getByRole('button',{name:'Refresh',exact:true}).click()
  await expect(dialog.locator('[data-info="version"]')).toContainText('0.17.0')
  await expect(dialog.getByRole('alert')).toHaveCount(0)
  await page.keyboard.press('Escape')
  expect(errors).toEqual([])
})
