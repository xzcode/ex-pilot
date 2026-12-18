import { hideSidebar, setPreferences, openProjectTool, showSidebar } from './support/navigation'
import { test,expect,type Page } from '@playwright/test'
import { spawn,execFileSync,type ChildProcess } from 'node:child_process'
import { mkdtemp,mkdir,writeFile,readFile,rm } from 'node:fs/promises'
import { join } from 'node:path'
import { tmpdir } from 'node:os'
import { once } from 'node:events'
import { createServer,type Server } from 'node:http'
import { serverJar } from './support/server'
import { rejectNextSubmissionCapability } from './support/submissions'
import type { ManagedWorktree,Project,Session,Workflow } from '../src/api'
import type { WorkbenchSnapshot } from '../src/workbench'
import type { WorkflowAttempt,WorkflowIntegration } from '../src/collaboration'

test.describe.configure({mode:'serial'})

// The packaged service, native loopback protocol fixture, approvals, SQLite and Git are real.
// This exercises local tool behavior; it does not claim live-provider or physical-machine acceptance.
let server:ChildProcess|undefined,modelServer:Server|undefined
let temporary:string,base:string,log='',fixtureEnv:NodeJS.ProcessEnv
let plannerRuntime='',workerRuntime='',secondWorkerRuntime='',failedRuntime=''
const fixtureKey='m16-local-fixture-key-not-a-real-credential'
const fixtureErrors:string[]=[],requests:{model:string;messages:{role:string;content?:string}[]}[]=[]
const alphaText='Alpha change written through the native tool approval.\n'
const betaText='Beta change written through the native tool approval.\n'
const recoveryText='Recovery change written by the replacement attempt.\n'
async function api<T>(path:string,body?:unknown):Promise<T>{
  const response=await fetch(base+'/api/v1'+path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
  if(!response.ok)throw new Error('Fixture API failed: '+path+' '+response.status+' '+await response.text())
  return response.json()
}
function git(workspace:string,...args:string[]){return execFileSync('git',['-C',workspace,...args],{env:fixtureEnv,encoding:'utf8'}).trim()}
async function chooseProject(page:Page,name:string){await showSidebar(page);await page.locator('.sidebar .nav-item').filter({has:page.getByText(name,{exact:true})}).click()}
async function openCollaboration(page:Page){
  await openProjectTool(page, 'collaboration')
  await expect(page.getByRole('heading',{name:'Agent collaboration',exact:true})).toBeVisible()
}
async function fixture(name:string,recovery=false){
  const workspace=join(temporary,name);await mkdir(workspace)
  git(workspace,'init');await writeFile(join(workspace,'README.md'),'M16 collaboration baseline.\n')
  git(workspace,'add','README.md');git(workspace,'-c','user.name=M16 Browser Fixture','-c','user.email=fixture@example.invalid','commit','-m','Seed')
  const project=await api<Project>('/projects',{name,workspace})
  await api('/projects/'+project.id+'/execution-authorization',{workspace,authorized:true})
  const planner=await api<Session>('/sessions',{projectId:project.id,runtimeId:plannerRuntime})
  const runtimeIds=recovery?[failedRuntime,workerRuntime,secondWorkerRuntime,'stub']:[workerRuntime,secondWorkerRuntime,workerRuntime,'stub']
  const worktrees:ManagedWorktree[]=[]
  for(let index=0;index<runtimeIds.length;index++){
    const worktree=await api<ManagedWorktree>('/projects/'+project.id+'/managed-worktrees',{name:name+' worker '+index,
      workspace:join(temporary,name+'-worker-'+index),branch:name+'/worker-'+index,baseRef:'HEAD',runtimeId:runtimeIds[index]})
    await api('/projects/'+worktree.projectId+'/execution-authorization',{workspace:worktree.workspace,authorized:true})
    worktrees.push(worktree)
  }
  return {project,planner,worktrees}
}
async function generateAndStart(page:Page,project:Project,planner:Session,pool:ManagedWorktree[],objective:string){
  await chooseProject(page,project.name);await openCollaboration(page)
  const panel=page.locator('.collaboration-panel')
  await panel.getByLabel('Planning agent',{exact:true}).selectOption(planner.id)
  await panel.getByLabel('Objective',{exact:true}).fill(objective)
  await panel.getByRole('button',{name:'Generate task plan',exact:true}).click()
  await expect(panel.locator('[data-planner-state]')).toHaveAttribute('data-planner-state','SUCCEEDED',{timeout:15000})
  for(const worker of pool)await panel.locator('.collaboration-candidate[data-session="'+worker.sessionId+'"]').getByRole('checkbox').check()
  await panel.getByRole('button',{name:'Preview task allocation',exact:true}).click()
  const review=panel.locator('.collaboration-plan-review')
  await expect(review).toBeVisible()
  await expect(review.getByRole('button',{name:'Start reviewed collaboration',exact:true})).toBeDisabled()
  await review.getByLabel('I reviewed the task instructions, dependencies and assigned worktrees.',{exact:true}).check()
  await review.getByRole('button',{name:'Start reviewed collaboration',exact:true}).click()
  const detail=panel.locator('.collaboration-workflow-detail')
  await expect(detail).toBeVisible()
  const id=await detail.getAttribute('data-workflow');expect(id).toMatch(/^[a-f0-9-]{36}$/)
  return id!
}
async function approveNode(page:Page,key:string,expectedPath:string){
  const node=page.locator('.collaboration-node[data-node="'+key+'"]')
  await expect(node).toHaveAttribute('data-state','WAITING_APPROVAL',{timeout:15000})
  await node.getByRole('button',{name:'Open task',exact:true}).click()
  await expect(page.locator('.approval[data-status="PENDING"]')).toContainText(expectedPath)
  page.once('dialog',dialog=>dialog.accept())
  await page.getByRole('button',{name:'Approve',exact:true}).click()
  await expect(page.locator('.run-detail .section-title').first()).toContainText('Succeeded',{timeout:15000})
  await page.getByRole('button',{name:'Back to collaboration',exact:true}).click()
}

async function previewIntegration(page:Page,workflowId:string,targetProjectId:string){
  // The real Git snapshot completes before the review can render. Bind this click to its exact receipt.
  const [response]=await Promise.all([
    page.waitForResponse(response=>response.url()===base+'/api/v1/workflows/'+workflowId+'/integrations/preview'
      && response.request().method()==='POST' && response.request().postDataJSON()?.targetProjectId===targetProjectId,{timeout:30000}),
    page.locator('.collaboration-panel').getByRole('button',{name:'Preview integration',exact:true}).click()
  ])
  expect(response.status()).toBe(200)
  const receipt=await response.json() as WorkflowIntegration
  expect(receipt.workflowId).toBe(workflowId);expect(receipt.targetProjectId).toBe(targetProjectId)
  expect(receipt.state).toBe('PREVIEWED')
  return receipt
}

test.beforeAll(async()=>{
  temporary=await mkdtemp(join(tmpdir(),'ex-pilot-collaboration-browser-'))
  const gitConfig=join(temporary,'gitconfig');await writeFile(gitConfig,'')
  fixtureEnv={...process.env,GIT_CONFIG_NOSYSTEM:'1',GIT_CONFIG_GLOBAL:gitConfig,GIT_CONFIG_COUNT:'0'}
  modelServer=createServer(async(request,response)=>{
    try{
      if(request.method!=='POST'||request.url!=='/v1/chat/completions'||request.headers.authorization!=='Bearer '+fixtureKey)throw new Error('Unexpected fixture route or authorization')
      const chunks:Buffer[]=[];for await(const chunk of request)chunks.push(Buffer.from(chunk))
      const body=JSON.parse(Buffer.concat(chunks).toString('utf8'))
      if(body.stream!==true||!Array.isArray(body.messages))throw new Error('Expected native streamed request')
      requests.push(body)
      const prompt=body.messages.filter((item:{role:string})=>item.role==='user').map((item:{content?:string})=>item.content??'').join('\n')
      let content='',call:{id:string;name:'read_file'|'write_file';arguments:Record<string,string>}|undefined
      if(body.model==='m16-planner-fixture'){
        const recovery=prompt.includes('M16_RECOVERY_OBJECTIVE')
        content=JSON.stringify({name:recovery?'Reviewed recovery collaboration':'Reviewed delivery collaboration',nodes:recovery?[
          {key:'build',prompt:'M16_RECOVERY_BUILD: write recovery.txt with the fixture result, after normal tool approval.',dependsOn:[]},
          {key:'verify',prompt:'M16_RECOVERY_VERIFY: report only that this dependent fixture task ran; this is not an independent test.',dependsOn:['build']}
        ]:[
          {key:'alpha',prompt:'M16_DELIVERY_ALPHA: write alpha.txt through normal tool approval.',dependsOn:[]},
          {key:'beta',prompt:'M16_DELIVERY_BETA: write beta.txt through normal tool approval.',dependsOn:[]},
          {key:'verify',prompt:'M16_DELIVERY_VERIFY: report only that this dependent fixture task ran; this is not an independent test.',dependsOn:['alpha','beta']}
        ]})
      }else if(body.model==='m16-failed-fixture'){
        if(!prompt.includes('M16_RECOVERY_BUILD'))throw new Error('Failure fixture was assigned to an unexpected task')
        // Complete both model operations. Identical schema refusals then stop the harness;
        // the extra field is rejected before any tool execution or approval, as in NativeHarnessExecutionTest.
        const attempt=requests.filter(request=>request.model==='m16-failed-fixture').length
        call={id:'refused-read-'+attempt,name:'read_file',arguments:{path:'fixture.txt',extra:'same'}}
      }else if(['m16-worker-fixture','m16-second-worker-fixture'].includes(body.model)){
        if(!body.messages.some((item:{role:string})=>item.role==='tool')){
          if(prompt.includes('M16_DELIVERY_ALPHA'))call={id:'alpha-write',name:'write_file',arguments:{path:'alpha.txt',content:alphaText}}
          else if(prompt.includes('M16_DELIVERY_BETA'))call={id:'beta-write',name:'write_file',arguments:{path:'beta.txt',content:betaText}}
          else if(prompt.includes('M16_RECOVERY_BUILD'))call={id:'recovery-write',name:'write_file',arguments:{path:'recovery.txt',content:recoveryText}}
        }
        content='The local collaboration fixture task completed. This text is not independent verification.'
      }else throw new Error('Unexpected model '+body.model)
      const common={id:'m16-fixture-'+requests.length,object:'chat.completion.chunk',created:1,model:body.model}
      const delta=call?{role:'assistant',tool_calls:[{index:0,id:call.id,type:'function',function:{name:call.name,arguments:JSON.stringify(call.arguments)}}]}:{role:'assistant',content}
      response.writeHead(200,{'Content-Type':'text/event-stream','Cache-Control':'no-store'})
      response.write('data: '+JSON.stringify({...common,choices:[{index:0,delta,finish_reason:null}]})+'\n\n')
      response.write('data: '+JSON.stringify({...common,choices:[{index:0,delta:{},finish_reason:call?'tool_calls':'stop'}]})+'\n\n')
      response.end('data: '+JSON.stringify({...common,choices:[],usage:{prompt_tokens:30,completion_tokens:15,total_tokens:45}})+'\n\ndata: [DONE]\n\n')
    }catch(reason){fixtureErrors.push(reason instanceof Error?reason.message:String(reason));response.writeHead(500).end()}
  })
  modelServer.listen(0,'127.0.0.1');await once(modelServer,'listening')
  const address=modelServer.address();if(!address||typeof address==='string')throw new Error('No local fixture listener')
  const endpoint='http://127.0.0.1:'+address.port+'/v1/chat/completions'
  server=spawn('java',['-jar',serverJar,'--server.address=127.0.0.1','--server.port=0','--execvori.database.path='+join(temporary,'collaboration.db'),'--execvori.execution.max-concurrency=4'],{stdio:['ignore','pipe','pipe'],env:fixtureEnv})
  server.stdout?.on('data',chunk=>{log+=chunk.toString()});server.stderr?.on('data',chunk=>{log+=chunk.toString()})
  const started=Date.now();let ready=false
  while(Date.now()-started<45000){
    if(server.exitCode!==null)throw new Error('Collaboration server exited: '+log)
    const port=log.match(/Netty started on port (\d+)/)?.[1]
    if(port){base='http://127.0.0.1:'+port;try{const health=await fetch(base+'/actuator/health');if(health.ok&&(await health.json()).status==='UP'){ready=true;break}}catch{}}
    await new Promise(resolve=>setTimeout(resolve,150))
  }
  if(!ready)throw new Error('Collaboration server not ready: '+log)
  let settings=await api<WorkbenchSnapshot>('/workbench')
  settings=await api<WorkbenchSnapshot>('/workbench/providers',{expectedRevision:settings.revision,name:'M16 loopback fixture',kind:'native-api',enabled:true,endpoint,apiKeyEnvironment:'EX_NATIVE_API_KEY',apiKey:fixtureKey,allowLoopbackHttp:true,startupTimeoutSeconds:30,runTimeoutSeconds:300})
  const providerId=settings.providers[0]!.id
  for(const [name,model] of [['Planning Agent','m16-planner-fixture'],['Worker Alpha','m16-worker-fixture'],['Worker Beta','m16-second-worker-fixture'],['Failing Worker','m16-failed-fixture']]){
    settings=await api<WorkbenchSnapshot>('/workbench/models',{expectedRevision:settings.revision,name,providerId,model,maxTurns:6,maxToolCalls:8,maxReportedTokens:100000,maxCompletionTokens:4096,requestTimeoutSeconds:30,inputPricePerMillion:null,outputPricePerMillion:null,currency:'USD'})
    const modelId=settings.models.find(item=>item.model===model)!.id
    settings=await api<WorkbenchSnapshot>('/workbench/templates',{expectedRevision:settings.revision,name,modelId,instructions:'Follow the local fixture task. Produce only JSON when planning. Report confirmed tool results when executing.',approvalPolicy:model==='m16-planner-fixture'?'READ_ONLY':'ASK'})
  }
  const runtime=(name:string)=>settings.templates.find(item=>item.name===name)!.runtimeId
  plannerRuntime=runtime('Planning Agent');workerRuntime=runtime('Worker Alpha');secondWorkerRuntime=runtime('Worker Beta');failedRuntime=runtime('Failing Worker')
})
test.afterAll(async()=>{
  if(server&&server.exitCode===null&&server.signalCode===null){const done=once(server,'exit');server.kill('SIGTERM');const timer=setTimeout(()=>server?.kill('SIGKILL'),10000);try{await done}finally{clearTimeout(timer)}}
  if(modelServer)await new Promise<void>(resolve=>modelServer!.close(()=>resolve()))
  if(temporary)await rm(temporary,{recursive:true,force:true})
})

test('generated DAG allocation, native approval gates and reviewed Git integration work across themes and mobile Chinese',async({page},testInfo)=>{
  const {project,planner,worktrees}=await fixture('m16-delivery')
  const errors:string[]=[];page.on('pageerror',error=>errors.push(error.message))
  await page.goto(base)
  const id=await generateAndStart(page,project,planner,worktrees.slice(0,3),'M16_DELIVERY_OBJECTIVE: prepare independent alpha and beta changes, then coordinate the completed tasks.')
  const panel=page.locator('.collaboration-panel'),detail=panel.locator('.collaboration-workflow-detail')
  await expect(panel.locator('.collaboration-node[data-node="verify"]')).toHaveAttribute('data-state','QUEUED')
  await expect(panel.locator('.collaboration-node[data-node="verify"]')).toContainText('Waiting for successful dependencies')
  await expect(panel.locator('.collaboration-node[data-node="alpha"]')).toContainText('Worker Alpha')
  await expect(panel.locator('.collaboration-node[data-node="beta"]')).toContainText('Worker Beta')
  await approveNode(page,'alpha','alpha.txt')
  await expect(panel.locator('.collaboration-node[data-node="verify"]')).toHaveAttribute('data-state','QUEUED')
  await approveNode(page,'beta','beta.txt')
  await expect(detail).toHaveAttribute('data-state','REVIEW_REQUIRED',{timeout:15000})
  const workflow=await api<Workflow>('/workflows/'+id),target=worktrees[3]!
  const workerStatus=workflow.nodes.map(node=>({workspace:node.workspace,status:git(node.workspace,'status','--porcelain=v1'),head:git(node.workspace,'rev-parse','HEAD')}))
  expect(await readFile(join(workflow.nodes.find(node=>node.key==='alpha')!.workspace,'alpha.txt'),'utf8')).toBe(alphaText)
  expect(await readFile(join(workflow.nodes.find(node=>node.key==='beta')!.workspace,'beta.txt'),'utf8')).toBe(betaText)
  const initialTarget=git(target.workspace,'rev-parse','HEAD'),parentHead=git(project.workspace,'rev-parse','HEAD')
  await panel.getByLabel('Integration target',{exact:true}).selectOption(target.projectId)
  const previewed=await previewIntegration(page,id,target.projectId)
  const review=panel.locator('.collaboration-integration-review')
  await expect(review).toHaveAttribute('data-state','PREVIEWED')
  await expect(review).toHaveAttribute('data-integration',previewed.id)
  await expect(review).toContainText('alpha.txt');await expect(review).toContainText('beta.txt')
  await expect(review.getByRole('button',{name:'Apply reviewed integration',exact:true})).toBeDisabled()
  expect(git(target.workspace,'rev-parse','HEAD')).toBe(initialTarget)
  await review.getByLabel('I reviewed the source snapshots, changed paths and target branch shown here.',{exact:true}).check()
  await review.getByRole('button',{name:'Apply reviewed integration',exact:true}).click()
  await expect(review).toHaveAttribute('data-state','APPLIED')
  const receipt=await api<WorkflowIntegration>('/workflows/'+id+'/integrations/'+await review.getAttribute('data-integration'))
  expect(git(target.workspace,'rev-parse','HEAD')).toBe(receipt.resultHead)
  expect(git(target.workspace,'status','--porcelain=v1')).toBe('')
  expect(git(project.workspace,'rev-parse','HEAD')).toBe(parentHead)
  expect(await readFile(join(target.workspace,'alpha.txt'),'utf8')).toBe(alphaText)
  expect(await readFile(join(target.workspace,'beta.txt'),'utf8')).toBe(betaText)
  for(const item of workerStatus){expect(git(item.workspace,'status','--porcelain=v1')).toBe(item.status);expect(git(item.workspace,'rev-parse','HEAD')).toBe(item.head)}
  for(const theme of ['black','gray','white','soft']){
    await setPreferences(page, { theme: theme })
    await expect(page.locator('html')).toHaveAttribute('data-theme',theme)
    await review.screenshot({path:testInfo.outputPath('m16-integration-en-'+theme+'.png')})
  }
  await setPreferences(page, { language: 'zh' })
  await page.setViewportSize({width:390,height:844})
  await hideSidebar(page)
  await expect(page.getByRole('heading',{name:'Agent 协作',exact:true})).toBeVisible()
  await expect(review).toContainText('分支整合已完成')
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth+1)).toBe(true)
  await page.screenshot({path:testInfo.outputPath('m16-collaboration-zh-mobile.png'),fullPage:true})
  expect((await api<WorkflowAttempt[]>('/workflows/'+id+'/attempts?limit=100&offset=0')).length).toBe(3)
  expect(fixtureErrors).toEqual([]);expect(errors).toEqual([])
})

test('failure takeover keeps history, recovers the exact lost submission and refuses stale integration review',async({page},testInfo)=>{
  const {project,planner,worktrees}=await fixture('m16-recovery',true)
  const errors:string[]=[];page.on('pageerror',error=>errors.push(error.message))
  await page.goto(base)
  const id=await generateAndStart(page,project,planner,worktrees.slice(0,2),'M16_RECOVERY_OBJECTIVE: perform a build task and coordinate its dependent task after completion.')
  const panel=page.locator('.collaboration-panel'),build=panel.locator('.collaboration-node[data-node="build"]')
  await expect(build).toHaveAttribute('data-state','FAILED',{timeout:15000})
  await expect(panel.locator('.collaboration-node[data-node="verify"]')).toHaveAttribute('data-state','QUEUED')
  const before=await api<Workflow>('/workflows/'+id),oldRun=before.nodes.find(node=>node.key==='build')!.runId,dependent=before.nodes.find(node=>node.key==='verify')!.runId
  await build.getByRole('button',{name:'Reassign or take over',exact:true}).click()
  await build.getByLabel('Replacement worktree session',{exact:true}).selectOption(worktrees[2]!.sessionId)
  await build.getByLabel('Reason for reassignment or takeover',{exact:true}).fill('The fixture stopped after two confirmed schema refusals before tool execution; use the reviewed spare worktree.')
  await build.getByLabel('I reviewed the previous attempt and the replacement workspace before starting a fresh attempt.',{exact:true}).check()
  const replacementRequests:{key:string|undefined;body:string|null}[]=[]
  page.on('request',request=>{if(request.method()==='POST'&&request.url().endsWith('/workflows/'+id+'/nodes/build/replace'))replacementRequests.push({key:request.headers()['idempotency-key'],body:request.postData()})})
  await page.evaluate(workflowId=>{
    const send=window.fetch.bind(window);let discarded=false
    window.fetch=async(...arguments_)=>{
      const response=await send(...arguments_),input=arguments_[0],url=input instanceof Request?input.url:String(input)
      if(!discarded&&response.ok&&url.endsWith('/workflows/'+workflowId+'/nodes/build/replace')&&arguments_[1]?.method==='POST'){
        discarded=true;throw new TypeError('Synthetic response loss after the replacement attempt was durably accepted')
      }
      return response
    }
  },id)
  await build.getByRole('button',{name:'Start replacement attempt',exact:true}).click()
  await expect(panel.locator('.pending-collaboration')).toBeVisible()
  await expect(panel.getByRole('button',{name:'Generate task plan',exact:true})).toBeDisabled()
  await panel.getByRole('button',{name:'Back to project',exact:true}).click()
  await page.locator('.sidebar .nav-item').filter({hasText:'Planning Agent ·'}).first().click()
  await expect(page.getByRole('button',{name:'Start run',exact:true})).toBeDisabled()
  await openProjectTool(page, 'workflows')
  await expect(page.locator('.workflow-panel').getByRole('button',{name:'New workflow',exact:true})).toBeDisabled()
  await page.reload()
  await page.getByRole('button',{name:'Open pending collaboration',exact:true}).click()
  await rejectNextSubmissionCapability(page,base+'/api/v1/workflows/'+id+'/nodes/build/replace',
    ()=>panel.getByRole('button',{name:'Check collaboration submission',exact:true}).click())
  await expect(panel.locator('.pending-collaboration')).toBeVisible()
  await panel.getByRole('button',{name:'Check collaboration submission',exact:true}).click()
  await expect(panel.locator('.pending-collaboration')).toHaveCount(0)
  expect(replacementRequests).toHaveLength(3)
  expect(replacementRequests[0]).toEqual(replacementRequests[1]);expect(replacementRequests[0]).toEqual(replacementRequests[2])
  const after=await api<Workflow>('/workflows/'+id)
  expect(after.nodes.find(node=>node.key==='build')!.runId).not.toBe(oldRun)
  expect(after.nodes.find(node=>node.key==='build')!.sessionId).toBe(worktrees[2]!.sessionId)
  expect(after.nodes.find(node=>node.key==='verify')!.runId).toBe(dependent)
  const attempts=await api<WorkflowAttempt[]>('/workflows/'+id+'/attempts?limit=100&offset=0')
  expect(attempts.filter(item=>item.nodeKey==='build')).toHaveLength(2)
  expect(attempts.find(item=>item.runId===oldRun)?.current).toBe(false)
  expect(attempts.find(item=>item.current&&item.nodeKey==='build')?.sourceRunId).toBe(oldRun)
  await panel.locator('.collaboration-attempt-history>summary').click()
  await panel.locator('[data-attempt="'+oldRun+'"]').getByRole('button',{name:'Open attempt',exact:true}).click()
  await expect(page.getByRole('button',{name:'Retry',exact:true})).toBeDisabled()
  await page.getByRole('button',{name:'Back to collaboration',exact:true}).click()
  await approveNode(page,'build','recovery.txt')
  await expect(panel.locator('.collaboration-workflow-detail')).toHaveAttribute('data-state','REVIEW_REQUIRED',{timeout:15000})
  const target=worktrees[3]!,targetHead=git(target.workspace,'rev-parse','HEAD')
  await panel.getByLabel('Integration target',{exact:true}).selectOption(target.projectId)
  const previewed=await previewIntegration(page,id,target.projectId)
  const review=panel.locator('.collaboration-integration-review')
  await expect(review).toHaveAttribute('data-state','PREVIEWED')
  await expect(review).toHaveAttribute('data-integration',previewed.id)
  const firstReview=await review.getAttribute('data-integration')
  // This explicit fixture edit invalidates the reviewed snapshot; it is not a model-authored change.
  const changedText='Reviewed replacement content changed after the first integration preview.\n'
  await writeFile(join(worktrees[2]!.workspace,'recovery.txt'),changedText)
  await review.getByLabel('I reviewed the source snapshots, changed paths and target branch shown here.',{exact:true}).check()
  const rejected=page.waitForResponse(response=>response.url().endsWith('/integrations/'+firstReview+'/apply')&&response.request().method()==='POST')
  await review.getByRole('button',{name:'Apply reviewed integration',exact:true}).click()
  expect((await rejected).status()).toBe(409)
  expect(git(target.workspace,'rev-parse','HEAD')).toBe(targetHead)
  await expect(review.getByRole('button',{name:'Apply reviewed integration',exact:true})).toBeDisabled()
  const refreshed=await previewIntegration(page,id,target.projectId)
  await expect(review).not.toHaveAttribute('data-integration',firstReview!)
  await expect(review).toHaveAttribute('data-integration',refreshed.id)
  await review.getByLabel('I reviewed the source snapshots, changed paths and target branch shown here.',{exact:true}).check()
  await review.getByRole('button',{name:'Apply reviewed integration',exact:true}).click()
  await expect(review).toHaveAttribute('data-state','APPLIED')
  expect(await readFile(join(target.workspace,'recovery.txt'),'utf8')).toBe(changedText)
  expect((await api<WorkflowAttempt[]>('/workflows/'+id+'/attempts?limit=100&offset=0')).length).toBe(3)
  expect(requests.filter(request=>request.model==='m16-failed-fixture')).toHaveLength(2)
  await panel.locator('.collaboration-attempt-history>summary').click()
  await panel.locator('.collaboration-attempt-history').screenshot({path:testInfo.outputPath('m16-failure-takeover-history.png')})
  expect(fixtureErrors).toEqual([]);expect(errors).toEqual([])
})
