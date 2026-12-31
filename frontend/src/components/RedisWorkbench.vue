<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount, watch, nextTick } from 'vue'
import { api } from '../api.js'
import { openModal, openCtx } from '../store.js'
import { toast, fmtTtl, askConfirm, askText, copyText } from '../ui.js'
import Icon from './Icon.vue'
import PanelResizer from './PanelResizer.vue'
import DropSelect from './DropSelect.vue'
import RedisToolsPanel from './RedisToolsPanel.vue'
import { usePanelWidth } from '../resize.js'

const props = defineProps({ conn: Object })
const emit = defineEmits(['disconnect'])

const TYPE_CLASS = { string: 'emerald', hash: 'purple', list: 'cyan', set: 'amber', zset: 'red', stream: 'gray' }

const connId = computed(() => props.conn.id)
const keysW = usePanelWidth('redis-keys', 280, 200, 640)
const dbIndex = ref(Number(props.conn.database || 0) || 0)
const dbMenuOpen = ref(false)

const info = ref(null)
const infoLoading = ref(false)
const infoError = ref('')

const pattern = ref('*')
const cursor = ref('0')
const keys = ref([])
const finished = ref(false)
const loadingKeys = ref(false)
const loadingAll = ref(false)
const selKey = ref('')
const expandedFolders = ref(new Set())
const activeRTab = ref('info')
const selectedKey = ref('')
const detail = ref(null)
const loadingDetail = ref(false)
const editValue = ref('')
const saving = ref(false)
const nowMs = ref(Date.now())
const detailLoadedAt = ref(0)
const newKey = ref(null)
const toolsPanel = ref(null)
const typeFilter = ref('')
const ttlOnly = ref(false)
const favOnly = ref(false)
const favKeys = ref(readFavKeys())
const viewMode = ref('utf8')
const decompressPreview = ref('')
const memoryInfo = ref(null)
const collectionState = reactive({ cursor: '0', finished: true, search: '', loading: false, size: 0 })
const TYPE_FILTER_OPTIONS = [
  { label: '全部类型', value: '' }, { label: 'String', value: 'string' }, { label: 'Hash', value: 'hash' },
  { label: 'List', value: 'list' }, { label: 'Set', value: 'set' }, { label: 'ZSet', value: 'zset' },
  { label: 'Stream', value: 'stream' }, { label: 'JSON', value: 'json' }
]
const VIEW_MODE_OPTIONS = [
  { label: 'UTF-8 文本', value: 'utf8' }, { label: 'Hex 十六进制', value: 'hex' },
  { label: 'Base64', value: 'base64' }, { label: 'JSON 美化', value: 'json' }
]
const FAV_KEY = 'ops_redis_fav_' + props.conn.id
const OPLOG_KEY = 'ops_redis_oplog_' + props.conn.id
function readFavKeys() {
  try {
    const arr = JSON.parse(localStorage.getItem(FAV_KEY) || '[]')
    return Array.isArray(arr) ? arr.filter((x) => typeof x === 'string') : []
  } catch (e) { return [] }
}
function saveFavKeys() { try { localStorage.setItem(FAV_KEY, JSON.stringify(favKeys.value)) } catch (e) { /* ignore */ } }
function toggleFavKey(key) {
  const i = favKeys.value.indexOf(key)
  if (i >= 0) favKeys.value.splice(i, 1)
  else favKeys.value.push(key)
  saveFavKeys()
  toast(i >= 0 ? '已取消收藏' : '已收藏 Key', 'success', 1500)
}
function logRedisOp(action, detail) {
  try {
    const arr = JSON.parse(localStorage.getItem(OPLOG_KEY) || '[]')
    const list = Array.isArray(arr) ? arr : []
    list.unshift({ at: Date.now(), action, detail: String(detail || '') })
    localStorage.setItem(OPLOG_KEY, JSON.stringify(list.slice(0, 300)))
  } catch (e) { /* ignore */ }
}
function openTools(tab = 'pubsub') {
  toolsPanel.value = { tab }
}
function bytesToHex(str) {
  try {
    const bytes = new TextEncoder().encode(String(str == null ? '' : str))
    return Array.from(bytes).map((b) => b.toString(16).padStart(2, '0')).join(' ')
  } catch (e) { return String(str == null ? '' : str) }
}
function bytesToBase64(str) {
  try {
    const bytes = new TextEncoder().encode(String(str == null ? '' : str))
    let bin = ''
    for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000))
    return btoa(bin)
  } catch (e) { return String(str == null ? '' : str) }
}
function fmtVal(v) {
  if (v === null || v === undefined) return ''
  const s = String(v)
  if (viewMode.value === 'hex') return bytesToHex(s)
  if (viewMode.value === 'base64') return bytesToBase64(s)
  if (viewMode.value === 'json') {
    try { return JSON.stringify(JSON.parse(s), null, 2) } catch (e) { return s }
  }
  return s
}
async function decompressValue(kind) {
  const raw = String(editValue.value || '').trim()
  if (!raw) { decompressPreview.value = '当前值为空'; return }
  try {
    const bin = atob(raw)
    const bytes = Uint8Array.from(bin, (c) => c.charCodeAt(0))
    const ds = new DecompressionStream(kind === 'gzip' ? 'gzip' : 'deflate')
    const buf = await new Response(new Blob([bytes]).stream().pipeThrough(ds)).arrayBuffer()
    decompressPreview.value = new TextDecoder('utf-8').decode(buf)
    toast('解压成功', 'success', 1500)
  } catch (e) {
    decompressPreview.value = '解压失败（请确认值为 Base64 编码的 ' + (kind === 'gzip' ? 'gzip' : 'zlib/deflate') + ' 数据）'
  }
}
const isCollectionType = (t) => ['hash', 'list', 'set', 'zset', 'stream'].includes(t)
const cliInput = ref('')
const cliLog = ref([])
const REDIS_UI_KEY = 'ops_redis_ui_' + props.conn.id
const REDIS_HIST_KEY = 'ops_redis_cli_hist_' + props.conn.id
function readRedisUi() {
  try {
    const raw = JSON.parse(localStorage.getItem(REDIS_UI_KEY) || 'null')
    return raw && typeof raw === 'object' ? raw : null
  } catch (e) { return null }
}
function readRedisHist() {
  try {
    const arr = JSON.parse(localStorage.getItem(REDIS_HIST_KEY) || '[]')
    return Array.isArray(arr) ? arr.filter((x) => typeof x === 'string').slice(-200) : []
  } catch (e) { return [] }
}
const cliHist = ref(readRedisHist())
const cliHistIdx = ref(-1)
let redisUiSaveTimer = null
function saveRedisUi() {
  try {
    localStorage.setItem(REDIS_UI_KEY, JSON.stringify({
      dbIndex: dbIndex.value,
      pattern: pattern.value,
      selectedKey: selectedKey.value,
      activeRTab: activeRTab.value
    }))
  } catch (e) { /* ignore */ }
}
function saveRedisHist() {
  try { localStorage.setItem(REDIS_HIST_KEY, JSON.stringify(cliHist.value.slice(-200))) } catch (e) { /* ignore */ }
}
watch(cliHist, saveRedisHist, { deep: true })
watch(() => [dbIndex.value, pattern.value, selectedKey.value, activeRTab.value], () => {
  if (redisUiSaveTimer) clearTimeout(redisUiSaveTimer)
  redisUiSaveTimer = setTimeout(saveRedisUi, 300)
})
const cliRunning = ref(false)
const cliOutRef = ref(null)
const cliInputRef = ref(null)
let cliSeq = 0
const rows = ref([])
const rowSel = ref({})
const origRows = ref([])
const origRowsJson = ref('[]')

const NEW_KEY_TYPES = [
  { value: 'string', label: '字符串', short: 'STR' },
  { value: 'hash', label: 'Hash', short: 'HSH' },
  { value: 'list', label: 'List', short: 'LST' },
  { value: 'set', label: 'Set', short: 'SET' },
  { value: 'zset', label: 'ZSet', short: 'ZST' },
  { value: 'stream', label: 'Stream', short: 'STM' },
  { value: 'json', label: 'JSON', short: 'JSN' }
]

const hasRowSel = computed(() => Object.values(rowSel.value).some(Boolean))
const rowsDirty = computed(() => {
  const t = detail.value && detail.value.type
  if (!['hash', 'list', 'set', 'zset'].includes(t)) return false
  return JSON.stringify(rows.value) !== origRowsJson.value
})
let ttlTimer = null
let expireReloading = false
let scanSeq = 0

// live TTL: counts down every second from the moment the key detail was fetched
const liveTtl = computed(() => {
  const d = detail.value
  if (!d || !d.exists || d.ttl === null || d.ttl === undefined) return null
  if (d.ttl < 0) return d.ttl
  const elapsed = Math.max(0, Math.floor((nowMs.value - detailLoadedAt.value) / 1000))
  return Math.max(0, d.ttl - elapsed)
})
const ttlText = computed(() => {
  const v = liveTtl.value
  if (v === null || v === undefined) return '-'
  if (v === 0) return '已过期'
  return fmtTtl(v)
})

const isCluster = computed(() => !!(info.value && (info.value.cluster_mode || info.value.redis_mode === 'cluster')))

const dbs = computed(() => {
  const ks = (info.value && info.value.keyspace) || []
  if (!ks.length) return Array.from({ length: 16 }, (_, i) => ({ index: i, name: 'db' + i, keys: 0, expires: 0, avg_ttl: 0 }))
  // Redis Cluster only supports db0; keyspace counts are aggregated across all masters
  if (isCluster.value) return ks.slice(0, 1)
  return ks
})
const currentDbInfo = computed(() => dbs.value.find((d) => d.index === dbIndex.value))
const totalInDb = computed(() => {
  if (currentDbInfo.value && currentDbInfo.value.keys > 0) return currentDbInfo.value.keys
  if (info.value && typeof info.value.total_keys === 'number') return info.value.total_keys
  return keys.value.length
})
const totalKeysAll = computed(() => dbs.value.reduce((s, d) => s + (d.keys || 0), 0))
const modeLabel = computed(() => {
  const i = info.value
  if (!i) return ''
  return (i.redis_mode || 'standalone') + ' / ' + (i.role || 'master')
})
const hitRate = computed(() => {
  const i = info.value
  if (!i) return '-'
  const h = Number(i.keyspace_hits || 0)
  const m = Number(i.keyspace_misses || 0)
  if (!h && !m) return '-'
  return ((h / (h + m)) * 100).toFixed(1) + '%'
})

function typeLetter(t) {
  return ({ string: 'STR', hash: 'HSH', list: 'LST', set: 'SET', zset: 'ZST', stream: 'STM', json: 'JSN' })[t] || 'KEY'
}

function streamFieldsText(row) {
  return (row.fields || []).map((f) => f.field + '=' + f.value).join(', ')
}

function fmtBytes(v) {
  let n = Number(v || 0)
  if (!n) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB']
  let i = 0
  while (n >= 1024 && i < units.length - 1) {
    n = n / 1024
    i++
  }
  return (i === 0 ? n : n.toFixed(1)) + ' ' + units[i]
}

function fmtUptime(i) {
  if (!i) return '-'
  const sec = Number(i.uptime_in_seconds || 0)
  const days = Number(i.uptime_in_days || 0)
  if (sec) {
    const h = Math.floor((sec % 86400) / 3600)
    const m = Math.floor((sec % 3600) / 60)
    return days + ' 天 ' + h + ' 小时 ' + m + ' 分'
  }
  return days + ' 天'
}

// ---- key tree: group keys by ':' prefix (RDM-style folders with counts) ----
const keyTree = computed(() => {
  const root = { name: '', path: '', depth: 0, children: new Map(), keyItem: null }
  const source = favOnly.value ? (keys.value || []).filter((k) => favKeys.value.includes(k.key)) : (keys.value || [])
  for (const k of source) {
    const parts = String(k.key).split(':')
    let node = root
    for (const p of parts) {
      let c = node.children.get(p)
      if (!c) {
        c = { name: p, path: node.path ? node.path + ':' + p : p, depth: node.depth + 1, children: new Map(), keyItem: null }
        node.children.set(p, c)
      }
      node = c
    }
    node.keyItem = k
  }
  const countKeys = (n) => {
    let c = n.keyItem ? 1 : 0
    for (const ch of n.children.values()) c += countKeys(ch)
    n.count = c
    return c
  }
  for (const ch of root.children.values()) countKeys(ch)
  return root
})

const visibleRows = computed(() => {
  const out = []
  const walk = (node) => {
    const kids = Array.from(node.children.values()).sort((a, b) => a.name.localeCompare(b.name, 'zh-Hans-CN'))
    for (const ch of kids) {
      if (ch.children.size > 0) {
        const open = expandedFolders.value.has(ch.path)
        out.push({ type: 'folder', name: ch.name, path: ch.path, count: ch.count, depth: ch.depth, open })
        if (open) {
          if (ch.keyItem) out.push({ type: 'key', item: ch.keyItem, label: ch.name + ' (键)', full: ch.keyItem.key, depth: ch.depth + 1 })
          walk(ch)
        }
      } else if (ch.keyItem) {
        out.push({ type: 'key', item: ch.keyItem, label: ch.name, full: ch.keyItem.key, depth: ch.depth })
      }
    }
  }
  walk(keyTree.value)
  return out
})

function toggleFolder(path) {
  const s = new Set(expandedFolders.value)
  if (s.has(path)) s.delete(path)
  else s.add(path)
  expandedFolders.value = s
}

function expandAllKeys() {
  const s = new Set()
  const walk = (n) => {
    for (const ch of n.children.values()) {
      if (ch.children.size > 0) {
        s.add(ch.path)
        walk(ch)
      }
    }
  }
  walk(keyTree.value)
  expandedFolders.value = s
}

function collapseAllKeys() {
  expandedFolders.value = new Set()
}

function folderCtx(ev, row) {
  openCtx(ev, [
    { label: row.open ? '折叠' : '展开', icon: row.open ? '▾' : '▸', action: () => toggleFolder(row.path) },
    { label: '复制前缀', icon: '⎘', action: () => copyText(row.path + ':', '前缀') },
    { sep: true },
    { label: '全部展开', icon: '⊞', action: expandAllKeys },
    { label: '全部折叠', icon: '⊟', action: collapseAllKeys }
  ])
}

async function loadInfo() {
  infoLoading.value = true
  infoError.value = ''
  try {
    info.value = await api.get(`/api/redis/info?connId=${encodeURIComponent(connId.value)}&db=${dbIndex.value}`)
  } catch (e) {
    infoError.value = e.message
    toast(e.message, 'error', 5000)
  } finally {
    infoLoading.value = false
  }
}

async function scan(reset = false, limit = 200) {
  if (!reset && (finished.value || loadingKeys.value)) return false
  if (reset) {
    loadingAll.value = false
    cursor.value = '0'
    keys.value = []
    finished.value = false
    selKey.value = ''
    selectedKey.value = ''
    detail.value = null
    activeRTab.value = 'info'
    collectionState.cursor = '0'
    collectionState.finished = true
    collectionState.search = ''
  }
  const mySeq = ++scanSeq
  loadingKeys.value = true
  try {
    let url = `/api/redis/scan?connId=${encodeURIComponent(connId.value)}&db=${dbIndex.value}&pattern=${encodeURIComponent(pattern.value || '*')}&cursor=${encodeURIComponent(cursor.value)}&limit=${limit}`
    if (typeFilter.value) url += '&type=' + encodeURIComponent(typeFilter.value)
    if (ttlOnly.value) url += '&ttlOnly=true'
    const res = await api.get(url)
    if (mySeq !== scanSeq) return false
    const seen = new Set(keys.value.map((k) => k.key))
    for (const item of res.keys || []) {
      if (!seen.has(item.key)) {
        keys.value.push(item)
        seen.add(item.key)
      }
    }
    cursor.value = res.cursor
    finished.value = res.finished
    return true
  } catch (e) {
    if (mySeq === scanSeq) toast(e.message, 'error', 5000)
    return false
  } finally {
    if (mySeq === scanSeq) loadingKeys.value = false
  }
}

// keep scanning until every matching key is loaded (bigger batches, with live progress)
async function loadAllKeys() {
  if (loadingAll.value || loadingKeys.value || finished.value) return
  loadingAll.value = true
  let guard = 0
  try {
    while (loadingAll.value && !finished.value && guard++ < 1000) {
      const ok = await scan(false, 1000)
      if (!ok) break
    }
  } finally {
    loadingAll.value = false
  }
}

async function switchDb(i) {
  dbMenuOpen.value = false
  if (i === dbIndex.value) return
  dbIndex.value = i
  selKey.value = ''
  selectedKey.value = ''
  detail.value = null
  activeRTab.value = 'info'
  expandedFolders.value = new Set()
  keys.value = []
  finished.value = false
  cursor.value = '0'
  toast('已切换到 db' + i, 'info')
  await loadInfo()
  await scan(true)
}

function showInfo() {
  activeRTab.value = 'info'
  if (!info.value) loadInfo()
}

// ---------- command line console ----------
function showCli() {
  activeRTab.value = 'cli'
  nextTick(() => {
    if (cliInputRef.value) cliInputRef.value.focus()
    scrollCliBottom()
  })
}

function focusCli() {
  const sel = window.getSelection && window.getSelection()
  if (sel && String(sel).length > 0) return
  if (cliInputRef.value) cliInputRef.value.focus()
}

function formatCliResult(res) {
  if (!res.ok) return { ok: false, text: res.error || '命令执行失败' }
  const t = res.replyType
  const v = res.result
  if (t === 'nil' || v === null || v === undefined) return { ok: true, text: '(nil)' }
  if (t === 'integer') return { ok: true, text: '(integer) ' + v }
  if (t === 'array') {
    if (Array.isArray(v)) {
      if (!v.length) return { ok: true, text: '(empty array)' }
      const flat = v.every((x) => x === null || typeof x !== 'object')
      if (flat) return { ok: true, text: v.map((x, i) => (i + 1) + ') ' + (x === null ? '(nil)' : String(x))).join('\n') }
      return { ok: true, text: JSON.stringify(v, null, 2) }
    }
    return { ok: true, text: JSON.stringify(v, null, 2) }
  }
  if (typeof v === 'string') return { ok: true, text: v === '' ? '""' : v }
  return { ok: true, text: String(v) }
}

function scrollCliBottom() {
  nextTick(() => {
    const el = cliOutRef.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

const CLI_MUTATING = /^\s*(set|setnx|setex|psetex|getset|getdel|mset|hset|hmset|hdel|hincrby|incr|incrby|decr|decrby|del|unlink|rename|renamenx|expire|pexpire|persist|expireat|lpush|rpush|lpop|rpop|lset|lrem|sadd|srem|spop|zadd|zrem|zincrby|xadd|xdel|flushdb|flushall|expiretime|restore|copy)\b/i

async function runCli() {
  const cmd = cliInput.value.trim()
  if (!cmd || cliRunning.value) return
  if (cliHist.value[cliHist.value.length - 1] !== cmd) cliHist.value.push(cmd)
  cliHistIdx.value = -1
  cliInput.value = ''
  cliRunning.value = true
  cliLog.value.push({ id: ++cliSeq, cmd, ok: true, text: '…', elapsedMs: 0, pending: true })
  const entry = cliLog.value[cliLog.value.length - 1]
  scrollCliBottom()
  try {
    const res = await api.post('/api/redis/command', { connId: connId.value, db: String(dbIndex.value), command: cmd })
    const f = formatCliResult(res)
    entry.ok = f.ok
    entry.text = f.text
    entry.elapsedMs = res.elapsedMs || 0
    entry.pending = false
  } catch (e) {
    entry.ok = false
    entry.text = e.message || '命令执行失败'
    entry.pending = false
  } finally {
    cliRunning.value = false
    scrollCliBottom()
    nextTick(() => { if (cliInputRef.value) cliInputRef.value.focus() })
    if (CLI_MUTATING.test(cmd)) loadInfo().catch(() => {})
  }
}

const REDIS_CMDS = ['GET', 'SET', 'DEL', 'KEYS', 'SCAN', 'TYPE', 'TTL', 'PTTL', 'EXPIRE', 'HGETALL', 'HGET', 'HSET', 'HDEL', 'HLEN', 'LPUSH', 'RPUSH', 'LRANGE', 'LPOP', 'RPOP', 'LLEN', 'SADD', 'SMEMBERS', 'SREM', 'SCARD', 'ZADD', 'ZRANGE', 'ZCARD', 'ZREM', 'XADD', 'XRANGE', 'XLEN', 'INFO', 'DBSIZE', 'PING', 'SELECT', 'MEMORY', 'SLOWLOG', 'CLUSTER', 'COMMAND', 'FLUSHDB', 'RENAME', 'INCR', 'DECR', 'MGET', 'MSET', 'EXISTS']
function cliHistoryKey(e) {
  if (e.key === 'Tab') {
    const v = String(cliInput.value || '')
    const m = /^(\S*)$/.exec(v)
    if (m) {
      e.preventDefault()
      const prefix = m[1].toUpperCase()
      const hit = REDIS_CMDS.filter((c) => c.startsWith(prefix))
      if (hit.length) cliInput.value = hit[0] + ' '
      else if (prefix) toast('没有匹配的命令：' + prefix, 'info', 1500)
    }
    return
  }
  if (e.key === 'ArrowUp') {
    if (!cliHist.value.length) return
    e.preventDefault()
    if (cliHistIdx.value < 0) cliHistIdx.value = cliHist.value.length - 1
    else if (cliHistIdx.value > 0) cliHistIdx.value--
    cliInput.value = cliHist.value[cliHistIdx.value]
  } else if (e.key === 'ArrowDown') {
    if (cliHistIdx.value < 0) return
    e.preventDefault()
    if (cliHistIdx.value < cliHist.value.length - 1) {
      cliHistIdx.value++
      cliInput.value = cliHist.value[cliHistIdx.value]
    } else {
      cliHistIdx.value = -1
      cliInput.value = ''
    }
  }
}

function showKeyTab() {
  activeRTab.value = 'key'
  if (selectedKey.value && !detail.value && !loadingDetail.value) reloadKey()
}

function closeKeyTab() {
  selectedKey.value = ''
  detail.value = null
  resetEditRows(null)
  loadingDetail.value = false
  activeRTab.value = 'info'
}

// single click opens / refreshes the key inside the 键详情 tab (Redis only: one click loads the key)
async function selectKey(item) {
  await openKeyDetail(item)
}
async function fetchCollectionPage(key, cursor, search) {
  const qs = new URLSearchParams({ connId: connId.value, db: String(dbIndex.value), key, cursor: cursor || '0', limit: '100' })
  if (search) qs.set('search', search)
  return api.get('/api/redis/collection?' + qs.toString())
}
function pageRowsToValue(rows, type) {
  if (!Array.isArray(rows)) return []
  if (type === 'hash') return rows.map((x) => ({ field: x.field, value: x.value }))
  if (type === 'list') return rows.map((x) => x.value)
  if (type === 'set') return rows.map((x) => x.member)
  if (type === 'zset') return rows.map((x) => ({ member: x.member, score: x.score }))
  return rows
}
async function openKeyDetail(item, opts = {}) {
  if (!item || !item.key) return
  const key = item.key
  selKey.value = key
  activeRTab.value = 'key'
  selectedKey.value = key
  loadingDetail.value = true
  if (!opts.keep) {
    detail.value = null
    decompressPreview.value = ''
    memoryInfo.value = null
    collectionState.cursor = '0'
    collectionState.finished = true
    collectionState.search = opts.search || ''
    viewMode.value = 'utf8'
  }
  try {
    // collection endpoint gives us metadata + first page in one round-trip for all key types
    const first = await fetchCollectionPage(key, '0', opts.search || '')
    if (selectedKey.value !== key) return
    detailLoadedAt.value = Date.now()
    nowMs.value = detailLoadedAt.value
    expireReloading = false
    if (first.type === 'string' || first.type === 'json' || first.type === 'none') {
      const res = await api.get(`/api/redis/key?connId=${encodeURIComponent(connId.value)}&db=${dbIndex.value}&key=${encodeURIComponent(key)}`)
      if (selectedKey.value !== key) return
      detail.value = res
      editValue.value = (res.type === 'string' || res.type === 'json') && res.value != null ? res.value : ''
      resetEditRows(res)
    } else {
      const res = {
        key,
        type: first.type,
        exists: true,
        ttl: first.ttl,
        size: first.size,
        value: pageRowsToValue(first.rows, first.type)
      }
      detail.value = res
      editValue.value = ''
      resetEditRows(res)
      collectionState.cursor = first.cursor || '0'
      collectionState.finished = !!first.finished
      collectionState.size = first.size || 0
    }
    api.get(`/api/redis/memory?connId=${encodeURIComponent(connId.value)}&db=${dbIndex.value}&key=${encodeURIComponent(key)}`).then((m) => {
      if (selectedKey.value === key) memoryInfo.value = m
    }).catch(() => {})
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    loadingDetail.value = false
  }
}

async function loadMoreCollection() {
  const d = detail.value
  if (!d || !d.exists || !isCollectionType(d.type) || collectionState.loading || collectionState.finished) return
  collectionState.loading = true
  try {
    const page = await fetchCollectionPage(selectedKey.value, collectionState.cursor, collectionState.search)
    const pageRows = pageRowsToValue(page.rows, d.type)
    if (d.type === 'hash') {
      const existing = new Set(rows.value.map((r) => r.orig).filter(Boolean))
      for (const r of pageRows) if (!existing.has(r.field)) { rows.value.push({ field: r.field, value: r.value, orig: r.field }); origRows.value.push({ field: r.field, value: r.value, orig: r.field }) }
    } else if (d.type === 'list') {
      for (const v of pageRows) {
        const idx = rows.value.length
        rows.value.push({ value: v, orig: v, idx })
        origRows.value.push({ value: v, orig: v, idx })
      }
    } else if (d.type === 'set') {
      const existing = new Set(rows.value.map((r) => r.orig).filter(Boolean))
      for (const m of pageRows) if (!existing.has(m)) { rows.value.push({ member: m, orig: m }); origRows.value.push({ member: m, orig: m }) }
    } else if (d.type === 'zset') {
      const existing = new Set(rows.value.map((r) => r.origMember).filter(Boolean))
      for (const z of pageRows) if (!existing.has(z.member)) { rows.value.push({ member: z.member, score: String(z.score), origMember: z.member, origScore: String(z.score) }); origRows.value.push({ member: z.member, score: String(z.score), origMember: z.member, origScore: String(z.score) }) }
    } else {
      for (const s of pageRows) { rows.value.push({ id: s.id, fields: s.fields || [] }); origRows.value.push({ id: s.id, fields: s.fields || [] }) }
    }
    origRowsJson.value = JSON.stringify(origRows.value)
    collectionState.cursor = page.cursor || '0'
    collectionState.finished = !!page.finished
    if (page.size != null) d.size = page.size
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    collectionState.loading = false
  }
}
function searchCollection() {
  if (selectedKey.value) openKeyDetail({ key: selectedKey.value }, { search: collectionState.search })
}

function reloadKey() {
  if (selectedKey.value) openKeyDetail({ key: selectedKey.value })
}

function resetEditRows(res) {
  rowSel.value = {}
  if (!res || !res.exists) {
    rows.value = []
    origRows.value = []
    origRowsJson.value = '[]'
    return
  }
  let r = []
  if (res.type === 'hash') r = (res.value || []).map((x) => ({ field: x.field, value: x.value, orig: x.field }))
  else if (res.type === 'list') r = (res.value || []).map((v, i) => ({ value: v, orig: v, idx: i }))
  else if (res.type === 'set') r = (res.value || []).map((v) => ({ member: v, orig: v }))
  else if (res.type === 'zset') r = (res.value || []).map((x) => ({ member: x.member, score: String(x.score), origMember: x.member, origScore: String(x.score) }))
  else if (res.type === 'stream') r = (res.value || []).map((e) => ({ id: e.id, fields: e.fields || [] }))
  rows.value = r
  origRows.value = JSON.parse(JSON.stringify(r))
  origRowsJson.value = JSON.stringify(r)
  if (isCollectionType(res.type) && collectionState.finished === true) {
    collectionState.finished = (rows.value.length || 0) >= (res.size || 0)
    if (res.type === 'list') collectionState.cursor = String(rows.value.length)
    else if (!collectionState.cursor || collectionState.cursor === '0') collectionState.cursor = '0'
  }
}

function addEditRow() {
  const t = detail.value && detail.value.type
  if (t === 'hash') rows.value.push({ field: '', value: '', orig: null })
  else if (t === 'set') rows.value.push({ member: '', orig: null })
  else if (t === 'zset') rows.value.push({ member: '', score: '0', origMember: null, origScore: null })
}

function toggleRowSel(i) {
  rowSel.value = { ...rowSel.value, [i]: !rowSel.value[i] }
}

async function streamAddOp() {
  const v = await askText('新增 Stream 记录', 'field=value', '格式：field=value，多个字段用逗号分隔')
  if (v === null || v === undefined) return
  const fields = []
  for (const part of String(v).split(/[,，]/)) {
    const t = part.trim()
    if (!t) continue
    const i = t.indexOf('=')
    if (i < 0) {
      toast('格式错误，请使用 field=value', 'error')
      return
    }
    fields.push({ field: t.slice(0, i).trim(), value: t.slice(i + 1).trim() })
  }
  if (!fields.length) return
  try {
    await api.post('/api/redis/stream/add', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, fields })
    toast('已新增记录', 'success')
    await reloadKey()
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

function formatJsonEditor() {
  try {
    editValue.value = JSON.stringify(JSON.parse(editValue.value), null, 2)
    toast('已格式化 JSON', 'success', 1500)
  } catch (e) { toast('JSON 格式错误：' + e.message, 'error', 4000) }
}
function compactJsonEditor() {
  try {
    editValue.value = JSON.stringify(JSON.parse(editValue.value))
    toast('已压缩 JSON', 'success', 1500)
  } catch (e) { toast('JSON 格式错误：' + e.message, 'error', 4000) }
}
function validateJsonEditor() {
  try { JSON.parse(editValue.value); toast('JSON 校验通过', 'success', 1500) }
  catch (e) { toast('JSON 格式错误：' + e.message, 'error', 4000) }
}

async function saveJson() {
  if (!selectedKey.value || saving.value) return
  saving.value = true
  try {
    await api.post('/api/redis/json/save', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, value: editValue.value })
    logRedisOp('JSON.SET', selectedKey.value)
    logRedisOp('SAVE', d.type + ' ' + selectedKey.value)
    toast('已保存', 'success')
    await reloadKey()
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    saving.value = false
  }
}

async function removeSelectedRows() {
  const d = detail.value
  if (!d) return
  const idxs = Object.keys(rowSel.value).filter((k) => rowSel.value[k]).map(Number).sort((a, b) => b - a)
  if (!idxs.length) return
  if (d.type === 'stream') {
    const ids = idxs.map((i) => rows.value[i] && rows.value[i].id).filter(Boolean)
    try {
      await api.post('/api/redis/stream/del', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, ids })
      toast('已删除记录', 'success')
      await reloadKey()
    } catch (e) {
      toast(e.message, 'error', 5000)
    }
    return
  }
  if (d.type === 'list') {
    try {
      for (const i of idxs) {
        const r = rows.value[i]
        if (r && r.idx >= 0) {
          await api.post('/api/redis/list/op', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, op: 'remove', index: r.idx })
        }
      }
      toast('已删除', 'success')
      await reloadKey()
    } catch (e) {
      toast(e.message, 'error', 5000)
    }
    return
  }
  rows.value = rows.value.filter((_, i) => !rowSel.value[i])
  rowSel.value = {}
}

async function listInsert(side) {
  const v = await askText(side === 'left' ? '左侧插入元素' : '右侧插入元素', '', '元素值')
  if (v === null || v === undefined) return
  try {
    await api.post('/api/redis/list/op', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, op: side === 'left' ? 'pushLeft' : 'pushRight', value: String(v) })
    toast('已插入', 'success')
    await reloadKey()
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

async function saveRows() {
  const d = detail.value
  if (!d || saving.value) return
  saving.value = true
  try {
    if (d.type === 'hash') {
      const origMap = {}
      for (const r of origRows.value) origMap[r.field] = r.value
      const curOrigs = new Set(rows.value.map((r) => r.orig).filter(Boolean))
      const del = origRows.value.map((r) => r.field).filter((f) => !curOrigs.has(f))
      const set = []
      for (const r of rows.value) {
        const f = (r.field || '').trim()
        if (!f) continue
        if (r.orig && r.field !== r.orig) del.push(r.orig)
        if (!r.orig || r.field !== r.orig || String(r.value) !== String(origMap[r.orig])) set.push({ field: f, value: r.value ?? '' })
      }
      await api.post('/api/redis/hash/save', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, set, del })
    } else if (d.type === 'list') {
      for (const r of rows.value) {
        if (r.orig !== null && String(r.value) !== String(r.orig)) {
          await api.post('/api/redis/list/op', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, op: 'set', index: r.idx, value: r.value })
        }
      }
    } else if (d.type === 'set') {
      const curOrigs = new Set(rows.value.map((r) => r.orig).filter(Boolean))
      const del = origRows.value.map((r) => r.member).filter((m) => !curOrigs.has(m))
      const add = []
      for (const r of rows.value) {
        const m = (r.member || '').trim()
        if (!m) continue
        if (r.orig && r.member !== r.orig) del.push(r.orig)
        if (!r.orig || r.member !== r.orig) add.push(m)
      }
      await api.post('/api/redis/set/save', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, add, del })
    } else if (d.type === 'zset') {
      const curOrigs = new Set(rows.value.map((r) => r.origMember).filter(Boolean))
      const del = origRows.value.map((r) => r.member).filter((m) => !curOrigs.has(m))
      const add = []
      for (const r of rows.value) {
        const m = (r.member || '').trim()
        if (!m) continue
        if (r.origMember && r.member !== r.origMember) del.push(r.origMember)
        if (!r.origMember || r.member !== r.origMember || String(r.score) !== String(r.origScore)) {
          if (!Number.isFinite(Number(r.score))) throw new Error('分数必须是数字: ' + r.score)
          add.push({ member: m, score: Number(r.score) })
        }
      }
      await api.post('/api/redis/zset/save', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, add, del })
    }
    toast('已保存', 'success')
    await reloadKey()
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    saving.value = false
  }
}

function openNewKey() {
  newKey.value = { name: '', type: 'string', value: '', field: '', score: '0', ttl: '', saving: false, error: '' }
}

async function submitNewKey() {
  const m = newKey.value
  if (!m || m.saving) return
  if (!m.name.trim()) {
    m.error = '请输入 Key 名称'
    return
  }
  m.saving = true
  m.error = ''
  try {
    const name = m.name.trim()
    await api.post('/api/redis/create', {
      connId: connId.value, db: String(dbIndex.value), key: name, type: m.type,
      value: m.value, field: m.field, score: m.score, ttl: m.ttl
    })
    newKey.value = null
    logRedisOp('CREATE', m.type + ' ' + name)
    toast('已创建 Key：' + name, 'success')
    await loadInfo()
    if (!keys.value.some((k) => k.key === name)) keys.value.unshift({ key: name, type: m.type })
    selKey.value = name
    activeRTab.value = 'key'
    await openKeyDetail({ key: name })
  } catch (e) {
    m.error = e.message
    m.saving = false
  }
}

async function renameKeyOp(k) {
  const oldKey = k && k.key ? k.key : selectedKey.value
  if (!oldKey) return
  const nk = await askText('重命名 Key', oldKey, '新的 Key 名称')
  if (nk === null || nk === undefined) return
  const target = String(nk).trim()
  if (!target || target === oldKey) return
  try {
    await api.post('/api/redis/rename', { connId: connId.value, db: String(dbIndex.value), key: oldKey, newKey: target })
    const item = keys.value.find((x) => x.key === oldKey)
    if (item) item.key = target
    if (selKey.value === oldKey) selKey.value = target
    if (selectedKey.value === oldKey) {
      selectedKey.value = target
      await openKeyDetail({ key: target })
    }
    logRedisOp('RENAME', oldKey + ' -> ' + target)
    toast('已重命名', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

async function editTtlOp(k) {
  const key = k && k.key ? k.key : selectedKey.value
  if (!key) return
  const cur = detail.value && selectedKey.value === key && liveTtl.value !== null ? liveTtl.value : -1
  const v = await askText('设置 TTL（秒，-1 或 0 表示永久）', String(cur > 0 ? cur : -1), '例如 3600')
  if (v === null || v === undefined) return
  const ttl = Number(String(v).trim())
  if (!Number.isFinite(ttl)) {
    toast('TTL 必须是整数（秒）', 'error')
    return
  }
  try {
    const res = await api.post('/api/redis/expire', { connId: connId.value, db: String(dbIndex.value), key, ttl: Math.trunc(ttl) })
    logRedisOp('EXPIRE', key + ' => ' + (ttl > 0 ? ttl + 's' : 'persist'))
    toast(ttl > 0 ? '已设置 TTL' : '已设为永久', 'success')
    if (selectedKey.value === key && detail.value) {
      detail.value.ttl = res.ttl
      detailLoadedAt.value = Date.now()
      nowMs.value = detailLoadedAt.value
      expireReloading = false
    }
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

function keyCtx(ev, k) {
  openCtx(ev, [
    { label: '查看详情', icon: '▤', action: () => openKeyDetail(k) },
    { label: favKeys.value.includes(k.key) ? '取消收藏' : '收藏 Key', icon: '★', action: () => toggleFavKey(k.key) },
    { label: '重命名', icon: '✎', action: () => renameKeyOp(k) },
    { label: '设置 TTL', icon: '◷', action: () => editTtlOp(k) },
    { label: '复制名称', icon: '⎘', action: () => copyText(k.key, 'Key 名称') },
    { sep: true },
    { label: '删除 Key', icon: '✕', cls: 'danger', action: () => removeKeyByKey(k.key) }
  ])
}

async function saveString() {
  saving.value = true
  try {
    await api.post('/api/redis/string', { connId: connId.value, db: String(dbIndex.value), key: selectedKey.value, value: editValue.value })
    logRedisOp('SET', selectedKey.value)
    if (detail.value) {
      detail.value.value = editValue.value
      detail.value.size = new Blob([editValue.value]).size
    }
    toast('已保存', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    saving.value = false
  }
}

function removeKey() {
  removeKeyByKey(selectedKey.value)
}

async function removeKeyByKey(key) {
  if (!key) return
  if (!(await askConfirm(`确定删除 key「${key}」吗？`, '删除 Key'))) return
  try {
    await api.post('/api/redis/delete', { connId: connId.value, db: String(dbIndex.value), key })
    logRedisOp('DEL', key)
    toast('已删除', 'success')
    keys.value = keys.value.filter((k) => k.key !== key)
    if (selKey.value === key) selKey.value = ''
    if (selectedKey.value === key) {
      selectedKey.value = ''
      detail.value = null
      resetEditRows(null)
      activeRTab.value = 'info'
    }
    loadInfo().catch(() => {})
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

async function init() {
  try {
    await loadInfo()
    await scan(true)
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

/* ---------- 诊断：大 key / 慢查询 / 集群节点 / 批量删除 ---------- */
const diag = reactive({ open: false, tab: 'bigkeys', loading: false, error: '', bigkeys: [], scanned: 0, slowlog: [], nodesText: '', infoText: '', cluster: false, keysText: '', deleting: false })
function openDiag(tab) {
  diag.open = true
  diag.tab = tab || 'bigkeys'
  diag.error = ''
  loadDiag()
}
function loadDiag() {
  if (diag.tab === 'bigkeys') loadBigKeys()
  else if (diag.tab === 'slowlog') loadSlowlog()
  else if (diag.tab === 'cluster') loadCluster()
}
async function loadBigKeys() {
  diag.loading = true
  diag.error = ''
  try {
    const res = await api.get('/api/redis/bigkeys?connId=' + encodeURIComponent(connId.value) + '&db=' + dbIndex.value + '&count=20')
    if (res && res.ok) {
      diag.bigkeys = res.items || []
      diag.scanned = res.scanned || 0
    } else {
      diag.bigkeys = []
      diag.error = (res && res.error) || '大 key 扫描失败'
    }
  } catch (e) {
    diag.error = e.message || '大 key 扫描失败'
  } finally {
    diag.loading = false
  }
}
async function loadSlowlog() {
  diag.loading = true
  diag.error = ''
  try {
    const res = await api.get('/api/redis/slowlog?connId=' + encodeURIComponent(connId.value) + '&count=30')
    if (res && res.ok) diag.slowlog = Array.isArray(res.items) ? res.items : []
    else diag.error = (res && res.error) || '读取慢查询失败'
  } catch (e) {
    diag.error = e.message || '读取慢查询失败'
  } finally {
    diag.loading = false
  }
}
async function loadCluster() {
  diag.loading = true
  diag.error = ''
  try {
    const res = await api.get('/api/redis/cluster?connId=' + encodeURIComponent(connId.value))
    diag.cluster = !!(res && res.cluster)
    diag.nodesText = (res && res.nodes != null) ? String(res.nodes) : ''
    diag.infoText = (res && res.info != null) ? String(res.info) : ''
    if (res && !res.ok) diag.error = res.error || '读取集群信息失败'
  } catch (e) {
    diag.error = e.message || '读取集群信息失败'
  } finally {
    diag.loading = false
  }
}
async function runBatchDelete() {
  if (diag.deleting) return
  const keys = String(diag.keysText || '').split(/\r?\n/).map((s) => s.trim()).filter(Boolean)
  if (!keys.length) {
    toast('请输入要删除的 key（每行一个）', 'info')
    return
  }
  if (!(await askConfirm(`确定在当前数据库批量删除 ${keys.length} 个 key 吗？此操作不可恢复。`, '批量删除 Key'))) return
  diag.deleting = true
  try {
    const res = await api.post('/api/redis/batch-delete', { connId: connId.value, keys, db: dbIndex.value })
    const failed = (res && res.failed) || []
    logRedisOp('BATCH-DEL', keys.length + ' keys')
    toast(`已删除 ${(res && res.deleted) || 0} 个 key` + (failed.length ? `，失败 ${failed.length} 个` : ''), failed.length ? 'error' : 'success', 4000)
    if ((res && res.deleted) || 0) diag.keysText = ''
    scan(true)
  } catch (e) {
    toast(e.message || '批量删除失败', 'error', 4000)
  } finally {
    diag.deleting = false
  }
}
function bytesText(b) {
  const n = Number(b || 0)
  if (!Number.isFinite(n) || n < 0) return '—'
  if (n < 1024) return n + ' B'
  if (n < 1024 * 1024) return (n / 1024).toFixed(1) + ' KB'
  return (n / 1024 / 1024).toFixed(2) + ' MB'
}
function slowlogTime(ts) {
  if (!ts) return '-'
  try { return new Date(Number(ts) * 1000).toLocaleString() } catch (e) { return String(ts) }
}

onMounted(async () => {
  const st = readRedisUi()
  if (st) {
    if (Number.isFinite(Number(st.dbIndex))) dbIndex.value = Math.max(0, Math.min(15, Number(st.dbIndex)))
    if (typeof st.pattern === 'string') pattern.value = st.pattern
    if (['info', 'key', 'cli'].includes(st.activeRTab)) activeRTab.value = st.activeRTab
    selectedKey.value = typeof st.selectedKey === 'string' ? st.selectedKey : ''
  }
  await init()
  if (st && st.activeRTab === 'key' && selectedKey.value) {
    openKeyDetail({ key: selectedKey.value })
  } else if (st && st.activeRTab === 'cli') {
    activeRTab.value = 'cli'
  }
  ttlTimer = setInterval(() => {
    nowMs.value = Date.now()
    const d = detail.value
    if (d && d.exists && selectedKey.value && d.ttl >= 0 && liveTtl.value === 0 && !expireReloading) {
      expireReloading = true
      reloadKey()
    }
  }, 1000)
})

onBeforeUnmount(() => {
  if (ttlTimer) clearInterval(ttlTimer)
  if (redisUiSaveTimer) { clearTimeout(redisUiSaveTimer); redisUiSaveTimer = null }
  saveRedisUi()
  saveRedisHist()
})

watch(() => props.conn.id, () => {
  dbIndex.value = Number(props.conn.database || 0) || 0
  selectedKey.value = ''
  detail.value = null
  init()
})
</script>

<template>
  <div class="wb-top">
    <div class="wb-title">
      <span class="dot ok"></span> Redis
      <span class="mono">{{ conn.username ? conn.username + '@' : '' }}{{ conn.host }}:{{ conn.port }} / db{{ dbIndex }}</span>
      <span class="badge badge-emerald">已连接</span>
      <span v-if="isCluster" class="badge badge-purple" title="Redis Cluster 集群模式（已聚合所有主节点）">集群</span>
    </div>
    <div class="wb-top-right">
      <button class="btn btn-sm icon-only" title="刷新" @click="loadInfo(); scan(true)"><Icon name="refresh" /></button>
      <button class="btn btn-sm" title="大 key 扫描 / 慢查询 / 集群节点 / 批量删除" @click="openDiag('bigkeys')">诊断</button>
      <button class="btn btn-sm" title="发布订阅 / MONITOR / Key 导入导出 / 操作日志 / 连接配置" @click="openTools('pubsub')">工具</button>
      <button class="btn btn-sm" @click="openModal({ type: 'share', connId: conn.id })">分享</button>
      <button class="btn btn-sm" @click="emit('disconnect')">断开</button>
    </div>
  </div>

  <div class="rd-body">
    <!-- left: keys + database switcher (RDM-style) -->
    <aside class="rd-left" :style="{ width: keysW + 'px' }">
      <div class="rd-left-head">
        <span class="rd-left-title">Keys</span>
        <span class="rd-kcnt">{{ keys.length }}</span>
        <span class="flex1"></span>
        <button class="btn btn-ghost btn-sm icon-only" title="全部展开" @click="expandAllKeys">⊞</button>
        <button class="btn btn-ghost btn-sm icon-only" title="全部折叠" @click="collapseAllKeys">⊟</button>
        <button class="btn btn-primary btn-sm icon-only" title="新建 Key" @click="openNewKey"><Icon name="plus" :size="13" /></button>
        <button class="btn btn-ghost btn-sm icon-only" title="刷新 Key 列表" :disabled="loadingKeys" @click="scan(true)"><Icon name="refresh" :size="13" /></button>
      </div>
      <div class="rd-search">
        <span class="rd-search-ico">⌕</span>
        <input v-model="pattern" class="input rd-pattern" placeholder="匹配模式，如 user:*" spellcheck="false" @keyup.enter="scan(true)" />
        <button class="btn btn-sm rd-scan-btn" :disabled="loadingKeys" @click="scan(true)">{{ loadingKeys ? '扫描中' : '扫描' }}</button>
      </div>
      <div class="rd-filters">
        <div style="width: 108px"><DropSelect size="xs" :model-value="typeFilter" :options="TYPE_FILTER_OPTIONS" @update:model-value="(v) => { typeFilter = v; scan(true) }" /></div>
        <label class="rd-ttl-check"><input type="checkbox" :checked="ttlOnly" @change="ttlOnly = $event.target.checked; scan(true)" /> 仅带 TTL</label>
        <button class="btn btn-ghost btn-sm icon-only rd-fav-filter" :class="{ on: favOnly }" title="仅显示收藏 Key" @click="favOnly = !favOnly">★</button>
      </div>
      <div class="keys-list rd-keys-list">
        <template v-for="row in visibleRows" :key="row.type === 'folder' ? 'f:' + row.path : 'k:' + row.full">
          <button
            v-if="row.type === 'folder'"
            class="key-item rd-key-item rd-folder-item"
            :style="{ paddingLeft: (5 + (row.depth - 1) * 14) + 'px' }"
            :title="'前缀 ' + row.path + '：共 ' + row.count + ' 个 key（点击展开/折叠，右键更多操作）'"
            @click="toggleFolder(row.path)"
            @contextmenu.prevent.stop="folderCtx($event, row)"
          >
            <span class="rd-fold-caret">{{ row.open ? '▾' : '▸' }}</span>
            <span class="rd-folder-ico">▤</span>
            <span class="key-name rd-folder-name">{{ row.name }}</span>
            <span class="rd-folder-cnt">{{ row.count }}</span>
          </button>
          <button
            v-else
            class="key-item rd-key-item"
            :class="{ active: selKey === row.full }"
            :style="{ paddingLeft: (5 + (row.depth - 1) * 14) + 'px' }"
            :title="row.full + '（单击查看详情，右键更多操作）'"
            @click="selectKey(row.item)"
            @contextmenu.prevent.stop="keyCtx($event, row.item)"
          >
            <span class="rd-type" :class="'rd-type-' + ((row.item && row.item.type) || 'none')">{{ typeLetter(row.item && row.item.type) }}</span>
            <span class="key-name">{{ row.label }}</span>
            <span v-if="favKeys.includes(row.full)" class="rd-key-fav">★</span>
          </button>
        </template>
        <div v-if="loadingKeys && !keys.length" class="loading-box"><span class="spin lg"></span><span>正在扫描 Key…</span></div>
        <div v-else-if="!keys.length" class="redis-placeholder">
          <div>没有匹配的 key</div>
          <div class="hint">{{ pattern && pattern !== '*' ? '尝试修改匹配模式' : '这个数据库还是空的' }}</div>
        </div>
      </div>
      <div class="keys-foot rd-keys-foot">
        <span class="hint">{{ loadingAll ? '正在加载全部… ' + keys.length + ' 个' : '已加载 ' + keys.length + ' 个' }}</span>
        <span v-if="!finished && keys.length" class="rd-load-btns">
          <button class="btn btn-sm" :disabled="loadingKeys || loadingAll" @click="scan(false)">{{ loadingKeys && !loadingAll ? '加载中…' : '加载更多' }}</button>
          <button class="btn btn-sm btn-primary" :disabled="loadingKeys || loadingAll" @click="loadAllKeys">{{ loadingAll ? '加载中…' : '加载全部' }}</button>
        </span>
        <span v-else-if="finished && keys.length" class="hint">已扫描完</span>
      </div>
      <div class="rd-db-wrap">
        <div v-if="dbMenuOpen" class="rd-db-backdrop" @click="dbMenuOpen = false"></div>
        <button class="rd-db-bar" title="切换数据库" @click="dbMenuOpen = !dbMenuOpen">
          <span class="rd-db-ico">▤</span>
          <span class="rd-db-name">db{{ dbIndex }}</span>
          <span class="rd-db-cnt">({{ keys.length }} / {{ totalInDb }})</span>
          <span class="flex1"></span>
          <span class="rd-db-caret">{{ dbMenuOpen ? '▴' : '▾' }}</span>
        </button>
        <div v-if="dbMenuOpen" class="rd-db-menu">
          <div class="rd-db-menu-head">数据库 <span class="hint">· 共 {{ totalKeysAll }} 个 key{{ isCluster ? ' · 集群模式仅 db0' : '' }}</span></div>
          <div class="rd-db-menu-list">
            <button v-for="d in dbs" :key="d.index" class="rd-db-item" :class="{ active: d.index === dbIndex }" @click.stop="switchDb(d.index)">
              <span class="rd-db-item-name">db{{ d.index }}</span>
              <span class="rd-db-item-n">{{ d.keys }} keys</span>
              <span v-if="d.expires" class="rd-db-item-exp">{{ d.expires }} 过期</span>
            </button>
          </div>
        </div>
      </div>
    </aside>
    <PanelResizer v-model="keysW" :min="200" :max="640" :default-width="280" />

    <!-- right: redis info by default, key detail when a key is opened -->
    <section class="rd-right">
      <div class="rd-rtabs">
        <button class="rd-rtab" :class="{ active: activeRTab === 'info' }" @click="showInfo">详情</button>
        <button class="rd-rtab" :class="{ active: activeRTab === 'key' }" title="键详情：单击左侧 Key 查看" @click="showKeyTab">
          <span>键详情</span>
          <template v-if="selectedKey">
            <span class="rd-type rd-type-sm" :class="'rd-type-' + ((detail && detail.type) || 'none')">{{ typeLetter(detail && detail.type) }}</span>
            <span class="rd-rtab-name">{{ selectedKey }}</span>
            <span class="rd-rtab-x" title="关闭键详情" @click.stop="closeKeyTab">×</span>
          </template>
        </button>
        <button class="rd-rtab" :class="{ active: activeRTab === 'cli' }" title="Redis 命令行（raw command）" @click="showCli">命令行</button>
        <button class="rd-rtab" :class="{ active: diag.open && diag.tab === 'slowlog' }" title="查看 Redis 慢查询日志" @click="openDiag('slowlog')">慢日志</button>
      </div>

      <!-- 详情: Redis server information -->
      <div v-if="activeRTab === 'info'" class="rd-info">
        <div class="rd-info-head">
          <div>
            <div class="rd-info-title">Redis 信息</div>
            <div class="hint">{{ conn.host }}:{{ conn.port }} · db{{ dbIndex }} · {{ info?.os || 'Redis Server' }}</div>
          </div>
          <button class="btn btn-sm" :disabled="infoLoading" @click="loadInfo()"><Icon name="refresh" :size="13" /><span>{{ infoLoading ? '刷新中…' : '刷新信息' }}</span></button>
        </div>

        <div v-if="infoLoading && !info" class="loading-box"><span class="spin lg"></span><span>正在获取 Redis 信息…</span></div>
        <div v-else-if="infoError && !info" class="err-panel">
          <div class="err-panel-ico">!</div>
          <div class="err-panel-body">
            <div class="err-panel-title">无法获取 Redis 信息</div>
            <div class="err-panel-msg">{{ infoError }}</div>
            <div class="err-panel-actions">
              <button class="btn btn-primary btn-sm" @click="loadInfo()">重试</button>
            </div>
          </div>
        </div>
        <template v-else-if="info">
          <div class="rd-cards">
            <div class="rd-card">
              <div class="rd-card-label">Redis 版本</div>
              <div class="rd-card-val">{{ info.redis_version }}</div>
              <div class="rd-card-sub">{{ info.redis_mode || 'standalone' }} · {{ info.role || 'master' }}</div>
            </div>
            <div class="rd-card">
              <div class="rd-card-label">运行时间</div>
              <div class="rd-card-val">{{ fmtUptime(info) }}</div>
              <div class="rd-card-sub">进程 ID {{ info.process_id || '-' }}</div>
            </div>
            <div class="rd-card">
              <div class="rd-card-label">已连接客户端</div>
              <div class="rd-card-val">{{ info.connected_clients }}</div>
              <div class="rd-card-sub">阻塞 {{ info.blocked_clients }} · 累计 {{ info.total_connections_received }}</div>
            </div>
            <div class="rd-card">
              <div class="rd-card-label">内存使用</div>
              <div class="rd-card-val">{{ info.used_memory_human }}</div>
              <div class="rd-card-sub">峰值 {{ info.used_memory_peak_human }} · 最大 {{ info.maxmemory_human }}</div>
            </div>
            <div class="rd-card">
              <div class="rd-card-label">{{ isCluster ? '集群总键数' : '当前库键数' }}</div>
              <div class="rd-card-val">{{ info.total_keys }}</div>
              <div class="rd-card-sub">{{ isCluster ? '所有主节点合计（db0）' : 'db' + dbIndex + ' · 全部库共 ' + totalKeysAll + ' 个' }}</div>
            </div>
            <div class="rd-card">
              <div class="rd-card-label">每秒操作</div>
              <div class="rd-card-val">{{ info.instantaneous_ops_per_sec }}</div>
              <div class="rd-card-sub">命令总数 {{ info.total_commands_processed }}</div>
            </div>
          </div>

          <div class="rd-sec-title">状态信息</div>
          <div class="rd-grid">
            <div class="rd-item"><span>运行模式</span><b>{{ modeLabel }}{{ isCluster ? ' · 集群模式' : '' }}</b></div>
            <div class="rd-item"><span>端口</span><b>{{ info.tcp_port || '-' }}</b></div>
            <div class="rd-item"><span>操作系统</span><b :title="info.os">{{ info.os || '-' }}</b></div>
            <div class="rd-item"><span>架构位数</span><b>{{ info.arch_bits || '-' }}</b></div>
            <div class="rd-item"><span>进程 ID</span><b>{{ info.process_id || '-' }}</b></div>
            <div class="rd-item" :title="info.config_file"><span>配置文件</span><b>{{ info.config_file || '（未指定）' }}</b></div>
            <div class="rd-item"><span>命中次数</span><b>{{ info.keyspace_hits }}</b></div>
            <div class="rd-item"><span>未命中次数</span><b>{{ info.keyspace_misses }}</b></div>
            <div class="rd-item"><span>命中率</span><b>{{ hitRate }}</b></div>
            <div class="rd-item"><span>过期 Key</span><b>{{ info.expired_keys }}</b></div>
            <div class="rd-item"><span>驱逐 Key</span><b>{{ info.evicted_keys }}</b></div>
            <div class="rd-item"><span>网络输入</span><b>{{ fmtBytes(info.total_net_input_bytes) }}</b></div>
            <div class="rd-item"><span>网络输出</span><b>{{ fmtBytes(info.total_net_output_bytes) }}</b></div>
            <div class="rd-item"><span>峰值内存</span><b>{{ info.used_memory_peak_human }}</b></div>
            <div class="rd-item"><span>内存碎片率</span><b>{{ info.mem_fragmentation_ratio || '-' }}</b></div>
            <div class="rd-item"><span>淘汰策略</span><b>{{ info.maxmemory_policy }}</b></div>
          </div>

          <div class="rd-sec-title">Keyspace <span class="hint">· 点击数据库行可切换当前库</span></div>
          <table class="data-table rd-ks-table">
            <thead><tr><th>数据库</th><th>键数量</th><th>过期键</th><th>平均 TTL</th></tr></thead>
            <tbody>
              <tr v-for="d in dbs" :key="d.index" :class="{ 'row-sel': d.index === dbIndex, 'rd-ks-empty': !d.keys }" @click="switchDb(d.index)">
                <td class="mono">{{ d.name }}</td>
                <td class="mono">{{ d.keys }}</td>
                <td class="mono">{{ d.expires }}</td>
                <td class="mono">{{ d.avg_ttl ? d.avg_ttl + ' ms' : '-' }}</td>
              </tr>
            </tbody>
          </table>
        </template>
      </div>

      <!-- 键详情 tab -->
      <div v-else-if="activeRTab === 'key'" class="redis-detail rd-detail">
        <div v-if="!selectedKey" class="redis-placeholder">
          <div>
            <div style="font-size: 26px; margin-bottom: 6px">▤</div>
            <div>单击左侧的 Key 查看键详情</div>
            <div class="hint" style="margin-top: 4px">支持 String / Hash / List / Set / ZSet 查看与编辑</div>
          </div>
        </div>
        <template v-else>
        <div class="detail-head">
          <div style="min-width: 0">
            <div class="detail-key rd-detail-key" :title="selectedKey">
              <span v-if="detail" class="rd-type" :class="'rd-type-' + (detail.type || 'none')">{{ typeLetter(detail.type) }}</span>
              <span class="rd-detail-name">{{ selectedKey }}</span>
            </div>
          </div>
          <div style="display: flex; gap: 6px; flex-wrap: wrap">
            <button class="btn btn-sm" @click="reloadKey">刷新</button>
            <button class="btn btn-sm" @click="renameKeyOp()">重命名</button>
            <button class="btn btn-sm" @click="editTtlOp()">设置 TTL</button>
            <button class="btn btn-sm btn-danger" @click="removeKey">删除</button>
          </div>
        </div>
        <div v-if="detail && detail.exists" class="detail-sub rd-detail-toolbar">
          <span>类型: <b>{{ detail.type }}</b></span>
          <span>TTL: <b class="rd-ttl-live">{{ ttlText }}</b></span>
          <span>大小: <b>{{ detail.size }}</b>{{ detail.type === 'string' ? ' 字节' : ' 项' }}</span>
          <span v-if="memoryInfo && memoryInfo.bytes >= 0">内存: <b>{{ bytesText(memoryInfo.bytes) }}</b></span>
          <span class="flex1"></span>
          <span class="hint">查看格式</span>
          <div style="width: 130px"><DropSelect size="xs" :model-value="viewMode" :options="VIEW_MODE_OPTIONS" @update:model-value="(v) => { viewMode = v; decompressPreview = '' }" /></div>
        </div>
        <div v-if="detail && detail.exists && isCollectionType(detail.type)" class="rd-coll-bar">
          <input v-model="collectionState.search" class="input mono" style="height: 27px; width: 220px; font-size: 11.5px" placeholder="搜索成员 / 字段（回车）" @keyup.enter="searchCollection" />
          <button class="btn btn-sm" @click="searchCollection">搜索</button>
          <span class="hint">已加载 {{ rows.length }} / {{ detail.size }} 项</span>
          <button v-if="!collectionState.finished" class="btn btn-sm btn-primary" :disabled="collectionState.loading" @click="loadMoreCollection">{{ collectionState.loading ? '加载中…' : '加载更多' }}</button>
          <span v-else class="hint">已加载完</span>
        </div>
        <div v-if="detail && (detail.type === 'string' || detail.type === 'json')" class="rd-decode-bar">
          <button class="btn btn-ghost btn-sm" @click="decompressValue('gzip')">gzip 解压（Base64）</button>
          <button class="btn btn-ghost btn-sm" @click="decompressValue('zlib')">zlib 解压（Base64）</button>
          <span v-if="decompressPreview" class="mono rd-decode-preview" :title="decompressPreview">{{ decompressPreview.slice(0, 160) }}</span>
          <button v-if="decompressPreview" class="btn btn-ghost btn-sm" @click="copyText(decompressPreview, '解压结果')">复制结果</button>
        </div>
        <div class="detail-body">
          <div v-if="loadingDetail" class="redis-placeholder"><span class="spin lg"></span></div>
          <div v-else-if="!detail" class="redis-placeholder">选择 key 查看内容</div>
          <div v-else-if="!detail.exists" class="redis-placeholder">键不存在或已过期</div>

          <div v-else-if="detail.type === 'string'" class="string-editor">
            <pre v-if="viewMode !== 'utf8'" class="rd-format-pre mono">{{ fmtVal(editValue) }}</pre>
            <textarea v-else v-model="editValue" spellcheck="false" placeholder="空字符串"></textarea>
            <div style="display: flex; justify-content: flex-end; gap: 8px">
              <button class="btn btn-ghost btn-sm" @click="reloadKey">重置</button>
              <button class="btn btn-primary btn-sm" :disabled="saving" @click="saveString">{{ saving ? '保存中…' : '保存' }}</button>
            </div>
          </div>

          <div v-else-if="detail.type === 'hash'" class="rd-edit">
            <div class="rd-edit-bar">
              <button class="btn btn-sm" @click="addEditRow"><span>＋</span> 新增字段</button>
              <button class="btn btn-sm" :disabled="!hasRowSel" @click="removeSelectedRows">删除选中</button>
              <span class="hint">共 {{ detail.size }} 项，已加载 {{ rows.length }} 项 · 点击行可选中</span>
              <span class="flex1"></span>
              <button class="btn btn-ghost btn-sm" :disabled="!rowsDirty || saving" @click="reloadKey">重置</button>
              <button class="btn btn-primary btn-sm" :disabled="!rowsDirty || saving" @click="saveRows">{{ saving ? '保存中…' : '保存更改' }}</button>
            </div>
            <div class="rd-edit-scroll">
              <table class="kv-table rd-edit-table">
                <thead><tr><th class="idx">#</th><th>Field</th><th>Value</th></tr></thead>
                <tbody>
                  <tr v-for="(r, i) in rows" :key="i" :class="{ 'row-sel': rowSel[i] }" @click="toggleRowSel(i)">
                    <td class="idx">{{ i + 1 }}</td>
                    <td class="field"><input class="input rd-cell-input" v-model="r.field" placeholder="field" :readonly="viewMode !== 'utf8'" @click.stop /></td>
                    <td><input class="input rd-cell-input" :value="viewMode === 'utf8' ? r.value : fmtVal(r.value)" placeholder="value" :readonly="viewMode !== 'utf8'" @input="r.value = $event.target.value" @click.stop /></td>
                  </tr>
                  <tr v-if="!rows.length"><td colspan="3" class="rd-edit-empty">暂无字段，点击「新增字段」添加</td></tr>
                </tbody>
              </table>
            </div>
          </div>

          <div v-else-if="detail.type === 'list'" class="rd-edit">
            <div class="rd-edit-bar">
              <button class="btn btn-sm" @click="listInsert('left')">左侧插入</button>
              <button class="btn btn-sm" @click="listInsert('right')">右侧插入</button>
              <button class="btn btn-sm" :disabled="!hasRowSel" @click="removeSelectedRows">删除选中</button>
              <span class="hint">共 {{ detail.size }} 项，已加载 {{ rows.length }} 项 · 双击或直接输入可编辑值</span>
              <span class="flex1"></span>
              <button class="btn btn-ghost btn-sm" :disabled="!rowsDirty || saving" @click="reloadKey">重置</button>
              <button class="btn btn-primary btn-sm" :disabled="!rowsDirty || saving" @click="saveRows">{{ saving ? '保存中…' : '保存更改' }}</button>
            </div>
            <div class="rd-edit-scroll">
              <table class="kv-table rd-edit-table">
                <thead><tr><th class="idx">#</th><th>Value</th></tr></thead>
                <tbody>
                  <tr v-for="(r, i) in rows" :key="i" :class="{ 'row-sel': rowSel[i] }" @click="toggleRowSel(i)">
                    <td class="idx">{{ r.idx }}</td>
                    <td><input class="input rd-cell-input" :value="viewMode === 'utf8' ? r.value : fmtVal(r.value)" placeholder="value" :readonly="viewMode !== 'utf8'" @input="r.value = $event.target.value" @click.stop /></td>
                  </tr>
                  <tr v-if="!rows.length"><td colspan="2" class="rd-edit-empty">列表为空，点击「左侧插入」或「右侧插入」添加元素</td></tr>
                </tbody>
              </table>
            </div>
          </div>

          <div v-else-if="detail.type === 'set'" class="rd-edit">
            <div class="rd-edit-bar">
              <button class="btn btn-sm" @click="addEditRow"><span>＋</span> 新增成员</button>
              <button class="btn btn-sm" :disabled="!hasRowSel" @click="removeSelectedRows">删除选中</button>
              <span class="hint">共 {{ detail.size }} 项，已加载 {{ rows.length }} 项 · 点击行可选中</span>
              <span class="flex1"></span>
              <button class="btn btn-ghost btn-sm" :disabled="!rowsDirty || saving" @click="reloadKey">重置</button>
              <button class="btn btn-primary btn-sm" :disabled="!rowsDirty || saving" @click="saveRows">{{ saving ? '保存中…' : '保存更改' }}</button>
            </div>
            <div class="rd-edit-scroll">
              <table class="kv-table rd-edit-table">
                <thead><tr><th class="idx">#</th><th>Member</th></tr></thead>
                <tbody>
                  <tr v-for="(r, i) in rows" :key="i" :class="{ 'row-sel': rowSel[i] }" @click="toggleRowSel(i)">
                    <td class="idx">{{ i + 1 }}</td>
                    <td><input class="input rd-cell-input" :value="viewMode === 'utf8' ? r.member : fmtVal(r.member)" placeholder="member" :readonly="viewMode !== 'utf8'" @input="r.member = $event.target.value" @click.stop /></td>
                  </tr>
                  <tr v-if="!rows.length"><td colspan="2" class="rd-edit-empty">集合为空，点击「新增成员」添加</td></tr>
                </tbody>
              </table>
            </div>
          </div>

          <div v-else-if="detail.type === 'zset'" class="rd-edit">
            <div class="rd-edit-bar">
              <button class="btn btn-sm" @click="addEditRow"><span>＋</span> 新增成员</button>
              <button class="btn btn-sm" :disabled="!hasRowSel" @click="removeSelectedRows">删除选中</button>
              <span class="hint">共 {{ detail.size }} 项，已加载 {{ rows.length }} 项 · 可修改成员名与分数</span>
              <span class="flex1"></span>
              <button class="btn btn-ghost btn-sm" :disabled="!rowsDirty || saving" @click="reloadKey">重置</button>
              <button class="btn btn-primary btn-sm" :disabled="!rowsDirty || saving" @click="saveRows">{{ saving ? '保存中…' : '保存更改' }}</button>
            </div>
            <div class="rd-edit-scroll">
              <table class="kv-table rd-edit-table">
                <thead><tr><th class="idx">#</th><th>Member</th><th>Score</th></tr></thead>
                <tbody>
                  <tr v-for="(r, i) in rows" :key="i" :class="{ 'row-sel': rowSel[i] }" @click="toggleRowSel(i)">
                    <td class="idx">{{ i + 1 }}</td>
                    <td><input class="input rd-cell-input" :value="viewMode === 'utf8' ? r.member : fmtVal(r.member)" placeholder="member" :readonly="viewMode !== 'utf8'" @input="r.member = $event.target.value" @click.stop /></td>
                    <td style="width: 160px"><input class="input rd-cell-input mono" v-model="r.score" placeholder="0" @click.stop /></td>
                  </tr>
                  <tr v-if="!rows.length"><td colspan="3" class="rd-edit-empty">暂无成员，点击「新增成员」添加</td></tr>
                </tbody>
              </table>
            </div>
          </div>
          <div v-else-if="detail.type === 'stream'" class="rd-edit">
            <div class="rd-edit-bar">
              <button class="btn btn-sm" @click="streamAddOp"><span>＋</span> 新增记录</button>
              <button class="btn btn-sm" :disabled="!hasRowSel" @click="removeSelectedRows">删除选中</button>
              <span class="hint">共 {{ detail.size }} 条记录，已加载 {{ rows.length }} 条 · 点击行可选中</span>
              <span class="flex1"></span>
              <button class="btn btn-ghost btn-sm" @click="reloadKey">刷新</button>
            </div>
            <div class="rd-edit-scroll">
              <table class="kv-table rd-edit-table">
                <thead><tr><th class="idx">#</th><th style="width: 190px">ID</th><th>Fields</th></tr></thead>
                <tbody>
                  <tr v-for="(r, i) in rows" :key="r.id" :class="{ 'row-sel': rowSel[i] }" @click="toggleRowSel(i)">
                    <td class="idx">{{ i + 1 }}</td>
                    <td class="mono">{{ r.id }}</td>
                    <td class="rd-stream-fields">{{ streamFieldsText(r) }}</td>
                  </tr>
                  <tr v-if="!rows.length"><td colspan="3" class="rd-edit-empty">Stream 为空，点击「新增记录」添加</td></tr>
                </tbody>
              </table>
            </div>
          </div>

          <div v-else-if="detail.type === 'json'" class="rd-edit">
            <div class="rd-edit-bar">
              <span class="hint">JSON 类型（RedisJSON）· 编辑 JSON 内容后点击保存</span>
              <button class="btn btn-sm" @click="formatJsonEditor">格式化</button>
              <button class="btn btn-sm" @click="compactJsonEditor">压缩</button>
              <button class="btn btn-sm" @click="validateJsonEditor">校验</button>
              <span class="flex1"></span>
              <button class="btn btn-ghost btn-sm" :disabled="saving" @click="reloadKey">重置</button>
              <button class="btn btn-primary btn-sm" :disabled="saving" @click="saveJson">{{ saving ? '保存中…' : '保存' }}</button>
            </div>
            <div class="rd-json-wrap">
              <textarea v-model="editValue" class="rd-json-editor" spellcheck="false" placeholder='{"name": "demo"}'></textarea>
            </div>
          </div>

          <div v-else class="redis-placeholder">暂不支持预览 {{ detail.type }} 类型</div>
        </div>
        </template>
      </div>

      <!-- 命令行 tab (shell style: output scrolls above, prompt at the bottom of the scrollback) -->
      <div v-else class="rd-cli">
        <div class="rd-cli-term" @click="focusCli">
          <button class="rd-cli-clear" :disabled="!cliLog.length" @click.stop="cliLog = []">清空</button>
          <div ref="cliOutRef" class="rd-cli-out">
            <div class="rd-cli-welcome">欢迎使用 OpsTool 的 Redis 命令行控制台 <span class="rd-cli-conn">· {{ conn.host }}:{{ conn.port }} · db{{ dbIndex }}{{ isCluster ? ' · 集群' : '' }}</span></div>
            <div v-if="!cliLog.length" class="rd-cli-tiphint">输入 Redis 命令后按 Enter 执行，例如 GET user:1001 · KEYS user:* · INFO · DBSIZE · ↑↓ 浏览历史 · Ctrl+L 清屏</div>
            <div v-for="entry in cliLog" :key="entry.id" class="cli-entry">
              <div class="cli-cmd"><span class="cli-ps">{{ conn.name || conn.host }}：db{{ dbIndex }} &gt;</span> {{ entry.cmd }}<span v-if="entry.elapsedMs" class="cli-meta">{{ entry.elapsedMs }} ms</span></div>
              <pre class="cli-res" :class="{ 'cli-err': !entry.ok }">{{ entry.text }}</pre>
            </div>
            <div class="rd-cli-inputline">
              <span class="rd-cli-ps1"><span class="rd-cli-ps-name">{{ conn.name || conn.host }}</span>：<span class="rd-cli-ps-db">db{{ dbIndex }}</span> &gt;</span>
              <input
                ref="cliInputRef"
                v-model="cliInput"
                class="rd-cli-input"
                spellcheck="false"
                autocomplete="off"
                :disabled="cliRunning"
                @keydown.enter.prevent="runCli"
                @keydown="cliHistoryKey"
                @keydown.ctrl.l.prevent="cliLog = []"
              />
              <span v-if="cliRunning" class="spin rd-cli-spin"></span>
            </div>
          </div>
        </div>
      </div>
    </section>
  </div>

  <!-- 新建 Key -->
  <div v-if="diag.open" class="modal-mask" @click.self="diag.open = false">
    <div class="modal" style="width: 700px">
      <div class="modal-head">
        <h3>Redis 诊断 <span class="hint" style="font-weight: 400; font-size: 12px">· db{{ dbIndex }}{{ isCluster ? ' · 集群' : '' }}</span></h3>
        <button class="btn btn-ghost btn-sm" @click="diag.open = false">✕</button>
      </div>
      <div class="modal-body" style="gap: 10px">
        <div class="rd-diag-tabs">
          <button class="sub-tab" :class="{ active: diag.tab === 'bigkeys' }" @click="diag.tab = 'bigkeys'; loadDiag()">大 Key 扫描</button>
          <button class="sub-tab" :class="{ active: diag.tab === 'slowlog' }" @click="diag.tab = 'slowlog'; loadDiag()">慢查询</button>
          <button class="sub-tab" :class="{ active: diag.tab === 'cluster' }" @click="diag.tab = 'cluster'; loadDiag()">集群节点</button>
          <button class="sub-tab" :class="{ active: diag.tab === 'batchdel' }" @click="diag.tab = 'batchdel'">批量删除</button>
          <span class="flex1"></span>
          <button v-if="diag.tab !== 'batchdel'" class="btn btn-sm" :disabled="diag.loading" @click="loadDiag">{{ diag.loading ? '加载中…' : '刷新' }}</button>
        </div>
        <div v-if="diag.error" class="err-banner">{{ diag.error }}</div>
        <template v-if="diag.tab === 'bigkeys'">
          <div class="hint">扫描最多 2000 个 key，按 MEMORY USAGE 占用从大到小显示 Top 20（共扫描 {{ diag.scanned }} 个）。</div>
          <div v-if="!diag.bigkeys.length && !diag.loading" class="lp-empty">暂无数据</div>
          <div v-else class="rd-diag-list">
            <div v-for="(it, i) in diag.bigkeys" :key="it.key" class="rd-diag-row">
              <span class="rd-diag-idx">{{ i + 1 }}</span>
              <span class="badge badge-gray">{{ it.type || '?' }}</span>
              <span class="mono rd-diag-key" :title="it.key">{{ it.key }}</span>
              <span class="mono rd-diag-size">{{ bytesText(it.bytes) }}</span>
              <button class="btn btn-ghost btn-sm" @click="copyText(it.key, 'Key')">复制</button>
            </div>
          </div>
        </template>
        <template v-else-if="diag.tab === 'slowlog'">
          <div class="hint">Redis SLOWLOG（默认只记录超过 slowlog-log-slower-than 的命令，可在命令行执行 CONFIG SET slowlog-log-slower-than 0 调整）。</div>
          <div v-if="!diag.slowlog.length && !diag.loading" class="lp-empty">暂无慢查询记录</div>
          <div v-else class="rd-diag-list">
            <div v-for="(s, i) in diag.slowlog" :key="i" class="rd-diag-slow">
              <div class="rd-diag-slow-top">
                <span class="mono">#{{ Array.isArray(s) ? s[0] : i }}</span>
                <span class="hint">{{ Array.isArray(s) ? slowlogTime(s[1]) : '' }}</span>
                <span class="hint">耗时 {{ Array.isArray(s) ? (Number(s[2]) / 1000).toFixed(2) + ' ms' : '' }}</span>
              </div>
              <pre class="rd-diag-cmd mono">{{ Array.isArray(s) ? (Array.isArray(s[3]) ? s[3].join(' ') : String(s[3] || '')) : JSON.stringify(s) }}</pre>
            </div>
          </div>
        </template>
        <template v-else-if="diag.tab === 'cluster'">
          <div class="hint">执行 CLUSTER NODES / CLUSTER INFO 查看集群节点与槽位状态{{ diag.cluster ? '' : '（当前连接不是集群模式，可能返回错误）' }}。</div>
          <pre class="rd-diag-pre mono">{{ diag.infoText || '（无 CLUSTER INFO 输出）' }}</pre>
          <pre class="rd-diag-pre mono">{{ diag.nodesText || '（无 CLUSTER NODES 输出）' }}</pre>
        </template>
        <template v-else>
          <div class="hint">输入要删除的 key（每行一个），将在当前数据库 db{{ dbIndex }} 中逐个删除；不可恢复。</div>
          <textarea v-model="diag.keysText" class="tool-textarea mono" style="height: 150px !important; flex: none !important" spellcheck="false" placeholder="user:1001&#10;cache:home:feed"></textarea>
          <div class="sync-actions">
            <button class="btn btn-danger btn-sm" :disabled="diag.deleting" @click="runBatchDelete">{{ diag.deleting ? '删除中…' : '批量删除' }}</button>
            <span class="hint">当前输入 {{ (diag.keysText || '').split(/\r?\n/).filter((s) => s.trim()).length }} 个 key</span>
          </div>
        </template>
      </div>
      <div class="modal-foot">
        <button class="btn btn-primary" @click="diag.open = false">关闭</button>
      </div>
    </div>
  </div>

  <div v-if="newKey" class="modal-mask" @click.self="newKey = null">
    <div class="modal" style="width: 460px">
      <div class="modal-head">
        <h3>新建 Key</h3>
        <button class="btn btn-ghost btn-sm" @click="newKey = null">✕</button>
      </div>
      <div class="modal-body" style="gap: 10px">
        <div class="rd-form-row">
          <label>名称</label>
          <input class="input mono" v-model="newKey.name" placeholder="例如 user:1003" @keydown.enter="submitNewKey" />
        </div>
        <div class="rd-form-row">
          <label>类型</label>
          <div class="rd-type-pick">
            <button v-for="t in NEW_KEY_TYPES" :key="t.value" type="button" class="rd-type-opt" :class="{ active: newKey.type === t.value }" @click="newKey.type = t.value">
              <span class="rd-type" :class="'rd-type-' + t.value">{{ t.short }}</span><span>{{ t.label }}</span>
            </button>
          </div>
        </div>
        <template v-if="newKey.type === 'string'">
          <div class="rd-form-row"><label>值</label><textarea class="input rd-new-textarea" v-model="newKey.value" placeholder="字符串值"></textarea></div>
        </template>
        <template v-else-if="newKey.type === 'hash'">
          <div class="rd-form-row"><label>字段</label><input class="input mono" v-model="newKey.field" placeholder="field" /></div>
          <div class="rd-form-row"><label>值</label><input class="input mono" v-model="newKey.value" placeholder="value" /></div>
        </template>
        <template v-else-if="newKey.type === 'list'">
          <div class="rd-form-row"><label>元素</label><input class="input mono" v-model="newKey.value" placeholder="列表元素" /></div>
        </template>
        <template v-else-if="newKey.type === 'set'">
          <div class="rd-form-row"><label>成员</label><input class="input mono" v-model="newKey.value" placeholder="集合成员" /></div>
        </template>
        <template v-else-if="newKey.type === 'zset'">
          <div class="rd-form-row"><label>成员</label><input class="input mono" v-model="newKey.value" placeholder="member" /></div>
          <div class="rd-form-row"><label>分数</label><input class="input mono" v-model="newKey.score" placeholder="0" /></div>
        </template>
        <template v-else-if="newKey.type === 'stream'">
          <div class="rd-form-row"><label>字段</label><input class="input mono" v-model="newKey.field" placeholder="field" /></div>
          <div class="rd-form-row"><label>值</label><input class="input mono" v-model="newKey.value" placeholder="value" /></div>
        </template>
        <template v-else-if="newKey.type === 'json'">
          <div class="rd-form-row"><label>值</label><textarea class="input rd-new-textarea mono" v-model="newKey.value" placeholder='{"name": "demo", "count": 1}'></textarea></div>
        </template>
        <div class="rd-form-row"><label>TTL</label><input class="input mono" v-model="newKey.ttl" placeholder="过期秒数，留空表示永久" /></div>
        <div v-if="newKey.error" class="err-box" style="margin: 0">{{ newKey.error }}</div>
      </div>
      <div class="modal-foot">
        <button class="btn" @click="newKey = null">取消</button>
        <button class="btn btn-primary" :disabled="newKey.saving" @click="submitNewKey">{{ newKey.saving ? '创建中…' : '创建' }}</button>
      </div>
    </div>
  </div>

  <RedisToolsPanel
    v-if="toolsPanel"
    :conn-id="connId"
    :conn="conn"
    :db="dbIndex"
    :selected-key="selectedKey"
    :keys="keys"
    :pattern="pattern"
    :initial-tab="toolsPanel.tab"
    @close="toolsPanel = null"
    @refresh="loadInfo(); scan(true)"
  />
</template>
