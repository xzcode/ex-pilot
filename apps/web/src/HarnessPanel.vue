<script setup lang="ts">
import { computed,onMounted,onUnmounted,reactive,ref,watch } from 'vue'
import { ApiError,get,post,type Project,type Session } from './api'
import { usePreferences } from './preferences'
import { sameMemoryIds,validContextReview,type ContextReview,type ContextStartBody,type MemoryCatalog,type MemoryChange,type ProjectMemory } from './harness'
import './harness.css'

const props=defineProps<{project:Project;session?:Session;runtimeLabel:string;supported:boolean;canExecute:boolean;parentBusy:boolean;pendingExecution:boolean}>()
const emit=defineEmits<{close:[];start:[value:{projectId:string;sessionId:string;body:ContextStartBody}]}>()
const {t}=usePreferences()
const PAGE=20
const catalog=ref<MemoryCatalog>(),selectedIds=ref<string[]>([]),knownMemories=ref<Record<string,ProjectMemory>>({})
const busy=ref(false),loading=ref(false),needsReload=ref(false),error=ref(''),notice=ref('')
const editing=ref(false),draft=reactive({id:'',title:'',content:'',revision:0})
const task=ref(''),preview=ref<ContextReview>(),reviewed=ref(false),previewing=ref(false)
let disposed=false,loadEpoch=0,reviewEpoch=0
const lifetime=new AbortController()
const blocked=computed(()=>props.parentBusy||props.pendingExecution||busy.value||loading.value||needsReload.value)
const canReview=computed(()=>!!props.session&&props.supported&&!blocked.value&&!previewing.value&&!!task.value.trim())
const selectionLimit=computed(()=>catalog.value?.maxSelectedMemories??16)
const selection=computed(()=>selectedIds.value.map(id=>knownMemories.value[id]).filter((entry):entry is ProjectMemory=>!!entry))
const inputIdentity=computed(()=>JSON.stringify([props.session?.id,props.session?.runtimeId,task.value,selectedIds.value]))
function path(){return '/harness/projects/'+encodeURIComponent(props.project.id)+'/memories'}
function message(reason:unknown){return reason instanceof Error?reason.message:String(reason)}
function invalidate(){++reviewEpoch;preview.value=undefined;reviewed.value=false;previewing.value=false}
function resetEditor(){editing.value=false;draft.id='';draft.title='';draft.content=''}
function clearMemory(){catalog.value=undefined;selectedIds.value=[];knownMemories.value={};resetEditor();invalidate()}
watch(inputIdentity,invalidate,{flush:'sync'})
watch(()=>props.session?.id,()=>{task.value='';invalidate()})

async function load(offset=0){
  if(loading.value||busy.value)return
  await readCatalog(offset)
}
async function readCatalog(offset:number){
  const epoch=++loadEpoch,id=props.project.id
  loading.value=true;error.value='';resetEditor();invalidate()
  try {
    const value=await get<MemoryCatalog>(path()+'?limit='+PAGE+'&offset='+offset,lifetime.signal)
    if(disposed||epoch!==loadEpoch||id!==props.project.id)return
    if(value.projectId!==id||!Number.isSafeInteger(value.revision)||!Array.isArray(value.entries)
      ||!value.entries.every(item=>item.projectId===id&&typeof item.title==='string'&&typeof item.content==='string')
      ||!Number.isSafeInteger(value.total)||value.total<0)throw new Error(t('harnessInvalidResponse'))
    if(catalog.value?.revision!==value.revision){selectedIds.value=[];knownMemories.value={}}
    catalog.value=value
    knownMemories.value={...knownMemories.value,...Object.fromEntries(value.entries.map(item=>[item.id,item]))}
    needsReload.value=false
  }catch(reason){
    if(!disposed&&epoch===loadEpoch){
      needsReload.value=true
      if(reason instanceof ApiError&&[401,403].includes(reason.status))clearMemory()
      error.value=message(reason)
    }
  }finally{if(!disposed&&epoch===loadEpoch)loading.value=false}
}
function edit(item?:ProjectMemory){
  if(blocked.value||!catalog.value)return
  draft.id=item?.id??'';draft.title=item?.title??'';draft.content=item?.content??'';draft.revision=catalog.value.revision
  editing.value=true;error.value='';notice.value=''
}
async function mutate(url:string,body:unknown,deleting=false){
  if(blocked.value)return
  const id=props.project.id
  busy.value=true;error.value='';notice.value='';invalidate()
  try {
    const value=await post<MemoryChange>(url,body)
    if(disposed||id!==props.project.id)return
    if(value.projectId!==id||!Number.isSafeInteger(value.revision))throw new Error(t('harnessInvalidResponse'))
    notice.value=t(deleting?'harnessDeleted':'harnessSaved')
    selectedIds.value=[];knownMemories.value={}
    await readCatalog(deleting?Math.max(0,Math.min(catalog.value?.offset??0,Math.floor(Math.max(0,(catalog.value?.total??1)-2)/PAGE)*PAGE)):0)
  }catch(reason){
    if(!disposed&&id===props.project.id){
      const status=reason instanceof ApiError?reason.status:0
      if(status===409){needsReload.value=true;error.value=t('harnessConflict')}
      else if(status<400||status>=500||[401,403,408,429].includes(status)){needsReload.value=true;error.value=t('harnessUncertain')}
      else error.value=message(reason)
      if([401,403].includes(status))clearMemory()
    }
  }finally{busy.value=false}
}
async function save(){
  if(!draft.title.trim()||!draft.content.trim())return
  await mutate(path()+(draft.id?'/'+encodeURIComponent(draft.id):''),{revision:draft.revision,title:draft.title,content:draft.content})
}
async function remove(item:ProjectMemory){
  if(blocked.value||!catalog.value||!window.confirm(t('harnessDeleteConfirm')))return
  await mutate(path()+'/'+encodeURIComponent(item.id)+'/delete',{revision:catalog.value.revision},true)
}
async function inspectContext(){
  if(!canReview.value||!props.session)return
  const id=props.session.id,projectId=props.project.id,identity=inputIdentity.value,ids=[...selectedIds.value],prompt=task.value
  const epoch=++reviewEpoch
  previewing.value=true;preview.value=undefined;reviewed.value=false;error.value=''
  try {
    const value=await post<ContextReview>('/harness/sessions/'+encodeURIComponent(id)+'/context-preview',{prompt,memoryIds:ids})
    if(disposed||epoch!==reviewEpoch||id!==props.session?.id||identity!==inputIdentity.value)return
    if(!validContextReview(value)||value.projectId!==projectId||value.sessionId!==id||value.runtimeId!==props.session.runtimeId
      ||value.prompt!==prompt||!sameMemoryIds(value.memories.map(item=>item.id),ids))throw new Error(t('harnessInvalidResponse'))
    if(catalog.value&&value.memoryRevision!==catalog.value.revision){needsReload.value=true;throw new Error(t('harnessConflict'))}
    preview.value=value
  }catch(reason){
    if(!disposed&&epoch===reviewEpoch){
      if(reason instanceof ApiError&&[401,403].includes(reason.status))clearMemory()
      error.value=message(reason)
    }
  }finally{if(!disposed&&epoch===reviewEpoch)previewing.value=false}
}
function start(){
  const value=preview.value
  if(!value||!reviewed.value||blocked.value||!props.canExecute||!props.session||props.session.id!==value.sessionId)return
  emit('start',{projectId:value.projectId,sessionId:value.sessionId,body:{prompt:value.prompt,memoryIds:value.memories.map(item=>item.id),memoryRevision:value.memoryRevision,contextSha256:value.contextSha256}})
  invalidate()
}
onMounted(()=>void load())
onUnmounted(()=>{disposed=true;++loadEpoch;++reviewEpoch;lifetime.abort();clearMemory();task.value=''})
</script>
<template>
  <section class="harness-panel" :aria-label="t('harnessTitle')">
    <header class="harness-head"><div><h2>{{t('harnessTitle')}}</h2><p class="muted">{{t('harnessIntro')}}</p><p>{{project.name}}</p></div><div class="actions"><button :disabled="busy||loading||parentBusy" @click="load(catalog?.offset??0)">{{t('harnessReload')}}</button><button :disabled="busy||parentBusy" @click="emit('close')">{{t('harnessBack')}}</button></div></header>
    <p v-if="error" class="error" role="alert">{{error}}</p><p v-if="notice" class="harness-status" role="status">{{notice}}</p>
    <p v-if="pendingExecution" class="notice">{{t('harnessPendingBlocked')}}</p>
    <section :aria-label="t('harnessMemories')">
      <div class="section-title"><h3>{{t('harnessMemories')}} <span v-if="catalog" class="muted">· {{catalog.total}}</span></h3><button class="primary" :disabled="blocked||!catalog" @click="edit()">{{t('harnessNewMemory')}}</button></div>
      <p class="muted">{{t('harnessMemoryNote')}}</p>
      <div v-if="loading" role="status" class="muted">{{t('busy')}}</div>
      <div class="harness-grid">
        <div class="harness-memory-list">
          <p v-if="catalog&&!catalog.entries.length&&!loading" class="muted">{{t('harnessNoMemories')}}</p>
          <article v-for="item in catalog?.entries??[]" :key="item.id" class="harness-memory" :data-memory-id="item.id">
            <div class="section-title"><h4>{{item.title}}</h4><span class="pill neutral">{{t('harnessRevision')}} {{item.revision}}</span></div>
            <details><summary>{{t('harnessMemoryContent')}}</summary><pre>{{item.content}}</pre></details>
            <label class="checkbox-label"><input v-model="selectedIds" type="checkbox" :value="item.id" :disabled="blocked||(!selectedIds.includes(item.id)&&selectedIds.length>=selectionLimit)">{{t('harnessSelectMemory')}}</label>
            <div class="actions"><button :disabled="blocked" @click="edit(item)">{{t('harnessEditMemory')}}</button><button :disabled="blocked" @click="remove(item)">{{t('harnessDeleteMemory')}}</button></div>
          </article>
          <div v-if="catalog" class="pager"><button :disabled="blocked||catalog.offset===0" @click="load(Math.max(0,catalog.offset-PAGE))">{{t('prev')}}</button><span class="muted">{{catalog.total?catalog.offset+1:0}}–{{Math.min(catalog.total,catalog.offset+catalog.entries.length)}} / {{catalog.total}}</span><button :disabled="blocked||catalog.offset+catalog.entries.length>=catalog.total" @click="load(catalog.offset+PAGE)">{{t('next')}}</button></div>
        </div>
        <form v-if="editing" class="harness-editor form-stack" @submit.prevent="save">
          <h3>{{t(draft.id?'harnessEditMemory':'harnessNewMemory')}}</h3>
          <label>{{t('harnessMemoryTitle')}}<input v-model="draft.title" :maxlength="catalog?.maxTitleChars??160" required :disabled="blocked"></label>
          <label>{{t('harnessMemoryContent')}}<textarea v-model="draft.content" rows="8" :maxlength="catalog?.maxContentChars??8192" required :disabled="blocked"></textarea></label>
          <p class="muted">{{t('harnessMemoryTrust')}}</p>
          <div class="actions"><button class="primary" :disabled="blocked||!draft.title.trim()||!draft.content.trim()">{{t('harnessSaveMemory')}}</button><button type="button" :disabled="busy" @click="resetEditor">{{t('cancel')}}</button></div>
        </form>
      </div>
    </section>
    <section class="harness-compose" :aria-label="t('harnessContext')">
      <div class="section-title"><h3>{{t('harnessContext')}}</h3><span v-if="session" class="pill neutral">{{runtimeLabel}}</span></div>
      <p class="muted">{{t('harnessContextIntro')}}</p>
      <p v-if="!session" class="notice">{{t('harnessChooseSession')}}</p>
      <p v-else-if="!supported" class="notice">{{t('harnessUnsupported')}}</p>
      <template v-else>
        <div class="section-title"><span>{{t('harnessSelected')}}: {{selectedIds.length}} / {{selectionLimit}}</span><button :disabled="blocked||!selectedIds.length" @click="selectedIds=[]">{{t('harnessClearSelection')}}</button></div>
        <div v-if="selection.length" class="harness-selected"><span v-for="item in selection" :key="item.id" class="pill neutral">{{item.title}} · {{item.revision}}</span></div>
        <p v-else class="muted">{{t('harnessDraftSelection')}}</p>
        <label>{{t('harnessTask')}}<textarea v-model="task" rows="5" maxlength="16384" :disabled="blocked" required></textarea></label>
        <div class="actions"><button :disabled="!canReview" @click="inspectContext">{{t(previewing?'busy':'harnessPreview')}}</button></div>
        <p class="muted">{{t('harnessPinned')}}</p>
        <div v-if="preview" class="harness-review">
          <pre class="harness-context-copy">{{preview.composedPrompt}}</pre>
          <p class="muted">{{preview.characterCount}} {{t('harnessChars')}} · {{preview.utf8Bytes}} {{t('harnessBytes')}} · {{t('harnessRevision')}} {{preview.memoryRevision}}</p>
          <details><summary>{{t('harnessHash')}}</summary><code class="harness-hash">{{preview.contextSha256}}</code></details>
          <label class="checkbox-label"><input v-model="reviewed" type="checkbox" :disabled="blocked">{{t('harnessReviewLabel')}}</label>
          <p v-if="!canExecute" class="notice">{{t('harnessNeedsGrant')}}</p>
          <button class="primary" :disabled="blocked||!reviewed||!canExecute" @click="start">{{t('harnessStart')}}</button>
        </div>
      </template>
    </section>
  </section>
</template>
