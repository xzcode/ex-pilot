<script setup lang="ts">
import { computed, nextTick, ref, useId, watch } from 'vue'
import { usePreferences } from './preferences'
import { useDialogFocus } from './dialogFocus'
import WorkspaceIcon from './WorkspaceIcon.vue'
import type { WorkspaceFinderItem } from './workspaceFinder'

const props=defineProps<{items:WorkspaceFinderItem[]}>()
const emit=defineEmits<{close:[];select:[key:string]}>()
const {t}=usePreferences()
const dialog=ref<HTMLDialogElement>(), input=ref<HTMLInputElement>()
const query=ref(''), activeKey=ref(''), prefix=useId()
const {keepFocus}=useDialogFocus(dialog,()=>input.value)
const labels={project:'finderProjects',session:'finderSessions',task:'finderTasks'} as const
const icons={project:'folder',session:'chat',task:'activity'} as const
const matching=computed(()=>{
  const terms=query.value.trim().toLocaleLowerCase().split(/\s+/).filter(Boolean)
  return props.items.filter(item=>{
    const text=[item.label,item.detail,item.keywords??''].join(' ').toLocaleLowerCase()
    return terms.every(term=>text.includes(term))
  })
})
const activeIndex=computed(()=>matching.value.findIndex(item=>item.key===activeKey.value))
const activeOption=computed(()=>activeIndex.value<0?undefined:prefix+'-option-'+activeIndex.value)
watch(()=>matching.value.map(item=>item.key).join('\n'),()=>{
  if(!matching.value.some(item=>item.key===activeKey.value))activeKey.value=matching.value[0]?.key??''
},{immediate:true})
watch(query,()=>{activeKey.value=matching.value[0]?.key??''})
function keyboard(event:KeyboardEvent){
  if(event.isComposing||event.altKey||event.metaKey||event.ctrlKey)return
  if(event.key==='ArrowDown'||event.key==='ArrowUp'){
    event.preventDefault()
    if(!matching.value.length)return
    const index=(Math.max(-1,activeIndex.value)+(event.key==='ArrowDown'?1:-1)+matching.value.length)%matching.value.length
    activeKey.value=matching.value[index]!.key
    void nextTick(()=>document.getElementById(activeOption.value??'')?.scrollIntoView({block:'nearest'}))
  }else if(event.key==='Enter'){
    event.preventDefault()
    if(activeKey.value&&matching.value.some(item=>item.key===activeKey.value))emit('select',activeKey.value)
  }
}
</script>
<template>
  <dialog ref="dialog" class="workspace-finder" :aria-labelledby="prefix+'-title'" @keydown="keepFocus" @close="emit('close')">
    <header><h2 :id="prefix+'-title'">{{t('finderTitle')}}</h2><button class="icon-button" type="button" :aria-label="t('close')" @click="dialog?.close()"><WorkspaceIcon name="close"/></button></header>
    <div class="finder-query"><WorkspaceIcon name="search"/><input ref="input" v-model="query" role="combobox" aria-autocomplete="list" aria-expanded="true" :aria-controls="prefix+'-results'" :aria-activedescendant="activeOption" :aria-label="t('finderPlaceholder')" :placeholder="t('finderPlaceholder')" autocomplete="off" spellcheck="false" @keydown="keyboard"></div>
    <p class="finder-scope">{{t('finderScope')}}</p>
    <div :id="prefix+'-results'" class="finder-results" role="listbox" :aria-label="t('finderTitle')">
      <button v-for="(item,index) in matching" :id="prefix+'-option-'+index" :key="item.key" type="button" role="option" :aria-selected="item.key===activeKey" :data-finder-key="item.key" :class="{active:item.key===activeKey}" @focus="activeKey=item.key" @mouseenter="activeKey=item.key" @click="emit('select',item.key)">
        <WorkspaceIcon :name="icons[item.kind]"/><span class="finder-copy"><small>{{t(labels[item.kind])}}</small><b>{{item.label}}</b><span>{{item.detail}}</span></span><WorkspaceIcon name="chevron" :size="15"/>
      </button>
    </div>
    <p v-if="!matching.length" class="finder-empty" role="status">{{t('finderEmpty')}}</p>
    <footer>{{t('finderKeys')}}</footer>
  </dialog>
</template>
<style scoped>
.workspace-finder{display:flex;flex-direction:column;gap:0;width:min(660px,calc(100% - 32px));max-height:min(720px,calc(100dvh - 48px));margin:clamp(24px,10vh,100px) auto auto;padding:0;border:1px solid var(--line);border-radius:20px;color:var(--ink);background:var(--panel);box-shadow:0 24px 80px #0004;overflow:hidden}
.workspace-finder::backdrop{background:#0007}
header{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:18px 22px 8px;flex-shrink:0}h2{font-size:18px;margin:0}
.finder-query{display:flex;align-items:center;gap:12px;margin:10px 22px;padding:10px 12px;border:1px solid var(--line);border-radius:12px;background:var(--bg);flex-shrink:0}
.finder-query:focus-within{border-color:var(--accent);box-shadow:0 0 0 3px color-mix(in srgb,var(--accent) 14%,transparent)}
.finder-query input{flex:1;min-width:0;border:0;background:transparent;padding:3px 0;box-shadow:none;outline:none;font-size:15px}
.finder-scope{margin:0;padding:0 22px 14px;color:var(--muted);font-size:12px;line-height:1.6;flex-shrink:0}
.finder-results{padding:0 10px 8px;overflow:auto;min-height:0;overscroll-behavior:contain}
.finder-results button{display:flex;align-items:center;gap:12px;width:100%;min-height:68px;padding:12px;text-align:left;border:1px solid transparent;border-radius:12px;background:transparent;color:var(--ink)}
.finder-results button.active{background:color-mix(in srgb,var(--accent) 10%,var(--panel));border-color:color-mix(in srgb,var(--accent) 28%,transparent)}
.finder-copy{display:flex;flex-direction:column;gap:4px;min-width:0;flex:1}.finder-copy b,.finder-copy>span{overflow:hidden;white-space:nowrap;text-overflow:ellipsis}.finder-copy b{font-size:13px;font-weight:600}.finder-copy>span,.finder-copy small{color:var(--muted);font-size:11px}.finder-copy small{color:var(--accent)}
.finder-empty{padding:30px 22px;margin:0;text-align:center;color:var(--muted);font-size:13px}
footer{padding:12px 22px;border-top:1px solid var(--line);color:var(--muted);font-size:11px;flex-shrink:0}
@media(max-width:600px){.workspace-finder{width:calc(100% - 16px);margin:8px auto;max-height:calc(100dvh - 16px);border-radius:16px}header{padding:15px 16px 6px}.finder-query{margin:8px 16px}.finder-query input{font-size:16px}.finder-scope{padding:0 16px 12px}.finder-results button{min-height:74px}}
</style>
