<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount, watch } from 'vue'
import { api } from '../api.js'
import { store, loadConnections } from '../store.js'
import { toast, copyText, askConfirm, fmtTime } from '../ui.js'
import { downloadText, safeFileName, fileStamp } from '../exporters.js'

const props = defineProps({
  connId: { type: String, required: true },
  conn: { type: Object, default: null },
  db: { type: Number, default: 0 },
  selectedKey: { type: String, default: '' },
  keys: { type: Array, default: () => [] },
  pattern: { type: String, default: '*' },
  initialTab: { type: String, default: 'pubsub' }
})
const emit = defineEmits(['close', 'refresh', 'select-key'])

const TABS = [
  { key: 'pubsub', label: '发布 / 订阅' },
  { key: 'monitor', label: 'MONITOR 监控' },
  { key: 'data', label: 'Key 导入导出' },
  { key: 'oplog', label: '操作日志' },
  { key: 'profile', label: '连接配置' }
]
const tab = ref(props.initialTab || 'pubsub')

/* ---------- Pub/Sub ---------- */
const pub = reactive({ channels: '', patterns: '', publishChannel: '', publishMessage: '', running: false, messages: [], error: '', busy: false })
let pubTimer = null
async function loadPubStatus() {
  try {
    const res = await api.get('/api/redis/pubsub/status?connId=' + encodeURIComponent(props.connId))
    pub.running = !!res.running
    pub.error = res.error || ''
    pub.messages = res.messages || []
  } catch (e) { /* ignore poll errors */ }
}
async function startPub() {
  const channels = pub.channels.split(/[,，\s]+/).map((x) => x.trim()).filter(Boolean)
  const patterns = pub.patterns.split(/[,，\s]+/).map((x) => x.trim()).filter(Boolean)
  if (!channels.length && !patterns.length) return toast('请填写订阅频道或频道模式', 'error')
  pub.busy = true
  try {
    const res = await api.post('/api/redis/pubsub/start', { connId: props.connId, channels, patterns })
    pub.running = !!res.running
    pub.messages = res.messages || []
    toast('已开始订阅', 'success')
  } catch (e) { toast(e.message, 'error', 6000) } finally { pub.busy = false }
}
async function stopPub() {
  try { await api.post('/api/redis/pubsub/stop', { connId: props.connId }); pub.running = false; toast('已停止订阅', 'info') }
  catch (e) { toast(e.message, 'error') }
}
async function publishMsg() {
  if (!pub.publishChannel.trim()) return toast('请填写发布频道', 'error')
  try {
    const res = await api.post('/api/redis/pubsub/publish', { connId: props.connId, db: String(props.db), channel: pub.publishChannel.trim(), message: pub.publishMessage })
    toast('已发布，收到 ' + (res.receivers || 0) + ' 个订阅者', 'success')
  } catch (e) { toast(e.message, 'error', 6000) }
}

/* ---------- MONITOR ---------- */
const mon = reactive({ running: false, error: '', lines: [], since: 0, filter: '', starting: false })
let monTimer = null
async function startMon() {
  mon.starting = true; mon.lines = []; mon.since = 0
  try {
    const res = await api.post('/api/redis/monitor/start', { connId: props.connId })
    mon.running = !!res.running
    toast('MONITOR 已启动', 'success')
  } catch (e) { toast(e.message, 'error', 6000) } finally { mon.starting = false }
}
async function pollMon() {
  if (!mon.running) return
  try {
    const res = await api.get('/api/redis/monitor/poll?connId=' + encodeURIComponent(props.connId) + '&since=' + mon.since)
    mon.running = !!res.running
    mon.error = res.error || ''
    mon.since = res.seq || mon.since
    if (res.lines && res.lines.length) {
      mon.lines.push(...res.lines)
      if (mon.lines.length > 800) mon.lines.splice(0, mon.lines.length - 800)
      if (!mon.running) clearInterval(monTimer)
    }
  } catch (e) { /* ignore */ }
}
async function stopMon() {
  try { await api.post('/api/redis/monitor/stop', { connId: props.connId }); mon.running = false; toast('已停止监控', 'info') }
  catch (e) { toast(e.message, 'error') }
}
const monLines = computed(() => {
  const q = mon.filter.trim().toLowerCase()
  return mon.lines.filter((l) => !q || String(l.command || '').toLowerCase().includes(q))
})

/* ---------- Import / Export keys ---------- */
const data = reactive({ exportSelected: true, loading: false, fileName: '', importItems: [], overwrite: false, result: null })
function parseImport(text) {
  const obj = JSON.parse(text)
  if (Array.isArray(obj)) return obj
  if (obj && Array.isArray(obj.items)) return obj.items
  throw new Error('文件格式应为导出生成的 JSON（含 items 数组）或 Key 数组')
}
async function onImportFile(ev) {
  const f = ev.target.files?.[0]
  ev.target.value = ''
  if (!f) return
  data.fileName = f.name
  data.result = null
  try {
    data.importItems = parseImport(await f.text())
    toast('已读取 ' + data.importItems.length + ' 个 Key', 'success', 2000)
  } catch (e) { toast(e.message, 'error', 5000); data.importItems = [] }
}
async function exportKeys() {
  let list = []
  if (data.exportSelected) {
    if (!props.selectedKey) return toast('请先选中一个 Key，或取消「仅导出选中 Key」', 'error')
    list = [props.selectedKey]
  } else {
    list = (props.keys || []).map((k) => k.key || k).filter(Boolean)
    if (!list.length) return toast('当前列表没有可导出的 Key', 'error')
  }
  data.loading = true
  try {
    const res = await api.post('/api/redis/export-keys', { connId: props.connId, db: props.db, keys: list })
    const filename = safeFileName((props.conn?.name || 'redis') + '-db' + props.db + '-keys-' + fileStamp()) + '.json'
    downloadText(filename, JSON.stringify({ app: 'OpsTool', type: 'redis-keys', exportedAt: res.exportedAt, db: props.db, items: res.items || [] }, null, 2), 'application/json;charset=utf-8')
    toast('已导出 ' + res.count + ' 个 Key', 'success')
  } catch (e) { toast(e.message, 'error', 6000) } finally { data.loading = false }
}
async function importKeys() {
  if (!data.importItems.length) return toast('请先选择要导入的 JSON 文件', 'error')
  data.loading = true; data.result = null
  try {
    const res = await api.post('/api/redis/import-keys', { connId: props.connId, db: props.db, items: data.importItems, overwrite: data.overwrite })
    data.result = res
    toast('导入完成：成功 ' + res.imported + '，跳过 ' + res.skipped + '，失败 ' + (res.errors || []).length, (res.errors || []).length ? 'info' : 'success', 4000)
    emit('refresh')
  } catch (e) { toast(e.message, 'error', 6000) } finally { data.loading = false }
}

/* ---------- Operation log ---------- */
const oplog = reactive({ entries: [] })
const OPLOG_KEY = 'ops_redis_oplog_' + props.connId
function loadOplog() {
  try {
    const arr = JSON.parse(localStorage.getItem(OPLOG_KEY) || '[]')
    oplog.entries = Array.isArray(arr) ? arr.slice(0, 300) : []
  } catch (e) { oplog.entries = [] }
}
function clearOplog() {
  try { localStorage.removeItem(OPLOG_KEY) } catch (e) { /* ignore */ }
  oplog.entries = []
  toast('操作日志已清空', 'success')
}

/* ---------- Connection profile ---------- */
function exportProfile() {
  const c = props.conn || store.connections.find((x) => x.id === props.connId)
  if (!c) return toast('找不到当前连接信息', 'error')
  const profile = {
    name: c.name, type: 'REDIS', host: c.host, port: c.port, username: c.username || '', database: String(c.database || '0'),
    sshTunnelId: c.sshTunnelId || '', sslMode: c.sslMode || '', sentinelMaster: c.sentinelMaster || '', proxyUrl: c.proxyUrl || ''
  }
  downloadText(safeFileName(c.name + '-redis-profile') + '.json', JSON.stringify(profile, null, 2), 'application/json;charset=utf-8')
  toast('已导出连接配置（不含密码）', 'success')
}
async function onProfileFile(ev) {
  const f = ev.target.files?.[0]
  ev.target.value = ''
  if (!f) return
  try {
    const p = JSON.parse(await f.text())
    const arr = Array.isArray(p) ? p : [p]
    let n = 0
    for (const x of arr) {
      if (!x || !x.host) continue
      await api.post('/api/connections', {
        name: x.name || 'Redis', type: 'REDIS', host: String(x.host), port: Number(x.port) || 6379,
        username: x.username || '', password: '', database: String(x.database ?? '0'),
        sshTunnelId: x.sshTunnelId || '', sslMode: x.sslMode || '', sentinelMaster: x.sentinelMaster || '', proxyUrl: x.proxyUrl || ''
      })
      n++
    }
    await loadConnections()
    toast('已导入 ' + n + ' 个 Redis 连接配置（密码需重新填写）', 'success', 4000)
  } catch (e) { toast(e.message, 'error', 5000) }
}

onMounted(() => {
  loadPubStatus()
  loadOplog()
  pubTimer = setInterval(() => { if (tab.value === 'pubsub' && pub.running) loadPubStatus() }, 800)
  monTimer = setInterval(pollMon, 500)
})
onBeforeUnmount(() => {
  if (pubTimer) clearInterval(pubTimer)
  if (monTimer) clearInterval(monTimer)
  if (mon.running) api.post('/api/redis/monitor/stop', { connId: props.connId }).catch(() => {})
  if (pub.running) api.post('/api/redis/pubsub/stop', { connId: props.connId }).catch(() => {})
})
watch(() => props.connId, () => { loadPubStatus(); loadOplog() })
</script>

<template>
  <div class="modal-mask" @click.self="emit('close')">
    <div class="modal map-modal" style="width: 920px">
      <div class="modal-head">
        <h3>Redis 工具 <span class="hint" style="font-weight: 400; font-size: 12px">· db{{ db }}</span></h3>
        <button class="btn btn-ghost btn-sm" @click="emit('close')">✕</button>
      </div>
      <div class="map-tabs">
        <button v-for="t in TABS" :key="t.key" class="map-tab" :class="{ active: tab === t.key }" @click="tab = t.key">{{ t.label }}</button>
      </div>
      <div class="modal-body map-body">
        <!-- Pub/Sub -->
        <template v-if="tab === 'pubsub'">
          <div class="map-row">
            <label>订阅频道</label>
            <input v-model="pub.channels" class="input mono" style="flex: 1; min-width: 160px; height: 28px" placeholder="多个用逗号分隔，如 order:created,user:*" :disabled="pub.running" />
            <label>频道模式</label>
            <input v-model="pub.patterns" class="input mono" style="flex: 1; min-width: 140px; height: 28px" placeholder="如 order:*" :disabled="pub.running" />
            <button v-if="!pub.running" class="btn btn-primary btn-sm" :disabled="pub.busy" @click="startPub">开始订阅</button>
            <button v-else class="btn btn-danger btn-sm" @click="stopPub">停止订阅</button>
          </div>
          <div class="map-row">
            <label>发布消息</label>
            <input v-model="pub.publishChannel" class="input mono" style="width: 180px; height: 28px" placeholder="频道" />
            <input v-model="pub.publishMessage" class="input mono" style="flex: 1; min-width: 180px; height: 28px" placeholder="消息内容" @keyup.enter="publishMsg" />
            <button class="btn btn-sm" @click="publishMsg">发布</button>
            <span class="badge" :class="pub.running ? 'badge-emerald' : 'badge-gray'">{{ pub.running ? '订阅中' : '未订阅' }}</span>
          </div>
          <div v-if="pub.error" class="err-box">{{ pub.error }}</div>
          <div class="map-table-wrap" style="min-height: 240px">
            <div v-if="!pub.messages.length" class="map-empty">暂无消息。订阅频道后，使用其他客户端或上方「发布消息」发送消息即可实时显示。</div>
            <div v-for="(m, i) in pub.messages.slice().reverse()" :key="i" class="pub-msg-row" :class="m.type">
              <span class="mono pub-msg-time">{{ fmtTime(m.at) }}</span>
              <span class="badge badge-purple">{{ m.type }}</span>
              <span class="mono pub-msg-ch">{{ m.channel }}</span>
              <span class="mono pub-msg-body">{{ m.message }}</span>
            </div>
          </div>
        </template>

        <!-- Monitor -->
        <template v-else-if="tab === 'monitor'">
          <div class="map-row">
            <button v-if="!mon.running" class="btn btn-primary btn-sm" :disabled="mon.starting" @click="startMon">{{ mon.starting ? '启动中…' : '启动 MONITOR' }}</button>
            <button v-else class="btn btn-danger btn-sm" @click="stopMon">停止监控</button>
            <input v-model="mon.filter" class="input mono" style="width: 220px; height: 28px" placeholder="过滤命令关键字" />
            <span class="hint">已捕获 {{ mon.lines.length }} 条 · 显示 {{ monLines.length }} 条</span>
            <span class="badge" :class="mon.running ? 'badge-emerald' : 'badge-gray'">{{ mon.running ? '监控中' : '未启动' }}</span>
            <span class="flex1"></span>
            <button class="btn btn-sm" :disabled="!mon.lines.length" @click="copyText(mon.lines.map((l) => l.command).join('\n'), 'MONITOR 日志')">复制日志</button>
            <button class="btn btn-sm" :disabled="!mon.lines.length" @click="mon.lines = []">清空</button>
          </div>
          <div v-if="mon.error" class="err-box">{{ mon.error }}</div>
          <pre class="rd-monitor-pre mono">{{ monLines.length ? monLines.map((l) => l.command).join('\n') : '点击「启动 MONITOR」后，服务器收到的 Redis 命令会实时显示在这里。注意 MONITOR 对高并发实例有一定性能影响，排障后请停止。' }}</pre>
        </template>

        <!-- Import/Export -->
        <template v-else-if="tab === 'data'">
          <div class="map-row">
            <label class="map-check"><input type="checkbox" v-model="data.exportSelected" /> 仅导出当前选中 Key</label>
            <span class="hint">当前选中：{{ selectedKey || '无' }} · 已加载 Keys：{{ (keys || []).length }} 个</span>
            <button class="btn btn-primary btn-sm" :disabled="data.loading" @click="exportKeys">导出 Key 数据 JSON</button>
            <label class="btn btn-primary btn-sm" style="cursor: pointer">选择导入文件<input type="file" accept=".json" style="display: none" @change="onImportFile" /></label>
            <label class="map-check"><input type="checkbox" v-model="data.overwrite" /> 覆盖已存在 Key</label>
            <button class="btn btn-sm" :disabled="data.loading || !data.importItems.length" @click="importKeys">{{ data.loading ? '处理中…' : '开始导入（' + data.importItems.length + '）' }}</button>
          </div>
          <div v-if="data.fileName" class="hint">已读取文件：{{ data.fileName }} · {{ data.importItems.length }} 个 Key</div>
          <div v-if="data.result" class="map-result-box">
            <div>成功导入 <b>{{ data.result.imported }}</b> 个，跳过 {{ data.result.skipped }} 个，失败 {{ (data.result.errors || []).length }} 个</div>
            <div v-for="(e, i) in (data.result.errors || []).slice(0, 20)" :key="i" style="color:#b91c1c">{{ e.key }}：{{ e.error }}</div>
          </div>
          <div v-if="data.importItems.length" class="map-table-wrap">
            <table class="data-table">
              <thead><tr><th>#</th><th>Key</th><th>类型</th><th>TTL</th></tr></thead>
              <tbody>
                <tr v-for="(it, i) in data.importItems.slice(0, 50)" :key="i"><td class="row-idx">{{ i + 1 }}</td><td class="mono">{{ it.key }}</td><td>{{ it.type }}</td><td class="mono">{{ it.ttl }}</td></tr>
              </tbody>
            </table>
          </div>
          <div v-else class="map-empty">导出会生成包含类型、值和 TTL 的 JSON 文件；导入时保留类型与 TTL，并支持覆盖或跳过已存在 Key。</div>
        </template>

        <!-- Operation Log -->
        <template v-else-if="tab === 'oplog'">
          <div class="map-row">
            <span class="hint">记录当前连接在本机执行过的 Key 增删改、TTL、批量操作等（最近 300 条）</span>
            <span class="flex1"></span>
            <button class="btn btn-sm" :disabled="!oplog.entries.length" @click="copyText(oplog.entries.map((e) => fmtTime(e.at) + ' [' + e.action + '] ' + e.detail).join('\n'), '操作日志')">复制日志</button>
            <button class="btn btn-sm" @click="loadOplog">刷新</button>
            <button class="btn btn-danger btn-sm" :disabled="!oplog.entries.length" @click="clearOplog">清空</button>
          </div>
          <div class="map-table-wrap" style="min-height: 240px">
            <div v-if="!oplog.entries.length" class="map-empty">暂无操作日志。执行保存值、改名、设置 TTL、删除等操作后会记录在这里。</div>
            <div v-for="(e, i) in oplog.entries" :key="i" class="pub-msg-row">
              <span class="mono pub-msg-time">{{ fmtTime(e.at) }}</span>
              <span class="badge badge-amber">{{ e.action }}</span>
              <span class="mono pub-msg-body">{{ e.detail }}</span>
            </div>
          </div>
        </template>

        <!-- Profile -->
        <template v-else>
          <div class="map-row">
            <button class="btn btn-primary btn-sm" @click="exportProfile">导出当前连接配置</button>
            <label class="btn btn-primary btn-sm" style="cursor: pointer">导入连接配置文件<input type="file" accept=".json" style="display: none" @change="onProfileFile" /></label>
            <span class="hint">导出不包含密码，导入后需重新填写密码；支持单个 JSON 对象或数组。</span>
          </div>
          <div class="map-empty">可以导出当前 Redis 连接的主机、端口、DB、SSH 隧道、SSL、Sentinel、代理配置，便于迁移或分享给同事。</div>
        </template>
      </div>
    </div>
  </div>
</template>
