<script setup>
import { ref, onMounted, onBeforeUnmount, watch, nextTick } from 'vue'
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import '@xterm/xterm/css/xterm.css'

const props = defineProps({
  connId: { type: String, required: true },
  connName: { type: String, default: '' },
  host: { type: String, default: '' },
  username: { type: String, default: '' },
  port: { type: Number, default: 22 },
  fontSize: { type: Number, default: 13.5 },
  themeName: { type: String, default: 'dark' }
})
const emit = defineEmits(['status', 'typed'])

const THEMES = {
  dark: { background: '#0b0f14', foreground: '#dbe6f5', cursor: '#34d399' },
  midnight: { background: '#0b1324', foreground: '#d7e3ff', cursor: '#60a5fa' },
  light: { background: '#fbfcfe', foreground: '#1f2937', cursor: '#15803d' }
}

const hostEl = ref(null)
let term = null
let fitAddon = null
let ws = null
let ro = null
let seq = 0
let status = 'idle'
let typedBuf = ''

function setStatus(s) {
  status = s
  emit('status', s)
}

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
  if (!fitAddon || !hostEl.value) return
  try { fitAddon.fit() } catch (e) { /* ignore */ }
}

function connect() {
  if (!hostEl.value || !props.connId) return
  cleanup()
  const mySeq = ++seq
  setStatus('connecting')
  typedBuf = ''
  const baseTheme = THEMES[props.themeName] || THEMES.dark
  term = new Terminal({
    fontSize: props.fontSize,
    fontFamily: "'JetBrains Mono', 'Cascadia Code', Consolas, monospace",
    cursorBlink: true,
    scrollback: 5000,
    theme: {
      ...baseTheme,
      cursorAccent: '#0b0f14',
      selectionBackground: 'rgba(52, 211, 153, 0.28)',
      black: '#0b1018', red: '#f87171', green: '#34d399', yellow: '#fbbf24',
      blue: '#60a5fa', magenta: '#a78bfa', cyan: '#22d3ee', white: '#dbe6f5',
      brightBlack: '#5b687a', brightRed: '#fca5a5', brightGreen: '#6ee7b7', brightYellow: '#fde68a',
      brightBlue: '#93c5fd', brightMagenta: '#c4b5fd', brightCyan: '#67e8f9', brightWhite: '#f8fafc'
    }
  })
  fitAddon = new FitAddon()
  term.loadAddon(fitAddon)
  term.open(hostEl.value)
  fit()
  term.writeln(`\x1b[36m● 正在连接 ${props.connName} (${props.username || ''}@${props.host}:${props.port}) ...\x1b[0m`)

  term.onData((data) => {
    if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ type: 'input', data }))
    if (data === '\r' || data === '\n') {
      const cmd = typedBuf.trim()
      if (cmd) emit('typed', cmd)
      typedBuf = ''
    } else if (data === '\x7f' || data === '\b') {
      typedBuf = typedBuf.slice(0, -1)
    } else if (data === '\x03' || data === '\x15') {
      typedBuf = ''
    } else if (data && data.charCodeAt(0) >= 32 && data.length === 1) {
      typedBuf += data
    }
  })
  term.onResize(({ cols, rows }) => {
    if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ type: 'resize', cols, rows }))
  })

  const proto = location.protocol === 'https:' ? 'wss' : 'ws'
  const socket = new WebSocket(`${proto}://${location.host}/ws/terminal/${props.connId}`)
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
    else if (msg.type === 'connected') { setStatus('connected'); term.focus() }
    else if (msg.type === 'error') { setStatus('closed'); term.writeln(`\r\n\x1b[31m✖ ${msg.message}\x1b[0m`) }
    else if (msg.type === 'exit') { setStatus('closed'); term.writeln('\r\n\x1b[90m[会话已结束]\x1b[0m') }
  }
  socket.onclose = () => {
    if (mySeq !== seq) return
    if (status !== 'closed') {
      setStatus('closed')
      term?.writeln('\r\n\x1b[90m[连接已断开]\x1b[0m')
    }
  }
  socket.onerror = () => {
    if (mySeq !== seq) return
    if (status === 'connecting') setStatus('closed')
  }

  ro = new ResizeObserver(() => {
    cancelAnimationFrame(fitTimer)
    fitTimer = requestAnimationFrame(fit)
  })
  ro.observe(hostEl.value)
}
let fitTimer = 0

function send(data) {
  if (!ws || ws.readyState !== WebSocket.OPEN) return false
  ws.send(JSON.stringify({ type: 'input', data }))
  if (term) term.focus()
  return true
}
function focus() { if (term) term.focus() }
function clear() { if (term) term.clear() }
function bufferLines() {
  if (!term) return []
  const out = []
  const buf = term.buffer.active
  for (let i = 0; i < buf.length; i++) {
    const line = buf.getLine(i)
    out.push(line ? line.translateToString(true) : '')
  }
  return out
}
function scrollTo(line) {
  if (term) term.scrollToLine(Math.max(0, line))
}
function select(col, line, len) {
  if (!term) return
  try { term.select(col, line, len) } catch (e) { /* ignore */ }
}
function setTheme(name) {
  if (!term) return
  const th = THEMES[name] || THEMES.dark
  term.options.theme = { ...(term.options.theme || {}), background: th.background, foreground: th.foreground, cursor: th.cursor }
}
watch(() => props.fontSize, (v) => { if (term) { term.options.fontSize = v; fit() } })
watch(() => props.themeName, (v) => setTheme(v))
onMounted(() => { nextTick(connect) })
onBeforeUnmount(() => { cancelAnimationFrame(fitTimer); cleanup() })
defineExpose({ connect, fit, send, focus, clear, bufferLines, scrollTo, select })
</script>

<template>
  <div ref="hostEl" class="term-host rd-host"></div>
</template>
