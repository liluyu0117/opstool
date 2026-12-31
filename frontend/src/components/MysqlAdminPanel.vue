<script setup>
import { ref, reactive, computed, onMounted, watch, nextTick } from 'vue'
import { api } from '../api.js'
import { store } from '../store.js'
import { toast, copyText, askConfirm, fmtSize } from '../ui.js'
import DropSelect from './DropSelect.vue'
import * as XLSX from 'xlsx'
import { downloadText, downloadBlob, buildCsv, buildJson, buildXlsx, buildInsertSql, safeFileName, fileStamp } from '../exporters.js'

const props = defineProps({
  connId: { type: String, required: true },
  database: { type: String, default: '' },
  table: { type: String, default: '' },
  initialTab: { type: String, default: 'export' }
})
const emit = defineEmits(['close', 'refresh', 'new-query'])

const TABS = [
  { key: 'export', label: '数据导出' },
  { key: 'import', label: '数据导入' },
  { key: 'dict', label: '数据字典' },
  { key: 'server', label: '服务器' },
  { key: 'objects', label: '对象管理' },
  { key: 'restore', label: 'SQL 恢复' },
  { key: 'sync', label: '对比同步' },
  { key: 'users', label: '用户权限' },
  { key: 'generate', label: '测试数据' },
  { key: 'er', label: 'ER 图' }
]
const tab = ref(props.initialTab || 'export')
const dbs = ref([])
const db = ref(props.database || '')
const tables = ref([])
const cols = ref([])

const connOptions = computed(() => (store.connections || []).filter((c) => c.type === 'MYSQL').map((c) => ({ label: c.name + ' (' + c.host + ':' + c.port + ')', value: c.id })))
const dbOptions = computed(() => dbs.value.map((d) => ({ label: d.name || d, value: d.name || d })))
const tableNames = computed(() => tables.value.map((t) => (typeof t === 'string' ? t : t.name)))
const tableOptions = computed(() => tableNames.value.map((t) => ({ label: t, value: t })))

async function loadDbs() {
  try { dbs.value = (await api.get('/api/mysql/databases?connId=' + encodeURIComponent(props.connId))) || [] } catch (e) { toast(e.message, 'error', 4000) }
}
async function loadTables() {
  tables.value = []
  if (!db.value) return
  try {
    const res = await api.get('/api/mysql/objects?connId=' + encodeURIComponent(props.connId) + '&database=' + encodeURIComponent(db.value))
    tables.value = res.tables || []
  } catch (e) { toast(e.message, 'error', 4000) }
}
async function loadCols(table) {
  cols.value = []
  if (!table || !db.value) return
  try {
    const res = await api.get('/api/mysql/table-meta?connId=' + encodeURIComponent(props.connId) + '&database=' + encodeURIComponent(db.value) + '&table=' + encodeURIComponent(table))
    cols.value = (res.columns || []).map((c) => c.name || c.label || c)
  } catch (e) { toast(e.message, 'error', 4000) }
}

/* ---------- export ---------- */
const exp = reactive({ table: props.table || '', columns: [], filter: '', limit: 10000, loading: false, result: null })
watch(() => exp.table, (t) => { loadCols(t); exp.columns = [] })
const expColOptions = computed(() => cols.value.map((c) => ({ label: c, value: c })))
async function doExport(format) {
  if (!db.value || !exp.table) return toast('请选择数据库和表', 'error')
  exp.loading = true
  try {
    const qs = new URLSearchParams({ connId: props.connId, database: db.value, table: exp.table, limit: String(exp.limit || 10000) })
    if (exp.columns.length) qs.set('columns', JSON.stringify(exp.columns))
    if (exp.filter.trim()) qs.set('filter', exp.filter.trim())
    const res = await api.get('/api/mysql/export-rows?' + qs.toString())
    exp.result = res
    const labels = (res.columns || []).map((c) => c.label)
    const stamp = fileStamp()
    const base = safeFileName(db.value + '_' + exp.table)
    if (format === 'csv') downloadText(base + '-' + stamp + '.csv', buildCsv(labels, res.rows || []), 'text/csv;charset=utf-8')
    else if (format === 'json') downloadText(base + '-' + stamp + '.json', buildJson(labels, res.rows || []), 'application/json;charset=utf-8')
    else if (format === 'sql') downloadText(base + '-' + stamp + '.sql', buildInsertSql(labels, res.rows || [], exp.table), 'text/plain;charset=utf-8')
    else if (format === 'xlsx') downloadBlob(base + '-' + stamp + '.xlsx', buildXlsx(labels, res.rows || [], exp.table))
    toast('已导出 ' + (res.count || 0) + ' 行', 'success')
  } catch (e) { toast(e.message, 'error', 6000) } finally { exp.loading = false }
}

/* ---------- import ---------- */
const imp = reactive({ table: props.table || '', fileName: '', headers: [], rows: [], mapping: {}, mode: 'insert', loading: false, result: null, preview: [] })
function parseCsv(text) {
  const rows = []
  let row = [], cur = '', inQ = false
  for (let i = 0; i < text.length; i++) {
    const ch = text[i]
    if (inQ) {
      if (ch === '"') {
        if (text[i + 1] === '"') { cur += '"'; i++ } else inQ = false
      } else cur += ch
    } else if (ch === '"') inQ = true
    else if (ch === ',') { row.push(cur); cur = '' }
    else if (ch === '\n') { row.push(cur); cur = ''; if (row.some((x) => x !== '')) rows.push(row); row = [] }
    else if (ch === '\r') { /* skip */ }
    else cur += ch
  }
  if (cur.length || row.length) { row.push(cur); if (row.some((x) => x !== '')) rows.push(row) }
  return rows
}
async function onImportFile(ev) {
  const f = ev.target.files?.[0]
  ev.target.value = ''
  if (!f) return
  imp.fileName = f.name
  imp.result = null
  const text = await f.text()
  if (/\.xlsx?$/i.test(f.name)) {
    try {
      const wb = XLSX.read(await f.arrayBuffer(), { type: 'array' })
      const ws = wb.Sheets[wb.SheetNames[0]]
      const aoa = XLSX.utils.sheet_to_json(ws, { header: 1, defval: '' })
      if (!aoa.length) { toast('Excel 文件内容为空', 'error'); return }
      imp.headers = (aoa[0] || []).map((x, i) => String(x == null ? '' : x).trim() || ('列' + (i + 1)))
      imp.rows = aoa.slice(1).map((r) => imp.headers.map((_, i) => (r[i] === undefined || r[i] === null ? '' : String(r[i]))))
      imp.mapping = {}
      for (const h of imp.headers) imp.mapping[h] = h
      imp.preview = imp.rows.slice(0, 8)
      if (imp.table) await loadCols(imp.table)
      return
    } catch (e) { toast('Excel 解析失败：' + e.message, 'error', 5000); return }
  } else if (/\.json$/i.test(f.name)) {
    try {
      const data = JSON.parse(text)
      const arr = Array.isArray(data) ? data : [data]
      const hs = []
      for (const r of arr.slice(0, 500)) if (r && typeof r === 'object') for (const k of Object.keys(r)) if (!hs.includes(k)) hs.push(k)
      imp.headers = hs
      imp.rows = arr.map((r) => hs.map((h) => (r && r[h] !== undefined && r[h] !== null ? String(r[h]) : '')))
    } catch (e) { toast('JSON 解析失败：' + e.message, 'error'); return }
  } else if (/\.sql$/i.test(f.name)) {
    tab.value = 'restore'
    restore.sql = text
    restore.fileName = f.name
    toast('检测到 SQL 文件，已切换到「SQL 恢复」页签', 'info')
    return
  } else {
    const rows = parseCsv(text)
    if (!rows.length) { toast('文件内容为空', 'error'); return }
    imp.headers = rows[0]
    imp.rows = rows.slice(1).map((r) => imp.headers.map((_, i) => (r[i] === undefined ? '' : r[i])))
  }
  imp.mapping = {}
  for (const h of imp.headers) imp.mapping[h] = h
  imp.preview = imp.rows.slice(0, 8)
  if (imp.table) await loadCols(imp.table)
}
async function doImport() {
  if (!db.value || !imp.table) return toast('请选择数据库和目标表', 'error')
  if (!imp.headers.length) return toast('请先选择导入文件', 'error')
  if (!cols.value.length) await loadCols(imp.table)
  const targetCols = []
  const srcIdxs = []
  for (const h of imp.headers) {
    const t = imp.mapping[h]
    if (t && cols.value.includes(t) && !targetCols.includes(t)) { targetCols.push(t); srcIdxs.push(imp.headers.indexOf(h)) }
  }
  if (!targetCols.length) return toast('请至少映射一个字段', 'error')
  if (imp.rows.length > 10000) return toast('单次最多导入 10000 行，请拆分文件', 'error')
  const rows = imp.rows.map((r) => srcIdxs.map((i) => (r[i] === '' ? null : r[i])))
  imp.loading = true
  imp.result = null
  try {
    const res = await api.post('/api/mysql/import-rows', { connId: props.connId, database: db.value, table: imp.table, columns: targetCols, rows, mode: imp.mode })
    imp.result = res
    toast('导入完成：成功 ' + res.success + ' 行' + (res.failed ? '，失败 ' + res.failed + ' 行' : ''), res.failed ? 'info' : 'success', 4000)
  } catch (e) { toast(e.message, 'error', 6000) } finally { imp.loading = false }
}

/* ---------- data dictionary ---------- */
const dict = reactive({ table: '', format: 'markdown', result: null, loading: false })
async function loadDict() {
  if (!db.value) return toast('请选择数据库', 'error')
  dict.loading = true
  try {
    dict.result = await api.get('/api/mysql/data-dictionary?connId=' + encodeURIComponent(props.connId) + '&database=' + encodeURIComponent(db.value) + (dict.table ? '&table=' + encodeURIComponent(dict.table) : ''))
  } catch (e) { toast(e.message, 'error', 6000) } finally { dict.loading = false }
}
function copyDict() { if (!dict.result) return; copyText(dict.format === 'html' ? dict.result.html : dict.result.markdown, '数据字典') }
function downloadDict() {
  if (!dict.result) return
  if (dict.format === 'html') downloadText(safeFileName(dict.result.filename || 'data-dictionary') + '.html', dict.result.html, 'text/html;charset=utf-8')
  else downloadText(safeFileName(dict.result.filename || 'data-dictionary') + '.md', dict.result.markdown, 'text/markdown;charset=utf-8')
}

/* ---------- server ---------- */
const server = reactive({ load: false, processes: [], status: [], vars: [], sub: 'processes', q: '', statusQ: '', varQ: '' })
async function loadServer() {
  server.load = true
  try {
    const res = await api.get('/api/mysql/server-info?connId=' + encodeURIComponent(props.connId))
    server.processes = res.processes || []
    server.status = res.status || []
    server.vars = res.variables || []
  } catch (e) { toast(e.message, 'error', 6000) } finally { server.load = false }
}
const filteredProcesses = computed(() => {
  const q = server.q.trim().toLowerCase()
  return server.processes.filter((p) => !q || JSON.stringify(p).toLowerCase().includes(q))
})
const filteredStatus = computed(() => server.status.filter((s) => !server.statusQ || String(s.name).toLowerCase().includes(server.statusQ.toLowerCase())))
const filteredVars = computed(() => server.vars.filter((s) => !server.varQ || String(s.name).toLowerCase().includes(server.varQ.toLowerCase())))
async function killProc(p) {
  const id = p.Id ?? p.id
  if (!(await askConfirm('确定结束会话 ' + id + ' 吗？', '结束会话'))) return
  try { await api.post('/api/mysql/kill', { connId: props.connId, id }); toast('已结束会话', 'success'); loadServer() } catch (e) { toast(e.message, 'error') }
}

/* ---------- objects ---------- */
const obj = reactive({ kind: 'views', items: [], ddl: '', ddlName: '', loading: false })
const OBJ_KINDS = [
  { label: '视图', value: 'views' }, { label: '存储过程', value: 'procedures' }, { label: '函数', value: 'functions' },
  { label: '触发器', value: 'triggers' }, { label: '事件', value: 'events' }
]
const kindLabel = computed(() => (OBJ_KINDS.find((k) => k.value === obj.kind) || {}).label || '')
async function loadObjects() {
  if (!db.value) return
  obj.loading = true
  try { obj.items = await api.get('/api/mysql/object-list?connId=' + encodeURIComponent(props.connId) + '&database=' + encodeURIComponent(db.value) + '&kind=' + obj.kind) }
  catch (e) { toast(e.message, 'error', 6000); obj.items = [] } finally { obj.loading = false }
}
async function viewDdl(it) {
  try {
    const res = await api.get('/api/mysql/object-ddl?connId=' + encodeURIComponent(props.connId) + '&database=' + encodeURIComponent(db.value) + '&kind=' + obj.kind + '&name=' + encodeURIComponent(it.name))
    obj.ddl = res.ddl || ''
    obj.ddlName = it.name
  } catch (e) { toast(e.message, 'error', 6000) }
}
function newObjectTemplate() {
  const dbq = '`' + db.value.replace(/`/g, '``') + '`'
  const tpl = {
    views: 'CREATE OR REPLACE VIEW ' + dbq + '.`v_new` AS\nSELECT * FROM ' + dbq + '.`table_name`;',
    procedures: 'DELIMITER $$\nCREATE PROCEDURE ' + dbq + '.`p_new`()\nBEGIN\n  SELECT 1;\nEND$$\nDELIMITER ;',
    functions: 'DELIMITER $$\nCREATE FUNCTION ' + dbq + '.`f_new`(x INT) RETURNS INT\nDETERMINISTIC\nBEGIN\n  RETURN x;\nEND$$\nDELIMITER ;',
    triggers: 'CREATE TRIGGER ' + dbq + '.`trg_new` BEFORE INSERT ON ' + dbq + '.`table_name`\nFOR EACH ROW\nBEGIN\n  SET NEW.id = NEW.id;\nEND;',
    events: 'CREATE EVENT ' + dbq + '.`ev_new`\nON SCHEDULE EVERY 1 DAY\nDO DELETE FROM ' + dbq + '.`table_name` WHERE id < 0;'
  }
  obj.ddl = tpl[obj.kind] || ''
  obj.ddlName = '新建' + kindLabel.value
}
async function execObjDdl() {
  if (!obj.ddl.trim()) return
  if (!(await askConfirm('确定执行编辑器中的 SQL 吗？', '执行对象定义'))) return
  try {
    await api.post('/api/mysql/ddl', { connId: props.connId, database: db.value, sql: obj.ddl })
    toast('执行成功', 'success')
    loadObjects()
    emit('refresh')
  } catch (e) { toast(e.message, 'error', 7000) }
}
async function dropObj(it) {
  const table = obj.kind === 'views' ? 'VIEW' : obj.kind === 'procedures' ? 'PROCEDURE' : obj.kind === 'functions' ? 'FUNCTION' : obj.kind === 'triggers' ? 'TRIGGER' : 'EVENT'
  if (!(await askConfirm('确定删除' + kindLabel.value + '「' + it.name + '」吗？', '删除' + kindLabel.value))) return
  try {
    await api.post('/api/mysql/ddl', { connId: props.connId, database: db.value, sql: 'DROP ' + table + ' IF EXISTS `' + db.value.replace(/`/g, '``') + '`.`' + it.name.replace(/`/g, '``') + '`' })
    toast('已删除', 'success'); loadObjects()
  } catch (e) { toast(e.message, 'error', 7000) }
}

/* ---------- restore ---------- */
const restore = reactive({ fileName: '', sql: '', stopOnError: false, loading: false, result: null, db: '' })
async function onRestoreFile(ev) {
  const f = ev.target.files?.[0]
  ev.target.value = ''
  if (!f) return
  restore.fileName = f.name
  restore.sql = await f.text()
  restore.result = null
}
async function runRestore() {
  if (!restore.sql.trim()) return toast('请选择 SQL 文件', 'error')
  if (!(restore.db || db.value)) return toast('请选择目标数据库', 'error')
  restore.loading = true
  restore.result = null
  try {
    restore.result = await api.post('/api/mysql/restore-sql', { connId: props.connId, database: restore.db || db.value, sql: restore.sql, stopOnError: restore.stopOnError })
    toast('恢复完成：成功 ' + restore.result.success + ' 条' + (restore.result.failed ? '，失败 ' + restore.result.failed + ' 条' : ''), restore.result.failed ? 'info' : 'success', 4000)
    emit('refresh')
  } catch (e) { toast(e.message, 'error', 7000) } finally { restore.loading = false }
}

/* ---------- sync compare ---------- */
const sync = reactive({
  sourceConnId: props.connId, sourceDb: props.database || '', targetConnId: props.connId, targetDb: '',
  sourceDbs: [], targetDbs: [], sourceTables: [], targetTables: [],
  mode: 'schema', sourceTable: '', targetTable: '', result: null, loading: false, applying: false, applyResult: null
})
async function loadSyncDbs(which) {
  const cid = which === 'source' ? sync.sourceConnId : sync.targetConnId
  if (!cid) return
  try {
    const arr = (await api.get('/api/mysql/databases?connId=' + encodeURIComponent(cid))) || []
    if (which === 'source') { sync.sourceDbs = arr.map((x) => x.name || x); if (!sync.sourceDb && sync.sourceDbs.length) sync.sourceDb = sync.sourceDbs[0] }
    else { sync.targetDbs = arr.map((x) => x.name || x); if (!sync.targetDb && sync.targetDbs.length) sync.targetDb = sync.targetDbs[0] }
  } catch (e) { toast(e.message, 'error', 5000) }
}
async function loadSyncTables(which) {
  const cid = which === 'source' ? sync.sourceConnId : sync.targetConnId
  const d = which === 'source' ? sync.sourceDb : sync.targetDb
  if (!cid || !d) return
  try {
    const res = await api.get('/api/mysql/objects?connId=' + encodeURIComponent(cid) + '&database=' + encodeURIComponent(d))
    const names = (res.tables || []).map((t) => t.name)
    if (which === 'source') { sync.sourceTables = names; if (!sync.sourceTable && names.length) sync.sourceTable = names[0] }
    else { sync.targetTables = names; if (!sync.targetTable && names.length) sync.targetTable = names[0] }
  } catch (e) { toast(e.message, 'error', 5000) }
}
async function runCompare() {
  if (!sync.sourceConnId || !sync.sourceDb || !sync.targetConnId || !sync.targetDb) return toast('请选择源和目标连接/数据库', 'error')
  sync.loading = true; sync.result = null; sync.applyResult = null
  try {
    if (sync.mode === 'schema') {
      sync.result = await api.post('/api/mysql/schema-compare', { sourceConnId: sync.sourceConnId, sourceDatabase: sync.sourceDb, targetConnId: sync.targetConnId, targetDatabase: sync.targetDb })
    } else {
      if (!sync.sourceTable || !sync.targetTable) return toast('请选择源表和目标表', 'error')
      sync.result = await api.post('/api/mysql/data-compare', { sourceConnId: sync.sourceConnId, sourceDatabase: sync.sourceDb, sourceTable: sync.sourceTable, targetConnId: sync.targetConnId, targetDatabase: sync.targetDb, targetTable: sync.targetTable })
    }
  } catch (e) { toast(e.message, 'error', 7000) } finally { sync.loading = false }
}
async function applySync() {
  if (!sync.result || !(sync.result.statements || []).length) return
  if (!(await askConfirm('将在目标库「' + sync.targetDb + '」执行 ' + sync.result.statements.length + ' 条 SQL，继续吗？', '执行同步'))) return
  sync.applying = true
  try {
    sync.applyResult = await api.post('/api/mysql/apply-statements', { connId: sync.targetConnId, database: sync.targetDb, statements: sync.result.statements, stopOnError: true })
    const fails = (sync.applyResult || []).filter((r) => !r.ok)
    toast(fails.length ? '同步完成，但有 ' + fails.length + ' 条失败' : '同步执行成功', fails.length ? 'info' : 'success', 4000)
    emit('refresh')
  } catch (e) { toast(e.message, 'error', 7000) } finally { sync.applying = false }
}

/* ---------- users ---------- */
const users = reactive({ list: [], loading: false, user: '', host: '%', password: '', grantUser: '', grantHost: '%', grantDb: '', privileges: 'SELECT,INSERT,UPDATE,DELETE', action: 'grant' })
async function loadUsers() {
  users.loading = true
  try { users.list = await api.get('/api/mysql/users?connId=' + encodeURIComponent(props.connId)) }
  catch (e) { toast(e.message, 'error', 6000) } finally { users.loading = false }
}
async function createUser() {
  if (!users.user.trim()) return toast('请输入用户名', 'error')
  try { await api.post('/api/mysql/users', { connId: props.connId, user: users.user.trim(), host: users.host.trim() || '%', password: users.password }); toast('用户已创建', 'success'); users.user = ''; users.password = ''; loadUsers() }
  catch (e) { toast(e.message, 'error', 6000) }
}
async function userPriv(action, u, h) {
  const user = u || users.grantUser
  const host = h || users.grantHost
  if (!user) return toast('请输入用户名', 'error')
  if (action === 'drop' && !(await askConfirm('确定删除用户 ' + user + '@' + host + ' 吗？', '删除用户'))) return
  try {
    await api.post('/api/mysql/user-privilege', { connId: props.connId, action, user, host, database: users.grantDb.trim(), privileges: users.privileges.trim() })
    toast('操作成功', 'success'); loadUsers()
  } catch (e) { toast(e.message, 'error', 6000) }
}

/* ---------- generate data ---------- */
const gen = reactive({ table: props.table || '', count: 10, overrides: '{}', loading: false })
async function runGenerate() {
  if (!db.value || !gen.table) return toast('请选择数据库和表', 'error')
  let overrides = {}
  try { overrides = JSON.parse(gen.overrides || '{}') } catch (e) { return toast('覆盖值必须是合法 JSON 对象', 'error') }
  gen.loading = true
  try {
    const res = await api.post('/api/mysql/generate-data', { connId: props.connId, database: db.value, table: gen.table, count: gen.count, overrides })
    toast('已生成 ' + res.inserted + ' 行测试数据', 'success', 3000)
    emit('refresh')
  } catch (e) { toast(e.message, 'error', 7000) } finally { gen.loading = false }
}

/* ---------- ER ---------- */
const er = reactive({ data: null, loading: false, svg: '' })
async function loadEr() {
  if (!db.value) return toast('请选择数据库', 'error')
  er.loading = true
  try {
    er.data = await api.get('/api/mysql/er-diagram?connId=' + encodeURIComponent(props.connId) + '&database=' + encodeURIComponent(db.value))
    er.svg = buildErSvg(er.data)
  } catch (e) { toast(e.message, 'error', 6000) } finally { er.loading = false }
}
function buildErSvg(data) {
  const tables = data.tables || []
  const edges = data.edges || []
  const cols = Math.max(1, Math.ceil(Math.sqrt(tables.length)))
  const boxW = 220, colH = 20, gapX = 50, gapY = 45
  const pos = {}
  let maxH = 0
  tables.forEach((t, i) => {
    const x = (i % cols) * (boxW + gapX) + 20
    const y = Math.floor(i / cols) * 300 + 20
    const h = 30 + (t.columns || []).length * colH + 8
    pos[t.name] = { x, y, w: boxW, h }
  })
  // layout rows based on max height per row would overlap if column counts differ; simple stagger by row using 300px
  let maxX = 0, maxY = 0
  Object.values(pos).forEach((p) => { maxX = Math.max(maxX, p.x + p.w + 20); maxY = Math.max(maxY, p.y + p.h + 20) })
  let svg = '<svg xmlns="http://www.w3.org/2000/svg" width="' + maxX + '" height="' + maxY + '" viewBox="0 0 ' + maxX + ' ' + maxY + '">'
  svg += '<rect width="100%" height="100%" fill="#ffffff"/><defs><marker id="arr" markerWidth="8" markerHeight="8" refX="7" refY="4" orient="auto"><path d="M0,0 L8,4 L0,8 Z" fill="#7c3aed"/></marker></defs>'
  for (const e of edges) {
    const a = pos[e.from], b = pos[e.to]
    if (!a || !b) continue
    const x1 = a.x + a.w, y1 = a.y + 24, x2 = b.x, y2 = b.y + 24
    const mx = (x1 + x2) / 2
    svg += '<path d="M' + x1 + ',' + y1 + ' C' + mx + ',' + y1 + ' ' + mx + ',' + y2 + ' ' + x2 + ',' + y2 + '" fill="none" stroke="#7c3aed" stroke-width="1.4" marker-end="url(#arr)"/>'
  }
  for (const t of tables) {
    const p = pos[t.name]
    svg += '<rect x="' + p.x + '" y="' + p.y + '" width="' + p.w + '" height="' + p.h + '" rx="8" fill="#f8fafc" stroke="#cbd5e1"/>'
    svg += '<rect x="' + p.x + '" y="' + p.y + '" width="' + p.w + '" height="28" rx="8" fill="#e8f7ec" stroke="#cbd5e1"/>'
    svg += '<text x="' + (p.x + 10) + '" y="' + (p.y + 19) + '" font-size="12" font-weight="700" fill="#111827">' + esc(t.name) + '</text>'
    let cy = p.y + 44
    for (const c of (t.columns || [])) {
      const key = c.key === 'PRI' ? '🔑 ' : (c.key === 'MUL' ? '↗ ' : '')
      const txt = key + c.name + ' : ' + c.type
      svg += '<text x="' + (p.x + 10) + '" y="' + cy + '" font-size="10.5" fill="' + (c.key === 'PRI' ? '#b45309' : '#475569') + '">' + esc(txt.length > 32 ? txt.slice(0, 32) + '…' : txt) + '</text>'
      cy += colH
    }
  }
  svg += '</svg>'
  return svg
}
function esc(s) { return String(s == null ? '' : s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;') }
function downloadEr() {
  if (!er.svg) return
  downloadText(safeFileName(db.value || 'schema') + '-er-' + fileStamp() + '.svg', er.svg, 'image/svg+xml;charset=utf-8')
}

function switchTab(k) {
  tab.value = k
  if (k === 'server' && !server.processes.length) loadServer()
  if (k === 'objects' && !obj.items.length) loadObjects()
  if (k === 'users' && !users.list.length) loadUsers()
  if (k === 'sync') { loadSyncDbs('source'); loadSyncDbs('target') }
}
onMounted(async () => {
  await loadDbs()
  if (!db.value) {
    const sys = ['information_schema', 'mysql', 'performance_schema', 'sys']
    db.value = (dbs.value.find((d) => !sys.includes(d.name || d)) || dbs.value[0] || { name: '' }).name || ''
  }
  await loadTables()
  if (exp.table) loadCols(exp.table)
  restore.db = db.value
  sync.sourceDb = db.value
  if (tab.value === 'server') loadServer()
  if (tab.value === 'objects') loadObjects()
  if (tab.value === 'users') loadUsers()
  if (tab.value === 'sync') { loadSyncDbs('source'); loadSyncDbs('target') }
})
watch(db, () => {
  loadTables()
  sync.sourceDb = db.value
  restore.db = db.value
  obj.items = []; dict.result = null
})
watch(() => sync.sourceConnId, () => { sync.sourceTables = []; loadSyncDbs('source') })
watch(() => sync.targetConnId, () => { sync.targetTables = []; loadSyncDbs('target') })
watch(() => sync.sourceDb, () => { sync.sourceTables = []; loadSyncTables('source') })
watch(() => sync.targetDb, () => { sync.targetTables = []; loadSyncTables('target') })
</script>

<template>
  <div class="modal-mask" @click.self="emit('close')">
    <div class="modal map-modal" style="width: 1020px">
      <div class="modal-head">
        <h3>MySQL 数据库工具</h3>
        <button class="btn btn-ghost btn-sm" @click="emit('close')">✕</button>
      </div>
      <div class="map-tabs">
        <button v-for="t in TABS" :key="t.key" class="map-tab" :class="{ active: tab === t.key }" @click="switchTab(t.key)">{{ t.label }}</button>
        <span class="flex1"></span>
        <span class="hint map-db-hint">数据库
          <span style="width: 180px; display: inline-block; vertical-align: middle; margin-left: 6px">
            <DropSelect size="sm" mono :model-value="db" :options="dbOptions" searchable @update:model-value="(v) => { db = v; emit('refresh') }" />
          </span>
        </span>
      </div>
      <div class="modal-body map-body">
        <!-- 导出 -->
        <template v-if="tab === 'export'">
          <div class="map-row">
            <label>数据表</label>
            <div style="width: 240px"><DropSelect size="sm" mono :model-value="exp.table" :options="tableOptions" searchable placeholder="选择表" @update:model-value="(v) => (exp.table = v)" /></div>
            <label>行数上限</label>
            <input v-model.number="exp.limit" class="input mono" type="number" style="width: 100px; height: 28px" />
            <label>筛选条件（WHERE）</label>
            <input v-model="exp.filter" class="input mono" style="flex: 1; min-width: 180px; height: 28px" placeholder="如 status = 'paid' LIMIT 不写" />
          </div>
          <div class="map-row map-col">
            <label>导出字段（不选则全部）</label>
            <div class="map-check-grid">
              <label v-for="c in expColOptions" :key="c.value" class="map-check"><input type="checkbox" :value="c.value" v-model="exp.columns" /> {{ c.label }}</label>
              <span v-if="!expColOptions.length" class="hint">请选择表后加载字段</span>
            </div>
          </div>
          <div class="map-row">
            <button class="btn btn-primary btn-sm" :disabled="exp.loading" @click="doExport('csv')">导出 CSV</button>
            <button class="btn btn-primary btn-sm" :disabled="exp.loading" @click="doExport('xlsx')">导出 Excel</button>
            <button class="btn btn-primary btn-sm" :disabled="exp.loading" @click="doExport('json')">导出 JSON</button>
            <button class="btn btn-primary btn-sm" :disabled="exp.loading" @click="doExport('sql')">导出 SQL INSERT</button>
            <span v-if="exp.loading" class="loading-inline"><span class="spin sm"></span>正在导出…</span>
            <span v-if="exp.result" class="hint">最近导出 {{ exp.result.count }} 行 · {{ exp.result.elapsedMs }} ms</span>
          </div>
          <div v-if="exp.result" class="map-table-wrap">
            <table class="data-table">
              <thead><tr><th class="row-idx">#</th><th v-for="(c, i) in exp.result.columns" :key="i">{{ c.label }}</th></tr></thead>
              <tbody>
                <tr v-for="(r, ri) in exp.result.rows.slice(0, 30)" :key="ri"><td class="row-idx">{{ ri + 1 }}</td><td v-for="(v, ci) in r" :key="ci">{{ v }}</td></tr>
              </tbody>
            </table>
          </div>
        </template>

        <!-- 导入 -->
        <template v-else-if="tab === 'import'">
          <div class="map-row">
            <label>目标表</label>
            <div style="width: 240px"><DropSelect size="sm" mono :model-value="imp.table" :options="tableOptions" searchable placeholder="选择表" @update:model-value="(v) => { imp.table = v; loadCols(v) }" /></div>
            <label>冲突策略</label>
            <div style="width: 150px"><DropSelect size="sm" :model-value="imp.mode" :options="[{ label: '普通插入', value: 'insert' }, { label: '跳过重复', value: 'skip' }, { label: '覆盖重复', value: 'replace' }, { label: 'Upsert 更新', value: 'upsert' }]" @update:model-value="(v) => (imp.mode = v)" /></div>
            <label class="btn btn-primary btn-sm" style="cursor: pointer">选择 CSV / Excel / JSON 文件<input type="file" accept=".csv,.xlsx,.xls,.json,.sql,.txt" style="display: none" @change="onImportFile" /></label>
            <span v-if="imp.fileName" class="hint">{{ imp.fileName }} · {{ imp.rows.length }} 行</span>
          </div>
          <template v-if="imp.headers.length">
            <div class="map-row map-col">
              <label>字段映射（来源列 → 目标字段）</label>
              <div class="map-map-grid">
                <div v-for="h in imp.headers" :key="h" class="map-map-row">
                  <span class="mono map-map-src">{{ h }}</span>
                  <span>→</span>
                  <div style="width: 200px"><DropSelect size="xs" mono :model-value="imp.mapping[h] || ''" :options="[{ label: '（忽略此列）', value: '' }, ...expColOptions]" @update:model-value="(v) => (imp.mapping[h] = v)" /></div>
                </div>
              </div>
            </div>
            <div class="map-table-wrap">
              <table class="data-table">
                <thead><tr><th class="row-idx">#</th><th v-for="h in imp.headers" :key="h">{{ h }}</th></tr></thead>
                <tbody><tr v-for="(r, ri) in imp.preview" :key="ri"><td class="row-idx">{{ ri + 1 }}</td><td v-for="(v, ci) in r" :key="ci">{{ v }}</td></tr></tbody>
              </table>
            </div>
            <div class="map-row">
              <button class="btn btn-primary btn-sm" :disabled="imp.loading" @click="doImport">{{ imp.loading ? '导入中…' : '开始导入' }}</button>
              <span v-if="imp.result" class="hint">成功 {{ imp.result.success }} 行 · 失败 {{ imp.result.failed }} 行 · {{ imp.result.elapsedMs }} ms</span>
            </div>
            <div v-if="imp.result && imp.result.errors && imp.result.errors.length" class="map-errors">
              <div v-for="(e, i) in imp.result.errors.slice(0, 20)" :key="i">{{ e }}</div>
            </div>
          </template>
          <div v-else class="map-empty">支持 CSV（首行为表头）、Excel（.xlsx / .xls 第一个工作表）和 JSON 数组文件；SQL 文件会自动跳到「SQL 恢复」。</div>
        </template>

        <!-- 数据字典 -->
        <template v-else-if="tab === 'dict'">
          <div class="map-row">
            <label>范围</label>
            <div style="width: 240px"><DropSelect size="sm" mono :model-value="dict.table" :options="[{ label: '整个数据库', value: '' }, ...tableOptions]" searchable @update:model-value="(v) => (dict.table = v)" /></div>
            <label>格式</label>
            <div class="seg"><button :class="{ on: dict.format === 'markdown' }" @click="dict.format = 'markdown'">Markdown</button><button :class="{ on: dict.format === 'html' }" @click="dict.format = 'html'">HTML</button></div>
            <button class="btn btn-primary btn-sm" :disabled="dict.loading" @click="loadDict">{{ dict.loading ? '生成中…' : '生成数据字典' }}</button>
            <button class="btn btn-sm" :disabled="!dict.result" @click="copyDict">复制</button>
            <button class="btn btn-sm" :disabled="!dict.result" @click="downloadDict">下载文件</button>
          </div>
          <pre v-if="dict.result" class="map-pre">{{ dict.format === 'html' ? dict.result.html : dict.result.markdown }}</pre>
          <div v-else class="map-empty">根据表结构、字段注释和索引自动生成数据字典（支持 Markdown / HTML）。</div>
        </template>

        <!-- 服务器 -->
        <template v-else-if="tab === 'server'">
          <div class="map-row">
            <div class="seg">
              <button :class="{ on: server.sub === 'processes' }" @click="server.sub = 'processes'">会话列表 ({{ server.processes.length }})</button>
              <button :class="{ on: server.sub === 'status' }" @click="server.sub = 'status'">状态 ({{ server.status.length }})</button>
              <button :class="{ on: server.sub === 'vars' }" @click="server.sub = 'vars'">变量 ({{ server.vars.length }})</button>
            </div>
            <input v-if="server.sub === 'processes'" v-model="server.q" class="input" style="width: 220px; height: 28px" placeholder="搜索用户 / 库 / SQL" />
            <input v-else-if="server.sub === 'status'" v-model="server.statusQ" class="input" style="width: 220px; height: 28px" placeholder="搜索状态名" />
            <input v-else v-model="server.varQ" class="input" style="width: 220px; height: 28px" placeholder="搜索变量名" />
            <button class="btn btn-sm" :disabled="server.load" @click="loadServer">{{ server.load ? '加载中…' : '刷新' }}</button>
          </div>
          <div v-if="server.sub === 'processes'" class="map-table-wrap">
            <table class="data-table">
              <thead><tr><th>Id</th><th>User</th><th>Host</th><th>db</th><th>Command</th><th>Time</th><th>State</th><th>Info</th><th></th></tr></thead>
              <tbody>
                <tr v-for="(p, i) in filteredProcesses" :key="i">
                  <td class="mono">{{ p.Id }}</td><td>{{ p.User }}</td><td class="mono">{{ p.Host }}</td><td>{{ p.db }}</td><td>{{ p.Command }}</td><td class="mono">{{ p.Time }}</td><td>{{ p.State }}</td><td class="mono" style="max-width: 320px; overflow: hidden; text-overflow: ellipsis">{{ p.Info }}</td>
                  <td><button v-if="String(p.Command || '').toLowerCase() !== 'daemon'" class="btn btn-danger btn-sm" @click="killProc(p)">结束</button></td>
                </tr>
              </tbody>
            </table>
          </div>
          <div v-else-if="server.sub === 'status'" class="map-kv-list">
            <div v-for="s in filteredStatus" :key="s.name" class="map-kv"><span class="mono">{{ s.name }}</span><b class="mono">{{ s.value }}</b></div>
          </div>
          <div v-else class="map-kv-list">
            <div v-for="s in filteredVars" :key="s.name" class="map-kv"><span class="mono">{{ s.name }}</span><b class="mono">{{ s.value }}</b></div>
          </div>
        </template>

        <!-- 对象 -->
        <template v-else-if="tab === 'objects'">
          <div class="map-row">
            <div style="width: 160px"><DropSelect size="sm" :model-value="obj.kind" :options="OBJ_KINDS" @update:model-value="(v) => { obj.kind = v; obj.items = []; obj.ddl = ''; loadObjects() }" /></div>
            <button class="btn btn-sm" :disabled="obj.loading" @click="loadObjects">{{ obj.loading ? '加载中…' : '刷新列表' }}</button>
            <button class="btn btn-primary btn-sm" @click="newObjectTemplate">＋ 新建{{ kindLabel }}</button>
            <span class="hint">共 {{ obj.items.length }} 个{{ kindLabel }}</span>
          </div>
          <div class="map-object-layout">
            <div class="map-object-list">
              <button v-for="it in obj.items" :key="it.name" class="map-object-item" :class="{ active: obj.ddlName === it.name }" @click="viewDdl(it)">
                <span class="mono">{{ it.name }}</span>
                <span class="hint">{{ it.table_name || it.event || it.timing || it.status || '' }}</span>
              </button>
              <div v-if="!obj.items.length" class="map-empty" style="padding: 14px">{{ obj.loading ? '加载中…' : '暂无' + kindLabel }}</div>
            </div>
            <div class="map-object-editor">
              <div class="map-row">
                <span class="hint">{{ obj.ddlName ? obj.ddlName + ' 定义' : '对象定义 / DDL' }}</span>
                <span class="flex1"></span>
                <button class="btn btn-ghost btn-sm" :disabled="!obj.ddl" @click="copyText(obj.ddl, 'DDL')">复制</button>
                <button class="btn btn-primary btn-sm" :disabled="!obj.ddl.trim()" @click="execObjDdl">执行 SQL</button>
              </div>
              <textarea v-model="obj.ddl" class="map-textarea mono" spellcheck="false" placeholder="点击左侧对象查看定义，或点击「新建」生成模板"></textarea>
            </div>
          </div>
        </template>

        <!-- 恢复 -->
        <template v-else-if="tab === 'restore'">
          <div class="map-row">
            <label>目标数据库</label>
            <div style="width: 220px"><DropSelect size="sm" mono :model-value="restore.db || db" :options="dbOptions" searchable @update:model-value="(v) => (restore.db = v)" /></div>
            <label class="btn btn-sm" style="cursor: pointer">选择 SQL 文件<input type="file" accept=".sql,.txt" style="display: none" @change="onRestoreFile" /></label>
            <label class="map-check"><input type="checkbox" v-model="restore.stopOnError" /> 出错立即停止</label>
            <button class="btn btn-primary btn-sm" :disabled="restore.loading || !restore.sql.trim()" @click="runRestore">{{ restore.loading ? '执行中…' : '开始恢复' }}</button>
            <span v-if="restore.fileName" class="hint">{{ restore.fileName }} · {{ restore.sql.length }} 字符</span>
          </div>
          <div v-if="restore.result" class="map-restore-result">
            <div class="map-row">
              <span class="badge" :class="restore.result.failed ? 'badge-amber' : 'badge-emerald'">成功 {{ restore.result.success }} / {{ restore.result.total }} 条</span>
              <span v-if="restore.result.failed" class="badge badge-red">失败 {{ restore.result.failed }} 条</span>
              <span class="hint">耗时 {{ restore.result.elapsedMs }} ms</span>
            </div>
            <div class="map-table-wrap">
              <table class="data-table">
                <thead><tr><th>#</th><th>状态</th><th>SQL</th><th>结果</th></tr></thead>
                <tbody>
                  <tr v-for="r in restore.result.results" :key="r.index">
                    <td class="row-idx">{{ r.index }}</td>
                    <td><span class="badge" :class="r.ok ? 'badge-emerald' : 'badge-red'">{{ r.ok ? '成功' : '失败' }}</span></td>
                    <td class="mono" style="max-width: 520px; overflow: hidden; text-overflow: ellipsis">{{ r.sql }}</td>
                    <td :style="r.ok ? '' : 'color:#b91c1c'">{{ r.ok ? (r.rows != null ? '影响 ' + r.rows + ' 行' : 'OK') : r.error }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
          <div v-else class="map-empty">选择 .sql 文件后按语句逐条执行，并显示每条语句的成功/失败与错误信息（支持出错继续或立即停止）。</div>
        </template>

        <!-- 对比同步 -->
        <template v-else-if="tab === 'sync'">
          <div class="map-row">
            <div class="seg"><button :class="{ on: sync.mode === 'schema' }" @click="sync.mode = 'schema'; sync.result = null">结构对比</button><button :class="{ on: sync.mode === 'data' }" @click="sync.mode = 'data'; sync.result = null">数据对比</button></div>
            <button class="btn btn-primary btn-sm" :disabled="sync.loading" @click="runCompare">{{ sync.loading ? '对比中…' : '开始对比' }}</button>
            <button class="btn btn-sm" :disabled="!sync.result || !(sync.result.statements || []).length || sync.applying" @click="applySync">{{ sync.applying ? '执行中…' : '执行同步到目标库' }}</button>
          </div>
          <div class="map-sync-grid">
            <div class="map-sync-col">
              <div class="map-sync-title">源（读取）</div>
              <div style="width: 100%; margin-bottom: 6px"><DropSelect size="sm" :model-value="sync.sourceConnId" :options="connOptions" @update:model-value="(v) => (sync.sourceConnId = v)" /></div>
              <div style="width: 100%; margin-bottom: 6px"><DropSelect size="sm" mono :model-value="sync.sourceDb" :options="sync.sourceDbs" searchable @update:model-value="(v) => (sync.sourceDb = v)" /></div>
              <div v-if="sync.mode === 'data'" style="width: 100%"><DropSelect size="sm" mono :model-value="sync.sourceTable" :options="sync.sourceTables" searchable @update:model-value="(v) => (sync.sourceTable = v)" /></div>
            </div>
            <div class="map-sync-col">
              <div class="map-sync-title">目标（写入）</div>
              <div style="width: 100%; margin-bottom: 6px"><DropSelect size="sm" :model-value="sync.targetConnId" :options="connOptions" @update:model-value="(v) => (sync.targetConnId = v)" /></div>
              <div style="width: 100%; margin-bottom: 6px"><DropSelect size="sm" mono :model-value="sync.targetDb" :options="sync.targetDbs" searchable @update:model-value="(v) => (sync.targetDb = v)" /></div>
              <div v-if="sync.mode === 'data'" style="width: 100%"><DropSelect size="sm" mono :model-value="sync.targetTable" :options="sync.targetTables" searchable @update:model-value="(v) => (sync.targetTable = v)" /></div>
            </div>
          </div>
          <template v-if="sync.result">
            <div class="map-row">
              <span v-if="sync.mode === 'schema'" class="badge badge-amber">发现 {{ sync.result.count }} 条差异</span>
              <span v-else class="badge badge-amber">新增 {{ sync.result.added }} · 更新 {{ sync.result.updated }} · 删除 {{ sync.result.deleted }} · 相同 {{ sync.result.same }}</span>
            </div>
            <pre v-if="(sync.result.statements || []).length" class="map-pre">{{ sync.result.statements.join('\n') }}</pre>
            <div v-else class="map-empty">源和目标完全一致，无需同步。</div>
            <div v-if="sync.applyResult" class="map-errors">
              <div v-for="r in sync.applyResult" :key="r.index" :style="r.ok ? 'color:#15803d' : 'color:#b91c1c'">{{ r.index }}. {{ r.ok ? '成功' : '失败：' + r.error }}</div>
            </div>
          </template>
          <div v-else class="map-empty">结构对比会生成 CREATE / ALTER / DROP 差异 SQL；数据对比会按主键生成 INSERT / UPDATE / DELETE 语句，确认后再执行到目标库。</div>
        </template>

        <!-- 用户 -->
        <template v-else-if="tab === 'users'">
          <div class="map-row">
            <label>新建用户</label>
            <input v-model="users.user" class="input mono" style="width: 120px; height: 28px" placeholder="用户名" />
            <input v-model="users.host" class="input mono" style="width: 110px; height: 28px" placeholder="主机，如 %" />
            <input v-model="users.password" class="input" type="password" style="width: 140px; height: 28px" placeholder="密码" />
            <button class="btn btn-primary btn-sm" @click="createUser">创建用户</button>
            <button class="btn btn-sm" :disabled="users.loading" @click="loadUsers">{{ users.loading ? '刷新中…' : '刷新' }}</button>
          </div>
          <div class="map-row">
            <label>授权 / 回收</label>
            <input v-model="users.grantUser" class="input mono" style="width: 110px; height: 28px" placeholder="用户" />
            <input v-model="users.grantHost" class="input mono" style="width: 90px; height: 28px" placeholder="%" />
            <input v-model="users.grantDb" class="input mono" style="width: 140px; height: 28px" placeholder="库（空=全局）" />
            <input v-model="users.privileges" class="input mono" style="flex: 1; min-width: 180px; height: 28px" placeholder="SELECT,INSERT,UPDATE,DELETE" />
            <button class="btn btn-sm" @click="userPriv('grant')">授权</button>
            <button class="btn btn-sm" @click="userPriv('revoke')">回收</button>
          </div>
          <div class="map-table-wrap">
            <table class="data-table">
              <thead><tr><th>用户</th><th>主机</th><th>权限</th><th></th></tr></thead>
              <tbody>
                <tr v-for="u in users.list" :key="u.user + '@' + u.host">
                  <td class="mono">{{ u.user }}</td><td class="mono">{{ u.host }}</td>
                  <td><div v-for="(g, gi) in u.grants" :key="gi" class="mono" style="font-size: 11px; white-space: normal">{{ g }}</div></td>
                  <td><button class="btn btn-danger btn-sm" @click="userPriv('drop', u.user, u.host)">删除</button></td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>

        <!-- 测试数据 -->
        <template v-else-if="tab === 'generate'">
          <div class="map-row">
            <label>数据表</label>
            <div style="width: 240px"><DropSelect size="sm" mono :model-value="gen.table" :options="tableOptions" searchable placeholder="选择表" @update:model-value="(v) => (gen.table = v)" /></div>
            <label>生成行数</label>
            <input v-model.number="gen.count" class="input mono" type="number" min="1" max="1000" style="width: 90px; height: 28px" />
            <button class="btn btn-primary btn-sm" :disabled="gen.loading" @click="runGenerate">{{ gen.loading ? '生成中…' : '生成并插入' }}</button>
          </div>
          <div class="map-row map-col">
            <label>字段固定值覆盖（JSON，可选，如 {"status":"paid","tenant_id":1}）</label>
            <textarea v-model="gen.overrides" class="map-textarea mono" style="height: 90px" spellcheck="false"></textarea>
          </div>
          <div class="map-empty">根据字段类型自动生成测试数据：整数、金额、日期时间、枚举、邮箱、手机号、姓名、地址、编码等；自增/生成列自动跳过。</div>
        </template>

        <!-- ER 图 -->
        <template v-else-if="tab === 'er'">
          <div class="map-row">
            <button class="btn btn-primary btn-sm" :disabled="er.loading" @click="loadEr">{{ er.loading ? '加载中…' : '生成 ER 图' }}</button>
            <button class="btn btn-sm" :disabled="!er.svg" @click="downloadEr">下载 SVG</button>
            <span v-if="er.data" class="hint">{{ er.data.tables.length }} 张表 · {{ er.data.edges.length }} 个外键关系</span>
          </div>
          <div v-if="er.svg" class="map-er-wrap" v-html="er.svg"></div>
          <div v-else class="map-empty">根据外键关系生成数据库 ER 关系图，支持导出 SVG。</div>
        </template>
      </div>
      <input type="file" style="display: none" />
    </div>
  </div>
</template>
