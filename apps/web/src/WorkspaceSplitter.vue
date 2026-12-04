<script setup lang="ts">
import { onUnmounted, ref } from 'vue'
const props = withDefaults(defineProps<{ modelValue:number; min:number; max:number; label:string; reverse?:boolean; reset:number }>(), {reverse:false})
const emit=defineEmits<{ 'update:modelValue':[value:number] }>()
const dragging=ref(false)
let startX=0, startWidth=0, target:HTMLElement|undefined, pointerId:number|undefined
function update(value:number) { emit('update:modelValue', Math.max(props.min,Math.min(props.max,Math.round(value)))) }
function end() {
  if (target && pointerId!==undefined && target.hasPointerCapture(pointerId)) target.releasePointerCapture(pointerId)
  target=undefined; pointerId=undefined; dragging.value=false
  document.documentElement.classList.remove('resizing-workspace')
}
function start(event:PointerEvent) {
  if (event.button!==0) return
  startX=event.clientX; startWidth=props.modelValue; dragging.value=true
  target=event.currentTarget as HTMLElement; pointerId=event.pointerId
  target.setPointerCapture(event.pointerId)
  document.documentElement.classList.add('resizing-workspace'); event.preventDefault()
}
function move(event:PointerEvent) { if(dragging.value) update(startWidth+(event.clientX-startX)*(props.reverse?-1:1)) }
function key(event:KeyboardEvent) {
  if(event.key==='Home') update(props.min)
  else if(event.key==='End') update(props.max)
  else if(event.key==='ArrowLeft'||event.key==='ArrowRight') update(props.modelValue+(event.key==='ArrowRight'?1:-1)*(props.reverse?-1:1)*(event.shiftKey?40:10))
  else if(event.key==='Enter') update(props.reset)
  else return
  event.preventDefault()
}
onUnmounted(end)
</script>
<template><div class="workspace-splitter" :class="{dragging}" role="separator" tabindex="0" aria-orientation="vertical" :aria-label="label" :aria-valuenow="modelValue" :aria-valuemin="min" :aria-valuemax="max" @pointerdown="start" @pointermove="move" @pointerup="end" @pointercancel="end" @lostpointercapture="end" @keydown="key" @dblclick="update(reset)" /></template>
