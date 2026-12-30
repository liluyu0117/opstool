<script setup>
import { computed, onMounted, onBeforeUnmount, reactive, ref } from 'vue'
import { api } from '../api.js'
import { store } from '../store.js'
import { toast, copyText, fmtSize, askConfirm } from '../ui.js'
import ApiRequestPanel from '../components/ApiRequestPanel.vue'
import TestRunner from '../components/TestRunner.vue'
import DropSelect from '../components/DropSelect.vue'
import { downloadText, fileStamp } from '../exporters.js'

const status = reactive({
  running: false,
  port: 9000,
  host: '',
  address: '',
  ips: [],
  systemProxyEnabled: false,
  localAddress: '',
  os: '',
  caTrusted: null,
  caReady: false,
  caPath: '',
  caFingerprint: '',
  total: 0,
  lastError: ''
})
const portInput = ref(9000)
const records = ref([])
const total = ref(0)
const selected = ref(null)
const detail = ref(null)
const detailLoading = ref(false)
const detailTab = ref('req')
const q = ref('')
const proto = ref('全部')
const typeFilter = ref('all')
const statusFilter = ref('全部')
const hostFilter = ref('全部')
const methodFilter = ref('全部')
const detailSearch = ref('')
const replayPayload = ref(null)
const activeTab = ref(['capture', 'api', 'test'].includes(store.testTab) ? store.testTab : 'capture')
function switchTab(t) {
  activeTab.value = t
  store.testTab = t
  if (t === 'capture') {
    loadStatus(true)
    loadRequests(true)
  }
}
const caModal = ref(false)
const caInfo = reactive({ path: '', fingerprint: '', trusted: null, os: '', cerUrl: '/api/capture/ca?format=cer', pemUrl: '/api/capture/ca?format=pem' })
const trusting = ref(false)
const loading = ref(false)

const protoOpts = ['全部', 'HTTP', 'HTTPS']
const typeOpts = [
  { v: 'all', label: '全部' },
  { v: 'http11', label: 'HTTP/1.1' },
  { v: 'http2', label: 'HTTP/2' },
  { v: 'json', label: 'JSON' },
  { v: 'xml', label: 'XML' },
  { v: 'text', label: '文本' },
  { v: 'html', label: 'HTML' },
  { v: 'js', label: 'JS' },
  { v: 'image', label: '图片' },
  { v: 'media', label: '媒体' },
  { v: 'binary', label: '二进制' }
]
const statusOpts = ['全部', '1xx', '2xx', '3xx', '4xx', '5xx']

const MIME_LABEL = { json: 'JSON', xml: 'XML', text: '文本', html: 'HTML', js: 'JS', image: '图片', media: '媒体', binary: '二进制' }
function mimeLabel(m) {
  return MIME_LABEL[m] || '二进制'
}

const filtered = computed(() => {
  const kw = q.value.trim().toLowerCase()
  return records.value.filter((r) => {
    if (proto.value !== '全部' && (r.scheme || '').toUpperCase() !== proto.value) return false
    if (typeFilter.value === 'http11') {
      if (!String(r.protocol || '').startsWith('HTTP/1.')) return false
    } else if (typeFilter.value === 'http2') {
      if (!String(r.protocol || '').startsWith('HTTP/2')) return false
    } else if (typeFilter.value !== 'all') {
      if ((r.mime || 'binary') !== typeFilter.value) return false
    }
    if (statusFilter.value !== '全部') {
      const d = Math.floor(Number(r.status || 0) / 100)
      const want = Number(statusFilter.value.charAt(0))
      if (d !== want) return false
    }
    if (hostFilter.value !== '全部' && (r.host || '') !== hostFilter.value) return false
    if (methodFilter.value !== '全部' && String(r.method || '').toUpperCase() !== methodFilter.value) return false
    if (kw) {
      const hay = [r.url, r.host, r.method, String(r.status || ''), r.contentType, r.path].join(' ').toLowerCase()
      if (!hay.includes(kw)) return false
    }
    return true
  })
})
const hasCapFilters = computed(() => !!(q.value.trim() || proto.value !== '全部' || typeFilter.value !== 'all' || statusFilter.value !== '全部' || hostFilter.value !== '全部' || methodFilter.value !== '全部'))
function clearCapFilters() {
  q.value = ''
  proto.value = '全部'
  typeFilter.value = 'all'
  statusFilter.value = '全部'
  hostFilter.value = '全部'
  methodFilter.value = '全部'
}
const hostFilterOpts = computed(() => {
  const set = new Set()
  for (const r of records.value) if (r.host) set.add(r.host)
  return [{ label: '全部域名', value: '全部' }, ...[...set].sort().map((h) => ({ label: h, value: h }))]
})
const methodFilterOpts = ['全部', 'GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD', 'OPTIONS', 'CONNECT'].map((m) => ({ label: m === '全部' ? '全部方法' : m, value: m }))

function parseQueryPairs(qs) {
  const out = []
  for (const part of String(qs || '').split('&')) {
    if (!part) continue
    const i = part.indexOf('=')
    let k = i < 0 ? part : part.slice(0, i)
    let v = i < 0 ? '' : part.slice(i + 1)
    try { k = decodeURIComponent(k.replace(/\+/g, ' ')) } catch (e) { /* ignore */ }
    try { v = decodeURIComponent(v.replace(/\+/g, ' ')) } catch (e) { /* ignore */ }
    out.push({ key: k, value: v, enabled: true })
  }
  return out
}
function splitUrlQuery(raw) {
  const s = String(raw || '')
  const i = s.indexOf('?')
  if (i < 0) return { url: s, params: [] }
  return { url: s.slice(0, i), params: parseQueryPairs(s.slice(i + 1).split('#')[0]) }
}

async function exportHar() {
  if (!records.value.length) {
    toast('当前没有可导出的抓包记录', 'info')
    return
  }
  try {
    const data = await api.get('/api/capture/export/har')
    const name = `opstool-capture-${fileStamp()}.har`
    downloadText(name, JSON.stringify(data, null, 2), 'application/json;charset=utf-8')
    toast(`已导出 ${records.value.length} 条记录：${name}`, 'success', 3500)
  } catch (e) {
    toast(e.message || '导出 HAR 失败', 'error', 4000)
  }
}

function replayDetail() {
  const d = detail.value
  if (!d) return
  const sp = splitUrlQuery(d.url || '')
  const headers = (d.requestHeaders || [])
    .filter((h) => h && h.name && !/^:(authority|method|path|scheme)$/i.test(h.name) && !/^(content-length|host|connection|accept-encoding)$/i.test(h.name))
    .map((h) => ({ key: h.name, value: h.value || '', enabled: true }))
  const ct = String(d.contentType || (headers.find((h) => /^content-type$/i.test(h.key)) || {}).value || '').toLowerCase()
  let bodyType = 'none'
  let body = ''
  let rawContentType = 'text/plain'
  let formFields = []
  const rb = String(d.requestBody || '')
  if (rb) {
    if (ct.includes('x-www-form-urlencoded')) {
      bodyType = 'form-urlencoded'
      formFields = parseQueryPairs(rb)
    } else if (ct.includes('json') || /^[\[{]/.test(rb.trim())) {
      bodyType = 'json'
      body = rb
    } else {
      bodyType = 'raw'
      body = rb
      rawContentType = ct.split(';')[0].trim() || 'text/plain'
    }
  }
  replayPayload.value = {
    name: `${d.method || 'GET'} ${sp.url}`,
    method: d.method || 'GET',
    url: sp.url,
    params: sp.params,
    headers,
    bodyType,
    body,
    rawContentType,
    formFields,
    auth: { type: 'none', token: '', username: '', password: '', apiKeyName: '', apiKeyValue: '', apiKeyIn: 'header' }
  }
  activeTab.value = 'api'
  store.testTab = 'api'
  toast('已回放到 API 请求，可修改后发送', 'success')
}

function escHtml(s) {
  return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}
function escReg(s) {
  return String(s).replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}
const respHighlighted = computed(() => {
  const kw = detailSearch.value.trim()
  if (!kw || prettyResponse.value.kind !== 'text') return ''
  const safeKw = escHtml(kw)
  try {
    return escHtml(prettyResponse.value.text).replace(new RegExp(escReg(safeKw), 'gi'), (m) => '<mark class="cap-hl">' + m + '</mark>')
  } catch (e) {
    return escHtml(prettyResponse.value.text)
  }
})

function statusClass(code) {
  const n = Number(code || 0)
  if (!n) return 'bad'
  if (n >= 500) return 'bad'
  if (n >= 400) return 'warn'
  if (n >= 300) return 'info'
  return 'ok'
}
function timeOnly(ms) {
  if (!ms) return ''
  const d = new Date(Number(ms))
  const p = (x) => String(x).padStart(2, '0')
  return p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds())
}
const prettyRequest = computed(() => bodyDisplay(detail.value && detail.value.requestBody, detail.value && detail.value.requestBodyEncoding, detail.value && detail.value.contentType, detail.value && detail.value.requestBodyTruncated))
const prettyResponse = computed(() => bodyDisplay(detail.value && detail.value.responseBody, detail.value && detail.value.responseBodyEncoding, detail.value && detail.value.contentType, detail.value && detail.value.responseBodyTruncated, detail.value && detail.value.responseNote))
function bodyDisplay(body, encoding, contentType, truncated, note) {
  if (!body) return { kind: 'empty', text: '（无内容）' }
  if (encoding === 'base64') {
    const preview = body.length > 1200 ? body.slice(0, 1200) + '…' : body
    return { kind: 'binary', text: '二进制内容（Base64，共 ' + body.length + ' 字符）\n\n' + preview + (truncated ? '\n\n（内容过大，已截断）' : '') }
  }
  let text = body
  const ct = String(contentType || '').toLowerCase()
  if (ct.includes('json')) {
    try {
      text = JSON.stringify(JSON.parse(body), null, 2)
    } catch (e) { /* keep raw */ }
  }
  const tips = []
  if (note) tips.push(note)
  if (truncated) tips.push('内容过大，仅保留前 512KB')
  return { kind: 'text', text, note: tips.join(' · ') }
}

async function loadStatus(silent = false) {
  try {
    const s = await api.get('/api/capture/status')
    Object.assign(status, s)
    if (!status.running && !portInput.value) portInput.value = s.port || 9000
  } catch (e) {
    if (!silent) toast(e.message, 'error', 4000)
  }
}
async function loadRequests(silent = true) {
  try {
    const res = await api.get('/api/capture/requests')
    const incoming = res.items || []
    const prevFirst = records.value.length ? records.value[0].id : ''
    records.value = incoming
    total.value = res.total || 0
    if (!silent && incoming.length && incoming[0].id !== prevFirst) toast('已刷新请求列表', 'success')
  } catch (e) {
    if (!silent) toast(e.message, 'error', 4000)
  }
}
async function startCapture() {
  if (loading.value) return
  const p = Number(portInput.value)
  if (!p || p < 1 || p > 65535) {
    toast('请输入 1-65535 之间的端口', 'error')
    return
  }
  loading.value = true
  try {
    const s = await api.post('/api/capture/start', { port: p })
    Object.assign(status, s)
    toast('抓包已开始 · 代理地址 ' + s.address, 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    loading.value = false
  }
}
async function stopCapture() {
  if (loading.value) return
  loading.value = true
  try {
    const s = await api.post('/api/capture/stop')
    Object.assign(status, s)
    toast('抓包已停止', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    loading.value = false
  }
}
async function toggleSystemProxy() {
  if (!status.running) {
    toast('请先开始抓包，再开启系统代理', 'info')
    return
  }
  const enable = !status.systemProxyEnabled
  const ok = await askConfirm(
    enable
      ? `将把本机系统 HTTP/HTTPS 代理设置为 127.0.0.1:${status.port}（仅当前用户，浏览器即时生效）。\n\n开启后浏览器等走系统代理的应用流量会被记录，停止抓包时会自动关闭。确定继续吗？`
      : '确定关闭系统代理吗？',
    '系统代理'
  )
  if (!ok) return
  try {
    const res = await api.post('/api/capture/system-proxy', { enable })
    status.systemProxyEnabled = !!res.enabled
    toast(res.message || (enable ? '已开启系统代理' : '已关闭系统代理'), res.ok ? 'success' : 'error', res.ok ? 3200 : 6000)
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}
async function openCaModal() {
  try {
    const info = await api.get('/api/capture/ca/info')
    Object.assign(caInfo, info)
  } catch (e) { /* keep defaults */ }
  caModal.value = true
}
async function trustCaNow() {
  if (trusting.value) return
  trusting.value = true
  try {
    const res = await api.post('/api/capture/ca/trust', {})
    caInfo.trusted = res.trusted
    status.caTrusted = res.trusted
    toast(res.message || (res.ok ? '证书已信任' : '证书安装失败'), res.ok ? 'success' : 'error', res.ok ? 5000 : 7000)
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    trusting.value = false
  }
}
async function selectRow(r) {
  selected.value = r
  detailTab.value = 'req'
  detailSearch.value = ''
  detail.value = null
  detailLoading.value = true
  try {
    detail.value = await api.get('/api/capture/requests/' + r.id)
  } catch (e) {
    toast(e.message, 'error', 4000)
  } finally {
    detailLoading.value = false
  }
}
async function clearRequests() {
  if (!records.value.length) return
  if (!(await askConfirm('确定清空已抓到的请求记录吗？', '清空请求记录'))) return
  try {
    await api.del('/api/capture/requests')
    records.value = []
    total.value = 0
    selected.value = null
    detail.value = null
    toast('请求记录已清空', 'success')
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}
function copyCurl() {
  const d = detail.value
  if (!d) return
  const parts = ['curl']
  if (d.method && d.method !== 'GET') parts.push('-X ' + d.method)
  parts.push("'" + String(d.url || '').replace(/'/g, "'\\''") + "'")
  for (const h of d.requestHeaders || []) {
    const n = (h.name || '').toLowerCase()
    if (['content-length', 'connection', 'host', 'accept-encoding'].includes(n)) continue
    parts.push("-H '" + String(h.name).replace(/'/g, "'\\''") + ': ' + String(h.value).replace(/'/g, "'\\''") + "'")
  }
  if (d.requestBody && d.requestBodyEncoding === 'utf8') {
    parts.push("--data-raw '" + String(d.requestBody).replace(/'/g, "'\\''") + "'")
  }
  copyText(parts.join(' \\\n  '), 'cURL 命令')
}
function copyAddress() {
  copyText(status.address || '', '代理地址')
}

let timer = null
onMounted(async () => {
  await loadStatus()
  await loadRequests()
  timer = setInterval(() => {
    if (store.page !== 'test' || activeTab.value !== 'capture') return
    loadStatus(true)
    loadRequests(true)
  }, 900)
})
onBeforeUnmount(() => {
  if (timer) clearInterval(timer)
  timer = null
})
</script>

<template>
  <div class="page active test-page">
    <div class="test-head">
      <div class="test-tabs">
        <button class="test-tab" :class="{ active: activeTab === 'capture' }" @click="switchTab('capture')">◉ 抓包调试</button>
        <button class="test-tab" :class="{ active: activeTab === 'api' }" @click="switchTab('api')">⇄ API 请求</button>
        <button class="test-tab" :class="{ active: activeTab === 'test' }" @click="switchTab('test')">☰ 接口测试</button>
      </div>
      <div v-if="activeTab === 'capture'" class="test-head-actions">
        <button class="btn btn-sm" title="查看 / 下载 OpsTool 抓包 CA 证书" @click="openCaModal">SSL 证书</button>
        <button class="btn btn-sm" :class="{ 'btn-active': status.systemProxyEnabled }" :title="status.systemProxyEnabled ? '点击关闭系统代理' : '将系统代理指向本机抓包端口'" @click="toggleSystemProxy">系统代理{{ status.systemProxyEnabled ? '（已开）' : '' }}</button>
        <button v-if="!status.running" class="btn btn-primary btn-sm" :disabled="loading" @click="startCapture">▶ 开始抓包</button>
        <button v-else class="btn btn-danger btn-sm" :disabled="loading" @click="stopCapture">■ 停止抓包</button>
      </div>
    </div>

    <template v-if="activeTab === 'capture'">
    <div v-if="status.running && !status.systemProxyEnabled" class="cap-setup-banner">
      <span class="csb-tag warn">系统代理未开启</span>
      <span class="csb-text">浏览器流量不会经过抓包代理，所以抓不到浏览器的包。点击右侧按钮开启系统代理，或手动把浏览器代理设为 <code>127.0.0.1:{{ status.port }}</code>。</span>
      <button class="btn btn-primary btn-sm" @click="toggleSystemProxy">开启系统代理</button>
    </div>
    <div v-if="status.running && status.caTrusted === false" class="cap-setup-banner">
      <span class="csb-tag warn">HTTPS 证书未信任</span>
      <span class="csb-text">HTTPS 网站会解密失败（只能抓到 HTTP）。请在「SSL 证书」中安装并信任 OpsTool 根证书，然后重启浏览器。</span>
      <button class="btn btn-sm" @click="openCaModal">安装证书</button>
    </div>

    <div class="test-body">
      <aside class="cap-list-panel">
        <div class="cap-status-card" :class="{ on: status.running }">
          <div class="csc-left">
            <span class="csc-dot" :class="{ on: status.running }"></span>
            <div class="csc-info">
              <div class="csc-state">{{ status.running ? '抓包中' : '未开启' }}</div>
              <div v-if="status.running" class="csc-addr">
                <span class="mono" title="局域网代理地址（手机 / 其他设备使用）">{{ status.address }}</span>
                <button class="btn btn-ghost btn-sm icon-only" title="复制局域网代理地址" @click="copyAddress">⎘</button>
              </div>
              <div v-if="status.running" class="csc-addr-sub">本机浏览器代理：<span class="mono">{{ status.localAddress || ('127.0.0.1:' + status.port) }}</span></div>
              <div v-else class="csc-addr">
                <span class="csc-port-label">端口</span>
                <input v-model.number="portInput" class="input csc-port" type="number" min="1" max="65535" />
                <span class="hint">本机 IP 监听</span>
              </div>
            </div>
          </div>
          <div class="csc-right">
            <span class="badge badge-gray">已捕获 {{ total }}</span>
            <button class="btn btn-sm" :disabled="!records.length" title="把当前抓包记录导出为 HAR 文件" @click="exportHar">导出 HAR</button>
            <button class="btn btn-ghost btn-sm" :disabled="!records.length" title="清空请求记录" @click="clearRequests">清空</button>
          </div>
        </div>

        <div class="cap-filter">
          <div class="cap-filter-title">
            <span>请求列表 <span class="count">{{ filtered.length }}</span></span>
            <input v-model="q" class="input cap-search" placeholder="搜索网址、主机、方法…" />
            <button v-if="hasCapFilters" class="btn btn-ghost btn-sm cap-clear-btn" title="清空搜索与全部筛选条件" @click="clearCapFilters">清空筛选</button>
          </div>
          <div class="cap-chips">
            <button v-for="p in protoOpts" :key="p" class="cap-chip" :class="{ on: proto === p }" @click="proto = p">{{ p }}</button>
            <span class="cap-chip-sep"></span>
            <button v-for="t in typeOpts" :key="t.v" class="cap-chip" :class="{ on: typeFilter === t.v }" @click="typeFilter = t.v">{{ t.label }}</button>
            <span class="cap-chip-sep"></span>
            <button v-for="s in statusOpts" :key="s" class="cap-chip" :class="{ on: statusFilter === s }" @click="statusFilter = s">{{ s }}</button>
            <span class="cap-chip-sep"></span>
            <div class="cap-chip-select"><DropSelect size="sm" :model-value="hostFilter" :options="hostFilterOpts" @update:model-value="(v) => (hostFilter = v)" /></div>
            <div class="cap-chip-select"><DropSelect size="sm" :model-value="methodFilter" :options="methodFilterOpts" @update:model-value="(v) => (methodFilter = v)" /></div>
          </div>
        </div>

        <div class="cap-rows">
          <div v-if="!filtered.length" class="cap-empty">
            <div class="cap-empty-ico">◉</div>
            <div class="cap-empty-title">{{ records.length ? '没有匹配的请求' : (status.running ? '等待请求…' : '准备抓包') }}</div>
            <div class="cap-empty-desc">{{ records.length ? '调整筛选条件或搜索关键字' : '点击右上角「开始抓包」，在这里查看请求与响应' }}</div>
            <div v-if="status.running" class="cap-empty-tip mono">本机浏览器代理 127.0.0.1:{{ status.port }} · 手机/其他设备 {{ status.address }}<br />HTTPS 需先信任 SSL 证书；浏览器抓不到请先开启系统代理</div>
          </div>
          <div
            v-for="r in filtered"
            :key="r.id"
            class="cap-row"
            :class="{ active: selected && selected.id === r.id, fail: !r.status || r.status >= 500 }"
            @click="selectRow(r)"
          >
            <div class="cap-row-top">
              <span class="cap-method" :class="'m-' + String(r.method || 'get').toLowerCase()">{{ r.method }}</span>
              <span class="cap-url" :title="r.url">{{ r.url }}</span>
            </div>
            <div class="cap-row-sub">
              <span class="cap-status" :class="statusClass(r.status)">{{ r.status || 'ERR' }}</span>
              <span class="cap-type">{{ r.error ? '失败' : mimeLabel(r.mime) }}</span>
              <span class="cap-host">{{ r.host }}</span>
              <span class="cap-meta">{{ r.durationMs }} ms · {{ fmtSize(r.responseSize || 0) }}</span>
              <span class="cap-time">{{ timeOnly(r.at) }}</span>
            </div>
          </div>
        </div>
      </aside>

      <section class="cap-detail-panel">
        <template v-if="detail">
          <div class="capd-head">
            <div class="capd-title">
              <span class="cap-method" :class="'m-' + String(detail.method || 'get').toLowerCase()">{{ detail.method }}</span>
              <span class="capd-url mono" :title="detail.url">{{ detail.url }}</span>
            </div>
            <div class="capd-actions">
              <button class="btn btn-sm" title="把这条请求回填到「API 请求」面板重新发送" @click="replayDetail">重放到 API 请求</button>
              <button class="btn btn-sm" title="复制为 cURL 命令" @click="copyCurl">复制 cURL</button>
              <button class="btn btn-sm" @click="copyText(detail.url || '', 'URL')">复制 URL</button>
            </div>
          </div>
          <div class="capd-meta">
            <div class="capd-meta-item"><span class="cm-k">状态码</span><span class="cm-v" :class="'cs-' + statusClass(detail.status)">{{ detail.status || '失败' }} {{ detail.statusText || '' }}</span></div>
            <div class="capd-meta-item"><span class="cm-k">协议</span><span class="cm-v mono">{{ detail.protocol }} · {{ (detail.scheme || '').toUpperCase() }}</span></div>
            <div class="capd-meta-item"><span class="cm-k">主机</span><span class="cm-v mono">{{ detail.host }}:{{ detail.port }}</span></div>
            <div class="capd-meta-item"><span class="cm-k">耗时</span><span class="cm-v mono">{{ detail.durationMs }} ms</span></div>
            <div class="capd-meta-item"><span class="cm-k">请求 / 响应大小</span><span class="cm-v mono">{{ fmtSize(detail.requestSize || 0) }} / {{ fmtSize(detail.responseSize || 0) }}</span></div>
            <div class="capd-meta-item"><span class="cm-k">内容类型</span><span class="cm-v mono" :title="detail.contentType">{{ detail.contentType || '-' }}</span></div>
          </div>
          <div v-if="detail.error" class="capd-error">{{ detail.error }}</div>
          <div class="sub-tabs capd-tabs">
            <button class="sub-tab" :class="{ active: detailTab === 'req' }" @click="detailTab = 'req'">请求</button>
            <button class="sub-tab" :class="{ active: detailTab === 'resp' }" @click="detailTab = 'resp'">响应</button>
            <span class="flex1"></span>
            <input v-if="detailTab === 'resp'" v-model="detailSearch" class="input capd-search" placeholder="搜索响应内容" />
            <span class="hint" style="font-size: 11px">{{ timeOnly(detail.at) }} · 客户端 {{ detail.clientIp || '-' }}</span>
          </div>
          <div class="capd-scroll">
            <template v-if="detailTab === 'req'">
              <h4>请求头（{{ (detail.requestHeaders || []).length }}）</h4>
              <div class="kv-list">
                <div v-for="(h, i) in detail.requestHeaders" :key="'rh' + i" class="kv-row">
                  <span class="kv-k" style="color: #1d4ed8">{{ h.name }}</span><span class="kv-v">{{ h.value }}</span>
                </div>
                <div v-if="!(detail.requestHeaders || []).length" class="lp-empty">没有请求头</div>
              </div>
              <h4>请求体 <template v-if="prettyRequest.note"><span class="hint" style="font-weight: 400">{{ prettyRequest.note }}</span></template></h4>
              <pre class="tool-pre mono capd-body" :class="{ empty: prettyRequest.kind !== 'text' }">{{ prettyRequest.text }}</pre>
            </template>
            <template v-else>
              <h4>响应头（{{ (detail.responseHeaders || []).length }}）</h4>
              <div class="kv-list">
                <div v-for="(h, i) in detail.responseHeaders" :key="'sh' + i" class="kv-row">
                  <span class="kv-k" style="color: #1d4ed8">{{ h.name }}</span><span class="kv-v">{{ h.value }}</span>
                </div>
                <div v-if="!(detail.responseHeaders || []).length" class="lp-empty">没有响应头</div>
              </div>
              <h4>响应体 <template v-if="prettyResponse.note"><span class="hint" style="font-weight: 400">{{ prettyResponse.note }}</span></template></h4>
              <pre v-if="detailSearch.trim() && prettyResponse.kind === 'text'" class="tool-pre mono capd-body" v-html="respHighlighted"></pre>
              <pre v-else class="tool-pre mono capd-body" :class="{ empty: prettyResponse.kind !== 'text' }">{{ prettyResponse.text }}</pre>
            </template>
          </div>
        </template>
        <div v-else class="cap-detail-empty">
          <div class="cde-ico">▤</div>
          <div class="cde-title">{{ detailLoading ? '正在加载详情…' : '选择左侧请求查看详情' }}</div>
          <div class="cde-desc">抓包代理地址：{{ status.running ? status.address : '未开启' }} · 支持 HTTP / HTTPS（HTTPS 需信任 SSL 证书）</div>
          <div class="cde-hint">当前请求后续可加入压测，或生成测试用例</div>
        </div>
      </section>
    </div>

    <!-- SSL 证书 -->
    <div v-if="caModal" class="modal-mask" @click.self="caModal = false">
      <div class="modal" style="width: 600px">
        <div class="modal-head">
          <h3>SSL 证书</h3>
          <button class="btn btn-ghost btn-sm" @click="caModal = false">✕</button>
        </div>
        <div class="modal-body" style="gap: 12px">
          <div class="hint" style="line-height: 1.7">
            解密 HTTPS 流量需要客户端信任 OpsTool 抓包根证书（仅在第一次使用时安装一次）。证书只保存在本机，不会上传到任何服务器。
          </div>
          <div class="ca-trust" :class="caInfo.trusted === true ? 'ok' : (caInfo.trusted === false ? 'bad' : '')">
            <div class="cat-main">
              <div class="cat-title">证书信任状态：{{ caInfo.trusted === true ? '已信任 ✓' : (caInfo.trusted === false ? '未信任（HTTPS 无法解密）' : '未知（请手动确认）') }}</div>
              <div class="cat-desc">{{ caInfo.trusted === true ? '本机浏览器访问 HTTPS 时应可正常解密；如仍报错请重启浏览器。' : '只抓 HTTP 不需要证书；抓 HTTPS 需要先安装并信任根证书。' }}</div>
            </div>
            <button v-if="caInfo.os === 'win' && caInfo.trusted !== true" class="btn btn-primary btn-sm" :disabled="trusting" @click="trustCaNow">{{ trusting ? '安装中…' : '一键信任证书（当前用户）' }}</button>
          </div>
          <div class="ca-actions">
            <a class="btn btn-primary btn-sm" :href="caInfo.cerUrl" download="OpsTool-Capture-CA.cer">下载证书（Windows .cer）</a>
            <a class="btn btn-sm" :href="caInfo.pemUrl" download="OpsTool-Capture-CA.pem">下载证书（macOS .pem）</a>
          </div>
          <div class="kv-list">
            <div class="kv-row"><span class="kv-k">证书保存路径</span><span class="kv-v">{{ caInfo.path || '（尚未生成，开始抓包时自动生成）' }}</span></div>
            <div class="kv-row"><span class="kv-k">SHA-256 指纹</span><span class="kv-v" style="font-size: 11px">{{ caInfo.fingerprint || '-' }}</span></div>
          </div>
          <div class="ca-steps">
            <div class="ca-step"><b>Windows</b>：双击下载的 <code>.cer</code> → 安装证书 → 选择「当前用户」→ 将证书放入「受信任的根证书颁发机构」→ 完成。部分浏览器需重启。</div>
            <div class="ca-step"><b>macOS</b>：双击 <code>.pem</code> 加入「钥匙串访问」→ 找到 OpsTool Capture Root CA → 显示简介 → 信任 → 设为「始终信任」。</div>
            <div class="ca-step"><b>本机浏览器</b>：点击右上角「系统代理」即可（自动设置为 <code>127.0.0.1:{{ status.port }}</code>）；也可在浏览器/系统代理中手动填写该地址。修改代理后建议重启浏览器。</div>
            <div class="ca-step"><b>手机 / 其他设备</b>：将 Wi-Fi 代理设为 <code>{{ status.address || '本机IP:端口' }}</code>（先开始抓包），手机浏览器访问 <code>http://{{ (status.address || '').split(':')[0] || '本机IP' }}:{{ status.port }}/__opstool/ca.cer</code> 下载证书，或把 <code>ca.cer</code> 传到手机安装。</div>
            <div class="ca-step"><b>iOS</b>：设置 → 通用 → VPN 与设备管理 → 安装描述文件/证书 → 设置 → 通用 → 关于本机 → 证书信任设置 → 开启对 OpsTool Capture Root CA 的完全信任。</div>
            <div class="ca-step"><b>Android</b>：设置 → 安全 → 加密与凭据 → 安装证书 → CA 证书 → 选择下载的 <code>.cer</code> 安装（Android 7+ 部分应用不信任用户 CA，仅系统应用/浏览器可抓）。</div>
          </div>
        </div>
        <div class="modal-foot">
          <button class="btn btn-primary" @click="caModal = false">知道了</button>
        </div>
      </div>
    </div>
    </template>
    <ApiRequestPanel v-else-if="activeTab === 'api'" :replay="replayPayload" @replayed="replayPayload = null" />
    <TestRunner v-else />
  </div>
</template>
