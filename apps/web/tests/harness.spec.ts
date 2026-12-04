import { setPreferences, openProjectTool, showInspector, showSidebar } from './support/navigation'
import { test,expect,type Page } from '@playwright/test'
import { spawn,execFileSync,type ChildProcess } from 'node:child_process'
import { mkdtemp,mkdir,writeFile,rm } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { once } from 'node:events'
import { createServer,type Server } from 'node:http'
import { serverJar } from './support/server'
import { rejectNextSubmissionCapability } from './support/submissions'
import type { ManagedRun,Session } from '../src/api'
import type { ContextStart,MemoryCatalog,MemoryChange } from '../src/harness'
import type { WorkbenchSnapshot } from '../src/workbench'

test.describe.configure({mode:'serial'})

// Actual packaged HTTP, SQLite, reviewed snapshots and native fixture tools. No real provider.
let server:ChildProcess|undefined,modelServer:Server|undefined
let temporary:string,workspace:string,base:string,endpoint:string,log='',projectId='',otherProjectId=''
let stub:Session,native:Session,memoryId=''
const memoryText='M15 private memory fixture: use the Zephyr-15 project convention.'
const fixtureKey='m15-browser-fixture-key-not-a-real-credential'
const task='Inspect fixture.md using the selected project convention.'
const requests:{model:string;messages:{role:string;content?:string}[]}[]=[]
const fixtureErrors:string[]=[]
async function api<T>(path:string,body?:unknown):Promise<T>{
  const response=await fetch(base+'/api/v1'+path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
  if(!response.ok)throw new Error('Fixture API failed: '+path+' '+response.status+' '+await response.text())
  return response.json()
}
async function openHarness(page:Page){
  await openProjectTool(page, 'harness')
  await expect(page.getByRole('heading',{name:'Project memory & context',exact:true})).toBeVisible()
}
async function chooseProject(page:Page,name='Harness project'){
  await showSidebar(page)
  await page.locator('.sidebar .nav-item').filter({hasText:name}).click()
}
test.beforeAll(async()=>{
  temporary=await mkdtemp(join(tmpdir(),'ex-pilot-harness-browser-'))
  workspace=join(temporary,'workspace');await mkdir(workspace)
  const other=join(temporary,'other');await mkdir(other)
  const gitConfig=join(temporary,'gitconfig');await writeFile(gitConfig,'')
  const env={...process.env,GIT_CONFIG_NOSYSTEM:'1',GIT_CONFIG_GLOBAL:gitConfig,GIT_CONFIG_COUNT:'0'}
  execFileSync('git',['-C',workspace,'init'],{stdio:'ignore',env})
  await writeFile(join(workspace,'fixture.md'),'Verified M15 local file content.\n')
  modelServer=createServer(async(request,response)=>{
    try{
      if(request.method!=='POST'||request.url!=='/v1/chat/completions'||request.headers.authorization!=='Bearer '+fixtureKey)throw new Error('Unexpected fixture route or authorization')
      const chunks:Buffer[]=[];for await(const chunk of request)chunks.push(Buffer.from(chunk))
      const body=JSON.parse(Buffer.concat(chunks).toString('utf8'))
      if(body.model!=='native-harness-fixture'||body.stream!==true)throw new Error('Unexpected model request')
      requests.push(body)
      const turn=requests.length
      if(turn>5)throw new Error('Unexpected duplicate model request')
      const call=turn===1?{id:'plan-start',name:'update_plan',arguments:{revision:0,steps:[{id:'inspect',title:'Inspect fixture with project context',status:'IN_PROGRESS'}]}}
        :turn===2?{id:'invalid-read',name:'read_file',arguments:{path:'fixture.md',unexpected:true}}
        :turn===3?{id:'corrected-read',name:'read_file',arguments:{path:'fixture.md'}}
        :turn===4?{id:'plan-finish',name:'update_plan',arguments:{revision:1,steps:[{id:'inspect',title:'Inspect fixture with project context',status:'COMPLETED'}]}}
        :undefined
      const common={id:'m15-fixture-'+turn,object:'chat.completion.chunk',created:1,model:body.model}
      response.writeHead(200,{'Content-Type':'text/event-stream','Cache-Control':'no-store'})
      const delta=call?{role:'assistant',tool_calls:[{index:0,id:call.id,type:'function',function:{name:call.name,arguments:JSON.stringify(call.arguments)}}]}:{role:'assistant',content:'## Harness result\n\nThe confirmed tool error was corrected and the local file was read.'}
      response.write('data: '+JSON.stringify({...common,choices:[{index:0,delta,finish_reason:null}]})+'\n\n')
      response.write('data: '+JSON.stringify({...common,choices:[{index:0,delta:{},finish_reason:call?'tool_calls':'stop'}]})+'\n\n')
      response.end('data: '+JSON.stringify({...common,choices:[],usage:{prompt_tokens:20,completion_tokens:10,total_tokens:30}})+'\n\ndata: [DONE]\n\n')
    }catch(reason){fixtureErrors.push(reason instanceof Error?reason.message:String(reason));response.writeHead(500).end()}
  })
  modelServer.listen(0,'127.0.0.1');await once(modelServer,'listening')
  const address=modelServer.address();if(!address||typeof address==='string')throw new Error('No fixture listener')
  endpoint='http://127.0.0.1:'+address.port+'/v1/chat/completions'
  server=spawn('java',['-jar',serverJar,'--server.address=127.0.0.1','--server.port=0','--execvori.database.path='+join(temporary,'harness.db')],{stdio:['ignore','pipe','pipe'],env})
  server.stdout?.on('data',chunk=>{log+=chunk.toString()});server.stderr?.on('data',chunk=>{log+=chunk.toString()})
  const start=Date.now();let ready=false
  while(Date.now()-start<45000){
    if(server.exitCode!==null)throw new Error('Server exited: '+log)
    const port=log.match(/Netty started on port (\d+)/)?.[1]
    if(port){base='http://127.0.0.1:'+port;try{const response=await fetch(base+'/actuator/health');if(response.ok&&(await response.json()).status==='UP'){ready=true;break}}catch{}}
    await new Promise(resolve=>setTimeout(resolve,150))
  }
  if(!ready)throw new Error('Server not ready: '+log)
  projectId=(await api<{id:string}>('/projects',{name:'Harness project',workspace})).id
  otherProjectId=(await api<{id:string}>('/projects',{name:'Other project memory',workspace:other})).id
  stub=await api<Session>('/sessions',{projectId,runtimeId:'stub'})
  await api('/harness/projects/'+otherProjectId+'/memories',{revision:0,title:'Other project only',content:'This note belongs only to the second project.'})
  let settings=await api<WorkbenchSnapshot>('/workbench')
  settings=await api<WorkbenchSnapshot>('/workbench/providers',{expectedRevision:settings.revision,name:'M15 fixture provider',kind:'native-api',enabled:true,endpoint,apiKeyEnvironment:'EX_NATIVE_API_KEY',apiKey:fixtureKey,allowLoopbackHttp:true,startupTimeoutSeconds:30,runTimeoutSeconds:300})
  settings=await api<WorkbenchSnapshot>('/workbench/models',{expectedRevision:settings.revision,name:'Harness fixture model',providerId:settings.providers[0]!.id,model:'native-harness-fixture',maxTurns:12,maxToolCalls:24,maxReportedTokens:100000,maxCompletionTokens:4096,requestTimeoutSeconds:30,inputPricePerMillion:null,outputPricePerMillion:null,currency:'USD'})
  settings=await api<WorkbenchSnapshot>('/workbench/templates',{expectedRevision:settings.revision,name:'Harness fixture agent',modelId:settings.models[0]!.id,instructions:'Plan the task and report confirmed observations.',approvalPolicy:'AUTO_READ'})
  native=await api<Session>('/sessions',{projectId,runtimeId:settings.templates[0]!.runtimeId})
})
test.afterAll(async()=>{
  if(server&&server.exitCode===null&&server.signalCode===null){const done=once(server,'exit');server.kill('SIGTERM');const timer=setTimeout(()=>server?.kill('SIGKILL'),10000);try{await done}finally{clearTimeout(timer)}}
  if(modelServer)await new Promise<void>(resolve=>modelServer!.close(()=>resolve()))
  if(temporary)await rm(temporary,{recursive:true,force:true})
})

test('project memories persist, stale edits require reload and context reviews stay isolated from changed drafts and projects',async({page})=>{
  const errors:string[]=[];page.on('pageerror',error=>errors.push(error.message))
  await page.goto(base);await chooseProject(page)
  await page.locator('.sidebar .nav-item').filter({hasText:'stub ·'}).click()
  await openHarness(page)
  await page.getByRole('button',{name:'Add memory',exact:true}).click()
  const editor=page.locator('.harness-editor')
  await editor.getByLabel('Memory title',{exact:true}).fill('Project convention')
  await editor.getByLabel('Memory content',{exact:true}).fill(memoryText)
  await editor.getByRole('button',{name:'Save memory',exact:true}).click()
  await expect(page.locator('.harness-status')).toHaveText('Project memory saved.')
  let catalog=await api<MemoryCatalog>('/harness/projects/'+projectId+'/memories')
  memoryId=catalog.entries[0]!.id
  expect(catalog.entries[0]!.content).toBe(memoryText)
  await page.reload();await chooseProject(page);await page.locator('.sidebar .nav-item').filter({hasText:'stub ·'}).click();await openHarness(page)
  const memory=page.locator('.harness-memory').filter({hasText:'Project convention'})
  await expect(memory).toBeVisible()
  await memory.getByLabel('Include in the next task',{exact:true}).check()
  await page.getByLabel('Task',{exact:true}).fill('Review this project context.')
  await page.getByRole('button',{name:'Preview task context',exact:true}).click()
  await expect(page.locator('.harness-context-copy')).toContainText(memoryText)
  await expect(page.getByRole('button',{name:'Start reviewed task',exact:true})).toBeDisabled()
  await page.getByLabel('I have reviewed this task and the selected project memory.',{exact:true}).check()
  await expect(page.getByRole('button',{name:'Start reviewed task',exact:true})).toBeEnabled()
  await page.getByLabel('Task',{exact:true}).fill('Changed task requires another review.')
  await expect(page.locator('.harness-review')).toHaveCount(0)
  await page.getByRole('button',{name:'Preview task context',exact:true}).click()
  await expect(page.locator('.harness-review')).toBeVisible()
  await memory.getByLabel('Include in the next task',{exact:true}).uncheck()
  await expect(page.locator('.harness-review')).toHaveCount(0)
  expect(await api<ManagedRun[]>('/runs?sessionId='+stub.id)).toHaveLength(0)
  await memory.getByRole('button',{name:'Edit memory',exact:true}).click()
  await editor.getByLabel('Memory title',{exact:true}).fill('Stale local edit')
  catalog=await api<MemoryCatalog>('/harness/projects/'+projectId+'/memories')
  await api('/harness/projects/'+projectId+'/memories/'+memoryId,{revision:catalog.revision,title:'Project convention updated',content:memoryText})
  await editor.getByRole('button',{name:'Save memory',exact:true}).click()
  await expect(page.locator('.harness-panel [role=alert]')).toContainText('changed elsewhere')
  await expect(editor.getByRole('button',{name:'Save memory',exact:true})).toBeDisabled()
  await page.getByRole('button',{name:'Reload project memory',exact:true}).click()
  await expect(page.locator('.harness-memory')).toContainText('Project convention updated')
  await page.getByRole('button',{name:'Add memory',exact:true}).click()
  await editor.getByLabel('Memory title',{exact:true}).fill('Disposable memory')
  await editor.getByLabel('Memory content',{exact:true}).fill('Temporary fixture note')
  await editor.getByRole('button',{name:'Save memory',exact:true}).click()
  const disposable=page.locator('.harness-memory').filter({hasText:'Disposable memory'})
  await expect(disposable).toBeVisible();page.once('dialog',dialog=>dialog.accept())
  await disposable.getByRole('button',{name:'Delete memory',exact:true}).click()
  await expect(disposable).toHaveCount(0)
  expect(await page.evaluate(()=>JSON.stringify({local:{...localStorage},session:{...sessionStorage}}))).not.toContain(memoryText)
  await page.evaluate(id=>{
    const original=window.fetch.bind(window);let held=false
    window.fetch=async(...args)=>{
      const response=await original(...args),input=args[0],url=input instanceof Request?input.url:String(input)
      if(!held&&url.includes('/harness/projects/'+id+'/memories')){
        held=true;await new Promise<void>(resolve=>{(window as Window&{releaseMemory?:()=>void}).releaseMemory=resolve})
      }
      return response
    }
  },projectId)
  await page.getByRole('button',{name:'Reload project memory',exact:true}).click()
  await page.waitForFunction(()=>typeof(window as Window&{releaseMemory?:()=>void}).releaseMemory==='function')
  await chooseProject(page,'Other project memory')
  await expect(page.locator('.harness-memory')).toContainText('Other project only')
  await page.evaluate(()=>(window as Window&{releaseMemory?:()=>void}).releaseMemory?.())
  await expect(page.locator('.harness-panel')).not.toContainText(memoryText)
  await expect(page.locator('.harness-panel')).not.toContainText('Project convention updated')
  expect(requests).toHaveLength(0);expect(errors).toEqual([])
})

test('reviewed memory admission survives a lost receipt and renders actual native plan, context budget and bounded correction',async({page})=>{
  const errors:string[]=[];page.on('pageerror',error=>errors.push(error.message))
  await page.goto(base);await chooseProject(page)
  await openProjectTool(page, 'workspace')
  await page.getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await page.getByLabel('Enter the exact registered workspace path to grant execution',{exact:false}).fill(workspace)
  await page.locator('form.notice').getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await page.locator('.sidebar .nav-item').filter({hasText:'Harness fixture agent ·'}).click()
  await openHarness(page)
  await page.locator('.harness-memory').filter({hasText:'Project convention updated'}).getByLabel('Include in the next task',{exact:true}).check()
  await page.getByLabel('Task',{exact:true}).fill(task)
  await page.getByRole('button',{name:'Preview task context',exact:true}).click()
  await expect(page.locator('.harness-context-copy')).toContainText(memoryText)
  await page.getByLabel('I have reviewed this task and the selected project memory.',{exact:true}).check()
  await page.screenshot({path:test.info().outputPath('m15-reviewed-memory-en.png'),fullPage:true})
  const posts:{key:string|undefined;body:string|null}[]=[]
  const path=base+'/api/v1/harness/sessions/'+native.id+'/runs'
  page.on('request',request=>{if(request.url()===path&&request.method()==='POST')posts.push({key:request.headers()['idempotency-key'],body:request.postData()})})
  await page.evaluate(id=>{
    const original=window.fetch.bind(window);let discarded=false
    window.fetch=async(...args)=>{
      const response=await original(...args),input=args[0],url=input instanceof Request?input.url:String(input)
      if(!discarded&&url.endsWith('/harness/sessions/'+id+'/runs')&&response.ok){
        discarded=true;(window as Window&{acceptedHarness?:ContextStart}).acceptedHarness=await response.clone().json()
        throw new TypeError('Lost successful reviewed-context response')
      }
      return response
    }
  },native.id)
  await page.getByRole('button',{name:'Start reviewed task',exact:true}).click()
  await expect(page.locator('.pending-harness')).toBeVisible()
  const accepted=await page.evaluate(()=>(window as Window&{acceptedHarness?:ContextStart}).acceptedHarness!)
  expect(accepted.context.memories[0]!.content).toBe(memoryText)
  expect(await page.evaluate(()=>JSON.stringify({local:{...localStorage},session:{...sessionStorage}}))).not.toContain(memoryText)
  await expect.poll(async()=>(await api<ManagedRun>('/runs/'+accepted.run.run.id)).run.state,{timeout:20000}).toBe('SUCCEEDED')
  const catalog=await api<MemoryCatalog>('/harness/projects/'+projectId+'/memories')
  await api<MemoryChange>('/harness/projects/'+projectId+'/memories/'+memoryId+'/delete',{revision:catalog.revision})
  await page.reload();await expect(page.locator('.pending-harness')).toBeVisible()
  await rejectNextSubmissionCapability(page,path,()=>page.getByRole('button',{name:'Check reviewed task submission',exact:true}).click())
  await expect(page.locator('.pending-harness')).toBeVisible()
  // Hold the admitted request's navigation read. The user can choose a newer project
  // while it is pending; releasing it must not restore the old session/run or close the new panel.
  await page.evaluate(id=>{
    const original=window.fetch.bind(window);let held=false
    window.fetch=async(...args)=>{
      const response=await original(...args),input=args[0],url=input instanceof Request?input.url:String(input)
      if(!held&&url.includes('/sessions?projectId='+id)){
        held=true;await new Promise<void>(resolve=>{
          (window as Window&{releaseHarnessRecovery?:()=>Promise<void>}).releaseHarnessRecovery=()=>new Promise<void>(done=>{
            resolve();requestAnimationFrame(()=>requestAnimationFrame(()=>done()))
          })
        })
      }
      return response
    }
  },projectId)
  await page.getByRole('button',{name:'Check reviewed task submission',exact:true}).click()
  await expect(page.locator('.pending-harness')).toHaveCount(0)
  await page.waitForFunction(()=>typeof(window as Window&{releaseHarnessRecovery?:()=>Promise<void>}).releaseHarnessRecovery==='function')
  await chooseProject(page,'Other project memory');await openHarness(page)
  await expect(page.locator('.harness-memory')).toContainText('Other project only')
  await page.evaluate(()=>(window as Window&{releaseHarnessRecovery?:()=>Promise<void>}).releaseHarnessRecovery?.())
  await expect(page.locator('.harness-panel')).toBeVisible()
  await expect(page.locator('.harness-panel')).toContainText('Select a local session to review and start a task.')
  await expect(page.getByLabel('Task',{exact:true})).toHaveCount(0)
  await expect(page.locator('.sidebar .nav-item.active')).toHaveCount(1)
  await expect(page.locator('.sidebar .nav-item.active')).toContainText('Other project memory')
  await expect(page.locator('.run-detail')).toHaveCount(0)
  await chooseProject(page);await page.locator('.sidebar .nav-item').filter({hasText:'Harness fixture agent ·'}).click()
  await openProjectTool(page, 'conversation')
  await page.locator('.run-item').filter({hasText:accepted.run.run.id.slice(0,8)}).click()
  await expect(page.locator('.run-detail .inspector-overview > .detail-meta code')).toHaveText(accepted.run.run.id)
  await expect(page.locator('.run-detail>.section-title')).toContainText('Succeeded')
  await expect(page.locator('.chat-user-text')).toHaveText(task)
  await expect(page.locator('.chat-markdown')).toContainText('Harness result')
  const panel=page.locator('.harness-run')
  await expect(panel.locator('.harness-frozen')).toContainText('Project convention updated')
  await panel.locator('.harness-frozen summary').filter({hasText:'Project convention updated'}).click()
  await expect(panel.locator('.harness-frozen pre')).toHaveText(memoryText)
  await expect(panel.locator('.harness-plan [data-status=COMPLETED]')).toContainText('Inspect fixture with project context')
  await expect(panel.locator('.harness-plan')).toContainText('Model reported complete')
  await expect(panel.locator('.harness-budget progress')).toHaveAttribute('max',/^[1-9]\d*$/)
  await expect(panel.locator('.harness-budget')).toContainText('Snapshot before the latest model request')
  await expect(panel.locator('.harness-correction')).toContainText('1 / 3')
  await expect(panel.locator('.harness-correction')).toContainText('Tool request rejected before execution')
  expect(posts).toHaveLength(3);expect(new Set(posts.map(item=>item.key)).size).toBe(1);expect(new Set(posts.map(item=>item.body)).size).toBe(1)
  expect(requests).toHaveLength(5)
  expect(requests.every(request=>request.messages.some(message=>message.content?.includes(memoryText)))).toBe(true)
  expect(requests[2]!.messages.some(message=>message.role==='tool'&&/unexpected|unknown|unsupported|invalid/i.test(message.content??''))).toBe(true)
  expect((await api<ManagedRun[]>('/runs?sessionId='+native.id))).toHaveLength(1)
  const approvals=await api<{status:string}[]>('/runs/'+accepted.run.run.id+'/approvals')
  expect(approvals).toHaveLength(1);expect(approvals[0]!.status).toBe('APPROVED')
  await page.screenshot({path:test.info().outputPath('m15-harness-state-en.png'),fullPage:true})
  for(const theme of ['black','gray','soft','white']){
    await setPreferences(page, { theme: theme })
    await expect(page.locator('html')).toHaveAttribute('data-theme',theme)
    expect(await panel.evaluate(node=>getComputedStyle(node).color)).not.toBe('rgba(0, 0, 0, 0)')
  }
  await setPreferences(page, { language: 'zh' })
  await setPreferences(page, { theme: 'black' })
  await page.setViewportSize({width:390,height:844})
  await showInspector(page)
  await expect(panel.getByRole('heading',{name:'任务计划',exact:true})).toBeVisible()
  await expect(panel).toContainText('模型报告完成')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth)).toBe(true)
  await page.screenshot({path:test.info().outputPath('m15-harness-state-zh-mobile.png'),fullPage:true})
  expect(errors).toEqual([]);expect(fixtureErrors).toEqual([]);expect(log).not.toContain(fixtureKey)
})
