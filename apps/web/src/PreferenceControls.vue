<script setup lang="ts">
import { usePreferences } from './preferences'
const { locale, theme, t } = usePreferences()
</script>

<template>
  <div class="preference-controls">
    <label><span>{{t('language')}}</span><select v-model="locale" :aria-label="t('language')" data-testid="language-preference"><option value="system">{{t('system')}}</option><option value="en" lang="en">English</option><option value="zh" lang="zh-CN">简体中文</option></select></label>
    <label><span>{{t('theme')}}</span><select v-model="theme" :aria-label="t('theme')" data-testid="theme-preference"><option value="system">{{t('system')}}</option><option value="black">{{t('black')}}</option><option value="gray">{{t('gray')}}</option><option value="soft">{{t('soft')}}</option><option value="white">{{t('white')}}</option></select></label>
  </div>
</template>
