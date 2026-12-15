<script setup lang="ts">
import {ref,onBeforeUnmount} from 'vue'
import {validImageMetadata,validImageSelection} from './imageInputs'
import {canPrepareImage,prepareImageCopy} from './prepareImage'
import {documentFormat,MAX_DOCUMENT_BYTES} from './api'
import CreationDialog from './CreationDialog.vue'
import WorkspaceIcon from './WorkspaceIcon.vue'
import {usePreferences} from './preferences'
import {get,attachmentPath,attachmentDownloadUrl,stageSessionAttachment,deleteSessionAttachment,sessionAttachmentBytes,MAX_ATTACHMENT_FILE_BYTES,type SessionAttachment} from './api'
const props=defineProps<{sessionId:string;disabled:boolean;allowTaskImages:boolean;taskImages:SessionAttachment[]}>()
const emit=defineEmits<{'update:taskImages':[items:SessionAttachment[]];'import-document':[item:SessionAttachment]}>()
const {t}=usePreferences()
type Candidate={id:string;file:File;prepared?:boolean}
const opened=ref(false), busy=ref(false), loading=ref(false), previewLoading=ref(false)
const selected=ref<Candidate[]>([]), stored=ref<SessionAttachment[]>([]), offset=ref(0)
const error=ref(''),readError=ref(''),previewMessage=ref(''),previewName=ref(''),previewData=ref(''),preparedNotice=ref('')
const PAGE=100, PREVIEW_LIMIT=2*1024*1024
let generation=0, listGeneration=0, previewGeneration=0
function current(epoch:number){return opened.value&&epoch===generation}
function formatBytes(bytes:number){return bytes>=1048576?(bytes/1048576).toFixed(1)+' MiB':bytes>=1024?(bytes/1024).toFixed(1)+' KiB':bytes+' B'}
function resetPreview(){++previewGeneration;previewData.value='';previewName.value='';previewMessage.value='';previewLoading.value=false}
function close(){
  ++generation;++listGeneration;resetPreview();opened.value=false;selected.value=[];stored.value=[];offset.value=0
  error.value='';readError.value='';preparedNotice.value='';busy.value=false;loading.value=false
}
function open(){
  if(props.disabled)return
  close();opened.value=true;void load(0)
}
async function load(next=offset.value){
  const epoch=generation, request=++listGeneration, session=props.sessionId
  loading.value=true;readError.value=''
  try{
    const data=await get<SessionAttachment[]>(attachmentPath(session)+'?limit='+PAGE+'&offset='+next)
    if(!current(epoch)||request!==listGeneration)return
    if(!Array.isArray(data)||data.some(item=>item.sessionId!==session))throw new Error('Invalid attachment list')
    stored.value=data;offset.value=next
  }catch(e){if(current(epoch)&&request===listGeneration)readError.value=t('attachmentsReadError')+' '+(e instanceof Error?e.message:'')}
  finally{if(current(epoch)&&request===listGeneration)loading.value=false}
}
function addFiles(files:FileList|File[]){
  if(busy.value||props.disabled||!opened.value)return
  error.value=''
  for(const file of Array.from(files)){
    if(!file.size||file.size>MAX_ATTACHMENT_FILE_BYTES){error.value=t('attachmentsInvalidSize');continue}
    selected.value.push({id:crypto.randomUUID(),file})
  }
}
function choose(event:Event){
  const input=event.target as HTMLInputElement
  if(input.files)addFiles(input.files)
  input.value=''
}
function drop(event:DragEvent){if(event.dataTransfer?.files.length)addFiles(event.dataTransfer.files)}
function paste(event:ClipboardEvent){
  if(event.clipboardData?.files.length){event.preventDefault();addFiles(event.clipboardData.files)}
}
function remove(id:string){if(busy.value)return;selected.value=selected.value.filter(item=>item.id!==id);resetPreview()}
function rasterMime(bytes:ArrayBuffer):string|undefined{
  const b=new Uint8Array(bytes)
  if(b.length>=8&&[137,80,78,71,13,10,26,10].every((v,i)=>b[i]===v))return 'image/png'
  if(b.length>=3&&b[0]===255&&b[1]===216&&b[2]===255)return 'image/jpeg'
  if(b.length>=6&&['GIF87a','GIF89a'].includes(String.fromCharCode(...b.slice(0,6))))return 'image/gif'
  if(b.length>=12&&String.fromCharCode(...b.slice(0,4))==='RIFF'&&String.fromCharCode(...b.slice(8,12))==='WEBP')return 'image/webp'
}
async function dataUrl(bytes:ArrayBuffer,mime:string):Promise<string>{
  return new Promise((resolve,reject)=>{
    const reader=new FileReader()
    reader.onerror=()=>reject(new Error('Image read failed'))
    reader.onload=()=>typeof reader.result==='string'?resolve(reader.result):reject(new Error('Image read failed'))
    reader.readAsDataURL(new Blob([bytes],{type:mime}))
  })
}
async function preview(name:string,size:number,read:()=>Promise<ArrayBuffer>){
  resetPreview();const request=previewGeneration, epoch=generation
  previewName.value=name
  if(size>PREVIEW_LIMIT){previewMessage.value=t('attachmentsPreviewUnavailable');return}
  previewLoading.value=true
  try{
    const bytes=await read()
    if(!current(epoch)||request!==previewGeneration)return
    const mime=rasterMime(bytes)
    if(!mime){previewMessage.value=t('attachmentsPreviewUnavailable');return}
    const url=await dataUrl(bytes,mime)
    if(current(epoch)&&request===previewGeneration)previewData.value=url
  }catch{if(current(epoch)&&request===previewGeneration)previewMessage.value=t('attachmentsPreviewFailed')}
  finally{if(current(epoch)&&request===previewGeneration)previewLoading.value=false}
}
async function prepare(name:string,mime:string,size:number,read:()=>Promise<ArrayBuffer>){
  if(!opened.value||busy.value||props.disabled||!props.allowTaskImages||!canPrepareImage(mime,size))return
  const epoch=generation
  busy.value=true;error.value='';preparedNotice.value=''
  try{
    const bytes=await read()
    if(!current(epoch)||props.disabled)return
    const copy=await prepareImageCopy(name,mime,bytes)
    if(!current(epoch)||props.disabled)return
    selected.value.push({id:crypto.randomUUID(),file:copy,prepared:true})
    preparedNotice.value=t('imagePrepared')
    await preview(copy.name,copy.size,()=>copy.arrayBuffer())
  }catch(e){if(current(epoch))error.value=t('imagePrepareFailed')+' '+(e instanceof Error?e.message:'')}
  finally{if(current(epoch))busy.value=false}
}
async function upload(){
  if(busy.value||props.disabled||!selected.value.length)return
  const epoch=generation,session=props.sessionId
  busy.value=true;error.value=''
  try{
    for(const item of [...selected.value]){
      if(!current(epoch)||props.disabled)break
      try{
        await stageSessionAttachment(session,item.id,item.file)
        if(!current(epoch))return
        selected.value=selected.value.filter(value=>value.id!==item.id)
      }catch(e){
        if(current(epoch))error.value=t('attachmentsUnconfirmed')+' '+(e instanceof Error?e.message:'')
        break
      }
    }
    if(current(epoch)){resetPreview();await load(0)}
  }finally{if(current(epoch))busy.value=false}
}
function inDraft(item:SessionAttachment){return props.taskImages.some(value=>value.id===item.id)}
function canToggle(item:SessionAttachment){
  return props.allowTaskImages&&validImageMetadata(item,props.sessionId)
}
function toggleTaskImage(item:SessionAttachment){
  if(busy.value||props.disabled||!canToggle(item))return
  if(inDraft(item)){emit('update:taskImages',props.taskImages.filter(value=>value.id!==item.id));return}
  const next=[...props.taskImages,item]
  if(!validImageSelection(next,props.sessionId)){error.value=t('imagesLimit');return}
  error.value='';emit('update:taskImages',next)
}
function importDocument(item:SessionAttachment){
  if(busy.value||props.disabled||item.sessionId!==props.sessionId||!documentFormat(item.name)||item.sizeBytes>MAX_DOCUMENT_BYTES)return
  close();emit('import-document',item)
}
async function deleteStored(item:SessionAttachment){
  if(inDraft(item)){error.value=t('imagesBoundDelete');return}
  if(busy.value||props.disabled||!window.confirm(t('attachmentsDeleteConfirm')))return
  const epoch=generation;busy.value=true;error.value=''
  try{await deleteSessionAttachment(props.sessionId,item.id)}
  catch(e){if(current(epoch))error.value=t('attachmentsUnconfirmed')+' '+(e instanceof Error?e.message:'')}
  finally{if(current(epoch)){resetPreview();await load(0);busy.value=false}}
}
onBeforeUnmount(close)
</script>
<template>
  <button type="button" class="quiet" data-testid="open-session-attachments" :disabled="disabled" @click="open"><WorkspaceIcon name="file" :size="15"/>{{t('attachmentsOpen')}}</button>
  <Teleport to="body">
    <CreationDialog v-if="opened" :title="t('attachmentsTitle')" :busy="busy" @close="close">
      <div class="session-attachments form-stack" @dragover.prevent @drop.prevent="drop" @paste="paste">
        <p class="attachment-notice">{{t(allowTaskImages?'imagesManagerNote':'attachmentsNote')}}</p>
        <p v-if="allowTaskImages" class="muted">{{t('imagesLimit')}}</p>
        <p v-if="allowTaskImages" class="muted">{{t('imagePrepareNote')}}</p>
        <p class="muted">{{t('attachmentsPrivacy')}}</p>
        <div class="attachment-drop" data-testid="attachment-drop">
          <label>{{t('attachmentsChoose')}}<input type="file" multiple :disabled="busy||disabled" data-testid="attachment-choose" @change="choose"></label>
          <small>{{t('attachmentsDrop')}}</small>
        </div>
        <p v-if="error" role="alert" class="attachment-error">{{error}}</p>
        <p v-if="preparedNotice" role="status" data-testid="prepared-copy-notice">{{preparedNotice}}</p>
        <section v-if="selected.length" class="attachment-list">
          <strong>{{t('attachmentsSelected')}} ({{selected.length}})</strong>
          <div v-for="item in selected" :key="item.id" class="attachment-row" data-testid="attachment-selected">
            <WorkspaceIcon name="file" :size="18"/>
            <div class="attachment-meta"><b>{{item.file.name}}</b><small>{{formatBytes(item.file.size)}}</small><small v-if="item.prepared">{{t('imagePreparedCopy')}}</small></div>
            <button v-if="allowTaskImages&&!item.prepared&&canPrepareImage(item.file.type,item.file.size)" type="button" :disabled="busy||disabled" data-testid="prepare-local-image" @click="prepare(item.file.name,item.file.type,item.file.size,()=>item.file.arrayBuffer())">{{t('imagePrepare')}}</button>
            <button type="button" :disabled="busy" @click="preview(item.file.name,item.file.size,()=>item.file.arrayBuffer())">{{t('attachmentsPreview')}}</button>
            <button type="button" :disabled="busy" @click="remove(item.id)">{{t('attachmentsRemove')}}</button>
          </div>
          <button type="button" class="primary" :disabled="busy||disabled" data-testid="attachment-upload" @click="upload">{{busy?t('attachmentsUploading'):t('attachmentsUpload')}}</button>
        </section>
        <section v-if="previewName" class="attachment-preview">
          <strong>{{previewName}}</strong>
          <p v-if="previewLoading" role="status">{{t('busy')}}</p>
          <img v-if="previewData" :src="previewData" :alt="t('attachmentsImage')" data-testid="attachment-image" @error="previewData='';previewMessage=t('attachmentsPreviewFailed')">
          <p v-if="previewMessage" role="status">{{previewMessage}}</p>
        </section>
        <section class="attachment-list">
          <div class="attachment-heading"><strong>{{t('attachmentsUploaded')}}</strong><button type="button" :disabled="busy||loading" @click="load(0)">{{t('attachmentsRefresh')}}</button></div>
          <p v-if="readError" role="alert" class="attachment-error">{{readError}}</p>
          <p v-else-if="loading" role="status">{{t('busy')}}</p>
          <p v-else-if="!stored.length" class="muted">{{t('attachmentsEmpty')}}</p>
          <div v-for="item in stored" :key="item.id" class="attachment-row" data-testid="attachment-stored">
            <WorkspaceIcon name="file" :size="18"/>
            <div class="attachment-meta"><b>{{item.name}}</b><small>{{formatBytes(item.sizeBytes)}} · {{item.sha256.slice(0,12)}}</small><small>{{t('attachmentsStaged')}}</small></div>
            <button type="button" :disabled="busy" @click="preview(item.name,item.sizeBytes,()=>sessionAttachmentBytes(item))">{{t('attachmentsPreview')}}</button>
            <button v-if="allowTaskImages&&canPrepareImage(item.declaredMediaType,item.sizeBytes)" type="button" :disabled="busy||disabled" data-testid="prepare-stored-image" @click="prepare(item.name,item.declaredMediaType,item.sizeBytes,()=>sessionAttachmentBytes(item))">{{t('imagePrepare')}}</button>
            <button v-if="canToggle(item)" type="button" :aria-pressed="inDraft(item)" :disabled="busy||disabled" :class="{primary:!inDraft(item)}" data-testid="attachment-use-in-task" @click="toggleTaskImage(item)">{{t(inDraft(item)?'imagesAttached':'imagesAttach')}}</button>
            <button v-if="documentFormat(item.name)" type="button" :disabled="busy||disabled||item.sizeBytes>MAX_DOCUMENT_BYTES" :title="item.sizeBytes>MAX_DOCUMENT_BYTES?t('documentFileLimit'):''" data-testid="attachment-extract-document" @click="importDocument(item)">{{t('documentExtractStored')}}</button>
            <a :href="attachmentDownloadUrl(sessionId,item.id)" download>{{t('attachmentsDownload')}}</a>
            <button type="button" :disabled="busy||disabled" @click="deleteStored(item)">{{t('attachmentsDelete')}}</button>
          </div>
          <div v-if="offset||stored.length===PAGE" class="attachment-heading">
            <button type="button" :disabled="!offset||loading||busy" @click="load(Math.max(0,offset-PAGE))">{{t('attachmentsPrevious')}}</button>
            <button type="button" :disabled="stored.length<PAGE||loading||busy" @click="load(offset+PAGE)">{{t('attachmentsNext')}}</button>
          </div>
        </section>
      </div>
    </CreationDialog>
  </Teleport>
</template>
<style scoped>
:global(.creation-dialog:has(.session-attachments)){width:min(760px,calc(100vw - 24px));max-width:calc(100vw - 24px)}
.session-attachments{min-width:0;max-height:72vh;overflow:auto}
.attachment-notice{padding:10px;border:1px solid var(--border);border-radius:6px;margin:0}
.attachment-drop{padding:14px;border:1px dashed var(--border);border-radius:8px;display:flex;flex-direction:column;gap:7px}
.attachment-drop input{max-width:100%}
.attachment-list{display:flex;flex-direction:column;gap:8px;min-width:0}
.attachment-row,.attachment-heading{display:flex;align-items:center;gap:8px;flex-wrap:wrap;padding:8px 0}
.attachment-row{border-bottom:1px solid var(--border)}
.attachment-meta{flex:1;min-width:120px;display:flex;flex-direction:column;overflow-wrap:anywhere}
.attachment-meta small,.attachment-drop small{color:var(--muted)}
.attachment-preview{display:grid;gap:8px;min-width:0;overflow-wrap:anywhere}
.attachment-preview img{max-width:100%;max-height:260px;object-fit:contain;justify-self:start;border-radius:6px}
.attachment-error{color:var(--danger);font-size:12px;overflow-wrap:anywhere}
.attachment-heading{justify-content:space-between}
</style>
