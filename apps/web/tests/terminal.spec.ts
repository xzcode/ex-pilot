import {test,expect} from '@playwright/test'
import {spawn,type ChildProcess} from 'node:child_process'
import {mkdtemp,mkdir,realpath,rm} from 'node:fs/promises'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import {once} from 'node:events'
import {serverJar} from './support/server'
import type {Project,Session,TerminalLease} from '../src/api'

let server:ChildProcess|undefined,folder:string,base='',log='',workspace:string,project:Project,session:Session
async function api<T>(path:string,body?:unknown):Promise<T>{
  const r=await fetch(base+'/api/v1'+path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
  if(!r.ok)throw new Error('Terminal fixture '+path+': '+r.status+' '+await r.text())
  return r.json()
}
test.beforeAll(async()=>{
  folder=await mkdtemp(join(tmpdir(),'ex-pilot-terminal-browser-'))
  await mkdir(join(folder,'workspace'));workspace=await realpath(join(folder,'workspace'))
  server=spawn('java',['-jar',serverJar,'--server.address=127.0.0.1','--server.port=0','--execvori.database.path='+join(folder,'state.db'),'--execvori.terminal.enabled=true'],{stdio:['ignore','pipe','pipe']})
  server.stdout?.on('data',chunk=>log+=chunk.toString());server.stderr?.on('data',chunk=>log+=chunk.toString())
  const deadline=Date.now()+45000
  while(Date.now()<deadline){
    if(server.exitCode!==null)throw new Error('Terminal server exited: '+log)
    const port=log.match(/Netty started on port (\d+)/)?.[1]
    if(port){const url='http://127.0.0.1:'+port;try{if((await fetch(url+'/actuator/health')).ok){base=url;break}}catch{/* startup */}}
    await new Promise(resolve=>setTimeout(resolve,150))
  }
  if(!base)throw new Error('Terminal server not ready: '+log)
  project=await api<Project>('/projects',{name:'Terminal browser workspace',workspace})
  await api('/projects/'+project.id+'/execution-authorization',{workspace,authorized:true})
  session=await api<Session>('/sessions',{projectId:project.id,runtimeId:'stub'})
})
test.afterAll(async()=>{
  if(server&&server.exitCode===null&&server.signalCode===null){const done=once(server,'exit');server.kill('SIGTERM');const force=setTimeout(()=>server?.kill('SIGKILL'),15000);try{await done}finally{clearTimeout(force)}}
  if(folder)await rm(folder,{recursive:true,force:true})
})
test('real xterm renderer sends keyboard bytes to a local PTY and retains ownership until review',async({page})=>{
  test.skip(process.platform==='win32','The live terminal owner currently requires a verified Unix profile')
  const violations:string[]=[]
  await page.addInitScript(()=>{(window as any).__terminalStyleViolations=[];document.addEventListener('securitypolicyviolation',event=>{
    if(event.violatedDirective.startsWith('style-src'))(window as any).__terminalStyleViolations.push(event.violatedDirective)
  })})
  page.on('pageerror',error=>violations.push(error.message))
  await page.setViewportSize({width:1440,height:900});await page.goto(base)
  await page.locator('.sidebar .nav-item').filter({hasText:'Terminal browser workspace'}).click()
  await page.getByTestId('open-project-tools').click()
  await page.getByTestId('open-workspace-terminal').click()
  const panel=page.getByRole('region',{name:'Terminal',exact:true})
  const surface=panel.getByTestId('terminal-surface')
  const start=panel.getByTestId('terminal-start')
  await expect(start).toBeDisabled()
  await panel.getByLabel('I understand this opens an unrestricted local shell in the authorized workspace.').check()
  await expect(start).toBeEnabled()
  await start.click()
  await expect(panel.getByTestId('terminal-state')).toContainText('Interactive shell connected',{timeout:20000})
  await expect(surface.locator('.xterm-rows')).toContainText('EX Pilot',{timeout:10000})
  const input=surface.locator('.xterm-helper-textarea')
  await input.focus()
  await page.keyboard.type("printf 'UI-%s\\n' 'PTY'")
  await page.keyboard.press('Enter')
  await expect(surface.locator('.xterm-rows')).toContainText('UI-PTY',{timeout:12000})
  // xterm dynamically-generated CSS must work without relaxing script or style CSP.
  expect(await page.evaluate(()=>(window as any).__terminalStyleViolations)).toEqual([])
  const styleCount=await surface.locator('style').count()
  expect(styleCount).toBeGreaterThan(0)
  expect(await surface.locator('style').evaluateAll(nodes=>nodes.every(node=>!!(node as HTMLStyleElement).sheet))).toBe(true)
  const leases=await api<TerminalLease[]>('/projects/'+project.id+'/terminals')
  expect(leases.filter(value=>value.state==='ACTIVE')).toHaveLength(1)
  const rejected=await fetch(base+'/api/v1/runs',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({sessionId:session.id,prompt:'Must not dispatch while terminal owns workspace',scenario:'normal'})})
  expect(rejected.status).toBe(409)
  await panel.getByTestId('terminal-stop').click()
  await expect(panel.getByTestId('terminal-state')).toContainText('Review required',{timeout:15000})
  await expect(panel.getByText('Observed local root, streams and known children have stopped.')).toBeVisible({timeout:15000})
  await expect(panel.getByTestId('terminal-reconcile')).toBeDisabled()
  await panel.getByLabel('I have confirmed all terminal processes stopped and reviewed workspace effects.').check()
  await panel.getByTestId('terminal-reconcile').click()
  await expect(start).toBeVisible()
  expect((await api<TerminalLease[]>('/projects/'+project.id+'/terminals')).filter(value=>value.state!=='RELEASED')).toHaveLength(0)
  expect(violations).toEqual([])
})
