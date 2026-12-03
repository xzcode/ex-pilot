<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { get, post, artifactText, stream, terminal, EVENT_TYPES, isDefinitiveSubmissionRejection } from './api'
import type { Project, Session, Runtime, RuntimeDescriptor, ManagedRun, Approval, Artifact, ExecutionEvent, Grant, Guard, SystemInfo, Worktree, ManagedWorktree, CheckpointStatus, RuntimeContextView } from './api'
import { loadSubmission, saveSubmission, clearSubmission, type RunSubmission } from './runSubmissions'
import { usePreferences, formatDate as date } from './preferences'
import WorkflowPanel from './WorkflowPanel.vue'
import EngineeringPanel from './EngineeringPanel.vue'
import RemoteWorkersPanel from './RemoteWorkersPanel.vue'
import RemoteAccessPanel from './RemoteAccessPanel.vue'
import TeamServicesPanel from './TeamServicesPanel.vue'
import PreferenceControls from './PreferenceControls.vue'
import AboutDialog from './AboutDialog.vue'
import WorkbenchPanel from './WorkbenchPanel.vue'
import ChatTranscript from './ChatTranscript.vue'
import RunUsagePanel from './RunUsagePanel.vue'
import HarnessPanel from './HarnessPanel.vue'
import HarnessRunPanel from './HarnessRunPanel.vue'
import CollaborationPanel from './CollaborationPanel.vue'
import { collaborationSubmission } from './collaboration'
import { workflowSubmission } from './workflowSubmissions'
import { clearHarnessSubmission,loadHarnessSubmission,saveHarnessSubmission,sameMemoryIds,validContextReview,type ContextReceipt,type ContextStart,type ContextStartBody } from './harness'
import { profileName, type WorkbenchSnapshot, type FollowupContext } from './workbench'
import { loadFollowup, saveFollowup, clearFollowup, type FollowupResult } from './followupSubmissions'
import './workbench.css'
import type { Workflow, WorkflowNode } from './api'
import brandIcon from '../../../assets/ex-brand/icon.png'

const { t } = usePreferences()
const PAGE = 40
const projects = ref<Project[]>([]), sessions = ref<Session[]>([]), runs = ref<ManagedRun[]>([])
const runtimes = ref<Runtime[]>([]), system = ref<SystemInfo>()
const runtimeDescriptors = ref<RuntimeDescriptor[]>([])
const managementView = ref<'access'|'workers'|'teams'|'workbench'|'harness'|'collaboration'>()
let managementEpoch = 0
watch(managementView, () => { ++managementEpoch }, {flush:'sync'})
const showHarness = computed({
  get:() => managementView.value === 'harness',
  set:(open:boolean) => { if (open) managementView.value = 'harness'; else if (managementView.value === 'harness') managementView.value = undefined }
})
const showCollaboration = computed({
  get:() => managementView.value === 'collaboration',
  set:(open:boolean) => { if (open) managementView.value = 'collaboration'; else if (managementView.value === 'collaboration') managementView.value = undefined }
})
const showWorkbench = computed({
  get:() => managementView.value === 'workbench',
  set:(open:boolean) => { if (open) managementView.value = 'workbench'; else if (managementView.value === 'workbench') managementView.value = undefined }
})
const workbench = ref<WorkbenchSnapshot>()
const showWorkers = computed({
  get:() => managementView.value === 'workers',
  set:(open:boolean) => { if (open) managementView.value = 'workers'; else if (managementView.value === 'workers') managementView.value = undefined }
})
const showAccess = computed({
  get:() => managementView.value === 'access',
  set:(open:boolean) => { if (open) managementView.value = 'access'; else if (managementView.value === 'access') managementView.value = undefined }
})
const showTeams = computed({
  get:() => managementView.value === 'teams',
  set:(open:boolean) => { if (open) managementView.value = 'teams'; else if (managementView.value === 'teams') managementView.value = undefined }
})
const showAbout = ref(false)
const project = ref<Project>(), session = ref<Session>(), selected = ref<ManagedRun>()
const isEngineeringSession = computed(() => session.value?.runtimeId === 'engineering')
const grant = ref<Grant>(), guard = ref<Guard | null>(null)
const workflowContext = ref<Workflow>(), workflowReturnProject = ref<Project>()
const workflowAttemptId = ref<string>(), collaborationReturnProject = ref<Project>()
const isWorkflowRun = computed(() => !!selected.value && (workflowAttemptId.value === selected.value.run.id || !!workflowContext.value?.nodes.some(node => node.runId === selected.value!.run.id)))
const runtimeContext = ref<RuntimeContextView>(), contextLoading = ref(false), contextError = ref('')
let contextEpoch = 0
const checkpoint = ref<CheckpointStatus>(), confirmedStopped = ref(false), workspaceReviewed = ref(false)
const pendingSubmission = ref<RunSubmission | undefined>(loadSubmission())
const pendingFollowup = ref(loadFollowup())
const pendingHarness = ref(loadHarnessSubmission())
const pendingOutsideWorkflow = computed(() => !!pendingSubmission.value || !!pendingFollowup.value || !!pendingHarness.value || !!collaborationSubmission.value)
const pendingExecution = computed(() => pendingOutsideWorkflow.value || !!workflowSubmission.value)
const followupContext = ref<FollowupContext>(), followupPrompt = ref(''), followupRuntime = ref(''), followupReviewed = ref(false)
const switchModel = ref(false), switchRuntime = ref(''), runUserPrompt = ref<string>(), harnessUserPrompt = ref<string>()
const worktrees = ref<Worktree[] | null>(null), worktreeLoading = ref(false)
const managedWorktrees = ref<ManagedWorktree[]>([]), showWorktree = ref(false)
const managedOffset = ref(0), confirmedGitStopped = ref(false)
const worktreeName = ref(''), worktreePath = ref(''), worktreeBranch = ref(''), worktreeBase = ref('HEAD'), worktreeRuntime = ref('stub')
const removingWorktree = ref<ManagedWorktree>(), removePath = ref('')
let worktreeEpoch = 0
const approvals = ref<Approval[]>([]), artifacts = ref<Artifact[]>([])
const events = ref<ExecutionEvent[]>([]), cursor = ref(0)
const transcriptEvents = ref<ExecutionEvent[]>([]), transcriptWindowed = ref(false)
let transcriptCharacters = 0
const history = ref<ExecutionEvent[] | null>(null), historyAfter = ref(0)
const artifact = ref<Artifact>(), content = ref('')
const projectOffset = ref(0), sessionOffset = ref(0), runOffset = ref(0)
const name = ref(''), workspace = ref(''), runtime = ref('stub'), prompt = ref(''), scenario = ref('normal'), confirmPath = ref('')
const showProject = ref(false), showSession = ref(false), showGrant = ref(false)
const busy = ref(false), error = ref(''), loading = ref(false)
const connection = ref<'connecting'|'connected'|'reconnecting'|'closed'>('connecting')
const visibleEvents = computed(() => history.value ?? events.value)
const available = computed(() => runtimes.value.filter(r => r.available && r.id !== 'engineering' && workbench.value?.profiles?.find(p=>p.runtimeId===r.id)?.selectable !== false))
const displayedRuntimes = computed(() => runtimes.value.filter(r => !r.id.startsWith('workbench-') || workbench.value?.profiles?.some(p=>p.runtimeId===r.id&&p.selectable)))
const selectedProfile = computed(() => workbench.value?.profiles?.find(p=>p.runtimeId===session.value?.runtimeId))
const selectedBaseRuntime = computed(() => selectedProfile.value?.baseRuntimeId ?? session.value?.runtimeId)
const canResume = computed(() => !!session.value && (selectedBaseRuntime.value==='native-api' || capabilities(session.value.runtimeId).includes('RESUME')))
const availableLocal = computed(() => available.value.filter(r => r.id !== 'remote'))
const conversationKinds = new Set(['native-api','codex','claude-code','opencode'])
const harnessSupported = computed(() => !!session.value && (session.value.runtimeId === 'stub' || conversationKinds.has(selectedBaseRuntime.value ?? '')) && !isWorkflowRun.value)
const harnessCanExecute = computed(() => harnessSupported.value && !isEngineeringSession.value && (session.value?.runtimeId === 'stub' || (!!grant.value?.authorized && !guard.value)))
const conversationRuntimes = computed(() => availableLocal.value.filter(r=>conversationKinds.has(workbench.value?.profiles.find(p=>p.runtimeId===r.id)?.baseRuntimeId ?? r.id)))
let projectEpoch = 0, sessionEpoch = 0, runEpoch = 0, artifactEpoch = 0, historyEpoch = 0
let projectListEpoch = 0, sessionListEpoch = 0, runListEpoch = 0
let source: EventSource | undefined
let timer: ReturnType<typeof setInterval> | undefined
let detailRefresh = false, disposed = false

function message(e: unknown) { return e instanceof Error ? e.message : String(e) }
function report(e: unknown) { error.value = message(e) }
function short(id: string) { return id.slice(0, 8) }
function runtimeName(id:string) { return profileName(workbench.value,id) }
function capabilities(id: string) { return runtimeDescriptors.value.find(r => r.id === id)?.capabilities ?? [] }
function precedenceLabel(value: string) {
  switch (value) {
    case 'runtime-policy': return t('precedenceRuntime')
    case 'user-task': return t('precedenceUser')
    case 'repository-nearest-scope': return t('precedenceRepository')
    case 'selected-skills': return t('precedenceSkills')
    case 'tool-results': return t('precedenceResults')
    default: return value
  }
}
function clearContext() { ++contextEpoch; runtimeContext.value = undefined; contextLoading.value = false; contextError.value = '' }
async function inspectContext() {
  const id = project.value?.id
  if (!id || !grant.value?.authorized) return
  const epoch = ++contextEpoch
  contextLoading.value = true; contextError.value = ''; runtimeContext.value = undefined
  try {
    const value = await get<RuntimeContextView>('/projects/' + id + '/runtime-context?runtimeId=' + encodeURIComponent(canResume.value && session.value ? session.value.runtimeId : 'native-api'))
    if (epoch === contextEpoch && project.value?.id === id && grant.value?.authorized && !disposed) runtimeContext.value = value
  } catch(e) {
    if (epoch === contextEpoch && project.value?.id === id && !disposed) contextError.value = message(e)
  } finally { if (epoch === contextEpoch) contextLoading.value = false }
}
function capabilityLabel(value: string) {
  switch (value) {
    case 'STREAMING_TEXT': return t('capStreaming')
    case 'CANCELLATION': return t('capCancellation')
    case 'RESUME': return t('capResume')
    case 'APPROVALS': return t('capApprovals')
    case 'TOOL_EVENTS': return t('capTools')
    case 'WORKSPACE_EXECUTION': return t('capWorkspace')
    case 'REMOTE_EXECUTION': return t('capRemote')
    case 'MCP_TOOLS': return t('capMcp')
    case 'SKILLS': return t('capSkills')
    case 'REPOSITORY_INSTRUCTIONS': return t('capRepository')
    default: return value
  }
}
function worktreeStateLabel(state: ManagedWorktree['state']) {
  switch (state) {
    case 'CREATING': return t('worktreeCreating')
    case 'READY': return t('worktreeReady')
    case 'REMOVING': return t('worktreeRemoving')
    case 'REMOVED': return t('worktreeRemoved')
    case 'RECOVERY_REQUIRED': return t('worktreeRecovery')
  }
}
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
    case 'PENDING': return t('approvalPending')
    case 'APPROVED': return t('approvalApproved')
    case 'DENIED': return t('approvalDenied')
    case 'EXPIRED': return t('approvalExpired')
    default: return value
  }
}
function closeStream() { source?.close(); source = undefined }
function clearRun() {
  ++runEpoch; ++artifactEpoch; ++historyEpoch; closeStream()
  selected.value = undefined; approvals.value = []; artifacts.value = []; events.value = []; cursor.value = 0
  transcriptEvents.value = []; transcriptWindowed.value = false; transcriptCharacters = 0
  followupContext.value = undefined; followupPrompt.value = ''; followupRuntime.value = ''; followupReviewed.value = false; switchModel.value = false; runUserPrompt.value = undefined; harnessUserPrompt.value = undefined
  checkpoint.value = undefined; confirmedStopped.value = false; workspaceReviewed.value = false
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
  if (epoch === projectEpoch && !disposed) { grant.value = g; if (guard.value?.runId !== lock?.runId) { confirmedStopped.value = false; workspaceReviewed.value = false } guard.value = lock; if (!g.authorized) { clearContext(); ++worktreeEpoch; worktrees.value = null; managedWorktrees.value = []; worktreeLoading.value = false; showWorktree.value = false; removingWorktree.value = undefined } }
}
async function inspectWorktrees(offset = managedOffset.value) {
  const id = project.value?.id, seq = ++worktreeEpoch
  if (!id || !grant.value?.authorized) return
  worktreeLoading.value = true
  worktrees.value = null
  try {
    const [items, managed] = await Promise.all([
      get<Worktree[]>('/projects/' + id + '/worktrees'),
      get<ManagedWorktree[]>('/projects/' + id + '/managed-worktrees?limit=' + PAGE + '&offset=' + offset)
    ])
    if (seq === worktreeEpoch && project.value?.id === id && grant.value?.authorized && !disposed) { worktrees.value = items; managedWorktrees.value = managed; managedOffset.value = offset }
  } catch(e) { if (seq === worktreeEpoch && project.value?.id === id) report(e) }
  finally { if (seq === worktreeEpoch) worktreeLoading.value = false }
}
async function chooseProject(p: Project) {
  if (busy.value) return
  const epoch = ++projectEpoch
  clearContext()
  ++sessionListEpoch
  ++worktreeEpoch; worktrees.value = null; worktreeLoading.value = false
  managedWorktrees.value = []; managedOffset.value = 0; showWorktree.value = false; removingWorktree.value = undefined; removePath.value = ''; confirmedGitStopped.value = false
  worktreeName.value = ''; worktreePath.value = ''; worktreeBranch.value = ''; worktreeBase.value = 'HEAD'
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
function updateRun(run: ManagedRun) {
  selected.value = run
  const index = runs.value.findIndex(r => r.run.id === run.run.id)
  if (index >= 0) runs.value[index] = run
}
async function refreshDetails(id: string, epoch: number) {
  const [run, a, f, c] = await Promise.all([
    get<ManagedRun>('/runs/' + id), get<Approval[]>('/runs/' + id + '/approvals'), get<Artifact[]>('/runs/' + id + '/artifacts'),
    canResume.value ? get<CheckpointStatus>('/runs/' + id + '/checkpoint') : undefined
  ])
  if (epoch !== runEpoch || disposed) return
  if (checkpoint.value?.checkpoint?.revision !== c?.checkpoint?.revision || !c?.recoverable) workspaceReviewed.value = false
  updateRun(run); approvals.value = a; artifacts.value = f; checkpoint.value = c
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
      captureTranscript(compactEvent(e))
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
  return s
}
async function createRemoteSession() {
  runtime.value = 'remote'
  const created = await createSession()
  if (created) showWorkers.value = false
}
async function openRemoteRun(id: string) {
  const location = await action(async () => {
    const run = await get<ManagedRun>('/runs/' + encodeURIComponent(id))
    const metadata = await get<Session>('/sessions/' + run.run.sessionId)
    const owner = await get<Project>('/projects/' + metadata.projectId)
    return {run, metadata, owner}
  })
  if (!location) return
  await chooseProject(location.owner); await chooseSession(location.metadata); await chooseRun(location.run)
  showWorkers.value = false
}
async function submitRun() {
  const s = session.value?.id
  if (!s || isEngineeringSession.value) return
  await createSubmission('start', '/runs', {sessionId:s,prompt:prompt.value,scenario:session.value?.runtimeId === 'stub' ? scenario.value : 'normal'})
}

async function createSubmission(kind: RunSubmission['kind'], path: string, body: RunSubmission['body']) {
  if (busy.value || pendingExecution.value || !project.value || !session.value || isEngineeringSession.value) return
  const request: RunSubmission = {kind, path, body, key: crypto.randomUUID(), projectId:project.value.id, sessionId:session.value.id}
  try { saveSubmission(request) } catch(e) { report(e); return }
  pendingSubmission.value = request
  await resolveSubmission()
}

async function resolveSubmission() {
  const request = pendingSubmission.value
  if (!request || busy.value) return
  const result = await action(async () => {
    try {
      const run = await post<ManagedRun>(request.path, request.body, request.key)
      if (!run?.run || typeof run.run.id !== 'string' || run.run.sessionId !== request.sessionId) {
        throw new Error(t('submissionUnconfirmed'))
      }
      clearSubmission(); pendingSubmission.value = undefined
      return run
    } catch(e) {
      // Authentication and transient failures do not settle an earlier ambiguous submission.
      if (isDefinitiveSubmissionRejection(e)) {
        clearSubmission(); pendingSubmission.value = undefined
      }
      throw e
    }
  })
  if (!result) return
  if (session.value?.id !== request.sessionId || project.value?.id !== request.projectId) {
    const location = await action(async () => ({
      project:await get<Project>('/projects/' + request.projectId), session:await get<Session>('/sessions/' + request.sessionId)
    }))
    if (!location) return
    await chooseProject(location.project); await chooseSession(location.session)
  }
  if (request.kind === 'start') prompt.value = ''
  await chooseRun(result)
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
  if (g && project.value?.id === p.id) { clearContext(); ++worktreeEpoch; worktrees.value = null; managedWorktrees.value = []; worktreeLoading.value = false; grant.value = g; showGrant.value = false; showWorktree.value = false; removingWorktree.value = undefined }
}
async function openWorkflowNode(workflow: Workflow, node: WorkflowNode) {
  const epoch = projectEpoch
  const location = await action(async () => {
    const [p, s, r] = await Promise.all([get<Project>('/projects/' + node.projectId), get<Session>('/sessions/' + node.sessionId), get<ManagedRun>('/runs/' + node.runId)])
    return {p, s, r}
  })
  if (!location || disposed || epoch !== projectEpoch) return
  workflowContext.value = workflow; workflowReturnProject.value = project.value; workflowAttemptId.value = node.runId
  await chooseProject(location.p); await chooseSession(location.s); await chooseRun(location.r)
}
async function openWorkflowWorkspace(item: ManagedWorktree) {
  workflowReturnProject.value = project.value
  await openManagedWorktree(item)
}
async function openWorkflow(workflow: Workflow) {
  const p = await action(() => get<Project>('/projects/' + workflow.projectId))
  if (!p || disposed) return
  workflowContext.value = workflow; workflowReturnProject.value = p
  await chooseProject(p)
}
async function returnToWorkflow() {
  const p = workflowReturnProject.value
  if (!p) return
  await chooseProject(p)
}
async function openCollaborationProject(id:string) {
  const epoch=projectEpoch,view=managementEpoch
  const owner=await action(()=>get<Project>('/projects/'+encodeURIComponent(id)))
  if(!owner||disposed||epoch!==projectEpoch||view!==managementEpoch)return
  await chooseProject(owner)
  if(!disposed&&project.value?.id===owner.id&&projectEpoch===epoch+1&&managementEpoch===view)showCollaboration.value=true
}
async function openPendingWorkflow() {
  const id=workflowSubmission.value?.body.projectId,epoch=projectEpoch,view=managementEpoch
  if(!id)return
  const owner=await action(()=>get<Project>('/projects/'+id))
  if(!owner||disposed||epoch!==projectEpoch||view!==managementEpoch)return
  await chooseProject(owner)
  if(!disposed&&project.value?.id===owner.id&&projectEpoch===epoch+1&&managementEpoch===view)managementView.value=undefined
}
async function openCollaborationNode(workflow:Workflow,node:WorkflowNode) {
  collaborationReturnProject.value=project.value
  showCollaboration.value=false
  await openWorkflowNode(workflow,node)
}
async function openCollaborationWorkspace(item:ManagedWorktree) {
  collaborationReturnProject.value=project.value
  showCollaboration.value=false
  await openManagedWorktree(item)
}
async function openCollaborationPlanner(id:string) {
  const owner=project.value,epoch=projectEpoch,view=managementEpoch
  const result=await action(async()=>{
    const run=await get<ManagedRun>('/runs/'+encodeURIComponent(id))
    const metadata=await get<Session>('/sessions/'+run.run.sessionId)
    return {run,metadata}
  })
  if(!owner||!result||disposed||epoch!==projectEpoch||view!==managementEpoch||result.metadata.projectId!==owner.id)return
  collaborationReturnProject.value=owner;showCollaboration.value=false
  await chooseSession(result.metadata);await chooseRun(result.run)
}
async function returnToCollaboration() {
  const owner=collaborationReturnProject.value,epoch=projectEpoch,view=managementEpoch
  if(!owner||busy.value)return
  await chooseProject(owner)
  if(!disposed&&project.value?.id===owner.id&&projectEpoch===epoch+1&&managementEpoch===view)showCollaboration.value=true
}
async function openManagedWorktree(item: ManagedWorktree) {
  const epoch = projectEpoch
  const result = await action(async () => {
    const [p, s] = await Promise.all([get<Project>('/projects/' + item.projectId), get<Session>('/sessions/' + item.sessionId)])
    return { p, s }
  })
  if (!result || disposed || epoch !== projectEpoch) return
  await chooseProject(result.p)
  await chooseSession(result.s)
}
async function createManagedWorktree() {
  const p = project.value?.id
  if (!p || !grant.value?.authorized) return
  const item = await action(() => post<ManagedWorktree>('/projects/' + p + '/managed-worktrees', {
    name: worktreeName.value.trim(), workspace: worktreePath.value.trim(), branch: worktreeBranch.value.trim(),
    baseRef: worktreeBase.value.trim() || 'HEAD', runtimeId: worktreeRuntime.value
  }))
  if (!item || project.value?.id !== p) return
  showWorktree.value = false
  try { await loadProjects(0) } catch(e) { report(e) }
  await openManagedWorktree(item)
}
async function removeManagedWorktree() {
  const item = removingWorktree.value, p = project.value?.id
  if (!item || !p || removePath.value !== item.workspace) return
  const operation = item.state === 'RECOVERY_REQUIRED' ? 'reconcile' : 'remove'
  if (operation === 'reconcile' && !confirmedGitStopped.value) return
  const result = await action(() => post<ManagedWorktree>('/projects/' + p + '/managed-worktrees/' + item.id + '/' + operation, {
    confirmedWorkspace:removePath.value, ...(operation === 'reconcile' ? {confirmedStopped:true} : {})
  }))
  if (!result || project.value?.id !== p) return
  removingWorktree.value = undefined; removePath.value = ''
  await inspectWorktrees()
}
async function cancelRun() {
  const id = selected.value?.run.id
  if (!id || !window.confirm(t('cancelConfirm'))) return
  const r = await action(() => post<ManagedRun>('/runs/' + id + '/cancel'))
  if (r && selected.value?.run.id === id) { updateRun(r); await tick() }
}
async function retry() {
  const id = selected.value?.run.id
  if (!id || pendingSubmission.value || !window.confirm(t('retryConfirm'))) return
  await createSubmission('retry', '/runs/' + id + '/retry', {})
}
async function pauseRun() {
  const id = selected.value?.run.id
  if (!id) return
  const r = await action(() => post<ManagedRun>('/runs/' + id + '/pause'))
  if (r && selected.value?.run.id === id) { updateRun(r); await tick() }
}
async function reconcileGuard() {
  const id = selected.value?.run.id, p = project.value?.id
  if (!id || !p || guard.value?.runId !== id || !confirmedStopped.value || selected.value?.run.state !== 'PAUSED') return
  const result = await action(() => post<Guard>('/projects/' + p + '/execution-guard/reconcile', {runId:id,confirmedStopped:true}))
  if (result && selected.value?.run.id === id) { confirmedStopped.value = false; await tick() }
}
async function resumeRun() {
  const id = selected.value?.run.id
  if (!id || !checkpoint.value?.recoverable || !workspaceReviewed.value || guard.value || pendingSubmission.value) return
  await createSubmission('resume', '/runs/' + id + '/resume', {confirmWorkspaceReviewed:true})
}
async function openContinuation() {
  const id = checkpoint.value?.resumedRunId
  if (!id) return
  const run = await action(() => get<ManagedRun>('/runs/' + id))
  if (run) { await chooseRun(run); try { await loadRuns(0) } catch(e) { report(e) } }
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
    const [s, r, d, w] = await Promise.all([get<SystemInfo>('/system'),get<Runtime[]>('/runtimes/status'),get<RuntimeDescriptor[]>('/runtimes'),get<WorkbenchSnapshot>('/workbench'),loadProjects(),loadSessions(),loadRuns(),loadGrant()])
    if (!disposed) { system.value = s; runtimes.value = r; runtimeDescriptors.value = d; workbench.value = w }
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
function captureTranscript(e:ExecutionEvent) {
  if (!['TEXT_DELTA','TOOL_UPDATED','MODEL_USAGE'].includes(e.type)) return
  const last = transcriptEvents.value[transcriptEvents.value.length-1]
  if (e.type === 'TEXT_DELTA') {
    const text = String(e.payload.text ?? '')
    transcriptCharacters += text.length
    if (last?.type === 'TEXT_DELTA') last.payload = {...last.payload,text:String(last.payload.text ?? '')+text}
    else transcriptEvents.value.push(e)
  } else transcriptEvents.value.push(e)
  while (transcriptCharacters > 2097152 || transcriptEvents.value.length > 2048) {
    const removed = transcriptEvents.value.shift()
    if (removed?.type === 'TEXT_DELTA') transcriptCharacters -= String(removed.payload.text ?? '').length
    transcriptWindowed.value = true
  }
}
async function changedWorkbench(snapshot:WorkbenchSnapshot) {
  workbench.value = snapshot
  await refresh()
}
async function useWorkbenchProfile(id:string) {
  if (!project.value || busy.value) return
  runtime.value = id
  const result = await createSession()
  if (result) showWorkbench.value = false
}
async function switchModelSession() {
  if (!switchRuntime.value || busy.value) return
  runtime.value = switchRuntime.value
  const result = await createSession()
  if (result) switchModel.value = false
}
async function prepareFollowup() {
  const id = selected.value?.run.id, epoch = runEpoch
  if (!id || pendingExecution.value || isWorkflowRun.value || isEngineeringSession.value || selected.value?.run.state !== 'SUCCEEDED' || !conversationKinds.has(selectedBaseRuntime.value ?? '')) return
  const result = await action(() => get<FollowupContext>('/workbench/runs/'+encodeURIComponent(id)+'/follow-up-context'))
  if (!result || epoch !== runEpoch || id !== selected.value?.run.id) return
  followupContext.value = result; followupReviewed.value = false; followupPrompt.value = ''
  followupRuntime.value = conversationRuntimes.value.some(r=>r.id===result.runtimeId) ? result.runtimeId : ''
}
async function submitFollowup() {
  const context = followupContext.value
  if (!context || !followupReviewed.value || !followupPrompt.value.trim() || !followupRuntime.value || busy.value || pendingExecution.value) return
  const request = {key:crypto.randomUUID(),sourceRunId:context.sourceRunId,sourceSessionId:context.sourceSessionId,projectId:context.projectId,body:{runtimeId:followupRuntime.value,prompt:followupPrompt.value,contextSha256:context.sha256}}
  try { saveFollowup(request) } catch(reason) { report(reason); return }
  pendingFollowup.value = request
  await resolveFollowup()
}
async function resolveFollowup() {
  const request = pendingFollowup.value
  if (!request || busy.value) return
  const result = await action(async () => {
    try {
      const value = await post<FollowupResult>('/workbench/runs/'+encodeURIComponent(request.sourceRunId)+'/follow-up',request.body,request.key)
      if (!value?.session?.id || !value.attempt?.run?.id || value.session.projectId !== request.projectId
        || value.session.runtimeId !== request.body.runtimeId || value.attempt.run.sessionId !== value.session.id
        || value.sourceRunId !== request.sourceRunId || value.contextSha256 !== request.body.contextSha256
        || value.mode !== 'reviewed-transcript' || value.providerThreadResumed !== false) throw new Error(t('chatSaveFailed'))
      clearFollowup(); pendingFollowup.value = undefined
      return value
    } catch(reason) {
      if (isDefinitiveSubmissionRejection(reason)) {clearFollowup();pendingFollowup.value=undefined}
      throw reason
    }
  })
  if (!result) return
  if (project.value?.id !== request.projectId) {
    const location = await action(() => get<Project>('/projects/'+encodeURIComponent(request.projectId)))
    if (!location) return
    await chooseProject(location)
  }
  await chooseSession(result.session); await chooseRun(result.attempt)
  try {await Promise.all([loadSessions(0),loadRuns(0)])} catch(reason) {report(reason)}
}
async function startHarness(value:{projectId:string;sessionId:string;body:ContextStartBody}) {
  if (busy.value || pendingExecution.value || !harnessCanExecute.value || value.projectId !== project.value?.id || value.sessionId !== session.value?.id) return
  const request = {...value,key:crypto.randomUUID()}
  try { saveHarnessSubmission(request) } catch(reason) { report(reason); return }
  pendingHarness.value = request
  await resolveHarness()
}
async function resolveHarness() {
  const request = pendingHarness.value
  if (!request || busy.value) return
  const navigationVersion = () => [projectEpoch,sessionEpoch,runEpoch,managementEpoch].join(':')
  const startedAt = navigationVersion()
  // Selection changes before its reads finish. A later user navigation must keep ownership
  // of the view even though the earlier submission has already been durably confirmed.
  async function navigate(step:() => Promise<void>) {
    const pending = step(), version = navigationVersion()
    await pending
    return !disposed && version === navigationVersion()
  }
  const result = await action(async () => {
    try {
      const value = await post<ContextStart>('/harness/sessions/'+encodeURIComponent(request.sessionId)+'/runs',request.body,request.key)
      if (!value?.run?.run?.id || !validContextReview(value.context) || value.run.run.sessionId !== request.sessionId
        || value.context.runId !== value.run.run.id || value.context.sessionId !== request.sessionId
        || value.context.projectId !== request.projectId || value.context.prompt !== request.body.prompt
        || value.context.memoryRevision !== request.body.memoryRevision || value.context.contextSha256 !== request.body.contextSha256
        || value.run.prompt !== value.context.composedPrompt || !sameMemoryIds(value.context.memories.map(item=>item.id),request.body.memoryIds)) {
        throw new Error(t('harnessInvalidResponse'))
      }
      clearHarnessSubmission(); pendingHarness.value = undefined
      return value
    } catch(reason) {
      if (isDefinitiveSubmissionRejection(reason)) { clearHarnessSubmission(); pendingHarness.value = undefined }
      throw reason
    }
  })
  if (!result || disposed || startedAt !== navigationVersion()) return
  if (project.value?.id !== request.projectId || session.value?.id !== request.sessionId) {
    const version = navigationVersion()
    const location = await action(async () => ({
      project:await get<Project>('/projects/'+encodeURIComponent(request.projectId)),
      session:await get<Session>('/sessions/'+encodeURIComponent(request.sessionId))
    }))
    if (!location || disposed || version !== navigationVersion() || location.project.id !== request.projectId
      || location.session.id !== request.sessionId || location.session.projectId !== request.projectId) return
    if (!await navigate(() => chooseProject(location.project)) || project.value?.id !== request.projectId) return
    if (!await navigate(() => chooseSession(location.session)) || project.value?.id !== request.projectId
      || session.value?.id !== request.sessionId) return
  }
  if (!await navigate(() => chooseRun(result.run)) || project.value?.id !== request.projectId
    || session.value?.id !== request.sessionId || selected.value?.run.id !== result.run.run.id) return
  acceptHarnessContext(result.context); showHarness.value = false
  const version = navigationVersion()
  try { await loadRuns(0) } catch(reason) { if (!disposed && version === navigationVersion()) report(reason) }
}
function acceptHarnessContext(value:ContextReceipt) {
  if (disposed || value.runId !== selected.value?.run.id || value.sessionId !== session.value?.id
    || value.projectId !== project.value?.id || value.runtimeId !== session.value?.runtimeId
    || selected.value.run.sessionId !== value.sessionId || selected.value.prompt !== value.composedPrompt) return
  harnessUserPrompt.value = value.prompt
}
function compactEvent(e:ExecutionEvent): ExecutionEvent {
  const payload = { ...e.payload }
  if (e.type === 'ARTIFACT') delete payload.content
  for (const field of ['text','output','detail','description','summary']) {
    const value = payload[field]
    if (typeof value === 'string' && value.length > 32768) {
      payload[field] = value.slice(0,32768) + '\n[' + t('displayTruncated') + ']'
    }
  }
  return { ...e, payload }
}
function eventText(e:ExecutionEvent) {
  if (e.type === 'TEXT_DELTA') return String(e.payload.text ?? '')
  if (e.type === 'ARTIFACT') return String(e.payload.name ?? '') + ' · ' + String(e.payload.provenance ?? '')
  if (e.type === 'STATE_CHANGED') return stateLabel(String(e.payload.previous ?? '')) + ' → ' + stateLabel(String(e.payload.current ?? ''))
  if (e.type === 'RUN_FINISHED') return String(e.payload.summary ?? '')
  if (e.type === 'APPROVAL_REQUESTED') return String(e.payload.description ?? '')
  return JSON.stringify(e.payload,null,2)
}
onMounted(() => { void refresh(); timer = setInterval(() => void tick(), 1500) })
onUnmounted(() => { disposed = true; closeStream(); if(timer) clearInterval(timer) })
</script>

<template>
  <div class="app">
    <a class="skip-link" href="#main-content">{{t('skipContent')}}</a>
    <header class="topbar">
      <div class="brand"><img class="brand-icon" :src="brandIcon" width="40" height="40" alt=""><div><h1>EX Pilot</h1><p>{{ t('subtitle') }}</p></div></div>
      <div class="top-tools">
        <span class="local-tag">{{ t('localOnly') }}</span>
        <button class="quiet" :aria-expanded="showWorkbench" :disabled="busy" @click="showWorkbench=!showWorkbench">{{t('workbench')}}</button>
        <button class="quiet" :aria-expanded="showAccess" :disabled="busy" @click="showAccess=!showAccess">{{t('accessTitle')}}</button>
        <button class="quiet" :aria-expanded="showWorkers" :disabled="busy" @click="showWorkers=!showWorkers">{{t('remoteWorkers')}}</button>
        <button class="quiet" :aria-expanded="showTeams" :disabled="busy" @click="showTeams=!showTeams">{{t('teamsTitle')}}</button>
        <PreferenceControls />
        <button class="quiet" aria-haspopup="dialog" @click="showAbout=true">{{t('about')}}</button>
        <button class="quiet" :disabled="loading || busy" @click="refresh">{{ t('refresh') }}</button>
      </div>
    </header>
    <div v-if="error" class="error" role="alert"><div><b>{{t('error')}}:</b> {{error}}</div><button @click="error=''">{{t('close')}}</button></div>
    <section v-if="pendingSubmission && !busy" class="notice pending-submission" role="status">
      <div><b>{{t('submissionUnconfirmed')}}</b><p>{{t('submissionNote')}}</p></div>
      <button :disabled="busy" @click="resolveSubmission">{{t('checkSubmission')}}</button>
    </section>
    <section v-if="pendingFollowup && !busy" class="notice pending-followup" role="status"><div><b>{{t('chatFollowupPending')}}</b><p>{{t('submissionNote')}}</p></div><button @click="resolveFollowup">{{t('chatFollowupCheck')}}</button></section>
    <section v-if="pendingHarness && !busy" class="notice pending-harness" role="status"><div><b>{{t('harnessPending')}}</b><p>{{t('harnessPendingNote')}}</p></div><button @click="resolveHarness">{{t('harnessCheckPending')}}</button></section>
    <section v-if="collaborationSubmission && !showCollaboration" class="notice pending-collaboration" role="status"><div><b>{{t('collaborationPending')}}</b><p>{{t('collaborationPendingNote')}}</p></div><button :disabled="busy" @click="openCollaborationProject(collaborationSubmission.projectId)">{{t('collaborationOpenPending')}}</button></section>
    <section v-if="workflowSubmission && managementView" class="notice pending-collaboration" role="status"><div><b>{{t('workflowSubmissionUnconfirmed')}}</b><p>{{t('workflowSubmissionNote')}}</p></div><button :disabled="busy" @click="openPendingWorkflow">{{t('workflowOpenSelected')}}</button></section>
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
            <label>{{t('runtime')}}<select v-model="runtime" required><option v-for="r in available" :key="r.id" :value="r.id">{{runtimeName(r.id)}}</option></select></label>
            <button class="primary" :disabled="busy || !available.some(r=>r.id===runtime)">{{t('create')}}</button>
          </form>
          <p v-if="!sessions.length" class="muted empty">{{project?t('noItems'):t('noProject')}}</p>
          <button v-for="s in sessions" :key="s.id" class="nav-item" :class="{active:session?.id===s.id}" :disabled="busy" @click="chooseSession(s)">
            <span class="nav-symbol">◈</span><span class="nav-text"><b>{{runtimeName(s.runtimeId)}} · {{short(s.id)}}</b><small>{{date(s.createdAt)}}</small></span>
          </button>
          <div class="pager"><button :disabled="busy || sessionOffset===0" @click="pageSessions(Math.max(0,sessionOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || sessions.length<PAGE" @click="pageSessions(sessionOffset+PAGE)">{{t('next')}}</button></div>
        </section>
        <section class="side-section runtimes">
          <h2>{{t('providerStatus')}}</h2>
          <div v-for="r in displayedRuntimes" :key="r.id" class="runtime-row"><span :class="['dot',r.available?'ok':'off']"></span><div><b>{{runtimeName(r.id)}}</b><small>{{r.available?(r.version||'—'):t('notAvailable')}}</small><small class="diagnostic">{{r.message}}</small><div class="capabilities" :aria-label="t('capabilities')"><span v-for="c in capabilities(r.id)" :key="c" class="pill">{{capabilityLabel(c)}}</span></div></div></div>
        </section>
      </aside>
      <main id="main-content" class="workspace" tabindex="-1">
        <WorkbenchPanel v-if="showWorkbench" :parent-busy="busy" :has-project="!!project" @close="showWorkbench=false" @changed="changedWorkbench" @use="useWorkbenchProfile" />
        <HarnessPanel v-else-if="showHarness && project" :key="project.id" :project="project" :session="session" :runtime-label="session?runtimeName(session.runtimeId):''" :supported="harnessSupported" :can-execute="harnessCanExecute" :parent-busy="busy" :pending-execution="pendingExecution" @close="showHarness=false" @start="startHarness" />
        <CollaborationPanel v-else-if="showCollaboration && project" :key="project.id" :project="project" :session="session" :workbench="workbench" :runtimes="runtimes" :authorized="!!grant?.authorized" :guarded="!!guard" :parent-busy="busy" :pending-other="!!pendingSubmission||!!pendingFollowup||!!pendingHarness||!!workflowSubmission" :focus-id="workflowContext?.projectId===project.id?workflowContext.id:undefined" @close="showCollaboration=false" @selected="workflowContext=$event" @open-node="openCollaborationNode" @open-workspace="openCollaborationWorkspace" @open-planner="openCollaborationPlanner" @open-project="openCollaborationProject" />
        <TeamServicesPanel v-else-if="showTeams" :project="project" :parent-busy="busy" :t="t" @close="showTeams=false" />
        <RemoteAccessPanel v-else-if="showAccess" :project="project" :parent-busy="busy" :t="t" @close="showAccess=false" />
        <RemoteWorkersPanel v-else-if="showWorkers" :project="project" :authorized="!!grant?.authorized" :parent-busy="busy" :t="t" @close="showWorkers=false" @changed="refresh" @open-run="openRemoteRun" @create-session="createRemoteSession" />
        <template v-else>
        <div v-if="!project" class="placeholder"><span class="placeholder-icon">▣</span><h2>{{t('selectProject')}}</h2><button class="primary" @click="showProject=true">{{t('newProject')}}</button></div>
        <template v-else>
          <div v-if="collaborationReturnProject" class="workflow-return notice"><span>{{collaborationReturnProject.name}}</span><button :disabled="busy" @click="returnToCollaboration">{{t('collaborationReturn')}}</button></div>
          <div v-else-if="workflowReturnProject && workflowReturnProject.id!==project.id" class="workflow-return notice"><span>{{workflowContext?.projectId===workflowReturnProject.id?workflowContext.name:workflowReturnProject.name}}</span><button :disabled="busy" @click="returnToWorkflow">{{t('workflowReturn')}}</button></div>
          <section class="project-head">
            <div><h2>{{project.name}}</h2><code>{{project.workspace}}</code></div>
            <div class="actions"><button :disabled="busy" @click="showCollaboration=true">{{t('collaborationTitle')}}</button><button :disabled="busy" @click="showHarness=true">{{t('harnessTitle')}}</button><button :disabled="busy" @click="showWorkers=true">{{t('remoteManageBinding')}}</button><span :class="['pill',grant?.authorized?'success':'neutral']">{{grant?.authorized?t('authorized'):grant?t('notAuthorized'):t('unknown')}}</span>
              <button v-if="grant && !grant.authorized" :disabled="busy" @click="showGrant=!showGrant">{{t('authorize')}}</button>
              <button v-if="grant?.authorized" :disabled="busy" @click="revoke">{{t('revoke')}}</button>
            </div>
          </section>
          <form v-if="showGrant" class="notice form-stack" @submit.prevent="authorize">
            <label>{{t('confirmPath')}}<code>{{project.workspace}}</code><input v-model="confirmPath" autocomplete="off" :placeholder="t('workspace')"></label>
            <button class="primary" :disabled="busy || confirmPath!==project.workspace">{{t('authorize')}}</button>
          </form>
          <section v-if="grant?.authorized" class="notice">
            <div class="section-title"><h2>{{t('worktrees')}}</h2><div class="actions"><button :disabled="worktreeLoading || busy" @click="inspectWorktrees()">{{worktreeLoading?t('busy'):t('inspect')}}</button><button :disabled="busy || !!guard" @click="showWorktree=!showWorktree">{{t('newWorktree')}}</button></div></div>
            <p class="muted">{{t('worktreeNote')}}</p>
            <form v-if="showWorktree" class="worktree-form form-stack" @submit.prevent="createManagedWorktree">
              <div class="form-grid">
                <label>{{t('worktreeName')}}<input v-model="worktreeName" required maxlength="256"></label>
                <label>{{t('worktreeBranch')}}<input v-model="worktreeBranch" required maxlength="256" placeholder="feature/my-task" autocapitalize="off" spellcheck="false"></label>
                <label>{{t('newWorkspace')}}<input v-model="worktreePath" required maxlength="4096" autocomplete="off" spellcheck="false"></label>
                <label>{{t('baseRef')}}<input v-model="worktreeBase" maxlength="256" placeholder="HEAD" spellcheck="false"></label>
                <label>{{t('runtime')}}<select v-model="worktreeRuntime"><option v-for="r in availableLocal" :key="r.id" :value="r.id">{{runtimeName(r.id)}}</option></select></label>
              </div>
              <p class="muted">{{t('newWorktreeNote')}}</p>
              <div class="actions"><button class="primary" :disabled="busy || !worktreeName.trim() || !worktreePath.trim() || !worktreeBranch.trim() || !availableLocal.some(r=>r.id===worktreeRuntime)">{{t('createWorktree')}}</button><button type="button" :disabled="busy" @click="showWorktree=false">{{t('cancel')}}</button></div>
            </form>
            <div v-for="w in worktrees ?? []" :key="w.path" class="worktree-row">
              <div><b>{{w.branch?.replace(/^refs\/heads\//,'') || (w.detached?t('detached'):w.bare?'bare':'—')}}</b> <span v-if="w.current" class="pill success">{{t('currentWorktree')}}</span> <span v-if="w.locked" class="pill neutral">{{t('lockedWorktree')}}</span> <span v-if="w.prunable" class="pill neutral">{{t('prunableWorktree')}}</span></div>
              <code>{{w.path}}</code><small class="muted">{{w.head?.slice(0,12) || '—'}}</small>
            </div>
            <section v-if="worktrees!==null" class="managed-worktrees">
              <h3>{{t('managedWorktrees')}}</h3>
              <p v-if="!managedWorktrees.length" class="muted empty">{{t('noItems')}}</p>
              <article v-for="w in managedWorktrees" :key="w.id" class="managed-worktree" :data-state="w.state">
                <div class="section-title"><b>{{w.branch}}</b><span class="pill neutral">{{worktreeStateLabel(w.state)}}</span></div>
                <code>{{w.workspace}}</code>
                <p v-if="w.problem" class="muted">{{w.problem}}</p>
                <div class="actions"><button :disabled="busy || !w.projectId || !w.sessionId" @click="openManagedWorktree(w)">{{t('openWorktree')}}</button><button v-if="w.state==='READY' || w.state==='RECOVERY_REQUIRED'" :disabled="busy || !!guard" @click="removingWorktree=w; removePath=''; confirmedGitStopped=false">{{w.state==='RECOVERY_REQUIRED'?t('reconcileWorktree'):t('removeWorktree')}}</button></div>
                <form v-if="removingWorktree?.id===w.id" class="form-stack remove-worktree" @submit.prevent="removeManagedWorktree">
                  <p>{{w.state==='RECOVERY_REQUIRED'?t('reconcileWorktreeNote'):t('removeWorktreeNote')}}</p>
                  <label>{{w.state==='RECOVERY_REQUIRED'?t('reconcileWorktreePath'):t('removeWorktreePath')}}<input v-model="removePath" autocomplete="off" :placeholder="w.workspace" spellcheck="false"></label>
                  <label v-if="w.state==='RECOVERY_REQUIRED'" class="checkbox-label"><input v-model="confirmedGitStopped" type="checkbox">{{t('gitStopped')}}</label>
                  <div class="actions"><button :disabled="busy || removePath!==w.workspace || (w.state==='RECOVERY_REQUIRED' && !confirmedGitStopped)">{{w.state==='RECOVERY_REQUIRED'?t('reconcileWorktree'):t('confirmRemoveWorktree')}}</button><button type="button" :disabled="busy" @click="removingWorktree=undefined; removePath=''">{{t('cancel')}}</button></div>
                </form>
              </article>
              <div class="pager"><button :disabled="busy || worktreeLoading || managedOffset===0" @click="inspectWorktrees(Math.max(0,managedOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || worktreeLoading || managedWorktrees.length<PAGE" @click="inspectWorktrees(managedOffset+PAGE)">{{t('next')}}</button></div>
            </section>
          </section>
          <div v-if="guard" class="notice"><b>{{t('guard')}} · {{short(guard.runId)}}</b><p>{{guard.workspace}}</p><p>{{session?.runtimeId==='remote'?t('remoteReconcileNote'):t('guardNote')}}</p><button v-if="session?.runtimeId==='remote'" :disabled="busy" @click="showWorkers=true">{{t('remoteManageBinding')}}</button></div>
          <section v-if="grant?.authorized" class="context-panel" :aria-label="t('contextTitle')">
            <div class="section-title"><h2>{{t('contextTitle')}}</h2><button :disabled="contextLoading || busy" @click="inspectContext">{{contextLoading?t('busy'):t('inspectContext')}}</button></div>
            <p class="muted">{{t('contextNote')}}</p>
            <p v-if="contextError" class="context-error" role="alert">{{contextError}}</p>
            <template v-if="runtimeContext">
              <p v-if="!runtimeContext.supported" class="muted">{{runtimeContext.boundary}}</p>
              <template v-else>
                <div class="context-snapshot"><span class="muted">{{t('contextSnapshot')}}</span><code>{{runtimeContext.snapshotSha256}}</code></div>
                <div class="context-columns">
                  <section><h3>{{t('repositoryInstructions')}} · {{runtimeContext.instructions.length}}</h3>
                    <p v-if="!runtimeContext.instructions.length" class="muted">{{t('noContextSources')}}</p>
                    <article v-for="source in runtimeContext.instructions" :key="source.path" class="context-source">
                      <b>{{source.path}}</b><span class="muted">{{t('instructionScope')}}: {{source.scope}}</span><code>{{source.sha256}}</code>
                    </article>
                  </section>
                  <section><h3>{{t('versionedSkills')}} · {{runtimeContext.skills.length}}</h3>
                    <p v-if="!runtimeContext.skills.length" class="muted">{{t('noContextSources')}}</p>
                    <article v-for="skill in runtimeContext.skills" :key="skill.name" class="context-source">
                      <b>{{skill.name}} · {{skill.version}}</b><p>{{skill.description}}</p><span class="muted">{{skill.path}}</span><code>{{skill.sha256}}</code>
                    </article>
                  </section>
                  <section><h3>{{t('configuredMcp')}} · {{runtimeContext.mcpServers.length}}</h3>
                    <p v-if="!runtimeContext.mcpServers.length" class="muted">{{t('noContextSources')}}</p>
                    <article v-for="server in runtimeContext.mcpServers" :key="server.id" class="context-source">
                      <b>{{server.id}} · {{server.transport}}</b><span>{{t('allowedTools')}}: {{server.allowedTools.join(', ')}}</span>
                      <span class="muted">{{t('environmentNames')}}: {{server.environmentNames.join(', ') || '—'}}</span>
                    </article>
                  </section>
                </div>
                <div v-if="runtimeContext.precedence.length" class="context-precedence"><h3>{{t('instructionPrecedence')}}</h3><ol><li v-for="(entry, index) in runtimeContext.precedence" :key="index">{{precedenceLabel(entry)}}</li></ol></div>
                <p class="muted">{{t('contextTrust')}}</p>
                <details v-if="runtimeContext.boundary"><summary>{{t('contextBoundary')}}</summary><p class="muted">{{runtimeContext.boundary}}</p></details>
              </template>
            </template>
          </section>
          <WorkflowPanel :key="project.id" :project="project" :authorized="!!grant?.authorized" :parent-busy="busy||pendingOutsideWorkflow" :t="t" :focus-id="workflowContext?.projectId===project.id?workflowContext.id:undefined" @selected="workflowContext=$event" @open-node="openWorkflowNode" @open-workspace="openWorkflowWorkspace" @open-workflow="openWorkflow" />
          <EngineeringPanel :key="'engineering-'+project.id" :project="project" :authorized="!!grant?.authorized" :parent-busy="busy||pendingExecution" :t="t" />
          <div v-if="!session" class="placeholder"><span class="placeholder-icon">◈</span><h2>{{t('selectSession')}}</h2><button :disabled="busy" class="primary" @click="showSession=true">{{t('newSession')}}</button></div>
          <template v-else>
            <section class="composer">
              <div class="section-title"><h2>{{t('input')}}</h2><span class="pill neutral">{{runtimeName(session.runtimeId)}} · {{short(session.id)}}</span></div>
              <p v-if="isEngineeringSession" class="notice engineering-session-note">{{t('engineeringSessionNote')}} <a :href="'#engineering-'+project.id">{{t('engineeringOpenControls')}}</a></p>
              <p v-else class="muted">{{session.runtimeId==='stub'?t('stubNote'):selectedBaseRuntime==='codex'?t('codexNote'):selectedBaseRuntime==='native-api'?t('nativeNote'):session.runtimeId==='remote'?t('remoteNote'):t('externalNote')}}</p>
              <div v-if="selectedProfile" class="chat-profile"><b>{{selectedProfile.name}} · {{selectedProfile.model}}</b><p>{{t('workbenchPolicy')}}: {{t(selectedProfile.approvalPolicy==='AUTO_READ'?'workbenchAutoRead':selectedProfile.approvalPolicy==='READ_ONLY'?'workbenchReadOnly':'workbenchAsk')}}</p><p class="muted">{{t('chatProfileNote')}}</p><details><summary>{{t('workbenchIdentity')}}</summary><code>{{session.runtimeId}}</code></details></div>
              <div class="capabilities" :aria-label="t('capabilities')"><span v-for="c in capabilities(session.runtimeId)" :key="c" class="pill">{{capabilityLabel(c)}}</span></div>
              <div v-if="!isEngineeringSession && session.runtimeId!=='remote'" class="actions"><button :disabled="busy || pendingExecution" @click="switchModel=!switchModel; switchRuntime=conversationRuntimes.some(item=>item.id===session?.runtimeId)?session.runtimeId:''">{{t('chatSwitchModel')}}</button><button :disabled="busy" @click="showWorkbench=true">{{t('workbench')}}</button></div>
              <form v-if="switchModel" class="chat-followup form-stack" @submit.prevent="switchModelSession"><p class="muted">{{t('chatSwitchNote')}}</p><label>{{t('workbenchModel')}}<select v-model="switchRuntime" required><option value="" disabled>{{t('workbenchSelectModel')}}</option><option v-for="item in conversationRuntimes" :key="item.id" :value="item.id">{{runtimeName(item.id)}}</option></select></label><div class="actions"><button class="primary" :disabled="busy || !switchRuntime">{{t('chatCreateSession')}}</button><button type="button" @click="switchModel=false">{{t('cancel')}}</button></div></form>
              <form v-if="!isEngineeringSession" @submit.prevent="submitRun">
                <textarea v-model="prompt" :placeholder="t('prompt')" rows="3" maxlength="16384" required :disabled="busy || pendingExecution"></textarea>
                <div class="composer-bottom">
                  <label v-if="session.runtimeId==='stub'" class="inline-label">{{t('scenario')}}<select v-model="scenario"><option value="normal">{{t('normal')}}</option><option value="approval">{{t('approval')}}</option><option value="wait">{{t('wait')}}</option></select></label>
                  <button class="primary" :disabled="busy || pendingExecution || !prompt.trim() || (session.runtimeId!=='stub' && (!grant?.authorized || !!guard))">{{t('startRun')}}</button>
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
                <ChatTranscript v-if="!isEngineeringSession" :events="history ?? transcriptEvents" :prompt="harnessUserPrompt ?? runUserPrompt ?? selected.prompt" :state="selected.run.state" :windowed="!!history || transcriptWindowed" />
                <RunUsagePanel v-if="!isEngineeringSession" :key="selected.run.id" :run-id="selected.run.id" :state="selected.run.state" @source="openRemoteRun" @loaded="runUserPrompt=$event.userPrompt ?? undefined" />
                <HarnessRunPanel v-if="!isEngineeringSession && session.runtimeId!=='remote'" :key="'harness-'+selected.run.id" :run-id="selected.run.id" :artifacts="artifacts" :native="selectedBaseRuntime==='native-api'" @context="acceptHarnessContext" />
                <details v-if="runUserPrompt!==undefined || harnessUserPrompt!==undefined" class="detail-section"><summary>{{t('chatFullInput')}}</summary><pre class="chat-followup-context">{{selected.prompt}}</pre></details>
                <p v-if="isWorkflowRun" class="notice">{{t('workflowRecoveryNote')}}</p>
                <div v-if="selected.previousRunId" class="muted">↳ {{selected.previousRunId}}</div>
                <div v-if="selected.cancellationRequestedAt && !terminal(selected.run.state)" class="notice">{{t('cancellation')}}</div>
                <div class="actions">
                  <button :disabled="busy || terminal(selected.run.state) || !!selected.cancellationRequestedAt || (selected.run.state==='PAUSED' && guard?.runId===selected.run.id)" @click="cancelRun">{{t('cancelRun')}}</button>
                  <button :disabled="busy || isWorkflowRun || isEngineeringSession || pendingExecution || !['FAILED','CANCELED','PAUSED'].includes(selected.run.state) || !!guard" @click="retry">{{t('retry')}}</button>
                  <button v-if="canResume" :disabled="busy || !['RUNNING','WAITING_APPROVAL'].includes(selected.run.state) || !!selected.cancellationRequestedAt || !!checkpoint?.pauseRequested" @click="pauseRun">{{t('pauseAtCheckpoint')}}</button>
                </div>
                <section v-if="canResume && checkpoint" class="detail-section checkpoint-panel">
                  <div class="section-title"><h3>{{t('checkpoint')}}</h3><span :class="['pill',checkpoint.recoverable?'success':'neutral']">{{checkpoint.recoverable?t('checkpointReady'):t('checkpointUnavailable')}}</span></div>
                  <p v-if="checkpoint.checkpoint" class="checkpoint-summary">{{checkpoint.checkpoint.summary}}</p>
                  <div v-if="checkpoint.checkpoint" class="detail-meta"><span>{{t('checkpointRevision')}} {{checkpoint.checkpoint.revision}}</span><time>{{date(checkpoint.checkpoint.createdAt)}}</time></div>
                  <p class="muted">{{checkpoint.reason}}</p>
                  <div v-if="checkpoint.pauseRequested && ['RUNNING','WAITING_APPROVAL'].includes(selected.run.state)" class="notice"><b>{{t('pausePending')}}</b><p>{{t('pauseNote')}}</p></div>
                  <div v-if="checkpoint.pendingOperation" class="notice checkpoint-operation"><b>{{selected.run.state==='PAUSED'?t('uncertainOperation'):t('activeOperation')}}</b><p>{{checkpoint.pendingOperation.description}}</p><small class="muted">{{date(checkpoint.pendingOperation.startedAt)}}</small></div>
                  <form v-if="selected.run.state==='PAUSED' && guard?.runId===selected.run.id" class="form-stack checkpoint-reconcile" @submit.prevent="reconcileGuard">
                    <label class="checkbox-label"><input v-model="confirmedStopped" type="checkbox">{{t('executionStopped')}}</label>
                    <button :disabled="busy || !confirmedStopped">{{t('reconcileExecution')}}</button>
                  </form>
                  <form v-if="!isWorkflowRun && selected.run.state==='PAUSED' && !checkpoint.resumedRunId" class="form-stack checkpoint-resume" @submit.prevent="resumeRun">
                    <p class="muted">{{t('resumeNote')}}</p>
                    <label class="checkbox-label"><input v-model="workspaceReviewed" type="checkbox" :disabled="!checkpoint.recoverable || !!guard">{{t('workspaceReviewed')}}</label>
                    <button class="primary" :disabled="busy || pendingExecution || !checkpoint.recoverable || !!guard || !workspaceReviewed">{{t('resumeCheckpoint')}}</button>
                  </form>
                  <button v-if="checkpoint.resumedRunId" :disabled="busy" @click="openContinuation">{{t('openContinuation')}} · {{short(checkpoint.resumedRunId)}}</button>
                </section>
                <section v-if="!isEngineeringSession && !isWorkflowRun && conversationKinds.has(selectedBaseRuntime ?? '')" class="detail-section">
                  <button :disabled="busy || pendingExecution || selected.run.state!=='SUCCEEDED' || !!guard" @click="prepareFollowup">{{t('chatFollowup')}}</button>
                  <form v-if="followupContext" class="chat-followup form-stack" @submit.prevent="submitFollowup">
                    <h3>{{t('chatContext')}}</h3><p class="muted">{{t('chatContextNote')}}</p>
                    <pre class="chat-followup-context">{{followupContext.context}}</pre><span class="muted">{{followupContext.characterCount}} {{t('chatContextChars')}}</span>
                    <details><summary>{{t('chatContextHash')}}</summary><code class="hash">{{followupContext.sha256}}</code></details>
                    <label>{{t('workbenchModel')}}<select v-model="followupRuntime" required @change="followupReviewed=false" :disabled="busy || !!pendingFollowup"><option value="" disabled>{{t('workbenchSelectModel')}}</option><option v-for="item in conversationRuntimes" :key="item.id" :value="item.id">{{runtimeName(item.id)}}</option></select></label>
                    <label>{{t('chatFollowupPrompt')}}<textarea v-model="followupPrompt" rows="4" maxlength="16384" required :disabled="busy || !!pendingFollowup"></textarea></label>
                    <label class="checkbox-label"><input v-model="followupReviewed" type="checkbox" :disabled="busy || !!pendingFollowup">{{t('chatFollowupReviewed')}}</label>
                    <div class="actions"><button class="primary" :disabled="busy || pendingExecution || !followupReviewed || !followupPrompt.trim() || !followupRuntime">{{t('chatFollowupSend')}}</button><button type="button" :disabled="busy" @click="followupContext=undefined">{{t('cancel')}}</button></div>
                  </form>
                </section>
                <section v-if="approvals.length" class="detail-section">
                  <div class="section-title"><h3>{{t('approvals')}}</h3><span>{{approvals.length}}</span></div>
                  <article v-for="a in approvals" :key="a.id" class="approval" :data-status="a.status">
                    <span class="pill neutral">{{stateLabel(a.status)}}</span><pre>{{a.description}}</pre>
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
        </template>
      </main>
    </div>
    <AboutDialog v-if="showAbout" @close="showAbout=false" />
    <footer><span>{{system?.version??'EX Pilot'}} · {{system?.milestone??'—'}} · {{system?.storageMode??'—'}}</span><span>{{busy?t('busy'):t('localOnly')}}</span></footer>
  </div>
</template>
