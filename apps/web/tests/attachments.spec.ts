import {test,expect} from '@playwright/test'
import {spawn,type ChildProcess} from 'node:child_process'
import {mkdtemp,mkdir,rm} from 'node:fs/promises'
import {join} from 'node:path'
import {tmpdir} from 'node:os'
import {once} from 'node:events'
import {serverJar} from './support/server'
import type {Project,Session,SessionAttachment} from '../src/api'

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
