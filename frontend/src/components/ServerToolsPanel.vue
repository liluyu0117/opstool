<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount } from 'vue'
import { api } from '../api.js'
import { store } from '../store.js'
import { toast, copyText, askConfirm, fmtSize } from '../ui.js'
import DropSelect from './DropSelect.vue'

const props = defineProps({
  connId: { type: String, required: true },
  initialTab: { type: String, default: 'monitor' }
})
const emit = defineEmits(['close'])

const TABS = [
  { key: 'monitor', label: '服务器监控' },
  { key: 'process', label: '进程管理' },
  { key: 'ports', label: '端口 / 连接' },
  { key: 'sysinfo', label: '系统信息' },
  { key: 'batch', label: '批量执行' }
]
const tab = ref(props.initialTab || 'monitor')

const sshList = computed(() => (store.connections || []).filter((c) => c.type === 'SSH'))

/* ---------- Monitor ---------- */
const mon = reactive({ loading: false, error: '', data: null, history: [], timer: null, active: false })
async function loadMonitor() {
  if (!props.connId) return
  mon.loading = true
  try {
    const d = await api.get('/api/ssh/monitor?connId=' + encodeURIComponent(props.connId))
    mon.data = d
    mon.error = ''
    mon.history.push({
      t: Date.now(), cpu: Number(d.cpuPercent || 0), mem: Number(d.memoryPercent || 0), disk: Number(d.diskPercent || 0),
      rx: Number(d.netRxBytes || 0), tx: Number(d.netTxBytes || 0)
    })
    if (mon.history.length > 60) mon.history.shift()
  } catch (e) { mon.error = e.message || '监控读取失败' } finally { mon.loading = false }
}
function startMon() {
  if (mon.active) return
  mon.active = true
  loadMonitor()
  mon.timer = setInterval(loadMonitor, 3000)
}
function stopMon() {
  mon.active = false
  if (mon.timer) { clearInterval(mon.timer); mon.timer = null }
}
function spark(key, w = 540, h = 110, color = '#22b534') {
  const arr = mon.history.map((x) => x[key])
  if (arr.length < 2) return ''
  const max = Math.max(1, ...arr)
  const pts = arr.map((v, i) => {
    const x = (i / (arr.length - 1)) * w
    const y = h - (v / max) * (h - 10) - 5
    return x.toFixed(1) + ',' + y.toFixed(1)
  })
  return '<svg xmlns="http://www.w3.org/2000/svg" width="' + w + '" height="' + h + '" viewBox="0 0 ' + w + ' ' + h + '"><path d="M' + pts.join(' L') + '" fill="none" stroke="' + color + '" stroke-width="2"/><text x="6" y="14" font-size="10" fill="#94a3b8">max ' + round(max) + (key === 'cpu' || key === 'mem' || key === 'disk' ? '%' : '') + '</text></svg>'
}
function round(v) { return Math.round(v * 10) / 10 }
const netText = computed(() => {
  const d = mon.data
  if (!d) return '-'
  return fmtSize(d.netRxBytes || 0) + ' / ' + fmtSize(d.netTxBytes || 0)
})

/* ---------- Processes ---------- */
const proc = reactive({ list: [], loading: false, q: '', sortKey: 'cpu' })
async function loadProcesses() {
  proc.loading = true
  try { proc.list = await api.get('/api/ssh/processes?connId=' + encodeURIComponent(props.connId) + (proc.q.trim() ? '&q=' + encodeURIComponent(proc.q.trim()) : '')) }
  catch (e) { toast(e.message, 'error', 6000) } finally { proc.loading = false }
}
const procSorted = computed(() => {
  const list = (proc.list || []).slice()
  const k = proc.sortKey
  if (k === 'pid') list.sort((a, b) => Number(b.pid) - Number(a.pid))
  else if (k === 'mem') list.sort((a, b) => Number(b.mem) - Number(a.mem))
  else if (k === 'cpu') list.sort((a, b) => Number(b.cpu) - Number(a.cpu))
  return list
})
async function killProc(p, sig) {
  if (!(await askConfirm('确定向进程 ' + p.pid + ' 发送 ' + sig + ' 信号吗？\n' + p.command, '结束进程'))) return
  try {
    const res = await api.post('/api/ssh/kill', { connId: props.connId, pid: p.pid, signal: sig })
    toast(res.ok ? '已发送结束信号' : (res.message || '操作失败'), res.ok ? 'success' : 'error', 3000)
    loadProcesses()
  } catch (e) { toast(e.message, 'error', 6000) }
}

/* ---------- Ports ---------- */
const ports = reactive({ items: [], raw: '', loading: false, q: '' })
async function loadPorts() {
  ports.loading = true
  try {
    const res = await api.get('/api/ssh/ports?connId=' + encodeURIComponent(props.connId))
    ports.items = res.items || []
    ports.raw = res.raw || ''
  } catch (e) { toast(e.message, 'error', 6000) } finally { ports.loading = false }
}
const portsFiltered = computed(() => {
  const q = ports.q.trim().toLowerCase()
  return ports.items.filter((p) => !q || (p.local + ' ' + p.process + ' ' + p.state).toLowerCase().includes(q))
})

/* ---------- System info ---------- */
const sys = reactive({ data: null, loading: false })
async function loadSys() {
  sys.loading = true
  try { sys.data = await api.get('/api/ssh/system-info?connId=' + encodeURIComponent(props.connId)) }
  catch (e) { toast(e.message, 'error', 6000) } finally { sys.loading = false }
}
const memText = computed(() => {
  const d = sys.data
  if (!d) return ''
  const used = Number(d.memoryUsedKb || 0), total = Number(d.memoryTotalKb || 0)
  if (!total) return '-'
  return (used / 1024 / 1024).toFixed(2) + ' GB / ' + (total / 1024 / 1024).toFixed(2) + ' GB (' + Math.round(used * 100 / total) + '%)'
})
const diskText = computed(() => {
  const d = sys.data
  if (!d || !d.diskSizeKb) return '-'
  const used = Number(d.diskUsedKb || 0), total = Number(d.diskSizeKb || 0)
  return fmtSize(used * 1024) + ' / ' + fmtSize(total * 1024) + ' (' + Math.round(used * 100 / total) + '%)'
})

/* ---------- Batch exec ---------- */
const batch = reactive({ selected: [], command: '', timeoutSec: 30, loading: false, results: [] })
const batchSelectedSet = computed(() => new Set(batch.selected))
function toggleBatch(id) {
  const i = batch.selected.indexOf(id)
  if (i >= 0) batch.selected.splice(i, 1)
  else batch.selected.push(id)
}
function selectAllBatch() { batch.selected = sshList.value.map((c) => c.id) }
function clearBatch() { batch.selected = [] }
async function runBatch() {
  if (!batch.selected.length) return toast('请选择至少一台服务器', 'error')
  if (!batch.command.trim()) return toast('请输入要执行的命令', 'error')
  batch.loading = true
  batch.results = []
  try {
    const res = await api.post('/api/ssh/batch-exec', { connIds: batch.selected, command: batch.command, timeoutSec: batch.timeoutSec })
    batch.results = res.results || []
    toast('批量执行完成：' + res.success + ' / ' + res.total + ' 成功', res.success === res.total ? 'success' : 'info', 3500)
  } catch (e) { toast(e.message, 'error', 7000) } finally { batch.loading = false }
}

onMounted(() => {
  startMon()
})
onBeforeUnmount(() => stopMon())
function switchTab(k) {
  tab.value = k
  if (k === 'process' && !proc.list.length) loadProcesses()
  if (k === 'ports' && !ports.items.length) loadPorts()
  if (k === 'sysinfo' && !sys.data) loadSys()
  if (k !== 'monitor') stopMon()
  else startMon()
}
</script>

<template>
  <div class="modal-mask" @click.self="emit('close')">
    <div class="modal map-modal" style="width: 1000px">
      <div class="modal-head">
        <h3>服务器工具</h3>
        <button class="btn btn-ghost btn-sm" @click="emit('close')">✕</button>
      </div>
      <div class="map-tabs">
        <button v-for="t in TABS" :key="t.key" class="map-tab" :class="{ active: tab === t.key }" @click="switchTab(t.key)">{{ t.label }}</button>
        <span class="flex1"></span>
        <span class="hint">{{ (store.connections || []).find((c) => c.id === connId)?.name || '' }}</span>
      </div>
      <div class="modal-body map-body">
        <!-- Monitor -->
        <template v-if="tab === 'monitor'">
          <div class="map-row">
            <button v-if="!mon.active" class="btn btn-primary btn-sm" @click="startMon">开始监控</button>
            <button v-else class="btn btn-danger btn-sm" @click="stopMon">停止监控</button>
            <button class="btn btn-sm" :disabled="mon.loading" @click="loadMonitor">{{ mon.loading ? '采样中…' : '立即刷新' }}</button>
            <span class="hint">每 3 秒采样一次，无需在服务器安装 Agent（读取 /proc 与 df）</span>
          </div>
          <div v-if="mon.error" class="err-box">{{ mon.error }}</div>
          <template v-if="mon.data">
            <div class="srv-metrics">
              <div class="srv-metric"><span class="l">CPU 使用率</span><b :style="{ color: mon.data.cpuPercent > 85 ? '#b91c1c' : mon.data.cpuPercent > 60 ? '#b45309' : '#15803d' }">{{ mon.data.cpuPercent }}%</b><div class="bar"><i :style="{ width: Math.min(100, mon.data.cpuPercent) + '%' }"></i></div></div>
              <div class="srv-metric"><span class="l">内存使用率</span><b>{{ mon.data.memoryPercent }}%</b><span class="hint">{{ fmtSize((mon.data.memoryUsedKb || 0) * 1024) }} / {{ fmtSize((mon.data.memoryTotalKb || 0) * 1024) }}</span><div class="bar"><i :style="{ width: Math.min(100, mon.data.memoryPercent) + '%' }"></i></div></div>
              <div class="srv-metric"><span class="l">根分区磁盘</span><b>{{ mon.data.diskPercent }}%</b><span class="hint">{{ fmtSize((mon.data.diskUsedKb || 0) * 1024) }} / {{ fmtSize((mon.data.diskTotalKb || 0) * 1024) }}</span><div class="bar"><i :style="{ width: Math.min(100, mon.data.diskPercent) + '%' }"></i></div></div>
              <div class="srv-metric"><span class="l">负载 / 运行时间</span><b style="font-size: 14px">{{ (mon.data.load || '').split(' ').slice(0, 3).join(' ') || '-' }}</b><span class="hint">运行 {{ Math.floor((mon.data.uptimeSeconds || 0) / 3600) }} 小时</span></div>
              <div class="srv-metric"><span class="l">网络累计（RX / TX）</span><b style="font-size: 13px">{{ netText }}</b></div>
            </div>
            <div class="srv-charts">
              <div class="srv-chart"><div class="hint">CPU %</div><div v-html="spark('cpu', 520, 110, '#22b534')"></div></div>
              <div class="srv-chart"><div class="hint">内存 %</div><div v-html="spark('mem', 520, 110, '#0ea5e9')"></div></div>
              <div class="srv-chart"><div class="hint">磁盘 %</div><div v-html="spark('disk', 520, 110, '#f59e0b')"></div></div>
            </div>
          </template>
          <div v-else-if="!mon.loading" class="map-empty">点击「开始监控」读取服务器 CPU / 内存 / 磁盘 / 网络 / 负载信息。</div>
        </template>

        <!-- Processes -->
        <template v-else-if="tab === 'process'">
          <div class="map-row">
            <input v-model="proc.q" class="input mono" style="width: 260px; height: 28px" placeholder="搜索 PID / 用户 / 命令" @keyup.enter="loadProcesses" />
            <button class="btn btn-primary btn-sm" :disabled="proc.loading" @click="loadProcesses">{{ proc.loading ? '加载中…' : '搜索 / 刷新' }}</button>
            <label>排序</label>
            <div style="width: 140px"><DropSelect size="sm" :model-value="proc.sortKey" :options="[{ label: 'CPU 降序', value: 'cpu' }, { label: '内存降序', value: 'mem' }, { label: 'PID 降序', value: 'pid' }]" @update:model-value="(v) => (proc.sortKey = v)" /></div>
            <span class="hint">共 {{ proc.list.length }} 个进程</span>
          </div>
          <div class="map-table-wrap" style="max-height: 460px">
            <table class="data-table">
              <thead><tr><th>PID</th><th>PPID</th><th>用户</th><th>CPU%</th><th>MEM%</th><th>状态</th><th>命令</th><th></th></tr></thead>
              <tbody>
                <tr v-for="p in procSorted" :key="p.pid">
                  <td class="mono">{{ p.pid }}</td><td class="mono">{{ p.ppid }}</td><td>{{ p.user }}</td><td class="mono">{{ p.cpu }}</td><td class="mono">{{ p.mem }}</td><td>{{ p.stat }}</td>
                  <td class="mono" style="max-width: 420px; overflow: hidden; text-overflow: ellipsis" :title="p.command">{{ p.command }}</td>
                  <td style="white-space: nowrap"><button class="btn btn-sm" @click="killProc(p, 'TERM')">结束</button> <button class="btn btn-danger btn-sm" @click="killProc(p, 'KILL')">强杀</button></td>
                </tr>
                <tr v-if="!procSorted.length"><td colspan="8" class="map-empty">{{ proc.loading ? '加载中…' : '暂无进程数据' }}</td></tr>
              </tbody>
            </table>
          </div>
        </template>

        <!-- Ports -->
        <template v-else-if="tab === 'ports'">
          <div class="map-row">
            <input v-model="ports.q" class="input mono" style="width: 260px; height: 28px" placeholder="过滤端口 / 进程 / 状态" />
            <button class="btn btn-primary btn-sm" :disabled="ports.loading" @click="loadPorts">{{ ports.loading ? '加载中…' : '刷新端口列表' }}</button>
            <span class="hint">共 {{ portsFiltered.length }} 条监听 / 连接记录（来自 ss / netstat）</span>
          </div>
          <div class="map-table-wrap" style="max-height: 460px">
            <table class="data-table">
              <thead><tr><th>协议</th><th>状态</th><th>本地地址</th><th>对端地址</th><th>进程</th></tr></thead>
              <tbody>
                <tr v-for="(p, i) in portsFiltered" :key="i">
                  <td>{{ p.protocol }}</td><td>{{ p.state }}</td><td class="mono">{{ p.local }}</td><td class="mono">{{ p.peer }}</td><td class="mono">{{ p.process }}</td>
                </tr>
                <tr v-if="!portsFiltered.length"><td colspan="5" class="map-empty">{{ ports.loading ? '加载中…' : '暂无数据' }}</td></tr>
              </tbody>
            </table>
          </div>
        </template>

        <!-- System info -->
        <template v-else-if="tab === 'sysinfo'">
          <div class="map-row">
            <button class="btn btn-primary btn-sm" :disabled="sys.loading" @click="loadSys">{{ sys.loading ? '读取中…' : '刷新系统信息' }}</button>
          </div>
          <div v-if="sys.data" class="sysinfo-grid">
            <div class="sysinfo-item"><label>主机名</label><div class="mono">{{ sys.data.hostname || '-' }}</div></div>
            <div class="sysinfo-item"><label>操作系统 / 内核</label><div class="mono">{{ sys.data.os || '-' }}</div></div>
            <div class="sysinfo-item"><label>运行时间</label><div>{{ sys.data.uptime || '-' }}</div></div>
            <div class="sysinfo-item"><label>负载</label><div class="mono">{{ sys.data.load || '-' }}</div></div>
            <div class="sysinfo-item"><label>CPU</label><div>{{ sys.data.cpuModel || '-' }} × {{ sys.data.cpuCount || '-' }}</div></div>
            <div class="sysinfo-item"><label>内存</label><div>{{ memText }}</div></div>
            <div class="sysinfo-item"><label>根分区磁盘</label><div>{{ diskText }}</div></div>
            <div class="sysinfo-item"><label>IP 地址</label><div class="mono">{{ sys.data.ips || '-' }}</div></div>
            <div class="sysinfo-item"><label>Docker</label><div>{{ sys.data.docker || 'none' }}</div></div>
          </div>
          <div v-else-if="!sys.loading" class="map-empty">点击「刷新系统信息」读取系统版本、内核、CPU、内存、磁盘、IP、Docker 等巡检信息。</div>
        </template>

        <!-- Batch exec -->
        <template v-else>
          <div class="map-row">
            <span class="hint">选择服务器（已选 {{ batch.selected.length }} / {{ sshList.length }}）</span>
            <button class="btn btn-sm" @click="selectAllBatch">全选</button>
            <button class="btn btn-sm" @click="clearBatch">清空</button>
          </div>
          <div class="batch-hosts">
            <label v-for="c in sshList" :key="c.id" class="batch-host" :class="{ on: batchSelectedSet.has(c.id) }">
              <input type="checkbox" :checked="batchSelectedSet.has(c.id)" @change="toggleBatch(c.id)" />
              <span class="batch-host-name">{{ c.name }}</span>
              <span class="hint mono">{{ c.host }}</span>
            </label>
          </div>
          <div class="map-row map-col">
            <label>执行命令</label>
            <textarea v-model="batch.command" class="map-textarea mono" style="height: 80px" spellcheck="false" placeholder="例如：uptime && df -h /"></textarea>
            <div class="map-row" style="padding: 0">
              <label>超时（秒）</label>
              <input v-model.number="batch.timeoutSec" type="number" min="1" max="300" class="input mono" style="width: 80px; height: 28px" />
              <button class="btn btn-primary btn-sm" :disabled="batch.loading" @click="runBatch">{{ batch.loading ? '执行中…' : '批量执行' }}</button>
            </div>
          </div>
          <div v-if="batch.results.length" class="batch-results">
            <div v-for="r in batch.results" :key="r.connId" class="batch-result">
              <div class="batch-result-head">
                <span class="badge" :class="r.ok ? 'badge-emerald' : 'badge-red'">{{ r.ok ? '成功' : '失败' }}</span>
                <b>{{ r.name }}</b><span class="hint mono">{{ r.host }}</span>
                <span class="hint">{{ r.elapsedMs }} ms · exit {{ r.exitCode }}</span>
                <span class="flex1"></span>
                <button class="btn btn-ghost btn-sm" @click="copyText((r.stdout || '') + (r.stderr ? '\n' + r.stderr : ''), r.name + ' 输出')">复制输出</button>
              </div>
              <pre class="map-pre mono" style="min-height: 40px; max-height: 220px">{{ (r.stdout || '') + (r.stderr ? '\n' + r.stderr : '') || '（无输出）' }}</pre>
            </div>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>
