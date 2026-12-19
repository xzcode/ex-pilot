<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { EVENT_TYPES, terminal } from './api'
import type { Artifact, Approval, ExecutionEvent, ManagedRun, Session } from './api'
import { remoteClient, RemoteApiError, type RemoteProject, type RemoteSession } from './remoteAccess'
import { usePreferences, formatDate as date, type MessageKey } from './preferences'
import brandIcon from '../../../assets/ex-brand/icon.png'
import PreferenceControls from './PreferenceControls.vue'
import WorkspaceIcon from './WorkspaceIcon.vue'
import ChatTranscript from './ChatTranscript.vue'
import { remoteWorkspaceMessages } from './remoteWorkspaceMessages'
import { checkedConversationContext, checkedFollowupContext, checkedTaskReceipt, definitiveTaskRejection, matchesTaskFilter, receiptPath,
  type RemoteConversationContext, type RemoteTaskFilter, type RemoteTaskReceipt, type RemoteTaskRequest } from './remoteTasks'
import type { FollowupContext } from './workbench'

const props = defineProps<{initial:RemoteSession}>()
const emit = defineEmits<{consumed:[]}>()
const {t,effective} = usePreferences()
const copy = computed(() => remoteWorkspaceMessages[effective.value])
const auth = ref<RemoteSession>(props.initial), verified = ref(props.initial.authenticated)
const pairingCode = ref(''), busy = ref(false), signingOut = ref(false), loading = ref(false), error = ref(''), notice = ref<MessageKey>()
const revealCode = ref(false), detailLoading = ref(false)
const navigationElement = ref<HTMLElement>(), detailsElement = ref<HTMLElement>()
const approvalsElement = ref<HTMLElement>(), promptElement = ref<HTMLTextAreaElement>()
type RemotePane = 'tasks'|'conversation'|'results'|'activity'
const pane = ref<RemotePane>('tasks'), viewportWidth = ref(window.innerWidth), viewportHeight = ref(window.innerHeight)
const mobile = computed(() => viewportWidth.value <= 680)
const compactViewport = computed(() => mobile.value && viewportHeight.value < 560)
const search = ref(''), taskFilter = ref<RemoteTaskFilter>('all'), atLatest = ref(true)
const composerOpen = ref(false), composerMode = ref<'start'|'follow-up'>('start'), draft = ref('')
const followup = ref<FollowupContext>(), followupReviewed = ref(false), followupLoading = ref(false)
const pendingTask = ref<RemoteTaskRequest>(), submissionMessage = ref(''), artifactLoading = ref(false)
const conversationContexts = ref<Record<string,RemoteConversationContext>>({})
let pendingProject:RemoteProject | undefined
const drafts = new Map<string,string>(), readingPositions = new Map<string,number>()
let draftKey = '', composerEpoch = 0, routeEpoch = 0
const routeOwner = crypto.randomUUID()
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
const canCreate = computed(() => canOperate.value && device.value?.allowTaskCreation === true)
const canStart = computed(() => canCreate.value && !!session.value && !engineeringReadOnly.value)
const canFollowup = computed(() => canStart.value && run.value?.run.state === 'SUCCEEDED'
  && !['stub','remote','engineering'].includes(session.value?.runtimeId ?? ''))
const canSubmit = computed(() => canStart.value && !busy.value && !pendingTask.value && !!draft.value.trim()
  && draft.value.length <= 16384 && (composerMode.value === 'start'
    || (!!followup.value && followupReviewed.value && followup.value.sourceRunId === run.value?.run.id
      && followup.value.sourceSessionId === session.value?.id)))
const pending = computed(() => approvals.value.filter(a => a.status === 'PENDING'))
const visibleEvents = computed(() => earlier.value ?? events.value)
const filteredRuns = computed(() => {
  const needle = search.value.trim().toLocaleLowerCase()
  return runs.value.filter(item => matchesTaskFilter(item.run.state,taskFilter.value)
    && (!needle || (displayPrompt(item) + '\n' + item.run.id).toLocaleLowerCase().includes(needle)))
})
const taskCounts = computed(() => ({all:runs.value.length,
  active:runs.value.filter(item => matchesTaskFilter(item.run.state,'active')).length,
  attention:runs.value.filter(item => matchesTaskFilter(item.run.state,'attention')).length,
  finished:runs.value.filter(item => matchesTaskFilter(item.run.state,'finished')).length}))
const filterOptions:RemoteTaskFilter[] = ['all','active','attention','finished']
const paneOptions:{id:RemotePane;icon:string}[] = [
  {id:'tasks',icon:'sidebar'},{id:'conversation',icon:'chat'},{id:'results',icon:'file'},{id:'activity',icon:'activity'}
]
const streamLabel = computed(() => copy.value[connection.value === 'closed' ? 'sessionComplete'
  : connection.value === 'connected' ? 'live' : connection.value])
const PAGE = 30, EVENT_PAGE = 100
let authEpoch = 0, navigationEpoch = 0, runEpoch = 0, artifactEpoch = 0, historyEpoch = 0
let projectRequest = 0, sessionRequest = 0, runRequest = 0, detailRequest = 0, disposed = false, checking = false, ticking = false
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
function displayPrompt(attempt:ManagedRun) {
  return conversationContexts.value[attempt.run.id]?.userPrompt
    ?? (attempt.previousRunId ? copy.value.conversationLoading : attempt.prompt)
}
async function loadConversationContexts(values:ManagedRun[],epoch:number,navigation:number,valid:()=>boolean) {
  const needed = values.filter(item => item.previousRunId && !conversationContexts.value[item.run.id])
  let index = 0
  // Read at most three metadata records concurrently; one page never creates an unbounded fan-out.
  await Promise.all(Array.from({length:Math.min(3,needed.length)},async () => {
    while (index < needed.length && current(epoch) && navigation === navigationEpoch && valid()) {
      const item = needed[index++]
      const context = checkedConversationContext(await client.get('/runs/' + item.run.id + '/conversation-context',abort.signal),item)
      if (!current(epoch) || navigation !== navigationEpoch || !valid()) return
      conversationContexts.value[item.run.id] = context
    }
  }))
}
function closeStream() { source?.close(); source = undefined }
function focusSection(element:HTMLElement|undefined) {
  if (!element) return
  element.focus({preventScroll:true})
  element.scrollIntoView({block:'start',behavior:'auto'})
}
function readingKey(view = pane.value) { return (run.value?.run.id ?? session.value?.id ?? '') + ':' + view }
function rememberPosition() {
  const element = pane.value === 'tasks' ? navigationElement.value : detailsElement.value
  if (element) readingPositions.set(readingKey(),element.scrollTop)
}
function rememberDraft() { if (auth.value.authenticated && draftKey) drafts.set(draftKey,draft.value) }
function closeComposer() {
  rememberDraft(); ++composerEpoch; composerOpen.value = false; followup.value = undefined
  followupReviewed.value = false; followupLoading.value = false; draft.value = ''; draftKey = ''
}
function setRoute(view:RemotePane,replace = false) {
  if (!mobile.value) return
  try {
    const value = {...history.state,exPilotRemote:routeOwner,view,epoch:routeEpoch}
    if (replace) history.replaceState(value,'',location.href)
    else history.pushState(value,'',location.href)
  } catch { /* Navigation still works when the embedding browser does not retain history. */ }
}
async function showPane(view:RemotePane,push = true) {
  if (!verified.value || (view === 'conversation' && !run.value && !composerOpen.value)
      || (['results','activity'].includes(view) && !run.value)) return
  rememberPosition()
  if (view !== pane.value && push) setRoute(view)
  pane.value = view; followupReviewed.value = false
  const epoch = authEpoch, navigation = navigationEpoch, selected = runEpoch
  await nextTick()
  if (!current(epoch) || navigation !== navigationEpoch || selected !== runEpoch || pane.value !== view) return
  const element = view === 'tasks' ? navigationElement.value : detailsElement.value
  if (element) element.scrollTop = readingPositions.get(readingKey(view)) ?? 0
  observeReading()
}
function routeBack(event:PopStateEvent) {
  if (!verified.value) return
  const value = event.state
  const target = value?.exPilotRemote === routeOwner && value.epoch === routeEpoch
    && paneOptions.some(item => item.id === value.view) ? value.view as RemotePane : 'tasks'
  void showPane(target,false)
}
function resetRoute() { ++routeEpoch; pane.value = 'tasks'; setRoute('tasks',true) }
function measureViewport() {
  viewportWidth.value = window.innerWidth
  const visual = window.visualViewport
  viewportHeight.value = visual && Math.abs(visual.scale-1) < .01 ? Math.round(visual.height) : window.innerHeight
}
function observeReading() {
  const element = detailsElement.value
  if (element) atLatest.value = element.scrollHeight-element.scrollTop-element.clientHeight < 64
}
function jumpLatest() {
  const element = detailsElement.value
  if (run.value && element && pane.value === 'conversation') { element.scrollTop = element.scrollHeight; atLatest.value = true }
}
async function reviewApprovals() {
  const epoch = authEpoch, selected = runEpoch
  await showPane('conversation')
  if (current(epoch) && selected === runEpoch && verified.value) focusSection(approvalsElement.value)
}
async function openNewTask() {
  if (!canStart.value || busy.value || pendingTask.value || !session.value) return
  closeComposer(); composerMode.value = 'start'; draftKey = 'start:' + session.value.id
  draft.value = drafts.get(draftKey) ?? ''; composerOpen.value = true
  const epoch = authEpoch, navigation = navigationEpoch, selected = runEpoch
  await showPane('conversation')
  await nextTick()
  if (current(epoch) && navigation === navigationEpoch && selected === runEpoch && !document.hidden)
    promptElement.value?.focus()
}
async function prepareFollowup() {
  if (!canFollowup.value || busy.value || pendingTask.value || followupLoading.value || !run.value || !session.value) return
  closeComposer(); followupLoading.value = true; error.value = ''
  const epoch = authEpoch, selected = runEpoch, request = ++composerEpoch, sourceId = run.value.run.id, selectedSession = session.value
  try {
    const value = checkedFollowupContext(await client.get('/runs/' + sourceId + '/follow-up-context',abort.signal),sourceId,selectedSession)
    if (!current(epoch) || selected !== runEpoch || request !== composerEpoch) return
    composerMode.value = 'follow-up'; followup.value = value; followupReviewed.value = false
    draftKey = 'follow-up:' + sourceId; draft.value = drafts.get(draftKey) ?? ''; composerOpen.value = true
    await showPane('conversation')
  } catch(e) { if (current(epoch) && selected === runEpoch && request === composerEpoch) error.value = message(e) }
  finally { if (current(epoch) && selected === runEpoch && request === composerEpoch) followupLoading.value = false }
}
async function acceptTaskReceipt(receipt:RemoteTaskReceipt, request:RemoteTaskRequest, epoch:number) {
  if (!current(epoch) || !receipt.found || !receipt.attempt || !receipt.session) return
  const created = receipt.attempt, selectedSession = receipt.session
  const origin = pendingProject
  if (!origin || origin.id !== request.projectId) throw new Error(copy.value.receiptMismatch)
  conversationContexts.value[created.run.id] = {runId:created.run.id,userPrompt:request.prompt,
    sourceRunId:request.operation === 'follow-up' ? request.targetId : null,contextSha256:request.contextSha256}
  pendingTask.value = undefined; drafts.delete(request.operation + ':' + request.targetId)
  pendingProject = undefined
  draft.value = ''; draftKey = ''; closeComposer(); submissionMessage.value = copy.value.taskCreated
  ++navigationEpoch; ++sessionRequest; ++runRequest
  project.value = origin; session.value = selectedSession; sessionOffset.value = 0; runOffset.value = 0; search.value = ''; taskFilter.value = 'all'
  sessions.value = sessions.value.filter(item => item.projectId === origin.id)
  if (!sessions.value.some(item => item.id === selectedSession.id)) sessions.value = [selectedSession,...sessions.value].slice(0,PAGE)
  runs.value = [created]; resetRoute()
  await chooseRun(created,true)
  if (current(epoch) && session.value?.id === selectedSession.id) {
    try { await Promise.all([loadSessions(0),loadRuns(0)]) } catch(e) { if (current(epoch)) error.value = message(e) }
  }
}
async function submitTask() {
  if (!canSubmit.value || !session.value || !project.value) return
  const context = composerMode.value === 'follow-up' ? followup.value : undefined
  const request:RemoteTaskRequest = {
    requestId:crypto.randomUUID(),operation:composerMode.value,targetId:context?.sourceRunId ?? session.value.id,
    projectId:project.value.id,sessionId:session.value.id,runtimeId:session.value.runtimeId,
    prompt:draft.value,contextSha256:context?.sha256 ?? null
  }
  const epoch = authEpoch
  pendingTask.value = request; pendingProject = {...project.value}; busy.value = true; error.value = ''; submissionMessage.value = ''
  try {
    const path = context ? '/runs/' + context.sourceRunId + '/follow-up' : '/tasks'
    const body = context ? {prompt:request.prompt,contextSha256:request.contextSha256,requestId:request.requestId}
      : {sessionId:request.sessionId,prompt:request.prompt,requestId:request.requestId}
    const receipt = checkedTaskReceipt(await client.post(path,body,abort.signal),request)
    if (!current(epoch)) return
    if (!receipt.found) { submissionMessage.value = copy.value.receiptMissing; return }
    await acceptTaskReceipt(receipt,request,epoch)
  } catch(e) {
    if (!current(epoch)) return
    if (definitiveTaskRejection(e)) { pendingTask.value = undefined; pendingProject = undefined; error.value = message(e) }
    else error.value = e instanceof RemoteApiError ? e.message : copy.value.receiptMismatch
  } finally { if (current(epoch)) busy.value = false }
}
async function resolveTask() {
  if (!pendingTask.value || busy.value || !verified.value) return
  const request = pendingTask.value, epoch = authEpoch
  busy.value = true; error.value = ''; submissionMessage.value = ''
  try {
    const receipt = checkedTaskReceipt(await client.get(receiptPath(request),abort.signal),request)
    if (!current(epoch) || pendingTask.value?.requestId !== request.requestId) return
    if (!receipt.found) { submissionMessage.value = copy.value.receiptMissing; return }
    await acceptTaskReceipt(receipt,request,epoch)
  } catch(e) { if (current(epoch)) error.value = message(e) }
  finally { if (current(epoch)) busy.value = false }
}
function composerKey(event:KeyboardEvent) {
  if (event.key === 'Enter' && (event.ctrlKey || event.metaKey) && !event.isComposing) {
    event.preventDefault(); if (canSubmit.value) void submitTask()
  }
}
function clearRun() {
  rememberPosition(); closeComposer()
  ++runEpoch; ++detailRequest; ++artifactEpoch; ++historyEpoch; closeStream(); streamComplete = false
  run.value = undefined; approvals.value = []; artifacts.value = []; artifact.value = undefined; content.value = ''
  events.value = []; earlier.value = null; historyAfter.value = 0; cursor.value = 0; connection.value = 'closed'
  detailLoading.value = false; artifactLoading.value = false; atLatest.value = true
}
function clearSelections() {
  ++navigationEpoch; ++projectRequest; ++sessionRequest; ++runRequest
  projects.value = []; sessions.value = []; runs.value = []; project.value = undefined; session.value = undefined
  projectOffset.value = 0; sessionOffset.value = 0; runOffset.value = 0; clearRun()
  drafts.clear(); readingPositions.clear(); pendingTask.value = undefined; submissionMessage.value = ''
  pendingProject = undefined; conversationContexts.value = {}
  search.value = ''; taskFilter.value = 'all'; resetRoute()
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
  if (current(epoch) && navigation === navigationEpoch && request === runRequest && session.value?.id === target) {
    runs.value = values; runOffset.value = offset
    const retained = new Set(values.map(item => item.run.id))
    if (run.value) retained.add(run.value.run.id)
    conversationContexts.value = Object.fromEntries(Object.entries(conversationContexts.value).filter(([id]) => retained.has(id)))
    await loadConversationContexts(values,epoch,navigation,() => request === runRequest && session.value?.id === target)
  }
}
async function chooseProject(value:RemoteProject) {
  if (busy.value || !verified.value) return
  ++navigationEpoch; project.value = value; sessions.value = []; session.value = undefined; runs.value = []
  sessionOffset.value = 0; runOffset.value = 0; clearRun(); error.value = ''
  search.value = ''; taskFilter.value = 'all'; resetRoute()
  const epoch = authEpoch
  try { await loadSessions(0) } catch(e) { if (current(epoch)) error.value = message(e) }
}
async function chooseSession(value:Session) {
  if (busy.value || !verified.value) return
  ++navigationEpoch; session.value = value; runs.value = []; runOffset.value = 0; clearRun(); error.value = ''
  search.value = ''; taskFilter.value = 'all'; resetRoute()
  const epoch = authEpoch
  try { await loadRuns(0) } catch(e) { if (current(epoch)) error.value = message(e) }
}
async function details(id:string, epoch:number, selectedEpoch:number) {
  const navigation = navigationEpoch, request = ++detailRequest
  const [value,a,f] = await Promise.all([
    client.get<ManagedRun>('/runs/' + id,abort.signal), client.get<Approval[]>('/runs/' + id + '/approvals',abort.signal),
    client.get<Artifact[]>('/runs/' + id + '/artifacts',abort.signal)
  ])
  if (!current(epoch) || selectedEpoch !== runEpoch || request !== detailRequest || run.value?.run.id !== id) return
  if (value.run.id !== id || value.run.sessionId !== session.value?.id
      || a.some(item => item.runId !== id) || f.some(item => item.runId !== id)) throw new Error('Task detail identity could not be verified')
  run.value = value; approvals.value = a; artifacts.value = f
  const index = runs.value.findIndex(item => item.run.id === id)
  if (index >= 0) runs.value[index] = value
  await loadConversationContexts([value],epoch,navigation,() => selectedEpoch === runEpoch && request === detailRequest && run.value?.run.id === id)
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
async function chooseRun(value:ManagedRun,confirmedSubmission = false) {
  if (!auth.value.authenticated || (!confirmedSubmission && (busy.value || !verified.value))) return
  const origin = document.activeElement
  clearRun(); run.value = value; error.value = ''; detailLoading.value = true
  resetRoute()
  const epoch = authEpoch, selectedEpoch = runEpoch, id = value.run.id
  try {
    const [page] = await Promise.all([
      client.get<{events:ExecutionEvent[];terminal:boolean;lastSequence:number}>('/runs/' + id + '/events?after=0&limit=' + EVENT_PAGE,abort.signal),
      details(id,epoch,selectedEpoch)
    ])
    if (!current(epoch) || selectedEpoch !== runEpoch) return
    if (page.events.some((item,index) => item.runId !== id || item.sequence !== index+1)) throw new Error('Invalid event page identity')
    events.value = page.events.map(compact); cursor.value = page.events.at(-1)?.sequence ?? 0
    if (page.terminal && cursor.value >= page.lastSequence) { streamComplete = true; connection.value = 'closed' }
    else if (verified.value && !document.hidden) subscribe(id,epoch,selectedEpoch)
    else connection.value = 'reconnecting'
    if (verified.value) await showPane('conversation')
    await nextTick()
    if (current(epoch) && selectedEpoch === runEpoch && verified.value && !document.hidden && document.activeElement === origin && mobile.value)
      detailsElement.value?.focus({preventScroll:true})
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
  artifact.value = value; content.value = ''; artifactLoading.value = true
  try {
    const text = await client.text('/runs/' + id + '/artifacts/' + value.id + '/content',abort.signal)
    if (current(epoch) && selectedEpoch === runEpoch && request === artifactEpoch) content.value = text
  } catch(e) { if (current(epoch) && selectedEpoch === runEpoch) error.value = message(e) }
  finally { if (current(epoch) && selectedEpoch === runEpoch && request === artifactEpoch) artifactLoading.value = false }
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
  const epoch = authEpoch, oldId = device.value?.id, restoring = !verified.value
  try {
    const value = await client.session(abort.signal)
    if (!current(epoch) || !value.authenticated) return false
    if (oldId !== value.device.id) clearSelections()
    auth.value = value; verified.value = true
    if (notice.value === 'accessAuthOffline') notice.value = undefined
    if (!source && run.value && !streamComplete) subscribe(run.value.run.id,epoch,runEpoch)
    if (restoring) {
      const navigation = navigationEpoch, selected = runEpoch, view = pane.value
      await nextTick()
      if (current(epoch) && navigation === navigationEpoch && selected === runEpoch && view === pane.value && !document.hidden) {
        const element = view === 'tasks' ? navigationElement.value : detailsElement.value
        if (element) element.scrollTop = readingPositions.get(readingKey(view)) ?? 0
        observeReading()
      }
    }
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
  if (document.hidden) { rememberPosition(); followupReviewed.value = false; closeStream(); verified.value = false }
  else void refresh()
}
function focused() { followupReviewed.value = false; void refresh() }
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
  measureViewport(); setRoute('tasks',true)
  if (auth.value.authenticated) void refresh()
  timer = setInterval(() => void tick(),1500)
  document.addEventListener('visibilitychange',visibility)
  window.addEventListener('pagehide',leaving); window.addEventListener('pageshow',returning)
  window.addEventListener('popstate',routeBack); window.addEventListener('resize',measureViewport); window.addEventListener('focus',focused)
  window.visualViewport?.addEventListener('resize',measureViewport)
})
watch(cursor,async () => {
  if (!atLatest.value || pane.value !== 'conversation' || !run.value) return
  const epoch = authEpoch, selected = runEpoch
  await nextTick()
  if (current(epoch) && selected === runEpoch && atLatest.value && !document.hidden) jumpLatest()
})
onUnmounted(() => {
  disposed = true; ++authEpoch; abort.abort(); closeStream(); client.forget(); pairingCode.value = ''; clearSelections()
  if (timer) clearInterval(timer)
  document.removeEventListener('visibilitychange',visibility)
  window.removeEventListener('pagehide',leaving); window.removeEventListener('pageshow',returning)
  window.removeEventListener('popstate',routeBack); window.removeEventListener('resize',measureViewport); window.removeEventListener('focus',focused)
  window.visualViewport?.removeEventListener('resize',measureViewport)
})
</script>


<template>
  <div class="app remote-console remote-app" :class="{'remote-compact':compactViewport}" :data-pane="pane" :style="{'--remote-height':viewportHeight+'px'}">
    <a class="skip-link" href="#remote-content">{{t('skipContent')}}</a>
    <header class="topbar remote-topbar">
      <div class="brand"><img class="brand-icon" :src="brandIcon" width="34" height="34" alt=""><div><h1>EX Pilot</h1><p>{{copy.title}}</p></div></div>
      <div class="top-tools"><details v-if="compactViewport" class="remote-preference-menu"><summary><WorkspaceIcon name="palette" :size="16"/>{{copy.settings}}</summary><div><PreferenceControls compact /></div></details><PreferenceControls v-else compact /><button v-if="device" class="remote-signout" :disabled="busy || signingOut" @click="signOut">{{t('accessSignOut')}}</button></div>
    </header>
    <div v-if="error" class="error remote-error" role="alert"><span>{{error}}</span><button :aria-label="t('close')" @click="error=''"><WorkspaceIcon name="close" :size="16"/></button></div>
    <p v-if="notice" class="notice remote-notice" role="status">{{t(notice)}}</p>
    <main v-if="!device" id="remote-content" class="remote-pair" tabindex="-1">
      <div class="remote-pair-mark" aria-hidden="true"><WorkspaceIcon name="shield" :size="26"/></div>
      <div class="remote-pair-heading"><span class="remote-eyebrow">{{copy.title}}</span><h2>{{t('accessPairTitle')}}</h2><p class="muted">{{t('accessPairHint')}}</p></div>
      <form class="form-stack" :aria-busy="busy || signingOut" @submit.prevent="connect">
        <label for="remote-pair-code">{{t('accessCode')}}</label>
        <div class="remote-code-input"><input id="remote-pair-code" v-model="pairingCode" :type="revealCode?'text':'password'" maxlength="256" autocomplete="off" autocapitalize="off" spellcheck="false" required :disabled="busy || signingOut" aria-describedby="remote-pair-help"><button type="button" :disabled="busy || signingOut" :aria-pressed="revealCode" @click="revealCode=!revealCode">{{revealCode?t('accessHide'):t('accessShowCode')}}</button></div>
        <button class="primary" :disabled="busy || signingOut || !pairingCode.trim()"><WorkspaceIcon name="globe" :size="17"/>{{busy || signingOut?t('busy'):t('accessConnect')}}</button>
      </form>
      <p id="remote-pair-help" class="remote-pair-help"><WorkspaceIcon name="info" :size="16"/><span>{{t('accessRequestFresh')}}</span></p>
    </main>
    <template v-else>
      <section class="remote-device" :data-device="device.id">
        <div class="remote-device-identity"><span class="remote-device-mark"><WorkspaceIcon name="monitor" :size="19"/></span><div><h2>{{device.name}}</h2><span class="remote-online" :class="{offline:!verified}" :title="copy.connectionNote"><i aria-hidden="true"></i>{{verified?copy.connected:copy.offline}}</span></div></div>
        <details class="remote-access-summary"><summary><WorkspaceIcon name="shield" :size="15"/>{{copy.deviceDetails}}</summary><div class="remote-access-popover"><p class="remote-permission" :data-role="device.role">{{device.role==='VIEWER'?t('accessReadOnly'):t('accessCanOperate')}}</p><p>{{device.allowTaskCreation?copy.createEnabled:copy.createDisabled}}</p><p v-if="!device.allowTaskCreation" class="muted">{{copy.createHint}}</p><p class="muted">{{t('accessSessionExpires')}} <time :datetime="auth.authenticated?auth.expiresAt:undefined">{{date(auth.authenticated?auth.expiresAt:undefined)}}</time></p></div></details>
        <button class="remote-refresh" :disabled="busy || loading" @click="refresh"><WorkspaceIcon name="refresh" :size="16"/><span>{{loading?t('busy'):t('refresh')}}</span></button>
      </section>
      <section v-if="pendingTask" class="remote-pending-submission" aria-live="polite" :data-request="pendingTask.requestId">
        <div><b>{{copy.submissionPending}}</b><p>{{copy.submissionPendingHint}}</p><details><summary>{{copy.receiptId}}</summary><code>{{pendingTask.requestId}}</code></details></div>
        <button :disabled="busy || !verified" @click="resolveTask">{{busy?copy.receiptChecking:copy.receiptCheck}}</button>
      </section>
      <p v-if="submissionMessage" class="remote-submission-message" role="status">{{submissionMessage}}</p>
      <div v-if="!verified" class="placeholder remote-offline" role="status"><WorkspaceIcon name="globe" :size="32"/><h2>{{copy.offline}}</h2><p>{{t('accessAuthOffline')}}</p><button :disabled="busy || loading" @click="refresh">{{t('accessReconnect')}}</button></div>
      <main v-else id="remote-content" class="remote-workspace" tabindex="-1">
        <aside ref="navigationElement" class="remote-navigation" tabindex="-1" :aria-label="t('accessNavigation')">
          <div class="remote-navigation-heading"><h2>{{copy.tasks}}</h2><button class="primary remote-new-task" :disabled="!canStart || busy || !!pendingTask" :title="canCreate?copy.selectSession:copy.createDisabled" @click="openNewTask"><WorkspaceIcon name="plus" :size="16"/>{{copy.newTask}}</button></div>
          <div class="remote-selection-grid">
            <section class="access-card remote-projects"><div class="section-title"><h3>{{t('projects')}}</h3><span class="muted">{{device.projectIds.length}}</span></div>
              <p v-if="!projects.length" class="muted">{{t('noItems')}}</p>
              <div class="remote-choice-list"><button v-for="item in projects" :key="item.id" class="nav-item" :class="{active:project?.id===item.id}" :aria-current="project?.id===item.id?'true':undefined" :data-project="item.id" :disabled="busy" @click="chooseProject(item)"><WorkspaceIcon name="folder" :size="16"/><span class="nav-text"><b>{{item.name}}</b></span><WorkspaceIcon v-if="project?.id===item.id" name="check" :size="14"/></button></div>
              <div class="pager"><button :disabled="busy || projectOffset===0" @click="page('projects',Math.max(0,projectOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || projects.length<PAGE" @click="page('projects',projectOffset+PAGE)">{{t('next')}}</button></div>
            </section>
            <section class="access-card remote-sessions"><h3>{{t('sessions')}}</h3><p v-if="!project" class="muted empty">{{t('accessSelectProject')}}</p><p v-else-if="!sessions.length" class="muted empty">{{t('noItems')}}</p>
              <div class="remote-choice-list"><button v-for="item in sessions" :key="item.id" class="nav-item" :class="{active:session?.id===item.id}" :aria-current="session?.id===item.id?'true':undefined" :data-session="item.id" :disabled="busy" @click="chooseSession(item)"><WorkspaceIcon name="chat" :size="16"/><span class="nav-text"><b>{{item.runtimeId==='stub'?t('workspaceSimulation'):item.runtimeId==='ex-agent-api'?'EX Agent':item.runtimeId}}</b><small>{{short(item.id)}} · {{date(item.createdAt)}}</small></span></button></div>
              <div v-if="project" class="pager"><button :disabled="busy || sessionOffset===0" @click="page('sessions',Math.max(0,sessionOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || sessions.length<PAGE" @click="page('sessions',sessionOffset+PAGE)">{{t('next')}}</button></div>
            </section>
          </div>
          <section class="remote-runs" :aria-label="copy.taskPage"><div class="remote-task-tools"><label class="remote-search"><WorkspaceIcon name="search" :size="16"/><input v-model="search" :aria-label="copy.taskSearch" :placeholder="copy.taskSearchPlaceholder" maxlength="256" :disabled="!session" @keydown.esc="search=''"><button v-if="search" :aria-label="copy.clearSearch" @click="search=''"><WorkspaceIcon name="close" :size="14"/></button></label>
              <nav class="remote-filters" :aria-label="copy.taskFilters"><button v-for="filter in filterOptions" :key="filter" :aria-pressed="taskFilter===filter" :class="{active:taskFilter===filter}" :disabled="!session" :title="filter==='attention'?copy.attentionHint:undefined" @click="taskFilter=filter">{{copy[filter]}}<span>{{taskCounts[filter]}}</span></button></nav>
              <p v-if="session" class="remote-page-scope">{{copy.pageScope}}</p>
            </div>
            <p v-if="!session" class="muted empty remote-list-empty">{{t('accessSelectSession')}}</p><p v-else-if="!runs.length" class="muted empty remote-list-empty">{{t('noItems')}}</p>
            <div v-else-if="!filteredRuns.length" class="remote-list-empty"><p>{{copy.noMatches}}</p><button @click="search='';taskFilter='all'">{{copy.resetFilters}}</button></div>
            <button v-for="item in filteredRuns" :key="item.run.id" class="run-item" :class="{active:run?.run.id===item.run.id}" :aria-current="run?.run.id===item.run.id?'true':undefined" :data-run="item.run.id" :data-state="item.run.state" :disabled="busy" @click="chooseRun(item)"><span :class="['status-dot',item.run.state.toLowerCase()]"></span><span class="nav-text"><b>{{engineeringReadOnly?t('engineeringRunLabel'):displayPrompt(item)}}</b><small>{{state(item.run.state)}} · {{date(item.run.updatedAt ?? item.run.createdAt)}}</small></span><WorkspaceIcon name="chevron" :size="14"/></button>
            <div v-if="session" class="pager"><button :disabled="busy || runOffset===0" @click="page('runs',Math.max(0,runOffset-PAGE))">{{t('prev')}}</button><span>{{Math.floor(runOffset/PAGE)+1}}</span><button :disabled="busy || runs.length<PAGE" @click="page('runs',runOffset+PAGE)">{{t('next')}}</button></div>
          </section>
        </aside>
        <section class="remote-detail-shell" :class="{'run-detail':!!run,'remote-run-detail':!!run,'is-composing':composerOpen&&pane==='conversation'}" :data-run="run?.run.id" :data-state="run?.run.state" :aria-busy="detailLoading" :aria-label="run?t('runDetails'):copy.conversation">
          <header class="remote-run-header"><div class="remote-task-location"><button type="button" class="remote-back-to-list" @click="showPane('tasks')"><WorkspaceIcon name="sidebar" :size="15"/>{{copy.backTasks}}</button><span>{{project?.name ?? copy.title}}</span><template v-if="session"><WorkspaceIcon name="chevron" :size="12"/><code :title="session.runtimeId">{{session.runtimeId==='ex-agent-api'?'EX Agent':session.runtimeId}}</code></template></div>
            <div class="remote-current-heading"><h2>{{run?copy.currentTask:composerOpen?copy.newTask:copy.conversation}}</h2><span v-if="run" :class="['pill',run.run.state.toLowerCase()]">{{state(run.run.state)}}</span></div>
            <div v-if="run" class="remote-run-information"><span class="remote-stream" :data-connection="connection"><i aria-hidden="true"></i>{{streamLabel}}</span><details class="remote-identity"><summary>{{copy.taskIdentity}}</summary><div><code>{{run.run.id}}</code><time>{{date(run.run.createdAt)}}</time></div></details></div>
            <div v-if="run" class="remote-run-actions"><button v-if="pending.length" class="remote-approval-shortcut" @click="reviewApprovals"><WorkspaceIcon name="shield" :size="15"/>{{copy.approvals}}<b>{{pending.length}}</b></button><span v-if="run.cancellationRequestedAt" class="muted">{{t('cancellation')}}</span><button v-if="canOperateRun && !terminal(run.run.state)" :disabled="busy || !!run.cancellationRequestedAt" @click="operate('/runs/'+run.run.id+'/cancel',{},'accessConfirmCancel')">{{t('cancelRun')}}</button><button v-if="canFollowup" :disabled="busy || !!pendingTask || followupLoading" @click="prepareFollowup">{{followupLoading?copy.followupLoading:copy.followup}}</button></div>
            <nav v-if="run" class="remote-detail-tabs" :aria-label="copy.navigation"><button v-for="tab in paneOptions.slice(1)" :key="tab.id" :aria-current="pane===tab.id?'page':undefined" :class="{active:pane===tab.id}" @click="showPane(tab.id)"><WorkspaceIcon :name="tab.icon" :size="15"/>{{copy[tab.id]}}<small v-if="tab.id==='results'&&artifacts.length">{{artifacts.length}}</small></button></nav>
          </header>
          <div ref="detailsElement" class="remote-detail-scroll" tabindex="-1" @scroll="observeReading">
            <section v-show="pane==='conversation' || pane==='tasks'" class="remote-conversation">
              <p v-if="engineeringReadOnly" class="notice remote-engineering-note">{{t('engineeringRemoteReadOnly')}}</p>
              <section v-if="run&&pending.length" ref="approvalsElement" class="detail-section remote-approvals" tabindex="-1"><div class="section-title"><h3>{{t('accessPending')}}</h3><span class="pill">{{pending.length}}</span></div>
                <article v-for="item in pending" :key="item.id" class="approval" :data-approval="item.id"><pre tabindex="0">{{item.description}}</pre><small class="muted">{{date(item.createdAt)}}</small><div v-if="canOperateRun" class="actions"><button class="primary" :disabled="busy" @click="operate('/approvals/'+item.id+'/decision',{approved:true},'accessConfirmApprove')">{{t('approve')}}</button><button :disabled="busy" @click="operate('/approvals/'+item.id+'/decision',{approved:false},'accessConfirmDeny')">{{t('deny')}}</button></div><p v-else class="muted">{{t('accessReadOnly')}}</p></article>
              </section>
              <ChatTranscript v-if="run&&!engineeringReadOnly" :key="run.run.id" :events="events" :run-id="run.run.id" :prompt="displayPrompt(run)" :state="run.run.state" :windowed="(events[0]?.sequence ?? 1)>1" :cancellation-requested="!!run.cancellationRequestedAt"/>
              <div v-else-if="!run&&!composerOpen" class="remote-welcome"><span class="remote-welcome-icon"><WorkspaceIcon name="chat" :size="32"/></span><h2>{{canStart?copy.newTaskReady:copy.chooseTask}}</h2><p>{{copy.emptyConversation}}</p><button v-if="canStart" class="primary" :disabled="busy || !!pendingTask" @click="openNewTask"><WorkspaceIcon name="plus" :size="16"/>{{copy.newTask}}</button><p v-else-if="!canCreate" class="muted">{{copy.readOnly}}</p><p v-else class="muted">{{copy.selectSession}}</p></div>
            </section>
            <section v-show="pane==='results'" class="detail-section remote-artifacts"><div class="remote-panel-heading"><h3>{{copy.outputs}}</h3><p>{{copy.outputsHint}}</p></div><p v-if="!artifacts.length" class="muted empty">{{copy.noOutputs}}</p>
              <button v-for="item in artifacts" :key="item.id" class="artifact" :data-artifact="item.id" @click="inspect(item)"><WorkspaceIcon name="file" :size="20"/><span class="nav-text"><b>{{item.name}}</b><small>{{item.byteCount.toLocaleString()}} B · {{item.provenance}}</small></span><span>{{copy.preview}}</span></button>
              <article v-if="artifact" class="artifact-preview"><div class="section-title"><b>{{artifact.name}}</b><button class="small" :aria-label="copy.closePreview" @click="artifact=undefined;content='';++artifactEpoch;artifactLoading=false"><WorkspaceIcon name="close" :size="15"/></button></div><code class="hash">SHA-256 {{artifact.sha256}}</code><p v-if="artifact.truncated" class="notice">{{copy.outputTruncated}}</p><p v-if="artifactLoading" class="muted">{{copy.previewLoading}}</p><pre v-else tabindex="0">{{content}}</pre></article>
            </section>
            <section v-show="pane==='activity'" class="detail-section remote-events"><div class="remote-panel-heading"><h3>{{t('accessEvents')}}</h3><p>{{copy.activityHint}}</p></div>
              <div class="history-tools"><span class="muted">{{earlier?t('accessHistory'):t('latestEvents')}}</span><button v-if="earlier" :disabled="historyAfter===0" @click="loadHistory(Math.max(0,historyAfter-EVENT_PAGE))">{{t('earlier')}}</button><button v-if="earlier" :disabled="earlier.length<EVENT_PAGE" @click="loadHistory(historyAfter+EVENT_PAGE)">{{t('later')}}</button><button v-if="earlier" @click="earlier=null;++historyEpoch">{{t('live')}}</button><button v-else @click="loadHistory(0)">{{t('accessEarlier')}}</button></div>
              <p v-if="!visibleEvents.length" class="muted empty">{{t('noItems')}}</p><article v-for="item in visibleEvents" :key="item.eventId" class="event" :data-sequence="item.sequence"><div><b>#{{item.sequence}}</b><span>{{item.type}}</span><time>{{date(item.timestamp)}}</time></div><pre tabindex="0">{{eventText(item)}}</pre></article><p class="muted">{{t('accessEventPreview')}}</p>
            </section>
          </div>
          <button v-if="run&&pane==='conversation'&&!atLatest" class="remote-jump-latest" @click="jumpLatest"><WorkspaceIcon name="down" :size="14"/>{{copy.latest}}</button>
          <form v-if="composerOpen" v-show="pane==='conversation'" class="remote-composer" :data-operation="composerMode" :aria-busy="busy" @submit.prevent="submitTask">
            <div class="remote-composer-heading"><div><h3>{{composerMode==='start'?copy.independentTask:copy.followupTitle}}</h3><p>{{composerMode==='start'?copy.independentHint:copy.followupHint}}</p></div><button type="button" :aria-label="copy.closeComposer" :disabled="busy || !!pendingTask" @click="closeComposer"><WorkspaceIcon name="close" :size="16"/></button></div>
            <div class="remote-bound-session"><span>{{copy.boundAgent}}</span><b>{{session?.runtimeId}}</b><small>{{short(session?.id ?? '')}}</small></div>
            <template v-if="composerMode==='follow-up'&&followup"><div class="remote-followup-context"><h4>{{copy.context}}</h4><pre tabindex="0">{{followup.context}}</pre><p class="remote-context-fingerprint">{{copy.contextHash}} · {{followup.characterCount.toLocaleString()}} {{copy.draftCount}}<code class="hash">{{followup.sha256}}</code></p></div><label class="checkbox-label remote-context-review"><input v-model="followupReviewed" type="checkbox" :disabled="busy || !!pendingTask">{{copy.contextReviewed}}</label></template>
            <label class="remote-draft-label" for="remote-task-draft">{{composerMode==='start'?copy.taskPrompt:copy.followupPrompt}}</label><textarea id="remote-task-draft" ref="promptElement" v-model="draft" rows="3" maxlength="16384" required :placeholder="composerMode==='start'?copy.taskPlaceholder:copy.followupPlaceholder" :disabled="busy || !!pendingTask" @keydown="composerKey"></textarea>
            <div class="remote-composer-footer"><span>{{draft.length.toLocaleString()}} / 16,384<span class="remote-compose-shortcut"> · {{copy.sendShortcut}}</span></span><button class="primary" :disabled="!canSubmit"><WorkspaceIcon name="send" :size="16"/>{{busy?t('busy'):composerMode==='start'?copy.startTask:copy.followupSend}}</button></div>
          </form>
        </section>
      </main>
      <nav v-if="verified" class="remote-mobile-nav" :aria-label="copy.navigation"><button v-for="item in paneOptions" :key="item.id" :class="{active:pane===item.id}" :aria-current="pane===item.id?'page':undefined" :disabled="(item.id==='conversation'&&!run&&!composerOpen)||(['results','activity'].includes(item.id)&&!run)" @click="showPane(item.id)"><span><WorkspaceIcon :name="item.icon" :size="20"/><i v-if="item.id==='conversation'&&pending.length">{{pending.length}}</i></span>{{copy[item.id]}}</button></nav>
    </template>
  </div>
</template>
<style scoped src="./remoteWorkspace.css"></style>
