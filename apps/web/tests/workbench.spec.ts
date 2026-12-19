import { setPreferences, openSettings, openProjectTool, showInspector, showRuntimeDetails } from './support/navigation'
import { test,expect,type Page } from '@playwright/test'
import { spawn,execFileSync,type ChildProcess } from 'node:child_process'
import { mkdtemp,mkdir,writeFile,rm } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { once } from 'node:events'
import { createServer,type Server } from 'node:http'
import { serverJar } from './support/server'
import { rejectNextSubmissionCapability } from './support/submissions'
import type { WorkbenchSnapshot } from '../src/workbench'
import type { FollowupResult } from '../src/followupSubmissions'

test.describe.configure({mode:'serial'})

// Actual local HTTP, SQLite and native-file execution. No live provider account or model task.
let server:ChildProcess|undefined,modelServer:Server|undefined
let temporary:string,workspace:string,base:string,endpoint:string,log='',projectId=''
const fixtureKey='m14-browser-fixture-key-not-a-real-credential'
const followupTask='Continue with one concise observation.'
const markdown='# Fixture answer\n\n**Verified** local result.\n\n[Documentation](https://example.invalid/docs)\n\n[unsafe](javascript:alert(1))\n\n<img src="https://example.invalid/should-not-load" onerror="window.markdownExecuted=true">\n\n<script>window.markdownExecuted=true</script>\n\n\x60\x60\x60typescript\nconst count = 2;\n\x60\x60\x60\n\n| Check | Result |\n| --- | --- |\n| Local read | Passed |'
const requests:{model:string;messages:{role:string;content?:string}[]}[]=[]
const fixtureErrors:string[]=[]
async function api<T>(path:string,body?:unknown):Promise<T>{
  const response=await fetch(base+'/api/v1'+path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
  if(!response.ok)throw new Error('Fixture API failed: '+path+' '+response.status+' '+await response.text())
  return response.json()
}
async function openWorkbench(page:Page){
  await openSettings(page, 'workbench')
  await expect(page.getByRole('heading',{name:'Agent workbench',exact:true})).toBeVisible()
}
test.beforeAll(async()=>{
  temporary=await mkdtemp(join(tmpdir(),'ex-pilot-workbench-browser-'))
  workspace=join(temporary,'workspace');await mkdir(workspace)
  const gitConfig=join(temporary,'gitconfig');await writeFile(gitConfig,'')
  const env={...process.env,GIT_CONFIG_NOSYSTEM:'1',GIT_CONFIG_GLOBAL:gitConfig,GIT_CONFIG_COUNT:'0'}
  execFileSync('git',['-C',workspace,'init'],{stdio:'ignore',env})
  await writeFile(join(workspace,'fixture.md'),'This is a local fixture file.\n')
  modelServer=createServer(async(request,response)=>{
    try{
      if(request.method!=='POST'||request.url!=='/v1/chat/completions'||request.headers.authorization!=='Bearer '+fixtureKey)throw new Error('Unexpected model request route or fixture authorization')
      const chunks:Buffer[]=[];for await(const chunk of request)chunks.push(Buffer.from(chunk))
      const body=JSON.parse(Buffer.concat(chunks).toString('utf8'))
      if(!['native-workbench-fixture','native-workbench-alternate'].includes(body.model)||body.stream!==true)throw new Error('Unexpected model or streaming configuration')
      requests.push(body)
      const continued=body.messages.some((message:{content?:string})=>message.content?.includes(followupTask))
      const hasTool=body.messages.some((message:{role:string})=>message.role==='tool')
      const call=!continued&&!hasTool
      const common={id:'workbench-fixture-'+requests.length,object:'chat.completion.chunk',created:1,model:body.model}
      response.writeHead(200,{'Content-Type':'text/event-stream','Cache-Control':'no-store'})
      if(call) {
        response.write('data: '+JSON.stringify({...common,choices:[{index:0,delta:{role:'assistant',tool_calls:[{index:0,id:'read-fixture',type:'function',function:{name:'read_file',arguments:JSON.stringify({path:'fixture.md'})}}]},finish_reason:null}]})+'\n\n')
      }else {
        const text=continued?'## Follow-up\n\nThe previous local result remains verified.':markdown
        for(let offset=0;offset<text.length;offset+=31){
          response.write('data: '+JSON.stringify({...common,choices:[{index:0,delta:{content:text.slice(offset,offset+31)},finish_reason:null}]})+'\n\n')
          await new Promise(resolve=>setTimeout(resolve,8))
        }
      }
      response.write('data: '+JSON.stringify({...common,choices:[{index:0,delta:{},finish_reason:call?'tool_calls':'stop'}]})+'\n\n')
      response.end('data: '+JSON.stringify({...common,choices:[],usage:{prompt_tokens:20,completion_tokens:10,total_tokens:30}})+'\n\ndata: [DONE]\n\n')
    }catch(reason){fixtureErrors.push(reason instanceof Error?reason.message:String(reason));response.writeHead(500).end()}
  })
  modelServer.listen(0,'127.0.0.1');await once(modelServer,'listening')
  const address=modelServer.address();if(!address||typeof address==='string')throw new Error('No fixture listener')
  endpoint='http://127.0.0.1:'+address.port+'/v1/chat/completions'
  server=spawn('java',['-jar',serverJar,'--server.address=127.0.0.1','--server.port=0','--execvori.database.path='+join(temporary,'workbench.db')],{stdio:['ignore','pipe','pipe'],env})
  server.stdout?.on('data',chunk=>{log+=chunk.toString()});server.stderr?.on('data',chunk=>{log+=chunk.toString()})
  const start=Date.now();let ready=false
  while(Date.now()-start<45000){
    if(server.exitCode!==null)throw new Error('Server exited: '+log)
    const port=log.match(/Netty started on port (\d+)/)?.[1]
    if(port){base='http://127.0.0.1:'+port;try{const response=await fetch(base+'/actuator/health');if(response.ok&&(await response.json()).status==='UP'){ready=true;break}}catch{}}
    await new Promise(resolve=>setTimeout(resolve,150))
  }
  if(!ready)throw new Error('Server not ready: '+log)
  const project=await api<{id:string}>('/projects',{name:'Workbench project',workspace});projectId=project.id
})
test.afterAll(async()=>{
  if(server&&server.exitCode===null&&server.signalCode===null){const done=once(server,'exit');server.kill('SIGTERM');const timer=setTimeout(()=>server?.kill('SIGKILL'),10000);try{await done}finally{clearTimeout(timer)}}
  if(modelServer)await new Promise<void>(resolve=>modelServer!.close(()=>resolve()))
  if(temporary)await rm(temporary,{recursive:true,force:true})
})

test('provider, model and template configuration persists without exposing secrets in browser state',async({page})=>{
  const errors:string[]=[];page.on('pageerror',error=>errors.push(error.message))
  page.on('console',message=>{if(message.type()==='error')errors.push(message.text())})
  await page.goto(base);await openWorkbench(page)
  await page.getByRole('button',{name:'Add provider',exact:true}).click()
  let editor=page.locator('.workbench-editor')
  await editor.getByLabel('Display name',{exact:true}).fill('Local API')
  await editor.locator('input[type=url]').fill(endpoint)
  await editor.locator('input[type=password]').fill(fixtureKey)
  // Browsing tabs with the keyboard must not discard an unsaved provider or its key.
  const providersTab=page.getByRole('tab',{name:/^Providers/})
  await providersTab.focus();await page.keyboard.press('ArrowRight')
  await expect(page.getByRole('tab',{name:/^Models/})).toBeFocused()
  await page.keyboard.press('ArrowRight')
  await expect(page.getByRole('tab',{name:/^Agent templates/})).toBeFocused()
  await expect(providersTab).toHaveAttribute('aria-selected','true')
  await expect(editor.getByLabel('Display name',{exact:true})).toHaveValue('Local API')
  await expect(editor.locator('input[type=password]')).toHaveValue(fixtureKey)
  await page.keyboard.press('Home')
  await expect(providersTab).toBeFocused()
  await editor.getByText('Advanced settings',{exact:true}).click()
  await editor.getByLabel('Allow unencrypted HTTP to a numeric loopback address',{exact:true}).check()
  await editor.getByRole('button',{name:'Save configuration',exact:true}).click()
  await expect(page.getByRole('status')).toContainText('Configuration saved')
  expect(requests).toHaveLength(0)
  let snapshot=await api<WorkbenchSnapshot>('/workbench')
  expect(snapshot.providers).toHaveLength(1)
  expect(snapshot.providers[0]?.hasApiKey).toBe(true)
  expect(JSON.stringify(snapshot)).not.toContain(fixtureKey)
  await page.reload();await openWorkbench(page)
  await page.locator('.workbench-card').getByRole('button',{name:'Edit',exact:true}).click()
  await expect(page.locator('.workbench-editor input[type=password]')).toHaveValue('')
  await expect(page.locator('.workbench-editor')).toContainText('A saved key is configured')
  await page.locator('.workbench-editor').getByRole('button',{name:'Cancel',exact:true}).click()
  await page.getByRole('tab',{name:/^Models/}).click()
  await page.getByRole('button',{name:'Add model',exact:true}).click()
  editor=page.locator('.workbench-editor')
  await editor.getByLabel('Display name',{exact:true}).fill('Loopback model')
  await editor.getByLabel('Model identifier',{exact:true}).fill('native-workbench-fixture')
  await editor.getByText('Optional cost estimate',{exact:true}).click()
  await editor.getByLabel('Input price per million tokens',{exact:true}).fill('2')
  await editor.getByLabel('Output price per million tokens',{exact:true}).fill('4')
  expect(errors).toEqual([])
  const [modelResponse]=await Promise.all([
    page.waitForResponse(response=>response.url()===base+'/api/v1/workbench/models'&&response.request().method()==='POST',{timeout:5000}),
    editor.getByRole('button',{name:'Save configuration',exact:true}).click()
  ])
  expect(modelResponse.status()).toBe(200)
  expect(errors).toEqual([])
  await expect(page.getByRole('status')).toContainText('Configuration saved')
  await page.getByRole('tab',{name:/^Agent templates/}).click()
  await page.getByRole('button',{name:'Create agent template',exact:true}).click()
  editor=page.locator('.workbench-editor')
  await editor.getByLabel('Display name',{exact:true}).fill('Review agent')
  await editor.getByRole('textbox',{name:/^Agent instructions/}).fill('Review the local result and explain what you observed.')
  await editor.getByRole('combobox',{name:/^Tool approval policy/}).selectOption('AUTO_READ')
  await editor.getByRole('button',{name:'Save configuration',exact:true}).click()
  await expect(page.locator('.workbench-card')).toContainText('Review agent')
  snapshot=await api<WorkbenchSnapshot>('/workbench')
  expect(snapshot.models).toHaveLength(1);expect(snapshot.templates).toHaveLength(1)
  expect(snapshot.templates[0]?.approvalPolicy).toBe('AUTO_READ')
  expect(snapshot.templates[0]?.runtimeId).not.toBe(snapshot.models[0]?.runtimeId)
  expect(await page.evaluate(()=>JSON.stringify({local:{...localStorage},session:{...sessionStorage}}))).not.toContain(fixtureKey)
  expect(await page.locator('body').innerText()).not.toContain(fixtureKey)
  expect(requests).toHaveLength(0);expect(errors).toEqual([])
  await page.screenshot({path:test.info().outputPath('m14-agent-template.png'),fullPage:true})
})

test('stale and unconfirmed configuration writes require reload instead of silently overwriting or retrying',async({page})=>{
  await page.goto(base);await openWorkbench(page)
  await page.locator('.workbench-card').filter({hasText:'Local API'}).getByRole('button',{name:'Edit',exact:true}).click()
  let editor=page.locator('.workbench-editor')
  await editor.getByLabel('Display name',{exact:true}).fill('Stale draft name')
  await editor.locator('input[type=password]').fill('discarded-fixture-secret')
  const snapshot=await api<WorkbenchSnapshot>('/workbench'),provider=snapshot.providers[0]!
  await api('/workbench/providers',{expectedRevision:snapshot.revision,id:provider.id,name:'Local API reviewed',kind:provider.kind,enabled:provider.enabled,endpoint:provider.endpoint,apiKeyEnvironment:provider.apiKeyEnvironment,allowLoopbackHttp:provider.allowLoopbackHttp,executable:provider.executable,arguments:provider.arguments,startupTimeoutSeconds:provider.startupTimeoutSeconds,runTimeoutSeconds:provider.runTimeoutSeconds})
  await editor.getByRole('button',{name:'Save configuration',exact:true}).click()
  await expect(page.getByRole('alert')).toContainText('changed elsewhere')
  await expect(editor.locator('input[type=password]')).toHaveValue('')
  await expect(editor.getByRole('button',{name:'Save configuration',exact:true})).toBeDisabled()
  await page.getByRole('button',{name:'Reload saved configuration',exact:true}).click()
  await expect(page.locator('.workbench-card')).toContainText('Local API reviewed')
  await page.getByRole('button',{name:'Add provider',exact:true}).click()
  editor=page.locator('.workbench-editor')
  await editor.getByLabel('Display name',{exact:true}).fill('Unconfirmed local provider')
  await editor.locator('input[type=url]').fill(endpoint)
  await editor.getByText('Advanced settings',{exact:true}).click()
  await editor.getByLabel('Allow unencrypted HTTP to a numeric loopback address',{exact:true}).check()
  let submissions=0
  page.on('request',request=>{if(request.method()==='POST'&&request.url()===base+'/api/v1/workbench/providers')submissions++})
  await page.evaluate(()=>{
    const original=window.fetch.bind(window);let discarded=false
    window.fetch=async(...args)=>{
      const response=await original(...args),input=args[0],url=input instanceof Request?input.url:String(input)
      if(!discarded&&url.endsWith('/workbench/providers')&&response.ok){discarded=true;throw new TypeError('Lost successful configuration response')}
      return response
    }
  })
  await editor.getByRole('button',{name:'Save configuration',exact:true}).click()
  await expect(page.getByRole('alert')).toContainText('save response was not confirmed')
  await expect(editor.getByRole('button',{name:'Save configuration',exact:true})).toBeDisabled()
  expect(submissions).toBe(1)
  await page.getByRole('button',{name:'Reload saved configuration',exact:true}).click()
  const added=page.locator('.workbench-card').filter({hasText:'Unconfirmed local provider'})
  await expect(added).toHaveCount(1)
  page.once('dialog',dialog=>dialog.accept())
  await added.getByRole('button',{name:'Delete',exact:true}).click()
  await expect(added).toHaveCount(0)
  const saved=await api<WorkbenchSnapshot>('/workbench')
  expect(saved.providers).toHaveLength(1);expect(saved.providers[0]?.hasApiKey).toBe(true)
  expect(JSON.stringify(saved)).not.toContain('discarded-fixture-secret')
})

test('configured native agent renders streamed safe Markdown, audits auto reads, reports usage and follows up once with a new model',async({page,context})=>{
  const errors:string[]=[],outside:string[]=[]
  page.on('pageerror',error=>errors.push(error.message))
  page.on('request',request=>{if(request.url().startsWith('https://example.invalid/'))outside.push(request.url())})
  await context.grantPermissions(['clipboard-read','clipboard-write'])
  await page.goto(base)
  await page.getByRole('button',{name:/Workbench project/}).click()
  await openProjectTool(page, 'workspace')
  await page.getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await page.getByLabel('Enter the exact registered workspace path to grant execution',{exact:false}).fill(workspace)
  await page.locator('form.notice').getByRole('button',{name:'Authorize workspace',exact:true}).click()
  await openWorkbench(page)
  await page.getByRole('tab',{name:/^Agent templates/}).click()
  await page.locator('.workbench-card').filter({hasText:'Review agent'}).getByRole('button',{name:'Use in a new session',exact:true}).click()
  await expect(page.locator('.composer')).toContainText('Review agent')
  const originalSnapshot=await api<WorkbenchSnapshot>('/workbench')
  const originalProfile=originalSnapshot.templates[0]!.runtimeId
  await page.locator('.composer textarea').fill('Read fixture.md and explain the result.')
  await page.getByRole('button',{name:'Start run',exact:true}).click()
  await expect(page.locator('.run-detail>.section-title')).toContainText('Succeeded',{timeout:20000})
  await showInspector(page)
  const sourceId=(await page.locator('.run-detail .inspector-overview > .detail-meta code').textContent())!
  const transcript=page.getByRole('region',{name:'Conversation',exact:true})
  await expect(transcript.getByRole('heading',{name:'Fixture answer',exact:true})).toBeVisible()
  await expect(transcript.locator('strong')).toHaveText('Verified')
  await expect(transcript.locator('.syntax-keyword')).toContainText('const')
  await expect(transcript.locator('table')).toContainText('Local read')
  await expect(transcript.locator('img,script,iframe')).toHaveCount(0)
  await expect(transcript.locator('a[href^=\"javascript:\"]')).toHaveCount(0)
  expect(await page.evaluate(()=>(window as Window&{markdownExecuted?:boolean}).markdownExecuted)).toBeUndefined()
  expect(outside).toEqual([])
  await transcript.getByRole('button',{name:'Copy code',exact:true}).click()
  expect(await page.evaluate(()=>navigator.clipboard.readText())).toBe('const count = 2;')
  await expect(page.locator('.chat-tool').filter({hasText:'read_file'})).toHaveCount(1)
  const approvals=await api<{status:string;description:string}[]>('/runs/'+sourceId+'/approvals')
  expect(approvals.some(item=>item.status==='APPROVED')).toBe(true)
  expect(approvals.every(item=>item.status!=='PENDING')).toBe(true)
  await expect(page.locator('.chat-usage')).toContainText('0.00016')
  const firstUsage=await api<{modelCalls:number;totalTokens:number;usageCoverage:string}>('/workbench/runs/'+sourceId+'/usage')
  expect(firstUsage).toMatchObject({modelCalls:2,totalTokens:60,usageCoverage:'complete'})
  await expect(page.getByTestId('composer-agent-kind')).toBeInViewport({ratio:1})
  await expect(page.getByTestId('composer-model')).toBeInViewport({ratio:1})
  await expect(page.locator('.composer-submit-tools>.primary')).toBeInViewport({ratio:1})
  await page.screenshot({path:test.info().outputPath('m14-conversation-en.png'),fullPage:true})
  await openWorkbench(page);await page.getByRole('tab',{name:/^Models/}).click()
  await page.locator('.workbench-card').filter({hasText:'Loopback model'}).getByRole('button',{name:'Edit',exact:true}).click()
  await page.locator('.workbench-editor').getByLabel('Model identifier',{exact:true}).fill('native-workbench-alternate')
  await page.locator('.workbench-editor').getByRole('button',{name:'Save configuration',exact:true}).click()
  await expect(page.getByRole('status')).toContainText('Configuration saved')
  const updated=await api<WorkbenchSnapshot>('/workbench'),newProfile=updated.templates[0]!.runtimeId
  expect(newProfile).not.toBe(originalProfile)
  await page.getByRole('button',{name:'Back to workspace',exact:true}).click()
  await showRuntimeDetails(page)
  await expect(page.locator('.composer .chat-profile')).toContainText('native-workbench-fixture')
  await page.locator('.composer textarea').fill(followupTask)
  await page.getByTestId('composer-model').selectOption(newProfile)
  await expect(page.locator('.chat-followup-context')).toContainText('Fixture answer')
  const form=page.locator('.chat-followup').filter({hasText:'Conversation context to carry forward'})
  await expect(form.getByRole('combobox',{name:'Model profile',exact:true})).toHaveValue(newProfile)
  await expect(form.getByRole('textbox',{name:'Follow-up instruction',exact:true})).toHaveValue(followupTask)
  await expect(page.locator('.composer textarea')).toBeDisabled()
  expect(requests).toHaveLength(2)
  await form.getByLabel('I reviewed the prior result and current workspace',{exact:true}).check()
  const posts:{key:string|undefined;body:string|null}[]=[]
  const path=base+'/api/v1/workbench/runs/'+sourceId+'/follow-up'
  page.on('request',request=>{if(request.url()===path&&request.method()==='POST')posts.push({key:request.headers()['idempotency-key'],body:request.postData()})})
  await page.evaluate(id=>{
    const original=window.fetch.bind(window);let discarded=false
    window.fetch=async(...args)=>{
      const response=await original(...args),input=args[0],url=input instanceof Request?input.url:String(input)
      if(!discarded&&url.endsWith('/workbench/runs/'+id+'/follow-up')&&response.ok){
        discarded=true;(window as Window&{acceptedFollowup?:FollowupResult}).acceptedFollowup=await response.clone().json()
        throw new TypeError('Lost successful follow-up response')
      }
      return response
    }
  },sourceId)
  await form.getByRole('button',{name:'Send follow-up',exact:true}).click()
  await expect(page.locator('.pending-followup')).toBeVisible()
  const accepted=await page.evaluate(()=>(window as Window&{acceptedFollowup?:FollowupResult}).acceptedFollowup!)
  expect(accepted.session.runtimeId).toBe(newProfile);expect(accepted.sourceRunId).toBe(sourceId)
  await page.reload();await expect(page.locator('.pending-followup')).toBeVisible()
  await rejectNextSubmissionCapability(page,path,()=>page.getByRole('button',{name:'Check follow-up submission',exact:true}).click())
  await expect(page.locator('.pending-followup')).toBeVisible()
  await page.getByRole('button',{name:'Check follow-up submission',exact:true}).click()
  await expect(page.locator('.pending-followup')).toHaveCount(0)
  await expect(page.locator('.run-detail .inspector-overview > .detail-meta code')).toHaveText(accepted.attempt.run.id)
  await expect(page.locator('.run-detail>.section-title')).toContainText('Succeeded')
  await showRuntimeDetails(page)
  await expect(page.locator('.composer .chat-profile')).toContainText('native-workbench-alternate')
  expect(posts).toHaveLength(3);expect(new Set(posts.map(item=>item.key)).size).toBe(1);expect(new Set(posts.map(item=>item.body)).size).toBe(1)
  expect(requests).toHaveLength(3);expect(requests[2]?.model).toBe('native-workbench-alternate')
  expect(requests[2]?.messages.some(message=>message.content?.includes('Fixture answer'))).toBe(true)
  await expect(page.getByRole('button',{name:'Open source conversation',exact:true})).toBeVisible()
  await expect(page.locator('.chat-user-text')).toHaveText(followupTask)
  await page.getByText('Inspect complete submitted input',{exact:true}).click()
  await expect(page.locator('.chat-followup-context')).toContainText('Fixture answer')
  await page.getByText('Inspect complete submitted input',{exact:true}).click()
  await setPreferences(page, { language: 'zh' })
  await setPreferences(page, { theme: 'black' })
  await page.setViewportSize({width:390,height:844})
  await showInspector(page)
  await expect(page.getByRole('heading',{name:'用量与耗时',exact:true})).toBeVisible()
  await page.screenshot({path:test.info().outputPath('m14-conversation-zh-mobile.png'),fullPage:true})
  expect(errors).toEqual([]);expect(fixtureErrors).toEqual([])
  expect(log).not.toContain(fixtureKey)
})


test('guided Agent setup creates a provider and model together without a provider request',async({page})=>{
  await page.setViewportSize({width:1440,height:900});await page.goto(base);await openWorkbench(page)
  const before=await api<WorkbenchSnapshot>('/workbench')
  const requestsBefore=requests.length
  await page.getByTestId('add-agent').click()
  const panel=page.getByRole('region',{name:'Add Agent',exact:true})
  await expect(panel).toBeVisible()
  await panel.getByRole('button',{name:'OpenAI',exact:true}).click()
  await panel.getByLabel('Model identifier',{exact:true}).selectOption('custom')
  await panel.getByLabel('Custom model identifier',{exact:true}).fill('guided-fixture-model')
  await panel.getByLabel('API key',{exact:true}).fill('guided-test-not-a-real-key')
  await panel.getByRole('button',{name:'Add provider and model',exact:true}).click()
  await expect(page.getByRole('status')).toContainText('Configuration saved')
  await expect(page.locator('.workbench-card').filter({hasText:'guided-fixture-model'})).toBeVisible()
  const after=await api<WorkbenchSnapshot>('/workbench')
  expect(after.revision).toBe(before.revision+1)
  expect(after.providers).toHaveLength(before.providers.length+1)
  expect(after.models).toHaveLength(before.models.length+1)
  const created=after.models.find(m=>m.model==='guided-fixture-model')!
  expect(after.providers.find(p=>p.id===created.providerId)).toMatchObject({name:'OpenAI',hasApiKey:true})
  expect(JSON.stringify(after)).not.toContain('guided-test-not-a-real-key')
  expect(requests).toHaveLength(requestsBefore)
})

test('composer directly selects a configured Agent and preserves the unsent draft without running a model',async({page})=>{
  await page.setViewportSize({width:1440,height:900})
  const snapshot=await api<WorkbenchSnapshot>('/workbench')
  const target=snapshot.templates.find(item=>item.name==='Review agent')
  expect(target).toBeTruthy()
  const old=await api<{id:string}>('/sessions',{projectId,runtimeId:'stub'})
  const before=requests.length
  await page.goto(base)
  await page.locator('.sidebar .nav-item').filter({hasText:'Workbench project'}).first().click()
  await page.locator('.sidebar .nav-item').filter({hasText:old.id.slice(0,8)}).click()
  const picker=page.getByTestId('agent-picker')
  await expect(picker).toBeVisible()
  await expect(picker.getByTestId('composer-agent-kind').locator('option[value="stub"]')).toHaveCount(0)
  await page.locator('.composer textarea').fill('Keep this unsent draft')
  await picker.getByTestId('composer-agent-kind').selectOption('native-api')
  await picker.getByTestId('composer-model').selectOption(target!.runtimeId)
  await expect(page.locator('.composer-agent')).toContainText('Review agent')
  await expect(page.locator('.composer textarea')).toHaveValue('Keep this unsent draft')
  const original=await api<{runtimeId:string}>('/sessions/'+old.id)
  expect(original.runtimeId).toBe('stub')
  expect(requests).toHaveLength(before)
})
