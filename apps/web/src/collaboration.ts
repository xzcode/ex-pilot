import { shallowRef } from 'vue'
import type { Workflow, WorkflowNodeInput } from './api'

export interface WorkflowPlan {
  projectId:string; sourceRunId:string; sourceSha256:string; name:string; maxConcurrency:number; sha256:string;
  nodes:WorkflowNodeInput[];
  assignments:{key:string;sessionId:string;runtimeId:string;reason:string}[]
}
export interface WorkflowPlanBody {
  projectId:string; sourceRunId:string; sourceSha256:string; name:string; maxConcurrency:number; sha256:string;
  nodes:WorkflowNodeInput[]
}
export interface WorkflowAttempt {
  nodeKey:string; ordinal:number; runId:string; sessionId:string; projectId:string; runtimeId:string;
  workspace:string; branch:string; baseCommit:string; sourceRunId:string|null; reason:string;
  createdAt:string; current:boolean; runState:string
}
export interface WorkflowIntegration {
  id:string; workflowId:string; targetProjectId:string; targetWorkspace:string; targetBranch:string;
  baseCommit:string; targetHead:string; targetSnapshotSha256:string; resultHead:string|null; sha256:string;
  state:'PREVIEWED'|'CONFLICTED'|'APPLYING'|'APPLIED'|'RECOVERY_REQUIRED'|'RETIRED';
  sources:{key:string;runId:string;workspace:string;branch:string;headCommit:string;snapshotSha256:string;snapshotCommit:string;changedPaths:string[]}[];
  changedPaths:string[]; conflicts:string[]; createdAt:string; updatedAt:string; problem:string|null
}
type SubmissionIdentity={key:string;projectId:string}
export type CollaborationSubmission=SubmissionIdentity&(
  {kind:'planner';body:{sessionId:string;prompt:string;scenario:'normal'}}
  |{kind:'plan';body:WorkflowPlanBody}
  |{kind:'replace';workflowId:string;nodeKey:string;body:{expectedRunId:string;targetSessionId:string;reason:string}}
  |{kind:'integration';workflowId:string;integrationId:string;body:{sha256:string}}
  |{kind:'reconcile';workflowId:string;integrationId:string;body:{confirmedStopped:true;confirmedTargetReviewed:true;notes:string}}
)

const UUID=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
const HASH=/^[a-f0-9]{64}$/
const COMMIT=/^(?:[a-f0-9]{40}|[a-f0-9]{64})$/
const KEY=/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/
const STORAGE='execvori.pendingCollaborationSubmission.v1'
const record=(value:unknown):value is Record<string,unknown>=>!!value&&typeof value==='object'&&!Array.isArray(value)
const fields=(value:Record<string,unknown>,expected:string[])=>Object.keys(value).length===expected.length&&expected.every(key=>key in value)
const identifier=(value:unknown):value is string=>typeof value==='string'&&UUID.test(value)
const hash=(value:unknown):value is string=>typeof value==='string'&&HASH.test(value)
const text=(value:unknown,max:number):value is string=>typeof value==='string'&&value.trim().length>0&&value.length<=max

function validNodes(nodes:unknown):nodes is WorkflowNodeInput[] {
  if(!Array.isArray(nodes)||nodes.length<1||nodes.length>128)return false
  if(!nodes.every(item=>record(item)&&fields(item,['key','sessionId','prompt','scenario','dependsOn'])
    &&typeof item.key==='string'&&KEY.test(item.key)&&identifier(item.sessionId)&&text(item.prompt,16384)
    &&item.scenario==='normal'&&Array.isArray(item.dependsOn)&&item.dependsOn.every(key=>typeof key==='string'&&KEY.test(key))))return false
  const list=nodes as WorkflowNodeInput[],byKey=new Map(list.map(node=>[node.key,node]))
  if(byKey.size!==list.length||new Set(list.map(node=>node.sessionId)).size!==list.length)return false
  const done=new Set<string>(),visiting=new Set<string>()
  function visit(key:string):boolean {
    if(done.has(key))return true
    const node=byKey.get(key)
    if(!node||visiting.has(key)||new Set(node.dependsOn).size!==node.dependsOn.length)return false
    visiting.add(key)
    if(!node.dependsOn.every(visit))return false
    visiting.delete(key);done.add(key);return true
  }
  return list.every(node=>visit(node.key))
}
function validPlanBody(value:unknown):value is WorkflowPlanBody {
  return record(value)&&fields(value,['projectId','sourceRunId','sourceSha256','name','maxConcurrency','sha256','nodes'])
    &&identifier(value.projectId)&&identifier(value.sourceRunId)&&hash(value.sourceSha256)&&text(value.name,256)
    &&Number.isSafeInteger(value.maxConcurrency)&&Number(value.maxConcurrency)>=1&&Number(value.maxConcurrency)<=256
    &&hash(value.sha256)&&validNodes(value.nodes)
}
export function validWorkflowPlan(value:unknown):value is WorkflowPlan {
  if(!record(value)||!Array.isArray(value.assignments))return false
  const {assignments,...body}=value
  return validPlanBody(body)&&assignments.length===body.nodes.length&&assignments.every(assignment=>record(assignment)
    &&body.nodes.some(node=>node.key===assignment.key&&node.sessionId===assignment.sessionId)
    &&typeof assignment.runtimeId==='string'&&typeof assignment.reason==='string')
    &&new Set(assignments.map(assignment=>assignment.key)).size===assignments.length
}
export function planBody(value:WorkflowPlan):WorkflowPlanBody {
  return {projectId:value.projectId,sourceRunId:value.sourceRunId,sourceSha256:value.sourceSha256,name:value.name,
    maxConcurrency:value.maxConcurrency,sha256:value.sha256,nodes:value.nodes.map(node=>({...node,dependsOn:[...node.dependsOn]}))}
}
export function validWorkflow(value:unknown,projectId:string):value is Workflow {
  return record(value)&&identifier(value.id)&&value.projectId===projectId&&typeof value.name==='string'
    &&typeof value.state==='string'&&Array.isArray(value.nodes)&&value.nodes.length>0
    &&value.nodes.every(node=>record(node)&&typeof node.key==='string'&&identifier(node.sessionId)&&identifier(node.projectId)
      &&identifier(node.runId)&&typeof node.runtimeId==='string'&&typeof node.runState==='string'&&Array.isArray(node.dependsOn))
}
export function validIntegration(value:unknown,workflowId:string):value is WorkflowIntegration {
  return record(value)&&identifier(value.id)&&value.workflowId===workflowId&&identifier(value.targetProjectId)
    &&hash(value.sha256)&&hash(value.targetSnapshotSha256)&&typeof value.targetWorkspace==='string'&&typeof value.targetBranch==='string'
    &&typeof value.targetHead==='string'&&COMMIT.test(value.targetHead)&&typeof value.baseCommit==='string'&&COMMIT.test(value.baseCommit)
    &&['PREVIEWED','CONFLICTED','APPLYING','APPLIED','RECOVERY_REQUIRED','RETIRED'].includes(String(value.state))
    &&Array.isArray(value.changedPaths)&&value.changedPaths.length<=32768&&value.changedPaths.every(path=>typeof path==='string')
    &&Array.isArray(value.conflicts)&&value.conflicts.length<=4096&&value.conflicts.every(path=>typeof path==='string')
    &&(value.conflicts.length?value.state==='CONFLICTED'&&value.resultHead===null:typeof value.resultHead==='string'&&COMMIT.test(value.resultHead))
    &&Array.isArray(value.sources)&&value.sources.length>=1&&value.sources.length<=128&&value.sources.every(source=>record(source)&&typeof source.key==='string'
      &&identifier(source.runId)&&typeof source.workspace==='string'&&typeof source.branch==='string'
      &&typeof source.headCommit==='string'&&COMMIT.test(source.headCommit)&&hash(source.snapshotSha256)
      &&typeof source.snapshotCommit==='string'&&COMMIT.test(source.snapshotCommit)
      &&Array.isArray(source.changedPaths)&&source.changedPaths.every(path=>typeof path==='string'))
}
function validSubmission(value:unknown):value is CollaborationSubmission {
  if(!record(value)||!text(value.key,128)||!/^[A-Za-z0-9._:-]+$/.test(value.key)||!identifier(value.projectId)||!record(value.body))return false
  const body=value.body
  switch(value.kind){
    case 'planner':return fields(value,['key','projectId','kind','body'])&&fields(body,['sessionId','prompt','scenario'])
      &&identifier(body.sessionId)&&text(body.prompt,16384)&&body.scenario==='normal'
    case 'plan':return fields(value,['key','projectId','kind','body'])&&validPlanBody(body)&&body.projectId===value.projectId
    case 'replace':return fields(value,['key','projectId','kind','workflowId','nodeKey','body'])&&identifier(value.workflowId)
      &&typeof value.nodeKey==='string'&&KEY.test(value.nodeKey)&&fields(body,['expectedRunId','targetSessionId','reason'])
      &&identifier(body.expectedRunId)&&identifier(body.targetSessionId)&&text(body.reason,1024)
    case 'integration':return fields(value,['key','projectId','kind','workflowId','integrationId','body'])
      &&identifier(value.workflowId)&&identifier(value.integrationId)&&fields(body,['sha256'])&&hash(body.sha256)
    case 'reconcile':return fields(value,['key','projectId','kind','workflowId','integrationId','body'])
      &&identifier(value.workflowId)&&identifier(value.integrationId)&&fields(body,['confirmedStopped','confirmedTargetReviewed','notes'])
      &&body.confirmedStopped===true&&body.confirmedTargetReviewed===true&&text(body.notes,4096)
    default:return false
  }
}
function loadSubmission():CollaborationSubmission|undefined {
  try {
    const raw=sessionStorage.getItem(STORAGE)
    if(raw===null)return
    if(raw.length<=3000000){const value:unknown=JSON.parse(raw);if(validSubmission(value))return value}
    sessionStorage.removeItem(STORAGE)
  }catch{ /* Tab state is optional and never grants execution authority. */ }
}
export const collaborationSubmission=shallowRef<CollaborationSubmission|undefined>(loadSubmission())
export function saveCollaborationSubmission(value:CollaborationSubmission){
  if(!validSubmission(value))throw new Error('Invalid collaboration submission')
  sessionStorage.setItem(STORAGE,JSON.stringify(value));collaborationSubmission.value=value
}
export function clearCollaborationSubmission(key:string){
  if(collaborationSubmission.value?.key!==key)return
  sessionStorage.removeItem(STORAGE);collaborationSubmission.value=undefined
}
export function collaborationSubmissionPath(value:CollaborationSubmission){
  switch(value.kind){
    case 'planner':return '/runs'
    case 'plan':return '/workflows/plans/submit'
    case 'replace':return '/workflows/'+value.workflowId+'/nodes/'+encodeURIComponent(value.nodeKey)+'/replace'
    case 'integration':return '/workflows/'+value.workflowId+'/integrations/'+value.integrationId+'/apply'
    case 'reconcile':return '/workflows/'+value.workflowId+'/integrations/'+value.integrationId+'/reconcile'
  }
}
export function plannerPrompt(objective:string){
  return 'Decompose the following objective into a bounded local-agent workflow. Do not execute the tasks or change files. '
    +'Your entire assistant response must be one JSON object, without Markdown fences, commentary, or additional fields. '
    +'Use exactly {"name":"short workflow name","nodes":[{"key":"task-1","prompt":"complete task instructions","dependsOn":[]}]}. '
    +'Produce 1 to 128 tasks. Keys must be unique, at most 64 letters, numbers, dots, underscores, or hyphens, starting with a letter or number. '
    +'Keep the complete JSON concise and under 50,000 UTF-8 bytes, including all task prompts. '
    +'Dependencies must name other task keys and form an acyclic graph. Each task runs in a distinct worktree from the same starting commit; '
    +'dependencies control order but do not copy files between worktrees. Keep each prompt self-contained and do not require another task’s unmerged files. '
    +'The operator reviews the plan and assignments before any worker task starts.\n\nObjective:\n'+objective
}
export interface CollaborationDraft {
  objective:string; name:string; concurrency:number; plannerSessionId:string; sourceRunId:string;
  candidateSessionIds:string[]; workflowId:string
}
const drafts=new Map<string,CollaborationDraft>()
export function loadCollaborationDraft(projectId:string){const value=drafts.get(projectId);return value?structuredClone(value):undefined}
export function saveCollaborationDraft(projectId:string,value:CollaborationDraft){drafts.set(projectId,structuredClone(value))}
