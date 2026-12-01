<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ApiError, get, post } from './api'
import type { Project, RemoteBinding, RemoteWorker, WorkerEnrollment, WorkerGateway, WorkerLease } from './api'
import type { MessageKey } from './preferences'

const props = defineProps<{ project?: Project; authorized: boolean; parentBusy: boolean; t: (key: MessageKey) => string }>()
const emit = defineEmits<{ close: []; changed: []; openRun: [runId: string]; createSession: [] }>()
const PAGE = 20
const workers = ref<RemoteWorker[]>([]), worker = ref<RemoteWorker>(), gateway = ref<WorkerGateway>()
const binding = ref<RemoteBinding | null>(null), leases = ref<WorkerLease[]>([])
const offset = ref(0), leaseOffset = ref(0), name = ref(''), workspaceId = ref(''), runtimeId = ref('stub')
const loading = ref(false), busy = ref(false), error = ref(''), success = ref(''), showEnrollment = ref(false)
const enrollment = ref<WorkerEnrollment>(), copied = ref(false), now = ref(Date.now())
const reviewLease = ref<string>(), confirmedStopped = ref(false)
let epoch = 0, detailEpoch = 0, listEpoch = 0, leaseEpoch = 0, disposed = false, polling = false
let abort = new AbortController()
const disabled = computed(() => busy.value || props.parentBusy)
const selectedWorkspace = computed(() => worker.value?.workspaces.find(value => value.id === workspaceId.value))
const choices = computed(() => selectedWorkspace.value?.runtimes ?? [])
const enrollmentExpired = computed(() => !!enrollment.value && Date.parse(enrollment.value.expiresAt) <= now.value)
const bindable = computed(() => !!props.project && props.authorized && !!worker.value && !worker.value.revokedAt
  && !!selectedWorkspace.value && choices.value.includes(runtimeId.value))
const boundHere = computed(() => !!binding.value && binding.value.workerId === worker.value?.id)
const bindingMatchesSelection = computed(() => boundHere.value && binding.value?.workspaceId === workspaceId.value && binding.value?.runtimeId === runtimeId.value)
function current(version: number) { return !disposed && version === epoch }
function message(e: unknown) { return e instanceof Error ? e.message : String(e) }
function date(value?: string | null) { return value ? new Date(value).toLocaleString() : '—' }
function short(value: string) { return value.slice(0, 8) }
function online(value: RemoteWorker) {
  const seen = value.lastSeenAt ? Date.parse(value.lastSeenAt) : NaN
  return !value.revokedAt && Number.isFinite(seen) && seen <= now.value + 1000
    && now.value - seen <= (gateway.value?.leaseSeconds ?? 0) * 1000
}
function workerLabel(value: RemoteWorker) { return props.t(value.revokedAt ? 'remoteRevoked' : online(value) ? 'remoteOnline' : 'remoteOffline') }
function stateLabel(value: WorkerLease['state']) {
  const keys: Record<WorkerLease['state'], MessageKey> = {
    OFFERED:'remoteLeaseOffered', ACTIVE:'remoteLeaseActive', CANCELING:'workflowCanceling', FINISHED:'remoteLeaseCompleted',
    UNCERTAIN:'remoteLeaseUncertain', RECONCILED:'remoteReconciled'
  }
  return props.t(keys[value])
}
function resetChoice() {
  const saved = binding.value?.workerId === worker.value?.id ? binding.value : undefined
  workspaceId.value = saved?.workspaceId ?? worker.value?.workspaces[0]?.id ?? ''
  runtimeId.value = saved?.runtimeId ?? selectedWorkspace.value?.runtimes[0] ?? 'stub'
}
function workspaceChanged() { runtimeId.value = selectedWorkspace.value?.runtimes[0] ?? 'stub' }
async function loadWorkers(page = offset.value) {
  const version = epoch, request = ++listEpoch
  const result = await get<RemoteWorker[]>('/workers?limit=' + PAGE + '&offset=' + page, abort.signal)
  if (current(version) && request === listEpoch) { workers.value = result; offset.value = page }
}
async function loadLeases(page = leaseOffset.value) {
  const id = worker.value?.id, version = epoch, request = ++leaseEpoch
  if (!id) { leases.value = []; return }
  const result = await get<WorkerLease[]>('/worker-leases?workerId=' + encodeURIComponent(id) + '&limit=' + PAGE + '&offset=' + page, abort.signal)
  if (current(version) && request === leaseEpoch && worker.value?.id === id) { leases.value = result; leaseOffset.value = page }
}
async function selectWorker(id: string) {
  const version = epoch, request = ++detailEpoch
  worker.value = undefined; leases.value = []; leaseOffset.value = 0; reviewLease.value = undefined; confirmedStopped.value = false
  error.value = ''; success.value = ''
  try {
    const result = await get<RemoteWorker>('/workers/' + encodeURIComponent(id), abort.signal)
    if (!current(version) || request !== detailEpoch) return
    worker.value = result; resetChoice(); await loadLeases(0)
  } catch (e) { if (current(version) && request === detailEpoch) error.value = message(e) }
}
async function refresh() {
  if (loading.value || disabled.value) return
  const version = epoch, projectId = props.project?.id, selected = worker.value?.id, detail = detailEpoch
  loading.value = true; error.value = ''
  try {
    const [info, saved, currentWorker] = await Promise.all([
      get<WorkerGateway>('/workers/gateway', abort.signal),
      projectId ? get<RemoteBinding | null>('/projects/' + projectId + '/remote-binding', abort.signal) : null,
      selected ? get<RemoteWorker>('/workers/' + selected, abort.signal) : undefined,
      loadWorkers()
    ])
    if (!current(version)) return
    gateway.value = info; binding.value = saved
    if (currentWorker && detail === detailEpoch) worker.value = currentWorker
    if (!worker.value && saved) await selectWorker(saved.workerId)
    else if (worker.value) await loadLeases()
  } catch (e) { if (current(version)) error.value = message(e) }
  finally { if (current(version)) loading.value = false }
}
async function createEnrollment() {
  if (disabled.value || !name.value.trim() || !gateway.value?.listening) return
  const version = epoch
  busy.value = true; error.value = ''; success.value = ''; enrollment.value = undefined; copied.value = false
  try {
    const value = await post<WorkerEnrollment>('/workers/enrollments', {name:name.value.trim(), ttlSeconds:600})
    if (!current(version)) return
    if (typeof value.token !== 'string' || !value.token || !Number.isFinite(Date.parse(value.expiresAt))) throw new Error(props.t('remoteRegisterUnconfirmed'))
    enrollment.value = value; showEnrollment.value = false; name.value = ''
  } catch (e) {
    if (current(version)) error.value = e instanceof ApiError && e.status >= 400 && e.status < 500
      ? message(e) : props.t('remoteRegisterUnconfirmed')
  } finally { if (current(version)) busy.value = false }
}
async function copyToken() {
  const value = enrollment.value
  if (!value || enrollmentExpired.value) return
  try { await navigator.clipboard.writeText(value.token); if (enrollment.value === value && !disposed) copied.value = true }
  catch (e) { if (!disposed) error.value = message(e) }
}
async function revokeWorker() {
  const target = worker.value, version = epoch, detail = detailEpoch
  if (!target || target.revokedAt || disabled.value || !window.confirm(props.t('remoteRevokeConfirm'))) return
  busy.value = true; error.value = ''; success.value = ''
  try {
    const value = await post<RemoteWorker>('/workers/' + target.id + '/revoke')
    if (!current(version)) return
    if (detail === detailEpoch && worker.value?.id === target.id) worker.value = value
    await Promise.all([loadWorkers(), loadLeases()]); emit('changed')
  } catch (e) { if (current(version)) error.value = message(e) }
  finally { if (current(version)) busy.value = false }
}
async function saveBinding() {
  const projectId = props.project?.id, target = worker.value, version = epoch
  if (!projectId || !target || disabled.value || !bindable.value) return
  busy.value = true; error.value = ''; success.value = ''
  try {
    const value = await post<RemoteBinding>('/projects/' + projectId + '/remote-binding', {
      workerId:target.id, workspaceId:workspaceId.value, runtimeId:runtimeId.value
    })
    if (current(version) && props.project?.id === projectId) { binding.value = value; success.value = props.t('remoteBindingSaved'); emit('changed') }
  } catch (e) { if (current(version)) error.value = message(e) }
  finally { if (current(version)) busy.value = false }
}
async function reconcile(lease: WorkerLease) {
  const version = epoch
  if (disabled.value || !confirmedStopped.value || reviewLease.value !== lease.id || lease.state !== 'UNCERTAIN') return
  busy.value = true; error.value = ''; success.value = ''
  try {
    await post<WorkerLease>('/worker-leases/' + lease.id + '/reconcile', {confirmedStopped:true})
    if (!current(version)) return
    reviewLease.value = undefined; confirmedStopped.value = false; success.value = props.t('remoteReconcileDone')
    await loadLeases(); emit('changed')
  } catch (e) { if (current(version)) error.value = message(e) }
  finally { if (current(version)) busy.value = false }
}
async function pageWorkers(page: number) { try { await loadWorkers(page) } catch(e) { if (!disposed) error.value = message(e) } }
async function pageLeases(page: number) { try { await loadLeases(page) } catch(e) { if (!disposed) error.value = message(e) } }
async function poll() {
  if (disposed || polling || disabled.value || loading.value) return
  polling = true
  const version = epoch, id = worker.value?.id, detail = detailEpoch
  try {
    await loadWorkers()
    if (id) {
      const value = await get<RemoteWorker>('/workers/' + id, abort.signal)
      if (current(version) && detail === detailEpoch && worker.value?.id === id) { worker.value = value; await loadLeases() }
    }
  } catch (e) { if (current(version)) error.value = message(e) }
  finally { polling = false }
}
watch(() => props.project?.id, () => {
  ++epoch; ++detailEpoch; ++listEpoch; ++leaseEpoch; abort.abort(); abort = new AbortController()
  binding.value = null; worker.value = undefined; leases.value = []; offset.value = 0; leaseOffset.value = 0
  loading.value = false; busy.value = false; success.value = ''; reviewLease.value = undefined; confirmedStopped.value = false
  void refresh()
}, {immediate:true})
const clock = setInterval(() => {
  now.value = Date.now()
  // Remove the secret itself on expiry, not only its visible input.
  if (enrollmentExpired.value && enrollment.value?.token) enrollment.value = {...enrollment.value, token:''}
}, 1000)
const timer = setInterval(() => void poll(), 2000)
onUnmounted(() => { disposed = true; ++epoch; abort.abort(); clearInterval(clock); clearInterval(timer); enrollment.value = undefined })
</script>

<template>
  <section class="remote-panel" :aria-label="t('remoteWorkers')">
    <div class="section-title remote-heading">
      <div><h2>{{t('remoteWorkers')}}</h2><p class="muted">{{t('remoteWorkersNote')}}</p></div>
      <div class="actions"><button :disabled="disabled || loading" @click="refresh">{{t('remoteRefresh')}}</button><button :disabled="disabled" @click="emit('close')">{{t('remoteBack')}}</button></div>
    </div>
    <div v-if="error" class="workflow-error" role="alert"><span>{{error}}</span><button @click="error=''">{{t('close')}}</button></div>
    <p v-if="success" class="remote-success" role="status">{{success}}</p>
    <section v-if="gateway" class="remote-gateway">
      <div class="section-title"><h3>{{t('remoteGateway')}}</h3><span :class="['pill',gateway.listening?'success':'neutral']">{{gateway.listening?t('remoteGatewayListening'):t('remoteGatewayStopped')}}</span></div>
      <p class="muted">{{t('remoteProtocolScope')}}</p>
      <p v-if="!gateway.enabled || !gateway.listening" class="notice">{{t('remoteGatewayDisabled')}}</p>
      <div v-else class="remote-meta"><span>{{t('remoteListenerAddress')}}</span><code>{{gateway.address}}:{{gateway.port}} · {{gateway.tls?'TLS':'HTTP (loopback)'}}</code></div>
      <div v-if="gateway.certificateSha256" class="remote-meta"><span>{{t('remoteCertificate')}}</span><code>{{gateway.certificateSha256}}</code></div>
    </section>
    <div class="remote-toolbar"><button :disabled="disabled || !gateway?.listening" @click="showEnrollment=!showEnrollment">{{t('remoteRegister')}}</button></div>
    <form v-if="showEnrollment" class="remote-enrollment form-stack" @submit.prevent="createEnrollment">
      <label>{{t('remoteWorkerName')}}<input v-model="name" maxlength="120" autocomplete="off" required></label>
      <div class="actions"><button class="primary" :disabled="disabled || !name.trim()">{{t('remoteCreateToken')}}</button><button type="button" :disabled="disabled" @click="showEnrollment=false">{{t('cancel')}}</button></div>
    </form>
    <section v-if="enrollment" class="notice remote-token" role="status">
      <template v-if="!enrollmentExpired"><label>{{t('remoteToken')}}<input :value="enrollment.token" readonly autocomplete="off" spellcheck="false" aria-live="off"></label><p>{{t('remoteTokenSecure')}}</p><p class="muted">{{t('remoteTokenNote')}}</p><p>{{t('remoteTokenExpires')}}: <time>{{date(enrollment.expiresAt)}}</time></p></template>
      <p v-else>{{t('remoteTokenExpired')}}</p>
      <div class="actions"><button v-if="!enrollmentExpired" @click="copyToken">{{copied?t('remoteTokenCopied'):t('remoteCopyToken')}}</button><button @click="enrollment=undefined; copied=false">{{t('remoteForgetToken')}}</button></div>
    </section>
    <div class="remote-layout" :class="{'has-worker':!!worker}">
      <section class="remote-worker-list">
        <p v-if="!workers.length" class="muted empty">{{t('remoteNoWorkers')}}</p>
        <button v-for="item in workers" :key="item.id" class="remote-worker-item" :class="{active:worker?.id===item.id}" :disabled="disabled" :data-worker="item.id" @click="selectWorker(item.id)">
          <span :class="['dot',online(item)?'ok':'off']"></span><span class="nav-text"><b>{{item.name}}</b><small>{{workerLabel(item)}}</small><small>{{date(item.lastSeenAt)}}</small></span>
        </button>
        <div class="pager"><button :disabled="disabled || loading || offset===0" @click="pageWorkers(Math.max(0,offset-PAGE))">{{t('prev')}}</button><button :disabled="disabled || loading || workers.length<PAGE" @click="pageWorkers(offset+PAGE)">{{t('next')}}</button></div>
      </section>
      <div v-if="worker" class="remote-worker-detail" :data-worker="worker.id" :data-revoked="!!worker.revokedAt">
        <div class="section-title"><h3>{{worker.name}}</h3><span :class="['pill',worker.revokedAt?'failed':online(worker)?'success':'neutral']">{{workerLabel(worker)}}</span></div>
        <dl class="remote-facts"><dt>{{t('remoteWorkerId')}}</dt><dd><code>{{worker.id}}</code></dd><dt>{{t('remoteHeartbeat')}}</dt><dd>{{date(worker.lastSeenAt)}}</dd><dt>{{t('remoteBoot')}}</dt><dd><code>{{worker.bootId??'—'}}</code></dd></dl>
        <p v-if="worker.revokedAt" class="notice">{{t('remoteRevokedNote')}}</p>
        <div class="actions"><button v-if="!worker.revokedAt" :disabled="disabled" @click="revokeWorker">{{t('remoteRevoke')}}</button></div>
        <section class="remote-catalog"><h3>{{t('remoteCatalog')}}</h3><p v-if="!worker.workspaces.length" class="muted">{{t('remoteNoCatalog')}}</p>
          <article v-for="workspace in worker.workspaces" :key="workspace.id" class="remote-workspace"><b>{{workspace.id}}</b><code>{{workspace.path}}</code><span class="muted">{{workspace.runtimes.join(' · ')}}</span></article>
        </section>
        <section class="remote-binding" :data-project="project?.id">
          <div class="section-title"><h3>{{t('remoteBinding')}}</h3><span v-if="project" class="pill neutral">{{project.name}}</span></div>
          <p class="muted">{{t('remoteBindingNote')}}</p>
          <p v-if="!project" class="notice">{{t('remoteNoProject')}}</p>
          <template v-else>
            <dl v-if="binding" class="remote-facts"><dt>{{t('remoteWorkerId')}}</dt><dd><code>{{binding.workerId}}</code></dd><dt>{{t('remoteWorkspace')}}</dt><dd>{{binding.workspaceId}} · {{binding.runtimeId}}</dd><dt>{{t('remoteBindingRevision')}}</dt><dd>{{binding.revision}}</dd></dl>
            <p v-else class="muted">{{t('remoteBindingNone')}}</p>
            <p v-if="!authorized" class="notice">{{t('remoteBindingGrant')}}</p>
            <form class="form-stack" @submit.prevent="saveBinding">
              <div class="form-grid"><label>{{t('remoteWorkspace')}}<select v-model="workspaceId" :aria-label="t('remoteWorkspace')" :disabled="disabled || !!worker.revokedAt" @change="workspaceChanged"><option value="" disabled>{{t('remoteChooseWorkspace')}}</option><option v-for="workspace in worker.workspaces" :key="workspace.id" :value="workspace.id">{{workspace.id}}</option></select></label><label>{{t('remoteRuntime')}}<select v-model="runtimeId" :aria-label="t('remoteRuntime')" :disabled="disabled || !!worker.revokedAt"><option v-for="runtime in choices" :key="runtime" :value="runtime">{{runtime}}</option></select></label></div>
              <code v-if="selectedWorkspace">{{selectedWorkspace.path}}</code><p class="muted">{{t('remoteBindingReview')}}</p>
              <div class="actions"><button class="primary" :disabled="disabled || !bindable">{{t('remoteBind')}}</button><button v-if="boundHere" type="button" :disabled="disabled || !bindable || !bindingMatchesSelection || !online(worker)" @click="emit('createSession')">{{t('remoteStartSession')}}</button></div>
            </form>
          </template>
        </section>
        <section class="remote-leases">
          <div class="section-title"><h3>{{t('remoteWorkerLeases')}}</h3><span class="muted">{{leases.length}}</span></div>
          <p v-if="!leases.length" class="muted empty">{{t('noItems')}}</p>
          <article v-for="lease in leases" :key="lease.id" class="remote-lease" :data-lease="lease.id" :data-state="lease.state">
            <div class="section-title"><b>{{t('remoteLease')}} · {{short(lease.id)}}</b><span :class="['pill',lease.state.toLowerCase()]">{{stateLabel(lease.state)}}</span></div>
            <p class="task-prompt">{{lease.prompt}}</p><p><span v-if="lease.projectId===project?.id" class="pill neutral">{{t('remoteThisProject')}}</span> {{lease.workspaceId}} · {{lease.runtimeId}}</p>
            <dl class="remote-facts"><dt>{{t('remoteLeaseRun')}}</dt><dd><code>{{lease.runId}}</code></dd><dt>{{t('remoteLeaseProject')}}</dt><dd><code>{{lease.projectId}}</code></dd><dt>{{t('remoteLeaseGeneration')}}</dt><dd>{{lease.generation}}</dd><dt>{{t('remoteLeaseExpires')}}</dt><dd>{{date(lease.expiresAt)}}</dd><dt>{{t('remoteLeaseSequence')}}</dt><dd>{{lease.lastSequence}}</dd></dl>
            <p v-if="lease.problem" class="notice">{{lease.problem}}</p>
            <p v-if="lease.state==='UNCERTAIN'" class="remote-warning">{{t('remoteCleanupUnconfirmed')}}</p><p v-else-if="lease.state==='FINISHED' || lease.state==='RECONCILED'" class="remote-success">{{t('remoteCleanupConfirmed')}}</p>
            <div class="actions"><button :disabled="disabled" @click="emit('openRun',lease.runId)">{{t('remoteOpenRun')}}</button><button v-if="lease.state==='UNCERTAIN'" :disabled="disabled" @click="reviewLease=lease.id; confirmedStopped=false">{{t('remoteReconcile')}}</button></div>
            <form v-if="reviewLease===lease.id && lease.state==='UNCERTAIN'" class="remote-review form-stack" @submit.prevent="reconcile(lease)"><p class="muted">{{t('remoteReconcileNote')}}</p><p class="muted">{{t('remoteLocalRecovery')}}</p><label class="checkbox-label"><input v-model="confirmedStopped" type="checkbox" :disabled="disabled">{{t('remoteStopReview')}}</label><div class="actions"><button :disabled="disabled || !confirmedStopped">{{t('remoteReconcile')}}</button><button type="button" :disabled="disabled" @click="reviewLease=undefined; confirmedStopped=false">{{t('cancel')}}</button></div></form>
          </article>
          <div class="pager"><button :disabled="disabled || leaseOffset===0" @click="pageLeases(Math.max(0,leaseOffset-PAGE))">{{t('prev')}}</button><button :disabled="disabled || leases.length<PAGE" @click="pageLeases(leaseOffset+PAGE)">{{t('next')}}</button></div>
        </section>
      </div>
      <p v-else-if="workers.length" class="muted empty">{{t('remoteSelectWorker')}}</p>
    </div>
  </section>
</template>
