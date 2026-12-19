<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref } from 'vue'
import { EVENT_TYPES, terminal } from './api'
import type { Artifact, Approval, ExecutionEvent, ManagedRun, Session } from './api'
import { remoteClient, RemoteApiError, type RemoteProject, type RemoteSession } from './remoteAccess'
import { usePreferences, formatDate as date, type MessageKey } from './preferences'
import brandIcon from '../../../assets/ex-brand/icon.png'
import PreferenceControls from './PreferenceControls.vue'
import WorkspaceIcon from './WorkspaceIcon.vue'

const props = defineProps<{initial:RemoteSession}>()
const emit = defineEmits<{consumed:[]}>()
const {t} = usePreferences()
const auth = ref<RemoteSession>(props.initial), verified = ref(props.initial.authenticated)
const pairingCode = ref(''), busy = ref(false), signingOut = ref(false), loading = ref(false), error = ref(''), notice = ref<MessageKey>()
const revealCode = ref(false), detailLoading = ref(false)
const navigationElement = ref<HTMLElement>(), detailsElement = ref<HTMLElement>()
const projects = ref<RemoteProject[]>([]), sessions = ref<Session[]>([]), runs = ref<ManagedRun[]>([])
const project = ref<RemoteProject>(), session = ref<Session>(), run = ref<ManagedRun>()
const projectOffset = ref(0), sessionOffset = ref(0), runOffset = ref(0)
const approvals = ref<Approval[]>([]), artifacts = ref<Artifact[]>([]), artifact = ref<Artifact>(), content = ref('')
const events = ref<ExecutionEvent[]>([]), cursor = ref(0), earlier = ref<ExecutionEvent[] | null>(null), historyAfter = ref(0)
const connection = ref<'connecting'|'connected'|'reconnecting'|'closed'>('closed')
const device = computed(() => auth.value.authenticated ? auth.value.device : undefined)
const canOperate = computed(() => verified.value && device.value?.role === 'OPERATOR')
const engineeringReadOnly = computed(() => session.value?.runtimeId === 'engineering')
const canOperateRun = computed(() => canOperate.value && !engineeringReadOnly.value)
const pending = computed(() => approvals.value.filter(a => a.status === 'PENDING'))
const visibleEvents = computed(() => earlier.value ?? events.value)
const PAGE = 30, EVENT_PAGE = 100
let authEpoch = 0, navigationEpoch = 0, runEpoch = 0, artifactEpoch = 0, historyEpoch = 0
let projectRequest = 0, sessionRequest = 0, runRequest = 0, disposed = false, checking = false, ticking = false
let abort = new AbortController(), source:EventSource | undefined, timer:ReturnType<typeof setInterval> | undefined
let streamComplete = false
const client = remoteClient(() => clearSensitive('accessEnded'))
client.accept(props.initial)

function short(value:string) { return value.slice(0,8) }
function current(epoch:number) { return !disposed && auth.value.authenticated && epoch === authEpoch }
function message(e:unknown) { return e instanceof Error ? e.message : String(e) }
function state(value:string) {
  const map:Record<string,MessageKey> = {QUEUED:'queued',RUNNING:'running',WAITING_APPROVAL:'waiting',SUCCEEDED:'succeeded',FAILED:'failed',CANCELED:'canceled',PAUSED:'paused',RECOVERING:'recovering'}
  return map[value] ? t(map[value]) : value
}
function closeStream() { source?.close(); source = undefined }
function focusSection(element:HTMLElement|undefined) {
  if (!element) return
  element.focus({preventScroll:true})
  element.scrollIntoView({block:'start',behavior:'auto'})
}
function clearRun() {
  ++runEpoch; ++artifactEpoch; ++historyEpoch; closeStream(); streamComplete = false
  run.value = undefined; approvals.value = []; artifacts.value = []; artifact.value = undefined; content.value = ''
  events.value = []; earlier.value = null; historyAfter.value = 0; cursor.value = 0; connection.value = 'closed'
  detailLoading.value = false
}
function clearSelections() {
  ++navigationEpoch; ++projectRequest; ++sessionRequest; ++runRequest
  projects.value = []; sessions.value = []; runs.value = []; project.value = undefined; session.value = undefined
  projectOffset.value = 0; sessionOffset.value = 0; runOffset.value = 0; clearRun()
}
function clearSensitive(reason?:MessageKey) {
  ++authEpoch; abort.abort(); abort = new AbortController(); client.forget()
  auth.value = {mode:'remote',authenticated:false}; verified.value = false; pairingCode.value = ''
  revealCode.value = false
  clearSelections(); busy.value = false; loading.value = false; error.value = ''; notice.value = reason
}
function compact(event:ExecutionEvent):ExecutionEvent {
  const payload = {...event.payload}
  if (event.type === 'ARTIFACT') delete payload.content
  for (const [key,value] of Object.entries(payload)) {
    if (typeof value === 'string' && value.length > 32768) payload[key] = value.slice(0,32768) + '\n…'
  }
  return {...event,payload}
}
function eventText(event:ExecutionEvent) {
  if (event.type === 'TEXT_DELTA') return String(event.payload.text ?? '')
  if (event.type === 'RUN_FINISHED') return String(event.payload.summary ?? '')
  if (event.type === 'APPROVAL_REQUESTED') return String(event.payload.description ?? '')
  if (event.type === 'ARTIFACT') return String(event.payload.name ?? '') + ' · ' + String(event.payload.provenance ?? '')
  if (event.type === 'STATE_CHANGED') return state(String(event.payload.previous)) + ' → ' + state(String(event.payload.current))
  return JSON.stringify(event.payload,null,2)
}
async function loadProjects(offset = projectOffset.value) {
  const epoch = authEpoch, request = ++projectRequest
  const values = await client.get<RemoteProject[]>('/projects?limit=' + PAGE + '&offset=' + offset,abort.signal)
  if (current(epoch) && request === projectRequest) { projects.value = values; projectOffset.value = offset }
}
async function loadSessions(offset = sessionOffset.value) {
  const target = project.value?.id, epoch = authEpoch, navigation = navigationEpoch, request = ++sessionRequest
  if (!target) return
  const values = await client.get<Session[]>('/sessions?projectId=' + target + '&limit=' + PAGE + '&offset=' + offset,abort.signal)
  if (current(epoch) && navigation === navigationEpoch && request === sessionRequest && project.value?.id === target) { sessions.value = values; sessionOffset.value = offset }
}
async function loadRuns(offset = runOffset.value) {
  const target = session.value?.id, epoch = authEpoch, navigation = navigationEpoch, request = ++runRequest
  if (!target) return
  const values = await client.get<ManagedRun[]>('/runs?sessionId=' + target + '&limit=' + PAGE + '&offset=' + offset,abort.signal)
  if (current(epoch) && navigation === navigationEpoch && request === runRequest && session.value?.id === target) { runs.value = values; runOffset.value = offset }
}
async function chooseProject(value:RemoteProject) {
  if (busy.value || !verified.value) return
  ++navigationEpoch; project.value = value; sessions.value = []; session.value = undefined; runs.value = []
  sessionOffset.value = 0; runOffset.value = 0; clearRun(); error.value = ''
  const epoch = authEpoch
  try { await loadSessions(0) } catch(e) { if (current(epoch)) error.value = message(e) }
}
async function chooseSession(value:Session) {
  if (busy.value || !verified.value) return
  ++navigationEpoch; session.value = value; runs.value = []; runOffset.value = 0; clearRun(); error.value = ''
  const epoch = authEpoch
  try { await loadRuns(0) } catch(e) { if (current(epoch)) error.value = message(e) }
}
async function details(id:string, epoch:number, selectedEpoch:number) {
  const [value,a,f] = await Promise.all([
    client.get<ManagedRun>('/runs/' + id,abort.signal), client.get<Approval[]>('/runs/' + id + '/approvals',abort.signal),
    client.get<Artifact[]>('/runs/' + id + '/artifacts',abort.signal)
  ])
  if (!current(epoch) || selectedEpoch !== runEpoch || run.value?.run.id !== id) return
  run.value = value; approvals.value = a; artifacts.value = f
  const index = runs.value.findIndex(item => item.run.id === id)
  if (index >= 0) runs.value[index] = value
}
function subscribe(id:string, epoch:number, selectedEpoch:number) {
  closeStream(); connection.value = 'connecting'; streamComplete = false
  const stream = new EventSource('/api/v1/runs/' + encodeURIComponent(id) + '/events/stream?after=' + cursor.value,{withCredentials:true})
  source = stream
  function active() { return current(epoch) && selectedEpoch === runEpoch && source === stream }
  stream.onopen = () => { if (active()) connection.value = 'connected' }
  stream.onerror = () => {
    if (!active()) return
    connection.value = 'reconnecting'
    void checkAccess()
  }
  stream.addEventListener('access-ended',() => { if (active()) clearSensitive('accessEnded') })
  stream.addEventListener('stream-complete',(event) => {
    if (!active()) return
    try {
      const end = JSON.parse((event as MessageEvent).data)
      if (end.terminal === true && Number.isSafeInteger(end.lastSequence) && cursor.value >= end.lastSequence) {
        streamComplete = true; closeStream(); connection.value = 'closed'
        void details(id,epoch,selectedEpoch).catch(e => { if (current(epoch) && selectedEpoch === runEpoch) error.value = message(e) })
      }
    } catch { closeStream(); connection.value = 'reconnecting'; error.value = t('eventGap') }
  })
  for (const type of EVENT_TYPES) stream.addEventListener(type,(event) => {
    if (!active() || !verified.value) return
    try {
      const value = JSON.parse((event as MessageEvent).data) as ExecutionEvent
      if (value.runId !== id || !Number.isSafeInteger(value.sequence) || value.sequence < 1 || value.type !== type) throw new Error('Invalid event identity')
      if (value.sequence <= cursor.value) return
      if (value.sequence !== cursor.value + 1) throw new Error('Event gap')
      cursor.value = value.sequence; events.value = [...events.value,compact(value)].slice(-500)
    } catch { closeStream(); connection.value = 'reconnecting'; error.value = t('eventGap') }
  })
}
async function chooseRun(value:ManagedRun) {
  if (busy.value || !verified.value) return
  const origin = document.activeElement
  clearRun(); run.value = value; error.value = ''; detailLoading.value = true
  const epoch = authEpoch, selectedEpoch = runEpoch, id = value.run.id
  try {
    const [page] = await Promise.all([
      client.get<{events:ExecutionEvent[];terminal:boolean;lastSequence:number}>('/runs/' + id + '/events?after=0&limit=' + EVENT_PAGE,abort.signal),
      details(id,epoch,selectedEpoch)
    ])
    if (!current(epoch) || selectedEpoch !== runEpoch) return
    events.value = page.events.map(compact); cursor.value = page.events.at(-1)?.sequence ?? 0
    if (page.terminal && cursor.value >= page.lastSequence) { streamComplete = true; connection.value = 'closed' }
    else subscribe(id,epoch,selectedEpoch)
    await nextTick()
    if (current(epoch) && selectedEpoch === runEpoch && verified.value && !document.hidden && document.activeElement === origin && window.matchMedia('(max-width:680px)').matches) focusSection(detailsElement.value)
  } catch(e) { if (current(epoch) && selectedEpoch === runEpoch) error.value = message(e) }
  finally { if (current(epoch) && selectedEpoch === runEpoch) detailLoading.value = false }
}
async function loadHistory(after:number) {
  if (!run.value || busy.value) return
  const epoch = authEpoch, selectedEpoch = runEpoch, request = ++historyEpoch, id = run.value.run.id
  try {
    const page = await client.get<{events:ExecutionEvent[]}>('/runs/' + id + '/events?after=' + after + '&limit=' + EVENT_PAGE,abort.signal)
    if (current(epoch) && selectedEpoch === runEpoch && request === historyEpoch) { earlier.value = page.events.map(compact); historyAfter.value = after }
  } catch(e) { if (current(epoch) && selectedEpoch === runEpoch) error.value = message(e) }
}
async function inspect(value:Artifact) {
  if (!run.value) return
  const epoch = authEpoch, selectedEpoch = runEpoch, request = ++artifactEpoch, id = run.value.run.id
  artifact.value = value; content.value = ''
  try {
    const text = await client.text('/runs/' + id + '/artifacts/' + value.id + '/content',abort.signal)
    if (current(epoch) && selectedEpoch === runEpoch && request === artifactEpoch) content.value = text
  } catch(e) { if (current(epoch) && selectedEpoch === runEpoch) error.value = message(e) }
}
async function operate(path:string, body:unknown, confirmation:MessageKey) {
  if (!canOperateRun.value || busy.value || !run.value || !window.confirm(t(confirmation))) return
  const epoch = authEpoch, selectedEpoch = runEpoch, id = run.value.run.id
  busy.value = true; error.value = ''
  try { await client.post(path,body,abort.signal); await details(id,epoch,selectedEpoch) }
  catch(e) { if (current(epoch)) error.value = e instanceof RemoteApiError ? e.message : t('accessMutationUnconfirmed') }
  finally { if (current(epoch)) busy.value = false }
}
async function checkAccess() {
  if (checking || disposed || busy.value || document.hidden || !auth.value.authenticated) return verified.value
  checking = true
  const epoch = authEpoch, oldId = device.value?.id
  try {
    const value = await client.session(abort.signal)
    if (!current(epoch) || !value.authenticated) return false
    if (oldId !== value.device.id) clearSelections()
    auth.value = value; verified.value = true
    if (notice.value === 'accessAuthOffline') notice.value = undefined
    if (!source && run.value && !streamComplete) subscribe(run.value.run.id,epoch,runEpoch)
    return true
  } catch {
    if (current(epoch)) { verified.value = false; closeStream(); connection.value = 'reconnecting'; notice.value = 'accessAuthOffline' }
    return false
  } finally { checking = false }
}
async function refresh() {
  if (loading.value || busy.value || !auth.value.authenticated) return
  loading.value = true; error.value = ''
  const epoch = authEpoch
  try {
    if (!await checkAccess()) return
    await Promise.all([loadProjects(),loadSessions(),loadRuns()])
    if (run.value) await details(run.value.run.id,epoch,runEpoch)
  } catch(e) { if (current(epoch)) error.value = message(e) }
  finally { if (current(epoch)) loading.value = false }
}
async function connect() {
  if (busy.value || signingOut.value || !pairingCode.value.trim()) return
  const token = pairingCode.value.trim(), epoch = authEpoch
  pairingCode.value = ''; revealCode.value = false; busy.value = true; error.value = ''; notice.value = undefined
  try {
    const value = await client.pair(token,abort.signal)
    if (disposed || epoch !== authEpoch) return
    auth.value = value; verified.value = true; await loadProjects(0)
  } catch(e) {
    if (!disposed && epoch === authEpoch) {
      error.value = e instanceof RemoteApiError ? e.message : t('accessPairFailed')
      // A lost response can still have installed the HttpOnly cookie. Resolve by a read only.
      try {
        if (e instanceof RemoteApiError && e.status < 500) return
        const value = await client.session(abort.signal,false)
        if (!disposed && epoch === authEpoch && value.authenticated) { auth.value = value; verified.value = true; error.value = ''; await loadProjects(0) }
      } catch { /* The explicit pairing error remains. Never resend a pairing mutation. */ }
    }
  } finally { if (!disposed && epoch === authEpoch) busy.value = false }
}
async function signOut() {
  if (busy.value || signingOut.value) return
  signingOut.value = true
  const request = client.logout()
  clearSensitive('accessSigningOut')
  const epoch = authEpoch
  try { await request; if (!disposed && epoch === authEpoch) notice.value = 'accessSignedOut' }
  catch { if (!disposed && epoch === authEpoch) notice.value = 'accessSignedOutUnconfirmed' }
  finally { signingOut.value = false }
}
async function page(kind:'projects'|'sessions'|'runs',offset:number) {
  const epoch = authEpoch
  try { await ({projects:loadProjects,sessions:loadSessions,runs:loadRuns})[kind](offset) }
  catch(e) { if (current(epoch)) error.value = message(e) }
}
async function tick() {
  if (!auth.value.authenticated || disposed) return
  if (Date.parse(auth.value.expiresAt) <= Date.now()) { clearSensitive('accessEnded'); return }
  if (ticking || busy.value || document.hidden) return
  ticking = true
  const epoch = authEpoch
  try {
    if (!await checkAccess()) return
    await loadRuns()
    if (run.value) await details(run.value.run.id,epoch,runEpoch)
  } catch(e) { if (current(epoch)) error.value = message(e) }
  finally { ticking = false }
}
function visibility() {
  if (document.hidden) { closeStream(); verified.value = false }
  else void refresh()
}
function leaving() { clearSensitive() }
async function returning(event:PageTransitionEvent) {
  if (!event.persisted || disposed || signingOut.value) return
  const epoch = authEpoch
  try {
    const value = await client.session(abort.signal,false)
    if (!disposed && epoch === authEpoch && value.authenticated) { auth.value = value; verified.value = true; await loadProjects(0) }
  } catch { if (!disposed && epoch === authEpoch) notice.value = 'accessEnded' }
}
onMounted(() => {
  // The bootstrap parent must not retain a second copy of the authenticated session/CSRF value.
  emit('consumed')
  if (auth.value.authenticated) void refresh()
  timer = setInterval(() => void tick(),1500)
  document.addEventListener('visibilitychange',visibility)
  window.addEventListener('pagehide',leaving); window.addEventListener('pageshow',returning)
})
onUnmounted(() => {
  disposed = true; ++authEpoch; abort.abort(); closeStream(); client.forget(); pairingCode.value = ''; clearSelections()
  if (timer) clearInterval(timer)
  document.removeEventListener('visibilitychange',visibility)
  window.removeEventListener('pagehide',leaving); window.removeEventListener('pageshow',returning)
})
</script>

<template>
  <div class="app remote-console">
    <a class="skip-link" href="#remote-content">{{t('skipContent')}}</a>
    <header class="topbar remote-topbar">
      <div class="brand"><img class="brand-icon" :src="brandIcon" width="40" height="40" alt=""><div><h1>EX Pilot</h1><p>{{t('accessRemote')}}</p></div></div>
      <div class="top-tools">
        <PreferenceControls compact />
        <button v-if="device" :disabled="busy" @click="signOut">{{t('accessSignOut')}}</button>
      </div>
    </header>
    <div v-if="error" class="error" role="alert"><span>{{error}}</span><button @click="error=''">{{t('close')}}</button></div>
    <p v-if="notice" class="notice remote-notice" role="status">{{t(notice)}}</p>
    <main v-if="!device" id="remote-content" class="remote-pair" tabindex="-1">
      <div class="remote-pair-mark" aria-hidden="true"><WorkspaceIcon name="shield" :size="26"/></div>
      <div class="remote-pair-heading"><span class="remote-eyebrow">{{t('accessRemote')}}</span><h2>{{t('accessPairTitle')}}</h2><p class="muted">{{t('accessPairHint')}}</p></div>
      <form class="form-stack" :aria-busy="busy || signingOut" @submit.prevent="connect">
        <label for="remote-pair-code">{{t('accessCode')}}</label>
        <div class="remote-code-input"><input id="remote-pair-code" v-model="pairingCode" :type="revealCode?'text':'password'" maxlength="256" autocomplete="off" autocapitalize="off" spellcheck="false" required :disabled="busy || signingOut" aria-describedby="remote-pair-help"><button type="button" :disabled="busy || signingOut" :aria-pressed="revealCode" @click="revealCode=!revealCode">{{revealCode?t('accessHide'):t('accessShowCode')}}</button></div>
        <button class="primary" :disabled="busy || signingOut || !pairingCode.trim()"><WorkspaceIcon name="globe" :size="17"/>{{busy || signingOut?t('busy'):t('accessConnect')}}</button>
      </form>
      <p id="remote-pair-help" class="remote-pair-help"><WorkspaceIcon name="info" :size="16"/><span>{{t('accessRequestFresh')}}</span></p>
    </main>
    <template v-else>
      <section class="remote-device" :data-device="device.id">
        <div><span class="muted">{{t('accessDevice')}}</span><h2>{{device.name}}</h2></div>
        <span class="pill remote-permission" :data-role="device.role" :title="device.role==='VIEWER'?t('accessViewerNote'):t('accessOperatorNote')"><WorkspaceIcon name="shield" :size="15"/>{{device.role==='VIEWER'?t('accessReadOnly'):t('accessCanOperate')}}</span>
        <p class="muted">{{t('accessSessionExpires')}}<time :datetime="auth.authenticated?auth.expiresAt:undefined">{{date(auth.authenticated?auth.expiresAt:undefined)}}</time></p>
        <button class="remote-refresh" :disabled="busy || loading" @click="refresh"><WorkspaceIcon name="refresh" :size="16"/>{{loading?t('busy'):t('refresh')}}</button>
      </section>
      <div v-if="!verified" class="placeholder" role="status"><p>{{t('accessAuthOffline')}}</p><button :disabled="busy || loading" @click="refresh">{{t('accessReconnect')}}</button></div>
      <main v-else id="remote-content" class="remote-workspace" tabindex="-1">
        <aside ref="navigationElement" class="remote-navigation" tabindex="-1" :aria-label="t('accessNavigation')">
          <section class="access-card remote-projects"><div class="section-title"><h2>{{t('projects')}}</h2><span class="muted">{{device.projectIds.length}}</span></div>
            <p v-if="!projects.length" class="muted">{{t('noItems')}}</p>
            <button v-for="item in projects" :key="item.id" class="nav-item" :class="{active:project?.id===item.id}" :aria-current="project?.id===item.id?'true':undefined" :data-project="item.id" :disabled="busy" @click="chooseProject(item)"><span class="nav-symbol"><WorkspaceIcon name="folder" :size="18"/></span><span class="nav-text"><b>{{item.name}}</b></span></button>
            <div class="pager"><button :disabled="busy || projectOffset===0" @click="page('projects',Math.max(0,projectOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || projects.length<PAGE" @click="page('projects',projectOffset+PAGE)">{{t('next')}}</button></div>
          </section>
          <section class="access-card remote-sessions"><h2>{{t('sessions')}}</h2><p v-if="!project" class="muted empty">{{t('accessSelectProject')}}</p><p v-else-if="!sessions.length" class="muted empty">{{t('noItems')}}</p>
            <button v-for="item in sessions" :key="item.id" class="nav-item" :class="{active:session?.id===item.id}" :aria-current="session?.id===item.id?'true':undefined" :data-session="item.id" :disabled="busy" @click="chooseSession(item)"><span class="nav-text"><b>{{item.runtimeId}}</b><small>{{short(item.id)}} · {{date(item.createdAt)}}</small></span></button>
            <div v-if="project" class="pager"><button :disabled="busy || sessionOffset===0" @click="page('sessions',Math.max(0,sessionOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || sessions.length<PAGE" @click="page('sessions',sessionOffset+PAGE)">{{t('next')}}</button></div>
          </section>
          <section class="access-card remote-runs"><h2>{{t('runs')}}</h2><p v-if="!session" class="muted empty">{{t('accessSelectSession')}}</p><p v-else-if="!runs.length" class="muted empty">{{t('noItems')}}</p>
            <button v-for="item in runs" :key="item.run.id" class="run-item" :class="{active:run?.run.id===item.run.id}" :aria-current="run?.run.id===item.run.id?'true':undefined" :data-run="item.run.id" :disabled="busy" @click="chooseRun(item)"><span :class="['status-dot',item.run.state.toLowerCase()]"></span><span class="nav-text"><b>{{engineeringReadOnly?t('engineeringRunLabel'):item.prompt}}</b><small>{{state(item.run.state)}} · {{short(item.run.id)}}</small></span></button>
            <div v-if="session" class="pager"><button :disabled="busy || runOffset===0" @click="page('runs',Math.max(0,runOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || runs.length<PAGE" @click="page('runs',runOffset+PAGE)">{{t('next')}}</button></div>
          </section>
          <button v-if="run" type="button" class="remote-details-jump" @click="focusSection(detailsElement)">{{t('accessViewTask')}}<WorkspaceIcon name="down" :size="16"/></button>
        </aside>
        <section v-if="run" ref="detailsElement" class="run-detail remote-run-detail" :data-run="run.run.id" :data-state="run.run.state" :aria-busy="detailLoading" tabindex="-1" :aria-label="t('runDetails')">
          <div class="remote-task-location"><button type="button" class="remote-back-to-list" @click="focusSection(navigationElement)"><WorkspaceIcon name="sidebar" :size="16"/>{{t('accessBackToTasks')}}</button><span>{{project?.name}}</span><WorkspaceIcon name="chevron" :size="12"/><span>{{session?.runtimeId}}</span></div>
          <div class="section-title"><h2>{{t('runDetails')}}</h2><span :class="['pill',run.run.state.toLowerCase()]">{{state(run.run.state)}}</span></div>
          <div class="detail-meta"><code>{{run.run.id}}</code><time>{{date(run.run.createdAt)}}</time></div>
          <p v-if="engineeringReadOnly" class="notice remote-engineering-note">{{t('engineeringRemoteReadOnly')}}</p>
          <p v-else class="task-prompt">{{run.prompt}}</p>
          <div class="actions"><span v-if="run.cancellationRequestedAt" class="muted">{{t('cancellation')}}</span><button v-if="canOperateRun && !terminal(run.run.state)" :disabled="busy || !!run.cancellationRequestedAt" @click="operate('/runs/'+run.run.id+'/cancel',{},'accessConfirmCancel')">{{t('cancelRun')}}</button></div>
          <section class="detail-section remote-approvals"><div class="section-title"><h3>{{t('accessPending')}}</h3><span class="pill">{{pending.length}}</span></div><p v-if="!pending.length" class="muted">{{t('accessNoPending')}}</p>
            <article v-for="item in pending" :key="item.id" class="approval" :data-approval="item.id"><pre>{{item.description}}</pre><small class="muted">{{date(item.createdAt)}}</small>
              <div v-if="canOperateRun" class="actions"><button class="primary" :disabled="busy" @click="operate('/approvals/'+item.id+'/decision',{approved:true},'accessConfirmApprove')">{{t('approve')}}</button><button :disabled="busy" @click="operate('/approvals/'+item.id+'/decision',{approved:false},'accessConfirmDeny')">{{t('deny')}}</button></div><p v-else class="muted">{{t('accessReadOnly')}}</p>
            </article>
          </section>
          <section class="detail-section remote-artifacts"><h3>{{t('artifacts')}}</h3><p v-if="!artifacts.length" class="muted empty">{{t('noItems')}}</p>
            <button v-for="item in artifacts" :key="item.id" class="artifact" :data-artifact="item.id" @click="inspect(item)"><span class="nav-text"><b>{{item.name}}</b><small>{{item.byteCount}} B · {{item.provenance}}</small></span><span>{{t('inspect')}}</span></button>
            <article v-if="artifact" class="artifact-preview"><div class="section-title"><b>{{artifact.name}}</b><button class="small" @click="artifact=undefined;content='';++artifactEpoch">{{t('close')}}</button></div><code class="hash">SHA-256 {{artifact.sha256}}</code><pre>{{content}}</pre></article>
          </section>
          <section class="detail-section remote-events"><div class="section-title"><h3>{{t('accessEvents')}}</h3><span class="pill" :data-connection="connection">{{t(connection)}}</span></div>
            <div class="history-tools"><span class="muted">{{earlier?t('accessHistory'):t('latestEvents')}}</span><button v-if="earlier" :disabled="historyAfter===0" @click="loadHistory(Math.max(0,historyAfter-EVENT_PAGE))">{{t('earlier')}}</button><button v-if="earlier" :disabled="earlier.length<EVENT_PAGE" @click="loadHistory(historyAfter+EVENT_PAGE)">{{t('later')}}</button><button v-if="earlier" @click="earlier=null;++historyEpoch">{{t('live')}}</button><button v-else @click="loadHistory(0)">{{t('accessEarlier')}}</button></div>
            <p v-if="!visibleEvents.length" class="muted empty">{{t('noItems')}}</p><article v-for="item in visibleEvents" :key="item.eventId" class="event" :data-sequence="item.sequence"><div><b>#{{item.sequence}}</b><span>{{item.type}}</span><time>{{date(item.timestamp)}}</time></div><pre>{{eventText(item)}}</pre></article>
            <p class="muted">{{t('accessEventPreview')}}</p>
          </section>
        </section>
        <section v-else class="placeholder access-card remote-empty"><div class="placeholder-icon" aria-hidden="true"><WorkspaceIcon name="activity" :size="34"/></div><h2>{{t('accessRemote')}}</h2><p>{{t('accessSelectRun')}}</p></section>
      </main>
    </template>
    <footer><span>EX Pilot</span><span>{{t('accessRemote')}}</span></footer>
  </div>
</template>
<style scoped>
.remote-console{background:var(--bg)}
.remote-topbar{padding:14px 24px;background:var(--panel);gap:18px}
.remote-topbar .brand-icon{width:34px;height:34px}
.remote-topbar .brand{gap:10px}
.remote-topbar .brand h1{font-size:16px;letter-spacing:-.4px}
.remote-topbar .brand p{font-size:11px}
.remote-topbar .top-tools{gap:12px}
.remote-pair{max-width:460px;padding:32px;gap:22px;box-shadow:0 16px 50px color-mix(in srgb,var(--ink) 5%,transparent)}
.remote-pair-mark{width:52px;height:52px;border:1px solid color-mix(in srgb,var(--accent) 25%,var(--line));border-radius:15px}
.remote-eyebrow{display:block;font-size:10px;font-weight:650;letter-spacing:.08em;color:var(--accent);margin-bottom:8px}
.remote-pair-heading h2{font-size:25px;margin-bottom:10px;letter-spacing:-.6px}
.remote-pair-heading p{line-height:1.75}
.remote-pair .form-stack{gap:9px;margin:0}
.remote-code-input{display:flex;gap:7px;align-items:stretch;margin-bottom:7px}
.remote-code-input input{width:100%;min-width:0;font-size:14px}
.remote-code-input button{font-size:11px;padding:5px 9px;min-width:72px;white-space:normal;flex-shrink:0;color:var(--muted)}
.remote-pair .primary{display:flex;align-items:center;justify-content:center;gap:9px;min-height:44px;border-radius:9px}
.remote-pair-help{display:flex;align-items:flex-start;gap:8px;color:var(--muted);font-size:11px;line-height:1.7;border-top:1px solid var(--line);padding-top:16px}
.remote-pair-help svg{flex-shrink:0;margin-top:2px}
.remote-device{padding:16px 24px;gap:14px 24px}
.remote-device h2{margin-top:3px;letter-spacing:-.3px}
.remote-permission{display:inline-flex;align-items:center;gap:6px;white-space:normal;line-height:1.5;padding:5px 9px;background:var(--hover);border-color:transparent}
.remote-permission[data-role=OPERATOR]{color:var(--accent);background:var(--selected)}
.remote-device time{margin-top:3px;color:var(--ink);font-variant-numeric:tabular-nums;font-size:11px}
.remote-refresh{display:flex;align-items:center;justify-content:center;gap:7px}
.remote-workspace{background:transparent;border:0;border-radius:0;padding:24px;gap:22px}
.remote-navigation{scroll-margin-top:18px;outline-offset:4px}
.remote-navigation .access-card{border-radius:12px;background:var(--panel);box-shadow:none;padding:16px}
.remote-navigation .nav-item,.remote-navigation .run-item{border-radius:8px;font-size:12px}
.remote-navigation .nav-item.active,.remote-navigation .run-item.active{border-color:color-mix(in srgb,var(--accent) 25%,var(--line));background:var(--selected)}
.remote-navigation .nav-symbol{display:flex;align-items:center}
.remote-navigation .pager{padding-top:9px;border-top:1px solid var(--line)}
.remote-navigation .pager button{font-size:11px;color:var(--muted);border-color:transparent;background:transparent}
.remote-run-detail{padding:24px;border-radius:14px;scroll-margin-top:16px;outline-offset:3px;gap:14px}
.remote-task-location{display:flex;align-items:center;gap:7px;flex-wrap:wrap;font-size:11px;color:var(--muted);padding-bottom:12px;border-bottom:1px solid var(--line)}
.remote-task-location>span{overflow-wrap:anywhere;min-width:0}
.remote-task-location>svg{flex-shrink:0}
.remote-run-detail .detail-meta{gap:6px 12px}
.remote-run-detail .task-prompt{line-height:1.8;background:color-mix(in srgb,var(--selected) 38%,var(--input));border-color:var(--line);border-radius:10px;font-size:14px}
.remote-run-detail .approval{border-color:color-mix(in srgb,var(--warning) 45%,var(--line));border-radius:10px;padding:14px}
.remote-run-detail .approval pre{font-size:12px;line-height:1.7;margin:0 0 10px}
.remote-run-detail .approval .actions{padding-top:10px;border-top:1px solid var(--line)}
.remote-run-detail .artifact{border-radius:9px;padding:12px}
.remote-run-detail .event{border-radius:9px;padding:12px;background:var(--input)}
.remote-run-detail .event pre{line-height:1.7;scrollbar-width:thin}
.remote-empty{min-height:330px;border-radius:14px;background:var(--panel);padding:32px}
.remote-empty .placeholder-icon{display:grid;place-items:center;width:66px;height:66px;border-radius:18px;background:var(--selected);color:var(--accent);margin-bottom:4px}
.remote-empty h2{color:var(--ink);font-size:19px}
.remote-empty p{line-height:1.7;max-width:28ch}
.remote-details-jump,.remote-back-to-list{display:none}
@media(max-width:900px){
  .remote-workspace{padding:16px;gap:16px}
  .remote-run-detail{padding:18px}
  .remote-topbar{padding:12px 18px}
}
@media(max-width:680px){
  .remote-topbar{padding:12px 16px}
  .remote-topbar .top-tools{gap:10px}
  .remote-device{padding:14px 16px;gap:10px}
  .remote-pair{padding:25px;gap:19px;margin:26px auto}
  .remote-pair-heading h2{font-size:23px}
  .remote-workspace{padding:12px;gap:14px}
  .remote-navigation .access-card{padding:12px}
  .remote-navigation .nav-item{padding:10px 7px}
  .remote-navigation .pager button{min-height:36px}
  .remote-details-jump{grid-column:1/-1;display:flex;align-items:center;justify-content:center;gap:8px;color:var(--accent);background:var(--selected);border-color:transparent;font-size:12px}
  .remote-back-to-list{display:inline-flex;align-items:center;gap:6px;width:100%;padding:4px 0;text-align:left;background:transparent;border:0;color:var(--accent);font-size:12px}
  .remote-run-detail{padding:16px}
  .remote-run-detail .task-prompt{padding:12px}
  .remote-run-detail .approval{padding:12px}
  .remote-run-detail .history-tools{justify-content:flex-start;gap:6px}
  .remote-run-detail .history-tools .muted{flex-basis:100%}
  .remote-run-detail .history-tools button{min-height:36px;font-size:11px;padding:6px 8px}
  .remote-console>footer{padding:10px 16px;font-size:10px}
}
</style>
