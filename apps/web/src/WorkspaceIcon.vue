<script setup lang="ts">
withDefaults(defineProps<{ name: string; size?: number }>(), { size: 18 })
const paths: Record<string, string> = {
  chat: 'M4 4h16v12H9l-5 4V4Z',
  folder: 'M3 7V5h6l2 2h10v13H3V7Z',
  plus: 'M12 5v14M5 12h14',
  close: 'm6 6 12 12M18 6 6 18',
  sidebar: 'M3 4h18v16H3V4Zm6 0v16',
  details: 'M3 4h18v16H3V4Zm12 0v16',
  settings: 'M9 3h6l1 3 3 1 2 5-2 5-3 1-1 3H9l-1-3-3-1-2-5 2-5 3-1 1-3Zm3 5a4 4 0 1 0 0 8 4 4 0 0 0 0-8Z',
  agents: 'M7 10a3 3 0 1 0 0-6 3 3 0 0 0 0 6Zm10 0a3 3 0 1 0 0-6 3 3 0 0 0 0 6ZM2 20v-4a4 4 0 0 1 4-4h2a4 4 0 0 1 4 4v4m0-4a4 4 0 0 1 4-4h2a4 4 0 0 1 4 4v4',
  workflow: 'M4 3h6v6H4V3Zm10 12h6v6h-6v-6ZM7 9v9h7m-4-12h7v9',
  terminal: 'm5 7 5 5-5 5m8 0h6',
  memory: 'M5 3h14v18H5V3Zm4 5h6m-6 4h6m-6 4h4M2 7h3m-3 5h3m-3 5h3',
  shield: 'm12 3 8 3v6c0 5-8 9-8 9s-8-4-8-9V6l8-3Zm-4 9 3 3 5-6',
  refresh: 'M20 7v5h-5M4 17v-5h5M5 8a8 8 0 0 1 13-3l2 3M4 16l2 3a8 8 0 0 0 13-3',
  send: 'm12 5 7 7m-7-7-7 7m7-7v15',
  chevron: 'm9 5 7 7-7 7',
  down: 'm6 9 6 6 6-6',
  search: 'M10 3a7 7 0 1 0 0 14 7 7 0 0 0 0-14Zm5 12 6 6',
  check: 'm5 12 4 4L19 6',
  activity: 'M2 12h5l3-8 4 16 3-8h5',
  file: 'M5 3h9l5 5v13H5V3Zm9 0v6h5M9 13h6m-6 4h6',
  globe: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Zm0 0c-5 5-5 13 0 18m0-18c5 5 5 13 0 18M3 12h18',
  monitor: 'M3 3h18v13H3V3Zm9 13v5m-5 0h10',
  palette: 'M12 3a9 9 0 1 0 0 18h2a2 2 0 0 0 2-2c0-2-2-2-2-4s3-2 5-2a2 2 0 0 0 2-2 9 9 0 0 0-9-8ZM7 10h.01M10 6h.01M15 6h.01M6 15h.01',
  info: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18Zm0 8v6m0-10h.01',
  code: 'm8 6-6 6 6 6m8-12 6 6-6 6M14 3l-4 18'
}
</script>
<template><svg :width="size" :height="size" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.65" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><path :d="paths[name] ?? paths.chat" /></svg></template>
