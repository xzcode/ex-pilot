import type { ManagedRun } from './api'

export interface ProjectMemory {
  id:string; projectId:string; revision:number; title:string; content:string; createdAt:string; updatedAt:string
}
export interface MemoryCatalog {
  projectId:string; revision:number; entries:ProjectMemory[]; total:number; limit:number; offset:number;
  maxTitleChars:number; maxContentChars:number; maxSelectedMemories:number; maxContextChars:number
}
export interface MemoryChange { projectId:string; revision:number; entry:ProjectMemory|null }
export interface ContextReview {
  sessionId:string; projectId:string; runtimeId:string; memoryRevision:number; prompt:string;
  memories:ProjectMemory[]; composedPrompt:string; contextSha256:string; characterCount:number; utf8Bytes:number
}
export interface ContextReceipt extends ContextReview { runId:string; createdAt:string }
export interface ContextStart { run:ManagedRun; context:ContextReceipt }
export interface ContextStartBody { prompt:string; memoryIds:string[]; memoryRevision:number; contextSha256:string }
export interface HarnessSubmission {
  key:string; projectId:string; sessionId:string; body:ContextStartBody
}

export interface ContextBudget {
  version:1; requestBytesBeforeCompaction:number; requestBytes:number; maxContextBytes:number;
  maxRequestBytes:number; compactions:number; compactedTurns:number; compactedTools:number;
  omittedSummaries:number; modelTurns:number; totalTokens:number; maxReportedTokens:number;
  completionTokenBudget:number; retainedMessages:number
}
export interface TaskPlan {
  version:1; revision:number; modelReported:true;
  steps:{id:string;title:string;status:'PENDING'|'IN_PROGRESS'|'COMPLETED'|'BLOCKED'}[]
}
export interface CorrectionState {
  version:1; attempts:number; maxAttempts:number; remaining:number; lastKind:string;
  lastToolId:string; lastToolName:string; stopped:boolean; reason:string
}

const STORAGE='execvori.pendingHarnessSubmission.v1'
const UUID=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
export const sameMemoryIds=(left:string[],right:string[])=>left.length===right.length&&[...left].sort().every((id,index)=>id===[...right].sort()[index])
function valid(value:unknown):value is HarnessSubmission {
  if(!value||typeof value!=='object')return false
  const request=value as HarnessSubmission,body=request.body
  return typeof request.key==='string'&&/^[A-Za-z0-9._:-]{1,128}$/.test(request.key)
    &&UUID.test(request.projectId)&&UUID.test(request.sessionId)
    &&!!body&&typeof body==='object'&&!Array.isArray(body)&&Object.keys(body).length===4
    &&typeof body.prompt==='string'&&body.prompt.trim().length>0&&body.prompt.length<=16384
    &&Array.isArray(body.memoryIds)&&body.memoryIds.length<=16&&body.memoryIds.every(id=>typeof id==='string'&&UUID.test(id))
    &&new Set(body.memoryIds).size===body.memoryIds.length
    &&Number.isSafeInteger(body.memoryRevision)&&body.memoryRevision>=0
    &&typeof body.contextSha256==='string'&&/^[a-f0-9]{64}$/.test(body.contextSha256)
}
export function loadHarnessSubmission():HarnessSubmission|undefined {
  try {
    const raw=sessionStorage.getItem(STORAGE)
    if(raw===null)return
    if(raw.length<=100000){const value:unknown=JSON.parse(raw);if(valid(value))return value}
    sessionStorage.removeItem(STORAGE)
  }catch{ /* Optional tab state never grants execution authority. */ }
}
export function saveHarnessSubmission(value:HarnessSubmission) {
  if(!valid(value))throw new Error('Invalid reviewed-context submission')
  // Store the exact replay request before sending it. Memory bodies and the composed prompt
  // remain only in the server receipt and in the open review; neither enters Web Storage.
  sessionStorage.setItem(STORAGE,JSON.stringify(value))
}
export function clearHarnessSubmission(){sessionStorage.removeItem(STORAGE)}

export function validContextReview(value:ContextReview):boolean {
  return !!value&&UUID.test(value.projectId)&&UUID.test(value.sessionId)
    &&typeof value.runtimeId==='string'&&typeof value.prompt==='string'&&typeof value.composedPrompt==='string'
    &&typeof value.contextSha256==='string'&&/^[a-f0-9]{64}$/.test(value.contextSha256)
    &&Number.isSafeInteger(value.memoryRevision)&&value.memoryRevision>=0
    &&Number.isSafeInteger(value.characterCount)&&value.characterCount===value.composedPrompt.length
    &&Number.isSafeInteger(value.utf8Bytes)&&value.utf8Bytes>=0
    &&Array.isArray(value.memories)&&value.memories.length<=16
    &&value.memories.every(item=>UUID.test(item.id)&&item.projectId===value.projectId&&typeof item.title==='string'
      &&typeof item.content==='string'&&Number.isSafeInteger(item.revision)&&item.revision>=0)
    &&new Set(value.memories.map(item=>item.id)).size===value.memories.length
}
