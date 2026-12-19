<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, get, post, type Project } from './api'
import type { AccessAudit, AccessCode, AccessDevice, AccessGateway, AccessInvitation, AccessRole } from './remoteAccess'
import { formatDate as date, type MessageKey } from './preferences'

const props = defineProps<{project?:Project;parentBusy:boolean;t:(key:MessageKey)=>string}>()
const emit = defineEmits<{close:[]}>()
const PAGE = 20
const gateway = ref<AccessGateway>(), devices = ref<AccessDevice[]>([]), invitations = ref<AccessInvitation[]>([]), activity = ref<AccessAudit[]>([])
const projects = ref<Project[]>([]), projectOffset = ref(0), deviceOffset = ref(0), inviteOffset = ref(0), auditOffset = ref(0)
const selectedProjects = ref<string[]>(props.project ? [props.project.id] : [])
const name = ref(''), role = ref<AccessRole>('VIEWER'), inviteMinutes = ref(10), sessionHours = ref(24), showForm = ref(false)
const allowTaskCreation = ref(false)
watch(role,()=>{allowTaskCreation.value=false})
const code = ref<AccessCode>(), copied = ref(false), loading = ref(false), busy = ref(false), error = ref(''), success = ref<MessageKey>()
const now = ref(Date.now()), disabled = computed(() => busy.value || props.parentBusy)
const expiredCode = computed(() => !!code.value && Date.parse(code.value.expiresAt) <= now.value)
const remoteUrl = computed(() => {
  if (!gateway.value?.origin || !gateway.value.listening) return undefined
  try { const url = new URL(gateway.value.origin); return url.protocol === 'https:' && !url.username && !url.password && !url.search && !url.hash && url.pathname === '/' ? url.origin : undefined }
  catch { return undefined }
})
let disposed = false, polling = false, epoch = 0, projectRequest = 0
const listRequests = {devices:0,invitations:0,audit:0}
const abort = new AbortController()
let timer:ReturnType<typeof setInterval> | undefined, clock:ReturnType<typeof setInterval> | undefined
function message(e:unknown) { return e instanceof Error ? e.message : String(e) }
function roleLabel(value:AccessRole) { return props.t(value === 'OPERATOR' ? 'accessOperator' : 'accessViewer') }
function active(value:AccessDevice | AccessInvitation) { return !value.revokedAt && Date.parse(value.expiresAt) > now.value }
function status(value:AccessDevice | AccessInvitation) {
  return props.t(value.revokedAt ? 'accessRevoked' : 'consumedAt' in value && value.consumedAt ? 'accessPaired' : Date.parse(value.expiresAt) <= now.value ? 'accessExpired' : 'consumedAt' in value ? 'accessAvailable' : 'connected')
}
function action(value:string) {
  const keys:Record<string,MessageKey> = {INVITATION_CREATED:'accessGrantSaved',INVITATION_REVOKED:'accessRevokeInvite',PAIRED:'accessPaired',DEVICE_REVOKED:'accessRevoke',LOGOUT:'accessSignOut',APPROVAL_ALLOW:'approve',APPROVAL_DENY:'deny',RUN_CANCEL:'cancelRun',RUN_START:'clientStartAudit',RUN_FOLLOW_UP:'clientFollowupAudit',ACCESS_DENIED:'accessAuditDenied'}
  return keys[value] ? props.t(keys[value]) : value
}
function outcome(value:string) {
  const keys:Record<string,MessageKey> = {REQUESTED:'accessAuditRequested',SUCCEEDED:'accessAuditSucceeded',DENIED:'accessAuditDenied',UNCONFIRMED:'submissionUnconfirmed'}
  return keys[value] ? props.t(keys[value]) : value
}
async function loadProjects(offset=projectOffset.value) {
  const request = ++projectRequest
  const values = await get<Project[]>('/projects?limit=' + PAGE + '&offset=' + offset,abort.signal)
  if (!disposed && request === projectRequest) { projects.value = values; projectOffset.value = offset }
}
async function loadList(kind:'devices'|'invitations'|'audit',offset:number) {
  const version = epoch, request = ++listRequests[kind]
  const values = await get<AccessDevice[] | AccessInvitation[] | AccessAudit[]>('/access/' + kind + '?limit=' + PAGE + '&offset=' + offset,abort.signal)
  if (disposed || version !== epoch || request !== listRequests[kind]) return
  if (kind === 'devices') { devices.value = values as AccessDevice[]; deviceOffset.value = offset }
  if (kind === 'invitations') {
    invitations.value = values as AccessInvitation[]; inviteOffset.value = offset
    const issued = code.value && invitations.value.find(value => value.id === code.value!.id)
    if (issued?.consumedAt || issued?.revokedAt) { code.value = undefined; copied.value = false }
  }
  if (kind === 'audit') { activity.value = values as AccessAudit[]; auditOffset.value = offset }
}
async function refresh() {
  if (loading.value || disabled.value) return
  loading.value = true; error.value = ''
  try {
    const [value] = await Promise.all([get<AccessGateway>('/access/gateway',abort.signal),loadProjects(),loadList('devices',deviceOffset.value),loadList('invitations',inviteOffset.value),loadList('audit',auditOffset.value)])
    if (!disposed) gateway.value = value
  } catch(e) { if (!disposed) error.value = message(e) }
  finally { if (!disposed) loading.value = false }
}
async function createCode() {
  if (disabled.value || !name.value.trim() || !gateway.value?.listening) return
  if (!selectedProjects.value.length) { error.value = props.t('accessProjectRequired'); return }
  busy.value = true; error.value = ''; success.value = undefined; code.value = undefined; copied.value = false
  try {
    const value = await post<AccessCode>('/access/invitations',{name:name.value.trim(),role:role.value,allowTaskCreation:role.value==='OPERATOR'&&allowTaskCreation.value,projectIds:[...selectedProjects.value],ttlSeconds:inviteMinutes.value*60,sessionSeconds:sessionHours.value*3600})
    if (disposed) return
    if (typeof value.token !== 'string' || value.token.length < 32 || !Number.isFinite(Date.parse(value.expiresAt))) throw new Error(props.t('accessCodeUnconfirmed'))
    code.value = value; showForm.value = false; name.value = ''; allowTaskCreation.value=false; success.value = 'accessGrantSaved'
    await Promise.all([loadList('invitations',0),loadList('audit',0)])
  } catch(e) { if (!disposed) error.value = e instanceof ApiError && e.status >= 400 && e.status < 500 ? e.message : props.t('accessCodeUnconfirmed') }
  finally { if (!disposed) busy.value = false }
}
async function revoke(kind:'devices'|'invitations',id:string) {
  if (disabled.value || (kind === 'devices' && !window.confirm(props.t('accessRevokeConfirm')))) return
  busy.value = true; error.value = ''; success.value = undefined
  try {
    await post('/access/' + kind + '/' + id + '/revoke',{})
    if (disposed) return
    if (code.value?.id === id) { code.value = undefined; copied.value = false }
    success.value = 'accessRevokedDone'
    await Promise.all([loadList('devices',deviceOffset.value),loadList('invitations',inviteOffset.value),loadList('audit',0)])
  } catch(e) { if (!disposed) error.value = e instanceof ApiError ? e.message : props.t('accessMutationUnconfirmed') }
  finally { if (!disposed) busy.value = false }
}
async function copy() {
  const value = code.value
  if (!value?.token || expiredCode.value) return
  try { await navigator.clipboard.writeText(value.token); if (!disposed && code.value === value) copied.value = true }
  catch(e) { if (!disposed) error.value = message(e) }
}
async function page(kind:'devices'|'invitations'|'audit'|'projects',offset:number) {
  if (disabled.value || loading.value) return
  loading.value = true; ++epoch
  try { if (kind === 'projects') await loadProjects(offset); else await loadList(kind,offset) }
  catch(e) { if (!disposed) error.value = message(e) }
  finally { if (!disposed) loading.value = false }
}
async function poll() {
  if (disposed || polling || loading.value || disabled.value || document.hidden) return
  polling = true
  try { await Promise.all([loadList('devices',deviceOffset.value),loadList('invitations',inviteOffset.value),loadList('audit',auditOffset.value)]) }
  catch(e) { if (!disposed) error.value = message(e) }
  finally { polling = false }
}
function hideCode() { code.value = undefined; copied.value = false }
onMounted(() => {
  void refresh(); timer = setInterval(() => void poll(),4000)
  clock = setInterval(() => { now.value = Date.now(); if (expiredCode.value && code.value?.token) code.value = {...code.value,token:''} },1000)
  window.addEventListener('pagehide',hideCode)
})
onUnmounted(() => { disposed = true; ++epoch; abort.abort(); hideCode(); name.value = ''; if (timer) clearInterval(timer); if (clock) clearInterval(clock); window.removeEventListener('pagehide',hideCode) })
</script>

<template>
  <section class="access-panel access-card" :aria-label="t('accessTitle')">
    <div class="section-title access-heading"><div><h2>{{t('accessTitle')}}</h2><p class="muted">{{t('accessLocalNote')}}</p></div><div class="actions"><button :disabled="disabled || loading" @click="refresh">{{t('accessRefresh')}}</button><button :disabled="disabled" @click="emit('close')">{{t('accessBack')}}</button></div></div>
    <div v-if="error" class="workflow-error" role="alert"><span>{{error}}</span><button @click="error=''">{{t('close')}}</button></div>
    <p v-if="success" class="remote-success" role="status">{{t(success)}}</p>
    <section class="access-listener"><div class="section-title"><h3>{{t('accessGateway')}}</h3><span :class="['pill',gateway?.listening?'success':'neutral']">{{gateway?.listening?t('remoteGatewayListening'):t('remoteGatewayStopped')}}</span></div>
      <p v-if="!gateway?.listening" class="notice">{{t('accessDisabled')}}</p>
      <template v-else><label>{{t('accessOrigin')}}<code>{{gateway.origin}}</code></label><a v-if="remoteUrl" :href="remoteUrl" target="_blank" rel="noopener noreferrer">{{t('accessOpen')}} ↗</a></template>
    </section>
    <div class="actions"><button class="primary" :disabled="disabled || !gateway?.listening" @click="showForm=!showForm; code=undefined; copied=false; allowTaskCreation=false">{{t('accessNew')}}</button></div>
    <form v-if="showForm" class="form-stack access-invite-form" @submit.prevent="createCode">
      <div class="form-grid"><label>{{t('accessName')}}<input v-model="name" maxlength="120" autocomplete="off" required></label><label>{{t('accessRole')}}<select v-model="role" :aria-label="t('accessRole')"><option value="VIEWER">{{t('accessViewer')}}</option><option value="OPERATOR">{{t('accessOperator')}}</option></select></label></div>
      <p class="muted">{{role==='VIEWER'?t('accessViewerNote'):t('accessOperatorNote')}}</p>
      <div v-if="role==='OPERATOR'"><label class="checkbox-label"><input v-model="allowTaskCreation" type="checkbox" :disabled="disabled">{{t('clientAllowTasks')}}</label><p class="muted">{{t('clientAllowTasksNote')}}</p></div>
      <fieldset class="access-project-choices"><legend>{{t('accessProjects')}}</legend><p v-if="!projects.length" class="muted">{{t('noItems')}}</p>
        <label v-for="item in projects" :key="item.id" class="checkbox-label"><input v-model="selectedProjects" type="checkbox" :value="item.id" :disabled="!selectedProjects.includes(item.id) && selectedProjects.length>=100"><span>{{item.name}}</span></label>
        <div class="pager"><button type="button" :disabled="loading || projectOffset===0" @click="page('projects',Math.max(0,projectOffset-PAGE))">{{t('prev')}}</button><span class="muted">{{selectedProjects.length}} {{t('accessScopeCount')}}</span><button type="button" :disabled="loading || projects.length<PAGE" @click="page('projects',projectOffset+PAGE)">{{t('next')}}</button></div>
      </fieldset>
      <div class="form-grid"><label>{{t('accessInviteMinutes')}}<input v-model.number="inviteMinutes" type="number" min="1" max="60" step="1" required></label><label>{{t('accessSessionHours')}}<input v-model.number="sessionHours" type="number" min="1" max="168" step="1" required></label></div>
      <div class="actions"><button class="primary" :disabled="disabled || !name.trim() || !selectedProjects.length">{{t('accessCreate')}}</button><button type="button" :disabled="disabled" @click="showForm=false;name=''">{{t('cancel')}}</button></div>
    </form>
    <section v-if="code" class="notice access-code" role="status">
      <span v-if="code.allowTaskCreation" class="pill">{{t('clientCanStartTasks')}}</span>
      <template v-if="!expiredCode"><label>{{t('accessCode')}}<input :value="code.token" type="password" readonly autocomplete="off" spellcheck="false"></label><p>{{t('accessCodeHint')}}</p><p>{{code.name}} · {{roleLabel(code.role)}} · {{code.projectIds.length}} {{t('accessScopeCount')}}</p><p>{{t('accessInviteExpires')}}: <time>{{date(code.expiresAt)}}</time></p></template><p v-else>{{t('accessCodeExpired')}}</p>
      <div class="actions"><button v-if="!expiredCode" @click="copy">{{copied?t('accessCopied'):t('accessCopy')}}</button><button @click="code=undefined;copied=false">{{t('accessHide')}}</button></div>
    </section>
    <div class="access-management-grid">
      <section class="access-devices"><h3>{{t('accessDevices')}}</h3><p v-if="!devices.length" class="muted empty">{{t('accessNoDevices')}}</p>
        <article v-for="item in devices" :key="item.id" class="access-record" :data-device="item.id" :data-revoked="!!item.revokedAt"><div class="section-title"><b>{{item.name}}</b><span :class="['pill',active(item)?'success':'neutral']">{{status(item)}}</span></div><p>{{roleLabel(item.role)}} · {{item.projectIds.length}} {{t('accessScopeCount')}}</p><span v-if="item.allowTaskCreation" class="pill">{{t('clientCanStartTasks')}}</span><p class="muted">{{t('accessExpires')}}: {{date(item.expiresAt)}}</p><p class="muted">{{t('accessLastSeen')}}: {{date(item.lastSeenAt)}}</p><button v-if="active(item)" class="small" :disabled="disabled" @click="revoke('devices',item.id)">{{t('accessRevoke')}}</button></article>
        <div class="pager"><button :disabled="disabled || loading || deviceOffset===0" @click="page('devices',Math.max(0,deviceOffset-PAGE))">{{t('prev')}}</button><button :disabled="disabled || loading || devices.length<PAGE" @click="page('devices',deviceOffset+PAGE)">{{t('next')}}</button></div>
      </section>
      <section class="access-invitations"><h3>{{t('accessInvitations')}}</h3><p v-if="!invitations.length" class="muted empty">{{t('noItems')}}</p>
        <article v-for="item in invitations" :key="item.id" class="access-record" :data-invitation="item.id"><div class="section-title"><b>{{item.name}}</b><span class="pill">{{status(item)}}</span></div><p>{{roleLabel(item.role)}} · {{item.projectIds.length}} {{t('accessScopeCount')}}</p><span v-if="item.allowTaskCreation" class="pill">{{t('clientCanStartTasks')}}</span><p class="muted">{{t('accessInviteExpires')}}: {{date(item.expiresAt)}}</p><button v-if="active(item) && !item.consumedAt" class="small" :disabled="disabled" @click="revoke('invitations',item.id)">{{t('accessRevokeInvite')}}</button></article>
        <div class="pager"><button :disabled="disabled || loading || inviteOffset===0" @click="page('invitations',Math.max(0,inviteOffset-PAGE))">{{t('prev')}}</button><button :disabled="disabled || loading || invitations.length<PAGE" @click="page('invitations',inviteOffset+PAGE)">{{t('next')}}</button></div>
      </section>
    </div>
    <section class="access-audit"><h3>{{t('accessAudit')}}</h3><p v-if="!activity.length" class="muted empty">{{t('noItems')}}</p><ol><li v-for="item in activity" :key="item.sequence"><time>{{date(item.createdAt)}}</time><b>{{action(item.action)}}</b><span>{{outcome(item.outcome)}}</span><small v-if="item.deviceId" class="muted">{{devices.find(value=>value.id===item.deviceId)?.name ?? item.deviceId.slice(0,8)}}</small></li></ol>
      <div class="pager"><button :disabled="disabled || loading || auditOffset===0" @click="page('audit',Math.max(0,auditOffset-PAGE))">{{t('prev')}}</button><button :disabled="disabled || loading || activity.length<PAGE" @click="page('audit',auditOffset+PAGE)">{{t('next')}}</button></div>
    </section>
  </section>
</template>
