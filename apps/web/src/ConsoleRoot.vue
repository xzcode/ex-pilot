<script setup lang="ts">
import { onMounted, onUnmounted, ref, shallowRef, type Component } from 'vue'
import { consoleSession, type ConsoleSession } from './remoteAccess'
import { usePreferences } from './preferences'
import brandIcon from '../../../assets/ex-brand/icon.png'
import WorkspaceIcon from './WorkspaceIcon.vue'
const { t } = usePreferences()
const state = ref<ConsoleSession>(), failed = ref(false), loading = ref(false)
const consoleComponent = shallowRef<Component>()
let disposed = false
const abort = new AbortController()
async function load() {
  if (loading.value) return
  loading.value = true; failed.value = false
  try {
    const value = await consoleSession(abort.signal)
    if (disposed) return
    // Load only the selected surface. Phones do not download the local administration workbench.
    const component = value.mode === 'local' ? (await import('./App.vue')).default : (await import('./RemoteConsole.vue')).default
    if (!disposed) { consoleComponent.value = component; state.value = value }
  }
  catch { if (!disposed) failed.value = true }
  finally { if (!disposed) loading.value = false }
}
onMounted(() => void load())
onUnmounted(() => { disposed = true; abort.abort() })
</script>
<template>
  <component :is="consoleComponent" v-if="state?.mode==='local'" />
  <component :is="consoleComponent" v-else-if="state?.mode==='remote'" :initial="state" @consumed="state={mode:'remote',authenticated:false}" />
  <main v-else class="access-boot" :aria-busy="loading">
    <div class="boot-card" :class="{'boot-failed':failed}">
      <img :src="brandIcon" width="64" height="64" alt=""><h1>EX Pilot</h1>
      <div class="boot-status"><span v-if="!failed" class="boot-spinner" aria-hidden="true"></span><WorkspaceIcon v-else name="info" :size="20"/><p :role="failed?'alert':'status'">{{failed?t('accessBootstrapError'):t('accessAuthChecking')}}</p></div>
      <p class="boot-hint">{{failed?t('accessBootRetryHint'):t('accessBootHint')}}</p>
      <button v-if="failed" class="primary" :disabled="loading" @click="load"><WorkspaceIcon name="refresh" :size="17"/>{{t('refresh')}}</button>
    </div>
  </main>
</template>
<style scoped>
.access-boot{background:var(--bg);min-height:100dvh}
.boot-card{display:flex;flex-direction:column;align-items:center;gap:18px;width:min(460px,100%);padding:42px 32px;border:1px solid var(--line);border-radius:20px;background:var(--panel);box-shadow:0 20px 70px color-mix(in srgb,var(--ink) 4%,transparent)}
.boot-card>img{width:58px;height:58px;object-fit:contain}
.boot-card h1{font-size:25px;letter-spacing:-.8px;font-weight:650}
.boot-status{display:flex;align-items:center;justify-content:center;gap:10px;color:var(--muted);font-size:13px;line-height:1.6;margin-top:6px}
.boot-status>svg{color:var(--danger);flex-shrink:0}
.boot-hint{color:var(--muted);font-size:12px;line-height:1.7;max-width:32ch}
.boot-card button{display:inline-flex;align-items:center;gap:8px;min-height:40px;padding:8px 16px;margin-top:4px}
.boot-spinner{width:18px;height:18px;flex-shrink:0;border:2px solid var(--line);border-top-color:var(--accent);border-radius:50%;animation:boot-spin 1s linear infinite}
@keyframes boot-spin{to{transform:rotate(360deg)}}
@media(prefers-reduced-motion:reduce){.boot-spinner{animation:none;border-color:var(--accent);opacity:.7}}
@media(max-width:480px){.boot-card{padding:32px 24px;border-radius:16px}.boot-card h1{font-size:23px}}
</style>
