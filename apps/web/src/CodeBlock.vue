<script setup lang="ts">
import { computed, ref } from 'vue'
import { usePreferences } from './preferences'
const props = defineProps<{code:string;language?:string}>()
const { t } = usePreferences()
const copied = ref<'yes'|'failed'>()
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
  copied.value = undefined
  try { await navigator.clipboard.writeText(props.code); copied.value = 'yes' } catch { copied.value = 'failed' }
}
</script>
<template>
  <figure class="chat-code">
    <figcaption><span>{{language || t('chatCodeLanguage')}}</span><button type="button" @click="copy">{{t('chatCodeCopy')}}</button></figcaption>
    <pre><code :data-language="language"><span v-for="(token,index) in tokens" :key="index" :class="token.kind?'syntax-'+token.kind:undefined">{{token.text}}</span></code></pre>
    <p v-if="copied" role="status">{{copied==='yes'?t('chatCopied'):t('chatCopyFailed')}}</p>
  </figure>
</template>
