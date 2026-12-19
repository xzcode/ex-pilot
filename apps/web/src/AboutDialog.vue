<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue'
import { get } from './api'
import { usePreferences } from './preferences'
import WorkspaceIcon from './WorkspaceIcon.vue'
import brandIcon from '../../../assets/ex-brand/icon.png'
import { useDialogFocus } from './dialogFocus'

interface ProductInfo {
  product: string; version: string; milestone: string; channel: string; buildRevision: string;
  javaVersion: string; osName: string; osArchitecture: string;
  database: {schemaVersion: number; compatibility: string; automaticUpgradeBackup: boolean};
  updates: {mode: string; signed: boolean}
}
const emit = defineEmits<{close:[]}>()
const { t } = usePreferences()
const dialog = ref<HTMLDialogElement>(), info = ref<ProductInfo>()
const {keepFocus}=useDialogFocus(dialog)
const loading = ref(false), failed = ref(false), copied = ref(false), copyFailed = ref(false)
const abort = new AbortController()
let disposed = false
function productInfo(value: unknown): ProductInfo {
  if (!value || typeof value !== 'object') throw new Error('Invalid product metadata')
  const item = value as ProductInfo
  const text = [item.product,item.version,item.milestone,item.channel,item.buildRevision,item.javaVersion,item.osName,item.osArchitecture,item.database?.compatibility,item.updates?.mode]
  if (text.some(value => typeof value !== 'string' || !value || value.length > 160 || /[\u0000-\u001f]/.test(value))
    || !/^(?:[0-9a-f]{40}|unknown)$/.test(item.buildRevision)
    || !Number.isSafeInteger(item.database?.schemaVersion) || item.database.schemaVersion < 0
    || typeof item.database?.automaticUpgradeBackup !== 'boolean' || typeof item.updates?.signed !== 'boolean') throw new Error('Invalid product metadata')
  return item
}
// Deliberately enumerate the supported metadata. Future API fields must not silently enter a copied report.
const summary = computed(() => info.value ? JSON.stringify({
  product:info.value.product, version:info.value.version, milestone:info.value.milestone,
  channel:info.value.channel, buildRevision:info.value.buildRevision,
  javaVersion:info.value.javaVersion, osName:info.value.osName, osArchitecture:info.value.osArchitecture,
  database:{schemaVersion:info.value.database.schemaVersion,compatibility:info.value.database.compatibility,automaticUpgradeBackup:info.value.database.automaticUpgradeBackup},
  updates:{mode:info.value.updates.mode,signed:info.value.updates.signed}
},null,2) : '')
async function refresh() {
  if (loading.value) return
  loading.value = true; failed.value = false; copied.value = false; copyFailed.value = false; info.value = undefined
  try { const result = productInfo(await get<unknown>('/system/info',abort.signal)); if (!disposed) info.value = result }
  catch { if (!disposed) failed.value = true }
  finally { if (!disposed) loading.value = false }
}
async function copy() {
  if (!summary.value || loading.value || failed.value) return
  copied.value = false; copyFailed.value = false
  const captured = summary.value
  try { await navigator.clipboard.writeText(captured); if (!disposed && captured === summary.value && !loading.value && !failed.value) copied.value = true }
  catch { if (!disposed && captured === summary.value && !loading.value && !failed.value) copyFailed.value = true }
}
onMounted(() => { void refresh() })
onUnmounted(() => { disposed = true; abort.abort() })
</script>

<template>
  <dialog ref="dialog" class="about-dialog" aria-labelledby="about-title" aria-describedby="about-note" :aria-busy="loading" @keydown="keepFocus" @close="emit('close')">
    <header class="about-heading"><div class="about-brand"><img :src="brandIcon" width="48" height="48" alt=""><div><p class="eyebrow">EX Pilot</p><h2 id="about-title">{{t('aboutTitle')}}</h2></div></div><button type="button" class="icon-button" :aria-label="t('aboutClose')" autofocus @click="dialog?.close()"><WorkspaceIcon name="close" /></button></header>
    <div class="about-content">
    <p id="about-note" class="muted">{{t('aboutNote')}}</p>
    <p v-if="loading" class="about-status muted" role="status">{{t('busy')}}</p>
    <p v-if="failed" class="about-status about-error" role="alert">{{t('aboutLoadFailed')}}</p>
    <template v-if="info">
      <div class="about-badges"><span class="pill">{{info.channel==='DEVELOPMENT'?t('aboutDevelopment'):info.channel}}</span><span v-if="!info.updates.signed" class="pill">{{t('aboutUnsigned')}}</span></div>
      <dl class="about-facts">
        <dt>{{t('aboutVersion')}}</dt><dd data-info="version"><strong>{{info.version}}</strong><span class="muted"> · {{info.milestone}}</span></dd>
        <dt>{{t('aboutBuild')}}</dt><dd data-info="build"><code>{{info.buildRevision==='unknown'?t('aboutUnknown'):info.buildRevision}}</code></dd>
        <dt>{{t('aboutRuntime')}}</dt><dd>{{info.javaVersion}}</dd>
        <dt>{{t('aboutPlatform')}}</dt><dd>{{info.osName}} · {{info.osArchitecture}}</dd>
        <dt>{{t('aboutData')}}</dt><dd data-info="data"><b>v{{info.database.schemaVersion}}</b><span class="muted"> · {{info.database.compatibility==='CURRENT'?t('aboutDataCurrent'):info.database.compatibility}}</span></dd>
        <dt>{{t('aboutUpgradeBackup')}}</dt><dd>{{info.database.automaticUpgradeBackup?t('aboutBackupEnabled'):t('aboutBackupUnavailable')}}</dd>
        <dt>{{t('aboutUpdates')}}</dt><dd>{{info.updates.mode==='MANUAL'?t('aboutManual'):info.updates.mode}}</dd>
      </dl>
      <p class="about-update-note">{{t('aboutManualNote')}}</p>
      <details class="about-summary" :open="copyFailed"><summary>{{t('aboutSummary')}}</summary><pre tabindex="0">{{summary}}</pre></details>
      <p class="muted">{{t('aboutPrivacy')}}</p>
    </template>
    </div>
    <div class="about-footer">
      <p v-if="copied" class="about-copy-status" role="status">{{t('aboutCopied')}}</p>
      <p v-if="copyFailed" class="about-copy-status" role="status">{{t('aboutCopyFailed')}}</p>
      <div class="about-actions"><button type="button" class="primary" :disabled="!info || loading || failed" @click="copy">{{t('aboutCopy')}}</button><button type="button" :disabled="loading" @click="refresh">{{t('refresh')}}</button></div>
    </div>
  </dialog>
</template>
<style scoped>
.about-dialog[open]{display:flex;flex-direction:column;overflow:hidden;padding:0}
.about-heading{flex:none;padding:24px 24px 14px;margin:0}
.about-content{flex:1;min-height:0;overflow:auto;overscroll-behavior:contain;scrollbar-width:thin;padding:0 24px 20px}
.about-footer{flex:none;padding:16px 24px;border-top:1px solid var(--line);background:var(--panel)}
.about-footer .about-copy-status{margin:0 0 12px;font-size:12px;line-height:1.6}
.about-brand{display:flex;align-items:center;gap:14px;min-width:0}
.about-brand img{flex:none;object-fit:contain}
.about-brand h2{margin-top:4px}
.about-facts{padding:16px;border:1px solid var(--line);border-radius:12px;background:var(--input);row-gap:14px}
.about-facts code{font-size:11px;line-height:1.6}
.about-actions{padding:0;margin:0;border:0}
.about-actions button{display:inline-flex;align-items:center;justify-content:center;gap:8px;min-height:38px}
.about-summary{border:1px solid var(--line);border-radius:10px;padding:12px;background:var(--input)}
.about-summary summary{color:var(--ink)}
@media(max-width:560px){.about-heading{padding:18px 18px 14px}.about-content{padding:0 18px 18px}.about-footer{padding:14px 18px}.about-brand img{width:40px;height:40px}.about-brand{gap:10px}.about-facts{padding:12px}.about-actions{flex-wrap:wrap}}
</style>
