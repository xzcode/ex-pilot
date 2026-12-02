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
  <section class="detail-section chat-usage" :aria-label="t('chatUsage')">
    <div class="section-title"><h3>{{t('chatUsage')}}</h3><button :disabled="loading" @click="load">{{t('chatUsageRefresh')}}</button></div>
    <p v-if="error" role="alert">{{error}}</p>
    <template v-if="usage">
      <div class="section-title"><span>{{usage.model || usage.runtimeId}}</span><span :class="['pill',usage.usageCoverage==='complete'?'success':'neutral']">{{t(usage.usageCoverage==='complete'?'chatUsageReported':usage.usageCoverage==='partial'?'chatUsagePartial':'chatUsageUnknown')}}</span></div>
      <dl class="chat-usage-grid">
        <div><dt>{{t('chatInputTokens')}}</dt><dd>{{number(usage.promptTokens,usage.usageCoverage!=='unknown')}}</dd></div>
        <div><dt>{{t('chatOutputTokens')}}</dt><dd>{{number(usage.completionTokens,usage.usageCoverage!=='unknown')}}</dd></div>
        <div><dt>{{t('chatTotalTokens')}}</dt><dd>{{number(usage.totalTokens,usage.usageCoverage!=='unknown')}}</dd></div>
        <div><dt>{{t('chatCalls')}}</dt><dd>{{number(usage.modelCalls)}}</dd></div>
        <div><dt>{{t('chatElapsed')}}</dt><dd>{{duration(usage.elapsedMillis)}}</dd></div>
        <div><dt>{{t('chatAverageLatency')}}</dt><dd>{{duration(usage.averageModelLatencyMillis)}}</dd></div>
        <div><dt>{{t('chatEstimatedCost')}}</dt><dd>{{usage.estimatedCost===null?t(usage.estimateCoverage==='unpriced'?'chatUnpriced':'chatUsageUnknown'):(usage.currency||'')+' '+usage.estimatedCost}}</dd></div>
      </dl>
      <p v-if="usage.estimateCoverage==='partial'" class="muted">{{t('chatEstimatePartial')}}</p>
      <p class="muted">{{t('chatUsageNote')}}</p>
      <button v-if="usage.sourceRunId" @click="emit('source',usage.sourceRunId)">{{t('chatSourceRun')}}</button>
    </template>
  </section>
</template>
