<script setup>
import { ref, computed, watch } from 'vue'
import { downloadText, safeFileName, fileStamp } from '../exporters.js'
import { toast, copyText } from '../ui.js'

const props = defineProps({
  result: { type: Object, required: true },
  tableName: { type: String, default: 'query_result' }
})
const emit = defineEmits(['close'])

const type = ref('bar')
const labelIdx = ref(0)
const valueIdx = ref(1)
const topN = ref(20)
const COLORS = ['#22b534', '#0ea5e9', '#7c3aed', '#f59e0b', '#ec4899', '#14b8a6', '#ef4444', '#6366f1', '#84cc16', '#f97316']

const cols = computed(() => (props.result && props.result.columns) || [])
const allRows = computed(() => (props.result && props.result.rows) || [])

function isNumericCol(ci) {
  let hits = 0
  for (const r of allRows.value.slice(0, 50)) {
    const v = r[ci]
    if (v === null || v === undefined || v === '') continue
    if (Number.isFinite(Number(v))) hits++
  }
  return hits > 0
}

watch(cols, (list) => {
  labelIdx.value = 0
  const n = list.findIndex((c, i) => i > 0 && isNumericCol(i))
  valueIdx.value = n >= 0 ? n : Math.min(1, Math.max(0, list.length - 1))
}, { immediate: true })

const points = computed(() => {
  const rows = allRows.value
  const li = labelIdx.value
  const vi = valueIdx.value
  const out = []
  for (const r of rows) {
    const raw = r[vi]
    let val = Number(raw)
    if (!Number.isFinite(val)) val = 0
    const label = r[li] === null || r[li] === undefined ? '(NULL)' : String(r[li])
    out.push({ label, value: val })
  }
  return out.slice(0, Math.max(1, Math.min(500, Number(topN.value) || 20)))
})

const maxVal = computed(() => Math.max(1, ...points.value.map((p) => Math.abs(p.value))))
const svg = computed(() => {
  const pts = points.value
  const W = 760, H = 400, padL = 58, padR = 24, padT = 24, padB = 70
  const cw = W - padL - padR, ch = H - padT - padB
  let s = '<svg xmlns="http://www.w3.org/2000/svg" width="' + W + '" height="' + H + '" viewBox="0 0 ' + W + ' ' + H + '">'
  s += '<rect width="100%" height="100%" fill="#ffffff"/>'
  s += '<text x="16" y="18" font-size="13" font-weight="700" fill="#111827">' + esc((props.result && props.result.kind === 'rows' ? '查询结果图表' : '结果图表')) + '</text>'
  if (!pts.length) {
    s += '<text x="' + W / 2 + '" y="' + H / 2 + '" text-anchor="middle" font-size="13" fill="#94a3b8">暂无数据</text></svg>'
    return s
  }
  if (type.value === 'pie') {
    const cx = W / 2, cy = H / 2 + 10, R = Math.min(cw, ch) / 2 - 10
    const total = pts.reduce((a, p) => a + Math.max(0, p.value), 0) || 1
    let ang = -Math.PI / 2
    pts.forEach((p, i) => {
      const frac = Math.max(0, p.value) / total
      if (frac <= 0) return
      const a2 = ang + frac * Math.PI * 2
      const x1 = cx + R * Math.cos(ang), y1 = cy + R * Math.sin(ang)
      const x2 = cx + R * Math.cos(a2), y2 = cy + R * Math.sin(a2)
      const large = frac > 0.5 ? 1 : 0
      s += '<path d="M' + cx + ',' + cy + ' L' + x1.toFixed(1) + ',' + y1.toFixed(1) + ' A' + R + ',' + R + ' 0 ' + large + ' 1 ' + x2.toFixed(1) + ',' + y2.toFixed(1) + ' Z" fill="' + COLORS[i % COLORS.length] + '" stroke="#fff" stroke-width="1.2"/>'
      ang = a2
    })
    const lx = W - 190, ly = 54
    pts.slice(0, 12).forEach((p, i) => {
      s += '<rect x="' + lx + '" y="' + (ly + i * 20) + '" width="10" height="10" rx="2" fill="' + COLORS[i % COLORS.length] + '"/>'
      const lbl = (p.label.length > 12 ? p.label.slice(0, 12) + '…' : p.label) + '  ' + p.value
      s += '<text x="' + (lx + 16) + '" y="' + (ly + i * 20 + 9) + '" font-size="11" fill="#475569">' + esc(lbl) + '</text>'
    })
    s += '</svg>'
    return s
  }
  // grid/axes
  for (let i = 0; i <= 4; i++) {
    const y = padT + ch - (ch * i) / 4
    s += '<line x1="' + padL + '" y1="' + y + '" x2="' + (W - padR) + '" y2="' + y + '" stroke="#e5e7eb"/>'
    s += '<text x="' + (padL - 6) + '" y="' + (y + 4) + '" text-anchor="end" font-size="10.5" fill="#94a3b8">' + esc(fmtNum(maxVal.value * i / 4)) + '</text>'
  }
  const step = cw / pts.length
  const barW = Math.max(4, Math.min(46, step * 0.62))
  if (type.value === 'bar') {
    pts.forEach((p, i) => {
      const h = Math.abs(p.value) / maxVal.value * ch
      const x = padL + i * step + (step - barW) / 2
      const y = padT + ch - h
      s += '<rect x="' + x.toFixed(1) + '" y="' + y.toFixed(1) + '" width="' + barW + '" height="' + h.toFixed(1) + '" rx="3" fill="' + COLORS[i % COLORS.length] + '"/>'
      s += '<text x="' + (x + barW / 2) + '" y="' + (H - padB + 14) + '" text-anchor="end" transform="rotate(-35 ' + (x + barW / 2) + ' ' + (H - padB + 14) + ')" font-size="10" fill="#64748b">' + esc(short(p.label, 10)) + '</text>'
    })
  } else {
    let path = ''
    pts.forEach((p, i) => {
      const x = padL + i * step + step / 2
      const y = padT + ch - Math.abs(p.value) / maxVal.value * ch
      path += (i === 0 ? 'M' : ' L') + x.toFixed(1) + ',' + y.toFixed(1)
    })
    s += '<path d="' + path + '" fill="none" stroke="#22b534" stroke-width="2.5" stroke-linejoin="round"/>'
    pts.forEach((p, i) => {
      const x = padL + i * step + step / 2
      const y = padT + ch - Math.abs(p.value) / maxVal.value * ch
      s += '<circle cx="' + x.toFixed(1) + '" cy="' + y.toFixed(1) + '" r="3.5" fill="#22b534"/>'
      s += '<text x="' + x.toFixed(1) + '" y="' + (H - padB + 14) + '" text-anchor="end" transform="rotate(-35 ' + x.toFixed(1) + ' ' + (H - padB + 14) + ')" font-size="10" fill="#64748b">' + esc(short(p.label, 10)) + '</text>'
    })
  }
  s += '</svg>'
  return s
})
function fmtNum(v) { return Math.abs(v) >= 1000 ? (v / 1000).toFixed(1) + 'k' : String(Math.round(v * 100) / 100) }
function short(s, n) { return s.length > n ? s.slice(0, n) + '…' : s }
function esc(s) { return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;') }
function download() {
  downloadText(safeFileName(props.tableName || 'query') + '-chart-' + fileStamp() + '.svg', svg.value, 'image/svg+xml;charset=utf-8')
  toast('已下载 SVG 图表', 'success')
}
</script>

<template>
  <div class="modal-mask" @click.self="emit('close')">
    <div class="modal" style="width: 860px">
      <div class="modal-head">
        <h3>查询结果图表</h3>
        <button class="btn btn-ghost btn-sm" @click="emit('close')">✕</button>
      </div>
      <div class="modal-body">
        <div class="chart-bar">
          <div class="seg">
            <button :class="{ on: type === 'bar' }" @click="type = 'bar'">柱状图</button>
            <button :class="{ on: type === 'line' }" @click="type = 'line'">折线图</button>
            <button :class="{ on: type === 'pie' }" @click="type = 'pie'">饼图</button>
          </div>
          <label>分类列</label>
          <div style="width: 170px"><DropSelect size="sm" :model-value="String(labelIdx)" :options="cols.map((c, i) => ({ label: c.label, value: String(i) }))" @update:model-value="(v) => (labelIdx = Number(v))" /></div>
          <label>数值列</label>
          <div style="width: 170px"><DropSelect size="sm" :model-value="String(valueIdx)" :options="cols.map((c, i) => ({ label: c.label, value: String(i) }))" @update:model-value="(v) => (valueIdx = Number(v))" /></div>
          <label>最多显示</label>
          <input v-model.number="topN" type="number" min="1" max="500" class="input mono" style="width: 74px; height: 28px" />
          <span class="flex1"></span>
          <button class="btn btn-sm" @click="download">下载 SVG</button>
        </div>
        <div class="chart-svg-wrap" v-html="svg"></div>
        <div class="hint">图表基于当前查询结果在本地生成，不会上传数据。</div>
      </div>
      <div class="modal-foot">
        <span class="spacer"></span>
        <button class="btn-primary btn" @click="emit('close')">关闭</button>
      </div>
    </div>
  </div>
</template>
