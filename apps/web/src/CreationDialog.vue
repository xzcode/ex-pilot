<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { usePreferences } from './preferences'
import WorkspaceIcon from './WorkspaceIcon.vue'
const props=defineProps<{title:string;busy?:boolean}>()
const emit=defineEmits<{close:[]}>()
const {t}=usePreferences()
const dialog=ref<HTMLDialogElement>()
let previous:HTMLElement|null=null
function close(){if(!props.busy)dialog.value?.close()}
function cancel(event:Event){if(props.busy)event.preventDefault()}
onMounted(()=>{previous=document.activeElement instanceof HTMLElement?document.activeElement:null;dialog.value?.showModal()})
onUnmounted(()=>{dialog.value?.close();if(previous?.isConnected)previous.focus()})
</script>
<template>
  <dialog ref="dialog" class="creation-dialog" aria-labelledby="creation-title" @cancel="cancel" @close="emit('close')">
    <header><h2 id="creation-title">{{title}}</h2><button class="icon-button" :disabled="busy" :aria-label="t('close')" @click="close"><WorkspaceIcon name="close" /></button></header>
    <slot />
  </dialog>
</template>
