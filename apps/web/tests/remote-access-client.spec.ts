import { test, expect } from '@playwright/test'
import { remoteClient, RemoteApiError, type RemoteSession } from '../src/remoteAccess'
import { checkedConversationContext, checkedTaskReceipt, definitiveTaskRejection, receiptPath, type RemoteTaskRequest } from '../src/remoteTasks'
import type { ManagedRun, Session } from '../src/api'

function authenticated(id:string,csrf:string):Extract<RemoteSession,{authenticated:true}> {
  return {mode:'remote',authenticated:true,csrfToken:csrf,expiresAt:'2099-01-01T00:00:00Z',device:{
    id,name:'Fixture device',role:'OPERATOR',allowTaskCreation:false,projectIds:['11111111-1111-4111-8111-111111111111'],
    createdAt:'2026-12-01T00:00:00Z',expiresAt:'2099-01-01T00:00:00Z',revokedAt:null,lastSeenAt:null
  }}
}
function deferred<T>() {
  let resolve!:(value:T)=>void
  const promise = new Promise<T>(accept => { resolve = accept })
  return {promise,resolve}
}

test('a late old-session 401 cannot sign out a newly paired identity',async () => {
  const original = globalThis.fetch, response = deferred<Response>()
  let ended = 0, mutationCsrf = '', requests = 0
  const old = authenticated('old-device','a'.repeat(64)), fresh = authenticated('new-device','b'.repeat(64))
  const client = remoteClient(() => { ++ended; client.forget() })
  globalThis.fetch = (async (input,init) => {
    ++requests
    if (String(input).endsWith('/runs/old')) return response.promise
    if (String(input).endsWith('/access/pair')) return Response.json(fresh)
    mutationCsrf = new Headers(init?.headers).get('X-Execvori-CSRF') ?? ''
    return Response.json({ok:true})
  }) as typeof fetch
  try {
    client.accept(old)
    const oldRequest = client.get('/runs/old').catch(error => error)
    client.forget()
    await client.pair('fresh-pairing-fixture')
    response.resolve(Response.json({message:'Expired old identity'},{status:401}))
    expect(await oldRequest).toMatchObject({name:'AbortError'})
    await client.post('/runs/new/cancel',{})
    expect(ended).toBe(0)
    expect(mutationCsrf).toBe(fresh.csrfToken)
    expect(requests).toBe(3)
  } finally { client.forget(); globalThis.fetch = original }
})

test('a completed old session body cannot restore credentials after logout or replace a new pairing',async () => {
  const original = globalThis.fetch, body = deferred<string>()
  const old = authenticated('old-device','c'.repeat(64)), fresh = authenticated('new-device','d'.repeat(64))
  const encoder = new TextEncoder()
  let mutationCsrf = '', ended = 0
  const client = remoteClient(() => { ++ended; client.forget() })
  globalThis.fetch = (async (input,init) => {
    if (String(input).endsWith('/access/session')) return new Response(new ReadableStream({
      async start(controller) { controller.enqueue(encoder.encode(await body.promise)); controller.close() }
    }),{headers:{'Content-Type':'application/json'}})
    if (String(input).endsWith('/access/pair')) return Response.json(fresh)
    mutationCsrf = new Headers(init?.headers).get('X-Execvori-CSRF') ?? ''
    return Response.json({ok:true})
  }) as typeof fetch
  try {
    client.accept(old)
    const pending = client.session().catch(error => error)
    // Fetch headers have arrived, while the session response body is still incomplete.
    await Promise.resolve(); await Promise.resolve()
    client.forget()
    await client.pair('fresh-pairing-fixture')
    body.resolve(JSON.stringify(old))
    expect(await pending).toMatchObject({name:'AbortError'})
    await client.post('/runs/new/cancel',{})
    expect(mutationCsrf).toBe(fresh.csrfToken)
    expect(ended).toBe(0)
    client.forget()
    await client.post('/runs/new/cancel',{})
    expect(mutationCsrf).toBe('')
  } finally { body.resolve('{}'); client.forget(); globalThis.fetch = original }
})

test('a successful explicit logout is acknowledged after sensitive client state is cleared',async () => {
  const original = globalThis.fetch, response = deferred<Response>()
  const active = authenticated('active-device','e'.repeat(64))
  let logoutCsrf = '', subsequentCsrf = '', ended = 0
  const client = remoteClient(() => { ++ended; client.forget() })
  globalThis.fetch = (async (input,init) => {
    if (String(input).endsWith('/access/logout')) {
      logoutCsrf = new Headers(init?.headers).get('X-Execvori-CSRF') ?? ''
      return response.promise
    }
    subsequentCsrf = new Headers(init?.headers).get('X-Execvori-CSRF') ?? ''
    return Response.json({ok:true})
  }) as typeof fetch
  try {
    client.accept(active)
    const pending = client.logout()
    client.forget()
    response.resolve(Response.json({mode:'remote',authenticated:false}))
    await expect(pending).resolves.toBeUndefined()
    expect(logoutCsrf).toBe(active.csrfToken)
    await client.post('/fixture',{})
    expect(subsequentCsrf).toBe('')
    expect(ended).toBe(0)
  } finally { response.resolve(Response.json({})); client.forget(); globalThis.fetch = original }
})

test('untrusted session data cannot grant task creation to a viewer or treat a missing grant as authority',async () => {
  const original = globalThis.fetch
  const value = authenticated('device','f'.repeat(64))
  const client = remoteClient(() => client.forget())
  let body:unknown = {...value,device:{...value.device,role:'VIEWER',allowTaskCreation:true}}
  globalThis.fetch = (async () => Response.json(body)) as typeof fetch
  try {
    await expect(client.session()).rejects.toThrow('Invalid authenticated session')
    body = {...value,device:{...value.device,allowTaskCreation:undefined}}
    await expect(client.session()).rejects.toThrow('Invalid authenticated session')
    body = value
    expect((await client.session() as typeof value).device.allowTaskCreation).toBe(false)
  } finally { client.forget(); globalThis.fetch = original }
})

test('receipt reads retain the original target without sending task text, and mismatched results are rejected',async () => {
  const request:RemoteTaskRequest = {requestId:'11111111-1111-4111-8111-111111111111',operation:'start',
    targetId:'22222222-2222-4222-8222-222222222222',sessionId:'22222222-2222-4222-8222-222222222222',
    projectId:'33333333-3333-4333-8333-333333333333',runtimeId:'native-api',prompt:'Private task text & details',contextSha256:null}
  const selected:Session = {id:request.sessionId,projectId:request.projectId,runtimeId:request.runtimeId,createdAt:'2026-12-01T00:00:00Z'}
  const attempt:ManagedRun = {run:{id:'44444444-4444-4444-8444-444444444444',sessionId:selected.id,state:'QUEUED',createdAt:selected.createdAt},
    prompt:request.prompt,scenario:'normal',previousRunId:null,cancellationRequestedAt:null}
  const empty = {requestId:request.requestId,operation:request.operation,targetId:request.targetId,found:false,attempt:null,session:null,prompt:null,contextSha256:null}
  const found = {...empty,found:true,attempt,session:selected,prompt:request.prompt}
  const url = new URL(receiptPath(request),'https://fixture.invalid/api/v1')
  expect([...url.searchParams.keys()]).toEqual(['operation','targetId'])
  expect(url.href).not.toContain('Private')
  expect(checkedTaskReceipt(empty,request).found).toBe(false)
  expect(checkedTaskReceipt(found,request).attempt?.run.id).toBe(attempt.run.id)
  expect(() => checkedTaskReceipt({...found,requestId:'55555555-5555-4555-8555-555555555555'},request)).toThrow()
  expect(() => checkedTaskReceipt({...found,session:{...selected,projectId:'another-project'}},request)).toThrow()
  expect(() => checkedTaskReceipt({...found,session:{...selected,runtimeId:'another-agent'}},request)).toThrow()
  expect(() => checkedTaskReceipt({...found,prompt:'Another task'},request)).toThrow()
  const followupRequest:RemoteTaskRequest = {...request,operation:'follow-up',targetId:attempt.run.id,contextSha256:'b'.repeat(64)}
  const followupSession:Session = {...selected,id:'55555555-5555-4555-8555-555555555555'}
  const followupAttempt:ManagedRun = {...attempt,previousRunId:attempt.run.id,
    run:{...attempt.run,id:'66666666-6666-4666-8666-666666666666',sessionId:followupSession.id}}
  const followupReceipt = {...found,operation:'follow-up',targetId:attempt.run.id,session:followupSession,
    attempt:followupAttempt,contextSha256:followupRequest.contextSha256}
  expect(checkedTaskReceipt(followupReceipt,followupRequest).attempt?.previousRunId).toBe(attempt.run.id)
  expect(() => checkedTaskReceipt({...followupReceipt,attempt:{...followupAttempt,previousRunId:'77777777-7777-4777-8777-777777777777'}},followupRequest)).toThrow()
  expect(() => checkedTaskReceipt({...followupReceipt,attempt:{...followupAttempt,previousRunId:null}},followupRequest)).toThrow()
})

test('a conversation source and reviewed fingerprint must match the selected follow-up attempt',() => {
  const attempt:ManagedRun = {run:{id:'44444444-4444-4444-8444-444444444444',sessionId:'22222222-2222-4222-8222-222222222222',state:'SUCCEEDED',createdAt:'2026-12-01T00:00:00Z'},
    prompt:'Full retained execution envelope',scenario:'normal',previousRunId:'11111111-1111-4111-8111-111111111111',cancellationRequestedAt:null}
  const context = {runId:attempt.run.id,userPrompt:'Only the user instruction',sourceRunId:attempt.previousRunId,contextSha256:'a'.repeat(64)}
  expect(checkedConversationContext(context,attempt).userPrompt).toBe('Only the user instruction')
  expect(() => checkedConversationContext({...context,runId:'another-run'},attempt)).toThrow()
  expect(() => checkedConversationContext({...context,sourceRunId:'55555555-5555-4555-8555-555555555555'},attempt)).toThrow()
  expect(() => checkedConversationContext({...context,contextSha256:null},attempt)).toThrow()
})

test('only the specific pre-dispatch workspace rejection settles a forbidden task submission',async () => {
  const original = globalThis.fetch
  const client = remoteClient(() => client.forget())
  globalThis.fetch = (async () => Response.json({code:'REMOTE_WORKSPACE_AUTHORIZATION_REQUIRED',message:'Authorize the workspace locally'},{status:403})) as typeof fetch
  try {
    client.accept(authenticated('device','a'.repeat(64)))
    const rejected = await client.post('/tasks',{}).catch(error => error)
    expect(rejected).toBeInstanceOf(RemoteApiError)
    expect(definitiveTaskRejection(rejected)).toBe(true)
    expect(definitiveTaskRejection(new RemoteApiError('Unknown permission result',403))).toBe(false)
    expect(definitiveTaskRejection(new RemoteApiError('Another permission result',403,'OTHER'))).toBe(false)
    expect(definitiveTaskRejection(new RemoteApiError('Expired device',401))).toBe(false)
    expect(definitiveTaskRejection(new TypeError('Lost response'))).toBe(false)
  } finally { client.forget(); globalThis.fetch = original }
})
