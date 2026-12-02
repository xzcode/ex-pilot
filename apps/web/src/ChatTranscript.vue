<script setup lang="ts">
import { computed } from 'vue'
import type { ExecutionEvent } from './api'
import { usePreferences, formatDate } from './preferences'
import SafeMarkdown from './SafeMarkdown'
const props=defineProps<{events:ExecutionEvent[];prompt:string;state:string;windowed?:boolean}>()
const {t}=usePreferences()
type Entry={kind:'text';id:string;text:string}|{kind:'tool';id:string;tool:string;status:string;detail:string;output:string;exitCode:unknown;truncated:boolean;timestamp:string}
const entries=computed(()=>{
  const result:Entry[]=[], tools=new Map<string,Extract<Entry,{kind:'tool'}>>()
  let lastText:Extract<Entry,{kind:'text'}>|undefined
  for(const event of props.events) {
    if(event.type==='TEXT_DELTA') {
      if(!lastText){lastText={kind:'text',id:event.eventId,text:''};result.push(lastText)}
      lastText.text+=String(event.payload.text ?? '')
    } else if(event.type==='TOOL_UPDATED') {
      lastText=undefined
      const id=String(event.payload.itemId ?? event.eventId)
      let tool=tools.get(id)
      if(!tool){tool={kind:'tool',id,tool:'',status:'',detail:'',output:'',exitCode:null,truncated:false,timestamp:event.timestamp};tools.set(id,tool);result.push(tool)}
      Object.assign(tool,{tool:String(event.payload.tool ?? ''),status:String(event.payload.status ?? ''),detail:String(event.payload.detail ?? ''),output:String(event.payload.output ?? ''),exitCode:event.payload.exitCode,truncated:event.payload.truncated===true,timestamp:event.timestamp})
    } else if(event.type==='MODEL_USAGE' || event.type==='APPROVAL_REQUESTED') lastText=undefined
  }
  return result
})
const active=computed(()=>['QUEUED','RUNNING','WAITING_APPROVAL'].includes(props.state))
</script>
<template>
  <section class="detail-section chat-transcript" :aria-label="t('chatTitle')">
    <div class="section-title"><h3>{{t('chatTitle')}}</h3><span v-if="active" class="pill success">{{t('chatLive')}}</span></div>
    <p v-if="windowed" class="muted">{{t('chatWindow')}}</p>
    <article class="chat-message chat-user"><div class="chat-speaker">{{t('chatYou')}}</div><div class="chat-user-text">{{prompt}}</div></article>
    <template v-for="entry in entries" :key="entry.id">
      <article v-if="entry.kind==='text'" class="chat-message chat-assistant"><div class="chat-speaker">{{t('chatAssistant')}}</div><SafeMarkdown :source="entry.text" /></article>
      <details v-else class="chat-tool" :data-status="entry.status" :open="/failed|error/i.test(entry.status)">
        <summary><span class="chat-tool-symbol" aria-hidden="true">⌘</span><b>{{entry.tool}}</b><span class="pill neutral">{{entry.status}}</span><time>{{formatDate(entry.timestamp)}}</time></summary>
        <pre v-if="entry.detail">{{entry.detail}}</pre>
        <template v-if="entry.output"><h4>{{t('chatOutput')}}</h4><pre>{{entry.output}}</pre></template>
        <p v-if="entry.exitCode!==null && entry.exitCode!==undefined" class="muted">{{t('chatExit')}}: {{entry.exitCode}}</p>
        <p v-if="entry.truncated" class="muted">{{t('chatTruncated')}}</p>
      </details>
    </template>
    <p v-if="!entries.length && active" class="muted chat-waiting" role="status">{{t('chatWaiting')}}</p>
  </section>
</template>
