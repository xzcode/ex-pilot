import {test,expect} from '@playwright/test'
import {spawn,type ChildProcess} from 'node:child_process'
import {mkdtemp,mkdir,rm} from 'node:fs/promises'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import {once} from 'node:events'
import {serverJar} from './support/server'
import type {Project,Session,SessionAttachment,ManagedRun} from '../src/api'

let server:ChildProcess|undefined,folder:string,base='',log=''
let project:Project,first:Session,second:Session
async function api<T>(path:string,body?:unknown):Promise<T>{
  const response=await fetch(base+'/api/v1'+path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
  if(!response.ok)throw new Error('Attachment fixture: '+path+' '+response.status)
  return response.json()
}
test.beforeAll(async()=>{
  folder=await mkdtemp(join(tmpdir(),'ex-pilot-attachments-'))
  const root=join(folder,'workspace');await mkdir(root)
  server=spawn('java',['-jar',serverJar,'--server.address=127.0.0.1','--server.port=0','--execvori.database.path='+join(folder,'attachments.db')],{stdio:['ignore','pipe','pipe']})
  server.stdout?.on('data',chunk=>{log+=chunk.toString()});server.stderr?.on('data',chunk=>{log+=chunk.toString()})
  const deadline=Date.now()+45_000
  while(Date.now()<deadline){
    if(server.exitCode!==null)throw new Error('Attachment server exited: '+log)
    const port=log.match(/Netty started on port (\d+)/)?.[1]
    if(port){base='http://127.0.0.1:'+port;try{if((await fetch(base+'/actuator/health')).ok)break}catch{/* startup */}}
    await new Promise(resolve=>setTimeout(resolve,150))
  }
  if(!base)throw new Error('Attachment server not ready: '+log)
  project=await api<Project>('/projects',{name:'Attachment workspace',workspace:root})
  first=await api<Session>('/sessions',{projectId:project.id,runtimeId:'stub'})
  second=await api<Session>('/sessions',{projectId:project.id,runtimeId:'stub'})
})
test.afterAll(async()=>{
  if(server&&server.exitCode===null&&server.signalCode===null){const done=once(server,'exit');server.kill('SIGTERM');const force=setTimeout(()=>server?.kill('SIGKILL'),10_000);try{await done}finally{clearTimeout(force)}}
  if(folder)await rm(folder,{recursive:true,force:true})
})
test('original attachment staging previews files, requires explicit upload, and remains session-scoped after reload',async({page})=>{
  await page.setViewportSize({width:1440,height:900});await page.goto(base)
  await page.locator('.sidebar .nav-item').filter({hasText:'Attachment workspace'}).click()
  await page.locator('.sidebar .nav-item').filter({hasText:first.id.slice(0,8)}).click()
  const composer=page.locator('.composer>form>textarea');await composer.fill('Keep this task draft.')
  await page.getByTestId('open-session-attachments').click()
  const dialog=page.getByRole('dialog',{name:'Session attachments',exact:true})
  await expect(dialog).toContainText('not sent to the Agent')
  const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+j3e0AAAAASUVORK5CYII=','base64')
  await dialog.getByTestId('attachment-choose').setInputFiles([{name:'screenshot.png',mimeType:'image/png',buffer:png},{name:'notes.txt',mimeType:'text/plain',buffer:Buffer.from('sample note')}])
  const pending=dialog.getByTestId('attachment-selected')
  await expect(pending).toHaveCount(2)
  await pending.filter({hasText:'screenshot.png'}).getByRole('button',{name:'Preview',exact:true}).click()
  await expect(dialog.getByTestId('attachment-image')).toHaveAttribute('src',/^data:image\/png;base64,/)
  expect(await api<SessionAttachment[]>('/sessions/'+first.id+'/attachments')).toHaveLength(0)
  await dialog.getByTestId('attachment-upload').click()
  const stored=dialog.getByTestId('attachment-stored')
  await expect(stored).toHaveCount(2)
  await expect(pending).toHaveCount(0)
  await stored.filter({hasText:'screenshot.png'}).getByRole('button',{name:'Preview',exact:true}).click()
  await expect(dialog.getByTestId('attachment-image')).toHaveAttribute('src',/^data:image\/png;base64,/)
  const receipts=await api<SessionAttachment[]>('/sessions/'+first.id+'/attachments')
  const image=receipts.find(item=>item.name==='screenshot.png')!
  const download=await fetch(base+'/api/v1/sessions/'+first.id+'/attachments/'+image.id+'/content')
  expect(Buffer.from(await download.arrayBuffer()).equals(png)).toBe(true)
  expect(await api<SessionAttachment[]>('/sessions/'+second.id+'/attachments')).toHaveLength(0)
  await dialog.getByRole('button',{name:'Close',exact:true}).click()
  await expect(composer).toHaveValue('Keep this task draft.')
  await page.locator('.sidebar .nav-item').filter({hasText:second.id.slice(0,8)}).click()
  await page.getByTestId('open-session-attachments').click()
  await expect(dialog).toContainText('No stored attachments.')
  await dialog.getByRole('button',{name:'Close',exact:true}).click()
  await page.reload()
  await page.locator('.sidebar .nav-item').filter({hasText:'Attachment workspace'}).click()
  await page.locator('.sidebar .nav-item').filter({hasText:first.id.slice(0,8)}).click()
  await page.getByTestId('open-session-attachments').click()
  await expect(stored).toHaveCount(2)
  page.once('dialog',confirm=>confirm.accept())
  await stored.filter({hasText:'notes.txt'}).getByRole('button',{name:'Delete stored file',exact:true}).click()
  await expect(stored).toHaveCount(1)
  await expect(stored).toContainText('screenshot.png')
  expect(await api<SessionAttachment[]>('/sessions/'+first.id+'/attachments')).toHaveLength(1)
  expect(await api<unknown[]>('/runs?sessionId='+first.id)).toHaveLength(0)
})

test('review local and staged document excerpts before inserting and sending text only',async({page})=>{
  const docx=Buffer.from('UEsDBBQAAAAIAC2Gj13MVIwQ4AAAAJwBAAATAAAAW0NvbnRlbnRfVHlwZXNdLnhtbH2Qy07DMBBFf8XyFsUTukAIJekCyhJYlA+w7Eli4Zc8bil/z6QtXaDC0r6PM7rd+hC82GMhl2Ivb1UrBUaTrItTL9+3z829XA/d9isjCbZG6uVca34AIDNj0KRSxsjKmErQlZ9lgqzNh54QVm17BybFirE2demQQ/eEo975KjYH/j5hC3qS4vFkXFi91Dl7Z3RlHfbR/qI0Z4Li5NFDs8t0wwYJVwmL8jfgnHvlHYqzKN50qS86sAs+U7Fgk9kFTqr/a67cmcbRGbzkl7ZckkEiHjh4dVGCdvHnfjjOPXwDUEsDBBQAAAAIAC2Gj102V97cogAAABgBAAALAAAAX3JlbHMvLnJlbHONzzsOwjAMBuCrRN6pCwNCqGkXhNQVlQNEiZtGNA8l4XV7MjBQxMBo+/dnuekedmY3isl4x2Fd1cDISa+M0xzOw3G1g65tTjSLXBJpMiGxsuIShynnsEdMciIrUuUDuTIZfbQilzJqDEJehCbc1PUW46cBS5P1ikPs1RrY8Az0j+3H0Ug6eHm15PKPE1+JIouoKXO4+6hQvdtVYQHbBhcvti9QSwMEFAAAAAgALYaPXeYP5CjJAAAAIAEAABEAAAB3b3JkL2RvY3VtZW50LnhtbG2PUW7CMAyGrxLlfU3HA0JVW954RggOkCWmjdTYkRMonIAb7BZ734EQ51jCpE2a9vJZtn//ttv1xU/iDBwdYSdfq1oKQEPW4dDJw37zspLrvp0bS+bkAZPIeozN3MkxpdAoFc0IXseKAmDuHYm9TjnlQc3ENjAZiDHb+Ukt6nqpvHYoi+Ub2WuJoYALUr+Ds4MZrPjZd3SXdGIQ98+Px/utVUVVyE+GvwYHjDCBSdkigiG0ImjWA+swVv8OZ1XasnoWvi9Sv9/2X1BLAQIUAxQAAAAIAC2Gj13MVIwQ4AAAAJwBAAATAAAAAAAAAAAAAACAAQAAAABbQ29udGVudF9UeXBlc10ueG1sUEsBAhQDFAAAAAgALYaPXTZX3tyiAAAAGAEAAAsAAAAAAAAAAAAAAIABEQEAAF9yZWxzLy5yZWxzUEsBAhQDFAAAAAgALYaPXeYP5CjJAAAAIAEAABEAAAAAAAAAAAAAAIAB3AEAAHdvcmQvZG9jdW1lbnQueG1sUEsFBgAAAAADAAMAuQAAANQCAAAAAA==','base64')
  await page.setViewportSize({width:1440,height:900});await page.goto(base)
  await page.locator('.sidebar .nav-item').filter({hasText:'Attachment workspace'}).click()
  await page.locator('.sidebar .nav-item').filter({hasText:second.id.slice(0,8)}).click()
  const composer=page.locator('.composer>form>textarea')
  await composer.fill('Summarize the reviewed excerpt.')
  const requests:string[]=[]
  page.on('request',request=>{if(request.method()==='POST'&&request.url().includes('/extract'))requests.push(request.url())})
  await page.getByTestId('composer-import-text').click()
  const dialog=page.getByRole('dialog',{name:'Import text or document',exact:true})
  await dialog.getByTestId('composer-import-file').setInputFiles({name:'notes.docx',mimeType:'application/vnd.openxmlformats-officedocument.wordprocessingml.document',buffer:docx})
  await expect(dialog.getByTestId('document-extract')).toBeVisible()
  expect(requests).toHaveLength(0)
  await dialog.getByTestId('document-extract').click()
  const excerpt=dialog.getByTestId('document-excerpt')
  await expect(excerpt).toHaveValue(/Reviewed document fixture 中文/,{timeout:40000})
  await expect(excerpt).toHaveValue(/Unselected second paragraph/)
  await expect(composer).toHaveValue('Summarize the reviewed excerpt.')
  expect(await api<SessionAttachment[]>('/sessions/'+second.id+'/attachments')).toHaveLength(0)
  await dialog.getByRole('button',{name:'Cancel',exact:true}).click()
  await expect(composer).toHaveValue('Summarize the reviewed excerpt.')
  // The same parser can review a previously staged original without uploading a duplicate.
  await page.getByTestId('open-session-attachments').click()
  const manager=page.getByRole('dialog',{name:'Session attachments',exact:true})
  await manager.getByTestId('attachment-choose').setInputFiles({name:'notes.docx',mimeType:'application/vnd.openxmlformats-officedocument.wordprocessingml.document',buffer:docx})
  await manager.getByTestId('attachment-upload').click()
  const stored=manager.getByTestId('attachment-stored')
  await expect(stored).toHaveCount(1)
  await stored.getByTestId('attachment-extract-document').click()
  await expect(dialog).toBeVisible()
  expect(requests).toHaveLength(1)
  await dialog.getByTestId('document-extract').click()
  await expect(excerpt).toHaveValue(/Reviewed document fixture 中文/,{timeout:40000})
  await expect(dialog.getByTestId('document-input-budget')).toContainText('Combined draft')
  await excerpt.evaluate((element:HTMLTextAreaElement)=>{
    element.focus()
    element.setSelectionRange(0,'Reviewed document fixture 中文'.length)
    element.dispatchEvent(new Event('select',{bubbles:true}))
  })
  await dialog.getByTestId('document-keep-selection').click()
  await expect(excerpt).toHaveValue('Reviewed document fixture 中文')
  await dialog.getByRole('button',{name:'Restore extracted text',exact:true}).click()
  await expect(excerpt).toHaveValue(/Unselected second paragraph/)
  await excerpt.evaluate((element:HTMLTextAreaElement)=>{
    element.focus()
    element.setSelectionRange(0,'Reviewed document fixture 中文'.length)
    element.dispatchEvent(new Event('select',{bubbles:true}))
  })
  await dialog.getByTestId('document-keep-selection').click()
  await dialog.getByRole('button',{name:'Insert into draft',exact:true}).click()
  await expect(composer).toHaveValue(/Reviewed document fixture 中文/)
  await expect(composer).not.toHaveValue(/Unselected second paragraph/)
  expect(await api<ManagedRun[]>('/runs?sessionId='+second.id)).toHaveLength(0)
  await composer.press('Control+Enter')
  await expect(page.locator('.chat-workspace')).toHaveAttribute('data-run-state','SUCCEEDED',{timeout:20000})
  const runs=await api<ManagedRun[]>('/runs?sessionId='+second.id)
  expect(runs).toHaveLength(1)
  expect(runs[0].prompt).toContain('Reviewed document fixture 中文')
  expect(runs[0].prompt).not.toContain('Unselected second paragraph')
  expect(await api<SessionAttachment[]>('/runs/'+runs[0].run.id+'/attachments')).toHaveLength(0)
  expect(await api<SessionAttachment[]>('/sessions/'+second.id+'/attachments')).toHaveLength(1)
})
