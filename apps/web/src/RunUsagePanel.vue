<script setup lang="ts">
import { onMounted,onUnmounted,ref,watch } from 'vue'
import { get,terminal } from './api'
import { usePreferences } from './preferences'
import type { RunUsage } from './workbench'
const props=defineProps<{runId:string;state:string}>()
const emit=defineEmits<{source:[runId:string];loaded:[value:RunUsage]}>()
const {t,effective}=usePreferences()
const usage=ref<RunUsage>(),error=ref(''),loading=ref(false)
let epoch=0,disposed=false,queued=false
const lifetime=new AbortController()
let timer:ReturnType<typeof setInterval>|undefined
function number(value:number|null|undefined,reported=true) {
  return value==null || !reported ? t('chatUsageUnknown') : new Intl.NumberFormat(effective.value==='zh'?'zh-CN':'en-US').format(value)
}
function duration(value:number|null|undefined){return value==null?t('chatUsageUnknown'):new Intl.NumberFormat(effective.value==='zh'?'zh-CN':'en-US',{maximumFractionDigits:2}).format(value/1000)+' '+t('chatSeconds')}
async function load(){
  if(loading.value){queued=true;return}
  const version=++epoch,id=props.runId
  loading.value=true;error.value=''
  try{
    const result=await get<RunUsage>('/workbench/runs/'+encodeURIComponent(id)+'/usage',lifetime.signal)
    if(!disposed&&version===epoch&&id===props.runId){usage.value=result;emit('loaded',result)}
  }catch(reason){if(!disposed&&version===epoch)error.value=reason instanceof Error?reason.message:String(reason)}
  finally{if(!disposed&&version===epoch){loading.value=false;if(queued){queued=false;void load()}}}
}
watch(()=>props.state,()=>void load())
onMounted(()=>{void load();timer=setInterval(()=>{if(!terminal(props.state))void load()},3000)})
onUnmounted(()=>{disposed=true;++epoch;lifetime.abort();if(timer)clearInterval(timer)})
</script>
<template>
  <section class="detail-section chat-usage" :aria-label="t('chatUsage')" :aria-busy="loading">
    <div class="section-title"><h3>{{t('chatUsage')}}</h3><button :disabled="loading" @click="load">{{t('chatUsageRefresh')}}</button></div>
    <p v-if="error" class="usage-error" role="alert">{{error}}</p>
    <p v-if="loading&&!usage" class="usage-loading" role="status">{{t('busy')}}</p>
    <template v-if="usage">
      <div class="section-title usage-model"><span>{{usage.model || usage.runtimeId}}</span><span :class="['pill',usage.usageCoverage==='complete'?'success':'neutral']">{{t(usage.usageCoverage==='complete'?'chatUsageReported':usage.usageCoverage==='partial'?'chatUsagePartial':'chatUsageUnknown')}}</span></div>
      <dl class="chat-usage-grid">
        <div><dt>{{t('chatInputTokens')}}</dt><dd>{{number(usage.promptTokens,usage.usageCoverage!=='unknown')}}</dd></div>
        <div><dt>{{t('chatOutputTokens')}}</dt><dd>{{number(usage.completionTokens,usage.usageCoverage!=='unknown')}}</dd></div>
        <div><dt>{{t('chatTotalTokens')}}</dt><dd>{{number(usage.totalTokens,usage.usageCoverage!=='unknown')}}</dd></div>
        <div><dt>{{t('chatCalls')}}</dt><dd>{{number(usage.modelCalls)}}</dd></div>
        <div><dt>{{t('chatElapsed')}}</dt><dd>{{duration(usage.elapsedMillis)}}</dd></div>
        <div><dt>{{t('chatAverageLatency')}}</dt><dd>{{duration(usage.averageModelLatencyMillis)}}</dd></div>
        <div class="usage-cost"><dt>{{t('chatEstimatedCost')}}</dt><dd>{{usage.estimatedCost===null?t(usage.estimateCoverage==='unpriced'?'chatUnpriced':'chatUsageUnknown'):(usage.currency||'')+' '+usage.estimatedCost}}</dd></div>
      </dl>
      <p v-if="usage.estimateCoverage==='partial'" class="muted">{{t('chatEstimatePartial')}}</p>
      <p class="muted">{{t('chatUsageNote')}}</p>
      <button v-if="usage.sourceRunId" @click="emit('source',usage.sourceRunId)">{{t('chatSourceRun')}}</button>
    </template>
  </section>
</template>
<style scoped>
.chat-usage .usage-model{align-items:flex-start;gap:10px;flex-wrap:wrap;font-size:12px;margin:12px 0}
.usage-model>span:first-child{min-width:0;overflow-wrap:anywhere;font-weight:600}
.usage-model .pill{flex-shrink:0}
.chat-usage .chat-usage-grid{gap:8px;margin:12px 0}
.chat-usage .chat-usage-grid>div{border-radius:9px;min-width:0}
.chat-usage .chat-usage-grid dd{font-variant-numeric:tabular-nums;overflow-wrap:anywhere;font-size:17px;letter-spacing:-.3px}
.chat-usage .chat-usage-grid .usage-cost{grid-column:1/-1;display:flex;align-items:center;justify-content:space-between;gap:12px;border:1px solid var(--line);background:var(--input)}
.chat-usage .usage-cost dd{margin:0;font-size:15px}
.usage-error{color:var(--danger);font-size:12px;overflow-wrap:anywhere}
.usage-loading{color:var(--muted);font-size:12px;padding:18px 0}
</style>
