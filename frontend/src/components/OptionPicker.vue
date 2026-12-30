<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'

const props = defineProps({
  options: { type: Array, default: () => [] },
  modelValue: { type: String, default: '' },
  multiple: { type: Boolean, default: false },
  title: { type: String, default: '选择值' },
  anchorId: { type: String, default: '' }
})
const emit = defineEmits(['update:modelValue', 'close'])

const panel = ref(null)
const pos = ref({ left: 0, top: 0 })

const selectedSet = computed(() => {
  if (!props.multiple) return new Set([String(props.modelValue == null ? '' : props.modelValue)])
  return new Set(String(props.modelValue == null ? '' : props.modelValue).split(',').map((s) => s.trim()).filter(Boolean))
})

function pick(opt) {
  if (!props.multiple) {
    emit('update:modelValue', opt)
    return
  }
  const set = new Set(selectedSet.value)
  if (set.has(opt)) set.delete(opt)
  else set.add(opt)
  emit('update:modelValue', props.options.filter((o) => set.has(o)).join(','))
}

function clearValue() {
  emit('update:modelValue', '')
}

function place() {
  const el = panel.value
  let anchor = props.anchorId ? document.getElementById(props.anchorId) : null
  if (!anchor) {
    const anchors = Array.from(document.querySelectorAll('.cell-input.editing'))
    anchor = anchors.find((a) => a.getClientRects().length > 0) || anchors[0]
  }
  if (!el || !anchor) return
  const r = anchor.getBoundingClientRect()
  const w = el.offsetWidth || 230
  const h = el.offsetHeight || 260
  let left = r.left
  if (left + w > window.innerWidth - 8) left = window.innerWidth - w - 8
  if (left < 8) left = 8
  let top = r.bottom + 5
  if (top + h > window.innerHeight - 8 && r.top - h - 5 > 8) top = r.top - h - 5
  else if (top + h > window.innerHeight - 8) top = Math.max(8, window.innerHeight - h - 8)
  pos.value = { left, top }
}

onMounted(() => {
  nextTick(place)
  window.addEventListener('resize', place)
  window.addEventListener('scroll', place, true)
})
onBeforeUnmount(() => {
  window.removeEventListener('resize', place)
  window.removeEventListener('scroll', place, true)
})
</script>

<template>
  <Teleport to="body">
    <div ref="panel" class="dtp-pop opt-pop" :style="{ left: pos.left + 'px', top: pos.top + 'px' }" @mousedown.stop>
      <div class="dtp-head">
        <span class="dtp-title">{{ title }}</span>
        <button type="button" class="dtp-x" title="关闭" @mousedown.prevent @click="emit('close')">✕</button>
      </div>
      <div class="opt-list">
        <button
          v-for="opt in options"
          :key="opt"
          type="button"
          class="opt-item"
          :class="{ selected: selectedSet.has(opt) }"
          @mousedown.prevent
          @click="pick(opt)"
        >
          <span class="opt-check">{{ selectedSet.has(opt) ? '✓' : '' }}</span>
          <span class="opt-label">{{ opt }}</span>
        </button>
        <div v-if="!options.length" class="ds-empty">没有可选项</div>
      </div>
      <div class="dtp-foot">
        <button type="button" class="dtp-btn" @mousedown.prevent @click="clearValue">清除</button>
        <span class="spacer"></span>
        <button type="button" class="dtp-btn primary" @mousedown.prevent @click="emit('close')">完成</button>
      </div>
    </div>
  </Teleport>
</template>
