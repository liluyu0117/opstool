<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'

const props = defineProps({
  modelValue: { type: String, default: '' },
  type: { type: String, default: 'date' },
  anchorId: { type: String, default: '' }
})
const emit = defineEmits(['update:modelValue', 'close'])

const pad = (n) => String(n).padStart(2, '0')
const kind = computed(() => String(props.type || 'date').toLowerCase().split('(')[0].trim())
const hasDate = computed(() => ['date', 'datetime', 'timestamp'].includes(kind.value))
const hasTime = computed(() => ['datetime', 'timestamp', 'time'].includes(kind.value))
const title = computed(() => kind.value === 'time' ? '选择时间' : (kind.value === 'date' ? '选择日期' : '选择日期时间'))

function nowParts() {
  const d = new Date()
  return { y: d.getFullYear(), m: d.getMonth() + 1, d: d.getDate(), hh: d.getHours(), mm: d.getMinutes(), ss: d.getSeconds() }
}
function clamp(n, min, max) {
  const x = Number(n)
  if (!Number.isFinite(x)) return min
  return Math.min(max, Math.max(min, Math.round(x)))
}
function parseValue(v) {
  const txt = String(v == null ? '' : v).trim()
  const out = { ...nowParts() }
  if (kind.value === 'time') {
    out.hh = 0; out.mm = 0; out.ss = 0
    const tm = txt.match(/^(\d{1,2}):(\d{1,2})(?::(\d{1,2}))?/)
    if (tm) { out.hh = clamp(tm[1], 0, 23); out.mm = clamp(tm[2], 0, 59); out.ss = tm[3] ? clamp(tm[3], 0, 59) : 0 }
    return out
  }
  let matched = false
  const dm = txt.match(/^(\d{4})[-/](\d{1,2})[-/](\d{1,2})/)
  if (dm) {
    out.y = clamp(dm[1], 1, 9999)
    out.m = clamp(dm[2], 1, 12)
    out.d = clamp(dm[3], 1, 31)
    matched = true
  }
  const tm = txt.match(/[ T](\d{1,2}):(\d{1,2})(?::(\d{1,2}))?/)
  if (tm) {
    out.hh = clamp(tm[1], 0, 23)
    out.mm = clamp(tm[2], 0, 59)
    out.ss = tm[3] ? clamp(tm[3], 0, 59) : 0
  } else if (kind.value !== 'date') {
    out.hh = 0; out.mm = 0; out.ss = 0
  }
  if (!matched) {
    const n = nowParts()
    out.y = n.y; out.m = n.m; out.d = n.d
  }
  return out
}

const cur = reactive(parseValue(props.modelValue))
const viewY = ref(cur.y)
const viewM = ref(cur.m)
const panel = ref(null)
const pos = ref({ left: 0, top: 0 })
let insideEmit = false

watch(() => props.modelValue, (v) => {
  if (insideEmit) return
  const p = parseValue(v)
  Object.assign(cur, p)
  viewY.value = p.y
  viewM.value = p.m
  nextTick(scrollTimesIntoView)
})

const days = computed(() => {
  const y = viewY.value
  const m = viewM.value
  const first = new Date(y, m - 1, 1)
  const startWd = (first.getDay() + 6) % 7
  const start = new Date(y, m - 1, 1 - startWd)
  const today = nowParts()
  const list = []
  for (let i = 0; i < 42; i++) {
    const d = new Date(start.getFullYear(), start.getMonth(), start.getDate() + i)
    const yy = d.getFullYear(), mm = d.getMonth() + 1, dd = d.getDate()
    list.push({
      y: yy, m: mm, d: dd,
      other: mm !== m,
      today: yy === today.y && mm === today.m && dd === today.d,
      sel: yy === cur.y && mm === cur.m && dd === cur.d
    })
  }
  return list
})

function emitValue() {
  let s = ''
  if (kind.value === 'date') s = `${cur.y}-${pad(cur.m)}-${pad(cur.d)}`
  else if (kind.value === 'time') s = `${pad(cur.hh)}:${pad(cur.mm)}:${pad(cur.ss)}`
  else s = `${cur.y}-${pad(cur.m)}-${pad(cur.d)} ${pad(cur.hh)}:${pad(cur.mm)}:${pad(cur.ss)}`
  insideEmit = true
  emit('update:modelValue', s)
  nextTick(() => { insideEmit = false })
}

function shiftMonth(dir) {
  let y = viewY.value
  let m = viewM.value + dir
  if (m < 1) { m = 12; y-- }
  if (m > 12) { m = 1; y++ }
  viewY.value = y
  viewM.value = m
}
function pickDay(cell) {
  cur.y = cell.y; cur.m = cell.m; cur.d = cell.d
  viewY.value = cell.y; viewM.value = cell.m
  emitValue()
}
function pickToday() {
  const n = nowParts()
  cur.y = n.y; cur.m = n.m; cur.d = n.d
  viewY.value = n.y; viewM.value = n.m
  emitValue()
}
function pickNow() {
  const n = nowParts()
  cur.y = n.y; cur.m = n.m; cur.d = n.d; cur.hh = n.hh; cur.mm = n.mm; cur.ss = n.ss
  if (hasDate.value) { viewY.value = n.y; viewM.value = n.m }
  emitValue()
  nextTick(scrollTimesIntoView)
}
function setTime(part, v) {
  cur[part] = v
  emitValue()
  nextTick(scrollTimesIntoView)
}
function clearValue() {
  insideEmit = true
  emit('update:modelValue', '')
  nextTick(() => { insideEmit = false })
}

function place() {
  let anchor = props.anchorId ? document.getElementById(props.anchorId) : null
  if (!anchor) {
    const anchors = Array.from(document.querySelectorAll('.cell-input.editing'))
    anchor = anchors.find((a) => a.getClientRects().length > 0) || anchors[0]
  }
  const el = panel.value
  if (!anchor || !el) return
  const r = anchor.getBoundingClientRect()
  const w = el.offsetWidth || 276
  const h = el.offsetHeight || 360
  let left = r.left
  if (left + w > window.innerWidth - 8) left = window.innerWidth - w - 8
  if (left < 8) left = 8
  let top = r.bottom + 5
  if (top + h > window.innerHeight - 8 && r.top - h - 5 > 8) top = r.top - h - 5
  else if (top + h > window.innerHeight - 8) top = Math.max(8, window.innerHeight - h - 8)
  pos.value = { left, top }
}

function scrollTimesIntoView() {
  const el = panel.value
  if (!el) return
  el.querySelectorAll('.dtp-tlist').forEach((list) => {
    const act = list.querySelector('.dtp-titem.active')
    if (act && act.scrollIntoView) act.scrollIntoView({ block: 'nearest' })
  })
}

onMounted(() => {
  nextTick(() => {
    place()
    scrollTimesIntoView()
  })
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
    <div ref="panel" class="dtp-pop" :style="{ left: pos.left + 'px', top: pos.top + 'px' }" @mousedown.stop>
      <div class="dtp-head">
        <span class="dtp-title">{{ title }}</span>
        <button type="button" class="dtp-x" title="关闭" @mousedown.prevent @click="emit('close')">✕</button>
      </div>
      <template v-if="hasDate">
        <div class="dtp-cal-head">
          <button type="button" class="dtp-nav" title="上个月" @mousedown.prevent @click="shiftMonth(-1)">‹</button>
          <span class="dtp-cal-title">{{ viewY }}年{{ viewM }}月</span>
          <button type="button" class="dtp-nav" title="下个月" @mousedown.prevent @click="shiftMonth(1)">›</button>
        </div>
        <div class="dtp-wds"><span>一</span><span>二</span><span>三</span><span>四</span><span>五</span><span>六</span><span>日</span></div>
        <div class="dtp-grid">
          <button
            v-for="(c, i) in days"
            :key="i"
            type="button"
            class="dtp-day"
            :class="{ other: c.other, today: c.today, sel: c.sel }"
            @mousedown.prevent
            @click="pickDay(c)"
          >{{ c.d }}</button>
        </div>
      </template>
      <div v-if="hasTime" class="dtp-time">
        <div class="dtp-tcol">
          <div class="dtp-tlabel">时</div>
          <div class="dtp-tlist">
            <button v-for="n in 24" :key="'h' + n" type="button" class="dtp-titem" :class="{ active: cur.hh === n - 1 }" @mousedown.prevent @click="setTime('hh', n - 1)">{{ pad(n - 1) }}</button>
          </div>
        </div>
        <div class="dtp-tcol">
          <div class="dtp-tlabel">分</div>
          <div class="dtp-tlist">
            <button v-for="n in 60" :key="'m' + n" type="button" class="dtp-titem" :class="{ active: cur.mm === n - 1 }" @mousedown.prevent @click="setTime('mm', n - 1)">{{ pad(n - 1) }}</button>
          </div>
        </div>
        <div class="dtp-tcol">
          <div class="dtp-tlabel">秒</div>
          <div class="dtp-tlist">
            <button v-for="n in 60" :key="'s' + n" type="button" class="dtp-titem" :class="{ active: cur.ss === n - 1 }" @mousedown.prevent @click="setTime('ss', n - 1)">{{ pad(n - 1) }}</button>
          </div>
        </div>
      </div>
      <div class="dtp-foot">
        <button v-if="hasDate" type="button" class="dtp-btn" @mousedown.prevent @click="pickToday">今天</button>
        <button v-if="hasTime" type="button" class="dtp-btn" @mousedown.prevent @click="pickNow">现在</button>
        <span class="spacer"></span>
        <button type="button" class="dtp-btn" @mousedown.prevent @click="clearValue">清除</button>
        <button type="button" class="dtp-btn primary" @mousedown.prevent @click="emit('close')">完成</button>
      </div>
    </div>
  </Teleport>
</template>
