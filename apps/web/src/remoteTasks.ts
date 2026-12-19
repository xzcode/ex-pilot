import type { ManagedRun, Session } from './api'
import { RemoteApiError } from './remoteAccess'
import type { FollowupContext } from './workbench'

export type RemoteTaskOperation = 'start' | 'follow-up'
/** Memory-only submission identity. Neither a draft nor this receipt grants execution authority. */
export interface RemoteTaskRequest {
  requestId:string; operation:RemoteTaskOperation; targetId:string; projectId:string;
  sessionId:string; runtimeId:string; prompt:string; contextSha256:string|null
}
export interface RemoteTaskReceipt {
  requestId:string; operation:RemoteTaskOperation; targetId:string; found:boolean;
  attempt:ManagedRun|null; session:Session|null; prompt:string|null; contextSha256:string|null
}
export interface RemoteConversationContext {
  runId:string; userPrompt:string; sourceRunId:string|null; contextSha256:string|null
}
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/
export function receiptPath(request:RemoteTaskRequest) {
  const query = new URLSearchParams({operation:request.operation,targetId:request.targetId})
  return '/tasks/receipts/' + encodeURIComponent(request.requestId) + '?' + query.toString()
}
export function checkedTaskReceipt(value:unknown, request:RemoteTaskRequest):RemoteTaskReceipt {
  const receipt = value as RemoteTaskReceipt
  if (!receipt || receipt.requestId !== request.requestId || receipt.operation !== request.operation
      || receipt.targetId !== request.targetId || typeof receipt.found !== 'boolean') throw new Error('Task receipt identity could not be verified')
  if (!receipt.found) {
    if (receipt.attempt !== null || receipt.session !== null || receipt.prompt !== null || receipt.contextSha256 !== null)
      throw new Error('Invalid empty task receipt')
    return receipt
  }
  const attempt = receipt.attempt, session = receipt.session
  if (!attempt?.run || !session || !UUID.test(attempt.run.id) || !UUID.test(session.id)
      || attempt.run.sessionId !== session.id || session.projectId !== request.projectId
      || session.runtimeId !== request.runtimeId || receipt.prompt !== request.prompt
      || receipt.contextSha256 !== request.contextSha256
      || (request.operation === 'start' ? session.id !== request.sessionId || attempt.previousRunId !== null
        : attempt.previousRunId !== request.targetId)) throw new Error('Task receipt does not match the submitted work')
  return receipt
}
export function checkedFollowupContext(value:unknown, runId:string, session:Session):FollowupContext {
  const context = value as FollowupContext
  if (!context || context.sourceRunId !== runId || context.sourceSessionId !== session.id
      || context.projectId !== session.projectId || context.runtimeId !== session.runtimeId
      || context.mode !== 'reviewed-transcript' || context.providerThreadResumed !== false
      || typeof context.context !== 'string' || context.context.length !== context.characterCount
      || !/^[a-f0-9]{64}$/.test(context.sha256)) throw new Error('Follow-up context identity could not be verified')
  return context
}
export function checkedConversationContext(value:unknown, attempt:ManagedRun):RemoteConversationContext {
  const context = value as RemoteConversationContext
  if (!context || context.runId !== attempt.run.id || typeof context.userPrompt !== 'string'
      || (context.sourceRunId === null ? context.contextSha256 !== null
        : context.sourceRunId !== attempt.previousRunId || !UUID.test(context.sourceRunId)
          || typeof context.contextSha256 !== 'string' || !/^[a-f0-9]{64}$/.test(context.contextSha256)))
    throw new Error('Conversation identity could not be verified')
  return context
}
export function definitiveTaskRejection(error:unknown) {
  // This precise service code is emitted before task insertion/dispatch. Other 403s remain uncertain.
  if (error instanceof RemoteApiError && error.status === 403 && error.code === 'REMOTE_WORKSPACE_AUTHORIZATION_REQUIRED') return true
  // Authentication, throttling and timeout responses cannot settle a potentially committed request.
  return error instanceof RemoteApiError && error.status >= 400 && error.status < 500
    && ![401,403,408,429].includes(error.status)
}
export type RemoteTaskFilter = 'all'|'active'|'attention'|'finished'
export function matchesTaskFilter(state:string,filter:RemoteTaskFilter) {
  if (filter === 'active') return ['QUEUED','RUNNING','RECOVERING'].includes(state)
  if (filter === 'attention') return ['WAITING_APPROVAL','PAUSED','FAILED'].includes(state)
  if (filter === 'finished') return ['SUCCEEDED','FAILED','CANCELED'].includes(state)
  return true
}
