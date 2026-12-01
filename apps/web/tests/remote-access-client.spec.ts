import { test, expect } from '@playwright/test'
import { remoteClient, type RemoteSession } from '../src/remoteAccess'

function authenticated(id:string,csrf:string):Extract<RemoteSession,{authenticated:true}> {
  return {mode:'remote',authenticated:true,csrfToken:csrf,expiresAt:'2099-01-01T00:00:00Z',device:{
    id,name:'Fixture device',role:'OPERATOR',projectIds:['11111111-1111-4111-8111-111111111111'],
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
