<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, get, post } from './api'
import type { Project, RemoteWorker } from './api'
import type { WorkbenchSnapshot } from './workbench'
import type { AccessCode, AccessGateway } from './remoteAccess'
import { formatDate as date, usePreferences, type MessageKey } from './preferences'
import { initialTeamPolicy, TEAM_RUNTIME_IDS } from './teamServices'
import type { Team, TeamAuditEntry, TeamChange, TeamMember, TeamPolicy, TeamProjectAssignment, TeamRole, TeamStatus, TeamUsageReport, TeamWorkerAssignment } from './teamServices'
import './teamServices.css'

const props = defineProps<{project?:Project;parentBusy:boolean;t:(key:MessageKey)=>string}>()
const emit = defineEmits<{close:[]}>()
const { effective } = usePreferences()
const workbenchProfiles = ref<WorkbenchSnapshot['profiles']>([])
const runtimeChoices = computed(()=>[...new Set([...TEAM_RUNTIME_IDS,...workbenchProfiles.value.filter(p=>p.selectable).map(p=>p.runtimeId),...allowedRuntimes.value])])
const PAGE = 20, DIRECTORY_PAGE = 100
const teams = ref<Team[]>([]), teamOffset = ref(0), selectedId = ref(''), selected = ref<Team>()
const assignedProjects = ref<TeamProjectAssignment[]>([]), assignedWorkers = ref<TeamWorkerAssignment[]>([])
const projectDirectory = ref<Project[]>([]), workerDirectory = ref<RemoteWorker[]>([])
const projectOffset = ref(0), workerOffset = ref(0), projectNames = ref<Record<string,string>>({}), workerNames = ref<Record<string,string>>({})
const members = ref<TeamMember[]>([]), memberOffset = ref(0), history = ref<TeamAuditEntry[]>([]), auditOffset = ref(0)
const usage = ref<TeamUsageReport>(), usageOffset = ref(0), usageLoading = ref(false), auditLoading = ref(false), usageError = ref(''), auditError = ref('')
const gateway = ref<AccessGateway>(), busy = ref(false), loading = ref(false), refreshing = ref(false), error = ref('')
const success = ref<MessageKey>(), lastChange = ref<TeamChange>(), uncertain = ref(false), uncertainRefreshed = ref(false), needsRefresh = ref(false), accessLost = ref(false)
const showCreate = ref(false), createName = ref(''), editingPolicy = ref(false), policyName = ref(''), policyStatus = ref<TeamStatus>('ACTIVE')
const policyRevision = ref(0), allowedRuntimes = ref<string[]>(['stub']), maxActiveRuns = ref(0), remoteOperatorAllowed = ref(false), maxSessionSeconds = ref(3600)
const projectChoice = ref(''), workerChoice = ref(''), projectConfirmed = ref(false)
const showMemberForm = ref(false), memberName = ref(''), memberRole = ref<TeamRole>('VIEWER'), memberProjects = ref<string[]>([])
const invitingMember = ref<TeamMember>(), invitationName = ref(''), invitationMinutes = ref(10), invitationSession = ref(3600)
const invitationAllowTasks = ref(false)
const code = ref<AccessCode>(), codeRevision = ref(0), copied = ref(false)
let disposed = false, epoch = 0, authority = 0, detailRequest = 0, listRequest = 0, projectRequest = 0, workerRequest = 0, usageRequest = 0, auditRequest = 0, memberRequest = 0, polling = false
const lifetime = new AbortController()
let selection = new AbortController()
let clock:ReturnType<typeof setInterval> | undefined
const navigationDisabled = computed(() => busy.value || props.parentBusy)
const writeDisabled = computed(() => navigationDisabled.value || loading.value || refreshing.value || accessLost.value || uncertain.value || needsRefresh.value)
const resourceDisabled = computed(() => writeDisabled.value || selected.value?.status !== 'ACTIVE')
const availableProjects = computed(() => projectDirectory.value.filter(project => !assignedProjects.value.some(value => value.projectId === project.id)))
const availableWorkers = computed(() => workerDirectory.value.filter(worker => !worker.revokedAt && !assignedWorkers.value.some(value => value.workerId === worker.id)))
const policyValid = computed(() => !!policyName.value.trim() && allowedRuntimes.value.length > 0
  && Number.isInteger(maxActiveRuns.value) && maxActiveRuns.value >= 0 && maxActiveRuns.value <= 2_147_483_647
  && Number.isInteger(maxSessionSeconds.value) && maxSessionSeconds.value >= 60 && maxSessionSeconds.value <= 604800)
const policyChanged = computed(() => !!selected.value && (policyName.value.trim() !== selected.value.name || policyStatus.value !== selected.value.status
  || JSON.stringify([...allowedRuntimes.value].sort()) !== JSON.stringify([...selected.value.policy.allowedRuntimeIds].sort())
  || maxActiveRuns.value !== selected.value.policy.maxActiveRuns || remoteOperatorAllowed.value !== selected.value.policy.remoteOperatorAllowed
  || maxSessionSeconds.value !== selected.value.policy.maxSessionSeconds))
function localInput(value:Date) {
  const shifted = new Date(value.getTime() - value.getTimezoneOffset() * 60_000)
  return shifted.toISOString().slice(0,16)
}
const first = new Date(), last = new Date()
first.setDate(first.getDate() - 29); first.setHours(0,0,0,0)
last.setDate(last.getDate() + 1); last.setHours(0,0,0,0)
const usageFrom = ref(localInput(first)), usageTo = ref(localInput(last))
const usageInterval = computed(() => {
  const from = new Date(usageFrom.value), to = new Date(usageTo.value)
  return Number.isFinite(from.getTime()) && Number.isFinite(to.getTime()) && from < to ? {from:from.toISOString(),to:to.toISOString()} : undefined
})
const invitationValid = computed(() => !!selected.value && !!invitingMember.value && !invitingMember.value.revokedAt
  && selected.value.status === 'ACTIVE' && !!gateway.value?.listening && !!invitationName.value.trim()
  && (invitingMember.value.role === 'VIEWER' || selected.value.policy.remoteOperatorAllowed)
  && Number.isInteger(invitationMinutes.value) && invitationMinutes.value >= 1 && invitationMinutes.value <= 60
  && Number.isInteger(invitationSession.value) && invitationSession.value >= 60 && invitationSession.value <= selected.value.policy.maxSessionSeconds)
function current(version:number,id=selectedId.value) { return !disposed && version === epoch && id === selectedId.value }
function message(reason:unknown) { return reason instanceof Error ? reason.message : String(reason) }
function short(id:string) { return id.slice(0,8) }
function number(value:number | null | undefined) {
  return value === null || value === undefined ? props.t('teamsUsageUnknown') : new Intl.NumberFormat(effective.value === 'zh' ? 'zh-CN' : 'en-US').format(value)
}
function projectName(id:string) { return projectNames.value[id] ?? props.t('teamsUnknownResource') + ' · ' + short(id) }
function workerName(id:string) { return workerNames.value[id] ?? props.t('teamsUnknownResource') + ' · ' + short(id) }
function roleName(role:TeamRole) { return props.t(role === 'OPERATOR' ? 'teamsOperator' : 'teamsViewer') }
function runtimeName(id:string) {
  const names:Record<string,MessageKey> = {stub:'teamsRuntimeStub',codex:'teamsRuntimeCodex','claude-code':'teamsRuntimeClaude',opencode:'teamsRuntimeOpenCode','native-api':'teamsRuntimeNative',remote:'teamsRuntimeRemote',engineering:'teamsRuntimeEngineering'}
  return names[id] ? props.t(names[id]) : (workbenchProfiles.value.find(p=>p.runtimeId===id)?.name ?? id)
}
function stateName(state:string) {
  const states:Record<string,MessageKey> = {QUEUED:'queued',RUNNING:'running',WAITING_APPROVAL:'waiting',PAUSED:'paused',RECOVERING:'recovering',SUCCEEDED:'succeeded',FAILED:'failed',CANCELED:'canceled'}
  return states[state] ? props.t(states[state]) : state
}
function usageStatus(status:TeamUsageReport['tokenStatus']) {
  return props.t(status === 'REPORTED' ? 'teamsUsageComplete' : status === 'PARTIAL' ? 'teamsUsagePartial' : 'teamsUsageUnknown')
}
function auditAction(action:string) {
  const actions:Record<string,MessageKey> = {TEAM_CREATED:'teamsAuditCreated',TEAM_POLICY_UPDATED:'teamsAuditPolicy',TEAM_STATUS_CHANGED:'teamsAuditStatus',
    PROJECT_ASSIGNED:'teamsAuditProject',WORKER_ASSIGNED:'teamsAuditWorker',WORKTREE_INHERITED:'teamsAuditWorktree',
    MEMBER_CREATED:'teamsAuditMember',MEMBER_REVOKED:'teamsAuditMemberRevoked',MEMBER_INVITATION_CREATED:'teamsAuditInvitation'}
  return actions[action] ? props.t(actions[action]) : action
}
function resourceName(id:string) {
  if (!id) return '—'
  if (id === selected.value?.id) return selected.value.name
  return projectNames.value[id] ?? workerNames.value[id] ?? members.value.find(member => member.id === id)?.name ?? short(id)
}
function hideCode() { code.value = undefined; codeRevision.value = 0; copied.value = false }
function clearDetails() {
  selected.value = undefined; assignedProjects.value = []; assignedWorkers.value = []; members.value = []; history.value = []; usage.value = undefined
  memberOffset.value = 0; auditOffset.value = 0; usageOffset.value = 0; usageError.value = ''; auditError.value = ''
  usageLoading.value = false; auditLoading.value = false
  editingPolicy.value = false; showMemberForm.value = false; memberName.value = ''; memberProjects.value = []; memberRole.value = 'VIEWER'
  projectChoice.value = ''; workerChoice.value = ''; projectConfirmed.value = false; invitingMember.value = undefined; hideCode()
}
function failure(reason:unknown,unconfirmed:MessageKey='teamsUnconfirmed',mutation=false,received=false) {
  if (disposed) return
  if (reason instanceof ApiError && reason.status === 401) {
    ++epoch; ++authority; ++listRequest; ++projectRequest; ++workerRequest
    selection.abort(); selection = new AbortController(); clearDetails(); selectedId.value = ''
    teams.value = []; projectDirectory.value = []; workerDirectory.value = []; projectNames.value = {}; workerNames.value = {}; gateway.value = undefined
    showCreate.value = false; createName.value = ''; success.value = undefined; lastChange.value = undefined
    accessLost.value = true; error.value = props.t('teamsAccessLost'); loading.value = false; return
  }
  if (reason instanceof DOMException && reason.name === 'AbortError') return
  if (reason instanceof ApiError && reason.status === 409 && reason.message.startsWith('Team revision changed')) {
    needsRefresh.value = true; error.value = props.t('teamsConflict'); return
  }
  const definiteRejection = reason instanceof ApiError && reason.status >= 400 && reason.status < 500
  if (mutation && !received && !definiteRejection) {
    uncertain.value = true; uncertainRefreshed.value = false; error.value = props.t(unconfirmed); return
  }
  if (mutation && received) needsRefresh.value = true
  error.value = message(reason)
}
function resetPolicy(team:Team) {
  policyName.value = team.name; policyStatus.value = team.status; policyRevision.value = team.revision
  allowedRuntimes.value = [...team.policy.allowedRuntimeIds]; maxActiveRuns.value = team.policy.maxActiveRuns
  remoteOperatorAllowed.value = team.policy.remoteOperatorAllowed; maxSessionSeconds.value = team.policy.maxSessionSeconds
}
function editPolicy() { if (selected.value) { resetPolicy(selected.value); editingPolicy.value = true } }
async function loadTeams(offset=teamOffset.value) {
  const request = ++listRequest, authorization = authority
  const values = await get<Team[]>('/teams?limit=' + DIRECTORY_PAGE + '&offset=' + offset,lifetime.signal)
  if (!disposed && authorization === authority && request === listRequest) { teams.value = values; teamOffset.value = offset }
}
async function loadDirectory(kind:'projects'|'workers',offset:number) {
  const request = kind === 'projects' ? ++projectRequest : ++workerRequest, authorization = authority
  const values = await get<Project[] | RemoteWorker[]>('/' + kind + '?limit=' + DIRECTORY_PAGE + '&offset=' + offset,lifetime.signal)
  if (disposed || authorization !== authority || request !== (kind === 'projects' ? projectRequest : workerRequest)) return
  if (kind === 'projects') {
    projectDirectory.value = values as Project[]; projectOffset.value = offset
    projectNames.value = {...projectNames.value,...Object.fromEntries(values.map(value => [value.id,value.name]))}
  } else {
    workerDirectory.value = values as RemoteWorker[]; workerOffset.value = offset
    workerNames.value = {...workerNames.value,...Object.fromEntries(values.map(value => [value.id,value.name]))}
  }
}
async function resolveNames(version:number,id:string) {
  const missing = [
    ...assignedProjects.value.filter(value => !projectNames.value[value.projectId]).map(value => ({kind:'projects',id:value.projectId})),
    ...assignedWorkers.value.filter(value => !workerNames.value[value.workerId]).map(value => ({kind:'workers',id:value.workerId}))
  ]
  for (let index=0; index<missing.length && current(version,id); index+=10) {
    await Promise.all(missing.slice(index,index+10).map(async value => {
      try {
        const result = await get<Project | RemoteWorker>('/' + value.kind + '/' + encodeURIComponent(value.id),selection.signal)
        if (!current(version,id)) return
        if (value.kind === 'projects') projectNames.value = {...projectNames.value,[value.id]:result.name}
        else workerNames.value = {...workerNames.value,[value.id]:result.name}
      } catch(reason) { if (current(version,id) && reason instanceof ApiError && reason.status === 401) failure(reason) }
    }))
  }
}
async function loadUsage(offset=0) {
  const id = selectedId.value, version = epoch, request = ++usageRequest, interval = usageInterval.value
  if (!id || !selected.value) return
  if (!interval) { usageError.value = props.t('teamsUsageInvalid'); return }
  usageLoading.value = true; usageError.value = ''
  try {
    const result = await get<TeamUsageReport>('/teams/' + id + '/usage?from=' + encodeURIComponent(interval.from) + '&to=' + encodeURIComponent(interval.to) + '&limit=' + PAGE + '&offset=' + offset,selection.signal)
    if (current(version,id) && request === usageRequest) { usage.value = result; usageOffset.value = offset }
  } catch(reason) {
    if (current(version,id) && request === usageRequest) {
      if (reason instanceof ApiError && reason.status === 401) failure(reason)
      else if (!(reason instanceof DOMException && reason.name === 'AbortError')) usageError.value = props.t('teamsUsageUnavailable') + ' ' + message(reason)
    }
  } finally { if (current(version,id) && request === usageRequest) usageLoading.value = false }
}
async function loadAudit(offset=0) {
  const id = selectedId.value, version = epoch, request = ++auditRequest
  if (!id || !selected.value) return
  auditLoading.value = true; auditError.value = ''
  try {
    const values = await get<TeamAuditEntry[]>('/teams/' + id + '/audit?limit=' + PAGE + '&offset=' + offset,selection.signal)
    if (current(version,id) && request === auditRequest) { history.value = values; auditOffset.value = offset }
  } catch(reason) {
    if (current(version,id) && request === auditRequest) {
      if (reason instanceof ApiError && reason.status === 401) failure(reason)
      else if (!(reason instanceof DOMException && reason.name === 'AbortError')) auditError.value = props.t('teamsAuditUnavailable') + ' ' + message(reason)
    }
  } finally { if (current(version,id) && request === auditRequest) auditLoading.value = false }
}
async function loadMembers(offset=memberOffset.value) {
  const id = selectedId.value, version = epoch, request = ++memberRequest
  const values = await get<TeamMember[]>('/teams/' + id + '/members?limit=' + PAGE + '&offset=' + offset,selection.signal)
  if (current(version,id) && request === memberRequest) { members.value = values; memberOffset.value = offset }
}
async function loadSelected(version:number,id:string,resetDraft=false) {
  const request = ++detailRequest, peopleRequest = ++memberRequest
  const [team,projects,workers,people] = await Promise.all([
    get<Team>('/teams/' + id,selection.signal), get<TeamProjectAssignment[]>('/teams/' + id + '/projects',selection.signal),
    get<TeamWorkerAssignment[]>('/teams/' + id + '/workers',selection.signal),get<TeamMember[]>('/teams/' + id + '/members?limit=' + PAGE + '&offset=' + memberOffset.value,selection.signal)
  ])
  if (!current(version,id) || request !== detailRequest) return
  if (code.value && team.revision !== codeRevision.value) { hideCode(); success.value = 'teamsInviteRevoked' }
  selected.value = team; assignedProjects.value = projects; assignedWorkers.value = workers
  if (peopleRequest === memberRequest) members.value = people
  teams.value = teams.value.map(value => value.id === id ? team : value)
  if (resetDraft || !editingPolicy.value) resetPolicy(team)
  if (resetDraft) editingPolicy.value = false
  await resolveNames(version,id)
  if (current(version,id) && request === detailRequest) await Promise.all([loadUsage(usageOffset.value),loadAudit(auditOffset.value)])
}
async function selectTeam(id:string,internal=false) {
  if (navigationDisabled.value && !internal) return
  const version = ++epoch; selection.abort(); selection = new AbortController()
  ++memberRequest; ++usageRequest; ++auditRequest
  clearDetails(); selectedId.value = id; error.value = ''; success.value = undefined; lastChange.value = undefined; needsRefresh.value = false
  loading.value = true
  try { await loadSelected(version,id,true) }
  catch(reason) { if (current(version,id)) failure(reason) }
  finally { if (current(version,id)) loading.value = false }
}
async function refresh() {
  if (refreshing.value || navigationDisabled.value) return
  const version = epoch, id = selectedId.value, authorization = authority
  refreshing.value = true; error.value = ''
  try {
    const [access] = await Promise.all([get<AccessGateway>('/access/gateway',lifetime.signal),loadTeams(),loadDirectory('projects',projectOffset.value),loadDirectory('workers',workerOffset.value)])
    if (disposed || authorization !== authority) return
    gateway.value = access; accessLost.value = false
    if (selectedId.value) await loadSelected(epoch,selectedId.value,true)
    else if (teams.value.length) await selectTeam(teams.value[0].id)
    if (!disposed && !accessLost.value) {
      needsRefresh.value = false
      if (uncertain.value) uncertainRefreshed.value = !auditError.value && !error.value
    }
  } catch(reason) { if (current(version,id) && authorization === authority) failure(reason) }
  finally { if (!disposed) refreshing.value = false }
}
async function perform<T>(send:()=>Promise<T>,accept:(value:T)=>Promise<void>,unconfirmed:MessageKey='teamsUnconfirmed') {
  if (writeDisabled.value) return
  const version = epoch, id = selectedId.value
  busy.value = true; error.value = ''; success.value = undefined; lastChange.value = undefined; hideCode()
  let received = false
  try {
    const value = await send(); received = true
    if (current(version,id)) await accept(value)
  } catch(reason) { if (current(version,id)) failure(reason,unconfirmed,true,received) }
  finally { if (!disposed) busy.value = false }
}
async function acceptChange(change:TeamChange) {
  selected.value = change.team; lastChange.value = change; success.value = 'teamsSaved'
  await loadSelected(epoch,change.team.id)
}
async function createTeam() {
  const name = createName.value.trim()
  if (!name) return
  await perform(() => post<Team>('/teams',{name,policy:initialTeamPolicy()}),async team => {
    showCreate.value = false; createName.value = ''; await loadTeams(0); await selectTeam(team.id,true)
    if (!disposed && selectedId.value === team.id) success.value = 'teamsCreated'
  })
}
async function savePolicy() {
  const team = selected.value
  if (!team || !policyValid.value || !policyChanged.value) return
  const policy:TeamPolicy = {allowedRuntimeIds:[...allowedRuntimes.value],maxActiveRuns:maxActiveRuns.value,remoteOperatorAllowed:remoteOperatorAllowed.value,maxSessionSeconds:maxSessionSeconds.value}
  await perform(() => post<TeamChange>('/teams/' + team.id + '/policy',{expectedRevision:policyRevision.value,name:policyName.value.trim(),status:policyStatus.value,policy}),async change => {
    editingPolicy.value = false; invitingMember.value = undefined; await acceptChange(change)
  })
}
async function assign(kind:'projects'|'workers') {
  const team = selected.value, id = kind === 'projects' ? projectChoice.value : workerChoice.value
  if (!team || resourceDisabled.value || !id || (kind === 'projects' && !projectConfirmed.value)) return
  const body = kind === 'projects' ? {projectId:id,expectedRevision:team.revision} : {workerId:id,expectedRevision:team.revision}
  await perform(() => post<TeamChange>('/teams/' + team.id + '/' + kind,body),async change => {
    projectChoice.value = ''; workerChoice.value = ''; projectConfirmed.value = false; await acceptChange(change)
  })
}
async function createMember() {
  const team = selected.value, name = memberName.value.trim()
  if (!team || resourceDisabled.value || !name || !memberProjects.value.length || memberProjects.value.some(id => !assignedProjects.value.some(value => value.projectId === id))) return
  await perform(() => post<TeamMember>('/teams/' + team.id + '/members',{name,role:memberRole.value,projectIds:[...memberProjects.value],expectedRevision:team.revision}),async () => {
    memberOffset.value = 0; showMemberForm.value = false; memberName.value = ''; memberProjects.value = []; success.value = 'teamsSaved'
    await loadSelected(epoch,team.id)
  })
}
async function revokeMember(member:TeamMember) {
  const team = selected.value
  if (!team || member.revokedAt || writeDisabled.value || !window.confirm(props.t('teamsMemberRevokeConfirm'))) return
  await perform(() => post<TeamChange>('/teams/' + team.id + '/members/' + member.id + '/revoke',{expectedRevision:team.revision}),async change => {
    invitingMember.value = undefined; await acceptChange(change)
  })
}
function invite(member:TeamMember) {
  hideCode(); invitingMember.value = member; invitationName.value = member.name.slice(0,80) + ' · ' + props.t('teamsInviteDefault')
  invitationMinutes.value = 10; invitationSession.value = Math.min(3600,selected.value?.policy.maxSessionSeconds ?? 3600); invitationAllowTasks.value=false
}
async function createInvitation() {
  const team = selected.value, member = invitingMember.value
  if (!team || !member || !invitationValid.value) return
  await perform(() => post<AccessCode>('/teams/' + team.id + '/members/' + member.id + '/invitations',{
    name:invitationName.value.trim(),ttlSeconds:invitationMinutes.value*60,sessionSeconds:invitationSession.value,
    allowTaskCreation:member.role==='OPERATOR'&&team.policy.remoteOperatorAllowed&&invitationAllowTasks.value
  }),async value => {
    if (typeof value.token !== 'string' || value.token.length < 32 || !Number.isFinite(Date.parse(value.expiresAt))) throw new Error(props.t('teamsInviteUnconfirmed'))
    code.value = value; codeRevision.value = team.revision; copied.value = false; invitingMember.value = undefined
    await loadAudit(0)
  },'teamsInviteUnconfirmed')
}
async function copyCode() {
  const value = code.value
  if (!value || Date.parse(value.expiresAt) <= Date.now()) { hideCode(); return }
  try { await navigator.clipboard.writeText(value.token); if (!disposed && code.value === value) copied.value = true }
  catch(reason) { if (!disposed) error.value = message(reason) }
}
async function page(kind:'teams'|'projects'|'workers'|'members',offset:number) {
  if (navigationDisabled.value) return
  const version = epoch, id = selectedId.value
  try {
    if (kind === 'teams') await loadTeams(offset)
    else if (kind === 'members') await loadMembers(offset)
    else await loadDirectory(kind,offset)
  } catch(reason) { if (current(version,id)) failure(reason) }
}
async function checkCode() {
  if (disposed || polling || busy.value || refreshing.value || loading.value || !code.value) return
  if (Date.parse(code.value.expiresAt) <= Date.now()) { hideCode(); return }
  if (document.hidden) return
  const version = epoch, id = selectedId.value, issued = code.value
  polling = true
  try {
    const team = await get<Team>('/teams/' + id,selection.signal)
    if (current(version,id) && code.value === issued && team.revision !== codeRevision.value) {
      hideCode(); selected.value = team; success.value = 'teamsInviteRevoked'
    }
  } catch(reason) { if (current(version,id)) failure(reason) }
  finally { polling = false }
}
watch(projectChoice,() => { projectConfirmed.value = false })
onMounted(() => {
  void get<WorkbenchSnapshot>('/workbench',lifetime.signal).then(value=>{if(!disposed)workbenchProfiles.value=value.profiles}).catch(reason=>{if(!disposed)error.value=message(reason)})
  void refresh()
  let tick = 0
  clock = setInterval(() => {
    if (code.value && Date.parse(code.value.expiresAt) <= Date.now()) hideCode()
    if (++tick % 5 === 0) void checkCode()
  },1000)
})
onUnmounted(() => { disposed = true; ++epoch; lifetime.abort(); selection.abort(); if (clock) clearInterval(clock); hideCode() })
</script>

<template>
  <section class="teams-panel" :aria-label="t('teamsTitle')">
    <div class="section-title teams-heading">
      <div><h2>{{t('teamsTitle')}}</h2><p class="muted">{{t('teamsSubtitle')}}</p></div>
      <div class="actions"><button :disabled="writeDisabled" @click="showCreate=!showCreate">{{t('teamsNew')}}</button><button :disabled="navigationDisabled || refreshing" @click="refresh">{{refreshing?t('busy'):t('refresh')}}</button><button :disabled="busy" @click="emit('close')">{{t('close')}}</button></div>
    </div>
    <div v-if="error" class="teams-error" role="alert"><span>{{error}}</span><button :disabled="busy" @click="error=''">{{t('close')}}</button></div>
    <div v-if="success" class="teams-success" role="status">
      <b>{{t(success)}}</b>
      <p v-if="lastChange">{{t('teamsInvitationsRevoked')}}: {{number(lastChange.revokedInvitations)}} · {{t('teamsDevicesRevoked')}}: {{number(lastChange.revokedDevices)}}</p>
    </div>
    <div v-if="uncertain" class="notice teams-unconfirmed" role="status">
      <p>{{t('teamsUnconfirmed')}}</p><div class="actions"><button :disabled="navigationDisabled || refreshing" @click="refresh">{{t('refresh')}}</button><button :disabled="navigationDisabled || !uncertainRefreshed" @click="uncertain=false; uncertainRefreshed=false; error=''">{{t('teamsReviewLatest')}}</button></div>
    </div>
    <form v-if="showCreate" class="teams-create-form form-stack" @submit.prevent="createTeam">
      <label>{{t('teamsName')}}<input v-model="createName" maxlength="120" :disabled="writeDisabled" required></label>
      <p class="muted">{{t('teamsInitialPolicy')}}</p>
      <div class="actions"><button class="primary" :disabled="writeDisabled || !createName.trim()">{{t('teamsCreate')}}</button><button type="button" :disabled="busy" @click="showCreate=false">{{t('cancel')}}</button></div>
    </form>
    <div class="teams-layout">
      <nav class="teams-list" :aria-label="t('teamsTitle')">
        <h3>{{t('teamsTitle')}}</h3><p v-if="!teams.length" class="muted empty">{{refreshing?t('teamsLoading'):t('teamsEmpty')}}</p>
        <button v-for="team in teams" :key="team.id" class="teams-list-item" :class="{active:selectedId===team.id}" :data-team="team.id" :aria-current="selectedId===team.id?'true':undefined" :disabled="navigationDisabled" @click="selectTeam(team.id)">
          <b>{{team.name}}</b><span :class="['pill',team.status==='ACTIVE'?'success':'neutral']">{{t(team.status==='ACTIVE'?'teamsActive':'teamsSuspended')}}</span><small>{{t('teamsRevision')}} {{team.revision}} · {{date(team.updatedAt)}}</small>
        </button>
        <div class="pager"><button :disabled="navigationDisabled || teamOffset===0" @click="page('teams',Math.max(0,teamOffset-DIRECTORY_PAGE))">{{t('prev')}}</button><button :disabled="navigationDisabled || teams.length<DIRECTORY_PAGE" @click="page('teams',teamOffset+DIRECTORY_PAGE)">{{t('next')}}</button></div>
      </nav>
      <section v-if="selected" class="teams-detail" :data-team="selected.id" :aria-label="t('teamsDetails')" :aria-busy="loading">
        <div class="section-title"><div><h2>{{selected.name}}</h2><div class="teams-identity"><span>{{t('teamsRevision')}} {{selected.revision}}</span><time>{{date(selected.updatedAt)}}</time></div></div><span :class="['pill',selected.status==='ACTIVE'?'success':'neutral']">{{t(selected.status==='ACTIVE'?'teamsActive':'teamsSuspended')}}</span></div>
        <section class="teams-section teams-policy" :aria-label="t('teamsPolicy')">
          <div class="section-title"><h3>{{t('teamsPolicy')}}</h3><button :disabled="writeDisabled" @click="editPolicy">{{t('teamsEditPolicy')}}</button></div>
          <div class="teams-scope-list"><span v-for="runtime in selected.policy.allowedRuntimeIds" :key="runtime">{{runtimeName(runtime)}}</span></div>
          <dl class="teams-facts"><dt>{{t('teamsMaxActive')}}</dt><dd>{{selected.policy.maxActiveRuns===0?t('teamsNoExtraLimit'):number(selected.policy.maxActiveRuns)}}</dd><dt>{{t('teamsMemberRole')}}</dt><dd>{{selected.policy.remoteOperatorAllowed?t('teamsViewer')+' / '+t('teamsOperator'):t('teamsViewer')}}</dd><dt>{{t('teamsSessionSeconds')}}</dt><dd>{{number(selected.policy.maxSessionSeconds)}}</dd></dl>
          <form v-if="editingPolicy" class="teams-form" @submit.prevent="savePolicy">
            <p class="muted">{{t('teamsPolicyNote')}}</p>
            <div class="teams-fields"><label>{{t('teamsName')}}<input v-model="policyName" maxlength="120" :disabled="writeDisabled" required></label><label>{{t('teamsStatus')}}<select v-model="policyStatus" :aria-label="t('teamsStatus')" :disabled="writeDisabled"><option value="ACTIVE">{{t('teamsActive')}}</option><option value="SUSPENDED">{{t('teamsSuspended')}}</option></select></label></div>
            <fieldset><legend>{{t('teamsAllowedRuntimes')}}</legend><div class="teams-checkboxes"><label v-for="runtime in runtimeChoices" :key="runtime" class="teams-checkbox"><input v-model="allowedRuntimes" type="checkbox" :value="runtime" :disabled="writeDisabled">{{runtimeName(runtime)}}</label></div></fieldset>
            <p class="muted">{{t('teamsRemoteRuntimeNote')}}</p>
            <div class="teams-fields"><label>{{t('teamsMaxActive')}}<input v-model.number="maxActiveRuns" type="number" min="0" max="2147483647" step="1" :disabled="writeDisabled" required></label><label>{{t('teamsSessionSeconds')}}<input v-model.number="maxSessionSeconds" type="number" min="60" max="604800" step="1" :disabled="writeDisabled" required></label></div>
            <p class="muted">{{t('teamsMaxActiveNote')}}</p><label class="teams-checkbox"><input v-model="remoteOperatorAllowed" type="checkbox" :disabled="writeDisabled">{{t('teamsOperatorAllowed')}}</label><p class="muted">{{t('teamsOperatorNote')}}</p>
            <p v-if="!policyValid" class="teams-inline-error">{{t('teamsPolicyInvalid')}}</p>
            <div class="actions"><button class="primary" :disabled="writeDisabled || !policyValid || !policyChanged">{{t('teamsSavePolicy')}}</button><button type="button" :disabled="busy" @click="editingPolicy=false">{{t('cancel')}}</button></div>
          </form>
        </section>
        <section class="teams-section teams-resources" :aria-label="t('teamsResources')">
          <div class="section-title"><h3>{{t('teamsResources')}}</h3></div><p class="muted">{{t('teamsAssignmentNote')}}</p>
          <div class="teams-resource-grid">
            <section class="teams-resource-card"><h3>{{t('teamsProjects')}}</h3>
              <ul class="teams-resource-list"><li v-for="assignment in assignedProjects" :key="assignment.projectId" :data-project="assignment.projectId"><b>{{projectName(assignment.projectId)}}</b><code>{{assignment.projectId}}</code></li></ul><p v-if="!assignedProjects.length" class="muted">{{t('teamsNoProjects')}}</p>
              <form class="teams-form" @submit.prevent="assign('projects')">
                <label>{{t('teamsChooseProject')}}<select v-model="projectChoice" :aria-label="t('teamsChooseProject')" :disabled="resourceDisabled"><option value="">{{t('teamsChooseProject')}}</option><option v-for="project in availableProjects" :key="project.id" :value="project.id">{{project.name}} · {{short(project.id)}}</option></select></label>
                <div class="pager" :aria-label="t('teamsProjectDirectory')"><button type="button" :disabled="navigationDisabled || projectOffset===0" @click="page('projects',Math.max(0,projectOffset-DIRECTORY_PAGE))">{{t('prev')}}</button><button type="button" :disabled="navigationDisabled || projectDirectory.length<DIRECTORY_PAGE" @click="page('projects',projectOffset+DIRECTORY_PAGE)">{{t('next')}}</button></div>
                <p class="muted">{{t('teamsProjectImpact')}}</p><label class="teams-checkbox"><input v-model="projectConfirmed" type="checkbox" :disabled="resourceDisabled || !projectChoice">{{t('teamsProjectConfirm')}}</label><button class="primary" :disabled="resourceDisabled || !projectChoice || !projectConfirmed">{{t('teamsAssignProject')}}</button>
              </form>
            </section>
            <section class="teams-resource-card"><h3>{{t('teamsWorkers')}}</h3><p class="muted">{{t('teamsWorkerNote')}}</p>
              <ul class="teams-resource-list"><li v-for="assignment in assignedWorkers" :key="assignment.workerId" :data-worker="assignment.workerId"><b>{{workerName(assignment.workerId)}}</b><code>{{assignment.workerId}}</code></li></ul><p v-if="!assignedWorkers.length" class="muted">{{t('teamsNoWorkers')}}</p>
              <form class="teams-form" @submit.prevent="assign('workers')">
                <label>{{t('teamsChooseWorker')}}<select v-model="workerChoice" :aria-label="t('teamsChooseWorker')" :disabled="resourceDisabled"><option value="">{{t('teamsChooseWorker')}}</option><option v-for="worker in availableWorkers" :key="worker.id" :value="worker.id">{{worker.name}} · {{short(worker.id)}}</option></select></label>
                <div class="pager" :aria-label="t('teamsWorkerDirectory')"><button type="button" :disabled="navigationDisabled || workerOffset===0" @click="page('workers',Math.max(0,workerOffset-DIRECTORY_PAGE))">{{t('prev')}}</button><button type="button" :disabled="navigationDisabled || workerDirectory.length<DIRECTORY_PAGE" @click="page('workers',workerOffset+DIRECTORY_PAGE)">{{t('next')}}</button></div>
                <button class="primary" :disabled="resourceDisabled || !workerChoice">{{t('teamsAssignWorker')}}</button>
              </form>
            </section>
          </div>
        </section>
        <section class="teams-section teams-members" :aria-label="t('teamsMembers')">
          <div class="section-title"><h3>{{t('teamsMembers')}}</h3><button :disabled="resourceDisabled || !assignedProjects.length" @click="showMemberForm=!showMemberForm">{{t('teamsNewMember')}}</button></div><p class="muted">{{t('teamsMemberNote')}}</p>
          <p v-if="!assignedProjects.length" class="muted">{{t('teamsMemberNeedsProjects')}}</p>
          <form v-if="showMemberForm" class="teams-form" @submit.prevent="createMember">
            <div class="teams-fields"><label>{{t('teamsMemberName')}}<input v-model="memberName" maxlength="120" :disabled="writeDisabled" required></label><label>{{t('teamsMemberRole')}}<select v-model="memberRole" :aria-label="t('teamsMemberRole')" :disabled="writeDisabled"><option value="VIEWER">{{t('teamsViewer')}}</option><option value="OPERATOR" :disabled="!selected.policy.remoteOperatorAllowed">{{t('teamsOperator')}}</option></select></label></div>
            <fieldset><legend>{{t('teamsMemberProjects')}}</legend><div class="teams-checkboxes"><label v-for="assignment in assignedProjects" :key="assignment.projectId" class="teams-checkbox"><input v-model="memberProjects" type="checkbox" :value="assignment.projectId" :disabled="writeDisabled">{{projectName(assignment.projectId)}}</label></div></fieldset>
            <div class="actions"><button class="primary" :disabled="resourceDisabled || !memberName.trim() || !memberProjects.length">{{t('teamsMemberCreate')}}</button><button type="button" :disabled="busy" @click="showMemberForm=false">{{t('cancel')}}</button></div>
          </form>
          <div class="teams-member-list"><article v-for="member in members" :key="member.id" class="teams-member" :data-member="member.id" :data-revoked="!!member.revokedAt"><div class="section-title"><b>{{member.name}}</b><span :class="['pill',member.revokedAt?'neutral':'success']">{{t(member.revokedAt?'teamsMemberRevoked':'teamsMemberActive')}}</span></div><span class="pill">{{roleName(member.role)}}</span><div class="teams-scope-list" :aria-label="t('teamsScope')"><span v-for="id in member.projectIds" :key="id">{{projectName(id)}}</span></div><time>{{date(member.createdAt)}}</time>
            <p v-if="!member.revokedAt && member.role==='OPERATOR' && !selected.policy.remoteOperatorAllowed" class="muted">{{t('teamsOperatorBlocked')}}</p>
            <div v-if="!member.revokedAt" class="actions"><button :disabled="writeDisabled || selected.status!=='ACTIVE' || !gateway?.listening || (member.role==='OPERATOR' && !selected.policy.remoteOperatorAllowed)" @click="invite(member)">{{t('teamsInvite')}}</button><button :disabled="writeDisabled" @click="revokeMember(member)">{{t('teamsMemberRevoke')}}</button></div>
          </article></div>
          <p v-if="!members.length" class="muted empty">{{t('teamsNoMembers')}}</p>
          <div class="pager"><button :disabled="navigationDisabled || memberOffset===0" @click="page('members',Math.max(0,memberOffset-PAGE))">{{t('prev')}}</button><button :disabled="navigationDisabled || members.length<PAGE" @click="page('members',memberOffset+PAGE)">{{t('next')}}</button></div>
          <p v-if="!gateway?.listening" class="muted">{{t('teamsInviteGateway')}}</p><p v-else-if="selected.status==='SUSPENDED'" class="muted">{{t('teamsInviteSuspended')}}</p>
          <form v-if="invitingMember" class="teams-form teams-invite-form" @submit.prevent="createInvitation"><h3>{{t('teamsInvite')}} · {{invitingMember.name}}</h3><p class="muted">{{t('teamsInviteNote')}}</p><label>{{t('teamsInviteName')}}<input v-model="invitationName" maxlength="120" :disabled="writeDisabled" required></label><div class="teams-fields"><label>{{t('teamsInviteMinutes')}}<input v-model.number="invitationMinutes" type="number" min="1" max="60" step="1" :disabled="writeDisabled" required></label><label>{{t('teamsInviteSession')}}<input v-model.number="invitationSession" type="number" min="60" :max="selected.policy.maxSessionSeconds" step="1" :disabled="writeDisabled" required></label></div>
            <div v-if="invitingMember.role==='OPERATOR'&&selected.policy.remoteOperatorAllowed"><label class="checkbox-label"><input v-model="invitationAllowTasks" type="checkbox" :disabled="writeDisabled">{{t('clientAllowTasks')}}</label><p class="muted">{{t('clientAllowTasksNote')}}</p></div>
            <div class="actions"><button class="primary" :disabled="writeDisabled || !invitationValid">{{t('teamsInviteCreate')}}</button><button type="button" :disabled="busy" @click="invitingMember=undefined">{{t('cancel')}}</button></div></form>
          <section v-if="code" class="teams-invitation" :aria-label="t('teamsInviteCode')"><h3>{{t('teamsInviteCode')}}</h3><p class="muted">{{t('teamsInviteNote')}}</p><span v-if="code.allowTaskCreation" class="pill">{{t('clientCanStartTasks')}}</span><code data-team-token>{{code.token}}</code><p>{{t('teamsInviteExpiry')}} · {{date(code.expiresAt)}}</p><div class="actions"><button @click="copyCode">{{t(copied?'teamsInviteCopied':'teamsInviteCopy')}}</button><button @click="hideCode">{{t('teamsInviteHide')}}</button></div></section>
        </section>
        <section class="teams-section teams-usage" :aria-label="t('teamsUsage')" :aria-busy="usageLoading"><h3>{{t('teamsUsage')}}</h3><p class="muted">{{t('teamsUsageNote')}}</p>
          <form class="teams-form" @submit.prevent="loadUsage(0)"><div class="teams-fields"><label>{{t('teamsUsageFrom')}}<input v-model="usageFrom" type="datetime-local" :disabled="navigationDisabled || usageLoading" required></label><label>{{t('teamsUsageTo')}}<input v-model="usageTo" type="datetime-local" :disabled="navigationDisabled || usageLoading" required></label></div><button :disabled="navigationDisabled || usageLoading || !usageInterval">{{t('teamsUsageLoad')}}</button></form>
          <p v-if="usageError" class="teams-inline-error" role="alert">{{usageError}}</p>
          <template v-if="usage"><p class="teams-muted">{{date(usage.from)}} ≤ {{t('teamsUsageCreatedAt')}} &lt; {{date(usage.to)}} · {{t('teamsUsageAsOf')}} {{date(usage.asOf)}}</p><span class="pill">{{usageStatus(usage.tokenStatus)}}</span>
            <dl class="teams-metrics"><div class="teams-metric"><dt>{{t('teamsUsageRuns')}}</dt><dd data-usage-runs>{{number(usage.runCount)}}</dd></div><div class="teams-metric"><dt>{{t('teamsUsageReported')}}</dt><dd>{{number(usage.reportedRunCount)}}</dd></div><div class="teams-metric"><dt>{{t('teamsUsageMissing')}}</dt><dd>{{number(usage.notReportedRunCount)}}</dd></div><div class="teams-metric"><dt>{{t('teamsUsageInput')}}</dt><dd :class="{unknown:usage.promptTokens===null}">{{number(usage.promptTokens)}}</dd></div><div class="teams-metric"><dt>{{t('teamsUsageOutput')}}</dt><dd :class="{unknown:usage.completionTokens===null}">{{number(usage.completionTokens)}}</dd></div><div class="teams-metric"><dt>{{t('teamsUsageTotal')}}</dt><dd :class="{unknown:usage.totalTokens===null}" data-usage-tokens>{{number(usage.totalTokens)}}</dd></div></dl>
            <div class="teams-usage-list"><article v-for="row in usage.rows" :key="row.runId" class="teams-usage-row" :data-run="row.runId"><div class="section-title"><b>{{projectName(row.projectId)}} · {{runtimeName(row.runtimeId)}}</b><span :class="['pill',row.state.toLowerCase()]">{{stateName(row.state)}}</span></div><code>{{row.runId}}</code><dl class="teams-facts"><dt>{{t('teamsRevision')}}</dt><dd>{{row.policyRevision}}</dd><dt>{{t('teamsUsageTotal')}}</dt><dd>{{number(row.totalTokens)}}</dd><dt>{{t('teamsUsageEvents')}}</dt><dd>{{number(row.usageEventCount)}}</dd></dl><time>{{date(row.createdAt)}}</time></article></div><p v-if="!usage.rows.length" class="muted empty">{{t('teamsUsageNoRows')}}</p>
            <div class="pager"><button :disabled="navigationDisabled || usageLoading || usageOffset===0" @click="loadUsage(Math.max(0,usageOffset-PAGE))">{{t('prev')}}</button><button :disabled="navigationDisabled || usageLoading || usageOffset+usage.rows.length>=usage.runCount" @click="loadUsage(usageOffset+PAGE)">{{t('next')}}</button></div>
          </template><p v-else-if="!usageLoading" class="muted empty">{{t('teamsUsageUnloaded')}}</p>
        </section>
        <section class="teams-section teams-audit" :aria-label="t('teamsAudit')" :aria-busy="auditLoading"><div class="section-title"><h3>{{t('teamsAudit')}}</h3><button :disabled="navigationDisabled || auditLoading" @click="loadAudit(auditOffset)">{{t('refresh')}}</button></div><p v-if="auditError" class="teams-inline-error" role="alert">{{auditError}}</p>
          <div class="teams-audit-list"><article v-for="entry in history" :key="entry.id" class="teams-audit" :data-audit="entry.id"><div class="section-title"><b>{{auditAction(entry.action)}}</b><span class="teams-muted">#{{entry.sequence}} · {{t('teamsRevision')}} {{entry.revision}}</span></div><p>{{resourceName(entry.resourceId)}}</p><p class="teams-muted">{{t('teamsInvitationsRevoked')}}: {{number(entry.revokedInvitations)}} · {{t('teamsDevicesRevoked')}}: {{number(entry.revokedDevices)}}</p><time>{{date(entry.createdAt)}}</time></article></div>
          <p v-if="!history.length && !auditLoading" class="muted empty">{{t('teamsAuditEmpty')}}</p><div class="pager"><button :disabled="navigationDisabled || auditLoading || auditOffset===0" @click="loadAudit(Math.max(0,auditOffset-PAGE))">{{t('prev')}}</button><button :disabled="navigationDisabled || auditLoading || history.length<PAGE" @click="loadAudit(auditOffset+PAGE)">{{t('next')}}</button></div>
        </section>
      </section>
      <div v-else class="placeholder" role="status">{{loading?t('teamsLoading'):t('teamsSelect')}}</div>
    </div>
  </section>
</template>
