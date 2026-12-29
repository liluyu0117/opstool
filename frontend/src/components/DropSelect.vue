<script setup>
import { ref, computed, nextTick, onBeforeUnmount, watch } from 'vue'

const props = defineProps({
  modelValue: { type: [String, Number], default: '' },
  options: { type: Array, default: () => [] },
  placeholder: { type: String, default: '请选择' },
  disabled: { type: Boolean, default: false },
  searchable: { type: Boolean, default: false },
  mono: { type: Boolean, default: false },
  plain: { type: Boolean, default: false },
  size: { type: String, default: '' }
})
const emit = defineEmits(['update:modelValue', 'change'])

const open = ref(false)
const query = ref('')
const active = ref(0)
const trigger = ref(null)
const panel = ref(null)
const searchInput = ref(null)
const listRef = ref(null)
const pos = ref({ left: 0, top: 0, width: 200, up: false, maxH: 260 })

const norm = computed(() => (props.options || []).map((o) => {
  if (o == null) return { label: '', value: '', disabled: false, group: '' }
  if (typeof o !== 'object') return { label: String(o), value: String(o), disabled: false, group: '' }
  return {
    label: o.label == null ? String(o.value == null ? '' : o.value) : String(o.label),
    value: o.value == null ? '' : o.value,
    disabled: !!o.disabled,
    group: o.group ? String(o.group) : ''
  }
}))
const filtered = computed(() => {
  const q = (query.value || '').trim().toLowerCase()
  if (!q) return norm.value
  return norm.value.filter((o) => String(o.label).toLowerCase().includes(q) || (o.group && String(o.group).toLowerCase().includes(q)))
})
const showSearch = computed(() => props.searchable || norm.value.length > 10)
const currentLabel = computed(() => {
  const hit = norm.value.find((o) => o.value === props.modelValue)
  if (hit) return hit.label
  return props.modelValue === '' || props.modelValue == null ? '' : String(props.modelValue)
})

function showGroup(i) {
  const o = filtered.value[i]
  if (!o || !o.group) return false
  return i === 0 || filtered.value[i - 1].group !== o.group
}

function place() {
  const el = trigger.value
  if (!el) return
  const r = el.getBoundingClientRect()
  const gap = 6
  const spaceBelow = window.innerHeight - r.bottom - gap - 6
  const spaceAbove = r.top - gap - 6
  const searchH = showSearch.value ? 42 : 0
  const groupCount = filtered.value.reduce((n, o, i) => n + (showGroup(i) ? 1 : 0), 0)
  const want = Math.min(320, filtered.value.length * 28 + groupCount * 24 + 12) + searchH
  // prefer opening downward; only flip upward when there is little room below
  const up = spaceBelow < Math.min(want, 230) && spaceAbove > spaceBelow
  const maxH = Math.max(96, Math.min(300, (up ? spaceAbove : spaceBelow) - searchH - 14))
  const maxW = Math.max(160, Math.min(460, window.innerWidth - 16))
  const width = Math.min(Math.max(r.width, 200), maxW)
  let left = r.left
  if (left + width > window.innerWidth - 8) left = window.innerWidth - width - 8
  if (left < 8) left = 8
  pos.value = {
    left,
    top: up ? r.top - gap : r.bottom + gap,
    width,
    up,
    maxH
  }
}

function scrollActiveIntoView() {
  nextTick(() => {
    const el = listRef.value && listRef.value.querySelector('.ds-item.active')
    if (el && el.scrollIntoView) el.scrollIntoView({ block: 'nearest' })
  })
}

function close() {
  if (!open.value) return
  open.value = false
  window.removeEventListener('mousedown', onDocDown, true)
  window.removeEventListener('resize', close)
  window.removeEventListener('scroll', onScroll, true)
}

function onDocDown(e) {
  if (panel.value && panel.value.contains(e.target)) return
  if (trigger.value && trigger.value.contains(e.target)) return
  close()
}

function onScroll(e) {
  if (panel.value && e.target instanceof Node && panel.value.contains(e.target)) return
  close()
}

function toggle() {
  if (props.disabled) return
  if (open.value) {
    close()
    return
  }
  query.value = ''
  const idx = norm.value.findIndex((o) => o.value === props.modelValue && !o.disabled)
  active.value = idx >= 0 ? idx : Math.max(0, norm.value.findIndex((o) => !o.disabled))
  open.value = true
  nextTick(() => {
    place()
    window.addEventListener('mousedown', onDocDown, true)
    window.addEventListener('resize', close)
    window.addEventListener('scroll', onScroll, true)
    if (searchInput.value) searchInput.value.focus()
    scrollActiveIntoView()
  })
}

function pick(o) {
  if (!o || o.disabled) return
  if (o.value !== props.modelValue) {
    emit('update:modelValue', o.value)
    emit('change', o.value)
  }
  close()
  if (trigger.value) trigger.value.focus()
}

function moveActive(delta) {
  const list = filtered.value
  if (!list.length) return
  let i = active.value
  for (let step = 0; step < list.length; step++) {
    i = (i + delta + list.length) % list.length
    if (!list[i].disabled) {
      active.value = i
      break
    }
  }
  scrollActiveIntoView()
}

function onKey(e) {
  if (!open.value) {
    if (e.key === 'ArrowDown' || e.key === 'ArrowUp' || e.key === 'Enter' || e.key === ' ') {
      e.preventDefault()
      toggle()
    }
    return
  }
  if (e.key === 'ArrowDown') {
    e.preventDefault()
    moveActive(1)
  } else if (e.key === 'ArrowUp') {
    e.preventDefault()
    moveActive(-1)
  } else if (e.key === 'Home') {
    e.preventDefault()
    active.value = Math.max(0, filtered.value.findIndex((o) => !o.disabled))
    scrollActiveIntoView()
  } else if (e.key === 'End') {
    e.preventDefault()
    for (let i = filtered.value.length - 1; i >= 0; i--) {
      if (!filtered.value[i].disabled) { active.value = i; break }
    }
    scrollActiveIntoView()
  } else if (e.key === 'Enter') {
    e.preventDefault()
    if (filtered.value[active.value] && !filtered.value[active.value].disabled) pick(filtered.value[active.value])
  } else if (e.key === 'Escape') {
    e.preventDefault()
    e.stopPropagation()
    close()
    if (trigger.value) trigger.value.focus()
  } else if (e.key === 'Tab') {
    close()
  }
}

watch(query, () => {
  active.value = Math.max(0, filtered.value.findIndex((o) => !o.disabled))
})
watch(() => filtered.value.length, (n) => {
  if (active.value >= n) active.value = Math.max(0, n - 1)
})
onBeforeUnmount(close)
</script>

<template>
  <div class="ds-root">
    <button
      ref="trigger"
      type="button"
      class="ds-trigger"
      :class="{ open, mono, plain, sm: size === 'sm', xs: size === 'xs' }"
      :disabled="disabled"
      :title="currentLabel || placeholder"
      aria-haspopup="listbox"
      :aria-expanded="open"
      @click="toggle"
      @keydown="onKey"
    >
      <span class="ds-label" :class="{ placeholder: !currentLabel }">{{ currentLabel || placeholder }}</span>
      <svg class="ds-arrow" viewBox="0 0 24 24" width="12" height="12" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M6 9l6 6 6-6" /></svg>
    </button>
    <Teleport to="body">
      <div
        v-if="open"
        ref="panel"
        class="ds-panel"
        :class="{ mono }"
        :style="{ left: pos.left + 'px', top: pos.top + 'px', width: pos.width + 'px', transform: pos.up ? 'translateY(-100%)' : 'none' }"
        role="listbox"
        @keydown="onKey"
      >
        <div v-if="showSearch" class="ds-search">
          <input ref="searchInput" v-model="query" class="ds-search-input" placeholder="搜索…" spellcheck="false" />
        </div>
        <div ref="listRef" class="ds-list" :style="{ maxHeight: pos.maxH + 'px' }">
          <template v-for="(o, i) in filtered" :key="String(o.value) + '-' + i">
            <div v-if="showGroup(i)" class="ds-group-label">{{ o.group }}</div>
            <button
              type="button"
              class="ds-item"
              :class="{ active: i === active, selected: o.value === modelValue, disabled: !!o.disabled }"
              :title="o.label"
              role="option"
              :aria-selected="o.value === modelValue"
              @mouseenter="o.disabled ? null : (active = i)"
              @click="pick(o)"
            >
              <span class="ds-item-label">{{ o.label }}</span>
              <svg v-if="o.value === modelValue" class="ds-check" viewBox="0 0 24 24" width="13" height="13" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M20 6L9 17l-5-5" /></svg>
            </button>
          </template>
          <div v-if="!filtered.length" class="ds-empty">无匹配项</div>
        </div>
      </div>
    </Teleport>
  </div>
</template>
