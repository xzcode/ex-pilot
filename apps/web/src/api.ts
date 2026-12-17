export interface Project { id: string; name: string; workspace: string; createdAt: string }
export interface Session { id: string; projectId: string; runtimeId: string; createdAt: string }
export interface Runtime { id: string; available: boolean; version: string; message: string }
export interface RuntimeDescriptor { id: string; name: string; version: string; capabilities: string[] }
export interface ManagedRun {
  run: { id: string; sessionId: string; state: string; createdAt: string; updatedAt?: string }
  prompt: string; scenario: string; previousRunId: string | null; cancellationRequestedAt: string | null
}
export interface Approval { id: string; runId: string; description: string; status: string; createdAt: string }
export interface Artifact { id: string; runId: string; name: string; byteCount: number; sha256: string; truncated: boolean; provenance: string }
export interface ExecutionEvent { sequence: number; eventId: string; runId: string; type: string; timestamp: string; payload: Record<string, unknown> }
export interface Worktree { path: string; head: string | null; branch: string | null; detached: boolean; bare: boolean; locked: boolean; prunable: boolean; current: boolean }
export interface ManagedWorktree {
  id: string; parentProjectId: string; projectId: string; sessionId: string; workspace: string;
  branch: string; baseCommit: string; state: 'CREATING'|'READY'|'REMOVING'|'REMOVED'|'RECOVERY_REQUIRED';
  commonDirectory: string; problem: string | null; createdAt: string; updatedAt: string
}
export interface Grant { authorized: boolean; workspace: string }
export interface RuntimeContextView {
  runtimeId: string; supported: boolean; workspace: string; snapshotSha256: string;
  instructions: {path: string; scope: string; sha256: string}[];
  skills: {name: string; version: string; description: string; path: string; sha256: string}[];
  mcpServers: {id: string; allowedTools: string[]; environmentNames: string[]; transport: string}[];
  precedence: string[]; boundary: string
}
export interface Guard { runId: string; workspace: string; acquiredAt: string }
export type WorkflowState = 'RUNNING'|'PAUSED'|'FAILED'|'CANCELING'|'CANCELED'|'REVIEW_REQUIRED'
export interface WorkflowNodeInput {
  key: string; sessionId: string; prompt: string; scenario: 'normal'|'approval'|'wait'; dependsOn: string[]
}
export interface WorkflowInput { projectId: string; name: string; maxConcurrency: number; nodes: WorkflowNodeInput[] }
export interface WorkflowNode {
  key: string; sessionId: string; projectId: string; runId: string; dependsOn: string[];
  workspace: string; branch: string; baseCommit: string; runState: string; runtimeId: string
}
export interface Workflow {
  id: string; projectId: string; name: string; maxConcurrency: number; state: WorkflowState;
  nodes: WorkflowNode[]; createdAt: string; updatedAt: string; problem: string | null
}
export interface WorkflowEvidence { workflowId: string; content: string; sha256: string; createdAt: string }
export interface CheckpointStatus {
  runId: string;
  checkpoint: {revision: number; format: string; sha256: string; summary: string; createdAt: string} | null;
  pendingOperation: {operationId: string; kind: string; description: string; startedAt: string} | null;
  resumedRunId: string | null; recoverable: boolean; reason: string; pauseRequested: boolean
}
export interface WorkerWorkspace { id: string; path: string; runtimes: string[] }
export interface RemoteWorker {
  id: string; name: string; createdAt: string; lastSeenAt: string | null; revokedAt: string | null;
  bootId: string | null; workspaces: WorkerWorkspace[]
}
export interface WorkerEnrollment { id: string; token: string; expiresAt: string }
export interface RemoteBinding {
  projectId: string; workerId: string; workspaceId: string; runtimeId: string; revision: number; createdAt: string
}
export interface WorkerGateway {
  enabled: boolean; listening: boolean; address: string; port: number; tls: boolean;
  certificateSha256: string | null; leaseSeconds: number
}
export interface WorkerLease {
  id: string; runId: string; projectId: string; workerId: string; bootId: string; workspaceId: string; runtimeId: string;
  bindingRevision: number; generation: number; prompt: string; state: 'OFFERED'|'ACTIVE'|'CANCELING'|'FINISHED'|'UNCERTAIN'|'RECONCILED';
  createdAt: string; expiresAt: string; cancelRequested: boolean; lastSequence: number; processedSequence: number; problem: string | null
}
export interface SystemInfo { name: string; version: string; milestone: string; storageMode: string; externalRuntimesAvailable: boolean }
export const EVENT_TYPES = ['STATE_CHANGED','TEXT_DELTA','RUN_FINISHED','APPROVAL_REQUESTED','APPROVAL_RESOLVED','RUNTIME_STARTED','TOOL_UPDATED','ARTIFACT','CANCELLATION_REQUESTED','MODEL_USAGE','CHECKPOINT_SAVED','OPERATION_STARTED','RUN_RESUMED','CHECKPOINT_PAUSE_REQUESTED'] as const
export const terminal = (state: string) => ['SUCCEEDED','FAILED','CANCELED'].includes(state)
const BASE = '/api/v1'
const BROWSER = 'X-Execvori-Browser'
let token: string | undefined
let pendingToken: Promise<string> | undefined

export class ApiError extends Error {
  constructor(message: string, readonly status: number) { super(message) }
}
export function isDefinitiveSubmissionRejection(error: unknown): boolean {
  // A capability, rate or timeout rejection can precede lookup of an already committed
  // idempotency key. Preserve that original request until its outcome can be confirmed.
  return error instanceof ApiError && error.status >= 400 && error.status < 500
    && ![401, 403, 408, 429].includes(error.status)
}
async function errorOf(response: Response) {
  const body = await response.json().catch(() => null)
  return new ApiError(body?.message || 'HTTP ' + response.status, response.status)
}
async function capability() {
  if (token) return token
  if (!pendingToken) pendingToken = (async () => {
    const r = await fetch(BASE + '/browser/session', { headers: { [BROWSER]: '1' }, cache: 'no-store', credentials: 'same-origin' })
    if (!r.ok) throw await errorOf(r)
    const session = await r.json()
    if (typeof session.token !== 'string' || !session.token) throw new Error('Invalid browser capability')
    return token = session.token
  })().finally(() => { pendingToken = undefined })
  return pendingToken
}
export async function get<T>(path: string, signal?: AbortSignal): Promise<T> {
  const r = await fetch(BASE + path, { headers: { Accept: 'application/json' }, cache: 'no-store', signal })
  if (!r.ok) throw await errorOf(r)
  return r.json()
}
export async function post<T>(path: string, body: unknown = {}, idempotencyKey?: string): Promise<T> {
  const auth = await capability()
  const r = await fetch(BASE + path, { method: 'POST', headers: {
    'Content-Type': 'application/json', Accept: 'application/json', [BROWSER]: '1', 'X-Execvori-Token': auth,
    ...(idempotencyKey ? {'Idempotency-Key': idempotencyKey} : {})
  }, body: JSON.stringify(body), credentials: 'same-origin', cache: 'no-store' })
  if (!r.ok) {
    // Never automatically retry a mutation, even when a restarted service invalidates its token.
    if (r.status === 401 || r.status === 403) token = undefined
    throw await errorOf(r)
  }
  return r.json()
}
/** A separate bounded UTF-8 file save, not the 64 KiB JSON mutation format. No automatic retry. */
export async function saveWorkspaceText<T>(projectId:string,path:string,revision:string,content:string):Promise<T>{
  const auth=await capability()
  const response=await fetch(BASE+'/projects/'+encodeURIComponent(projectId)+'/files/text?path='+encodeURIComponent(path),{
    method:'POST',headers:{'Content-Type':'text/plain; charset=utf-8',Accept:'application/json',[BROWSER]:'1','X-Execvori-Token':auth,'If-Match':'"'+revision+'"'},
    body:content,credentials:'same-origin',cache:'no-store'
  })
  if(!response.ok){
    if(response.status===401||response.status===403)token=undefined
    throw await errorOf(response)
  }
  return response.json()
}
export async function artifactText(run: string, artifact: string, signal?: AbortSignal) {
  const r = await fetch(BASE + '/runs/' + encodeURIComponent(run) + '/artifacts/' + encodeURIComponent(artifact) + '/content',
    { headers: { Accept: 'text/plain' }, cache: 'no-store', signal })
  if (!r.ok) throw await errorOf(r)
  return r.text()
}
export function stream(run: string, after: number) {
  return new EventSource(BASE + '/runs/' + encodeURIComponent(run) + '/events/stream?after=' + after)
}

/** Session-scoped staging; these bytes are not included in task submissions. */
export interface SessionAttachment {
  sessionId:string; id:string; name:string; declaredMediaType:string; sha256:string; sizeBytes:number; createdAt:string
}
export const MAX_ATTACHMENT_FILE_BYTES=32*1024*1024
export function attachmentPath(sessionId:string,id?:string){
  return '/sessions/'+encodeURIComponent(sessionId)+'/attachments'+(id?'/'+encodeURIComponent(id):'')
}
export function attachmentDownloadUrl(sessionId:string,id:string){
  return BASE+attachmentPath(sessionId,id)+'/content'
}
export async function attachmentSha256(bytes:ArrayBuffer):Promise<string>{
  return Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256',bytes)),b=>b.toString(16).padStart(2,'0')).join('')
}
export async function stageSessionAttachment(sessionId:string,id:string,file:File):Promise<SessionAttachment>{
  if(!file.size||file.size>MAX_ATTACHMENT_FILE_BYTES)throw new Error('Invalid attachment size')
  const bytes=await file.arrayBuffer()
  const sha256=await attachmentSha256(bytes)
  const mediaType=/^[a-z0-9][a-z0-9!#$&^_.+-]*\/[a-z0-9][a-z0-9!#$&^_.+-]*$/.test(file.type)&&file.type.length<=127?file.type:'application/octet-stream'
  const query=new URLSearchParams({name:file.name,mediaType})
  const auth=await capability()
  const response=await fetch(BASE+attachmentPath(sessionId,id)+'?'+query.toString(),{
    method:'POST',headers:{'Content-Type':'application/octet-stream',Accept:'application/json',[BROWSER]:'1','X-Execvori-Token':auth,'X-Content-SHA256':sha256},
    body:bytes,credentials:'same-origin',cache:'no-store'
  })
  if(!response.ok){
    if(response.status===401||response.status===403)token=undefined
    throw await errorOf(response)
  }
  const saved:SessionAttachment=await response.json()
  if(saved.id!==id||saved.sessionId!==sessionId||saved.name!==file.name||saved.sha256!==sha256||saved.sizeBytes!==bytes.byteLength||saved.declaredMediaType!==mediaType)
    throw new Error('Attachment receipt could not be verified')
  return saved
}
export async function deleteSessionAttachment(sessionId:string,id:string){
  const auth=await capability()
  const response=await fetch(BASE+attachmentPath(sessionId,id),{
    method:'DELETE',headers:{[BROWSER]:'1','X-Execvori-Token':auth},credentials:'same-origin',cache:'no-store'
  })
  if(!response.ok){
    if(response.status===401||response.status===403)token=undefined
    throw await errorOf(response)
  }
}
export async function sessionAttachmentBytes(attachment:SessionAttachment,signal?:AbortSignal):Promise<ArrayBuffer>{
  const response=await fetch(attachmentDownloadUrl(attachment.sessionId,attachment.id),{
    headers:{Accept:'application/octet-stream'},credentials:'same-origin',cache:'no-store',signal
  })
  if(!response.ok)throw await errorOf(response)
  const bytes=await response.arrayBuffer()
  if(bytes.byteLength!==attachment.sizeBytes||await attachmentSha256(bytes)!==attachment.sha256)
    throw new Error('Attachment content integrity check failed')
  return bytes
}

/** Explicit local extraction only; no provider request, staging write or run submission. */
export interface DocumentPreview {
  name:string; sha256:string; format:'pdf'|'docx'|'xlsx'; text:string; truncated:boolean
}
export const MAX_DOCUMENT_BYTES=10*1024*1024
export function documentFormat(name:string):DocumentPreview['format']|undefined {
  const dot=name.lastIndexOf('.')
  const ext=dot>=0?name.slice(dot+1).toLowerCase():undefined
  return ext==='pdf'||ext==='docx'||ext==='xlsx'?ext:undefined
}
async function documentPreviewRequest(path:string,name:string,sha256:string,body?:ArrayBuffer,signal?:AbortSignal):Promise<DocumentPreview>{
  const auth=await capability()
  const response=await fetch(BASE+path,{
    method:'POST',headers:{Accept:'application/json',[BROWSER]:'1','X-Execvori-Token':auth,'X-Content-SHA256':sha256,
      ...(body?{'Content-Type':'application/octet-stream'}:{})},body,credentials:'same-origin',cache:'no-store',signal
  })
  if(!response.ok){
    if(response.status===401||response.status===403)token=undefined
    throw await errorOf(response)
  }
  const result:DocumentPreview=await response.json()
  if(result.name!==name||result.sha256!==sha256||result.format!==documentFormat(name)
      ||typeof result.text!=='string'||!result.text.trim()||result.text.length>131072||typeof result.truncated!=='boolean')
    throw new Error('Document preview could not be verified')
  return result
}
export async function extractLocalDocument(file:File,signal?:AbortSignal):Promise<DocumentPreview>{
  if(!documentFormat(file.name)||!file.size||file.size>MAX_DOCUMENT_BYTES)throw new Error('Unsupported document or size')
  const bytes=await file.arrayBuffer(),sha256=await attachmentSha256(bytes)
  if(signal?.aborted)throw new DOMException('Canceled','AbortError')
  return documentPreviewRequest('/documents/extract?name='+encodeURIComponent(file.name),file.name,sha256,bytes,signal)
}
export async function extractStoredDocument(item:SessionAttachment,signal?:AbortSignal):Promise<DocumentPreview>{
  if(!documentFormat(item.name)||!item.sizeBytes||item.sizeBytes>MAX_DOCUMENT_BYTES)throw new Error('Unsupported document or size')
  return documentPreviewRequest(attachmentPath(item.sessionId,item.id)+'/extract',item.name,item.sha256,undefined,signal)
}

export interface TerminalLease {
  id:string;projectId:string;workspace:string;grantRevision:string
  state:'RESERVED'|'ACTIVE'|'RECOVERY_REQUIRED'|'RELEASED'
  processId:number|null;processStartedAt:string|null;createdAt:string;updatedAt:string
  disposition:'NOT_STARTED'|'OBSERVED_STOPPED'|'OPERATOR_RECONCILED'|null
}
export interface TerminalStatus {
  lease:TerminalLease;tracked:boolean;connected:boolean;stopping:boolean;cleanupConfirmed:boolean;shell:string
}
export interface TerminalAvailability {available:boolean;reason:string}
export interface TerminalOutput {
  offset:number;nextOffset:number;endOffset:number;truncated:boolean;bytes:string
  exitCode:number|null;streamEnded:boolean;readFailed:boolean
}
export function terminalPath(project:string,id?:string){
  return '/projects/'+encodeURIComponent(project)+'/terminals'+(id?'/'+encodeURIComponent(id):'')
}
export async function terminalStyleNonce(){
  const response=await fetch(BASE+'/browser/terminal-style',{headers:{[BROWSER]:'1'},cache:'no-store',credentials:'same-origin'})
  if(!response.ok)throw await errorOf(response)
  const result=await response.json()
  if(typeof result.nonce!=='string'||!/^[A-Za-z0-9_-]{43}$/.test(result.nonce))throw new Error('Terminal style capability unavailable')
  return result.nonce as string
}
