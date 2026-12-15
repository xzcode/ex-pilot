<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from 'vue'
import CreationDialog from './CreationDialog.vue'
import { usePreferences, type MessageKey } from './preferences'
import { appendImportedText, decodeImport, fileTextBlock, documentTextBlock, validExcerpt, fitsTaskPrompt, taskPromptBytes, MAX_PROMPT_UNITS, MAX_JSON_BYTES, supportedTextFile, textFileAccept } from './composerTextImport'
import { documentFormat, extractLocalDocument, extractStoredDocument, MAX_DOCUMENT_BYTES, type DocumentPreview, type SessionAttachment } from './api'

const props=defineProps<{modelValue:string;disabled:boolean;sessionId:string;imageReferences?:{id:string;sha256:string}[]}>()
const emit=defineEmits<{'update:modelValue':[value:string]}>()
const {t}=usePreferences()
const opened=ref(false), reading=ref(false), preview=ref<string>(), error=ref<MessageKey>()
const local=shallowRef<File>(), stored=shallowRef<SessionAttachment>()
const document=shallowRef<DocumentPreview>(), excerpt=ref(''), detail=ref('')
const excerptInput=ref<HTMLTextAreaElement>()
const selection=ref({start:0,end:0})
let epoch=0, controller:AbortController|undefined
const selectedName=computed(()=>local.value?.name??stored.value?.name)
const selectedSize=computed(()=>local.value?.size??stored.value?.sizeBytes??0)
const selectedExcerpt=computed(()=>excerpt.value.slice(selection.value.start,selection.value.end))
const block=computed(()=>document.value
  ? (validExcerpt(excerpt.value)?documentTextBlock(document.value.name,document.value.sha256,excerpt.value,document.value.truncated||excerpt.value!==document.value.text):undefined)
  : preview.value)
const candidate=computed(()=>block.value===undefined?props.modelValue:appendImportedText(props.modelValue,block.value))
const exceedsLimit=computed(()=>block.value!==undefined&&!fitsTaskPrompt(candidate.value,props.imageReferences))
const accept=textFileAccept+',.pdf,.docx,.xlsx'
function reset(){
  ++epoch;controller?.abort();controller=undefined;reading.value=false;preview.value=undefined
  error.value=undefined;local.value=undefined;stored.value=undefined;document.value=undefined;excerpt.value='';detail.value='';selection.value={start:0,end:0}
}
function close(){reset();opened.value=false}
function open(){
  if(props.disabled)return
  close();opened.value=true
}
function openStored(item:SessionAttachment){
  if(props.disabled||item.sessionId!==props.sessionId||!documentFormat(item.name))return
  open()
  if(item.sizeBytes>MAX_DOCUMENT_BYTES||item.sizeBytes<=0){error.value='documentFileLimit';return}
  stored.value=item
}
defineExpose({openStored})
async function choose(event:Event){
  const input=event.target as HTMLInputElement
  const file=input.files?.[0]
  // Allow reselecting the same file after a failure or an intentional preview cancellation.
  input.value=''
  reset()
  const current=epoch
  if(!file||!opened.value||props.disabled)return
  if(documentFormat(file.name)){
    if(!file.size||file.size>MAX_DOCUMENT_BYTES){error.value='documentFileLimit';return}
    local.value=file
    return
  }
  if(!supportedTextFile(file.name,file.type)){error.value='composerImportInvalid';return}
  if(file.size>MAX_JSON_BYTES){error.value='composerImportLimit';return}
  reading.value=true
  let bytes:ArrayBuffer
  try{bytes=await file.arrayBuffer()}
  catch{if(current===epoch){reading.value=false;error.value='composerImportReadError'};return}
  if(current!==epoch||!opened.value||props.disabled)return
  reading.value=false
  try{preview.value=fileTextBlock(file.name,decodeImport(bytes))}
  catch{error.value='composerImportInvalid'}
}
async function extract(){
  if(!opened.value||props.disabled||reading.value||(!local.value&&!stored.value))return
  const file=local.value,item=stored.value,current=++epoch
  if(item&&item.sessionId!==props.sessionId)return
  controller?.abort();controller=new AbortController()
  const signal=controller.signal
  error.value=undefined;detail.value='';document.value=undefined;excerpt.value='';reading.value=true
  try{
    const result=file?await extractLocalDocument(file,signal):await extractStoredDocument(item!,signal)
    if(current!==epoch||!opened.value||props.disabled||signal.aborted)return
    document.value=result;excerpt.value=result.text;selection.value={start:0,end:0}
  }catch(e){
    if(current!==epoch||signal.aborted)return
    error.value='documentExtractFailed';detail.value=e instanceof Error?e.message:''
  }finally{if(current===epoch)reading.value=false}
}
function recordSelection(){
  const input=excerptInput.value
  if(input)selection.value={start:input.selectionStart,end:input.selectionEnd}
}
function keepSelection(){
  if(!document.value||!validExcerpt(selectedExcerpt.value)||props.disabled||reading.value)return
  excerpt.value=selectedExcerpt.value;selection.value={start:0,end:0}
}
function restoreExcerpt(){
  if(!document.value||props.disabled||reading.value)return
  excerpt.value=document.value.text;selection.value={start:0,end:0}
}
function insert(){
  if(!opened.value||props.disabled||reading.value||block.value===undefined||exceedsLimit.value)return
  emit('update:modelValue',candidate.value)
  close()
}
watch(()=>props.disabled,disabled=>{if(disabled)close()},{flush:'sync'})
watch(()=>props.sessionId,close,{flush:'sync'})
onBeforeUnmount(close)
</script>
<template>
  <button type="button" class="quiet" data-testid="composer-import-text" :disabled="disabled" @click="open">{{t('composerImport')}}</button>
  <Teleport to="body">
    <CreationDialog v-if="opened" :title="t('composerImport')" @close="close">
      <div class="composer-import-dialog form-stack">
        <p class="muted">{{t('composerImportNote')}}</p>
        <label>{{t('composerImportChoose')}}<input type="file" :accept="accept" data-testid="composer-import-file" @change="choose"></label>
        <section v-if="selectedName" class="document-source">
          <div><b>{{t('documentSource')}}: {{selectedName}}</b><small>{{Math.ceil(selectedSize/1024)}} KiB</small></div>
          <button type="button" :disabled="reading||disabled" data-testid="document-extract" @click="extract">{{t('documentExtract')}}</button>
        </section>
        <p v-if="reading" role="status">{{t('composerImportRead')}}</p>
        <p v-if="error" role="alert" class="import-error">{{t(error)}} <small v-if="detail">{{detail}}</small></p>
        <template v-if="document">
          <p class="muted">{{t('documentPreviewNote')}}</p>
          <p v-if="document.truncated" role="status" class="import-error">{{t('documentPartial')}}</p>
          <label>{{t('documentEdit')}}<textarea ref="excerptInput" v-model="excerpt" rows="9" maxlength="131072" data-testid="document-excerpt" @select="recordSelection" @keyup="recordSelection" @mouseup="recordSelection" @input="recordSelection"></textarea></label>
          <div class="composer-import-actions">
            <button type="button" data-testid="document-keep-selection" :disabled="!validExcerpt(selectedExcerpt)||reading||disabled" @click="keepSelection">{{t('documentKeepSelection')}}</button>
            <button type="button" :disabled="excerpt===document.text||reading||disabled" @click="restoreExcerpt">{{t('documentRestoreExcerpt')}}</button>
          </div>
          <small class="muted" data-testid="document-input-budget">{{t('documentInputBudget')}}: {{candidate.length.toLocaleString()}} / {{MAX_PROMPT_UNITS.toLocaleString()}} · {{taskPromptBytes(candidate,imageReferences).toLocaleString()}} / {{MAX_JSON_BYTES.toLocaleString()}} B</small>
          <small class="muted">{{document.format.toUpperCase()}} · SHA-256: {{document.sha256}}</small>
          <p v-if="block===undefined" class="import-error">{{t('documentNoText')}}</p>
        </template>
        <template v-else-if="preview!==undefined">
          <strong>{{t('composerImportPreview')}}</strong>
          <pre data-testid="composer-import-preview">{{preview}}</pre>
        </template>
        <p v-if="exceedsLimit" role="alert" class="import-error">{{t('composerImportLimit')}}</p>
        <div class="composer-import-actions">
          <button type="button" @click="close">{{t('cancel')}}</button>
          <button type="button" class="primary" :disabled="disabled||reading||block===undefined||exceedsLimit" @click="insert">{{t('composerImportInsert')}}</button>
        </div>
      </div>
    </CreationDialog>
  </Teleport>
</template>
<style scoped>
:global(.creation-dialog:has(.composer-import-dialog)){width:min(760px,calc(100vw - 32px));max-width:calc(100vw - 32px)}
.composer-import-dialog{min-width:0;max-height:75vh;overflow:auto}
.composer-import-dialog input{max-width:100%}
.composer-import-dialog pre{white-space:pre-wrap;overflow-wrap:anywhere;max-height:40vh;overflow:auto;margin:0;padding:12px;border:1px solid var(--border);border-radius:6px;font:12px/1.5 ui-monospace,SFMono-Regular,Consolas,monospace}
.composer-import-dialog textarea{width:100%;resize:vertical;min-height:140px;font:12px/1.5 ui-monospace,SFMono-Regular,Consolas,monospace}
.composer-import-actions{display:flex;gap:8px;justify-content:flex-end;flex-wrap:wrap}
.import-error{font-size:12px;color:var(--danger);overflow-wrap:anywhere}
.document-source{display:flex;gap:8px;align-items:center;justify-content:space-between;flex-wrap:wrap;border:1px solid var(--border);padding:10px;border-radius:6px;overflow-wrap:anywhere}
.document-source div{min-width:0;display:grid;gap:4px;flex:1}
.composer-import-dialog small{overflow-wrap:anywhere}
</style>
