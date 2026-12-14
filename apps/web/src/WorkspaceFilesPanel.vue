<script setup lang="ts">
import {computed,onBeforeUnmount,ref,watch} from 'vue'
import {get,post,ApiError,saveWorkspaceText,type Project} from './api'
import CreationDialog from './CreationDialog.vue'
import {usePreferences,type MessageKey} from './preferences'
import WorkspaceIcon from './WorkspaceIcon.vue'
import {compareLines} from './workspaceDiff'
type Entry={name:string;type:'directory'|'file'}
type Directory={path:string;entries:Entry[];truncated:boolean;revision:string;empty:boolean;manageable:boolean;nativeDirectoryOperations:boolean}
type Revision={present:boolean;mode:string;content:string}
type FileText=Revision&{path:string;bytes:number;modified:number;revision:string;editable:boolean}
type Change={path:string;index:string;working:string}
type Changes={head:string;changes:Change[];truncated:boolean}
type Diff={path:string;head:string;committed:Revision;staged:Revision;working:FileText;reviewRevision:string;indexEditable:boolean}
type Comparison='all'|'staged'|'unstaged'
const props=defineProps<{project:Project;authorized:boolean;guarded?:boolean}>()
const emit=defineEmits<{openAuthorization:[]}>()
const {t}=usePreferences()
const mode=ref<'files'|'changes'>('files'),directory=ref('.'),filter=ref(''),list=ref<Directory>(),changes=ref<Changes>()
const selected=ref(''),text=ref<FileText>(),diff=ref<Diff>(),comparison=ref<Comparison>('all')
const navigationBusy=ref(false),detailBusy=ref(false),navigationError=ref(''),detailError=ref(''),copyStatus=ref('')
const sideBySide=ref(false),wrap=ref(false)
type IndexOperation='stage'|'unstage'
const indexReview=ref<{operation:IndexOperation;path:string;reviewRevision:string}>(),indexBusy=ref(false),indexError=ref(''),indexUnconfirmed=ref(false),indexStatus=ref('')
let indexEpoch=0
function sameRevision(a:Revision,b:Revision){return a.present===b.present&&a.mode===b.mode&&a.content===b.content}
const canStage=computed(()=>!!diff.value?.indexEditable&&!sameRevision(diff.value.staged,diff.value.working))
const canUnstage=computed(()=>!!diff.value?.indexEditable&&!sameRevision(diff.value.committed,diff.value.staged))
const indexTitle=computed<MessageKey>(()=>indexReview.value?.operation==='unstage'?'fileGitUnstage':'fileGitStage')
function resetIndexReview(){
  ++indexEpoch;indexReview.value=undefined;indexBusy.value=false;indexError.value='';indexUnconfirmed.value=false
}
function beginIndexReview(operation:IndexOperation){
  const current=diff.value
  if(!current||!props.authorized||props.guarded||indexBusy.value||detailBusy.value||navigationBusy.value||
      !(operation==='stage'?canStage.value:canUnstage.value))return
  resetIndexReview();indexStatus.value=''
  indexReview.value={operation,path:current.path,reviewRevision:current.reviewRevision}
}
function closeIndexReview(){
  if(indexBusy.value)return
  const shouldRefresh=indexUnconfirmed.value
  resetIndexReview()
  if(shouldRefresh)refresh()
}
async function submitIndexReview(){
  const review=indexReview.value
  if(!review||!props.authorized||props.guarded||indexBusy.value||indexUnconfirmed.value||diff.value?.reviewRevision!==review.reviewRevision)return
  const projectId=props.project.id,epoch=++indexEpoch
  indexBusy.value=true;indexError.value='';indexStatus.value=''
  try{
    const result=await post<Diff>('/projects/'+encodeURIComponent(projectId)+'/files/git/index',review)
    if(epoch!==indexEpoch||props.project.id!==projectId||!props.authorized)return
    if(result.path!==review.path||!/^[a-f0-9]{64}$/.test(result.reviewRevision))throw new Error(t('fileGitUnconfirmed'))
    resetIndexReview()
    diff.value=result;comparison.value=review.operation==='stage'?'staged':'unstaged'
    indexStatus.value=t(review.operation==='stage'?'fileGitStagedDone':'fileGitUnstagedDone')
    void loadNavigation()
  }catch(error){
    if(epoch!==indexEpoch)return
    indexUnconfirmed.value=true;indexError.value=t('fileGitUnconfirmed')+' '+errorMessage(error)
  }finally{if(epoch===indexEpoch)indexBusy.value=false}
}
const editSource=ref<FileText>(),draft=ref(''),saving=ref(false),saveError=ref(''),saveNeedsReload=ref(false),editCopyStatus=ref('')
type FileOperation='create'|'copy'|'delete-file'|'delete-directory'|'create-directory'|'rename-file'|'rename-directory'
type OperationReview={operation:FileOperation;directory:string;directoryRevision:string;source?:string;sourceRevision?:string;path?:string;revision?:string}
const operation=ref<OperationReview>(),operationName=ref(''),operationConfirmation=ref(''),operationBusy=ref(false),operationError=ref(''),operationUnconfirmed=ref(false),operationStatus=ref('')
let operationEpoch=0
const operationTitle=computed<MessageKey>(()=>{
  const labels:Record<FileOperation,MessageKey>={'create':'fileManageNew','copy':'fileManageCopy','delete-file':'fileManageDeleteFile','delete-directory':'fileManageDeleteFolder','create-directory':'fileManageNewFolder','rename-file':'fileManageRenameFile','rename-directory':'fileManageRenameFolder'}
  return operation.value?labels[operation.value.operation]:'fileManageNew'
})
const renaming=computed(()=>!!operation.value?.operation.startsWith('rename-'))
const operationNote=computed<MessageKey>(()=>renaming.value?'fileManageRenameNote':operation.value?.operation==='create-directory'?'fileManageNewFolderNote':operation.value?.operation==='copy'?'fileManageCopyNote':'fileManageNewNote')
const destructive=computed(()=>!!operation.value?.operation.startsWith('delete-'))
const operationValid=computed(()=>{
  const item=operation.value
  if(!item||operationUnconfirmed.value||operationBusy.value||!props.authorized||props.guarded)return false
  if(destructive.value)return operationConfirmation.value===item.path
  const name=operationName.value
  if(renaming.value&&name===item.path?.split('/').at(-1))return false
  return !!name.trim()&&name.length<=255&&!name.includes('/')&&!name.includes(String.fromCharCode(92))&&name!=='.'&&name!=='..'&&!name.endsWith('.')&&!name.endsWith(' ')
})
function resetOperation(){
  ++operationEpoch;operation.value=undefined;operationName.value='';operationConfirmation.value='';operationBusy.value=false;operationError.value='';operationUnconfirmed.value=false
}
function beginOperation(kind:FileOperation){
  const folder=list.value,source=text.value
  if(!props.authorized||props.guarded||!folder||mode.value!=='files'||folder.path!==directory.value||!folder.manageable||operationBusy.value)return
  if((kind==='copy'||kind==='delete-file'||kind==='rename-file')&&(!source||source.path!==selected.value))return
  if((kind==='delete-file'||kind==='rename-file')&&!source?.editable)return
  if((kind==='delete-directory'||kind==='rename-directory')&&(folder.path==='.'||!folder.empty))return
  if((kind==='create-directory'||kind.startsWith('rename-'))&&!folder.nativeDirectoryOperations)return
  resetOperation();operationStatus.value=''
  operation.value={operation:kind,directory:folder.path,directoryRevision:folder.revision,
    ...(kind==='copy'?{source:source!.path,sourceRevision:source!.revision}:{}),
    ...(kind==='delete-file'||kind==='rename-file'?{path:source!.path,revision:source!.revision}:{}),
    ...(kind==='delete-directory'||kind==='rename-directory'?{path:folder.path,revision:folder.revision}:{})}
  if(kind==='copy')operationName.value=source!.path.split('/').at(-1)??''
  else if(kind.startsWith('rename-'))operationName.value=operation.value.path!.split('/').at(-1)??''
}
function closeOperation(){
  if(operationBusy.value)return
  const refreshNeeded=operationUnconfirmed.value
  resetOperation()
  if(refreshNeeded)refresh()
}
async function submitOperation(){
  const item=operation.value
  if(!item||!operationValid.value)return
  const projectId=props.project.id,epoch=++operationEpoch
  const name=operationName.value
  const targetDirectory=item.operation==='rename-directory'?(item.directory.split('/').slice(0,-1).join('/')||'.'):item.directory
  const expected=destructive.value?item.path!:(targetDirectory==='.'?name:targetDirectory+'/'+name)
  const body=destructive.value?{operation:item.operation,path:item.path,revision:item.revision,confirmation:operationConfirmation.value}:
    renaming.value?{operation:item.operation,path:item.path,revision:item.revision,name}:
    {operation:item.operation,directory:item.directory,directoryRevision:item.directoryRevision,name,
      ...(item.operation==='copy'?{source:item.source,sourceRevision:item.sourceRevision}:{})}
  operationBusy.value=true;operationError.value='';operationStatus.value=''
  try{
    const result=await post<{operation:FileOperation;path:string}>('/projects/'+encodeURIComponent(projectId)+'/files/entries',body)
    if(epoch!==operationEpoch||props.project.id!==projectId||!props.authorized)return
    if(result.operation!==item.operation||result.path!==expected)throw new Error(t('fileManageUnconfirmed'))
    resetOperation();operationStatus.value=t('fileManageDone')
    if(item.operation==='delete-directory'){
      const segments=item.directory.split('/');segments.pop();navigate(segments.join('/')||'.')
    }else if(item.operation==='delete-file'){
      cancelDetail();void loadNavigation()
    }else if(item.operation==='create-directory'||item.operation==='rename-directory'){
      navigate(result.path)
    }else{
      void loadNavigation();void openFile(result.path)
    }
  }catch(error){
    if(epoch!==operationEpoch)return
    operationUnconfirmed.value=true;operationError.value=t('fileManageUnconfirmed')+' '+errorMessage(error)
  }finally{if(epoch===operationEpoch)operationBusy.value=false}
}
const maxTextBytes=256*1024
let editEpoch=0
function lineEnding(value:string):'lf'|'crlf'|'unsupported'{
  const remaining=value.replace(/\r\n/g,'')
  if(remaining.includes('\r')||(value.includes('\r\n')&&remaining.includes('\n')))return 'unsupported'
  return value.includes('\r\n')?'crlf':'lf'
}
const dirty=computed(()=>!!editSource.value&&draft.value!==editSource.value.content.replace(/\r\n/g,'\n'))
const saveContent=computed(()=>editSource.value&&lineEnding(editSource.value.content)==='crlf'?draft.value.replace(/\n/g,'\r\n'):draft.value)
const editBytes=computed(()=>new TextEncoder().encode(saveContent.value).byteLength)
const validText=computed(()=>editBytes.value<=maxTextBytes&&!saveContent.value.includes('\0')&&!/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?<![\uD800-\uDBFF])[\uDC00-\uDFFF]/.test(saveContent.value))
const editableText=computed(()=>!!text.value?.editable&&lineEnding(text.value.content)!=='unsupported')
function resetEditor(){
  ++editEpoch;editSource.value=undefined;draft.value='';saving.value=false;saveError.value='';saveNeedsReload.value=false;editCopyStatus.value=''
}
function beginEdit(){
  if(!text.value||!editableText.value||!props.authorized||props.guarded)return
  resetEditor();editSource.value={...text.value};draft.value=text.value.content.replace(/\r\n/g,'\n')
}
function discardEdit(){
  if(saving.value)return
  if(dirty.value&&!window.confirm(t('fileEditDiscard')))return
  resetEditor()
}
async function copyDraft(){
  try{await navigator.clipboard.writeText(saveContent.value);editCopyStatus.value=t('fileReviewCopied')}
  catch{editCopyStatus.value=t('fileReviewCopyFailed')}
}
async function reloadEdit(){
  const current=editSource.value
  if(!current||saving.value||!props.authorized)return
  if(dirty.value&&!window.confirm(t('fileEditDiscard')))return
  resetEditor()
  await openFile(current.path)
}
async function saveEdit(){
  const current=editSource.value
  if(!current||saving.value||!dirty.value||!validText.value||saveNeedsReload.value||!props.authorized||props.guarded)return
  const epoch=++editEpoch,projectId=props.project.id,content=saveContent.value
  saving.value=true;saveError.value='';editCopyStatus.value=''
  try{
    const result=await saveWorkspaceText<FileText>(projectId,current.path,current.revision,content)
    if(epoch!==editEpoch||props.project.id!==projectId||!props.authorized)return
    if(!result.present||result.path!==current.path||result.content!==content||!/^[a-f0-9]{64}$/.test(result.revision))
      throw new Error(t('fileEditUncertain'))
    text.value=result
    resetEditor()
    copyStatus.value=t('fileEditSaved')
    void loadNavigation()
  }catch(error){
    if(epoch!==editEpoch)return
    // The server may have committed the replacement before a response was lost.
    // Never automatically retry or discard the draft when the outcome is uncertain.
    saveNeedsReload.value=true
    saveError.value=(saveNeedsReload.value?t('fileEditRecheck')+' ':'')+errorMessage(error)
  }finally{if(epoch===editEpoch)saving.value=false}
}
function beforeUnload(event:BeforeUnloadEvent){
  if(dirty.value||saving.value||operationBusy.value||indexBusy.value){event.preventDefault();event.returnValue=''}
}
let nav:AbortController|undefined,detail:AbortController|undefined
const endpoint=computed(()=>'/projects/'+encodeURIComponent(props.project.id)+'/files')
const visibleEntries=computed(()=>list.value?.entries.filter(entry=>entry.name.toLocaleLowerCase().includes(filter.value.toLocaleLowerCase()))??[])
const visibleChanges=computed(()=>changes.value?.changes.filter(entry=>entry.path.toLocaleLowerCase().includes(filter.value.toLocaleLowerCase()))??[])
const crumbs=computed(()=>directory.value==='.'?[]:directory.value.split('/').map((name,i,all)=>({name,path:all.slice(0,i+1).join('/')})))
const pair=computed(()=>{
  const value=diff.value
  if(!value)return undefined
  if(comparison.value==='staged')return {before:value.committed,after:value.staged,left:'fileReviewHead',right:'fileReviewIndex'} as const
  if(comparison.value==='unstaged')return {before:value.staged,after:value.working,left:'fileReviewIndex',right:'fileReviewWorking'} as const
  return {before:value.committed,after:value.working,left:'fileReviewHead',right:'fileReviewWorking'} as const
})
const lines=computed(()=>pair.value?compareLines(pair.value.before.content,pair.value.after.content):undefined)
function errorMessage(error:unknown){return error instanceof Error?error.message:t('fileReviewUnavailable')}
function cancelDetail(){
  detail?.abort();detail=undefined;detailBusy.value=false
  selected.value='';text.value=undefined;diff.value=undefined;detailError.value='';copyStatus.value='';indexStatus.value=''
}
function clear(){
  resetEditor();resetOperation();resetIndexReview();operationStatus.value=''
  nav?.abort();nav=undefined;navigationBusy.value=false;list.value=undefined;changes.value=undefined;navigationError.value=''
  cancelDetail();filter.value=''
}
async function loadNavigation(){
  if(!props.authorized)return
  nav?.abort()
  const request=new AbortController(),url=endpoint.value,view=mode.value,path=directory.value
  nav=request;navigationBusy.value=true;navigationError.value=''
  list.value=undefined;changes.value=undefined
  try{
    if(view==='files'){
      const response=await get<Directory>(url+'?path='+encodeURIComponent(path),request.signal)
      if(nav===request&&props.authorized&&mode.value===view&&directory.value===path)list.value=response
    }else{
      const response=await get<Changes>(url+'/git/changes',request.signal)
      if(nav===request&&props.authorized&&mode.value===view)changes.value=response
    }
  }catch(error){
    if(nav===request&&!request.signal.aborted){navigationError.value=errorMessage(error);if(error instanceof ApiError&&error.status===403)cancelDetail()}
  }finally{if(nav===request){navigationBusy.value=false;nav=undefined}}
}
async function openFile(path:string,review=false){
  if(!props.authorized)return
  detail?.abort()
  const request=new AbortController(),url=endpoint.value
  detail=request;selected.value=path;detailBusy.value=true;detailError.value='';text.value=undefined;diff.value=undefined;copyStatus.value=''
  try{
    if(review){
      const response=await get<Diff>(url+'/git/diff?path='+encodeURIComponent(path),request.signal)
      if(detail===request&&props.authorized)diff.value=response
    }else{
      const response=await get<FileText>(url+'/text?path='+encodeURIComponent(path),request.signal)
      if(detail===request&&props.authorized)text.value=response
    }
  }catch(error){
    if(detail===request&&!request.signal.aborted){
      detailError.value=errorMessage(error)
      if(error instanceof ApiError&&error.status===403){
        nav?.abort();nav=undefined;navigationBusy.value=false;list.value=undefined;changes.value=undefined
      }
    }
  }
  finally{if(detail===request){detailBusy.value=false;detail=undefined}}
}
function navigate(path:string){directory.value=path;filter.value='';cancelDetail();void loadNavigation()}
function changeMode(value:'files'|'changes'){
  if(mode.value===value)return
  mode.value=value;filter.value='';cancelDetail();void loadNavigation()
}
function selectEntry(entry:Entry){const path=directory.value==='.'?entry.name:directory.value+'/'+entry.name;if(entry.type==='directory')navigate(path);else void openFile(path)}
function selectChange(entry:Change){
  comparison.value=entry.index!==' '&&entry.index!=='?'&&entry.working===' '?'staged':entry.index===' '||entry.index==='?'?'unstaged':'all'
  void openFile(entry.path,true)
}
function refresh(){
  const path=selected.value,review=!!diff.value||mode.value==='changes'
  void loadNavigation()
  if(path)void openFile(path,review)
}
function statusLabel(change:Change):string{
  if(change.index==='?'&&change.working==='?')return t('fileReviewUntracked')
  if(change.index==='U'||change.working==='U'||['AA','DD'].includes(change.index+change.working))return t('fileReviewUnmerged')
  const labels:Record<string,MessageKey>={A:'fileReviewAddedFile',M:'fileReviewModified',D:'fileReviewDeleted',T:'fileReviewTypeChanged'}
  const describe=(value:string)=>labels[value]?t(labels[value]):value
  return [change.index===' '?'':t('fileReviewIndex')+' · '+describe(change.index),change.working===' '?'':t('fileReviewWorking')+' · '+describe(change.working)].filter(Boolean).join(' / ')
}
function rowText(value:string){return value.replace(/\r?\n$/,'')}
async function copy(value:string){
  try{await navigator.clipboard.writeText(value);copyStatus.value=t('fileReviewCopied')}
  catch{copyStatus.value=t('fileReviewCopyFailed')}
}
watch(()=>[props.project.id,props.authorized] as const,()=>{
  clear();directory.value='.';mode.value='files';if(props.authorized)void loadNavigation()
},{immediate:true,flush:'sync'})
window.addEventListener('beforeunload',beforeUnload)
onBeforeUnmount(()=>{window.removeEventListener('beforeunload',beforeUnload);clear()})
</script>

<template>
<section class="file-review" data-testid="workspace-files-panel" :aria-label="t('fileReviewTitle')">
  <header class="file-review-header">
    <div><h2>{{t('fileReviewTitle')}}</h2><p class="muted">{{t('fileReviewIntro')}}</p></div>
    <span class="file-review-readonly"><WorkspaceIcon name="shield" :size="15"/>{{t('fileEditManual')}}</span>
  </header>
  <div v-if="!authorized" class="file-review-empty" role="status">
    <WorkspaceIcon name="shield" :size="28"/><p>{{t('fileReviewProtected')}}</p>
    <button class="primary" @click="emit('openAuthorization')">{{t('fileReviewAuthorization')}}</button>
  </div>
  <template v-else>
    <div class="file-review-grid">
      <aside class="file-review-nav">
        <div class="file-review-tabs" role="group" :aria-label="t('workspaceFiles')">
          <button :aria-pressed="mode==='files'" @click="changeMode('files')"><WorkspaceIcon name="folder" :size="16"/>{{t('fileReviewFiles')}}</button>
          <button :aria-pressed="mode==='changes'" @click="changeMode('changes')"><WorkspaceIcon name="code" :size="16"/>{{t('fileReviewChanges')}}</button>
        </div>
        <div v-if="mode==='files'&&list?.manageable" class="file-review-actions file-manage-tools">
          <button data-testid="workspace-new-file" :disabled="guarded||navigationBusy" @click="beginOperation('create')"><WorkspaceIcon name="plus" :size="14"/>{{t('fileManageNew')}}</button>
          <button v-if="list.nativeDirectoryOperations" data-testid="workspace-new-folder" :disabled="guarded||navigationBusy" @click="beginOperation('create-directory')"><WorkspaceIcon name="folder" :size="14"/>{{t('fileManageNewFolder')}}</button>
          <button v-if="list.nativeDirectoryOperations&&list.empty&&list.path!=='.'" data-testid="workspace-rename-folder" :disabled="guarded||navigationBusy" @click="beginOperation('rename-directory')">{{t('fileManageRenameFolder')}}</button>
          <button v-if="list.empty&&list.path!=='.'" data-testid="workspace-delete-folder" :disabled="guarded||navigationBusy" @click="beginOperation('delete-directory')">{{t('fileManageDeleteFolder')}}</button>
        </div>
        <div class="file-review-filter"><input v-model="filter" :aria-label="t('fileReviewFilter')" :placeholder="t('fileReviewFilter')"/><button class="file-review-icon" :aria-label="t('fileReviewRefresh')" :title="t('fileReviewRefresh')" @click="refresh"><WorkspaceIcon name="refresh" :size="17"/></button></div>
        <nav v-if="mode==='files'" class="file-review-crumbs" :aria-label="t('fileReviewPath')">
          <button @click="navigate('.')">{{t('fileReviewRoot')}}</button>
          <template v-for="crumb in crumbs" :key="crumb.path"><span>/</span><button @click="navigate(crumb.path)">{{crumb.name}}</button></template>
        </nav>
        <button v-if="mode==='files'&&directory!=='.'" class="file-review-entry" :aria-label="t('fileReviewParent')" @click="navigate(crumbs.length>1?crumbs[crumbs.length-2].path:'.')"><WorkspaceIcon name="folder" :size="16"/><span>..</span></button>
        <p v-if="mode==='changes'&&changes" class="file-review-meta"><span>{{t('fileReviewHead')}}</span> <code>{{changes.head?changes.head.slice(0,12):t('fileReviewUnborn')}}</code></p>
        <p v-if="navigationBusy" class="file-review-message" role="status">{{t('fileReviewLoading')}}</p>
        <p v-else-if="navigationError" class="file-review-error" role="alert">{{navigationError}}</p>
        <template v-else-if="mode==='files'">
          <p v-if="!visibleEntries.length" class="file-review-message">{{t('fileReviewEmpty')}}</p>
          <button v-for="entry in visibleEntries" :key="entry.name" class="file-review-entry" :class="{chosen:selected===(directory==='.'?entry.name:directory+'/'+entry.name)}" @click="selectEntry(entry)">
            <WorkspaceIcon :name="entry.type==='directory'?'folder':'file'" :size="17"/><span>{{entry.name}}</span><WorkspaceIcon v-if="entry.type==='directory'" name="chevron" :size="14"/>
          </button>
        </template>
        <template v-else>
          <p v-if="!visibleChanges.length" class="file-review-message">{{t('fileReviewClean')}}</p>
          <button v-for="change in visibleChanges" :key="change.path" class="file-review-entry file-review-change" :class="{chosen:selected===change.path}" @click="selectChange(change)">
            <span class="file-review-status" :title="statusLabel(change)">{{(change.index+change.working).replace(/ /g,'·')}}</span><span class="file-review-name">{{change.path}}<small>{{statusLabel(change)}}</small></span>
          </button>
        </template>
        <p v-if="list?.truncated||changes?.truncated" class="file-review-message" role="status">{{t('fileReviewTruncated')}}</p>
      </aside>
      <section class="file-review-detail">
        <div v-if="selected" class="file-review-detail-head">
          <div><small class="muted">{{t('fileReviewPath')}}</small><strong>{{selected}}</strong></div>
          <div class="file-review-actions"><button @click="copy(selected)">{{t('fileReviewCopyPath')}}</button><button v-if="text" @click="copy(text.content)">{{t('fileReviewCopy')}}</button><button v-if="editableText" class="primary" data-testid="workspace-edit-file" :disabled="guarded" @click="beginEdit">{{t('fileEditOpen')}}</button>
            <template v-if="mode==='files'&&list?.manageable&&text"><button :disabled="guarded" data-testid="workspace-copy-file" @click="beginOperation('copy')">{{t('fileManageCopy')}}</button><button v-if="list.nativeDirectoryOperations&&text.editable" :disabled="guarded" data-testid="workspace-rename-file" @click="beginOperation('rename-file')">{{t('fileManageRenameFile')}}</button><button v-if="text.editable" :disabled="guarded" data-testid="workspace-delete-file" @click="beginOperation('delete-file')">{{t('fileManageDeleteFile')}}</button></template>
          </div>
        </div>
        <span v-if="operationStatus" class="file-review-copy-status" role="status">{{operationStatus}}</span>
        <span v-if="copyStatus" class="file-review-copy-status" role="status">{{copyStatus}}</span>
        <p v-if="detailBusy" class="file-review-message" role="status">{{t('fileReviewLoading')}}</p>
        <div v-else-if="detailError" class="file-review-error" role="alert">
          {{detailError}}
          <div v-if="mode==='files'&&selected" class="file-review-actions"><button @click="openFile(selected)">{{t('fileReviewPreview')}}</button><button @click="openFile(selected,true)">{{t('fileReviewCompare')}}</button></div>
        </div>
        <div v-else-if="text" class="file-review-content">
          <div class="file-review-content-bar"><span>{{t('fileReviewPreview')}} · {{text.bytes.toLocaleString()}} B</span><button @click="openFile(selected,true)">{{t('fileReviewCompare')}}</button><label><input v-model="wrap" type="checkbox"/>{{t('fileReviewWrap')}}</label></div>
          <p v-if="guarded" class="file-review-message">{{t('fileEditGuarded')}}</p>
          <p v-else-if="!editableText" class="file-review-message">{{t('fileEditUnsupported')}}</p>
          <pre class="file-review-code" :class="{wrap}" data-testid="workspace-file-text">{{text.content}}</pre>
        </div>
        <div v-else-if="diff&&pair&&lines" class="file-review-content">
          <div class="file-review-content-bar">
            <select v-model="comparison" :aria-label="t('fileReviewCompare')">
              <option value="all">{{t('fileReviewAll')}}</option><option value="staged">{{t('fileReviewStaged')}}</option><option value="unstaged">{{t('fileReviewUnstaged')}}</option>
            </select>
            <button :aria-pressed="sideBySide" @click="sideBySide=!sideBySide">{{sideBySide?t('fileReviewInline'):t('fileReviewSide')}}</button>
            <label><input v-model="wrap" type="checkbox"/>{{t('fileReviewWrap')}}</label><button v-if="mode==='files'&&diff.working.present" @click="openFile(selected)">{{t('fileReviewPreview')}}</button>
          </div>
          <div class="file-review-content-bar file-git-actions">
            <button v-if="diff.indexEditable" data-testid="workspace-git-stage" :disabled="!canStage||guarded||navigationBusy||detailBusy||indexBusy" @click="beginIndexReview('stage')">{{t('fileGitStage')}}</button>
            <button v-if="diff.indexEditable" data-testid="workspace-git-unstage" :disabled="!canUnstage||guarded||navigationBusy||detailBusy||indexBusy" @click="beginIndexReview('unstage')">{{t('fileGitUnstage')}}</button>
            <span v-if="indexStatus" class="muted" role="status">{{indexStatus}}</span>
            <span v-if="guarded" class="muted">{{t('fileEditGuarded')}}</span>
          </div>
          <div class="file-review-diff-meta">
            <span><b>{{t(pair.left)}}</b> · {{pair.before.present?pair.before.mode:t('fileReviewAbsent')}}</span>
            <span><b>{{t(pair.right)}}</b> · {{pair.after.present?pair.after.mode:t('fileReviewAbsent')}}</span>
            <span v-if="!lines.limited" class="diff-added">+{{lines.added}} {{t('fileReviewAdded')}}</span><span v-if="!lines.limited" class="diff-removed">−{{lines.removed}} {{t('fileReviewRemoved')}}</span>
          </div>
          <p v-if="pair.before.present&&pair.after.present&&pair.before.mode!==pair.after.mode" class="file-review-message">{{t('fileReviewModeChanged')}}</p>
          <p v-if="!lines.limited&&lines.added===0&&lines.removed===0" class="file-review-message">{{t('fileReviewNoDiff')}}</p>
          <p v-if="lines.limited" class="file-review-message" role="status">{{t('fileReviewLargeDiff')}}</p>
          <div v-if="sideBySide||lines.limited" class="file-review-sides">
            <div v-for="side in [{label:pair.left,revision:pair.before},{label:pair.right,revision:pair.after}]" :key="side.label">
              <div class="file-review-content-bar"><b>{{t(side.label)}}</b><button v-if="side.revision.present" @click="copy(side.revision.content)">{{t('fileReviewCopy')}}</button></div>
              <pre v-if="side.revision.present" class="file-review-code" :class="{wrap}">{{side.revision.content}}</pre><p v-else class="file-review-message">{{t('fileReviewAbsent')}}</p>
            </div>
          </div>
          <div v-else class="file-review-diff" :class="{wrap}" role="table" :aria-label="t('fileReviewCompare')" data-testid="workspace-file-diff">
            <div v-for="(line,i) in lines.rows" :key="i" role="row" class="file-review-line" :class="'line-'+line.kind">
              <span role="cell" class="line-number">{{line.before??''}}</span><span role="cell" class="line-number">{{line.after??''}}</span><span role="cell" class="line-sign">{{line.kind==='added'?'+':line.kind==='removed'?'−':' '}}</span>
              <code role="cell">{{rowText(line.text)}}<small v-if="!line.text.endsWith('\n')" class="line-ending"> · {{t('fileReviewNoNewline')}}</small><small v-else-if="line.text.endsWith('\r\n')&&line.kind!=='same'" class="line-ending"> · {{t('fileReviewCr')}}</small></code>
            </div>
          </div>
        </div>
        <div v-else class="file-review-empty"><WorkspaceIcon name="file" :size="28"/><p>{{t('fileReviewSelect')}}</p></div>
      </section>
    </div>
    <footer class="file-review-footer muted">{{t('fileReviewObserved')}} {{t('fileReviewLimit')}}</footer>
  </template>
  <CreationDialog v-if="indexReview&&authorized" :title="t(indexTitle)" :busy="indexBusy" @close="closeIndexReview">
    <form class="form-stack" @submit.prevent="submitIndexReview">
      <p class="muted">{{t(indexReview.operation==='stage'?'fileGitStageNote':'fileGitUnstageNote')}}</p>
      <code class="file-manage-path">{{indexReview.path}}</code>
      <p v-if="guarded" class="file-review-error" role="status">{{t('fileEditGuarded')}}</p>
      <p v-if="indexError" role="alert" class="file-review-error">{{indexError}}</p>
      <div class="file-review-actions">
        <button type="button" :disabled="indexBusy" @click="closeIndexReview">{{t('cancel')}}</button>
        <button class="primary" data-testid="workspace-git-confirm" :disabled="indexBusy||guarded||indexUnconfirmed">{{indexBusy?t('busy'):t(indexTitle)}}</button>
      </div>
    </form>
  </CreationDialog>
  <CreationDialog v-if="operation&&authorized" :title="t(operationTitle)" :busy="operationBusy" @close="closeOperation">
    <form class="form-stack" @submit.prevent="submitOperation">
      <template v-if="destructive">
        <p class="muted">{{t('fileManageDeleteNote')}}</p>
        <code class="file-manage-path">{{operation.path}}</code>
        <label>{{t('fileManageConfirmPath')}}<input v-model="operationConfirmation" data-testid="workspace-file-confirm" :disabled="operationBusy||operationUnconfirmed" autocomplete="off" spellcheck="false" maxlength="4096"/></label>
      </template>
      <template v-else>
        <p class="muted">{{t(operationNote)}}</p>
        <code class="file-manage-path">{{renaming?operation.path:operation.directory}}</code>
        <label>{{t(renaming?'fileManageNewName':'fileManageName')}}<input v-model="operationName" data-testid="workspace-file-name" :disabled="operationBusy||operationUnconfirmed" autocomplete="off" spellcheck="false" maxlength="255"/></label>
      </template>
      <p v-if="guarded" class="file-review-error" role="status">{{t('fileEditGuarded')}}</p>
      <p v-if="operationError" role="alert" class="file-review-error">{{operationError}}</p>
      <div class="file-review-actions"><button type="button" :disabled="operationBusy" @click="closeOperation">{{t('cancel')}}</button><button class="primary" :disabled="!operationValid" data-testid="workspace-file-operation-submit">{{t(operationTitle)}}</button></div>
    </form>
  </CreationDialog>
  <CreationDialog v-if="editSource&&authorized" :title="t('fileEditOpen')" :busy="saving||dirty" @close="discardEdit">
    <form class="workspace-edit-form form-stack" @submit.prevent="saveEdit">
      <div class="file-edit-head"><strong>{{editSource.path}}</strong><span class="muted">{{t('fileEditRevision')}} {{editSource.revision.slice(0,12)}}</span></div>
      <p class="muted">{{t('fileEditNote')}}</p>
      <label>{{t('fileEditContent')}}<textarea v-model="draft" data-testid="workspace-edit-content" spellcheck="false" :disabled="saving" rows="18"></textarea></label>
      <div class="file-edit-meta"><span>{{editBytes.toLocaleString()}} / {{maxTextBytes.toLocaleString()}} B</span><span>{{lineEnding(editSource.content)==='crlf'?'CRLF':'LF'}}</span><span v-if="dirty">{{t('fileEditUnsaved')}}</span></div>
      <p v-if="!validText" role="alert" class="file-review-error">{{t('fileEditInvalid')}}</p>
      <p v-if="guarded" class="file-review-error" role="status">{{t('fileEditGuarded')}}</p>
      <p v-if="saveError" class="file-review-error" role="alert">{{saveError}}</p>
      <p v-if="editCopyStatus" class="muted" role="status">{{editCopyStatus}}</p>
      <div class="file-review-actions">
        <button type="button" :disabled="saving" @click="copyDraft">{{t('fileEditCopyDraft')}}</button>
        <button type="button" :disabled="saving" @click="reloadEdit">{{t('fileEditReload')}}</button>
        <button type="button" :disabled="saving" @click="discardEdit">{{t('cancel')}}</button>
        <button class="primary" :disabled="saving||!dirty||!validText||saveNeedsReload||guarded">{{saving?t('busy'):t('fileEditSave')}}</button>
      </div>
    </form>
  </CreationDialog>
</section>
</template>

<style scoped>
.file-review{min-width:0;display:flex;flex-direction:column;gap:16px}
.file-manage-tools{margin-bottom:8px}.file-manage-tools button{display:inline-flex;align-items:center;gap:5px;white-space:normal}
.file-manage-path{white-space:pre-wrap;overflow-wrap:anywhere;font-size:12px}
:global(.creation-dialog:has(.workspace-edit-form)){width:min(880px,calc(100vw - 32px));max-width:calc(100vw - 32px)}
.workspace-edit-form{min-width:0}
.workspace-edit-form textarea{width:100%;min-height:220px;max-height:52vh;resize:vertical;tab-size:4;font:12px/1.55 ui-monospace,SFMono-Regular,Consolas,monospace;white-space:pre;overflow:auto}
.file-edit-head,.file-edit-meta{display:flex;align-items:center;gap:9px;flex-wrap:wrap;font-size:12px;overflow-wrap:anywhere}
.file-edit-meta{color:var(--muted);justify-content:space-between}
.file-review-header{display:flex;justify-content:space-between;align-items:flex-start;gap:14px;flex-wrap:wrap}
.file-review-header h2{margin:0 0 7px;font-size:19px}.file-review-header p{margin:0;font-size:12px}
.file-review-readonly{display:inline-flex;align-items:center;gap:6px;font-size:11px;color:var(--muted)}
.file-review-grid{display:grid;grid-template-columns:minmax(220px,29%) minmax(0,1fr);border:1px solid var(--line);border-radius:12px;overflow:hidden;background:var(--panel);min-height:440px}
.file-review-nav{min-width:0;background:var(--side);border-right:1px solid var(--line);max-height:70vh;overflow:auto;padding:10px}
.file-review-tabs{display:flex;gap:4px;margin:0 0 10px}.file-review-tabs button{display:flex;align-items:center;justify-content:center;gap:5px;flex:1;padding:5px;font-size:11px;border:0;background:transparent;min-height:34px;white-space:normal}
.file-review-tabs button[aria-pressed=true]{background:var(--selected);color:var(--ink)}
.file-review-filter{display:flex;align-items:center;gap:5px;margin-bottom:10px}.file-review-filter input{min-width:0;width:100%;font-size:11px}
.file-review-icon{padding:5px;display:flex;align-items:center;justify-content:center;flex:none}
.file-review-crumbs{display:flex;align-items:center;flex-wrap:wrap;gap:2px;margin-bottom:6px;color:var(--muted);font-size:11px}
.file-review-crumbs button{padding:2px 4px;min-height:24px;background:transparent;border:0;font-size:11px;overflow-wrap:anywhere;white-space:normal}
.file-review-entry{display:flex;align-items:center;gap:7px;text-align:left;width:100%;background:none;border:0;padding:7px 6px;font-size:12px;min-height:34px}
.file-review-entry>span:not(.file-review-status){min-width:0;flex:1;overflow-wrap:anywhere;white-space:normal}
.file-review-entry:hover,.file-review-entry.chosen{background:var(--selected)}.file-review-entry svg{color:var(--muted);flex:none}
.file-review-status{font-family:monospace;min-width:26px;text-align:center;color:var(--accent)}
.file-review-name{display:flex;flex-direction:column;gap:3px}.file-review-name small{font-size:10px;color:var(--muted)}
.file-review-detail{min-width:0;overflow:hidden;display:flex;flex-direction:column}
.file-review-detail-head{padding:14px 16px;border-bottom:1px solid var(--line);display:flex;flex-wrap:wrap;justify-content:space-between;align-items:center;gap:10px}
.file-review-detail-head>div:first-child{display:flex;flex-direction:column;gap:5px;min-width:0;flex:1;overflow-wrap:anywhere}
.file-review-detail-head strong{font-size:13px}
.file-review-actions{display:flex;flex-wrap:wrap;gap:6px}.file-review-actions button,.file-review-content-bar button{font-size:11px;min-height:28px;padding:5px 8px}
.file-review-content-bar,.file-review-diff-meta{display:flex;align-items:center;flex-wrap:wrap;gap:10px;padding:10px 12px;border-bottom:1px solid var(--line);font-size:11px}
.file-review-content-bar select{font-size:11px;max-width:100%;min-width:0}.file-review-content-bar label{display:flex;align-items:center;gap:5px;white-space:nowrap}
.file-review-content{min-width:0;overflow:hidden}.file-review-code{margin:0;padding:14px;font-family:ui-monospace,SFMono-Regular,Consolas,monospace;font-size:12px;line-height:1.65;max-height:58vh;overflow:auto;white-space:pre;tab-size:4;color:var(--ink)}
.file-review-code.wrap{white-space:pre-wrap;overflow-wrap:anywhere}
.file-review-diff{overflow:auto;max-height:58vh;font-family:ui-monospace,SFMono-Regular,Consolas,monospace;font-size:12px;line-height:1.65}
.file-review-line{display:grid;grid-template-columns:38px 38px 20px minmax(max-content,1fr);min-width:max-content}
.file-review-line .line-number{color:var(--muted);text-align:right;padding-right:8px;user-select:none}
.file-review-line .line-sign{font-weight:700;user-select:none}
.file-review-line code{white-space:pre;padding-right:10px;tab-size:4;min-width:0}
.file-review-diff.wrap .file-review-line{min-width:0;grid-template-columns:38px 38px 20px minmax(0,1fr)}
.file-review-diff.wrap code{white-space:pre-wrap;overflow-wrap:anywhere}
.line-added{background:var(--success-soft)}.line-removed{background:color-mix(in srgb,var(--danger) 12%,var(--panel))}
.line-added .line-sign,.diff-added{color:var(--success)}.line-removed .line-sign,.diff-removed{color:var(--danger)}
.line-ending{color:var(--muted);font-size:10px;user-select:none}
.file-review-sides{display:grid;grid-template-columns:minmax(0,1fr) minmax(0,1fr)}.file-review-sides>div+div{border-left:1px solid var(--line)}
.file-review-sides .file-review-content-bar{justify-content:space-between}
.file-review-empty{display:flex;flex-direction:column;align-items:center;justify-content:center;gap:10px;padding:40px 16px;min-height:220px;color:var(--muted);text-align:center;flex:1}
.file-review-message,.file-review-meta,.file-review-error,.file-review-copy-status{font-size:12px;padding:10px;margin:0;overflow-wrap:anywhere}
.file-review-message,.file-review-meta,.file-review-copy-status{color:var(--muted)}
.file-review-error{color:var(--danger)}.file-review-footer{font-size:11px}
@media(max-width:780px){.file-review-grid{grid-template-columns:minmax(0,1fr)}.file-review-nav{border-right:0;border-bottom:1px solid var(--line);max-height:270px}.file-review-sides{grid-template-columns:minmax(0,1fr)}.file-review-sides>div+div{border-left:0;border-top:1px solid var(--line)}}
</style>
