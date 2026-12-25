import { reactive } from 'vue'
import { api } from './api.js'

// SQL audit trail: every SQL executed by the backend (query page, SQL library, table data browsing /
// edits, DDL, scripts, table designer) is recorded server-side and listed in the 开发 page sidebar.
export const sqlAudit = reactive({
  loaded: false,
  loading: false,
  items: [],
  total: 0,
  max: 2000,
  q: '',
  source: 'all',
  status: 'all',
  selected: null, // record currently shown in the right-side detail view
  error: ''
})

export const AUDIT_STATUS_OPTIONS = [
  { label: '全部状态', value: 'all' },
  { label: '成功', value: 'ok' },
  { label: '失败', value: 'fail' }
]

export async function loadSqlAudit(silent = false) {
  if (sqlAudit.loading) return
  sqlAudit.loading = true
  try {
    const res = await api.get('/api/sql-audit?limit=500')
    sqlAudit.items = res.items || []
    sqlAudit.total = res.total || 0
    sqlAudit.max = res.max || 2000
    sqlAudit.loaded = true
    sqlAudit.error = ''
  } catch (e) {
    if (!silent) sqlAudit.error = e.message || '加载 SQL 审计失败'
  } finally {
    sqlAudit.loading = false
  }
}

export async function clearSqlAudit() {
  await api.del('/api/sql-audit')
  sqlAudit.items = []
  sqlAudit.total = 0
  sqlAudit.selected = null
}

export function auditSourceOptions(items) {
  const seen = []
  for (const r of items || []) {
    const s = r.source || '查询'
    if (!seen.includes(s)) seen.push(s)
  }
  return [{ label: '全部来源', value: 'all' }].concat(seen.map((s) => ({ label: s, value: s })))
}

export function filterAuditItems(items, q, source, status) {
  const kw = String(q || '').trim().toLowerCase()
  return (items || []).filter((r) => {
    if (source && source !== 'all' && (r.source || '查询') !== source) return false
    if (status === 'ok' && !r.success) return false
    if (status === 'fail' && r.success) return false
    if (!kw) return true
    const hay = [r.sql, r.connName, r.database, r.source, r.error, r.host].join(' ').toLowerCase()
    return hay.includes(kw)
  })
}
