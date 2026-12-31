<script setup>
import { ref, computed, onMounted, onBeforeUnmount, watch, nextTick } from 'vue'
import { store } from '../store.js'
import { api } from '../api.js'
import { toast, askText, askConfirm, copyText } from '../ui.js'
import ServerToolsPanel from './ServerToolsPanel.vue'
import TerminalPane from './TerminalPane.vue'
import DropSelect from './DropSelect.vue'
import SftpPanel from './SftpPanel.vue'
import PanelResizer from './PanelResizer.vue'
import { usePanelWidth } from '../resize.js'

const sessW = usePanelWidth('term-sessions', 300, 200, 480)

const props = defineProps({ conn: Object })
const emit = defineEmits(['close', 'select'])

const splitPct = ref(58)
const splitRef = ref(null)
const pane1 = ref(null)
const pane2 = ref(null)
const splitMode = ref(false)
const activePane = ref(1)
const status1 = ref('idle')
const status2 = ref('idle')
const dragging = ref(false)

const STATUS_TEXT = { idle: '未连接', connecting: '连接中…', connected: '已连接', closed: '已断开' }
const status = computed(() => (activePane.value === 2 && splitMode.value ? status2.value : status1.value))
const toolsPanel = ref(null)
const quickOpen = ref(false)
const fontPct = ref(Number(localStorage.getItem('ops_ssh_term_font') || 13.5) || 13.5)
const TERM_THEMES = {
  dark: { label: '深色', bg: '#0b0f14', fg: '#dbe6f5' },
  midnight: { label: '午夜蓝', bg: '#0b1324', fg: '#d7e3ff' },
  light: { label: '浅色', bg: '#fbfcfe', fg: '#1f2937' }
}
const termTheme = ref(localStorage.getItem('ops_ssh_term_theme') || 'dark')
const sshList = computed(() => store.connections.filter((c) => c.type === 'SSH'))

const DEFAULT_QUICK = [
  { group: '系统巡检', name: '查看负载 / 运行时间', cmd: 'uptime' },
  { group: '系统巡检', name: '内存使用', cmd: 'free -h' },
  { group: '系统巡检', name: '磁盘使用', cmd: 'df -h' },
  { group: '系统巡检', name: 'CPU 占用 Top 15', cmd: 'ps aux --sort=-%cpu | head -n 16' },
  { group: '系统巡检', name: '监听端口', cmd: 'ss -tulnp 2>/dev/null || netstat -tulnp 2>/dev/null' },
  { group: 'Docker', name: '运行中的容器', cmd: 'docker ps --format "table {{.Names}}\\t{{.Image}}\\t{{.Status}}\\t{{.Ports}}"' },
  { group: 'Docker', name: '容器日志（最近 200 行）', cmd: 'docker logs --tail 200 {container}' },
  { group: '日志排查', name: '跟踪日志尾部', cmd: 'tail -f /var/log/{logfile}' }
]
const QUICK_KEY = 'ops_ssh_quick_cmds_v1'
function readQuick() {
  try {
    const arr = JSON.parse(localStorage.getItem(QUICK_KEY) || 'null')
    return Array.isArray(arr) && arr.length ? arr : DEFAULT_QUICK
  } catch (e) { return DEFAULT_QUICK.slice() }
}
const quickCmds = ref(readQuick())
const quickNew = ref({ group: '', name: '', cmd: '' })
async function pushPrefs() {
  try {
    await api.put('/api/prefs', { sshQuickCmds: quickCmds.value, sshTermFont: fontPct.value, sshTermTheme: termTheme.value })
  } catch (e) { /* prefs sync is best-effort */ }
}
function saveQuick() { try { localStorage.setItem(QUICK_KEY, JSON.stringify(quickCmds.value)) } catch (e) { /* ignore */ } pushPrefs() }
async function loadPrefs() {
  try {
    const p = await api.get('/api/prefs')
    const v = (p && p.values) || {}
    if (Array.isArray(v.sshQuickCmds) && v.sshQuickCmds.length) {
      quickCmds.value = v.sshQuickCmds
      try { localStorage.setItem(QUICK_KEY, JSON.stringify(quickCmds.value)) } catch (e) { /* ignore */ }
    }
    if (Number(v.sshTermFont) >= 10) {
      fontPct.value = Number(v.sshTermFont)
      try { localStorage.setItem('ops_ssh_term_font', String(fontPct.value)) } catch (e) { /* ignore */ }
    }
    if (v.sshTermTheme && TERM_THEMES[v.sshTermTheme]) {
      termTheme.value = v.sshTermTheme
      try { localStorage.setItem('ops_ssh_term_theme', termTheme.value) } catch (e) { /* ignore */ }
    }
  } catch (e) { /* ignore */ }
}
function addQuickCmd() {
  const q = quickNew.value
  if (!q.name.trim() || !q.cmd.trim()) return toast('请填写快捷命令名称和命令内容', 'error')
  quickCmds.value = [{ group: q.group.trim() || '自定义', name: q.name.trim(), cmd: q.cmd.trim() }, ...quickCmds.value]
  q.group = q.name = q.cmd = ''
  saveQuick()
  toast('已添加快捷命令', 'success', 1800)
}
const quickGrouped = computed(() => {
  const m = new Map()
  for (const c of quickCmds.value) {
    const g = c.group || '自定义'
    if (!m.has(g)) m.set(g, [])
    m.get(g).push(c)
  }
  return Array.from(m.entries()).map(([name, items]) => ({ name, items }))
})

const HIST_KEY = 'ops_ssh_cmd_history_' + props.conn.id
function readHist() {
  try {
    const a = JSON.parse(localStorage.getItem(HIST_KEY) || '[]')
    return Array.isArray(a) ? a.filter((x) => typeof x === 'string').slice(0, 200) : []
  } catch (e) { return [] }
}
const cmdHistory = ref(readHist())
function saveHist() { try { localStorage.setItem(HIST_KEY, JSON.stringify(cmdHistory.value.slice(0, 200))) } catch (e) { /* ignore */ } }
const histQ = ref('')
const histFiltered = computed(() => {
  const q = histQ.value.trim().toLowerCase()
  return cmdHistory.value.filter((c) => !q || c.toLowerCase().includes(q))
})
function recordHistory(cmd) {
  const t = String(cmd || '').trim()
  if (!t) return
  cmdHistory.value = [t, ...cmdHistory.value.filter((x) => x !== t)].slice(0, 200)
  saveHist()
}
function activeTerm() {
  if (activePane.value === 2 && splitMode.value) return pane2.value
  return pane1.value
}
function sendToTerminal(data) {
  const p = activeTerm()
  if (!p || !p.send(data)) {
    toast('终端尚未连接，无法发送命令', 'info')
    return
  }
  p.focus()
}
async function runQuickCommand(c) {
  let cmd = String(c.cmd || '')
  const varMatches = Array.from(cmd.matchAll(/\{([A-Za-z0-9_]+)\}/g)).map((m) => m[1])
  for (const v of Array.from(new Set(varMatches))) {
    const val = await askText('填写参数 ' + v, '', '替换命令中的 {' + v + '}')
    if (val === null || val === undefined) return
    cmd = cmd.split('{' + v + '}').join(String(val))
  }
  if (!cmd.endsWith(String.fromCharCode(10)) && !cmd.endsWith(String.fromCharCode(13))) cmd += String.fromCharCode(10)
  recordHistory(cmd.trim())
  sendToTerminal(cmd)
  quickOpen.value = false
  toast('已发送命令到终端', 'success', 1400)
}
async function delQuickCmd(c) {
  if (!(await askConfirm('确定删除快捷命令「' + c.name + '」吗？', '删除快捷命令'))) return
  quickCmds.value = quickCmds.value.filter((x) => x !== c)
  saveQuick()
}

const searchOpen = ref(false)
const searchQ = ref('')
const searchHits = ref([])
const searchIdx = ref(-1)
function runTermSearch() {
  const p = activeTerm()
  if (!p) return
  const q = searchQ.value
  searchHits.value = []
  searchIdx.value = -1
  if (!q) return
  const lines = p.bufferLines()
  for (let i = 0; i < lines.length; i++) {
    const text = lines[i]
    const col = text.toLowerCase().indexOf(q.toLowerCase())
    if (col >= 0) searchHits.value.push({ line: i, col, text: text.slice(0, 120) })
    if (searchHits.value.length >= 500) break
  }
  if (searchHits.value.length) jumpSearch(0)
  else toast('未找到匹配内容', 'info', 1500)
}
function jumpSearch(idx) {
  const hits = searchHits.value
  if (!hits.length) return
  searchIdx.value = (idx + hits.length) % hits.length
  const h = hits[searchIdx.value]
  const p = activeTerm()
  if (p) {
    p.scrollTo(Math.max(0, h.line - 2))
    p.select(h.col, h.line, searchQ.value.length)
  }
}
function nextSearch(dir) { if (searchHits.value.length) jumpSearch(searchIdx.value + dir) }
function setFont(delta) {
  fontPct.value = Math.max(10, Math.min(24, Math.round((fontPct.value + delta) * 2) / 2))
  try { localStorage.setItem('ops_ssh_term_font', String(fontPct.value)) } catch (e) { /* ignore */ }
  pushPrefs()
}
function setTermTheme(name) {
  termTheme.value = name
  try { localStorage.setItem('ops_ssh_term_theme', name) } catch (e) { /* ignore */ }
  pushPrefs()
}
function clearTerm() {
  const p = activeTerm()
  if (p) p.clear()
}
function reconnect() {
  const p = activeTerm()
  if (p) p.connect()
}
function toggleSplit() {
  splitMode.value = !splitMode.value
  if (splitMode.value) activePane.value = 2
  else activePane.value = 1
  nextTick(() => { if (pane1.value) pane1.value.fit(); if (pane2.value) pane2.value.fit() })
}

function startDrag(e) {
  e.preventDefault()
  const split = splitRef.value
  if (!split) return
  dragging.value = true
  document.body.style.userSelect = 'none'
  const rect = split.getBoundingClientRect()
  const onMove = (ev) => {
    if (!dragging.value) return
    let pct = ((ev.clientY - rect.top) / rect.height) * 100
    pct = Math.max(25, Math.min(78, pct))
    splitPct.value = Math.round(pct)
    requestAnimationFrame(() => { if (pane1.value) pane1.value.fit(); if (pane2.value) pane2.value.fit() })
  }
  const onUp = () => {
    dragging.value = false
    window.removeEventListener('mousemove', onMove)
    window.removeEventListener('mouseup', onUp)
    document.body.style.userSelect = ''
    if (pane1.value) pane1.value.fit()
    if (pane2.value) pane2.value.fit()
  }
  window.addEventListener('mousemove', onMove)
  window.addEventListener('mouseup', onUp)
}

function onTyped(cmd) { recordHistory(cmd) }
function reloadPrefs() { loadPrefs() }

watch(() => props.conn?.id, () => {
  status1.value = 'idle'
  status2.value = 'idle'
  splitMode.value = false
  activePane.value = 1
  cmdHistory.value = readHist()
  nextTick(() => { if (pane1.value) pane1.value.fit() })
})
onMounted(() => {
  loadPrefs()
  window.addEventListener('ops-prefs-changed', reloadPrefs)
})
onBeforeUnmount(() => {
  window.removeEventListener('ops-prefs-changed', reloadPrefs)
})
</script>

<template>
  <div class="split">
    <aside class="list-panel fs-sessions" :style="{ width: sessW + 'px' }">
      <div class="lp-head">
        <div class="lp-title">会话 <span class="count">{{ sshList.length }}</span></div>
        <span class="hint">单击左侧切换</span>
      </div>
      <div class="lp-scroll">
        <button v-for="s in sshList" :key="s.id" class="fs-sess-row" :class="{ active: s.id === conn.id }" @click="emit('select', s.id)">
          <span class="dot" :class="{ ok: s.id === store.opsTerminalConn }"></span>
          <span style="min-width: 0; flex: 1">
            <div class="fs-name">{{ s.name }}</div>
            <div class="fs-addr">{{ s.username }}@{{ s.host }}:{{ s.port }}</div>
          </span>
        </button>
      </div>
      <div class="lp-foot">终端与 SFTP 共享同一 SSH 连接</div>
    </aside>
    <PanelResizer v-model="sessW" :min="200" :max="480" :default-width="300" />

    <section class="main-panel fs-workspace">
      <div class="term-head">
        <div class="term-tabs">
          <button class="term-tab active"><span class="dot" :class="{ ok: status === 'connected' }"></span> {{ conn.name }} <span class="tx" @click="emit('close')">×</span></button>
          <span v-if="splitMode" class="badge badge-gray" title="点击终端区域可切换当前操作的分屏">分屏 {{ activePane }}/2</span>
        </div>
        <div class="term-actions">
          <span class="status-pill" :class="status"><span class="dot" :class="status === 'connected' ? 'ok' : status === 'connecting' ? 'warn' : ''"></span>{{ STATUS_TEXT[status] }}</span>
          <span class="mono dim">{{ conn.username }}@{{ conn.host }}:{{ conn.port }}</span>
          <button class="btn btn-sm" :class="{ 'btn-active': splitMode }" title="左右分屏终端" @click="toggleSplit">{{ splitMode ? '取消分屏' : '分屏' }}</button>
          <button class="btn btn-sm" title="在终端回滚缓冲区中搜索" @click="searchOpen = !searchOpen">搜索</button>
          <button class="btn btn-sm" :class="{ 'btn-active': quickOpen }" title="快捷命令与历史" @click="quickOpen = !quickOpen">快捷命令</button>
          <button class="btn btn-sm" title="服务器监控 / 进程 / 端口 / 系统信息 / 批量执行" @click="toolsPanel = { tab: 'monitor' }">工具</button>
          <button class="btn btn-sm" title="减小字号" @click="setFont(-0.5)">A-</button>
          <button class="btn btn-sm" title="增大字号" @click="setFont(0.5)">A+</button>
          <div style="width: 96px"><DropSelect size="sm" :model-value="termTheme" :options="Object.keys(TERM_THEMES).map((k) => ({ label: TERM_THEMES[k].label, value: k }))" @update:model-value="setTermTheme" /></div>
          <button class="btn btn-sm" @click="clearTerm">清屏</button>
          <button class="btn btn-sm" @click="reconnect">重连</button>
          <button class="btn btn-sm" @click="emit('close')">关闭</button>
        </div>
      </div>

      <div v-if="searchOpen" class="term-search-bar">
        <span class="hint">终端搜索</span>
        <input v-model="searchQ" class="input mono" style="height: 27px; width: 260px; font-size: 12px" placeholder="输入关键字回车搜索" @keyup.enter="runTermSearch" />
        <button class="btn btn-sm" @click="runTermSearch">搜索</button>
        <button class="btn btn-sm" :disabled="!searchHits.length" @click="nextSearch(-1)">↑</button>
        <button class="btn btn-sm" :disabled="!searchHits.length" @click="nextSearch(1)">↓</button>
        <span class="hint">{{ searchHits.length ? (searchIdx + 1) + ' / ' + searchHits.length : (searchQ ? '无结果' : '') }}</span>
        <button class="btn btn-ghost btn-sm icon-only" @click="searchOpen = false">✕</button>
      </div>

      <div v-if="quickOpen" class="fs-quick-panel">
        <div class="fs-quick-col">
          <div class="fs-quick-title">快捷命令 <span class="hint">{{ quickCmds.length }} 条</span></div>
          <div class="fs-quick-scroll">
            <template v-for="g in quickGrouped" :key="g.name">
              <div class="fs-quick-group">{{ g.name }}</div>
              <div v-for="c in g.items" :key="c.name + c.cmd" class="fs-quick-row">
                <button class="fs-quick-btn" :title="c.cmd" @click="runQuickCommand(c)"><b>{{ c.name }}</b><span class="mono">{{ c.cmd }}</span></button>
                <button class="btn btn-ghost btn-sm icon-only" title="复制命令" @click="copyText(c.cmd, '命令')">⎘</button>
                <button v-if="!DEFAULT_QUICK.some((d) => d.name === c.name)" class="btn btn-ghost btn-sm icon-only" title="删除" @click="delQuickCmd(c)">×</button>
              </div>
            </template>
          </div>
          <div class="fs-quick-add">
            <input v-model="quickNew.group" class="input" placeholder="分组（可选）" />
            <input v-model="quickNew.name" class="input" placeholder="名称" />
            <input v-model="quickNew.cmd" class="input mono" placeholder="命令，可用 {参数}" @keyup.enter="addQuickCmd" />
            <button class="btn btn-primary btn-sm" @click="addQuickCmd">添加</button>
          </div>
        </div>
        <div class="fs-quick-col">
          <div class="fs-quick-title">命令历史 <span class="hint">{{ cmdHistory.length }} 条</span>
            <span class="flex1"></span>
            <input v-model="histQ" class="input" style="height: 24px; width: 110px; font-size: 11px" placeholder="筛选历史" />
            <button class="btn btn-ghost btn-sm" :disabled="!cmdHistory.length" @click="copyText(cmdHistory.join(String.fromCharCode(10)), '命令历史')">复制</button>
            <button class="btn btn-ghost btn-sm" :disabled="!cmdHistory.length" @click="cmdHistory = []; saveHist()">清空</button>
          </div>
          <div class="fs-quick-scroll">
            <button v-for="(h, i) in histFiltered" :key="i" class="fs-hist-row mono" :title="h" @click="recordHistory(h); sendToTerminal(h + String.fromCharCode(10))">{{ h }}</button>
            <div v-if="!histFiltered.length" class="lp-empty">暂无历史记录，执行命令后会自动记录（最多 200 条）</div>
          </div>
        </div>
      </div>

      <div ref="splitRef" class="fs-split">
        <div id="fs-term" :style="{ flex: '0 0 ' + splitPct + '%' }">
          <div class="term-split" :class="{ split: splitMode }">
            <div class="term-pane" :class="{ active: activePane === 1 && splitMode }" @mousedown="activePane = 1">
              <div v-if="splitMode" class="term-pane-tag">终端 1</div>
              <TerminalPane ref="pane1" :conn-id="conn.id" :conn-name="conn.name" :host="conn.host" :username="conn.username" :port="conn.port" :font-size="fontPct" :theme-name="termTheme" @status="status1 = $event" @typed="onTyped" />
            </div>
            <div v-if="splitMode" class="term-pane" :class="{ active: activePane === 2 }" @mousedown="activePane = 2">
              <div class="term-pane-tag">终端 2</div>
              <TerminalPane ref="pane2" :conn-id="conn.id" :conn-name="conn.name" :host="conn.host" :username="conn.username" :port="conn.port" :font-size="fontPct" :theme-name="termTheme" @status="status2 = $event" @typed="onTyped" />
            </div>
          </div>
        </div>
        <div class="fs-divider" title="拖动调整终端 / 文件管理高度" @mousedown="startDrag"></div>
        <SftpPanel :conn-id="conn.id" />
      </div>

      <div class="term-foot">
        <span>WebSocket + PTY 真实会话 · 支持 vim / top / htop · 支持左右分屏 · 拖动中间分隔条调整高度</span>
      </div>
    </section>
    <ServerToolsPanel v-if="toolsPanel" :conn-id="conn.id" :initial-tab="toolsPanel.tab" @close="toolsPanel = null" />
  </div>
</template>
