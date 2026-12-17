<script setup lang="ts">
import {computed,ref,watch,onMounted,onBeforeUnmount,nextTick} from 'vue'
import {Terminal} from '@xterm/xterm'
import {FitAddon} from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'
import {get,post,terminalPath,terminalStyleNonce,type TerminalAvailability,type TerminalStatus,type TerminalLease,type TerminalOutput} from './api'
import {usePreferences} from './preferences'

const props=defineProps<{projectId:string;workspace:string;authorized:boolean;blocked:boolean}>()
const emit=defineEmits<{'open-authorization':[]}>()
const {t}=usePreferences()
const availability=ref<TerminalAvailability>(),status=ref<TerminalStatus>(),terminalHost=ref<HTMLElement>()
const busy=ref(false),error=ref(''),notice=ref(''),confirmShell=ref(false),reviewed=ref(false),ready=ref(false),inputFailed=ref(false)
const pendingStart=ref<string>(),exitCode=ref<number|null>(null)
const connected=computed(()=>!!status.value?.connected&&props.authorized&&!inputFailed.value&&!busy.value)
const hasOwner=computed(()=>!!status.value&&status.value.lease.state!=='RELEASED')
const canReconcile=computed(()=>status.value?.lease.state==='RECOVERY_REQUIRED'&&!status.value.stopping&&(!status.value.tracked||status.value.cleanupConfirmed))
const base=terminalPath(props.projectId)
let term:Terminal|undefined,fit:FitAddon|undefined,observer:ResizeObserver|undefined,alive=true,polling=false
let timer:ReturnType<typeof setTimeout>|undefined,cursor=0,readGeneration=0,writing=false
let lastSize='',controller:AbortController|undefined,mutationGeneration=0
type Mutation={path:string;body?:unknown;bytes?:Uint8Array}
let commands:Mutation[]=[]
let inputTimer:ReturnType<typeof setTimeout>|undefined
function errorText(e:unknown){return e instanceof Error?e.message:String(e)}
function resetDisplay(){
  ++readGeneration;controller?.abort();controller=undefined;cursor=0;exitCode.value=null
  term?.reset();commands=[];inputFailed.value=false;lastSize=''
}
function readOnly(){if(term)term.options.disableStdin=!connected.value}
watch(connected,readOnly)
watch(()=>props.authorized,allowed=>{
  if(!allowed){resetDisplay();term?.clear();confirmShell.value=false;notice.value=t('terminalGrantLost')}
  readOnly()
})
function stateLabel(state:TerminalLease['state']){
  return t(state==='ACTIVE'?'terminalActive':state==='RESERVED'?'terminalReserved':state==='RECOVERY_REQUIRED'?'terminalRecovery':'terminalReleased')
}
function useStatus(value:TerminalStatus){
  if(value.lease.projectId!==props.projectId)throw new Error('Terminal project receipt mismatch')
  if(status.value?.lease.id!==value.lease.id){resetDisplay();reviewed.value=false}
  status.value=value
  if(!value.connected){commands=[];readOnly()}
}
function nonceDocument(nonce:string):Document{
  // xterm's supported documentOverride supplies its dynamic style elements. Do not
  // relax CSP to unsafe-inline or patch the global DOM API.
  return new Proxy(document,{get(target,property){
    if(property==='createElement')return (name:string,options?:ElementCreationOptions)=>{
      const element=target.createElement(name,options)
      if(name.toLowerCase()==='style')element.setAttribute('nonce',nonce)
      return element
    }
    const value=Reflect.get(target,property,target)
    return typeof value==='function'?value.bind(target):value
  }})
}
async function setupRenderer(){
  const nonce=await terminalStyleNonce()
  if(!alive||!terminalHost.value)return
  term=new Terminal({cols:80,rows:24,scrollback:1000,disableStdin:true,convertEol:false,
    fontFamily:'ui-monospace, SFMono-Regular, Menlo, Consolas, monospace',fontSize:13,
    cursorBlink:true,theme:{background:'#14171d',foreground:'#e5e7eb',cursor:'#cbd5e1',selectionBackground:'#334155'},
    documentOverride:nonceDocument(nonce),linkHandler:{activate:()=>{},allowNonHttpProtocols:false}})
  fit=new FitAddon();term.loadAddon(fit)
  // xterm 6.0.0's viewport creates one stylesheet via window.document despite
  // documentOverride. Limit the fallback to this synchronous trusted open call.
  // The original own property (if any) is restored even on initialization failure.
  const descriptor=Object.getOwnPropertyDescriptor(document,'createElement')
  const original=document.createElement
  Object.defineProperty(document,'createElement',{configurable:true,writable:true,value:function(name:string,options?:ElementCreationOptions){
    const element=original.call(document,name,options)
    if(name.toLowerCase()==='style')element.setAttribute('nonce',nonce)
    return element
  }})
  try{term.open(terminalHost.value)}
  finally{
    if(descriptor)Object.defineProperty(document,'createElement',descriptor)
    else Reflect.deleteProperty(document,'createElement')
  }
  term.onData(text=>queueBytes(new TextEncoder().encode(text)))
  term.onBinary(data=>queueBytes(Uint8Array.from(data,c=>c.charCodeAt(0)&255)))
  term.onResize(size=>queueResize(size.cols,size.rows))
  observer=new ResizeObserver(()=>{if(alive)fitTerminal()})
  observer.observe(terminalHost.value)
  ready.value=true;fitTerminal();readOnly()
}
function fitTerminal(){
  if(!term||!fit||!terminalHost.value?.clientWidth||!terminalHost.value.clientHeight)return
  const size=fit.proposeDimensions()
  if(size)term.resize(Math.max(2,Math.min(500,size.cols)),Math.max(2,Math.min(200,size.rows)))
}
function b64(bytes:Uint8Array){let text='';for(const byte of bytes)text+=String.fromCharCode(byte);return btoa(text)}
function queueBytes(bytes:Uint8Array){
  if(!connected.value||!status.value)return
  const path=terminalPath(props.projectId,status.value.lease.id)+'/input'
  const last=commands.at(-1)
  const room=last?.path===path&&last.bytes?16384-last.bytes.length:0
  const count=Math.ceil(Math.max(0,bytes.length-room)/16384)
  if(commands.length+count>16){inputFailed.value=true;commands=[];error.value=t('terminalQueueFull');return}
  let offset=0
  if(room&&last?.bytes){
    offset=Math.min(room,bytes.length)
    const merged=new Uint8Array(last.bytes.length+offset)
    merged.set(last.bytes);merged.set(bytes.subarray(0,offset),last.bytes.length);last.bytes=merged
  }
  for(let i=offset;i<bytes.length;i+=16384)commands.push({path,bytes:bytes.slice(i,i+16384)})
  scheduleFlush()
}
function queueResize(cols:number,rows:number){
  if(!connected.value||!status.value)return
  const size=cols+'x'+rows
  if(size===lastSize)return
  lastSize=size
  const path=terminalPath(props.projectId,status.value.lease.id)+'/resize'
  // Coalesce adjacent resize requests, but preserve the order of actual keyboard input.
  if(commands.at(-1)?.path===path)commands[commands.length-1]={path,body:{columns:cols,rows}}
  else if(commands.length<16)commands.push({path,body:{columns:cols,rows}})
  else{inputFailed.value=true;commands=[];error.value=t('terminalQueueFull');return}
  scheduleFlush()
}
function scheduleFlush(){
  if(inputTimer!==undefined||writing)return
  inputTimer=setTimeout(()=>{inputTimer=undefined;void flush()},15)
}
async function flush(){
  if(writing)return
  writing=true
  try{
    while(alive&&connected.value&&commands.length){
      const item=commands.shift()!,generation=readGeneration
      try{
        const ack=await post<{queued:boolean}>(item.path,item.bytes?{data:b64(item.bytes)}:item.body)
        if(!ack.queued)throw new Error('Invalid terminal input receipt')
      }catch(e){if(alive&&generation===readGeneration){inputFailed.value=true;commands=[];error.value=t('terminalInputUnconfirmed')+' '+errorText(e)};break}
    }
  }finally{writing=false;if(alive&&connected.value&&commands.length)scheduleFlush()}
}
async function refresh(){
  if(!alive||polling||busy.value)return
  polling=true
  const version=mutationGeneration
  try{
    const [available,leases]=await Promise.all([get<TerminalAvailability>(base+'/availability'),get<TerminalLease[]>(base+'?limit=100&offset=0')])
    if(!alive||busy.value||version!==mutationGeneration)return
    availability.value=available
    let selected=leases.find(item=>item.state!=='RELEASED')
    if(!selected&&pendingStart.value)selected=leases.find(item=>item.id===pendingStart.value)
    if(selected){
      const value=await get<TerminalStatus>(terminalPath(props.projectId,selected.id))
      if(!alive||busy.value||version!==mutationGeneration)return
      useStatus(value);pendingStart.value=undefined
    }else if(status.value?.lease.state!=='RELEASED'){status.value=undefined;resetDisplay()}
    if(!selected&&pendingStart.value){
      // An absent receipt can be an in-flight start; retain the explicit ID instead of issuing a new one.
      error.value=t('terminalPendingStart')
    }
    if(status.value&&props.authorized&&ready.value&&status.value.tracked&&status.value.lease.state!=='RELEASED'){
      await readOutput(status.value.lease.id)
    }
  }catch(e){if(alive)error.value=errorText(e)}
  finally{polling=false}
}
async function readOutput(id:string){
  if(!term||!props.authorized)return
  const generation=readGeneration
  controller?.abort();controller=new AbortController()
  try{
    for(let i=0;i<8&&alive&&generation===readGeneration;i++){
      const result=await get<TerminalOutput>(terminalPath(props.projectId,id)+'/output?after='+cursor+'&limit=65536',controller.signal)
      if(!alive||generation!==readGeneration||!props.authorized||status.value?.lease.id!==id)return
      if(!Number.isSafeInteger(result.nextOffset)||!Number.isSafeInteger(result.endOffset)||!Number.isSafeInteger(result.offset)
          ||result.nextOffset<result.offset||result.endOffset<result.nextOffset||result.offset<cursor)throw new Error('Invalid terminal output cursor')
      const bytes=Uint8Array.from(atob(result.bytes),c=>c.charCodeAt(0))
      if(bytes.length!==result.nextOffset-result.offset||bytes.length>65536)throw new Error('Invalid terminal output page')
      if(result.truncated){term.reset();notice.value=t('terminalEvicted')}
      if(bytes.length)await new Promise<void>(resolve=>term!.write(bytes,resolve))
      if(!alive||generation!==readGeneration)return
      cursor=result.nextOffset;exitCode.value=result.exitCode
      if(result.readFailed)notice.value=t('terminalReadFailure')
      if(cursor>=result.endOffset)break
    }
  }catch(e){
    if(alive&&generation===readGeneration&&props.authorized){
      // A state transition can invalidate an otherwise valid poll. Never replay input.
      if(status.value?.lease.state==='ACTIVE')error.value=errorText(e)
    }
  }
}
function schedule(){if(!alive)return;timer=setTimeout(async()=>{await refresh();schedule()},400)}
async function refreshByUser(){
  error.value='';inputFailed.value=false
  await refresh()
  if(alive&&connected.value&&term){lastSize='';queueResize(term.cols,term.rows);term.focus()}
}
async function start(){
  if(!ready.value||busy.value||!props.authorized||props.blocked||hasOwner.value||!availability.value?.available||!confirmShell.value)return
  const id=pendingStart.value??crypto.randomUUID()
  pendingStart.value=id;++mutationGeneration;busy.value=true;error.value='';notice.value='';reviewed.value=false
  try{
    const value=await post<TerminalStatus>(terminalPath(props.projectId,id)+'/start',{confirmedWorkspace:props.workspace,confirmUnrestrictedShell:true,columns:term?.cols??80,rows:term?.rows??24})
    if(!alive)return
    if(value.lease.id!==id)throw new Error('Invalid terminal receipt')
    useStatus(value);pendingStart.value=undefined;confirmShell.value=false
  }catch(e){if(alive)error.value=t('terminalPendingStart')+' '+errorText(e)}
  finally{if(alive){busy.value=false;await refresh();term?.focus()}}
}
async function stop(){
  if(!status.value||busy.value)return
  ++mutationGeneration;busy.value=true;commands=[];error.value='';reviewed.value=false
  try{useStatus(await post<TerminalStatus>(terminalPath(props.projectId,status.value.lease.id)+'/stop'))}
  catch(e){if(alive)error.value=errorText(e)}
  finally{if(alive){busy.value=false;await refresh()}}
}
async function reconcile(){
  if(!status.value||!reviewed.value||!canReconcile.value||busy.value)return
  ++mutationGeneration;busy.value=true;error.value=''
  try{useStatus(await post<TerminalStatus>(terminalPath(props.projectId,status.value.lease.id)+'/reconcile',{confirmAllProcessesStoppedAndWorkspaceReviewed:true}));reviewed.value=false}
  catch(e){if(alive)error.value=errorText(e)}
  finally{if(alive){busy.value=false;await refresh()}}
}
onMounted(async()=>{
  try{await setupRenderer();await refresh()}catch(e){if(alive)error.value=errorText(e)}
  schedule()
})
onBeforeUnmount(()=>{alive=false;clearTimeout(timer);clearTimeout(inputTimer);++readGeneration;controller?.abort();commands=[];observer?.disconnect();term?.dispose();term=undefined})
</script>
<template>
  <section class="workspace-terminal" :aria-label="t('terminalTitle')">
    <header class="terminal-top"><div><h3>{{t('terminalTitle')}}</h3><small class="muted">{{workspace}}</small></div>
      <button type="button" class="quiet" :disabled="busy" @click="refreshByUser">{{t('terminalRefresh')}}</button>
    </header>
    <p class="terminal-warning">{{t('terminalWarning')}}</p>
    <p v-if="availability&&!availability.available" class="muted">{{t('terminalDisabled')}}</p>
    <p v-if="!authorized" class="terminal-warning">{{t('terminalGrantLost')}} <button type="button" class="quiet" @click="emit('open-authorization')">{{t('authorize')}}</button></p>
    <p v-if="error" role="alert" class="terminal-error">{{error}}</p>
    <p v-if="notice" role="status" class="muted">{{notice}}</p>
    <div v-if="!hasOwner" class="terminal-controls">
      <label><input v-model="confirmShell" type="checkbox" :disabled="busy||!authorized||!availability?.available">{{t('terminalConfirm')}}</label>
      <button type="button" class="primary" data-testid="terminal-start" :disabled="!ready||busy||!authorized||blocked||!availability?.available||!confirmShell" @click="start">{{t('terminalStart')}}</button>
    </div>
    <div v-else-if="status" class="terminal-controls">
      <span class="pill" data-testid="terminal-state">{{stateLabel(status.lease.state)}}</span>
      <small v-if="status.lease.processId">PID {{status.lease.processId}}</small>
      <small v-if="exitCode!==null">{{t('terminalExitCode')}}: {{exitCode}}</small>
      <button v-if="status.lease.state==='ACTIVE'||status.lease.state==='RESERVED'" type="button" :disabled="busy" data-testid="terminal-stop" @click="stop">{{t('terminalStop')}}</button>
    </div>
    <div ref="terminalHost" class="terminal-surface" data-testid="terminal-surface"></div>
    <section v-if="status?.lease.state==='RECOVERY_REQUIRED'" class="terminal-recovery">
      <b>{{t('terminalRecover')}}</b>
      <p v-if="status.tracked">{{t(status.cleanupConfirmed?'terminalLocalCleanup':'terminalAwaitCleanup')}}</p>
      <p v-else>{{t('terminalRestartReview')}}</p>
      <label><input v-model="reviewed" type="checkbox" :disabled="!canReconcile||busy">{{t('terminalReview')}}</label>
      <button type="button" class="primary" :disabled="!canReconcile||!reviewed||busy" data-testid="terminal-reconcile" @click="reconcile">{{t('terminalReconcile')}}</button>
    </section>
    <small class="muted">{{t('terminalDetached')}}</small>
  </section>
</template>
<style scoped>
.workspace-terminal{display:grid;gap:12px;min-width:0;padding:16px;max-width:100%;overflow:hidden}
.terminal-top,.terminal-controls{display:flex;align-items:center;justify-content:space-between;gap:10px;flex-wrap:wrap}
.terminal-top h3{margin:0 0 4px}.terminal-top small{overflow-wrap:anywhere}
.terminal-warning,.terminal-recovery{padding:10px;border:1px solid var(--border);border-radius:7px;margin:0}
.terminal-error{color:var(--danger);overflow-wrap:anywhere}.terminal-controls label,.terminal-recovery label{display:flex;gap:8px;align-items:center;flex:1}
.terminal-surface{min-width:0;height:clamp(280px,48vh,620px);background:#14171d;border:1px solid var(--border);border-radius:8px;overflow:hidden;padding:8px}
.terminal-recovery{display:grid;gap:8px}.terminal-recovery p{margin:0}
</style>
