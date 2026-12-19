<script setup lang="ts">
import { computed, ref, watch, useId } from 'vue'
import { usePreferences } from './preferences'
import WorkspaceIcon from './WorkspaceIcon.vue'
import { PROVIDER_KINDS, PROVIDER_NAMES, profileName, type WorkbenchSnapshot, type ProviderKind } from './workbench'
import type { Runtime } from './api'
const props=defineProps<{currentRuntime?:string;pendingRuntime?:string;runtimes:Runtime[];catalog?:WorkbenchSnapshot;disabled?:boolean}>()
const emit=defineEmits<{choose:[runtimeId:string];configure:[];manage:[]}>()
const {t}=usePreferences()
const serviceNoteId=useId()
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
    <label class="agent-picker-field"><span>{{t('workbenchAgentLabel')}}</span><select class="agent-picker-select" data-testid="composer-agent-kind" :aria-label="t('workspaceChooseAgent')" :title="chosenKind?agentLabel(chosenKind):t('workspaceChooseAgent')" :value="chosenKind" :disabled="disabled" @change="chooseKind">
      <option value="" disabled>{{currentRuntime==='stub'?t('workspaceSimulation'):t('workspaceChooseAgent')}}</option>
      <option v-for="kind in agentKinds" :key="kind" :value="kind">{{agentLabel(kind)}}</option>
    </select></label>
    <div v-if="chosenKind==='ex-agent-api'" class="agent-picker-binding" data-testid="composer-service-binding" :aria-describedby="serviceNoteId"><span>{{t('workbenchServiceLabel')}}</span><b><WorkspaceIcon name="monitor" :size="15" />{{t('workbenchExAgentBinding')}}</b></div>
    <label v-else-if="chosenKind" class="agent-picker-field agent-picker-model"><span>{{t('workbenchModelLabel')}}</span><select class="agent-picker-select" data-testid="composer-model" :aria-label="t('workspaceChooseModel')" :title="selectedModel?modelLabel(selectedModel):t('workspaceChooseModel')" :value="selectedModel" :disabled="disabled||!group.length" @change="chooseModel">
      <option value="" disabled>{{t('workspaceChooseModel')}}</option>
      <option v-if="selectedModel&&!group.some(r=>r.id===selectedModel)" :value="selectedModel" disabled>{{modelLabel(selectedModel)}} · {{t('workspaceAgentUnavailable')}}</option>
      <option v-for="item in group" :key="item.id" :value="item.id">{{modelLabel(item.id)}}</option>
    </select></label>
    <div class="agent-picker-actions"><button type="button" class="quiet agent-picker-action" data-testid="composer-add-agent" :disabled="disabled" @click="emit('configure')"><WorkspaceIcon name="plus" :size="14" />{{t('workbenchQuickAdd')}}</button>
    <button type="button" class="quiet agent-picker-action" :disabled="disabled" @click="emit('manage')"><WorkspaceIcon name="settings" :size="14" />{{t('workspaceManageAgents')}}</button></div>
    <small v-if="chosenKind==='ex-agent-api'" :id="serviceNoteId" class="muted agent-picker-hint">{{t('workbenchExAgentBindingNote')}}</small>
    <small v-if="chosenKind&&!group.length" class="muted agent-picker-hint">{{t('workspaceAgentSetupHint')}}</small>
  </div>
</template>
<style scoped>
.agent-picker{display:flex;align-items:flex-end;gap:8px 10px;flex-wrap:wrap;min-width:0}
.agent-picker-field{display:flex;flex-direction:column;gap:4px;min-width:0;flex:0 1 190px}
.agent-picker-field>span,.agent-picker-binding>span{font-size:12px;color:var(--muted);font-weight:600}
.agent-picker-model{flex:1 1 210px;max-width:360px}
.agent-picker-select{width:100%;max-width:100%;min-height:38px;font-size:13px;padding:8px 10px;text-overflow:ellipsis;background:var(--panel);border-radius:9px}
.agent-picker-actions{display:flex;flex-wrap:wrap;gap:5px;align-items:center;min-height:36px}
.agent-picker-action{display:inline-flex;align-items:center;justify-content:center;gap:5px;font-size:12px;white-space:nowrap;min-height:32px;padding:6px 7px;color:var(--muted);border:1px solid transparent;background:transparent}
.agent-picker-action:hover{color:var(--ink);border-color:var(--line)}
.agent-picker-binding{display:flex;flex-direction:column;gap:4px;flex:1 1 200px;min-width:0}
.agent-picker-binding>b{display:flex;align-items:center;gap:7px;font-size:12px;font-weight:500;min-height:36px;padding:7px 10px;background:var(--hover);border:1px solid var(--line);border-radius:9px;overflow-wrap:anywhere}
.agent-picker-binding svg{color:var(--accent);flex:none}
.agent-picker-hint{flex-basis:100%;font-size:12px;line-height:1.6}
@media(max-width:560px){.agent-picker-field{flex:1 1 120px}.agent-picker-model{flex:1.3 1 150px;max-width:none}.agent-picker-actions{gap:2px;min-height:30px}.agent-picker-action{min-height:30px}.agent-picker-binding{flex-basis:150px}}
</style>
