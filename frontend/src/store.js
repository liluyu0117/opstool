import { reactive } from 'vue'
import { api } from './api.js'
import { toast } from './ui.js'

export const store = reactive({
  page: 'home',
  connections: [],
  connGroups: [], // connection groups (folders) from /api/connections/groups
  status: {}, // connId -> 'ok' | 'fail'
  modal: null,
  ctx: null,
  notesVersion: 0,
  mysqlSchemaVersion: 0,

  selectedHome: null,
  homeSearch: '',

  selectedDb: null,
  dbSearch: '',
  devConn: null,
  devTabs: [], // opened connection ids (multiple connections can stay open at once)
  devSub: null, // 'mysql' | 'redis'
  devLeftTab: 'conn', // 'conn' | 'sql' (开发页左侧：数据库连接 / SQL 库)

  opsTab: 'servers',
  opsTerminalConn: null,
  dockerSelected: null,
  dockerConnected: null,

  toolCat: 'dev',
  toolKey: 'json',
  noteId: null,
  noteSearch: ''
})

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

export function openCtx(ev, items) {
  ev.preventDefault()
  ev.stopPropagation()
  store.ctx = { x: ev.clientX, y: ev.clientY, items }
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
