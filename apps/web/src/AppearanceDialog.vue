<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import PreferenceControls from './PreferenceControls.vue'
import WorkspaceIcon from './WorkspaceIcon.vue'
import { usePreferences } from './preferences'
const emit=defineEmits<{close:[]}>()
const {t,theme}=usePreferences()
const dialog=ref<HTMLDialogElement>()
const options=['black','gray','white','soft'] as const
let previous:HTMLElement|null=null
function close(){dialog.value?.close()}
function keepFocus(event:KeyboardEvent){
  if(event.key!=='Tab'||event.ctrlKey||event.altKey||event.metaKey)return
  const controls=Array.from(dialog.value?.querySelectorAll<HTMLElement>('button,select')??[]).filter(el=>!el.matches(':disabled'))
  const first=controls[0],last=controls.at(-1)
  if(event.shiftKey&&document.activeElement===first){event.preventDefault();last?.focus()}
  else if(!event.shiftKey&&document.activeElement===last){event.preventDefault();first?.focus()}
}
onMounted(()=>{previous=document.activeElement instanceof HTMLElement?document.activeElement:null;dialog.value?.showModal()})
onUnmounted(()=>{dialog.value?.close();previous?.focus()})
</script>
<template>
  <dialog ref="dialog" class="appearance-dialog" aria-labelledby="appearance-dialog-title" @close="emit('close')" @keydown="keepFocus">
    <header><div><h2 id="appearance-dialog-title">{{t('appearance')}}</h2><p class="muted">{{t('workspaceAppearanceNote')}}</p></div><button class="icon-button" :aria-label="t('close')" autofocus @click="close"><WorkspaceIcon name="close" /></button></header>
    <div class="theme-options"><button v-for="option in options" :key="option" class="theme-option" :class="{selected:theme===option}" :aria-pressed="theme===option" @click="theme=option"><span class="theme-sample" :data-preview-theme="option" aria-hidden="true"><i></i><span><b></b><em></em><em></em></span></span><span>{{t(option)}}<WorkspaceIcon v-if="theme===option" name="check" :size="16" /></span></button></div>
    <PreferenceControls />
  </dialog>
</template>
