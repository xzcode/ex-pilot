<script setup lang="ts">
import { ref } from 'vue'
import PreferenceControls from './PreferenceControls.vue'
import WorkspaceIcon from './WorkspaceIcon.vue'
import { usePreferences } from './preferences'
import { useDialogFocus } from './dialogFocus'
const emit=defineEmits<{close:[]}>()
const {t,theme}=usePreferences()
const dialog=ref<HTMLDialogElement>()
const options=['black','gray','white','soft'] as const
const {keepFocus}=useDialogFocus(dialog)
function close(){dialog.value?.close()}
</script>
<template>
  <dialog ref="dialog" class="appearance-dialog" aria-labelledby="appearance-dialog-title" @close="emit('close')" @keydown="keepFocus">
    <header><div class="appearance-heading"><span class="appearance-symbol"><WorkspaceIcon name="palette" :size="22" /></span><div><h2 id="appearance-dialog-title">{{t('appearance')}}</h2><p class="muted">{{t('workspaceAppearanceNote')}}</p></div></div><button type="button" class="icon-button" :aria-label="t('close')" autofocus @click="close"><WorkspaceIcon name="close" /></button></header>
    <div class="theme-options"><button v-for="option in options" :key="option" class="theme-option" :class="{selected:theme===option}" :aria-pressed="theme===option" @click="theme=option"><span class="theme-sample" :data-preview-theme="option" aria-hidden="true"><i></i><span><b></b><em></em><em></em></span></span><span>{{t(option)}}<WorkspaceIcon v-if="theme===option" name="check" :size="16" /></span></button></div>
    <PreferenceControls />
  </dialog>
</template>
<style scoped>
.appearance-heading{display:flex;align-items:flex-start;gap:14px;min-width:0}
.appearance-symbol{display:grid;place-items:center;width:44px;height:44px;flex:none;border:1px solid var(--line);border-radius:12px;background:var(--selected);color:var(--accent)}
.appearance-heading h2{margin-bottom:6px}
.appearance-heading p{max-width:48ch}
.theme-options{gap:14px}
.theme-option{transition:border-color .15s ease,box-shadow .15s ease}
.theme-option:hover{border-color:var(--accent)}
@media(max-width:560px){.appearance-symbol{display:none}.theme-options{gap:10px}}
</style>
