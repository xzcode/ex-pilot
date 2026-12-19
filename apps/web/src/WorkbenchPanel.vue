<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, useId, watch } from 'vue'
import { ApiError, get, post, type Runtime } from './api'
import { usePreferences } from './preferences'
import WorkspaceIcon from './WorkspaceIcon.vue'
import { chooseNativePath, nativeChooserAvailable } from './nativeChooser'
import { PROVIDER_KINDS, PROVIDER_NAMES, type AgentTemplate, type ApprovalPolicy, type ProviderKind, type WorkbenchModel, type WorkbenchProvider, type WorkbenchSnapshot } from './workbench'
import './workbench.css'
const props=defineProps<{parentBusy:boolean;hasProject:boolean;initialQuick?:boolean}>()
const emit=defineEmits<{close:[];changed:[snapshot:WorkbenchSnapshot];use:[runtimeId:string]}>()
const {t}=usePreferences()
const panel=ref<HTMLElement>(),searchInput=ref<HTMLInputElement>(),query=ref(''),tabId=useId()
const tabKeys=['providers','models','templates'] as const
const snapshot=ref<WorkbenchSnapshot>(), tab=ref<'providers'|'models'|'templates'>('providers'), editing=ref(false)
const focusedTab=ref<typeof tab.value>('providers')
const busy=ref(false), loading=ref(false), error=ref(''), saved=ref(false), needsReload=ref(false)
const probes=ref<Record<string,Runtime>>({})
const canChooseNative=nativeChooserAvailable(), choosingExecutable=ref(false)
async function pickExecutable(){
  if(!canChooseNative||blocked.value||choosingExecutable.value)return
  const editingId=provider.id, kind=provider.kind
  choosingExecutable.value=true
  try{const path=await chooseNativePath('pick_agent_executable');if(!disposed&&editing.value&&provider.id===editingId&&provider.kind===kind&&path)provider.executable=path}
  catch(reason){if(!disposed)error.value=message(reason)}
  finally{choosingExecutable.value=false}
}
const quickOpen=ref(false)
const cliPaths=reactive<Partial<Record<ProviderKind,string>>>({})
const apiPresets=[
  {id:'openai',name:'OpenAI',models:['gpt-4.1','gpt-4.1-mini','gpt-4o']},
  {id:'deepseek',name:'DeepSeek',models:['deepseek-flash','deepseek-v4-pro']},
  {id:'custom',name:'',models:[]}
] as const
type ApiPreset=typeof apiPresets[number]['id']
const quick=reactive({preset:'openai' as ApiPreset,model:'gpt-4.1',customModel:'',apiKey:'',endpoint:'',name:''})
const quickModels=computed(()=>apiPresets.find(item=>item.id===quick.preset)?.models??[])
const quickIdentifier=computed(()=>quick.preset==='custom'||quick.model==='custom'?quick.customModel.trim():quick.model)
function selectApiPreset(preset:ApiPreset){
  Object.assign(quick,{preset,model:apiPresets.find(item=>item.id===preset)?.models[0]??'custom',customModel:'',apiKey:'',endpoint:'',name:''})
}
function openQuick(){
  if(blocked.value)return
  resetEditing();quickOpen.value=true;selectApiPreset('openai');saved.value=false;error.value=''
}
function closeQuick(){quickOpen.value=false;quick.apiKey=''}
async function addQuick(preset:string,executable=''){
  if(blocked.value||!snapshot.value)return
  const cli=['codex','claude-code','opencode'].includes(preset)
  if(cli&&!snapshot.value.discovery.some(item=>item.kind===preset&&!item.configured&&(item.found||!!executable)))return
  if(!cli&&(preset!==quick.preset||!quickIdentifier.value))return
  const body:Record<string,unknown>={expectedRevision:snapshot.value.revision,preset}
  if(cli&&executable)body.executable=executable
  if(!cli){
    body.model=quickIdentifier.value
    if(quick.apiKey)body.apiKey=quick.apiKey
    if(preset==='custom'){body.name=quick.name.trim();body.endpoint=quick.endpoint.trim()}
  }
  const result=await mutate('/workbench/quick-agent',body)
  quick.apiKey=''
  if(result){
    closeQuick();tab.value='models'
    if(cli){
      const configured=result.providers.find(p=>p.kind===preset)
      if(configured){tab.value='providers';await probe(configured)}
    }
  }
}
function cliProviders(kind:ProviderKind){return snapshot.value?.providers.filter(p=>p.kind===kind)??[]}
function hasModel(providerId:string){return snapshot.value?.models.some(m=>m.providerId===providerId)??false}
async function addExistingCliModel(item:WorkbenchProvider){
  if(blocked.value||!snapshot.value||!item.enabled||item.kind==='native-api'||hasModel(item.id))return
  const result=await mutate('/workbench/models',{expectedRevision:snapshot.value.revision,providerId:item.id,name:item.name,model:''})
  if(result){closeQuick();tab.value='models'}
}
async function browseQuickCli(kind:ProviderKind){
  if(blocked.value||!canChooseNative||!quickOpen.value)return
  choosingExecutable.value=true;error.value=''
  let picked:string|null=null
  try{picked=await chooseNativePath('pick_agent_executable')}
  catch(reason){if(!disposed)error.value=message(reason)}
  finally{choosingExecutable.value=false}
  if(!disposed&&quickOpen.value&&picked)await addQuick(kind,picked)
}
function editMissingCli(kind:ProviderKind){
  tab.value='providers';editProvider()
  provider.kind=kind;provider.name=PROVIDER_NAMES[kind];provider.executable=''
}
let disposed=false, epoch=0
const blocked=computed(()=>props.parentBusy || busy.value || loading.value || needsReload.value || choosingExecutable.value)
const provider=reactive({id:'',name:'',kind:'native-api' as ProviderKind,enabled:true,endpoint:'https://api.openai.com/v1/chat/completions',apiKeyEnvironment:'EX_NATIVE_API_KEY',apiKey:'',clearApiKey:false,hasApiKey:false,allowLoopbackHttp:false,executable:'',arguments:'',startupTimeoutSeconds:30,runTimeoutSeconds:300,expectedRevision:0})
const model=reactive({id:'',name:'',providerId:'',model:'',maxTurns:8,maxToolCalls:24,maxReportedTokens:100000,maxCompletionTokens:4096,requestTimeoutSeconds:30,inputPricePerMillion:'' as string|number,outputPricePerMillion:'' as string|number,currency:'USD',expectedRevision:0})
const template=reactive({id:'',name:'',modelId:'',instructions:'',approvalPolicy:'ASK' as ApprovalPolicy,expectedRevision:0})
const selectedProvider=computed(()=>snapshot.value?.providers.find(item=>item.id===model.providerId))
const templateProvider=computed(()=>{
  const selected=snapshot.value?.models.find(item=>item.id===template.modelId)
  return snapshot.value?.providers.find(item=>item.id===selected?.providerId)
})
const isNativeModel=computed(()=>selectedProvider.value?.kind==='native-api')
function message(value:unknown){return value instanceof Error?value.message:String(value)}
function providerName(id:string){return snapshot.value?.providers.find(item=>item.id===id)?.name ?? id}
function modelName(id:string){return snapshot.value?.models.find(item=>item.id===id)?.name ?? id}
function matches(...values:string[]){return values.join(' ').toLocaleLowerCase().includes(query.value.trim().toLocaleLowerCase())}
const visibleProviders=computed(()=>snapshot.value?.providers.filter(item=>matches(item.name,PROVIDER_NAMES[item.kind],item.kind==='native-api'?item.endpoint:item.executable))??[])
const visibleModels=computed(()=>snapshot.value?.models.filter(item=>matches(item.name,item.model,providerName(item.providerId)))??[])
const visibleTemplates=computed(()=>snapshot.value?.templates.filter(item=>matches(item.name,item.instructions,modelName(item.modelId)))??[])
const totalCount=computed(()=>snapshot.value?.[tab.value].length??0)
const visibleCount=computed(()=>tab.value==='providers'?visibleProviders.value.length:tab.value==='models'?visibleModels.value.length:visibleTemplates.value.length)
const tabHint=computed(()=>tab.value==='providers'?'workbenchProvidersHint':tab.value==='models'?'workbenchModelsHint':'workbenchTemplatesHint')
function clearSearch(){query.value='';searchInput.value?.focus()}
function focusEditor(){void nextTick(()=>{if(editing.value&&!disposed)panel.value?.querySelector<HTMLInputElement>('.workbench-editor input:not([type=hidden]):not(:disabled)')?.focus()})}
function navigateTabs(event:KeyboardEvent){
  if(blocked.value||event.altKey||event.ctrlKey||event.metaKey||!['ArrowLeft','ArrowRight','Home','End'].includes(event.key))return
  const current=event.target instanceof Element?event.target.closest<HTMLElement>('[data-workbench-tab]'):null
  const index=tabKeys.findIndex(value=>value===current?.dataset.workbenchTab)
  if(index<0)return
  event.preventDefault()
  const next=event.key==='Home'?0:event.key==='End'?tabKeys.length-1:(index+(event.key==='ArrowRight'?1:-1)+tabKeys.length)%tabKeys.length
  // Manual activation preserves the open editor until Enter, Space or an explicit click.
  panel.value?.querySelector<HTMLElement>('[data-workbench-tab="'+tabKeys[next]+'"]')?.focus()
}
function policyName(value:ApprovalPolicy){return t(value==='AUTO_READ'?'workbenchAutoRead':value==='READ_ONLY'?'workbenchReadOnly':'workbenchAsk')}
function price(value:number|string|null|undefined){return value==null?'':String(value)}
function enabledProfile(runtimeId:string){return snapshot.value?.profiles.some(item=>item.runtimeId===runtimeId&&item.enabled&&item.selectable) ?? false}
function clearSecret(){provider.apiKey='';provider.clearApiKey=false}
function resetEditing(){editing.value=false;clearSecret();closeQuick()}
async function load(){
  if(busy.value || loading.value)return
  const version=++epoch
  loading.value=true;error.value='';saved.value=false;resetEditing()
  try{
    const value=await get<WorkbenchSnapshot>('/workbench')
    if(!disposed && version===epoch){snapshot.value=value;needsReload.value=false;emit('changed',value)}
  }catch(reason){if(!disposed && version===epoch)error.value=message(reason)}
  finally{if(!disposed && version===epoch)loading.value=false}
}
function changeTab(value:typeof tab.value){if(blocked.value||(value===tab.value&&!quickOpen.value))return;tab.value=value;query.value='';resetEditing();saved.value=false;error.value=''}
function editProvider(value?:WorkbenchProvider){
  if(blocked.value)return
  closeQuick()
  Object.assign(provider,{id:value?.id ?? '',name:value?.name ?? 'OpenAI',kind:value?.kind ?? 'native-api',enabled:value?.enabled ?? true,endpoint:value?.endpoint || 'https://api.openai.com/v1/chat/completions',apiKeyEnvironment:value?.apiKeyEnvironment ?? 'EX_NATIVE_API_KEY',apiKey:'',clearApiKey:false,hasApiKey:value?.hasApiKey ?? false,allowLoopbackHttp:value?.allowLoopbackHttp ?? false,executable:value?.executable ?? '',arguments:(value?.arguments ?? []).join('\n'),startupTimeoutSeconds:value?.startupTimeoutSeconds ?? 30,runTimeoutSeconds:value?.runTimeoutSeconds ?? 300,expectedRevision:snapshot.value?.revision ?? 0})
  editing.value=true;saved.value=false;error.value='';focusEditor()
}
function editModel(value?:WorkbenchModel){
  if(blocked.value)return
  closeQuick()
  Object.assign(model,{id:value?.id ?? '',name:value?.name ?? '',providerId:value?.providerId ?? snapshot.value?.providers[0]?.id ?? '',model:value?.model ?? '',maxTurns:value?.maxTurns ?? 8,maxToolCalls:value?.maxToolCalls ?? 24,maxReportedTokens:value?.maxReportedTokens ?? 100000,maxCompletionTokens:value?.maxCompletionTokens ?? 4096,requestTimeoutSeconds:value?.requestTimeoutSeconds ?? 30,inputPricePerMillion:price(value?.inputPricePerMillion),outputPricePerMillion:price(value?.outputPricePerMillion),currency:value?.currency || 'USD',expectedRevision:snapshot.value?.revision ?? 0})
  editing.value=true;saved.value=false;error.value='';focusEditor()
}
function editTemplate(value?:AgentTemplate){
  if(blocked.value)return
  closeQuick()
  Object.assign(template,{id:value?.id ?? '',name:value?.name ?? '',modelId:value?.modelId ?? snapshot.value?.models[0]?.id ?? '',instructions:value?.instructions ?? '',approvalPolicy:value?.approvalPolicy ?? 'ASK',expectedRevision:snapshot.value?.revision ?? 0})
  editing.value=true;saved.value=false;error.value='';focusEditor()
}
async function mutate(path:string,body:unknown){
  if(blocked.value)return
  busy.value=true;error.value='';saved.value=false
  try{
    const value=await post<WorkbenchSnapshot>(path,body)
    if(!disposed){snapshot.value=value;query.value='';resetEditing();saved.value=true;emit('changed',value);return value}
  }catch(reason){
    if(!disposed){
      const status=reason instanceof ApiError?reason.status:0
      if(status===409){needsReload.value=true;error.value=t('workbenchConflict')+' '+message(reason)}
      else if(status<400 || status>=500 || [401,403,408,429].includes(status)){needsReload.value=true;error.value=t('workbenchUncertain')}
      else error.value=message(reason)
    }
  }finally{clearSecret();quick.apiKey='';busy.value=false}
}
async function saveProvider(){
  const body:Record<string,unknown>={expectedRevision:provider.expectedRevision,name:provider.name.trim(),kind:provider.kind,enabled:provider.enabled,startupTimeoutSeconds:provider.startupTimeoutSeconds,runTimeoutSeconds:provider.runTimeoutSeconds}
  if(provider.id)body.id=provider.id
  if(provider.kind==='native-api'){
    Object.assign(body,{endpoint:provider.endpoint.trim(),apiKeyEnvironment:provider.apiKeyEnvironment.trim(),allowLoopbackHttp:provider.allowLoopbackHttp})
    if(provider.apiKey)body.apiKey=provider.apiKey
    if(provider.clearApiKey)body.clearApiKey=true
  }else Object.assign(body,{executable:provider.executable.trim() || (provider.kind==='claude-code'?'claude':provider.kind),arguments:provider.arguments.split('\n').filter(item=>item.length>0)})
  await mutate('/workbench/providers',body)
}
async function saveModel(){
  // Vue number inputs yield numbers when edited and an empty string when cleared.
  const inputPrice=price(model.inputPricePerMillion).trim(),outputPrice=price(model.outputPricePerMillion).trim()
  if((inputPrice==='')!==(outputPrice==='')){error.value=t('workbenchPricePair');return}
  const body:Record<string,unknown>={...model,name:model.name.trim(),model:model.model.trim(),inputPricePerMillion:inputPrice===''?null:Number(inputPrice),outputPricePerMillion:outputPrice===''?null:Number(outputPrice),currency:model.currency.trim().toUpperCase()}
  if(!model.id)delete body.id
  await mutate('/workbench/models',body)
}
async function saveTemplate(){
  const body:Record<string,unknown>={...template,name:template.name.trim(),approvalPolicy:templateProvider.value?.kind==='native-api'?template.approvalPolicy:'ASK'}
  if(!template.id)delete body.id
  await mutate('/workbench/templates',body)
}
async function remove(kind:'providers'|'models'|'templates',id:string){
  if(!snapshot.value || !window.confirm(t(kind==='providers'?'workbenchDeleteConfirm':'workbenchRemoveConfirm')))return
  await mutate('/workbench/'+kind+'/'+encodeURIComponent(id)+'/delete',{expectedRevision:snapshot.value.revision})
}
async function probe(item:WorkbenchProvider){
  if(blocked.value)return
  busy.value=true;error.value=''
  try{const result=await post<Runtime>('/workbench/providers/'+encodeURIComponent(item.id)+'/probe');if(!disposed)probes.value={...probes.value,[item.id]:result}}
  catch(reason){if(!disposed)error.value=message(reason)}
  finally{busy.value=false}
}
function useProfile(runtimeId:string){if(blocked.value || !props.hasProject || !enabledProfile(runtimeId))return;emit('use',runtimeId)}
onMounted(async()=>{await load();if(!disposed&&props.initialQuick&&snapshot.value)openQuick()})
watch(tab,value=>{focusedTab.value=value})
watch(()=>props.initialQuick,value=>{if(value&&snapshot.value&&!disposed)openQuick()})
onUnmounted(()=>{disposed=true;++epoch;clearSecret();closeQuick()})
</script>
<template>
  <section ref="panel" class="workbench" :aria-label="t('workbench')" :aria-busy="busy||loading">
    <header class="workbench-head"><div class="workbench-title"><span class="workbench-symbol"><WorkspaceIcon name="agents" :size="24" /></span><div><h2>{{t('workbench')}}</h2><p class="muted">{{t('workbenchIntro')}}</p></div></div><div class="actions"><button :disabled="busy || loading" @click="load"><WorkspaceIcon name="refresh" :size="15" />{{t('workbenchReload')}}</button><button :disabled="busy || parentBusy" @click="emit('close')">{{t('workbenchClose')}}</button></div></header>
    <div v-if="error" class="error" role="alert">{{error}}</div>
    <div v-if="saved" class="workbench-saved" role="status"><WorkspaceIcon name="check" :size="17" />{{t('workbenchSaved')}}</div>
    <p class="workbench-pinned muted"><WorkspaceIcon name="shield" :size="16" /><span>{{t('workbenchPinned')}}</span></p>
    <div v-if="snapshot&&!loading" class="quick-agent-entry">
      <button class="primary" :disabled="blocked" data-testid="add-agent" @click="openQuick"><WorkspaceIcon name="plus" :size="17" />{{t('workbenchQuickAdd')}}</button>
      <span class="muted">{{t('workbenchQuickIntro')}}</span>
    </div>
    <section v-if="quickOpen&&snapshot" class="quick-agent-panel" :aria-label="t('workbenchQuickAdd')">
      <div class="section-title"><h3>{{t('workbenchQuickAdd')}}</h3><div class="actions"><button type="button" :disabled="blocked" @click="tab='providers';editProvider()">{{t('workbenchAdvanced')}}</button><button type="button" :disabled="busy" @click="closeQuick">{{t('close')}}</button></div></div>
      <h4>{{t('workbenchQuickLocal')}}</h4>
      <div class="quick-agent-grid">
        <article v-for="item in snapshot.discovery" :key="item.kind">
          <b>{{PROVIDER_NAMES[item.kind]}}</b>
          <small>{{item.configured?t('workbenchQuickConfigured'):item.found?t('workbenchDetected'):t('workbenchNotDetected')}}</small>
          <code v-if="item.found" style="overflow-wrap:anywhere">{{item.executable}}</code>
          <template v-if="item.configured">
            <template v-for="configured in cliProviders(item.kind)" :key="configured.id">
              <small>{{configured.name}} · {{configured.enabled?t('workbenchEnabled'):t('notAvailable')}}</small>
              <code style="overflow-wrap:anywhere">{{configured.executable}}</code>
              <div v-if="probes[configured.id]" class="workbench-probe" role="status"><b>{{probes[configured.id]?.available?t('workbenchCliReady'):t('notAvailable')}}</b><p>{{probes[configured.id]?.version}}</p><p>{{probes[configured.id]?.message}}</p></div>
              <button v-if="!configured.enabled" :disabled="blocked" @click="tab='providers';editProvider(configured)">{{t('workbenchEdit')}}</button>
              <template v-else>
                <button :disabled="blocked" @click="probe(configured)">{{t('workbenchProbe')}}</button>
                <button v-if="hasModel(configured.id)" :disabled="blocked" @click="changeTab('models')">{{t('workbenchModels')}}</button>
                <button v-else :disabled="blocked" @click="addExistingCliModel(configured)">{{t('workbenchQuickDefaultModel')}}</button>
              </template>
            </template>
          </template>
          <template v-else>
            <label>{{t('workbenchCliPath')}}<input v-model="cliPaths[item.kind]" :placeholder="item.found?item.executable:(item.kind==='codex'?'/opt/homebrew/bin/codex':'')" :disabled="blocked" maxlength="4096" spellcheck="false"></label>
            <button :disabled="blocked||(!item.found&&!cliPaths[item.kind]?.trim())" @click="addQuick(item.kind,cliPaths[item.kind]?.trim()??'')">{{t('workbenchQuickInstall')}}</button>
            <button v-if="canChooseNative" :disabled="blocked" @click="browseQuickCli(item.kind)">{{t('workspaceChooseExecutable')}}</button>
            <button :disabled="blocked" @click="editMissingCli(item.kind)">{{t('workbenchAdvanced')}}</button>
          </template>
        </article>
      </div>
      <p class="muted">{{t('workbenchQuickCliNote')}}</p>
      <form class="quick-api" @submit.prevent="addQuick(quick.preset)" autocomplete="off">
        <h4>{{t('workbenchQuickApi')}}</h4>
        <div class="quick-presets"><button v-for="preset in apiPresets" :key="preset.id" type="button" :class="{active:quick.preset===preset.id}" :aria-pressed="quick.preset===preset.id" :disabled="blocked" @click="selectApiPreset(preset.id)">{{preset.name||t('workbenchQuickCustom')}}</button></div>
        <fieldset :disabled="blocked">
          <template v-if="quick.preset==='custom'"><label>{{t('workbenchName')}}<input v-model="quick.name" required maxlength="120"></label><label>{{t('workbenchEndpoint')}}<input v-model="quick.endpoint" required type="url" maxlength="2048" spellcheck="false"></label></template>
          <label v-if="quick.preset!=='custom'">{{t('workbenchModelName')}}<select v-model="quick.model" :aria-label="t('workbenchModelName')"><option v-for="id in quickModels" :key="id" :value="id">{{id}}</option><option value="custom">{{t('workbenchQuickCustomModel')}}</option></select></label>
          <label v-if="quick.preset==='custom'||quick.model==='custom'">{{t('workbenchQuickCustomModel')}}<input v-model="quick.customModel" required maxlength="256" spellcheck="false"></label>
          <label>{{t('workbenchApiKey')}}<input v-model="quick.apiKey" type="password" :required="quick.preset==='custom'" maxlength="8192" autocomplete="new-password" spellcheck="false"></label>
          <small>{{t('workbenchQuickKeyNote')}}</small>
        </fieldset>
        <p class="muted">{{t('workbenchQuickModelNote')}}</p>
        <button class="primary" :disabled="blocked||!quickIdentifier||(quick.preset==='custom'&&(!quick.name.trim()||!quick.endpoint.trim()||!quick.apiKey))">{{t('workbenchQuickSave')}}</button>
      </form>
    </section>
    <div class="section-title workbench-navigation"><div class="workbench-tabs" role="tablist" :aria-label="t('workbench')" @keydown="navigateTabs">
      <button :id="tabId+'-providers'" data-workbench-tab="providers" role="tab" :aria-controls="tabId+'-panel-providers'" :tabindex="focusedTab==='providers'?0:-1" :aria-selected="tab==='providers'" :disabled="blocked" @focus="focusedTab='providers'" @click="changeTab('providers')"><WorkspaceIcon name="globe" :size="16" />{{t('workbenchProviders')}}<span>{{snapshot?.providers.length ?? 0}}</span></button>
      <button :id="tabId+'-models'" data-workbench-tab="models" role="tab" :aria-controls="tabId+'-panel-models'" :tabindex="focusedTab==='models'?0:-1" :aria-selected="tab==='models'" :disabled="blocked" @focus="focusedTab='models'" @click="changeTab('models')"><WorkspaceIcon name="code" :size="16" />{{t('workbenchModels')}}<span>{{snapshot?.models.length ?? 0}}</span></button>
      <button :id="tabId+'-templates'" data-workbench-tab="templates" role="tab" :aria-controls="tabId+'-panel-templates'" :tabindex="focusedTab==='templates'?0:-1" :aria-selected="tab==='templates'" :disabled="blocked" @focus="focusedTab='templates'" @click="changeTab('templates')"><WorkspaceIcon name="agents" :size="16" />{{t('workbenchTemplates')}}<span>{{snapshot?.templates.length ?? 0}}</span></button>
    </div><span v-if="snapshot" class="workbench-revision">{{t('workbenchRevision')}} {{snapshot.revision}}</span></div>
    <div v-if="loading" class="workbench-empty" role="status">{{t('busy')}}</div>
    <template v-else-if="snapshot&&!quickOpen">
      <div class="workbench-catalog-tools"><p class="muted">{{t(tabHint)}}</p><div v-if="totalCount" class="workbench-search"><WorkspaceIcon name="search" :size="17" /><input ref="searchInput" v-model="query" type="search" :aria-label="t('workbenchSearch')" :placeholder="t('workbenchSearchPlaceholder')" autocomplete="off" spellcheck="false" @keydown.esc="clearSearch"><button v-if="query" type="button" class="icon-button" :aria-label="t('workbenchClearSearch')" @click="clearSearch"><WorkspaceIcon name="close" :size="15" /></button></div></div>
      <p v-if="query" class="workbench-search-count muted" aria-live="polite">{{visibleCount}} / {{totalCount}}</p>
      <section v-if="tab==='providers'" :id="tabId+'-panel-providers'" class="workbench-grid" :class="{'workbench-editing':editing}" role="tabpanel" :aria-labelledby="tabId+'-providers'">
        <div class="workbench-list">
          <button class="primary" :disabled="blocked" @click="editProvider()">{{t('workbenchNewProvider')}}</button>
          <div v-if="!snapshot.providers.length" class="workbench-empty"><WorkspaceIcon name="globe" :size="28" /><p>{{t('workbenchNoProviders')}}</p></div>
          <div v-else-if="!visibleProviders.length" class="workbench-empty"><WorkspaceIcon name="search" :size="26" /><p>{{t('workbenchNoMatches')}}</p><button type="button" @click="clearSearch">{{t('workbenchClearSearch')}}</button></div>
          <article v-for="item in visibleProviders" :key="item.id" class="workbench-card" :class="{active:editing&&provider.id===item.id}" :data-provider-id="item.id">
            <div class="section-title"><h3>{{item.name}}</h3><span :class="['pill',item.enabled?'success':'neutral']">{{item.enabled?PROVIDER_NAMES[item.kind]:t('workbenchDisabled')}}</span></div>
            <p>{{PROVIDER_NAMES[item.kind]}}</p>
            <code>{{item.kind==='native-api'?item.endpoint:item.executable||item.kind}}</code>
            <p v-if="item.kind==='native-api'" class="muted">{{item.hasApiKey?t('workbenchKeyConfigured'):item.apiKeyEnvironment||t('workbenchKeyMissing')}}</p>
            <div v-if="probes[item.id]" class="workbench-probe" role="status"><b>{{probes[item.id]?.available?(item.kind==='native-api'?PROVIDER_NAMES[item.kind]:t('workbenchCliReady')):t('notAvailable')}}</b><p>{{probes[item.id]?.version}}</p><p>{{probes[item.id]?.message}}</p></div>
            <div class="actions"><button :disabled="blocked" @click="editProvider(item)">{{t('workbenchEdit')}}</button><button :disabled="blocked" @click="probe(item)">{{t('workbenchProbe')}}</button><button :disabled="blocked" @click="remove('providers',item.id)">{{t('workbenchDelete')}}</button></div>
          </article>
          <p class="muted">{{t('workbenchProbeNote')}}</p>
        </div>
        <form v-if="editing" class="workbench-editor" @submit.prevent="saveProvider" autocomplete="off">
          <div class="workbench-editor-heading"><WorkspaceIcon name="globe" :size="20" /><div><h3>{{t(provider.id?'workbenchEditProvider':'workbenchNewProvider')}}</h3><p>{{t('workbenchProviderFormNote')}}</p></div></div>
          <fieldset :disabled="blocked">
            <label>{{t('workbenchName')}}<input v-model="provider.name" maxlength="120" required></label>
            <label>{{t('workbenchKind')}}<select v-model="provider.kind" :disabled="!!provider.id" @change="provider.name=PROVIDER_NAMES[provider.kind];provider.executable=snapshot.discovery.find(item=>item.kind===provider.kind&&item.found)?.executable??''"><option v-for="kind in PROVIDER_KINDS" :key="kind" :value="kind">{{PROVIDER_NAMES[kind]}}</option></select></label>
            <label class="checkbox-label"><input v-model="provider.enabled" type="checkbox">{{t('workbenchEnabled')}}</label>
            <template v-if="provider.kind==='native-api'">
              <label>{{t('workbenchEndpoint')}}<input v-model="provider.endpoint" type="url" maxlength="2048" required spellcheck="false"><small>{{t('workbenchEndpointNote')}}</small></label>
              <label>{{t('workbenchApiKey')}}<input v-model="provider.apiKey" type="password" maxlength="8192" autocomplete="new-password" :disabled="provider.clearApiKey" spellcheck="false"><small>{{provider.hasApiKey?t('workbenchKeyConfigured'):t('workbenchKeyMissing')}}. {{t('workbenchKeyNote')}}</small></label>
              <small>{{t('workbenchArchivedKey')}}</small>
              <label v-if="provider.hasApiKey" class="checkbox-label"><input v-model="provider.clearApiKey" type="checkbox" @change="provider.apiKey=''">{{t('workbenchClearKey')}}</label>
              <details :open="provider.allowLoopbackHttp || undefined"><summary>{{t('workbenchAdvanced')}}</summary><label>{{t('workbenchKeyEnvironment')}}<input v-model="provider.apiKeyEnvironment" maxlength="128" placeholder="EX_NATIVE_API_KEY" spellcheck="false"><small>{{t('workbenchEnvironmentNote')}}</small></label>
              <label class="checkbox-label"><input v-model="provider.allowLoopbackHttp" type="checkbox">{{t('workbenchLoopback')}}</label>
              <small>{{t('workbenchLoopbackNote')}}</small></details>
            </template>
            <template v-else>
              <label>{{t('workbenchExecutable')}}<input v-model="provider.executable" maxlength="4096" :placeholder="provider.kind==='claude-code'?'claude':provider.kind" spellcheck="false"></label>
              <button v-if="canChooseNative" type="button" :disabled="blocked" @click="pickExecutable">{{t('workspaceChooseExecutable')}}</button>
              <details><summary>{{t('workbenchAdvanced')}}</summary><label>{{t('workbenchArguments')}}<textarea v-model="provider.arguments" rows="4" maxlength="16384" spellcheck="false"></textarea><small>{{t('workbenchArgumentsNote')}}</small></label></details>
            </template>
            <details><summary>{{t('workbenchTimeouts')}}</summary><div class="workbench-fields"><label>{{t('workbenchStartup')}}<input v-model.number="provider.startupTimeoutSeconds" type="number" min="1" max="300" required></label><label>{{t('workbenchRunTimeout')}}<input v-model.number="provider.runTimeoutSeconds" type="number" min="1" max="86400" required></label></div></details>
          </fieldset>
          <div class="actions"><button class="primary" :disabled="blocked || !provider.name.trim()">{{t('workbenchSave')}}</button><button type="button" :disabled="busy" @click="resetEditing">{{t('cancel')}}</button></div>
        </form>
      </section>
      <section v-else-if="tab==='models'" :id="tabId+'-panel-models'" class="workbench-grid" :class="{'workbench-editing':editing}" role="tabpanel" :aria-labelledby="tabId+'-models'">
        <div class="workbench-list">
          <button class="primary" :disabled="blocked || !snapshot.providers.length" @click="editModel()">{{t('workbenchNewModel')}}</button>
          <p v-if="!snapshot.providers.length" class="muted">{{t('workbenchNoProvider')}}</p>
          <div v-if="!snapshot.models.length" class="workbench-empty"><WorkspaceIcon name="code" :size="28" /><p>{{t('workbenchNoModels')}}</p></div>
          <div v-else-if="!visibleModels.length" class="workbench-empty"><WorkspaceIcon name="search" :size="26" /><p>{{t('workbenchNoMatches')}}</p><button type="button" @click="clearSearch">{{t('workbenchClearSearch')}}</button></div>
          <article v-for="item in visibleModels" :key="item.id" class="workbench-card" :class="{active:editing&&model.id===item.id}" :data-model-id="item.id">
            <div class="section-title"><h3>{{item.name}}</h3><span class="pill neutral">{{providerName(item.providerId)}}</span></div>
            <p>{{item.model || '—'}}</p><details><summary>{{t('workbenchIdentity')}}</summary><code>{{item.runtimeId}}</code></details>
            <div class="actions"><button :disabled="blocked || !hasProject || !enabledProfile(item.runtimeId)" @click="useProfile(item.runtimeId)">{{t('workbenchUse')}}</button><button :disabled="blocked" @click="editModel(item)">{{t('workbenchEdit')}}</button><button :disabled="blocked" @click="remove('models',item.id)">{{t('workbenchRemove')}}</button></div>
          </article>
          <p v-if="!hasProject" class="muted">{{t('workbenchSelectProject')}}</p>
        </div>
        <form v-if="editing" class="workbench-editor" @submit.prevent="saveModel">
          <div class="workbench-editor-heading"><WorkspaceIcon name="code" :size="20" /><div><h3>{{t(model.id?'workbenchEditModel':'workbenchNewModel')}}</h3><p>{{t('workbenchModelFormNote')}}</p></div></div>
          <fieldset :disabled="blocked">
            <label>{{t('workbenchName')}}<input v-model="model.name" maxlength="120" required></label>
            <label>{{t('workbenchProvider')}}<select v-model="model.providerId" required><option v-for="item in snapshot.providers" :key="item.id" :value="item.id">{{item.name}} · {{PROVIDER_NAMES[item.kind]}}</option></select></label>
            <label>{{t('workbenchModelName')}}<input v-model="model.model" :maxlength="isNativeModel?256:200" :required="isNativeModel" spellcheck="false"></label>
            <details v-if="isNativeModel"><summary>{{t('workbenchAdvanced')}}</summary><div class="workbench-fields">
              <label>{{t('workbenchMaxTurns')}}<input v-model.number="model.maxTurns" type="number" min="1" max="64" required></label>
              <label>{{t('workbenchMaxTools')}}<input v-model.number="model.maxToolCalls" type="number" min="1" max="256" required></label>
              <label>{{t('workbenchMaxTokens')}}<input v-model.number="model.maxReportedTokens" type="number" min="1" max="10000000" required></label>
              <label>{{t('workbenchCompletionTokens')}}<input v-model.number="model.maxCompletionTokens" type="number" min="1" max="32768" required></label>
              <label>{{t('workbenchRequestTimeout')}}<input v-model.number="model.requestTimeoutSeconds" type="number" min="1" max="300" required></label>
            </div></details>
            <details><summary>{{t('workbenchPrice')}}</summary><div class="workbench-fields">
              <label>{{t('workbenchInputPrice')}}<input v-model="model.inputPricePerMillion" type="number" min="0" max="1000000" step="0.00000001"></label>
              <label>{{t('workbenchOutputPrice')}}<input v-model="model.outputPricePerMillion" type="number" min="0" max="1000000" step="0.00000001"></label>
              <label>{{t('workbenchCurrency')}}<input v-model="model.currency" maxlength="3" minlength="3" pattern="[A-Za-z]{3}" required></label>
            </div><p class="muted">{{t('workbenchPriceNote')}}</p></details>
          </fieldset>
          <div class="actions"><button class="primary" :disabled="blocked || !model.name.trim() || !model.providerId || (isNativeModel&&!model.model.trim())">{{t('workbenchSave')}}</button><button type="button" :disabled="busy" @click="resetEditing">{{t('cancel')}}</button></div>
        </form>
      </section>
      <section v-else :id="tabId+'-panel-templates'" class="workbench-grid" :class="{'workbench-editing':editing}" role="tabpanel" :aria-labelledby="tabId+'-templates'">
        <div class="workbench-list">
          <button class="primary" :disabled="blocked || !snapshot.models.length" @click="editTemplate()">{{t('workbenchNewTemplate')}}</button>
          <p v-if="!snapshot.models.length" class="muted">{{t('workbenchNoModel')}}</p>
          <div v-if="!snapshot.templates.length" class="workbench-empty"><WorkspaceIcon name="agents" :size="28" /><p>{{t('workbenchNoTemplates')}}</p></div>
          <div v-else-if="!visibleTemplates.length" class="workbench-empty"><WorkspaceIcon name="search" :size="26" /><p>{{t('workbenchNoMatches')}}</p><button type="button" @click="clearSearch">{{t('workbenchClearSearch')}}</button></div>
          <article v-for="item in visibleTemplates" :key="item.id" class="workbench-card" :class="{active:editing&&template.id===item.id}" :data-template-id="item.id">
            <div class="section-title"><h3>{{item.name}}</h3><span class="pill neutral">{{policyName(item.approvalPolicy)}}</span></div>
            <p>{{modelName(item.modelId)}}</p><p class="muted">{{item.instructions.slice(0,180)}}{{item.instructions.length>180?'…':''}}</p>
            <details><summary>{{t('workbenchIdentity')}}</summary><code>{{item.runtimeId}}</code></details>
            <div class="actions"><button :disabled="blocked || !hasProject || !enabledProfile(item.runtimeId)" @click="useProfile(item.runtimeId)">{{t('workbenchUse')}}</button><button :disabled="blocked" @click="editTemplate(item)">{{t('workbenchEdit')}}</button><button :disabled="blocked" @click="remove('templates',item.id)">{{t('workbenchRemove')}}</button></div>
          </article>
          <p v-if="!hasProject" class="muted">{{t('workbenchSelectProject')}}</p>
        </div>
        <form v-if="editing" class="workbench-editor" @submit.prevent="saveTemplate">
          <div class="workbench-editor-heading"><WorkspaceIcon name="agents" :size="20" /><div><h3>{{t(template.id?'workbenchEditTemplate':'workbenchNewTemplate')}}</h3><p>{{t('workbenchTemplateFormNote')}}</p></div></div>
          <fieldset :disabled="blocked">
            <label>{{t('workbenchName')}}<input v-model="template.name" maxlength="120" required></label>
            <label>{{t('workbenchModel')}}<select v-model="template.modelId" required @change="template.approvalPolicy='ASK'"><option v-for="item in snapshot.models" :key="item.id" :value="item.id">{{item.name}} · {{providerName(item.providerId)}}</option></select></label>
            <label>{{t('workbenchInstructions')}}<textarea v-model="template.instructions" rows="8" maxlength="8192"></textarea><small>{{t('workbenchInstructionsNote')}}</small></label>
            <label>{{t('workbenchPolicy')}}<select v-model="template.approvalPolicy"><option value="ASK">{{t('workbenchAsk')}}</option><option v-if="templateProvider?.kind==='native-api'" value="AUTO_READ">{{t('workbenchAutoRead')}}</option><option v-if="templateProvider?.kind==='native-api'" value="READ_ONLY">{{t('workbenchReadOnly')}}</option></select><small>{{t(templateProvider?.kind==='native-api'?'workbenchPolicyNote':'workbenchCliPolicy')}}</small></label>
          </fieldset>
          <div class="actions"><button class="primary" :disabled="blocked || !template.name.trim() || !template.modelId">{{t('workbenchSave')}}</button><button type="button" :disabled="busy" @click="resetEditing">{{t('cancel')}}</button></div>
        </form>
      </section>
      <section v-if="tab==='providers'" class="workbench-discovery">
        <h3>{{t('workbenchDiscovery')}}</h3><p class="muted">{{t('workbenchDiscoveryNote')}}</p>
        <div class="workbench-discovery-grid"><article v-for="item in snapshot.discovery" :key="item.kind"><b>{{PROVIDER_NAMES[item.kind] ?? item.kind}}</b><code>{{item.executable}}</code><span :class="['pill',item.found?'success':'neutral']">{{item.found?t('workbenchDetected'):t('workbenchNotDetected')}}</span><p v-if="item.message" class="muted">{{item.message}}</p></article></div>
      </section>
    </template>
  </section>
</template>
