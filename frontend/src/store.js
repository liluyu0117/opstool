import { reactive, watch } from 'vue'
import { api } from './api.js'
import { toast } from './ui.js'

const DEV_SESSION_KEY = 'ops_dev_session_v1'
function readDevSession() {
  try {
    if (typeof localStorage === 'undefined') return {}
    const raw = JSON.parse(localStorage.getItem(DEV_SESSION_KEY) || '{}')
    return raw && typeof raw === 'object' ? raw : {}
  } catch (e) { return {} }
}
const devSession = readDevSession()

const UI_SESSION_KEY = 'ops_ui_session_v1'
function readUiSession() {
  try {
    if (typeof localStorage === 'undefined') return {}
    const raw = JSON.parse(localStorage.getItem(UI_SESSION_KEY) || '{}')
    return raw && typeof raw === 'object' ? raw : {}
  } catch (e) { return {} }
}
const uiSession = readUiSession()
const VALID_PAGES = ['home', 'dev', 'ops', 'test', 'tools', 'calendar', 'settings']

export const store = reactive({
  page: VALID_PAGES.includes(uiSession.page) ? uiSession.page : 'home',
  connections: [],
  connGroups: [], // connection groups (folders) from /api/connections/groups
  status: {}, // connId -> 'ok' | 'fail'
  modal: null,
  ctx: null,
  notesVersion: 0,
  mysqlSchemaVersion: 0,

  selectedHome: uiSession.selectedHome || null,
  homeSearch: '',

  selectedDb: devSession.selectedDb || null,
  dbSearch: '',
  devConn: devSession.devConn || null,
  devTabs: Array.isArray(devSession.devTabs) ? devSession.devTabs.slice() : [], // opened connection ids (multiple connections can stay open at once)
  devSub: devSession.devSub || null, // 'mysql' | 'redis'
  devLeftTab: ['conn', 'sql', 'audit'].includes(devSession.devLeftTab) ? devSession.devLeftTab : 'conn', // 'conn' | 'sql' | 'audit' (开发页左侧)

  opsTab: ['servers', 'docker', 'files', 'tunnels'].includes(uiSession.opsTab) ? uiSession.opsTab : 'servers',
  opsTerminalConn: null,
  testTab: ['capture', 'api', 'test'].includes(uiSession.testTab) ? uiSession.testTab : 'capture',
  apiPendingSaved: null,
  calendarPending: null,
  dockerSelected: null,
  dockerConnected: null,

  toolCat: ['dev', 'convert', 'encrypt', 'web', 'office', 'notes'].includes(uiSession.toolCat) ? uiSession.toolCat : 'dev',
  toolKey: uiSession.toolKey || 'json',
  noteId: uiSession.noteId || null,
  noteSearch: ''
})

// Persist dev navigation/session across app reloads (workbenches themselves stay alive via KeepAlive).
function saveDevSession() {
  try {
    if (typeof localStorage === 'undefined') return
    localStorage.setItem(DEV_SESSION_KEY, JSON.stringify({
      selectedDb: store.selectedDb,
      devConn: store.devConn,
      devTabs: store.devTabs || [],
      devSub: store.devSub,
      devLeftTab: store.devLeftTab
    }))
  } catch (e) { /* ignore */ }
}
function saveUiSession() {
  try {
    if (typeof localStorage === 'undefined') return
    localStorage.setItem(UI_SESSION_KEY, JSON.stringify({
      page: store.page,
      opsTab: store.opsTab,
      testTab: store.testTab,
      toolCat: store.toolCat,
      toolKey: store.toolKey,
      noteId: store.noteId,
      selectedHome: store.selectedHome
    }))
  } catch (e) { /* ignore */ }
}
try {
  watch(() => [store.selectedDb, store.devConn, store.devTabs, store.devSub, store.devLeftTab], saveDevSession, { deep: true })
  watch(() => [store.page, store.opsTab, store.testTab, store.toolCat, store.toolKey, store.noteId, store.selectedHome], saveUiSession, { deep: true })
} catch (e) { /* ignore */ }

export async function loadConnections() {
  const [conns, groups] = await Promise.all([
    api.get('/api/connections'),
    api.get('/api/connections/groups').catch(() => store.connGroups || [])
  ])
  store.connections = Array.isArray(conns) ? conns : []
  store.connGroups = Array.isArray(groups) ? groups : []
  if (store.selectedHome && !store.connections.some((c) => c.id === store.selectedHome)) store.selectedHome = null
  if (!store.selectedHome && store.connections.length) store.selectedHome = store.connections[0].id

  const dbConns = store.connections.filter((c) => c.type === 'MYSQL' || c.type === 'REDIS')
  if (store.selectedDb && !dbConns.some((c) => c.id === store.selectedDb)) store.selectedDb = null
  if (!store.selectedDb && dbConns.length) store.selectedDb = dbConns[0].id
  store.devTabs = (store.devTabs || []).filter((id) => store.connections.some((c) => c.id === id))
  if (store.devConn && !store.devTabs.includes(store.devConn)) {
    store.devConn = store.devTabs.length ? store.devTabs[store.devTabs.length - 1] : null
    const active = store.devConn ? store.connections.find((c) => c.id === store.devConn) : null
    store.devSub = active ? (active.type === 'REDIS' ? 'redis' : 'mysql') : null
  }
  return store.connections
}

export function findConn(id) {
  return store.connections.find((c) => c.id === id)
}

// ---------- connection groups (folders) ----------
export async function createConnGroup(name) {
  const g = await api.post('/api/connections/groups', { name })
  store.connGroups.push(g)
  return g
}

export async function renameConnGroup(id, name) {
  const g = await api.put('/api/connections/groups/' + id, { name })
  const i = store.connGroups.findIndex((x) => x.id === id)
  if (i >= 0) store.connGroups.splice(i, 1, g)
  return g
}

export async function deleteConnGroup(id) {
  await api.del('/api/connections/groups/' + id)
  store.connGroups = store.connGroups.filter((g) => g.id !== id)
  for (const c of store.connections) {
    if (c.groupId === id) c.groupId = ''
  }
}

export async function moveConnToGroup(connId, groupId) {
  const c = await api.put('/api/connections/' + connId + '/group', { groupId: groupId || '' })
  const i = store.connections.findIndex((x) => x.id === connId)
  if (i >= 0) store.connections.splice(i, 1, c)
  return c
}

export function openModal(m) {
  store.modal = m
}

export function closeModal() {
  store.modal = null
}

// Approximate rendered height of a context menu so it can be kept inside the viewport.
export function ctxMenuHeight(items) {
  let h = 10
  for (const it of items || []) h += it && it.sep ? 11 : 29
  return h
}

export function openCtx(ev, items, opts = {}) {
  if (ev && typeof ev.preventDefault === 'function') ev.preventDefault()
  if (ev && typeof ev.stopPropagation === 'function') ev.stopPropagation()
  let x = ev ? ev.clientX : 0
  let y = ev ? ev.clientY : 0
  if (opts && opts.anchorRect) {
    const r = opts.anchorRect
    const h = ctxMenuHeight(items)
    x = Math.max(6, r.right - 216)
    const below = r.bottom + 6
    if (opts.above || below + h > window.innerHeight - 6) y = Math.max(6, r.top - h - 6)
    else y = below
  }
  store.ctx = { x, y, items }
}

export function closeCtx() {
  store.ctx = null
}

export function handleCtxItem(item) {
  closeCtx()
  if (item && typeof item.action === 'function') {
    try {
      item.action()
    } catch (e) {
      toast(e.message || '操作失败', 'error')
    }
  }
}

export function markStatus(id, s) {
  store.status[id] = s
}

export function openConn(c) {
  if (!c) return
  if (c.type === 'SSH') {
    store.page = 'ops'
    store.opsTab = 'servers'
    store.opsTerminalConn = c.id
  } else {
    if (!store.devTabs.includes(c.id)) store.devTabs.push(c.id)
    store.page = 'dev'
    store.selectedDb = c.id
    store.devConn = c.id
    store.devSub = c.type === 'MYSQL' ? 'mysql' : 'redis'
  }
}

export function go(p) {
  if (p === 'notes') {
    store.page = 'tools'
    store.toolCat = 'notes'
    return
  }
  store.page = p
}
