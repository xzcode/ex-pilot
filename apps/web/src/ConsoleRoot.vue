<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import App from './App.vue'
import RemoteConsole from './RemoteConsole.vue'
import { consoleSession, type ConsoleSession } from './remoteAccess'
import { usePreferences } from './preferences'
import brandIcon from '../../../assets/ex-brand/icon.png'
const { t } = usePreferences()
const state = ref<ConsoleSession>(), failed = ref(false), loading = ref(false)
let disposed = false
const abort = new AbortController()
async function load() {
  if (loading.value) return
  loading.value = true; failed.value = false
  try { const value = await consoleSession(abort.signal); if (!disposed) state.value = value }
  catch { if (!disposed) failed.value = true }
  finally { if (!disposed) loading.value = false }
}
onMounted(() => void load())
onUnmounted(() => { disposed = true; abort.abort() })
</script>
<template>
  <App v-if="state?.mode==='local'" />
  <RemoteConsole v-else-if="state?.mode==='remote'" :initial="state" @consumed="state={mode:'remote',authenticated:false}" />
  <main v-else class="access-boot" :aria-busy="loading">
    <img :src="brandIcon" width="64" height="64" alt=""><h1>Execvori EX</h1>
    <p :role="failed?'alert':'status'">{{failed?t('accessBootstrapError'):t('accessAuthChecking')}}</p>
    <button v-if="failed" :disabled="loading" @click="load">{{t('refresh')}}</button>
  </main>
</template>
