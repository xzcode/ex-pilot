import type { ManagedRun, Session } from './api'
export interface FollowupSubmission {
  key:string;sourceRunId:string;sourceSessionId:string;projectId:string;
  body:{runtimeId:string;prompt:string;contextSha256:string}
}
export interface FollowupResult { session:Session;attempt:ManagedRun;sourceRunId:string;contextSha256:string;mode:'reviewed-transcript';providerThreadResumed:false }
const STORAGE='execvori.pendingFollowup.v1'
const UUID=/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i
function valid(value:unknown):value is FollowupSubmission {
  if(!value||typeof value!=='object')return false
  const request=value as FollowupSubmission,body=request.body
  return typeof request.key==='string'&&/^[A-Za-z0-9._:-]{1,128}$/.test(request.key)
    &&UUID.test(request.sourceRunId)&&UUID.test(request.sourceSessionId)&&UUID.test(request.projectId)
    &&!!body&&typeof body==='object'&&Object.keys(body).length===3
    &&typeof body.runtimeId==='string'&&body.runtimeId.length>0&&body.runtimeId.length<=256
    &&typeof body.prompt==='string'&&body.prompt.trim().length>0&&body.prompt.length<=16384
    &&typeof body.contextSha256==='string'&&/^[a-f0-9]{64}$/.test(body.contextSha256)
}
export function loadFollowup():FollowupSubmission|undefined {
  try{
    const value=sessionStorage.getItem(STORAGE)
    if(value===null)return
    if(value.length<=100000){const parsed:unknown=JSON.parse(value);if(valid(parsed))return parsed}
    sessionStorage.removeItem(STORAGE)
  }catch{ /* Optional tab state never confers authority. */ }
}
export function saveFollowup(value:FollowupSubmission) {
  if(!valid(value))throw new Error('Invalid follow-up submission')
  sessionStorage.setItem(STORAGE,JSON.stringify(value))
}
export function clearFollowup(){sessionStorage.removeItem(STORAGE)}
