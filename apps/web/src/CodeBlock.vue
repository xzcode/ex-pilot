<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { usePreferences } from './preferences'
const props = defineProps<{code:string;language?:string}>()
const { t } = usePreferences()
const copied = ref<'yes'|'failed'>()
watch(() => props.code, () => { copied.value = undefined })
const languages:Record<string,string> = {js:'javascript',jsx:'javascript',ts:'typescript',tsx:'typescript',py:'python',sh:'shell',bash:'shell',yml:'yaml'}
const language = computed(() => languages[(props.language ?? '').toLowerCase()] ?? (props.language ?? '').toLowerCase())
const keywords = new Set(('abstract as assert async await boolean break case catch class const continue def default delete do double elif else enum except export extends false final finally float for from function if implements import in instanceof int interface let long match native new nonlocal null of package pass private protected public raise readonly record return select set short static string super switch synchronized this throw throws true try typeof undefined union var void volatile while with yield and or not None True False SELECT FROM WHERE JOIN LEFT RIGHT INNER OUTER ON GROUP BY ORDER HAVING LIMIT INSERT INTO UPDATE DELETE VALUES CREATE TABLE ALTER DROP AS NULL AND OR NOT').split(' '))
const tokens = computed(() => {
  const source = props.code
  if (!['javascript','typescript','java','python','json','shell','sql','yaml','css','html','xml'].includes(language.value) || source.length > 131072) return [{text:source,kind:''}]
  // Token text is always rendered by Vue. Highlighting never constructs HTML.
  const pattern = /("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\x60(?:\\.|[^\x60\\])*\x60|\/\*[\s\S]*?\*\/|\/\/[^\n]*|#[^\n]*|--[^\n]*|\b\d+(?:\.\d+)?\b|\b[A-Za-z_$][\w$]*\b)/g
  const result:{text:string;kind:string}[] = []
  let offset = 0
  for (const match of source.matchAll(pattern)) {
    const index = match.index ?? 0, text = match[0]
    if (index > offset) result.push({text:source.slice(offset,index),kind:''})
    const comment = /^(?:\/\/|\/\*|#|--)/.test(text)
    const kind = comment ? 'comment' : /^["'\x60]/.test(text) ? 'string' : /^\d/.test(text) ? 'number' : keywords.has(text) ? 'keyword' : ''
    result.push({text,kind}); offset = index + text.length
  }
  if (offset < source.length) result.push({text:source.slice(offset),kind:''})
  return result
})
async function copy() {
  const content = props.code
  copied.value = undefined
  try {
    await navigator.clipboard.writeText(content)
    if (content === props.code) copied.value = 'yes'
  } catch { if (content === props.code) copied.value = 'failed' }
}
</script>
<template>
  <figure class="chat-code">
    <figcaption><span>{{language || t('chatCodeLanguage')}}</span><button type="button" @click="copy"><svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.4" aria-hidden="true"><rect x="7" y="7" width="9" height="10" rx="2"/><path d="M12 7V5a2 2 0 0 0-2-2H5a2 2 0 0 0-2 2v6a2 2 0 0 0 2 2h2"/></svg>{{t('chatCodeCopy')}}</button></figcaption>
    <pre tabindex="0"><code :data-language="language"><span v-for="(token,index) in tokens" :key="index" :class="token.kind?'syntax-'+token.kind:undefined">{{token.text}}</span></code></pre>
    <p v-if="copied" role="status">{{copied==='yes'?t('chatCopied'):t('chatCopyFailed')}}</p>
  </figure>
</template>
