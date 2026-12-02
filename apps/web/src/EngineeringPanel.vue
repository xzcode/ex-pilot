<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ApiError, get, terminal } from './api'
import type { Approval, ExecutionEvent, ManagedRun, Project } from './api'
import type { MessageKey } from './preferences'
import { engineeringPost } from './engineering'
import type { EngineeringAcceptance, EngineeringEvidence, EngineeringExecution, EngineeringKind, EngineeringMilestone, EngineeringProfile, EngineeringReconciliation, EngineeringReview } from './engineering'
import { clearEngineeringSubmission, loadEngineeringSubmission, saveEngineeringSubmission } from './engineeringSubmissions'
import type { EngineeringSubmission, EngineeringSubmissionKind } from './engineeringSubmissions'
import './engineering.css'

const props = defineProps<{ project: Project; authorized: boolean; parentBusy: boolean; t: (key: MessageKey) => string }>()
const PAGE = 12
const profiles = ref<EngineeringProfile[]>([]), executions = ref<EngineeringExecution[]>([]), milestones = ref<EngineeringMilestone[]>([])
const selected = ref<EngineeringExecution>(), selectedId = ref(''), evidence = ref<EngineeringEvidence | null>(null)
const selectedRun = ref<ManagedRun>()
const approvals = ref<Approval[]>([]), events = ref<ExecutionEvent[]>([]), reviews = ref<EngineeringReview[]>([]), reconciliations = ref<EngineeringReconciliation[]>([])
const sources = ref<EngineeringExecution[]>([]), offset = ref(0), milestoneOffset = ref(0), eventAfter = ref(0), lastSequence = ref(0)
const busy = ref(false), loading = ref(false), error = ref(''), copied = ref(false)
const pending = ref<EngineeringSubmission | undefined>(loadEngineeringSubmission())
const pendingChecked = ref(false)
const form = ref<'pipeline' | 'action'>(), profileId = ref(''), executionName = ref(''), sourceId = ref('')
const reviewConfirmed = ref(false), reviewNotes = ref(''), reviewDecision = ref<'ACCEPTED' | 'REJECTED'>('ACCEPTED')
const confirmedStopped = ref(false), confirmedTarget = ref(false), recoveryNotes = ref('')
const showMilestoneForm = ref(false), milestoneName = ref(''), milestoneDescription = ref('')
const accepting = ref<EngineeringMilestone>(), acceptedSource = ref(''), acceptanceNotes = ref(''), acceptanceConfirmed = ref(false)
const historyMilestone = ref<EngineeringMilestone>(), acceptanceHistory = ref<EngineeringAcceptance[]>([])
let epoch = 0, listEpoch = 0, detailEpoch = 0, sourceEpoch = 0, historyEpoch = 0, disposed = false, polling = false
let abort = new AbortController()
const disabled = computed(() => props.parentBusy || busy.value || !!pending.value)
const profileChoices = computed(() => profiles.value.filter(profile => form.value === 'pipeline' ? profile.kind === 'PIPELINE' : profile.kind !== 'PIPELINE'))
const chosenProfile = computed(() => profileChoices.value.find(profile => profile.id === profileId.value))
const canReview = computed(() => selected.value?.runState === 'SUCCEEDED' && !!evidence.value
  && evidence.value.sha256 === selected.value.evidenceSha256 && evidence.value.sourceSha256 === selected.value.resultSourceSha256)
const canCancel = computed(() => selected.value && !terminal(selected.value.runState) && !selectedRun.value?.cancellationRequestedAt)
const pendingApprovals = computed(() => approvals.value.filter(approval => approval.status === 'PENDING'))
const selectedStages = computed(() => selected.value?.kind === 'PIPELINE' ? ['BUILD','TEST','REVIEW'] : selected.value ? [selected.value.kind] : [])
const toolEvents = computed(() => {
  const latest = new Map<string, ExecutionEvent>()
  for (const event of events.value) if (event.type === 'TOOL_UPDATED' && typeof event.payload.itemId === 'string') latest.set(event.payload.itemId, event)
  return latest
})
const eventNext = computed(() => events.value.at(-1)?.sequence ?? eventAfter.value)
const evidenceText = computed(() => evidence.value?.content ?? '')

function message(reason: unknown) { return reason instanceof Error ? reason.message : String(reason) }
function current(version: number) { return !disposed && version === epoch }
function date(value: string) { return new Date(value).toLocaleString() }
function short(value: string) { return value.slice(0, 12) }
function stateLabel(state: string) {
  const keys: Record<string, MessageKey> = {
    QUEUED:'engineeringQueued', RUNNING:'engineeringRunning', RECOVERING:'engineeringRunning', WAITING_APPROVAL:'engineeringApprovalPending',
    PAUSED:'engineeringUncertain', FAILED:'engineeringFailed', CANCELED:'engineeringCanceled', REVIEW_REQUIRED:'engineeringReviewRequired',
    ACCEPTED:'engineeringAccepted', REJECTED:'engineeringRejected', SUCCEEDED:'engineeringSucceeded', OPEN:'engineeringMilestoneOpen',
    PENDING:'engineeringApprovalPending', APPROVED:'approve', DENIED:'deny', EXPIRED:'engineeringUnavailable',
    started:'engineeringRunning', completed:'engineeringSucceeded', failed:'engineeringFailed'
  }
  return keys[state] ? props.t(keys[state]) : state
}
function kindLabel(kind: EngineeringKind) {
  const keys: Record<EngineeringKind, MessageKey> = {PIPELINE:'engineeringKindPipeline',GIT_COMMIT:'engineeringKindCommit',GIT_PUSH:'engineeringKindPush',CI:'engineeringKindCi',DEPLOY:'engineeringKindDeploy'}
  return props.t(keys[kind])
}
function stageLabel(stage: string) {
  const keys: Record<string, MessageKey> = {BUILD:'engineeringStepBuild',TEST:'engineeringStepTest',REVIEW:'engineeringStepReview'}
  return keys[stage] ? props.t(keys[stage]) : ['PIPELINE','GIT_COMMIT','GIT_PUSH','CI','DEPLOY'].includes(stage) ? kindLabel(stage as EngineeringKind) : stage
}
function stageKey(stage: string, index: number) { return 'step-' + (index + 1) + '-' + stage.toLowerCase() }
function stageEvent(stage: string, index: number) { return toolEvents.value.get(stageKey(stage, index)) }
function stageState(stage: string, index: number) {
  const event = stageEvent(stage, index)
  if (event) {
    const state = String(event.payload.status)
    if (state === 'started' && selected.value?.runState === 'PAUSED') return 'PAUSED'
    if (state === 'started' && selected.value?.runState === 'CANCELED') return 'CANCELED'
    return state
  }
  if (eventAfter.value > 0) return 'unknown'
  const firstUnstarted = selectedStages.value.findIndex((item, itemIndex) => !stageEvent(item, itemIndex))
  return pendingApprovals.value.length && index === firstUnstarted ? 'PENDING' : 'notStarted'
}
function stageStateLabel(stage: string, index: number) {
  const state = stageState(stage, index)
  if (state === 'unknown') return props.t('engineeringEvents')
  if (state === 'notStarted') return props.t('engineeringNotStarted')
  return stateLabel(state)
}
function eventText(event: ExecutionEvent) {
  if (event.type === 'TEXT_DELTA') return String(event.payload.text ?? '')
  if (event.type === 'ARTIFACT') return String(event.payload.name ?? '') + ' · ' + String(event.payload.provenance ?? '')
  return JSON.stringify(event.payload, null, 2)
}
function pendingLabel(kind: EngineeringSubmissionKind) {
  const keys: Record<EngineeringSubmissionKind, MessageKey> = {execution:'engineeringCreatePipeline',milestone:'engineeringCreateMilestoneAction',review:'engineeringReviewAction',accept:'engineeringAcceptMilestoneAction',approval:'engineeringApproval',cancel:'engineeringCancel',reconcile:'engineeringReconcile'}
  return props.t(keys[kind])
}

async function overview(page = offset.value, milestonePage = milestoneOffset.value) {
  const version = epoch, sequence = ++listEpoch, project = props.project.id
  const [catalog, items, goals] = await Promise.all([
    get<EngineeringProfile[]>('/engineering/profiles', abort.signal),
    get<EngineeringExecution[]>('/engineering/executions?projectId=' + project + '&limit=' + PAGE + '&offset=' + page, abort.signal),
    get<EngineeringMilestone[]>('/engineering/milestones?projectId=' + project + '&limit=' + PAGE + '&offset=' + milestonePage, abort.signal)
  ])
  if (!current(version) || sequence !== listEpoch) return
  profiles.value = catalog; executions.value = items; milestones.value = goals; offset.value = page; milestoneOffset.value = milestonePage
}
async function details(id: string) {
  const version = epoch, sequence = ++detailEpoch, after = eventAfter.value
  const execution = await get<EngineeringExecution>('/engineering/executions/' + id, abort.signal)
  if (!current(version) || sequence !== detailEpoch || selectedId.value !== id || execution.projectId !== props.project.id) return
  const [requests, page, saved, decisions, recovery, run] = await Promise.all([
    get<Approval[]>('/runs/' + execution.runId + '/approvals', abort.signal),
    get<{events: ExecutionEvent[]; lastSequence: number}>('/runs/' + execution.runId + '/events?after=' + after + '&limit=1000', abort.signal),
    execution.evidenceSha256 ? get<EngineeringEvidence>('/engineering/executions/' + id + '/evidence', abort.signal) : Promise.resolve(null),
    get<EngineeringReview[]>('/engineering/executions/' + id + '/reviews?limit=1000', abort.signal),
    get<EngineeringReconciliation[]>('/engineering/executions/' + id + '/reconciliations?limit=1000', abort.signal),
    get<ManagedRun>('/runs/' + execution.runId, abort.signal)
  ])
  if (!current(version) || sequence !== detailEpoch || selectedId.value !== id) return
  selected.value = execution; approvals.value = requests; events.value = page.events; lastSequence.value = page.lastSequence
  evidence.value = saved; reviews.value = decisions; reconciliations.value = recovery
  selectedRun.value = run
}
async function choose(id: string) {
  if (disabled.value) return
  selectedId.value = id; selected.value = undefined; selectedRun.value = undefined; evidence.value = null; approvals.value = []; events.value = []; reviews.value = []; reconciliations.value = []
  eventAfter.value = 0; lastSequence.value = 0; copied.value = false; reviewConfirmed.value = false; reviewNotes.value = ''; reviewDecision.value = 'ACCEPTED'
  confirmedStopped.value = false; confirmedTarget.value = false; recoveryNotes.value = ''; error.value = ''
  try { await details(id) } catch(reason) { if (!disposed && selectedId.value === id) error.value = message(reason) }
}
async function refresh() {
  if (loading.value || busy.value) return
  loading.value = true; error.value = ''
  const version = epoch
  try { await overview(); if (current(version) && selectedId.value) await details(selectedId.value) }
  catch(reason) { if (current(version)) error.value = message(reason) }
  finally { if (current(version)) loading.value = false }
}
async function loadSources() {
  const version = epoch, sequence = ++sourceEpoch
  const items = await get<EngineeringExecution[]>('/engineering/executions?projectId=' + props.project.id + '&limit=1000', abort.signal)
  if (current(version) && sequence === sourceEpoch) sources.value = items.filter(item => item.kind === 'PIPELINE' && item.state === 'ACCEPTED' && item.latestReview?.decision === 'ACCEPTED')
}
async function openForm(mode: 'pipeline' | 'action') {
  if (disabled.value || !props.authorized) return
  form.value = mode; sourceId.value = ''; error.value = ''
  const first = profiles.value.find(profile => mode === 'pipeline' ? profile.kind === 'PIPELINE' : profile.kind !== 'PIPELINE')
  profileId.value = first?.id ?? ''; executionName.value = first?.name ?? ''
  if (mode === 'action') {
    try { await loadSources(); if (selected.value?.kind === 'PIPELINE' && selected.value.state === 'ACCEPTED') sourceId.value = selected.value.id }
    catch(reason) { error.value = message(reason) }
  }
}
function changeProfile() { executionName.value = chosenProfile.value?.name ?? '' }

async function submit(kind: EngineeringSubmissionKind, path: string, body: Record<string, unknown>, targetId?: string, runId?: string) {
  if (disabled.value) return
  const request: EngineeringSubmission = {kind, path, body, projectId:props.project.id, key:crypto.randomUUID(), createdAt:new Date().toISOString(),
    ...(targetId ? {targetId} : {}), ...(runId ? {runId} : {})}
  try { saveEngineeringSubmission(request) } catch(reason) { error.value = message(reason); return }
  pending.value = request
  pendingChecked.value = false
  await transmit(request)
}
function validResult(request: EngineeringSubmission, result: unknown) {
  if (!result || typeof result !== 'object' || typeof (result as {id?: unknown}).id !== 'string') return false
  const value = result as Record<string, unknown>
  if (request.kind === 'execution') return value.projectId === request.projectId && typeof value.runId === 'string'
  if (request.kind === 'milestone') return value.projectId === request.projectId
  if (request.kind === 'review' || request.kind === 'reconcile') return value.executionId === request.targetId
  if (request.kind === 'accept') return value.milestoneId === request.targetId || value.id === request.targetId
  return value.id === request.targetId
}
async function completed(request: EngineeringSubmission, result?: unknown) {
  clearEngineeringSubmission(); pending.value = undefined; pendingChecked.value = false
  if (request.projectId !== props.project.id) return
  if (request.kind === 'execution' && result && typeof result === 'object') {
    selectedId.value = (result as EngineeringExecution).id; eventAfter.value = 0; form.value = undefined
  }
  if (request.kind === 'milestone') { showMilestoneForm.value = false; milestoneName.value = ''; milestoneDescription.value = '' }
  if (request.kind === 'review') { reviewConfirmed.value = false; reviewNotes.value = '' }
  if (request.kind === 'accept') { accepting.value = undefined; acceptanceConfirmed.value = false; acceptanceNotes.value = '' }
  if (request.kind === 'reconcile') { confirmedStopped.value = false; confirmedTarget.value = false; recoveryNotes.value = '' }
  await overview(request.kind === 'execution' ? 0 : offset.value, request.kind === 'milestone' ? 0 : milestoneOffset.value)
  if (selectedId.value) await details(selectedId.value)
  if (request.kind === 'accept' && request.targetId) await loadMilestoneHistory(request.targetId)
}
async function transmit(request: EngineeringSubmission) {
  if (busy.value) return
  busy.value = true; error.value = ''
  const version = epoch
  try {
    const result = await engineeringPost<unknown>(request.path, request.body, request.key)
    if (!validResult(request, result)) throw new Error(props.t('engineeringSubmissionUnconfirmed'))
    if (current(version)) await completed(request, result)
  } catch(reason) {
    if (!current(version)) return
    if (reason instanceof ApiError && reason.status >= 400 && reason.status < 500 && ![408,429].includes(reason.status)) {
      clearEngineeringSubmission(); pending.value = undefined
    }
    error.value = message(reason)
  } finally { if (current(version)) busy.value = false }
}
async function checkSubmission() {
  const request = pending.value, version = epoch
  if (!request || busy.value || props.parentBusy) return
  if (request.kind === 'execution' || request.kind === 'milestone') { await transmit(request); return }
  busy.value = true; error.value = ''
  try {
    let confirmed = false, changed = false
    if (request.kind === 'review') {
      const items = await get<EngineeringReview[]>('/engineering/executions/' + request.targetId + '/reviews?limit=1000', abort.signal)
      confirmed = items.some(item => item.revision === Number(request.body.expectedRevision) + 1 && item.decision === request.body.decision
        && item.evidenceSha256 === request.body.evidenceSha256 && item.notes === request.body.notes)
      changed = !confirmed && items.some(item => item.revision > Number(request.body.expectedRevision))
    } else if (request.kind === 'accept') {
      const items = await get<EngineeringAcceptance[]>('/engineering/milestones/' + request.targetId + '/history?limit=1000', abort.signal)
      confirmed = items.some(item => item.revision === Number(request.body.expectedRevision) + 1 && item.executionId === request.body.executionId && item.notes === request.body.notes)
      changed = !confirmed && items.some(item => item.revision > Number(request.body.expectedRevision))
    } else if (request.kind === 'approval') {
      const items = await get<Approval[]>('/runs/' + request.runId + '/approvals', abort.signal)
      confirmed = items.some(item => item.id === request.targetId && item.status === (request.body.approved ? 'APPROVED' : 'DENIED'))
      changed = !confirmed && items.some(item => item.id === request.targetId && item.status !== 'PENDING')
    } else if (request.kind === 'cancel') {
      const run = await get<ManagedRun>('/runs/' + request.runId, abort.signal)
      confirmed = !!run.cancellationRequestedAt || run.run.state === 'CANCELED'
    } else if (request.kind === 'reconcile') {
      const items = await get<EngineeringReconciliation[]>('/engineering/executions/' + request.targetId + '/reconciliations?limit=1000', abort.signal)
      confirmed = items.some(item => item.runId === request.runId && item.notes === request.body.notes && Date.parse(item.createdAt) >= Date.parse(request.createdAt))
    }
    if (!current(version)) return
    if (confirmed) await completed(request)
    else if (changed) { await completed(request); error.value = props.t('engineeringDecisionChanged') }
    else { pendingChecked.value = true; error.value = props.t('engineeringSubmissionUnconfirmed') }
  } catch(reason) { if (current(version)) error.value = message(reason) }
  finally { if (current(version)) busy.value = false }
}
async function resubmitDecision() {
  const request = pending.value
  if (!request || !pendingChecked.value || !['review','accept','approval','cancel'].includes(request.kind)) return
  pendingChecked.value = false
  await transmit(request)
}
async function returnRecovery() {
  const request = pending.value
  if (!request || request.kind !== 'reconcile' || !pendingChecked.value || busy.value) return
  clearEngineeringSubmission(); pending.value = undefined; pendingChecked.value = false
  confirmedStopped.value = false; confirmedTarget.value = false; recoveryNotes.value = String(request.body.notes)
  if (request.projectId === props.project.id && request.targetId) {
    selectedId.value = request.targetId
    try { await details(request.targetId) } catch(reason) { error.value = message(reason) }
  }
}
async function createExecution() {
  if (!chosenProfile.value || !executionName.value.trim() || !props.authorized || (form.value === 'action' && !sourceId.value)) return
  await submit('execution', '/engineering/executions', {projectId:props.project.id,profileId:chosenProfile.value.id,name:executionName.value.trim(),
    ...(form.value === 'action' ? {sourceExecutionId:sourceId.value} : {})})
}
async function decide(approval: Approval, approved: boolean) {
  if (!selected.value || approval.runId !== selected.value.runId || approval.status !== 'PENDING') return
  if (approved && !window.confirm(props.t('engineeringApprovalConfirm'))) return
  await submit('approval', '/approvals/' + approval.id + '/decision', {approved}, approval.id, approval.runId)
}
async function review() {
  const execution = selected.value
  if (!execution || !canReview.value || !reviewConfirmed.value || !reviewNotes.value.trim()) return
  await submit('review', '/engineering/executions/' + execution.id + '/review', {
    decision:reviewDecision.value,expectedRevision:execution.latestReview?.revision ?? 0,evidenceSha256:execution.evidenceSha256,notes:reviewNotes.value.trim()
  }, execution.id, execution.runId)
}
async function cancel() {
  const execution = selected.value
  if (!execution || !canCancel.value || !window.confirm(props.t('engineeringCancelConfirm'))) return
  await submit('cancel', '/engineering/executions/' + execution.id + '/cancel', {}, execution.id, execution.runId)
}
async function reconcile() {
  const execution = selected.value
  if (!execution || execution.runState !== 'PAUSED' || !confirmedStopped.value || !confirmedTarget.value || !recoveryNotes.value.trim()) return
  await submit('reconcile', '/engineering/executions/' + execution.id + '/reconcile', {
    confirmedStopped:true,confirmedTargetReviewed:true,notes:recoveryNotes.value.trim()
  }, execution.id, execution.runId)
}
async function createMilestone() {
  if (!milestoneName.value.trim()) return
  await submit('milestone', '/engineering/milestones', {projectId:props.project.id,name:milestoneName.value.trim(),description:milestoneDescription.value.trim()})
}
async function openAcceptance(milestone: EngineeringMilestone) {
  if (disabled.value) return
  accepting.value = milestone; acceptanceConfirmed.value = false; acceptanceNotes.value = ''; acceptedSource.value = ''
  try { await loadSources(); if (selected.value?.kind === 'PIPELINE' && selected.value.state === 'ACCEPTED') acceptedSource.value = selected.value.id }
  catch(reason) { error.value = message(reason) }
}
async function acceptMilestone() {
  const milestone = accepting.value
  if (!milestone || !acceptedSource.value || !acceptanceConfirmed.value || !acceptanceNotes.value.trim()) return
  await submit('accept', '/engineering/milestones/' + milestone.id + '/accept', {executionId:acceptedSource.value,expectedRevision:milestone.revision,notes:acceptanceNotes.value.trim()}, milestone.id)
}
async function loadMilestoneHistory(id: string) {
  const version = epoch, sequence = ++historyEpoch
  const [milestone, items] = await Promise.all([
    get<EngineeringMilestone>('/engineering/milestones/' + id, abort.signal),
    get<EngineeringAcceptance[]>('/engineering/milestones/' + id + '/history?limit=1000', abort.signal)
  ])
  if (current(version) && sequence === historyEpoch) { historyMilestone.value = milestone; acceptanceHistory.value = items }
}
async function inspectMilestone(milestone: EngineeringMilestone) {
  error.value = ''
  try { await loadMilestoneHistory(milestone.id) } catch(reason) { error.value = message(reason) }
}
async function pageExecutions(page: number) { try { await overview(page) } catch(reason) { error.value = message(reason) } }
async function pageMilestones(page: number) { try { await overview(offset.value, page) } catch(reason) { error.value = message(reason) } }
async function pageEvents(after: number) {
  if (!selectedId.value) return
  eventAfter.value = after
  try { await details(selectedId.value) } catch(reason) { error.value = message(reason) }
}
async function copyEvidence() {
  if (!evidence.value) return
  try { await navigator.clipboard.writeText(evidence.value.content); copied.value = true } catch(reason) { error.value = message(reason) }
}
async function poll() {
  if (disposed || polling || busy.value || loading.value) return
  if (!profiles.value.length && !executions.value.length && !milestones.value.length && !pending.value) return
  polling = true
  const version = epoch
  try { await overview(); if (current(version) && selectedId.value) await details(selectedId.value) }
  catch(reason) { if (current(version)) error.value = message(reason) }
  finally { polling = false }
}
watch(() => [selected.value?.id, selected.value?.evidenceSha256, selected.value?.latestReview?.revision].join('|'), () => {
  reviewConfirmed.value = false
})
watch(() => props.authorized, authorized => { if (!authorized) form.value = undefined })
watch(() => props.project.id, async () => {
  ++epoch; ++detailEpoch; ++sourceEpoch; ++historyEpoch; abort.abort(); abort = new AbortController()
  executions.value = []; milestones.value = []; selected.value = undefined; selectedRun.value = undefined; selectedId.value = ''; evidence.value = null
  approvals.value = []; events.value = []; reviews.value = []; reconciliations.value = []; sources.value = []; offset.value = 0; milestoneOffset.value = 0
  form.value = undefined; accepting.value = undefined; historyMilestone.value = undefined; error.value = ''
  await refresh()
}, {immediate:true})
const timer = setInterval(() => void poll(), 1800)
onUnmounted(() => { disposed = true; ++epoch; abort.abort(); clearInterval(timer) })
</script>

<template>
  <section class="engineering-panel" :id="'engineering-'+project.id" :aria-label="t('engineering')">
    <div class="section-title engineering-heading">
      <div><h2>{{t('engineering')}}</h2><p class="muted">{{t('engineeringNote')}}</p></div>
      <div class="actions">
        <button :disabled="busy || loading" @click="refresh">{{t('refresh')}}</button>
        <button :disabled="disabled || !authorized || !profiles.some(item=>item.kind==='PIPELINE')" @click="openForm('pipeline')">{{t('engineeringNewPipeline')}}</button>
        <button :disabled="disabled || !authorized || !profiles.some(item=>item.kind!=='PIPELINE')" @click="openForm('action')">{{t('engineeringNewAction')}}</button>
      </div>
    </div>
    <p v-if="!profiles.length" class="muted">{{t('engineeringDisabled')}}</p>
    <p v-else-if="!authorized" class="muted">{{t('engineeringGrant')}}</p>
    <div v-if="error" role="alert" class="engineering-error"><span>{{error}}</span><button class="small" @click="error=''">{{t('close')}}</button></div>
    <div v-if="pending && !busy" role="status" class="notice engineering-pending">
      <b>{{t('engineeringSubmissionUnconfirmed')}}</b><p>{{t('engineeringSubmissionNote')}}</p>
      <p class="muted">{{t('engineeringPendingOperation')}} · {{pendingLabel(pending.kind)}}<template v-if="pending.projectId!==project.id"> · {{t('engineeringPendingProject')}} {{pending.projectId}}</template></p>
      <button :disabled="busy || parentBusy" @click="checkSubmission">{{busy?t('busy'):t('engineeringCheckSubmission')}}</button>
      <template v-if="pendingChecked && ['review','accept','approval','cancel'].includes(pending.kind)"><p>{{t('engineeringResubmitNote')}}</p><button :disabled="busy || parentBusy" @click="resubmitDecision">{{t('engineeringResubmitDecision')}}</button></template>
      <template v-if="pendingChecked && pending.kind==='reconcile'"><p>{{t('engineeringReturnRecoveryNote')}}</p><button :disabled="busy || parentBusy" @click="returnRecovery">{{t('engineeringReturnRecovery')}}</button></template>
    </div>
    <form v-if="form" class="engineering-form" @submit.prevent="createExecution">
      <h3>{{form==='pipeline'?t('engineeringNewPipeline'):t('engineeringNewAction')}}</h3>
      <p class="muted">{{form==='pipeline'?t('engineeringProfileNote'):t('engineeringActionNote')}}</p>
      <div class="engineering-fields">
        <label>{{t('engineeringProfile')}}<select v-model="profileId" :aria-label="t('engineeringProfile')" :disabled="disabled" required @change="changeProfile"><option v-for="profile in profileChoices" :key="profile.id" :value="profile.id">{{profile.name}} · {{kindLabel(profile.kind)}}</option></select></label>
        <label>{{t('engineeringExecutionName')}}<input v-model="executionName" maxlength="256" :disabled="disabled" required></label>
      </div>
      <p v-if="chosenProfile" class="engineering-stage-preview"><span v-for="stage in chosenProfile.stages" :key="stage" class="pill neutral">{{stageLabel(stage)}}</span></p>
      <label v-if="form==='action'">{{t('engineeringSourceRun')}}<select v-model="sourceId" :aria-label="t('engineeringSourceRun')" :disabled="disabled" required><option value="">{{t('engineeringChooseSource')}}</option><option v-for="source in sources" :key="source.id" :value="source.id">{{source.name}} · {{short(source.snapshot.sourceHead)}} · {{short(source.id)}}</option></select></label>
      <div v-if="form==='action' && sourceId" class="engineering-source-choice"><code>{{sources.find(item=>item.id===sourceId)?.evidenceSha256}}</code></div>
      <div class="actions"><button class="primary" :disabled="disabled || !authorized || !chosenProfile || !executionName.trim() || (form==='action' && !sourceId)">{{busy?t('busy'):form==='pipeline'?t('engineeringStart'):t('engineeringSubmitAction')}}</button><button type="button" :disabled="busy" @click="form=undefined">{{t('close')}}</button></div>
    </form>
    <div class="engineering-layout" :class="{'has-selection':!!selectedId}">
      <div class="engineering-list">
        <h3>{{t('engineeringHistory')}}</h3><p v-if="!executions.length" class="muted empty">{{t('engineeringEmpty')}}</p>
        <button v-for="execution in executions" :key="execution.id" class="engineering-list-item" :class="{active:selectedId===execution.id}" :disabled="disabled" @click="choose(execution.id)">
          <b>{{execution.name}}</b><span :class="['pill',execution.state.toLowerCase()]">{{stateLabel(execution.state)}}</span>
          <small>{{kindLabel(execution.kind)}} · {{short(execution.id)}}</small><time>{{date(execution.createdAt)}}</time>
        </button>
        <div class="pager"><button :disabled="disabled || offset===0" @click="pageExecutions(Math.max(0,offset-PAGE))">{{t('prev')}}</button><button :disabled="disabled || executions.length<PAGE" @click="pageExecutions(offset+PAGE)">{{t('next')}}</button></div>
      </div>
      <article v-if="selected" class="engineering-detail" :data-execution="selected.id" :data-state="selected.state" :data-run-state="selected.runState">
        <div class="section-title"><div><h3>{{selected.name}}</h3><small class="muted">{{kindLabel(selected.kind)}} · {{short(selected.runId)}}</small></div><span :class="['pill',selected.state.toLowerCase()]">{{stateLabel(selected.state)}}</span></div>
        <dl class="engineering-source">
          <dt>{{t('engineeringWorkspace')}}</dt><dd><code>{{selected.snapshot.workspace}}</code></dd>
          <dt>{{t('engineeringHead')}}</dt><dd><code>{{selected.snapshot.sourceHead}}</code></dd>
          <dt>{{t('engineeringSourceDigest')}}</dt><dd><code>{{selected.snapshot.sourceSha256}}</code></dd>
          <dt>{{t('engineeringProfileRevision')}}</dt><dd><code>{{selected.snapshot.configurationSha256}}</code></dd>
          <template v-if="selected.sourceExecutionId"><dt>{{t('engineeringSourceRun')}}</dt><dd><button class="small" :disabled="disabled" @click="choose(selected.sourceExecutionId!)">{{short(selected.sourceExecutionId)}}</button></dd></template>
          <template v-if="selected.sourceReviewId"><dt>{{t('engineeringReviewId')}}</dt><dd><code>{{selected.sourceReviewId}}</code></dd></template>
        </dl>
        <p v-if="selected.state==='REVIEW_REQUIRED' && selected.kind==='PIPELINE'" class="notice">{{t('engineeringReviewNote')}}</p>
        <p v-if="selected.state==='PAUSED'" class="notice">{{t('engineeringUnknownNote')}}</p>
        <p v-if="selectedRun?.cancellationRequestedAt && !terminal(selected.runState)" class="notice">{{t('cancellation')}}</p>
        <section class="engineering-steps"><h3>{{t('engineeringStages')}}</h3>
          <article v-for="(stage,index) in selectedStages" :key="stageKey(stage,index)" class="engineering-step" :data-step="stageKey(stage,index)" :data-state="stageState(stage,index)">
            <div class="section-title"><b>{{index+1}}. {{stageLabel(stage)}}</b><span class="pill">{{stageStateLabel(stage,index)}}</span></div>
            <template v-if="stageEvent(stage,index)">
              <p v-if="typeof stageEvent(stage,index)?.payload.exitCode==='number'" class="muted">{{t('engineeringExit')}}: {{stageEvent(stage,index)?.payload.exitCode}}</p>
              <pre v-if="stageEvent(stage,index)?.payload.output" class="engineering-step-output">{{stageEvent(stage,index)?.payload.output}}</pre>
              <p v-if="stageEvent(stage,index)?.payload.truncated" class="notice">{{t('truncated')}}</p>
            </template>
          </article>
        </section>
        <section v-if="approvals.length" class="engineering-approvals"><h3>{{t('approvals')}}</h3>
          <article v-for="approval in approvals" :key="approval.id" class="engineering-approval" :data-approval="approval.id" :data-status="approval.status">
            <div class="section-title"><b>{{stateLabel(approval.status)}}</b><time>{{date(approval.createdAt)}}</time></div><pre>{{approval.description}}</pre>
            <div v-if="approval.status==='PENDING'" class="actions"><button class="primary" :disabled="disabled || !authorized" @click="decide(approval,true)">{{t('approve')}}</button><button :disabled="disabled" @click="decide(approval,false)">{{t('deny')}}</button></div>
          </article>
        </section>
        <button v-if="canCancel" class="engineering-cancel" :disabled="disabled" @click="cancel">{{t('engineeringCancel')}}</button>
        <section class="engineering-evidence"><div class="section-title"><h3>{{t('engineeringEvidence')}}</h3><button v-if="evidence" class="small" @click="copyEvidence">{{copied?t('engineeringCopied'):t('engineeringCopy')}}</button></div>
          <p class="muted">{{t('engineeringEvidenceNote')}}</p>
          <template v-if="evidence"><dl class="engineering-source"><dt>{{t('engineeringEvidenceDigest')}}</dt><dd><code class="engineering-evidence-hash">{{evidence.sha256}}</code></dd><dt>{{t('engineeringSourceDigest')}}</dt><dd><code>{{evidence.sourceSha256}}</code></dd></dl><time>{{date(evidence.createdAt)}}</time><pre class="engineering-report">{{evidenceText}}</pre></template>
          <p v-else class="muted empty">{{t('engineeringEvidenceEmpty')}}</p>
          <p v-if="selected.kind==='CI' || selected.kind==='DEPLOY'" class="muted">{{t('engineeringResultNote')}}</p>
        </section>
        <form v-if="canReview" class="engineering-review-form" @submit.prevent="review"><h3>{{t('engineeringReview')}}</h3><p class="muted">{{selected.kind==='PIPELINE'?t('engineeringReviewNote'):t('engineeringActionReviewNote')}}</p>
          <label>{{t('engineeringReviewDecision')}}<select v-model="reviewDecision" :aria-label="t('engineeringReviewDecision')" :disabled="disabled"><option value="ACCEPTED">{{t('engineeringAccepted')}}</option><option value="REJECTED">{{t('engineeringRejected')}}</option></select></label>
          <label>{{t('engineeringReviewNotes')}}<textarea v-model="reviewNotes" maxlength="4096" rows="2" :disabled="disabled" required></textarea></label>
          <label class="engineering-check"><input v-model="reviewConfirmed" type="checkbox" :disabled="disabled">{{t('engineeringReviewConfirm')}}</label>
          <button class="primary" :disabled="disabled || !authorized || !reviewConfirmed || !reviewNotes.trim()">{{reviewDecision==='ACCEPTED'?t('engineeringAcceptReview'):t('engineeringRejectReview')}}</button>
        </form>
        <section v-if="reviews.length" class="engineering-reviews"><h3>{{t('engineeringReviewHistory')}}</h3><article v-for="item in reviews" :key="item.id" class="engineering-history-record"><b>#{{item.revision}} · {{stateLabel(item.decision)}}</b><time>{{date(item.createdAt)}}</time><p>{{item.notes}}</p><code>{{item.evidenceSha256}}</code></article></section>
        <form v-if="selected.runState==='PAUSED' && !reconciliations.length" class="engineering-recovery" @submit.prevent="reconcile"><h3>{{t('engineeringReconcile')}}</h3><p class="muted">{{t('engineeringRecoveryNote')}}</p>
          <label class="engineering-check"><input v-model="confirmedStopped" type="checkbox" :disabled="disabled">{{t('engineeringStopped')}}</label><label class="engineering-check"><input v-model="confirmedTarget" type="checkbox" :disabled="disabled">{{t('engineeringWorkspaceReviewed')}}</label>
          <label>{{t('engineeringRecoveryNotes')}}<textarea v-model="recoveryNotes" rows="2" maxlength="4096" :disabled="disabled" required></textarea></label><button :disabled="disabled || !confirmedStopped || !confirmedTarget || !recoveryNotes.trim()">{{t('engineeringReconcile')}}</button>
        </form>
        <section v-if="reconciliations.length" class="engineering-reconciliations"><h3>{{t('engineeringReconcile')}}</h3><article v-for="item in reconciliations" :key="item.id" class="engineering-history-record"><time>{{date(item.createdAt)}}</time><p>{{item.notes}}</p><code>{{short(item.id)}}</code></article></section>
        <details class="engineering-events"><summary>{{t('engineeringEvents')}} · {{events.length}}</summary><article v-for="event in events" :key="event.eventId" class="event"><div><b>#{{event.sequence}} · {{event.type}}</b><time>{{date(event.timestamp)}}</time></div><pre>{{eventText(event)}}</pre></article><div class="pager"><button :disabled="disabled || eventAfter===0" @click="pageEvents(0)">{{t('earlier')}}</button><button :disabled="disabled || eventNext>=lastSequence" @click="pageEvents(eventNext)">{{t('later')}}</button></div></details>
      </article>
    </div>
    <section class="engineering-milestones"><div class="section-title"><h3>{{t('engineeringMilestones')}}</h3><button :disabled="disabled" @click="showMilestoneForm=!showMilestoneForm">{{t('engineeringNewMilestone')}}</button></div>
      <form v-if="showMilestoneForm" class="engineering-form engineering-milestone-form" @submit.prevent="createMilestone"><label>{{t('engineeringMilestoneName')}}<input v-model="milestoneName" maxlength="256" :disabled="disabled" required></label><label>{{t('engineeringCriteria')}}<textarea v-model="milestoneDescription" maxlength="4096" rows="2" :disabled="disabled"></textarea></label><div class="actions"><button class="primary" :disabled="disabled || !milestoneName.trim()">{{t('engineeringCreateMilestone')}}</button><button type="button" :disabled="busy" @click="showMilestoneForm=false">{{t('close')}}</button></div></form>
      <p v-if="!milestones.length" class="muted empty">{{t('engineeringMilestoneEmpty')}}</p>
      <div class="engineering-milestone-list"><article v-for="milestone in milestones" :key="milestone.id" class="engineering-milestone" :data-milestone="milestone.id" :data-state="milestone.state"><div class="section-title"><b>{{milestone.name}}</b><span :class="['pill',milestone.state.toLowerCase()]">{{stateLabel(milestone.state)}}</span></div><p>{{milestone.description}}</p><code v-if="milestone.acceptedExecutionId">{{t('engineeringSourceRun')}} · {{short(milestone.acceptedExecutionId)}}</code><div class="actions"><button class="small" :disabled="disabled" @click="openAcceptance(milestone)">{{t('engineeringAcceptMilestone')}}</button><button class="small" :disabled="disabled" @click="inspectMilestone(milestone)">{{t('engineeringMilestoneHistory')}}</button></div></article></div>
      <div class="pager"><button :disabled="disabled || milestoneOffset===0" @click="pageMilestones(Math.max(0,milestoneOffset-PAGE))">{{t('prev')}}</button><button :disabled="disabled || milestones.length<PAGE" @click="pageMilestones(milestoneOffset+PAGE)">{{t('next')}}</button></div>
      <form v-if="accepting" class="engineering-form engineering-acceptance-form" @submit.prevent="acceptMilestone"><h3>{{t('engineeringAcceptMilestone')}} · {{accepting.name}}</h3><p>{{accepting.description}}</p><p class="muted">{{t('engineeringMilestoneNote')}}</p>
        <label>{{t('engineeringSourceRun')}}<select v-model="acceptedSource" :aria-label="t('engineeringSourceRun')" :disabled="disabled" required><option value="">{{t('engineeringChooseSource')}}</option><option v-for="source in sources" :key="source.id" :value="source.id">{{source.name}} · {{short(source.snapshot.sourceHead)}} · {{short(source.id)}}</option></select></label>
        <label>{{t('engineeringReviewNotes')}}<textarea v-model="acceptanceNotes" rows="2" maxlength="4096" :disabled="disabled" required></textarea></label><label class="engineering-check"><input v-model="acceptanceConfirmed" type="checkbox" :disabled="disabled">{{t('engineeringMilestoneConfirm')}}</label>
        <div class="actions"><button class="primary" :disabled="disabled || !authorized || !acceptedSource || !acceptanceConfirmed || !acceptanceNotes.trim()">{{t('engineeringAcceptMilestone')}}</button><button type="button" :disabled="busy" @click="accepting=undefined">{{t('close')}}</button></div>
      </form>
      <section v-if="historyMilestone" class="engineering-acceptance-history"><div class="section-title"><h3>{{t('engineeringMilestoneHistory')}} · {{historyMilestone.name}}</h3><button class="small" @click="historyMilestone=undefined">{{t('close')}}</button></div><p v-if="!acceptanceHistory.length" class="muted">{{t('engineeringNoAcceptance')}}</p><article v-for="item in acceptanceHistory" :key="item.id" class="engineering-history-record"><b>#{{item.revision}} · {{short(item.executionId)}}</b><time>{{date(item.createdAt)}}</time><p>{{item.notes}}</p><code>{{item.evidenceSha256}}</code></article></section>
    </section>
  </section>
</template>
