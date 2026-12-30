<script setup>
import { ref, reactive, computed, onMounted, onBeforeUnmount, watch } from 'vue'
import { api } from '../api.js'
import { toast, copyText } from '../ui.js'
import Icon from './Icon.vue'
import DropSelect from './DropSelect.vue'
import { highlightSql } from '../sqlHighlight.js'

const props = defineProps({
  connId: { type: String, required: true },
  database: { type: String, required: true },
  table: { type: String, default: '' },
  active: { type: Boolean, default: false }
})
const emit = defineEmits(['dirty', 'saved', 'created'])

const SUB_TABS = [
  { key: 'fields', label: '字段' },
  { key: 'indexes', label: '索引' },
  { key: 'foreignKeys', label: '外键' },
  { key: 'checks', label: '检查' },
  { key: 'triggers', label: '触发器' },
  { key: 'options', label: '选项' },
  { key: 'comment', label: '注释' },
  { key: 'sql', label: 'SQL 预览' }
]

const MYSQL_TYPES = ['bigint', 'binary', 'bit', 'blob', 'char', 'date', 'datetime', 'decimal', 'double', 'enum', 'float', 'geometry', 'geometrycollection', 'int', 'json', 'linestring', 'longblob', 'longtext', 'mediumblob', 'mediumint', 'mediumtext', 'multilinestring', 'multipoint', 'multipolygon', 'numeric', 'point', 'polygon', 'set', 'smallint', 'text', 'time', 'timestamp', 'tinyblob', 'tinyint', 'tinytext', 'varbinary', 'varchar', 'year']
const NO_LENGTH_TYPES = new Set(['tinytext', 'text', 'mediumtext', 'longtext', 'tinyblob', 'blob', 'mediumblob', 'longblob', 'date', 'json', 'geometry', 'point', 'linestring', 'polygon', 'multipoint', 'multilinestring', 'multipolygon', 'geometrycollection'])
const DECIMAL_TYPES = new Set(['decimal', 'numeric', 'float', 'double', 'real'])
const TEXT_TYPES = new Set(['char', 'varchar', 'tinytext', 'text', 'mediumtext', 'longtext', 'enum', 'set'])
const CHARSETS = ['utf8mb4', 'utf8mb3', 'utf8', 'latin1', 'gbk', 'gb2312', 'ascii', 'binary']
const COLLATIONS = {
  utf8mb4: ['utf8mb4_0900_ai_ci', 'utf8mb4_0900_as_ci', 'utf8mb4_0900_as_cs', 'utf8mb4_general_ci', 'utf8mb4_unicode_ci', 'utf8mb4_bin'],
  utf8mb3: ['utf8mb3_general_ci', 'utf8mb3_unicode_ci', 'utf8mb3_bin'],
  utf8: ['utf8mb3_general_ci', 'utf8mb3_bin'],
  latin1: ['latin1_swedish_ci', 'latin1_general_ci', 'latin1_bin'],
  gbk: ['gbk_chinese_ci', 'gbk_bin'],
  gb2312: ['gb2312_chinese_ci', 'gb2312_bin'],
  ascii: ['ascii_general_ci', 'ascii_bin'],
  binary: ['binary']
}
const FK_RULES = ['', 'RESTRICT', 'CASCADE', 'SET NULL', 'NO ACTION', 'SET DEFAULT']
const ENGINES = ['InnoDB', 'MyISAM', 'MEMORY', 'ARCHIVE', 'CSV', 'BLACKHOLE', 'FEDERATED']
const ROW_FORMATS = ['', 'DYNAMIC', 'FIXED', 'COMPRESSED', 'REDUNDANT', 'COMPACT']

let uid = 0
const nid = () => ++uid
const qid = (s) => '`' + String(s).replace(/`/g, '``') + '`'

const isNew = ref(!props.table)
const tableName = ref(props.table || '')
const loading = ref(true)
const error = ref('')
const saving = ref(false)
const analyzing = ref(false)
const activeTab = ref('fields')
const selField = ref(-1)
const selIndex = ref(-1)
const selFk = ref(-1)
const selCheck = ref(-1)
const triggers = ref([])
const serverInfo = reactive({ version: '', supportsCheck: true, supportsInvisible: true })
const dbs = ref([])
const schemaTables = reactive({})
const schemaColumns = reactive({})
const snapshot = ref('')
const sqlPreview = ref('')
const sqlLoading = ref(false)
const sqlError = ref('')
let sqlTimer = null

const design = reactive({ columns: [], primaryKey: [], indexes: [], foreignKeys: [], checks: [], options: {} })

const curField = computed(() => (selField.value >= 0 ? design.columns[selField.value] || null : null))
const curIndex = computed(() => (selIndex.value >= 0 ? design.indexes[selIndex.value] || null : null))

function defaultOptions() {
  return { engine: 'InnoDB', charset: 'utf8mb4', collation: 'utf8mb4_0900_ai_ci', autoIncrement: '', rowFormat: '', comment: '' }
}

function defaultNewDesign() {
  return {
    columns: [{
      id: nid(), origName: null, _prev: 'id', name: 'id', type: 'bigint', length: '', decimals: '',
      notNull: true, autoIncrement: true, unsigned: false, zerofill: false,
      defaultType: 'NONE', defaultValue: '', onUpdate: '', comment: '',
      charset: '', collation: '', generated: false, genExpr: '', genType: 'VIRTUAL'
    }],
    primaryKey: ['id'],
    indexes: [],
    foreignKeys: [],
    checks: [],
    options: defaultOptions()
  }
}

function normalizeLoaded(d) {
  return {
    columns: (d.columns || []).map((c) => ({
      id: nid(), origName: c.name, _prev: c.name, name: c.name, type: c.type || 'varchar', length: c.length || '', decimals: c.decimals || '',
      notNull: !!c.notNull, autoIncrement: !!c.autoIncrement, unsigned: !!c.unsigned, zerofill: !!c.zerofill,
      defaultType: c.defaultType || 'NONE', defaultValue: c.defaultValue ?? '', onUpdate: c.onUpdate || '', comment: c.comment || '',
      charset: c.charset || '', collation: c.collation || '', generated: !!c.generated, genExpr: c.genExpr || '', genType: c.genType || 'VIRTUAL'
    })),
    primaryKey: [...(d.primaryKey || [])],
    indexes: (d.indexes || []).map((ix) => ({
      id: nid(), name: ix.name, type: ix.type || 'NORMAL', method: ix.method || 'BTREE',
      columns: (ix.columns || []).map((p) => ({ column: p.column, order: p.order || 'ASC', expr: !!p.expr })),
      comment: ix.comment || '', invisible: !!ix.invisible, cardinality: ix.cardinality ?? null
    })),
    foreignKeys: (d.foreignKeys || []).map((fk) => ({
      id: nid(), name: fk.name, columns: [...(fk.columns || [])], refSchema: fk.refSchema || '', refTable: fk.refTable || '',
      refColumns: [...(fk.refColumns || [])], onDelete: fk.onDelete || '', onUpdate: fk.onUpdate || ''
    })),
    checks: (d.checks || []).map((ck) => ({ id: nid(), name: ck.name, expression: ck.expression || '' })),
    options: {
      engine: d.options?.engine || 'InnoDB',
      charset: d.options?.charset || '',
      collation: d.options?.collation || '',
      autoIncrement: d.options?.autoIncrement ?? '',
      rowFormat: (d.options?.rowFormat || '').toUpperCase(),
      comment: d.options?.comment || ''
    }
  }
}

function setDesign(d) {
  design.columns = d.columns
  design.primaryKey = d.primaryKey
  design.indexes = d.indexes
  design.foreignKeys = d.foreignKeys
  design.checks = d.checks
  design.options = d.options
}

function payloadDesign() {
  return {
    columns: design.columns.map((c) => ({
      origName: c.origName, name: c.name, type: c.type, length: c.length, decimals: c.decimals,
      notNull: !!c.notNull, autoIncrement: !!c.autoIncrement, unsigned: !!c.unsigned, zerofill: !!c.zerofill,
      defaultType: c.defaultType, defaultValue: c.defaultValue, onUpdate: c.onUpdate, comment: c.comment,
      charset: c.charset, collation: c.collation, generated: !!c.generated, genExpr: c.genExpr, genType: c.genType
    })),
    primaryKey: [...design.primaryKey],
    indexes: design.indexes.map((ix) => ({
      name: ix.name, type: ix.type, method: ix.method,
      columns: ix.columns.map((p) => ({ column: p.column, order: p.order, expr: !!p.expr })),
      comment: ix.comment, invisible: !!ix.invisible
    })),
    foreignKeys: design.foreignKeys.map((fk) => ({
      name: fk.name, columns: [...fk.columns], refSchema: fk.refSchema, refTable: fk.refTable,
      refColumns: [...fk.refColumns], onDelete: fk.onDelete, onUpdate: fk.onUpdate
    })),
    checks: design.checks.map((ck) => ({ name: ck.name, expression: ck.expression })),
    options: {
      engine: design.options.engine, charset: design.options.charset, collation: design.options.collation,
      autoIncrement: design.options.autoIncrement, rowFormat: design.options.rowFormat, comment: design.options.comment
    }
  }
}

function currentSig() {
  return JSON.stringify({ name: tableName.value, isNew: isNew.value, d: payloadDesign() })
}
function takeSnapshot() {
  snapshot.value = currentSig()
}

const dirty = computed(() => !loading.value && currentSig() !== snapshot.value)
watch(dirty, (v) => emit('dirty', v), { immediate: true })

watch(() => JSON.stringify(payloadDesign()), () => {
  if (activeTab.value !== 'sql' || loading.value) return
  clearTimeout(sqlTimer)
  sqlTimer = setTimeout(() => loadPreview(), 500)
})

// ---------- load ----------
async function loadDbs() {
  if (dbs.value.length) return
  try {
    const res = await api.get(`/api/mysql/databases?connId=${encodeURIComponent(props.connId)}`)
    dbs.value = (res || []).map((x) => x.name)
  } catch (e) {
    dbs.value = [props.database]
  }
}

async function ensureSchemaTables(schema) {
  if (!schema || schemaTables[schema]) return
  try {
    const res = await api.get(`/api/mysql/objects?connId=${encodeURIComponent(props.connId)}&database=${encodeURIComponent(schema)}`)
    schemaTables[schema] = (res.tables || []).map((t) => t.name)
  } catch (e) {
    schemaTables[schema] = []
  }
}

async function ensureSchemaColumns(schema) {
  if (!schema || schemaColumns[schema]) return
  try {
    const res = await api.get(`/api/mysql/columns?connId=${encodeURIComponent(props.connId)}&database=${encodeURIComponent(schema)}`)
    schemaColumns[schema] = res.columns || {}
  } catch (e) {
    schemaColumns[schema] = {}
  }
}

function refTables(schema) {
  return schemaTables[schema] || []
}

function refCols(schema, table) {
  const map = schemaColumns[schema] || {}
  const key = Object.keys(map).find((k) => k.toLowerCase() === String(table || '').toLowerCase())
  return key ? map[key] || [] : []
}

const FK_RULE_OPTIONS = FK_RULES.map((r) => ({ label: r || '（无）', value: r }))
const GEN_TYPE_OPTIONS = [{ label: 'VIRTUAL', value: 'VIRTUAL' }, { label: 'STORED', value: 'STORED' }]
const INDEX_TYPE_OPTIONS = [{ label: 'NORMAL', value: 'NORMAL' }, { label: 'UNIQUE', value: 'UNIQUE' }, { label: 'FULLTEXT', value: 'FULLTEXT' }, { label: 'SPATIAL', value: 'SPATIAL' }]
const INDEX_METHOD_OPTIONS = [{ label: 'BTREE', value: 'BTREE' }, { label: 'HASH', value: 'HASH' }]
const ORDER_OPTIONS = [{ label: 'ASC', value: 'ASC' }, { label: 'DESC', value: 'DESC' }]

function indexColumnOptions(p) {
  const out = []
  if (p.column && !design.columns.some((c) => c.name === p.column)) out.push({ label: p.column + '（不存在）', value: p.column })
  for (const c of design.columns) out.push({ label: c.name || '（未命名字段）', value: c.name })
  return out
}
function fkColumnOptions(fk) {
  const out = []
  if (fk.columns.length > 1 && fk.columns[0]) out.push({ label: fk.columns.join(', ') + '（复合）', value: fk.columns[0] })
  if (fk.columns[0] && !design.columns.some((c) => c.name === fk.columns[0])) out.push({ label: fk.columns[0] + '（不存在）', value: fk.columns[0] })
  for (const c of design.columns) out.push({ label: c.name || '（未命名字段）', value: c.name })
  return out
}
function fkSchemaOptions(fk) {
  const out = (dbs.value || []).map((d) => ({ label: d, value: d }))
  if (fk.refSchema && !(dbs.value || []).includes(fk.refSchema)) out.push({ label: fk.refSchema, value: fk.refSchema })
  return out
}
function fkTableOptions(fk) {
  const out = [{ label: '（未选择）', value: '' }]
  if (fk.refTable && !refTables(fk.refSchema).includes(fk.refTable)) out.push({ label: fk.refTable, value: fk.refTable })
  for (const tb of refTables(fk.refSchema)) out.push({ label: tb, value: tb })
  return out
}
function fkRefColumnOptions(fk) {
  const out = []
  const cols = refCols(fk.refSchema, fk.refTable)
  if (fk.refColumns.length > 1 && fk.refColumns[0]) out.push({ label: fk.refColumns.join(', ') + '（复合）', value: fk.refColumns[0] })
  if (fk.refColumns[0] && !cols.includes(fk.refColumns[0])) out.push({ label: fk.refColumns[0], value: fk.refColumns[0] })
  for (const c of cols) out.push({ label: c, value: c })
  return out
}

async function loadDesign() {
  loading.value = true
  error.value = ''
  try {
    if (isNew.value) {
      setDesign(defaultNewDesign())
      serverInfo.version = ''
      serverInfo.supportsCheck = true
      serverInfo.supportsInvisible = true
      triggers.value = []
    } else {
      const res = await api.get(`/api/mysql/table-design?connId=${encodeURIComponent(props.connId)}&database=${encodeURIComponent(props.database)}&table=${encodeURIComponent(tableName.value)}`)
      serverInfo.version = res.serverVersion || ''
      serverInfo.supportsCheck = !!res.supportsCheck
      serverInfo.supportsInvisible = !!res.supportsInvisible
      triggers.value = res.triggers || []
      setDesign(normalizeLoaded(res.design || {}))
    }
    selField.value = design.columns.length ? 0 : -1
    selIndex.value = -1
    selFk.value = -1
    selCheck.value = -1
    sqlPreview.value = ''
    sqlError.value = ''
    takeSnapshot()
    loadDbs()
    ensureSchemaTables(props.database)
    ensureSchemaColumns(props.database)
    for (const fk of design.foreignKeys) {
      ensureSchemaTables(fk.refSchema)
      ensureSchemaColumns(fk.refSchema)
      ensureSchemaColumns(props.database)
    }
  } catch (e) {
    error.value = e.message
  } finally {
    loading.value = false
  }
}

function charsetOpts() {
  return [{ label: '（表默认）', value: '' }, ...CHARSETS.map((x) => ({ label: x, value: x }))]
}
function collationOpts(c) {
  return [{ label: '（表默认）', value: '' }, ...collationsFor(c).map((x) => ({ label: x, value: x }))]
}
function tableCollationOpts() {
  return [{ label: '（默认）', value: '' }, ...tableCollations().map((x) => ({ label: x, value: x }))]
}
function engineOpts() {
  return ENGINES.map((x) => ({ label: x, value: x }))
}
function rowFormatOpts() {
  return ROW_FORMATS.map((x) => ({ label: x || '（默认）', value: x }))
}
function defaultTypeOpts(c) {
  return [
    { label: '（无）', value: 'NONE' },
    { label: 'NULL', value: 'NULL', disabled: !!c.notNull },
    { label: '自定义', value: 'CUSTOM' },
    { label: 'CURRENT_TIMESTAMP', value: 'CURRENT_TIMESTAMP' }
  ]
}
function onFieldDefaultType(c, v) {
  if (v === 'NULL' && c.notNull) return
  c.defaultType = v
}

// ---------- field helpers ----------
function typeOptions(current) {
  return current && !MYSQL_TYPES.includes(current) ? [current, ...MYSQL_TYPES] : MYSQL_TYPES
}
function hasLength(type) {
  return !!type && !NO_LENGTH_TYPES.has(type)
}
function hasDecimals(type) {
  return DECIMAL_TYPES.has(type)
}
function isTextType(type) {
  return TEXT_TYPES.has(type)
}
function isBinary(c) {
  const v = c.collation || ''
  return v === 'binary' || v.endsWith('_bin')
}
function collationsFor(c) {
  const cs = c.charset || design.options.charset || 'utf8mb4'
  const list = [...(COLLATIONS[cs] || [])]
  if (c.collation && !list.includes(c.collation)) list.unshift(c.collation)
  return list
}
function tableCollations() {
  const cs = design.options.charset || 'utf8mb4'
  const list = [...(COLLATIONS[cs] || [])]
  if (design.options.collation && !list.includes(design.options.collation)) list.unshift(design.options.collation)
  return list
}
function setType(c, v) {
  c.type = v
  onTypeChange(c)
}
function onTypeChange(c) {
  const t = c.type
  if (NO_LENGTH_TYPES.has(t)) {
    c.length = ''
    c.decimals = ''
  } else if (t === 'enum' || t === 'set') {
    if (!/^['"]/.test(c.length || '')) c.length = "'a','b'"
    c.decimals = ''
  } else if (!c.length) {
    if (t === 'varchar') c.length = '255'
    else if (t === 'char') c.length = '32'
    else if (t === 'binary' || t === 'varbinary') c.length = '64'
    else if (t === 'decimal' || t === 'numeric') {
      c.length = '12'
      c.decimals = '2'
    }
  }
  if (!DECIMAL_TYPES.has(t)) c.decimals = ''
  if (!isTextType(t)) {
    c.charset = ''
    c.collation = ''
  }
}
function setNotNull(c, v) {
  c.notNull = v
  if (v && c.defaultType === 'NULL') c.defaultType = 'NONE'
}
function onCharsetChange(c) {
  c.collation = ''
}
function onFieldCharsetChange(c, v) {
  c.charset = v
  onCharsetChange(c)
}
function toggleBinary(c, v) {
  const cs = c.charset || design.options.charset || 'utf8mb4'
  c.collation = v ? (cs === 'binary' ? 'binary' : cs + '_bin') : ''
}
function onGeneratedChange(c) {
  if (c.generated) {
    c.defaultType = 'NONE'
    c.autoIncrement = false
    if (!c.genExpr) c.genExpr = ''
  }
}
function pkOrder(c) {
  const nm = (c.name || '').trim().toLowerCase()
  if (!nm) return 0
  return design.primaryKey.findIndex((p) => p.toLowerCase() === nm) + 1
}
function pkTitle(c) {
  const o = pkOrder(c)
  return o > 0 ? `主键第 ${o} 列（点击取消）` : '点击设为主键'
}
function togglePk(i) {
  const c = design.columns[i]
  if (!c) return
  selField.value = i
  const nm = (c.name || '').trim()
  if (!nm) {
    toast('请先填写字段名', 'info')
    return
  }
  const idx = design.primaryKey.findIndex((p) => p.toLowerCase() === nm.toLowerCase())
  if (idx >= 0) design.primaryKey.splice(idx, 1)
  else design.primaryKey.push(nm)
}
function onFieldNameChange(c) {
  const old = c._prev
  const neu = (c.name || '').trim()
  c._prev = c.name
  if (old === undefined || old === neu || !old) return
  const low = old.toLowerCase()
  design.primaryKey = design.primaryKey.map((p) => (p.toLowerCase() === low ? neu : p)).filter((p) => p)
  for (const ix of design.indexes) {
    for (const p of ix.columns) if (!p.expr && String(p.column).toLowerCase() === low) p.column = neu
  }
  for (const fk of design.foreignKeys) {
    fk.columns = fk.columns.map((x) => (x.toLowerCase() === low ? neu : x))
  }
}
function blankColumn() {
  return {
    id: nid(), origName: null, _prev: '', name: '', type: 'varchar', length: '64', decimals: '',
    notNull: false, autoIncrement: false, unsigned: false, zerofill: false,
    defaultType: 'NULL', defaultValue: '', onUpdate: '', comment: '',
    charset: '', collation: '', generated: false, genExpr: '', genType: 'VIRTUAL'
  }
}
function addField() {
  activeTab.value = 'fields'
  design.columns.push(blankColumn())
  selField.value = design.columns.length - 1
}
function insertField() {
  activeTab.value = 'fields'
  if (selField.value < 0) return addField()
  design.columns.splice(selField.value + 1, 0, blankColumn())
  selField.value += 1
}
function removeField() {
  const i = selField.value
  if (i < 0 || i >= design.columns.length) return
  const nm = (design.columns[i].name || '').trim().toLowerCase()
  design.columns.splice(i, 1)
  if (nm) {
    design.primaryKey = design.primaryKey.filter((p) => p.toLowerCase() !== nm)
    for (const ix of design.indexes) {
      ix.columns = ix.columns.filter((p) => p.expr || String(p.column).toLowerCase() !== nm)
    }
    design.indexes = design.indexes.filter((ix) => ix.columns.length)
    design.foreignKeys = design.foreignKeys.filter((fk) => !fk.columns.some((c) => c.toLowerCase() === nm))
  }
  selField.value = design.columns.length ? Math.min(i, design.columns.length - 1) : -1
}
function moveField(dir) {
  const i = selField.value
  const j = i + dir
  if (i < 0 || j < 0 || j >= design.columns.length) return
  const arr = design.columns
  const tmp = arr[i]
  arr[i] = arr[j]
  arr[j] = tmp
  selField.value = j
}
const curFieldCardinality = computed(() => {
  const f = curField.value
  if (!f) return '—'
  const nm = (f.name || '').trim().toLowerCase()
  if (!nm) return '—'
  const ix = design.indexes.find((x) => x.columns.length && !x.columns[0].expr && String(x.columns[0].column).toLowerCase() === nm)
  return ix && ix.cardinality != null ? String(ix.cardinality) : '—'
})

// ---------- index helpers ----------
function ixColsText(ix) {
  return (ix.columns || []).map((p) => (p.expr ? '(' + p.column + ')' : p.column) + ' ' + (p.order || 'ASC')).join(', ')
}
function addIndex() {
  const col = (design.columns[0] && design.columns[0].name) || 'col'
  let name = 'idx_' + col
  let n = 1
  while (design.indexes.some((x) => x.name.toLowerCase() === name.toLowerCase())) name = 'idx_' + col + '_' + (++n)
  design.indexes.push({
    id: nid(), name, type: 'NORMAL', method: 'BTREE',
    columns: [{ column: col, order: 'ASC', expr: false }], comment: '', invisible: false, cardinality: null
  })
  selIndex.value = design.indexes.length - 1
}
function removeIndex() {
  if (selIndex.value < 0) return
  design.indexes.splice(selIndex.value, 1)
  selIndex.value = design.indexes.length ? Math.min(selIndex.value, design.indexes.length - 1) : -1
}
function addIndexColumn(ix) {
  ix.columns.push({ column: (design.columns[0] && design.columns[0].name) || '', order: 'ASC', expr: false })
}
async function analyze() {
  if (isNew.value || analyzing.value) return
  analyzing.value = true
  try {
    await api.post('/api/mysql/ddl', { connId: props.connId, database: props.database, sql: 'ANALYZE TABLE ' + qid(props.database) + '.' + qid(tableName.value) })
    const res = await api.get(`/api/mysql/table-design?connId=${encodeURIComponent(props.connId)}&database=${encodeURIComponent(props.database)}&table=${encodeURIComponent(tableName.value)}`)
    const map = {}
    for (const ix of (res.design?.indexes || [])) map[ix.name] = ix.cardinality
    for (const ix of design.indexes) {
      if (Object.prototype.hasOwnProperty.call(map, ix.name)) ix.cardinality = map[ix.name]
    }
    toast('索引统计已更新', 'success')
  } catch (e) {
    toast(e.message, 'error')
  } finally {
    analyzing.value = false
  }
}

// ---------- foreign key helpers ----------
function addFk() {
  const local = (design.columns[0] && design.columns[0].name) || ''
  let name = 'fk_' + (local || 'ref')
  let n = 1
  while (design.foreignKeys.some((f) => f.name.toLowerCase() === name.toLowerCase())) name = 'fk_' + (local || 'ref') + '_' + (++n)
  design.foreignKeys.push({
    id: nid(), name, columns: [local], refSchema: props.database, refTable: '', refColumns: [''],
    onDelete: 'RESTRICT', onUpdate: 'RESTRICT'
  })
  selFk.value = design.foreignKeys.length - 1
  ensureSchemaTables(props.database)
  ensureSchemaColumns(props.database)
}
function removeFk() {
  if (selFk.value < 0) return
  design.foreignKeys.splice(selFk.value, 1)
  selFk.value = design.foreignKeys.length ? Math.min(selFk.value, design.foreignKeys.length - 1) : -1
}
function setFkColumn(fk, v) {
  fk.columns = [v]
}
function setFkRefColumn(fk, v) {
  fk.refColumns = [v]
}
function setFkSchema(fk, v) {
  fk.refSchema = v
  fk.refTable = ''
  fk.refColumns = ['']
  ensureSchemaTables(fk.refSchema)
  ensureSchemaColumns(fk.refSchema)
}
async function onFkTableChange(fk, v) {
  fk.refTable = v
  fk.refColumns = ['']
  await ensureSchemaColumns(fk.refSchema)
  const cols = refCols(fk.refSchema, fk.refTable)
  if (cols.length) fk.refColumns = [cols[0]]
}

// ---------- check helpers ----------
function addCheck() {
  let name = 'chk_' + design.checks.length
  let n = design.checks.length
  while (design.checks.some((c) => c.name.toLowerCase() === name.toLowerCase())) name = 'chk_' + (++n)
  design.checks.push({ id: nid(), name, expression: '' })
  selCheck.value = design.checks.length - 1
}
function removeCheck() {
  if (selCheck.value < 0) return
  design.checks.splice(selCheck.value, 1)
  selCheck.value = design.checks.length ? Math.min(selCheck.value, design.checks.length - 1) : -1
}

// ---------- options ----------
function setTableCharset(v) {
  design.options.charset = v
  if (design.options.collation && !(COLLATIONS[v] || []).includes(design.options.collation)) {
    design.options.collation = ''
  }
}

// ---------- SQL preview ----------
async function loadPreview() {
  sqlLoading.value = true
  sqlError.value = ''
  try {
    const res = await api.post('/api/mysql/design-preview', {
      connId: props.connId,
      database: props.database,
      isNew: isNew.value,
      table: tableName.value.trim(),
      design: payloadDesign()
    })
    sqlPreview.value = res.sql || ''
  } catch (e) {
    sqlError.value = e.message
    sqlPreview.value = ''
  } finally {
    sqlLoading.value = false
  }
}

function switchTab(k) {
  activeTab.value = k
  if (k === 'sql') loadPreview()
}

// ---------- save ----------
async function save() {
  if (saving.value || loading.value) return
  error.value = ''
  const name = tableName.value.trim()
  if (isNew.value && !/^[A-Za-z0-9_$]+$/.test(name)) {
    error.value = '表名只能包含字母、数字、下划线和 $'
    return
  }
  if (!design.columns.length) {
    error.value = '至少需要一个字段'
    activeTab.value = 'fields'
    return
  }
  const seen = new Set()
  for (const c of design.columns) {
    const nm = (c.name || '').trim()
    if (!nm) {
      error.value = '字段名不能为空'
      activeTab.value = 'fields'
      return
    }
    if (nm.length > 64) {
      error.value = '字段名过长: ' + nm
      return
    }
    if (seen.has(nm.toLowerCase())) {
      error.value = '字段名重复: ' + nm
      activeTab.value = 'fields'
      return
    }
    seen.add(nm.toLowerCase())
  }
  const idxFirst = new Set()
  for (const ix of design.indexes) {
    if (ix.columns[0] && !ix.columns[0].expr) idxFirst.add(String(ix.columns[0].column).toLowerCase())
  }
  for (const c of design.columns) {
    if (c.autoIncrement) {
      const nm = c.name.trim().toLowerCase()
      if (!design.primaryKey.some((p) => p.toLowerCase() === nm) && !idxFirst.has(nm)) {
        error.value = '自动递增字段 ' + c.name + ' 必须是主键或索引的一部分'
        activeTab.value = 'fields'
        return
      }
    }
  }
  saving.value = true
  try {
    const wasNew = isNew.value
    const res = await api.post('/api/mysql/design-apply', {
      connId: props.connId,
      database: props.database,
      isNew: wasNew,
      table: name,
      design: payloadDesign()
    })
    const applied = (res.statements || []).length > 0
    toast(res.message || '已保存', 'success')
    if (wasNew) {
      isNew.value = false
      emit('created', name)
    }
    if (applied || wasNew) {
      emit('saved', { isNew: wasNew, table: name })
      await loadDesign()
    } else {
      takeSnapshot()
    }
  } catch (e) {
    error.value = e.message
  } finally {
    saving.value = false
  }
}

function onKey(e) {
  if (!props.active) return
  if ((e.ctrlKey || e.metaKey) && (e.key === 's' || e.key === 'S')) {
    e.preventDefault()
    if (!saving.value) save()
  }
}

onMounted(() => {
  window.addEventListener('keydown', onKey)
  loadDesign()
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onKey)
  clearTimeout(sqlTimer)
})
</script>

<template>
  <div class="td-wrap">
    <div class="td-toolbar">
      <button class="td-tb primary" :class="{ loading: saving }" :disabled="saving || loading" title="保存结构（Ctrl+S）" @click="save">
        <span v-if="saving" class="spin sm"></span><Icon v-else name="save" :size="14" /><span>{{ saving ? '保存中…' : '保存' }}</span>
      </button>
      <template v-if="activeTab === 'fields'">
        <span class="td-sep"></span>
        <button class="td-tb" title="在末尾添加字段" @click="addField"><Icon name="plus" :size="14" /><span>添加字段</span></button>
        <button class="td-tb" :disabled="selField < 0" title="在选中字段之后插入字段" @click="insertField"><Icon name="plus" :size="14" /><span>插入字段</span></button>
        <button class="td-tb" :disabled="selField < 0" title="删除选中的字段" @click="removeField"><Icon name="x" :size="14" /><span>删除字段</span></button>
        <button class="td-tb" :disabled="selField < 0" title="将选中的字段设为主键 / 取消主键" @click="togglePk(selField)"><Icon name="key" :size="14" /><span>主键</span></button>
        <button class="td-tb" :disabled="selField <= 0" title="上移选中的字段" @click="moveField(-1)"><span class="td-arrow">↑</span><span>上移</span></button>
        <button class="td-tb" :disabled="selField < 0 || selField >= design.columns.length - 1" title="下移选中的字段" @click="moveField(1)"><span class="td-arrow">↓</span><span>下移</span></button>
      </template>
      <template v-else-if="activeTab === 'indexes'">
        <span class="td-sep"></span>
        <button class="td-tb" @click="addIndex"><Icon name="plus" :size="14" /><span>添加索引</span></button>
        <button class="td-tb" :disabled="selIndex < 0" @click="removeIndex"><Icon name="x" :size="14" /><span>删除索引</span></button>
      </template>
      <template v-else-if="activeTab === 'foreignKeys'">
        <span class="td-sep"></span>
        <button class="td-tb" @click="addFk"><Icon name="plus" :size="14" /><span>添加外键</span></button>
        <button class="td-tb" :disabled="selFk < 0" @click="removeFk"><Icon name="x" :size="14" /><span>删除外键</span></button>
      </template>
      <template v-else-if="activeTab === 'checks'">
        <span class="td-sep"></span>
        <button class="td-tb" :disabled="!serverInfo.supportsCheck" @click="addCheck"><Icon name="plus" :size="14" /><span>添加检查</span></button>
        <button class="td-tb" :disabled="selCheck < 0" @click="removeCheck"><Icon name="x" :size="14" /><span>删除检查</span></button>
      </template>
      <template v-else-if="activeTab === 'triggers'">
        <span class="td-sep"></span>
        <button class="td-tb" title="重新读取触发器" @click="loadDesign"><Icon name="refresh" :size="14" /><span>刷新</span></button>
      </template>
      <span class="flex1"></span>
      <span v-if="isNew" class="td-name-edit">表名 <input v-model.trim="tableName" class="td-input mono" placeholder="new_table" /></span>
      <span v-else class="hint mono">{{ database }}.{{ tableName }}</span>
    </div>

    <div class="td-tabs">
      <button v-for="t in SUB_TABS" :key="t.key" class="td-tab" :class="{ active: activeTab === t.key }" @click="switchTab(t.key)">{{ t.label }}</button>
    </div>

    <div v-if="error" class="err-box td-err">{{ error }}</div>
    <div v-if="loading" class="loading-box" style="flex:1"><span class="spin lg"></span><span>加载表设计…</span><div class="exec-progress"><i></i></div></div>

    <div v-else class="td-main">
      <!-- ============ 字段 ============ -->
      <template v-if="activeTab === 'fields'">
        <div class="td-grid-scroll">
          <table class="td-grid td-fields">
            <thead>
              <tr>
                <th style="width: 36px">#</th>
                <th style="min-width: 150px">名称</th>
                <th style="width: 122px">类型</th>
                <th style="width: 84px">长度</th>
                <th style="width: 66px">小数点</th>
                <th style="width: 78px">不是 null</th>
                <th style="width: 52px">虚拟</th>
                <th style="width: 46px">键</th>
                <th style="min-width: 130px">注释</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(c, i) in design.columns" :key="c.id" :class="{ sel: selField === i }" @click="selField = i">
                <td class="td-idx">{{ i + 1 }}</td>
                <td>
                  <input
                    class="td-cell-input mono"
                    :value="c.name"
                    placeholder="字段名"
                    @focus="c._prev = c.name; selField = i"
                    @input="c.name = $event.target.value"
                    @change="onFieldNameChange(c)"
                  />
                </td>
                <td>
                  <DropSelect size="sm" plain mono :model-value="c.type" :options="typeOptions(c.type)" @update:model-value="(v) => setType(c, v)" />
                </td>
                <td>
                  <input class="td-cell-input mono" v-model.trim="c.length" :disabled="!hasLength(c.type)" placeholder="" />
                </td>
                <td>
                  <input class="td-cell-input mono" v-model.trim="c.decimals" :disabled="!hasDecimals(c.type)" placeholder="" />
                </td>
                <td class="td-center">
                  <input type="checkbox" :checked="c.notNull" @change="setNotNull(c, $event.target.checked)" />
                </td>
                <td class="td-center">
                  <input type="checkbox" :checked="c.generated" @change="c.generated = $event.target.checked; onGeneratedChange(c)" />
                </td>
                <td class="td-center td-keycell" :title="pkTitle(c)" @click.stop="togglePk(i)">
                  <span v-if="pkOrder(c) > 0" class="td-pk"><Icon name="key" :size="12" /><sub>{{ pkOrder(c) }}</sub></span>
                </td>
                <td>
                  <input class="td-cell-input" v-model="c.comment" placeholder="" />
                </td>
              </tr>
              <tr v-if="!design.columns.length">
                <td colspan="9" class="td-empty">点击工具栏「添加字段」新增一列</td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="curField" class="td-bottom">
          <div class="td-props">
            <label>注释</label>
            <input class="td-input" v-model="curField.comment" placeholder="字段注释" />
            <label>默认</label>
            <div class="td-inline">
              <DropSelect :model-value="curField.defaultType" :options="defaultTypeOpts(curField)" :disabled="curField.generated" @update:model-value="(v) => onFieldDefaultType(curField, v)" />
              <input v-if="curField.defaultType === 'CUSTOM'" class="td-input mono" v-model="curField.defaultValue" placeholder="默认值" />
            </div>
            <label>字符集</label>
            <DropSelect :model-value="curField.charset" :options="charsetOpts()" :disabled="!isTextType(curField.type)" mono @update:model-value="(v) => onFieldCharsetChange(curField, v)" />
            <label>排序规则</label>
            <DropSelect :model-value="curField.collation" :options="collationOpts(curField)" :disabled="!isTextType(curField.type)" mono @update:model-value="(v) => (curField.collation = v)" />
            <label>键基数</label>
            <span class="td-ro">{{ curFieldCardinality }}</span>
            <label>二进制</label>
            <label class="td-check">
              <input type="checkbox" :checked="isBinary(curField)" :disabled="!isTextType(curField.type)" @change="toggleBinary(curField, $event.target.checked)" />
              <span>按二进制存储（_bin）</span>
            </label>
            <label>自动递增</label>
            <label class="td-check">
              <input type="checkbox" v-model="curField.autoIncrement" :disabled="curField.generated" />
              <span>AUTO_INCREMENT</span>
            </label>
            <label>无符号</label>
            <label class="td-check">
              <input type="checkbox" v-model="curField.unsigned" :disabled="curField.generated" />
              <span>UNSIGNED</span>
            </label>
            <label>虚拟</label>
            <div class="td-inline td-gen">
              <label class="td-check">
                <input type="checkbox" :checked="curField.generated" @change="curField.generated = $event.target.checked; onGeneratedChange(curField)" />
                <span>生成列</span>
              </label>
              <template v-if="curField.generated">
                <div style="width: 96px; flex-shrink: 0"><DropSelect size="sm" :model-value="curField.genType" :options="GEN_TYPE_OPTIONS" @update:model-value="(v) => (curField.genType = v)" /></div>
                <input class="td-input mono" v-model="curField.genExpr" placeholder="表达式 AS ( … )" />
              </template>
            </div>
          </div>
        </div>
        <div v-else class="td-bottom td-bottom-empty">选择一行字段以编辑默认值、字符集、排序规则等属性</div>
      </template>

      <!-- ============ 索引 ============ -->
      <template v-else-if="activeTab === 'indexes'">
        <div class="td-grid-scroll">
          <table class="td-grid td-indexes">
            <thead>
              <tr>
                <th style="width: 36px">#</th>
                <th style="min-width: 150px">名称</th>
                <th style="min-width: 240px">字段</th>
                <th style="width: 112px">索引类型</th>
                <th style="width: 102px">索引方法</th>
                <th style="min-width: 130px">注释</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(ix, i) in design.indexes" :key="ix.id" :class="{ sel: selIndex === i }" @click="selIndex = i">
                <td class="td-idx">{{ i + 1 }}</td>
                <td><input class="td-cell-input mono" v-model="ix.name" placeholder="索引名" /></td>
                <td><span class="td-ix-cols" :title="ixColsText(ix)">{{ ixColsText(ix) }}</span></td>
                <td>
                  <DropSelect size="sm" plain mono :model-value="ix.type" :options="INDEX_TYPE_OPTIONS" @update:model-value="(v) => (ix.type = v)" />
                </td>
                <td>
                  <DropSelect size="sm" plain mono :model-value="ix.method" :options="INDEX_METHOD_OPTIONS" :disabled="ix.type === 'FULLTEXT' || ix.type === 'SPATIAL'" @update:model-value="(v) => (ix.method = v)" />
                </td>
                <td><input class="td-cell-input" v-model="ix.comment" /></td>
              </tr>
              <tr v-if="!design.indexes.length">
                <td colspan="6" class="td-empty">点击工具栏「添加索引」新增索引</td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="curIndex" class="td-bottom td-bottom-split">
          <div class="td-idx-col">
            <div class="td-col-title">字段（按索引顺序）</div>
            <div v-for="(p, pi) in curIndex.columns" :key="pi" class="td-idx-field-row">
              <div v-if="!p.expr" style="flex: 1; min-width: 0"><DropSelect size="sm" mono :model-value="p.column" :options="indexColumnOptions(p)" placeholder="选择字段" @update:model-value="(v) => (p.column = v)" /></div>
              <input v-else class="td-input mono" v-model="p.column" placeholder="表达式" />
              <div style="width: 76px; flex-shrink: 0"><DropSelect size="sm" mono :model-value="p.order" :options="ORDER_OPTIONS" @update:model-value="(v) => (p.order = v)" /></div>
              <button class="btn btn-ghost btn-sm icon-only" title="移除该字段" @click="curIndex.columns.splice(pi, 1)"><Icon name="x" :size="12" /></button>
            </div>
            <button class="btn btn-sm" style="align-self: flex-start" @click="addIndexColumn(curIndex)">＋ 添加字段</button>
          </div>
          <div class="td-props td-props-2">
            <label>基数</label>
            <span class="td-ro">{{ curIndex.cardinality != null ? curIndex.cardinality : '—' }}</span>
            <label>不可视</label>
            <label class="td-check">
              <input type="checkbox" v-model="curIndex.invisible" :disabled="!serverInfo.supportsInvisible" />
              <span>INVISIBLE</span>
            </label>
            <label>已封装</label>
            <span class="td-ro">—</span>
            <label>块大小</label>
            <span class="td-ro">0</span>
            <label>分析</label>
            <button class="btn btn-sm" :class="{ loading: analyzing }" :disabled="isNew || analyzing" title="执行 ANALYZE TABLE 更新索引统计" @click="analyze"><span v-if="analyzing" class="spin sm"></span>{{ analyzing ? '分析中…' : '分析' }}</button>
          </div>
        </div>
        <div v-else class="td-bottom td-bottom-empty">选择一行索引以编辑字段顺序、可见性等属性</div>
      </template>

      <!-- ============ 外键 ============ -->
      <template v-else-if="activeTab === 'foreignKeys'">
        <div class="td-grid-scroll">
          <table class="td-grid td-fks">
            <thead>
              <tr>
                <th style="width: 36px">#</th>
                <th style="min-width: 140px">名称</th>
                <th style="min-width: 140px">字段</th>
                <th style="width: 140px">被引用的模式</th>
                <th style="min-width: 140px">被引用的表</th>
                <th style="min-width: 140px">被引用的字段</th>
                <th style="width: 112px">删除时</th>
                <th style="width: 112px">更新时</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(fk, i) in design.foreignKeys" :key="fk.id" :class="{ sel: selFk === i }" @click="selFk = i">
                <td class="td-idx">{{ i + 1 }}</td>
                <td><input class="td-cell-input mono" v-model="fk.name" placeholder="fk_name" /></td>
                <td>
                  <DropSelect size="sm" plain mono :model-value="fk.columns[0]" :options="fkColumnOptions(fk)" placeholder="选择字段" @update:model-value="(v) => setFkColumn(fk, v)" />
                </td>
                <td>
                  <DropSelect size="sm" plain mono :model-value="fk.refSchema" :options="fkSchemaOptions(fk)" placeholder="选择模式" @update:model-value="(v) => setFkSchema(fk, v)" />
                </td>
                <td>
                  <DropSelect size="sm" plain mono :model-value="fk.refTable" :options="fkTableOptions(fk)" placeholder="选择表" @update:model-value="(v) => onFkTableChange(fk, v)" />
                </td>
                <td>
                  <DropSelect size="sm" plain mono :model-value="fk.refColumns[0]" :options="fkRefColumnOptions(fk)" placeholder="选择字段" @update:model-value="(v) => setFkRefColumn(fk, v)" />
                </td>
                <td>
                  <DropSelect size="sm" plain :model-value="fk.onDelete" :options="FK_RULE_OPTIONS" @update:model-value="(v) => (fk.onDelete = v)" />
                </td>
                <td>
                  <DropSelect size="sm" plain :model-value="fk.onUpdate" :options="FK_RULE_OPTIONS" @update:model-value="(v) => (fk.onUpdate = v)" />
                </td>
              </tr>
              <tr v-if="!design.foreignKeys.length">
                <td colspan="8" class="td-empty">点击工具栏「添加外键」新增外键</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="td-bottom td-bottom-empty">外键在保存时以 ALTER TABLE / CREATE TABLE 语句生成；复合外键会保留原有字段组合，切换字段后变为单列外键。</div>
      </template>

      <!-- ============ 检查 ============ -->
      <template v-else-if="activeTab === 'checks'">
        <div v-if="!serverInfo.supportsCheck" class="td-note-box">当前 MySQL 版本（{{ serverInfo.version || '未知' }}）不支持 CHECK 约束，需要 MySQL 8.0.16 及以上。</div>
        <div class="td-grid-scroll">
          <table class="td-grid td-checks">
            <thead>
              <tr>
                <th style="width: 36px">#</th>
                <th style="min-width: 170px">名称</th>
                <th>表达式</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(ck, i) in design.checks" :key="ck.id" :class="{ sel: selCheck === i }" @click="selCheck = i">
                <td class="td-idx">{{ i + 1 }}</td>
                <td><input class="td-cell-input mono" v-model="ck.name" placeholder="chk_name" /></td>
                <td><input class="td-cell-input mono" v-model="ck.expression" placeholder="例如 price > 0" /></td>
              </tr>
              <tr v-if="!design.checks.length">
                <td colspan="3" class="td-empty">没有检查约束（CHECK）</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="td-bottom td-bottom-empty">CHECK 约束为 MySQL 8.0.16+ 特性；表达式填写括号内的条件，例如 price &gt; 0 AND stock &gt;= 0。</div>
      </template>

      <!-- ============ 触发器 ============ -->
      <template v-else-if="activeTab === 'triggers'">
        <div class="td-grid-scroll">
          <table class="td-grid td-triggers">
            <thead>
              <tr>
                <th style="width: 36px">#</th>
                <th style="min-width: 160px">名称</th>
                <th style="width: 90px">时机</th>
                <th style="width: 90px">事件</th>
                <th>语句</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(tg, i) in triggers" :key="tg.name">
                <td class="td-idx">{{ i + 1 }}</td>
                <td><span class="td-ix-cols" :title="tg.name">{{ tg.name }}</span></td>
                <td><span class="td-ix-cols">{{ tg.timing }}</span></td>
                <td><span class="td-ix-cols">{{ tg.event }}</span></td>
                <td><span class="td-ix-cols" :title="tg.statement">{{ tg.statement }}</span></td>
              </tr>
              <tr v-if="!triggers.length">
                <td colspan="5" class="td-empty">该表没有触发器</td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="td-bottom td-bottom-empty">触发器当前为只读展示；新建 / 修改 / 删除触发器将在后续版本支持。</div>
      </template>

      <!-- ============ 选项 ============ -->
      <template v-else-if="activeTab === 'options'">
        <div class="td-grid-scroll td-options">
          <div class="td-props td-props-opt">
            <label>引擎</label>
            <DropSelect :model-value="design.options.engine" :options="engineOpts()" @update:model-value="(v) => (design.options.engine = v)" />
            <label>自动递增</label>
            <input class="td-input mono" v-model.trim="design.options.autoIncrement" placeholder="（不修改）" />
            <label>字符集</label>
            <DropSelect :model-value="design.options.charset" :options="CHARSETS" @update:model-value="setTableCharset" />
            <label>排序规则</label>
            <DropSelect :model-value="design.options.collation" :options="tableCollationOpts()" mono @update:model-value="(v) => (design.options.collation = v)" />
            <label>行格式</label>
            <DropSelect :model-value="design.options.rowFormat" :options="rowFormatOpts()" @update:model-value="(v) => (design.options.rowFormat = v)" />
            <label>注释</label>
            <input class="td-input" v-model="design.options.comment" placeholder="表注释" />
          </div>
          <div class="td-note-box" style="margin: 12px 0 0; max-width: 620px">
            引擎 / 字符集 / 排序规则 / 行格式等选项会在保存时生成 ALTER TABLE 子句；新表在「SQL 预览」中可查看完整的 CREATE TABLE 语句。
          </div>
        </div>
      </template>

      <!-- ============ 注释 ============ -->
      <template v-else-if="activeTab === 'comment'">
        <div class="td-comment-box">
          <div class="td-col-title">表注释</div>
          <textarea class="td-textarea" v-model="design.options.comment" placeholder="填写表注释（保存在表选项 COMMENT 中）"></textarea>
        </div>
      </template>

      <!-- ============ SQL 预览 ============ -->
      <template v-else-if="activeTab === 'sql'">
        <div class="td-sql">
          <div class="td-sql-bar">
            <button class="btn btn-sm" :class="{ loading: sqlLoading }" :disabled="sqlLoading" @click="loadPreview"><span v-if="sqlLoading" class="spin sm"></span><Icon v-else name="refresh" :size="12" /><span>重新生成</span></button>
            <button class="btn btn-sm" :disabled="!sqlPreview" @click="copyText(sqlPreview, 'SQL')"><Icon name="copy" :size="12" /><span>复制</span></button>
            <span class="hint">预览保存时将执行的 SQL（不执行）</span>
          </div>
          <div v-if="sqlError" class="err-box">{{ sqlError }}</div>
          <div v-else-if="sqlLoading" class="loading-box"><span class="spin lg"></span><span>正在生成 SQL 预览…</span><div class="exec-progress"><i></i></div></div>
          <pre v-else class="td-sql-pre sql-code-hl"><code v-html="highlightSql(sqlPreview || '-- 没有需要执行的变更')"></code></pre>
        </div>
      </template>
    </div>

    <div v-if="saving" class="exec-overlay">
      <div class="exec-card">
        <span class="spin lg"></span>
        <div class="exec-text">
          <strong>正在执行结构变更 SQL…</strong>
          <span class="hint">保存完成后自动刷新表结构</span>
          <div class="exec-progress"><i></i></div>
        </div>
      </div>
    </div>
    <div class="td-status">
      <span>字段数: {{ design.columns.length }}</span>
      <span>索引数: {{ design.indexes.length }}</span>
      <span>外键数: {{ design.foreignKeys.length }}</span>
      <span v-if="activeTab === 'checks' || design.checks.length">检查数: {{ design.checks.length }}</span>
      <span class="flex1"></span>
      <span v-if="dirty" class="td-dirty">● 有未保存的修改</span>
      <span v-else-if="!isNew">已保存</span>
    </div>
  </div>
</template>
