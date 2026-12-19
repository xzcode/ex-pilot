<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import type { ExecutionEvent } from './api'
import { usePreferences, formatDate } from './preferences'
import { chatMessages } from './chatMessages'
import SafeMarkdown from './SafeMarkdown'
import RunImageHistory from './RunImageHistory.vue'
import './chat.css'

const props = withDefaults(defineProps<{
  events: ExecutionEvent[]
  prompt: string
  runId?: string
  sessionId?: string
  state: string
  windowed?: boolean
  cancellationRequested?: boolean
}>(), {cancellationRequested:undefined})
const { t, effective } = usePreferences()
const copy = computed(() => chatMessages[effective.value])
type TextEntry = {kind:'text'; id:string; text:string; timestamp:string}
type ToolEntry = {kind:'tool'; id:string; tool:string; status:string; detail:string; output:string; exitCode:unknown; truncated:boolean; timestamp:string}
type Entry = TextEntry | ToolEntry

const entries = computed(() => {
  const result: Entry[] = [], tools = new Map<string, ToolEntry>()
  let lastText: TextEntry | undefined
  for (const event of props.events) {
    if (event.type === 'TEXT_DELTA') {
      if (!lastText) {
        lastText = {kind:'text', id:event.eventId, text:'', timestamp:event.timestamp}
        result.push(lastText)
      }
      lastText.text += String(event.payload.text ?? '')
    } else if (event.type === 'TOOL_UPDATED') {
      lastText = undefined
      const id = event.runId + ':' + String(event.payload.itemId ?? event.eventId)
      let tool = tools.get(id)
      if (!tool) {
        tool = {kind:'tool', id, tool:'', status:'', detail:'', output:'', exitCode:null, truncated:false, timestamp:event.timestamp}
        tools.set(id, tool)
        result.push(tool)
      }
      Object.assign(tool, {
        tool:String(event.payload.tool ?? ''), status:String(event.payload.status ?? ''),
        detail:String(event.payload.detail ?? ''), output:String(event.payload.output ?? ''),
        exitCode:event.payload.exitCode, truncated:event.payload.truncated === true, timestamp:event.timestamp
      })
    } else if (event.type === 'MODEL_USAGE' || event.type === 'APPROVAL_REQUESTED') {
      lastText = undefined
    }
  }
  return result
})

const stopped = computed(() => ['SUCCEEDED','FAILED','CANCELED','PAUSED'].includes(props.state))
const cancellationPending = computed(() => !stopped.value && (
  props.cancellationRequested ?? props.events.some(event => event.type === 'CANCELLATION_REQUESTED')
))
const hasText = computed(() => entries.value.some(entry => entry.kind === 'text' && entry.text.trim()))
const status = computed(() => {
  const labels = copy.value
  if (cancellationPending.value) return {tone:'attention', label:labels.stopping, note:labels.stoppingNote, moving:false}
  switch (props.state) {
    case 'QUEUED': return {tone:'neutral', label:labels.queued, note:labels.queuedNote, moving:false}
    case 'RUNNING': return {tone:'working', label:labels.running, note:entries.value.length ? labels.runningNote : labels.waitingNote, moving:true}
    case 'WAITING_APPROVAL': return {tone:'attention', label:labels.approval, note:labels.approvalNote, moving:false}
    case 'PAUSED': return {tone:'attention', label:labels.paused, note:labels.pausedNote, moving:false}
    case 'SUCCEEDED': return {tone:'complete', label:labels.completed, note:hasText.value ? '' : labels.emptyResponse, moving:false}
    case 'FAILED': return {tone:'failed', label:labels.failed, note:labels.failedNote, moving:false}
    case 'CANCELED': return {tone:'neutral', label:labels.canceled, note:hasText.value ? '' : labels.emptyResponse, moving:false}
    case 'RECOVERING': return {tone:'attention', label:labels.recovering, note:labels.recoveringNote, moving:false}
    default: return {tone:'neutral', label:props.state, note:'', moving:false}
  }
})

function toolTone(value:string) {
  const state = value.toLowerCase()
  if (['failed','error','errored'].includes(state)) return 'failed'
  if (['refused','denied','blocked','interrupted'].includes(state)) return 'attention'
  if (['completed','succeeded','compacted'].includes(state)) return 'complete'
  if (['started','running','in_progress','inprogress'].includes(state)) return 'working'
  return 'neutral'
}
function toolLabel(value:string) {
  const labels = copy.value
  const known:Record<string,string> = {
    started:labels.toolStarted, running:labels.toolRunning, in_progress:labels.toolRunning, inprogress:labels.toolRunning,
    completed:labels.toolCompleted, succeeded:labels.toolCompleted, failed:labels.toolFailed, error:labels.toolFailed,
    errored:labels.toolFailed, blocked:labels.toolBlocked, refused:labels.toolRefused, denied:labels.toolDenied,
    canceled:labels.toolCanceled, cancelled:labels.toolCanceled, interrupted:labels.toolInterrupted,
    compacted:labels.toolCompacted, unknown:labels.toolUnknown
  }
  return known[value.toLowerCase()] ?? (value || labels.toolUnknown)
}
const copied = ref<{id:string; ok:boolean}>()
let copyEpoch = 0
watch([() => props.runId, () => props.events[0]?.runId, () => props.prompt], () => { ++copyEpoch; copied.value = undefined })
onUnmounted(() => { ++copyEpoch })
async function copyMessage(id:string, value:string) {
  const epoch = ++copyEpoch
  copied.value = undefined
  try {
    await navigator.clipboard.writeText(value)
    if (epoch === copyEpoch) copied.value = {id, ok:true}
  } catch {
    if (epoch === copyEpoch) copied.value = {id, ok:false}
  }
}
</script>

<template>
  <section class="detail-section chat-transcript chat-workspace" :aria-label="t('chatTitle')" :data-run-state="state">
    <header class="chat-transcript-header">
      <h3>{{t('chatTitle')}}</h3>
      <span class="chat-run-status" :data-tone="status.tone">
        <span class="chat-state-dot" aria-hidden="true"></span>{{status.label}}
      </span>
    </header>
    <p v-if="windowed" class="chat-window-notice">
      <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true"><circle cx="10" cy="10" r="7"/><path d="M10 9v5m0-8v.5"/></svg>
      {{t('chatWindow')}}
    </p>

    <div class="chat-timeline">
      <article class="chat-message chat-user">
        <header class="chat-message-header">
          <span class="chat-speaker">{{t('chatYou')}}</span>
          <button type="button" class="chat-copy-message" :class="{'is-copied':copied?.id==='prompt'&&copied.ok}" :aria-label="copy.copyMessage" :title="copy.copyMessage" @click="copyMessage('prompt', prompt)">
            <svg v-if="copied?.id==='prompt'&&copied.ok" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="m4 10 4 4 8-8"/></svg><svg v-else viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true"><rect x="7" y="7" width="9" height="10" rx="2"/><path d="M12 7V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v6a2 2 0 0 0 2 2h2"/></svg>
          </button>
        </header>
        <div class="chat-user-text">{{prompt}}</div>
        <RunImageHistory v-if="runId&&sessionId" :key="runId" :run-id="runId" :session-id="sessionId"/>
        <p v-if="copied?.id==='prompt'" class="chat-copy-feedback" role="status">{{copied.ok?t('chatCopied'):t('chatCopyFailed')}}</p>
      </article>

      <template v-for="entry in entries" :key="entry.id">
        <article v-if="entry.kind==='text'" class="chat-message chat-assistant">
          <header class="chat-message-header">
            <span class="chat-avatar" aria-hidden="true">EX</span>
            <span class="chat-speaker">{{t('chatAssistant')}}</span>
            <time :datetime="entry.timestamp">{{formatDate(entry.timestamp)}}</time>
            <button type="button" class="chat-copy-message" :class="{'is-copied':copied?.id===entry.id&&copied.ok}" :aria-label="copy.copyMessage" :title="copy.copyMessage" @click="copyMessage(entry.id, entry.text)">
              <svg v-if="copied?.id===entry.id&&copied.ok" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.7" aria-hidden="true"><path d="m4 10 4 4 8-8"/></svg><svg v-else viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true"><rect x="7" y="7" width="9" height="10" rx="2"/><path d="M12 7V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v6a2 2 0 0 0 2 2h2"/></svg>
            </button>
          </header>
          <div class="chat-message-body">
            <SafeMarkdown :source="entry.text" />
            <p v-if="copied?.id===entry.id" class="chat-copy-feedback" role="status">{{copied.ok?t('chatCopied'):t('chatCopyFailed')}}</p>
          </div>
        </article>

        <details v-else class="chat-tool" :data-status="entry.status" :data-tone="toolTone(entry.status)" :open="['failed','attention'].includes(toolTone(entry.status))">
          <summary>
            <span class="chat-tool-symbol" aria-hidden="true">
              <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.4"><rect x="2.5" y="3.5" width="15" height="13" rx="3"/><path d="m6 7 3 3-3 3m5 0h3"/></svg>
            </span>
            <b :title="entry.tool || copy.tool">{{entry.tool || copy.tool}}</b>
            <span class="chat-tool-state" :title="entry.status">{{toolLabel(entry.status)}}</span>
            <svg class="chat-tool-chevron" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.5" aria-hidden="true"><path d="m7 4 6 6-6 6"/></svg>
          </summary>
          <div class="chat-tool-body">
            <div class="chat-tool-metadata"><span>{{copy.toolRecordedState}} · <code>{{entry.status || copy.toolUnknown}}</code></span><time :datetime="entry.timestamp">{{formatDate(entry.timestamp)}}</time></div>
            <p v-if="stopped && toolTone(entry.status)==='working'" class="chat-tool-state-note">{{copy.toolStateNote}}</p>
            <template v-if="entry.detail"><h4>{{copy.toolDetails}}</h4><pre tabindex="0">{{entry.detail}}</pre></template>
            <template v-if="entry.output"><div class="chat-tool-output-heading"><h4>{{t('chatOutput')}}</h4><button type="button" :aria-label="copy.copyOutput" @click="copyMessage('output:'+entry.id,entry.output)">{{copied?.id==='output:'+entry.id&&copied.ok?t('chatCopied'):copy.copyOutput}}</button></div><pre tabindex="0" :aria-label="t('chatOutput')">{{entry.output}}</pre><p v-if="copied?.id==='output:'+entry.id" class="chat-copy-feedback" role="status">{{copied.ok?t('chatCopied'):t('chatCopyFailed')}}</p></template>
            <p v-if="entry.exitCode!==null && entry.exitCode!==undefined" class="chat-tool-exit">{{t('chatExit')}}: <code>{{entry.exitCode}}</code></p>
            <p v-if="entry.truncated" class="chat-tool-truncated">{{t('chatTruncated')}}</p>
          </div>
        </details>
      </template>

      <div class="chat-response-state" :data-tone="status.tone" :class="{'is-working':status.moving}" aria-live="polite" aria-atomic="true">
        <span class="chat-response-symbol" aria-hidden="true">
          <svg v-if="status.tone==='complete'" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.6"><path d="m4 10 4 4 8-8"/></svg>
          <svg v-else-if="status.tone==='failed'" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.6"><path d="m6 6 8 8M14 6l-8 8"/></svg>
          <svg v-else-if="state==='PAUSED'||state==='WAITING_APPROVAL'" viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.6"><path d="M7 5v10m6-10v10"/></svg>
          <svg v-else viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.6"><circle cx="10" cy="10" r="6.5"/><path d="M10 6v4l3 2"/></svg>
        </span>
        <div><b>{{status.label}}</b><p v-if="status.note">{{status.note}}</p></div>
      </div>
      <div class="chat-end-anchor" aria-hidden="true"></div>
    </div>
  </section>
</template>
