<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { get, post, artifactText, stream, terminal, EVENT_TYPES } from './api'
import type { Project, Session, Runtime, ManagedRun, Approval, Artifact, ExecutionEvent, Grant, Guard, SystemInfo, Worktree } from './api'
import { usePreferences } from './preferences'

const { locale, theme, t } = usePreferences()
const PAGE = 40
const projects = ref<Project[]>([]), sessions = ref<Session[]>([]), runs = ref<ManagedRun[]>([])
const runtimes = ref<Runtime[]>([]), system = ref<SystemInfo>()
const project = ref<Project>(), session = ref<Session>(), selected = ref<ManagedRun>()
const grant = ref<Grant>(), guard = ref<Guard | null>(null)
const worktrees = ref<Worktree[] | null>(null), worktreeLoading = ref(false)
let worktreeEpoch = 0
const approvals = ref<Approval[]>([]), artifacts = ref<Artifact[]>([])
const events = ref<ExecutionEvent[]>([]), cursor = ref(0)
const history = ref<ExecutionEvent[] | null>(null), historyAfter = ref(0)
const artifact = ref<Artifact>(), content = ref('')
const projectOffset = ref(0), sessionOffset = ref(0), runOffset = ref(0)
const name = ref(''), workspace = ref(''), runtime = ref('stub'), prompt = ref(''), scenario = ref('normal'), confirmPath = ref('')
const showProject = ref(false), showSession = ref(false), showGrant = ref(false)
const busy = ref(false), error = ref(''), loading = ref(false)
const connection = ref<'connecting'|'connected'|'reconnecting'|'closed'>('connecting')
const visibleEvents = computed(() => history.value ?? events.value)
const available = computed(() => runtimes.value.filter(r => r.available))
let projectEpoch = 0, sessionEpoch = 0, runEpoch = 0, artifactEpoch = 0, historyEpoch = 0
let projectListEpoch = 0, sessionListEpoch = 0, runListEpoch = 0
let source: EventSource | undefined
let timer: ReturnType<typeof setInterval> | undefined
let detailRefresh = false, disposed = false

function message(e: unknown) { return e instanceof Error ? e.message : String(e) }
function report(e: unknown) { error.value = message(e) }
function short(id: string) { return id.slice(0, 8) }
function date(value?: string) { return value ? new Date(value).toLocaleString() : '—' }
function stateLabel(value: string) {
  switch(value) {
    case 'QUEUED': return t('queued')
    case 'RUNNING': return t('running')
    case 'WAITING_APPROVAL': return t('waiting')
    case 'PAUSED': return t('paused')
    case 'RECOVERING': return t('recovering')
    case 'SUCCEEDED': return t('succeeded')
    case 'FAILED': return t('failed')
    case 'CANCELED': return t('canceled')
    default: return value
  }
}
function closeStream() { source?.close(); source = undefined }
function clearRun() {
  ++runEpoch; ++artifactEpoch; ++historyEpoch; closeStream()
  selected.value = undefined; approvals.value = []; artifacts.value = []; events.value = []; cursor.value = 0
  history.value = null; historyAfter.value = 0; artifact.value = undefined; content.value = ''; connection.value = 'connecting'
}
function clearSession() { ++sessionEpoch; ++runListEpoch; session.value = undefined; runs.value = []; runOffset.value = 0; clearRun() }
async function loadProjects(offset = projectOffset.value) {
  const seq = ++projectListEpoch
  const items = await get<Project[]>('/projects?limit=' + PAGE + '&offset=' + offset)
  if (seq === projectListEpoch && !disposed) { projects.value = items; projectOffset.value = offset }
}
async function loadSessions(offset = sessionOffset.value) {
  const p = project.value?.id
  if (!p) return
  const seq = ++sessionListEpoch
  const items = await get<Session[]>('/sessions?projectId=' + p + '&limit=' + PAGE + '&offset=' + offset)
  if (seq === sessionListEpoch && project.value?.id === p && !disposed) { sessions.value = items; sessionOffset.value = offset }
}
async function loadRuns(offset = runOffset.value) {
  const s = session.value?.id
  if (!s) return
  const seq = ++runListEpoch
  const items = await get<ManagedRun[]>('/runs?sessionId=' + s + '&limit=' + PAGE + '&offset=' + offset)
  if (seq === runListEpoch && session.value?.id === s && !disposed) { runs.value = items; runOffset.value = offset }
}
async function loadGrant() {
  const p = project.value?.id, epoch = projectEpoch
  if (!p) return
  const [g, lock] = await Promise.all([get<Grant>('/projects/' + p + '/execution-authorization'), get<Guard|null>('/projects/' + p + '/execution-guard')])
  if (epoch === projectEpoch && !disposed) { grant.value = g; guard.value = lock; if (!g.authorized) { ++worktreeEpoch; worktrees.value = null; worktreeLoading.value = false } }
}
async function inspectWorktrees() {
  const id = project.value?.id, seq = ++worktreeEpoch
  if (!id || !grant.value?.authorized) return
  worktreeLoading.value = true
  worktrees.value = null
  try {
    const items = await get<Worktree[]>('/projects/' + id + '/worktrees')
    if (seq === worktreeEpoch && project.value?.id === id && grant.value?.authorized && !disposed) worktrees.value = items
  } catch(e) { if (seq === worktreeEpoch && project.value?.id === id) report(e) }
  finally { if (seq === worktreeEpoch) worktreeLoading.value = false }
}
async function chooseProject(p: Project) {
  if (busy.value) return
  const epoch = ++projectEpoch
  ++sessionListEpoch
  ++worktreeEpoch; worktrees.value = null; worktreeLoading.value = false
  project.value = p; grant.value = undefined; guard.value = null; showGrant.value = false; confirmPath.value = ''
  sessions.value = []; sessionOffset.value = 0; showSession.value = false; clearSession()
  try { await Promise.all([loadSessions(0), loadGrant()]) } catch(e) { if (epoch === projectEpoch) report(e) }
}
async function chooseSession(s: Session) {
  if (busy.value) return
  const epoch = ++sessionEpoch
  session.value = s; scenario.value = 'normal'; prompt.value = ''; clearRun(); runs.value = []; runOffset.value = 0
  try { await loadRuns(0) } catch(e) { if (epoch === sessionEpoch) report(e) }
}
async function refreshDetails(id: string, epoch: number) {
  const [run, a, f] = await Promise.all([
    get<ManagedRun>('/runs/' + id), get<Approval[]>('/runs/' + id + '/approvals'), get<Artifact[]>('/runs/' + id + '/artifacts')
  ])
  if (epoch !== runEpoch || disposed) return
  selected.value = run; approvals.value = a; artifacts.value = f
  const index = runs.value.findIndex(r => r.run.id === id)
  if (index >= 0) runs.value[index] = run
}
async function checkStreamEnd(id: string, epoch: number, current: EventSource) {
  try {
    const p = await get<{terminal:boolean;lastSequence:number}>('/runs/' + id + '/events?after=' + cursor.value + '&limit=1')
    if (epoch === runEpoch && source === current && p.terminal && cursor.value >= p.lastSequence) {
      closeStream(); connection.value = 'closed'
    }
  } catch { /* EventSource reconnects using its last received ID */ }
}
function subscribe(id: string, epoch: number) {
  closeStream()
  connection.value = 'connecting'
  const current = stream(id, cursor.value)
  source = current
  current.onopen = () => { if (epoch === runEpoch && source === current) connection.value = 'connected' }
  current.onerror = () => {
    if (epoch !== runEpoch || source !== current) return
    connection.value = 'reconnecting'; void checkStreamEnd(id, epoch, current)
  }
  for (const type of EVENT_TYPES) current.addEventListener(type, (raw: MessageEvent) => {
    if (epoch !== runEpoch || source !== current) return
    try {
      const e: ExecutionEvent = JSON.parse(raw.data)
      if (e.runId !== id || e.type !== type || String(e.sequence) !== raw.lastEventId || !Number.isSafeInteger(e.sequence)) throw new Error(t('eventGap'))
      if (e.sequence <= cursor.value) return
      if (e.sequence !== cursor.value + 1) throw new Error(t('eventGap'))
      cursor.value = e.sequence
      events.value.push(compactEvent(e))
      if (events.value.length > 500) events.value.splice(0, events.value.length - 500)
      if (type === 'RUN_FINISHED') {
        closeStream(); connection.value = 'closed'
      }
    } catch(e) { closeStream(); report(e); connection.value = 'reconnecting' }
  })
}
async function chooseRun(r: ManagedRun) {
  if (busy.value) return
  clearRun()
  const epoch = runEpoch, id = r.run.id
  selected.value = r
  subscribe(id, epoch)
  try { await refreshDetails(id, epoch) } catch(e) { if (epoch === runEpoch) report(e) }
}
async function inspect(a: Artifact) {
  const id = selected.value?.run.id, epoch = ++artifactEpoch
  if (!id) return
  artifact.value = a; content.value = ''
  try { const text = await artifactText(id, a.id); if (epoch === artifactEpoch && selected.value?.run.id === id) content.value = text }
  catch(e) { if (epoch === artifactEpoch) report(e) }
}
async function browseHistory(after: number) {
  const id = selected.value?.run.id, epoch = runEpoch, seq = ++historyEpoch
  if (!id) return
  try {
    const page = await get<{events:ExecutionEvent[]}>('/runs/' + id + '/events?after=' + after + '&limit=100')
    if (epoch === runEpoch && seq === historyEpoch) { history.value = page.events.map(compactEvent); historyAfter.value = after }
  } catch(e) { if (epoch === runEpoch && seq === historyEpoch) report(e) }
}
function returnLive() { ++historyEpoch; history.value = null }
async function action<T>(work: () => Promise<T>): Promise<T | undefined> {
  if (busy.value) return
  busy.value = true; error.value = ''
  try { return await work() } catch(e) { report(e) } finally { busy.value = false }
}
async function createProject() {
  const p = await action(() => post<Project>('/projects', {name:name.value.trim(),workspace:workspace.value.trim()}))
  if (!p) return
  name.value = ''; workspace.value = ''; showProject.value = false
  await chooseProject(p)
  try { await loadProjects(0) } catch(e) { report(e) }
}
async function createSession() {
  const p = project.value?.id
  if (!p) return
  const s = await action(() => post<Session>('/sessions',{projectId:p,runtimeId:runtime.value}))
  if (!s || project.value?.id !== p) return
  showSession.value = false; await chooseSession(s)
  try { await loadSessions(0) } catch(e) { report(e) }
}
async function submitRun() {
  const s = session.value?.id
  if (!s) return
  const r = await action(() => post<ManagedRun>('/runs',{sessionId:s,prompt:prompt.value,scenario:session.value?.runtimeId === 'stub' ? scenario.value : 'normal'}))
  if (!r || session.value?.id !== s) return
  prompt.value = ''; await chooseRun(r)
  try { await loadRuns(0) } catch(e) { report(e) }
}
async function authorize() {
  const p = project.value
  if (!p || confirmPath.value !== p.workspace) return
  const g = await action(() => post<Grant>('/projects/' + p.id + '/execution-authorization',{workspace:confirmPath.value,authorized:true}))
  if (g && project.value?.id === p.id) { grant.value = g; showGrant.value = false; confirmPath.value = '' }
}
async function revoke() {
  const p = project.value
  if (!p || !window.confirm(t('revokeConfirm'))) return
  const g = await action(() => post<Grant>('/projects/' + p.id + '/execution-authorization/revoke'))
  if (g && project.value?.id === p.id) { ++worktreeEpoch; worktrees.value = null; worktreeLoading.value = false; grant.value = g; showGrant.value = false }
}
async function cancelRun() {
  const id = selected.value?.run.id
  if (!id || !window.confirm(t('cancelConfirm'))) return
  const r = await action(() => post<ManagedRun>('/runs/' + id + '/cancel'))
  if (r && selected.value?.run.id === id) { selected.value = r; await tick() }
}
async function retry() {
  const id = selected.value?.run.id
  if (!id || !window.confirm(t('retryConfirm'))) return
  const r = await action(() => post<ManagedRun>('/runs/' + id + '/retry'))
  if (r && selected.value?.run.id === id) { await chooseRun(r); try { await loadRuns(0) } catch(e) { report(e) } }
}
async function decide(a: Approval, approved: boolean) {
  const id = selected.value?.run.id
  if (!id || a.runId !== id || a.status !== 'PENDING' || (approved && !window.confirm(t('approveConfirm')))) return
  await action(() => post<Approval>('/approvals/' + a.id + '/decision',{approved}))
  await tick()
}
async function refresh() {
  if (loading.value) return
  loading.value = true; error.value = ''
  try {
    const [s, r] = await Promise.all([get<SystemInfo>('/system'),get<Runtime[]>('/runtimes/status'),loadProjects(),loadSessions(),loadRuns(),loadGrant()])
    if (!disposed) { system.value = s; runtimes.value = r }
    if (selected.value) await refreshDetails(selected.value.run.id, runEpoch)
  } catch(e) { report(e) } finally { loading.value = false }
}
async function tick() {
  if (detailRefresh || disposed || busy.value) return
  detailRefresh = true
  const id = selected.value?.run.id, epoch = runEpoch
  try {
    if (id && selected.value && !terminal(selected.value.run.state)) await refreshDetails(id,epoch)
    if (project.value) await loadGrant()
  } catch(e) { if (!disposed && epoch === runEpoch) report(e) }
  finally { detailRefresh = false }
}
function pageProjects(n:number) { void loadProjects(n).catch(report) }
function pageSessions(n:number) { void loadSessions(n).catch(report) }
function pageRuns(n:number) { void loadRuns(n).catch(report) }
function compactEvent(e:ExecutionEvent): ExecutionEvent {
  const payload = { ...e.payload }
  if (e.type === 'ARTIFACT') delete payload.content
  for (const field of ['text','output','detail','description','summary']) {
    const value = payload[field]
    if (typeof value === 'string' && value.length > 32768) {
      payload[field] = value.slice(0,32768) + '\n[Display preview truncated; retained event available through the API]'
    }
  }
  return { ...e, payload }
}
function eventText(e:ExecutionEvent) {
  if (e.type === 'TEXT_DELTA') return String(e.payload.text ?? '')
  if (e.type === 'ARTIFACT') return String(e.payload.name ?? '') + ' · ' + String(e.payload.provenance ?? '')
  if (e.type === 'STATE_CHANGED') return String(e.payload.previous ?? '') + ' → ' + String(e.payload.current ?? '')
  if (e.type === 'RUN_FINISHED') return String(e.payload.summary ?? '')
  if (e.type === 'APPROVAL_REQUESTED') return String(e.payload.description ?? '')
  return JSON.stringify(e.payload,null,2)
}
onMounted(() => { void refresh(); timer = setInterval(() => void tick(), 1500) })
onUnmounted(() => { disposed = true; closeStream(); if(timer) clearInterval(timer) })
</script>

<template>
  <div class="app">
    <header class="topbar">
      <div class="brand"><div class="mark" aria-hidden="true"><span>EV</span><small>EX</small></div><div><h1>Execvori EX</h1><p>{{ t('subtitle') }}</p></div></div>
      <div class="top-tools">
        <span class="local-tag">{{ t('localOnly') }}</span>
        <label><span>{{ t('language') }}</span><select v-model="locale" aria-label="Language"><option value="system">{{t('system')}}</option><option value="en">English</option><option value="zh">简体中文</option></select></label>
        <label><span>{{ t('theme') }}</span><select v-model="theme" aria-label="Theme"><option value="system">{{t('system')}}</option><option value="black">{{t('black')}}</option><option value="gray">{{t('gray')}}</option><option value="soft">{{t('soft')}}</option><option value="white">{{t('white')}}</option></select></label>
        <button class="quiet" :disabled="loading || busy" @click="refresh">{{ t('refresh') }}</button>
      </div>
    </header>
    <div v-if="error" class="error" role="alert"><div><b>{{t('error')}}:</b> {{error}}</div><button @click="error=''">{{t('close')}}</button></div>
    <div class="layout">
      <aside class="sidebar">
        <section class="side-section">
          <div class="section-title"><h2>{{t('projects')}}</h2><button class="small" :disabled="busy" @click="showProject=!showProject">{{t('newProject')}}</button></div>
          <form v-if="showProject" class="form-stack" @submit.prevent="createProject">
            <label>{{t('projectName')}}<input v-model="name" :placeholder="t('projectName')" maxlength="256" required></label>
            <label>{{t('workspace')}}<input v-model="workspace" :placeholder="t('workspace')" maxlength="4096" required></label>
            <button class="primary" :disabled="busy || !name.trim() || !workspace.trim()">{{t('create')}}</button>
          </form>
          <p v-if="!projects.length" class="muted empty">{{t('noItems')}}</p>
          <button v-for="p in projects" :key="p.id" class="nav-item" :class="{active:project?.id===p.id}" :disabled="busy" @click="chooseProject(p)">
            <span class="nav-symbol">▣</span><span class="nav-text"><b>{{p.name}}</b><small :title="p.workspace">{{p.workspace}}</small></span>
          </button>
          <div class="pager"><button :disabled="busy || projectOffset===0" @click="pageProjects(Math.max(0,projectOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || projects.length<PAGE" @click="pageProjects(projectOffset+PAGE)">{{t('next')}}</button></div>
        </section>
        <section class="side-section">
          <div class="section-title"><h2>{{t('sessions')}}</h2><button class="small" :disabled="busy || !project" @click="showSession=!showSession">{{t('newSession')}}</button></div>
          <form v-if="project && showSession" class="form-stack" @submit.prevent="createSession">
            <label>{{t('runtime')}}<select v-model="runtime" required><option v-for="r in available" :key="r.id" :value="r.id">{{r.id}}</option></select></label>
            <button class="primary" :disabled="busy || !available.some(r=>r.id===runtime)">{{t('create')}}</button>
          </form>
          <p v-if="!sessions.length" class="muted empty">{{project?t('noItems'):t('noProject')}}</p>
          <button v-for="s in sessions" :key="s.id" class="nav-item" :class="{active:session?.id===s.id}" :disabled="busy" @click="chooseSession(s)">
            <span class="nav-symbol">◈</span><span class="nav-text"><b>{{s.runtimeId}} · {{short(s.id)}}</b><small>{{date(s.createdAt)}}</small></span>
          </button>
          <div class="pager"><button :disabled="busy || sessionOffset===0" @click="pageSessions(Math.max(0,sessionOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || sessions.length<PAGE" @click="pageSessions(sessionOffset+PAGE)">{{t('next')}}</button></div>
        </section>
        <section class="side-section runtimes">
          <h2>{{t('providerStatus')}}</h2>
          <div v-for="r in runtimes" :key="r.id" class="runtime-row"><span :class="['dot',r.available?'ok':'off']"></span><div><b>{{r.id}}</b><small>{{r.available?(r.version||'—'):t('notAvailable')}}</small><small class="diagnostic">{{r.message}}</small></div></div>
        </section>
      </aside>
      <main class="workspace">
        <div v-if="!project" class="placeholder"><span class="placeholder-icon">▣</span><h2>{{t('selectProject')}}</h2><button class="primary" @click="showProject=true">{{t('newProject')}}</button></div>
        <template v-else>
          <section class="project-head">
            <div><h2>{{project.name}}</h2><code>{{project.workspace}}</code></div>
            <div class="actions"><span :class="['pill',grant?.authorized?'success':'neutral']">{{grant?.authorized?t('authorized'):grant?t('notAuthorized'):t('unknown')}}</span>
              <button v-if="grant && !grant.authorized" :disabled="busy" @click="showGrant=!showGrant">{{t('authorize')}}</button>
              <button v-if="grant?.authorized" :disabled="busy" @click="revoke">{{t('revoke')}}</button>
            </div>
          </section>
          <form v-if="showGrant" class="notice form-stack" @submit.prevent="authorize">
            <label>{{t('confirmPath')}}<code>{{project.workspace}}</code><input v-model="confirmPath" autocomplete="off" :placeholder="t('workspace')"></label>
            <button class="primary" :disabled="busy || confirmPath!==project.workspace">{{t('authorize')}}</button>
          </form>
          <section v-if="grant?.authorized" class="notice">
            <div class="section-title"><h2>{{t('worktrees')}}</h2><button :disabled="worktreeLoading || busy" @click="inspectWorktrees">{{worktreeLoading?t('busy'):t('inspect')}}</button></div>
            <p class="muted">{{t('worktreeNote')}}</p>
            <div v-for="w in worktrees ?? []" :key="w.path" class="worktree-row">
              <div><b>{{w.branch?.replace(/^refs\/heads\//,'') || (w.detached?t('detached'):w.bare?'bare':'—')}}</b> <span v-if="w.current" class="pill success">{{t('currentWorktree')}}</span> <span v-if="w.locked" class="pill neutral">{{t('lockedWorktree')}}</span> <span v-if="w.prunable" class="pill neutral">{{t('prunableWorktree')}}</span></div>
              <code>{{w.path}}</code><small class="muted">{{w.head?.slice(0,12) || '—'}}</small>
            </div>
          </section>
          <div v-if="guard" class="notice"><b>{{t('guard')}} · {{short(guard.runId)}}</b><p>{{guard.workspace}}</p><p>{{t('guardNote')}}</p></div>
          <div v-if="!session" class="placeholder"><span class="placeholder-icon">◈</span><h2>{{t('selectSession')}}</h2><button :disabled="busy" class="primary" @click="showSession=true">{{t('newSession')}}</button></div>
          <template v-else>
            <section class="composer">
              <div class="section-title"><h2>{{t('input')}}</h2><span class="pill neutral">{{session.runtimeId}} · {{short(session.id)}}</span></div>
              <p class="muted">{{session.runtimeId==='stub'?t('stubNote'):t('codexNote')}}</p>
              <form @submit.prevent="submitRun">
                <textarea v-model="prompt" :placeholder="t('prompt')" rows="3" maxlength="16384" required :disabled="busy"></textarea>
                <div class="composer-bottom">
                  <label v-if="session.runtimeId==='stub'" class="inline-label">{{t('scenario')}}<select v-model="scenario"><option value="normal">{{t('normal')}}</option><option value="approval">{{t('approval')}}</option><option value="wait">{{t('wait')}}</option></select></label>
                  <button class="primary" :disabled="busy || !prompt.trim() || (session.runtimeId!=='stub' && (!grant?.authorized || !!guard))">{{t('startRun')}}</button>
                </div>
              </form>
            </section>
            <div class="run-layout">
              <section class="run-list">
                <div class="section-title"><h2>{{t('runs')}}</h2><span class="muted">{{runs.length}}</span></div>
                <p v-if="!runs.length" class="empty muted">{{t('noItems')}}</p>
                <button v-for="r in runs" :key="r.run.id" class="run-item" :class="{active:selected?.run.id===r.run.id}" :disabled="busy" @click="chooseRun(r)">
                  <span :class="['status-dot',r.run.state.toLowerCase()]"></span><span class="nav-text"><b>{{r.prompt}}</b><small>{{stateLabel(r.run.state)}} · {{short(r.run.id)}}</small><small>{{date(r.run.createdAt)}}</small></span>
                </button>
                <div class="pager"><button :disabled="busy || runOffset===0" @click="pageRuns(Math.max(0,runOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || runs.length<PAGE" @click="pageRuns(runOffset+PAGE)">{{t('next')}}</button></div>
              </section>
              <section v-if="selected" class="run-detail">
                <div class="section-title"><h2>{{t('runDetails')}}</h2><span :class="['pill',selected.run.state.toLowerCase()]">{{stateLabel(selected.run.state)}}</span></div>
                <div class="detail-meta"><code>{{selected.run.id}}</code><span>{{date(selected.run.createdAt)}}</span></div>
                <p class="task-prompt">{{selected.prompt}}</p>
                <div v-if="selected.previousRunId" class="muted">↳ {{selected.previousRunId}}</div>
                <div v-if="selected.cancellationRequestedAt && !terminal(selected.run.state)" class="notice">{{t('cancellation')}}</div>
                <div class="actions">
                  <button :disabled="busy || terminal(selected.run.state) || !!selected.cancellationRequestedAt || (selected.run.state==='PAUSED' && guard?.runId===selected.run.id)" @click="cancelRun">{{t('cancelRun')}}</button>
                  <button :disabled="busy || !['FAILED','CANCELED','PAUSED'].includes(selected.run.state) || !!guard" @click="retry">{{t('retry')}}</button>
                </div>
                <section v-if="approvals.length" class="detail-section">
                  <div class="section-title"><h3>{{t('approvals')}}</h3><span>{{approvals.length}}</span></div>
                  <article v-for="a in approvals" :key="a.id" class="approval">
                    <span class="pill neutral">{{a.status}}</span><pre>{{a.description}}</pre>
                    <div v-if="a.status==='PENDING'" class="actions"><button class="primary" :disabled="busy" @click="decide(a,true)">{{t('approve')}}</button><button :disabled="busy" @click="decide(a,false)">{{t('deny')}}</button></div>
                  </article>
                </section>
                <section class="detail-section">
                  <div class="section-title"><h3>{{t('events')}}</h3><span class="muted">{{t(connection)}} · #{{cursor}}</span></div>
                  <div class="history-tools">
                    <span class="muted">{{history?t('history'):t('latestEvents')}}</span>
                    <button :disabled="history?historyAfter===0:!events.length||events[0].sequence<=1" @click="browseHistory(history?Math.max(0,historyAfter-100):Math.max(0,(events[0]?.sequence??1)-101))">{{t('earlier')}}</button>
                    <button v-if="history" :disabled="historyAfter+100>=cursor" @click="browseHistory(historyAfter+100)">{{t('later')}}</button>
                    <button v-if="history" @click="returnLive">{{t('live')}}</button>
                    <button v-if="connection==='reconnecting'" @click="chooseRun(selected)">{{t('reload')}}</button>
                  </div>
                  <div v-if="!visibleEvents.length" class="empty muted">{{t('noItems')}}</div>
                  <article v-for="e in visibleEvents" :key="e.eventId" class="event"><div><span class="muted">#{{e.sequence}}</span><b>{{e.type}}</b><time>{{date(e.timestamp)}}</time></div><pre>{{eventText(e)}}</pre></article>
                </section>
                <section class="detail-section">
                  <div class="section-title"><h3>{{t('artifacts')}}</h3><span>{{artifacts.length}}</span></div>
                  <p class="muted">{{t('artifactNote')}}</p>
                  <p v-if="!artifacts.length" class="muted empty">{{t('noItems')}}</p>
                  <button v-for="a in artifacts" :key="a.id" class="artifact" @click="inspect(a)"><span class="nav-text"><b>{{a.name}}</b><small>{{a.provenance}} · {{a.byteCount}} B {{a.truncated?' · '+t('truncated'):''}}</small></span><span>{{t('inspect')}}</span></button>
                  <div v-if="artifact" class="artifact-preview"><div class="section-title"><b>{{artifact.name}}</b><button @click="artifact=undefined; content=''">{{t('close')}}</button></div><code class="hash">SHA-256: {{artifact.sha256}}</code><pre>{{content}}</pre></div>
                </section>
              </section>
              <div v-else class="placeholder"><span class="placeholder-icon">⌁</span><h2>{{t('selectRun')}}</h2></div>
            </div>
          </template>
        </template>
      </main>
    </div>
    <footer><span>{{system?.version??'Execvori EX'}} · {{system?.milestone??'—'}} · {{system?.storageMode??'—'}}</span><span>{{busy?t('busy'):t('localOnly')}}</span></footer>
  </div>
</template>
