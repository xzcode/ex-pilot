<script setup lang="ts">
import { computed,onMounted,onUnmounted,reactive,ref,watch } from 'vue'
import { get,post,terminal,isDefinitiveSubmissionRejection,type Project,type Session,type ManagedRun,type ManagedWorktree,type Grant,type Guard,type Runtime,type Workflow,type WorkflowNode } from './api'
import { usePreferences,formatDate } from './preferences'
import { profileName,type WorkbenchSnapshot } from './workbench'
import { collaborationSubmission,saveCollaborationSubmission,clearCollaborationSubmission,collaborationSubmissionPath,
  validWorkflowPlan,validWorkflow,validIntegration,planBody,plannerPrompt,loadCollaborationDraft,saveCollaborationDraft,
  type CollaborationSubmission,type WorkflowPlan,type WorkflowAttempt,type WorkflowIntegration } from './collaboration'
import './collaboration.css'

const props=defineProps<{project:Project;session?:Session;workbench?:WorkbenchSnapshot;runtimes:Runtime[];authorized:boolean;guarded:boolean;parentBusy:boolean;pendingOther:boolean;focusId?:string}>()
const emit=defineEmits<{close:[];selected:[workflow:Workflow];openNode:[workflow:Workflow,node:WorkflowNode];openWorkspace:[worktree:ManagedWorktree];openPlanner:[runId:string];openProject:[projectId:string]}>()
const {t}=usePreferences()
interface Candidate {worktree:ManagedWorktree;session:Session;grant:Grant;guard:Guard|null}
const PAGE=20,ATTEMPT_PAGE=100
const draft=loadCollaborationDraft(props.project.id)
const objective=ref(draft?.objective??''),name=ref(draft?.name??''),concurrency=ref(draft?.concurrency??2)
const plannerSessionId=ref(draft?.plannerSessionId??props.session?.id??''),sourceRunId=ref(draft?.sourceRunId??'')
const plannerSessions=ref<Session[]>([]),plannerRuns=ref<ManagedRun[]>([]),plannerOffset=ref(0),sourceRun=ref<ManagedRun>()
const candidates=ref<Candidate[]>([]),candidateSessionIds=ref<string[]>(draft?.candidateSessionIds??[])
const preview=ref<WorkflowPlan>(),reviewed=ref(false),busy=ref(false),loadingOptions=ref(false),previewing=ref(false)
const error=ref(''),notice=ref(''),workflows=ref<Workflow[]>([]),offset=ref(0),selected=ref<Workflow>()
const selectedId=ref(props.focusId??draft?.workflowId??''),attempts=ref<WorkflowAttempt[]>([]),attemptOffset=ref(0),moreAttempts=ref(false)
const replacement=reactive({key:'',expectedRunId:'',sessionId:'',reason:'',reviewed:false})
const integrations=ref<WorkflowIntegration[]>([]),integrationId=ref(''),targetProjectId=ref(''),integrationReviewed=ref(false)
const recoveryStopped=ref(false),recoveryReviewed=ref(false),recoveryNotes=ref('')
let disposed=false,optionsEpoch=0,runListEpoch=0,sourceEpoch=0,previewEpoch=0,listEpoch=0,detailEpoch=0,integrationEpoch=0
let polling=false,timer:ReturnType<typeof setInterval>|undefined
const lifetime=new AbortController()
const blocked=computed(()=>props.parentBusy||props.pendingOther||!!collaborationSubmission.value||busy.value)
const editingBlocked=computed(()=>blocked.value||loadingOptions.value||previewing.value)
const localKinds=new Set(['native-api','codex','claude-code','opencode'])
const planner=computed(()=>plannerSessions.value.find(item=>item.id===plannerSessionId.value))
const integration=computed(()=>integrations.value.find(item=>item.id===integrationId.value))
const sourceIdentity=computed(()=>JSON.stringify([sourceRunId.value,name.value,concurrency.value,[...candidateSessionIds.value].sort()]))
const canGenerate=computed(()=>!!planner.value&&props.authorized&&!props.guarded&&!editingBlocked.value&&!!objective.value.trim()
  &&(!sourceRun.value||terminal(sourceRun.value.run.state)))
const canPreview=computed(()=>props.authorized&&!props.guarded&&sourceRun.value?.run.state==='SUCCEEDED'&&candidateSessionIds.value.length>0&&candidateSessionIds.value.length<=256
  &&Number.isInteger(concurrency.value)&&concurrency.value>=1&&concurrency.value<=256&&!editingBlocked.value)
const currentProjects=computed(()=>new Set([...(selected.value?.nodes.map(node=>node.projectId)??[]),...attempts.value.map(attempt=>attempt.projectId)]))
const targetOptions=computed(()=>Array.from(new Map(candidates.value.filter(item=>item.grant.authorized&&!item.guard&&!currentProjects.value.has(item.worktree.projectId))
  .map(item=>[item.worktree.projectId,item])).values()))
const replacementOptions=computed(()=>candidates.value.filter(item=>eligible(item)&&!currentProjects.value.has(item.worktree.projectId)))
const allSucceeded=computed(()=>!!selected.value&&selected.value.nodes.every(node=>node.runState==='SUCCEEDED'))
const planSession=(id:string)=>candidates.value.find(item=>item.session.id===id)
const runtimeName=(id:string)=>profileName(props.workbench,id)
const short=(value:string)=>value.slice(0,12)
const message=(reason:unknown)=>reason instanceof Error?reason.message:String(reason)
function baseRuntime(id:string){return props.workbench?.profiles.find(item=>item.runtimeId===id)?.baseRuntimeId??id}
function available(id:string){return props.runtimes.some(item=>item.id===id&&item.available)&&props.workbench?.profiles.find(item=>item.runtimeId===id)?.selectable!==false}
function eligible(item:Candidate){return item.grant.authorized&&!item.guard&&available(item.session.runtimeId)&&!['remote','engineering'].includes(baseRuntime(item.session.runtimeId))}
function stateLabel(state:string){
  switch(state){
    case 'QUEUED':return t('queued');case 'RUNNING':return t('running');case 'WAITING_APPROVAL':return t('waiting')
    case 'PAUSED':return t('paused');case 'RECOVERING':return t('recovering');case 'SUCCEEDED':return t('succeeded')
    case 'FAILED':return t('failed');case 'CANCELED':return t('canceled');case 'CANCELING':return t('workflowCanceling')
    case 'REVIEW_REQUIRED':return t('workflowReviewRequired');default:return state
  }
}
function integrationLabel(state:WorkflowIntegration['state']){
  switch(state){
    case 'PREVIEWED':return t('collaborationIntegrationPreviewed');case 'CONFLICTED':return t('collaborationIntegrationConflicted')
    case 'APPLYING':return t('collaborationIntegrationApplying');case 'APPLIED':return t('collaborationIntegrationDone')
    case 'RECOVERY_REQUIRED':return t('collaborationIntegrationRecovering');case 'RETIRED':return t('collaborationIntegrationRetired')
  }
}
function queuedReason(node:WorkflowNode){
  if(selected.value&&['PAUSED','FAILED','CANCELED','CANCELING'].includes(selected.value.state))return t('collaborationGraphStopped')
  return node.dependsOn.some(key=>selected.value?.nodes.find(item=>item.key===key)?.runState!=='SUCCEEDED')
    ?t('collaborationDependencyWaiting'):t('collaborationRunWaiting')
}
function remember(){
  saveCollaborationDraft(props.project.id,{objective:objective.value,name:name.value,concurrency:concurrency.value,
    plannerSessionId:plannerSessionId.value,sourceRunId:sourceRunId.value,candidateSessionIds:[...candidateSessionIds.value],workflowId:selectedId.value})
}
function invalidatePreview(){++previewEpoch;preview.value=undefined;reviewed.value=false;previewing.value=false}
watch(sourceIdentity,invalidatePreview,{flush:'sync'})
watch([objective,name,concurrency,plannerSessionId,sourceRunId,candidateSessionIds,selectedId],remember,{deep:true,flush:'sync'})
watch(plannerSessionId,(id,old)=>{if(id!==old){sourceRunId.value='';sourceRun.value=undefined;void loadPlannerRuns(0)}},{flush:'sync'})
watch(sourceRunId,()=>{invalidatePreview();void loadSource()})
watch(()=>JSON.stringify([integration.value?.id,integration.value?.sha256,integration.value?.state,targetProjectId.value]),()=>{
  integrationReviewed.value=false;recoveryStopped.value=false;recoveryReviewed.value=false;recoveryNotes.value=''
},{flush:'sync'})
watch(()=>selected.value?.nodes.map(node=>node.key+':'+node.runId).join(','),()=>{
  if(replacement.key&&selected.value?.nodes.find(node=>node.key===replacement.key)?.runId!==replacement.expectedRunId){
    replacement.key='';notice.value=t('collaborationReplacementChanged')
  }
  integrationReviewed.value=false
})
async function allPages<T>(path:string){
  const result:T[]=[]
  for(let at=0;;at+=100){const page=await get<T[]>(path+'&limit=100&offset='+at,lifetime.signal);if(!Array.isArray(page))throw new Error(t('collaborationInvalidResponse'));result.push(...page);if(page.length<100)return result}
}
async function loadOptions(){
  if(loadingOptions.value||busy.value)return
  const epoch=++optionsEpoch,projectId=props.project.id
  loadingOptions.value=true;error.value=''
  try {
    const [sessions,worktrees]=await Promise.all([
      allPages<Session>('/sessions?projectId='+projectId),allPages<ManagedWorktree>('/projects/'+projectId+'/managed-worktrees?')
    ])
    const ready=worktrees.filter(item=>item.state==='READY'),items:Candidate[]=[]
    for(let index=0;index<ready.length;index+=6){
      const batch=await Promise.all(ready.slice(index,index+6).map(async worktree=>{
        const [sessions,grant,guard]=await Promise.all([allPages<Session>('/sessions?projectId='+worktree.projectId),
          get<Grant>('/projects/'+worktree.projectId+'/execution-authorization',lifetime.signal),
          get<Guard|null>('/projects/'+worktree.projectId+'/execution-guard',lifetime.signal)])
        return sessions.filter(session=>!['remote','engineering'].includes(baseRuntime(session.runtimeId))).map(session=>({worktree,session,grant,guard}))
      }))
      items.push(...batch.flat())
    }
    if(disposed||epoch!==optionsEpoch||projectId!==props.project.id)return
    plannerSessions.value=sessions.filter(item=>localKinds.has(baseRuntime(item.runtimeId)))
    candidates.value=items
    candidateSessionIds.value=candidateSessionIds.value.filter(id=>items.some(item=>item.session.id===id))
    if(!plannerSessions.value.some(item=>item.id===plannerSessionId.value))plannerSessionId.value=plannerSessions.value[0]?.id??''
    await loadPlannerRuns(plannerOffset.value)
  }catch(reason){if(!disposed&&epoch===optionsEpoch)error.value=message(reason)}
  finally{if(!disposed&&epoch===optionsEpoch)loadingOptions.value=false}
}
async function loadPlannerRuns(at=0){
  const id=plannerSessionId.value,epoch=++runListEpoch
  plannerRuns.value=[];plannerOffset.value=at
  if(!id)return
  try {
    const runs=await get<ManagedRun[]>('/runs?sessionId='+id+'&limit='+PAGE+'&offset='+at,lifetime.signal)
    if(disposed||epoch!==runListEpoch||id!==plannerSessionId.value)return
    plannerRuns.value=runs
    if(sourceRunId.value)await loadSource()
  }catch(reason){if(!disposed&&epoch===runListEpoch)error.value=message(reason)}
}
async function loadSource(){
  const id=sourceRunId.value,sessionId=plannerSessionId.value,epoch=++sourceEpoch
  if(sourceRun.value?.run.id!==id)sourceRun.value=undefined
  if(!id)return
  try {
    const value=await get<ManagedRun>('/runs/'+id,lifetime.signal)
    if(disposed||epoch!==sourceEpoch||id!==sourceRunId.value||sessionId!==plannerSessionId.value)return
    if(value.run.sessionId!==sessionId)throw new Error(t('collaborationInvalidResponse'))
    sourceRun.value=value
    plannerRuns.value=plannerRuns.value.map(item=>item.run.id===id?value:item)
  }catch(reason){if(!disposed&&epoch===sourceEpoch)error.value=message(reason)}
}
async function loadWorkflows(at=offset.value){
  const epoch=++listEpoch,projectId=props.project.id
  try {
    const values=await get<Workflow[]>('/workflows?projectId='+projectId+'&limit='+PAGE+'&offset='+at,lifetime.signal)
    if(disposed||epoch!==listEpoch||projectId!==props.project.id)return
    if(!values.every(value=>validWorkflow(value,projectId)))throw new Error(t('collaborationInvalidResponse'))
    workflows.value=values;offset.value=at
    if(!selectedId.value&&values.length)selectedId.value=values[0]!.id
    if(selectedId.value)await loadDetail(selectedId.value)
  }catch(reason){if(!disposed&&epoch===listEpoch)error.value=message(reason)}
}
async function loadDetail(id:string){
  const epoch=++detailEpoch,projectId=props.project.id
  try {
    const [workflow,history,reviews]=await Promise.all([
      get<Workflow>('/workflows/'+id,lifetime.signal),get<WorkflowAttempt[]>('/workflows/'+id+'/attempts?limit='+ATTEMPT_PAGE+'&offset=0',lifetime.signal),
      get<WorkflowIntegration[]>('/workflows/'+id+'/integrations',lifetime.signal)
    ])
    if(disposed||epoch!==detailEpoch||id!==selectedId.value||projectId!==props.project.id)return
    if(!validWorkflow(workflow,projectId)||!Array.isArray(history)||!reviews.every(review=>validIntegration(review,id)))throw new Error(t('collaborationInvalidResponse'))
    const changed=selected.value?.id!==id
    selected.value=workflow;emit('selected',workflow)
    const index=workflows.value.findIndex(item=>item.id===id);if(index>=0)workflows.value[index]=workflow
    if(changed||!attempts.value.length){attempts.value=history;attemptOffset.value=0;moreAttempts.value=history.length===ATTEMPT_PAGE;replacement.key='';integrationId.value=''}
    else {const first=new Map(history.map(item=>[item.runId,item]));attempts.value=[...history,...attempts.value.filter(item=>!first.has(item.runId))]}
    integrations.value=reviews
    if(!reviews.some(item=>item.id===integrationId.value))integrationId.value=reviews[0]?.id??''
  }catch(reason){if(!disposed&&epoch===detailEpoch)error.value=message(reason)}
}
async function selectWorkflow(id:string){
  if(blocked.value)return
  selectedId.value=id;selected.value=undefined;attempts.value=[];integrations.value=[];integrationId.value='';targetProjectId.value=''
  await loadDetail(id)
}
async function loadMoreAttempts(){
  const id=selectedId.value,epoch=detailEpoch,next=attemptOffset.value+ATTEMPT_PAGE
  if(!id||busy.value)return
  busy.value=true
  try {
    const values=await get<WorkflowAttempt[]>('/workflows/'+id+'/attempts?limit='+ATTEMPT_PAGE+'&offset='+next,lifetime.signal)
    if(disposed||id!==selectedId.value||epoch!==detailEpoch)return
    const known=new Set(attempts.value.map(item=>item.runId));attempts.value.push(...values.filter(item=>!known.has(item.runId)))
    attemptOffset.value=next;moreAttempts.value=values.length===ATTEMPT_PAGE
  }catch(reason){if(!disposed&&id===selectedId.value)error.value=message(reason)}finally{busy.value=false}
}
async function refresh(){await Promise.all([loadOptions(),loadWorkflows()])}
async function inspectPlan(){
  if(!canPreview.value)return
  const projectId=props.project.id,identity=sourceIdentity.value,epoch=++previewEpoch
  const body={projectId,sourceRunId:sourceRunId.value,candidateSessionIds:[...candidateSessionIds.value],maxConcurrency:concurrency.value,...(name.value.trim()?{name:name.value.trim()}:{})}
  previewing.value=true;preview.value=undefined;reviewed.value=false;error.value='';notice.value=''
  try {
    const value=await post<WorkflowPlan>('/workflows/plans/preview',body)
    if(disposed||epoch!==previewEpoch||projectId!==props.project.id||identity!==sourceIdentity.value)return
    if(!validWorkflowPlan(value)||value.projectId!==projectId||value.sourceRunId!==body.sourceRunId
      ||value.maxConcurrency!==body.maxConcurrency||value.nodes.some(node=>!body.candidateSessionIds.includes(node.sessionId)))throw new Error(t('collaborationInvalidResponse'))
    preview.value=value
  }catch(reason){if(!disposed&&epoch===previewEpoch)error.value=message(reason)}finally{if(!disposed&&epoch===previewEpoch)previewing.value=false}
}
async function startRequest(request:CollaborationSubmission){
  if(blocked.value)return
  try{saveCollaborationSubmission(request)}catch(reason){error.value=message(reason);return}
  await resolveSubmission()
}
async function generate(){
  if(!canGenerate.value||!planner.value)return
  await startRequest({kind:'planner',key:crypto.randomUUID(),projectId:props.project.id,body:{sessionId:planner.value.id,prompt:plannerPrompt(objective.value.trim()),scenario:'normal'}})
}
async function start(){
  if(!preview.value||!reviewed.value||blocked.value)return
  await startRequest({kind:'plan',key:crypto.randomUUID(),projectId:props.project.id,body:planBody(preview.value)})
}
async function resolveSubmission(){
  const request=collaborationSubmission.value,projectId=props.project.id
  if(!request||busy.value||props.parentBusy||request.projectId!==projectId)return
  busy.value=true;error.value='';notice.value=''
  try {
    const result=await post<unknown>(collaborationSubmissionPath(request),request.body,request.key)
    if(request.kind==='planner'){
      const run=result as ManagedRun
      if(!run?.run||typeof run.run.id!=='string'||run.run.sessionId!==request.body.sessionId)throw new Error(t('collaborationInvalidResponse'))
      const saved=loadCollaborationDraft(projectId)
      if(saved)saveCollaborationDraft(projectId,{...saved,plannerSessionId:request.body.sessionId,sourceRunId:run.run.id})
      clearCollaborationSubmission(request.key)
      if(disposed||projectId!==props.project.id)return
      plannerSessionId.value=request.body.sessionId;sourceRunId.value=run.run.id;sourceRun.value=run
      plannerRuns.value=[run,...plannerRuns.value.filter(item=>item.run.id!==run.run.id)]
      notice.value=t('collaborationPlannerCreated')
    }else if(request.kind==='plan'||request.kind==='replace'){
      if(!validWorkflow(result,projectId)||(request.kind==='replace'&&result.id!==request.workflowId))throw new Error(t('collaborationInvalidResponse'))
      const saved=loadCollaborationDraft(projectId);if(saved)saveCollaborationDraft(projectId,{...saved,workflowId:result.id})
      clearCollaborationSubmission(request.key)
      if(disposed||projectId!==props.project.id)return
      selectedId.value=result.id;selected.value=result;emit('selected',result);replacement.key='';invalidatePreview()
      notice.value=t(request.kind==='plan'?'collaborationStarted':'collaborationReplacementSuccess')
      await loadWorkflows(0)
    }else {
      if(!validIntegration(result,request.workflowId)||result.id!==request.integrationId
        ||(request.kind==='integration'&&(result.sha256!==request.body.sha256||!['APPLIED','RECOVERY_REQUIRED'].includes(result.state)))
        ||(request.kind==='reconcile'&&result.state!=='RETIRED'))throw new Error(t('collaborationInvalidResponse'))
      clearCollaborationSubmission(request.key)
      if(disposed||projectId!==props.project.id)return
      selectedId.value=request.workflowId;integrationId.value=result.id;integrationReviewed.value=false
      await loadDetail(request.workflowId)
    }
  }catch(reason){
    if(isDefinitiveSubmissionRejection(reason)){
      clearCollaborationSubmission(request.key)
      if(!disposed&&(request.kind==='integration'||request.kind==='reconcile')&&request.workflowId===selectedId.value)await loadDetail(request.workflowId)
    }
    if(!disposed&&projectId===props.project.id){error.value=message(reason);if(request.kind==='integration')integrationReviewed.value=false}
  }finally{busy.value=false}
}
function beginReplace(node:WorkflowNode){
  if(blocked.value)return
  replacement.key=node.key;replacement.expectedRunId=node.runId;replacement.sessionId='';replacement.reason='';replacement.reviewed=false
}
async function replace(){
  if(!selected.value||!replacement.reviewed||!replacement.sessionId||!replacement.reason.trim()
    ||selected.value.nodes.find(node=>node.key===replacement.key)?.runId!==replacement.expectedRunId)return
  await startRequest({kind:'replace',key:crypto.randomUUID(),projectId:props.project.id,workflowId:selected.value.id,nodeKey:replacement.key,
    body:{expectedRunId:replacement.expectedRunId,targetSessionId:replacement.sessionId,reason:replacement.reason.trim()}})
}
async function cancel(){
  const id=selectedId.value
  if(!id||busy.value||props.parentBusy)return
  busy.value=true;error.value=''
  try{await post('/workflows/'+id+'/cancel');if(!disposed&&selectedId.value===id)await loadDetail(id)}
  catch(reason){if(!disposed)error.value=message(reason)}finally{busy.value=false}
}
function openAttempt(attempt:WorkflowAttempt){
  const workflow=selected.value,node=workflow?.nodes.find(item=>item.key===attempt.nodeKey)
  if(!workflow||!node)return
  emit('openNode',workflow,{...node,sessionId:attempt.sessionId,projectId:attempt.projectId,runId:attempt.runId,runtimeId:attempt.runtimeId,
    workspace:attempt.workspace,branch:attempt.branch,baseCommit:attempt.baseCommit,runState:attempt.runState})
}
async function inspectIntegration(){
  const workflowId=selectedId.value,target=targetProjectId.value,epoch=++integrationEpoch
  if(!workflowId||!target||!allSucceeded.value||blocked.value)return
  busy.value=true;error.value='';integrationReviewed.value=false
  try {
    const value=await post<WorkflowIntegration>('/workflows/'+workflowId+'/integrations/preview',{targetProjectId:target})
    if(disposed||epoch!==integrationEpoch||workflowId!==selectedId.value||target!==targetProjectId.value)return
    if(!validIntegration(value,workflowId)||value.targetProjectId!==target||!['PREVIEWED','CONFLICTED'].includes(value.state))throw new Error(t('collaborationInvalidResponse'))
    integrations.value=[value,...integrations.value.filter(item=>item.id!==value.id)];integrationId.value=value.id
  }catch(reason){if(!disposed&&epoch===integrationEpoch)error.value=message(reason)}finally{busy.value=false}
}
async function applyIntegration(){
  const value=integration.value
  if(!value||value.state!=='PREVIEWED'||!integrationReviewed.value||blocked.value)return
  await startRequest({kind:'integration',key:crypto.randomUUID(),projectId:props.project.id,workflowId:value.workflowId,integrationId:value.id,body:{sha256:value.sha256}})
}
async function retireIntegration(){
  const value=integration.value
  if(!value||value.state!=='RECOVERY_REQUIRED'||!recoveryStopped.value||!recoveryReviewed.value||!recoveryNotes.value.trim()||blocked.value)return
  await startRequest({kind:'reconcile',key:crypto.randomUUID(),projectId:props.project.id,workflowId:value.workflowId,integrationId:value.id,
    body:{confirmedStopped:true,confirmedTargetReviewed:true,notes:recoveryNotes.value.trim()}})
}
async function tick(){
  if(disposed||polling||busy.value||loadingOptions.value)return
  polling=true
  try {
    const work:Promise<unknown>[]=[]
    if(sourceRunId.value&&sourceRun.value&&!terminal(sourceRun.value.run.state))work.push(loadSource())
    if(selectedId.value)work.push(loadDetail(selectedId.value))
    await Promise.all(work)
  }finally{polling=false}
}
onMounted(()=>{void refresh();timer=setInterval(()=>void tick(),1800)})
onUnmounted(()=>{remember();disposed=true;++optionsEpoch;++runListEpoch;++sourceEpoch;++previewEpoch;++listEpoch;++detailEpoch;++integrationEpoch;lifetime.abort();if(timer)clearInterval(timer)})
</script>
<template>
  <section class="collaboration-panel" :aria-label="t('collaborationTitle')">
    <header class="collaboration-head"><div><h2>{{t('collaborationTitle')}}</h2><p>{{project.name}}</p><p class="muted">{{t('collaborationIntro')}}</p></div><div class="actions"><button :disabled="busy||parentBusy||loadingOptions" @click="refresh">{{t('collaborationRefresh')}}</button><button :disabled="busy||parentBusy" @click="emit('close')">{{t('collaborationBack')}}</button></div></header>
    <p v-if="error" class="error" role="alert">{{error}}</p><p v-if="notice" class="collaboration-status" role="status">{{notice}}</p>
    <section v-if="collaborationSubmission" class="notice pending-collaboration" role="status"><div><b>{{t('collaborationPending')}}</b><p>{{t('collaborationPendingNote')}}</p></div><button v-if="collaborationSubmission.projectId===project.id" :disabled="busy||parentBusy" @click="resolveSubmission">{{t('collaborationCheckPending')}}</button><button v-else :disabled="busy||parentBusy" @click="emit('openProject',collaborationSubmission.projectId)">{{t('collaborationOpenPending')}}</button></section>
    <p v-if="pendingOther" class="notice">{{t('collaborationOtherPending')}}</p>
    <section class="collaboration-stage" :aria-label="t('collaborationPlanStage')">
      <h3>{{t('collaborationPlanStage')}}</h3><p class="muted">{{t('collaborationPlannerNote')}}</p>
      <p v-if="!plannerSessions.length&&!loadingOptions" class="notice">{{t('collaborationNoPlanner')}}</p>
      <div class="form-stack">
        <div class="collaboration-controls"><label>{{t('collaborationPlanner')}}<select v-model="plannerSessionId" :aria-label="t('collaborationPlanner')" :disabled="editingBlocked"><option value="" disabled>{{t('collaborationChoosePlanner')}}</option><option v-for="item in plannerSessions" :key="item.id" :value="item.id" :disabled="!available(item.runtimeId)">{{runtimeName(item.runtimeId)}} · {{short(item.id)}}</option></select></label><label>{{t('collaborationName')}}<input v-model="name" maxlength="256" :placeholder="t('collaborationGeneratedName')" :disabled="editingBlocked"></label></div>
        <label>{{t('collaborationObjective')}}<textarea v-model="objective" rows="4" maxlength="14000" :disabled="editingBlocked"></textarea></label>
        <p v-if="!authorized||guarded" class="notice">{{t('collaborationNeedsGrant')}}</p>
        <div class="actions"><button class="primary" :disabled="!canGenerate" @click="generate">{{t('collaborationGenerate')}}</button></div>
        <label>{{t('collaborationPlannerResult')}}<select v-model="sourceRunId" :aria-label="t('collaborationPlannerResult')" :disabled="editingBlocked"><option value="">{{t('collaborationChooseResult')}}</option><option v-if="sourceRun&&!plannerRuns.some(item=>item.run.id===sourceRun?.run.id)" :value="sourceRun.run.id">{{short(sourceRun.run.id)}} · {{stateLabel(sourceRun.run.state)}}</option><option v-for="item in plannerRuns" :key="item.run.id" :value="item.run.id">{{short(item.run.id)}} · {{stateLabel(item.run.state)}} · {{formatDate(item.run.createdAt)}}</option></select></label>
        <div class="pager"><button :disabled="editingBlocked||plannerOffset===0" @click="loadPlannerRuns(Math.max(0,plannerOffset-PAGE))">{{t('prev')}}</button><button :disabled="editingBlocked||plannerRuns.length<PAGE" @click="loadPlannerRuns(plannerOffset+PAGE)">{{t('next')}}</button></div>
        <div v-if="sourceRun" class="actions"><span class="pill neutral" :data-planner-state="sourceRun.run.state">{{stateLabel(sourceRun.run.state)}}</span><button :disabled="busy||parentBusy" @click="emit('openPlanner',sourceRun.run.id)">{{t('collaborationOpenPlanner')}}</button></div>
      </div>
    </section>
    <section class="collaboration-stage" :aria-label="t('collaborationAssignStage')">
      <div class="collaboration-heading"><h3>{{t('collaborationAssignStage')}}</h3><button :disabled="editingBlocked" @click="loadOptions">{{t('collaborationRefreshPool')}}</button></div>
      <p class="muted">{{t('collaborationPoolNote')}}</p><p v-if="!candidates.length&&!loadingOptions" class="notice">{{t('collaborationNoPool')}}</p>
      <div class="collaboration-pool" :aria-label="t('collaborationPool')">
        <article v-for="item in candidates" :key="item.session.id" class="collaboration-card collaboration-candidate" :data-session="item.session.id" :data-project="item.worktree.projectId">
          <label class="checkbox-label"><input v-model="candidateSessionIds" type="checkbox" :value="item.session.id" :disabled="editingBlocked||!eligible(item)||(!candidateSessionIds.includes(item.session.id)&&candidateSessionIds.length>=256)"><span><b>{{runtimeName(item.session.runtimeId)}}</b><small>{{item.worktree.branch}} · {{short(item.session.id)}}</small></span></label>
          <code>{{item.worktree.workspace}}</code><small class="muted">{{t('workflowBase')}} · {{short(item.worktree.baseCommit)}}</small>
          <div class="actions"><span class="pill neutral">{{eligible(item)?t('collaborationReady'):t('collaborationUnavailable')}}</span><button :disabled="busy||parentBusy" @click="emit('openWorkspace',item.worktree)">{{t('collaborationManageWorkspace')}}</button></div>
        </article>
      </div>
      <div class="collaboration-controls"><label>{{t('collaborationParallel')}}<input v-model.number="concurrency" type="number" min="1" max="256" :disabled="editingBlocked"></label><p class="muted">{{t('collaborationSelectedWorkers')}} · {{candidateSessionIds.length}} / 256</p></div>
      <p v-if="!sourceRun||sourceRun.run.state!=='SUCCEEDED'||!candidateSessionIds.length" class="muted">{{t('collaborationPlanUnavailable')}}</p>
      <div class="actions"><button :disabled="!canPreview" @click="inspectPlan">{{t(previewing?'busy':'collaborationPreview')}}</button></div>
      <p class="muted">{{t('collaborationPreviewNote')}}</p>
      <div v-if="preview" class="collaboration-review collaboration-plan-review" :data-plan-sha="preview.sha256">
        <h4>{{preview.name}}</h4><div class="collaboration-tasks" :aria-label="t('collaborationPlanTasks')">
          <article v-for="node in preview.nodes" :key="node.key" class="collaboration-card" :data-plan-node="node.key">
            <h4>{{node.key}}</h4><p><b>{{t('collaborationAssignment')}}</b> · {{runtimeName(preview.assignments.find(item=>item.key===node.key)?.runtimeId??'')}}</p>
            <code>{{planSession(node.sessionId)?.worktree.branch}}</code><code>{{planSession(node.sessionId)?.worktree.workspace}}</code>
            <p class="muted">{{t('collaborationDependencies')}} · {{node.dependsOn.join(', ')||t('collaborationIndependent')}}</p>
            <details open><summary>{{t('collaborationTaskInstructions')}}</summary><pre>{{node.prompt}}</pre></details>
            <details><summary>{{t('collaborationReason')}}</summary><p>{{preview.assignments.find(item=>item.key===node.key)?.reason}}</p></details>
          </article>
        </div>
        <details><summary>{{t('collaborationPlanIdentity')}}</summary><dl class="collaboration-identity"><dt>{{t('collaborationSourceRun')}}</dt><dd>{{preview.sourceRunId}}</dd><dt>{{t('collaborationSourceHash')}}</dt><dd>{{preview.sourceSha256}}</dd><dt>{{t('collaborationReviewHash')}}</dt><dd>{{preview.sha256}}</dd></dl></details>
        <label class="checkbox-label"><input v-model="reviewed" type="checkbox" :disabled="blocked">{{t('collaborationPlanReview')}}</label>
        <div class="actions"><button class="primary" :disabled="blocked||!reviewed" @click="start">{{t('collaborationStart')}}</button></div>
      </div>
    </section>
    <section class="collaboration-stage" :aria-label="t('collaborationWorkflowStage')">
      <h3>{{t('collaborationWorkflowStage')}}</h3><p v-if="!workflows.length" class="muted">{{t('collaborationNoWorkflows')}}</p>
      <div class="collaboration-workflow-layout">
        <nav class="collaboration-workflow-list" :aria-label="t('collaborationWorkflows')"><button v-for="workflow in workflows" :key="workflow.id" :class="['collaboration-workflow-item',{active:selectedId===workflow.id}]" :disabled="blocked" @click="selectWorkflow(workflow.id)"><b>{{workflow.name}}</b><small>{{stateLabel(workflow.state)}} · {{workflow.nodes.length}} {{t('workflowNodeCount')}}</small></button><div class="pager"><button :disabled="blocked||offset===0" @click="loadWorkflows(Math.max(0,offset-PAGE))">{{t('prev')}}</button><button :disabled="blocked||workflows.length<PAGE" @click="loadWorkflows(offset+PAGE)">{{t('next')}}</button></div></nav>
        <div v-if="selected" class="collaboration-workflow-detail" :data-workflow="selected.id" :data-state="selected.state">
          <div class="collaboration-heading"><h4>{{selected.name}}</h4><div class="actions"><span class="pill neutral">{{stateLabel(selected.state)}}</span><button v-if="selected.nodes.some(node=>!terminal(node.runState))" :disabled="busy||parentBusy" @click="cancel">{{t('collaborationCancel')}}</button></div></div>
          <p v-if="selected.problem" class="notice">{{selected.problem}}</p><p v-if="selected.state==='REVIEW_REQUIRED'" class="notice">{{t('collaborationReviewRequired')}}</p>
          <div class="collaboration-tasks"><article v-for="node in selected.nodes" :key="node.key" class="collaboration-card collaboration-node" :data-node="node.key" :data-state="node.runState">
            <div class="collaboration-node-heading"><h4>{{node.key}}</h4><span class="pill neutral">{{stateLabel(node.runState)}}</span></div><p>{{runtimeName(node.runtimeId)}}</p><code>{{node.branch}}</code><code>{{node.workspace}}</code>
            <small>{{t('collaborationDependencies')}} · {{node.dependsOn.join(', ')||t('collaborationIndependent')}}</small>
            <p v-if="node.runState==='QUEUED'" class="muted">{{queuedReason(node)}}</p><p v-if="node.runState==='PAUSED'||node.runState==='RECOVERING'" class="muted">{{t('collaborationInspectPaused')}}</p>
            <div class="actions"><button :disabled="busy||parentBusy" @click="emit('openNode',selected,node)">{{t('workflowOpenNode')}}</button><button v-if="!['CANCELING','CANCELED'].includes(selected.state)&&['QUEUED','FAILED','CANCELED'].includes(node.runState)" :disabled="blocked" @click="beginReplace(node)">{{t('collaborationReplace')}}</button></div>
            <form v-if="replacement.key===node.key" class="form-stack collaboration-replacement" @submit.prevent="replace"><p class="muted">{{t('collaborationReplacementNote')}}</p>
              <label>{{t('collaborationReplacement')}}<select v-model="replacement.sessionId" :aria-label="t('collaborationReplacement')" required :disabled="blocked"><option value="" disabled>{{t('collaborationChooseReplacement')}}</option><option v-for="item in replacementOptions" :key="item.session.id" :value="item.session.id">{{runtimeName(item.session.runtimeId)}} · {{item.worktree.branch}}</option></select></label>
              <label>{{t('collaborationReplacementReason')}}<textarea v-model="replacement.reason" required rows="3" maxlength="1024" :disabled="blocked"></textarea></label>
              <label class="checkbox-label"><input v-model="replacement.reviewed" type="checkbox" :disabled="blocked">{{t('collaborationReplacementReview')}}</label>
              <div class="actions"><button class="primary" :disabled="blocked||!replacement.sessionId||!replacement.reason.trim()||!replacement.reviewed">{{t('collaborationReplaceSubmit')}}</button><button type="button" :disabled="busy" @click="replacement.key=''">{{t('cancel')}}</button></div>
            </form>
          </article></div>
          <details class="collaboration-attempt-history"><summary>{{t('collaborationAttempts')}} · {{attempts.length}}</summary><div class="collaboration-attempts"><article v-for="attempt in attempts" :key="attempt.runId" class="collaboration-attempt" :data-attempt="attempt.runId"><div class="collaboration-node-heading"><b>{{attempt.nodeKey}} · {{t('collaborationAttempt')}} {{attempt.ordinal}}</b><span class="pill neutral">{{selected.nodes.some(node=>node.runId===attempt.runId)?t('collaborationCurrentAttempt'):t('collaborationPreviousAttempt')}}</span></div><p>{{runtimeName(attempt.runtimeId)}} · {{stateLabel(selected.nodes.find(node=>node.runId===attempt.runId)?.runState??attempt.runState)}}</p><code>{{attempt.branch}} · {{attempt.workspace}}</code><p class="muted">{{attempt.reason}}</p><button :disabled="busy||parentBusy" @click="openAttempt(attempt)">{{t('collaborationOpenAttempt')}}</button></article></div><button v-if="moreAttempts" :disabled="busy" @click="loadMoreAttempts">{{t('collaborationHistoryMore')}}</button></details>
        </div>
      </div>
    </section>
    <section v-if="selected" class="collaboration-stage" :aria-label="t('collaborationIntegrationStage')">
      <h3>{{t('collaborationIntegrationStage')}}</h3><p class="muted">{{t('collaborationIntegrationNote')}}</p>
      <label>{{t('collaborationTarget')}}<select v-model="targetProjectId" :aria-label="t('collaborationTarget')" :disabled="blocked"><option value="" disabled>{{t('collaborationChooseTarget')}}</option><option v-for="item in targetOptions" :key="item.worktree.projectId" :value="item.worktree.projectId">{{item.worktree.branch}} · {{item.worktree.workspace}}</option></select></label>
      <p class="muted">{{t('collaborationTargetNote')}}</p><p v-if="!targetOptions.length" class="notice">{{t('collaborationNoTarget')}}</p>
      <div class="actions"><button :disabled="blocked||!allSucceeded||!targetProjectId" @click="inspectIntegration">{{t('collaborationPreviewIntegration')}}</button></div>
      <div class="collaboration-integration-list" :aria-label="t('collaborationIntegrationHistory')"><button v-for="item in integrations" :key="item.id" :class="{active:integrationId===item.id}" :disabled="blocked" @click="integrationId=item.id">{{integrationLabel(item.state)}} · {{item.targetBranch}} · {{formatDate(item.createdAt)}}</button></div>
      <p v-if="!integrations.length" class="muted">{{t('collaborationIntegrationEmpty')}}</p>
      <article v-if="integration" class="collaboration-review collaboration-integration-review" :data-integration="integration.id" :data-state="integration.state">
        <div class="collaboration-heading"><h4>{{integration.targetBranch}}</h4><span class="pill neutral">{{integrationLabel(integration.state)}}</span></div><code>{{integration.targetWorkspace}}</code>
        <p v-if="integration.problem" class="notice">{{integration.problem}}</p>
        <p v-if="integration.state==='APPLIED'" class="collaboration-status">{{t('collaborationIntegrationApplied')}}</p><p v-else-if="integration.state==='CONFLICTED'" class="notice">{{t('collaborationIntegrationConflict')}}</p><p v-else-if="integration.state==='RECOVERY_REQUIRED'" class="notice">{{t('collaborationIntegrationRecovery')}}</p><p v-else-if="integration.state==='RETIRED'" class="notice">{{t('collaborationIntegrationStale')}}</p><p v-else-if="integration.state==='APPLYING'" class="notice">{{t('collaborationIntegrationBusy')}}</p>
        <h4>{{t('collaborationIntegrationSources')}}</h4><div class="collaboration-tasks"><article v-for="source in integration.sources" :key="source.key" class="collaboration-card"><b>{{source.key}} · {{source.branch}}</b><code>{{source.workspace}}</code><details><summary>{{t('collaborationSnapshotHead')}}</summary><dl class="collaboration-identity"><dt>{{t('collaborationSourceHead')}}</dt><dd>{{source.headCommit}}</dd><dt>{{t('collaborationSnapshotHead')}}</dt><dd>{{source.snapshotCommit}}</dd><dt>SHA-256</dt><dd>{{source.snapshotSha256}}</dd></dl></details><ul v-if="source.changedPaths.length" class="path-list"><li v-for="path in source.changedPaths" :key="path">{{path}}</li></ul><p v-else class="muted">{{t('collaborationNoPaths')}}</p></article></div>
        <h4>{{t('collaborationChangedPaths')}}</h4><ul v-if="integration.changedPaths.length" class="path-list"><li v-for="path in integration.changedPaths" :key="path">{{path}}</li></ul><p v-else class="muted">{{t('collaborationNoPaths')}}</p>
        <h4>{{t('collaborationConflicts')}}</h4><ul v-if="integration.conflicts.length" class="path-list"><li v-for="path in integration.conflicts" :key="path">{{path}}</li></ul><p v-else class="muted">{{t('collaborationNoConflicts')}}</p>
        <details><summary>{{t('collaborationIntegrationFingerprint')}}</summary><dl class="collaboration-identity"><dt>{{t('collaborationTargetHead')}}</dt><dd>{{integration.targetHead}}</dd><dt>{{t('collaborationResultHead')}}</dt><dd>{{integration.resultHead??'—'}}</dd><dt>SHA-256</dt><dd>{{integration.sha256}}</dd></dl></details>
        <template v-if="integration.state==='PREVIEWED'"><label class="checkbox-label"><input v-model="integrationReviewed" type="checkbox" :disabled="blocked">{{t('collaborationIntegrationReview')}}</label><div class="actions"><button class="primary" :disabled="blocked||!integrationReviewed" @click="applyIntegration">{{t('collaborationApply')}}</button></div></template>
        <form v-if="integration.state==='RECOVERY_REQUIRED'" class="form-stack collaboration-recovery" @submit.prevent="retireIntegration"><p class="muted">{{t('collaborationRecoveryNote')}}</p><label class="checkbox-label"><input v-model="recoveryStopped" type="checkbox" :disabled="blocked">{{t('collaborationRecoveryStopped')}}</label><label class="checkbox-label"><input v-model="recoveryReviewed" type="checkbox" :disabled="blocked">{{t('collaborationRecoveryReviewed')}}</label><label>{{t('collaborationRecoveryNotes')}}<textarea v-model="recoveryNotes" rows="3" maxlength="4096" required :disabled="blocked"></textarea></label><button :disabled="blocked||!recoveryStopped||!recoveryReviewed||!recoveryNotes.trim()">{{t('collaborationRetire')}}</button></form>
      </article>
    </section>
  </section>
</template>
