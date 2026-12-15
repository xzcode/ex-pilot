<script setup lang="ts">
import {ref,watch,onBeforeUnmount} from 'vue'
import {attachmentDownloadUrl,type SessionAttachment} from './api'
import {verifiedImageData,formatImageBytes,MAX_RUN_IMAGE_BYTES} from './imageInputs'
import {usePreferences} from './preferences'
import WorkspaceIcon from './WorkspaceIcon.vue'
const props=withDefaults(defineProps<{items:SessionAttachment[];draft?:boolean;disabled?:boolean}>(),{draft:false,disabled:false})
const emit=defineEmits<{remove:[id:string]}>()
const {t}=usePreferences()
const thumbnails=ref<Record<string,string>>({}),failed=ref<Record<string,boolean>>({})
let epoch=0,controller:AbortController|undefined
watch(()=>JSON.stringify(props.items.map(({sessionId,id,sha256,sizeBytes,declaredMediaType})=>[sessionId,id,sha256,sizeBytes,declaredMediaType])),()=>{
  controller?.abort();controller=new AbortController()
  const signal=controller.signal,current=++epoch
  thumbnails.value={};failed.value={}
  for(const item of props.items){
    void verifiedImageData(item,signal).then(url=>{if(current===epoch&&!signal.aborted)thumbnails.value={...thumbnails.value,[item.id]:url}})
      .catch(()=>{if(current===epoch&&!signal.aborted)failed.value={...failed.value,[item.id]:true}})
  }
},{immediate:true})
onBeforeUnmount(()=>{++epoch;controller?.abort()})
function broken(id:string){const next={...thumbnails.value};delete next[id];thumbnails.value=next;failed.value={...failed.value,[id]:true}}
</script>
<template>
  <section v-if="items.length" class="image-inputs" :data-testid="draft?'draft-images':'run-images'" :aria-label="t(draft?'imagesDraftTitle':'imagesHistoryTitle')">
    <small class="image-input-title">{{t(draft?'imagesDraftTitle':'imagesHistoryTitle')}} · {{items.length}}</small>
    <div class="image-input-cards">
      <div v-for="item in items" :key="item.id" class="image-input-card" data-testid="image-input-card">
        <div class="image-input-thumb">
          <img v-if="thumbnails[item.id]" :src="thumbnails[item.id]" :alt="item.name" @error="broken(item.id)">
          <span v-else :title="failed[item.id]?t('attachmentsPreviewFailed'):t('busy')"><WorkspaceIcon name="file" :size="23"/></span>
        </div>
        <div class="image-input-meta"><b :title="item.name">{{item.name}}</b><small>{{formatImageBytes(item.sizeBytes)}}</small>
          <span v-if="failed[item.id]" class="image-input-error">{{t('attachmentsPreviewFailed')}}</span>
          <a v-if="!draft" :href="attachmentDownloadUrl(item.sessionId,item.id)" download>{{t('attachmentsDownload')}}</a>
        </div>
        <button v-if="draft" type="button" class="quiet image-input-remove" :disabled="disabled" :aria-label="t('imagesRemove')+' '+item.name" @click="emit('remove',item.id)">×</button>
      </div>
    </div>
    <small v-if="draft" class="image-input-title">{{formatImageBytes(items.reduce((n,item)=>n+item.sizeBytes,0))}} / {{formatImageBytes(MAX_RUN_IMAGE_BYTES)}} · {{t('imagesDraftNote')}}</small>
  </section>
</template>
<style scoped>
.image-inputs{display:grid;gap:6px;min-width:0;margin:6px 0}
.image-input-title{color:var(--muted);font-size:11px}
.image-input-cards{display:flex;flex-wrap:wrap;gap:7px}
.image-input-card{display:flex;align-items:center;gap:8px;min-width:0;max-width:100%;padding:6px;border:1px solid var(--border);border-radius:7px}
.image-input-thumb{width:58px;height:46px;flex:none;display:grid;place-items:center;background:var(--surface);border-radius:4px;overflow:hidden}
.image-input-thumb img{width:100%;height:100%;object-fit:contain}
.image-input-meta{min-width:0;max-width:170px;display:grid;gap:2px;font-size:11px}
.image-input-meta b{overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.image-input-meta small{color:var(--muted)}
.image-input-error{color:var(--danger);overflow-wrap:anywhere}
.image-input-remove{align-self:start;min-width:24px;font-size:17px;line-height:1}
</style>
