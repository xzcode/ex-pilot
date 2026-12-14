<script setup lang="ts">
import {ref,watch,onBeforeUnmount} from 'vue'
import {get,type SessionAttachment} from './api'
import {validImageSelection} from './imageInputs'
import {usePreferences} from './preferences'
import ImageInputCards from './ImageInputCards.vue'
const props=defineProps<{runId:string;sessionId:string}>()
const {t}=usePreferences()
const items=ref<SessionAttachment[]>([]),error=ref(false),loading=ref(false)
let epoch=0,controller:AbortController|undefined
async function load(){
  controller?.abort();controller=new AbortController()
  const signal=controller.signal,current=++epoch
  const run=props.runId,session=props.sessionId
  items.value=[];error.value=false;loading.value=true
  try{
    const result=await get<SessionAttachment[]>('/runs/'+encodeURIComponent(run)+'/attachments',signal)
    if(current!==epoch||signal.aborted)return
    if(!validImageSelection(result,session))throw new Error('Invalid run image receipt')
    items.value=result
  }catch{if(current===epoch&&!signal.aborted)error.value=true}
  finally{if(current===epoch&&!signal.aborted)loading.value=false}
}
watch(()=>[props.runId,props.sessionId],()=>{void load()},{immediate:true})
onBeforeUnmount(()=>{++epoch;controller?.abort()})
</script>
<template>
  <ImageInputCards v-if="items.length" :items="items"/>
  <div v-else-if="error" class="image-history-error" role="status"><small>{{t('imagesHistoryError')}}</small> <button type="button" class="quiet" :disabled="loading" @click="load">{{t('attachmentsRefresh')}}</button></div>
</template>
<style scoped>.image-history-error{margin-top:6px;color:var(--muted);font-size:11px}</style>
