import { reactive } from 'vue'
import { api } from './api.js'
import { downloadText, fileStamp } from './exporters.js'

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
  mask: false, // 脱敏显示敏感字段值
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

/** 敏感字段脱敏：对 password / token / secret / phone 等键后面的值替换为 ***。 */
export function maskSensitiveSql(sql) {
  let s = String(sql || '')
  if (!s) return s
  return s.replace(/((?:password|passwd|pwd|token|secret|access[_-]?key|private[_-]?key|phone|mobile|idcard|id_card|identity[_-]?no)\s*[=:]\s*)('[^']*'|"[^"]*"|[^\s,;)]+)/gi, "$1'***'")
}

export function auditSqlText(rec, mask) {
  const s = String((rec && rec.sql) || '（无 SQL）')
  return mask ? maskSensitiveSql(s) : s
}

function csvCell(v) {
  const s = v == null ? '' : String(v)
  return /[",\r\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s
}

export function exportAuditJson(items, mask = false) {
  const rows = (items || []).map((r) => ({ ...r, sql: mask ? maskSensitiveSql(r.sql) : r.sql }))
  const name = `sql-audit-${fileStamp()}.json`
  downloadText(name, JSON.stringify(rows, null, 2), 'application/json;charset=utf-8')
  return { count: rows.length, filename: name }
}

export function exportAuditCsv(items, mask = false) {
  const rows = items || []
  const head = ['时间', '来源', '连接', '地址', '数据库', '状态', '耗时(ms)', '返回/影响行', 'SQL', '错误']
  const lines = [head.map(csvCell).join(',')]
  for (const r of rows) {
    lines.push([
      r.at ? new Date(Number(r.at)).toLocaleString() : '',
      r.source || '查询',
      r.connName || '',
      r.host || '',
      r.database || '',
      r.success ? '成功' : '失败',
      r.elapsedMs == null ? '' : r.elapsedMs,
      r.success ? `${r.rows || 0}/${r.affected || 0}` : '',
      mask ? maskSensitiveSql(r.sql) : (r.sql || ''),
      r.error || ''
    ].map(csvCell).join(','))
  }
  const name = `sql-audit-${fileStamp()}.csv`
  downloadText(name, '\ufeff' + lines.join('\r\n'), 'text/csv;charset=utf-8')
  return { count: rows.length, filename: name }
}
