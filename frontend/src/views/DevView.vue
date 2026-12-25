<script setup>
import { computed, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api.js'
import { store, loadConnections, findConn, openModal, openCtx, markStatus } from '../store.js'
import { toast, TYPE_META, copyText, askConfirm } from '../ui.js'
import MysqlWorkbench from '../components/MysqlWorkbench.vue'
import RedisWorkbench from '../components/RedisWorkbench.vue'
import SqlLibrary from '../components/SqlLibrary.vue'
import PanelResizer from '../components/PanelResizer.vue'
import DropSelect from '../components/DropSelect.vue'
import { usePanelWidth } from '../resize.js'
import { sqlLib, loadSqlLib, newSqlScript } from '../sqlLib.js'
import { sqlAudit, loadSqlAudit, clearSqlAudit, auditSourceOptions, filterAuditItems, AUDIT_STATUS_OPTIONS } from '../sqlAudit.js'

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
  openCtx(ev, [
    { label: c.type === 'REDIS' ? '打开 Redis' : '打开工作台', icon: '▶', cls: 'load', action: () => connect(c.id) },
    { label: '测试连接', icon: '✓', action: () => testConn(c) },
    { label: '分享', icon: '↗', action: () => openModal({ type: 'share', connId: c.id }) },
    { label: '编辑', icon: '✎', action: () => openModal({ type: 'conn-edit', connId: c.id }) },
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

function toggleAuditItem(rec) {
  sqlAudit.expandedId = sqlAudit.expandedId === rec.id ? '' : rec.id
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
    <!-- top bar: connections moved here so the workbench only has ONE left sidebar (object tree / redis keys) -->
    <div class="dev-topbar">
      <button class="dev-top-sql" :class="{ active: store.devLeftTab === 'sql' }" :title="store.devLeftTab === 'sql' ? '返回数据库连接' : '打开 SQL 库（全局脚本，不绑定连接/库）'" @click="toggleSqlLib">
        <span class="dev-top-sql-ico">⌗</span><span>SQL 库</span><span v-if="sqlLib.scripts.length" class="dev-top-count">{{ sqlLib.scripts.length }}</span>
      </button>
      <button class="dev-top-sql" :class="{ active: store.devLeftTab === 'audit' }" :title="store.devLeftTab === 'audit' ? '关闭 SQL 审计' : '打开 SQL 审计（所有执行过的 SQL 记录，含查询与表数据修改）'" @click="toggleAudit">
        <span class="dev-top-sql-ico">▤</span><span>审计</span><span v-if="sqlAudit.total" class="dev-top-count">{{ sqlAudit.total }}</span>
      </button>
      <span class="dev-top-sep"></span>
      <div class="dev-top-conns">
        <button
          v-for="c in filtered"
          :key="c.id"
          class="dev-top-chip"
          :class="{ active: store.devLeftTab !== 'sql' && store.devConn === c.id, opened: isOpened(c.id) }"
          :title="c.name + ' · ' + (c.username ? c.username + '@' : '') + c.host + ':' + c.port + (isOpened(c.id) ? '（点击切换）' : '（点击打开）') + ' · 右键更多操作'"
          @click="topOpen(c)"
          @contextmenu.prevent="dbCtx($event, c)"
        >
          <span class="dev-chip-ico" :class="TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.icon }}</span>
          <span class="dev-chip-name">{{ c.name }}</span>
          <span v-if="isOpened(c.id)" class="dot ok"></span>
        </button>
        <span v-if="!filtered.length" class="hint" style="padding: 0 6px">没有匹配的连接</span>
      </div>
      <input v-model="store.dbSearch" class="input dev-top-search" placeholder="搜索连接" />
      <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建连接</button>
    </div>

    <div class="split dev-split">
      <template v-if="store.devLeftTab === 'sql'">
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
              <button class="btn btn-sm" :disabled="sqlAudit.loading" title="刷新审计记录" @click="loadSqlAudit()">{{ sqlAudit.loading ? '刷新中…' : '刷新' }}</button>
            </div>
          </div>
          <div class="lp-search">
            <input v-model="sqlAudit.q" class="input" placeholder="搜索 SQL / 连接 / 数据库 / 来源" />
          </div>
          <div class="audit-filters">
            <DropSelect size="sm" :model-value="sqlAudit.source" :options="auditSourceOpts" placeholder="来源" @update:model-value="(v) => (sqlAudit.source = v)" />
            <DropSelect size="sm" :model-value="sqlAudit.status" :options="AUDIT_STATUS_OPTIONS" placeholder="状态" @update:model-value="(v) => (sqlAudit.status = v)" />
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
                :class="{ active: sqlAudit.expandedId === rec.id, fail: !rec.success }"
                @click="toggleAuditItem(rec)"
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
                <div class="audit-sql" :class="{ full: sqlAudit.expandedId === rec.id }">{{ rec.sql || '（无 SQL）' }}</div>
                <div v-if="rec.error && sqlAudit.expandedId !== rec.id" class="audit-err">{{ rec.error }}</div>
                <div v-if="sqlAudit.expandedId === rec.id" class="audit-detail" @click.stop>
                  <pre class="audit-fullsql">{{ rec.sql || '（无 SQL）' }}</pre>
                  <div v-if="rec.error" class="audit-detail-err">{{ rec.error }}</div>
                  <div class="audit-detail-rows">
                    <span>时间：{{ auditTimeFull(rec.at) }}</span>
                    <span v-if="rec.host">地址：{{ rec.host }}</span>
                    <span>耗时：{{ rec.elapsedMs }} ms</span>
                    <span v-if="rec.success">返回 {{ rec.rows }} 行 · 影响 {{ rec.affected }} 行</span>
                  </div>
                  <div class="audit-detail-actions">
                    <button class="btn btn-sm" @click="copyText(rec.sql || '', 'SQL')">复制 SQL</button>
                    <button class="btn btn-sm" @click="sqlAudit.expandedId = ''">收起</button>
                  </div>
                </div>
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
        <div v-show="store.devLeftTab !== 'sql'" class="dev-conn-wrap">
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
