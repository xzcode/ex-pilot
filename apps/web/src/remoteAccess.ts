export type AccessRole = 'VIEWER' | 'OPERATOR'
export interface AccessDevice {
  id: string; name: string; role: AccessRole; allowTaskCreation: boolean; projectIds: string[]; createdAt: string;
  expiresAt: string; revokedAt: string | null; lastSeenAt: string | null
}
export interface AccessInvitation {
  id: string; name: string; role: AccessRole; allowTaskCreation: boolean; projectIds: string[]; createdAt: string;
  expiresAt: string; sessionSeconds: number; consumedAt: string | null; revokedAt: string | null
}
export interface AccessCode extends Omit<AccessInvitation,'consumedAt'|'revokedAt'> { token: string }
export interface AccessGateway {
  enabled: boolean; listening: boolean; address: string; port: number; tls: boolean;
  origin: string; certificateSha256: string | null
}
export interface AccessAudit {
  sequence: number; deviceId: string | null; action: string; resourceId: string | null;
  outcome: string; createdAt: string
}
export interface RemoteProject { id: string; name: string; createdAt: string }
export type RemoteSession = { mode: 'remote'; authenticated: false } | {
  mode: 'remote'; authenticated: true; device: AccessDevice; csrfToken: string; expiresAt: string
}
export type ConsoleSession = { mode: 'local' } | RemoteSession
export class RemoteApiError extends Error {
  constructor(message: string, readonly status: number, readonly code?:string) { super(message) }
}
const BASE = '/api/v1'
export async function consoleSession(signal?: AbortSignal): Promise<ConsoleSession> {
  return bounded(signal,async requestSignal => {
    const response = await fetch(BASE + '/access/session', {cache:'no-store', credentials:'same-origin', signal:requestSignal, headers:{Accept:'application/json'}})
    if (!response.ok) throw await responseError(response)
    const value = await response.json()
    if (value?.mode === 'local') return {mode:'local'}
    return checkedSession(value)
  })
}
async function bounded<T>(signal:AbortSignal | undefined, operation:(signal:AbortSignal)=>Promise<T>):Promise<T> {
  const deadline = new AbortController()
  const cancel = () => deadline.abort()
  if (signal?.aborted) cancel()
  else signal?.addEventListener('abort',cancel,{once:true})
  const timer = setTimeout(cancel,10_000)
  try { return await operation(deadline.signal) }
  finally { clearTimeout(timer); signal?.removeEventListener('abort',cancel) }
}
function checkedSession(value: unknown): RemoteSession {
  const result = value as Partial<Extract<RemoteSession, {authenticated:true}>>
  if (result?.mode !== 'remote' || typeof result.authenticated !== 'boolean') throw new Error('Invalid console session')
  if (!result.authenticated) return {mode:'remote', authenticated:false}
  if (!result.device || !['VIEWER','OPERATOR'].includes(result.device.role)
      || typeof result.device.allowTaskCreation !== 'boolean' || (result.device.role !== 'OPERATOR' && result.device.allowTaskCreation)
      || typeof result.device.id !== 'string' || typeof result.device.name !== 'string'
      || !Array.isArray(result.device.projectIds) || typeof result.csrfToken !== 'string' || result.csrfToken.length < 32
      || !Number.isFinite(Date.parse(result.expiresAt ?? ''))) throw new Error('Invalid authenticated session')
  return result as Extract<RemoteSession, {authenticated:true}>
}
async function responseError(response: Response) {
  const body = await response.json().catch(() => null)
  return new RemoteApiError(typeof body?.message === 'string' ? body.message : 'HTTP ' + response.status,
    response.status,typeof body?.code === 'string' ? body.code : undefined)
}
/** One mounted remote console owns these memory-only values. No authorization is persisted by JavaScript. */
export function remoteClient(ended: () => void) {
  let csrf = '', identity = '', generation = 0
  function changed() { return new DOMException('Session changed','AbortError') }
  async function request(path: string, body?: unknown, signal?: AbortSignal, pairing = false, plain = false) {
    const version = generation
    return bounded(signal,async requestSignal => {
      const response = await fetch(BASE + path, {
        method: body === undefined ? 'GET' : 'POST', cache:'no-store', credentials:'same-origin', signal:requestSignal,
        headers: body === undefined ? {Accept:plain?'text/plain':'application/json'} : {
          Accept:'application/json', 'Content-Type':'application/json', 'X-Execvori-Remote':'1',
          ...(!pairing ? {'X-Execvori-CSRF':csrf} : {})
        }, ...(body === undefined ? {} : {body:JSON.stringify(body)})
      })
      if (version !== generation) { void response.body?.cancel().catch(() => {}); throw changed() }
      if (response.status === 401 && !pairing) {
        csrf = ''; ended(); void response.body?.cancel().catch(() => {})
        throw new RemoteApiError('This device session is no longer valid.',401)
      }
      if (!response.ok) {
        const failure = await responseError(response)
        if (version !== generation) throw changed()
        throw failure
      }
      const value = await (plain ? response.text() : response.json())
      if (version !== generation) throw changed()
      return value
    })
  }
  function accept(value: RemoteSession) {
    const nextIdentity = value.authenticated ? value.device.id : ''
    if (nextIdentity !== identity) ++generation
    identity = nextIdentity; csrf = value.authenticated ? value.csrfToken : ''
  }
  return {
    accept,
    forget() { ++generation; csrf = ''; identity = '' },
    async session(signal?: AbortSignal, notifyEnded = true) {
      const version = generation
      const value = checkedSession(await request('/access/session', undefined, signal))
      if (version !== generation) throw changed()
      accept(value)
      if (!value.authenticated && notifyEnded) ended()
      return value
    },
    async pair(token: string, signal?: AbortSignal) {
      const version = generation
      const value = checkedSession(await request('/access/pair', {token}, signal, true))
      if (version !== generation) throw changed()
      if (!value.authenticated) throw new Error('Invalid pairing response')
      accept(value)
      return value
    },
    async logout() {
      // Clearing the mounted console advances its generation immediately. This one response
      // only acknowledges sign-out; it may never write a session or end a newer identity.
      const supplied = csrf
      return bounded(undefined,async signal => {
        const response = await fetch(BASE + '/access/logout',{method:'POST',cache:'no-store',credentials:'same-origin',signal,
          headers:{Accept:'application/json','Content-Type':'application/json','X-Execvori-Remote':'1','X-Execvori-CSRF':supplied},body:'{}'})
        if (response.status === 401) { await response.body?.cancel(); return }
        if (!response.ok) throw await responseError(response)
        await response.json()
      })
    },
    async get<T>(path: string, signal?: AbortSignal): Promise<T> { return request(path, undefined, signal) },
    async post<T>(path: string, body: unknown = {}, signal?: AbortSignal): Promise<T> { return request(path, body, signal) },
    async text(path: string, signal?: AbortSignal):Promise<string> { return request(path, undefined, signal, false, true) }
  }
}
