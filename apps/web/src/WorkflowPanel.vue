<script setup lang="ts">
import { computed, onUnmounted, ref, toRaw, watch } from 'vue'
import { ApiError, get, post, terminal } from './api'
import type { Grant, ManagedWorktree, Project, Session, Workflow, WorkflowEvidence, WorkflowInput, WorkflowNode } from './api'
import type { MessageKey } from './preferences'
import { clearWorkflowDraft, loadWorkflowDraft, saveWorkflowDraft, type DraftNode } from './workflowDrafts'
import { clearWorkflowSubmission, loadWorkflowSubmission, saveWorkflowSubmission, type WorkflowSubmission } from './workflowSubmissions'

const props = defineProps<{ project: Project; authorized: boolean; parentBusy: boolean; focusId?: string; t: (key: MessageKey) => string }>()
const emit = defineEmits<{
  selected: [workflow: Workflow]; openNode: [workflow: Workflow, node: WorkflowNode];
  openWorkspace: [worktree: ManagedWorktree]; openWorkflow: [workflow: Workflow]
}>()
interface Assignment { worktree: ManagedWorktree; session: Session; grant: Grant }
const PAGE = 20
const workflows = ref<Workflow[]>([]), offset = ref(0), selected = ref<Workflow>()
const evidenceHistory = ref<WorkflowEvidence[]>([]), historyOffset = ref(0), showHistory = ref(false), historyLoading = ref(false)
const evidence = ref<WorkflowEvidence | null>(null), error = ref(''), copied = ref(false)
const loading = ref(false), busy = ref(false), loadingAssignments = ref(false), showForm = ref(false)
const name = ref(''), concurrency = ref(2), drafts = ref<DraftNode[]>([]), assignments = ref<Assignment[]>([])
const pending = ref<WorkflowSubmission | undefined>(loadWorkflowSubmission())
let epoch = 0, detailEpoch = 0, listEpoch = 0, assignmentsEpoch = 0, evidenceEpoch = 0, draftSequence = 0
let disposed = false, polling = false, abort = new AbortController()
const disabled = computed(() => props.parentBusy || busy.value)
const canCapture = computed(() => !!selected.value?.nodes.length && selected.value.nodes.every(node => terminal(node.runState)))
const activeCount = computed(() => selected.value?.nodes.filter(node => ['RUNNING','WAITING_APPROVAL','RECOVERING'].includes(node.runState)).length ?? 0)
const succeededCount = computed(() => selected.value?.nodes.filter(node => node.runState === 'SUCCEEDED').length ?? 0)
const canCancel = computed(() => !!selected.value && selected.value.state !== 'CANCELED' && selected.value.nodes.some(node => !terminal(node.runState)))
const ownPending = computed(() => pending.value?.body.projectId === props.project.id)

function message(e: unknown) { return e instanceof Error ? e.message : String(e) }
function current(version: number) { return !disposed && version === epoch }
function date(value: string) { return new Date(value).toLocaleString() }
function assignment(node: DraftNode) { return assignments.value.find(item => item.session.id === node.sessionId) }
function stateLabel(state: string) {
  const key: Partial<Record<string, MessageKey>> = {
    QUEUED:'queued', RUNNING:'running', WAITING_APPROVAL:'waiting', PAUSED:'paused', RECOVERING:'recovering',
    SUCCEEDED:'succeeded', FAILED:'failed', CANCELED:'canceled', CANCELING:'workflowCanceling', REVIEW_REQUIRED:'workflowReviewRequired'
  }
  return key[state] ? props.t(key[state]!) : state
}
function queuedReason(node: WorkflowNode) {
  if (!selected.value) return ''
  if (['PAUSED','FAILED','CANCELING','CANCELED'].includes(selected.value.state)) return props.t('workflowStopped')
  return node.dependsOn.some(key => selected.value?.nodes.find(other => other.key === key)?.runState !== 'SUCCEEDED')
    ? props.t('workflowBlocked') : props.t('workflowQueued')
}
const validation = computed(() => {
  if (!Number.isInteger(concurrency.value) || concurrency.value < 1 || concurrency.value > 256) return props.t('workflowParallelLimit')
  if (!drafts.value.length || drafts.value.some(node => !/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(node.key))
    || new Set(drafts.value.map(node => node.key)).size !== drafts.value.length) return props.t('workflowInvalidKeys')
  const choices = drafts.value.map(assignment)
  if (choices.some(choice => !choice?.grant.authorized)
    || new Set(choices.map(choice => choice?.worktree.projectId)).size !== choices.length) return props.t('workflowMissingAssignment')
  if (new Set(choices.map(choice => choice?.worktree.baseCommit)).size !== 1) return props.t('workflowDifferentBase')
  if (drafts.value.some(node => !node.prompt.trim())) return props.t('workflowMissingPrompt')
  const completed = new Set<string>()
  for (let pass = 0; pass < drafts.value.length; pass++) {
    for (const node of drafts.value) if (node.dependencies.every(id => completed.has(id))) completed.add(node.uid)
  }
  if (completed.size !== drafts.value.length) return props.t('workflowCycle')
  return ''
})

function addNode() {
  if (drafts.value.length >= 128) return
  let key: string
  do { key = 'agent-' + (++draftSequence) } while (drafts.value.some(node => node.key === key))
  const used = new Set(drafts.value.map(node => assignment(node)?.worktree.projectId))
  const next = assignments.value.find(item => item.grant.authorized && !used.has(item.worktree.projectId))
  drafts.value.push({uid:crypto.randomUUID(), key, sessionId:next?.session.id ?? '', prompt:'', scenario:'normal', dependencies:[]})
}
function removeNode(uid: string) {
  drafts.value = drafts.value.filter(node => node.uid !== uid)
  for (const node of drafts.value) node.dependencies = node.dependencies.filter(dependency => dependency !== uid)
}
function changeAssignment(node: DraftNode) { if (assignment(node)?.session.runtimeId !== 'stub') node.scenario = 'normal' }

async function refreshList(page = offset.value) {
  const version = epoch, sequence = ++listEpoch, projectId = props.project.id
  const values = await get<Workflow[]>('/workflows?projectId=' + projectId + '&limit=' + PAGE + '&offset=' + page, abort.signal)
  if (current(version) && sequence === listEpoch) { workflows.value = values; offset.value = page }
}
async function chooseWorkflow(id: string) {
  const version = epoch, sequence = ++detailEpoch
  selected.value = undefined; evidence.value = null; copied.value = false; error.value = ''
  ++evidenceEpoch; evidenceHistory.value = []; showHistory.value = false; historyLoading.value = false; historyOffset.value = 0
  try {
    const [workflow, saved] = await Promise.all([
      get<Workflow>('/workflows/' + encodeURIComponent(id), abort.signal),
      get<WorkflowEvidence | null>('/workflows/' + encodeURIComponent(id) + '/evidence', abort.signal)
    ])
    if (!current(version) || sequence !== detailEpoch || workflow.projectId !== props.project.id) return
    selected.value = workflow; evidence.value = saved; emit('selected', workflow)
  } catch (e) { if (current(version) && sequence === detailEpoch) error.value = message(e) }
}
async function refresh() {
  if (loading.value || disabled.value) return
  const version = epoch
  loading.value = true; error.value = ''
  try {
    await refreshList()
    if (current(version) && selected.value) await chooseWorkflow(selected.value.id)
  } catch (e) { if (current(version)) error.value = message(e) }
  finally { if (current(version)) loading.value = false }
}
async function loadAssignments() {
  if (loadingAssignments.value || !props.authorized) return
  const version = epoch, sequence = ++assignmentsEpoch
  loadingAssignments.value = true; error.value = ''
  try {
    const worktrees: ManagedWorktree[] = []
    for (let start = 0; ; start += 100) {
      const page = await get<ManagedWorktree[]>('/projects/' + props.project.id + '/managed-worktrees?limit=100&offset=' + start, abort.signal)
      if (!current(version) || sequence !== assignmentsEpoch || !props.authorized) return
      worktrees.push(...page.filter(worktree => worktree.state === 'READY'))
      if (page.length < 100) break
    }
    const items: Assignment[] = []
    // Bound parallel metadata requests while still including every paginated choice.
    for (let start = 0; start < worktrees.length; start += 6) {
      const groups = await Promise.all(worktrees.slice(start, start + 6).map(async worktree => {
        const grant = await get<Grant>('/projects/' + worktree.projectId + '/execution-authorization', abort.signal)
        const sessions: Session[] = []
        for (let sessionOffset = 0; ; sessionOffset += 100) {
          const page = await get<Session[]>('/sessions?projectId=' + worktree.projectId + '&limit=100&offset=' + sessionOffset, abort.signal)
          sessions.push(...page)
          if (page.length < 100) break
        }
        return sessions.filter(session => session.runtimeId !== 'remote').map(session => ({worktree, session, grant}))
      }))
      if (!current(version) || sequence !== assignmentsEpoch || !props.authorized) return
      for (const group of groups) items.push(...group)
    }
    if (current(version) && sequence === assignmentsEpoch) assignments.value = items
  } catch(e) { if (current(version) && sequence === assignmentsEpoch) error.value = message(e) }
  finally { if (current(version) && sequence === assignmentsEpoch) loadingAssignments.value = false }
}
async function openForm() {
  if (disabled.value || pending.value || !props.authorized) return
  showForm.value = !showForm.value
  if (!showForm.value) return
  const version = epoch
  await loadAssignments()
  if (current(version) && !drafts.value.length) { addNode(); addNode() }
}
async function submit() {
  if (disabled.value || pending.value || validation.value || !props.authorized || !name.value.trim()) return
  const body: WorkflowInput = {
    projectId: props.project.id, name:name.value.trim(), maxConcurrency:concurrency.value,
    nodes:drafts.value.map(node => ({key:node.key, sessionId:node.sessionId, prompt:node.prompt,
      scenario:assignment(node)?.session.runtimeId === 'stub' ? node.scenario : 'normal',
      dependsOn:node.dependencies.map(uid => drafts.value.find(candidate => candidate.uid === uid)!.key)}))
  }
  const request = {key:crypto.randomUUID(), body}
  try { saveWorkflowSubmission(request) } catch(e) { error.value = message(e); return }
  pending.value = request
  await resolveSubmission()
}
async function resolveSubmission() {
  const request = pending.value, version = epoch
  if (!request || disabled.value) return
  busy.value = true; error.value = ''
  try {
    const workflow = await post<Workflow>('/workflows', request.body, request.key)
    if (!workflow?.id || workflow.projectId !== request.body.projectId || !Array.isArray(workflow.nodes)) {
      throw new Error(props.t('workflowSubmissionUnconfirmed'))
    }
    clearWorkflowSubmission()
    if (!current(version)) return
    pending.value = undefined
    if (workflow.projectId !== props.project.id) { emit('openWorkflow', workflow); return }
    clearWorkflowDraft(props.project.id)
    showForm.value = false; name.value = ''; drafts.value = []; concurrency.value = 2
    await refreshList(0)
    if (current(version)) await chooseWorkflow(workflow.id)
  } catch(e) {
    if (e instanceof ApiError && e.status >= 400 && e.status < 500 && e.status !== 408) {
      clearWorkflowSubmission()
      if (current(version)) pending.value = undefined
    }
    if (current(version)) error.value = message(e)
  } finally { if (current(version)) busy.value = false }
}
async function cancel() {
  const workflow = selected.value, version = epoch, sequence = detailEpoch
  if (!workflow || disabled.value || !canCancel.value) return
  busy.value = true; error.value = ''
  try {
    const value = await post<Workflow>('/workflows/' + workflow.id + '/cancel')
    if (current(version) && sequence === detailEpoch) { selected.value = value; emit('selected', value) }
    if (current(version)) await refreshList()
  } catch(e) { if (current(version)) error.value = message(e) }
  finally { if (current(version)) busy.value = false }
}
async function capture() {
  const workflow = selected.value, version = epoch, sequence = detailEpoch
  if (!workflow || disabled.value || !canCapture.value) return
  busy.value = true; copied.value = false; error.value = ''
  try {
    const value = await post<WorkflowEvidence>('/workflows/' + workflow.id + '/evidence')
    if (current(version) && sequence === detailEpoch) { evidence.value = value; evidenceHistory.value = []; showHistory.value = false; historyOffset.value = 0; ++evidenceEpoch }
  } catch(e) { if (current(version) && sequence === detailEpoch) error.value = message(e) }
  finally { if (current(version)) busy.value = false }
}
async function loadEvidenceHistory(page = 0) {
  const id = selected.value?.id, version = epoch, sequence = detailEpoch, request = ++evidenceEpoch
  if (!id || disabled.value) return
  historyLoading.value = true; showHistory.value = true; error.value = ''
  try {
    const values = await get<WorkflowEvidence[]>('/workflows/' + id + '/evidence/history?limit=10&offset=' + page, abort.signal)
    if (current(version) && sequence === detailEpoch && request === evidenceEpoch) { evidenceHistory.value = values; historyOffset.value = page }
  } catch(e) { if (current(version) && sequence === detailEpoch && request === evidenceEpoch) error.value = message(e) }
  finally { if (current(version) && sequence === detailEpoch && request === evidenceEpoch) historyLoading.value = false }
}
async function copyEvidence() {
  const saved = evidence.value, sequence = detailEpoch
  if (!saved) return
  try { await navigator.clipboard.writeText(saved.content); if (!disposed && sequence === detailEpoch) copied.value = true }
  catch(e) { if (!disposed && sequence === detailEpoch) error.value = message(e) }
}
async function pageWorkflows(page: number) {
  const version = epoch
  try { await refreshList(page) } catch(e) { if (current(version)) error.value = message(e) }
}
async function poll() {
  if (disposed || polling || disabled.value || loading.value) return
  polling = true
  const version = epoch, id = selected.value?.id, sequence = detailEpoch
  try {
    await refreshList()
    if (id) {
      const value = await get<Workflow>('/workflows/' + id, abort.signal)
      if (current(version) && sequence === detailEpoch && selected.value?.id === id) { selected.value = value; emit('selected', value) }
    }
  } catch(e) { if (current(version)) error.value = message(e) }
  finally { polling = false }
}
watch(() => props.project.id, async () => {
  ++epoch; ++detailEpoch; ++assignmentsEpoch; abort.abort(); abort = new AbortController()
  workflows.value = []; offset.value = 0; selected.value = undefined; evidence.value = null; assignments.value = []
  drafts.value = []; showForm.value = false; name.value = ''; concurrency.value = 2; error.value = ''; loadingAssignments.value = false
  const savedDraft = loadWorkflowDraft(props.project.id)
  if (savedDraft) { name.value = savedDraft.name; concurrency.value = savedDraft.concurrency; drafts.value = structuredClone(savedDraft.nodes); draftSequence = savedDraft.sequence; showForm.value = true }
  const version = epoch
  try {
    await refreshList(0)
    if (current(version) && savedDraft && props.authorized) await loadAssignments()
    if (current(version) && props.focusId) await chooseWorkflow(props.focusId)
  } catch(e) { if (current(version)) error.value = message(e) }
}, {immediate:true})
watch(() => props.focusId, id => { if (id && id !== selected.value?.id) void chooseWorkflow(id) })
watch(() => props.authorized, authorized => {
  if (!authorized) { ++assignmentsEpoch; assignments.value = []; loadingAssignments.value = false; showForm.value = false }
  else if (loadWorkflowDraft(props.project.id)) { showForm.value = true; void loadAssignments() }
})
const timer = setInterval(() => void poll(), 1800)
onUnmounted(() => {
  if (drafts.value.length) saveWorkflowDraft(props.project.id, {name:name.value, concurrency:concurrency.value, nodes:drafts.value.map(node => ({...toRaw(node), dependencies:[...node.dependencies]})), sequence:draftSequence})
  disposed = true; ++epoch; abort.abort(); clearInterval(timer)
})
</script>

<template>
  <section class="workflow-panel" :aria-label="t('workflows')">
    <div class="section-title workflow-heading">
      <div><h2>{{t('workflows')}}</h2><p class="muted">{{t('workflowNote')}}</p></div>
      <div class="actions"><button :disabled="disabled || loading" @click="refresh">{{t('refresh')}}</button><button :disabled="disabled || !!pending || !authorized" @click="openForm">{{t('newWorkflow')}}</button></div>
    </div>
    <p v-if="!authorized" class="muted">{{t('workflowWorkspaceNote')}} {{t('remoteLocalDag')}}</p>
    <div v-if="error" class="workflow-error" role="alert"><span>{{error}}</span><button class="small" @click="error=''">{{t('close')}}</button></div>
    <div v-if="pending && !busy" class="notice workflow-pending" role="status">
      <div><b>{{t('workflowSubmissionUnconfirmed')}}</b><p>{{t('workflowSubmissionNote')}}</p><p v-if="!ownPending" class="muted">{{t('workflowPendingProject')}} · {{pending.body.projectId}}</p></div>
      <button :disabled="disabled" @click="resolveSubmission">{{t('checkSubmission')}}</button>
    </div>
    <form v-if="showForm" class="workflow-form" @submit.prevent="submit">
      <div class="form-grid">
        <label>{{t('workflowName')}}<input v-model="name" maxlength="256" required :disabled="disabled || !!pending"></label>
        <label>{{t('workflowConcurrency')}}<input v-model.number="concurrency" type="number" min="1" max="256" step="1" required :disabled="disabled || !!pending"></label>
      </div>
      <div class="workflow-workspace-note"><p class="muted">{{t('workflowWorkspaceNote')}} {{t('remoteLocalDag')}}</p><button class="small" type="button" :disabled="disabled || loadingAssignments || !!pending" @click="loadAssignments">{{loadingAssignments?t('busy'):t('workflowRefreshWorkspaces')}}</button></div>
      <p v-if="!loadingAssignments && !assignments.length" class="notice">{{t('workflowNoWorkspaces')}}</p>
      <fieldset v-for="(node, index) in drafts" :key="node.uid" class="workflow-draft-node" :disabled="disabled || !!pending" :data-node="node.key">
        <legend>{{t('workflowAgents')}} · {{index + 1}}</legend>
        <div class="workflow-node-top">
          <label>{{t('workflowNode')}}<input v-model="node.key" maxlength="64" pattern="[A-Za-z0-9][A-Za-z0-9._\-]{0,63}" :title="t('workflowNodeHint')" required spellcheck="false" autocapitalize="off"></label>
          <label>{{t('workflowAssignment')}}<select v-model="node.sessionId" :aria-label="t('workflowAssignment')" required @change="changeAssignment(node)"><option value="">{{t('workflowSelectAssignment')}}</option><option v-for="choice in assignments" :key="choice.session.id" :value="choice.session.id">{{choice.worktree.branch}} · {{choice.session.runtimeId}} · {{choice.session.id.slice(0,8)}}{{choice.grant.authorized?'':' · '+t('notAuthorized')}}</option></select></label>
          <button type="button" class="small" :disabled="drafts.length<2" @click="removeNode(node.uid)">{{t('removeWorkflowNode')}}</button>
        </div>
        <div v-if="assignment(node)" class="workflow-assignment">
          <code>{{assignment(node)!.worktree.workspace}}</code><span class="muted">{{t('workflowBase')}} · {{assignment(node)!.worktree.baseCommit.slice(0,12)}}</span>
          <button v-if="!assignment(node)!.grant.authorized" type="button" class="small" @click="emit('openWorkspace',assignment(node)!.worktree)">{{t('workflowOpenWorkspace')}}</button>
        </div>
        <label>{{t('workflowTaskPrompt')}}<textarea v-model="node.prompt" rows="3" maxlength="16384" required></textarea></label>
        <div class="workflow-dependencies"><b>{{t('workflowDependencies')}}</b><div class="workflow-dependency-choices">
          <label v-for="other in drafts.filter(candidate=>candidate.uid!==node.uid)" :key="other.uid" class="checkbox-label"><input v-model="node.dependencies" type="checkbox" :value="other.uid">{{other.key || '…'}}</label>
          <span v-if="!node.dependencies.length" class="muted">{{t('workflowNoDependencies')}}</span>
        </div></div>
        <label v-if="assignment(node)?.session.runtimeId==='stub'" class="inline-label">{{t('scenario')}}<select v-model="node.scenario" :aria-label="t('scenario')"><option value="normal">{{t('normal')}}</option><option value="approval">{{t('approval')}}</option><option value="wait">{{t('wait')}}</option></select></label>
      </fieldset>
      <div class="actions"><button type="button" :disabled="disabled || !!pending || drafts.length>=128" @click="addNode">{{t('addWorkflowNode')}}</button><span class="muted">{{drafts.length}} / 128</span></div>
      <p v-if="validation && drafts.length" class="muted workflow-validation">{{validation}}</p>
      <div class="actions"><button class="primary" :disabled="disabled || !!pending || !authorized || !name.trim() || !!validation">{{busy?t('busy'):t('createWorkflow')}}</button><button type="button" :disabled="disabled" @click="showForm=false">{{t('close')}}</button></div>
    </form>
    <div class="workflow-layout" :class="{'has-selection':!!selected}">
      <div class="workflow-list">
        <p v-if="!workflows.length" class="muted empty">{{t('workflowEmpty')}}</p>
        <button v-for="workflow in workflows" :key="workflow.id" class="workflow-list-item" :class="{active:selected?.id===workflow.id}" :disabled="disabled" @click="chooseWorkflow(workflow.id)">
          <b>{{workflow.name}}</b><span :class="['pill',workflow.state.toLowerCase()]">{{stateLabel(workflow.state)}}</span>
          <small>{{workflow.nodes.filter(node=>node.runState==='SUCCEEDED').length}} / {{workflow.nodes.length}} · {{t('workflowConcurrency')}} {{workflow.maxConcurrency}}</small>
        </button>
        <div class="pager"><button :disabled="disabled || offset===0" @click="pageWorkflows(Math.max(0,offset-PAGE))">{{t('prev')}}</button><button :disabled="disabled || workflows.length<PAGE" @click="pageWorkflows(offset+PAGE)">{{t('next')}}</button></div>
      </div>
      <article v-if="selected" class="workflow-detail" :data-workflow="selected.id" :data-state="selected.state">
        <div class="section-title"><div><h3>{{selected.name}}</h3><code class="muted">{{selected.id}}</code></div><span :class="['pill',selected.state.toLowerCase()]">{{stateLabel(selected.state)}}</span></div>
        <div class="workflow-stats"><span>{{t('workflowProgress')}} <b>{{succeededCount}} / {{selected.nodes.length}}</b></span><span>{{t('workflowActive')}} <b>{{activeCount}} / {{selected.maxConcurrency}}</b></span><time>{{date(selected.createdAt)}}</time></div>
        <p v-if="selected.state==='REVIEW_REQUIRED'" class="notice">{{t('workflowReviewNote')}}</p>
        <p v-if="['PAUSED','FAILED','CANCELING'].includes(selected.state)" class="notice">{{t('workflowRecoveryNote')}}</p>
        <ol class="workflow-nodes">
          <li v-for="node in selected.nodes" :key="node.key" class="workflow-node" :data-node="node.key" :data-state="node.runState">
            <div class="section-title"><b>{{node.key}}</b><span :class="['pill',node.runState.toLowerCase()]">{{stateLabel(node.runState)}}</span></div>
            <div class="workflow-node-meta"><span>{{node.runtimeId}} · {{node.branch}}</span><code>{{node.workspace}}</code></div>
            <div class="workflow-node-dependencies"><span class="muted">{{t('workflowDependencies')}}</span><span v-for="key in node.dependsOn" :key="key" class="pill neutral">{{key}}</span><span v-if="!node.dependsOn.length" class="muted">—</span></div>
            <p v-if="node.runState==='QUEUED'" class="muted">{{queuedReason(node)}}</p>
            <button class="small" :disabled="disabled" @click="emit('openNode',selected,node)">{{t('workflowOpenNode')}} · {{node.runId.slice(0,8)}}</button>
          </li>
        </ol>
        <button v-if="canCancel" :disabled="disabled" @click="cancel">{{t('cancelWorkflow')}}</button>
        <section class="workflow-evidence">
          <div class="section-title"><h3>{{t('workflowEvidence')}}</h3><div class="actions"><button :disabled="disabled || historyLoading" @click="loadEvidenceHistory()">{{t('workflowEvidenceHistory')}}</button><button :disabled="disabled || !authorized || !canCapture" @click="capture">{{t('workflowCaptureEvidence')}}</button></div></div>
          <p class="muted">{{t('workflowEvidenceNote')}}</p><p v-if="!canCapture" class="muted">{{t('workflowEvidenceUnavailable')}}</p>
          <div v-if="showHistory" class="workflow-evidence-history"><p class="muted">{{t('workflowReportHistoryNote')}}</p><p v-if="!evidenceHistory.length && !historyLoading" class="muted">{{t('workflowNoEvidence')}}</p><button v-for="saved in evidenceHistory" :key="saved.sha256 + saved.createdAt" class="workflow-history-item" :class="{active:evidence?.sha256===saved.sha256}" @click="evidence=saved; copied=false"><time>{{date(saved.createdAt)}}</time><code>{{saved.sha256.slice(0,16)}}</code></button><div class="pager"><button :disabled="historyLoading || historyOffset===0" @click="loadEvidenceHistory(Math.max(0,historyOffset-10))">{{t('prev')}}</button><button :disabled="historyLoading || evidenceHistory.length<10" @click="loadEvidenceHistory(historyOffset+10)">{{t('next')}}</button></div></div>
          <template v-if="evidence"><div class="workflow-evidence-meta"><b>{{t('workflowEvidenceSnapshot')}}</b><time>{{date(evidence.createdAt)}}</time><code class="hash">SHA-256: {{evidence.sha256}}</code></div><button class="small" @click="copyEvidence">{{copied?t('evidenceCopied'):t('copyEvidence')}}</button><pre class="workflow-report">{{evidence.content}}</pre></template>
          <p v-else class="muted empty">{{t('workflowNoEvidence')}}</p>
        </section>
      </article>
    </div>
  </section>
</template>
