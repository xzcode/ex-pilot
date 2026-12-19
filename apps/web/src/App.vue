<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { get, post, artifactText, stream, terminal, EVENT_TYPES, isDefinitiveSubmissionRejection } from './api'
import type { Project, Session, Runtime, RuntimeDescriptor, ManagedRun, Approval, Artifact, ExecutionEvent, Grant, Guard, SystemInfo, Worktree, ManagedWorktree, CheckpointStatus, RuntimeContextView } from './api'
import { loadSubmission, saveSubmission, clearSubmission, type RunSubmission } from './runSubmissions'
import { usePreferences, formatDate as date, type MessageKey } from './preferences'
import WorkspaceIcon from './WorkspaceIcon.vue'
import WorkspaceFinder from './WorkspaceFinder.vue'
import { matchesTaskState, type TaskFilter, type WorkspaceFinderItem } from './workspaceFinder'
import WorkspaceFilesPanel from './WorkspaceFilesPanel.vue'
import SessionAttachments from './SessionAttachments.vue'
import ImageInputCards from './ImageInputCards.vue'
import {imageReferences,validImageSelection} from './imageInputs'
import type {SessionAttachment} from './api'
import WorkspaceSplitter from './WorkspaceSplitter.vue'
import WorkflowPanel from './WorkflowPanel.vue'
import EngineeringPanel from './EngineeringPanel.vue'
const RemoteWorkersPanel=defineAsyncComponent(()=>import('./RemoteWorkersPanel.vue'))
const RemoteAccessPanel=defineAsyncComponent(()=>import('./RemoteAccessPanel.vue'))
const TeamServicesPanel=defineAsyncComponent(()=>import('./TeamServicesPanel.vue'))
import PreferenceControls from './PreferenceControls.vue'
import AboutDialog from './AboutDialog.vue'
import AppearanceDialog from './AppearanceDialog.vue'
import CreationDialog from './CreationDialog.vue'
import AgentPicker from './AgentPicker.vue'
import ComposerTextImport from './ComposerTextImport.vue'
import { chooseNativePath, nativeChooserAvailable } from './nativeChooser'
const WorkbenchPanel=defineAsyncComponent(()=>import('./WorkbenchPanel.vue'))
import ChatTranscript from './ChatTranscript.vue'
import RunUsagePanel from './RunUsagePanel.vue'
const HarnessPanel=defineAsyncComponent(()=>import('./HarnessPanel.vue'))
import HarnessRunPanel from './HarnessRunPanel.vue'
const CollaborationPanel=defineAsyncComponent(()=>import('./CollaborationPanel.vue'))
import { collaborationSubmission } from './collaboration'
import { workflowSubmission } from './workflowSubmissions'
import { clearHarnessSubmission,loadHarnessSubmission,saveHarnessSubmission,sameMemoryIds,validContextReview,type ContextReceipt,type ContextStart,type ContextStartBody } from './harness'
import { profileName, type WorkbenchSnapshot, type FollowupContext } from './workbench'
import { loadFollowup, saveFollowup, clearFollowup, type FollowupResult } from './followupSubmissions'
import './workbench.css'
import type { Workflow, WorkflowNode } from './api'
import brandIcon from '../../../assets/ex-brand/icon.png'

const { t, theme } = usePreferences()
const PAGE = 40
const projects = ref<Project[]>([]), sessions = ref<Session[]>([]), runs = ref<ManagedRun[]>([])
const runtimes = ref<Runtime[]>([]), system = ref<SystemInfo>()
const runtimeDescriptors = ref<RuntimeDescriptor[]>([])
const managementView = ref<'access'|'workers'|'teams'|'workbench'|'harness'|'collaboration'|'appearance'>()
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
const quickSetupRequested = ref(false), showSimulationRuntimes = ref(false)
watch(managementView, value=>{if(value!=='workbench')quickSetupRequested.value=false})
function openAgentSetup(){
  if(showWorkbench.value){quickSetupRequested.value=false;void nextTick(()=>{if(showWorkbench.value)quickSetupRequested.value=true})}
  else{quickSetupRequested.value=true;showWorkbench.value=true}
}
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
const showAppearance = ref(false)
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
const taskImages=ref<SessionAttachment[]>([])
const documentImporter=ref<InstanceType<typeof ComposerTextImport>>()
async function importStoredDocument(item:SessionAttachment){
  await nextTick()
  if(session.value?.id===item.sessionId&&!busy.value&&!pendingExecution.value)documentImporter.value?.openStored(item)
}
const showProject = ref(false), showSession = ref(false), showGrant = ref(false)
const canChooseNative=nativeChooserAvailable(), choosingFolder=ref(false), folderError=ref(''), manualPath=ref(!canChooseNative)
let folderEpoch=0
const projectToolsOpen=ref(false), projectToolsElement=ref<HTMLElement>(), projectToolsButton=ref<HTMLButtonElement>()
const busy = ref(false), error = ref(''), loading = ref(false)
const connection = ref<'connecting'|'connected'|'reconnecting'|'closed'>('connecting')
const visibleEvents = computed(() => history.value ?? events.value)
const available = computed(() => runtimes.value.filter(r => r.available && r.id !== 'engineering' && workbench.value?.profiles?.find(p=>p.runtimeId===r.id)?.selectable !== false))
const displayedRuntimes = computed(() => runtimes.value.filter(r => {
  if (r.id==='stub') return showSimulationRuntimes.value
  if (r.id.startsWith('workbench-')) return workbench.value?.profiles?.some(p=>p.runtimeId===r.id&&p.selectable)
  // The host's disabled built-in adapter is distinct from an enabled configured Agent.
  return !(!r.available && workbench.value?.providers.some(p=>p.kind===r.id))
}))
function runtimeStatusMessage(r:Runtime){
  if(!r.available && r.message.includes('disabled by the operator'))return t('workspaceBuiltinDisabled')
  return r.message
}
const sessionChoices = computed(()=>available.value.filter(r=>r.id!=='stub'||showSimulationRuntimes.value))
function toggleSimulation(event:Event){
  showSimulationRuntimes.value=(event.target as HTMLInputElement).checked
  if(showSession.value&&!sessionChoices.value.some(r=>r.id===runtime.value))runtime.value=sessionChoices.value[0]?.id??''
}
const selectedProfile = computed(() => workbench.value?.profiles?.find(p=>p.runtimeId===session.value?.runtimeId))
const selectedBaseRuntime = computed(() => selectedProfile.value?.baseRuntimeId ?? session.value?.runtimeId)
const canResume = computed(() => !!session.value && (selectedBaseRuntime.value==='native-api' || capabilities(session.value.runtimeId).includes('RESUME')))
const availableLocal = computed(() => available.value.filter(r => r.id !== 'remote'))
const conversationKinds = new Set(['native-api','codex','claude-code','opencode','ex-agent-api'])
const harnessSupported = computed(() => !!session.value && (session.value.runtimeId === 'stub' || conversationKinds.has(selectedBaseRuntime.value ?? '')) && !isWorkflowRun.value)
const harnessCanExecute = computed(() => harnessSupported.value && !isEngineeringSession.value && (session.value?.runtimeId === 'stub' || (!!grant.value?.authorized && !guard.value)))
const conversationRuntimes = computed(() => availableLocal.value.filter(r=>conversationKinds.has(workbench.value?.profiles.find(p=>p.runtimeId===r.id)?.baseRuntimeId ?? r.id)))
const pickerBlocked = computed(()=>busy.value||pendingExecution.value||isEngineeringSession.value||session.value?.runtimeId==='remote'||isWorkflowRun.value||!!(selected.value&&!terminal(selected.value.run.state)))
const allowTaskImages=computed(()=>!!session.value&&!isEngineeringSession.value&&session.value.runtimeId!=='remote'&&capabilities(session.value.runtimeId).includes('IMAGE_INPUT'))
function updateTaskImages(items:SessionAttachment[]){
  if(!session.value||busy.value||pendingExecution.value||!allowTaskImages.value||!validImageSelection(items,session.value.id))return
  taskImages.value=[...items]
}
function removeTaskImage(id:string){if(!busy.value&&!pendingExecution.value)taskImages.value=taskImages.value.filter(item=>item.id!==id)}
const sendBlockReason = computed<MessageKey|''>(()=>{
  if(pendingExecution.value)return 'workspaceSendPending'
  if(switchModel.value&&followupContext.value)return 'workspaceSwitchReview'
  if(taskImages.value.length&&(!allowTaskImages.value||!session.value||!validImageSelection(taskImages.value,session.value.id)))return 'imagesUnsupported'
  if(session.value?.runtimeId!=='stub'){
    if(guard.value)return 'workspaceSendGuard'
    if(!grant.value?.authorized)return 'workspaceSendUnauthorized'
  }
  return ''
})
const canSubmitComposer = computed(()=>!!session.value&&!isEngineeringSession.value&&!busy.value&&!sendBlockReason.value&&!!prompt.value.trim())
function openComposerAuthorization(){
  if(!project.value||busy.value)return
  openProjectView('workspace')
  if(!grant.value?.authorized&&!guard.value){showGrant.value=true;confirmPath.value=project.value.workspace}
}
let projectEpoch = 0, sessionEpoch = 0, runEpoch = 0, artifactEpoch = 0, historyEpoch = 0
let projectListEpoch = 0, sessionListEpoch = 0, runListEpoch = 0
let source: EventSource | undefined
let timer: ReturnType<typeof setInterval> | undefined
let detailRefresh = false, disposed = false

// Presentation state is private to this browser document. Only pane dimensions use
// sessionStorage; project content, drafts, credentials, and grants are never persisted here.
type ProjectView = 'chat'|'workspace'|'files'|'context'|'workflows'|'engineering'
type InspectorTab = 'overview'|'activity'|'artifacts'
const projectView = ref<ProjectView>('chat'), inspectorTab = ref<InspectorTab>('overview')
const sidebarOpen = ref(window.innerWidth > 760), inspectorOpen = ref(window.innerWidth > 1180)
function storedPane(key:string, fallback:number, min:number, max:number) {
  try { const value=Number(sessionStorage.getItem(key)); return Number.isFinite(value)&&value>=min&&value<=max ? value : fallback }
  catch { return fallback }
}
const sidebarWidth=ref(storedPane('execvori.ui.sidebarWidth',252,216,400))
const inspectorWidth=ref(storedPane('execvori.ui.inspectorWidth',344,280,520))
const viewportWidth=ref(window.innerWidth)
const inspectorOverlay=computed(()=>viewportWidth.value-(sidebarOpen.value&&viewportWidth.value>760?sidebarWidth.value+1:0)-inspectorWidth.value<480)
function measureWorkspace(){
  const previous=viewportWidth.value
  viewportWidth.value=window.innerWidth
  void nextTick(resizeComposer)
  if(previous>760&&viewportWidth.value<=760){sidebarOpen.value=false;inspectorOpen.value=false}
}
watch(sidebarWidth,value=>{try {sessionStorage.setItem('execvori.ui.sidebarWidth',String(value))} catch { /* optional preference */ }})
watch(inspectorWidth,value=>{try {sessionStorage.setItem('execvori.ui.inspectorWidth',String(value))} catch { /* optional preference */ }})
const projectSearch=ref(''), projectSearchInput=ref<HTMLInputElement>()
const filteredProjects=computed(()=>projects.value.filter(item=>(item.name+' '+item.workspace).toLocaleLowerCase().includes(projectSearch.value.toLocaleLowerCase().trim())))
const showFinder=ref(false), taskSearch=ref(''), taskFilter=ref<TaskFilter>('all')
const taskFilters=[{id:'all',label:'taskAll'},{id:'active',label:'taskActive'},{id:'attention',label:'taskAttention'},{id:'finished',label:'taskFinished'}] as const
const filteredRuns=computed(()=>runs.value.filter(item=>matchesTaskState(item.run.state,taskFilter.value)
  && [item.prompt,item.run.id,stateLabel(item.run.state)].join(' ').toLocaleLowerCase().includes(taskSearch.value.trim().toLocaleLowerCase())))
const finderAvailable=computed(()=>!busy.value&&!managementView.value&&projectView.value==='chat')
watch(()=>session.value?.id,()=>{taskSearch.value='';taskFilter.value='all'})
watch(()=>[managementView.value,projectView.value],()=>{showFinder.value=false})
const promptInput=ref<HTMLTextAreaElement>(), conversationScroll=ref<HTMLElement>()
const sessionTabsElement=ref<HTMLElement>(), approvalSection=ref<HTMLElement>()
const pendingApprovalCount=computed(()=>approvals.value.filter(item=>item.status==='PENDING').length)
const atConversationEnd=ref(true)
const isSettingsView=computed(()=>['appearance','workbench','workers','access','teams'].includes(managementView.value??''))
const settingsItems=[
  {view:'appearance',icon:'palette',label:'appearance'},
  {view:'workbench',icon:'code',label:'workbench'},
  {view:'workers',icon:'monitor',label:'remoteWorkers'},
  {view:'access',icon:'globe',label:'accessTitle'},
  {view:'teams',icon:'agents',label:'teamsTitle'}
] as const
const themeOptions=[{value:'black'},{value:'gray'},{value:'white'},{value:'soft'}] as const
const inspectorTabs=[
  {id:'overview',icon:'activity',label:'workspaceOverview'},
  {id:'activity',icon:'terminal',label:'workspaceLogs'},
  {id:'artifacts',icon:'file',label:'workspaceOutput'}
] as const
function resetLayout(){sidebarWidth.value=252;inspectorWidth.value=344}
function closeMobileSidebar(){if(window.innerWidth<=760)sidebarOpen.value=false}
function openProjectView(view:ProjectView){projectToolsOpen.value=false;managementView.value=undefined;projectView.value=view;closeMobileSidebar()}
function toggleProjectTools(){projectToolsOpen.value=!projectToolsOpen.value;if(projectToolsOpen.value)closeMobileSidebar()}
function focusProjectTools(){
  projectToolsOpen.value=true;closeMobileSidebar()
  void nextTick(()=>projectToolsElement.value?.querySelector<HTMLButtonElement>('nav button:not(:disabled)')?.focus())
}
// Moving keyboard focus never selects a project, sends a task or confirms an approval.
function moveNavigationFocus(event:KeyboardEvent,selector='button:not(:disabled)',vertical=false){
  if(event.altKey||event.ctrlKey||event.metaKey||event.isComposing)return
  const previous=vertical?'ArrowUp':'ArrowLeft',next=vertical?'ArrowDown':'ArrowRight'
  if(![previous,next,'Home','End'].includes(event.key))return
  const container=event.currentTarget as HTMLElement,items=Array.from(container.querySelectorAll<HTMLButtonElement>(selector))
  const index=items.indexOf((event.target as Element).closest('button') as HTMLButtonElement)
  if(index<0||!items.length)return
  event.preventDefault()
  const target=event.key==='Home'?0:event.key==='End'?items.length-1:(index+(event.key===next?1:-1)+items.length)%items.length
  items[target]?.focus();items[target]?.scrollIntoView({block:'nearest',inline:'nearest'})
}
function clearProjectSearch(){projectSearch.value='';projectSearchInput.value?.focus()}
function resizeComposer(){
  const input=promptInput.value
  if(!input||!input.clientWidth)return
  input.style.height='auto'
  input.style.height=Math.min(184,Math.max(64,input.scrollHeight))+'px'
}
function reviewPendingApprovals(){
  const section=approvalSection.value
  if(!section)return
  const request=section.querySelector<HTMLElement>('.approval[data-status="PENDING"]')
  if(!request)return
  request.scrollIntoView({block:'start'})
  request.focus({preventScroll:true})
}
watch(prompt,()=>void nextTick(resizeComposer),{flush:'post'})
watch(()=>[sidebarWidth.value,inspectorWidth.value,sidebarOpen.value,inspectorOpen.value],()=>void nextTick(resizeComposer),{flush:'post'})
watch(()=>[session.value?.id,managementView.value,projectView.value],()=>void nextTick(()=>{
  resizeComposer()
  sessionTabsElement.value?.querySelector<HTMLElement>('[aria-pressed=true]')?.scrollIntoView({block:'nearest',inline:'nearest'})
}),{flush:'post'})
function dismissProjectTools(event:MouseEvent){if(projectToolsOpen.value&&event.target instanceof Node&&!projectToolsElement.value?.contains(event.target))projectToolsOpen.value=false}
function workspaceKey(event:KeyboardEvent){
  if(event.key==='Escape'&&projectToolsOpen.value&&!document.querySelector('dialog[open]')){projectToolsOpen.value=false;projectToolsButton.value?.focus()}
  if(event.isComposing||event.repeat||event.altKey||!(event.metaKey||event.ctrlKey)||busy.value||showProject.value||showSession.value||showAbout.value||showAppearance.value||document.querySelector('dialog[open]'))return
  if(event.key.toLowerCase()==='k'&&!event.shiftKey&&finderAvailable.value){event.preventDefault();openFinder()}
  if(event.key.toLowerCase()==='p'&&event.shiftKey&&project.value){event.preventDefault();toggleProjectTools();if(projectToolsOpen.value)void nextTick(()=>projectToolsElement.value?.querySelector<HTMLButtonElement>('nav button:not(:disabled)')?.focus())}
}
function useSuggestion(key:MessageKey){prompt.value=t(key);void nextTick(()=>promptInput.value?.focus())}
function composerKey(event:KeyboardEvent){
  if(event.isComposing||event.key!=='Enter'||(!event.metaKey&&!event.ctrlKey))return
  event.preventDefault()
  if(canSubmitComposer.value)void submitRun()
}
function onConversationScroll(){const el=conversationScroll.value;if(el&&el.clientHeight>0)atConversationEnd.value=el.scrollHeight-el.scrollTop-el.clientHeight<80}
function jumpToLatest(){const el=conversationScroll.value;if(selected.value&&el&&el.clientHeight>0){el.scrollTop=el.scrollHeight;atConversationEnd.value=true}}
watch(()=>[transcriptEvents.value.length,transcriptEvents.value.at(-1)?.payload.text,approvals.value.length],()=>{
  if(atConversationEnd.value)void nextTick(jumpToLatest)
},{flush:'post'})
let hiddenConversation:{sessionId?:string;runId?:string;scrollTop:number;atEnd:boolean}|undefined
watch(()=>[managementView.value,projectView.value] as const,([view,page],[previousView,previousPage])=>{
  if((view||page!=='chat')&&!previousView&&previousPage==='chat') {
    hiddenConversation={sessionId:session.value?.id,runId:selected.value?.run.id,scrollTop:conversationScroll.value?.scrollTop??0,atEnd:atConversationEnd.value}
  }
  if(!view&&page==='chat') {
    const epoch=runEpoch,sessionId=session.value?.id
    void nextTick(()=>{
      if(disposed||epoch!==runEpoch||sessionId!==session.value?.id)return
      const saved=hiddenConversation
      if(conversationScroll.value&&saved&&saved.sessionId===sessionId&&saved.runId===selected.value?.run.id){
        // Only real transcripts follow their end; welcome pages retain their exact scroll position.
        conversationScroll.value.scrollTop=saved.runId&&saved.atEnd?conversationScroll.value.scrollHeight:saved.scrollTop
        hiddenConversation=undefined
      }
      onConversationScroll()
    })
  }
})
type SessionTab={project:Project;session:Session;draft:boolean}
const openTabs=ref<SessionTab[]>([])
const finderItems=computed<WorkspaceFinderItem[]>(()=>{
  const result:WorkspaceFinderItem[]=projects.value.map(item=>({key:'project:'+item.id,kind:'project',label:item.name,detail:item.workspace,keywords:item.id}))
  const seen=new Set<string>()
  for(const item of openTabs.value){seen.add(item.session.id);result.push({key:'session:'+item.session.id,kind:'session',label:item.project.name+' · '+runtimeName(item.session.runtimeId),detail:item.session.id,keywords:item.project.id})}
  if(project.value)for(const item of sessions.value)if(!seen.has(item.id))result.push({key:'session:'+item.id,kind:'session',label:project.value.name+' · '+runtimeName(item.runtimeId),detail:item.id,keywords:project.value.id})
  for(const item of runs.value)result.push({key:'task:'+item.run.id,kind:'task',label:item.prompt,detail:stateLabel(item.run.state)+' · '+short(item.run.id),keywords:item.run.id})
  return result
})
function openFinder(){if(finderAvailable.value){projectToolsOpen.value=false;showFinder.value=true}}
async function selectFinder(key:string){
  if(!finderAvailable.value||!finderItems.value.some(item=>item.key===key))return
  showFinder.value=false
  const [kind,id]=key.split(':')
  if(kind==='project'){
    const value=projects.value.find(item=>item.id===id)
    if(value){await chooseProject(value);closeMobileSidebar()}
  }else if(kind==='session'){
    const tab=openTabs.value.find(item=>item.session.id===id)
    if(tab)await activateTab(tab)
    else {const value=sessions.value.find(item=>item.id===id);if(value)await chooseSession(value)}
  }else{
    const value=runs.value.find(item=>item.run.id===id)
    if(value){await chooseRun(value);closeMobileSidebar()}
  }
}
type TabSnapshot={
  prompt:string;taskImages:SessionAttachment[];scenario:string;runs:ManagedRun[];runOffset:number;selected?:ManagedRun;
  events:ExecutionEvent[];transcriptEvents:ExecutionEvent[];transcriptWindowed:boolean;transcriptCharacters:number;cursor:number;
  approvals:Approval[];artifacts:Artifact[];checkpoint?:CheckpointStatus;artifact?:Artifact;content:string;
  history:ExecutionEvent[]|null;historyAfter:number;runUserPrompt?:string;harnessUserPrompt?:string;
  followupContext?:FollowupContext;followupPrompt:string;followupRuntime:string;switchModel:boolean;switchRuntime:string;
  inspectorTab:InspectorTab;scrollTop:number;atEnd:boolean;workflowContext?:Workflow;workflowReturnProject?:Project;workflowAttemptId?:string;collaborationReturnProject?:Project
}
const tabSnapshots=new Map<string,TabSnapshot>()
function rememberTab(){
  const id=session.value?.id;if(!id||!project.value||session.value?.projectId!==project.value.id)return
  const tab=openTabs.value.find(item=>item.session.id===id)
  if(tab)tab.draft=!!prompt.value.trim()||!!followupPrompt.value.trim()||!!taskImages.value.length
  const hidden=hiddenConversation?.sessionId===id&&hiddenConversation?.runId===selected.value?.run.id?hiddenConversation:undefined
  const visible=!!conversationScroll.value?.clientHeight
  tabSnapshots.set(id,{
    prompt:prompt.value,taskImages:[...taskImages.value],scenario:scenario.value,runs:runs.value,runOffset:runOffset.value,selected:selected.value,
    events:events.value,transcriptEvents:transcriptEvents.value,transcriptWindowed:transcriptWindowed.value,transcriptCharacters,cursor:cursor.value,
    approvals:approvals.value,artifacts:artifacts.value,checkpoint:checkpoint.value,artifact:artifact.value,content:content.value,
    history:history.value,historyAfter:historyAfter.value,runUserPrompt:runUserPrompt.value,harnessUserPrompt:harnessUserPrompt.value,
    followupContext:followupContext.value,followupPrompt:followupPrompt.value,followupRuntime:followupRuntime.value,switchModel:switchModel.value,switchRuntime:switchRuntime.value,
    inspectorTab:inspectorTab.value,scrollTop:visible?conversationScroll.value!.scrollTop:hidden?.scrollTop??0,atEnd:visible?atConversationEnd.value:hidden?.atEnd??atConversationEnd.value,
    workflowContext:workflowContext.value,workflowReturnProject:workflowReturnProject.value,workflowAttemptId:workflowAttemptId.value,collaborationReturnProject:collaborationReturnProject.value
  })
}
function restoreTab(snapshot:TabSnapshot){
  prompt.value=snapshot.prompt;taskImages.value=[...snapshot.taskImages];scenario.value=snapshot.scenario;runs.value=snapshot.runs;runOffset.value=snapshot.runOffset;selected.value=snapshot.selected
  events.value=snapshot.events;transcriptEvents.value=snapshot.transcriptEvents;transcriptWindowed.value=snapshot.transcriptWindowed;transcriptCharacters=snapshot.transcriptCharacters;cursor.value=snapshot.cursor
  approvals.value=snapshot.approvals;artifacts.value=snapshot.artifacts;checkpoint.value=snapshot.checkpoint;artifact.value=snapshot.artifact;content.value=snapshot.content
  history.value=snapshot.history;historyAfter.value=snapshot.historyAfter;runUserPrompt.value=snapshot.runUserPrompt;harnessUserPrompt.value=snapshot.harnessUserPrompt
  followupContext.value=snapshot.followupContext;followupPrompt.value=snapshot.followupPrompt;followupRuntime.value=snapshot.followupRuntime;switchModel.value=snapshot.switchModel;switchRuntime.value=snapshot.switchRuntime
  inspectorTab.value=snapshot.inspectorTab;atConversationEnd.value=snapshot.atEnd
  workflowContext.value=snapshot.workflowContext;workflowReturnProject.value=snapshot.workflowReturnProject;workflowAttemptId.value=snapshot.workflowAttemptId;collaborationReturnProject.value=snapshot.collaborationReturnProject
  // Review checkboxes require a fresh decision after navigation; never cache authority.
  confirmedStopped.value=false;workspaceReviewed.value=false;followupReviewed.value=false
}
function tabHasDraft(id:string){return session.value?.id===id?!!prompt.value.trim()||!!followupPrompt.value.trim()||!!taskImages.value.length:openTabs.value.find(tab=>tab.session.id===id)?.draft}
let tabNavigation=0
function selectionVersion(){return [projectEpoch,sessionEpoch,runEpoch,managementEpoch,projectView.value].join(':')}
async function navigateSelection(step:()=>Promise<void>){
  const pending=step(),version=selectionVersion()
  await pending
  return !disposed&&version===selectionVersion()
}
async function activateTab(tab:SessionTab){
  if(busy.value||tab.session.projectId!==tab.project.id)return
  const navigation=++tabNavigation
  if(project.value?.id!==tab.project.id){
    const pending=chooseProject(tab.project),version=selectionVersion()
    await pending
    if(disposed||navigation!==tabNavigation||version!==selectionVersion())return
  }
  if(disposed||navigation!==tabNavigation||project.value?.id!==tab.project.id||!openTabs.value.some(item=>item.session.id===tab.session.id))return
  await chooseSession(tab.session)
}
async function closeTab(id:string){
  if(busy.value)return
  const index=openTabs.value.findIndex(tab=>tab.session.id===id);if(index<0)return
  if(session.value?.id===id){
    rememberTab();clearSession()
    const next=openTabs.value[index+1]??openTabs.value[index-1]
    openTabs.value.splice(index,1)
    if(next)await activateTab(next)
  }else{openTabs.value.splice(index,1)}
}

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
    case 'IMAGE_INPUT': return t('capImageInput')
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
function clearSession() { ++sessionEpoch; ++runListEpoch; taskImages.value=[]; session.value = undefined; runs.value = []; runOffset.value = 0; clearRun() }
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
  rememberTab()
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
  if (busy.value || s.projectId !== project.value?.id) return
  openProjectView('chat')
  if (session.value?.id === s.id) return
  rememberTab()
  const epoch = ++sessionEpoch
  const cached=tabSnapshots.get(s.id)
  clearRun(); session.value = s; scenario.value = 'normal'; prompt.value = ''; taskImages.value=[]; runs.value = []; runOffset.value = 0
  if (!openTabs.value.some(tab=>tab.session.id===s.id)) openTabs.value.push({project:project.value!,session:s,draft:false})
  if (cached) restoreTab(cached)
  else { atConversationEnd.value=true; inspectorTab.value='overview' }
  const activeRun=selected.value?.run.id, detailEpoch=runEpoch
  // A status poll can observe completion before SSE delivers its final events.
  // Always resume from the saved cursor, including for a cached terminal run.
  if(activeRun)subscribe(activeRun,detailEpoch)
  const scrollTop=cached?.scrollTop??0
  void nextTick(()=>{if(epoch===sessionEpoch&&conversationScroll.value)conversationScroll.value.scrollTop=scrollTop})
  try { await Promise.all([loadRuns(runOffset.value), activeRun?refreshDetails(activeRun,detailEpoch):Promise.resolve()]) }
  catch(e) { if (epoch === sessionEpoch) report(e) }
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
  if (busy.value || r.run.sessionId !== session.value?.id) return
  clearRun()
  const epoch = runEpoch, id = r.run.id
  selected.value = r
  atConversationEnd.value = true
  void nextTick(()=>{if(!disposed&&epoch===runEpoch)jumpToLatest()})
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
watch(workspace,(value,previous)=>{
  const folder=(path:string)=>path.trim().replace(/[\\/]+$/,'').split(/[\\/]/).at(-1)??''
  if(!name.value.trim()||name.value===folder(previous))name.value=folder(value).slice(0,256)
})
function openProjectCreation(){if(busy.value)return;showSession.value=false;showProject.value=true;error.value='';folderError.value='';manualPath.value=!canChooseNative;closeMobileSidebar()}
function closeProjectCreation(){++folderEpoch;showProject.value=false;choosingFolder.value=false;folderError.value=''}
async function pickProjectFolder(){
  if(!canChooseNative||choosingFolder.value||busy.value)return
  const epoch=++folderEpoch;choosingFolder.value=true;folderError.value=''
  try{const path=await chooseNativePath('pick_workspace_folder');if(path&&showProject.value&&epoch===folderEpoch){workspace.value=path;manualPath.value=false}}
  catch(e){if(showProject.value&&epoch===folderEpoch){folderError.value=message(e);manualPath.value=true}}
  finally{if(epoch===folderEpoch)choosingFolder.value=false}
}
function openSessionCreation(){
  if(busy.value||!project.value)return
  showProject.value=false;error.value=''
  const choices=sessionChoices.value
  const current=choices.find(item=>item.id===session.value?.runtimeId&&item.id!=='stub')
  const preferred=current??choices.find(item=>item.id===runtime.value&&item.id!=='stub')??choices.find(item=>conversationKinds.has(workbench.value?.profiles.find(p=>p.runtimeId===item.id)?.baseRuntimeId??item.id))??choices.find(item=>item.id===runtime.value)??choices[0]
  runtime.value=preferred?.id??''
  showSession.value=true;closeMobileSidebar()
}
async function createProject() {
  const existing=projects.value.find(item=>item.workspace===workspace.value.trim())
  if(existing){name.value='';workspace.value='';closeProjectCreation();await chooseProject(existing);openProjectView('chat');return}
  const p = await action(() => post<Project>('/projects', {name:name.value.trim(),workspace:workspace.value.trim()}))
  if (!p) return
  name.value = ''; workspace.value = ''; closeProjectCreation()
  await chooseProject(p)
  openProjectView('chat')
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
  const startedAt=selectionVersion()
  const location = await action(async () => {
    const run = await get<ManagedRun>('/runs/' + encodeURIComponent(id))
    const metadata = await get<Session>('/sessions/' + run.run.sessionId)
    const owner = await get<Project>('/projects/' + metadata.projectId)
    return {run, metadata, owner}
  })
  if (!location || disposed || startedAt!==selectionVersion() || location.metadata.projectId!==location.owner.id || location.run.run.sessionId!==location.metadata.id) return
  if(!await navigateSelection(()=>chooseProject(location.owner)))return
  if(!await navigateSelection(()=>chooseSession(location.metadata)))return
  if(!await navigateSelection(()=>chooseRun(location.run)))return
  showWorkers.value = false
}
async function submitRun() {
  const s = session.value?.id
  if (!s || !canSubmitComposer.value) return
  const attachments=imageReferences(taskImages.value)
  await createSubmission('start', '/runs', {sessionId:s,prompt:prompt.value,scenario:session.value?.runtimeId === 'stub' ? scenario.value : 'normal',...(attachments.length?{attachments}:{})})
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
  const startedAt=selectionVersion()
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
  if (!result || disposed || selectionVersion()!==startedAt) return
  if (session.value?.id !== request.sessionId || project.value?.id !== request.projectId) {
    const beforeLookup=selectionVersion()
    const location = await action(async () => ({
      project:await get<Project>('/projects/' + request.projectId), session:await get<Session>('/sessions/' + request.sessionId)
    }))
    if (!location || disposed || selectionVersion()!==beforeLookup || location.session.projectId!==location.project.id) return
    if (!await navigateSelection(()=>chooseProject(location.project)) || project.value?.id!==request.projectId) return
    if (!await navigateSelection(()=>chooseSession(location.session)) || session.value?.id!==request.sessionId) return
  }
  if (disposed || project.value?.id!==request.projectId || session.value?.id!==request.sessionId) return
  if(request.kind==='start'){
    if(prompt.value===request.body.prompt)prompt.value=''
    const refs=request.body.attachments
    if(Array.isArray(refs))taskImages.value=taskImages.value.filter(item=>!refs.some(ref=>ref.id===item.id&&ref.sha256===item.sha256))
  }
  if (!await navigateSelection(()=>chooseRun(result))) return
  const version=selectionVersion()
  try { await loadRuns(0) } catch(e) { if(version===selectionVersion())report(e) }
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
  const startedAt = selectionVersion(), returnProject = project.value, collaborationReturn = collaborationReturnProject.value
  const location = await action(async () => {
    const [p, s, r] = await Promise.all([get<Project>('/projects/' + node.projectId), get<Session>('/sessions/' + node.sessionId), get<ManagedRun>('/runs/' + node.runId)])
    return {p, s, r}
  })
  if (!location || disposed || startedAt !== selectionVersion() || location.s.projectId !== location.p.id || location.r.run.sessionId !== location.s.id) return
  if(!await navigateSelection(()=>chooseProject(location.p))||project.value?.id!==location.p.id)return
  if(!await navigateSelection(()=>chooseSession(location.s))||session.value?.id!==location.s.id)return
  // Bind this explicit target after restoring its tab. Otherwise a cached standalone
  // context can erase a historical workflow attempt's ownership and return path.
  workflowContext.value = workflow; workflowReturnProject.value = returnProject; workflowAttemptId.value = node.runId
  collaborationReturnProject.value = collaborationReturn
  await chooseRun(location.r)
}
async function openWorkflowWorkspace(item: ManagedWorktree) {
  workflowReturnProject.value = project.value
  await openManagedWorktree(item)
}
async function openWorkflow(workflow: Workflow) {
  const startedAt=selectionVersion()
  const p = await action(() => get<Project>('/projects/' + workflow.projectId))
  if (!p || disposed || startedAt!==selectionVersion() || p.id!==workflow.projectId) return
  if (!await navigateSelection(()=>chooseProject(p)) || project.value?.id!==p.id) return
  workflowContext.value = workflow; workflowReturnProject.value = p
  openProjectView('workflows')
}
async function returnToWorkflow() {
  const p = workflowReturnProject.value
  if (!p || busy.value) return
  if (!await navigateSelection(()=>chooseProject(p)) || project.value?.id!==p.id) return
  openProjectView('workflows')
}
async function openCollaborationProject(id:string) {
  const startedAt=selectionVersion()
  const owner=await action(()=>get<Project>('/projects/'+encodeURIComponent(id)))
  if(!owner||disposed||startedAt!==selectionVersion()||owner.id!==id)return
  if(!await navigateSelection(()=>chooseProject(owner))||project.value?.id!==owner.id)return
  showCollaboration.value=true
}
async function openPendingWorkflow() {
  const id=workflowSubmission.value?.body.projectId,startedAt=selectionVersion()
  if(!id)return
  const owner=await action(()=>get<Project>('/projects/'+id))
  if(!owner||disposed||startedAt!==selectionVersion()||owner.id!==id)return
  if(!await navigateSelection(()=>chooseProject(owner))||project.value?.id!==owner.id)return
  openProjectView('workflows')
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
  const owner=project.value,startedAt=selectionVersion()
  const result=await action(async()=>{
    const run=await get<ManagedRun>('/runs/'+encodeURIComponent(id))
    const metadata=await get<Session>('/sessions/'+run.run.sessionId)
    return {run,metadata}
  })
  if(!owner||!result||disposed||startedAt!==selectionVersion()||result.metadata.projectId!==owner.id||result.run.run.sessionId!==result.metadata.id)return
  if(!await navigateSelection(()=>chooseSession(result.metadata))||session.value?.id!==result.metadata.id)return
  if(!await navigateSelection(()=>chooseRun(result.run))||selected.value?.run.id!==result.run.run.id)return
  collaborationReturnProject.value=owner;showCollaboration.value=false
}
async function returnToCollaboration() {
  const owner=collaborationReturnProject.value
  if(!owner||busy.value)return
  if(!await navigateSelection(()=>chooseProject(owner))||project.value?.id!==owner.id)return
  showCollaboration.value=true
}
async function openManagedWorktree(item: ManagedWorktree) {
  const startedAt=selectionVersion()
  const result = await action(async () => {
    const [p, s] = await Promise.all([get<Project>('/projects/' + item.projectId), get<Session>('/sessions/' + item.sessionId)])
    return { p, s }
  })
  if (!result || disposed || startedAt!==selectionVersion() || result.p.id!==item.projectId
    || result.s.id!==item.sessionId || result.s.projectId!==result.p.id) return
  if(!await navigateSelection(()=>chooseProject(result.p))||project.value?.id!==result.p.id)return
  await navigateSelection(()=>chooseSession(result.s))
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
async function chooseComposerRuntime(id:string) {
  if(!project.value||pickerBlocked.value||id===session.value?.runtimeId||!conversationRuntimes.value.some(r=>r.id===id))return
  const draft=switchModel.value&&followupContext.value?followupPrompt.value:prompt.value
  const sourceId=selected.value?.run.id
  // A completed real conversation can hand off only its explicitly reviewed, bounded transcript.
  // Never send a previous provider's context automatically or rebind an existing session.
  if(sourceId&&selected.value?.run.state==='SUCCEEDED'&&conversationKinds.has(selectedBaseRuntime.value??'')&&!guard.value){
    await prepareFollowup()
    if(followupContext.value?.sourceRunId===sourceId&&selected.value?.run.id===sourceId){
      followupRuntime.value=id;followupPrompt.value=draft;followupReviewed.value=false
      switchRuntime.value=id;switchModel.value=true
      await nextTick()
      conversationScroll.value?.querySelector('.chat-followup')?.scrollIntoView({block:'nearest'})
    }
    return
  }
  runtime.value=id
  const result=await createSession()
  if(result&&session.value?.id===result.id){prompt.value=draft;void nextTick(()=>promptInput.value?.focus())}
}
async function prepareFollowup() {
  const id = selected.value?.run.id, epoch = runEpoch
  if (!id || pendingExecution.value || isWorkflowRun.value || isEngineeringSession.value || selected.value?.run.state !== 'SUCCEEDED' || !conversationKinds.has(selectedBaseRuntime.value ?? '')) return
  const result = await action(() => get<FollowupContext>('/workbench/runs/'+encodeURIComponent(id)+'/follow-up-context'))
  if (!result || epoch !== runEpoch || id !== selected.value?.run.id) return
  followupContext.value = result; followupReviewed.value = false; followupPrompt.value = ''; switchModel.value=false; switchRuntime.value=''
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
  const startedAt=selectionVersion()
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
  if (!result || disposed || selectionVersion()!==startedAt) return
  if (project.value?.id !== request.projectId) {
    const beforeLookup=selectionVersion()
    const location = await action(() => get<Project>('/projects/'+encodeURIComponent(request.projectId)))
    if (!location || disposed || selectionVersion()!==beforeLookup || location.id!==request.projectId) return
    if (!await navigateSelection(()=>chooseProject(location)) || project.value?.id!==request.projectId) return
  }
  if (!await navigateSelection(()=>chooseSession(result.session)) || session.value?.id!==result.session.id) return
  if (!await navigateSelection(()=>chooseRun(result.attempt))) return
  const version=selectionVersion()
  try {await Promise.all([loadSessions(0),loadRuns(0)])} catch(reason) {if(version===selectionVersion())report(reason)}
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
  const startedAt = selectionVersion()
  // Selection changes before its reads finish. A later user navigation must keep ownership
  // of the view even though the earlier submission has already been durably confirmed.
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
  if (!result || disposed || startedAt !== selectionVersion()) return
  if (project.value?.id !== request.projectId || session.value?.id !== request.sessionId) {
    const version = selectionVersion()
    const location = await action(async () => ({
      project:await get<Project>('/projects/'+encodeURIComponent(request.projectId)),
      session:await get<Session>('/sessions/'+encodeURIComponent(request.sessionId))
    }))
    if (!location || disposed || version !== selectionVersion() || location.project.id !== request.projectId
      || location.session.id !== request.sessionId || location.session.projectId !== request.projectId) return
    if (!await navigateSelection(() => chooseProject(location.project)) || project.value?.id !== request.projectId) return
    if (!await navigateSelection(() => chooseSession(location.session)) || project.value?.id !== request.projectId
      || session.value?.id !== request.sessionId) return
  }
  if (!await navigateSelection(() => chooseRun(result.run)) || project.value?.id !== request.projectId
    || session.value?.id !== request.sessionId || selected.value?.run.id !== result.run.run.id) return
  acceptHarnessContext(result.context); showHarness.value = false
  const version = selectionVersion()
  try { await loadRuns(0) } catch(reason) { if (!disposed && version === selectionVersion()) report(reason) }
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
onMounted(() => { void refresh(); timer = setInterval(() => void tick(), 1500); window.addEventListener('resize',measureWorkspace);document.addEventListener('click',dismissProjectTools);window.addEventListener('keydown',workspaceKey) })
onUnmounted(() => { disposed = true; closeStream(); if(timer) clearInterval(timer); window.removeEventListener('resize',measureWorkspace);document.removeEventListener('click',dismissProjectTools);window.removeEventListener('keydown',workspaceKey) })
</script>

<template>
  <div class="app desktop-workspace" :class="{'sidebar-collapsed':!sidebarOpen,'inspector-collapsed':!inspectorOpen,'inspector-overlay':inspectorOverlay,'has-management':!!managementView}" :style="{'--sidebar-width':sidebarWidth+'px','--inspector-width':inspectorWidth+'px'}">
    <a class="skip-link" href="#main-content">{{t('skipContent')}}</a>
    <header class="topbar workspace-topbar">
      <div class="brand"><img class="brand-icon" :src="brandIcon" width="30" height="30" alt=""><h1>EX Pilot</h1><span class="product-channel">PREVIEW</span></div>
      <div class="window-context"><span v-if="project">{{project.name}}</span><span v-else>{{t('workspaceLocal')}}</span></div>
      <div class="top-tools">
        <button class="icon-button workspace-find-trigger" data-testid="open-workspace-finder" :disabled="!finderAvailable" :aria-label="t('finderTitle')" :title="finderAvailable?t('finderTitle')+' · Ctrl/⌘+K':t('finderWorkspaceOnly')" aria-haspopup="dialog" @click="openFinder"><WorkspaceIcon name="search" /></button>
        <div v-if="project" ref="projectToolsElement" class="project-tools-menu">
          <button ref="projectToolsButton" class="project-tools-trigger" data-testid="open-project-tools" :aria-label="t('workspaceTools')" :title="t('workspaceTools')+' · Ctrl/⌘+Shift+P'" :aria-expanded="projectToolsOpen" @click="toggleProjectTools" @keydown.down.prevent="focusProjectTools"><WorkspaceIcon name="workflow" :size="16" /><span>{{t('workspaceTools')}}</span><WorkspaceIcon name="down" :size="12" /></button>
          <template v-if="projectToolsOpen">
        <nav class="workspace-nav" data-testid="project-tools-menu" :aria-label="t('workspaceTools')" @keydown="moveNavigationFocus($event,'button:not(:disabled)',true)">
          <button :class="{active:!managementView&&projectView==='chat'}" @click="openProjectView('chat')"><WorkspaceIcon name="chat" /><span>{{t('workspaceChat')}}</span></button>
          <button :disabled="!project||busy" :class="{active:showCollaboration}" @click="showCollaboration=true; projectToolsOpen=false; closeMobileSidebar()"><WorkspaceIcon name="agents" /><span>{{t('collaborationTitle')}}</span></button>
          <button :disabled="!project||busy" :class="{active:!managementView&&projectView==='workflows'}" @click="openProjectView('workflows')"><WorkspaceIcon name="workflow" /><span>{{t('workflows')}}</span></button>
          <button :disabled="!project||busy" :class="{active:!managementView&&projectView==='engineering'}" @click="openProjectView('engineering')"><WorkspaceIcon name="terminal" /><span>{{t('workspaceViewEngineering')}}</span></button>
          <button :disabled="!project||busy" :class="{active:showHarness}" @click="showHarness=true; projectToolsOpen=false; closeMobileSidebar()"><WorkspaceIcon name="memory" /><span>{{t('harnessTitle')}}</span></button>
          <button :disabled="!project||busy" :class="{active:!managementView&&projectView==='workspace'}" @click="openProjectView('workspace')"><WorkspaceIcon name="folder" /><span>{{t('workspaceViewWorkspace')}}</span><span v-if="guard" class="attention-dot"></span></button>
          <button :disabled="!project||busy" :class="{active:!managementView&&projectView==='files'}" data-testid="open-workspace-files" @click="openProjectView('files')"><WorkspaceIcon name="file" /><span>{{t('workspaceFiles')}}</span></button>
          <button :disabled="!project||busy" :class="{active:!managementView&&projectView==='context'}" @click="openProjectView('context')"><WorkspaceIcon name="code" /><span>{{t('contextTitle')}}</span></button>
        </nav>
          </template>
        </div>
        <button class="icon-button" :aria-label="t('workspaceSidebar')" :title="t('workspaceSidebar')" :aria-expanded="sidebarOpen" @click="sidebarOpen=!sidebarOpen"><WorkspaceIcon name="sidebar" /></button>
        <button class="icon-button" :aria-label="t('refresh')" :title="t('refresh')" :disabled="loading||busy" @click="refresh"><WorkspaceIcon name="refresh" /></button>
        <button class="icon-button" data-testid="open-appearance" :aria-label="t('appearance')" :title="t('appearance')" aria-haspopup="dialog" @click="showAppearance=true"><WorkspaceIcon name="palette" /></button>
        <button class="icon-button" data-testid="open-settings" :aria-label="t('workspaceSettings')" :title="t('workspaceSettings')" :aria-pressed="isSettingsView" @click="managementView=isSettingsView?undefined:'appearance';closeMobileSidebar()"><WorkspaceIcon name="settings" /></button>
        <button class="icon-button" :aria-label="t('about')" :title="t('about')" aria-haspopup="dialog" @click="showAbout=true"><WorkspaceIcon name="info" /></button>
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
      <button v-if="sidebarOpen" class="sidebar-scrim" :aria-label="t('workspaceSidebar')" @click="sidebarOpen=false"></button>
      <aside class="sidebar" v-show="sidebarOpen" :aria-label="t('projects')">
        <div class="sidebar-scroll">
        <button class="side-find-trigger" :disabled="!finderAvailable" @click="openFinder"><WorkspaceIcon name="search" :size="16"/>{{t('finderTitle')}}</button>
        <section class="side-section">
          <div class="section-title"><h2>{{t('projects')}}</h2><button class="small" :disabled="busy" @click="openProjectCreation()">{{t('newProject')}}</button></div>
          <div v-if="projects.length" class="project-search"><WorkspaceIcon name="search" :size="15" /><input ref="projectSearchInput" v-model="projectSearch" :placeholder="t('workspaceSearch')" :aria-label="t('workspaceSearch')" @keydown.esc.stop="clearProjectSearch"><button v-if="projectSearch" type="button" class="search-clear" :aria-label="t('workspaceClearSearch')" @click="clearProjectSearch"><WorkspaceIcon name="close" :size="13" /></button></div>
          <p v-if="projects.length && !filteredProjects.length" class="muted empty">{{t('workspaceNoMatches')}}</p>
          <p v-if="!projects.length" class="muted empty">{{t('noItems')}}</p>
          <button v-for="p in filteredProjects" :key="p.id" class="nav-item" :class="{active:project?.id===p.id}" :aria-current="project?.id===p.id?'true':undefined" :disabled="busy" @click="chooseProject(p)">
            <WorkspaceIcon name="folder" class="nav-symbol" /><span class="nav-text"><b>{{p.name}}</b><small :title="p.workspace">{{p.workspace}}</small></span>
          </button>
          <div v-if="projectOffset>0||projects.length>=PAGE" class="pager"><button :disabled="busy || projectOffset===0" @click="pageProjects(Math.max(0,projectOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || projects.length<PAGE" @click="pageProjects(projectOffset+PAGE)">{{t('next')}}</button></div>
        </section>
        <section class="side-section">
          <div class="section-title"><h2>{{t('sessions')}}</h2><button class="small" :disabled="busy || !project" @click="openSessionCreation()">{{t('newSession')}}</button></div>
          <p v-if="!sessions.length" class="muted empty">{{project?t('noItems'):t('noProject')}}</p>
          <button v-for="s in sessions" :key="s.id" class="nav-item" :class="{active:session?.id===s.id}" :aria-current="session?.id===s.id?'true':undefined" :disabled="busy" @click="chooseSession(s)">
            <WorkspaceIcon name="chat" class="nav-symbol" /><span class="nav-text"><b>{{runtimeName(s.runtimeId)}} · {{short(s.id)}}</b><small>{{date(s.createdAt)}}</small></span>
          </button>
          <div v-if="sessionOffset>0||sessions.length>=PAGE" class="pager"><button :disabled="busy || sessionOffset===0" @click="pageSessions(Math.max(0,sessionOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || sessions.length<PAGE" @click="pageSessions(sessionOffset+PAGE)">{{t('next')}}</button></div>
        </section>
              <section class="side-section run-list" v-if="session">
                <div class="section-title"><h2>{{t('workspaceRunHistory')}}</h2><span class="muted">{{filteredRuns.length}} / {{runs.length}}</span></div>
                <template v-if="runs.length||taskSearch||taskFilter!=='all'">
                  <div class="project-search task-search"><WorkspaceIcon name="search" :size="15"/><input v-model="taskSearch" :aria-label="t('taskSearch')" :placeholder="t('taskSearch')" @keydown.esc.stop="taskSearch=''"/></div>
                  <div class="task-filters" role="group" :aria-label="t('taskFilter')"><button v-for="item in taskFilters" :key="item.id" type="button" :aria-pressed="taskFilter===item.id" @click="taskFilter=item.id">{{t(item.label)}}</button></div>
                  <p class="task-filter-scope">{{t('taskFilterScope')}}</p>
                </template>
                <p v-if="runs.length&&!filteredRuns.length" class="empty muted">{{t('taskNoMatches')}}</p>
                <button v-if="taskSearch||taskFilter!=='all'" class="task-filter-clear quiet" type="button" @click="taskSearch='';taskFilter='all'">{{t('taskClearFilters')}}</button>
                <p v-if="!runs.length" class="empty muted">{{t('workspaceNoRuns')}}</p>
                <button v-for="r in filteredRuns" :key="r.run.id" class="run-item" :class="{active:selected?.run.id===r.run.id}" :disabled="busy" @click="chooseRun(r)">
                  <span :class="['status-dot',r.run.state.toLowerCase()]"></span><span class="nav-text"><b>{{r.prompt}}</b><small>{{stateLabel(r.run.state)}} · {{short(r.run.id)}}</small><small>{{date(r.run.createdAt)}}</small></span>
                </button>
                <div v-if="runOffset>0||runs.length>=PAGE" class="pager"><button :disabled="busy || runOffset===0" @click="pageRuns(Math.max(0,runOffset-PAGE))">{{t('prev')}}</button><button :disabled="busy || runs.length<PAGE" @click="pageRuns(runOffset+PAGE)">{{t('next')}}</button></div>
              </section>

        </div>
        <div class="sidebar-bottom"><span class="service-indicator"><i :class="{online:!!system}"></i>{{system?t('workspaceConnected'):t('connecting')}}</span></div>
      </aside>
      <WorkspaceSplitter v-if="sidebarOpen" v-model="sidebarWidth" :min="216" :max="400" :reset="252" :label="t('workspaceSidebarWidth')" />
      <main id="main-content" class="workspace" tabindex="-1">
        <nav v-if="openTabs.length" ref="sessionTabsElement" class="session-tabs" :aria-label="t('workspaceTabs')" @keydown="moveNavigationFocus($event,'.session-tab-select:not(:disabled)')">
          <div v-for="tab in openTabs" :key="tab.session.id" class="session-tab" :class="{active:session?.id===tab.session.id&&!managementView}">
            <button class="session-tab-select" :disabled="busy" :aria-pressed="session?.id===tab.session.id&&!managementView" @click="activateTab(tab)"><WorkspaceIcon name="chat" :size="15" /><span>{{tab.project.name}}<small>{{runtimeName(tab.session.runtimeId)}} · {{short(tab.session.id)}}</small></span><span v-if="tabHasDraft(tab.session.id)" class="draft-dot" :title="t('workspaceDraft')"></span></button>
            <button class="tab-close" :disabled="busy" :aria-label="t('workspaceCloseTab')+' · '+tab.project.name+' · '+short(tab.session.id)" :title="t('workspaceCloseNote')" @click="closeTab(tab.session.id)"><WorkspaceIcon name="close" :size="13" /></button>
          </div>
          <button class="tab-new" :disabled="!project||busy" :aria-label="t('newSession')" :title="t('newSession')" @click="openSessionCreation()"><WorkspaceIcon name="plus" :size="16" /></button>
        </nav>
        <div v-if="managementView" class="management-page">
          <div v-if="isSettingsView" class="settings-header"><div><p class="eyebrow">EX PILOT</p><h2>{{t('workspaceSettings')}}</h2><p class="muted">{{t('workspaceSettingsNote')}}</p></div><button class="quiet" @click="managementView=undefined">{{t('workspaceBack')}}</button></div>
          <nav v-if="isSettingsView" class="settings-navigation" :aria-label="t('workspaceSettings')" @keydown="moveNavigationFocus($event)">
            <button v-for="item in settingsItems" :key="item.view" :class="{active:managementView===item.view}" :aria-current="managementView===item.view?'page':undefined" @click="managementView=item.view"><WorkspaceIcon :name="item.icon" :size="16" />{{t(item.label)}}</button>
          </nav>
          <section v-if="managementView==='appearance'" class="appearance-page">
            <div><h3>{{t('appearance')}}</h3><p class="muted">{{t('workspaceAppearanceNote')}}</p></div>
            <div class="theme-options"><button v-for="option in themeOptions" :key="option.value" class="theme-option" :class="{selected:theme===option.value}" :aria-pressed="theme===option.value" @click="theme=option.value"><span class="theme-sample" :data-preview-theme="option.value" aria-hidden="true"><i></i><span><b></b><em></em><em></em></span></span><span>{{t(option.value)}}<WorkspaceIcon v-if="theme===option.value" name="check" :size="16" /></span></button></div>
            <PreferenceControls />
            <div class="layout-preference"><div><h3>{{t('workspaceLayout')}}</h3><p class="muted">{{t('workspaceSidebarWidth')}} · {{t('workspaceInspectorWidth')}}</p></div><button @click="resetLayout">{{t('workspaceReset')}}</button></div>
          </section>
        <WorkbenchPanel v-if="showWorkbench" :parent-busy="busy" :has-project="!!project"  :initial-quick="quickSetupRequested" @close="showWorkbench=false" @changed="changedWorkbench" @use="useWorkbenchProfile" />
        <details v-if="showWorkbench" class="runtime-diagnostics runtimes">
          <summary>{{t('providerStatus')}}</summary>
          <label class="checkbox-label"><input type="checkbox" :checked="showSimulationRuntimes" @change="toggleSimulation">{{t('workspaceShowSimulation')}}</label>
          <div v-for="r in displayedRuntimes" :key="r.id" class="runtime-row"><span :class="['dot',r.available?'ok':'off']"></span><div><b>{{runtimeName(r.id)}}</b><small>{{r.available?(r.version||'—'):t('notAvailable')}}</small><small class="diagnostic">{{runtimeStatusMessage(r)}}</small><button v-if="!r.available&&conversationKinds.has(r.id)&&r.id!=='ex-agent-api'" class="quiet" type="button" @click="openAgentSetup">{{t('workbenchQuickAdd')}}</button><div class="capabilities" :aria-label="t('capabilities')"><span v-for="c in capabilities(r.id)" :key="c" class="pill">{{capabilityLabel(c)}}</span></div></div></div>
        </details>

        <HarnessPanel v-if="showHarness && project" :key="project.id" :project="project" :session="session" :runtime-label="session?runtimeName(session.runtimeId):''" :supported="harnessSupported" :can-execute="harnessCanExecute" :parent-busy="busy" :pending-execution="pendingExecution" @close="showHarness=false" @start="startHarness" />
        <CollaborationPanel v-if="showCollaboration && project" :key="project.id" :project="project" :session="session" :workbench="workbench" :runtimes="runtimes" :authorized="!!grant?.authorized" :guarded="!!guard" :parent-busy="busy" :pending-other="!!pendingSubmission||!!pendingFollowup||!!pendingHarness||!!workflowSubmission" :focus-id="workflowContext?.projectId===project.id?workflowContext.id:undefined" @close="showCollaboration=false" @selected="workflowContext=$event" @open-node="openCollaborationNode" @open-workspace="openCollaborationWorkspace" @open-planner="openCollaborationPlanner" @open-project="openCollaborationProject" />
        <TeamServicesPanel v-if="showTeams" :project="project" :parent-busy="busy" :t="t" @close="showTeams=false" />
        <RemoteAccessPanel v-if="showAccess" :project="project" :parent-busy="busy" :t="t" @close="showAccess=false" />
        <RemoteWorkersPanel v-if="showWorkers" :project="project" :authorized="!!grant?.authorized" :parent-busy="busy" :t="t" @close="showWorkers=false" @changed="refresh" @open-run="openRemoteRun" @create-session="createRemoteSession" />

        </div>
        <div v-show="!managementView" class="project-content">
          <section v-if="!project" class="welcome-screen">
            <img :src="brandIcon" width="72" height="72" alt=""><p class="eyebrow">EX PILOT WORKSPACE</p><h2>{{t('workspaceWelcome')}}</h2><p class="welcome-description">{{t('workspaceWelcomeNote')}}</p>
            <div class="welcome-actions"><button class="welcome-card" @click="openProjectCreation()"><WorkspaceIcon name="folder" :size="24" /><b>{{t('workspaceStart')}}</b><span>{{t('workspaceStartNote')}}</span><span class="welcome-action">{{t('newProject')}} <WorkspaceIcon name="chevron" :size="15" /></span></button><button class="welcome-card" @click="showWorkbench=true"><WorkspaceIcon name="code" :size="24" /><b>{{t('workspaceConfigure')}}</b><span>{{t('workspaceModelsNote')}}</span><span class="welcome-action">{{t('workspaceSettingsProviders')}} <WorkspaceIcon name="chevron" :size="15" /></span></button></div>
          </section>
          <template v-else>
          <div v-if="collaborationReturnProject" class="workflow-return notice"><span>{{collaborationReturnProject.name}}</span><button :disabled="busy" @click="returnToCollaboration">{{t('collaborationReturn')}}</button></div>
          <div v-else-if="workflowReturnProject && workflowReturnProject.id!==project.id" class="workflow-return notice"><span>{{workflowContext?.projectId===workflowReturnProject.id?workflowContext.name:workflowReturnProject.name}}</span><button :disabled="busy" @click="returnToWorkflow">{{t('workflowReturn')}}</button></div>

            <header class="project-head conversation-head"><div class="project-breadcrumb"><WorkspaceIcon name="folder" :size="17" /><h2>{{project.name}}</h2><span class="breadcrumb-separator">/</span><span>{{projectView==='chat'?t('workspaceChat'):projectView==='workflows'?t('workflows'):projectView==='engineering'?t('workspaceViewEngineering'):projectView==='context'?t('workspaceContext'):projectView==='files'?t('workspaceFiles'):t('workspaceViewWorkspace')}}</span></div>
              <nav class="project-quick-nav" :aria-label="t('workspaceQuickNavigation')" @keydown="moveNavigationFocus($event)">
                <button :class="{active:projectView==='chat'}" :aria-current="projectView==='chat'?'page':undefined" :aria-label="t('workspaceOpenChat')" @click="openProjectView('chat')"><WorkspaceIcon name="chat" :size="15"/><span>{{t('workspaceChat')}}</span></button>
                <button :class="{active:projectView==='files'}" :aria-current="projectView==='files'?'page':undefined" :aria-label="t('workspaceOpenFiles')" @click="openProjectView('files')"><WorkspaceIcon name="file" :size="15"/><span>{{t('workspaceFiles')}}</span></button>
              </nav>
              <div class="actions"><button class="scope-chip" :class="{authorized:grant?.authorized}" :disabled="busy" @click="openProjectView('workspace')"><WorkspaceIcon name="shield" :size="14" />{{grant?.authorized?t('authorized'):t('notAuthorized')}}</button><button v-if="projectView==='chat'" class="icon-button" :aria-label="t('workspaceInspector')" :title="t('workspaceInspector')" :aria-expanded="inspectorOpen" @click="inspectorOpen=!inspectorOpen"><WorkspaceIcon name="details" /></button></div></header>
            <div v-show="projectView==='workspace'" class="project-page workspace-project-page">
          <section class="project-head workspace-access-head">
            <div><h2>{{project.name}}</h2><code>{{project.workspace}}</code></div>
            <div class="actions"><button :disabled="busy" @click="showWorkers=true">{{t('remoteManageBinding')}}</button><span :class="['pill',grant?.authorized?'success':'neutral']">{{grant?.authorized?t('authorized'):grant?t('notAuthorized'):t('unknown')}}</span>
              <button v-if="grant && !grant.authorized" :disabled="busy" @click="showGrant=!showGrant;confirmPath=showGrant?project.workspace:''">{{t('authorize')}}</button>
              <button v-if="grant?.authorized" :disabled="busy" @click="revoke">{{t('revoke')}}</button>
            </div>
          </section>
          <form v-if="showGrant" class="notice form-stack" @submit.prevent="authorize">
            <p>{{t('workspaceGrantReview')}}</p><label>{{t('confirmPath')}}<code>{{project.workspace}}</code><input v-model="confirmPath" autocomplete="off" :placeholder="t('workspace')"></label>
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

            </div>
            <div v-if="projectView==='files'" class="project-page file-review-page">
              <WorkspaceFilesPanel :key="project.id" :project="project" :authorized="!!grant?.authorized" :guarded="!!guard||pendingExecution" @open-authorization="openProjectView('workspace')" />
            </div>
            <div v-show="projectView==='context'" class="project-page">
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
<section v-if="!grant?.authorized" class="empty-state"><WorkspaceIcon name="shield" :size="32" /><h2>{{t('notAuthorized')}}</h2><button @click="openProjectView('workspace')">{{t('workspaceScope')}}</button></section>
            </div>
            <div v-show="projectView==='workflows'" class="project-page">          <WorkflowPanel :key="project.id" :project="project" :authorized="!!grant?.authorized" :parent-busy="busy||pendingOutsideWorkflow" :t="t" :focus-id="workflowContext?.projectId===project.id?workflowContext.id:undefined" @selected="workflowContext=$event" @open-node="openWorkflowNode" @open-workspace="openWorkflowWorkspace" @open-workflow="openWorkflow" /></div>
            <div v-show="projectView==='engineering'" class="project-page">          <EngineeringPanel :key="'engineering-'+project.id" :project="project" :authorized="!!grant?.authorized" :parent-busy="busy||pendingExecution" :t="t" /></div>
            <div v-show="projectView==='chat'" class="conversation-layout">
              <section class="conversation-main">
                <div v-if="!session" class="empty-state session-welcome"><WorkspaceIcon name="chat" :size="36" /><h2>{{t('workspaceReady')}}</h2><p>{{t('workspaceReadyNote')}}</p><AgentPicker :key="project.id" :runtimes="conversationRuntimes" :catalog="workbench" :disabled="pickerBlocked" @choose="chooseComposerRuntime" @configure="openAgentSetup" @manage="showWorkbench=true"/><button class="primary" :disabled="busy" @click="openSessionCreation()"><WorkspaceIcon name="plus" :size="16" />{{t('newSession')}}</button></div>
                <template v-else>
                  <div v-if="selected" class="conversation-toolbar"><span :class="['run-state',selected.run.state.toLowerCase()]"><i></i>{{stateLabel(selected.run.state)}}</span><span class="muted task-title">{{harnessUserPrompt??runUserPrompt??selected.prompt}}</span>                <div class="actions">
                  <button v-show="!terminal(selected.run.state)" :disabled="busy || terminal(selected.run.state) || !!selected.cancellationRequestedAt || (selected.run.state==='PAUSED' && guard?.runId===selected.run.id)" @click="cancelRun">{{t('cancelRun')}}</button>
                  <button v-show="['FAILED','CANCELED','PAUSED'].includes(selected.run.state)" :disabled="busy || isWorkflowRun || isEngineeringSession || pendingExecution || !['FAILED','CANCELED','PAUSED'].includes(selected.run.state) || !!guard" @click="retry">{{t('retry')}}</button>
                  <button v-if="canResume" v-show="['RUNNING','WAITING_APPROVAL'].includes(selected.run.state)" :disabled="busy || !['RUNNING','WAITING_APPROVAL'].includes(selected.run.state) || !!selected.cancellationRequestedAt || !!checkpoint?.pauseRequested" @click="pauseRun">{{t('pauseAtCheckpoint')}}</button>
                </div>
</div>
                  <div v-if="pendingApprovalCount" class="approval-attention" role="status">
                    <WorkspaceIcon name="shield" :size="18"/><span><b>{{t('workspacePendingApprovals')}}</b><small>{{pendingApprovalCount}} {{t('workspaceApprovalRequests')}}</small></span>
                    <button type="button" @click="reviewPendingApprovals">{{t('workspaceShowApprovals')}}<WorkspaceIcon name="down" :size="14"/></button>
                  </div>
                  <div class="conversation-scroll" ref="conversationScroll" @scroll="onConversationScroll">
                    <section v-if="!selected" class="empty-state prompt-welcome"><img :src="brandIcon" width="52" height="52" alt=""><h2>{{t('workspacePromptTitle')}}</h2><p>{{t('workspacePromptNote')}}</p><div class="prompt-suggestions"><button @click="useSuggestion('workspaceReviewPrompt')"><WorkspaceIcon name="search" :size="18" />{{t('workspaceReview')}}</button><button @click="useSuggestion('workspaceFixPrompt')"><WorkspaceIcon name="code" :size="18" />{{t('workspaceFix')}}</button><button @click="useSuggestion('workspacePlanPrompt')"><WorkspaceIcon name="workflow" :size="18" />{{t('workspacePlan')}}</button></div><p v-if="session.runtimeId==='stub'" class="simulation-note">{{t('stubNote')}}</p></section>
                    <template v-else>
                <ChatTranscript v-if="!isEngineeringSession" :key="selected.run.id" :run-id="selected.run.id" :session-id="selected.run.sessionId" :cancellation-requested="!!selected.cancellationRequestedAt" :events="history ?? transcriptEvents" :prompt="harnessUserPrompt ?? runUserPrompt ?? selected.prompt" :state="selected.run.state" :windowed="!!history || transcriptWindowed" />                <section v-if="approvals.length" ref="approvalSection" class="detail-section approval-section" tabindex="-1" :aria-label="t('approvals')">
                  <div class="section-title"><h3>{{t('approvals')}}</h3><span>{{approvals.length}}</span></div>
                  <article v-for="a in approvals" :key="a.id" class="approval" :data-status="a.status" tabindex="-1">
                    <div class="approval-heading"><WorkspaceIcon name="shield" :size="17"/><span class="pill neutral">{{stateLabel(a.status)}}</span></div><pre>{{a.description}}</pre>
                    <div v-if="a.status==='PENDING'" class="actions"><button class="primary" :disabled="busy" @click="decide(a,true)">{{t('approve')}}</button><button :disabled="busy" @click="decide(a,false)">{{t('deny')}}</button></div>
                  </article>
                </section>
                <section v-if="!isEngineeringSession && !isWorkflowRun && conversationKinds.has(selectedBaseRuntime ?? '')" class="detail-section">
                  <button :disabled="busy || pendingExecution || selected.run.state!=='SUCCEEDED' || !!guard" @click="prepareFollowup()">{{t('chatFollowup')}}</button>
                  <form v-if="followupContext" class="chat-followup form-stack" @submit.prevent="submitFollowup">
                    <h3>{{t('chatContext')}}</h3><p class="muted">{{t('chatContextNote')}}</p>
                    <pre class="chat-followup-context">{{followupContext.context}}</pre><span class="muted">{{followupContext.characterCount}} {{t('chatContextChars')}}</span>
                    <details><summary>{{t('chatContextHash')}}</summary><code class="hash">{{followupContext.sha256}}</code></details>
                    <label>{{t('workbenchModel')}}<select v-model="followupRuntime" required @change="followupReviewed=false" :disabled="busy || !!pendingFollowup"><option value="" disabled>{{t('workbenchSelectModel')}}</option><option v-for="item in conversationRuntimes" :key="item.id" :value="item.id">{{runtimeName(item.id)}}</option></select></label>
                    <label>{{t('chatFollowupPrompt')}}<textarea v-model="followupPrompt" rows="4" maxlength="16384" required :disabled="busy || !!pendingFollowup"></textarea></label>
                    <label class="checkbox-label"><input v-model="followupReviewed" type="checkbox" :disabled="busy || !!pendingFollowup">{{t('chatFollowupReviewed')}}</label>
                    <div class="actions"><button class="primary" :disabled="busy || pendingExecution || !followupReviewed || !followupPrompt.trim() || !followupRuntime">{{t('chatFollowupSend')}}</button><button type="button" :disabled="busy" @click="followupContext=undefined;switchModel=false;switchRuntime=''">{{t('cancel')}}</button></div>
                  </form>
                </section>

                    </template>
                  </div>
                  <button v-if="selected&&!atConversationEnd" class="jump-latest" @click="jumpToLatest"><WorkspaceIcon name="down" :size="14" />{{t('workspaceReturnLatest')}}</button>
                  <div v-if="guard&&(!selected||guard.runId!==selected.run.id)" class="composer-guard"><WorkspaceIcon name="shield" :size="15" /><span>{{t('guard')}}</span><button class="quiet" @click="openProjectView('workspace')">{{t('workspaceScope')}}</button></div>
            <section class="composer" :class="{'composer-empty':!selected}">
              <div class="composer-agent"><WorkspaceIcon name="code" :size="16" /><b>{{session.runtimeId==='stub'?t('workspaceSimulation'):runtimeName(session.runtimeId)}}</b><span v-if="selectedProfile" class="muted">{{selectedProfile.model}}</span><span class="composer-policy">{{selectedProfile ? t(selectedProfile.approvalPolicy==='AUTO_READ'?'workbenchAutoRead':selectedProfile.approvalPolicy==='READ_ONLY'?'workbenchReadOnly':'workbenchAsk') : t('workbenchAsk')}}</span></div>
              <div class="composer-selection"><AgentPicker v-if="session.runtimeId!=='remote'" :key="session.id" :current-runtime="session.runtimeId" :pending-runtime="switchModel?followupRuntime:undefined" :runtimes="conversationRuntimes" :catalog="workbench" :disabled="pickerBlocked" @choose="chooseComposerRuntime" @configure="openAgentSetup" @manage="showWorkbench=true"/></div>
              <details class="composer-runtime-details"><summary>{{t('workspaceRuntimeDetails')}}</summary>
              <p v-if="isEngineeringSession" class="notice engineering-session-note">{{t('engineeringSessionNote')}} <button type="button" @click="projectView='engineering'">{{t('engineeringOpenControls')}}</button></p>
              <p v-else class="muted">{{session.runtimeId==='stub'?t('stubNote'):selectedBaseRuntime==='codex'?t('codexNote'):selectedBaseRuntime==='native-api'?t('nativeNote'):session.runtimeId==='ex-agent-api'?t('exAgentNote'):session.runtimeId==='remote'?t('remoteNote'):t('externalNote')}}</p>
              <div v-if="selectedProfile" class="chat-profile"><b>{{selectedProfile.name}} · {{selectedProfile.model}}</b><p>{{t('workbenchPolicy')}}: {{t(selectedProfile.approvalPolicy==='AUTO_READ'?'workbenchAutoRead':selectedProfile.approvalPolicy==='READ_ONLY'?'workbenchReadOnly':'workbenchAsk')}}</p><p class="muted">{{t('chatProfileNote')}}</p><details><summary>{{t('workbenchIdentity')}}</summary><code>{{session.runtimeId}}</code></details></div>
              <div class="capabilities" :aria-label="t('capabilities')"><span v-for="c in capabilities(session.runtimeId)" :key="c" class="pill">{{capabilityLabel(c)}}</span></div>
              </details>
              <form v-if="!isEngineeringSession" @submit.prevent="submitRun">
                <textarea ref="promptInput" v-model="prompt" @keydown="composerKey" :aria-label="t('prompt')" :placeholder="t('prompt')" rows="3" maxlength="16384" required :disabled="busy || pendingExecution || (switchModel&&!!followupContext)"></textarea>
                <ImageInputCards v-if="taskImages.length" :items="taskImages" draft :disabled="busy||pendingExecution" @remove="removeTaskImage"/>
                <div v-if="sendBlockReason" class="composer-block-note" role="status">
                  <span>{{t(sendBlockReason)}}</span><button v-if="sendBlockReason==='workspaceSendUnauthorized'||sendBlockReason==='workspaceSendGuard'" type="button" class="quiet" :disabled="busy" @click="openComposerAuthorization">{{t(sendBlockReason==='workspaceSendUnauthorized'?'authorize':'workspaceScope')}}</button>
                </div>
                <div class="composer-bottom">
                  <div class="composer-input-tools">
                  <SessionAttachments :key="session.id" :session-id="session.id" :disabled="busy || pendingExecution || (switchModel&&!!followupContext)" :allow-task-images="allowTaskImages" :task-images="taskImages" @update:task-images="updateTaskImages" @import-document="importStoredDocument"/>

                  <ComposerTextImport ref="documentImporter" :key="session.id" v-model="prompt" :session-id="session.id" :image-references="imageReferences(taskImages)" :disabled="busy || pendingExecution || (switchModel&&!!followupContext)"/>
                  </div>
                  <div class="composer-submit-tools">
                  <span v-if="prompt.length>=12288" class="composer-length" :class="{warning:prompt.length>=16000}" role="status">{{prompt.length.toLocaleString()}} / 16,384</span>
                  <span class="composer-shortcut">{{t('workspaceShortcut')}}</span>
                  <label v-if="session.runtimeId==='stub'" class="inline-label">{{t('scenario')}}<select v-model="scenario"><option value="normal">{{t('normal')}}</option><option value="approval">{{t('approval')}}</option><option value="wait">{{t('wait')}}</option></select></label>
                  <button class="primary" :disabled="!canSubmitComposer"><WorkspaceIcon name="send" :size="16" />{{t('startRun')}}</button>
                  </div>
                </div>
              </form>
            </section>

                </template>
              </section>
              <WorkspaceSplitter v-if="inspectorOpen" v-model="inspectorWidth" :min="280" :max="520" :reset="344" :reverse="true" :label="t('workspaceInspectorWidth')" />
              <aside v-show="inspectorOpen" class="execution-inspector" :aria-label="t('workspaceExecution')">
                <div class="inspector-header"><b>{{t('workspaceExecution')}}</b><button class="icon-button" :aria-label="t('workspaceInspector')" @click="inspectorOpen=false"><WorkspaceIcon name="close" :size="16" /></button></div>
                <nav class="inspector-tabs" :aria-label="t('workspaceDetails')" @keydown="moveNavigationFocus($event)"><button v-for="tab in inspectorTabs" :key="tab.id" :class="{active:inspectorTab===tab.id}" :aria-current="inspectorTab===tab.id?'page':undefined" @click="inspectorTab=tab.id"><WorkspaceIcon :name="tab.icon" :size="14" />{{t(tab.label)}}<small v-if="tab.id==='artifacts'&&artifacts.length">{{artifacts.length}}</small></button></nav>
                <section v-if="selected&&session" class="run-detail">
                  <div class="section-title"><h2>{{t('runDetails')}}</h2><span :class="['pill',selected.run.state.toLowerCase()]">{{stateLabel(selected.run.state)}}</span></div>
                  <div v-show="inspectorTab==='overview'" class="inspector-overview">
                    <div class="detail-meta"><code>{{selected.run.id}}</code><span>{{date(selected.run.createdAt)}}</span></div>
                <RunUsagePanel v-if="!isEngineeringSession" :key="selected.run.id" :run-id="selected.run.id" :state="selected.run.state" @source="openRemoteRun" @loaded="runUserPrompt=$event.userPrompt ?? undefined" />                <HarnessRunPanel v-if="!isEngineeringSession && session.runtimeId!=='remote'" :key="'harness-'+selected.run.id" :run-id="selected.run.id" :artifacts="artifacts" :native="selectedBaseRuntime==='native-api'" @context="acceptHarnessContext" />                <details v-if="runUserPrompt!==undefined || harnessUserPrompt!==undefined" class="detail-section"><summary>{{t('chatFullInput')}}</summary><pre class="chat-followup-context">{{selected.prompt}}</pre></details>                <p v-if="isWorkflowRun" class="notice">{{t('workflowRecoveryNote')}}</p>
                <div v-if="selected.previousRunId" class="muted">↳ {{selected.previousRunId}}</div>
                <div v-if="selected.cancellationRequestedAt && !terminal(selected.run.state)" class="notice">{{t('cancellation')}}</div>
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

                  </div>
                  <div v-show="inspectorTab==='activity'" class="inspector-activity">                <section class="detail-section">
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
</div>
                  <div v-show="inspectorTab==='artifacts'" class="inspector-artifacts">                <section class="detail-section">
                  <div class="section-title"><h3>{{t('artifacts')}}</h3><span>{{artifacts.length}}</span></div>
                  <p class="muted">{{t('artifactNote')}}</p>
                  <p v-if="!artifacts.length" class="muted empty">{{t('noItems')}}</p>
                  <button v-for="a in artifacts" :key="a.id" class="artifact" @click="inspect(a)"><span class="nav-text"><b>{{a.name}}</b><small>{{a.provenance}} · {{a.byteCount}} B {{a.truncated?' · '+t('truncated'):''}}</small></span><span>{{t('inspect')}}</span></button>
                  <div v-if="artifact" class="artifact-preview"><div class="section-title"><b>{{artifact.name}}</b><button @click="artifact=undefined; content=''">{{t('close')}}</button></div><code class="hash">SHA-256: {{artifact.sha256}}</code><pre>{{content}}</pre></div>
                </section>
</div>
                </section>
                <div v-else class="empty-state inspector-empty"><WorkspaceIcon name="activity" :size="28" /><h3>{{t('workspaceNoSelection')}}</h3><p>{{t('workspaceNoSelectionNote')}}</p></div>
              </aside>
            </div>
          </template>
        </div>
      </main>
    </div>
    <CreationDialog v-if="showProject" :title="t('newProject')" :busy="busy||choosingFolder" @close="closeProjectCreation">
      <form class="form-stack" @submit.prevent="createProject">
        <p class="muted">{{t('workspaceCreateProjectNote')}}</p><p v-if="error" class="creation-error" role="alert">{{error}}</p>
        <template v-if="canChooseNative">
          <button type="button" class="folder-picker" :disabled="busy||choosingFolder" @click="pickProjectFolder"><WorkspaceIcon name="folder" :size="22" /><span>{{choosingFolder?t('busy'):t('workspaceChooseFolder')}}<small v-if="workspace">{{workspace}}</small></span><WorkspaceIcon name="chevron" :size="16" /></button>
          <button type="button" class="quiet manual-path-toggle" :disabled="busy||choosingFolder" @click="manualPath=!manualPath">{{t('workspaceManualPath')}}</button>
          <p v-if="folderError" role="alert" class="muted">{{folderError}}</p>
        </template>
        <label v-if="manualPath">{{t('workspace')}}<input v-model="workspace" :placeholder="t('workspace')" maxlength="4096" required spellcheck="false"></label>
        <label>{{t('projectName')}}<input v-model="name" :placeholder="t('projectName')" maxlength="256" required></label>
        <div class="actions"><button type="button" :disabled="busy||choosingFolder" @click="closeProjectCreation">{{t('cancel')}}</button><button class="primary" :disabled="busy||choosingFolder||!name.trim()||!workspace.trim()">{{t('create')}}</button></div>
      </form>
    </CreationDialog>
    <CreationDialog v-if="project&&showSession" :title="t('newSession')" :busy="busy" @close="showSession=false">
      <form class="form-stack" @submit.prevent="createSession">
        <p class="muted">{{project.name}}</p><p v-if="error" class="creation-error" role="alert">{{error}}</p>
        <label>{{t('runtime')}}<select v-model="runtime" required autofocus><option value="" disabled>{{t('workspaceChooseAgent')}}</option><option v-for="r in sessionChoices" :key="r.id" :value="r.id">{{r.id==='stub'?t('workspaceSimulation'):runtimeName(r.id)}}</option></select></label>
        <label class="checkbox-label"><input type="checkbox" :checked="showSimulationRuntimes" @change="toggleSimulation">{{t('workspaceShowSimulation')}}</label>
        <p v-if="!sessionChoices.length" class="muted">{{t('workspaceAgentSetupHint')}}</p>
        <button type="button" class="quiet" :disabled="busy" @click="showSession=false;openAgentSetup()">{{t('workspaceConfigure')}}</button>
        <div class="actions"><button type="button" :disabled="busy" @click="showSession=false">{{t('cancel')}}</button><button class="primary" :disabled="busy||!sessionChoices.some(r=>r.id===runtime)">{{t('create')}}</button></div>
      </form>
    </CreationDialog>
    <WorkspaceFinder v-if="showFinder" :items="finderItems" @close="showFinder=false" @select="selectFinder" />
    <AboutDialog v-if="showAbout" @close="showAbout=false" />
    <AppearanceDialog v-if="showAppearance" @close="showAppearance=false" />
    <footer><span>EX Pilot <span class="footer-version">{{system?.version??''}}</span></span><span>{{busy?t('busy'):t('workspaceLocal')}}</span></footer>
  </div>
</template>
