<script setup>
import { ref, computed, onMounted, onBeforeUnmount, nextTick, watch } from 'vue'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'
import { store } from '../store.js'
import { toast } from '../ui.js'
import SftpPanel from './SftpPanel.vue'
import PanelResizer from './PanelResizer.vue'
import { usePanelWidth } from '../resize.js'

const sessW = usePanelWidth('term-sessions', 300, 200, 480)

const props = defineProps({ conn: Object })
const emit = defineEmits(['close', 'select'])

const status = ref('idle')
const splitPct = ref(58)
const termHost = ref(null)
const splitRef = ref(null)

let term = null
let fitAddon = null
let ws = null
let ro = null
let seq = 0
let fitTimer = 0
let dragging = false

const STATUS_TEXT = { idle: '未连接', connecting: '连接中…', connected: '已连接', closed: '已断开' }
const sshList = computed(() => store.connections.filter((c) => c.type === 'SSH'))

function cleanup() {
  seq++
  if (ro) { ro.disconnect(); ro = null }
  if (ws) {
    const s = ws
    ws = null
    s.onopen = s.onmessage = s.onclose = s.onerror = null
    try { s.close() } catch (e) { /* ignore */ }
  }
  if (term) {
    try { term.dispose() } catch (e) { /* ignore */ }
    term = null
  }
  fitAddon = null
}

function fit() {
  if (!fitAddon || !termHost.value) return
  try { fitAddon.fit() } catch (e) { /* ignore */ }
}

function connect() {
  if (!termHost.value || !props.conn) return
  cleanup()
  const mySeq = ++seq
  status.value = 'connecting'
  const c = props.conn

  term = new Terminal({
    fontSize: 13.5,
    fontFamily: "'JetBrains Mono', 'Cascadia Code', Consolas, monospace",
    cursorBlink: true,
    scrollback: 5000,
    theme: {
      background: '#0b0f14', foreground: '#dbe6f5', cursor: '#34d399', cursorAccent: '#0b0f14',
      selectionBackground: 'rgba(52, 211, 153, 0.28)',
      black: '#0b1018', red: '#f87171', green: '#34d399', yellow: '#fbbf24',
      blue: '#60a5fa', magenta: '#a78bfa', cyan: '#22d3ee', white: '#dbe6f5',
      brightBlack: '#5b687a', brightRed: '#fca5a5', brightGreen: '#6ee7b7', brightYellow: '#fde68a',
      brightBlue: '#93c5fd', brightMagenta: '#c4b5fd', brightCyan: '#67e8f9', brightWhite: '#f8fafc'
    }
  })
  fitAddon = new FitAddon()
  term.loadAddon(fitAddon)
  term.open(termHost.value)
  fit()
  term.writeln(`\x1b[36m● 正在连接 ${c.name} (${c.username || ''}@${c.host}:${c.port}) ...\x1b[0m`)

  term.onData((data) => {
    if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ type: 'input', data }))
  })
  term.onResize(({ cols, rows }) => {
    if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ type: 'resize', cols, rows }))
  })

  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  const socket = new WebSocket(`${proto}://${location.host}/ws/terminal/${c.id}`)
  ws = socket
  socket.onopen = () => {
    if (mySeq !== seq) return
    if (term) socket.send(JSON.stringify({ type: 'resize', cols: term.cols, rows: term.rows }))
    term?.focus()
  }
  socket.onmessage = (ev) => {
    if (mySeq !== seq || !term) return
    let msg
    try { msg = JSON.parse(ev.data) } catch (e) { return }
    if (msg.type === 'output') term.write(msg.data)
    else if (msg.type === 'connected') { status.value = 'connected'; term.focus() }
    else if (msg.type === 'error') { status.value = 'closed'; term.writeln(`\r\n\x1b[31m✖ ${msg.message}\x1b[0m`) }
    else if (msg.type === 'exit') { status.value = 'closed'; term.writeln('\r\n\x1b[90m[会话已结束]\x1b[0m') }
  }
  socket.onclose = () => {
    if (mySeq !== seq) return
    if (status.value !== 'closed') {
      status.value = 'closed'
      term?.writeln('\r\n\x1b[90m[连接已断开]\x1b[0m')
    }
  }
  socket.onerror = () => {
    if (mySeq !== seq) return
    if (status.value === 'connecting') status.value = 'closed'
  }

  ro = new ResizeObserver(() => {
    cancelAnimationFrame(fitTimer)
    fitTimer = requestAnimationFrame(fit)
  })
  ro.observe(termHost.value)
}

function startDrag(e) {
  e.preventDefault()
  const split = splitRef.value
  if (!split) return
  dragging = true
  document.body.style.userSelect = 'none'
  const rect = split.getBoundingClientRect()
  const onMove = (ev) => {
    if (!dragging) return
    let pct = ((ev.clientY - rect.top) / rect.height) * 100
    pct = Math.max(25, Math.min(78, pct))
    splitPct.value = Math.round(pct)
    requestAnimationFrame(fit)
  }
  const onUp = () => {
    dragging = false
    window.removeEventListener('mousemove', onMove)
    window.removeEventListener('mouseup', onUp)
    document.body.style.userSelect = ''
    fit()
  }
  window.addEventListener('mousemove', onMove)
  window.addEventListener('mouseup', onUp)
}

function clearTerm() {
  term?.clear()
}

onMounted(connect)
watch(() => props.conn?.id, () => { nextTick(connect) })
onBeforeUnmount(cleanup)
</script>

<template>
  <div class="split">
    <aside class="list-panel fs-sessions" :style="{ width: sessW + 'px' }">
      <div class="lp-head">
        <div class="lp-title">会话 <span class="count">{{ sshList.length }}</span></div>
        <span class="hint">双击左侧切换</span>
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
        </div>
        <div class="term-actions">
          <span class="status-pill" :class="status"><span class="dot" :class="status === 'connected' ? 'ok' : status === 'connecting' ? 'warn' : ''"></span>{{ STATUS_TEXT[status] }}</span>
          <span class="mono dim">{{ conn.username }}@{{ conn.host }}:{{ conn.port }}</span>
          <button class="btn btn-sm" @click="clearTerm">清屏</button>
          <button class="btn btn-sm" @click="connect">重连</button>
          <button class="btn btn-sm" @click="emit('close')">关闭</button>
        </div>
      </div>

      <div ref="splitRef" class="fs-split">
        <div id="fs-term" :style="{ flex: '0 0 ' + splitPct + '%' }">
          <div ref="termHost" class="term-host"></div>
        </div>
        <div class="fs-divider" title="拖动调整终端 / 文件管理高度" @mousedown="startDrag"></div>
        <SftpPanel :conn-id="conn.id" />
      </div>

      <div class="term-foot">
        <span>WebSocket + PTY 真实会话 · 支持 vim / top / htop · 拖动中间分隔条调整高度</span>
      </div>
    </section>
  </div>
</template>
