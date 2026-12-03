<script setup lang="ts">
import { computed,onMounted,onUnmounted,ref,watch } from 'vue'
import { ApiError,artifactText,get,type Artifact } from './api'
import { usePreferences } from './preferences'
import { validContextReview,type ContextBudget,type ContextReceipt,type CorrectionState,type TaskPlan } from './harness'
import './harness.css'

const props=defineProps<{runId:string;artifacts:Artifact[];native:boolean}>()
const emit=defineEmits<{context:[value:ContextReceipt]}>()
const {t,effective}=usePreferences()
const receipt=ref<ContextReceipt>(),budget=ref<ContextBudget>(),plan=ref<TaskPlan>(),correction=ref<CorrectionState>()
const error=ref(''),contextError=ref(''),loading=ref(false),contextLoading=ref(false)
let disposed=false,evidenceEpoch=0,contextEpoch=0
const lifetime=new AbortController()
const names=['native-context-budget.json','native-task-plan.json','native-correction.json'] as const
const latest=computed(()=>names.map(name=>props.artifacts.filter(item=>item.name===name&&item.provenance==='native-harness').at(-1)))
const evidenceIdentity=computed(()=>latest.value.map(item=>item?.id??'').join(':'))
const visible=computed(()=>props.native||!!receipt.value||!!contextError.value)
function number(value:number){return new Intl.NumberFormat(effective.value==='zh'?'zh-CN':'en-US').format(value)}
function finite(value:unknown){return typeof value==='number'&&Number.isSafeInteger(value)&&value>=0}
function object(value:unknown):value is Record<string,unknown>{return !!value&&typeof value==='object'&&!Array.isArray(value)}
function isBudget(value:unknown):value is ContextBudget {
  const fields=['requestBytesBeforeCompaction','requestBytes','maxContextBytes','maxRequestBytes','compactions','compactedTurns','compactedTools','omittedSummaries','modelTurns','totalTokens','maxReportedTokens','completionTokenBudget','retainedMessages']
  return object(value)&&value.version===1&&fields.every(field=>finite(value[field]))
}
function isPlan(value:unknown):value is TaskPlan {
  return object(value)&&value.version===1&&finite(value.revision)&&value.modelReported===true
    &&Array.isArray(value.steps)&&value.steps.length<=64
    &&value.steps.every(item=>object(item)&&typeof item.id==='string'&&typeof item.title==='string'
      &&['PENDING','IN_PROGRESS','COMPLETED','BLOCKED'].includes(String(item.status)))
}
function isCorrection(value:unknown):value is CorrectionState {
  return object(value)&&value.version===1&&['attempts','maxAttempts','remaining'].every(field=>finite(value[field]))
    &&['NONE','PREFLIGHT_REJECTED','TOOL_FAILURE','DENIED','REPEATED_FAILURE','DENIED_REPLAY','EXHAUSTED'].includes(String(value.lastKind))
    &&(value.lastToolId===null||typeof value.lastToolId==='string')&&(value.lastToolName===null||typeof value.lastToolName==='string')
    &&typeof value.stopped==='boolean'&&typeof value.reason==='string'
}
async function readEvidence(item:Artifact|undefined):Promise<unknown> {
  if(!item)return
  if(item.runId!==props.runId||item.truncated)throw new Error(t('harnessArtifactInvalid'))
  const text=await artifactText(props.runId,item.id,lifetime.signal)
  if(text.length>500000)throw new Error(t('harnessArtifactInvalid'))
  try{return JSON.parse(text)}catch{throw new Error(t('harnessArtifactInvalid'))}
}
async function loadEvidence(){
  const epoch=++evidenceEpoch,id=props.runId,items=[...latest.value]
  loading.value=true;error.value=''
  try {
    const [b,p,c]=await Promise.all(items.map(readEvidence))
    if(disposed||epoch!==evidenceEpoch||id!==props.runId)return
    if((b!==undefined&&!isBudget(b))||(p!==undefined&&!isPlan(p))||(c!==undefined&&!isCorrection(c)))throw new Error(t('harnessArtifactInvalid'))
    budget.value=b as ContextBudget|undefined;plan.value=p as TaskPlan|undefined;correction.value=c as CorrectionState|undefined
  }catch(reason){
    if(!disposed&&epoch===evidenceEpoch){budget.value=undefined;plan.value=undefined;correction.value=undefined;error.value=reason instanceof Error?reason.message:String(reason)}
  }finally{if(!disposed&&epoch===evidenceEpoch)loading.value=false}
}
async function loadContext(){
  const epoch=++contextEpoch,id=props.runId
  contextLoading.value=true;contextError.value=''
  try {
    const value=await get<ContextReceipt>('/harness/runs/'+encodeURIComponent(id)+'/context',lifetime.signal)
    if(disposed||epoch!==contextEpoch||id!==props.runId)return
    if(!validContextReview(value)||value.runId!==id)throw new Error(t('harnessInvalidResponse'))
    receipt.value=value;emit('context',value)
  }catch(reason){
    if(!disposed&&epoch===contextEpoch){
      receipt.value=undefined
      if(!(reason instanceof ApiError&&reason.status===404))contextError.value=reason instanceof Error?reason.message:String(reason)
    }
  }finally{if(!disposed&&epoch===contextEpoch)contextLoading.value=false}
}
function refresh(){void loadContext();void loadEvidence()}
function planLabel(status:TaskPlan['steps'][number]['status']){
  return t(status==='IN_PROGRESS'?'harnessPlanActive':status==='COMPLETED'?'harnessPlanDone':status==='BLOCKED'?'harnessPlanBlocked':'harnessPlanPending')
}
const correctionLabel=computed(()=>{
  switch(correction.value?.lastKind){
    case 'PREFLIGHT_REJECTED':return t('harnessCorrectionPreflight')
    case 'TOOL_FAILURE':return t('harnessCorrectionToolFailure')
    case 'DENIED':return t('harnessCorrectionDenied')
    case 'REPEATED_FAILURE':return t('harnessCorrectionRepeated')
    case 'DENIED_REPLAY':return t('harnessCorrectionDeniedReplay')
    case 'EXHAUSTED':return t('harnessCorrectionExhausted')
    default:return t('harnessCorrectionNone')
  }
})
watch(evidenceIdentity,()=>void loadEvidence())
onMounted(refresh)
onUnmounted(()=>{disposed=true;++evidenceEpoch;++contextEpoch;lifetime.abort();receipt.value=undefined;budget.value=undefined;plan.value=undefined;correction.value=undefined})
</script>
<template>
  <section v-if="visible" class="detail-section harness-run" :aria-label="t('harnessRun')">
    <div class="section-title"><h3>{{t('harnessRun')}}</h3><button :disabled="loading||contextLoading" @click="refresh">{{t('harnessRefresh')}}</button></div>
    <p v-if="error||contextError" role="alert">{{error||contextError}}</p>
    <section v-if="receipt" class="harness-frozen" :aria-label="t('harnessFrozen')">
      <h4>{{t('harnessFrozen')}}</h4><p class="muted">{{t('harnessFrozenNote')}}</p>
      <p v-if="!receipt.memories.length" class="muted">{{t('harnessNoSelected')}}</p>
      <details v-for="memory in receipt.memories" :key="memory.id"><summary>{{memory.title}} · {{t('harnessRevision')}} {{memory.revision}}</summary><pre class="harness-context-copy">{{memory.content}}</pre></details>
      <p class="muted">{{receipt.characterCount}} {{t('harnessChars')}} · {{receipt.utf8Bytes}} {{t('harnessBytes')}}</p>
      <details><summary>{{t('harnessHash')}}</summary><code class="harness-hash">{{receipt.contextSha256}}</code></details>
    </section>
    <template v-if="native">
      <section class="harness-plan-section" :aria-label="t('harnessPlan')">
        <div class="section-title"><h4>{{t('harnessPlan')}}</h4><span v-if="plan" class="pill neutral">{{t('harnessPlanRevision')}} {{plan.revision}}</span></div>
        <p class="muted">{{t('harnessPlanNote')}}</p>
        <ol v-if="plan?.steps.length" class="harness-plan"><li v-for="(step,index) in plan.steps" :key="step.id" :data-status="step.status"><span class="harness-plan-mark" aria-hidden="true">{{step.status==='COMPLETED'?'✓':step.status==='BLOCKED'?'!':index+1}}</span><div><p>{{step.title}}</p><span :class="['pill',step.status==='IN_PROGRESS'?'success':'neutral']">{{planLabel(step.status)}}</span></div></li></ol>
        <p v-else class="muted">{{t('harnessNoPlan')}}</p>
      </section>
      <section class="harness-budget" :aria-label="t('harnessBudget')">
        <h4>{{t('harnessBudget')}}</h4>
        <template v-if="budget">
          <p class="muted">{{t('harnessBudgetSnapshot')}}</p>
          <progress class="harness-budget-progress" :value="budget.requestBytes" :max="Math.max(1,budget.maxContextBytes)" :aria-label="t('harnessRequestBytes')"></progress>
          <dl class="harness-metrics">
            <div><dt>{{t('harnessRequestBytes')}}</dt><dd>{{number(budget.requestBytes)}}</dd></div><div><dt>{{t('harnessContextLimit')}}</dt><dd>{{number(budget.maxContextBytes)}}</dd></div>
            <div><dt>{{t('harnessCompactions')}}</dt><dd>{{number(budget.compactions)}}</dd></div><div><dt>{{t('harnessModelTurns')}}</dt><dd>{{number(budget.modelTurns)}}</dd></div>
          </dl>
          <details><summary>{{t('harnessEvidence')}}</summary><dl class="harness-metrics">
            <div><dt>{{t('harnessBeforeCompaction')}}</dt><dd>{{number(budget.requestBytesBeforeCompaction)}}</dd></div><div><dt>{{t('harnessRequestLimit')}}</dt><dd>{{number(budget.maxRequestBytes)}}</dd></div>
            <div><dt>{{t('harnessCompactedTurns')}}</dt><dd>{{number(budget.compactedTurns)}}</dd></div><div><dt>{{t('harnessCompactedTools')}}</dt><dd>{{number(budget.compactedTools)}}</dd></div>
            <div><dt>{{t('harnessOmittedSummaries')}}</dt><dd>{{number(budget.omittedSummaries)}}</dd></div><div><dt>{{t('harnessRetainedMessages')}}</dt><dd>{{number(budget.retainedMessages)}}</dd></div>
            <div><dt>{{t('harnessReportedTokens')}}</dt><dd>{{number(budget.totalTokens)}}</dd></div><div><dt>{{t('harnessTokenLimit')}}</dt><dd>{{number(budget.maxReportedTokens)}}</dd></div>
            <div><dt>{{t('harnessCompletionBudget')}}</dt><dd>{{number(budget.completionTokenBudget)}}</dd></div>
          </dl></details><p class="muted">{{t('harnessBudgetNote')}}</p>
        </template>
        <p v-else class="muted">{{t('harnessNoBudget')}}</p>
      </section>
      <section class="harness-correction" :aria-label="t('harnessCorrection')">
        <div class="section-title"><h4>{{t('harnessCorrection')}}</h4><span v-if="correction?.stopped" class="pill neutral">{{t('harnessCorrectionStopped')}}</span></div>
        <template v-if="correction">
          <dl class="harness-metrics"><div><dt>{{t('harnessCorrectionAttempts')}}</dt><dd>{{correction.attempts}} / {{correction.maxAttempts}}</dd></div><div><dt>{{t('harnessCorrectionRemaining')}}</dt><dd>{{correction.remaining}}</dd></div></dl>
          <p>{{t('harnessCorrectionReason')}}: {{correctionLabel}}</p><p v-if="correction.lastToolName">{{t('harnessCorrectionTool')}}: <code>{{correction.lastToolName}}</code></p><p v-if="correction.reason" class="muted">{{correction.reason}}</p>
        </template>
        <p v-else class="muted">{{t('harnessNoCorrection')}}</p>
        <p class="muted">{{t('harnessCorrectionNote')}}</p>
      </section>
    </template>
  </section>
</template>
