import {test,expect} from '@playwright/test'
import {spawn,execFileSync,type ChildProcess} from 'node:child_process'
import {mkdtemp,mkdir,rm,readFile,realpath} from 'node:fs/promises'
import {join} from 'node:path'
import {fileURLToPath} from 'node:url'
import {tmpdir} from 'node:os'
import {once} from 'node:events'
import {createHash} from 'node:crypto'
import {serverJar} from './support/server'
import type {Project,Session,SessionAttachment,ManagedRun} from '../src/api'
import {validImageReferences,validImageSelection,MAX_RUN_IMAGE_BYTES} from '../src/imageInputs'

const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAgAAAAICAIAAABLbSncAAAAEUlEQVR4nGOQKDiAFTEMLQkA4JlSASnjAZQAAAAASUVORK5CYII=','base64')
const digest=createHash('sha256').update(png).digest('hex')
let server:ChildProcess|undefined,folder:string,workspace:string,base='',log=''
let project:Project,first:Session,second:Session
async function api<T>(path:string,body?:unknown):Promise<T>{
  const response=await fetch(base+'/api/v1'+path,body===undefined?{}:{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)})
  if(!response.ok)throw new Error('Image input fixture: '+path+' '+response.status+' '+await response.text())
  return response.json()
}
test.beforeAll(async()=>{
  folder=await mkdtemp(join(tmpdir(),'ex-pilot-image-input-'))
  await mkdir(join(folder,'workspace'));workspace=await realpath(join(folder,'workspace'))
  execFileSync('git',['init','--quiet',workspace])
  const root=fileURLToPath(new URL('../../../',import.meta.url))
  const report=await readFile(join(root,'execvori-runtime-codex/target/surefire-reports/TEST-io.execvori.runtime.codex.CodexRuntimeTest.xml'),'utf8')
  const cp=report.match(/<property name="java.class.path" value="([^"]+)"/)?.[1]?.replaceAll('&amp;','&').replaceAll('&quot;','"').replaceAll('&lt;','<').replaceAll('&gt;','>')
  if(!cp)throw new Error('Run the Maven Codex tests before the browser image fixture')
  const java=process.env.JAVA_HOME?join(process.env.JAVA_HOME,'bin','java'):'java'
  const argumentsList=['-cp',cp,'io.execvori.runtime.codex.CodexProcessFixture','image-input',workspace]
  server=spawn(java,['-jar',serverJar,'--server.address=127.0.0.1','--server.port=0',
    '--execvori.database.path='+join(folder,'images.db'),'--execvori.codex.enabled=true',
    '--execvori.codex.executable='+java,
    ...argumentsList.map((value,i)=>'--execvori.codex.arguments['+i+']='+value)],{stdio:['ignore','pipe','pipe']})
  server.stdout?.on('data',chunk=>{log+=chunk.toString()});server.stderr?.on('data',chunk=>{log+=chunk.toString()})
  const deadline=Date.now()+45_000
  while(Date.now()<deadline){
    if(server.exitCode!==null)throw new Error('Image server exited: '+log)
    const port=log.match(/Netty started on port (\d+)/)?.[1]
    if(port){const url='http://127.0.0.1:'+port;try{if((await fetch(url+'/actuator/health')).ok){base=url;break}}catch{/* startup */}}
    await new Promise(resolve=>setTimeout(resolve,150))
  }
  if(!base)throw new Error('Image server not ready: '+log)
  project=await api<Project>('/projects',{name:'Image input workspace',workspace})
  await api('/projects/'+project.id+'/execution-authorization',{workspace,authorized:true})
  first=await api<Session>('/sessions',{projectId:project.id,runtimeId:'codex'})
  second=await api<Session>('/sessions',{projectId:project.id,runtimeId:'stub'})
})
test.afterAll(async()=>{
  if(server&&server.exitCode===null&&server.signalCode===null){const done=once(server,'exit');server.kill('SIGTERM');const force=setTimeout(()=>server?.kill('SIGKILL'),10_000);try{await done}finally{clearTimeout(force)}}
  if(folder)await rm(folder,{recursive:true,force:true})
})
test('reviewed images follow only the selected session and reach Codex as original bytes',async({page})=>{
  await page.setViewportSize({width:1440,height:900});await page.goto(base)
  await page.locator('.sidebar .nav-item').filter({hasText:'Image input workspace'}).click()
  await page.locator('.sidebar .nav-item').filter({hasText:first.id.slice(0,8)}).click()
  const composer=page.locator('.composer>form>textarea')
  await composer.fill('Describe this image.')
  await page.getByTestId('open-session-attachments').click()
  const dialog=page.getByRole('dialog',{name:'Session attachments',exact:true})
  await dialog.getByTestId('attachment-choose').setInputFiles({name:'review.png',mimeType:'image/png',buffer:png})
  await dialog.getByTestId('attachment-upload').click()
  const stored=dialog.getByTestId('attachment-stored')
  await expect(stored).toHaveCount(1)
  await stored.getByTestId('attachment-use-in-task').click()
  await expect(stored.getByTestId('attachment-use-in-task')).toHaveAttribute('aria-pressed','true')
  await dialog.getByRole('button',{name:'Close',exact:true}).click()
  const draft=page.getByTestId('draft-images')
  await expect(draft).toContainText('review.png')
  await expect(draft.locator('img')).toHaveAttribute('src',/^data:image\/png;base64,/)
  expect(await api<ManagedRun[]>('/runs?sessionId='+first.id)).toHaveLength(0)
  await page.locator('.sidebar .nav-item').filter({hasText:second.id.slice(0,8)}).click()
  await expect(draft).toHaveCount(0)
  await page.locator('.sidebar .nav-item').filter({hasText:first.id.slice(0,8)}).click()
  await expect(draft).toContainText('review.png')
  await expect(composer).toHaveValue('Describe this image.')
  await composer.press('Control+Enter')
  await expect(page.locator('.chat-workspace')).toHaveAttribute('data-run-state','SUCCEEDED',{timeout:30000})
  await expect(draft).toHaveCount(0)
  const history=page.getByTestId('run-images')
  await expect(history).toContainText('review.png')
  await expect(history.locator('img')).toHaveAttribute('src',/^data:image\/png;base64,/)
  expect(await readFile(join(workspace,'image-sha256'),'utf8')).toBe(digest)
  const runs=await api<ManagedRun[]>('/runs?sessionId='+first.id)
  expect(runs).toHaveLength(1)
  const images=await api<SessionAttachment[]>('/runs/'+runs[0].run.id+'/attachments')
  expect(images).toHaveLength(1);expect(images[0].sha256).toBe(digest)
  expect(await api<SessionAttachment[]>('/sessions/'+second.id+'/attachments')).toHaveLength(0)
})
test('image reference and metadata validation reject duplicates and cross-session data',()=>{
  const id='c4a8aa3f-7b72-4b61-bd65-51c7e9b448b9',sha256='0'.repeat(64)
  const item={sessionId:'session-a',id,name:'a.png',declaredMediaType:'image/png',sha256,sizeBytes:50,createdAt:''}
  expect(validImageReferences([{id,sha256}])).toBe(true)
  expect(validImageReferences([{id,sha256},{id,sha256}])).toBe(false)
  expect(validImageReferences([{id,sha256,extra:'no'}])).toBe(false)
  expect(validImageSelection([item],'session-a')).toBe(true)
  expect(validImageSelection([item],'session-b')).toBe(false)
  expect(validImageSelection([{...item,sizeBytes:MAX_RUN_IMAGE_BYTES+1}],'session-a')).toBe(false)
})

test('large source images produce separately staged reviewed JPEG copies without changing originals',async({page})=>{
  const session=await api<Session>('/sessions',{projectId:project.id,runtimeId:'codex'})
  await page.setViewportSize({width:1440,height:900});await page.goto(base)
  await page.locator('.sidebar .nav-item').filter({hasText:'Image input workspace'}).click()
  await page.locator('.sidebar .nav-item').filter({hasText:session.id.slice(0,8)}).click()
  const base64=await page.evaluate(()=>{
    const canvas=document.createElement('canvas')
    canvas.width=1100;canvas.height=800
    const context=canvas.getContext('2d')!
    const image=context.createImageData(canvas.width,canvas.height)
    let seed=42
    for(let i=0;i<image.data.length;i+=4){
      seed^=seed<<13;seed^=seed>>>17;seed^=seed<<5
      image.data[i]=seed&255;image.data[i+1]=(seed>>>8)&255;image.data[i+2]=(seed>>>16)&255;image.data[i+3]=255
    }
    context.putImageData(image,0,0)
    return canvas.toDataURL('image/png').split(',')[1]
  })
  const original=Buffer.from(base64,'base64')
  expect(original.length).toBeGreaterThan(MAX_RUN_IMAGE_BYTES)
  const originalSha=createHash('sha256').update(original).digest('hex')
  await page.getByTestId('open-session-attachments').click()
  const dialog=page.getByRole('dialog',{name:'Session attachments',exact:true})
  await dialog.getByTestId('attachment-choose').setInputFiles({name:'large-source.png',mimeType:'image/png',buffer:original})
  const pending=dialog.getByTestId('attachment-selected')
  await pending.getByTestId('prepare-local-image').click()
  await expect(pending).toHaveCount(2)
  await expect(dialog.getByTestId('prepared-copy-notice')).toBeVisible()
  await expect(dialog.getByTestId('attachment-image')).toHaveAttribute('src',/^data:image\/jpeg;base64,/)
  expect(await api<SessionAttachment[]>('/sessions/'+session.id+'/attachments')).toHaveLength(0)
  await pending.filter({hasText:'large-source-prepared.jpg'}).getByRole('button',{name:'Remove from selection',exact:true}).click()
  await dialog.getByTestId('attachment-upload').click()
  const stored=dialog.getByTestId('attachment-stored')
  await expect(stored).toHaveCount(1)
  await expect(stored.getByTestId('attachment-use-in-task')).toHaveCount(0)
  await stored.getByTestId('prepare-stored-image').click()
  await expect(pending).toHaveCount(1)
  await expect(pending).toContainText('large-source-prepared.jpg')
  expect(await api<SessionAttachment[]>('/sessions/'+session.id+'/attachments')).toHaveLength(1)
  await dialog.getByTestId('attachment-upload').click()
  await expect(stored).toHaveCount(2)
  const records=await api<SessionAttachment[]>('/sessions/'+session.id+'/attachments')
  const source=records.find(item=>item.name==='large-source.png')!,copy=records.find(item=>item.name==='large-source-prepared.jpg')!
  expect(source.sha256).toBe(originalSha)
  expect(source.sizeBytes).toBe(original.length)
  expect(copy.declaredMediaType).toBe('image/jpeg')
  expect(copy.sizeBytes).toBeLessThanOrEqual(128*1024)
  expect(copy.id).not.toBe(source.id)
  const downloaded=await fetch(base+'/api/v1/sessions/'+session.id+'/attachments/'+source.id+'/content')
  expect(createHash('sha256').update(Buffer.from(await downloaded.arrayBuffer())).digest('hex')).toBe(originalSha)
  await stored.filter({hasText:'large-source-prepared.jpg'}).getByTestId('attachment-use-in-task').click()
  const composer=page.locator('.composer>form>textarea')
  const close=dialog.getByRole('button',{name:'Close',exact:true})
  // Native close hides the modal before its queued close event removes Vue's
  // component. Deterministically move focus in that interval, as a fast user can.
  await close.evaluate(button=>button.addEventListener('click',()=>{
    const input=document.querySelector<HTMLTextAreaElement>('.composer>form>textarea')
    if(button.closest('dialog')?.open||!input)throw new Error('Attachment dialog did not close before focusing the composer')
    input.focus({preventScroll:true})
  },{once:true}))
  await close.click()
  await expect(dialog).toHaveCount(0)
  await expect(composer).toBeFocused()
  expect(await api<ManagedRun[]>('/runs?sessionId='+session.id)).toHaveLength(0)
  const draft=page.getByTestId('draft-images')
  await expect(draft).toContainText('large-source-prepared.jpg')
  await expect(draft.locator('img')).toHaveAttribute('src',/^data:image\/jpeg;base64,/)
  await composer.fill('Review the prepared copy.')
  await composer.press('Control+Enter')
  await expect(page.locator('.chat-workspace')).toHaveAttribute('data-run-state','SUCCEEDED',{timeout:30000})
  expect(await readFile(join(workspace,'image-sha256'),'utf8')).toBe(copy.sha256)
  const runs=await api<ManagedRun[]>('/runs?sessionId='+session.id)
  expect(runs).toHaveLength(1)
  const bound=await api<SessionAttachment[]>('/runs/'+runs[0].run.id+'/attachments')
  expect(bound.map(item=>item.id)).toEqual([copy.id])
})
