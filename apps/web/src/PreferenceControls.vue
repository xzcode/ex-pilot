<script setup lang="ts">
import { useId } from 'vue'
import { usePreferences } from './preferences'
import WorkspaceIcon from './WorkspaceIcon.vue'
withDefaults(defineProps<{compact?:boolean}>(),{compact:false})
const { locale, theme, t } = usePreferences()
const languageHint=useId(),themeHint=useId()
</script>

<template>
  <div class="preference-controls" :class="{compact}">
    <label><span class="preference-caption"><WorkspaceIcon v-if="!compact" name="globe" :size="16" />{{t('language')}}</span><select v-model="locale" :aria-label="t('language')" :aria-describedby="compact?undefined:languageHint" data-testid="language-preference"><option value="system">{{t('system')}}</option><option value="en" lang="en">English</option><option value="zh" lang="zh-CN">简体中文</option></select><small v-if="!compact" :id="languageHint">{{t(locale==='system'?'preferencesSystemHint':'preferencesLanguageHint')}}</small></label>
    <label><span class="preference-caption"><WorkspaceIcon v-if="!compact" name="palette" :size="16" />{{t('theme')}}</span><select v-model="theme" :aria-label="t('theme')" :aria-describedby="compact?undefined:themeHint" data-testid="theme-preference"><option value="system">{{t('system')}}</option><option value="black">{{t('black')}}</option><option value="gray">{{t('gray')}}</option><option value="soft">{{t('soft')}}</option><option value="white">{{t('white')}}</option></select><small v-if="!compact" :id="themeHint">{{t(theme==='system'?'preferencesSystemHint':'preferencesThemeHint')}}</small></label>
  </div>
</template>
<style scoped>
.preference-caption{display:flex;align-items:center;gap:7px;color:var(--ink);font-weight:600}
.preference-caption svg{color:var(--muted)}
.preference-controls label{min-width:0}
.preference-controls select{min-height:38px}
.preference-controls small{font-size:12px;font-weight:400;color:var(--muted);line-height:1.6}
</style>
