<script setup>
import { computed, onMounted, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { api } from '../api.js'
import { store } from '../store.js'
import { toast, copyText, fmtSize, askText, askConfirm } from '../ui.js'
import { openCtx } from '../store.js'
import DropSelect from './DropSelect.vue'
import JsonTree from './JsonTree.vue'
import PanelResizer from './PanelResizer.vue'
import { usePanelWidth } from '../resize.js'
import { parseImportText, exportApiData } from '../apiFormats.js'
import { settings } from '../settings.js'
import { apiEnvState, activeVars, envNames, persistEnvs, envVarMap, setActiveEnv, addEnv, renameEnv, deleteEnv, setEnvVars, mergeEnvs, envsForBackup } from '../apiEnv.js'
import { downloadBlob, downloadText, fileStamp } from '../exporters.js'

const props = defineProps({ replay: { type: Object, default: null } })
const emit = defineEmits(['replayed'])

const sideW = usePanelWidth('api-side', 260, 180, 520)

const METHODS = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD', 'OPTIONS']
const methodOptions = METHODS.map((m) => ({ label: m, value: m }))
const RAW_TYPE_OPTS = ['text/plain', 'application/json', 'application/xml', 'text/html', 'application/javascript'].map((t) => ({ label: t, value: t }))
const AUTH_OPTS = [
  { v: 'none', label: '无' },
  { v: 'bearer', label: 'Bearer Token' },
  { v: 'basic', label: 'Basic Auth' },
  { v: 'apikey', label: 'API Key' }
]
const COMMON_HEADERS = [
  ['Content-Type', 'application/json'],
  ['Authorization', 'Bearer '],
  ['Accept', 'application/json'],
  ['User-Agent', 'OpsTool/0.2'],
  ['Cookie', ''],
  ['X-Request-Id', ''],
  ['Origin', ''],
  ['Referer', ''],
  ['Accept-Language', 'zh-CN']
]

function blankRequest() {
  return {
    id: null,
    name: '',
    group: '默认',
    tags: [],
    method: 'GET',
    url: '',
    params: [],
    headers: [],
    bodyType: 'none',
    body: '',
    rawContentType: 'text/plain',
    formFields: [],
    auth: { type: 'none', token: '', username: '', password: '', apiKeyName: '', apiKeyValue: '', apiKeyIn: 'header' },
    options: {
      timeoutSec: settings.defaultTimeoutSec || 30,
      followRedirect: settings.followRedirect !== false,
      ignoreSsl: settings.ignoreSsl === true
    }
  }
}

function normalizeRequest(data) {
  const d = data && typeof data === 'object' ? data : {}
  const out = blankRequest()
  out.id = d.id || null
  out.name = String(d.name || '')
  out.group = String(d.group || '默认')
  out.tags = Array.isArray(d.tags) ? d.tags.map(String) : []
  out.method = METHODS.includes(String(d.method || '').toUpperCase()) ? String(d.method).toUpperCase() : 'GET'
  out.url = String(d.url || '')
  out.params = Array.isArray(d.params) ? d.params.map((p) => ({ key: String(p && p.key != null ? p.key : ''), value: String(p && p.value != null ? p.value : ''), enabled: !p || p.enabled !== false })) : []
  out.headers = Array.isArray(d.headers) ? d.headers.map((h) => ({ key: String(h && h.key != null ? h.key : ''), value: String(h && h.value != null ? h.value : ''), enabled: !h || h.enabled !== false })) : []
  out.bodyType = ['none', 'json', 'form-urlencoded', 'form-data', 'raw'].includes(d.bodyType) ? d.bodyType : 'none'
  out.body = String(d.body != null ? d.body : '')
  out.rawContentType = String(d.rawContentType || 'text/plain')
  out.formFields = Array.isArray(d.formFields) ? d.formFields.map((f) => ({ key: String(f && f.key != null ? f.key : ''), value: String(f && f.value != null ? f.value : ''), enabled: !f || f.enabled !== false, fileName: String((f && f.fileName) || ''), fileBase64: String((f && f.fileBase64) || '') })) : []
  const a = d.auth && typeof d.auth === 'object' ? d.auth : {}
  out.auth = {
    type: ['none', 'bearer', 'basic', 'apikey'].includes(a.type) ? a.type : 'none',
    token: String(a.token != null ? a.token : ''),
    username: String(a.username != null ? a.username : ''),
    password: String(a.password != null ? a.password : ''),
    apiKeyName: String(a.apiKeyName != null ? a.apiKeyName : ''),
    apiKeyValue: String(a.apiKeyValue != null ? a.apiKeyValue : ''),
    apiKeyIn: a.apiKeyIn === 'query' ? 'query' : 'header'
  }
  const o = d.options && typeof d.options === 'object' ? d.options : {}
  const t = Number(o.timeoutSec)
  out.options = {
    timeoutSec: Number.isFinite(t) && t > 0 ? Math.min(300, Math.round(t)) : (settings.defaultTimeoutSec || 30),
    followRedirect: o.followRedirect !== undefined ? o.followRedirect !== false : settings.followRedirect !== false,
    ignoreSsl: o.ignoreSsl !== undefined ? o.ignoreSsl === true : settings.ignoreSsl === true
  }
  return out
}

const req = reactive(blankRequest())
const response = ref(null)
const sendError = ref('')
const sending = ref(false)
let controller = null

const sideTab = ref('saved')
const saved = reactive({ groups: ['默认'], items: [] })
const history = ref([])
const sideQ = ref('')
const collapsedGroups = ref((() => {
  try {
    const arr = JSON.parse(localStorage.getItem('ops_api_group_collapsed') || '[]')
    return Array.isArray(arr) ? arr : []
  } catch (e) { return [] }
})())
function persistCollapsed() {
  try { localStorage.setItem('ops_api_group_collapsed', JSON.stringify(collapsedGroups.value)) } catch (e) { /* ignore */ }
}
function isGroupCollapsed(name) {
  return !sideQ.value.trim() && collapsedGroups.value.includes(name)
}
function toggleGroupCollapsed(name) {
  const i = collapsedGroups.value.indexOf(name)
  if (i >= 0) collapsedGroups.value.splice(i, 1)
  else collapsedGroups.value.push(name)
  persistCollapsed()
}
const reqTab = ref('params')
const respTab = ref('body')
const respView = ref('tree')
const respTreeSignal = ref({ v: 0, open: true })
const respSearch = ref('')

/* ---------- 多标签请求页签 ---------- */
const reqTabs = ref([])
const activeTabKey = ref('')
let tabSeq = 1
function tabTitleOf(r) {
  return String((r && (r.name || r.url)) || '新请求').replace(/^https?:\/\//, '').slice(0, 26)
}
function snapshotTab() {
  const t = reqTabs.value.find((x) => x.key === activeTabKey.value)
  if (!t) return
  t.req = normalizeRequest(JSON.parse(JSON.stringify(req)))
  t.title = tabTitleOf(t.req)
  t.response = response.value
  t.sendError = sendError.value
}
const API_TABS_KEY = 'ops_api_tabs_v1'
let apiSaveTimer = null
function persistApiState() {
  try {
    const active = reqTabs.value.find((x) => x.key === activeTabKey.value)
    const tabsData = reqTabs.value.map((t) => {
      const r = t === active ? normalizeRequest(JSON.parse(JSON.stringify(req))) : t.req
      return { key: t.key, title: t === active ? tabTitleOf(r) : t.title, req: r }
    })
    localStorage.setItem(API_TABS_KEY, JSON.stringify({
      tabs: tabsData,
      activeTabKey: activeTabKey.value,
      tabSeq,
      reqTab: reqTab.value
    }))
  } catch (e) { /* ignore */ }
}
function schedulePersistApi() {
  if (apiSaveTimer) clearTimeout(apiSaveTimer)
  apiSaveTimer = setTimeout(persistApiState, 350)
}
watch(
  () => JSON.stringify({ req, tabs: reqTabs.value.map((t) => ({ key: t.key, title: t.title, req: t.req })), active: activeTabKey.value, reqTab: reqTab.value }),
  schedulePersistApi
)
watch([() => req.name, () => req.url, () => activeTabKey.value], () => {
  const t = reqTabs.value.find((x) => x.key === activeTabKey.value)
  if (t) t.title = tabTitleOf(req)
})
function initTabs() {
  if (reqTabs.value.length) return
  try {
    const raw = JSON.parse(localStorage.getItem(API_TABS_KEY) || 'null')
    if (raw && Array.isArray(raw.tabs) && raw.tabs.length) {
      reqTabs.value = raw.tabs.map((t, i) => ({
        key: t.key || ('t' + (i + 1)),
        title: t.title || '新请求',
        req: normalizeRequest(t.req || {}),
        response: null,
        sendError: ''
      }))
      tabSeq = Math.max(Number(raw.tabSeq) || 1, reqTabs.value.length + 1)
      activeTabKey.value = reqTabs.value.some((x) => x.key === raw.activeTabKey) ? raw.activeTabKey : reqTabs.value[0].key
      const cur = reqTabs.value.find((x) => x.key === activeTabKey.value)
      if (cur) Object.assign(req, normalizeRequest(cur.req))
      if (typeof raw.reqTab === 'string' && raw.reqTab) reqTab.value = raw.reqTab
      return
    }
  } catch (e) { /* ignore */ }
  const key = 't' + tabSeq++
  const n = normalizeRequest(JSON.parse(JSON.stringify(req)))
  reqTabs.value.push({ key, title: tabTitleOf(n), req: n, response: null, sendError: '' })
  activeTabKey.value = key
}
function newTab(data, opts = {}) {
  snapshotTab()
  const key = 't' + tabSeq++
  const n = normalizeRequest(data || blankRequest())
  reqTabs.value.push({ key, title: tabTitleOf(n), req: n, response: null, sendError: '' })
  activeTabKey.value = key
  Object.assign(req, n)
  response.value = null
  sendError.value = ''
  reqTab.value = 'params'
  if (!opts.silent) toast('已新建请求页签', 'success')
}
function switchTab(key) {
  if (key === activeTabKey.value) return
  snapshotTab()
  const t = reqTabs.value.find((x) => x.key === key)
  if (!t) return
  activeTabKey.value = key
  Object.assign(req, normalizeRequest(t.req))
  response.value = t.response || null
  sendError.value = t.sendError || ''
  respTab.value = 'body'
}
function closeTab(key) {
  const idx = reqTabs.value.findIndex((x) => x.key === key)
  if (idx < 0) return
  const wasActive = key === activeTabKey.value
  reqTabs.value.splice(idx, 1)
  if (!reqTabs.value.length) {
    const k = 't' + tabSeq++
    const n = normalizeRequest(blankRequest())
    reqTabs.value.push({ key: k, title: '新请求', req: n, response: null, sendError: '' })
    activeTabKey.value = k
    Object.assign(req, n)
    response.value = null
    sendError.value = ''
    return
  }
  if (wasActive) {
    const next = reqTabs.value[Math.min(idx, reqTabs.value.length - 1)]
    activeTabKey.value = next.key
    Object.assign(req, normalizeRequest(next.req))
    response.value = next.response || null
    sendError.value = next.sendError || ''
  }
}

/* ---------- Cookie 管理（按 host 保存，来自响应 Set-Cookie，可手动编辑） ---------- */
const cookies = reactive({})
try { Object.assign(cookies, JSON.parse(localStorage.getItem('ops_api_cookies') || '{}')) } catch (e) { /* ignore */ }
const cookieModal = reactive({ open: false, host: '', text: '' })
function persistCookies() {
  try { localStorage.setItem('ops_api_cookies', JSON.stringify(cookies)) } catch (e) { /* ignore */ }
}
function hostOfUrl(u) {
  const m = /^https?:\/\/([^/?#]+)/i.exec(String(u || '').trim())
  return m ? m[1].toLowerCase() : ''
}
function cookieHeaderFor(url) {
  const h = hostOfUrl(url)
  return h && cookies[h] ? cookies[h] : ''
}
function collectResponseCookies(resp, url) {
  if (!resp || !resp.ok) return
  const host = hostOfUrl(url)
  if (!host) return
  const list = (resp.headers || []).filter((h) => h && String(h.name || '').toLowerCase() === 'set-cookie')
  if (!list.length) return
  const jar = {}
  for (const part of String(cookies[host] || '').split(';')) {
    const i = part.indexOf('=')
    if (i > 0) jar[part.slice(0, i).trim()] = part.slice(i + 1).trim()
  }
  for (const h of list) {
    const pair = String(h.value || '').split(';')[0]
    const i = pair.indexOf('=')
    if (i > 0) jar[pair.slice(0, i).trim()] = pair.slice(i + 1).trim()
  }
  cookies[host] = Object.entries(jar).map(([k, v]) => k + '=' + v).join('; ')
  persistCookies()
}
function openCookieModal() {
  const host = hostOfUrl(req.url)
  cookieModal.host = host
  cookieModal.text = host ? (cookies[host] || '') : ''
  cookieModal.open = true
}
function saveCookieModal() {
  const host = cookieModal.host || hostOfUrl(req.url)
  if (!host) {
    toast('当前 URL 没有有效的主机名（请填写 http(s)://host/...）', 'info')
    return
  }
  const text = String(cookieModal.text || '').trim()
  if (text) cookies[host] = text
  else delete cookies[host]
  persistCookies()
  cookieModal.open = false
  toast('Cookie 已保存', 'success')
}
function deleteCookieHost(host) {
  delete cookies[host]
  persistCookies()
  if (cookieModal.host === host) cookieModal.text = ''
}

const varModal = ref(false)
const vars = activeVars
const saveModal = reactive({ open: false, isNew: true, name: '', group: '默认', tagsText: '' })
const curlModal = reactive({ open: false, text: '' })
const optModal = ref(false)
const saveBusy = ref(false)
const fileInput = ref(null)
const importing = ref(false)
const importTargetGroup = ref('')
const importPreview = reactive({ open: false, label: '', filename: '', target: '', mode: 'skip', groups: [], items: [], busy: false })
function importKeyOf(group, name, req) {
  const r = req || {}
  return (group || '默认') + '|' + (name || '') + '|' + String(r.method || '').toUpperCase() + '|' + String(r.url || '').trim()
}
const importConflictCount = computed(() => {
  if (!importPreview.items.length) return 0
  const existing = new Set((saved.items || []).map((it) => importKeyOf(it.group || '默认', it.name, it.request)))
  let n = 0
  for (const it of importPreview.items) {
    if (existing.has(importKeyOf(it.group || '默认', it.name, it.request))) n++
  }
  return n
})

function persistVars() {
  persistEnvs()
}
const varsMap = computed(() => {
  const m = new Map()
  for (const [k, v] of Object.entries(envVarMap())) m.set(k, v)
  return m
})

function loadRequest(data) {
  const n = normalizeRequest(data)
  Object.assign(req, n)
  response.value = null
  sendError.value = ''
}
function newRequest() {
  newTab(blankRequest(), { silent: true })
  sideTab.value = 'saved'
  toast('已新建请求页签', 'success')
}

async function loadSaved() {
  try {
    const res = await api.get('/api/api-request/saved')
    saved.groups = res.groups && res.groups.length ? res.groups : ['默认']
    saved.items = res.items || []
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}
async function loadHistory() {
  try {
    history.value = (await api.get('/api/api-request/history')) || []
  } catch (e) { /* ignore */ }
}
function onApiKeydown(e) {
  const activeHere = store.page === 'test' && store.testTab === 'api'
  const mod = e.ctrlKey || e.metaKey
  if (activeHere && mod && !e.altKey && !e.shiftKey) {
    if (e.key === 't' || e.key === 'T') {
      e.preventDefault()
      newTab()
      return
    }
    if (e.key === 'w' || e.key === 'W') {
      e.preventDefault()
      if (reqTabs.value.length) closeTab(activeTabKey.value)
      return
    }
    if (e.key === 'e' || e.key === 'E') {
      e.preventDefault()
      const names = envNames.value || []
      if (names.length) {
        const cur = apiEnvState.active
        const idx = names.indexOf(cur)
        const next = names[(idx + 1) % names.length]
        setActiveEnv(next)
        toast('当前环境：' + next, 'success')
      }
      return
    }
  }
  if (mod && !e.altKey && !e.shiftKey) {
    if (e.key === 'Enter') {
      e.preventDefault()
      if (!sending.value) sendRequest()
      return
    }
    if (e.key === 's' || e.key === 'S') {
      e.preventDefault()
      if (saveModal.open) submitSave()
      else saveDirect()
      return
    }
  }
  if (e.key === 'Escape') {
    if (cookieModal.open) cookieModal.open = false
    else if (importPreview.open) importPreview.open = false
    else if (saveModal.open) saveModal.open = false
    else if (curlModal.open) curlModal.open = false
    else if (varModal.value) closeVarModal()
    else if (optModal.value) optModal.value = false
  }
}

watch(() => store.apiPendingSaved, (p) => {
  if (!p || !p.item) return
  const it = p.item
  store.apiPendingSaved = null
  newTab({ ...(it.request || {}), id: it.id, name: it.name, group: it.group, tags: it.tags || [] }, { silent: true })
  sideTab.value = 'saved'
  reqTab.value = 'params'
  toast('已载入接口：' + it.name, 'success')
}, { immediate: true })

onMounted(async () => {
  initTabs()
  window.addEventListener('keydown', onApiKeydown)
  window.addEventListener('ops-api-saved-changed', loadSaved)
  await Promise.all([loadSaved(), loadHistory()])
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onApiKeydown)
  window.removeEventListener('ops-api-saved-changed', loadSaved)
  if (controller) controller.abort()
  if (apiSaveTimer) { clearTimeout(apiSaveTimer); apiSaveTimer = null }
  persistApiState()
})

// 从抓包记录 / 其他入口回填请求
watch(() => props.replay, (v) => {
  if (!v) return
  loadRequest({ ...blankRequest(), ...v })
  snapshotTab()
  reqTab.value = 'params'
  sideTab.value = 'saved'
  toast('已回填请求，可修改后发送', 'success')
  emit('replayed')
}, { immediate: true })

const savedTree = computed(() => {
  const q = sideQ.value.trim().toLowerCase()
  const allItems = saved.items || []
  const match = (it) => {
    if (!q) return true
    const r = it.request || {}
    return [it.name, it.group, (it.tags || []).join(' '), r.url, r.method].join(' ').toLowerCase().includes(q)
  }
  const filtered = allItems.filter(match)
  const names = saved.groups.length ? [...saved.groups] : ['默认']
  const tree = names.map((g) => ({ name: g, custom: g !== '默认', items: filtered.filter((it) => (it.group || '默认') === g) }))
  const def = tree.find((g) => g.name === '默认')
  for (const it of filtered) {
    if (def && !names.includes(it.group || '默认')) def.items.push(it)
  }
  if (q) return tree.filter((g) => g.items.length)
  return tree
})
const historyStatus = ref('全部')
const historyTime = ref('全部')
const historyStatusOpts = ['全部', '2xx', '3xx', '4xx', '5xx', 'ERR'].map((v) => ({ label: v === '全部' ? '全部状态' : v, value: v }))
const historyTimeOpts = [
  { label: '全部时间', value: '全部' },
  { label: '近 1 小时', value: '1h' },
  { label: '近 24 小时', value: '24h' },
  { label: '近 7 天', value: '7d' }
]
const historyFiltered = computed(() => {
  const q = sideQ.value.trim().toLowerCase()
  const now = Date.now()
  const span = historyTime.value === '1h' ? 3600 * 1000 : historyTime.value === '24h' ? 24 * 3600 * 1000 : historyTime.value === '7d' ? 7 * 24 * 3600 * 1000 : 0
  return history.value.filter((h) => {
    if (historyStatus.value !== '全部') {
      const code = Number(h.status || 0)
      if (historyStatus.value === 'ERR') {
        if (h.ok !== false && code !== 0) return false
      } else {
        const want = Number(historyStatus.value.charAt(0))
        if (!code || Math.floor(code / 100) !== want) return false
      }
    }
    if (span && h.at && now - Number(h.at) > span) return false
    if (!q) return true
    return [h.method, h.url, String(h.status || '')].join(' ').toLowerCase().includes(q)
  })
})
const saveGroupOptions = computed(() => [...saved.groups.map((g) => ({ label: g, value: g })), { label: '＋ 新建目录…', value: '__new__' }])

/* ---------- URL <-> Params sync ---------- */
function parseQueryParams(rawUrl) {
  const s = String(rawUrl || '')
  const qi = s.indexOf('?')
  if (qi < 0) return []
  const hi = s.indexOf('#', qi)
  const qs = s.slice(qi + 1, hi >= 0 ? hi : s.length)
  if (!qs) return []
  const rows = []
  for (const part of qs.split('&')) {
    if (!part) continue
    const i = part.indexOf('=')
    const rk = i < 0 ? part : part.slice(0, i)
    const rv = i < 0 ? '' : part.slice(i + 1)
    let k = rk
    let v = rv
    try { k = decodeURIComponent(rk.replace(/\+/g, ' ')) } catch (e) { /* ignore */ }
    try { v = decodeURIComponent(rv.replace(/\+/g, ' ')) } catch (e) { /* ignore */ }
    rows.push({ key: k, value: v, enabled: true })
  }
  return rows
}
function syncParamsFromUrl() {
  req.params = parseQueryParams(req.url)
}
function rebuildUrlFromParams() {
  const raw = String(req.url || '')
  const hi = raw.indexOf('#')
  const hash = hi >= 0 ? raw.slice(hi) : ''
  const beforeHash = hi >= 0 ? raw.slice(0, hi) : raw
  const qi = beforeHash.indexOf('?')
  const base = qi >= 0 ? beforeHash.slice(0, qi) : beforeHash
  const qs = req.params
    .filter((p) => p.enabled && String(p.key || '').trim() !== '')
    .map((p) => encodeURIComponent(String(p.key).trim()) + '=' + encodeURIComponent(String(p.value != null ? p.value : '')))
    .join('&')
  req.url = base + (qs ? '?' + qs : '') + hash
}
function addParam() {
  req.params.push({ key: '', value: '', enabled: true })
}
function removeParam(i) {
  req.params.splice(i, 1)
  rebuildUrlFromParams()
}

/* ---------- Headers / form fields ---------- */
function addHeader(key = '', value = '') {
  req.headers.push({ key, value, enabled: true })
}
function removeHeader(i) {
  req.headers.splice(i, 1)
}
function openCommonHeaders(ev) {
  const existing = new Set(req.headers.map((h) => String(h.key || '').trim().toLowerCase()))
  const items = COMMON_HEADERS.filter(([k]) => !existing.has(k.toLowerCase())).map(([k, v]) => ({
    label: k,
    icon: '＋',
    action: () => addHeader(k, v)
  }))
  if (!items.length) {
    toast('常用请求头都已添加', 'info')
    return
  }
  openCtx(ev, items)
}
function addFormField() {
  req.formFields.push({ key: '', value: '', enabled: true })
}
function removeFormField(i) {
  req.formFields.splice(i, 1)
}
function onPickFormFile(f, ev) {
  const file = ev.target && ev.target.files && ev.target.files[0]
  if (!file) return
  if (file.size > 20 * 1024 * 1024) {
    toast('文件过大（超过 20MB）', 'error', 4000)
    ev.target.value = ''
    return
  }
  const reader = new FileReader()
  reader.onload = () => {
    const s = String(reader.result || '')
    const idx = s.indexOf(',')
    f.fileBase64 = idx >= 0 ? s.slice(idx + 1) : ''
    f.fileName = file.name
    if (!String(f.key || '').trim()) f.key = file.name.replace(/\.[^.]+$/, '')
    if (!String(f.value || '').trim()) f.value = file.name
    toast('已选择文件：' + file.name, 'success')
  }
  reader.readAsDataURL(file)
  ev.target.value = ''
}
function clearFormFile(f) {
  f.fileName = ''
  f.fileBase64 = ''
}
function setBodyType(t) {
  req.bodyType = t
  if (t === 'json' && !String(req.body || '').trim()) {
    req.body = '{\n  \n}'
  }
  if ((t === 'form-urlencoded' || t === 'form-data') && !req.formFields.length) {
    req.formFields.push({ key: '', value: '', enabled: true })
  }
}
function formatBodyJson() {
  const s = String(req.body || '').trim()
  if (!s) return
  try {
    req.body = JSON.stringify(JSON.parse(s), null, 2)
    toast('已格式化 JSON', 'success')
  } catch (e) {
    toast('JSON 格式错误：' + e.message, 'error', 4000)
  }
}

/* ---------- Variables ---------- */
function resolveString(str, missing) {
  return String(str != null ? str : '').replace(/\{\{\s*([^{}\s]+)\s*\}\}/g, (m, k) => {
    if (varsMap.value.has(k)) return varsMap.value.get(k)
    missing.add(k)
    return m
  })
}
function addVar() {
  const env = apiEnvState.environments.find((e) => e.name === apiEnvState.active) || apiEnvState.environments[0]
  env.vars.push({ key: '', value: '' })
}
function removeVar(i) {
  const env = apiEnvState.environments.find((e) => e.name === apiEnvState.active) || apiEnvState.environments[0]
  env.vars.splice(i, 1)
  persistEnvs()
}
function closeVarModal() {
  const env = apiEnvState.environments.find((e) => e.name === apiEnvState.active) || apiEnvState.environments[0]
  env.vars = env.vars.filter((v) => String(v.key || '').trim() !== '')
  persistEnvs()
  varModal.value = false
}
async function newEnvPrompt() {
  const name = await askText('新建环境', '', '环境名称，如 dev / test / prod')
  const n = String(name || '').trim()
  if (!n) return
  const r = addEnv(n)
  if (!r.ok) { toast(r.error, 'error', 3000); return }
  toast('已新建并切换到环境：' + n, 'success')
}
async function renameEnvPrompt() {
  const cur = apiEnvState.active
  const name = await askText('重命名环境', cur, '环境名称')
  const n = String(name || '').trim()
  if (!n || n === cur) return
  const r = renameEnv(cur, n)
  if (!r.ok) { toast(r.error, 'error', 3000); return }
  toast('环境已重命名', 'success')
}
async function removeEnvPrompt() {
  const cur = apiEnvState.active
  if (!(await askConfirm(`确定删除环境「${cur}」吗？环境内的变量会一起删除。`, '删除环境'))) return
  const r = deleteEnv(cur)
  if (!r.ok) { toast(r.error, 'error', 3000); return }
  toast('环境已删除', 'success')
}

/* ---------- Send ---------- */
function buildPayload() {
  const missing = new Set()
  const r = (s) => resolveString(s, missing)
  const resolvedUrl = r(req.url).trim()
  const headers = req.headers
    .filter((h) => h.enabled && String(h.key || '').trim() !== '')
    .map((h) => ({ key: String(h.key).trim(), value: r(h.value), enabled: true }))
  // 自动附带当前 host 已保存的 Cookie（用户手动填了 Cookie 请求头时不再追加）
  const jarCookie = cookieHeaderFor(resolvedUrl)
  if (jarCookie && !headers.some((h) => h.key.toLowerCase() === 'cookie')) {
    headers.push({ key: 'Cookie', value: jarCookie, enabled: true })
  }
  const payload = {
    method: req.method,
    url: resolvedUrl,
    headers,
    bodyType: req.bodyType,
    body: r(req.body),
    rawContentType: req.rawContentType,
    formFields: req.formFields
      .filter((f) => f.enabled && String(f.key || '').trim() !== '')
      .map((f) => ({ key: String(f.key).trim(), value: r(f.value), enabled: true, fileName: f.fileName || '', fileBase64: f.fileBase64 || '' })),
    auth: {
      ...req.auth,
      token: r(req.auth.token),
      username: r(req.auth.username),
      password: r(req.auth.password),
      apiKeyName: r(req.auth.apiKeyName),
      apiKeyValue: r(req.auth.apiKeyValue)
    },
    options: { ...req.options, proxy: settings.proxyUrl || '' }
  }
  return { payload, missing: [...missing] }
}
async function sendRequest() {
  if (sending.value) return
  if (!String(req.url || '').trim()) {
    toast('请输入请求 URL', 'error')
    return
  }
  const { payload, missing } = buildPayload()
  if (missing.length) {
    toast('存在未定义的变量：' + missing.join(', ') + '（请在「变量」中配置）', 'error', 5000)
    return
  }
  sending.value = true
  response.value = null
  sendError.value = ''
  respTab.value = 'body'
  respView.value = 'tree'
  respSearch.value = ''
  controller = new AbortController()
  try {
    const res = await api.post('/api/api-request/send', payload, { signal: controller.signal })
    response.value = res
    if (res && res.ok) {
      collectResponseCookies(res, payload.url)
      toast('请求完成 · ' + res.status + ' ' + res.statusText + ' · ' + res.durationMs + ' ms', 'success')
    } else {
      sendError.value = (res && res.error) || '请求失败'
      toast('请求失败：' + sendError.value, 'error', 5000)
    }
    loadHistory()
  } catch (e) {
    if (e && e.name === 'AbortError') {
      sendError.value = '请求已取消'
      toast('请求已取消', 'info')
      loadHistory()
    } else {
      sendError.value = (e && e.message) || '请求失败'
      toast(sendError.value, 'error', 5000)
    }
  } finally {
    sending.value = false
    controller = null
    snapshotTab()
  }
}
function downloadResponse() {
  const r = response.value
  if (!r || !r.ok) return
  const ct = String(r.contentType || '').split(';')[0].trim().toLowerCase()
  let ext = 'txt'
  if (ct.includes('json')) ext = 'json'
  else if (ct.includes('html')) ext = 'html'
  else if (ct.includes('xml')) ext = 'xml'
  else if (ct.includes('javascript')) ext = 'js'
  else if (ct.includes('csv')) ext = 'csv'
  else if (ct.includes('png')) ext = 'png'
  else if (ct.includes('jpeg') || ct.includes('jpg')) ext = 'jpg'
  else if (ct.includes('pdf')) ext = 'pdf'
  const name = `response-${fileStamp()}.${ext}`
  try {
    if (r.bodyEncoding === 'base64') {
      const bin = atob(r.body || '')
      const arr = new Uint8Array(bin.length)
      for (let i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i)
      downloadBlob(name, new Blob([arr], { type: ct || 'application/octet-stream' }))
    } else {
      downloadText(name, r.body || '', (ct || 'text/plain') + ';charset=utf-8')
    }
    toast('已下载响应：' + name, 'success', 3000)
  } catch (e) {
    toast(e.message || '下载失败', 'error', 4000)
  }
}
function escHtml(s) {
  return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}
function escReg(s) {
  return String(s).replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}
const respMatchCount = computed(() => {
  const kw = respSearch.value.trim()
  const r = response.value
  if (!kw || !r || !r.body || r.bodyEncoding === 'base64') return 0
  try {
    const m = String(r.body).match(new RegExp(escReg(kw), 'gi'))
    return m ? m.length : 0
  } catch (e) {
    return 0
  }
})
const respHighlighted = computed(() => {
  const kw = respSearch.value.trim()
  const r = response.value
  if (!kw || !r || !r.body || r.bodyEncoding === 'base64') return ''
  const safeKw = escHtml(kw)
  try {
    return escHtml(r.body).replace(new RegExp(escReg(safeKw), 'gi'), (m) => '<mark class="cap-hl">' + m + '</mark>')
  } catch (e) {
    return escHtml(r.body)
  }
})
function cancelSend() {
  if (controller) controller.abort()
}
const respJson = computed(() => {
  const r = response.value
  if (!r || !r.ok || r.bodyEncoding !== 'utf8' || !r.body) return null
  const ct = String(r.contentType || '').toLowerCase()
  if (!ct.includes('json') && !/^\s*[\[{]/.test(r.body)) return null
  try { return JSON.parse(r.body) } catch (e) { return null }
})

/* ---------- Saved requests ---------- */
function requestSnapshot() {
  return JSON.parse(JSON.stringify({
    method: req.method,
    url: req.url,
    params: req.params,
    headers: req.headers,
    bodyType: req.bodyType,
    body: req.body,
    rawContentType: req.rawContentType,
    formFields: req.formFields,
    auth: req.auth,
    options: req.options
  }))
}
function openSavedItem(it) {
  loadRequest({ ...(it.request || {}), id: it.id, name: it.name, group: it.group, tags: it.tags || [] })
  snapshotTab()
  reqTab.value = 'params'
  toast('已载入接口：' + it.name, 'success')
}
function openSaveModal(asNew = false) {
  saveModal.isNew = asNew || !req.id
  const fallback = (req.method + ' ' + String(req.url || '').replace(/^https?:\/\//, '')).trim()
  saveModal.name = req.name || (String(req.url || '').trim() ? fallback.slice(0, 60) : '新接口')
  saveModal.group = req.group || saved.groups[0] || '默认'
  saveModal.tagsText = (req.tags || []).join(', ')
  saveModal.open = true
}
/* 页面内名称输入 + Ctrl+S 直接保存，不弹窗 */
async function saveDirect() {
  if (saveBusy.value) return
  const fallback = (req.method + ' ' + String(req.url || '').replace(/^https?:\/\//, '')).trim()
  const name = String(req.name || '').trim() || (String(req.url || '').trim() ? fallback.slice(0, 60) : '新接口')
  req.name = name
  saveBusy.value = true
  try {
    const wasNew = !req.id
    const body = {
      name,
      group: req.group || saved.groups[0] || '默认',
      tags: Array.isArray(req.tags) ? req.tags : [],
      request: requestSnapshot()
    }
    let savedItem
    if (!wasNew && req.id) savedItem = await api.put('/api/api-request/saved/' + req.id, body)
    else savedItem = await api.post('/api/api-request/saved', body)
    req.id = savedItem.id
    req.name = savedItem.name
    req.group = savedItem.group
    req.tags = savedItem.tags || []
    snapshotTab()
    await loadSaved()
    toast((wasNew ? '已保存接口：' : '已更新接口：') + savedItem.name, 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    saveBusy.value = false
  }
}
async function onSaveGroupPick(v) {
  if (v === '__new__') {
    const name = await askText('新建目录', '', '目录名称，如 用户中心 / 订单')
    const t = String(name || '').trim()
    if (t) {
      if (!saved.groups.includes(t)) saved.groups.push(t)
      saveModal.group = t
    }
    return
  }
  saveModal.group = v
}
async function submitSave() {
  if (saveBusy.value) return
  const name = saveModal.name.trim()
  if (!name) {
    toast('请输入接口名称', 'info')
    return
  }
  saveBusy.value = true
  try {
    const wasNew = saveModal.isNew || !req.id
    const tags = saveModal.tagsText.split(/[,，\s]+/).map((x) => x.trim()).filter(Boolean)
    const body = { name, group: saveModal.group || '默认', tags, request: requestSnapshot() }
    let savedItem
    if (!wasNew && req.id) savedItem = await api.put('/api/api-request/saved/' + req.id, body)
    else savedItem = await api.post('/api/api-request/saved', body)
    req.id = savedItem.id
    req.name = savedItem.name
    req.group = savedItem.group
    req.tags = savedItem.tags || []
    snapshotTab()
    saveModal.open = false
    await loadSaved()
    toast((wasNew ? '已保存接口：' : '已更新接口：') + savedItem.name, 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    saveBusy.value = false
  }
}
function newRequestInGroup(g) {
  const b = blankRequest()
  if (g) b.group = g
  newTab(b, { silent: true })
  sideTab.value = 'saved'
  toast(g && g !== '默认' ? '已在目录「' + g + '」新建请求' : '已新建请求', 'success')
}
function savedAreaCtx(ev) {
  openCtx(ev, [
    { label: '新建接口', icon: '＋', action: () => newRequestInGroup('默认') },
    { label: '新建目录…', icon: '📁', action: () => promptNewGroup() },
    { sep: true },
    { label: '刷新接口列表', icon: '⟳', action: () => loadSaved().then(() => toast('已刷新接口列表', 'success')).catch(() => {}) }
  ])
}
function folderImportMenu(g) {
  return [
    { label: '导入文件…（自动识别格式）', icon: '📂', action: () => pickImportFile(g.name) },
    { label: '从 URL 导入（Swagger / OpenAPI）', icon: '🌐', action: () => importFromUrl(g.name) }
  ]
}
function folderCtx(ev, g) {
  const items = [
    { label: '在此目录新建接口', icon: '＋', action: () => newRequestInGroup(g.name) },
    { label: '新建目录…', icon: '📁', action: () => promptNewGroup() },
    { sep: true },
    { label: '导入接口到此目录', icon: '📥', submenu: folderImportMenu(g) },
    { label: '导出此目录', icon: '📤', submenu: exportFormatMenu(() => folderItems(g.name), g.name) }
  ]
  if (g.custom) {
    items.push({ sep: true })
    items.push({ label: '重命名目录…', icon: '✎', action: () => renameGroupPrompt(g) })
    items.push({ label: '删除目录', icon: '✕', cls: 'danger', action: () => removeGroupPrompt(g) })
  }
  openCtx(ev, items)
}
function folderPlusMenu(ev, g) {
  const rect = ev.currentTarget ? ev.currentTarget.getBoundingClientRect() : null
  openCtx(ev, [
    { label: '新建接口', icon: '＋', action: () => newRequestInGroup(g.name) },
    { label: '新建目录…', icon: '📁', action: () => promptNewGroup() }
  ], rect ? { anchorRect: rect } : {})
}
function folderMoreMenu(ev, g) {
  const rect = ev.currentTarget ? ev.currentTarget.getBoundingClientRect() : null
  const items = [
    { label: '在此目录新建接口', icon: '＋', action: () => newRequestInGroup(g.name) },
    { label: '新建目录…', icon: '📁', action: () => promptNewGroup() },
    { sep: true },
    { label: '导入接口到此目录', icon: '📥', submenu: folderImportMenu(g) },
    { label: '导出此目录', icon: '📤', submenu: exportFormatMenu(() => folderItems(g.name), g.name) },
    { sep: true },
    { label: '刷新接口列表', icon: '⟳', action: () => loadSaved().then(() => toast('已刷新接口列表', 'success')).catch(() => {}) }
  ]
  if (g.custom) {
    items.push({ sep: true })
    items.push({ label: '重命名目录…', icon: '✎', action: () => renameGroupPrompt(g) })
    items.push({ label: '删除目录', icon: '✕', cls: 'danger', action: () => removeGroupPrompt(g) })
  }
  openCtx(ev, items, rect ? { anchorRect: rect } : {})
}
async function promptNewGroup() {
  const name = await askText('新建目录', '', '目录名称，如 用户中心 / 订单')
  const n = String(name || '').trim()
  if (!n) return
  try {
    const res = await api.post('/api/api-request/groups', { name: n })
    saved.groups = (res && res.groups) || saved.groups
    saved.items = (res && res.items) || saved.items
    toast('已新建目录：' + n, 'success')
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}
async function renameGroupPrompt(g) {
  const name = await askText('重命名目录', g.name, '目录名称')
  const n = String(name || '').trim()
  if (!n || n === g.name) return
  try {
    const res = await api.put('/api/api-request/groups/' + encodeURIComponent(g.name), { name: n })
    saved.groups = (res && res.groups) || saved.groups
    saved.items = (res && res.items) || saved.items
    const ci = collapsedGroups.value.indexOf(g.name)
    if (ci >= 0) {
      collapsedGroups.value.splice(ci, 1, n)
      persistCollapsed()
    }
    if (req.group === g.name) req.group = n
    if (saveModal.group === g.name) saveModal.group = n
    toast('目录已重命名', 'success')
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}
async function removeGroupPrompt(g) {
  if (!(await askConfirm(`确定删除目录「${g.name}」吗？目录内的接口会移动到「默认」目录。`, '删除目录'))) return
  try {
    const res = await api.del('/api/api-request/groups/' + encodeURIComponent(g.name))
    saved.groups = (res && res.groups) || saved.groups
    saved.items = (res && res.items) || saved.items
    if (req.group === g.name) req.group = '默认'
    if (saveModal.group === g.name) saveModal.group = '默认'
    toast('目录已删除', 'success')
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}
async function moveSavedToGroup(it, gname) {
  if ((it.group || '默认') === gname) return
  try {
    await api.put('/api/api-request/saved/' + it.id, { name: it.name, group: gname, tags: it.tags || [], request: it.request || {} })
    await loadSaved()
    if (req.id === it.id) req.group = gname
    toast(`已将「${it.name}」移动到「${gname}」`, 'success')
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}
async function moveSavedToNewGroup(it) {
  const name = await askText('新建目录并移入', '', '目录名称，如 用户中心 / 订单')
  const n = String(name || '').trim()
  if (!n) return
  try {
    await api.post('/api/api-request/groups', { name: n })
    await moveSavedToGroup(it, n)
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}
function savedCtx(ev, it) {
  const cur = it.group || '默认'
  const moves = saved.groups.map((g) => ({
    label: (cur === g ? '✓ ' : '') + g,
    action: () => moveSavedToGroup(it, g),
    disabled: cur === g
  }))
  moves.push({ label: '新建目录并移入…', icon: '＋', action: () => moveSavedToNewGroup(it) })
  openCtx(ev, [
    { label: '打开', icon: '▶', cls: 'load', action: () => openSavedItem(it) },
    { label: '重命名接口', icon: '✎', action: () => renameSaved(it) },
    { label: '复制接口', icon: '⧉', action: () => duplicateSaved(it) },
    { label: '移动到目录', icon: '📁', submenu: moves },
    { label: '导出此接口', icon: '📤', submenu: exportFormatMenu(() => [it], it.name) },
    { sep: true },
    { label: '删除接口', icon: '✕', cls: 'danger', action: () => deleteSaved(it) }
  ])
}
async function renameSaved(it) {
  const name = await askText('重命名接口', it.name, '接口名称')
  const n = String(name || '').trim()
  if (!n || n === it.name) return
  try {
    await api.put('/api/api-request/saved/' + it.id, { name: n, group: it.group, tags: it.tags || [], request: it.request || {} })
    await loadSaved()
    if (req.id === it.id) req.name = n
    toast('已重命名接口', 'success')
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}
async function duplicateSaved(it) {
  try {
    const copy = await api.post('/api/api-request/saved', { name: it.name + ' 副本', group: it.group, tags: it.tags || [], request: it.request || {} })
    await loadSaved()
    toast('已复制接口：' + copy.name, 'success')
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}
async function deleteSaved(it) {
  if (!(await askConfirm(`确定删除接口「${it.name}」吗？`, '删除接口'))) return
  try {
    await api.del('/api/api-request/saved/' + it.id)
    if (req.id === it.id) {
      req.id = null
      req.name = ''
    }
    await loadSaved()
    toast('已删除接口', 'success')
  } catch (e) {
    toast(e.message, 'error', 4000)
  }
}

/* ---------- History ---------- */
function openHistoryItem(h) {
  loadRequest(h.request || {})
  snapshotTab()
  reqTab.value = 'params'
  toast('已回填历史请求', 'success')
}
function openHistoryInNewTab(h) {
  newTab({ ...blankRequest(), ...(h.request || {}) }, { silent: true })
  sideTab.value = 'history'
  toast('已在新页签打开历史请求', 'success')
}
function historyCtx(ev, h) {
  openCtx(ev, [
    { label: '在当前页签打开', icon: '▶', action: () => openHistoryItem(h) },
    { label: '在新页签中重放', icon: '↻', action: () => openHistoryInNewTab(h) },
    { sep: true },
    { label: '删除这条历史', icon: '✕', cls: 'danger', action: () => removeHistory(h.id) }
  ])
}
async function removeHistory(id) {
  try {
    await api.del('/api/api-request/history/' + id)
    history.value = history.value.filter((x) => x.id !== id)
  } catch (e) {
    toast(e.message, 'error', 3000)
  }
}
async function clearHistory() {
  if (!history.value.length) return
  if (!(await askConfirm('确定清空所有请求历史吗？', '清空历史'))) return
  try {
    await api.del('/api/api-request/history')
    history.value = []
    toast('历史已清空', 'success')
  } catch (e) {
    toast(e.message, 'error', 3000)
  }
}
function timeOnly(ms) {
  if (!ms) return ''
  const d = new Date(Number(ms))
  const p = (x) => String(x).padStart(2, '0')
  return p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + p(d.getHours()) + ':' + p(d.getMinutes())
}
function respStatusClass(code) {
  const n = Number(code || 0)
  if (!n) return 'bad'
  if (n >= 500) return 'bad'
  if (n >= 400) return 'warn'
  if (n >= 300) return 'info'
  return 'ok'
}

/* ---------- cURL ---------- */
function shellQuote(s) {
  return "'" + String(s == null ? '' : s).replace(/'/g, "'\\''") + "'"
}
function buildCurl() {
  const parts = ['curl']
  if (req.method !== 'GET') parts.push('-X ' + req.method)
  parts.push(shellQuote(req.url || ''))
  for (const h of req.headers) {
    if (h.enabled && String(h.key || '').trim()) parts.push('-H ' + shellQuote(h.key.trim() + ': ' + (h.value || '')))
  }
  const a = req.auth
  if (a.type === 'bearer' && a.token) parts.push('-H ' + shellQuote('Authorization: Bearer ' + a.token))
  if (a.type === 'basic') parts.push('-u ' + shellQuote(a.username + ':' + a.password))
  if (req.bodyType === 'json' || req.bodyType === 'raw') {
    if (req.body) parts.push('--data-raw ' + shellQuote(req.body))
  } else if (req.bodyType === 'form-urlencoded') {
    for (const f of req.formFields) {
      if (f.enabled && String(f.key || '').trim()) parts.push('--data-urlencode ' + shellQuote(f.key.trim() + '=' + (f.value || '')))
    }
  }
  return parts.join(' \\\n  ')
}
function copyCurl() {
  if (!String(req.url || '').trim()) {
    toast('请先填写请求 URL', 'info')
    return
  }
  copyText(buildCurl(), 'cURL 命令')
}
function openCurlImport() {
  curlModal.text = ''
  curlModal.open = true
}
function parseCurl(text) {
  let s = String(text || '').trim()
  if (!s) throw new Error('请粘贴 cURL 命令')
  s = s.replace(/\\\r?\n/g, ' ')
  const tokens = []
  let cur = ''
  let q = null
  for (let i = 0; i < s.length; i++) {
    const ch = s[i]
    if (q) {
      if (ch === q) q = null
      else if (ch === '\\' && q === '"' && i + 1 < s.length) cur += s[++i]
      else cur += ch
    } else if (ch === '"' || ch === "'") q = ch
    else if (/\s/.test(ch)) {
      if (cur) {
        tokens.push(cur)
        cur = ''
      }
    } else cur += ch
  }
  if (cur) tokens.push(cur)
  if (!tokens.length) throw new Error('不是有效的 cURL 命令')
  if (/^curl(\.exe)?$/i.test(tokens[0])) tokens.shift()
  else if (tokens[0] === '$' && /^curl/i.test(tokens[1] || '')) {
    tokens.shift()
    tokens.shift()
  } else if (/^curl/i.test(tokens[0])) tokens.shift()
  else throw new Error('不是有效的 cURL 命令（应以 curl 开头）')
  let method = ''
  let url = ''
  const headers = []
  const dataParts = []
  let user = ''
  let cookie = ''
  let getMode = false
  const next = () => tokens[++i] || ''
  for (var i = 0; i < tokens.length; i++) {
    const t = tokens[i]
    if (t === '-X' || t === '--request') method = next().toUpperCase()
    else if (t === '-H' || t === '--header') {
      const h = next()
      const ci = h.indexOf(':')
      if (ci > 0) headers.push({ key: h.slice(0, ci).trim(), value: h.slice(ci + 1).trim(), enabled: true })
    } else if (t === '-d' || t === '--data' || t === '--data-raw' || t === '--data-binary' || t === '--data-ascii' || t === '--data-urlencode') dataParts.push(next())
    else if (t === '-u' || t === '--user') user = next()
    else if (t === '-b' || t === '--cookie') cookie = next()
    else if (t === '-A' || t === '--user-agent') headers.push({ key: 'User-Agent', value: next(), enabled: true })
    else if (t === '-e' || t === '--referer') headers.push({ key: 'Referer', value: next(), enabled: true })
    else if (t === '-G' || t === '--get') getMode = true
    else if (t === '-I' || t === '--head') method = 'HEAD'
    else if (t === '--url') url = next()
    else if (t === '-L' || t === '--location' || t === '-k' || t === '--insecure' || t === '-s' || t === '--silent' || t === '-v' || t === '--verbose' || t === '-i' || t === '--include') { /* ignore flags */ }
    else if (t.startsWith('-')) { /* unknown flag: skip */ }
    else if (!url) url = t
  }
  if (!url) throw new Error('cURL 中未找到 URL')
  if (cookie) headers.push({ key: 'Cookie', value: cookie, enabled: true })
  let body = dataParts.join('&')
  const ctHeader = headers.find((h) => h.key.toLowerCase() === 'content-type')
  const ct = ctHeader ? ctHeader.value.toLowerCase() : ''
  let bodyType = 'none'
  let rawContentType = 'text/plain'
  let formFields = []
  if (body) {
    if (getMode) {
      url += (url.includes('?') ? '&' : '?') + body
      body = ''
    } else if (ct.includes('json') || /^[\[{]/.test(body.trim())) {
      bodyType = 'json'
    } else if (ct.includes('x-www-form-urlencoded')) {
      bodyType = 'form-urlencoded'
      formFields = body.split('&').filter(Boolean).map((p) => {
        const idx = p.indexOf('=')
        const rk = idx < 0 ? p : p.slice(0, idx)
        const rv = idx < 0 ? '' : p.slice(idx + 1)
        let k = rk
        let v = rv
        try { k = decodeURIComponent(rk.replace(/\+/g, ' ')) } catch (e) { /* ignore */ }
        try { v = decodeURIComponent(rv.replace(/\+/g, ' ')) } catch (e) { /* ignore */ }
        return { key: k, value: v, enabled: true }
      })
    } else {
      bodyType = 'raw'
      if (ctHeader && !ctHeader.value.includes(';')) rawContentType = ctHeader.value
    }
  }
  const auth = { type: 'none', token: '', username: '', password: '', apiKeyName: '', apiKeyValue: '', apiKeyIn: 'header' }
  if (user) {
    auth.type = 'basic'
    const idx = user.indexOf(':')
    auth.username = idx >= 0 ? user.slice(0, idx) : user
    auth.password = idx >= 0 ? user.slice(idx + 1) : ''
  }
  const finalMethod = method || (body && !getMode ? 'POST' : 'GET')
  return { method: METHODS.includes(finalMethod) ? finalMethod : 'GET', url, headers, bodyType, body, rawContentType, auth, formFields }
}
function importCurl() {
  try {
    const p = parseCurl(curlModal.text)
    loadRequest({ ...blankRequest(), method: p.method, url: p.url, params: parseQueryParams(p.url), headers: p.headers, bodyType: p.bodyType, body: p.body, rawContentType: p.rawContentType, auth: p.auth, formFields: p.formFields, name: req.name })
    curlModal.open = false
    reqTab.value = 'params'
    toast('已从 cURL 解析并填入请求', 'success')
  } catch (e) {
    toast(e.message || 'cURL 解析失败', 'error', 5000)
  }
}

function copyVal(v, label) {
  copyText(String(v == null ? '' : v), label || '内容')
}

/* ---------- 导入 / 导出 ---------- */
function folderItems(gname) {
  return (saved.items || []).filter((it) => (it.group || '默认') === gname)
}
function exportFormatMenu(getItems, nameHint) {
  const run = (kind) => () => doExportItems(kind, getItems(), nameHint)
  return [
    { label: 'Postman Collection (v2.1)', icon: '📦', action: run('postman') },
    { label: 'OpenAPI 3.0 (JSON)', icon: '📄', action: run('openapi-json') },
    { label: 'OpenAPI 3.0 (YAML)', icon: '📄', action: run('openapi-yaml') },
    { sep: true },
    { label: 'OpsTool 备份 (JSON)', icon: '💾', action: run('opstool') }
  ]
}
function doExportItems(kind, items, nameHint) {
  const list = items || []
  if (!list.length) {
    toast('没有可导出的接口', 'info')
    return
  }
  const groups = []
  for (const it of list) {
    const g = it.group || '默认'
    if (!groups.includes(g)) groups.push(g)
  }
  try {
    const r = exportApiData(kind, groups, list, nameHint || '', { envs: envsForBackup() })
    toast(`已导出 ${r.count} 个接口：${r.filename}`, 'success', 3500)
  } catch (e) {
    toast(e.message || '导出失败', 'error', 4000)
  }
}
function apiImportMenu(ev) {
  const rect = ev.currentTarget ? ev.currentTarget.getBoundingClientRect() : null
  openCtx(ev, [
    { label: '导入文件…（自动识别格式）', icon: '📂', action: () => pickImportFile() },
    { label: '从 URL 导入（Swagger / OpenAPI）', icon: '🌐', action: () => importFromUrl() },
    { sep: true },
    { label: 'cURL 导入…', icon: '⌘', action: () => openCurlImport() }
  ], rect ? { anchorRect: rect } : {})
}
function apiExportMenu(ev) {
  const rect = ev.currentTarget ? ev.currentTarget.getBoundingClientRect() : null
  const noItems = !saved.items.length
  openCtx(ev, [
    { label: '导出 Postman Collection (v2.1)', icon: '📦', action: () => doExport('postman'), disabled: noItems },
    { label: '导出 OpenAPI 3.0 (JSON)', icon: '📄', action: () => doExport('openapi-json'), disabled: noItems },
    { label: '导出 OpenAPI 3.0 (YAML)', icon: '📄', action: () => doExport('openapi-yaml'), disabled: noItems },
    { sep: true },
    { label: '导出 OpsTool 备份 (JSON)', icon: '💾', action: () => doExport('opstool'), disabled: noItems }
  ], rect ? { anchorRect: rect } : {})
}
function pickImportFile(targetGroup) {
  if (!fileInput.value) return
  importTargetGroup.value = String(targetGroup || '').trim()
  fileInput.value.value = ''
  fileInput.value.click()
}
async function onImportFileChange(ev) {
  const f = ev.target && ev.target.files && ev.target.files[0]
  if (!f) return
  try {
    if (f.size > 20 * 1024 * 1024) {
      toast('文件过大（超过 20MB），请拆分后再导入', 'error', 4000)
      return
    }
    const text = await f.text()
    await handleImportText(text, f.name, importTargetGroup.value)
  } catch (e) {
    toast(e.message || '读取文件失败', 'error', 5000)
  } finally {
    importTargetGroup.value = ''
    if (ev.target) ev.target.value = ''
  }
}
function expandFolder(name) {
  const ci = collapsedGroups.value.indexOf(name)
  if (ci >= 0) {
    collapsedGroups.value.splice(ci, 1)
    persistCollapsed()
  }
}
async function handleImportText(text, filename, targetGroup) {
  if (importing.value) return
  let res
  try {
    res = parseImportText(text, filename)
  } catch (e) {
    toast(e.message || '解析失败', 'error', 6000)
    return
  }
  // Postman 环境文件：导入为环境变量
  if (res.format === 'postman-env' || (res.variables && res.variables.length && !res.items.length)) {
    const suggested = String(res.suggestedName || filename || '导入环境').replace(/\.(json|txt)$/i, '')
    const name = await askText('导入环境变量', suggested, '保存为哪个环境（如 dev / test / prod）')
    const n = String(name || '').trim()
    if (!n) return
    let r = addEnv(n)
    if (!r.ok && /已存在/.test(r.error || '')) {
      if (!(await askConfirm(`环境「${n}」已存在，是否把 ${res.variables.length} 个变量合并进去？`, '导入环境变量'))) return
    } else if (!r.ok) {
      toast(r.error, 'error', 4000)
      return
    }
    setEnvVars(res.variables, n)
    setActiveEnv(n)
    varModal.value = true
    toast(`已导入 ${res.variables.length} 个变量到环境「${n}」`, 'success', 4000)
    return
  }
  if (res.environments && res.environments.length) mergeEnvs(res.environments)
  const target = String(targetGroup || '').trim()
  let reqGroups = res.groups
  let reqItems = res.items
  if (target) {
    reqItems = res.items.map((it) => ({ ...it, group: target }))
    reqGroups = target === '默认' ? ['默认'] : ['默认', target]
  }
  importPreview.open = true
  importPreview.label = res.label
  importPreview.filename = filename || ''
  importPreview.target = target
  importPreview.mode = 'skip'
  importPreview.groups = reqGroups
  importPreview.items = reqItems
  importPreview.busy = false
}
async function confirmImport() {
  if (importPreview.busy || importing.value) return
  importing.value = true
  importPreview.busy = true
  const target = importPreview.target
  try {
    const out = await api.post('/api/api-request/import', { groups: importPreview.groups, items: importPreview.items, mode: importPreview.mode })
    saved.groups = out.groups && out.groups.length ? out.groups : saved.groups
    saved.items = out.items || saved.items
    sideTab.value = 'saved'
    sideQ.value = ''
    if (target) expandFolder(target)
    const parts = [`已导入 ${out.imported} 个接口`]
    if (out.updated) parts.push(`更新 ${out.updated} 个`)
    if (out.skipped) parts.push(`跳过 ${out.skipped} 个重复`)
    toast(parts.join('，') + (target ? `（目录：${target}）` : ''), 'success', 4500)
    importPreview.open = false
  } catch (e) {
    toast(e.message || '导入失败', 'error', 5000)
  } finally {
    importing.value = false
    importPreview.busy = false
  }
}
async function importFromUrl(group) {
  const target = String(group || '').trim()
  const input = await askText(target ? '从 URL 导入到「' + target + '」' : '从 URL 导入', '', 'https://example.com/openapi.json 或 Swagger 文档地址')
  const u = String(input || '').trim()
  if (!u) return
  try {
    toast('正在下载文档…', 'info', 2000)
    const out = await api.post('/api/api-request/fetch-url', { url: u })
    const fn = u.split('?')[0].split('#')[0].split('/').pop() || 'openapi.json'
    await handleImportText(out.text || '', fn, target)
  } catch (e) {
    toast(e.message || '下载失败', 'error', 5000)
  }
}
function doExport(kind) {
  doExportItems(kind, saved.items, '')
}
</script>

<template>
  <div class="api-root">
    <!-- left: saved / history -->
    <aside class="api-side" :style="{ width: sideW + 'px', flex: '0 0 ' + sideW + 'px' }">
      <div class="api-side-tabs">
        <button :class="{ active: sideTab === 'saved' }" @click="sideTab = 'saved'">已保存接口 <span class="cnt">{{ saved.items.length }}</span></button>
        <button :class="{ active: sideTab === 'history' }" @click="sideTab = 'history'">历史记录 <span class="cnt">{{ history.length }}</span></button>
      </div>
      <div class="api-side-tools">
        <button class="btn btn-primary btn-sm" title="新建请求" @click="newRequest">＋ 新建请求</button>
        <template v-if="sideTab === 'saved'">
          <button class="btn btn-sm" title="导入 Postman / OpenAPI / Swagger / YApi / HAR / Insomnia" @click="apiImportMenu">导入</button>
          <button class="btn btn-sm" title="导出为 Postman / OpenAPI / 备份文件" @click="apiExportMenu">导出</button>
        </template>
        <button v-else class="btn btn-sm" :disabled="!history.length" @click="clearHistory">清空历史</button>
        <input ref="fileInput" type="file" class="api-file-input" accept=".json,.yaml,.yml,.har,.txt" @change="onImportFileChange" />
      </div>
      <div class="api-side-search">
        <input v-model="sideQ" class="input" placeholder="搜索名称 / URL / 方法" />
      </div>
      <template v-if="sideTab === 'saved'">
        <div class="api-side-list api-saved-scroll api-tree" @contextmenu.prevent="savedAreaCtx($event)">
          <div v-if="!savedTree.length" class="lp-empty">没有匹配的接口</div>
          <div v-for="g in savedTree" :key="g.name" class="api-tree-folder">
            <div
              class="api-folder-head"
              :title="'点击折叠 / 展开目录，右键管理目录'"
              @click="toggleGroupCollapsed(g.name)"
              @contextmenu.prevent.stop="folderCtx($event, g)"
            >
              <span class="api-tree-caret">{{ isGroupCollapsed(g.name) ? '▸' : '▾' }}</span>
              <span class="api-folder-ico">{{ isGroupCollapsed(g.name) ? '📁' : '📂' }}</span>
              <span class="api-folder-name">{{ g.name }}</span>
              <span class="cg-count">{{ g.items.length }}</span>
              <span class="api-folder-actions">
                <button class="api-fa-btn fa-plus" title="新建接口 / 新建目录" @click.stop="folderPlusMenu($event, g)">＋</button>
                <button class="api-fa-btn fa-more" title="更多操作" @click.stop="folderMoreMenu($event, g)">⋯</button>
              </span>
            </div>
            <div v-if="!isGroupCollapsed(g.name)" class="api-tree-children">
              <div
                v-for="it in g.items"
                :key="it.id"
                class="api-tree-item"
                :class="{ active: req.id === it.id }"
                :title="((it.request && it.request.method) || 'GET') + ' ' + it.name + '\n' + ((it.request && it.request.url) || '')"
                @click="openSavedItem(it)"
                @contextmenu.prevent.stop="savedCtx($event, it)"
              >
                <span class="cap-method" :class="'m-' + String((it.request && it.request.method) || 'get').toLowerCase()">{{ (it.request && it.request.method) || 'GET' }}</span>
                <span class="api-tree-item-name">{{ it.name }}</span>
              </div>
              <div v-if="!g.items.length" class="api-tree-empty">{{ sideQ.trim() ? '没有匹配的接口' : '空目录 · 点击目录右侧 ＋ 或右键新建接口' }}</div>
            </div>
          </div>
        </div>
      </template>
      <template v-else>
        <div class="api-side-filter api-hist-filters">
          <div style="width: 104px"><DropSelect size="sm" :model-value="historyStatus" :options="historyStatusOpts" @update:model-value="(v) => (historyStatus = v)" /></div>
          <div style="width: 108px"><DropSelect size="sm" :model-value="historyTime" :options="historyTimeOpts" @update:model-value="(v) => (historyTime = v)" /></div>
        </div>
        <div class="api-side-list">
          <div v-if="!historyFiltered.length" class="lp-empty">{{ history.length ? '没有匹配的历史记录' : '暂无请求历史' }}</div>
          <div v-for="h in historyFiltered" :key="h.id" class="api-hist-item" @click="openHistoryItem(h)" @contextmenu.prevent.stop="historyCtx($event, h)">
            <div class="api-hist-top">
              <span class="cap-method" :class="'m-' + String(h.method || 'get').toLowerCase()">{{ h.method }}</span>
              <span class="cap-status" :class="respStatusClass(h.status)">{{ h.status || 'ERR' }}</span>
              <span class="api-hist-time">{{ timeOnly(h.at) }}</span>
              <button class="btn btn-ghost btn-sm icon-only api-hist-del" title="在新页签中重放" @click.stop="openHistoryInNewTab(h)">↻</button>
              <button class="btn btn-ghost btn-sm icon-only api-hist-del" title="删除这条历史" @click.stop="removeHistory(h.id)">✕</button>
            </div>
            <div class="api-saved-url mono">{{ h.url }}</div>
            <div class="api-saved-meta"><span>{{ h.durationMs }} ms</span><span>{{ fmtSize(h.size || 0) }}</span></div>
          </div>
        </div>
      </template>
    </aside>
    <PanelResizer v-model="sideW" :min="180" :max="520" :default-width="260" />

    <!-- right: request + response -->
    <section class="api-main">
      <div class="api-tabs-bar">
        <div
          v-for="t in reqTabs"
          :key="t.key"
          class="api-reqtab"
          :class="{ active: t.key === activeTabKey }"
          :title="t.title"
          @click="switchTab(t.key)"
        >
          <span class="api-reqtab-title">{{ t.title || '新请求' }}</span>
          <span v-if="t.response && t.response.ok" class="api-reqtab-ok">●</span>
          <button class="api-reqtab-close" title="关闭页签" @click.stop="closeTab(t.key)">✕</button>
        </div>
        <button class="api-reqtab-add" title="新建请求页签" @click="newTab()">＋</button>
      </div>
      <div class="api-req-bar">
        <div class="api-method-box">
          <DropSelect size="sm" mono :model-value="req.method" :options="methodOptions" @update:model-value="(v) => (req.method = v)" />
        </div>
        <input v-model="req.url" class="input mono api-url" placeholder="输入请求 URL，如 https://api.example.com/users?page=1" @blur="syncParamsFromUrl" @keydown.enter="sendRequest" />
        <button v-if="!sending" class="btn btn-primary api-send-btn" title="发送请求（Ctrl+Enter）" @click="sendRequest">▶ 发送</button>
        <button v-else class="btn btn-danger api-send-btn" @click="cancelSend">■ 取消</button>
      </div>
      <div class="api-req-tools">
        <div class="api-name-field" :class="{ saved: !!req.id }">
          <span class="api-name-ico">API</span>
          <input v-model="req.name" class="api-name-input" placeholder="请输入接口名称，Ctrl+S 直接保存" @keydown.enter.prevent="saveDirect()" />
        </div>
        <span class="api-tool-sep"></span>
        <button class="btn btn-sm btn-primary-soft" title="直接保存当前接口（Ctrl+S）" @click="saveDirect()">保存</button>
        <button class="btn btn-sm" title="另存为新接口（可修改名称 / 分组 / 标签）" @click="openSaveModal(true)">另存为</button>
        <button class="btn btn-sm" title="粘贴 cURL 命令并解析成请求" @click="openCurlImport">导入 cURL</button>
        <button class="btn btn-sm" title="复制当前请求为 cURL 命令" @click="copyCurl">复制 cURL</button>
        <span class="api-tool-sep"></span>
        <button class="btn btn-sm" title="环境变量（在 URL / 参数 / 请求头 / Body 中用双花括号引用）" @click="varModal = true">变量·{{ apiEnvState.active }}{{ vars.length ? ' (' + vars.length + ')' : '' }}</button>
        <button class="btn btn-sm" title="Cookie 管理（自动收集响应 Set-Cookie，按主机保存）" @click="openCookieModal">Cookie{{ Object.keys(cookies).length ? ' (' + Object.keys(cookies).length + ')' : '' }}</button>
        <button class="btn btn-sm" title="超时、重定向、证书选项" @click="optModal = true">选项</button>
        <span class="flex1"></span>
        <span v-if="req.id" class="hint" style="font-size: 11px">已保存 · {{ req.group }}</span>
        <span v-else-if="req.url || req.name" class="hint" style="font-size: 11px">未保存 · 按 Ctrl+S 直接保存</span>
      </div>

      <div class="api-req-panel">
        <div class="api-tabs">
          <button class="api-tab" :class="{ active: reqTab === 'params' }" @click="reqTab = 'params'">Params <span v-if="req.params.length" class="api-tab-cnt">{{ req.params.length }}</span></button>
          <button class="api-tab" :class="{ active: reqTab === 'headers' }" @click="reqTab = 'headers'">Headers <span v-if="req.headers.length" class="api-tab-cnt">{{ req.headers.length }}</span></button>
          <button class="api-tab" :class="{ active: reqTab === 'body' }" @click="reqTab = 'body'">Body <span v-if="req.bodyType !== 'none'" class="api-tab-dot">●</span></button>
          <button class="api-tab" :class="{ active: reqTab === 'auth' }" @click="reqTab = 'auth'">Auth <span v-if="req.auth.type !== 'none'" class="api-tab-dot">●</span></button>
        </div>
        <div class="api-tab-body">
          <!-- Params -->
          <template v-if="reqTab === 'params'">
            <div class="api-kv-head"><span></span><span>Key</span><span>Value</span><span></span></div>
            <div v-for="(p, i) in req.params" :key="'p' + i" class="api-kv-row">
              <input type="checkbox" v-model="p.enabled" title="启用 / 禁用该参数" />
              <input class="input mono" v-model="p.key" placeholder="参数名" @input="rebuildUrlFromParams" />
              <input class="input mono" v-model="p.value" placeholder="参数值" @input="rebuildUrlFromParams" />
              <button class="btn btn-ghost btn-sm icon-only" title="删除参数" @click="removeParam(i)">✕</button>
            </div>
            <div class="api-kv-actions">
              <button class="btn btn-ghost btn-sm" @click="addParam">＋ 添加参数</button>
              <button class="btn btn-ghost btn-sm" @click="syncParamsFromUrl">从 URL 同步</button>
              <span class="hint">参数会自动拼接到 URL 的查询字符串</span>
            </div>
          </template>

          <!-- Headers -->
          <template v-else-if="reqTab === 'headers'">
            <div class="api-kv-head"><span></span><span>Key</span><span>Value</span><span></span></div>
            <div v-for="(h, i) in req.headers" :key="'h' + i" class="api-kv-row">
              <input type="checkbox" v-model="h.enabled" title="启用 / 禁用该请求头" />
              <input class="input mono" v-model="h.key" placeholder="Header 名称，如 Authorization" />
              <input class="input mono" v-model="h.value" placeholder="Header 值" />
              <button class="btn btn-ghost btn-sm icon-only" title="删除请求头" @click="removeHeader(i)">✕</button>
            </div>
            <div class="api-kv-actions">
              <button class="btn btn-ghost btn-sm" @click="addHeader()">＋ 添加请求头</button>
              <button class="btn btn-ghost btn-sm" @click="openCommonHeaders">＋ 常用请求头</button>
              <span class="hint">Host / Content-Length / Connection 等由程序自动生成</span>
            </div>
          </template>

          <!-- Body -->
          <template v-else-if="reqTab === 'body'">
            <div class="api-body-types">
              <div class="seg">
                <button :class="{ on: req.bodyType === 'none' }" @click="setBodyType('none')">none</button>
                <button :class="{ on: req.bodyType === 'json' }" @click="setBodyType('json')">JSON</button>
                <button :class="{ on: req.bodyType === 'form-urlencoded' }" @click="setBodyType('form-urlencoded')">x-www-form-urlencoded</button>
                <button :class="{ on: req.bodyType === 'form-data' }" @click="setBodyType('form-data')">form-data</button>
                <button :class="{ on: req.bodyType === 'raw' }" @click="setBodyType('raw')">raw</button>
              </div>
            </div>
            <div v-if="req.bodyType === 'none'" class="api-none-tip">该请求没有请求体</div>
            <template v-else-if="req.bodyType === 'json'">
              <div class="api-body-actions">
                <span class="hint">Content-Type: application/json（未手动设置请求头时自动添加）</span>
                <button class="btn btn-sm" @click="formatBodyJson">格式化 JSON</button>
              </div>
              <textarea v-model="req.body" class="tool-textarea mono api-body-editor" spellcheck="false" placeholder='{ "key": "value" }'></textarea>
            </template>
            <template v-else-if="req.bodyType === 'raw'">
              <div class="api-body-actions">
                <span class="hint">Content-Type</span>
                <DropSelect size="sm" mono :model-value="req.rawContentType" :options="RAW_TYPE_OPTS" @update:model-value="(v) => (req.rawContentType = v)" />
              </div>
              <textarea v-model="req.body" class="tool-textarea mono api-body-editor" spellcheck="false" placeholder="原始请求体内容"></textarea>
            </template>
            <template v-else>
              <div class="api-kv-head"><span></span><span>Key</span><span>Value</span><span></span></div>
              <template v-for="(f, i) in req.formFields" :key="'f' + i">
                <div class="api-kv-row">
                  <input type="checkbox" v-model="f.enabled" title="启用 / 禁用该字段" />
                  <input class="input mono" v-model="f.key" placeholder="字段名" />
                  <input class="input mono" v-model="f.value" placeholder="字段值" :disabled="!!f.fileName" />
                  <button class="btn btn-ghost btn-sm icon-only" title="删除字段" @click="removeFormField(i)">✕</button>
                </div>
                <div v-if="req.bodyType === 'form-data'" class="api-file-row">
                  <input type="file" class="ff-file-input" @change="(e) => onPickFormFile(f, e)" />
                  <span v-if="f.fileName" class="hint">已选择文件：{{ f.fileName }}</span>
                  <button v-if="f.fileName" class="btn btn-ghost btn-sm" @click="clearFormFile(f)">清除文件</button>
                </div>
              </template>
              <div class="api-kv-actions">
                <button class="btn btn-ghost btn-sm" @click="addFormField">＋ 添加字段</button>
                <span class="hint">{{ req.bodyType === 'form-data' ? 'Content-Type: multipart/form-data' : 'Content-Type: application/x-www-form-urlencoded' }}</span>
              </div>
            </template>
          </template>

          <!-- Auth -->
          <template v-else>
            <div class="api-body-types">
              <div class="seg">
                <button v-for="a in AUTH_OPTS" :key="a.v" :class="{ on: req.auth.type === a.v }" @click="req.auth.type = a.v">{{ a.label }}</button>
              </div>
            </div>
            <div v-if="req.auth.type === 'none'" class="api-none-tip">不使用认证</div>
            <div v-else-if="req.auth.type === 'bearer'" class="api-form">
              <label>Token</label>
              <input v-model="req.auth.token" class="input mono" placeholder="自动添加请求头 Authorization: Bearer Token" />
            </div>
            <div v-else-if="req.auth.type === 'basic'" class="api-form">
              <label>用户名</label>
              <input v-model="req.auth.username" class="input mono" placeholder="用户名" />
              <label>密码</label>
              <input v-model="req.auth.password" type="password" class="input mono" placeholder="密码" />
            </div>
            <div v-else class="api-form">
              <label>Key 名称</label>
              <input v-model="req.auth.apiKeyName" class="input mono" placeholder="如 X-API-Key" />
              <label>Key 值</label>
              <input v-model="req.auth.apiKeyValue" class="input mono" placeholder="API Key 值" />
              <label>位置</label>
              <div class="seg">
                <button :class="{ on: req.auth.apiKeyIn !== 'query' }" @click="req.auth.apiKeyIn = 'header'">Header</button>
                <button :class="{ on: req.auth.apiKeyIn === 'query' }" @click="req.auth.apiKeyIn = 'query'">Query</button>
              </div>
            </div>
          </template>
        </div>
      </div>

      <!-- Response -->
      <div class="api-resp-panel">
        <div class="api-resp-head">
          <div class="api-resp-title">响应</div>
          <template v-if="sending">
            <span class="hint" style="font-size: 11.5px">请求发送中…</span>
            <span class="flex1"></span>
          </template>
          <template v-else-if="response && response.ok">
            <span class="cap-status" :class="respStatusClass(response.status)">{{ response.status }}</span>
            <span class="api-resp-status-text">{{ response.statusText }}</span>
            <span class="api-resp-meta">{{ response.durationMs }} ms · {{ fmtSize(response.bodySize || 0) }}</span>
            <span v-if="response.contentType" class="api-resp-ct mono" :title="response.contentType">{{ response.contentType }}</span>
            <span class="flex1"></span>
            <button class="btn btn-ghost btn-sm" title="把响应体保存为文件" @click="downloadResponse">下载响应</button>
            <button class="btn btn-ghost btn-sm" @click="copyVal(response.body || '', '响应内容')">复制响应</button>
          </template>
          <template v-else>
            <span class="flex1"></span>
          </template>
        </div>

        <template v-if="sending">
          <div class="api-resp-empty">
            <span class="spin lg"></span>
            <div class="are-desc">正在发送请求，请稍候…</div>
          </div>
        </template>
        <template v-else-if="response && !response.ok">
          <div class="api-resp-error">
            <div class="are-title">请求失败</div>
            <div class="are-msg">{{ response.error || sendError || '请求失败' }}</div>
            <div class="are-meta">{{ response.durationMs || 0 }} ms · {{ response.method || req.method }} {{ response.url || req.url }}</div>
          </div>
        </template>
        <template v-else-if="sendError && !response">
          <div class="api-resp-error">
            <div class="are-title">请求失败</div>
            <div class="are-msg">{{ sendError }}</div>
          </div>
        </template>
        <template v-else-if="response && response.ok">
          <div class="api-resp-tabs">
            <button class="sub-tab" :class="{ active: respTab === 'body' }" @click="respTab = 'body'">响应体</button>
            <button class="sub-tab" :class="{ active: respTab === 'headers' }" @click="respTab = 'headers'">响应头 ({{ (response.headers || []).length }})</button>
            <span class="flex1"></span>
            <input
              v-if="respTab === 'body' && response.body && response.bodyEncoding !== 'base64'"
              v-model="respSearch"
              class="input api-resp-search"
              placeholder="搜索响应内容"
            />
            <span v-if="respSearch.trim()" class="hint" style="font-size: 11px">{{ respMatchCount }} 处匹配</span>
            <template v-if="respTab === 'body' && respJson !== null">
              <button class="btn btn-ghost btn-sm" :class="{ 'btn-active': respView === 'tree' }" @click="respView = 'tree'">树形</button>
              <button class="btn btn-ghost btn-sm" :class="{ 'btn-active': respView === 'raw' }" @click="respView = 'raw'">原始文本</button>
              <template v-if="respView === 'tree'">
                <button class="btn btn-ghost btn-sm" @click="respTreeSignal = { v: respTreeSignal.v + 1, open: true }">展开全部</button>
                <button class="btn btn-ghost btn-sm" @click="respTreeSignal = { v: respTreeSignal.v + 1, open: false }">折叠全部</button>
              </template>
            </template>
            <span v-if="response.note" class="hint" style="font-size: 11px">{{ response.note }}</span>
          </div>
          <div class="api-resp-body-wrap">
            <template v-if="respTab === 'headers'">
              <div class="kv-list api-resp-headers">
                <div v-for="(h, i) in response.headers" :key="'rh' + i" class="kv-row">
                  <span class="kv-k" style="width: 160px; color: #1d4ed8">{{ h.name }}</span>
                  <span class="kv-v">{{ h.value }}</span>
                </div>
                <div v-if="!(response.headers || []).length" class="lp-empty">没有响应头</div>
              </div>
            </template>
            <template v-else>
              <div v-if="response.bodyEncoding === 'base64'" class="api-binary">
                <div class="ab-title">二进制响应（{{ fmtSize(response.bodySize || 0) }}）</div>
                <div class="hint">该响应不是文本内容，下方显示 Base64 预览；可通过「复制响应」获取完整内容。</div>
                <pre class="api-resp-pre mono">{{ response.body.slice(0, 4000) }}{{ response.body.length > 4000 ? '\n…' : '' }}</pre>
              </div>
              <template v-else-if="response.body">
                <pre v-if="respSearch.trim()" class="api-resp-pre mono" v-html="respHighlighted"></pre>
                <template v-else>
                  <div v-if="respJson !== null && respView === 'tree'" class="tool-pre json-tree-wrap api-resp-tree"><JsonTree :value="respJson" :signal="respTreeSignal" /></div>
                  <pre v-else class="api-resp-pre mono">{{ response.body }}</pre>
                </template>
              </template>
              <div v-else class="api-resp-empty api-resp-nobody">响应体为空（{{ response.status }} {{ response.statusText }}）</div>
            </template>
          </div>
        </template>
        <template v-else>
          <div class="api-resp-empty">
            <div class="are-ico">⇄</div>
            <div class="are-title">准备发送请求</div>
            <div class="are-desc">填写上方 URL 与参数后点击「发送」，或从左侧载入已保存的接口 / 历史记录</div>
          </div>
        </template>
      </div>
    </section>

    <!-- 保存接口 -->
    <!-- Cookie 管理 -->
    <div v-if="cookieModal.open" class="modal-mask" @click.self="cookieModal.open = false">
      <div class="modal" style="width: 560px">
        <div class="modal-head">
          <h3>Cookie 管理</h3>
          <button class="btn btn-ghost btn-sm" @click="cookieModal.open = false">✕</button>
        </div>
        <div class="modal-body" style="gap: 10px">
          <div class="hint">收到响应的 <code class="mono">Set-Cookie</code> 会自动按主机保存；发送同一主机的请求时会自动带上 <code class="mono">Cookie</code> 请求头（手动填写了 Cookie 头时以手动为准）。</div>
          <div class="api-kv-head" style="grid-template-columns: 170px 1fr"><span>主机</span><span>Cookie 值（k=v; k2=v2）</span></div>
          <div class="api-kv-row" style="grid-template-columns: 170px 1fr 28px">
            <input class="input mono" v-model.trim="cookieModal.host" placeholder="如 api.example.com" />
            <input class="input mono" v-model="cookieModal.text" placeholder="sessionid=abc; theme=dark" />
            <button class="btn btn-ghost btn-sm icon-only" title="清空当前主机 Cookie" @click="cookieModal.text = ''">✕</button>
          </div>
          <div class="api-kv-actions"><button class="btn btn-sm" @click="saveCookieModal">保存当前主机 Cookie</button></div>
          <div v-if="Object.keys(cookies).length" class="api-cookie-list">
            <div v-for="(val, host) in cookies" :key="host" class="api-cookie-row">
              <span class="mono api-cookie-host">{{ host }}</span>
              <span class="mono api-cookie-val" :title="val">{{ val }}</span>
              <button class="btn btn-ghost btn-sm" @click="cookieModal.host = host; cookieModal.text = val">编辑</button>
              <button class="btn btn-ghost btn-sm" @click="deleteCookieHost(host)">删除</button>
            </div>
          </div>
          <div v-else class="hint">暂无已保存的 Cookie</div>
        </div>
        <div class="modal-foot">
          <button class="btn btn-primary" @click="cookieModal.open = false">关闭</button>
        </div>
      </div>
    </div>

    <!-- 导入预览 -->
    <div v-if="importPreview.open" class="modal-mask" @click.self="importPreview.open = false">
      <div class="modal" style="width: 620px">
        <div class="modal-head">
          <h3>{{ importPreview.target ? '导入到目录「' + importPreview.target + '」' : '导入接口' }}</h3>
          <button class="btn btn-ghost btn-sm" @click="importPreview.open = false">✕</button>
        </div>
        <div class="modal-body" style="gap: 10px">
          <div class="imp-summary">
            <span>识别到 <b>{{ importPreview.label }}</b>{{ importPreview.filename ? '（' + importPreview.filename + '）' : '' }}：共 <b>{{ importPreview.items.length }}</b> 个接口</span>
            <span v-if="importPreview.target" class="badge badge-emerald">目标目录：{{ importPreview.target }}</span>
            <span v-else-if="importPreview.groups.filter(g => g !== '默认').length" class="hint">目录：{{ importPreview.groups.join('、') }}</span>
          </div>
          <div v-if="importConflictCount" class="imp-conflict-tip">
            检测到 <b>{{ importConflictCount }}</b> 个接口与现有接口重复（同目录 + 同名 + 同方法 + 同 URL），请选择处理方式：
          </div>
          <div class="imp-modes">
            <label class="imp-mode" :class="{ on: importPreview.mode === 'skip' }">
              <input type="radio" value="skip" v-model="importPreview.mode" />
              <div><b>跳过重复</b><span>保留现有接口，不导入重复项</span></div>
            </label>
            <label class="imp-mode" :class="{ on: importPreview.mode === 'overwrite' }">
              <input type="radio" value="overwrite" v-model="importPreview.mode" />
              <div><b>覆盖已有</b><span>用导入文件中的定义更新现有接口</span></div>
            </label>
            <label class="imp-mode" :class="{ on: importPreview.mode === 'duplicate' }">
              <input type="radio" value="duplicate" v-model="importPreview.mode" />
              <div><b>另存副本</b><span>全部作为新接口导入（可能出现同名重复）</span></div>
            </label>
          </div>
          <div class="imp-list">
            <div v-for="(it, i) in importPreview.items.slice(0, 200)" :key="i" class="imp-row">
              <span class="cap-method" :class="'m-' + String(it.request.method || 'get').toLowerCase()">{{ it.request.method }}</span>
              <span class="imp-name">{{ it.name }}</span>
              <span class="imp-url mono" :title="it.request.url">{{ it.request.url || '（无 URL）' }}</span>
              <span class="badge badge-gray">{{ it.group }}</span>
            </div>
            <div v-if="importPreview.items.length > 200" class="hint">仅预览前 200 条，共 {{ importPreview.items.length }} 条</div>
          </div>
        </div>
        <div class="modal-foot">
          <button class="btn" @click="importPreview.open = false">取消</button>
          <button class="btn btn-primary" :disabled="importPreview.busy" @click="confirmImport">{{ importPreview.busy ? '导入中…' : '确认导入（' + importPreview.items.length + '）' }}</button>
        </div>
      </div>
    </div>

    <div v-if="saveModal.open" class="modal-mask" @click.self="saveModal.open = false">
      <div class="modal" style="width: 480px">
        <div class="modal-head">
          <h3>{{ saveModal.isNew ? '保存新接口' : '保存接口' }}</h3>
          <button class="btn btn-ghost btn-sm" @click="saveModal.open = false">✕</button>
        </div>
        <div class="modal-body" style="gap: 10px">
          <div class="api-form">
            <label>接口名称</label>
            <input v-model="saveModal.name" class="input" placeholder="如 获取用户列表" @keydown.enter="submitSave" />
            <label>分组</label>
            <DropSelect :model-value="saveModal.group" :options="saveGroupOptions" placeholder="选择目录" @update:model-value="onSaveGroupPick" />
            <label>标签</label>
            <input v-model="saveModal.tagsText" class="input" placeholder="标签，逗号分隔（可选）" />
          </div>
          <div class="hint">将保存当前的方法、URL、Params、Headers、Body、Auth 与请求选项</div>
        </div>
        <div class="modal-foot">
          <button class="btn" @click="saveModal.open = false">取消</button>
          <button class="btn btn-primary" :disabled="saveBusy" @click="submitSave">{{ saveBusy ? '保存中…' : '保存' }}</button>
        </div>
      </div>
    </div>

    <!-- 变量 -->
    <div v-if="varModal" class="modal-mask" @click.self="closeVarModal">
      <div class="modal" style="width: 560px">
        <div class="modal-head">
          <h3>环境变量 <span class="hint" style="font-weight: 400; font-size: 12px">· 在 URL / 参数 / 请求头 / Body 中用双花括号引用，如 baseUrl</span></h3>
          <button class="btn btn-ghost btn-sm" @click="closeVarModal">✕</button>
        </div>
        <div class="modal-body" style="gap: 10px">
          <div class="api-env-bar">
            <span class="hint">当前环境</span>
            <div style="width: 150px"><DropSelect size="sm" :model-value="apiEnvState.active" :options="envNames.map((n) => ({ label: n, value: n }))" @update:model-value="setActiveEnv" /></div>
            <button class="btn btn-sm" @click="newEnvPrompt">＋ 新建环境</button>
            <button class="btn btn-sm" @click="renameEnvPrompt">重命名</button>
            <button class="btn btn-sm" :disabled="apiEnvState.environments.length <= 1" @click="removeEnvPrompt">删除</button>
          </div>
          <div class="hint">每个环境维护一套独立变量（如 dev / test / prod），保存在本机；发送前会自动替换成当前环境的值，未定义的变量会提示。例如：<code class="mono">baseUrl</code> → <code class="mono">https://api.example.com</code>，URL 中写 <code class="mono" v-pre>{{baseUrl}}/users</code>。</div>
          <div class="api-kv-head" style="grid-template-columns: 1fr 1.4fr 28px"><span>变量名</span><span>值</span><span></span></div>
          <div v-for="(v, i) in vars" :key="'v' + i" class="api-kv-row" style="grid-template-columns: 1fr 1.4fr 28px">
            <input class="input mono" v-model="v.key" placeholder="变量名，如 baseUrl" @input="persistVars" />
            <input class="input mono" v-model="v.value" placeholder="变量值" @input="persistVars" />
            <button class="btn btn-ghost btn-sm icon-only" title="删除变量" @click="removeVar(i)">✕</button>
          </div>
          <div class="api-kv-actions">
            <button class="btn btn-ghost btn-sm" @click="addVar">＋ 添加变量</button>
            <span class="hint">未使用变量不影响请求</span>
          </div>
        </div>
        <div class="modal-foot">
          <button class="btn btn-primary" @click="closeVarModal">完成</button>
        </div>
      </div>
    </div>

    <!-- 请求选项 -->
    <div v-if="optModal" class="modal-mask" @click.self="optModal = false">
      <div class="modal" style="width: 460px">
        <div class="modal-head">
          <h3>请求选项</h3>
          <button class="btn btn-ghost btn-sm" @click="optModal = false">✕</button>
        </div>
        <div class="modal-body" style="gap: 12px">
          <div class="api-form">
            <label>超时时间（秒）</label>
            <input v-model.number="req.options.timeoutSec" type="number" min="1" max="300" class="input mono" style="width: 120px" />
          </div>
          <label class="chk"><input type="checkbox" v-model="req.options.followRedirect" /> 自动跟随 3xx 重定向</label>
          <label class="chk"><input type="checkbox" v-model="req.options.ignoreSsl" /> 忽略 HTTPS 证书校验（自签名证书 / 本地测试用）</label>
          <div class="hint">这些选项会随接口一起保存。</div>
        </div>
        <div class="modal-foot">
          <button class="btn btn-primary" @click="optModal = false">完成</button>
        </div>
      </div>
    </div>

    <!-- 导入 cURL -->
    <div v-if="curlModal.open" class="modal-mask" @click.self="curlModal.open = false">
      <div class="modal" style="width: 680px">
        <div class="modal-head">
          <h3>从 cURL 导入请求</h3>
          <button class="btn btn-ghost btn-sm" @click="curlModal.open = false">✕</button>
        </div>
        <div class="modal-body" style="gap: 10px">
          <div class="hint">粘贴浏览器开发者工具「Copy as cURL」或终端里的 curl 命令，自动解析方法、URL、Headers、Body、Basic Auth。</div>
          <textarea v-model="curlModal.text" class="tool-textarea mono" style="min-height: 200px" spellcheck="false" placeholder="curl 'https://api.example.com/users?page=1' -H 'Accept: application/json' -H 'Authorization: Bearer xxx'"></textarea>
        </div>
        <div class="modal-foot">
          <button class="btn" @click="curlModal.open = false">取消</button>
          <button class="btn btn-primary" @click="importCurl">解析并填入</button>
        </div>
      </div>
    </div>
  </div>
</template>
