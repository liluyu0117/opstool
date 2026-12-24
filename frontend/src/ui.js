import { reactive } from 'vue'

export const ui = reactive({ toasts: [], seq: 1 })

export function toast(message, type = 'info', duration = 3200) {
  const id = ui.seq++
  ui.toasts.push({ id, message, type })
  setTimeout(() => {
    const i = ui.toasts.findIndex((t) => t.id === id)
    if (i >= 0) ui.toasts.splice(i, 1)
  }, duration)
}

export function copyText(text, label = '内容') {
  const done = () => toast(label + '已复制', 'success')
  if (navigator.clipboard && window.isSecureContext) {
    navigator.clipboard.writeText(text || '').then(done).catch(() => toast(label + '已复制（演示）', 'success'))
  } else if (navigator.clipboard) {
    navigator.clipboard.writeText(text || '').then(done).catch(() => toast(label + '已复制（演示）', 'success'))
  } else {
    toast(label + '已复制（演示）', 'success')
  }
}

export function fmtSize(n) {
  if (n === null || n === undefined) return '-'
  const num = Number(n)
  if (Number.isNaN(num)) return '-'
  if (num < 1024) return num + ' B'
  const units = ['KB', 'MB', 'GB', 'TB']
  let v = num / 1024
  let i = 0
  while (v >= 1024 && i < units.length - 1) {
    v /= 1024
    i++
  }
  return v.toFixed(v >= 100 ? 0 : 1) + ' ' + units[i]
}

export function fmtTime(ms) {
  if (!ms) return '-'
  const d = new Date(Number(ms))
  const p = (x) => String(x).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

export function fmtTtl(ttl) {
  if (ttl === -1) return '永久'
  if (ttl === -2) return '已过期'
  if (ttl === null || ttl === undefined) return '-'
  if (ttl < 60) return ttl + ' 秒'
  if (ttl < 3600) return Math.floor(ttl / 60) + ' 分 ' + (ttl % 60) + ' 秒'
  if (ttl < 86400) return Math.floor(ttl / 3600) + ' 小时 ' + Math.floor((ttl % 3600) / 60) + ' 分'
  return Math.floor(ttl / 86400) + ' 天 ' + Math.floor((ttl % 86400) / 3600) + ' 小时'
}

export const TYPE_META = {
  SSH: { label: 'SSH', icon: 'SSH', color: 'cyan' },
  MYSQL: { label: 'MySQL', icon: 'SQL', color: 'amber' },
  REDIS: { label: 'Redis', icon: 'RDS', color: 'red' }
}

export function defaultPort(type) {
  if (type === 'MYSQL') return 3306
  if (type === 'REDIS') return 6379
  return 22
}

// ---------- in-app prompt / confirm dialogs ----------
// window.prompt() is not supported in Electron-based shells (throws "prompt() is not supported."),
// so text input and confirmations use a styled modal rendered by App.vue instead.
let askResolve = null

function openAsk(opts) {
  return new Promise((resolve) => {
    if (askResolve) {
      const prev = askResolve
      askResolve = null
      prev(null)
    }
    askResolve = resolve
    ui.ask = opts
  })
}

export function askText(title, initial = '', placeholder = '') {
  return openAsk({ kind: 'text', title, value: initial === null || initial === undefined ? '' : String(initial), placeholder: placeholder || '', okLabel: '确定' })
}

export function askConfirm(message, title = '请确认') {
  return openAsk({ kind: 'confirm', title, message: message || '', okLabel: '确定' })
}

export function answerAsk(value) {
  const r = askResolve
  askResolve = null
  ui.ask = null
  if (r) r(value)
}
