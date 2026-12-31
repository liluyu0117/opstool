<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount, watch } from 'vue'
import { api } from '../api.js'
import { store, openModal, loadConnections } from '../store.js'
import { toast, askConfirm, fmtTime, copyText } from '../ui.js'
import { loadSqlLib } from '../sqlLib.js'
import { settings, updateSettings, resetSettings } from '../settings.js'
import DropSelect from '../components/DropSelect.vue'

const tab = ref('general')
const tabs = [
  ['general', '通用'],
  ['security', '安全与凭据'],
  ['share', '共享与同步'],
  ['ai', 'AI 助手'],
  ['tasks', '定时任务'],
  ['about', '关于']
]

const backendAddr = location.host
const exportedSize = computed(() => JSON.stringify(store.connections || []).length)
const isDesktop = !!(window.opstool && window.opstool.isDesktop)

const appInfo = ref({ name: 'OpsTool', version: '0.3.0', java: '', os: '', dataDir: '', startedAt: 0 })
const dataDir = ref('')
const logFile = ref('')
const backups = ref([])
const backupBusy = ref(false)

// ---------- AI ----------
const aiCfg = reactive({ url: 'https://api.openai.com/v1', model: 'gpt-4o-mini', apiKey: '', hasKey: false, busy: false })
async function loadAiCfg() {
  try {
    const c = await api.get('/api/ai/config')
    aiCfg.url = c.url || aiCfg.url
    aiCfg.model = c.model || aiCfg.model
    aiCfg.hasKey = !!c.hasKey
  } catch (e) { /* ignore */ }
}
async function saveAiCfg() {
  if (!aiCfg.url.trim()) return toast('请填写 AI 接口地址', 'error')
  aiCfg.busy = true
  try {
    const c = await api.put('/api/ai/config', { url: aiCfg.url.trim(), model: aiCfg.model.trim(), apiKey: aiCfg.apiKey.trim() })
    aiCfg.hasKey = !!c.hasKey
    aiCfg.apiKey = ''
    toast('AI 配置已保存', 'success')
  } catch (e) { toast(e.message, 'error', 6000) } finally { aiCfg.busy = false }
}

// ---------- Scheduled tasks ----------
const tasks = ref([])
const tasksLoading = ref(false)
const taskForm = reactive({ name: '', type: 'mysql-dump', intervalMin: 60, connId: '', database: '', table: '', sql: '', command: '', mode: 'all' })
const taskConnOptions = computed(() => (store.connections || []).map((c) => ({ label: c.name + ' (' + c.type + ' ' + c.host + ')', value: c.id })))
const taskDbs = ref([])
async function loadTasks() {
  tasksLoading.value = true
  try { tasks.value = (await api.get('/api/tasks')) || [] } catch (e) { tasks.value = [] } finally { tasksLoading.value = false }
}
async function loadTaskDbs() {
  const c = (store.connections || []).find((x) => x.id === taskForm.connId)
  taskDbs.value = []
  if (!c || c.type !== 'MYSQL') return
  try { taskDbs.value = ((await api.get('/api/mysql/databases?connId=' + encodeURIComponent(c.id))) || []).map((d) => ({ label: d.name || d, value: d.name || d })) } catch (e) { /* ignore */ }
}
function onTaskConnChange(v) { taskForm.connId = v; taskForm.database = ''; loadTaskDbs() }
async function saveTask() {
  if (!taskForm.name.trim()) return toast('请输入任务名称', 'error')
  if (!taskForm.connId) return toast('请选择连接', 'error')
  const cfg = {}
  if (taskForm.type === 'mysql-dump') { cfg.connId = taskForm.connId; cfg.database = taskForm.database; cfg.mode = taskForm.mode }
  else if (taskForm.type === 'mysql-sql') { cfg.connId = taskForm.connId; cfg.database = taskForm.database; cfg.sql = taskForm.sql }
  else { cfg.connId = taskForm.connId; cfg.command = taskForm.command }
  if (!cfg.connId) return toast('请选择连接', 'error')
  if (taskForm.type === 'mysql-dump' && !cfg.database) return toast('请选择数据库', 'error')
  if (taskForm.type === 'mysql-sql' && !cfg.sql.trim()) return toast('请输入要执行的 SQL', 'error')
  if (taskForm.type === 'ssh-exec' && !cfg.command.trim()) return toast('请输入要执行的命令', 'error')
  try {
    await api.post('/api/tasks', { name: taskForm.name.trim(), type: taskForm.type, intervalMin: Number(taskForm.intervalMin) || 60, enabled: true, config: cfg })
    toast('定时任务已保存', 'success')
    taskForm.name = ''; taskForm.sql = ''; taskForm.command = ''
    loadTasks()
  } catch (e) { toast(e.message, 'error', 6000) }
}
async function runTask(t) {
  try { const r = await api.post('/api/tasks/' + encodeURIComponent(t.id) + '/run'); toast(r.ok ? '执行成功：' + (r.message || '') : '执行失败：' + (r.message || ''), r.ok ? 'success' : 'error', 4500); loadTasks() } catch (e) { toast(e.message, 'error', 6000) }
}
async function removeTask(t) {
  if (!(await askConfirm('确定删除定时任务「' + t.name + '」吗？', '删除任务'))) return
  try { await api.del('/api/tasks/' + encodeURIComponent(t.id)); toast('已删除', 'success'); loadTasks() } catch (e) { toast(e.message, 'error') }
}

// ---------- 自动更新 ----------
const updateStatus = ref({ state: 'idle', message: '尚未检查更新', version: '', percent: 0 })
const updateBusy = ref(false)
function applyUpdateStatus(s) {
  if (s && typeof s === 'object') updateStatus.value = { ...updateStatus.value, ...s }
}
async function checkUpdate() {
  if (!(window.opstool && window.opstool.checkUpdate)) {
    toast('自动更新仅在桌面安装版中可用', 'info')
    return
  }
  updateBusy.value = true
  try {
    const r = await window.opstool.checkUpdate()
    if (r && r.status) applyUpdateStatus(r.status)
    if (r && !r.ok && r.message) toast(r.message, 'error', 5000)
  } catch (e) {
    toast(e.message || '检查更新失败', 'error', 5000)
  } finally {
    updateBusy.value = false
  }
}
async function downloadUpdate() {
  if (!(window.opstool && window.opstool.downloadUpdate)) return
  try {
    const r = await window.opstool.downloadUpdate()
    if (r && !r.ok) toast(r.message || '下载更新失败', 'error', 5000)
  } catch (e) {
    toast(e.message || '下载更新失败', 'error', 5000)
  }
}
async function installUpdate() {
  if (!(window.opstool && window.opstool.installUpdate)) return
  try {
    const r = await window.opstool.installUpdate()
    if (r && !r.ok) toast(r.message || '安装更新失败', 'error', 5000)
  } catch (e) {
    toast(e.message || '安装更新失败', 'error', 5000)
  }
}

async function loadBackups() {
  try {
    backups.value = (await api.get('/api/system/backups')) || []
  } catch (e) {
    backups.value = []
  }
}
async function createBackup() {
  if (backupBusy.value) return
  backupBusy.value = true
  try {
    const r = await api.post('/api/system/backup', {})
    if (r && r.ok) {
      toast(`已备份 ${r.files} 个文件到 ${r.dir}`, 'success', 4000)
      await loadBackups()
    } else {
      toast((r && r.error) || '备份失败', 'error', 4000)
    }
  } catch (e) {
    toast(e.message || '备份失败', 'error', 4000)
  } finally {
    backupBusy.value = false
  }
}

const themeOptions = [
  { label: '浅色', value: 'light' },
  { label: '深色', value: 'dark' },
  { label: '跟随系统', value: 'system' }
]
const ACCENTS = [
  { key: 'mint', label: '薄荷绿', colors: 'linear-gradient(135deg,#10b981,#06b6d4)' },
  { key: 'ocean', label: '海洋蓝', colors: 'linear-gradient(135deg,#0ea5e9,#2563eb)' },
  { key: 'violet', label: '紫罗兰', colors: 'linear-gradient(135deg,#8b5cf6,#d946ef)' },
  { key: 'sunset', label: '落日橙', colors: 'linear-gradient(135deg,#f97316,#ec4899)' },
  { key: 'forest', label: '森林绿', colors: 'linear-gradient(135deg,#22c55e,#14b8a6)' }
]
function setAccent(key) {
  updateSettings({ accent: key })
  toast('已切换主题色：' + (ACCENTS.find((a) => a.key === key)?.label || key), 'success')
}

function setTheme(v) {
  updateSettings({ theme: v })
  toast('主题已切换为：' + (themeOptions.find((t) => t.value === v)?.label || v), 'success')
}
function setTimeoutSec(e) {
  updateSettings({ defaultTimeoutSec: e.target.value })
}
function setProxy(e) {
  updateSettings({ proxyUrl: e.target.value })
  toast('代理设置已保存', 'success')
}
function resetDefaults() {
  resetSettings()
  toast('已恢复默认设置', 'success')
}

async function openDataDir() {
  if (isDesktop) {
    try {
      const r = await window.opstool.openDataDir()
      if (!r.ok) toast(r.error || '打开失败', 'error')
    } catch (e) {
      toast(e.message || '打开失败', 'error')
    }
  } else {
    copyText(dataDir.value || '', '数据目录')
  }
}
async function openLogFile() {
  if (isDesktop) {
    try {
      const r = await window.opstool.openLogFile()
      if (!r.ok) toast(r.error || '日志文件不存在', 'error')
    } catch (e) {
      toast(e.message || '打开失败', 'error')
    }
  } else {
    copyText(logFile.value || '', '日志文件路径')
  }
}

function exportAll() {
  const payload = {
    exportedAt: new Date().toISOString(),
    note: '不包含密码，仅导出连接配置',
    connections: (store.connections || []).map((c) => ({
      name: c.name, type: c.type, host: c.host, port: c.port, username: c.username, database: c.database, sshTunnelId: c.sshTunnelId
    }))
  }
  const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = 'opstool-connections.json'
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
  toast('已导出连接配置（不含密码）', 'success')
}

// ---------- 坚果云 WebDAV 云盘同步 ----------
const sync = ref({ url: 'https://dav.jianguoyun.com/dav/', username: '', password: '', remoteDir: 'OpsTool', hasPassword: false, lastSyncAt: 0, lastRestoreAt: 0, autoSync: true, autoSyncIntervalMin: 5, autoRunning: false, autoLastSyncAt: 0, autoLastStatus: '', autoLastMessage: '' })
const AUTO_INTERVAL_OPTIONS = [
  { label: '1 分钟', value: '1' },
  { label: '5 分钟', value: '5' },
  { label: '15 分钟', value: '15' },
  { label: '30 分钟', value: '30' },
  { label: '60 分钟', value: '60' }
]
let syncStatusTimer = null
const syncBusy = ref('')
const syncResult = ref(null)
const REPORT_LABELS = { notes: '云笔记', sqlLibrary: 'SQL 库', connections: '连接信息', apiInterfaces: 'API 接口', plan: '日历待办 / 版本 / 工作记录', prefs: '偏好设置' }

async function loadSyncConfig() {
  try {
    const c = await api.get('/api/sync/config')
    sync.value = { ...sync.value, ...c, password: '' }
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}
const autoStatusText = computed(() => {
  if (!sync.value.autoSync) return '已关闭'
  if (sync.value.autoRunning) return '正在自动同步…'
  if (sync.value.autoLastStatus === 'error') return '上次自动同步失败：' + (sync.value.autoLastMessage || '未知错误')
  if (sync.value.autoLastSyncAt) return '上次自动同步 ' + fmtTime(sync.value.autoLastSyncAt) + (sync.value.autoLastMessage ? ' · ' + sync.value.autoLastMessage : '')
  return '已开启，等待首次自动同步'
})
async function loadSyncStatus() {
  try {
    const s = await api.get('/api/sync/status')
    if (!s) return
    sync.value.autoSync = !!s.autoSync
    sync.value.autoSyncIntervalMin = s.autoSyncIntervalMin || 5
    sync.value.autoRunning = !!s.autoRunning
    sync.value.autoLastSyncAt = s.autoLastSyncAt || 0
    sync.value.autoLastStatus = s.autoLastStatus || ''
    sync.value.autoLastMessage = s.autoLastMessage || ''
    sync.value.lastSyncAt = s.lastSyncAt || 0
    sync.value.lastRestoreAt = s.lastRestoreAt || 0
  } catch (e) { /* ignore polling errors */ }
}
onMounted(async () => {
  loadSyncConfig()
  loadSyncStatus()
  loadAiCfg()
  loadTasks()
  watch(() => taskForm.connId, () => { loadTaskDbs() })
  if (syncStatusTimer) clearInterval(syncStatusTimer)
  syncStatusTimer = setInterval(loadSyncStatus, 8000)
  loadBackups()
  try {
    const p = await api.get('/api/system/paths')
    dataDir.value = (p && p.dataDir) || ''
  } catch (e) { /* ignore */ }
  try {
    const info = await api.get('/api/system/info')
    if (info) appInfo.value = { ...appInfo.value, ...info }
    if (info && info.dataDir) dataDir.value = info.dataDir
  } catch (e) { /* ignore */ }
  if (window.opstool && window.opstool.runtime) {
    try {
      const rt = await window.opstool.runtime()
      if (rt) {
        logFile.value = rt.logFile || ''
        if (rt.version) appInfo.value.version = rt.version
      }
    } catch (e) { /* ignore */ }
  } else if (dataDir.value) {
    logFile.value = dataDir.value + '/backend.log'
  }
  if (window.opstool && window.opstool.onUpdateStatus) {
    window.opstool.onUpdateStatus(applyUpdateStatus)
    try {
      const s = await window.opstool.updateStatus()
      if (s) applyUpdateStatus(s)
    } catch (e) { /* ignore */ }
  }
})

onBeforeUnmount(() => {
  if (syncStatusTimer) { clearInterval(syncStatusTimer); syncStatusTimer = null }
})

function syncPayload() {
  return {
    url: sync.value.url,
    username: sync.value.username,
    password: sync.value.password || '',
    remoteDir: sync.value.remoteDir,
    autoSync: !!sync.value.autoSync,
    autoSyncIntervalMin: Number(sync.value.autoSyncIntervalMin) || 5
  }
}

async function saveSync(silent = false) {
  try {
    const c = await api.put('/api/sync/config', syncPayload())
    sync.value = { ...sync.value, ...c, password: '' }
    if (!silent) toast('同步配置已保存', 'success')
    return true
  } catch (e) {
    toast(e.message, 'error', 5000)
    return false
  }
}

async function toggleAutoSync() {
  if (syncBusy.value) return
  const next = !sync.value.autoSync
  sync.value.autoSync = next
  const ok = await saveSync(true)
  if (!ok) {
    sync.value.autoSync = !next
    return
  }
  toast(next ? '已开启自动同步' : '已关闭自动同步', next ? 'success' : 'info')
  loadSyncStatus()
}

async function setAutoInterval(v) {
  if (syncBusy.value) return
  sync.value.autoSyncIntervalMin = Number(v) || 5
  const ok = await saveSync(true)
  if (ok) {
    toast(`自动同步间隔已设为 ${sync.value.autoSyncIntervalMin} 分钟`, 'success')
    loadSyncStatus()
  }
}

async function testSync() {
  if (syncBusy.value) return
  syncBusy.value = 'test'
  syncResult.value = null
  try {
    const res = await api.post('/api/sync/test', syncPayload())
    toast(res.message || '坚果云 WebDAV 连接成功', 'success')
  } catch (e) {
    syncResult.value = { type: 'error', message: e.message }
    toast(e.message, 'error', 5000)
  } finally {
    syncBusy.value = ''
  }
}

async function pushSync() {
  if (syncBusy.value) return
  if (!(await saveSync(true))) return
  syncBusy.value = 'push'
  syncResult.value = null
  try {
    const res = await api.post('/api/sync/push')
    syncResult.value = { type: 'push', ...res }
    toast('已同步到坚果云', 'success')
    await loadSyncConfig()
  } catch (e) {
    syncResult.value = { type: 'error', message: e.message }
    toast(e.message, 'error', 5000)
  } finally {
    syncBusy.value = ''
  }
}

async function previewSync() {
  if (syncBusy.value) return
  if (!(await saveSync(true))) return
  syncBusy.value = 'preview'
  syncResult.value = null
  try {
    const res = await api.post('/api/sync/preview')
    syncResult.value = { type: 'preview', ...res }
    toast('已生成云盘差异预览（未修改本地数据）', 'success', 3000)
  } catch (e) {
    syncResult.value = { type: 'error', message: e.message }
    toast(e.message, 'error', 5000)
  } finally {
    syncBusy.value = ''
  }
}

async function restoreSync() {
  if (syncBusy.value) return
  if (!(await saveSync(true))) return
  const ok = await askConfirm('将从坚果云下载备份并与本地数据「合并恢复」：\n\n· 云盘记录较新 → 更新本地\n· 本地记录较新 → 保留本地\n· 云盘独有 → 新增到本地\n· 本地独有 → 保留不删除\n· 时间相同但内容不同 → 保留本地并列出冲突\n\n恢复前会自动备份当前本地数据到数据目录下的 backups。继续吗？', '从云盘恢复（合并）')
  if (!ok) return
  syncBusy.value = 'restore'
  syncResult.value = null
  try {
    const res = await api.post('/api/sync/restore')
    syncResult.value = { type: 'restore', ...res }
    await loadConnections().catch(() => {})
    loadSqlLib(true)
    store.notesVersion = (store.notesVersion || 0) + 1
    window.dispatchEvent(new Event('ops-api-saved-changed'))
    window.dispatchEvent(new Event('ops-prefs-changed'))
    toast('已从云盘合并恢复', 'success')
    await loadSyncConfig()
    if (res.warnings && res.warnings.length) toast('部分数据有警告：' + res.warnings[0], 'info', 5000)
  } catch (e) {
    syncResult.value = { type: 'error', message: e.message }
    toast(e.message, 'error', 5000)
  } finally {
    syncBusy.value = ''
  }
}

function reportRows(report) {
  if (!report) return []
  const rows = []
  for (const key of ['notes', 'sqlLibrary', 'connections', 'apiInterfaces', 'plan', 'prefs']) {
    const r = report[key]
    if (!r) continue
    rows.push({
      key,
      label: REPORT_LABELS[key],
      added: r.added || 0,
      updated: r.updated || 0,
      keptLocal: r.keptLocal || 0,
      unchanged: r.unchanged || 0,
      conflicts: r.conflicts || [],
      remoteCount: r.remoteCount || 0,
      localCount: r.localCount || 0,
      newFromRemote: r.newFromRemote || 0,
      localOnly: r.localOnly || 0,
      sameName: r.sameName || 0,
      remoteOnlyNames: r.remoteOnlyNames || []
    })
  }
  return rows
}
</script>

<template>
  <div class="page active">
    <div class="pill-tabs">
      <button v-for="t in tabs" :key="t[0]" class="pill-tab" :class="{ active: tab === t[0] }" @click="tab = t[0]">{{ t[1] }}</button>
    </div>
    <div class="settings-wrap">
      <template v-if="tab === 'general'">
        <div class="set-card">
          <h4>外观</h4>
          <div class="sync-form">
            <div class="sync-row"><label>界面主题</label>
              <DropSelect :model-value="settings.theme" :options="themeOptions" @update:model-value="setTheme" />
            </div>
          </div>
          <div class="set-desc">主题选择会立即生效并记住；「跟随系统」会随操作系统的浅色 / 深色设置切换。</div>
          <div style="margin-top: 12px">
            <div class="hint" style="margin-bottom: 8px; font-weight: 700">强调色主题</div>
            <div class="accent-cards">
              <button v-for="a in ACCENTS" :key="a.key" class="accent-card" :class="{ on: settings.accent === a.key }" @click="setAccent(a.key)">
                <span class="accent-preview" :style="{ background: a.colors }"></span>
                <span>{{ a.label }}</span>
              </button>
            </div>
          </div>
        </div>
        <div class="set-card">
          <h4>API 请求默认项</h4>
          <div class="sync-form">
            <div class="sync-row"><label>默认超时</label><input class="input" type="number" min="1" max="300" :value="settings.defaultTimeoutSec" @change="setTimeoutSec" /><span class="hint">秒（1–300）</span></div>
            <div class="sync-row"><label>HTTP 代理</label><input class="input" v-model="settings.proxyUrl" placeholder="http://127.0.0.1:7890（留空不使用）" @change="setProxy" /></div>
          </div>
          <div class="set-row">
            <span class="sk">默认跟随重定向（3xx）</span>
            <span class="sv"><label class="set-check"><input type="checkbox" :checked="settings.followRedirect" @change="updateSettings({ followRedirect: $event.target.checked })" /> 自动跟随</label></span>
          </div>
          <div class="set-row">
            <span class="sk">默认忽略 HTTPS 证书校验</span>
            <span class="sv"><label class="set-check"><input type="checkbox" :checked="settings.ignoreSsl" @change="updateSettings({ ignoreSsl: $event.target.checked })" /> 自签名证书跳过校验</label></span>
          </div>
          <div class="sync-actions">
            <button class="btn btn-sm" @click="resetDefaults">恢复默认设置</button>
            <span class="hint">新建 API 请求时会读取以上默认值；代理对所有 API 请求生效。</span>
          </div>
        </div>
        <div class="set-card">
          <h4>工作区与数据</h4>
          <div class="set-row"><span class="sk">启动时打开</span><span class="sv">首页（我的连接）</span></div>
          <div class="set-row"><span class="sk">数据保存位置</span><span class="sv mono" :title="dataDir">{{ dataDir || '应用安装目录/data' }}</span></div>
          <div class="set-row"><span class="sk">后端日志</span><span class="sv mono" :title="logFile">{{ logFile || '—' }}</span></div>
          <div class="sync-actions">
            <button class="btn btn-sm" @click="openDataDir">{{ isDesktop ? '打开数据目录' : '复制数据目录路径' }}</button>
            <button class="btn btn-sm" @click="openLogFile">{{ isDesktop ? '打开日志文件' : '复制日志路径' }}</button>
          </div>
        </div>
        <div class="set-card">
          <h4>快捷键</h4>
          <div class="set-row"><span class="sk"><kbd>Ctrl</kbd> + <kbd>Enter</kbd></span><span class="sv">API 请求：发送当前请求；SQL 编辑器：执行查询</span></div>
          <div class="set-row"><span class="sk"><kbd>Ctrl</kbd> + <kbd>S</kbd></span><span class="sv">API 请求：保存当前接口；SQL 编辑器：保存</span></div>
          <div class="set-row"><span class="sk"><kbd>Ctrl</kbd> + <kbd>K</kbd></span><span class="sv">全局命令面板：搜索页面 / 连接 / 笔记 / SQL 库 / API 接口 / 日历 / 工具 / 快捷操作</span></div>
          <div class="set-row"><span class="sk"><kbd>Ctrl</kbd> + <kbd>F</kbd></span><span class="sv">当前页面查找（高亮匹配，Enter 下一个，Shift+Enter 上一个，所有页面通用）</span></div>
          <div class="set-row"><span class="sk"><kbd>/</kbd></span><span class="sv">聚焦当前页面搜索框</span></div>
          <div class="set-row"><span class="sk"><kbd>Alt</kbd> + <kbd>1..7</kbd></span><span class="sv">快速切换顶部页面（首页 / 开发 / 运维 / 测试 / 工具箱 / 日历 / 设置）</span></div>
          <div class="set-row"><span class="sk"><kbd>Ctrl</kbd> + <kbd>1/2/3</kbd></span><span class="sv">开发页切换左侧：连接 / SQL 库 / 审计</span></div>
          <div class="set-row"><span class="sk"><kbd>Ctrl</kbd> + <kbd>T</kbd> / <kbd>Ctrl</kbd> + <kbd>W</kbd></span><span class="sv">新建 / 关闭当前查询页签或 API 请求页签</span></div>
          <div class="set-row"><span class="sk"><kbd>Alt</kbd> + <kbd>T</kbd></span><span class="sv">快速切换浅色 / 深色主题</span></div>
          <div class="set-row"><span class="sk"><kbd>?</kbd></span><span class="sv">打开快捷键与操作帮助</span></div>
          <div class="set-row"><span class="sk"><kbd>Esc</kbd></span><span class="sv">关闭查找 / 弹窗 / 右键菜单</span></div>
        </div>
      </template>

      <template v-else-if="tab === 'security'">
        <div class="set-card">
          <h4>凭据保护</h4>
          <div class="set-desc">所有连接密码使用 AES-GCM 加密后保存在本机数据目录 <code>connections.json</code>，密钥文件独立存放在 <code>secret.key</code>（数据目录默认位于应用安装目录下的 <code>data</code>，不占用 C 盘用户目录）；坚果云应用密码同样加密保存在 <code>sync.json</code>；分享给他人时默认不携带密码。</div>
          <div class="set-row"><span class="sk">凭据存储</span><span class="sv"><span class="badge badge-emerald">AES-GCM 已启用</span></span></div>
          <div class="set-row"><span class="sk">后端监听地址</span><span class="sv"><span class="badge badge-emerald">仅本机 127.0.0.1</span></span></div>
          <div class="set-row"><span class="sk">分享默认策略</span><span class="sv">默认不携带密码、有效期 7 天</span></div>
        </div>
      </template>

      <template v-else-if="tab === 'share'">
        <div class="set-card">
          <h4>连接共享</h4>
          <div class="set-desc">把连接以「分享码」形式共享给同事，接收方在共享中心导入；支持有效期、权限（只读 / 可使用 / 可编辑）与撤销。分享记录保存在数据目录下的 <code>shares.json</code>。</div>
          <div class="set-row"><span class="sk">共享中心</span><span class="sv"><button class="btn btn-sm" @click="openModal({ type: 'share-center', tab: 'mine' })">打开共享中心</button></span></div>
          <div class="set-row"><span class="sk">导入连接</span><span class="sv"><button class="btn btn-sm" @click="openModal({ type: 'share-center', tab: 'import' })">粘贴分享码导入</button></span></div>
          <div class="set-row"><span class="sk">导出全部连接（不含密码）</span><span class="sv"><span class="hint">{{ store.connections.length }} 个连接 · {{ exportedSize }} 字节</span><button class="btn btn-sm" @click="exportAll">导出 JSON</button></span></div>
        </div>
        <div class="set-card">
          <h4>云盘同步（坚果云 WebDAV）</h4>
          <div class="set-desc">通过坚果云 WebDAV 将 <b>云笔记 / SQL 库 / 连接信息 / API 接口 / 日历待办 / 版本记录 / 工作记录 / SSH 快捷命令与终端偏好</b> 备份到云端（坚果云 → 账户信息 → 安全选项 → 第三方应用管理 → 添加应用，获取「应用密码」，不是登录密码）。恢复采用「合并」策略：按记录更新时间取较新的一份，本地独有数据不会删除，冲突保留本地并列出；日历待办 / 版本记录 / 工作记录按整份数据更新时间取较新的一份。恢复前自动把当前本地数据备份到数据目录下的 <code>backups</code>。<br/><b>自动同步</b>开启后：本地数据修改约 8 秒后自动上传；应用启动时以及每个同步间隔会自动检查云端，如云端有新改动会先按合并规则合并，再上传本地与云端不一致的文件（自动合并前也会备份到 <code>backups/auto-merge-日期</code>，只保留最近 7 份）。</div>
          <div class="sync-form">
            <div class="sync-row"><label>WebDAV 地址</label><input class="input" v-model.trim="sync.url" placeholder="https://dav.jianguoyun.com/dav/" /></div>
            <div class="sync-row"><label>账号</label><input class="input" v-model.trim="sync.username" placeholder="坚果云登录邮箱" /></div>
            <div class="sync-row"><label>应用密码</label><input class="input" type="password" v-model="sync.password" autocomplete="new-password" :placeholder="sync.hasPassword ? '已保存（留空表示不修改）' : '坚果云第三方应用密码'" /></div>
            <div class="sync-row"><label>远程目录</label><input class="input" v-model.trim="sync.remoteDir" placeholder="OpsTool" /></div>
            <div class="sync-row">
              <label>自动同步</label>
              <div class="sync-auto-row">
                <button type="button" class="toggle" :class="{ on: sync.autoSync }" :disabled="!!syncBusy" @click="toggleAutoSync">{{ sync.autoSync ? '已开启' : '已关闭' }}</button>
                <span class="hint">本地修改后自动上传；启动及定时间隔自动合并云端更新</span>
              </div>
            </div>
            <div class="sync-row">
              <label>同步间隔</label>
              <div style="width: 130px"><DropSelect :model-value="String(sync.autoSyncIntervalMin || 5)" :options="AUTO_INTERVAL_OPTIONS" :disabled="!sync.autoSync || !!syncBusy" @update:model-value="setAutoInterval" /></div>
            </div>
          </div>
          <div class="sync-actions">
            <button class="btn btn-sm" :disabled="!!syncBusy" @click="saveSync()">保存配置</button>
            <button class="btn btn-sm" :disabled="!!syncBusy" @click="testSync">{{ syncBusy === 'test' ? '测试中…' : '测试连接' }}</button>
            <button class="btn btn-primary btn-sm" :disabled="!!syncBusy" @click="pushSync">{{ syncBusy === 'push' ? '同步中…' : '同步到云盘' }}</button>
            <button class="btn btn-sm" :disabled="!!syncBusy" @click="previewSync">{{ syncBusy === 'preview' ? '对比中…' : '预览差异' }}</button>
            <button class="btn btn-sm" :disabled="!!syncBusy" @click="restoreSync">{{ syncBusy === 'restore' ? '恢复中…' : '从云盘恢复（合并）' }}</button>
          </div>
          <div class="set-row"><span class="sk">上次同步到云盘</span><span class="sv mono">{{ sync.lastSyncAt ? fmtTime(sync.lastSyncAt) : '从未同步' }}</span></div>
          <div class="set-row"><span class="sk">上次从云盘恢复</span><span class="sv mono">{{ sync.lastRestoreAt ? fmtTime(sync.lastRestoreAt) : '从未恢复' }}</span></div>
          <div class="set-row"><span class="sk">自动同步状态</span><span class="sv" :style="sync.autoSync && sync.autoLastStatus === 'error' ? 'color:#b91c1c' : ''">{{ autoStatusText }}</span></div>

          <div v-if="syncResult" class="sync-result" :class="{ fail: syncResult.type === 'error' }">
            <template v-if="syncResult.type === 'push'">
              <div class="sync-result-title">✓ 已同步到云盘 <span class="hint">· {{ fmtTime(syncResult.syncedAt) }} · 目录 {{ syncResult.remoteDir }}</span></div>
              <div class="hint">云笔记 {{ syncResult.notesCount }} 个顶层条目 · SQL 库 {{ syncResult.sqlCount }} 个脚本 · 连接 {{ syncResult.connCount }} 个 · API 接口 {{ syncResult.apiCount || 0 }} 个 · 待办 {{ syncResult.todoCount || 0 }} 条 · 版本 {{ syncResult.versionCount || 0 }} 个 · 工作记录 {{ syncResult.worklogCount || 0 }} 条 · 文件：{{ (syncResult.files || []).join('、') }}</div>
            </template>
            <template v-else-if="syncResult.type === 'preview'">
              <div class="sync-result-title">云盘差异预览 <span class="hint">· 云盘备份时间 {{ syncResult.remoteSyncedAt ? fmtTime(syncResult.remoteSyncedAt) : '未知' }} · 目录 {{ syncResult.remoteDir }}</span></div>
              <table class="sync-report">
                <thead><tr><th>模块</th><th>云盘条目</th><th>本地条目</th><th>云盘独有（将新增）</th><th>本地独有（保留）</th><th>同名</th></tr></thead>
                <tbody>
                  <tr v-for="row in reportRows(syncResult.report)" :key="'p-' + row.key">
                    <td>{{ row.label }}</td>
                    <td class="mono">{{ row.remoteCount }}</td>
                    <td class="mono">{{ row.localCount }}</td>
                    <td class="mono">{{ row.newFromRemote }}</td>
                    <td class="mono">{{ row.localOnly }}</td>
                    <td class="mono">{{ row.sameName }}</td>
                  </tr>
                </tbody>
              </table>
              <div v-for="row in reportRows(syncResult.report).filter(r => r.remoteOnlyNames && r.remoteOnlyNames.length)" :key="'pn-' + row.key" class="hint">
                {{ row.label }}云盘独有：{{ row.remoteOnlyNames.join('、') }}
              </div>
              <div class="hint">预览不会修改本地数据；确认无误后点击「从云盘恢复（合并）」才会写入（恢复前会自动备份本地数据到 <code>backups/</code>）。</div>
              <div v-for="(w, i) in (syncResult.warnings || [])" :key="'pw-' + i" class="sync-warning">⚠ {{ w }}</div>
            </template>
            <template v-else-if="syncResult.type === 'restore'">
              <div class="sync-result-title">✓ 合并恢复完成 <span class="hint">· 本次恢复 {{ fmtTime(syncResult.restoredAt) }}{{ syncResult.remoteSyncedAt ? ' · 云盘备份时间 ' + fmtTime(syncResult.remoteSyncedAt) : '' }}</span></div>
              <table class="sync-report">
                <thead><tr><th>模块</th><th>新增</th><th>更新</th><th>保留本地较新</th><th>未变化</th></tr></thead>
                <tbody>
                  <tr v-for="row in reportRows(syncResult.report)" :key="row.key">
                    <td>{{ row.label }}</td><td class="mono">{{ row.added }}</td><td class="mono">{{ row.updated }}</td><td class="mono">{{ row.keptLocal }}</td><td class="mono">{{ row.unchanged }}</td>
                  </tr>
                </tbody>
              </table>
              <div v-for="row in reportRows(syncResult.report).filter(r => r.conflicts && r.conflicts.length)" :key="'c-' + row.key" class="sync-conflicts">
                <span class="hint">{{ row.label }}冲突（保留本地）：</span>{{ row.conflicts.join('、') }}
              </div>
              <div class="hint">恢复前本地数据已备份到：<code>{{ syncResult.backupDir }}</code></div>
              <div v-for="(w, i) in (syncResult.warnings || [])" :key="'w-' + i" class="sync-warning">⚠ {{ w }}</div>
            </template>
            <template v-else>
              <div class="sync-result-title">✕ 操作失败</div>
              <div class="sync-err-msg">{{ syncResult.message }}</div>
            </template>
          </div>
        </div>
      </template>

      <template v-else-if="tab === 'ai'">
        <div class="set-card">
          <h4>AI 助手（OpenAI 兼容接口）</h4>
          <div class="set-desc">配置兼容 OpenAI Chat Completions 的接口地址与 API Key 后，可在 MySQL 查询编辑器的「SQL 助手」中使用 AI 解释 / 优化 / 生成 SQL。API Key 使用 AES-GCM 加密保存在本机 <code>data/ai.json</code>，请求由本地后端转发。</div>
          <div class="sync-form">
            <div class="sync-row"><label>接口地址</label><input v-model="aiCfg.url" class="input mono" placeholder="https://api.openai.com/v1" /></div>
            <div class="sync-row"><label>模型</label><input v-model="aiCfg.model" class="input mono" placeholder="gpt-4o-mini" /></div>
            <div class="sync-row"><label>API Key</label><input v-model="aiCfg.apiKey" class="input" type="password" :placeholder="aiCfg.hasKey ? '已保存（留空不修改）' : 'sk-...'" autocomplete="new-password" /></div>
          </div>
          <div class="sync-actions">
            <button class="btn btn-primary btn-sm" :disabled="aiCfg.busy" @click="saveAiCfg">{{ aiCfg.busy ? '保存中…' : '保存 AI 配置' }}</button>
            <span class="badge" :class="aiCfg.hasKey ? 'badge-emerald' : 'badge-gray'">{{ aiCfg.hasKey ? '已配置 API Key' : '尚未配置' }}</span>
            <span class="hint">也支持 DeepSeek / 通义 / 自建 One-API 等 OpenAI 兼容服务，地址通常以 /v1 结尾。</span>
          </div>
        </div>
      </template>

      <template v-else-if="tab === 'tasks'">
        <div class="set-card">
          <h4>新建定时任务</h4>
          <div class="set-desc">支持定时导出 MySQL 数据库 SQL、定时执行 SQL、定时在 SSH 服务器上执行命令。任务保存在 <code>data/tasks.json</code>，由本地后端每 20 秒检查一次；导出的 SQL 文件保存在 <code>data/backups/scheduled/</code>。</div>
          <div class="sync-form">
            <div class="sync-row"><label>任务名称</label><input v-model="taskForm.name" class="input" placeholder="如 每日备份核心库" /></div>
            <div class="sync-row"><label>任务类型</label><DropSelect :model-value="taskForm.type" :options="[{ label: 'MySQL 定时导出 SQL', value: 'mysql-dump' }, { label: 'MySQL 定时执行 SQL', value: 'mysql-sql' }, { label: 'SSH 定时执行命令', value: 'ssh-exec' }]" @update:model-value="(v) => (taskForm.type = v)" /></div>
            <div class="sync-row"><label>连接</label><DropSelect :model-value="taskForm.connId" :options="taskConnOptions" searchable @update:model-value="onTaskConnChange" /></div>
            <div class="sync-row"><label>间隔（分钟）</label><input v-model.number="taskForm.intervalMin" class="input mono" type="number" min="1" max="1440" /></div>
            <div v-if="taskForm.type !== 'ssh-exec'" class="sync-row"><label>数据库</label><DropSelect :model-value="taskForm.database" :options="taskDbs" searchable @update:model-value="(v) => (taskForm.database = v)" /></div>
            <div v-if="taskForm.type === 'mysql-dump'" class="sync-row"><label>导出内容</label><DropSelect :model-value="taskForm.mode" :options="[{ label: '结构和数据', value: 'all' }, { label: '仅结构', value: 'structure' }]" @update:model-value="(v) => (taskForm.mode = v)" /></div>
          </div>
          <div v-if="taskForm.type === 'mysql-sql'" class="sync-row" style="margin-top: 8px"><label>SQL</label><textarea v-model="taskForm.sql" class="map-textarea mono" style="height: 80px" spellcheck="false" placeholder="定时执行的 SQL"></textarea></div>
          <div v-if="taskForm.type === 'ssh-exec'" class="sync-row" style="margin-top: 8px"><label>命令</label><textarea v-model="taskForm.command" class="map-textarea mono" style="height: 70px" spellcheck="false" placeholder="定时执行的 Shell 命令"></textarea></div>
          <div class="sync-actions" style="margin-top: 8px"><button class="btn btn-primary btn-sm" @click="saveTask">保存定时任务</button></div>
        </div>
        <div class="set-card">
          <h4>任务列表 <span class="hint">· {{ tasks.length }} 个</span></h4>
          <div class="sync-actions" style="margin-bottom: 8px"><button class="btn btn-sm" :disabled="tasksLoading" @click="loadTasks">{{ tasksLoading ? '刷新中…' : '刷新' }}</button></div>
          <div v-if="!tasks.length" class="hint">还没有定时任务</div>
          <div v-for="t in tasks" :key="t.id" class="task-row">
            <div class="task-main">
              <b>{{ t.name }}</b>
              <span class="badge badge-gray">{{ t.type }}</span>
              <span class="hint">每 {{ t.intervalMin }} 分钟</span>
              <span v-if="t.lastStatus" class="badge" :class="t.lastStatus === 'ok' ? 'badge-emerald' : 'badge-red'">{{ t.lastStatus === 'ok' ? '上次成功' : '上次失败' }}</span>
              <span class="hint">{{ t.lastRunAt ? fmtTime(t.lastRunAt) : '尚未执行' }}</span>
              <div v-if="t.lastMessage" class="hint" style="max-width: 560px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap" :title="t.lastMessage">{{ t.lastMessage }}</div>
            </div>
            <button class="btn btn-sm" @click="runTask(t)">立即执行</button>
            <button class="btn btn-danger btn-sm" @click="removeTask(t)">删除</button>
          </div>
        </div>
      </template>

      <template v-else>
        <div class="set-card">
          <h4>关于 OpsTool</h4>
          <div class="set-row"><span class="sk">版本</span><span class="sv mono">v{{ appInfo.version }} · Spring Boot 3 + Vue 3 + Electron</span></div>
          <div class="set-row"><span class="sk">后端地址</span><span class="sv mono">{{ backendAddr }}（仅本机访问）</span></div>
          <div class="set-row"><span class="sk">Java</span><span class="sv mono">{{ appInfo.java || '—' }}</span></div>
          <div class="set-row"><span class="sk">操作系统</span><span class="sv mono">{{ appInfo.os || '—' }}</span></div>
          <div class="set-row"><span class="sk">数据位置</span><span class="sv mono" :title="dataDir">{{ dataDir || '应用安装目录/data' }}</span></div>
          <div class="set-row"><span class="sk">本次启动时间</span><span class="sv mono">{{ appInfo.startedAt ? fmtTime(appInfo.startedAt) : '—' }}</span></div>
          <div class="sync-actions">
            <button class="btn btn-sm" @click="openDataDir">{{ isDesktop ? '打开数据目录' : '复制数据目录路径' }}</button>
            <button class="btn btn-sm" @click="openLogFile">{{ isDesktop ? '打开日志文件' : '复制日志路径' }}</button>
          </div>
        </div>
        <div class="set-card">
          <h4>软件更新</h4>
          <div class="set-desc">自动更新会从 GitHub Releases（liluyu0117/opstool）检查新版本；下载完成后点击重启安装。当前未做代码签名，更新包首次运行仍可能出现系统安全提示。</div>
          <div class="set-row"><span class="sk">当前版本</span><span class="sv mono">v{{ appInfo.version }}</span></div>
          <div class="set-row"><span class="sk">更新状态</span><span class="sv">{{ updateStatus.message }}<span v-if="updateStatus.state === 'downloading'" class="mono"> {{ updateStatus.percent }}%</span></span></div>
          <div class="sync-actions">
            <button class="btn btn-sm" :disabled="updateBusy || ['checking', 'downloading'].includes(updateStatus.state)" @click="checkUpdate">{{ updateStatus.state === 'checking' ? '检查中…' : '检查更新' }}</button>
            <button v-if="updateStatus.state === 'available'" class="btn btn-primary btn-sm" @click="downloadUpdate">下载更新</button>
            <button v-if="updateStatus.state === 'downloaded'" class="btn btn-primary btn-sm" @click="installUpdate">重启并安装</button>
            <span class="hint">仅在桌面安装版中可用</span>
          </div>
        </div>
        <div class="set-card">
          <h4>数据备份</h4>
          <div class="set-desc">每天首次启动会自动备份数据目录下的 JSON 到 <code>backups/auto-日期</code>（保留最近 7 份）。也可以随时手动备份；恢复时请先关闭 OpsTool，把备份目录里的文件复制回 <code>data/</code> 覆盖后重新启动。</div>
          <div class="sync-actions">
            <button class="btn btn-primary btn-sm" :disabled="backupBusy" @click="createBackup">{{ backupBusy ? '备份中…' : '立即备份' }}</button>
            <button class="btn btn-sm" @click="openDataDir">{{ isDesktop ? '打开数据目录' : '复制数据目录路径' }}</button>
            <span class="hint">共 {{ backups.length }} 份备份</span>
          </div>
          <div v-if="backups.length" class="set-backup-list">
            <div v-for="b in backups.slice(0, 5)" :key="b.name" class="set-backup-row">
              <span class="mono">{{ b.name }}</span>
              <span class="hint">{{ fmtTime(b.at) }} · {{ b.files }} 个文件{{ b.auto ? ' · 自动' : ' · 手动' }}</span>
            </div>
          </div>
          <div v-else class="hint">暂无备份（下次启动会自动创建今日备份）</div>
        </div>
        <div class="set-card">
          <h4>桌面端与安装包</h4>
          <div class="set-desc">Windows 安装包（NSIS）、macOS 安装包（DMG，x64 / arm64）由 Electron + electron-builder 打包，内置 JRE 17 与前端页面；安装版与绿色版都可用。当前版本未做代码签名：Windows 首次运行请在 SmartScreen 中选择「更多信息 → 仍要运行」；macOS 首次打开请右键 → 打开，或执行 <code>xattr -dr com.apple.quarantine /Applications/OpsTool.app</code>。</div>
          <div class="set-row"><span class="sk">安装包命名</span><span class="sv mono">OpsTool-Setup-{{ appInfo.version }}-win-x64.exe / OpsTool-{{ appInfo.version }}-mac-{x64,arm64}.dmg</span></div>
          <div class="set-row"><span class="sk">数据与备份</span><span class="sv">数据保存在安装目录 <code>data/</code>，重装/升级前请保留该目录；启动时会自动备份到 <code>data/backups/</code></span></div>
        </div>
      </template>
    </div>
  </div>
</template>
