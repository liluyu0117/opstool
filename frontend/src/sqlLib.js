import { reactive, watch } from 'vue'
import { api } from './api.js'
import { toast } from './ui.js'

export const DEFAULT_SQL_CATEGORIES = ['上线前执行', '取数 SQL', '数据修复', '运维']

// Global SQL library state shared by the left sidebar (DevView), the workspace (SqlLibrary.vue)
// and the MySQL workbench (query toolbar / editor context menu).
const ACTIVE_ID_KEY = 'ops_sqllib_active_id_v1'
function readActiveId() {
  try { return localStorage.getItem(ACTIVE_ID_KEY) || '' } catch (e) { return '' }
}
export const sqlLib = reactive({
  loaded: false,
  loading: false,
  scripts: [],
  categories: DEFAULT_SQL_CATEGORIES.slice(),
  activeId: readActiveId(),
  q: '',
  category: 'all',
  tag: '',
  // one-shot request to open a script in a query tab of a workbench
  pendingQuery: null, // { connId, db, sql, title, scriptId, nonce }
  // ask DevView to activate (or open) the workbench of connId and switch back to 数据库连接
  focusConn: null // { connId, nonce }
})

watch(() => sqlLib.activeId, (id) => {
  try {
    if (id) localStorage.setItem(ACTIVE_ID_KEY, id)
    else localStorage.removeItem(ACTIVE_ID_KEY)
  } catch (e) { /* ignore */ }
})

export async function loadSqlLib(force = false) {
  if (sqlLib.loading) return
  if (sqlLib.loaded && !force) return
  sqlLib.loading = true
  try {
    const res = await api.get('/api/sql-library')
    sqlLib.scripts = res.scripts || []
    sqlLib.categories = (res.categories && res.categories.length) ? res.categories : DEFAULT_SQL_CATEGORIES.slice()
    sqlLib.loaded = true
    if (sqlLib.activeId && !sqlLib.scripts.some((s) => s.id === sqlLib.activeId)) sqlLib.activeId = ''
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    sqlLib.loading = false
  }
}

export function findScript(id) {
  return (sqlLib.scripts || []).find((s) => s.id === id)
}

export async function createScript(data) {
  const s = await api.post('/api/sql-library', data)
  sqlLib.scripts.unshift(s)
  sqlLib.activeId = s.id
  if (s.category && !sqlLib.categories.includes(s.category)) sqlLib.categories.push(s.category)
  return s
}

export async function newSqlScript() {
  try {
    const s = await createScript({
      name: '未命名 SQL',
      description: '',
      category: sqlLib.category && sqlLib.category !== 'all' ? sqlLib.category : '上线前执行',
      tags: [],
      sql: ''
    })
    toast('已新建脚本，请在右侧编辑', 'success')
    return s
  } catch (e) {
    toast(e.message, 'error', 5000)
    return null
  }
}

export async function saveScript(id, data) {
  const s = await api.put('/api/sql-library/' + id, data)
  const i = sqlLib.scripts.findIndex((x) => x.id === id)
  if (i >= 0) sqlLib.scripts.splice(i, 1, s)
  else sqlLib.scripts.unshift(s)
  if (s.category && !sqlLib.categories.includes(s.category)) sqlLib.categories.push(s.category)
  return s
}

export async function deleteScript(id) {
  await api.del('/api/sql-library/' + id)
  sqlLib.scripts = sqlLib.scripts.filter((s) => s.id !== id)
  if (sqlLib.activeId === id) sqlLib.activeId = ''
}

export async function recordExecution(id, rec) {
  try {
    const s = await api.post(`/api/sql-library/${id}/executions`, rec)
    const i = sqlLib.scripts.findIndex((x) => x.id === id)
    if (i >= 0) sqlLib.scripts.splice(i, 1, s)
  } catch (e) {
    // execution history is best-effort
  }
}

// Open a SQL library script in a query tab of the workbench bound to connId.
export function openInQuery(connId, db, sql, title, scriptId = '') {
  const nonce = Date.now()
  sqlLib.pendingQuery = { connId, db: db || '', sql: sql || '', title: title || 'SQL 库', scriptId: scriptId || '', nonce }
  sqlLib.focusConn = { connId, nonce }
}
