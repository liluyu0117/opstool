<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount, nextTick, watch } from 'vue'
import { api } from '../api.js'
import { store, openModal, openCtx } from '../store.js'
import { toast, copyText, fmtTime, askText, askConfirm } from '../ui.js'
import Icon from './Icon.vue'
import TableDesign from './TableDesign.vue'
import MysqlAdminPanel from './MysqlAdminPanel.vue'
import QueryChartModal from './QueryChartModal.vue'
import MysqlSmartModal from './MysqlSmartModal.vue'
import DropSelect from './DropSelect.vue'
import DateTimePicker from './DateTimePicker.vue'
import OptionPicker from './OptionPicker.vue'
import PanelResizer from './PanelResizer.vue'
import { usePanelWidth } from '../resize.js'
import { sqlLib, loadSqlLib, createScript, findScript, saveScript } from '../sqlLib.js'
import { highlightSql } from '../sqlHighlight.js'
import { downloadText as downloadTextFile, downloadBlob, buildCsv, buildTsv, buildJson, buildInsertSql as buildExportInsertSql, buildXlsx, guessTableName, safeFileName, fileStamp } from '../exporters.js'

const props = defineProps({ conn: Object })
const emit = defineEmits(['disconnect'])
const connId = props.conn.id
const objW = usePanelWidth('wb-objects', 272, 200, 560)
const mysqlConns = computed(() => (store.connections || []).filter((c) => c.type === 'MYSQL'))
const connDbCache = reactive({})     // connectionId -> database names
const connDbLoading = reactive({})
const acObjects = reactive({})       // "connectionId:db" -> objects (autocomplete for a query tab targeting another connection)
const acObjectsLoading = reactive({})
const queryConnOptions = computed(() => mysqlConns.value.map((c) => ({ label: c.name, value: c.id })))
const queryDbOptions = computed(() => {
  const q = activeQuery.value
  if (!q) return []
  const cid = q.connId || connId
  const list = cid === connId && dbs.value.length ? dbs.value : (connDbCache[cid] || [])
  return list.map((d) => ({ label: d, value: d }))
})

const OBJ_CATS = [
  { key: 'tables', label: '表', icon: '▦' },
  { key: 'views', label: '视图', icon: '◫' },
  { key: 'procedures', label: '存储过程', icon: '⚙' },
  { key: 'functions', label: '函数', icon: 'ƒ' },
  { key: 'triggers', label: '触发器', icon: 'ϟ' },
  { key: 'events', label: '事件', icon: '◷' },
  { key: 'queries', label: '查询', icon: '⌕' }
]

const dbs = ref([])
const treeSel = ref('')
const selectedDb = ref('')

function pickDefaultDb() {
  if (props.conn.database && dbs.value.includes(props.conn.database)) return props.conn.database
  const sysDbs = ['information_schema', 'mysql', 'performance_schema', 'sys']
  return dbs.value.find((d) => !sysDbs.includes(d)) || dbs.value[0] || ''
}

function selectTreeNode(key, db) {
  treeSel.value = key
  if (db) selectedDb.value = db
}
const dbsLoading = ref(false)
const dbsLoadingStart = ref(0)
const dbsError = ref('')
const dbsLoadSec = computed(() => (dbsLoadingStart.value ? Math.max(0, Math.floor((nowTick.value - dbsLoadingStart.value) / 1000)) : 0))
const expandedDbs = reactive(new Set())
const expandedCats = reactive(new Set())
const expandedTables = reactive(new Set())
const expandedSubs = reactive(new Set())
const tableMetaCache = reactive({})
const tableMetaLoading = reactive({})
const objects = reactive({})
const objError = reactive({})
const dbLoading = reactive({})
const savedQueries = ref([])
const history = ref([])
const historyOpen = ref(false)
const nowTick = ref(Date.now())
let tickTimer = null
function loadingSec(tab) {
  return tab && tab.loadingStart ? Math.max(0, Math.floor((nowTick.value - tab.loadingStart) / 1000)) : 0
}
const execBusy = ref(null)
const execSec = computed(() => (execBusy.value ? Math.max(0, Math.floor((nowTick.value - execBusy.value.start) / 1000)) : 0))
function queryExecSec(q) {
  return q && q.execStart ? Math.max(0, Math.floor((nowTick.value - q.execStart) / 1000)) : 0
}
async function withExec(text, fn) {
  const token = { text, start: Date.now() }
  execBusy.value = token
  try {
    return await fn()
  } finally {
    if (execBusy.value === token) execBusy.value = null
  }
}
const dbModal = ref(null)
const adminPanel = ref(null)
const chartModal = ref(null)
const smartModal = ref(null)
function insertSmartSql(sql) {
  const q = activeQuery.value
  if (!q) return
  const text = String(sql || '').trim()
  if (!text) return
  q.sql = q.sql && q.sql.trim() ? q.sql.replace(/\s+$/, '') + String.fromCharCode(10, 10) + text : text
  toast('已插入到查询编辑器', 'success', 1600)
  nextTick(() => { if (sqlInputRef.value) sqlInputRef.value.focus() })
}
function openAdmin(tab = 'export', table = '', db = '') {
  adminPanel.value = { tab, table: table || '', db: db || selectedDb.value || props.conn.database || dbs.value[0] || '' }
}
const adminDb = computed(() => (adminPanel.value && adminPanel.value.db) || selectedDb.value || props.conn.database || dbs.value[0] || '')
const dbModalCollations = computed(() => {
  const m = dbModal.value
  if (!m) return []
  const cs = (m.charsets || []).find((c) => c.name === m.charset)
  return cs ? cs.collations || [] : []
})
const dbCreateSql = computed(() => {
  const m = dbModal.value
  if (!m) return ''
  const nm = (m.name || '').trim()
  if (!nm) return '-- 请输入数据库名称'
  let sql = 'CREATE DATABASE `' + nm.replace(/`/g, '``') + '`'
  if (m.charset) sql += ' DEFAULT CHARACTER SET ' + m.charset
  if (m.collation) sql += ' COLLATE ' + m.collation
  return sql + ';'
})
const tabs = ref([])
const activeKey = ref('')
const querySeq = ref(1)
const readOnly = ref(true)

const sqlInputRef = ref(null)
const hlRef = ref(null)
const gutterRef = ref(null)
const scriptInput = ref(null)
const pendingScriptDb = ref('')

// ---------- query editor / result split (drag to resize, persisted) ----------
const QUERY_EDITOR_MIN = 80
const QUERY_RESULT_MIN = 150
const QUERY_EDITOR_DEFAULT = 200
const queryPaneRef = ref(null)
const queryEditorH = ref((() => {
  try {
    const n = Number(localStorage.getItem('ops_query_editor_h'))
    if (Number.isFinite(n) && n >= QUERY_EDITOR_MIN && n <= 1200) return Math.round(n)
  } catch (e) { /* ignore */ }
  return QUERY_EDITOR_DEFAULT
})())
const queryEditorDragging = ref(false)
let queryEditorDrag = null

function queryEditorMaxH() {
  const pane = queryPaneRef.value
  if (!pane) return 600
  const toolbar = pane.querySelector('.query-toolbar')
  const toolbarH = toolbar ? toolbar.getBoundingClientRect().height : 44
  const splitterH = 9
  return Math.max(QUERY_EDITOR_MIN, Math.round(pane.getBoundingClientRect().height - toolbarH - splitterH - QUERY_RESULT_MIN))
}

function onQuerySplitterDown(e) {
  if (e.button !== 0) return
  e.preventDefault()
  queryEditorDragging.value = true
  queryEditorDrag = { startY: e.clientY, startH: queryEditorH.value, maxH: queryEditorMaxH() }
  document.body.classList.add('panel-resizing-v')
  window.addEventListener('mousemove', onQuerySplitterMove)
  window.addEventListener('mouseup', onQuerySplitterUp)
}

function onQuerySplitterMove(e) {
  if (!queryEditorDrag) return
  const dy = e.clientY - queryEditorDrag.startY
  queryEditorH.value = Math.round(Math.min(queryEditorDrag.maxH, Math.max(QUERY_EDITOR_MIN, queryEditorDrag.startH + dy)))
}

function onQuerySplitterUp() {
  if (!queryEditorDrag) return
  queryEditorDrag = null
  queryEditorDragging.value = false
  document.body.classList.remove('panel-resizing-v')
  window.removeEventListener('mousemove', onQuerySplitterMove)
  window.removeEventListener('mouseup', onQuerySplitterUp)
  try { localStorage.setItem('ops_query_editor_h', String(queryEditorH.value)) } catch (e) { /* ignore */ }
}

function resetQueryEditorH() {
  queryEditorH.value = Math.min(QUERY_EDITOR_DEFAULT, queryEditorMaxH())
  try { localStorage.setItem('ops_query_editor_h', String(queryEditorH.value)) } catch (e) { /* ignore */ }
}

const activeTab = computed(() => tabs.value.find((t) => t.key === activeKey.value) || null)
const activeQuery = computed(() => (activeTab.value && activeTab.value.kind === 'query' ? activeTab.value : null))
const tableNameForChart = computed(() => (activeQuery.value && activeQuery.value.title) || 'query_result')
const activeTable = computed(() => (activeTab.value && activeTab.value.kind === 'table' ? activeTab.value : null))
const activeDesign = computed(() => (activeTab.value && activeTab.value.kind === 'design' ? activeTab.value : null))
const designTabs = computed(() => tabs.value.filter((t) => t.kind === 'design'))
const activeDbObj = computed(() => (activeTab.value && activeTab.value.kind === 'dbobj' ? activeTab.value : null))

// ---------- SQL autocomplete ----------
const columnCache = reactive({})
const columnLoading = {}
const ac = reactive({ open: false, items: [], index: 0, x: 0, y: 0, start: 0, end: 0 })
const SQL_KEYWORDS = ['SELECT','FROM','WHERE','GROUP BY','ORDER BY','HAVING','LIMIT','OFFSET','INSERT','INTO','VALUES','UPDATE','SET','DELETE','CREATE','ALTER','DROP','TRUNCATE','TABLE','DATABASE','VIEW','INDEX','PRIMARY KEY','FOREIGN KEY','REFERENCES','JOIN','LEFT JOIN','RIGHT JOIN','INNER JOIN','OUTER JOIN','ON','AS','AND','OR','NOT','NULL','IS','IN','LIKE','BETWEEN','EXISTS','DISTINCT','UNION','ALL','CASE','WHEN','THEN','ELSE','END','ASC','DESC','DEFAULT','AUTO_INCREMENT','COMMENT','ENGINE','CHARSET','SHOW','DATABASES','TABLES','DESCRIBE','EXPLAIN','USE','CURRENT_TIMESTAMP','CURRENT_DATE']
const SQL_FUNCTIONS = ['COUNT','SUM','AVG','MIN','MAX','IFNULL','COALESCE','NOW','CURDATE','CURTIME','DATE_FORMAT','DATE_ADD','DATE_SUB','DATEDIFF','CONCAT','CONCAT_WS','SUBSTRING','LEFT','RIGHT','LENGTH','CHAR_LENGTH','TRIM','LTRIM','RTRIM','REPLACE','LOWER','UPPER','ROUND','FLOOR','CEIL','ABS','MOD','POWER','RAND','UUID','MD5','SHA1','SHA2','CAST','CONVERT','JSON_EXTRACT','GROUP_CONCAT','ROW_NUMBER','RANK','DENSE_RANK','IF','NULLIF']
const SQL_FUNCTION_SET = new Set(SQL_FUNCTIONS)

async function ensureColumns(db, cid = connId) {
  if (!db || !cid) return
  const key = cid + ':' + db
  if (columnCache[key] || columnLoading[key]) return
  columnLoading[key] = true
  try {
    const res = await api.get(`/api/mysql/columns?connId=${encodeURIComponent(cid)}&database=${encodeURIComponent(db)}`)
    columnCache[key] = res.columns || {}
  } catch (e) { /* autocomplete is best-effort */ }
  finally { columnLoading[key] = false }
}

async function ensureAcObjects(cid, db) {
  if (!cid || !db) return
  if (cid === connId && objects[db]) return
  const key = cid + ':' + db
  if (acObjects[key] || acObjectsLoading[key]) return
  acObjectsLoading[key] = true
  try {
    acObjects[key] = await api.get(`/api/mysql/objects?connId=${encodeURIComponent(cid)}&database=${encodeURIComponent(db)}`)
  } catch (e) {
    acObjects[key] = { tables: [], views: [] }
  } finally {
    acObjectsLoading[key] = false
  }
}

async function loadConnDbs(cid) {
  if (!cid) return []
  if (cid === connId && dbs.value.length) {
    connDbCache[cid] = dbs.value.slice()
    return connDbCache[cid]
  }
  if (connDbCache[cid]) return connDbCache[cid]
  if (connDbLoading[cid]) return []
  connDbLoading[cid] = true
  try {
    const res = await api.get(`/api/mysql/databases?connId=${encodeURIComponent(cid)}`)
    connDbCache[cid] = (res || []).map((x) => x.name)
  } catch (e) {
    connDbCache[cid] = []
    toast(e.message, 'error')
  } finally {
    connDbLoading[cid] = false
  }
  return connDbCache[cid]
}

async function switchQueryConn(q, newConnId) {
  if (!q || !newConnId || (q.connId || connId) === newConnId) return
  q.connId = newConnId
  q.result = null
  q.error = ''
  q.message = ''
  closeAc()
  const list = await loadConnDbs(newConnId)
  if (q.db && list.includes(q.db)) return
  const c = mysqlConns.value.find((x) => x.id === newConnId)
  const sys = ['information_schema', 'mysql', 'performance_schema', 'sys']
  q.db = (c && c.database && list.includes(c.database)) ? c.database : (list.find((d) => !sys.includes(d)) || list[0] || '')
}

function switchQueryDb(q, db) {
  if (!q) return
  q.db = db || ''
  closeAc()
  ensureColumns(q.db, q.connId || connId)
  ensureAcObjects(q.connId || connId, q.db)
}

function closeAc() {
  ac.open = false
  ac.items = []
  ac.index = 0
}

function tableAliases(sql) {
  const map = {}
  const skip = new Set(['where', 'on', 'join', 'left', 'right', 'inner', 'outer', 'cross', 'group', 'order', 'limit', 'having', 'union', 'set', 'values', 'using', 'as'])
  const re = /\b(?:from|join)\s+`?([A-Za-z_][\w$]*)`?(?:\s+(?:as\s+)?`?([A-Za-z_][\w$]*)`?)?/gi
  let m
  while ((m = re.exec(sql)) !== null) {
    const tbl = m[1]
    map[tbl.toLowerCase()] = tbl
    const alias = m[2]
    if (alias && !skip.has(alias.toLowerCase())) map[alias.toLowerCase()] = tbl
  }
  return map
}

function caretCoords(ta, pos) {
  const div = document.createElement('div')
  const cs = getComputedStyle(ta)
  const props = ['fontFamily', 'fontSize', 'fontWeight', 'lineHeight', 'letterSpacing', 'wordSpacing', 'paddingTop', 'paddingRight', 'paddingBottom', 'paddingLeft', 'borderTopWidth', 'borderLeftWidth', 'boxSizing']
  for (const p of props) div.style[p] = cs[p]
  div.style.position = 'fixed'
  div.style.left = '-9999px'
  div.style.top = '0'
  div.style.whiteSpace = 'pre'
  div.style.width = ta.clientWidth + 'px'
  div.style.overflow = 'hidden'
  div.textContent = ta.value.slice(0, pos)
  const span = document.createElement('span')
  span.textContent = ta.value.slice(pos, pos + 1) || ' '
  div.appendChild(span)
  document.body.appendChild(div)
  const rect = ta.getBoundingClientRect()
  const x = rect.left + span.offsetLeft - ta.scrollLeft
  const y = rect.top + span.offsetTop - ta.scrollTop + span.offsetHeight
  document.body.removeChild(div)
  return { x, y }
}

function updateAc(force = false) {
  const q = activeQuery.value
  const ta = sqlInputRef.value
  if (!q || !ta) return closeAc()
  const pos = ta.selectionStart
  if (pos !== ta.selectionEnd) return closeAc()
  const before = ta.value.slice(0, pos)
  const db = q.db || ''
  const qc = q.connId || connId
  const cols = columnCache[qc + ':' + db] || {}
  let items = []
  let start = pos
  const qual = before.match(/([A-Za-z_`][\w`$]*)\.([A-Za-z0-9_]*)$/)
  if (qual) {
    const qualifier = qual[1].replace(/`/g, '')
    const pfx = qual[2]
    start = pos - pfx.length
    const aliases = tableAliases(q.sql || '')
    let table = cols[qualifier] ? qualifier : (aliases[qualifier.toLowerCase()] || qualifier)
    let list = cols[table] || []
    if (!list.length) {
      const hit = Object.keys(cols).find((k) => k.toLowerCase() === table.toLowerCase())
      if (hit) list = cols[hit]
    }
    items = list.filter((c) => !pfx || c.toLowerCase().startsWith(pfx.toLowerCase())).map((c) => ({ label: c, kind: '列' }))
  } else {
    const word = before.match(/[A-Za-z_][A-Za-z0-9_]*$/)
    const prefix = word ? word[0] : ''
    start = pos - prefix.length
    if (!prefix && !force) return closeAc()
    const p = prefix.toLowerCase()
    const push = (label, kind) => { if (!p || label.toLowerCase().startsWith(p)) items.push({ label, kind }) }
    const o = (qc === connId ? objects[db] : null) || acObjects[qc + ':' + db]
    for (const t of (o?.tables || [])) push(t.name, '表')
    for (const v of (o?.views || [])) push(v.name, '视图')
    const dbList = qc === connId ? dbs.value : (connDbCache[qc] || [])
    for (const d of dbList) push(d, '数据库')
    const seenCols = new Set()
    for (const t of (o?.tables || [])) {
      for (const c of (cols[t.name] || [])) {
        const key = c.toLowerCase()
        if (!seenCols.has(key)) {
          seenCols.add(key)
          push(c, '列')
        }
      }
    }
    for (const k of SQL_KEYWORDS) {
      if (p && k.toLowerCase().startsWith(p)) items.push({ label: k, kind: SQL_FUNCTION_SET.has(k) ? '函数' : '关键字' })
    }
  }
  items = items.slice(0, 40)
  if (!items.length) return closeAc()
  const { x, y } = caretCoords(ta, pos)
  ac.open = true
  ac.items = items
  ac.index = 0
  ac.x = x
  ac.y = y
  ac.start = start
  ac.end = pos
}

function acceptAc(i) {
  const item = ac.items[i]
  const ta = sqlInputRef.value
  const q = activeQuery.value
  if (!item || !ta || !q) return
  const v = ta.value.slice(0, ac.start) + item.label + ta.value.slice(ac.end)
  ta.value = v
  q.sql = v
  const pos = ac.start + item.label.length
  closeAc()
  nextTick(() => {
    if (sqlInputRef.value) {
      sqlInputRef.value.focus()
      sqlInputRef.value.setSelectionRange(pos, pos)
    }
  })
}

function esc(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]))
}

const highlighted = computed(() => {
  const sql = activeQuery.value?.sql || ''
  return highlightSql(sql) + (sql ? '' : '<span class="sql-placeholder">输入 SQL，按 Ctrl+Enter 或 F5 执行</span>')
})

const gutter = computed(() => {
  const n = Math.max(1, (activeQuery.value?.sql || '').split('\n').length)
  const arr = []
  for (let i = 1; i <= n; i++) arr.push(i)
  return arr.join('\n')
})

function syncScroll(e) {
  const t = e.target
  if (hlRef.value) { hlRef.value.scrollTop = t.scrollTop; hlRef.value.scrollLeft = t.scrollLeft }
  if (gutterRef.value) gutterRef.value.scrollTop = t.scrollTop
}

function onSqlInput(e) {
  if (activeQuery.value) activeQuery.value.sql = e.target.value
  updateAc(false)
}

function onSqlKeydown(e) {
  if (ac.open) {
    if (e.key === 'ArrowDown') {
      e.preventDefault()
      ac.index = (ac.index + 1) % ac.items.length
      return
    }
    if (e.key === 'ArrowUp') {
      e.preventDefault()
      ac.index = (ac.index - 1 + ac.items.length) % ac.items.length
      return
    }
    if (e.key === 'Enter' || e.key === 'Tab') {
      e.preventDefault()
      acceptAc(ac.index)
      return
    }
    if (e.key === 'Escape') {
      e.preventDefault()
      closeAc()
      return
    }
  }
  if (e.ctrlKey && e.code === 'Space') {
    e.preventDefault()
    updateAc(true)
    return
  }
  if (e.key === 'F5' || ((e.ctrlKey || e.metaKey) && e.key === 'Enter')) {
    e.preventDefault()
    const ta = e.target
    const sel = ta.value.slice(ta.selectionStart, ta.selectionEnd).trim()
    if (sel) runQuery(sel)
    else runQuery()
  }
}

// ---------- object tree ----------
async function loadDbs() {
  dbsLoading.value = true
  dbsLoadingStart.value = Date.now()
  dbsError.value = ''
  try {
    const res = await api.get(`/api/mysql/databases?connId=${connId}`)
    dbs.value = res.map((x) => x.name)
    connDbCache[connId] = dbs.value.slice()
  } catch (e) {
    dbsError.value = e.message
    toast(e.message, 'error', 5000)
  } finally {
    dbsLoading.value = false
    dbsLoadingStart.value = 0
  }
}

async function ensureObjects(db) {
  if (objects[db] || dbLoading[db]) return
  dbLoading[db] = true
  delete objError[db]
  try {
    objects[db] = await api.get(`/api/mysql/objects?connId=${connId}&database=${encodeURIComponent(db)}`)
    // routine / trigger / event counts are slow on remote servers: fill them in after the list is shown
    api.get(`/api/mysql/object-counts?connId=${connId}&database=${encodeURIComponent(db)}`).then((c) => {
      if (!c || !objects[db]) return
      objects[db] = { ...objects[db], counts: { ...(objects[db].counts || {}), ...c } }
    }).catch(() => {})
  } catch (e) {
    objError[db] = e.message
    toast(e.message, 'error', 5000)
  } finally {
    dbLoading[db] = false
  }
}

function retryObjects(db) {
  if (!db) return
  delete objError[db]
  ensureObjects(db)
}

function retryDbObjects(db) {
  if (!db) return
  delete objError[db]
  delete objects[db]
  ensureObjects(db)
}

function toggleDb(db) {
  if (expandedDbs.has(db)) {
    expandedDbs.delete(db)
  } else {
    expandedDbs.add(db)
    ensureObjects(db)
  }
}

function dblOpenDb(db) {
  expandedDbs.add(db)
  selectedDb.value = db
  openDbObjects(db, 'tables')
}

// ---------- database object list tab (Navicat-style) ----------
function openDbObjects(db, subTab = 'tables') {
  if (!db) return
  const key = 'db:' + db
  let tab = tabs.value.find((t) => t.key === key)
  if (!tab) {
    tabs.value.push({ key, kind: 'dbobj', title: '库 · ' + db, db, subTab, search: '' })
    tab = tabs.value[tabs.value.length - 1]
  } else {
    tab.subTab = subTab
  }
  activeKey.value = key
  selectedDb.value = db
  treeSel.value = 'db:' + db
  ensureObjects(db)
}

async function refreshDbObjects(db) {
  delete objects[db]
  await ensureObjects(db)
  toast('已刷新 ' + db + ' 的对象')
}

function objSearchMatch(name, comment, q) {
  const s = (q || '').trim().toLowerCase()
  if (!s) return true
  return String(name || '').toLowerCase().includes(s) || String(comment || '').toLowerCase().includes(s)
}

function filteredDbTables(tab) {
  const o = objects[tab.db]
  return ((o && o.tables) || []).filter((t) => objSearchMatch(t.name, t.comment, tab.search))
}

function filteredDbViews(tab) {
  const o = objects[tab.db]
  return ((o && o.views) || []).filter((v) => objSearchMatch(v.name, v.comment, tab.search))
}

function filteredDbQueries(tab) {
  const s = (tab.search || '').trim().toLowerCase()
  return savedQueries.value
    .filter((q) => q.db === tab.db)
    .filter((q) => !s || (q.name || '').toLowerCase().includes(s) || (q.sql || '').toLowerCase().includes(s))
    .slice()
    .sort((a, b) => (b.updatedAt || 0) - (a.updatedAt || 0))
}

function catCount(db, key) {
  if (key === 'queries') return savedQueries.value.filter((q) => q.db === db).length
  const o = objects[db]
  if (!o) return 0
  if (key === 'tables') return o.counts?.tables ?? (o.tables?.length || 0)
  if (key === 'views') return o.counts?.views ?? (o.views?.length || 0)
  return o.counts?.[key] ?? 0
}

async function ensureTableMeta(db, table) {
  const key = db + '.' + table
  if (tableMetaCache[key] || tableMetaLoading[key]) return
  tableMetaLoading[key] = true
  try {
    tableMetaCache[key] = await api.get(`/api/mysql/table-meta?connId=${connId}&database=${encodeURIComponent(db)}&table=${encodeURIComponent(table)}`)
  } catch (e) {
    tableMetaCache[key] = { columns: [], indexes: [] }
  } finally {
    tableMetaLoading[key] = false
  }
}

function toggleTableExpand(db, table) {
  const key = db + '.' + table
  if (expandedTables.has(key)) {
    expandedTables.delete(key)
  } else {
    expandedTables.add(key)
    expandedSubs.add(key + ':cols')
    expandedSubs.add(key + ':idx')
    ensureTableMeta(db, table)
  }
}

function toggleTableSub(db, table, part) {
  const k = db + '.' + table + ':' + part
  if (expandedSubs.has(k)) expandedSubs.delete(k)
  else expandedSubs.add(k)
}

function groupedIndexes(meta) {
  const map = {}
  for (const ix of (meta?.indexes || [])) {
    if (!map[ix.name]) map[ix.name] = { name: ix.name, unique: ix.unique, columns: [] }
    map[ix.name].columns.push(ix.column)
  }
  return Object.values(map)
}

function toggleCat(db, cat) {
  if (!['tables', 'views', 'queries'].includes(cat.key)) {
    toast(cat.label + '（后续版本支持查看与编辑）')
    return
  }
  const k = db + ':' + cat.key
  if (expandedCats.has(k)) {
    expandedCats.delete(k)
  } else {
    expandedCats.add(k)
    if (cat.key !== 'queries') ensureObjects(db)
  }
}

function dblOpenCat(db, cat) {
  if (!['tables', 'views', 'queries'].includes(cat.key)) {
    toast(cat.label + '（后续版本支持查看与编辑）')
    return
  }
  expandedCats.add(db + ':' + cat.key)
  if (cat.key !== 'queries') ensureObjects(db)
  openDbObjects(db, cat.key)
}

async function refreshSchema() {
  for (const k of Object.keys(objects)) delete objects[k]
  for (const k of Object.keys(columnCache)) delete columnCache[k]
  for (const k of Object.keys(tableMetaCache)) delete tableMetaCache[k]
  for (const key of Array.from(expandedTables)) {
    const idx = key.indexOf('.')
    ensureTableMeta(key.slice(0, idx), key.slice(idx + 1))
  }
  await loadDbs()
  for (const db of Array.from(expandedDbs)) await ensureObjects(db)
  for (const t of tabs.value) {
    if (t.kind === 'table') {
      await loadTableMeta(t)
      if (!t.error) await loadTableData(t)
    }
  }
  toast('已刷新数据库对象')
}

function schemaRefreshFromModal() {
  for (const k of Object.keys(objects)) delete objects[k]
  for (const k of Object.keys(columnCache)) delete columnCache[k]
  for (const k of Object.keys(tableMetaCache)) delete tableMetaCache[k]
  for (const key of Array.from(expandedTables)) {
    const idx = key.indexOf('.')
    ensureTableMeta(key.slice(0, idx), key.slice(idx + 1))
  }
  loadDbs().then(async () => {
    for (const db of Array.from(expandedDbs)) await ensureObjects(db)
  })
  for (const t of tabs.value) {
    if (t.kind === 'table') {
      loadTableMeta(t)
      loadTableData(t)
    }
  }
}

watch(() => store.mysqlSchemaVersion, schemaRefreshFromModal)

function openDesigner(db, table) {
  if (!db) {
    toast('请先选择一个数据库', 'info')
    return
  }
  selectedDb.value = db
  const key = 'd:' + db + '.' + (table || '%new%')
  let tab = tabs.value.find((t) => t.key === key)
  if (!tab) {
    tabs.value.push({
      key, kind: 'design', db, table: table || '', dirty: false,
      title: table ? table + ' @' + db : '新表 @' + db
    })
    tab = tabs.value[tabs.value.length - 1]
  }
  activeKey.value = key
}

function onDesignSaved() {
  store.mysqlSchemaVersion = (store.mysqlSchemaVersion || 0) + 1
}

function onDesignCreated(d, name) {
  d.title = name + ' @' + d.db
  d.table = name
}

function openNewTable() {
  const db = Array.from(expandedDbs)[0] || props.conn.database || dbs.value[0]
  if (!db) return toast('没有可用的数据库', 'error')
  openDesigner(db, '')
}

// ---------- object context menus ----------
async function createDbOp() {
  dbModal.value = { tab: 'general', name: '', charset: '', collation: '', charsets: [], loading: true, saving: false, error: '' }
  try {
    const res = await api.get(`/api/mysql/charsets?connId=${encodeURIComponent(connId)}`)
    const m = dbModal.value
    if (!m) return
    m.charsets = res.charsets || []
    m.charset = res.serverCharset || (m.charsets[0] && m.charsets[0].name) || 'utf8mb4'
    const cs = m.charsets.find((c) => c.name === m.charset)
    m.collation = res.serverCollation || (cs && cs.defaultCollation) || ''
    if (cs && !(cs.collations || []).includes(m.collation)) m.collation = cs.defaultCollation || (cs.collations || [])[0] || ''
    m.loading = false
    nextTick(() => {
      const el = document.querySelector('.dbm-name')
      if (el) el.focus()
    })
  } catch (e) {
    dbModal.value = null
    toast(e.message, 'error', 5000)
  }
}

function onDbCharsetChange(v) {
  const m = dbModal.value
  if (!m) return
  m.charset = v
  const cs = (m.charsets || []).find((c) => c.name === v)
  if (cs && !(cs.collations || []).includes(m.collation)) {
    m.collation = cs.defaultCollation || (cs.collations || [])[0] || ''
  }
}

async function submitCreateDb() {
  const m = dbModal.value
  if (!m || m.saving) return
  const name = (m.name || '').trim()
  if (!name) {
    m.error = '请输入数据库名称'
    return
  }
  if (!/^[A-Za-z0-9_$]+$/.test(name)) {
    m.error = '数据库名只能包含字母、数字、下划线和 $'
    return
  }
  if ((dbs.value || []).some((d) => d.toLowerCase() === name.toLowerCase())) {
    m.error = '数据库已存在: ' + name
    return
  }
  m.error = ''
  m.saving = true
  try {
    await api.post('/api/mysql/create-database', { connId, database: name, charset: m.charset, collation: m.collation })
    toast('数据库已创建', 'success')
    dbModal.value = null
    await refreshSchema()
  } catch (e) {
    m.error = e.message
  } finally {
    if (dbModal.value) dbModal.value.saving = false
  }
}

async function renameTableOp(db, table) {
  const name = await askText('重命名表', table)
  if (!name || !name.trim() || name.trim() === table) return
  try {
    await withExec('正在重命名表…', () => api.post('/api/mysql/rename-table', { connId, database: db, from: table, to: name.trim() }))
    const tab = tabs.value.find((t) => t.kind === 'table' && t.db === db && t.table === table)
    if (tab) closeTab(tab.key)
    toast('已重命名表', 'success')
    await refreshSchema()
  } catch (e) { toast(e.message, 'error', 5000) }
}

async function truncateOp(db, table) {
  if (!(await askConfirm(`确定截断表 ${table} 吗？将清空全部数据且不可恢复`, '截断表'))) return
  try {
    await withExec('正在截断表…', () => api.post('/api/mysql/truncate-table', { connId, database: db, table }))
    toast('已截断表', 'success')
    const tab = tabs.value.find((t) => t.kind === 'table' && t.db === db && t.table === table)
    if (tab) await loadTableData(tab)
  } catch (e) { toast(e.message, 'error', 5000) }
}

async function emptyOp(db, table) {
  if (!(await askConfirm(`确定清空表 ${table} 的全部数据吗？`, '清空表'))) return
  try {
    await withExec('正在清空表…', () => api.post('/api/mysql/empty-table', { connId, database: db, table }))
    toast('已清空表', 'success')
    const tab = tabs.value.find((t) => t.kind === 'table' && t.db === db && t.table === table)
    if (tab) await loadTableData(tab)
  } catch (e) { toast(e.message, 'error', 5000) }
}

async function dropObjectOp(db, name, kind) {
  const label = kind === 'view' ? '视图' : kind === 'database' ? '数据库' : '表'
  const tip = kind === 'database' ? `确定删除数据库 ${db} 吗？该操作不可恢复！` : `确定删除${label} ${name} 吗？`
  if (!(await askConfirm(tip, kind === 'database' ? '删除数据库' : '删除' + label))) return
  try {
    await withExec('正在删除' + label + '…', () => api.post('/api/mysql/drop-object', { connId, database: kind === 'database' ? db : db, name, kind }))
    if (kind !== 'database') {
      const tab = tabs.value.find((t) => t.kind === 'table' && t.db === db && t.table === name)
      if (tab) closeTab(tab.key)
    }
    toast(`已删除${label}`, 'success')
    await refreshSchema()
  } catch (e) { toast(e.message, 'error', 5000) }
}

function downloadText(filename, content, mime = 'text/plain') {
  const blob = new Blob([content], { type: mime + ';charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}

async function exportTableSql(db, table) {
  try {
    const res = await withExec('正在导出表 SQL 文件…', () => api.get(`/api/mysql/dump?connId=${connId}&database=${encodeURIComponent(db)}&table=${encodeURIComponent(table)}`))
    downloadText(res.filename, res.content, 'application/sql')
    toast('已导出 ' + res.filename, 'success')
  } catch (e) { toast(e.message, 'error', 5000) }
}

async function exportDbSql(db, mode = 'all') {
  try {
    const res = await withExec('正在转储数据库 SQL 文件…', () => api.get(`/api/mysql/dump?connId=${connId}&database=${encodeURIComponent(db)}&mode=${encodeURIComponent(mode)}`))
    downloadText(res.filename, res.content, 'application/sql')
    toast((mode === 'structure' ? '已转储结构：' : '已转储结构和数据：') + res.filename, 'success')
  } catch (e) { toast(e.message, 'error', 5000) }
}

function pickScript(db) {
  pendingScriptDb.value = db || ''
  if (scriptInput.value) {
    scriptInput.value.value = ''
    scriptInput.value.click()
  }
}

async function onScriptFile(e) {
  const f = e.target.files?.[0]
  if (!f) return
  try {
    const sql = await f.text()
    if (!sql.trim()) return toast('SQL 文件为空', 'error')
    const res = await withExec('正在执行 SQL 文件…', () => api.post('/api/mysql/run-script', { connId, database: pendingScriptDb.value, sql }))
    toast(res.message || '脚本执行完成', 'success')
    await refreshSchema()
  } catch (err) {
    toast(err.message, 'error', 7000)
  }
}

function tableCtx(ev, db, t) {
  openCtx(ev, [
    { label: '打开表', icon: '▦', cls: 'load', action: () => openTable(db, t.name) },
    { label: '设计表', icon: '✎', action: () => openDesigner(db, t.name) },
    { label: '导出数据…', icon: '⤓', action: () => openAdmin('export', t.name, db) },
    { label: '导入数据…', icon: '⤒', action: () => openAdmin('import', t.name, db) },
    { label: '生成测试数据…', icon: '✦', action: () => openAdmin('generate', t.name, db) },
    { sep: true },
    { label: '重命名表', icon: '✎', action: () => renameTableOp(db, t.name) },
    { label: '清空表', icon: '⌫', action: () => emptyOp(db, t.name) },
    { label: '截断表', icon: '✂', action: () => truncateOp(db, t.name) },
    { label: '删除表', icon: '✕', cls: 'danger', action: () => dropObjectOp(db, t.name, 'table') },
    { sep: true },
    { label: '导出 SQL 文件', icon: '⤓', action: () => exportTableSql(db, t.name) },
    { label: '复制名称', icon: '⎘', action: () => copyText(t.name, '表名') },
    { label: '新建查询', icon: '⌕', action: () => newQuery(db) },
    { label: '刷新', icon: '↻', action: () => refreshSchema() }
  ])
}

function viewCtx(ev, db, v) {
  openCtx(ev, [
    { label: '打开视图', icon: '◫', cls: 'load', action: () => openTable(db, v.name) },
    { label: '删除视图', icon: '✕', cls: 'danger', action: () => dropObjectOp(db, v.name, 'view') },
    { sep: true },
    { label: '复制名称', icon: '⎘', action: () => copyText(v.name, '视图名') },
    { label: '刷新', icon: '↻', action: () => refreshSchema() }
  ])
}

function dbCtx(ev, db) {
  openCtx(ev, [
    { label: '打开数据库', icon: '▤', cls: 'load', action: () => openDbObjects(db, 'tables') },
    { label: '新建查询', icon: '⌕', action: () => newQuery(db) },
    { label: '新建表', icon: '＋', action: () => openDesigner(db, '') },
    { label: '数据库工具…', icon: '⚙', action: () => openAdmin('export', '', db) },
    { label: '数据字典…', icon: '▤', action: () => openAdmin('dict', '', db) },
    { label: '对比同步…', icon: '⇄', action: () => openAdmin('sync', '', db) },
    { label: 'ER 关系图…', icon: '◈', action: () => openAdmin('er', '', db) },
    { label: '执行 SQL 文件…', icon: '▶', action: () => pickScript(db) },
    { label: 'SQL 恢复向导…', icon: '↺', action: () => openAdmin('restore', '', db) },
    { label: '转储 SQL 文件', icon: '⤓', submenu: [
      { label: '仅结构', action: () => exportDbSql(db, 'structure') },
      { label: '结构和数据', action: () => exportDbSql(db, 'all') }
    ] },
    { sep: true },
    { label: '删除数据库', icon: '✕', cls: 'danger', action: () => dropObjectOp(db, db, 'database') },
    { label: '复制名称', icon: '⎘', action: () => copyText(db, '数据库名') },
    { label: '刷新', icon: '↻', action: () => refreshSchema() }
  ])
}

function treeCtx(ev) {
  openCtx(ev, [
    { label: '新建数据库', icon: '＋', cls: 'load', action: () => createDbOp() },
    { label: '新建查询', icon: '⌕', action: () => newQuery(Array.from(expandedDbs)[0] || props.conn.database || dbs.value[0] || '') },
    { sep: true },
    { label: '刷新', icon: '↻', action: () => refreshSchema() }
  ])
}

// ---------- query tabs ----------
function newQuery(db, sql = '', title = null) {
  if (db) selectedDb.value = db
  const n = querySeq.value++
  const key = 'q-' + n
  const tab = {
    key, kind: 'query', title: title || '无标题 ' + n, connId, db: db || props.conn.database || dbs.value[0] || '',
    sql, saved: false, savedId: null, libId: null, result: null, message: '', error: '', resultTab: 'result', selCell: { r: 0, c: 0 }, loading: false, explaining: false, execStart: null, maskResult: false
  }
  tabs.value.push(tab)
  activeKey.value = key
  return tabs.value[tabs.value.length - 1]
}

// ---------- SQL 库 (global scripts, not bound to a connection/database) ----------
watch(() => sqlLib.pendingQuery, (p) => {
  if (!p || p.connId !== connId) return
  const { db, sql, title, scriptId } = p
  sqlLib.pendingQuery = null
  const tab = newQuery(db || '', sql || '', title || 'SQL 库')
  if (scriptId) tab.libId = scriptId
}, { immediate: true })

const sqlLibPickerOpen = ref(false)
const sqlLibPickerQ = ref('')
const sqlLibPickerList = computed(() => {
  const q = sqlLibPickerQ.value.trim().toLowerCase()
  return (sqlLib.scripts || []).filter((x) => !q || ((x.name || '') + ' ' + (x.sql || '') + ' ' + (x.category || '') + ' ' + (x.tags || []).join(' ')).toLowerCase().includes(q))
})

async function openSqlLibPicker() {
  await loadSqlLib(true)
  sqlLibPickerQ.value = ''
  sqlLibPickerOpen.value = true
}

async function pickSqlLibScript(sc) {
  const q = activeQuery.value
  if (q && (q.sql || '').trim()) {
    if (!(await askConfirm('当前查询内容将被 SQL 库脚本替换，继续吗？', '从 SQL 库打开'))) return
  }
  sqlLibPickerOpen.value = false
  if (!q) {
    const tab = newQuery(sc.db || '', sc.sql || '', sc.name || 'SQL 库')
    tab.libId = sc.id || null
  } else {
    q.sql = sc.sql || ''
    if (sc.name) q.title = sc.name
    q.libId = sc.id || null
  }
  toast('已载入 SQL 库脚本：' + (sc.name || ''), 'success')
}

// ---------- 保存查询到 SQL 库 ----------
const sqlLibSave = reactive({
  open: false, mode: 'create', targetId: '', targetName: '', name: '', category: '', tagsText: '', description: '',
  fullSql: '', selSql: '', useSel: false, saving: false, error: ''
})
const sqlLibSaveSql = computed(() => (sqlLibSave.useSel && sqlLibSave.selSql ? sqlLibSave.selSql : sqlLibSave.fullSql))
const sqlLibSaveCategories = computed(() => {
  const opts = (sqlLib.categories || []).map((c) => ({ label: c, value: c }))
  opts.push({ label: '＋ 新建分类…', value: '__new__' })
  return opts
})
async function onSqlSaveCategory(v) {
  if (v === '__new__') {
    const name = await askText('新建分类', '', '分类名称，如 发布检查')
    const t = String(name || '').trim()
    if (t) {
      if (!sqlLib.categories.includes(t)) sqlLib.categories.push(t)
      sqlLibSave.category = t
    }
    return
  }
  sqlLibSave.category = v
}

function sqlLibSaveTitle(linked, q) {
  if (linked) return linked.name
  if (q && q.title && !/^无标题/.test(q.title)) return q.title
  return 'SQL 脚本'
}

async function saveSqlToLibrary() {
  const q = activeQuery.value
  if (!q) return
  const ta = sqlInputRef.value
  const sel = ta ? ta.value.slice(ta.selectionStart, ta.selectionEnd).trim() : ''
  const full = (q.sql || '').trim()
  if (!full && !sel) {
    toast('没有可保存的 SQL', 'info')
    return
  }
  await loadSqlLib(true)
  const linked = q.libId ? findScript(q.libId) : null
  sqlLibSave.mode = linked ? 'update' : 'create'
  sqlLibSave.targetId = linked ? linked.id : ''
  sqlLibSave.targetName = linked ? linked.name : ''
  sqlLibSave.name = sqlLibSaveTitle(linked, q)
  sqlLibSave.category = linked ? (linked.category || '') : (sqlLib.categories.includes('取数 SQL') ? '取数 SQL' : (sqlLib.categories[0] || '取数 SQL'))
  sqlLibSave.tagsText = linked ? (linked.tags || []).join(', ') : ''
  sqlLibSave.description = linked ? (linked.description || '') : (q.db ? '来自查询 · 数据库 ' + q.db : '')
  sqlLibSave.fullSql = full || sel
  sqlLibSave.selSql = sel
  sqlLibSave.useSel = !!sel && sel !== full
  sqlLibSave.saving = false
  sqlLibSave.error = ''
  sqlLibSave.open = true
}

async function submitSqlLibSave() {
  if (sqlLibSave.saving) return
  const name = sqlLibSave.name.trim()
  if (!name) {
    sqlLibSave.error = '请输入脚本名称'
    return
  }
  const sql = sqlLibSaveSql.value.trim()
  if (!sql) {
    sqlLibSave.error = 'SQL 内容不能为空'
    return
  }
  sqlLibSave.saving = true
  sqlLibSave.error = ''
  const tags = sqlLibSave.tagsText.split(/[,，\s]+/).map((x) => x.trim()).filter(Boolean)
  const payload = { name, description: (sqlLibSave.description || '').trim(), category: sqlLibSave.category || '未分类', tags, sql }
  try {
    const q = activeQuery.value
    if (sqlLibSave.mode === 'update' && sqlLibSave.targetId) {
      const saved = await saveScript(sqlLibSave.targetId, payload)
      if (q) q.libId = saved.id
      toast('已更新 SQL 库脚本：' + saved.name + '（v' + (saved.version || 1) + '）', 'success')
    } else {
      const saved = await createScript(payload)
      toast('已保存到 SQL 库：' + saved.name + '（分类：' + (saved.category || '未分类') + '）', 'success')
      if (q) {
        q.libId = saved.id
        if (!q.title || /^无标题/.test(q.title)) q.title = saved.name
      }
    }
    sqlLibSave.open = false
  } catch (e) {
    sqlLibSave.error = e.message || '保存失败'
  } finally {
    sqlLibSave.saving = false
  }
}

async function closeTab(key) {
  const i = tabs.value.findIndex((t) => t.key === key)
  if (i < 0) return
  if (tabs.value[i].kind === 'design' && tabs.value[i].dirty && !(await askConfirm('「' + tabs.value[i].title + '」的设计尚未保存，确定关闭吗？', '关闭页签'))) return
  const closedDb = tabs.value[i].db
  tabs.value.splice(i, 1)
  if (activeKey.value === key) {
    if (tabs.value.length) {
      activeKey.value = tabs.value[Math.max(0, i - 1)].key
    } else {
      // no tabs left: fall back to the table list of the current database
      activeKey.value = ''
      const db = selectedDb.value || closedDb || pickDefaultDb()
      if (db) openDbObjects(db, 'tables')
      else newQuery('')
    }
  }
}

function openSavedQuery(q) {
  if (q.db) selectedDb.value = q.db
  const key = 'saved-' + q.id
  if (!tabs.value.some((t) => t.key === key)) {
    tabs.value.push({
      key, kind: 'query', title: q.name, connId, db: q.db, sql: q.sql, saved: true, savedId: q.id,
      result: null, message: '', error: '', resultTab: 'result', selCell: { r: 0, c: 0 }, loading: false, explaining: false, execStart: null, maskResult: false
    })
  }
  activeKey.value = key
}

function persistQueries() {
  try { localStorage.setItem('ops_saved_queries_' + connId, JSON.stringify(savedQueries.value)) } catch (e) { /* ignore */ }
}

function saveQuery() {
  const q = activeQuery.value
  if (!q) return
  if (q.saved && q.savedId) {
    const sq = savedQueries.value.find((x) => x.id === q.savedId)
    if (sq) { sq.name = q.title; sq.sql = q.sql; sq.updatedAt = Date.now(); persistQueries(); toast('查询已保存', 'success') }
    return
  }
  saveQueryAs()
}

async function saveQueryAs() {
  const q = activeQuery.value
  if (!q) return
  const name = await askText('保存查询', q.title.startsWith('无标题') ? '我的查询' : q.title, '查询名称')
  if (!name || !name.trim()) return
  const id = 'sq-' + Date.now()
  savedQueries.value.push({ id, name: name.trim(), sql: q.sql, db: q.db, updatedAt: Date.now() })
  q.title = name.trim()
  q.saved = true
  q.savedId = id
  persistQueries()
  if (q.db) expandedCats.add(q.db + ':queries')
  toast('查询已保存', 'success')
}

async function renameSavedQuery(sq) {
  const name = await askText('重命名查询', sq.name, '查询名称')
  if (!name || !name.trim()) return
  sq.name = name.trim()
  sq.updatedAt = Date.now()
  const tab = tabs.value.find((t) => t.savedId === sq.id)
  if (tab) tab.title = sq.name
  persistQueries()
}

async function deleteSavedQuery(sq) {
  if (!(await askConfirm(`确定删除查询「${sq.name}」吗？`, '删除查询'))) return
  savedQueries.value = savedQueries.value.filter((x) => x.id !== sq.id)
  const key = 'saved-' + sq.id
  if (tabs.value.some((t) => t.key === key)) closeTab(key)
  persistQueries()
  toast('已删除查询', 'success')
}

function savedQueryCtx(ev, sq) {
  openCtx(ev, [
    { label: '打开查询', icon: '⌕', cls: 'load', action: () => openSavedQuery(sq) },
    { label: '运行查询', icon: '▶', action: () => { openSavedQuery(sq); nextTick(() => runQuery()) } },
    { sep: true },
    { label: '重命名', icon: '✎', action: () => renameSavedQuery(sq) },
    { label: '删除查询', icon: '✕', cls: 'danger', action: () => deleteSavedQuery(sq) },
    { sep: true },
    { label: '复制 SQL', icon: '⎘', action: () => copyText(sq.sql || '', 'SQL') }
  ])
}

// ---------- query history ----------
function loadHistory() {
  try { history.value = JSON.parse(localStorage.getItem('ops_query_history_' + connId) || '[]') } catch (e) { history.value = [] }
}
function pushHistory(entry) {
  history.value = [entry, ...history.value].slice(0, 100)
  try { localStorage.setItem('ops_query_history_' + connId, JSON.stringify(history.value)) } catch (e) { /* ignore */ }
}
function openHistory(h) {
  newQuery(h.db || props.conn.database || dbs.value[0] || '', h.sql, '历史查询')
  historyOpen.value = false
}
function clearHistory() {
  history.value = []
  try { localStorage.removeItem('ops_query_history_' + connId) } catch (e) { /* ignore */ }
  toast('查询记录已清空')
}

// ---------- table tabs ----------
async function openTable(db, table) {
  if (db) selectedDb.value = db
  rememberRecentTable(db, table)
  const key = 't:' + db + '.' + table
  let tab = tabs.value.find((t) => t.key === key)
  if (!tab) {
    tabs.value.push({
      key, kind: 'table', title: '表 · ' + table, db, table, subTab: 'data',
      data: null, meta: null, loading: false, error: '', errorDetail: '', metaError: '', metaErrorDetail: '', showErrDetail: false,
      page: 1, size: 100, total: 0, totalApprox: true, totalExact: false, hasMore: false, loadSeq: 0, orderBy: '', orderDir: 'asc', filter: '',
      showFilter: false, filters: [], sorts: [], appliedFilters: [], appliedSorts: [],
      primaryKeys: [], editable: false, editableReason: '', edits: {}, deleted: {}, newRows: [], saving: false, editing: null,
      selectedRows: {}, selAnchor: null, selCell: null, cellSel: null, cellAnchor: null, colSel: null, colAnchor: null, dragging: false,
      undoStack: [], redoStack: [], _editCaptured: false
    })
    // IMPORTANT: after push, fetch the reactive proxy from tabs.value so async mutations trigger re-renders
    tab = tabs.value[tabs.value.length - 1]
  }
  activeKey.value = key
  await Promise.all([loadTableData(tab), loadTableMeta(tab)])
}

async function loadTableMeta(tab) {
  try {
    tab.meta = await api.get(`/api/mysql/table-meta?connId=${connId}&database=${encodeURIComponent(tab.db)}&table=${encodeURIComponent(tab.table)}`)
    tab.metaError = ''
    tab.metaErrorDetail = ''
  } catch (e) {
    tab.metaError = e.message
    tab.metaErrorDetail = e.detail || ''
  }
}

function tablePageCount(tab) {
  if (!tab) return 1
  if (tab.total > 0) return Math.max(1, Math.ceil(tab.total / (tab.size || 100)))
  return Math.max(tab.page || 1, 1)
}

function tableHasNext(tab) {
  if (!tab) return false
  if (tab.hasMore !== undefined && tab.hasMore !== null) return !!tab.hasMore
  return (tab.page || 1) < tablePageCount(tab)
}

function tableTotalText(tab) {
  if (!tab) return ''
  if (tab.total > 0) return (tab.totalApprox ? '约 ' : '共 ') + tab.total + ' 条'
  if (tab.totalExact) return '共 0 条'
  return '统计中…'
}

async function loadTableCount(tab, countQs, loadSeq, ctrl) {
  try {
    const res = await api.get('/api/mysql/table-count?' + countQs.toString(), { signal: ctrl.signal })
    if (!tab || tab.loadSeq !== loadSeq) return
    const total = Number(res.total) || 0
    tab.total = total
    tab.totalExact = true
    tab.totalApprox = false
    tab.hasMore = tab.page < Math.max(1, Math.ceil(total / (tab.size || 100)))
  } catch (e) {
    // Exact count is best-effort in the background; the grid stays usable with the estimated total.
  }
}

async function loadTableData(tab) {
  if (tab.abort) {
    try { tab.abort.abort() } catch (e) { /* ignore */ }
  }
  const ctrl = new AbortController()
  tab.abort = ctrl
  const loadSeq = (tab.loadSeq || 0) + 1
  tab.loadSeq = loadSeq
  tab.loading = true
  tab.loadingStart = Date.now()
  tab.error = ''
  tab.errorDetail = ''
  try {
    const qs = new URLSearchParams({ connId, database: tab.db, table: tab.table, page: String(tab.page), size: String(tab.size) })
    const af = (tab.appliedFilters || []).map(normF)
    const as = (tab.appliedSorts || []).map(normS)
    if (af.length) qs.set('filters', JSON.stringify(af))
    else if (tab.filter && tab.filter.trim()) qs.set('filter', tab.filter.trim())
    if (as.length) qs.set('sorts', JSON.stringify(as))
    else if (tab.orderBy) {
      qs.set('orderBy', tab.orderBy)
      qs.set('orderDir', tab.orderDir)
    }
    const res = await api.get('/api/mysql/table-data?' + qs.toString(), { signal: ctrl.signal })
    if (tab.loadSeq !== loadSeq) return
    tab.data = { columns: res.columns, rows: res.rows }
    tab.total = res.total
    tab.totalApprox = res.totalApprox !== false
    tab.totalExact = res.totalExact === true
    tab.hasMore = !!res.hasMore
    tab.page = res.page || tab.page
    tab.primaryKeys = res.primaryKeys || []
    tab.editable = !!res.editable
    tab.editableReason = res.editableReason || ''
    tab.edits = {}
    tab.deleted = {}
    tab.newRows = []
    tab.editing = null
    tab.selectedRows = {}
    tab.selAnchor = null
    tab.selCell = null
    tab.cellSel = null
    tab.cellAnchor = null
    tab.colSel = null
    tab.colAnchor = null
    tab.dragging = false
    if (tab.abort === ctrl) {
      tab.abort = null
      tab.loading = false
      tab.loadingStart = null
    }
    // Rows are on screen now; resolve the exact row count in the background.
    const countQs = new URLSearchParams({ connId, database: tab.db, table: tab.table })
    if (af.length) countQs.set('filters', JSON.stringify(af))
    else if (tab.filter && tab.filter.trim()) countQs.set('filter', tab.filter.trim())
    loadTableCount(tab, countQs, loadSeq, ctrl)
  } catch (e) {
    if (!(e && e.name === 'AbortError')) {
      tab.error = e.message
      tab.errorDetail = e.detail || ''
    }
    if (tab.abort === ctrl) {
      tab.abort = null
      tab.loading = false
      tab.loadingStart = null
    }
  }
}

function cancelTableLoad(tab) {
  if (!tab) return
  if (tab.abort) {
    try { tab.abort.abort() } catch (e) { /* ignore */ }
  }
  toast('已停止加载', 'info')
}

function retryTableData(tab) {
  if (!tab || tab.loading) return
  loadTableData(tab)
}

function retryTableMeta(tab) {
  if (!tab) return
  loadTableMeta(tab)
}

function clearTableError(tab) {
  if (!tab) return
  tab.error = ''
  tab.errorDetail = ''
  tab.showErrDetail = false
}

function copyTableError(tab, meta = false) {
  if (!tab) return
  const msg = meta ? tab.metaError : tab.error
  const detail = meta ? tab.metaErrorDetail : tab.errorDetail
  const text = [msg, detail && detail !== msg ? '技术详情：' + detail : ''].filter(Boolean).join('\n')
  copyText(text, '错误信息')
}

function colHeaderTip(c) {
  const cm = c && c.comment ? String(c.comment).trim() : ''
  return c.label + (c.type ? '  (' + c.type + ')' : '') + '\n' + (cm ? '注释：' + cm : '注释：无')
}

function hasChanges(tab) {
  return Object.keys(tab.edits || {}).length > 0 || Object.values(tab.deleted || {}).some(Boolean) || (tab.newRows || []).length > 0
}

async function reloadTable(tab) {
  if (hasChanges(tab) && !(await askConfirm('有未保存的修改，刷新后将丢弃，继续吗？'))) return
  await Promise.all([loadTableData(tab), loadTableMeta(tab)])
}

function appliedSortDir(tab, col) {
  const s = (tab.appliedSorts || []).find((x) => x.field === col)
  if (s) return s.dir === 'DESC' ? 'DESC' : 'ASC'
  if (tab.orderBy === col) return (tab.orderDir || 'asc').toUpperCase() === 'DESC' ? 'DESC' : 'ASC'
  return ''
}

async function applyHeaderSort(tab, col, dir) {
  if (hasChanges(tab) && !(await askConfirm('有未保存的修改，切换排序后将丢弃，继续吗？'))) return
  const rule = { field: col, dir: dir === 'DESC' ? 'DESC' : 'ASC' }
  tab.sorts = [{ ...rule }]
  tab.appliedSorts = [{ ...rule }]
  tab.orderBy = col
  tab.orderDir = rule.dir.toLowerCase()
  tab.page = 1
  await loadTableData(tab)
}

async function clearSorts(tab) {
  if (hasChanges(tab) && !(await askConfirm('有未保存的修改，移除排序后将丢弃，继续吗？'))) return
  tab.sorts = []
  tab.appliedSorts = []
  tab.orderBy = ''
  tab.orderDir = 'asc'
  tab.page = 1
  await loadTableData(tab)
}

function addFilterForColumn(tab, col) {
  if (!tab.filters) tab.filters = []
  tab.showFilter = true
  tab.filters.push({ logic: 'AND', field: col, op: 'contains', value: '', value2: '' })
}

function headerMenu(ev, tab, col) {
  const rule = (tab.sorts || []).find((x) => x.field === col)
  const curDir = rule ? (rule.dir || 'ASC') : ''
  const hasAnySort = (tab.sorts && tab.sorts.length) || (tab.appliedSorts && tab.appliedSorts.length) || tab.orderBy
  openCtx(ev, [
    { label: '升序排序', icon: '↑', cls: curDir === 'ASC' ? 'load' : '', action: () => applyHeaderSort(tab, col, 'ASC') },
    { label: '降序排序', icon: '↓', cls: curDir === 'DESC' ? 'load' : '', action: () => applyHeaderSort(tab, col, 'DESC') },
    { sep: true },
    { label: '移除所有排序', icon: '⊘', disabled: !hasAnySort, action: () => clearSorts(tab) },
    { sep: true },
    { label: '添加筛选', icon: '＋', action: () => addFilterForColumn(tab, col) }
  ])
}

async function setPage(tab, p) {
  const maxPage = Math.max(1, Math.ceil(tab.total / tab.size))
  if (p < 1 || p > maxPage) return
  if (hasChanges(tab) && !(await askConfirm('有未保存的修改，翻页后将丢弃，继续吗？'))) return
  tab.page = p
  await loadTableData(tab)
}

async function changeSize(tab, size) {
  if (hasChanges(tab) && !(await askConfirm('有未保存的修改，切换每页条数后将丢弃，继续吗？'))) return
  tab.size = size
  tab.page = 1
  await loadTableData(tab)
}

// ---------- table data: Navicat-style filter & sort criteria ----------
const FILTER_OPS = [
  { value: 'eq', label: '等于' },
  { value: 'ne', label: '不等于' },
  { value: 'gt', label: '大于' },
  { value: 'gte', label: '大于等于' },
  { value: 'lt', label: '小于' },
  { value: 'lte', label: '小于等于' },
  { value: 'contains', label: '包含' },
  { value: 'ncontains', label: '不包含' },
  { value: 'starts', label: '开头是' },
  { value: 'nstarts', label: '开头不是' },
  { value: 'ends', label: '结尾是' },
  { value: 'nends', label: '结尾不是' },
  { value: 'isnull', label: '是 null' },
  { value: 'notnull', label: '不是 null' },
  { value: 'isempty', label: '是空的' },
  { value: 'notempty', label: '不是空的' },
  { value: 'between', label: '介于' },
  { value: 'nbetween', label: '不介于' },
  { value: 'in', label: '在列表' },
  { value: 'nin', label: '不在列表' },
  { value: 'custom', label: '自定义' }
]
const SORT_DIRS = [{ value: 'ASC', label: '升序 ↑' }, { value: 'DESC', label: '降序 ↓' }]
const NO_VALUE_OPS = new Set(['isnull', 'notnull', 'isempty', 'notempty'])

function opLabel(op) {
  const o = FILTER_OPS.find((x) => x.value === op)
  return o ? o.label : op
}
function filterOpNeedsValue(op) {
  return !NO_VALUE_OPS.has(op)
}
function filterOpNeedsTwo(op) {
  return op === 'between' || op === 'nbetween'
}
function tableColumns(tab) {
  return ((tab && tab.data && tab.data.columns) || []).map((c) => c.label)
}
function normF(c) {
  return {
    logic: (c.logic || 'AND').toUpperCase() === 'OR' ? 'OR' : 'AND',
    field: c.field || '',
    op: c.op || '',
    value: c.value == null ? '' : String(c.value),
    value2: c.value2 == null ? '' : String(c.value2)
  }
}
function normS(x) {
  return { field: x.field || '', dir: (x.dir || 'ASC').toUpperCase() === 'DESC' ? 'DESC' : 'ASC' }
}
function sigOf(filters, sorts) {
  return JSON.stringify({ f: (filters || []).map(normF), s: (sorts || []).map(normS) })
}
function criteriaDirty(tab) {
  return sigOf(tab.filters, tab.sorts) !== sigOf(tab.appliedFilters, tab.appliedSorts)
}
function filterChipText(c) {
  if (c.op === 'custom') return c.value || ''
  if (!filterOpNeedsValue(c.op)) return c.field + ' ' + opLabel(c.op)
  if (filterOpNeedsTwo(c.op)) return c.field + ' ' + opLabel(c.op) + ' ' + c.value + ' ~ ' + c.value2
  if (c.op === 'in' || c.op === 'nin') return c.field + ' ' + opLabel(c.op) + ' (' + c.value + ')'
  return c.field + ' ' + opLabel(c.op) + ' ' + c.value
}
function toggleFilterPanel(tab) {
  tab.showFilter = !tab.showFilter
}
function addFilter(tab) {
  const cols = tableColumns(tab)
  if (!tab.filters) tab.filters = []
  tab.filters.push({ logic: 'AND', field: cols[0] || '', op: 'contains', value: '', value2: '' })
}
function removeFilter(tab, i) {
  tab.filters.splice(i, 1)
}
function toggleFilterLogic(c) {
  c.logic = (c.logic || 'AND').toUpperCase() === 'OR' ? 'AND' : 'OR'
}
function onFilterOpChange(c, v) {
  c.op = v
}
function addSortRule(tab) {
  const cols = tableColumns(tab)
  if (!tab.sorts) tab.sorts = []
  const used = new Set(tab.sorts.map((x) => x.field))
  const field = cols.find((c) => !used.has(c)) || cols[0] || ''
  tab.sorts.push({ field, dir: 'ASC' })
}
function removeSortRule(tab, i) {
  tab.sorts.splice(i, 1)
}
let sortClipboard = null
function sortRuleCtx(ev, tab, i) {
  const rule = tab.sorts[i]
  if (!rule) return
  const cols = tableColumns(tab)
  const at = { clientX: ev.clientX, clientY: ev.clientY, preventDefault() {}, stopPropagation() {} }
  openCtx(ev, [
    { label: '更改字段', icon: '⇄', action: () => openCtx({ clientX: at.clientX, clientY: at.clientY, preventDefault() {}, stopPropagation() {} }, cols.map((c) => ({ label: c, icon: rule.field === c ? '✓' : '·', action: () => { rule.field = c } }))) },
    { label: '升序排序', icon: '↑', action: () => { rule.dir = 'ASC' } },
    { label: '降序排序', icon: '↓', action: () => { rule.dir = 'DESC' } },
    { sep: true },
    { label: '复制', icon: '⧉', action: () => { sortClipboard = JSON.stringify([normS(rule)]); toast('已复制排序准则') } },
    { label: '复制所有排序', icon: '⧉', action: () => { sortClipboard = JSON.stringify((tab.sorts || []).map(normS)); toast('已复制所有排序准则') } },
    { label: '粘贴', icon: '⎘', disabled: !sortClipboard, action: () => {
      try {
        const arr = JSON.parse(sortClipboard || '[]')
        for (const x of arr) {
          if (x && cols.includes(x.field)) tab.sorts.push(normS(x))
        }
      } catch (e) { /* ignore */ }
    } },
    { sep: true },
    { label: '删除', icon: '✕', cls: 'danger', action: () => tab.sorts.splice(i, 1) },
    { label: '清除所有排序', icon: '⊘', action: () => { tab.sorts = [] } },
    { label: '清除所有筛选 & 排序', icon: '⊘', action: () => clearTableFilter(tab) }
  ])
}
async function openFilterValueMenu(ev, tab, cond) {
  if (!cond.field) {
    toast('请先选择字段', 'info')
    return
  }
  if (cond.op === 'custom' || !filterOpNeedsValue(cond.op) || filterOpNeedsTwo(cond.op)) {
    toast('该运算符不需要从列表选择值', 'info')
    return
  }
  try {
    const res = await api.get(`/api/mysql/column-values?connId=${encodeURIComponent(connId)}&database=${encodeURIComponent(tab.db)}&table=${encodeURIComponent(tab.table)}&column=${encodeURIComponent(cond.field)}&limit=200`)
    const vals = res.values || []
    if (!vals.length) {
      toast('该字段没有可选的值', 'info')
      return
    }
    const rect = ev.currentTarget ? ev.currentTarget.getBoundingClientRect() : { left: ev.clientX, bottom: ev.clientY }
    openCtx({ clientX: rect.left, clientY: rect.bottom + 2, preventDefault() {}, stopPropagation() {} }, vals.map((v) => ({
      label: String(v).length > 48 ? String(v).slice(0, 48) + '…' : String(v),
      icon: '·',
      action: () => {
        if (cond.op === 'in' || cond.op === 'nin') {
          const cur = String(cond.value || '').replace(/[,，]\s*$/, '')
          cond.value = cur ? cur + ',' + v : String(v)
        } else {
          cond.value = String(v)
        }
      }
    })))
  } catch (e) {
    toast(e.message, 'error')
  }
}
async function applyFilterAndSort(tab) {
  const cols = tableColumns(tab)
  const filters = []
  for (const c of (tab.filters || [])) {
    const op = c.op || ''
    if (op === 'custom') {
      if (!String(c.value || '').trim()) {
        toast('自定义条件不能为空', 'error')
        return
      }
    } else {
      if (!c.field || !cols.includes(c.field)) {
        toast('筛选字段不存在: ' + (c.field || '(空)'), 'error')
        return
      }
      if (filterOpNeedsTwo(op)) {
        if (!String(c.value || '').trim() || !String(c.value2 || '').trim()) {
          toast('「' + opLabel(op) + '」需要填写两个值', 'error')
          return
        }
      } else if (filterOpNeedsValue(op) && !String(c.value || '').trim()) {
        toast('请填写筛选值（' + c.field + '）', 'error')
        return
      }
    }
    filters.push(normF(c))
  }
  const sorts = []
  for (const x of (tab.sorts || [])) {
    if (!x.field) continue
    if (!cols.includes(x.field)) {
      toast('排序字段不存在: ' + x.field, 'error')
      return
    }
    sorts.push(normS(x))
  }
  if (hasChanges(tab) && !(await askConfirm('有未保存的修改，应用筛选后将丢弃，继续吗？'))) return
  tab.appliedFilters = filters
  tab.appliedSorts = sorts
  tab.orderBy = sorts.length ? sorts[0].field : ''
  tab.orderDir = sorts.length ? sorts[0].dir.toLowerCase() : 'asc'
  tab.filter = ''
  tab.page = 1
  await loadTableData(tab)
  if (!tab.error) {
    toast(filters.length || sorts.length ? '已应用筛选 & 排序' : '已清除筛选 & 排序', 'success')
  }
}

// ---------- workbench: quick switch between objects (tables/views) and queries ----------
function currentDbForObjects() {
  const cur = activeTab.value
  if (cur && cur.db && (cur.kind === 'dbobj' || cur.kind === 'table' || cur.kind === 'design')) return cur.db
  if (cur && cur.kind === 'query' && (cur.connId || connId) === connId && cur.db) return cur.db
  return selectedDb.value || Array.from(expandedDbs)[0] || pickDefaultDb()
}
function quickSwitchDbObj(sub) {
  const db = currentDbForObjects()
  if (!db) {
    toast('请先选择一个数据库', 'info')
    return
  }
  openDbObjects(db, sub)
}

function cellEditValue(tab, ri, ci) {
  const k = ri + ':' + ci
  if (tab.edits[k] !== undefined) return tab.edits[k]
  const v = tab.data.rows[ri][ci]
  return v === null || v === undefined ? '' : v
}

const newRowPicker = reactive({ key: '', ci: -1 })
function toggleNewRowPicker(key, ci) {
  if (newRowPicker.key === key && newRowPicker.ci === ci) {
    newRowPicker.key = ''
    newRowPicker.ci = -1
  } else {
    newRowPicker.key = key
    newRowPicker.ci = ci
  }
}
function closeNewRowPicker() {
  newRowPicker.key = ''
  newRowPicker.ci = -1
}

function temporalKind(type) {
  const t = String(type || '').toLowerCase().split('(')[0].trim()
  if (t === 'date') return 'date'
  if (t === 'datetime' || t === 'timestamp') return 'datetime'
  if (t === 'time') return 'time'
  return ''
}

function enumKind(type) {
  const t = String(type || '').trim().toLowerCase()
  if (t.startsWith('enum(')) return 'enum'
  if (t.startsWith('set(')) return 'set'
  return ''
}
function parseEnumValues(type) {
  const txt = String(type || '').trim()
  const m = txt.match(/^(?:enum|set)\((.*)\)$/i)
  if (!m) return []
  const out = []
  const re = /'((?:[^']|'')*)'/g
  let x
  while ((x = re.exec(m[1]))) out.push(x[1].replace(/''/g, "'"))
  return out
}
function snapshotTabEdit(tab) {
  return {
    edits: { ...(tab.edits || {}) },
    deleted: { ...(tab.deleted || {}) },
    newRows: JSON.parse(JSON.stringify(tab.newRows || []))
  }
}
function pushUndo(tab) {
  if (!tab) return
  if (!Array.isArray(tab.undoStack)) tab.undoStack = []
  if (!Array.isArray(tab.redoStack)) tab.redoStack = []
  tab.undoStack.push(snapshotTabEdit(tab))
  if (tab.undoStack.length > 50) tab.undoStack.shift()
  tab.redoStack = []
}
function applyTabEditSnapshot(tab, s) {
  tab.edits = { ...(s.edits || {}) }
  tab.deleted = { ...(s.deleted || {}) }
  tab.newRows = (s.newRows || []).map((r) => ({ key: r.key, values: reactive({ ...(r.values || {}) }) }))
  tab.editing = null
  tab._editCaptured = false
}
function undoGridEdit(tab) {
  if (!tab || !Array.isArray(tab.undoStack) || !tab.undoStack.length) return false
  if (!Array.isArray(tab.redoStack)) tab.redoStack = []
  tab.redoStack.push(snapshotTabEdit(tab))
  applyTabEditSnapshot(tab, tab.undoStack.pop())
  toast('已撤销上一步编辑', 'info', 1500)
  return true
}
function redoGridEdit(tab) {
  if (!tab || !Array.isArray(tab.redoStack) || !tab.redoStack.length) return false
  if (!Array.isArray(tab.undoStack)) tab.undoStack = []
  tab.undoStack.push(snapshotTabEdit(tab))
  applyTabEditSnapshot(tab, tab.redoStack.pop())
  toast('已重做编辑', 'info', 1500)
  return true
}

function onCellInputBlur(tab, ri, ci, ev) {
  const key = ri + ':' + ci
  const rel = ev && ev.relatedTarget
  if (rel && rel.closest && rel.closest('.dtp-pop')) return
  setTimeout(() => {
    if (!tab || tab.editing !== key) return
    const ae = document.activeElement
    if (ae && ae.closest && ae.closest('.dtp-pop')) return
    const pop = document.querySelector('.dtp-pop')
    if (pop && pop.matches(':hover')) return
    finishEdit(tab)
  }, 0)
}

function onCellEdit(tab, ri, ci, value) {
  if (!tab.editable) return
  if (!tab._editCaptured) {
    tab._editCaptured = true
    pushUndo(tab)
  }
  const k = ri + ':' + ci
  const orig = tab.data.rows[ri][ci]
  if ((orig === null || orig === undefined ? '' : String(orig)) === value) delete tab.edits[k]
  else tab.edits[k] = value
}

function startEdit(tab, ri, ci) {
  if (!tab.editable || tab.deleted[ri]) return
  tab.editing = ri + ':' + ci
  tab._editCaptured = false
  nextTick(() => {
    const el = document.querySelector('.cell-input.editing')
    if (el) { el.focus(); el.select() }
  })
}

function finishEdit(tab) {
  tab.editing = null
  tab._editCaptured = false
}

function cancelEdit(tab, ri, ci) {
  delete tab.edits[ri + ':' + ci]
  tab.editing = null
  tab._editCaptured = false
}

// ---------- table grid: row selection, cell & row operations ----------
let rowDrag = { tab: null, from: -1, active: false }
let cellDrag = { tab: null, active: false }

function rowRangeObj(a, b) {
  const s = Math.min(a, b)
  const e = Math.max(a, b)
  const o = {}
  for (let i = s; i <= e; i++) o[i] = true
  return o
}

function selectedIdx(tab) {
  const sel = (tab && tab.selectedRows) || {}
  return Object.keys(sel).filter((k) => sel[k]).map(Number).sort((a, b) => a - b)
}

function focusGrid() {
  nextTick(() => {
    const el = document.querySelector('.grid-scroll.tbl-grid')
    if (el) el.focus({ preventScroll: true })
  })
}

function rectObj(r1, c1, r2, c2) {
  return { r1: Math.min(r1, r2), c1: Math.min(c1, c2), r2: Math.max(r1, r2), c2: Math.max(c1, c2) }
}

// selected cells for batch editing: whole column(s) when a column header is selected, otherwise a rectangular cell range
function selectedCells(tab) {
  if (!tab || !tab.data) return []
  const rows = tab.data.rows.length
  const cols = tab.data.columns.length
  const out = []
  if (tab.colSel) {
    const c1 = Math.max(0, Math.min(tab.colSel.c1, tab.colSel.c2))
    const c2 = Math.min(cols - 1, Math.max(tab.colSel.c1, tab.colSel.c2))
    for (let r = 0; r < rows; r++) for (let c = c1; c <= c2; c++) out.push([r, c])
    return out
  }
  if (tab.cellSel) {
    const cs = tab.cellSel
    for (let r = Math.max(0, cs.r1); r <= Math.min(rows - 1, cs.r2); r++) {
      for (let c = Math.max(0, cs.c1); c <= Math.min(cols - 1, cs.c2); c++) out.push([r, c])
    }
  }
  return out
}

function pickedCellCount(tab) {
  return selectedCells(tab).length
}

function cellInSelection(tab, ri, ci) {
  if (!tab) return false
  if (tab.colSel) return ci >= Math.min(tab.colSel.c1, tab.colSel.c2) && ci <= Math.max(tab.colSel.c1, tab.colSel.c2)
  if (tab.cellSel) {
    const cs = tab.cellSel
    return ri >= cs.r1 && ri <= cs.r2 && ci >= cs.c1 && ci <= cs.c2
  }
  return false
}

function isCellPicked(tab, ri, ci) {
  return cellInSelection(tab, ri, ci)
}

function isColPicked(tab, ci) {
  if (!tab || !tab.colSel) return false
  return ci >= Math.min(tab.colSel.c1, tab.colSel.c2) && ci <= Math.max(tab.colSel.c1, tab.colSel.c2)
}

function onHeaderClick(tab, ci, ev) {
  if (!tab || !tab.data) return
  if (tab.editing) tab.editing = null
  if (ev && ev.shiftKey && tab.colAnchor != null) {
    tab.colSel = { c1: Math.min(tab.colAnchor, ci), c2: Math.max(tab.colAnchor, ci) }
  } else {
    tab.colSel = { c1: ci, c2: ci }
    tab.colAnchor = ci
  }
  tab.cellSel = null
  tab.selCell = { r: 0, c: ci }
  tab.selectedRows = {}
  tab.selAnchor = null
  focusGrid()
}

function onRowMouseDown(tab, ri, ev) {
  if (!tab || !tab.data || ev.button !== 0) return
  const t = ev.target
  if (t && t.closest && t.closest('input, textarea, select, button')) return
  const tr = ev.currentTarget
  const td = t && t.closest ? t.closest('td') : null
  const isRowHead = !!(td && td.classList && td.classList.contains('row-idx'))
  if (isRowHead) {
    // row-header click / drag: multi-row selection (used for row operations)
    if (ev.shiftKey && tab.selAnchor != null) {
      tab.selectedRows = rowRangeObj(tab.selAnchor, ri)
    } else if (ev.ctrlKey || ev.metaKey) {
      const sel = { ...tab.selectedRows }
      if (sel[ri]) delete sel[ri]
      else sel[ri] = true
      tab.selectedRows = sel
      tab.selAnchor = ri
      rowDrag = { tab, from: ri, active: true }
      tab.dragging = true
    } else {
      tab.selectedRows = { [ri]: true }
      tab.selAnchor = ri
      rowDrag = { tab, from: ri, active: true }
      tab.dragging = true
    }
    tab.colSel = null
    tab.cellSel = null
    tab.selCell = { r: ri, c: tab.selCell ? tab.selCell.c : 0 }
    focusGrid()
    return
  }
  // cell area: select a single cell or drag / shift-click a rectangular range
  const tdi = td ? Array.from(tr.children).indexOf(td) : -1
  const cols = tab.data.columns.length
  let ci = tdi >= 1 ? Math.min(cols - 1, tdi - 1) : (tab.selCell ? tab.selCell.c : 0)
  tab.colSel = null
  tab.selectedRows = { [ri]: true }
  tab.selAnchor = ri
  tab.selCell = { r: ri, c: ci }
  if (ev.shiftKey && tab.cellAnchor) {
    const rc = rectObj(tab.cellAnchor.r, tab.cellAnchor.c, ri, ci)
    tab.cellSel = (rc.r1 === rc.r2 && rc.c1 === rc.c2) ? null : rc
  } else {
    tab.cellAnchor = { r: ri, c: ci }
    tab.cellSel = null
    cellDrag = { tab, active: true }
    tab.dragging = true
  }
  focusGrid()
}

function onCellMouseEnter(tab, ri, ci) {
  if (!cellDrag.active || cellDrag.tab !== tab || !tab.cellAnchor) return
  const rc = rectObj(tab.cellAnchor.r, tab.cellAnchor.c, ri, ci)
  tab.cellSel = (rc.r1 === rc.r2 && rc.c1 === rc.c2) ? null : rc
  tab.selCell = { r: ri, c: ci }
}

function onRowMouseEnter(tab, ri) {
  if (!rowDrag.active || rowDrag.tab !== tab) return
  tab.selectedRows = rowRangeObj(rowDrag.from, ri)
  tab.selCell = { r: ri, c: tab.selCell ? tab.selCell.c : 0 }
}

function endRowDrag() {
  if (rowDrag.active) {
    if (rowDrag.tab) rowDrag.tab.dragging = false
    rowDrag = { tab: null, from: -1, active: false }
  }
  if (cellDrag.active) {
    if (cellDrag.tab) cellDrag.tab.dragging = false
    cellDrag = { tab: null, active: false }
  }
}

// ---------- batch edit selected cells ----------
function batchEditableCells(tab) {
  if (!tab || !tab.editable) return []
  return selectedCells(tab).filter(([r]) => !tab.deleted[r])
}

async function promptBatchValue(tab) {
  if (!tab || !tab.editable) {
    toast('当前对象不支持编辑', 'info')
    return
  }
  const cells = batchEditableCells(tab)
  if (!cells.length) {
    toast('请先选择要修改的单元格', 'info')
    return
  }
  const v = await askText(`统一修改 ${cells.length} 个单元格`, tab.selCell && tab.data && tab.data.rows[tab.selCell.r] && tab.data.rows[tab.selCell.r][tab.selCell.c] !== null && tab.data.rows[tab.selCell.r][tab.selCell.c] !== undefined ? String(tab.data.rows[tab.selCell.r][tab.selCell.c]) : '', '输入新的值（留空表示空字符串）')
  if (v === null || v === undefined) return
  applyBatchToCells(tab, 'value', String(v))
}

function applyBatchToCells(tab, mode, raw) {
  if (!tab || !tab.editable) {
    toast('当前对象不支持编辑', 'info')
    return
  }
  const cells = batchEditableCells(tab)
  if (!cells.length) {
    toast('请先选择要修改的单元格', 'info')
    return
  }
  for (const [r, c] of cells) {
    if (mode === 'null') setCellValue(tab, r, c, null)
    else if (mode === 'empty') setCellValue(tab, r, c, '')
    else if (mode === 'uuid') setCellValue(tab, r, c, uuid())
    else setCellValue(tab, r, c, raw)
  }
  const label = mode === 'null' ? '为 NULL' : mode === 'empty' ? '为空字符串' : mode === 'uuid' ? '为 UUID' : '为「' + String(raw).slice(0, 20) + '」'
  toast(`已将 ${cells.length} 个单元格设置${label}（未保存，点击底部「保存」提交）`, 'success')
}

function batchMenuItems(tab) {
  const n = pickedCellCount(tab)
  const editable = !!tab.editable
  const items = [
    { label: `已选 ${n} 个单元格` + (tab.colSel ? '（整列）' : ''), icon: '▦', disabled: true },
    { label: '统一修改为…', icon: '✎', disabled: !editable, action: () => promptBatchValue(tab) },
    { label: '设置为 NULL', icon: '⊘', disabled: !editable, action: () => applyBatchToCells(tab, 'null') },
    { label: '设置为空字符串', icon: '∅', disabled: !editable, action: () => applyBatchToCells(tab, 'empty') },
    { label: '生成 UUID', icon: '#', disabled: !editable, action: () => applyBatchToCells(tab, 'uuid') },
    { sep: true },
    { label: '复制所选单元格', icon: '⧉', action: () => copySelection(tab) }
  ]
  return items
}

function cellClipText(tab, r, c) {
  const v = effectiveRowValue(tab, r, c)
  return v === null || v === undefined ? '' : String(v)
}

function writeClipboard(text, msg) {
  const t = text == null ? '' : String(text)
  const fallback = () => {
    try {
      const ta = document.createElement('textarea')
      ta.value = t
      ta.style.position = 'fixed'
      ta.style.left = '-9999px'
      ta.style.top = '0'
      document.body.appendChild(ta)
      ta.focus()
      ta.select()
      const ok = document.execCommand('copy')
      document.body.removeChild(ta)
      if (ok) toast(msg, 'success')
      else toast('复制失败：无法访问剪贴板', 'error')
    } catch (e) {
      toast('复制失败：' + (e.message || e), 'error')
    }
  }
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(t).then(() => toast(msg, 'success')).catch(fallback)
  } else {
    fallback()
  }
}

function copySelection(tab) {
  if (!tab || !tab.data) return
  const rows = tab.data.rows.length
  const cols = tab.data.columns.length
  if (tab.colSel) {
    const c1 = Math.max(0, Math.min(tab.colSel.c1, tab.colSel.c2))
    const c2 = Math.min(cols - 1, Math.max(tab.colSel.c1, tab.colSel.c2))
    if (!rows) { toast('没有可复制的数据', 'info'); return }
    const lines = []
    for (let r = 0; r < rows; r++) {
      const line = []
      for (let c = c1; c <= c2; c++) line.push(cellClipText(tab, r, c))
      lines.push(line.join('\t'))
    }
    writeClipboard(lines.join('\n'), `已复制 ${c2 - c1 + 1} 列 · ${rows} 行（制表符分隔）`)
    return
  }
  if (tab.cellSel) {
    const cs = tab.cellSel
    const lines = []
    let total = 0
    for (let r = Math.max(0, cs.r1); r <= Math.min(rows - 1, cs.r2); r++) {
      const line = []
      for (let c = Math.max(0, cs.c1); c <= Math.min(cols - 1, cs.c2); c++) {
        line.push(cellClipText(tab, r, c))
        total++
      }
      lines.push(line.join('\t'))
    }
    if (!total) { toast('没有可复制的数据', 'info'); return }
    writeClipboard(lines.join('\n'), `已复制 ${total} 个单元格（制表符分隔）`)
    return
  }
  const idxs = selectedIdx(tab)
  if (idxs.length) {
    const text = idxs.map((ri) => Array.from({ length: cols }, (_, ci) => cellClipText(tab, ri, ci)).join('\t')).join('\n')
    writeClipboard(text, `已复制 ${idxs.length} 行（制表符分隔）`)
    return
  }
  if (tab.selCell && tab.data.rows[tab.selCell.r]) {
    writeClipboard(cellClipText(tab, tab.selCell.r, tab.selCell.c), '已复制单元格')
    return
  }
  toast('请先选择要复制的单元格或列', 'info')
}

function parseClipboardMatrix(txt) {
  const raw = String(txt || '').replace(/\r\n/g, '\n').replace(/\r/g, '\n')
  if (!raw) return []
  let lines = raw.split('\n')
  if (lines.length && lines[lines.length - 1] === '') lines = lines.slice(0, -1)
  return lines.map((l) => l.split('\t'))
}

async function pasteSelection(tab) {
  if (!tab || !tab.editable) {
    toast('当前对象不支持编辑', 'info')
    return
  }
  let txt = ''
  try {
    if (navigator.clipboard && navigator.clipboard.readText) txt = await navigator.clipboard.readText()
  } catch (e) {
    toast('无法读取剪贴板：请允许剪贴板访问后重试', 'error')
    return
  }
  const matrix = parseClipboardMatrix(txt)
  if (!matrix.length) {
    toast('剪贴板没有可粘贴的文本', 'info')
    return
  }
  const rows = tab.data.rows.length
  const cols = tab.data.columns.length
  // Excel / Navicat behavior: pasting a single value into a multi-cell selection fills the whole selection
  if (matrix.length === 1 && matrix[0].length === 1 && (tab.colSel || (tab.cellSel && pickedCellCount(tab) > 1))) {
    const cells = batchEditableCells(tab)
    if (!cells.length) {
      toast('没有可粘贴到的单元格（超出范围或已标记删除）', 'info')
      return
    }
    for (const [r, c] of cells) setCellValue(tab, r, c, matrix[0][0])
    toast(`已粘贴 ${cells.length} 个单元格（未保存，点击底部「保存」提交）`, 'success')
    return
  }
  let r0 = 0
  let c0 = 0
  if (tab.colSel) {
    r0 = 0
    c0 = Math.min(tab.colSel.c1, tab.colSel.c2)
  } else if (tab.cellSel) {
    r0 = tab.cellSel.r1
    c0 = tab.cellSel.c1
  } else if (tab.selCell) {
    r0 = tab.selCell.r
    c0 = tab.selCell.c
  }
  let n = 0
  for (let i = 0; i < matrix.length; i++) {
    const r = r0 + i
    if (r >= rows) break
    if (tab.deleted[r]) continue
    const line = matrix[i]
    for (let j = 0; j < line.length; j++) {
      const c = c0 + j
      if (c >= cols) break
      setCellValue(tab, r, c, line[j])
      n++
    }
  }
  if (n) toast(`已粘贴 ${n} 个单元格（未保存，点击底部「保存」提交）`, 'success')
  else toast('没有可粘贴到的单元格（超出范围或已标记删除）', 'info')
}

function headerCtx(ev, tab, ci) {
  if (!tab || !tab.data) return
  if (tab.editing) tab.editing = null
  const col = tab.data.columns[ci]
  if (!col) return
  if (!isColPicked(tab, ci)) {
    tab.colSel = { c1: ci, c2: ci }
    tab.colAnchor = ci
    tab.cellSel = null
    tab.selCell = { r: 0, c: ci }
    tab.selectedRows = {}
    tab.selAnchor = null
  }
  const hasAnySort = (tab.sorts && tab.sorts.length) || (tab.appliedSorts && tab.appliedSorts.length) || tab.orderBy
  const dir = appliedSortDir(tab, col.label)
  openCtx(ev, [
    { label: `列：${col.label}（${tab.data.rows.length} 行）`, icon: '▦', disabled: true },
    ...batchMenuItems(tab),
    { sep: true },
    { label: '升序排序', icon: '↑', cls: dir === 'ASC' ? 'load' : '', action: () => applyHeaderSort(tab, col.label, 'ASC') },
    { label: '降序排序', icon: '↓', cls: dir === 'DESC' ? 'load' : '', action: () => applyHeaderSort(tab, col.label, 'DESC') },
    { label: '移除所有排序', icon: '⊘', disabled: !hasAnySort, action: () => clearSorts(tab) },
    { sep: true },
    { label: '添加筛选', icon: '＋', action: () => addFilterForColumn(tab, col.label) }
  ])
}

function onCellDblClick(tab, ri, ci) {
  if (!tab || !tab.editable || tab.deleted[ri]) return
  tab.selectedRows = { [ri]: true }
  tab.selAnchor = ri
  tab.selCell = { r: ri, c: ci }
  startEdit(tab, ri, ci)
}

function commitEditAndMove(tab, ri, ci, dr, dc) {
  tab.editing = null
  const rows = (tab.data && tab.data.rows.length) || 0
  const cols = (tab.data && tab.data.columns.length) || 0
  if (!rows || !cols) return
  const nr = Math.min(rows - 1, Math.max(0, ri + dr))
  const nc = Math.min(cols - 1, Math.max(0, ci + dc))
  tab.selectedRows = { [nr]: true }
  tab.selAnchor = nr
  tab.selCell = { r: nr, c: nc }
}

function onCellInputKeydown(tab, ri, ci, ev) {
  if (ev.key === 'Enter') {
    ev.preventDefault()
    ev.stopPropagation()
    commitEditAndMove(tab, ri, ci, ev.shiftKey ? -1 : 1, 0)
    focusGrid()
  } else if (ev.key === 'Tab') {
    ev.preventDefault()
    ev.stopPropagation()
    commitEditAndMove(tab, ri, ci, 0, ev.shiftKey ? -1 : 1)
    focusGrid()
  } else if (ev.key === 'Escape') {
    ev.preventDefault()
    ev.stopPropagation()
    cancelEdit(tab, ri, ci)
    focusGrid()
  }
}

function onWinKeydown(e) {
  if (store.page !== 'dev' || store.devConn !== connId || store.devLeftTab === 'sql') return
  // workbench may be hidden behind the SQL audit detail pane; never intercept shortcuts then
  const connWrap = document.querySelector('.dev-conn-wrap')
  if (connWrap && connWrap.style.display === 'none') return
  const mod = e.ctrlKey || e.metaKey
  if (mod && !e.altKey && !e.shiftKey) {
    const lk = String(e.key || '').toLowerCase()
    if (lk === 't') {
      e.preventDefault()
      newQuery(currentDbForObjects())
      return
    }
    if (lk === 'w') {
      e.preventDefault()
      if (activeKey.value) closeTab(activeKey.value)
      return
    }
  }
  const t = activeTable.value
  if (!t) return
  const tag = e.target && e.target.tagName
  const inInput = tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT'
  if (mod && (e.key === 's' || e.key === 'S')) {
    e.preventDefault()
    if (!t.saving && hasChanges(t)) applyChanges(t)
    return
  }
  if (inInput) return
  if (!t.editable) return
  if (e.key === 'Insert') {
    e.preventDefault()
    addRow(t)
  } else if (e.key === 'Delete' && e.ctrlKey) {
    e.preventDefault()
    deleteRows(t)
  } else if (e.key === 'Escape' && !e.ctrlKey && !e.metaKey && !e.altKey) {
    if (document.querySelector('.ctx-menu')) return
    if (hasChanges(t) && !t.saving) {
      e.preventDefault()
      discardChanges(t)
    }
  }
}

function onGridKeydown(tab, ev) {
  if (!tab || !tab.data || !tab.data.rows.length || tab.editing) return
  if (ev.target && ev.target.closest && ev.target.closest('input, textarea, select')) return
  if ((ev.ctrlKey || ev.metaKey) && !ev.shiftKey && !ev.altKey) {
    const k = (ev.key || '').toLowerCase()
    if (k === 'c') {
      ev.preventDefault()
      copySelection(tab)
      return
    }
    if (k === 'v') {
      ev.preventDefault()
      pasteSelection(tab)
      return
    }
    if (k === 'z') {
      ev.preventDefault()
      undoGridEdit(tab)
      return
    }
    if (k === 'y') {
      ev.preventDefault()
      redoGridEdit(tab)
      return
    }
  }
  if ((ev.ctrlKey || ev.metaKey) && ev.shiftKey && !ev.altKey && String(ev.key || '').toLowerCase() === 'z') {
    ev.preventDefault()
    redoGridEdit(tab)
    return
  }
  const rows = tab.data.rows.length
  const cols = tab.data.columns.length
  const sc = tab.selCell || { r: 0, c: 0 }
  if (ev.key === 'ArrowDown' || ev.key === 'ArrowUp') {
    ev.preventDefault()
    const r = Math.min(rows - 1, Math.max(0, sc.r + (ev.key === 'ArrowDown' ? 1 : -1)))
    tab.selCell = { r, c: Math.min(cols - 1, sc.c) }
    if (ev.shiftKey && tab.selAnchor != null) {
      tab.selectedRows = rowRangeObj(tab.selAnchor, r)
    } else {
      tab.selectedRows = { [r]: true }
      tab.selAnchor = r
    }
  } else if (ev.key === 'ArrowLeft' || ev.key === 'ArrowRight') {
    ev.preventDefault()
    tab.selCell = { r: Math.min(rows - 1, sc.r), c: Math.min(cols - 1, Math.max(0, sc.c + (ev.key === 'ArrowRight' ? 1 : -1))) }
  } else if (ev.key === 'Enter' || ev.key === 'F2') {
    if (!tab.editable || tab.deleted[sc.r]) return
    ev.preventDefault()
    tab.selectedRows = { [sc.r]: true }
    tab.selAnchor = sc.r
    startEdit(tab, sc.r, sc.c)
  } else if (ev.key.length === 1 && !ev.ctrlKey && !ev.metaKey && !ev.altKey) {
    if (!tab.editable || tab.deleted[sc.r]) return
    ev.preventDefault()
    const ch = ev.key
    const r = sc.r
    const c = sc.c
    tab.selectedRows = { [r]: true }
    tab.selAnchor = r
    startEdit(tab, r, c)
    nextTick(() => {
      const el = document.querySelector('.cell-input.editing')
      if (!el) return
      el.value = ch
      onCellEdit(tab, r, c, ch)
      try { el.setSelectionRange(1, 1) } catch (e) { /* ignore */ }
    })
  }
}

function effectiveRowValue(tab, ri, ci) {
  const k = ri + ':' + ci
  if (tab.edits[k] !== undefined) return tab.edits[k]
  const row = tab.data && tab.data.rows[ri]
  const v = row ? row[ci] : null
  return v === undefined ? null : v
}

function setCellValue(tab, ri, ci, val) {
  if (!tab || !tab.editable || tab.deleted[ri]) return
  pushUndo(tab)
  const k = ri + ':' + ci
  const orig = tab.data.rows[ri][ci]
  const a = orig === null || orig === undefined ? null : String(orig)
  const b = val === null || val === undefined ? null : String(val)
  if (a === b) delete tab.edits[k]
  else tab.edits[k] = b
}

function deleteSelectedRows(tab) {
  if (!tab || !tab.editable) return
  const idxs = selectedIdx(tab)
  if (!idxs.length) return
  pushUndo(tab)
  idxs.forEach((i) => { tab.deleted[i] = true })
  toast(`已标记删除 ${idxs.length} 行，点击「保存更改」提交`, 'info')
}

function undeleteSelectedRows(tab) {
  const idxs = selectedIdx(tab)
  idxs.forEach((i) => { delete tab.deleted[i] })
}

function uuid() {
  if (window.crypto && window.crypto.randomUUID) return window.crypto.randomUUID()
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0
    const v = c === 'x' ? r : (r & 0x3) | 0x8
    return v.toString(16)
  })
}

function copyRaw(text, msg) {
  if (navigator.clipboard && navigator.clipboard.writeText) {
    navigator.clipboard.writeText(text || '').then(() => toast(msg, 'success')).catch(() => toast('复制失败：浏览器拒绝了剪贴板访问', 'error'))
  } else {
    toast('当前环境不支持剪贴板', 'error')
  }
}

function sqlLit(v, type) {
  if (v === null || v === undefined) return 'NULL'
  if (typeof v === 'number') return String(v)
  if (typeof v === 'boolean') return v ? '1' : '0'
  const s = String(v)
  const t = String(type || '').toUpperCase()
  if (/^(TINYINT|SMALLINT|MEDIUMINT|INT|INTEGER|BIGINT|DECIMAL|NUMERIC|FLOAT|DOUBLE|REAL|BIT|YEAR)$/.test(t) && /^-?\d+(\.\d+)?$/.test(s)) return s
  return "'" + s.replace(/\\/g, '\\\\').replace(/'/g, "''").replace(/\n/g, '\\n').replace(/\r/g, '\\r') + "'"
}

function sqlQ(s) {
  return '`' + String(s).replace(/`/g, '``') + '`'
}

function buildInsertSql(tab, idxs) {
  const cols = tab.data.columns.map((c) => c.label)
  const colList = cols.map(sqlQ).join(', ')
  return idxs.map((ri) => {
    const vals = tab.data.columns.map((c, ci) => sqlLit(effectiveRowValue(tab, ri, ci), c.type))
    return `INSERT INTO ${sqlQ(tab.db)}.${sqlQ(tab.table)} (${colList}) VALUES (${vals.join(', ')});`
  }).join('\n')
}

function buildUpdateSql(tab, idxs) {
  const cols = tab.data.columns.map((c) => c.label)
  const pk = tab.primaryKeys || []
  return idxs.map((ri) => {
    const sets = tab.data.columns.map((c, ci) => `${sqlQ(c.label)} = ${sqlLit(effectiveRowValue(tab, ri, ci), c.type)}`).join(', ')
    let where
    if (pk.length) {
      where = pk.map((p) => {
        const ci = cols.indexOf(p)
        return `${sqlQ(p)} = ${sqlLit(tab.data.rows[ri][ci], tab.data.columns[ci].type)}`
      }).join(' AND ')
    } else {
      where = tab.data.columns.map((c, ci) => `${sqlQ(c.label)} <=> ${sqlLit(tab.data.rows[ri][ci], c.type)}`).join(' AND ') + ' LIMIT 1'
    }
    return `UPDATE ${sqlQ(tab.db)}.${sqlQ(tab.table)} SET ${sets} WHERE ${where};`
  }).join('\n')
}

function copySelectedRows(tab) {
  const idxs = selectedIdx(tab)
  if (!idxs.length) {
    toast('请先选择行', 'info')
    return
  }
  const cols = tab.data.columns.length
  const text = idxs.map((ri) => Array.from({ length: cols }, (_, ci) => {
    const v = effectiveRowValue(tab, ri, ci)
    return v === null || v === undefined ? 'NULL' : String(v)
  }).join('\t')).join('\n')
  copyRaw(text, `已复制 ${idxs.length} 行（制表符分隔）`)
}

function pasteIntoCell(tab, ri, ci) {
  if (!tab || !tab.editable || tab.deleted[ri]) return
  if (navigator.clipboard && navigator.clipboard.readText) {
    navigator.clipboard.readText().then((txt) => {
      if (!txt) return
      const lines = txt.replace(/\r/g, '').split('\n')
      if (lines.length && lines[lines.length - 1] === '') lines.pop()
      const maxR = tab.data.rows.length
      const maxC = tab.data.columns.length
      let n = 0
      lines.forEach((line, dr) => {
        line.split('\t').forEach((cell, dc) => {
          const r = ri + dr
          const c = ci + dc
          if (r >= maxR || c >= maxC) return
          setCellValue(tab, r, c, cell)
          n++
        })
      })
      if (n) toast(`已粘贴到 ${n} 个单元格`, 'success')
    }).catch(() => toast('无法读取剪贴板，请使用「在单元格编辑器中编辑」粘贴内容', 'info'))
  } else {
    toast('当前环境不支持剪贴板', 'info')
  }
}

const cellEditor = ref(null)

function openCellEditor(tab, ri, ci) {
  if (!tab || !tab.data) return
  const v = effectiveRowValue(tab, ri, ci)
  const colMeta = tab.data.columns[ci] || {}
  cellEditor.value = {
    tab, ri, ci, col: colMeta.label, type: colMeta.type || '',
    isNull: v === null || v === undefined,
    value: v === null || v === undefined ? '' : String(v),
    editable: !!tab.editable && !tab.deleted[ri],
    fk: null, fkLoading: false, preview: '', previewMode: ''
  }
  const ed = cellEditor.value
  api.get(`/api/mysql/fk-values?connId=${encodeURIComponent(connId)}&database=${encodeURIComponent(tab.db)}&table=${encodeURIComponent(tab.table)}&column=${encodeURIComponent(colMeta.label)}`).then((res) => {
    if (cellEditor.value !== ed) return
    if (res && res.found) ed.fk = res
  }).catch(() => { /* ignore */ })
}
function cellEditorPreview(mode) {
  const ed = cellEditor.value
  if (!ed) return
  const raw = String(ed.value == null ? '' : ed.value)
  ed.previewMode = mode
  try {
    if (mode === 'json') ed.preview = JSON.stringify(JSON.parse(raw), null, 2)
    else if (mode === 'hex') {
      const bytes = new TextEncoder().encode(raw)
      ed.preview = Array.from(bytes).map((b) => b.toString(16).padStart(2, '0')).join(' ')
    } else if (mode === 'base64') {
      const bytes = new TextEncoder().encode(raw)
      let bin = ''
      for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000))
      ed.preview = btoa(bin)
    }
  } catch (e) { ed.preview = '转换失败：' + e.message }
}
function cellEditorIsImage() {
  const ed = cellEditor.value
  return !!(ed && /^(data:image\/|https?:\/\/)/i.test(String(ed.value || '').trim()))
}

function applyCellEditor() {
  const e = cellEditor.value
  if (!e) return
  if (e.editable) setCellValue(e.tab, e.ri, e.ci, e.isNull ? null : e.value)
  cellEditor.value = null
}

async function clearTableFilter(tab) {
  if (hasChanges(tab) && !(await askConfirm('有未保存的修改，移除筛选/排序后将丢弃，继续吗？'))) return
  tab.filter = ''
  tab.orderBy = ''
  tab.orderDir = 'asc'
  tab.filters = []
  tab.sorts = []
  tab.appliedFilters = []
  tab.appliedSorts = []
  tab.page = 1
  await loadTableData(tab)
}

function tableRowCtx(ev, tab, ri, ci) {
  if (!tab || !tab.data) return
  if (tab.editing) tab.editing = null
  const hasCell = ci !== null && ci !== undefined
  if (hasCell) {
    const inside = cellInSelection(tab, ri, ci)
    if (!inside) {
      tab.colSel = null
      tab.cellSel = null
      tab.cellAnchor = { r: ri, c: ci }
    }
    if (!tab.selectedRows[ri]) {
      tab.selectedRows = { [ri]: true }
      tab.selAnchor = ri
    }
    tab.selCell = { r: ri, c: ci }
  } else {
    tab.colSel = null
    tab.cellSel = null
    if (!tab.selectedRows[ri]) {
      tab.selectedRows = { [ri]: true }
      tab.selAnchor = ri
    }
    tab.selCell = { r: ri, c: tab.selCell ? tab.selCell.c : 0 }
  }
  const idxs = selectedIdx(tab)
  const n = idxs.length
  const deletedCount = idxs.filter((i) => tab.deleted[i]).length
  const editable = !!tab.editable
  const cellOk = editable && !tab.deleted[ri]
  const batchMode = hasCell && (!!tab.colSel || (tab.cellSel && pickedCellCount(tab) > 1))
  const items = []
  if (hasCell && batchMode) {
    items.push(...batchMenuItems(tab), { sep: true })
  } else if (hasCell) {
    items.push(
      { label: '统一修改为…', icon: '✎', disabled: !cellOk, action: () => promptBatchValue(tab) },
      { label: '设置为空白字符串', icon: '∅', disabled: !cellOk, action: () => setCellValue(tab, ri, ci, '') },
      { label: '设置为 NULL', icon: '⊘', disabled: !cellOk, action: () => setCellValue(tab, ri, ci, null) },
      { label: '生成 UUID', icon: '#', disabled: !cellOk, action: () => setCellValue(tab, ri, ci, uuid()) },
      { label: '在单元格编辑器中编辑', icon: '▤', action: () => openCellEditor(tab, ri, ci) },
      { sep: true }
    )
  }
  items.push({ label: '删除记录' + (n > 1 ? `（${n} 行）` : ''), icon: '✕', cls: 'danger', disabled: !editable || deletedCount === n, action: () => deleteSelectedRows(tab) })
  if (deletedCount > 0) {
    items.push({ label: '撤销删除' + (deletedCount > 1 ? `（${deletedCount} 行）` : ''), icon: '↶', action: () => undeleteSelectedRows(tab) })
  }
  items.push(
    { sep: true },
    batchMode
      ? { label: `复制所选单元格（${pickedCellCount(tab)} 个）`, icon: '⧉', action: () => copySelection(tab) }
      : { label: '复制' + (n > 1 ? `（${n} 行）` : ''), icon: '⧉', action: () => copySelectedRows(tab) }
  )
  if (hasCell) {
    items.push({ label: '复制字段名称', icon: '⚑', action: () => copyRaw(tab.data.columns[ci].label, '已复制字段名称：' + tab.data.columns[ci].label) })
  }
  items.push({
    label: '复制为',
    icon: '⎘',
    submenu: [
      { label: 'INSERT 语句', action: () => copyRaw(buildInsertSql(tab, idxs), `已复制 ${idxs.length} 条 INSERT 语句`) },
      { label: 'UPDATE 语句', action: () => copyRaw(buildUpdateSql(tab, idxs), `已复制 ${idxs.length} 条 UPDATE 语句`) },
      { label: '制表符分隔文本', action: () => copySelectedRows(tab) }
    ]
  })
  if (hasCell) {
    items.push({ label: '粘贴', icon: '⎘', disabled: !cellOk, action: () => pasteIntoCell(tab, ri, ci) })
  }
  items.push(
    { sep: true },
    { label: '添加行', icon: '＋', disabled: !editable, action: () => addRow(tab) },
    { label: '刷新', icon: '↻', action: () => reloadTable(tab) }
  )
  if ((tab.filters && tab.filters.length) || (tab.sorts && tab.sorts.length) || (tab.appliedFilters && tab.appliedFilters.length) || (tab.appliedSorts && tab.appliedSorts.length) || tab.filter || tab.orderBy) {
    items.push({ label: '移除所有筛选&排序', icon: '⊘', action: () => clearTableFilter(tab) })
  }
  openCtx(ev, items)
}

function newRowFilled(nr) {
  const vals = (nr && nr.values) || {}
  return Object.keys(vals).some((k) => vals[k] !== null && vals[k] !== undefined && String(vals[k]).trim() !== '')
}

function focusFirstEmptyNewCell() {
  nextTick(() => {
    const inputs = Array.from(document.querySelectorAll('.tbl-data tr.row-new input.cell-input'))
    const el = inputs.find((i) => !String(i.value || '').trim())
    if (el) {
      el.focus({ preventScroll: true })
      try { el.scrollIntoView({ block: 'nearest' }) } catch (e) { /* ignore */ }
    }
  })
}

function addRow(tab) {
  if (!tab.editable) return
  if ((tab.newRows || []).some((nr) => !newRowFilled(nr))) {
    toast('请先填写当前新增行，再新增下一行', 'info')
    focusFirstEmptyNewCell()
    return
  }
  pushUndo(tab)
  tab.newRows.push({ key: 'nr-' + Date.now() + '-' + Math.random().toString(36).slice(2, 6), values: reactive({}) })
  focusFirstEmptyNewCell()
}

function deleteRows(tab) {
  if (!tab || !tab.editable) return
  const idxs = selectedIdx(tab)
  if (idxs.length) {
    deleteSelectedRows(tab)
    return
  }
  if ((tab.newRows || []).length) {
    pushUndo(tab)
    tab.newRows.pop()
    toast('已移除新增行', 'info')
    return
  }
  toast('请先选择要删除的行', 'info')
}

function discardChanges(tab) {
  tab.edits = {}
  tab.deleted = {}
  tab.newRows = []
  toast('已撤销未保存的修改')
}

async function applyChanges(tab) {
  if (tab.saving) return
  if (!hasChanges(tab)) return
  tab.saving = true
  let okCount = 0
  try {
    const colLabels = tab.data.columns.map((c) => c.label)
    const pkIdx = tab.primaryKeys.map((pk) => colLabels.indexOf(pk))
    // tables without a primary key: locate the row by every column (null-safe) and affect at most 1 row
    const allColumns = !tab.primaryKeys.length
    const keysFor = (ri) => {
      const keys = {}
      if (allColumns) {
        colLabels.forEach((l, ci) => { keys[l] = tab.data.rows[ri][ci] })
      } else {
        tab.primaryKeys.forEach((pk, i) => { keys[pk] = tab.data.rows[ri][pkIdx[i]] })
      }
      return keys
    }
    // deletes
    for (const k of Object.keys(tab.deleted)) {
      if (!tab.deleted[k]) continue
      const ri = Number(k)
      await api.post('/api/mysql/row/delete', { connId, database: tab.db, table: tab.table, keys: keysFor(ri), allColumns })
      okCount++
    }
    // updates
    const byRow = {}
    for (const k of Object.keys(tab.edits)) {
      const [ri, ci] = k.split(':').map(Number)
      if (tab.deleted[ri]) continue
      ;(byRow[ri] = byRow[ri] || []).push({ ci, val: tab.edits[k] })
    }
    for (const riK of Object.keys(byRow)) {
      const ri = Number(riK)
      const values = {}
      for (const e of byRow[riK]) {
        const orig = tab.data.rows[ri][e.ci]
        const a = orig === null || orig === undefined ? null : String(orig)
        const b = e.val === null || e.val === undefined ? null : String(e.val)
        if (a === b) continue
        values[colLabels[e.ci]] = e.val
      }
      if (!Object.keys(values).length) continue
      await api.post('/api/mysql/row/update', { connId, database: tab.db, table: tab.table, keys: keysFor(ri), values, allColumns })
      okCount++
    }
    // inserts (empty cell = use default / omit)
    for (const nr of tab.newRows) {
      const values = {}
      for (const [k, v] of Object.entries(nr.values)) {
        if (v !== undefined && v !== null && v !== '') values[k] = v
      }
      await api.post('/api/mysql/row/insert', { connId, database: tab.db, table: tab.table, values })
      okCount++
    }
    tab.edits = {}
    tab.deleted = {}
    tab.newRows = []
    toast(`已保存 ${okCount} 项更改`, 'success')
    await loadTableData(tab)
  } catch (e) {
    toast('保存失败：' + e.message, 'error', 7000)
    await loadTableData(tab)
  } finally {
    tab.saving = false
  }
}

function downloadCsv(filename, columns, rows) {
  const escCsv = (v) => {
    if (v === null || v === undefined) return ''
    const s = String(v)
    return /[",\r\n]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s
  }
  const lines = [columns.map(escCsv).join(',')]
  for (const row of rows) lines.push(row.map(escCsv).join(','))
  const blob = new Blob(['\ufeff' + lines.join('\r\n')], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}

function queryExportData() {
  const q = activeQuery.value
  if (!q || !q.result || q.result.kind !== 'rows') return null
  if (!q.result.rows.length) {
    toast('查询结果为空，没有可导出的数据', 'info')
    return null
  }
  return { q, columns: (q.result.columns || []).map((c) => c.label), rows: q.result.rows }
}

function queryExportBase(q) {
  const name = q.title && !/^无标题/.test(q.title) ? q.title : 'query-result'
  return safeFileName(name, 'query-result') + '-' + fileStamp()
}

function exportQueryResult(format) {
  const d = queryExportData()
  if (!d) return
  const { q, columns, rows } = d
  const base = queryExportBase(q)
  const truncatedNote = q.result.truncated ? '；结果已截断，仅导出当前 ' + rows.length + ' 行' : ''
  if (format === 'csv') {
    downloadTextFile(base + '.csv', buildCsv(columns, rows), 'text/csv;charset=utf-8;')
    toast('已导出 CSV：' + base + '.csv（' + rows.length + ' 行）' + truncatedNote, 'success')
  } else if (format === 'xlsx') {
    downloadBlob(base + '.xlsx', buildXlsx(columns, rows))
    toast('已导出 Excel：' + base + '.xlsx（' + rows.length + ' 行）' + truncatedNote, 'success')
  } else if (format === 'json') {
    downloadTextFile(base + '.json', buildJson(columns, rows), 'application/json;charset=utf-8')
    toast('已导出 JSON：' + base + '.json（' + rows.length + ' 行）' + truncatedNote, 'success')
  } else if (format === 'sql') {
    const table = guessTableName(q.sql || '')
    downloadTextFile(base + '.sql', buildExportInsertSql(columns, rows, table), 'text/plain;charset=utf-8')
    toast('已导出 SQL：' + base + '.sql（INSERT INTO ' + table + '，' + rows.length + ' 行）' + truncatedNote, 'success')
  }
}

function copyQueryTsv() {
  const d = queryExportData()
  if (!d) return
  copyText(buildTsv(d.columns, d.rows), '查询结果（TSV）')
}

function openQueryExportMenu(ev) {
  const d = queryExportData()
  if (!d) return
  const el = ev && ev.currentTarget
  const rect = el && el.getBoundingClientRect ? el.getBoundingClientRect() : null
  openCtx(
    ev,
    [
      { label: '导出 CSV（.csv）', icon: '⤓', action: () => exportQueryResult('csv') },
      { label: '导出 Excel（.xlsx）', icon: '▦', action: () => exportQueryResult('xlsx') },
      { label: '导出 JSON（.json）', icon: '{ }', action: () => exportQueryResult('json') },
      { label: '导出 SQL 插入脚本（.sql）', icon: '⌗', action: () => exportQueryResult('sql') },
      { sep: true },
      { label: '复制结果为 TSV', icon: '⎘', action: () => copyQueryTsv() }
    ],
    rect ? { anchorRect: rect, above: true } : {}
  )
}

function exportTableCsv(tab) {
  if (!tab || !tab.data || !tab.data.rows.length) return
  downloadCsv(tab.table + '.csv', tab.data.columns.map((c) => c.label), tab.data.rows)
  toast('已导出 CSV', 'success')
}

function maskDisplay(v) {
  const q = activeQuery.value
  if (!q || !q.maskResult) return v
  const s = String(v == null ? '' : v)
  if (/^1[3-9]\d{9}$/.test(s)) return s.slice(0, 3) + '****' + s.slice(-4)
  if (/^[^@\s]+@[^@\s]+\.[^@\s]+$/.test(s)) {
    const i = s.indexOf('@')
    return s.slice(0, Math.min(2, i)) + '***' + s.slice(i)
  }
  if (/^\d{17}[\dXx]$/.test(s)) return s.slice(0, 4) + '**********' + s.slice(-4)
  return v
}

// ---------- query execution ----------
function isWriteSql(sql) {
  return /\b(insert|update|delete|drop|alter|truncate|create|replace|grant|revoke|rename)\b/i.test(sql)
}

async function runQuery(overrideSql = null) {
  const q = activeQuery.value
  if (!q) return
  const text = (overrideSql != null ? overrideSql : q.sql || '').trim()
  if (!text) {
    toast('请输入 SQL', 'error')
    return
  }
  if (readOnly.value && isWriteSql(text)) {
    if (!(await askConfirm('当前为只读模式，检测到写操作语句，确定继续执行吗？', '只读模式'))) return
  }
  q.loading = true
  q.execStart = Date.now()
  q.error = ''
  const t0 = Date.now()
  try {
    const res = await api.post('/api/mysql/query', { connId: q.connId || connId, database: q.db || '', sql: text })
    q.result = res
    q.explainJson = null
    q.explainRows = null
    q.message = (overrideSql != null ? '已执行选中的 SQL' : '执行成功') + (res.statementCount > 1 ? '（共执行 ' + res.statementCount + ' 条语句）' : '') + '，耗时 ' + res.elapsedMs + ' ms'
    q.resultTab = 'result'
    q.selCell = { r: 0, c: 0 }
    pushHistory({
      id: 'h' + Date.now(), sql: text, db: q.db || '', ok: true, elapsedMs: res.elapsedMs, at: Date.now(),
      rows: res.kind === 'rows' ? res.rows.length : '影响 ' + res.updateCount + ' 行'
    })
  } catch (e) {
    q.result = null
    q.error = e.message
    q.message = e.message
    q.resultTab = 'message'
    pushHistory({ id: 'h' + Date.now(), sql: text, db: q.db || '', ok: false, elapsedMs: Date.now() - t0, at: Date.now(), rows: '失败' })
  } finally {
    q.loading = false
    q.execStart = null
  }
}

// Remove leading line comments (`-- ...`, `# ...`) and block comments (`/* ... */`).
function stripLeadingSqlComments(sql) {
  let t = String(sql || '').trim()
  for (;;) {
    if (t.startsWith('--') || t.startsWith('#')) {
      const nl = t.indexOf('\n')
      if (nl < 0) return ''
      t = t.slice(nl + 1).trim()
    } else if (t.startsWith('/*')) {
      const end = t.indexOf('*/')
      if (end < 0) return ''
      t = t.slice(end + 2).trim()
    } else {
      return t
    }
  }
}

// Split a SQL script into top-level statements on `;` (ignores quotes and comments).
function splitTopLevelStatements(sql) {
  const out = []
  let cur = ''
  let quote = null
  let i = 0
  while (i < sql.length) {
    const ch = sql[i]
    const nx = sql[i + 1]
    if (quote) {
      cur += ch
      if (ch === '\\' && quote !== '`') {
        if (i + 1 < sql.length) cur += sql[i + 1]
        i += 2
        continue
      }
      if (ch === quote) {
        if (quote !== '`' && nx === quote) {
          cur += nx
          i += 2
          continue
        }
        quote = null
      }
      i++
      continue
    }
    if (ch === "'" || ch === '"' || ch === '`') {
      quote = ch
      cur += ch
      i++
      continue
    }
    if (ch === '-' && nx === '-' && (i + 2 >= sql.length || /\s/.test(sql[i + 2]))) {
      let j = sql.indexOf('\n', i)
      if (j < 0) j = sql.length
      cur += sql.slice(i, j)
      i = j
      continue
    }
    if (ch === '#') {
      let j = sql.indexOf('\n', i)
      if (j < 0) j = sql.length
      cur += sql.slice(i, j)
      i = j
      continue
    }
    if (ch === '/' && nx === '*') {
      const j = sql.indexOf('*/', i + 2)
      const end = j < 0 ? sql.length : j + 2
      cur += sql.slice(i, end)
      i = end
      continue
    }
    if (ch === ';') {
      if (cur.trim()) out.push(cur.trim())
      cur = ''
      i++
      continue
    }
    cur += ch
    i++
  }
  if (cur.trim()) out.push(cur.trim())
  return out
}

async function explainQuery(overrideSql = null) {
  const q = activeQuery.value
  if (!q || q.explaining) return
  const ta = sqlInputRef.value
  let raw = overrideSql != null ? overrideSql : ''
  if (!raw && ta && ta.selectionEnd > ta.selectionStart) raw = ta.value.slice(ta.selectionStart, ta.selectionEnd)
  if (!raw || !raw.trim()) raw = q.sql || ''
  const stmts = splitTopLevelStatements(raw).filter((s) => stripLeadingSqlComments(s).length > 0)
  if (!stmts.length) {
    toast('请先输入或选中要解释的 SQL', 'error')
    return
  }
  if (stmts.length > 1) {
    toast('一次只能解释一条 SQL，请只选中一条语句', 'info')
    return
  }
  let text = stripLeadingSqlComments(stmts[0])
  if (/^explain\b/i.test(text)) text = text.replace(/^explain\b/i, '').trim()
  if (!text) {
    toast('请先输入要解释的 SQL', 'error')
    return
  }
  q.explaining = true
  q.execStart = Date.now()
  q.error = ''
  try {
    // 优先 EXPLAIN FORMAT=JSON，前端渲染为可读树
    let jsonObj = null
    let res = null
    try {
      const jsonRes = await api.post('/api/mysql/query', { connId: q.connId || connId, database: q.db || '', sql: 'EXPLAIN FORMAT=JSON ' + text })
      if (jsonRes.kind === 'rows' && jsonRes.rows && jsonRes.rows.length && (jsonRes.rows[0] || []).length) {
        const raw = jsonRes.rows[0][0]
        jsonObj = typeof raw === 'string' ? JSON.parse(raw) : raw
        res = jsonRes
      }
    } catch (e) {
      jsonObj = null
    }
    if (!jsonObj) {
      const plain = await api.post('/api/mysql/query', { connId: q.connId || connId, database: q.db || '', sql: 'EXPLAIN ' + text })
      if (plain.kind === 'rows') {
        res = plain
      } else {
        q.result = null
        q.message = 'EXPLAIN 执行成功，影响 ' + plain.updateCount + ' 行，耗时 ' + plain.elapsedMs + ' ms'
        q.resultTab = 'message'
        q.explainJson = null
        q.explainRows = null
        return
      }
    }
    q.result = res
    q.selCell = { r: 0, c: 0 }
    q.explainJson = jsonObj
    q.explainRows = jsonObj ? null : { columns: res.columns || [], rows: res.rows || [] }
    q.message = '执行计划 · 耗时 ' + res.elapsedMs + ' ms'
    q.resultTab = 'explain'
    toast('已生成执行计划' + (overrideSql != null ? '（选中的 SQL）' : ''), 'success')
  } catch (e) {
    q.result = null
    q.explainJson = null
    q.explainRows = null
    q.error = e.message
    q.message = e.message
    q.resultTab = 'message'
    toast('解释失败：' + e.message, 'error', 5000)
  } finally {
    q.explaining = false
    q.execStart = null
  }
}

function explainTreeText(obj) {
  const lines = []
  const walk = (v, depth, label) => {
    const pad = '  '.repeat(depth)
    if (v === null || v === undefined) {
      lines.push(pad + (label ? label + ': NULL' : 'NULL'))
      return
    }
    if (typeof v !== 'object') {
      lines.push(pad + (label ? label + ': ' : '') + String(v))
      return
    }
    if (Array.isArray(v)) {
      v.forEach((item, i) => {
        const lb = label ? label + '[' + i + ']' : '[' + i + ']'
        if (item && typeof item === 'object') {
          lines.push(pad + lb)
          walk(item, depth + 1, '')
        } else {
          lines.push(pad + lb + ': ' + String(item))
        }
      })
      return
    }
    if (label) lines.push(pad + label + (v.select_id != null ? '  #select_id=' + v.select_id : ''))
    const childPad = '  '.repeat(depth + (label ? 1 : 0))
    for (const [k, val] of Object.entries(v)) {
      if (val && typeof val === 'object') {
        lines.push(childPad + k)
        walk(val, depth + (label ? 2 : 1), '')
      } else {
        lines.push(childPad + k + ': ' + (val === null ? 'NULL' : String(val)))
      }
    }
  }
  walk(obj, 0, '')
  return lines.join('\n')
}

function formatSqlText(sql) {
  return sql.replace(/\s+(FROM|WHERE|GROUP BY|ORDER BY|LIMIT|LEFT JOIN|INNER JOIN|JOIN)\s+/gi, (m, k) => '\n' + k.toUpperCase() + ' ').trim()
}

function formatQuery() {
  const q = activeQuery.value
  const ta = sqlInputRef.value
  if (!q || !q.sql || !q.sql.trim()) {
    toast('请输入 SQL', 'error')
    return
  }
  if (ta && ta.selectionEnd > ta.selectionStart) {
    const start = ta.selectionStart
    const end = ta.selectionEnd
    const sel = formatSqlText(ta.value.slice(start, end))
    const nv = ta.value.slice(0, start) + sel + ta.value.slice(end)
    ta.value = nv
    q.sql = nv
    nextTick(() => {
      if (sqlInputRef.value) {
        sqlInputRef.value.focus()
        sqlInputRef.value.setSelectionRange(start, start + sel.length)
      }
    })
  } else {
    q.sql = formatSqlText(q.sql)
  }
}

function simplifyQuery() {
  const q = activeQuery.value
  const ta = sqlInputRef.value
  if (!q || !ta) return
  if (!q.sql || !q.sql.trim()) {
    toast('请输入 SQL', 'error')
    return
  }
  const start = ta.selectionStart
  const end = ta.selectionEnd
  if (end > start) {
    const sel = ta.value.slice(start, end).replace(/\s+/g, ' ').trim()
    const nv = ta.value.slice(0, start) + sel + ta.value.slice(end)
    ta.value = nv
    q.sql = nv
    nextTick(() => {
      if (sqlInputRef.value) {
        sqlInputRef.value.focus()
        sqlInputRef.value.setSelectionRange(start, start + sel.length)
      }
    })
  } else {
    q.sql = q.sql.replace(/\s+/g, ' ').trim()
    toast('已简化 SQL')
  }
}

function editorCmd(cmd) {
  const ta = sqlInputRef.value
  const q = activeQuery.value
  if (!ta || !q) return
  const start = ta.selectionStart
  const end = ta.selectionEnd
  const sel = ta.value.slice(start, end)
  if (cmd === 'copy') {
    if (!sel) {
      toast('请先选择要复制的内容', 'info')
      return
    }
    copyText(sel, '所选内容')
  } else if (cmd === 'copyQuote') {
    if (!sel) {
      toast('请先选择要复制的内容', 'info')
      return
    }
    copyText("'" + sel.replace(/'/g, "''") + "'", '带引号内容')
  } else if (cmd === 'cut') {
    if (!sel) {
      toast('请先选择要剪切的内容', 'info')
      return
    }
    const nv = ta.value.slice(0, start) + ta.value.slice(end)
    ta.value = nv
    q.sql = nv
    closeAc()
    copyText(sel, '已剪切并复制内容')
    nextTick(() => {
      if (sqlInputRef.value) {
        sqlInputRef.value.focus()
        sqlInputRef.value.setSelectionRange(start, start)
      }
    })
  } else if (cmd === 'paste') {
    if (navigator.clipboard && navigator.clipboard.readText) {
      navigator.clipboard.readText().then((txt) => {
        if (!txt) {
          toast('剪贴板为空')
          return
        }
        const t = sqlInputRef.value
        const aq = activeQuery.value
        if (!t || !aq) return
        const s = t.selectionStart
        const e = t.selectionEnd
        const nv = t.value.slice(0, s) + txt + t.value.slice(e)
        t.value = nv
        aq.sql = nv
        nextTick(() => {
          if (sqlInputRef.value) {
            sqlInputRef.value.focus()
            const p = s + txt.length
            sqlInputRef.value.setSelectionRange(p, p)
          }
        })
        toast('已粘贴', 'success')
      }).catch(() => toast('无法读取剪贴板，请在编辑器内按 Ctrl+V', 'info'))
    } else {
      toast('请在编辑器内按 Ctrl+V 粘贴', 'info')
    }
  } else if (cmd === 'selectAll') {
    ta.focus()
    ta.select()
  }
}

function sqlContextMenu(ev) {
  const ta = sqlInputRef.value
  const q = activeQuery.value
  if (!ta || !q) return
  closeAc()
  const sel = ta.value.slice(ta.selectionStart, ta.selectionEnd).trim()
  const hasSel = sel.length > 0
  openCtx(ev, [
    { label: '运行已选择的', icon: '▶', cls: 'load', action: () => {
      if (!hasSel) {
        toast('请先选中要执行的 SQL', 'info')
        return
      }
      runQuery(sel)
    } },
    { label: hasSel ? '解释选中的 SQL' : '解释 SQL', icon: '?', action: () => explainQuery(hasSel ? sel : null) },
    { label: '保存到 SQL 库…', icon: '★', action: () => saveSqlToLibrary() },
    { label: '打开 SQL 助手（片段 / 查询构建 / AI）', icon: '✨', action: () => { smartModal = { tab: 'ai' } } },
    { sep: true },
    { label: '剪切', icon: '✁', action: () => editorCmd('cut') },
    { label: '复制', icon: '⧉', action: () => editorCmd('copy') },
    { label: '含引号复制', icon: '❝', action: () => editorCmd('copyQuote') },
    { label: '粘贴', icon: '⎘', action: () => editorCmd('paste') },
    { label: '全选', icon: '▭', action: () => editorCmd('selectAll') },
    { sep: true },
    { label: '美化 SQL', icon: '✦', action: () => formatQuery() },
    { label: '简化 SQL', icon: '≋', action: () => simplifyQuery() },
    { sep: true },
    { label: '选择当前查询', icon: '▣', action: () => editorCmd('selectAll') }
  ])
}

const summaryText = computed(() => {
  const q = activeQuery.value
  if (!q) return ''
  const has = !!q.result
  return [
    '查询摘要',
    '',
    'SQL        : ' + (q.sql || '(空)'),
    '数据库     : ' + (q.db || '(未指定)'),
    '状态       : ' + (q.error ? '失败' : has ? '执行成功' : '未执行'),
    '返回记录   : ' + (has ? (q.result.kind === 'rows' ? q.result.rows.length + ' 条' : '影响 ' + q.result.updateCount + ' 行') : '-'),
    '执行耗时   : ' + (has ? q.result.elapsedMs + ' ms' : '-')
  ].join('\n')
})

const selColLabel = computed(() => {
  const q = activeQuery.value
  if (!q || !q.result || q.result.kind !== 'rows') return '-'
  const c = q.result.columns[q.selCell?.c ?? 0]
  return c ? c.label : '-'
})

const selCellVal = computed(() => {
  const q = activeQuery.value
  if (!q || !q.result || q.result.kind !== 'rows') return null
  const row = q.result.rows[q.selCell?.r ?? 0] || []
  return row[q.selCell?.c ?? 0]
})

function selectCell(r, c) {
  const q = activeQuery.value
  if (q) q.selCell = { r, c }
}

watch(() => [activeQuery.value?.connId, activeQuery.value?.db], ([cid, db]) => {
  closeAc()
  if (db) {
    const c = cid || connId
    ensureColumns(db, c)
    ensureAcObjects(c, db)
  }
}, { immediate: true })
watch(activeKey, () => closeAc())

const tabDragKey = ref('')
function onTabDragStart(ev, tab) {
  tabDragKey.value = tab.key
  try {
    ev.dataTransfer.effectAllowed = 'move'
    ev.dataTransfer.setData('text/plain', tab.key)
  } catch (e) { /* ignore */ }
}
function onTabDragOver(ev) {
  ev.preventDefault()
  try { ev.dataTransfer.dropEffect = 'move' } catch (e) { /* ignore */ }
}
function onTabDrop(ev, target) {
  const key = tabDragKey.value
  tabDragKey.value = ''
  if (!key || key === target.key) return
  const from = tabs.value.findIndex((x) => x.key === key)
  const to = tabs.value.findIndex((x) => x.key === target.key)
  if (from < 0 || to < 0) return
  const moved = tabs.value.splice(from, 1)[0]
  tabs.value.splice(to, 0, moved)
  scheduleSaveWbTabs()
}
function renameTab(tab) {
  askText('重命名页签', tab.title || '', '页签名称').then((name) => {
    if (name == null) return
    const t = String(name).trim()
    if (!t) return
    tab.title = t
    scheduleSaveWbTabs()
  }).catch(() => {})
}

const WB_TABS_KEY = 'ops_mysql_tabs_' + connId
const RECENT_TABLE_KEY = 'ops_mysql_recent_tables_' + connId
let tabsSaveTimer = null
function saveWbTabs() {
  try {
    const data = []
    for (const t of tabs.value) {
      if (t.kind === 'query') {
        data.push({ kind: 'query', key: t.key, title: t.title, db: t.db || '', sql: t.sql || '', saved: !!t.saved, savedId: t.savedId || null, libId: t.libId || null })
      } else if (t.kind === 'dbobj') {
        data.push({ kind: 'dbobj', key: t.key, title: t.title, db: t.db || '', subTab: t.subTab || 'tables' })
      } else if (t.kind === 'table') {
        data.push({
          kind: 'table', key: t.key, title: t.title, db: t.db, table: t.table, subTab: t.subTab || 'data',
          page: t.page || 1, size: t.size || 100, orderBy: t.orderBy || '', orderDir: t.orderDir || 'asc',
          filter: t.filter || '', appliedFilters: t.appliedFilters || [], appliedSorts: t.appliedSorts || []
        })
      }
    }
    localStorage.setItem(WB_TABS_KEY, JSON.stringify({ tabs: data, activeKey: activeKey.value || '', querySeq: querySeq.value || 1 }))
  } catch (e) { /* ignore */ }
}
function scheduleSaveWbTabs() {
  if (tabsSaveTimer) clearTimeout(tabsSaveTimer)
  tabsSaveTimer = setTimeout(saveWbTabs, 280)
}
function readWbTabsState() {
  try {
    const raw = JSON.parse(localStorage.getItem(WB_TABS_KEY) || 'null')
    return raw && typeof raw === 'object' && Array.isArray(raw.tabs) ? raw : null
  } catch (e) { return null }
}
function restoreWbTabsState(st) {
  if (!st || !Array.isArray(st.tabs) || tabs.value.length) return
  for (const t of st.tabs) {
    if (!t) continue
    if (t.kind === 'query') {
      const tab = newQuery(t.db || '', t.sql || '', t.title || null)
      tab.title = t.title || tab.title
      tab.saved = !!t.saved
      tab.savedId = t.savedId || null
      tab.libId = t.libId || null
      tab.resultTab = 'result'
    } else if (t.kind === 'dbobj' && t.db) {
      openDbObjects(t.db, t.subTab || 'tables')
    } else if (t.kind === 'table' && t.db && t.table) {
      const key = 't:' + t.db + '.' + t.table
      if (tabs.value.some((x) => x.key === key)) continue
      tabs.value.push({
        key, kind: 'table', title: t.title || ('表 · ' + t.table), db: t.db, table: t.table, subTab: t.subTab || 'data',
        data: null, meta: null, loading: false, error: '', errorDetail: '', metaError: '', metaErrorDetail: '', showErrDetail: false,
        page: t.page || 1, size: t.size || 100, total: 0, totalApprox: true, totalExact: false, hasMore: false, loadSeq: 0, orderBy: t.orderBy || '', orderDir: t.orderDir || 'asc', filter: t.filter || '',
        showFilter: false, filters: [], sorts: [], appliedFilters: Array.isArray(t.appliedFilters) ? t.appliedFilters : [],
        appliedSorts: Array.isArray(t.appliedSorts) ? t.appliedSorts : [], primaryKeys: [], editable: false, editableReason: '',
        edits: {}, deleted: {}, newRows: [], saving: false, editing: null, selectedRows: {}, selAnchor: null, selCell: null,
        cellSel: null, cellAnchor: null, colSel: null, colAnchor: null, dragging: false, undoStack: [], redoStack: [], _editCaptured: false
      })
      const tab = tabs.value[tabs.value.length - 1]
      loadTableMeta(tab)
      loadTableData(tab)
    }
  }
  if (st.querySeq) querySeq.value = Math.max(querySeq.value, Number(st.querySeq) || 1)
  if (st.activeKey && tabs.value.some((x) => x.key === st.activeKey)) activeKey.value = st.activeKey
}
const recentTables = ref([])
function readRecentTables() {
  try {
    const arr = JSON.parse(localStorage.getItem(RECENT_TABLE_KEY) || '[]')
    return Array.isArray(arr) ? arr.filter((x) => x && x.db && x.table).slice(0, 8) : []
  } catch (e) { return [] }
}
function rememberRecentTable(db, table) {
  if (!db || !table) return
  const arr = [{ db, table }, ...recentTables.value.filter((x) => !(x.db === db && x.table === table))].slice(0, 8)
  recentTables.value = arr
  try { localStorage.setItem(RECENT_TABLE_KEY, JSON.stringify(arr)) } catch (e) { /* ignore */ }
}

const treeQuery = ref('')
const treeSearchActive = computed(() => !!treeQuery.value.trim())
const treeSearchResults = computed(() => {
  const q = treeQuery.value.trim().toLowerCase()
  if (!q) return []
  const out = []
  for (const db of dbs.value) {
    const obj = objects[db]
    const dbHit = db.toLowerCase().includes(q)
    const tables = (obj?.tables || []).filter((t) => t.name.toLowerCase().includes(q) || String(t.comment || '').toLowerCase().includes(q))
    const views = (obj?.views || []).filter((v) => v.name.toLowerCase().includes(q) || String(v.comment || '').toLowerCase().includes(q))
    if (tables.length || views.length || dbHit) out.push({ db, dbHit, tables: tables.slice(0, 60), views: views.slice(0, 40), loading: !!dbLoading[db] })
  }
  return out.slice(0, 20)
})
let treeSearchTimer = null
watch(treeQuery, (q) => {
  if (treeSearchTimer) clearTimeout(treeSearchTimer)
  if (!q || !q.trim()) return
  treeSearchTimer = setTimeout(() => {
    for (const db of dbs.value) ensureObjects(db)
  }, 160)
})
function openFirstTreeSearch() {
  const q = treeQuery.value.trim().toLowerCase()
  if (!q) return
  for (const g of treeSearchResults.value) {
    if (g.tables.length) { openTable(g.db, g.tables[0].name); return }
    if (g.views.length) { openTable(g.db, g.views[0].name); return }
  }
}
const historyQ = ref('')
const historyFiltered = computed(() => {
  const q = historyQ.value.trim().toLowerCase()
  if (!q) return history.value
  return history.value.filter((h) => String((h.sql || '') + ' ' + (h.db || '')).toLowerCase().includes(q))
})
watch(
  () => [
    tabs.value.map((t) => [t.key, t.kind, t.title, t.db || '', t.table || '', t.subTab || '', t.sql || '', t.page || 0, t.size || 0, t.filter || '', t.orderBy || '', t.orderDir || ''].join('|')).join('||'),
    activeKey.value
  ],
  scheduleSaveWbTabs
)

const WB_TREE_KEY = 'ops_mysql_tree_' + connId
function readWbTreeState() {
  try {
    const raw = JSON.parse(localStorage.getItem(WB_TREE_KEY) || 'null')
    return raw && typeof raw === 'object' ? raw : null
  } catch (e) { return null }
}
function saveWbTreeState() {
  try {
    localStorage.setItem(WB_TREE_KEY, JSON.stringify({
      expandedDbs: Array.from(expandedDbs),
      expandedCats: Array.from(expandedCats),
      expandedTables: Array.from(expandedTables),
      expandedSubs: Array.from(expandedSubs),
      selectedDb: selectedDb.value || '',
      treeSel: treeSel.value || ''
    }))
  } catch (e) { /* ignore */ }
}
watch(
  () => [
    Array.from(expandedDbs),
    Array.from(expandedCats),
    Array.from(expandedTables),
    Array.from(expandedSubs),
    selectedDb.value,
    treeSel.value
  ],
  saveWbTreeState,
  { deep: true }
)

onMounted(async () => {
  try { savedQueries.value = JSON.parse(localStorage.getItem('ops_saved_queries_' + connId) || '[]') } catch (e) { savedQueries.value = [] }
  recentTables.value = readRecentTables()
  loadHistory()
  window.addEventListener('mouseup', endRowDrag)
  window.addEventListener('keydown', onWinKeydown)
  tickTimer = setInterval(() => { nowTick.value = Date.now() }, 500)
  // restore previously expanded database/table tree (survives reload/restart; tab switches are kept alive)
  const treeState = readWbTreeState()
  if (treeState) {
    for (const db of (treeState.expandedDbs || [])) if (typeof db === 'string' && db) expandedDbs.add(db)
    for (const k of (treeState.expandedCats || [])) if (typeof k === 'string' && k) expandedCats.add(k)
    for (const k of (treeState.expandedTables || [])) if (typeof k === 'string' && k) expandedTables.add(k)
    for (const k of (treeState.expandedSubs || [])) if (typeof k === 'string' && k) expandedSubs.add(k)
    if (treeState.selectedDb) selectedDb.value = treeState.selectedDb
    if (treeState.treeSel) treeSel.value = treeState.treeSel
  }
  // do not open any database on connect: the workspace stays blank until the user opens one
  await loadDbs()
  const tabsState = readWbTabsState()
  if (tabsState) restoreWbTabsState(tabsState)
  if (treeState) {
    if (selectedDb.value && dbs.value.length && !dbs.value.includes(selectedDb.value)) selectedDb.value = ''
    for (const db of Array.from(expandedDbs)) ensureObjects(db)
    for (const key of Array.from(expandedTables)) {
      const i = key.indexOf('.')
      if (i > 0) ensureTableMeta(key.slice(0, i), key.slice(i + 1))
    }
  }
})

onBeforeUnmount(() => {
  saveWbTreeState()
  if (tabsSaveTimer) {
    clearTimeout(tabsSaveTimer)
    tabsSaveTimer = null
  }
  saveWbTabs()
  window.removeEventListener('mouseup', endRowDrag)
  window.removeEventListener('keydown', onWinKeydown)
  if (queryEditorDrag) onQuerySplitterUp()
  if (tickTimer) clearInterval(tickTimer)
})
</script>

<template>
  <div class="wb-top">
    <div class="wb-title">
      <span class="dot ok"></span> MySQL
      <span class="mono">{{ conn.username ? conn.username + '@' : '' }}{{ conn.host }}:{{ conn.port }}</span>
      <span class="badge badge-emerald">已连接</span>
    </div>
    <div class="wb-modules">
      <button class="wb-mod" :class="{ active: activeDbObj && activeDbObj.subTab === 'tables' }" title="快速切换到当前库的表对象列表" @click="quickSwitchDbObj('tables')"><span class="wb-mod-ico">▦</span>表</button>
      <button class="wb-mod" :class="{ active: activeDbObj && activeDbObj.subTab === 'views' }" title="快速切换到当前库的视图列表" @click="quickSwitchDbObj('views')"><span class="wb-mod-ico">◫</span>视图</button>
      <button class="wb-mod" :class="{ active: activeDbObj && activeDbObj.subTab === 'queries' }" title="快速切换到当前库的查询（SQL）列表" @click="quickSwitchDbObj('queries')"><span class="wb-mod-ico">⌕</span>查询</button>
    </div>
    <div class="wb-top-right">
      <button class="toggle icon-only" :class="{ on: readOnly }" :title="readOnly ? '只读模式已开启（点击关闭）' : '只读模式已关闭（点击开启）'" @click="readOnly = !readOnly; toast(readOnly ? '只读模式已开启' : '只读模式已关闭')"><Icon :name="readOnly ? 'lock' : 'unlock'" /></button>
      <button class="btn btn-sm icon-only" title="刷新数据库对象" @click="refreshSchema"><Icon name="refresh" /></button>
      <button class="btn btn-sm" title="数据导出 / 导入 / 数据字典 / 服务器会话 / 对象 / SQL 恢复 / 对比同步 / 用户 / 测试数据 / ER 图" @click="openAdmin('export')">工具</button>
      <button class="btn btn-sm icon-only" title="分享连接" @click="openModal({ type: 'share', connId: conn.id })"><Icon name="share" /></button>
      <button class="btn btn-sm icon-only" title="断开连接" @click="emit('disconnect')"><Icon name="power" /></button>
    </div>
  </div>

  <div class="wb-body">
    <div v-if="execBusy" class="exec-overlay wb-exec-overlay">
      <div class="exec-card">
        <span class="spin lg"></span>
        <div class="exec-text">
          <strong>{{ execBusy.text }}</strong>
          <span class="hint">已用 {{ execSec }}s · 请稍候</span>
          <div class="exec-progress"><i></i></div>
        </div>
      </div>
    </div>
    <aside class="obj-panel" :style="{ width: objW + 'px' }">
      <div class="obj-head">
        数据库
        <span v-if="dbsLoading && dbs.length" class="spin" style="width:11px;height:11px;border-width:1.5px;margin-left:6px" title="正在刷新数据库列表"></span>
        <span class="flex1"></span>
        <button class="btn btn-ghost btn-sm icon-only" title="新建表" @click="openNewTable"><Icon name="tablePlus" /></button>
      </div>
      <div class="lp-search obj-search">
        <input v-model="treeQuery" class="input" placeholder="搜索表 / 视图 / 库名（回车快速打开）" data-global-search @keydown.enter.prevent="openFirstTreeSearch()" />
      </div>
      <div class="db-tree" @contextmenu.self.prevent="treeCtx($event)">
        <div v-if="treeSearchActive" class="obj-search-results">
          <div v-if="!treeSearchResults.length" class="lp-empty" style="padding: 10px 8px">{{ dbsLoading || Object.keys(dbLoading).some((k) => dbLoading[k]) ? '正在加载表信息…' : '没有匹配的表 / 视图 / 数据库' }}</div>
          <div v-for="g in treeSearchResults" :key="'s-' + g.db" class="obj-search-group">
            <div class="obj-search-db" @click="openDbObjects(g.db, 'tables')">🗄 {{ g.db }} <span v-if="g.loading" class="spin" style="width:10px;height:10px;border-width:1.5px"></span></div>
            <button v-for="t in g.tables" :key="'st-' + g.db + '.' + t.name" type="button" class="obj-item obj-search-item" :title="(t.comment ? t.comment + ' · ' : '') + g.db + '.' + t.name" @click="openTable(g.db, t.name)">
              <span>▦</span><span class="tname">{{ t.name }}</span><span class="sub-type">{{ g.db }}</span>
            </button>
            <button v-for="v in g.views" :key="'sv-' + g.db + '.' + v.name" type="button" class="obj-item obj-search-item" :title="'视图 · ' + g.db + '.' + v.name" @click="openTable(g.db, v.name)">
              <span>◫</span><span class="tname">{{ v.name }}</span><span class="sub-type">{{ g.db }}</span>
            </button>
          </div>
        </div>
        <div v-if="!treeSearchActive && recentTables.length" class="obj-recent">
          <div class="obj-recent-title">最近表</div>
          <button v-for="rt in recentTables" :key="'rt-' + rt.db + '.' + rt.table" type="button" class="obj-shortcut" :title="rt.db + '.' + rt.table" @click="openTable(rt.db, rt.table)">
            <span>▦</span><span class="tname">{{ rt.table }}</span><span class="sub-type">{{ rt.db }}</span>
          </button>
        </div>
        <template v-if="!treeSearchActive">
        <div v-for="db in dbs" :key="db" class="db-node">
          <button class="db-node-head" :class="{ sel: treeSel === 'db:' + db }" title="单击选中，双击打开数据库；点击箭头展开/收起" @click="selectTreeNode('db:' + db, db)" @dblclick="dblOpenDb(db)" @contextmenu.stop="dbCtx($event, db)">
            <span class="cat-caret" @click.stop="toggleDb(db)">{{ expandedDbs.has(db) ? '▾' : '▸' }}</span>
            <span class="db-ico">🗄</span>
            <span class="db-name">{{ db }}</span>
            <span v-if="dbLoading[db]" class="spin" style="width:11px;height:11px;border-width:1.5px;margin-left:auto"></span>
          </button>
          <div v-if="expandedDbs.has(db)" class="db-cats">
            <div v-if="dbLoading[db]" class="loading-inline" style="padding: 5px 8px"><span class="spin"></span><span>正在加载 {{ db }} 的对象…</span></div>
            <div v-else-if="objError[db]" class="tree-err">
              <span class="tree-err-msg">{{ objError[db] }}</span>
              <button class="btn btn-ghost btn-sm" @click.stop="retryObjects(db)">重试</button>
            </div>
            <template v-else>
              <div v-for="cat in OBJ_CATS" :key="cat.key" class="obj-cat">
                <button class="obj-cat-head" :class="{ sel: treeSel === 'cat:' + db + ':' + cat.key }" @click="selectTreeNode('cat:' + db + ':' + cat.key, db); toggleCat(db, cat)" @dblclick="dblOpenCat(db, cat)">
                  <span class="cat-caret">{{ expandedCats.has(db + ':' + cat.key) ? '▾' : '▸' }}</span>
                  <span class="obj-cat-icon">{{ cat.icon }}</span>
                  <span class="cat-name">{{ cat.label }}</span>
                  <span class="obj-cat-count">{{ catCount(db, cat.key) }}</span>
                </button>
                <div v-if="expandedCats.has(db + ':' + cat.key)" class="cat-children">
                  <template v-if="cat.key === 'tables'">
                    <template v-for="t in (objects[db]?.tables || [])" :key="t.name">
                      <div class="obj-item" :class="{ sel: treeSel === 'tbl:' + db + '.' + t.name }" :title="(t.comment ? t.comment + ' · ' : '') + t.name + '（双击打开）'" @click="selectTreeNode('tbl:' + db + '.' + t.name, db)" @dblclick="openTable(db, t.name)" @contextmenu.stop="tableCtx($event, db, t)">
                        <span class="cat-caret" @click.stop="toggleTableExpand(db, t.name)">{{ expandedTables.has(db + '.' + t.name) ? '▾' : '▸' }}</span>
                        <span>▦</span><span class="tname">{{ t.name }}</span>
                      </div>
                      <div v-if="expandedTables.has(db + '.' + t.name)" class="table-sub">
                        <div class="table-sub-head" @click.stop="toggleTableSub(db, t.name, 'cols')">
                          <span class="cat-caret">{{ expandedSubs.has(db + '.' + t.name + ':cols') ? '▾' : '▸' }}</span>
                          <span>字段</span>
                          <span class="sub-count">{{ tableMetaCache[db + '.' + t.name]?.columns?.length ?? '' }}</span>
                        </div>
                        <template v-if="expandedSubs.has(db + '.' + t.name + ':cols')">
                          <div v-if="tableMetaLoading[db + '.' + t.name]" class="loading-inline sub-loading"><span class="spin" style="width:11px;height:11px;border-width:1.5px"></span><span>正在加载字段/索引…</span></div>
                          <template v-else>
                            <div v-for="c in (tableMetaCache[db + '.' + t.name]?.columns || [])" :key="c.name" class="obj-item sub-item" :title="c.type + (c.comment ? ' · ' + c.comment : '')">
                              <span class="sub-dot">·</span><span class="tname">{{ c.name }}</span><span class="sub-type">{{ c.type }}</span>
                            </div>
                            <div v-if="!(tableMetaCache[db + '.' + t.name]?.columns || []).length" class="lp-empty sub-empty">无字段</div>
                          </template>
                        </template>
                        <div class="table-sub-head" @click.stop="toggleTableSub(db, t.name, 'idx')">
                          <span class="cat-caret">{{ expandedSubs.has(db + '.' + t.name + ':idx') ? '▾' : '▸' }}</span>
                          <span>索引</span>
                          <span class="sub-count">{{ groupedIndexes(tableMetaCache[db + '.' + t.name]).length }}</span>
                        </div>
                        <template v-if="expandedSubs.has(db + '.' + t.name + ':idx')">
                          <div v-for="ix in groupedIndexes(tableMetaCache[db + '.' + t.name])" :key="ix.name" class="obj-item sub-item" :title="(ix.unique ? '唯一索引' : '普通索引') + ' · ' + ix.columns.join(', ')">
                            <span class="sub-dot">◆</span><span class="tname">{{ ix.name }}</span><span class="sub-type">{{ ix.columns.join(', ') }}</span>
                          </div>
                          <div v-if="!groupedIndexes(tableMetaCache[db + '.' + t.name]).length" class="lp-empty sub-empty">无索引</div>
                        </template>
                      </div>
                    </template>
                    <div v-if="!(objects[db]?.tables || []).length" class="lp-empty" style="padding: 4px 8px">无数据表</div>
                  </template>
                  <template v-else-if="cat.key === 'views'">
                    <button v-for="v in (objects[db]?.views || [])" :key="v.name" class="obj-item" :class="{ sel: treeSel === 'view:' + db + '.' + v.name }" :title="(v.comment ? v.comment + ' · ' : '') + v.name + '（双击打开）'" @click="selectTreeNode('view:' + db + '.' + v.name, db)" @dblclick="openTable(db, v.name)" @contextmenu.stop="viewCtx($event, db, v)">
                      <span>◫</span><span class="tname">{{ v.name }}</span>
                    </button>
                    <div v-if="!(objects[db]?.views || []).length" class="lp-empty" style="padding: 4px 8px">无视图</div>
                  </template>
                  <template v-else-if="cat.key === 'queries'">
                    <button v-for="sq in savedQueries.filter((x) => x.db === db)" :key="sq.id" class="obj-item" :class="{ sel: treeSel === 'sq:' + sq.id }" @click="selectTreeNode('sq:' + sq.id, db)" @dblclick="openSavedQuery(sq)" @contextmenu.stop="savedQueryCtx($event, sq)">
                      <span>⌕</span><span class="tname">{{ sq.name }}</span>
                    </button>
                    <button class="new-query-btn" @click="newQuery(db)">＋ 新建查询</button>
                  </template>
                </div>
              </div>
            </template>
          </div>
        </div>
        <div v-if="dbsLoading && !dbs.length" class="loading-box">
          <span class="spin lg"></span>
          <span>正在加载数据库列表…<template v-if="dbsLoadSec > 0">（已用 {{ dbsLoadSec }}s）</template></span>
        </div>
        <div v-else-if="dbsError && !dbs.length" class="err-panel err-panel-sm">
          <div class="err-panel-ico">!</div>
          <div class="err-panel-body">
            <div class="err-panel-title">无法获取数据库列表</div>
            <div class="err-panel-msg">{{ dbsError }}</div>
            <div class="err-panel-actions">
              <button class="btn btn-primary btn-sm" @click="loadDbs()">重试</button>
            </div>
          </div>
        </div>
        <div v-else-if="!dbs.length" class="lp-empty" style="padding: 8px">没有数据库，右键可新建数据库</div>
        </template>
      </div>
    </aside>
    <PanelResizer v-model="objW" :min="200" :max="560" :default-width="272" />

    <section class="wb-content">
      <div class="wb-tabs">
        <button
          v-for="t in tabs"
          :key="t.key"
          class="wb-tab"
          :class="{ active: activeKey === t.key, dragging: tabDragKey === t.key }"
          draggable="true"
          @click="activeKey = t.key"
          @dblclick="renameTab(t)"
          @dragstart="onTabDragStart($event, t)"
          @dragover.prevent="onTabDragOver($event, t)"
          @drop.prevent="onTabDrop($event, t)"
          @dragend="tabDragKey = ''"
        >
          {{ t.title }} <span class="tab-x" @click.stop="closeTab(t.key)">×</span>
        </button>
        <button class="wb-tab wb-tab-add" title="新建查询" @click="newQuery(currentDbForObjects())">＋</button>
      </div>

      <!-- query tab -->
      <template v-if="activeQuery">
        <div class="query-pane" ref="queryPaneRef">
          <div class="query-toolbar">
            <button class="qt-btn icon-only" title="美化 SQL" @click="formatQuery"><Icon name="wand" /></button>
            <span class="qt-sep"></span>
            <button class="qt-btn primary icon-only" :class="{ loading: activeQuery.loading }" :disabled="activeQuery.loading" :title="activeQuery.loading ? '执行中…' : '运行（F5 / Ctrl+Enter）'" @click="runQuery()"><span v-if="activeQuery.loading" class="spin sm on-accent"></span><Icon v-else name="play" /></button>
            <button class="qt-btn icon-only" title="停止" @click="toast('当前为同步执行，执行完成后自动停止')"><Icon name="stop" /></button>
            <button class="qt-btn icon-only" :class="{ loading: activeQuery.explaining }" :disabled="activeQuery.explaining" :title="activeQuery.explaining ? '解释中…' : '解释 SQL（有选中则解释选中的，否则解释整个查询）'" @click="explainQuery()"><span v-if="activeQuery.explaining" class="spin sm"></span><Icon v-else name="explain" /></button>
            <span class="qt-sep"></span>
            <button class="qt-btn icon-only" title="保存查询" @click="saveQuery"><Icon name="save" /></button>
            <button class="qt-btn icon-only" title="另存为" @click="saveQueryAs"><Icon name="saveAs" /></button>
            <button class="qt-btn icon-only" title="保存到 SQL 库" @click="saveSqlToLibrary"><Icon name="star" /></button>
            <button class="qt-btn qt-smart-btn" title="SQL 助手：SQL 片段 / 查询构建 / AI 助手" @click="smartModal = { tab: 'snippets' }"><Icon name="ai" :size="14" /><span>SQL 助手</span></button>
            <button class="qt-btn icon-only" title="查询记录" @click="historyOpen = true"><Icon name="history" /></button>
            <button class="qt-btn icon-only" title="从 SQL 库打开" @click="openSqlLibPicker"><Icon name="sql" /></button>
            <span class="flex1"></span>
            <span class="qt-sel" title="连接">
              <DropSelect size="sm" :model-value="activeQuery.connId || connId" :options="queryConnOptions" @update:model-value="(v) => switchQueryConn(activeQuery, v)" />
            </span>
            <span class="qt-sel qt-sel-db" title="数据库">
              <DropSelect size="sm" mono :model-value="activeQuery.db" :options="queryDbOptions" placeholder="选择数据库" @update:model-value="(v) => switchQueryDb(activeQuery, v)" />
            </span>
          </div>

          <div class="sql-editor" :style="{ height: queryEditorH + 'px' }">
            <div ref="gutterRef" class="sql-gutter">{{ gutter }}</div>
            <div class="sql-code">
              <pre ref="hlRef" class="sql-highlight" aria-hidden="true"><code v-html="highlighted"></code></pre>
              <textarea
                ref="sqlInputRef"
                class="sql-input"
                spellcheck="false"
                wrap="off"
                :value="activeQuery.sql"
                @input="onSqlInput"
                @scroll="syncScroll"
                @keydown="onSqlKeydown"
                @blur="closeAc"
                @contextmenu.prevent="sqlContextMenu($event)"
              ></textarea>
              <div v-if="ac.open && ac.items.length" class="sql-ac" :style="{ left: ac.x + 'px', top: ac.y + 'px' }">
                <div
                  v-for="(it, i) in ac.items"
                  :key="it.kind + '-' + it.label"
                  class="sql-ac-item"
                  :class="{ active: i === ac.index }"
                  @mousedown.prevent="acceptAc(i)"
                >
                  <span class="sql-ac-label">{{ it.label }}</span>
                  <span class="sql-ac-kind">{{ it.kind }}</span>
                </div>
              </div>
            </div>
          </div>

          <div
            class="q-vsplit"
            :class="{ dragging: queryEditorDragging }"
            title="拖动调整查询结果区域大小，双击恢复默认"
            @mousedown="onQuerySplitterDown"
            @dblclick="resetQueryEditorH"
          ></div>

          <div class="query-result">
            <div v-if="activeQuery.loading || activeQuery.explaining" class="exec-overlay">
              <div class="exec-card">
                <span class="spin lg"></span>
                <div class="exec-text">
                  <strong>{{ activeQuery.loading ? '正在执行 SQL…' : '正在生成执行计划…' }}</strong>
                  <span class="hint">已用 {{ queryExecSec(activeQuery) }}s · 请稍候</span>
                  <div class="exec-progress"><i></i></div>
                </div>
              </div>
            </div>
            <div class="sub-tabs result-tabs">
              <button class="sub-tab" :class="{ active: activeQuery.resultTab === 'message' }" @click="activeQuery.resultTab = 'message'">消息</button>
              <button class="sub-tab" :class="{ active: activeQuery.resultTab === 'summary' }" @click="activeQuery.resultTab = 'summary'">摘要</button>
              <button class="sub-tab" :class="{ active: activeQuery.resultTab === 'result' }" @click="activeQuery.resultTab = 'result'">结果 1</button>
              <button v-if="activeQuery.explainJson || activeQuery.explainRows" class="sub-tab" :class="{ active: activeQuery.resultTab === 'explain' }" @click="activeQuery.resultTab = 'explain'">执行计划</button>
              <span class="flex1"></span>
              <span class="result-db">数据库：{{ activeQuery.db || '未指定' }} · {{ readOnly ? '只读已开启' : '可写' }}</span>
            </div>

            <template v-if="activeQuery.resultTab === 'message'">
              <div class="msg-box">{{ activeQuery.error || activeQuery.message || '还没有执行任何语句。' }}</div>
            </template>
            <template v-else-if="activeQuery.resultTab === 'summary'">
              <div class="msg-box">{{ summaryText }}</div>
            </template>
            <template v-else-if="activeQuery.resultTab === 'explain'">
              <div v-if="activeQuery.explainJson" class="explain-wrap">
                <div class="explain-head">执行计划（EXPLAIN FORMAT=JSON） <span class="hint">· {{ activeQuery.message }}</span></div>
                <pre class="explain-tree mono">{{ explainTreeText(activeQuery.explainJson) }}</pre>
              </div>
              <div v-else-if="activeQuery.explainRows" class="explain-wrap">
                <div class="explain-head">执行计划（EXPLAIN）</div>
                <div class="grid-scroll">
                  <table class="data-table">
                    <thead><tr><th class="row-idx">#</th><th v-for="(c, i) in activeQuery.explainRows.columns" :key="i">{{ c.label || c.name || c }}</th></tr></thead>
                    <tbody>
                      <tr v-for="(row, ri) in activeQuery.explainRows.rows" :key="ri">
                        <td class="row-idx">{{ ri + 1 }}</td>
                        <td v-for="(v, ci) in row" :key="ci" class="cell">{{ v === null || v === undefined ? 'NULL' : v }}</td>
                      </tr>
                    </tbody>
                  </table>
                </div>
              </div>
              <div v-else class="result-empty">还没有执行计划，请点击「解释 SQL」</div>
            </template>
            <template v-else>
              <div v-if="!activeQuery.result" class="result-empty">按 F5 或点击「运行」执行 SQL，结果会显示在这里</div>
              <div v-else-if="activeQuery.result.kind === 'update'" class="update-ok">✓ 执行成功，影响 {{ activeQuery.result.updateCount }} 行，耗时 {{ activeQuery.result.elapsedMs }} ms</div>
              <div v-else class="result-body">
                <div class="result-grid">
                  <div class="grid-scroll">
                    <table class="data-table">
                      <thead><tr><th class="row-idx">#</th><th v-for="(c, i) in activeQuery.result.columns" :key="i">{{ c.label }}</th></tr></thead>
                      <tbody>
                        <tr v-for="(row, ri) in activeQuery.result.rows" :key="ri">
                          <td class="row-idx">{{ ri + 1 }}</td>
                          <td
                            v-for="(v, ci) in row"
                            :key="ci"
                            class="cell"
                            :class="{ 'cell-sel': activeQuery.selCell.r === ri && activeQuery.selCell.c === ci }"
                            @click="selectCell(ri, ci)"
                          >
                            <span v-if="v === null || v === undefined" class="null-cell">NULL</span>
                            <template v-else>{{ maskDisplay(v) }}</template>
                          </td>
                        </tr>
                      </tbody>
                    </table>
                    <div v-if="!activeQuery.result.rows.length" class="result-empty">查询成功，返回 0 行</div>
                  </div>
                  <div class="grid-foot">
                    <span>{{ activeQuery.result.rows.length }} 条记录（共 {{ activeQuery.result.rows.length }} 条{{ activeQuery.result.truncated ? '，已截断' : '' }}）</span>
                    <span class="foot-actions">
                      <button class="btn btn-ghost btn-sm" title="把当前 SQL 保存到 SQL 库" @click="saveSqlToLibrary"><Icon name="star" :size="13" /> 保存到 SQL 库</button>
                      <button class="btn btn-ghost btn-sm" title="把查询结果渲染成图表" @click="chartModal = activeQuery.result"><Icon name="chart" :size="13" /> 图表</button>
                      <button class="btn btn-ghost btn-sm" :class="{ 'btn-active': activeQuery.maskResult }" title="脱敏显示手机号 / 邮箱 / 身份证等敏感字段" @click="activeQuery.maskResult = !activeQuery.maskResult">脱敏</button>
                      <button class="btn btn-ghost btn-sm" title="导出查询结果（CSV / Excel / JSON / SQL）" @click="openQueryExportMenu($event)"><Icon name="download" :size="13" /> 导出</button>
                    </span>
                  </div>
                </div>
                <aside v-if="activeQuery.result.columns?.length" class="cell-editor">
                  <div class="ce-head">单元格编辑器</div>
                  <div class="ce-body">
                    <div class="ce-field">{{ selColLabel }}</div>
                    <div class="ce-val">{{ selCellVal === null || selCellVal === undefined ? 'NULL' : selCellVal }}</div>
                    <div class="ce-hint">点击左侧结果网格中的单元格查看内容。</div>
                  </div>
                </aside>
              </div>
            </template>
          </div>
        </div>
      </template>

      <!-- table tab -->
      <template v-else-if="activeTable">
        <div class="tv-head">
          <div class="tv-head-main">
            <div class="tv-ico">▦</div>
            <div class="tv-title-wrap">
              <div class="tv-title">{{ activeTable.table }} <span class="tv-db-chip">{{ activeTable.db }}</span></div>
              <div class="tv-sub">数据表 · {{ tableTotalText(activeTable) }} · 点击列头排序/筛选，双击编辑，支持多选复制粘贴</div>
            </div>
            <div class="tv-chips">
              <span class="tv-chip emerald">列 {{ activeTable.data?.columns?.length || 0 }}</span>
              <span class="tv-chip violet">行 {{ activeTable.data?.rows?.length || 0 }}</span>
              <span v-if="activeTable.primaryKeys && activeTable.primaryKeys.length" class="tv-chip sky" :title="'主键：' + activeTable.primaryKeys.join(', ')">主键 {{ activeTable.primaryKeys.length }}</span>
              <span v-if="!activeTable.editable" class="tv-chip amber">只读</span>
              <span v-if="hasChanges(activeTable)" class="tv-chip rose">待保存 {{ Object.keys(activeTable.edits || {}).length + Object.values(activeTable.deleted || {}).filter(Boolean).length + (activeTable.newRows || []).length }}</span>
            </div>
            <button class="btn btn-sm tv-design-btn" title="打开表设计器" @click="openDesigner(activeTable.db, activeTable.table)"><Icon name="design" :size="13" /><span>设计表</span></button>
          </div>
          <div class="sub-tabs tv-tabs">
            <button class="sub-tab" :class="{ active: activeTable.subTab === 'data' }" @click="activeTable.subTab = 'data'">▤ 数据</button>
            <button class="sub-tab" :class="{ active: activeTable.subTab === 'struct' }" @click="activeTable.subTab = 'struct'">☷ 结构</button>
            <button class="sub-tab" :class="{ active: activeTable.subTab === 'ddl' }" @click="activeTable.subTab = 'ddl'">⌗ DDL</button>
            <button class="sub-tab" :class="{ active: activeTable.subTab === 'index' }" @click="activeTable.subTab = 'index'">◆ 索引</button>
          </div>
        </div>

        <template v-if="activeTable.subTab === 'data'">
          <div class="td-data-wrap">
            <div v-if="activeTable.showFilter" class="flt-bar">
              <div class="flt-bar-row">
                <span class="flt-bar-label">筛选</span>
                <template v-for="(c, i) in activeTable.filters" :key="'flt' + i">
                  <button v-if="i > 0" class="flt-logic" :class="{ or: (c.logic || 'AND').toUpperCase() === 'OR' }" title="点击切换 and / or" @click="toggleFilterLogic(c)">‹ {{ (c.logic || 'AND').toUpperCase() === 'OR' ? 'or' : 'and' }} ›</button>
                  <span class="flt-cond">
                    <DropSelect v-if="c.op !== 'custom'" size="sm" :model-value="c.field" :options="tableColumns(activeTable)" placeholder="字段" @update:model-value="(v) => (c.field = v)" />
                    <DropSelect size="sm" :model-value="c.op" :options="FILTER_OPS" @update:model-value="(v) => onFilterOpChange(c, v)" />
                    <template v-if="c.op === 'custom'">
                      <input class="input flt-val" v-model="c.value" placeholder="SQL 条件，如 price > 0" @keyup.enter="applyFilterAndSort(activeTable)" />
                    </template>
                    <template v-else-if="filterOpNeedsTwo(c.op)">
                      <input class="input flt-val flt-val-sm" v-model="c.value" placeholder="起始值" />
                      <span class="flt-and">至</span>
                      <input class="input flt-val flt-val-sm" v-model="c.value2" placeholder="结束值" @keyup.enter="applyFilterAndSort(activeTable)" />
                    </template>
                    <template v-else-if="filterOpNeedsValue(c.op)">
                      <span class="flt-val-wrap">
                        <input class="input flt-val" v-model="c.value" :placeholder="c.op === 'in' || c.op === 'nin' ? '多个值用逗号分隔' : '输入值'" @keyup.enter="applyFilterAndSort(activeTable)" />
                        <button v-if="c.op !== 'in' && c.op !== 'nin'" class="btn btn-ghost btn-sm icon-only flt-dd" title="从该字段已有值中选择" @click="openFilterValueMenu($event, activeTable, c)">▾</button>
                      </span>
                    </template>
                    <button class="btn btn-ghost btn-sm icon-only flt-del" title="删除该条件" @click="removeFilter(activeTable, i)"><Icon name="x" :size="12" /></button>
                  </span>
                </template>
                <span v-if="!activeTable.filters.length" class="flt-empty-inline">点击 ＋ 添加筛选条件</span>
                <button class="btn btn-ghost btn-sm icon-only flt-add" title="添加筛选条件" @click="addFilter(activeTable)"><Icon name="plus" :size="13" /></button>
              </div>
              <div class="flt-bar-row">
                <span class="flt-bar-label">排序方式</span>
                <template v-for="(x, i) in activeTable.sorts" :key="'srt' + i">
                  <span class="flt-cond flt-sort-cond" @contextmenu.prevent.stop="sortRuleCtx($event, activeTable, i)">
                    <DropSelect size="sm" :model-value="x.field" :options="tableColumns(activeTable)" placeholder="字段" @update:model-value="(v) => (x.field = v)" />
                    <DropSelect size="sm" :model-value="x.dir" :options="SORT_DIRS" @update:model-value="(v) => (x.dir = v)" />
                    <button class="btn btn-ghost btn-sm icon-only flt-del" title="删除排序准则" @click="removeSortRule(activeTable, i)"><Icon name="x" :size="12" /></button>
                  </span>
                </template>
                <span v-if="!activeTable.sorts.length" class="flt-empty-inline">点击 "+" 以添加排序准则</span>
                <button class="btn btn-ghost btn-sm icon-only flt-add" title="添加排序准则" @click="addSortRule(activeTable)"><Icon name="plus" :size="13" /></button>
              </div>
              <div class="flt-bar-row flt-bar-actions">
                <button class="btn btn-primary btn-sm" @click="applyFilterAndSort(activeTable)">应用筛选 &amp; 排序</button>
                <span v-if="criteriaDirty(activeTable)" class="flt-dirty">已编辑准则</span>
                <span v-else-if="(activeTable.appliedFilters || []).length || (activeTable.appliedSorts || []).length" class="flt-applied">已应用</span>
                <button class="btn btn-ghost btn-sm flt-collapse-btn" title="收起筛选面板" @click="activeTable.showFilter = false">收起 ▴</button>
              </div>
            </div>

            <div class="td-data-main">
          <div class="table-toolbar">
            <div class="tt-left">
              <button class="btn btn-sm tv-tool-btn" :class="{ 'btn-active': activeTable.showFilter }" title="筛选 & 排序" @click="toggleFilterPanel(activeTable)"><Icon name="filter" :size="13" /><span>筛选 / 排序</span></button>
              <span v-if="!activeTable.editable" class="hint" style="color: var(--warn)">{{ activeTable.editableReason || '当前对象不支持行内编辑' }}</span>
              <span v-else-if="hasChanges(activeTable)" class="hint" style="color: var(--accent)">有未保存的修改，点击「保存更改」提交</span>
              <span v-else-if="!activeTable.primaryKeys.length" class="hint" style="color: var(--warn)" title="无主键表按全部字段匹配行，重复行只会影响其中 1 条">无主键表：可编辑，按全部字段匹配行（每行最多影响 1 条）</span>
              <span v-else class="hint">拖动 / Shift 选择多个单元格，点击列头选整列，右键统一修改，Ctrl+C / Ctrl+V 复制粘贴；拖动行号多选行；双击编辑</span>
            </div>
            <div class="tt-right">
              <button class="btn btn-sm tv-tool-btn" title="导出 CSV" @click="exportTableCsv(activeTable)"><Icon name="csv" :size="13" /><span>导出 CSV</span></button>
              <button class="btn btn-sm tv-tool-btn" title="导出 SQL" @click="exportTableSql(activeTable.db, activeTable.table)"><Icon name="sql" :size="13" /><span>导出 SQL</span></button>
              <button class="btn btn-sm tv-tool-btn" title="刷新表数据" @click="reloadTable(activeTable)"><Icon name="refresh" :size="13" /><span>刷新</span></button>
            </div>
          </div>
          <div class="table-toolbar tv-applied-row" style="padding-top: 0" v-if="(activeTable.appliedFilters || []).length || (activeTable.appliedSorts || []).length">
            <div class="tt-left" style="flex: 1">
              <template v-if="(activeTable.appliedFilters || []).length">
                <span class="hint">筛选</span>
                <template v-for="(c, i) in activeTable.appliedFilters" :key="'af' + i">
                  <span v-if="i > 0" class="flt-chip-logic">{{ c.logic === 'OR' ? 'or' : 'and' }}</span>
                  <span class="flt-chip" :title="filterChipText(c)">{{ filterChipText(c) }}</span>
                </template>
              </template>
              <template v-if="(activeTable.appliedSorts || []).length">
                <span class="hint">排序</span>
                <span v-for="(x, i) in activeTable.appliedSorts" :key="'as' + i" class="flt-chip">{{ x.field }} {{ x.dir === 'DESC' ? '↓' : '↑' }}</span>
              </template>
              <button class="btn btn-ghost btn-sm icon-only" title="清除所有筛选 & 排序" @click="clearTableFilter(activeTable)"><Icon name="x" :size="12" /></button>
            </div>
          </div>

          <div v-if="activeTable.error && !activeTable.data" class="err-panel">
            <div class="err-panel-ico">!</div>
            <div class="err-panel-body">
              <div class="err-panel-title">无法获取表数据</div>
              <div class="err-panel-msg">{{ activeTable.error }}</div>
              <div v-if="activeTable.errorDetail && activeTable.errorDetail !== activeTable.error" class="err-panel-detail">
                <button class="err-detail-toggle" @click="activeTable.showErrDetail = !activeTable.showErrDetail">技术详情 <span>{{ activeTable.showErrDetail ? '▴' : '▾' }}</span></button>
                <pre v-if="activeTable.showErrDetail" class="err-detail-pre">{{ activeTable.errorDetail }}</pre>
              </div>
              <div class="err-panel-actions">
                <button class="btn btn-primary btn-sm" :disabled="activeTable.loading" @click="retryTableData(activeTable)">{{ activeTable.loading ? '正在重试…' : '重试' }}</button>
                <button class="btn btn-sm" @click="copyTableError(activeTable)">复制错误信息</button>
                <span class="err-panel-hint">请检查数据库连接与网络状态后重试</span>
              </div>
            </div>
          </div>
          <div v-else-if="!activeTable.data" class="loading-box">
            <span class="spin lg"></span>
            <span>{{ activeTable.loading ? '正在获取表数据…' : '暂无数据' }}</span>
            <div v-if="activeTable.loading" class="exec-progress"><i></i></div>
            <button v-if="activeTable.loading" class="btn btn-sm" @click="cancelTableLoad(activeTable)">停止</button>
          </div>
          <div v-else class="grid-wrap">
            <div v-if="activeTable.error" class="err-banner">
              <span class="err-banner-ico">!</span>
              <span class="err-banner-msg" :title="activeTable.error + (activeTable.errorDetail && activeTable.errorDetail !== activeTable.error ? '\n' + activeTable.errorDetail : '')">{{ activeTable.error }}</span>
              <button class="btn btn-sm" :disabled="activeTable.loading" @click="retryTableData(activeTable)">{{ activeTable.loading ? '重试中…' : '重试' }}</button>
              <button class="btn btn-ghost btn-sm icon-only" title="关闭提示" @click="clearTableError(activeTable)"><Icon name="x" :size="12" /></button>
            </div>
            <div class="grid-scroll tbl-grid" tabindex="0" @keydown="onGridKeydown(activeTable, $event)">
            <table class="data-table tbl-data tv-data-table" :class="{ 'row-dragging': activeTable.dragging }">
              <thead>
                <tr>
                  <th class="row-idx">#</th>
                  <th v-for="(c, ci) in activeTable.data.columns" :key="ci" class="th-col" :class="{ 'th-sel': isColPicked(activeTable, ci) }" v-tip="colHeaderTip(c)" @click="onHeaderClick(activeTable, ci, $event)" @contextmenu.prevent.stop="headerCtx($event, activeTable, ci)">
                    <span class="th-inner">
                      <span class="th-label">{{ c.label }}<span class="col-type">{{ c.type }}</span><span v-if="appliedSortDir(activeTable, c.label)" class="th-sort-arrow">{{ appliedSortDir(activeTable, c.label) === 'DESC' ? '↓' : '↑' }}</span></span>
                      <button class="th-more" title="列操作：排序 / 筛选" @click.stop="headerMenu($event, activeTable, c.label)">⋯</button>
                    </span>
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="(row, ri) in activeTable.data.rows"
                  :key="ri"
                  :class="{ 'row-deleted': activeTable.deleted[ri], 'row-sel': activeTable.selectedRows[ri] }"
                  @mousedown="onRowMouseDown(activeTable, ri, $event)"
                  @mouseenter="onRowMouseEnter(activeTable, ri)"
                  @contextmenu.prevent.stop="tableRowCtx($event, activeTable, ri, null)"
                >
                  <td class="row-idx">{{ (activeTable.page - 1) * activeTable.size + ri + 1 }}</td>
                  <td
                    v-for="(v, ci) in row"
                    :key="ci"
                    class="cell"
                    :class="{ 'cell-sel': activeTable.edits[ri + ':' + ci] !== undefined, 'cell-picked': isCellPicked(activeTable, ri, ci), 'cell-active': activeTable.selCell && activeTable.selCell.r === ri && activeTable.selCell.c === ci }"
                    @mouseenter="onCellMouseEnter(activeTable, ri, ci)"
                    @dblclick="onCellDblClick(activeTable, ri, ci)"
                    @contextmenu.prevent.stop="tableRowCtx($event, activeTable, ri, ci)"
                  >
                    <template v-if="activeTable.editable && !activeTable.deleted[ri] && activeTable.editing === (ri + ':' + ci)">
                      <input
                        class="cell-input editing"
                        :value="cellEditValue(activeTable, ri, ci)"
                        @input="onCellEdit(activeTable, ri, ci, $event.target.value)"
                        @blur="onCellInputBlur(activeTable, ri, ci, $event)"
                        @keydown="onCellInputKeydown(activeTable, ri, ci, $event)"
                      />
                      <DateTimePicker
                        v-if="temporalKind(activeTable.data.columns[ci] && activeTable.data.columns[ci].type)"
                        :model-value="String(cellEditValue(activeTable, ri, ci) == null ? '' : cellEditValue(activeTable, ri, ci))"
                        :type="temporalKind(activeTable.data.columns[ci] && activeTable.data.columns[ci].type)"
                        @update:model-value="(val) => onCellEdit(activeTable, ri, ci, val)"
                        @close="finishEdit(activeTable)"
                      />
                      <OptionPicker
                        v-if="enumKind(activeTable.data.columns[ci] && activeTable.data.columns[ci].type)"
                        :options="parseEnumValues(activeTable.data.columns[ci] && activeTable.data.columns[ci].type)"
                        :multiple="enumKind(activeTable.data.columns[ci] && activeTable.data.columns[ci].type) === 'set'"
                        :title="activeTable.data.columns[ci].label"
                        :model-value="String(cellEditValue(activeTable, ri, ci) == null ? '' : cellEditValue(activeTable, ri, ci))"
                        @update:model-value="(val) => onCellEdit(activeTable, ri, ci, val)"
                        @close="finishEdit(activeTable)"
                      />
                    </template>
                    <template v-else>
                      <span v-if="activeTable.edits[ri + ':' + ci] !== undefined">
                        <span v-if="activeTable.edits[ri + ':' + ci] === null" class="null-cell">NULL</span>
                        <template v-else>{{ activeTable.edits[ri + ':' + ci] }}</template>
                      </span>
                      <span v-else-if="v === null || v === undefined" class="null-cell">NULL</span>
                      <template v-else>{{ v }}</template>
                    </template>
                  </td>
                </tr>
                <tr v-for="(nr, ni) in activeTable.newRows" :key="nr.key" class="row-new">
                  <td class="row-idx"><button class="row-x" title="移除新增行" @click="activeTable.newRows.splice(ni, 1)">×</button></td>
                  <td v-for="(c, ci) in activeTable.data.columns" :key="ci">
                    <div class="nr-cell">
                      <input :id="'nr-' + nr.key + '-' + ci" class="cell-input" :value="nr.values[c.label] ?? ''" :placeholder="c.label" @input="nr.values[c.label] = $event.target.value" />
                      <button v-if="temporalKind(c.type) || enumKind(c.type)" type="button" class="nr-pick-btn" title="选择值" @mousedown.prevent @click="toggleNewRowPicker(nr.key, ci)">▾</button>
                    </div>
                    <DateTimePicker
                      v-if="newRowPicker.key === nr.key && newRowPicker.ci === ci && temporalKind(c.type)"
                      :anchor-id="'nr-' + nr.key + '-' + ci"
                      :model-value="String(nr.values[c.label] ?? '')"
                      :type="temporalKind(c.type)"
                      @update:model-value="(val) => (nr.values[c.label] = val)"
                      @close="closeNewRowPicker()"
                    />
                    <OptionPicker
                      v-if="newRowPicker.key === nr.key && newRowPicker.ci === ci && enumKind(c.type)"
                      :anchor-id="'nr-' + nr.key + '-' + ci"
                      :options="parseEnumValues(c.type)"
                      :multiple="enumKind(c.type) === 'set'"
                      :title="c.label"
                      :model-value="String(nr.values[c.label] ?? '')"
                      @update:model-value="(val) => (nr.values[c.label] = val)"
                      @close="closeNewRowPicker()"
                    />
                  </td>
                </tr>
                <tr v-if="!activeTable.data.rows.length && !activeTable.newRows.length">
                  <td :colspan="activeTable.data.columns.length + 1" style="text-align: center; color: var(--text-faint); padding: 20px">没有数据</td>
                </tr>
              </tbody>
            </table>
            </div>
            <div v-if="activeTable.loading" class="grid-loading">
              <div class="exec-card">
                <span class="spin lg"></span>
                <div class="exec-text">
                  <strong>正在获取数据…</strong>
                  <span class="hint">已用 {{ loadingSec(activeTable) }}s · 请稍候</span>
                  <div class="exec-progress"><i></i></div>
                </div>
                <button class="btn btn-sm" @click="cancelTableLoad(activeTable)">停止</button>
              </div>
            </div>
            <div v-if="activeTable.saving && !activeTable.loading" class="grid-loading">
              <div class="exec-card">
                <span class="spin lg"></span>
                <div class="exec-text">
                  <strong>正在保存数据…</strong>
                  <span class="hint">正在执行更新 / 插入 / 删除 SQL</span>
                  <div class="exec-progress"><i></i></div>
                </div>
              </div>
            </div>
          </div>
          <div class="grid-foot tv-grid-foot">
            <div class="grid-foot-left">
              <div class="foot-actions">
                <span class="foot-act-wrap" v-tip="'新增行 (Ins)'"><button class="btn btn-sm icon-only foot-act" :disabled="!activeTable.editable" aria-label="新增行" @click="addRow(activeTable)"><Icon name="rowsAdd" :size="15" /></button></span>
                <span class="foot-act-wrap" v-tip="'删除行 (Ctrl+Del)'"><button class="btn btn-sm icon-only foot-act" :disabled="!activeTable.editable || (!selectedIdx(activeTable).length && !activeTable.newRows.length)" aria-label="删除行" @click="deleteRows(activeTable)"><Icon name="trash" :size="15" /></button></span>
                <span class="foot-sep"></span>
                <span class="foot-act-wrap" v-tip="activeTable.saving ? '正在保存…' : '保存数据 (Ctrl+S)'"><button class="btn btn-sm icon-only foot-act foot-save" :class="{ loading: activeTable.saving }" :disabled="!hasChanges(activeTable) || activeTable.saving" aria-label="保存数据" @click="applyChanges(activeTable)"><span v-if="activeTable.saving" class="spin sm"></span><Icon v-else name="check" :size="15" /></button></span>
                <span class="foot-act-wrap" v-tip="'撤销上一步编辑 (Ctrl+Z)'"><button class="btn btn-sm icon-only foot-act" :disabled="!(activeTable.undoStack && activeTable.undoStack.length)" aria-label="撤销上一步" @click="undoGridEdit(activeTable)">↶</button></span>
                <span class="foot-act-wrap" v-tip="'重做 (Ctrl+Y)'"><button class="btn btn-sm icon-only foot-act" :disabled="!(activeTable.redoStack && activeTable.redoStack.length)" aria-label="重做" @click="redoGridEdit(activeTable)">↷</button></span>
                <span class="foot-act-wrap" v-tip="'撤销全部更改 (Esc)'"><button class="btn btn-sm icon-only foot-act" :disabled="!hasChanges(activeTable) || activeTable.saving" aria-label="撤销全部更改" @click="discardChanges(activeTable)"><Icon name="undo" :size="15" /></button></span>
              </div>
              <span class="foot-stats" :title="'第 ' + activeTable.page + ' / ' + tablePageCount(activeTable) + ' 页 · 每页 ' + activeTable.size + ' 条'">
              {{ tableTotalText(activeTable) }} · {{ activeTable.page }}/{{ tablePageCount(activeTable) }} 页<template v-if="hasChanges(activeTable)"> · 待保存更改</template><template v-if="activeTable.newRows.length"> · 新增 {{ activeTable.newRows.length }} 行</template><template v-if="selectedIdx(activeTable).length && !(pickedCellCount(activeTable) > 1 || activeTable.colSel)"> · 选中 {{ selectedIdx(activeTable).length }} 行</template><template v-if="pickedCellCount(activeTable) > 1 || (activeTable.colSel && activeTable.data)"> · 已选 {{ pickedCellCount(activeTable) }} 个单元格</template><template v-if="activeTable.loading"> · 正在获取数据…</template>
              </span>
            </div>
            <span class="pager">
              <button :disabled="activeTable.page <= 1" @click="setPage(activeTable, activeTable.page - 1)">‹</button>
              <button class="on">{{ activeTable.page }}</button>
              <button :disabled="!tableHasNext(activeTable)" @click="setPage(activeTable, activeTable.page + 1)">›</button>
              <span style="display:inline-block;width:86px;margin-left:6px;vertical-align:middle"><DropSelect size="xs" :model-value="String(activeTable.size)" :options="[{ label: '50 / 页', value: '50' }, { label: '100 / 页', value: '100' }, { label: '200 / 页', value: '200' }, { label: '500 / 页', value: '500' }]" @update:model-value="(v) => changeSize(activeTable, Number(v))" /></span>
            </span>
          </div>
            </div>
          </div>
        </template>

        <template v-else-if="activeTable.subTab === 'struct'">
          <div v-if="activeTable.metaError" class="err-panel">
            <div class="err-panel-ico">!</div>
            <div class="err-panel-body">
              <div class="err-panel-title">无法获取表结构</div>
              <div class="err-panel-msg">{{ activeTable.metaError }}</div>
              <div v-if="activeTable.metaErrorDetail && activeTable.metaErrorDetail !== activeTable.metaError" class="err-panel-detail">
                <button class="err-detail-toggle" @click="activeTable.showErrDetail = !activeTable.showErrDetail">技术详情 <span>{{ activeTable.showErrDetail ? '▴' : '▾' }}</span></button>
                <pre v-if="activeTable.showErrDetail" class="err-detail-pre">{{ activeTable.metaErrorDetail }}</pre>
              </div>
              <div class="err-panel-actions">
                <button class="btn btn-primary btn-sm" @click="retryTableMeta(activeTable)">重试</button>
                <button class="btn btn-sm" @click="copyTableError(activeTable, true)">复制错误信息</button>
                <span class="err-panel-hint">请检查数据库连接与网络状态后重试</span>
              </div>
            </div>
          </div>
          <div v-else-if="!activeTable.meta" class="loading-box"><span class="spin lg"></span><span>正在加载表结构…</span><div class="exec-progress"><i></i></div></div>
          <div v-else class="grid-scroll">
            <table class="data-table">
              <thead><tr><th class="row-idx">#</th><th>字段名</th><th>类型</th><th>允许 NULL</th><th>默认值</th><th>键</th><th>额外</th><th>注释</th></tr></thead>
              <tbody>
                <tr v-for="(c, i) in activeTable.meta.columns" :key="c.name">
                  <td class="row-idx">{{ i + 1 }}</td>
                  <td>{{ c.name }}</td><td>{{ c.type }}</td><td>{{ c.nullable }}</td>
                  <td>{{ c.defaultValue ?? '-' }}</td><td>{{ c.key || '' }}</td><td>{{ c.extra || '' }}</td>
                  <td style="font-family: var(--sans)">{{ c.comment || '' }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="grid-foot"><span>{{ activeTable.meta?.columns?.length || 0 }} 个字段</span><span></span></div>
        </template>

        <template v-else-if="activeTable.subTab === 'ddl'">
          <div v-if="activeTable.metaError" class="err-panel">
            <div class="err-panel-ico">!</div>
            <div class="err-panel-body">
              <div class="err-panel-title">无法获取表结构</div>
              <div class="err-panel-msg">{{ activeTable.metaError }}</div>
              <div class="err-panel-actions">
                <button class="btn btn-primary btn-sm" @click="retryTableMeta(activeTable)">重试</button>
                <button class="btn btn-sm" @click="copyTableError(activeTable, true)">复制错误信息</button>
                <span class="err-panel-hint">请检查数据库连接与网络状态后重试</span>
              </div>
            </div>
          </div>
          <div v-else-if="!activeTable.meta" class="loading-box"><span class="spin lg"></span><span>正在加载 DDL…</span><div class="exec-progress"><i></i></div></div>
          <div v-else class="grid-scroll" style="padding: 12px">
            <pre class="ddl sql-code-hl"><code v-html="highlightSql(activeTable.meta?.ddl || '')"></code></pre>
            <div style="display: flex; gap: 8px; margin-top: 10px">
              <button class="btn btn-sm icon-only" title="复制 DDL" @click="copyText(activeTable.meta?.ddl || '', 'DDL')"><Icon name="copy" /></button>
              <button class="btn btn-sm icon-only" title="用设计器编辑结构" @click="openDesigner(activeTable.db, activeTable.table)"><Icon name="design" /></button>
            </div>
          </div>
        </template>

        <template v-else>
          <div v-if="!activeTable.meta && !activeTable.metaError" class="loading-box"><span class="spin lg"></span><span>正在加载索引…</span><div class="exec-progress"><i></i></div></div>
          <div v-else class="grid-scroll">
            <table class="data-table">
              <thead><tr><th>索引名</th><th>字段</th><th>唯一</th><th>序号</th></tr></thead>
              <tbody>
                <tr v-for="(ix, i) in (activeTable.meta?.indexes || [])" :key="i">
                  <td>{{ ix.name }}</td><td>{{ ix.column }}</td><td>{{ ix.unique ? '是' : '否' }}</td><td>{{ ix.seq }}</td>
                </tr>
                <tr v-if="activeTable.metaError"><td colspan="4" style="text-align: center; color: var(--text-faint); padding: 20px">加载失败：{{ activeTable.metaError }}</td></tr>
                <tr v-else-if="!(activeTable.meta?.indexes || []).length"><td colspan="4" style="text-align: center; color: var(--text-faint); padding: 20px">没有索引</td></tr>
              </tbody>
            </table>
          </div>
        </template>
      </template>

      <!-- database objects tab (Navicat-style): tables by default, saved SQL list under 查询 -->
      <template v-else-if="activeDbObj">
        <div class="dbobj-pane">
          <div class="dbo-hero">
            <div class="dbo-hero-main">
              <div class="dbo-hero-icon">🗄️</div>
              <div>
                <div class="dbo-hero-title">{{ activeDbObj.db }}</div>
                <div class="dbo-hero-sub">数据库对象列表 · 选中后可单击打开、双击进入或右键更多操作</div>
              </div>
            </div>
            <div class="dbo-stat-row">
              <button class="dbo-stat emerald" :class="{ on: activeDbObj.subTab === 'tables' }" @click="activeDbObj.subTab = 'tables'"><span class="dbo-stat-ico">▦</span><span class="dbo-stat-l">数据表</span><b>{{ catCount(activeDbObj.db, 'tables') }}</b></button>
              <button class="dbo-stat violet" :class="{ on: activeDbObj.subTab === 'views' }" @click="activeDbObj.subTab = 'views'"><span class="dbo-stat-ico">◫</span><span class="dbo-stat-l">视图</span><b>{{ catCount(activeDbObj.db, 'views') }}</b></button>
              <button class="dbo-stat amber" :class="{ on: activeDbObj.subTab === 'queries' }" @click="activeDbObj.subTab = 'queries'"><span class="dbo-stat-ico">⌕</span><span class="dbo-stat-l">查询</span><b>{{ catCount(activeDbObj.db, 'queries') }}</b></button>
            </div>
          </div>
          <div class="dbobj-head dbo-head">
            <div class="sub-tabs dbobj-tabs dbo-tabs">
              <button class="sub-tab" :class="{ active: activeDbObj.subTab === 'tables' }" @click="activeDbObj.subTab = 'tables'">▦ 表 <span class="dbobj-cnt">{{ catCount(activeDbObj.db, 'tables') }}</span></button>
              <button class="sub-tab" :class="{ active: activeDbObj.subTab === 'views' }" @click="activeDbObj.subTab = 'views'">◫ 视图 <span class="dbobj-cnt">{{ catCount(activeDbObj.db, 'views') }}</span></button>
              <button class="sub-tab" :class="{ active: activeDbObj.subTab === 'queries' }" @click="activeDbObj.subTab = 'queries'">⌕ 查询 <span class="dbobj-cnt">{{ catCount(activeDbObj.db, 'queries') }}</span></button>
            </div>
            <span class="flex1"></span>
            <input v-model.trim="activeDbObj.search" class="input dbobj-search dbo-search" :placeholder="activeDbObj.subTab === 'queries' ? '搜索查询名称 / SQL' : '搜索表 / 视图名称、注释'" />
            <button v-if="activeDbObj.subTab === 'queries'" class="btn btn-primary btn-sm" @click="newQuery(activeDbObj.db)">＋ 新建查询</button>
            <button v-else class="btn btn-sm dbo-refresh-btn" title="刷新数据库对象" @click="refreshDbObjects(activeDbObj.db)"><Icon name="refresh" :size="13" /><span>刷新</span></button>
          </div>

          <template v-if="activeDbObj.subTab === 'tables'">
            <div v-if="objError[activeDbObj.db] && !objects[activeDbObj.db]" class="err-panel">
              <div class="err-panel-ico">!</div>
              <div class="err-panel-body">
                <div class="err-panel-title">无法加载 {{ activeDbObj.db }} 的{{ activeDbObj.subTab === 'views' ? '视图' : '表' }}列表</div>
                <div class="err-panel-msg">{{ objError[activeDbObj.db] }}</div>
                <div class="err-panel-actions">
                  <button class="btn btn-primary btn-sm" @click="retryDbObjects(activeDbObj.db)">重试</button>
                  <button class="btn btn-sm" @click="copyText(objError[activeDbObj.db], '错误信息')">复制错误信息</button>
                  <span class="err-panel-hint">请检查数据库连接与网络状态后重试</span>
                </div>
              </div>
            </div>
            <div v-else-if="!objects[activeDbObj.db]" class="loading-box"><span class="spin lg"></span><span>正在加载 {{ activeDbObj.db }} 的{{ activeDbObj.subTab === 'views' ? '视图' : '表' }}列表…</span></div>
            <div v-else class="grid-scroll">
              <table class="data-table dbobj-table dbo-table">
                <thead>
                  <tr>
                    <th class="row-idx">#</th>
                    <th>表名称</th>
                    <th style="width: 120px">行数(约)</th>
                    <th>注释</th>
                    <th style="width: 150px">操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="(t, i) in filteredDbTables(activeDbObj)"
                    :key="t.name"
                    :class="{ 'row-sel': treeSel === 'row:' + activeDbObj.db + ':' + t.name }"
                    @click="selectTreeNode('row:' + activeDbObj.db + ':' + t.name, activeDbObj.db)"
                    @dblclick="openTable(activeDbObj.db, t.name)"
                    @contextmenu.prevent.stop="tableCtx($event, activeDbObj.db, t)"
                  >
                    <td class="row-idx">{{ i + 1 }}</td>
                    <td><div class="dbo-obj-cell"><span class="dbo-obj-ico table">▦</span><div class="dbo-obj-main"><span class="dbobj-name">{{ t.name }}</span><span class="dbo-obj-tag table">TABLE</span></div></div></td>
                    <td class="dbobj-num"><span class="dbo-row-badge">{{ t.rows ?? '—' }}</span></td>
                    <td class="dbo-comment">{{ t.comment || '—' }}</td>
                    <td class="dbobj-actions dbo-actions" @click.stop>
                      <button class="btn btn-primary btn-sm dbo-btn-open" @click="openTable(activeDbObj.db, t.name)">打开</button>
                      <button class="btn btn-ghost btn-sm" @click="openDesigner(activeDbObj.db, t.name)">设计</button>
                    </td>
                  </tr>
                  <tr v-if="!filteredDbTables(activeDbObj).length">
                    <td colspan="5" class="dbobj-empty">{{ activeDbObj.search ? '没有匹配的表' : '这个库还没有表' }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </template>

          <template v-else-if="activeDbObj.subTab === 'views'">
            <div v-if="objError[activeDbObj.db] && !objects[activeDbObj.db]" class="err-panel">
              <div class="err-panel-ico">!</div>
              <div class="err-panel-body">
                <div class="err-panel-title">无法加载 {{ activeDbObj.db }} 的{{ activeDbObj.subTab === 'views' ? '视图' : '表' }}列表</div>
                <div class="err-panel-msg">{{ objError[activeDbObj.db] }}</div>
                <div class="err-panel-actions">
                  <button class="btn btn-primary btn-sm" @click="retryDbObjects(activeDbObj.db)">重试</button>
                  <button class="btn btn-sm" @click="copyText(objError[activeDbObj.db], '错误信息')">复制错误信息</button>
                  <span class="err-panel-hint">请检查数据库连接与网络状态后重试</span>
                </div>
              </div>
            </div>
            <div v-else-if="!objects[activeDbObj.db]" class="loading-box"><span class="spin lg"></span><span>正在加载 {{ activeDbObj.db }} 的{{ activeDbObj.subTab === 'views' ? '视图' : '表' }}列表…</span></div>
            <div v-else class="grid-scroll">
              <table class="data-table dbobj-table dbo-table">
                <thead>
                  <tr>
                    <th class="row-idx">#</th>
                    <th>视图名称</th>
                    <th>注释</th>
                    <th style="width: 120px">操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="(v, i) in filteredDbViews(activeDbObj)"
                    :key="v.name"
                    :class="{ 'row-sel': treeSel === 'row:' + activeDbObj.db + ':v:' + v.name }"
                    @click="selectTreeNode('row:' + activeDbObj.db + ':v:' + v.name, activeDbObj.db)"
                    @dblclick="openTable(activeDbObj.db, v.name)"
                    @contextmenu.prevent.stop="viewCtx($event, activeDbObj.db, v)"
                  >
                    <td class="row-idx">{{ i + 1 }}</td>
                    <td><div class="dbo-obj-cell"><span class="dbo-obj-ico view">◫</span><div class="dbo-obj-main"><span class="dbobj-name">{{ v.name }}</span><span class="dbo-obj-tag view">VIEW</span></div></div></td>
                    <td class="dbo-comment">{{ v.comment || '—' }}</td>
                    <td class="dbobj-actions dbo-actions" @click.stop>
                      <button class="btn btn-primary btn-sm dbo-btn-open" @click="openTable(activeDbObj.db, v.name)">打开</button>
                    </td>
                  </tr>
                  <tr v-if="!filteredDbViews(activeDbObj).length">
                    <td colspan="4" class="dbobj-empty">{{ activeDbObj.search ? '没有匹配的视图' : '这个库还没有视图' }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
          </template>

          <template v-else>
            <div v-if="!filteredDbQueries(activeDbObj).length" class="dbobj-empty-box">
              <div>{{ activeDbObj.search ? '没有匹配的查询' : '这个库还没有保存的查询' }}</div>
              <button class="btn btn-primary btn-sm" @click="newQuery(activeDbObj.db)">＋ 新建查询</button>
            </div>
            <div v-else class="grid-scroll">
              <table class="data-table dbobj-table dbo-table">
                <thead>
                  <tr>
                    <th class="row-idx">#</th>
                    <th>查询名称 / SQL</th>
                    <th style="width: 170px">修改日期</th>
                    <th style="width: 200px">操作</th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="(sq, i) in filteredDbQueries(activeDbObj)"
                    :key="sq.id"
                    :class="{ 'row-sel': treeSel === 'row:q:' + sq.id }"
                    @click="selectTreeNode('row:q:' + sq.id, activeDbObj.db)"
                    @dblclick="openSavedQuery(sq)"
                    @contextmenu.prevent.stop="savedQueryCtx($event, sq)"
                  >
                    <td class="row-idx">{{ i + 1 }}</td>
                    <td>
                      <div class="dbo-obj-cell">
                        <span class="dbo-obj-ico query">⌕</span>
                        <div class="dbo-obj-main">
                          <span class="dbobj-name">{{ sq.name }}</span>
                          <span class="dbobj-sql-hint" :title="sq.sql">{{ (sq.sql || '').replace(/\s+/g, ' ').slice(0, 100) }}</span>
                        </div>
                      </div>
                    </td>
                    <td class="dbobj-num dbo-comment">{{ fmtTime(sq.updatedAt) }}</td>
                    <td class="dbobj-actions dbo-actions" @click.stop>
                      <button class="btn btn-sm dbo-btn-open" @click="openSavedQuery(sq)">打开</button>
                      <button class="btn btn-primary btn-sm dbo-btn-open" @click="openSavedQuery(sq); nextTick(() => runQuery())">运行</button>
                      <button class="btn btn-ghost btn-sm danger" @click="deleteSavedQuery(sq)">删除</button>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </template>

          <div class="grid-foot dbo-foot">
            <span>
              数据库：{{ activeDbObj.db }} ·
              <template v-if="activeDbObj.subTab === 'tables'">共 {{ filteredDbTables(activeDbObj).length }} 张表</template>
              <template v-else-if="activeDbObj.subTab === 'views'">共 {{ filteredDbViews(activeDbObj).length }} 个视图</template>
              <template v-else>共 {{ filteredDbQueries(activeDbObj).length }} 个查询</template>
            </span>
            <span class="hint">单击打开 · 右键更多操作</span>
          </div>
        </div>
      </template>

      <!-- design tabs：始终保持挂载，切换页签不丢失未保存的设计 -->
      <TableDesign
        v-for="d in designTabs"
        :key="d.key"
        v-show="activeDesign && activeDesign.key === d.key"
        :active="!!activeDesign && activeDesign.key === d.key"
        :conn-id="connId"
        :database="d.db"
        :table="d.table"
        @dirty="d.dirty = $event"
        @saved="onDesignSaved"
        @created="onDesignCreated(d, $event)"
      />
    </section>
  </div>

  <input ref="scriptInput" type="file" accept=".sql,.txt" style="display: none" @change="onScriptFile" />

  <MysqlAdminPanel
    v-if="adminPanel"
    :conn-id="connId"
    :database="adminDb"
    :table="adminPanel.table"
    :initial-tab="adminPanel.tab"
    @close="adminPanel = null"
    @refresh="refreshSchema"
  />
  <QueryChartModal v-if="chartModal" :result="chartModal" :table-name="tableNameForChart" @close="chartModal = null" />
  <MysqlSmartModal
    v-if="smartModal"
    :conn-id="connId"
    :database="(activeQuery && activeQuery.db) || selectedDb || ''"
    :current-sql="(activeQuery && activeQuery.sql) || ''"
    :initial-tab="smartModal.tab"
    @close="smartModal = null"
    @insert="insertSmartSql"
  />

  <!-- 新建数据库 -->
  <div v-if="dbModal" class="modal-mask" @click.self="dbModal = null">
    <div class="modal" style="width: 540px">
      <div class="modal-head">
        <h3>新建数据库</h3>
        <button class="btn btn-ghost btn-sm" @click="dbModal = null">✕</button>
      </div>
      <div class="modal-body" style="gap: 0; padding: 0">
        <div class="sub-tabs" style="padding: 10px 16px 0">
          <button class="sub-tab" :class="{ active: dbModal.tab === 'general' }" @click="dbModal.tab = 'general'">常规</button>
          <button class="sub-tab" :class="{ active: dbModal.tab === 'sql' }" @click="dbModal.tab = 'sql'">SQL 预览</button>
        </div>
        <div v-if="dbModal.loading" class="loading-inline" style="padding: 36px; justify-content: center"><span class="spin"></span><span>加载字符集列表…</span></div>
        <template v-else-if="dbModal.tab === 'general'">
          <div class="dbm-form">
            <label>数据库名称：</label>
            <input v-model.trim="dbModal.name" class="input mono dbm-name" placeholder="例如 my_database" @keydown.enter="submitCreateDb" />
            <label>字符集：</label>
            <DropSelect :model-value="dbModal.charset" :options="dbModal.charsets.map((c) => c.name)" @update:model-value="onDbCharsetChange" />
            <label>排序规则：</label>
            <DropSelect v-model="dbModal.collation" :options="dbModalCollations" mono />
          </div>
        </template>
        <div v-else class="dbm-sql">
          <pre class="dbm-sql-pre">{{ dbCreateSql }}</pre>
        </div>
        <div v-if="dbModal.error" class="err-box" style="margin: 0 16px 12px">{{ dbModal.error }}</div>
      </div>
      <div class="modal-foot">
        <button class="btn" @click="dbModal = null">取消</button>
        <button class="btn btn-primary" :class="{ loading: dbModal.saving }" :disabled="dbModal.saving || dbModal.loading" @click="submitCreateDb"><span v-if="dbModal.saving" class="spin sm on-accent"></span>{{ dbModal.saving ? '创建中…' : '确定' }}</button>
      </div>
    </div>
  </div>

  <!-- 单元格编辑器 -->
  <div v-if="cellEditor" class="modal-mask" @click.self="cellEditor = null">
    <div class="modal" style="width: 640px">
      <div class="modal-head">
        <h3>单元格编辑器 <span class="hint" style="font-weight: 400; font-size: 12px">· {{ cellEditor.col }}</span></h3>
        <button class="btn btn-ghost btn-sm" @click="cellEditor = null">✕</button>
      </div>
      <div class="modal-body" style="gap: 8px">
        <label class="hint" style="display: inline-flex; align-items: center; gap: 6px; color: var(--text)">
          <input type="checkbox" v-model="cellEditor.isNull" :disabled="!cellEditor.editable" /> 设为 NULL
        </label>
        <div class="ce-tools">
          <span class="hint">{{ cellEditor.type || '文本' }}</span>
          <button type="button" class="btn btn-sm" @click="cellEditorPreview('json')">格式化 JSON</button>
          <button type="button" class="btn btn-sm" @click="cellEditorPreview('hex')">HEX</button>
          <button type="button" class="btn btn-sm" @click="cellEditorPreview('base64')">Base64</button>
          <button v-if="cellEditorPreview" type="button" class="btn btn-ghost btn-sm" @click="cellEditor.preview = ''; cellEditor.previewMode = ''">关闭预览</button>
          <span class="flex1"></span>
          <button type="button" class="btn btn-ghost btn-sm" @click="copyText(String(cellEditor.value || ''), '单元格内容')">复制</button>
        </div>
        <img v-if="cellEditorIsImage()" :src="cellEditor.value" class="ce-image-preview" alt="图片预览" />
        <textarea
          class="input td-textarea"
          style="height: 220px; padding: 8px 10px; font-family: var(--mono); font-size: 12.5px; resize: vertical; line-height: 1.6"
          :value="cellEditor.value"
          :disabled="cellEditor.isNull || !cellEditor.editable"
          @input="cellEditor.value = $event.target.value"
        ></textarea>
        <div v-if="cellEditor.preview" class="ce-preview-box">
          <div class="hint">{{ cellEditor.previewMode === 'json' ? 'JSON 格式化预览' : cellEditor.previewMode === 'hex' ? 'HEX 十六进制' : 'Base64 编码' }}</div>
          <pre class="ce-preview-pre mono">{{ cellEditor.preview }}</pre>
          <button type="button" class="btn btn-sm" @click="copyText(cellEditor.preview, '预览内容')">复制预览结果</button>
        </div>
        <div v-if="cellEditor.fk && cellEditor.fk.values && cellEditor.fk.values.length" class="ce-fk-box">
          <div class="hint">外键参考：{{ cellEditor.fk.refTable }}.{{ cellEditor.fk.refColumn }}（点击填入）</div>
          <div class="ce-fk-values">
            <button v-for="v in cellEditor.fk.values.slice(0, 80)" :key="v" type="button" class="ce-fk-chip mono" :class="{ on: String(cellEditor.value) === String(v) }" @click="cellEditor.value = String(v); cellEditor.isNull = false">{{ v }}</button>
          </div>
        </div>
        <div v-if="!cellEditor.editable" class="hint" style="color: var(--warn)">该行已标记删除，或当前对象不支持行内编辑</div>
      </div>
      <div class="modal-foot">
        <button class="btn" @click="cellEditor = null">取消</button>
        <button class="btn btn-primary" :disabled="!cellEditor.editable" @click="applyCellEditor">确定</button>
      </div>
    </div>
  </div>

  <!-- 查询记录 -->
  <div v-if="historyOpen" class="modal-mask" @click.self="historyOpen = false">
    <div class="modal wide">
      <div class="modal-head">
        <h3>查询记录 <span class="hint" style="font-weight: 400; font-size: 12px">· 最近 100 条</span></h3>
        <button class="btn btn-ghost btn-sm" @click="historyOpen = false">✕</button>
      </div>
      <div class="modal-body" style="max-height: 60vh; overflow: auto; gap: 8px">
        <div class="lp-search" style="margin:0 0 2px">
          <input v-model="historyQ" class="input" placeholder="搜索 SQL / 数据库" data-global-search />
        </div>
        <div v-if="!historyFiltered.length" class="hint" style="padding: 10px 0">{{ history.length ? '没有匹配的查询记录' : '还没有执行过查询' }}</div>
        <div v-for="h in historyFiltered" :key="h.id" class="share-item">
          <div class="share-main" style="min-width: 0">
            <div class="name">
              <span class="badge" :class="h.ok ? 'badge-emerald' : 'badge-red'">{{ h.ok ? '成功' : '失败' }}</span>
              <span class="badge badge-gray">{{ h.db || '未指定库' }}</span>
              <span class="hint">{{ fmtTime(h.at) }} · {{ h.elapsedMs }} ms · {{ h.rows }}</span>
            </div>
            <div class="share-sub mono" style="white-space: nowrap; overflow: hidden; text-overflow: ellipsis" :title="h.sql">{{ h.sql }}</div>
          </div>
          <div class="share-actions">
            <button class="btn btn-sm" @click="copyText(h.sql, 'SQL')">复制</button>
            <button class="btn btn-primary btn-sm" @click="openHistory(h)">打开</button>
          </div>
        </div>
      </div>
      <div class="modal-foot">
        <button class="btn btn-sm" @click="clearHistory">清空记录</button>
        <span class="flex1"></span>
        <button class="btn btn-primary" @click="historyOpen = false">完成</button>
      </div>
    </div>
  </div>

  <!-- 保存到 SQL 库 -->
  <div v-if="sqlLibSave.open" class="modal-mask" @click.self="sqlLibSave.open = false">
    <div class="modal" style="width: 620px">
      <div class="modal-head">
        <h3>保存到 SQL 库</h3>
        <button class="btn btn-ghost btn-sm" @click="sqlLibSave.open = false">✕</button>
      </div>
      <div class="modal-body" style="gap: 10px">
        <div v-if="sqlLibSave.targetId" class="sqlsave-mode">
          <label class="sqlsave-radio" :class="{ on: sqlLibSave.mode === 'update' }">
            <input type="radio" value="update" v-model="sqlLibSave.mode" />
            <span>更新原脚本「{{ sqlLibSave.targetName }}」<em>保留历史版本</em></span>
          </label>
          <label class="sqlsave-radio" :class="{ on: sqlLibSave.mode === 'create' }">
            <input type="radio" value="create" v-model="sqlLibSave.mode" />
            <span>另存为新脚本</span>
          </label>
        </div>
        <div class="sqlsave-grid">
          <label>脚本名称</label>
          <input v-model="sqlLibSave.name" class="input" placeholder="例如：查询近 7 天订单金额" @keydown.enter="submitSqlLibSave" />
          <label>分类</label>
          <DropSelect :model-value="sqlLibSave.category" :options="sqlLibSaveCategories" placeholder="选择分类" @update:model-value="onSqlSaveCategory" />
          <label>标签</label>
          <input v-model="sqlLibSave.tagsText" class="input" placeholder="标签，逗号分隔（可选）" />
          <label>描述</label>
          <input v-model="sqlLibSave.description" class="input" placeholder="描述 / 使用说明（可选）" />
        </div>
        <div class="sqlsave-sql-head">
          <span>SQL 内容</span>
          <label v-if="sqlLibSave.selSql && sqlLibSave.selSql !== sqlLibSave.fullSql" class="sqlsave-sel">
            <input type="checkbox" v-model="sqlLibSave.useSel" /> 仅保存选中的 SQL（{{ sqlLibSave.selSql.length }} 字符）
          </label>
          <span v-else class="hint">整个查询（{{ sqlLibSave.fullSql.length }} 字符）</span>
        </div>
        <pre class="sqlsave-sql">{{ sqlLibSaveSql }}</pre>
        <div v-if="sqlLibSave.error" class="err-box">{{ sqlLibSave.error }}</div>
      </div>
      <div class="modal-foot">
        <span class="hint" style="flex: 1">保存后可在「开发 → SQL 库」中分类管理、查看版本并选择连接/数据库直接执行</span>
        <button class="btn" @click="sqlLibSave.open = false">取消</button>
        <button class="btn btn-primary" :disabled="sqlLibSave.saving" @click="submitSqlLibSave">
          {{ sqlLibSave.saving ? '保存中…' : (sqlLibSave.mode === 'update' ? '更新脚本' : '保存到 SQL 库') }}
        </button>
      </div>
    </div>
  </div>

  <!-- 从 SQL 库打开 -->
  <div v-if="sqlLibPickerOpen" class="modal-mask" @click.self="sqlLibPickerOpen = false">
    <div class="modal" style="width: 660px">
      <div class="modal-head">
        <h3>从 SQL 库打开</h3>
        <button class="btn btn-ghost btn-sm" @click="sqlLibPickerOpen = false">✕</button>
      </div>
      <div class="modal-body" style="gap: 10px">
        <input v-model="sqlLibPickerQ" class="input" placeholder="搜索 SQL 名称 / 内容 / 分类 / 标签" />
        <div class="sqlpicker-list">
          <div v-for="sc in sqlLibPickerList" :key="sc.id" class="sqlpicker-item" @click="pickSqlLibScript(sc)">
            <div class="sqlpicker-top"><span class="sqlpicker-name">{{ sc.name }}</span><span class="sql-badge">{{ sc.category || '未分类' }}</span></div>
            <div class="sqlpicker-sql">{{ (sc.sql || '').replace(/\s+/g, ' ').slice(0, 120) || '（空 SQL）' }}</div>
          </div>
          <div v-if="!sqlLibPickerList.length" class="lp-empty">SQL 库暂无脚本，请到「开发 → SQL 库」新建</div>
        </div>
      </div>
      <div class="modal-foot">
        <span class="hint" style="flex: 1">SQL 库脚本不绑定连接与库，打开后可再用查询工具栏切换连接/数据库</span>
        <button class="btn" @click="sqlLibPickerOpen = false">关闭</button>
      </div>
    </div>
  </div>
</template>
