<script setup>
import { computed, ref, watch } from 'vue'

const props = defineProps({
  value: { default: null },
  label: { type: String, default: '' },
  signal: { type: Object, default: null }
})

const open = ref(true)
watch(
  () => props.signal && props.signal.v,
  () => {
    if (props.signal) open.value = !!props.signal.open
  }
)

const isObj = (v) => v !== null && typeof v === 'object'
const isArray = computed(() => Array.isArray(props.value))
const entries = computed(() => {
  if (Array.isArray(props.value)) return props.value.map((v, i) => [String(i), v])
  if (isObj(props.value)) return Object.entries(props.value)
  return []
})
const typeClass = (v) => (v === null ? 'null' : typeof v === 'string' ? 'str' : typeof v === 'number' ? 'num' : typeof v === 'boolean' ? 'bool' : 'obj')
const primitive = (v) => (v === null ? 'null' : typeof v === 'string' ? JSON.stringify(v) : String(v))
const colLabel = (k) => (isArray.value ? '[' + k + ']' : k)
</script>

<template>
  <div class="jt-node">
    <template v-if="isObj(value)">
      <div class="jt-line">
        <button class="jt-toggle" :title="open ? '折叠' : '展开'" @click="open = !open">{{ open ? '▾' : '▸' }}</button>
        <span v-if="label" class="jt-key">{{ label }}</span><span v-if="label" class="jt-colon">: </span>
        <span class="jt-brace">{{ isArray ? '[' : '{' }}</span>
        <template v-if="open">
          <span class="jt-count">{{ entries.length }} {{ isArray ? '项' : '个字段' }}</span>
        </template>
        <template v-else>
          <span class="jt-collapsed">… {{ entries.length }} {{ isArray ? '项' : '个字段' }}</span>
          <span class="jt-brace">{{ isArray ? ']' : '}' }}</span>
        </template>
      </div>
      <template v-if="open">
        <div class="jt-children">
          <JsonTree v-for="([k, v], i) in entries" :key="k + '-' + i" :value="v" :label="colLabel(k)" :signal="signal" />
        </div>
        <div class="jt-line jt-close"><span class="jt-spacer"></span><span class="jt-brace">{{ isArray ? ']' : '}' }}</span></div>
      </template>
    </template>
    <div v-else class="jt-line">
      <span class="jt-spacer"></span>
      <span v-if="label" class="jt-key">{{ label }}</span><span v-if="label" class="jt-colon">: </span>
      <span class="jt-val" :class="typeClass(value)">{{ primitive(value) }}</span>
    </div>
  </div>
</template>
