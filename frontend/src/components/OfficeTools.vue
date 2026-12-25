<script setup>
import { computed, ref, watch, onBeforeUnmount } from 'vue'
import { copyText, toast, fmtTime } from '../ui.js'

const props = defineProps({ tool: { type: String, default: 'word-count' } })
function copyVal(v) {
  copyText(String(v == null ? '' : v), '内容')
}

/* ============ 字数统计 ============ */
const wcIn = ref('OpsTool 是一个面向开发与运维的桌面工作台，支持 MySQL、Redis、JSON 格式化等常用工具。\nWrite once, run anywhere.')
const wcStats = computed(() => {
  const s = String(wcIn.value || '')
  const chars = s.length
  const noSpace = s.replace(/\s/g, '').length
  const cjk = (s.match(/[\u4e00-\u9fff]/g) || []).length
  const words = (s.match(/[A-Za-z0-9_]+/g) || []).length
  const lines = s === '' ? 0 : s.split(/\r\n|\r|\n/).length
  const paragraphs = s.trim() === '' ? 0 : s.trim().split(/\n\s*\n/).filter((p) => p.trim()).length
  const bytes = new TextEncoder().encode(s).length
  const readMin = Math.max(0.1, (cjk + words) / 400)
  return { chars, noSpace, cjk, words, lines, paragraphs, bytes, readMin: readMin < 1 ? '<1 分钟' : Math.round(readMin) + ' 分钟' }
})

/* ============ 待办 / 便签 ============ */
const TODO_KEY = 'ops_tool_todos'
const todos = ref((() => {
  try {
    const arr = JSON.parse(localStorage.getItem(TODO_KEY) || '[]')
    return Array.isArray(arr) ? arr : []
  } catch (e) { return [] }
})())
const todoText = ref('')
function persistTodos() {
  try { localStorage.setItem(TODO_KEY, JSON.stringify(todos.value)) } catch (e) { /* ignore */ }
}
function addTodo() {
  const t = todoText.value.trim()
  if (!t) return
  todos.value.unshift({ id: 't' + Date.now() + Math.random().toString(36).slice(2, 6), text: t, done: false, at: Date.now() })
  todoText.value = ''
  persistTodos()
}
function toggleTodo(item) {
  item.done = !item.done
  persistTodos()
}
function removeTodo(id) {
  todos.value = todos.value.filter((t) => t.id !== id)
  persistTodos()
}
function clearDoneTodos() {
  todos.value = todos.value.filter((t) => !t.done)
  persistTodos()
}
const todoDone = computed(() => todos.value.filter((t) => t.done).length)

/* ============ 番茄钟 ============ */
const POMO_MODES = [
  { key: 'focus', label: '专注', min: 25 },
  { key: 'short', label: '短休息', min: 5 },
  { key: 'long', label: '长休息', min: 15 }
]
const pomoMode = ref('focus')
const pomoRemain = ref(25 * 60)
const pomoRunning = ref(false)
let promoTimer = null
const pomoTotal = computed(() => (POMO_MODES.find((m) => m.key === pomoMode.value) || POMO_MODES[0]).min * 60)
const pomoText = computed(() => {
  const s = Math.max(0, pomoRemain.value)
  return String(Math.floor(s / 60)).padStart(2, '0') + ':' + String(s % 60).padStart(2, '0')
})
const pomoPct = computed(() => Math.min(100, Math.max(0, Math.round(((pomoTotal.value - pomoRemain.value) / pomoTotal.value) * 100))))
function stopPomoTimer() {
  if (promoTimer) {
    clearInterval(promoTimer)
    promoTimer = null
  }
}
function startPomo() {
  if (pomoRunning.value) return
  if (pomoRemain.value <= 0) pomoRemain.value = pomoTotal.value
  pomoRunning.value = true
  promoTimer = setInterval(() => {
    if (pomoRemain.value <= 1) {
      pomoRemain.value = 0
      pomoRunning.value = false
      stopPomoTimer()
      toast((POMO_MODES.find((m) => m.key === pomoMode.value) || {}).label + '结束！', 'success', 5000)
    } else {
      pomoRemain.value -= 1
    }
  }, 1000)
}
function pausePomo() {
  pomoRunning.value = false
  stopPomoTimer()
}
function resetPomo() {
  pausePomo()
  pomoRemain.value = pomoTotal.value
}
function setPomoMode(m) {
  pausePomo()
  pomoMode.value = m
  pomoRemain.value = (POMO_MODES.find((x) => x.key === m) || POMO_MODES[0]).min * 60
}
onBeforeUnmount(stopPomoTimer)

/* ============ 计算器 ============ */
const calcExpr = ref('')
const calcHistory = ref([])
const calcResult = computed(() => {
  const e = String(calcExpr.value || '').trim()
  if (!e) return { ok: false, text: '' }
  try {
    const v = calcEval(e)
    if (!Number.isFinite(v)) return { ok: false, text: '结果无效' }
    const text = Number.isInteger(v) ? String(v) : String(Number(v.toFixed(10)))
    return { ok: true, text }
  } catch (ex) {
    return { ok: false, text: ex.message || '表达式不完整' }
  }
})
function calcEval(expr) {
  const s = String(expr || '').replace(/×/g, '*').replace(/÷/g, '/').replace(/−/g, '-').replace(/π/g, 'pi').replace(/√/g, 'sqrt').replace(/\s+/g, '')
  let i = 0
  const eat = (ch) => {
    if (s[i] === ch) { i++; return true }
    return false
  }
  function parseExpr() {
    let v = parseTerm()
    for (;;) {
      if (eat('+')) v += parseTerm()
      else if (eat('-')) v -= parseTerm()
      else return v
    }
  }
  function parseTerm() {
    let v = parsePower()
    for (;;) {
      if (eat('*')) v *= parsePower()
      else if (eat('/')) {
        const d = parsePower()
        if (d === 0) throw new Error('除数不能为 0')
        v /= d
      } else if (eat('%')) v %= parsePower()
      else return v
    }
  }
  function parsePower() {
    const v = parseUnary()
    if (eat('^')) return Math.pow(v, parsePower())
    return v
  }
  function parseUnary() {
    if (eat('-')) return -parseUnary()
    if (eat('+')) return parseUnary()
    return parsePrimary()
  }
  function parsePrimary() {
    if (eat('(')) {
      const v = parseExpr()
      if (!eat(')')) throw new Error('缺少右括号')
      return v
    }
    const num = /^(\d+(\.\d*)?|\.\d+)/.exec(s.slice(i))
    if (num) {
      i += num[0].length
      return Number(num[0])
    }
    const word = /^[a-zA-Z]+/.exec(s.slice(i))
    if (word) {
      const name = word[0].toLowerCase()
      i += word[0].length
      if (name === 'pi') return Math.PI
      if (name === 'e') return Math.E
      if (eat('(')) {
        const arg = parseExpr()
        if (!eat(')')) throw new Error('缺少右括号')
        const fn = { sqrt: Math.sqrt, sin: Math.sin, cos: Math.cos, tan: Math.tan, log: Math.log10, ln: Math.log, abs: Math.abs, round: Math.round, floor: Math.floor, ceil: Math.ceil }[name]
        if (!fn) throw new Error('未知函数: ' + name)
        return fn(arg)
      }
      throw new Error('未知符号: ' + name)
    }
    throw new Error('表达式不完整')
  }
  const v = parseExpr()
  if (i < s.length) throw new Error('无法解析: ' + s.slice(i))
  return v
}
function calcPress(k) {
  if (k === 'C') { calcExpr.value = ''; return }
  if (k === '⌫') { calcExpr.value = calcExpr.value.slice(0, -1); return }
  if (k === '=') {
    if (calcResult.value.ok) {
      calcHistory.value.unshift({ expr: calcExpr.value, result: calcResult.value.text })
      calcHistory.value = calcHistory.value.slice(0, 12)
      calcExpr.value = calcResult.value.text
    }
    return
  }
  if (k === '√') { calcExpr.value += 'sqrt('; return }
  calcExpr.value += k
}
const CALC_KEYS = ['C', '⌫', '(', ')', '÷', '7', '8', '9', '×', '%', '4', '5', '6', '−', '√', '1', '2', '3', '+', '^', '0', '.', 'π', 'e', '=']
function copyCalc() {
  if (calcResult.value.ok) copyVal(calcResult.value.text)
}
</script>

<template>
  <!-- 字数统计 -->
  <template v-if="tool === 'word-count'">
    <div class="tool-grid-2 auto">
      <div class="tool-pane">
        <div class="pane-head">输入文本 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="wcIn = ''">清空</button></div>
        <div class="tool-pane-body">
          <textarea v-model="wcIn" class="tool-textarea mono" spellcheck="false" placeholder="在此输入或粘贴文本，右侧实时统计"></textarea>
        </div>
      </div>
      <div class="tool-pane">
        <div class="pane-head">统计结果</div>
        <div class="tool-pane-body">
          <div class="stat-grid">
            <div class="stat-card"><div class="sc-k">总字符数</div><div class="sc-v">{{ wcStats.chars }}</div></div>
            <div class="stat-card"><div class="sc-k">不含空白</div><div class="sc-v">{{ wcStats.noSpace }}</div></div>
            <div class="stat-card"><div class="sc-k">中文字符</div><div class="sc-v">{{ wcStats.cjk }}</div></div>
            <div class="stat-card"><div class="sc-k">英文 / 数字词</div><div class="sc-v">{{ wcStats.words }}</div></div>
            <div class="stat-card"><div class="sc-k">行数</div><div class="sc-v">{{ wcStats.lines }}</div></div>
            <div class="stat-card"><div class="sc-k">段落数</div><div class="sc-v">{{ wcStats.paragraphs }}</div></div>
            <div class="stat-card"><div class="sc-k">UTF-8 字节</div><div class="sc-v">{{ wcStats.bytes }}</div></div>
            <div class="stat-card"><div class="sc-k">预计阅读</div><div class="sc-v" style="font-size: 15px">{{ wcStats.readMin }}</div></div>
          </div>
        </div>
      </div>
    </div>
  </template>

  <!-- 待办 / 便签 -->
  <template v-else-if="tool === 'todo'">
    <div class="tool-pane">
      <div class="pane-head">待办 / 便签 <span class="flex1"></span><span class="hint">已完成 {{ todoDone }} / {{ todos.length }}</span>
        <button class="btn btn-ghost btn-sm" :disabled="!todoDone" @click="clearDoneTodos">清除已完成</button>
      </div>
      <div class="tool-pane-body">
        <div class="field-row">
          <input v-model="todoText" class="input" style="flex: 1" placeholder="输入待办事项，回车添加（自动保存在本机）" @keyup.enter="addTodo" />
          <button class="btn btn-primary btn-sm" @click="addTodo">添加</button>
        </div>
        <div class="todo-list">
          <div v-for="t in todos" :key="t.id" class="todo-item" :class="{ done: t.done }">
            <input type="checkbox" :checked="t.done" @change="toggleTodo(t)" />
            <span class="todo-text" @dblclick="toggleTodo(t)">{{ t.text }}</span>
            <span class="todo-time">{{ fmtTime(t.at) }}</span>
            <button class="btn btn-ghost btn-sm icon-only" title="删除" @click="removeTodo(t.id)">✕</button>
          </div>
          <div v-if="!todos.length" class="lp-empty">暂无待办，输入内容后按回车添加</div>
        </div>
      </div>
    </div>
  </template>

  <!-- 番茄钟 -->
  <template v-else-if="tool === 'pomodoro'">
    <div class="tool-pane">
      <div class="pane-head">番茄钟 <span class="flex1"></span>
        <div class="seg">
          <button v-for="m in POMO_MODES" :key="m.key" :class="{ on: pomoMode === m.key }" @click="setPomoMode(m.key)">{{ m.label }} {{ m.min }} 分</button>
        </div>
      </div>
      <div class="tool-pane-body" style="align-items: center; justify-content: center; padding: 24px">
        <div class="pomo-ring" :style="{ background: 'conic-gradient(var(--accent) ' + pomoPct + '%, #e8edf3 0)' }">
          <div class="pomo-inner">
            <div class="pomo-time mono">{{ pomoText }}</div>
            <div class="pomo-mode">{{ (POMO_MODES.find((m) => m.key === pomoMode) || {}).label }} · {{ pomoPct }}%</div>
          </div>
        </div>
        <div class="tool-actions" style="justify-content: center; margin-top: 14px">
          <button v-if="!pomoRunning" class="btn btn-primary btn-sm" @click="startPomo">开始</button>
          <button v-else class="btn btn-sm" @click="pausePomo">暂停</button>
          <button class="btn btn-sm" @click="resetPomo">重置</button>
        </div>
        <div class="hint" style="margin-top: 8px">专注 25 分钟，休息 5 分钟；切换分类或刷新页面会重置计时</div>
      </div>
    </div>
  </template>

  <!-- 计算器 -->
  <template v-else-if="tool === 'calculator'">
    <div class="tool-grid-2 auto">
      <div class="tool-pane">
        <div class="pane-head">计算器</div>
        <div class="tool-pane-body">
          <input v-model="calcExpr" class="input mono calc-expr" placeholder="输入表达式，如 (12+8)*3/2 或 sqrt(16)+2^3" @keyup.enter="calcPress('=')" />
          <div class="calc-result mono" :class="{ err: calcExpr && !calcResult.ok }">
            <span v-if="calcExpr && calcResult.ok">= {{ calcResult.text }}</span>
            <span v-else-if="calcExpr">{{ calcResult.text }}</span>
            <span v-else class="hint">支持 + - × ÷ % ^ ( ) 以及 sqrt / sin / cos / tan / log / ln / abs / pi / e</span>
          </div>
          <div class="calc-grid">
            <button v-for="k in CALC_KEYS" :key="k" class="calc-key mono" :class="{ op: ['÷', '×', '−', '+', '^', '%'].includes(k), eq: k === '=', fn: ['C', '⌫', '(', ')', '√'].includes(k) }" @click="calcPress(k)">{{ k }}</button>
          </div>
        </div>
      </div>
      <div class="tool-pane">
        <div class="pane-head">计算历史 <span class="flex1"></span><button class="btn btn-ghost btn-sm" :disabled="!calcHistory.length" @click="calcHistory = []">清空</button></div>
        <div class="tool-pane-body">
          <div v-if="calcHistory.length" class="kv-list">
            <div v-for="(h, i) in calcHistory" :key="i" class="kv-row" style="cursor: pointer" @click="calcExpr = h.expr">
              <span class="kv-k" style="width: auto; flex: 1">{{ h.expr }}</span>
              <span class="kv-v" style="flex: none; font-weight: 650">= {{ h.result }}</span>
              <button class="btn btn-ghost btn-sm" @click.stop="copyVal(h.result)">复制</button>
            </div>
          </div>
          <div v-else class="lp-empty">按回车或点击 = 后，计算记录会显示在这里，点击可回填表达式</div>
        </div>
      </div>
    </div>
  </template>
</template>
