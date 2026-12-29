<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import DropSelect from './DropSelect.vue'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'
import { api } from '../api.js'
import { toast } from '../ui.js'

const props = defineProps({ target: Object })
const emit = defineEmits(['navigate'])

const conns = ref([])
const selectedId = ref('')
const status = ref('idle')
const termHost = ref(null)

const sshList = computed(() => conns.value.filter((c) => c.type === 'SSH'))
const selectedConn = computed(() => sshList.value.find((c) => c.id === selectedId.value))
const sshOptions = computed(() => sshList.value.map((c) => ({ label: `${c.name} — ${c.username}@${c.host}:${c.port}`, value: c.id })))

let term = null
let fitAddon = null
let ws = null
let ro = null
let seq = 0
let fitTimer = 0

const STATUS_TEXT = { idle: '未连接', connecting: '连接中…', connected: '已连接', closed: '已断开' }

function cleanup() {
  seq++
  if (ro) {
    ro.disconnect()
    ro = null
  }
  if (ws) {
    const s = ws
    ws = null
    s.onopen = s.onmessage = s.onclose = s.onerror = null
    try { s.close() } catch { /* ignore */ }
  }
  if (term) {
    try { term.dispose() } catch { /* ignore */ }
    term = null
  }
  fitAddon = null
}

function connect() {
  if (!selectedId.value) {
    toast('请先选择 SSH 连接', 'info')
    return
  }
  if (!termHost.value) return
  cleanup()
  const mySeq = ++seq
  status.value = 'connecting'
  const conn = selectedConn.value

  term = new Terminal({
    fontSize: 14,
    fontFamily: "'JetBrains Mono', 'Cascadia Code', Consolas, monospace",
    cursorBlink: true,
    scrollback: 5000,
    theme: {
      background: '#06090f',
      foreground: '#dbe6f5',
      cursor: '#34d399',
      cursorAccent: '#06090f',
      selectionBackground: 'rgba(52, 211, 153, 0.25)',
      black: '#0b1018', red: '#f87171', green: '#34d399', yellow: '#fbbf24',
      blue: '#60a5fa', magenta: '#a78bfa', cyan: '#22d3ee', white: '#dbe6f5',
      brightBlack: '#5b687a', brightRed: '#fca5a5', brightGreen: '#6ee7b7', brightYellow: '#fde68a',
      brightBlue: '#93c5fd', brightMagenta: '#c4b5fd', brightCyan: '#67e8f9', brightWhite: '#f8fafc'
    }
  })
  fitAddon = new FitAddon()
  term.loadAddon(fitAddon)
  term.open(termHost.value)
  try { fitAddon.fit() } catch { /* ignore */ }
  term.writeln(`\x1b[36m● 正在连接 ${conn?.name || ''} (${conn?.username || ''}@${conn?.host}:${conn?.port}) ...\x1b[0m`)

  term.onData((data) => {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify({ type: 'input', data }))
    }
  })
  term.onResize(({ cols, rows }) => {
    if (ws && ws.readyState === WebSocket.OPEN) {
      ws.send(JSON.stringify({ type: 'resize', cols, rows }))
    }
  })

  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  const socket = new WebSocket(`${proto}://${location.host}/ws/terminal/${selectedId.value}`)
  ws = socket

  socket.onopen = () => {
    if (mySeq !== seq) return
    if (term) socket.send(JSON.stringify({ type: 'resize', cols: term.cols, rows: term.rows }))
    term?.focus()
  }
  socket.onmessage = (ev) => {
    if (mySeq !== seq || !term) return
    let msg
    try { msg = JSON.parse(ev.data) } catch { return }
    if (msg.type === 'output') {
      term.write(msg.data)
    } else if (msg.type === 'connected') {
      status.value = 'connected'
      term.focus()
    } else if (msg.type === 'error') {
      status.value = 'closed'
      term.writeln(`\r\n\x1b[31m✖ ${msg.message}\x1b[0m`)
    } else if (msg.type === 'exit') {
      status.value = 'closed'
      term.writeln('\r\n\x1b[90m[会话已结束]\x1b[0m')
    }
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
    fitTimer = requestAnimationFrame(() => {
      if (!fitAddon || !termHost.value) return
      try { fitAddon.fit() } catch { /* ignore */ }
    })
  })
  ro.observe(termHost.value)
}

function onSelectChange() {
  connect()
}

function clearScreen() {
  term?.clear()
}

onMounted(async () => {
  try {
    conns.value = await api.get('/api/connections')
  } catch (e) {
    toast(e.message, 'error')
  }
  const targetId = props.target?.connId
  const preferred = sshList.value.find((c) => c.id === targetId)
  if (preferred) selectedId.value = preferred.id
  else if (sshList.value.length) selectedId.value = sshList.value[0].id
  if (selectedId.value) {
    connect()
  } else {
    status.value = 'idle'
  }
})

onBeforeUnmount(cleanup)
</script>

<template>
  <div class="view">
    <div v-if="!sshList.length" class="empty-state">
      <div class="empty-emoji">🖥️</div>
      <h3>还没有 SSH 连接</h3>
      <p>先在「连接管理」中添加一台 SSH 主机，再回到这里打开 Web 终端。</p>
      <button class="btn btn-primary" @click="emit('navigate', 'connections')">去新建连接</button>
    </div>

    <template v-else>
      <div class="toolbar term-toolbar">
        <div class="toolbar-left">
          <div style="width: 320px; max-width: 46vw; flex-shrink: 0"><DropSelect v-model="selectedId" :options="sshOptions" @change="onSelectChange" /></div>
          <span class="status-pill" :class="status">
            <span class="dot" :class="status === 'connected' ? 'ok' : status === 'connecting' ? 'warn' : ''"></span>
            {{ STATUS_TEXT[status] }}
          </span>
          <span v-if="selectedConn?.sshTunnelId" class="hint">SFTP 可复用该连接</span>
        </div>
        <div class="toolbar-right">
          <button class="btn btn-sm" @click="clearScreen">清屏</button>
          <button class="btn btn-sm" @click="connect">{{ status === 'connected' ? '重连' : '连接' }}</button>
        </div>
      </div>

      <div class="term-stage">
        <div ref="termHost" class="term-host"></div>
      </div>
      <div class="hint">提示：终端为真实 PTY 会话，支持 vim / top / htop 等全屏程序；窗口大小变化会自动同步行列数。</div>
    </template>
  </div>
</template>
