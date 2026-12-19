<script setup lang="ts">
import { ref, useId } from 'vue'
import { usePreferences } from './preferences'
import WorkspaceIcon from './WorkspaceIcon.vue'
import { useDialogFocus } from './dialogFocus'
const props=defineProps<{title:string;busy?:boolean}>()
const emit=defineEmits<{close:[]}>()
const {t}=usePreferences()
const dialog=ref<HTMLDialogElement>()
const titleId=useId()
const {keepFocus}=useDialogFocus(dialog,()=>Array.from(dialog.value?.querySelectorAll<HTMLElement>('input:not([type=hidden]):not(:disabled),select:not(:disabled),textarea:not(:disabled),.folder-picker:not(:disabled)')??[]).find(element=>element.getClientRects().length>0))
function close(){if(!props.busy)dialog.value?.close()}
function cancel(event:Event){if(props.busy)event.preventDefault()}
</script>
<template>
  <dialog ref="dialog" class="creation-dialog" :aria-labelledby="titleId" :aria-busy="busy" @cancel="cancel" @keydown="keepFocus" @close="emit('close')">
    <header><h2 :id="titleId">{{title}}</h2><button type="button" class="icon-button" :disabled="busy" :aria-label="t('close')" @click="close"><WorkspaceIcon name="close" /></button></header>
    <slot />
  </dialog>
</template>
