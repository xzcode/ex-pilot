<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import CreationDialog from './CreationDialog.vue'
import { usePreferences, type MessageKey } from './preferences'
import { appendImportedText, decodeImport, fileTextBlock, fitsTaskPrompt, MAX_JSON_BYTES, supportedTextFile, textFileAccept } from './composerTextImport'

const props=defineProps<{modelValue:string;disabled:boolean}>()
const emit=defineEmits<{'update:modelValue':[value:string]}>()
const {t}=usePreferences()
const opened=ref(false), reading=ref(false), preview=ref<string>(), error=ref<MessageKey>()
let epoch=0
const candidate=computed(()=>preview.value===undefined?props.modelValue:appendImportedText(props.modelValue,preview.value))
const exceedsLimit=computed(()=>preview.value!==undefined&&!fitsTaskPrompt(candidate.value))
function close(){
  ++epoch;opened.value=false;reading.value=false;preview.value=undefined;error.value=undefined
}
function open(){
  if(props.disabled)return
  close();opened.value=true
}
async function choose(event:Event){
  const file=(event.target as HTMLInputElement).files?.[0]
  const current=++epoch
  preview.value=undefined;error.value=undefined;reading.value=false
  if(!file||!opened.value||props.disabled)return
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
function insert(){
  if(!opened.value||props.disabled||reading.value||preview.value===undefined||exceedsLimit.value)return
  emit('update:modelValue',candidate.value)
  close()
}
watch(()=>props.disabled,disabled=>{if(disabled)close()},{flush:'sync'})
onBeforeUnmount(close)
</script>
<template>
  <button type="button" class="quiet" data-testid="composer-import-text" :disabled="disabled" @click="open">{{t('composerImport')}}</button>
  <Teleport to="body">
    <CreationDialog v-if="opened" :title="t('composerImport')" @close="close">
      <div class="composer-import-dialog form-stack">
        <p class="muted">{{t('composerImportNote')}}</p>
        <label>{{t('composerImportChoose')}}<input type="file" :accept="textFileAccept" data-testid="composer-import-file" @change="choose"></label>
        <p v-if="reading" role="status">{{t('composerImportRead')}}</p>
        <p v-if="error" role="alert" class="import-error">{{t(error)}}</p>
        <template v-if="preview!==undefined">
          <strong>{{t('composerImportPreview')}}</strong>
          <pre data-testid="composer-import-preview">{{preview}}</pre>
        </template>
        <p v-if="exceedsLimit" role="alert" class="import-error">{{t('composerImportLimit')}}</p>
        <div class="composer-import-actions">
          <button type="button" @click="close">{{t('cancel')}}</button>
          <button type="button" class="primary" :disabled="disabled||reading||preview===undefined||exceedsLimit" @click="insert">{{t('composerImportInsert')}}</button>
        </div>
      </div>
    </CreationDialog>
  </Teleport>
</template>
<style scoped>
:global(.creation-dialog:has(.composer-import-dialog)){width:min(720px,calc(100vw - 32px));max-width:calc(100vw - 32px)}
.composer-import-dialog{min-width:0}
.composer-import-dialog input{max-width:100%}
.composer-import-dialog pre{white-space:pre-wrap;overflow-wrap:anywhere;max-height:40vh;overflow:auto;margin:0;padding:12px;border:1px solid var(--border);border-radius:6px;font:12px/1.5 ui-monospace,SFMono-Regular,Consolas,monospace}
.composer-import-actions{display:flex;gap:8px;justify-content:flex-end;flex-wrap:wrap}
.import-error{font-size:12px;color:var(--danger)}
</style>
