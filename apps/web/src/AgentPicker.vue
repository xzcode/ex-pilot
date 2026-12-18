<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { usePreferences } from './preferences'
import { PROVIDER_KINDS, PROVIDER_NAMES, profileName, type WorkbenchSnapshot, type ProviderKind } from './workbench'
import type { Runtime } from './api'
const props=defineProps<{currentRuntime?:string;pendingRuntime?:string;runtimes:Runtime[];catalog?:WorkbenchSnapshot;disabled?:boolean}>()
const emit=defineEmits<{choose:[runtimeId:string];configure:[];manage:[]}>()
const {t}=usePreferences()
type AgentKind=ProviderKind|'ex-agent-api'
const chosenKind=ref<AgentKind|''>('')
const agentKinds=computed<AgentKind[]>(()=>[...PROVIDER_KINDS,...(props.runtimes.some(r=>r.id==='ex-agent-api')||base(shownRuntime.value)==='ex-agent-api'?['ex-agent-api' as const]:[])])
function kindName(kind:AgentKind){return kind==='ex-agent-api'?'EX Agent':PROVIDER_NAMES[kind]}
function base(id:string){return props.catalog?.profiles.find(p=>p.runtimeId===id)?.baseRuntimeId??id}
function isKind(id:string):id is AgentKind{return id==='ex-agent-api'||PROVIDER_KINDS.includes(id as ProviderKind)}
const shownRuntime=computed(()=>props.pendingRuntime||props.currentRuntime||'')
const group=computed(()=>props.runtimes.filter(r=>base(r.id)===chosenKind.value))
const selectedModel=computed(()=>base(shownRuntime.value)===chosenKind.value?shownRuntime.value:'')
watch(()=>base(shownRuntime.value),value=>{chosenKind.value=isKind(value)?value:''},{immediate:true})
function options(kind:AgentKind){return props.runtimes.filter(r=>base(r.id)===kind)}
function agentLabel(kind:AgentKind){
  if(options(kind).length)return kindName(kind)
  const discovery=props.catalog?.discovery.find(d=>d.kind===kind)
  return kindName(kind)+' · '+t(discovery?.found&&!discovery.configured?'workspaceAgentDetected':'workspaceAgentUnavailable')
}
function modelLabel(id:string){
  const p=props.catalog?.profiles.find(p=>p.runtimeId===id)
  if(!p)return PROVIDER_NAMES[base(id) as ProviderKind]??profileName(props.catalog,id)
  const provider=props.catalog?.providers.find(x=>x.id===p.providerId)?.name
  return [p.name, p.model&&p.model!==p.name?p.model:'',provider&&provider!==p.name&&provider!==p.model?provider:''].filter(Boolean).join(' · ')
}
function chooseKind(event:Event){
  const value=(event.target as HTMLSelectElement).value
  if(!isKind(value)||props.disabled)return
  chosenKind.value=value
  const candidates=options(value)
  if(candidates.length===1&&candidates[0]!.id!==shownRuntime.value)emit('choose',candidates[0]!.id)
}
function chooseModel(event:Event){
  const id=(event.target as HTMLSelectElement).value
  if(!props.disabled&&group.value.some(r=>r.id===id)&&id!==shownRuntime.value)emit('choose',id)
}
</script>
<template>
  <div class="agent-picker" data-testid="agent-picker">
    <select class="agent-picker-select" data-testid="composer-agent-kind" :aria-label="t('workspaceChooseAgent')" :value="chosenKind" :disabled="disabled" @change="chooseKind">
      <option value="" disabled>{{currentRuntime==='stub'?t('workspaceSimulation'):t('workspaceChooseAgent')}}</option>
      <option v-for="kind in agentKinds" :key="kind" :value="kind">{{agentLabel(kind)}}</option>
    </select>
    <select v-if="chosenKind" class="agent-picker-select" data-testid="composer-model" :aria-label="t('workspaceChooseModel')" :value="selectedModel" :disabled="disabled||!group.length" @change="chooseModel">
      <option value="" disabled>{{t('workspaceChooseModel')}}</option>
      <option v-if="selectedModel&&!group.some(r=>r.id===selectedModel)" :value="selectedModel" disabled>{{modelLabel(selectedModel)}} · {{t('workspaceAgentUnavailable')}}</option>
      <option v-for="item in group" :key="item.id" :value="item.id">{{modelLabel(item.id)}}</option>
    </select>
    <button type="button" class="quiet agent-picker-action" data-testid="composer-add-agent" :disabled="disabled" @click="emit('configure')">{{t('workbenchQuickAdd')}}</button>
    <button type="button" class="quiet agent-picker-action" :disabled="disabled" @click="emit('manage')">{{t('workspaceManageAgents')}}</button>
    <small v-if="chosenKind&&!group.length" class="muted agent-picker-hint">{{t('workspaceAgentSetupHint')}}</small>
  </div>
</template>
<style scoped>
.agent-picker{display:flex;align-items:center;gap:7px;flex-wrap:wrap;min-width:0}
.agent-picker-select{width:auto;max-width:min(100%,240px);min-height:34px;font-size:12px;padding:6px 8px}
.agent-picker-action{font-size:12px;white-space:nowrap}
.agent-picker-hint{flex-basis:100%;font-size:11px;line-height:1.5}
</style>
