<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api } from '../api.js'
import { store, loadConnections, findConn, openModal, openCtx, markStatus, createConnGroup, moveConnToGroup } from '../store.js'
import { toast, TYPE_META, copyText, askConfirm, askText } from '../ui.js'
import MysqlWorkbench from '../components/MysqlWorkbench.vue'
import RedisWorkbench from '../components/RedisWorkbench.vue'
import SqlLibrary from '../components/SqlLibrary.vue'
import PanelResizer from '../components/PanelResizer.vue'
import DropSelect from '../components/DropSelect.vue'
import { usePanelWidth } from '../resize.js'
import { sqlLib, loadSqlLib, newSqlScript } from '../sqlLib.js'
import { sqlAudit, loadSqlAudit, clearSqlAudit, auditSourceOptions, filterAuditItems, AUDIT_STATUS_OPTIONS, auditSqlText, exportAuditCsv, exportAuditJson } from '../sqlAudit.js'

const listW = usePanelWidth('dev-list', 300, 220, 600)
const auditW = usePanelWidth('sql-audit-side', 340, 180, 640)

// audit sidebar can be folded into a slim icon rail (like 云笔记 toolbox) to give the workbench room
const AUDIT_COLLAPSED_KEY = 'ops_audit_collapsed'
const auditCollapsed = ref((() => {
  try { return localStorage.getItem(AUDIT_COLLAPSED_KEY) === '1' } catch (e) { return false }
})())
function setAuditCollapsed(v) {
  auditCollapsed.value = !!v
  try { localStorage.setItem(AUDIT_COLLAPSED_KEY, v ? '1' : '0') } catch (e) { /* ignore */ }
}

// ---------- connection sidebar (left sidebar on 开发 page, collapsible to a slim rail) ----------
const connSideW = usePanelWidth('dev-conn-side', 268, 180, 480)
const CONN_SIDE_COLLAPSED_KEY = 'ops_dev_conn_collapsed'
const connSideCollapsed = ref((() => {
  try { return localStorage.getItem(CONN_SIDE_COLLAPSED_KEY) === '1' } catch (e) { return false }
})())
function setConnSideCollapsed(v) {
  connSideCollapsed.value = !!v
  try { localStorage.setItem(CONN_SIDE_COLLAPSED_KEY, v ? '1' : '0') } catch (e) { /* ignore */ }
}

const connSearchQ = computed(() => (store.dbSearch || '').trim().toLowerCase())
const connSideList = computed(() => dbConns.value.filter((c) => !connSearchQ.value || (c.name + ' ' + c.host + ' ' + c.type + ' ' + c.port).toLowerCase().includes(connSearchQ.value)))

// folder collapse state shared with 首页「我的连接」
const GROUPS_COLLAPSE_KEY = 'ops_conn_group_collapsed'
const collapsedGroups = ref((() => {
  try {
    const arr = JSON.parse(localStorage.getItem(GROUPS_COLLAPSE_KEY) || '[]')
    return Array.isArray(arr) ? arr : []
  } catch (e) { return [] }
})())
function persistCollapsedGroups() {
  try { localStorage.setItem(GROUPS_COLLAPSE_KEY, JSON.stringify(collapsedGroups.value)) } catch (e) { /* ignore */ }
}
function isConnGroupCollapsed(key) {
  return !connSearchQ.value && collapsedGroups.value.includes(key)
}
function toggleConnGroup(key) {
  const i = collapsedGroups.value.indexOf(key)
  if (i >= 0) collapsedGroups.value.splice(i, 1)
  else collapsedGroups.value.push(key)
  persistCollapsedGroups()
}

const devGrouped = computed(() => {
  const groups = store.connGroups || []
  const sortConns = (arr) => arr.slice().sort((a, b) => (Number(isOpened(b.id)) - Number(isOpened(a.id))) || String(a.name || '').localeCompare(String(b.name || ''), 'zh-Hans-CN'))
  if (!groups.length) {
    return [{ key: '__all__', name: '', custom: false, items: sortConns(connSideList.value) }]
  }
  const gids = new Set(groups.map((g) => g.id))
  const out = groups
    .map((g) => ({ key: g.id, name: g.name, custom: true, items: sortConns(connSideList.value.filter((c) => c.groupId === g.id)) }))
    .filter((g) => g.items.length)
  const rest = sortConns(connSideList.value.filter((c) => !c.groupId || !gids.has(c.groupId)))
  if (rest.length) out.push({ key: '__ungrouped__', name: '未分组', custom: false, items: rest })
  return out
})

async function moveConnGroup(c, gid) {
  if ((c.groupId || '') === (gid || '')) return
  try {
    await moveConnToGroup(c.id, gid || '')
    const gn = gid ? ((store.connGroups || []).find((g) => g.id === gid)?.name || '分组') : '未分组'
    toast(`已将「${c.name}」移动到「${gn}」`, 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

async function moveConnNewGroup(c) {
  const name = await askText('新建分组并移入', '', '分组名称，如 生产环境 / 测试库')
  const n = String(name || '').trim()
  if (!n) return
  try {
    const g = await createConnGroup(n)
    await moveConnToGroup(c.id, g.id)
    toast(`已创建分组「${g.name}」并移入「${c.name}」`, 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

const connecting = ref(false)

const dbConns = computed(() => store.connections.filter((c) => c.type === 'MYSQL' || c.type === 'REDIS'))
const filtered = computed(() => {
  const q = store.dbSearch.trim().toLowerCase()
  return dbConns.value.filter((c) => !q || (c.name + ' ' + c.host + ' ' + c.type + ' ' + c.port).toLowerCase().includes(q))
})
const selected = computed(() => findConn(store.selectedDb))
const connById = (id) => findConn(id)
const isOpened = (id) => (store.devTabs || []).includes(id)

function selectDb(c) {
  store.selectedDb = c.id
  if (isOpened(c.id)) activateTab(c.id)
}

function activateTab(id) {
  const c = findConn(id)
  if (!c) return
  store.devConn = id
  store.devSub = c.type === 'REDIS' ? 'redis' : 'mysql'
  store.selectedDb = id
}

function connect(connId) {
  const c = connId ? findConn(connId) : selected.value
  if (!c) return
  connecting.value = true
  if (!store.devTabs.includes(c.id)) store.devTabs.push(c.id)
  activateTab(c.id)
  markStatus(c.id, 'ok')
  connecting.value = false
}

function closeConnTab(id) {
  const i = store.devTabs.indexOf(id)
  if (i < 0) return
  store.devTabs.splice(i, 1)
  if (store.devConn === id) {
    const next = store.devTabs[Math.max(0, i - 1)] || null
    if (next) activateTab(next)
    else {
      store.devConn = null
      store.devSub = null
    }
  }
}

function disconnect() {
  closeConnTab(store.devConn)
}

function testConn(c) {
  api.post(`/api/connections/${c.id}/test`)
    .then((res) => { markStatus(c.id, 'ok'); toast(res.message || '连接成功', 'success') })
    .catch((e) => { markStatus(c.id, 'fail'); toast(e.message, 'error', 5000) })
}

function dbCtx(ev, c) {
  const cur = c.groupId || ''
  const moves = (store.connGroups || []).map((g) => ({
    label: (cur === g.id ? '✓ ' : '') + g.name,
    action: () => moveConnGroup(c, g.id),
    disabled: cur === g.id
  }))
  moves.push({ label: (cur === '' ? '✓ ' : '') + '未分组', action: () => moveConnGroup(c, ''), disabled: cur === '' })
  moves.push({ label: '新建分组并移入…', icon: '＋', action: () => moveConnNewGroup(c) })
  openCtx(ev, [
    { label: c.type === 'REDIS' ? '打开 Redis' : '打开工作台', icon: '▶', cls: 'load', action: () => connect(c.id) },
    { label: '测试连接', icon: '✓', action: () => testConn(c) },
    { label: '分享', icon: '↗', action: () => openModal({ type: 'share', connId: c.id }) },
    { label: '编辑', icon: '✎', action: () => openModal({ type: 'conn-edit', connId: c.id }) },
    { label: '移动到分组', icon: '▣', submenu: moves },
    { sep: true },
    { label: '复制地址', icon: '⎘', action: () => copyText(c.host + ':' + c.port, '地址') },
    { label: '删除', icon: '✕', cls: 'danger', action: async () => {
      if (!(await askConfirm(`确定删除连接「${c.name}」吗？`, '删除连接'))) return
      try {
        await api.del(`/api/connections/${c.id}`)
        closeConnTab(c.id)
        await loadConnections()
        toast('连接已删除', 'success')
      } catch (e) { toast(e.message, 'error') }
    } }
  ])
}

// ---------- SQL 库 sidebar (global scripts, not bound to any connection/database) ----------
const localSavedCount = ref(0)

const sqlCategories = computed(() => {
  const counts = {}
  for (const sc of (sqlLib.scripts || [])) {
    const c = sc.category || '未分类'
    counts[c] = (counts[c] || 0) + 1
  }
  const names = []
  for (const c of (sqlLib.categories || [])) if (!names.includes(c)) names.push(c)
  for (const c of Object.keys(counts)) if (!names.includes(c)) names.push(c)
  return names.map((name) => ({ name, count: counts[name] || 0 }))
})

const sqlFiltered = computed(() => {
  const q = (sqlLib.q || '').trim().toLowerCase()
  const cat = sqlLib.category || 'all'
  return (sqlLib.scripts || []).filter((sc) => {
    if (cat !== 'all' && (sc.category || '未分类') !== cat) return false
    if (!q) return true
    return ((sc.name || '') + ' ' + (sc.description || '') + ' ' + (sc.sql || '') + ' ' + (sc.tags || []).join(' ')).toLowerCase().includes(q)
  })
})

function refreshLocalSaved() {
  let n = 0
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i)
      if (k && k.startsWith('ops_saved_queries_')) {
        const arr = JSON.parse(localStorage.getItem(k) || '[]')
        if (Array.isArray(arr)) n += arr.length
      }
    }
  } catch (e) { /* ignore */ }
  localSavedCount.value = n
}

async function importLocalSaved() {
  const items = []
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const k = localStorage.key(i)
      if (k && k.startsWith('ops_saved_queries_')) {
        const arr = JSON.parse(localStorage.getItem(k) || '[]')
        if (Array.isArray(arr)) {
          for (const q of arr) {
            if (q && (q.sql || '').trim()) {
              items.push({ name: q.name || '未命名查询', sql: q.sql, db: q.db || '', updatedAt: q.updatedAt || q.createdAt || Date.now() })
            }
          }
        }
      }
    }
  } catch (e) { /* ignore */ }
  if (!items.length) {
    toast('没有可导入的已保存查询', 'info')
    return
  }
  if (!(await askConfirm(`发现 ${items.length} 条本机按连接保存的查询，导入到 SQL 库（分类：取数 SQL）吗？`, '导入已保存查询'))) return
  try {
    const res = await api.post('/api/sql-library/import', { items })
    toast(`已导入 ${res.imported || 0} 条查询到 SQL 库`, 'success')
    await loadSqlLib(true)
    refreshLocalSaved()
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

// ---------- SQL audit sidebar ----------
let auditPoll = null

function startAuditPoll() {
  stopAuditPoll()
  auditPoll = setInterval(() => {
    if (store.devLeftTab === 'audit') loadSqlAudit(true)
  }, 2500)
}

function stopAuditPoll() {
  if (auditPoll) {
    clearInterval(auditPoll)
    auditPoll = null
  }
}

const auditSourceOpts = computed(() => auditSourceOptions(sqlAudit.items))
const auditFiltered = computed(() => filterAuditItems(sqlAudit.items, sqlAudit.q, sqlAudit.source, sqlAudit.status))

function auditTime(ms) {
  if (!ms) return ''
  const d = new Date(Number(ms))
  const p = (x) => String(x).padStart(2, '0')
  const now = new Date()
  const hms = p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds())
  if (d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth() && d.getDate() === now.getDate()) return hms
  return p(d.getMonth() + 1) + '-' + p(d.getDate()) + ' ' + hms
}

function auditTimeFull(ms) {
  if (!ms) return '-'
  const d = new Date(Number(ms))
  const p = (x) => String(x).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

const selectedAudit = computed(() => sqlAudit.selected || null)
const showAuditDetail = computed(() => store.devLeftTab === 'audit' && !!selectedAudit.value)

function selectAuditItem(rec) {
  sqlAudit.selected = rec
}

function canOpenAuditInQuery(rec) {
  if (!rec || !rec.sql) return false
  const c = findConn(rec.connId)
  return !!(c && c.type === 'MYSQL')
}

function openAuditInQuery(rec) {
  const c = rec ? findConn(rec.connId) : null
  if (!c) {
    toast('对应连接已不存在，无法在查询中打开', 'info')
    return
  }
  if (c.type !== 'MYSQL') {
    toast('仅支持在 MySQL 查询中打开', 'info')
    return
  }
  if (!(store.devTabs || []).includes(c.id)) store.devTabs.push(c.id)
  activateTab(c.id)
  sqlAudit.selected = null
  store.devLeftTab = 'conn'
  sqlLib.pendingQuery = {
    connId: c.id,
    db: rec.database || '',
    sql: rec.sql || '',
    title: '审计 · ' + (rec.source || 'SQL'),
    scriptId: '',
    nonce: Date.now()
  }
}

function exportAuditCsvFile() {
  if (!auditFiltered.value.length) {
    toast('当前没有可导出的审计记录', 'info')
    return
  }
  const r = exportAuditCsv(auditFiltered.value, sqlAudit.mask)
  toast(`已导出 ${r.count} 条审计记录：${r.filename}`, 'success', 3500)
}
function exportAuditJsonFile() {
  if (!auditFiltered.value.length) {
    toast('当前没有可导出的审计记录', 'info')
    return
  }
  const r = exportAuditJson(auditFiltered.value, sqlAudit.mask)
  toast(`已导出 ${r.count} 条审计记录：${r.filename}`, 'success', 3500)
}
function auditCtx(ev, rec) {
  openCtx(ev, [
    { label: '查看详情', icon: '▤', action: () => selectAuditItem(rec) },
    { label: '复制 SQL', icon: '⧉', action: () => copyText(auditSqlText(rec, sqlAudit.mask), 'SQL') },
    { label: '导出筛选结果为 CSV', icon: '⇩', action: () => exportAuditCsvFile() },
    { label: '导出筛选结果为 JSON', icon: '⇩', action: () => exportAuditJsonFile() }
  ])
}
async function confirmClearAudit() {
  if (!sqlAudit.items.length) return
  if (!(await askConfirm('确定清空所有 SQL 审计记录吗？此操作不可恢复。', '清空 SQL 审计'))) return
  try {
    await clearSqlAudit()
    toast('SQL 审计记录已清空', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

watch(() => store.devLeftTab, (tab) => {
  if (tab === 'audit') {
    loadSqlAudit()
    startAuditPoll()
  } else {
    stopAuditPoll()
  }
})

onBeforeUnmount(stopAuditPoll)
let devDeactivated = false
watch(() => store.page, (p) => {
  if (p === 'dev') {
    if (!devDeactivated) return
    devDeactivated = false
    if (store.devLeftTab === 'audit') {
      loadSqlAudit()
      startAuditPoll()
    }
  } else {
    devDeactivated = true
    stopAuditPoll()
  }
})

function switchLeftTab(tab) {
  store.devLeftTab = tab
  if (tab === 'sql') {
    loadSqlLib()
    refreshLocalSaved()
  } else if (tab === 'audit') {
    loadSqlAudit()
  }
}

function toggleSqlLib() {
  switchLeftTab(store.devLeftTab === 'sql' ? 'conn' : 'sql')
}

function toggleAudit() {
  switchLeftTab(store.devLeftTab === 'audit' ? 'conn' : 'audit')
}

function topOpen(c) {
  store.selectedDb = c.id
  if (store.devLeftTab === 'sql') store.devLeftTab = 'conn'
  if (isOpened(c.id)) activateTab(c.id)
  else connect(c.id)
}

// open a SQL library script in the workbench of the chosen connection
watch(() => sqlLib.focusConn, (f) => {
  if (!f || !f.connId) return
  sqlLib.focusConn = null
  const c = findConn(f.connId)
  if (!c) return
  if (!store.devTabs.includes(c.id)) store.devTabs.push(c.id)
  activateTab(c.id)
  store.devLeftTab = 'conn'
})

onMounted(async () => {
  if (!store.connections.length) await loadConnections().catch((e) => toast(e.message, 'error'))
  if (!store.devLeftTab) store.devLeftTab = 'conn'
  loadSqlLib()
  refreshLocalSaved()
  if (store.devLeftTab === 'audit') {
    loadSqlAudit()
    startAuditPoll()
  }
  if (!Array.isArray(store.devTabs)) store.devTabs = []
  store.devTabs = store.devTabs.filter((id) => !!findConn(id))
  if (!store.devConn || !store.devTabs.includes(store.devConn)) {
    if (store.devTabs.length) activateTab(store.devTabs[store.devTabs.length - 1])
    else { store.devConn = null; store.devSub = null }
  } else {
    const c = findConn(store.devConn)
    store.devSub = c && c.type === 'REDIS' ? 'redis' : 'mysql'
  }
})
</script>

<template>
  <div class="page active">
    <!-- top bar: left-sidebar tabs (连接 / SQL 库 / 审计). The connection list is a collapsible left sidebar again,
         so the page has the classic two-sidebar layout: connection sidebar + workbench object tree sidebar. -->
    <div class="dev-topbar">
      <button class="dev-top-sql" :class="{ active: store.devLeftTab === 'conn' }" title="连接列表（左侧边栏）" @click="switchLeftTab('conn')">
        <span class="dev-top-sql-ico">🗄</span><span>连接</span><span v-if="dbConns.length" class="dev-top-count">{{ dbConns.length }}</span>
      </button>
      <button class="dev-top-sql" :class="{ active: store.devLeftTab === 'sql' }" :title="store.devLeftTab === 'sql' ? '返回数据库连接' : '打开 SQL 库（全局脚本，不绑定连接/库）'" @click="toggleSqlLib">
        <span class="dev-top-sql-ico">⌗</span><span>SQL 库</span><span v-if="sqlLib.scripts.length" class="dev-top-count">{{ sqlLib.scripts.length }}</span>
      </button>
      <button class="dev-top-sql" :class="{ active: store.devLeftTab === 'audit' }" :title="store.devLeftTab === 'audit' ? '关闭 SQL 审计' : '打开 SQL 审计（所有执行过的 SQL 记录，含查询与表数据修改）'" @click="toggleAudit">
        <span class="dev-top-sql-ico">▤</span><span>审计</span><span v-if="sqlAudit.total" class="dev-top-count">{{ sqlAudit.total }}</span>
      </button>
      <span class="flex1"></span>
      <span class="dev-top-tip">双击左侧连接打开工作台 · 右键更多操作</span>
    </div>

    <div class="split dev-split">
      <template v-if="store.devLeftTab === 'conn'">
        <aside v-if="connSideCollapsed" class="list-panel conn-rail" title="展开连接侧边栏" @click="setConnSideCollapsed(false)">
          <button class="conn-rail-btn" title="展开连接侧边栏" @click.stop="setConnSideCollapsed(false)">»</button>
          <span class="conn-rail-ico">🗄</span>
          <span class="conn-rail-label">连接</span>
          <span v-if="dbConns.length" class="conn-rail-count">{{ dbConns.length }}</span>
        </aside>
        <template v-else>
          <aside class="list-panel dev-conn-side" :style="{ width: connSideW + 'px' }">
            <div class="lp-head">
              <div class="lp-title">连接 <span class="count">{{ dbConns.length }}</span></div>
              <div class="lp-head-actions">
                <button class="btn btn-ghost btn-sm icon-only" title="收起连接侧边栏（折叠为图标栏，给工作台腾出空间）" @click="setConnSideCollapsed(true)">«</button>
                <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建</button>
              </div>
            </div>
            <div class="lp-search">
              <input v-model="store.dbSearch" class="input" placeholder="搜索连接" />
            </div>
            <div class="lp-scroll conn-side-scroll">
              <template v-for="g in devGrouped" :key="g.key">
                <div
                  v-if="g.name"
                  class="conn-group-head"
                  :title="'点击折叠/展开分组'"
                  @click="toggleConnGroup(g.key)"
                >
                  <span class="cat-caret">{{ isConnGroupCollapsed(g.key) ? '▸' : '▾' }}</span>
                  <span class="cg-ico">{{ g.custom ? (isConnGroupCollapsed(g.key) ? '📁' : '📂') : '🗂' }}</span>
                  <span class="cg-name">{{ g.name }}</span>
                  <span class="cg-count">{{ g.items.length }}</span>
                </div>
                <template v-if="!g.name || !isConnGroupCollapsed(g.key)">
                  <div
                    v-for="c in g.items"
                    :key="c.id"
                    class="conn-row"
                    :class="{ selected: store.devLeftTab === 'conn' && store.devConn === c.id }"
                    :title="c.name + ' · ' + (c.username ? c.username + '@' : '') + c.host + ':' + c.port + (isOpened(c.id) ? '（点击切换）' : '（点击打开）') + ' · 右键更多操作'"
                    @click="topOpen(c)"
                    @dblclick="topOpen(c)"
                    @contextmenu.prevent.stop="dbCtx($event, c)"
                  >
                    <div class="ci" :class="TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.icon }}</div>
                    <div class="cr-main">
                      <div class="cr-top"><span class="cr-name">{{ c.name }}</span><span v-if="isOpened(c.id)" class="dot ok"></span></div>
                      <div class="cr-sub">{{ c.username ? c.username + '@' : '' }}{{ c.host }}:{{ c.port }}{{ c.type === 'REDIS' ? ' / db' + (c.database || '0') : '' }}</div>
                    </div>
                    <div class="cr-right"><span class="badge" :class="'badge-' + TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.label }}</span></div>
                  </div>
                </template>
              </template>
              <div v-if="!connSideList.length" class="lp-empty">{{ dbConns.length ? '没有匹配的连接' : '还没有数据库连接，点击右上角「＋ 新建」' }}</div>
            </div>
            <div class="lp-foot">双击进入工作台 · 右键更多操作</div>
          </aside>
          <PanelResizer v-model="connSideW" :min="180" :max="480" :default-width="268" />
        </template>
      </template>

      <template v-else-if="store.devLeftTab === 'sql'">
        <aside class="list-panel sql-side" :style="{ width: listW + 'px' }">
          <div class="lp-head">
            <div class="lp-title">SQL 脚本 <span class="count">{{ sqlLib.scripts.length }}</span></div>
            <button class="btn btn-primary btn-sm" :disabled="sqlLib.loading" @click="newSqlScript">＋ 新建</button>
          </div>
          <div class="lp-search">
            <input v-model="sqlLib.q" class="input" placeholder="搜索名称 / SQL 内容 / 标签" />
          </div>
          <div class="sql-cat-list">
            <button class="sql-cat" :class="{ active: sqlLib.category === 'all' }" @click="sqlLib.category = 'all'">全部 <span>{{ sqlLib.scripts.length }}</span></button>
            <button v-for="c in sqlCategories" :key="c.name" class="sql-cat" :class="{ active: sqlLib.category === c.name }" @click="sqlLib.category = sqlLib.category === c.name ? 'all' : c.name"><span class="sql-cat-name">{{ c.name }}</span> <span>{{ c.count }}</span></button>
          </div>
          <div class="lp-scroll sql-script-scroll">
            <div v-if="sqlLib.loading && !sqlLib.scripts.length" class="loading-box"><span class="spin lg"></span><span>正在加载 SQL 库…</span></div>
            <template v-else>
              <button v-for="sc in sqlFiltered" :key="sc.id" class="sql-script" :class="{ active: sqlLib.activeId === sc.id }" @click="sqlLib.activeId = sc.id">
                <div class="sql-script-top"><span class="sql-script-name">{{ sc.name }}</span><span class="sql-badge">{{ sc.category || '未分类' }}</span></div>
                <div class="sql-script-sql">{{ (sc.sql || '').replace(/\s+/g, ' ').slice(0, 80) || '（空 SQL）' }}</div>
                <div v-if="(sc.tags || []).length" class="sql-script-tags"><span v-for="t in sc.tags" :key="t" class="sql-tag">{{ t }}</span></div>
              </button>
              <div v-if="!sqlFiltered.length" class="lp-empty">{{ sqlLib.scripts.length ? '没有匹配的 SQL 脚本' : '还没有 SQL 脚本，点击右上角「＋ 新建」' }}</div>
            </template>
          </div>
          <div class="lp-foot sql-lib-foot">
            <span>全局 SQL 库，不绑定连接与库；运行时再选择目标环境</span>
            <button v-if="localSavedCount" class="btn btn-sm sql-import-btn" @click="importLocalSaved">导入已保存查询（{{ localSavedCount }}）</button>
          </div>
        </aside>
        <PanelResizer v-model="listW" :min="220" :max="600" :default-width="300" />
      </template>

      <template v-else-if="store.devLeftTab === 'audit'">
        <aside v-if="auditCollapsed" class="list-panel audit-rail" title="展开 SQL 审计侧边栏" @click="setAuditCollapsed(false)">
          <button class="audit-rail-btn" title="展开 SQL 审计侧边栏" @click.stop="setAuditCollapsed(false)">»</button>
          <span class="audit-rail-ico">▤</span>
          <span class="audit-rail-label">SQL 审计</span>
          <span v-if="sqlAudit.total" class="audit-rail-count">{{ sqlAudit.total > 99 ? '99+' : sqlAudit.total }}</span>
        </aside>
        <template v-else>
        <aside class="list-panel audit-side" :style="{ width: auditW + 'px' }">
          <div class="lp-head">
            <div class="lp-title">SQL 审计 <span class="count">{{ auditFiltered.length }}</span></div>
            <div class="lp-head-actions">
              <button class="btn btn-ghost btn-sm icon-only" title="收起审计侧边栏（折叠为图标栏，给工作台腾出空间）" @click="setAuditCollapsed(true)">«</button>
              <button class="btn btn-sm" :disabled="!auditFiltered.length" title="导出当前筛选结果为 CSV" @click="exportAuditCsvFile">导出 CSV</button>
              <button class="btn btn-sm" :disabled="!auditFiltered.length" title="导出当前筛选结果为 JSON" @click="exportAuditJsonFile">JSON</button>
              <button class="btn btn-sm" :disabled="sqlAudit.loading" title="刷新审计记录" @click="loadSqlAudit()">{{ sqlAudit.loading ? '刷新中…' : '刷新' }}</button>
            </div>
          </div>
          <div class="lp-search">
            <input v-model="sqlAudit.q" class="input" placeholder="搜索 SQL / 连接 / 数据库 / 来源" />
          </div>
          <div class="audit-filters">
            <DropSelect size="sm" :model-value="sqlAudit.source" :options="auditSourceOpts" placeholder="来源" @update:model-value="(v) => (sqlAudit.source = v)" />
            <DropSelect size="sm" :model-value="sqlAudit.status" :options="AUDIT_STATUS_OPTIONS" placeholder="状态" @update:model-value="(v) => (sqlAudit.status = v)" />
            <label class="set-check audit-mask" title="隐藏 SQL 中 password / token / phone 等敏感值"><input type="checkbox" v-model="sqlAudit.mask" /> 脱敏</label>
          </div>
          <div class="lp-scroll audit-scroll">
            <div v-if="sqlAudit.error" class="err-banner" style="margin: 4px 2px 8px">{{ sqlAudit.error }}</div>
            <div v-if="sqlAudit.loading && !sqlAudit.items.length" class="loading-box"><span class="spin lg"></span><span>正在加载审计记录…</span></div>
            <div v-else-if="!auditFiltered.length" class="lp-empty">{{ sqlAudit.items.length ? '没有匹配的审计记录' : '暂无 SQL 审计记录，执行 SQL 后会自动出现在这里（包括表数据的新增 / 修改 / 删除）' }}</div>
            <template v-else>
              <div
                v-for="rec in auditFiltered"
                :key="rec.id"
                class="audit-item"
                :class="{ active: sqlAudit.selected && sqlAudit.selected.id === rec.id, fail: !rec.success }"
                @click="selectAuditItem(rec)"
                @contextmenu.prevent.stop="auditCtx($event, rec)"
              >
                <div class="audit-top">
                  <span class="audit-src">{{ rec.source || '查询' }}</span>
                  <span class="audit-status" :class="rec.success ? 'ok' : 'bad'">{{ rec.success ? '成功' : '失败' }}</span>
                  <span class="audit-time">{{ auditTime(rec.at) }}</span>
                </div>
                <div class="audit-meta">
                  <span class="audit-conn">{{ rec.connName || '未知连接' }}</span>
                  <span v-if="rec.database" class="audit-db">{{ rec.database }}</span>
                  <span class="audit-stat">{{ rec.elapsedMs }} ms<template v-if="rec.success && rec.rows"> · {{ rec.rows }} 行</template><template v-if="rec.success && rec.affected"> · 影响 {{ rec.affected }} 行</template></span>
                </div>
                <div class="audit-sql">{{ auditSqlText(rec, sqlAudit.mask) }}</div>
                <div v-if="rec.error" class="audit-err">{{ rec.error }}</div>
              </div>
            </template>
          </div>
          <div class="lp-foot audit-foot">
            <span>保留最近 {{ sqlAudit.max }} 条 · 共 {{ sqlAudit.total }} 条</span>
            <button class="btn btn-sm" :disabled="!sqlAudit.items.length" @click="confirmClearAudit">清空记录</button>
          </div>
        </aside>
        <PanelResizer v-model="auditW" :min="180" :max="640" :default-width="340" />
        </template>
      </template>

      <section class="main-panel">
        <div v-if="showAuditDetail" class="audit-view">
          <div class="av-head">
            <div class="av-title">
              <span class="audit-src">{{ selectedAudit.source || '查询' }}</span>
              <span class="audit-status" :class="selectedAudit.success ? 'ok' : 'bad'">{{ selectedAudit.success ? '执行成功' : '执行失败' }}</span>
              <span class="av-sub">{{ auditTimeFull(selectedAudit.at) }}</span>
            </div>
            <div class="av-actions">
              <button class="btn btn-sm" @click="copyText(auditSqlText(selectedAudit, sqlAudit.mask), 'SQL')">复制 SQL</button>
              <button v-if="canOpenAuditInQuery(selectedAudit)" class="btn btn-sm" @click="openAuditInQuery(selectedAudit)">在查询中打开</button>
              <button class="btn btn-sm" title="关闭详情" @click="sqlAudit.selected = null">关闭</button>
            </div>
          </div>
          <div class="av-meta">
            <div class="av-meta-item"><span class="av-k">来源</span><span class="av-v">{{ selectedAudit.source || '查询' }}</span></div>
            <div class="av-meta-item"><span class="av-k">连接</span><span class="av-v">{{ selectedAudit.connName || '未知连接' }}</span></div>
            <div class="av-meta-item"><span class="av-k">地址</span><span class="av-v mono">{{ selectedAudit.host || '-' }}</span></div>
            <div class="av-meta-item"><span class="av-k">数据库</span><span class="av-v mono">{{ selectedAudit.database || '-' }}</span></div>
            <div class="av-meta-item"><span class="av-k">耗时</span><span class="av-v mono">{{ selectedAudit.elapsedMs }} ms</span></div>
            <div class="av-meta-item"><span class="av-k">返回 / 影响</span><span class="av-v mono">{{ selectedAudit.rows }} 行 / {{ selectedAudit.affected }} 行</span></div>
            <div class="av-meta-item"><span class="av-k">执行时间</span><span class="av-v mono">{{ auditTimeFull(selectedAudit.at) }}</span></div>
            <div v-if="!selectedAudit.success" class="av-meta-item av-meta-err"><span class="av-k">错误信息</span><span class="av-v">{{ selectedAudit.error || '执行失败' }}</span></div>
          </div>
          <div class="av-sql-head">
            <span>SQL 语句</span>
            <span class="hint">{{ (selectedAudit.sql || '').length }} 字符</span>
          </div>
          <pre class="av-sql">{{ auditSqlText(selectedAudit, sqlAudit.mask) }}</pre>
        </div>
        <div v-show="store.devLeftTab !== 'sql' && !showAuditDetail" class="dev-conn-wrap">
        <template v-if="(store.devTabs || []).length">
          <div class="conn-tabs">
            <button
              v-for="id in store.devTabs"
              :key="id"
              class="conn-tab"
              :class="{ active: store.devConn === id }"
              :title="'切换到 ' + (connById(id)?.name || '')"
              @click="activateTab(id)"
            >
              <span class="ci-mini">{{ TYPE_META[connById(id)?.type]?.icon }}</span>
              <span class="conn-tab-name">{{ connById(id)?.name }}</span>
              <span class="conn-tab-x" title="关闭连接" @click.stop="closeConnTab(id)">×</span>
            </button>
          </div>
          <div v-for="id in store.devTabs" :key="'body-' + id" v-show="store.devConn === id" class="conn-body">
            <MysqlWorkbench v-if="connById(id) && connById(id).type === 'MYSQL'" :conn="connById(id)" @disconnect="closeConnTab(id)" />
            <RedisWorkbench v-else-if="connById(id)" :conn="connById(id)" @disconnect="closeConnTab(id)" />
          </div>
        </template>

        <template v-else-if="!selected">
          <div class="ws-empty">
            <div class="we-icon">🗄️</div>
            <h3>数据库工作台</h3>
            <p>选择左侧连接，开始浏览和管理数据</p>
            <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建连接</button>
          </div>
        </template>

        <template v-else>
          <div class="ws-empty">
            <div class="we-icon">{{ selected.type === 'REDIS' ? '⚡' : '🗄️' }}</div>
            <h3>数据库工作台</h3>
            <p>选择左侧连接，开始浏览和管理数据</p>
            <div class="ws-conn-card">
              <div class="ci" :class="TYPE_META[selected.type]?.color">{{ TYPE_META[selected.type]?.icon }}</div>
              <div>
                <div class="name">{{ selected.name }}</div>
                <div class="sub">{{ selected.username ? selected.username + '@' : '' }}{{ selected.host }}:{{ selected.port }}{{ selected.type === 'REDIS' ? ' / db' + (selected.database || '0') : '' }}</div>
              </div>
              <button class="btn btn-primary btn-sm" :disabled="connecting" @click="connect()">连接</button>
            </div>
            <div class="we-actions">
              <button class="btn btn-sm" @click="openModal({ type: 'conn-edit', connId: selected.id })">编辑连接</button>
              <button class="btn btn-sm" @click="openModal({ type: 'conn-wizard' })">新建连接</button>
            </div>
            <div class="we-hint">F5 或 Ctrl+Enter 执行 SQL，选中一段则只执行选中内容 · 支持 SSH 隧道连接内网数据库</div>
          </div>
        </template>
        </div>
        <SqlLibrary v-show="store.devLeftTab === 'sql'" />
      </section>
    </div>
  </div>
</template>
