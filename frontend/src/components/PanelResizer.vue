<script setup>
import { ref, onBeforeUnmount } from 'vue'

const props = defineProps({
  modelValue: { type: Number, required: true },
  min: { type: Number, default: 180 },
  max: { type: Number, default: 640 },
  defaultWidth: { type: Number, default: 0 },
  // 'left': the panel is to the left of this handle (drag right = wider)
  // 'right': the panel is to the right of this handle (drag left = wider)
  side: { type: String, default: 'left' }
})
const emit = defineEmits(['update:modelValue'])

const dragging = ref(false)
let startX = 0
let startW = 0

function onDown(e) {
  if (e.button !== 0) return
  e.preventDefault()
  dragging.value = true
  startX = e.clientX
  startW = props.modelValue
  window.addEventListener('mousemove', onMove)
  window.addEventListener('mouseup', onUp)
  document.body.classList.add('panel-resizing')
}

function onMove(e) {
  if (!dragging.value) return
  const dx = e.clientX - startX
  const delta = props.side === 'right' ? -dx : dx
  const w = Math.round(Math.min(props.max, Math.max(props.min, startW + delta)))
  emit('update:modelValue', w)
}

function onUp() {
  if (!dragging.value) return
  dragging.value = false
  window.removeEventListener('mousemove', onMove)
  window.removeEventListener('mouseup', onUp)
  document.body.classList.remove('panel-resizing')
}

function onDblClick() {
  if (props.defaultWidth > 0) emit('update:modelValue', props.defaultWidth)
}

onBeforeUnmount(onUp)
</script>

<template>
  <div
    class="panel-resizer"
    :class="{ dragging, right: side === 'right' }"
    title="拖动调整宽度，双击恢复默认"
    @mousedown="onDown"
    @dblclick="onDblClick"
  ></div>
</template>
