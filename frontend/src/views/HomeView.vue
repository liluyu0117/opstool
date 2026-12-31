<script setup>
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { api } from '../api.js'
import {
  store, loadConnections, findConn, openModal, openCtx, markStatus, openConn, go,
  createConnGroup, renameConnGroup, deleteConnGroup, moveConnToGroup
} from '../store.js'
import { toast, TYPE_META, copyText, askConfirm, askText } from '../ui.js'
import PanelResizer from '../components/PanelResizer.vue'
import { usePanelWidth } from '../resize.js'

const testingId = ref('')
const listW = usePanelWidth('home-list', 300, 220, 600)

const searchQ = computed(() => (store.homeSearch || '').trim().toLowerCase())
const filtered = computed(() => {
  const q = searchQ.value
  return store.connections.filter((c) => !q || (c.name + ' ' + c.host + ' ' + c.type + ' ' + c.port).toLowerCase().includes(q))
})
const isOnline = (c) => store.status[c.id] === 'ok' || (store.devTabs || []).includes(c.id) || store.opsTerminalConn === c.id
const selected = computed(() => findConn(store.selectedHome))
const activeCount = computed(() => store.connections.filter(isOnline).length)

// ---------- connection groups (folders) ----------
const COLLAPSE_KEY = 'ops_conn_group_collapsed'
const collapsedGroups = ref((() => {
  try {
    const arr = JSON.parse(localStorage.getItem(COLLAPSE_KEY) || '[]')
    return Array.isArray(arr) ? arr : []
  } catch (e) {
    return []
  }
})())
function persistCollapsed() {
  try { localStorage.setItem(COLLAPSE_KEY, JSON.stringify(collapsedGroups.value)) } catch (e) { /* ignore */ }
}
function groupKey(g) {
  return g.id || '__ungrouped__'
}
function isCollapsed(key) {
  return !searchQ.value && collapsedGroups.value.includes(key)
}
function toggleGroup(key) {
  if (searchQ.value) return
  const i = collapsedGroups.value.indexOf(key)
  if (i >= 0) collapsedGroups.value.splice(i, 1)
  else collapsedGroups.value.push(key)
  persistCollapsed()
}

const connGroups = computed(() => store.connGroups || [])
const grouped = computed(() => {
  const gids = new Set(connGroups.value.map((g) => g.id))
  const sortConns = (arr) => arr.slice().sort((a, b) => (Number(isOnline(b)) - Number(isOnline(a))) || String(a.name || '').localeCompare(String(b.name || ''), 'zh-Hans-CN'))
  const out = connGroups.value.map((g) => ({
    id: g.id,
    name: g.name,
    custom: true,
    items: sortConns(filtered.value.filter((c) => c.groupId === g.id))
  }))
  out.push({
    id: '',
    name: '未分组',
    custom: false,
    items: sortConns(filtered.value.filter((c) => !c.groupId || !gids.has(c.groupId)))
  })
  if (searchQ.value) return out.filter((g) => g.items.length)
  return out
})

async function newGroup() {
  const name = await askText('新建连接组', '', '分组名称，如 生产环境 / 测试库')
  const n = String(name || '').trim()
  if (!n) return
  try {
    const g = await createConnGroup(n)
    toast('已创建分组：' + g.name, 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

function groupCtx(ev, g) {
  const items = [{ label: '新建分组…', icon: '＋', action: () => newGroup() }]
  if (g.custom) {
    items.push({ sep: true })
    items.push({ label: '重命名分组', icon: '✎', action: () => renameGroup(g) })
    items.push({ label: '删除分组', icon: '✕', cls: 'danger', action: () => removeGroup(g) })
  }
  openCtx(ev, items)
}

// right-click on the empty area of the connection list
function sidebarCtx(ev) {
  openCtx(ev, [
    { label: '新建分组…', icon: '＋', action: () => newGroup() },
    { label: '刷新连接', icon: '⟳', action: () => loadConnections().then(() => toast('已刷新连接', 'success')).catch((e) => toast(e.message, 'error')) }
  ])
}

async function renameGroup(g) {
  const name = await askText('重命名分组', g.name, '分组名称')
  const n = String(name || '').trim()
  if (!n || n === g.name) return
  try {
    await renameConnGroup(g.id, n)
    toast('分组已重命名', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

async function removeGroup(g) {
  if (!(await askConfirm(`确定删除分组「${g.name}」吗？组内连接会回到「未分组」，不会被删除。`, '删除分组'))) return
  try {
    await deleteConnGroup(g.id)
    toast('分组已删除', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

async function moveToGroup(c, gid) {
  if ((c.groupId || '') === (gid || '')) return
  try {
    await moveConnToGroup(c.id, gid || '')
    const gname = gid ? (connGroups.value.find((g) => g.id === gid)?.name || '分组') : '未分组'
    toast(`已将「${c.name}」移动到「${gname}」`, 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

async function moveToNewGroup(c) {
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

// drag a connection row onto a group header to move it there
const dragConnId = ref('')
const dragOverGroup = ref('')
function onConnDragStart(e, c) {
  dragConnId.value = c.id
  try {
    e.dataTransfer.effectAllowed = 'move'
    e.dataTransfer.setData('text/plain', c.id)
  } catch (x) { /* ignore */ }
}
function onConnDragEnd() {
  dragConnId.value = ''
  dragOverGroup.value = ''
}
function onGroupDragOver(e, g) {
  if (!dragConnId.value) return
  e.preventDefault()
  try { e.dataTransfer.dropEffect = 'move' } catch (x) { /* ignore */ }
  dragOverGroup.value = groupKey(g)
}
function onGroupDragLeave(e, g) {
  const cur = groupKey(g)
  if (dragOverGroup.value === cur && !(e.currentTarget && e.currentTarget.contains(e.relatedTarget))) {
    dragOverGroup.value = ''
  }
}
function onGroupDrop(e, g) {
  e.preventDefault()
  const id = dragConnId.value || (e.dataTransfer ? e.dataTransfer.getData('text/plain') : '')
  dragConnId.value = ''
  dragOverGroup.value = ''
  const c = findConn(id)
  if (c) moveToGroup(c, g.id || '')
}

function select(c) {
  store.selectedHome = c.id
  nextTick(() => {
    const el = document.querySelector('.home-main .detail-head')
    if (el) el.scrollIntoView({ behavior: 'smooth', block: 'start' })
  })
}

function test(c) {
  testingId.value = c.id
  api.post(`/api/connections/${c.id}/test`)
    .then((res) => {
      markStatus(c.id, 'ok')
      toast(res.message || '连接成功', 'success')
    })
    .catch((e) => {
      markStatus(c.id, 'fail')
      toast(e.message, 'error', 5000)
    })
    .finally(() => { testingId.value = '' })
}

function connCtx(ev, c) {
  const isSsh = c.type === 'SSH'
  const cur = c.groupId || ''
  const moves = connGroups.value.map((g) => ({
    label: (cur === g.id ? '✓ ' : '') + g.name,
    action: () => moveToGroup(c, g.id),
    disabled: cur === g.id
  }))
  moves.push({ label: (cur === '' ? '✓ ' : '') + '未分组', action: () => moveToGroup(c, ''), disabled: cur === '' })
  moves.push({ label: '新建分组并移入…', icon: '＋', action: () => moveToNewGroup(c) })
  openCtx(ev, [
    { label: isSsh ? '打开终端' : c.type === 'REDIS' ? '打开 Redis' : '进入工作台', icon: '▶', cls: 'load', action: () => openConn(c) },
    { label: '测试连接', icon: '✓', action: () => test(c) },
    { label: '分享', icon: '↗', action: () => openModal({ type: 'share', connId: c.id }) },
    { label: '编辑', icon: '✎', action: () => openModal({ type: 'conn-edit', connId: c.id }) },
    { label: '移动到分组', icon: '▣', submenu: moves },
    { sep: true },
    { label: '复制地址', icon: '⎘', action: () => copyText(c.host + ':' + c.port, '地址') },
    { label: '删除', icon: '✕', cls: 'danger', action: () => remove(c) }
  ])
}

async function remove(c) {
  if (!(await askConfirm(`确定删除连接「${c.name}」吗？`, '删除连接'))) return
  try {
    await api.del(`/api/connections/${c.id}`)
    if (store.devConn === c.id) { store.devConn = null; store.devSub = null }
    store.devTabs = (store.devTabs || []).filter((id) => id !== c.id)
    if (store.opsTerminalConn === c.id) store.opsTerminalConn = null
    await loadConnections()
    toast('连接已删除', 'success')
  } catch (e) {
    toast(e.message, 'error')
  }
}

const tunnelName = (c) => {
  if (!c.sshTunnelId) return '不使用'
  const t = findConn(c.sshTunnelId)
  return t ? t.name : '（已删除）'
}

const dash = ref({ todos: 0, todoDone: 0, sql: 0, api: 0, audit: 0, versions: 0, requirements: 0, loading: false })
async function loadDashboard() {
  dash.value.loading = true
  try {
    const [plan, sql, apiRes, audit] = await Promise.all([
      api.get('/api/plan').catch(() => null),
      api.get('/api/sql-library').catch(() => null),
      api.get('/api/api-request/saved').catch(() => null),
      api.get('/api/sql-audit?limit=500').catch(() => null)
    ])
    const todos = (plan && plan.todos) || []
    const versions = (plan && plan.versions) || []
    let reqCount = ((plan && plan.backlog) || []).length
    for (const v of versions) reqCount += ((v.requirements) || []).length
    dash.value.todos = todos.length
    dash.value.todoDone = todos.filter((t) => t.done).length
    dash.value.versions = versions.length
    dash.value.requirements = reqCount
    dash.value.sql = (sql && sql.scripts && sql.scripts.length) || 0
    dash.value.api = (apiRes && apiRes.items && apiRes.items.length) || 0
    const auditList = (audit && (audit.records || audit.items)) || []
    dash.value.audit = (audit && (audit.total != null ? audit.total : auditList.length)) || 0
  } finally { dash.value.loading = false }
}

onMounted(() => {
  loadConnections().catch((e) => toast(e.message, 'error'))
  loadDashboard()
})
watch(() => store.page, (p) => {
  if (p === 'home') loadDashboard()
})
</script>

<template>
  <div class="page active">
    <div class="split">
      <aside class="list-panel" :style="{ width: listW + 'px' }">
        <div class="lp-head">
          <div class="lp-title">我的连接 <span class="count">{{ store.connections.length }}</span></div>
          <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建</button>
        </div>
        <div class="lp-search">
          <input v-model="store.homeSearch" class="input" placeholder="搜索名称、地址或类型" />
        </div>
        <div class="lp-scroll conn-group-scroll" @contextmenu.prevent="sidebarCtx($event)">
          <div
            v-for="g in grouped"
            :key="groupKey(g)"
            class="conn-group"
            :class="{ 'drag-over': dragOverGroup === groupKey(g) }"
            @dragover="onGroupDragOver($event, g)"
            @dragleave="onGroupDragLeave($event, g)"
            @drop="onGroupDrop($event, g)"
          >
            <div
              class="conn-group-head"
              :title="g.custom ? '点击折叠/展开，右键管理或新建分组，可把连接拖到这里' : '未分组连接，右键可新建分组'"
              @click="toggleGroup(groupKey(g))"
              @contextmenu.prevent.stop="groupCtx($event, g)"
            >
              <span class="cat-caret">{{ isCollapsed(groupKey(g)) ? '▸' : '▾' }}</span>
              <span class="cg-ico">{{ g.custom ? (isCollapsed(groupKey(g)) ? '📁' : '📂') : '🗂' }}</span>
              <span class="cg-name">{{ g.name }}</span>
              <span class="cg-count">{{ g.items.length }}</span>
            </div>
            <template v-if="!isCollapsed(groupKey(g))">
              <div
                v-for="c in g.items"
                :key="c.id"
                class="conn-row"
                :class="{ selected: store.selectedHome === c.id, dragging: dragConnId === c.id }"
                draggable="true"
                @dragstart="onConnDragStart($event, c)"
                @dragend="onConnDragEnd"
                @click="select(c)"
                @dblclick="openConn(c)"
                @contextmenu.prevent.stop="connCtx($event, c)"
              >
                <div class="ci" :class="TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.icon }}</div>
                <div class="cr-main">
                  <div class="cr-top"><span class="cr-name">{{ c.name }}</span><span v-if="isOnline(c)" class="dot ok"></span></div>
                  <div class="cr-sub">{{ c.username ? c.username + '@' : '' }}{{ c.host }}:{{ c.port }}{{ c.type === 'REDIS' ? ' / db' + (c.database || '0') : '' }}</div>
                </div>
                <div class="cr-right"><span class="badge" :class="'badge-' + TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.label }}</span></div>
              </div>
              <div v-if="!g.items.length" class="lp-empty conn-group-empty">{{ searchQ ? '没有匹配的连接' : (g.custom ? '空分组 · 拖动连接到这里，或右键连接「移动到分组」' : '没有连接') }}</div>
            </template>
          </div>
          <div v-if="searchQ && !filtered.length" class="lp-empty">没有匹配的连接</div>
        </div>
        <div class="lp-foot">凭据使用 AES-GCM 加密存储在本机<template v-if="activeCount"> · 已连接 {{ activeCount }}</template></div>
      </aside>
      <PanelResizer v-model="listW" :min="220" :max="600" :default-width="300" />

      <section class="main-panel home-main" style="overflow: auto">
        <div class="home-wrap">
          <div class="hero">
            <div class="hero-main">
              <div class="hero-eyebrow">OpsTool Workspace · 开发运维一体化</div>
              <h1>欢迎回来，今天也高效运维 ✨</h1>
              <p>连接、SQL、Redis、SSH、接口测试、日历与云笔记全部在一个工作台完成。{{ activeCount }} 个连接在线，{{ dash.audit }} 条 SQL 审计记录，{{ dash.requirements }} 个需求正在推进。</p>
            </div>
            <div class="hero-actions">
              <button class="btn btn-white" @click="go('dev')">进入数据库工作台</button>
              <button class="btn" @click="go('ops')">打开 SSH 终端</button>
            </div>
          </div>

          <div class="stat-grid">
            <div class="stat-card" style="--sc:#10b981;--sc-soft:rgba(16,185,129,.10);--sc-border:rgba(16,185,129,.22)">
              <div class="stat-head"><div class="stat-ico">🔌</div><div class="stat-label">在线连接</div></div>
              <div class="stat-val">{{ activeCount }} <span style="font-size:13px;color:var(--text-faint)">/ {{ store.connections.length }}</span></div>
              <div class="stat-sub"><span class="stat-trend up">● 本地模式</span> SSH · MySQL · Redis</div>
            </div>
            <div class="stat-card" style="--sc:#0ea5e9;--sc-soft:rgba(14,165,233,.10);--sc-border:rgba(14,165,233,.22)">
              <div class="stat-head"><div class="stat-ico">🧾</div><div class="stat-label">SQL 审计记录</div></div>
              <div class="stat-val">{{ dash.audit }}</div>
              <div class="stat-sub"><span class="stat-trend up">AES-GCM</span> 凭据加密存储在本机</div>
            </div>
            <div class="stat-card" style="--sc:#8b5cf6;--sc-soft:rgba(139,92,246,.10);--sc-border:rgba(139,92,246,.22)">
              <div class="stat-head"><div class="stat-ico">🏷️</div><div class="stat-label">版本 / 需求</div></div>
              <div class="stat-val">{{ dash.versions }} <span style="font-size:13px;color:var(--text-faint)">/ {{ dash.requirements }}</span></div>
              <div class="stat-sub"><span class="stat-trend warn-c">待办 {{ dash.todoDone }}/{{ dash.todos }}</span> 日历与版本联动</div>
            </div>
            <div class="stat-card" style="--sc:#ec4899;--sc-soft:rgba(236,72,153,.10);--sc-border:rgba(236,72,153,.22)">
              <div class="stat-head"><div class="stat-ico">🧩</div><div class="stat-label">SQL 库 / API 接口</div></div>
              <div class="stat-val">{{ dash.sql }} <span style="font-size:13px;color:var(--text-faint)">/ {{ dash.api }}</span></div>
              <div class="stat-sub">可复用脚本与已保存接口</div>
            </div>
          </div>

          <div class="home-grid-2">
            <div class="card home-quick-card">
              <div class="card-head"><span class="card-dot"></span><span class="card-title">快捷入口</span><span class="flex1"></span><span class="hint">所有模块一键直达</span><button class="btn btn-ghost btn-sm" :disabled="dash.loading" @click="loadDashboard">{{ dash.loading ? '刷新中…' : '刷新' }}</button></div>
              <div class="card-body">
                <div class="quick-tiles">
                  <button class="quick-tile qt-emerald" @click="go('dev')"><span class="q-ico">🗄️</span><b>MySQL 工作台</b><span>SQL 查询、表设计、导出导入、结构同步</span></button>
                  <button class="quick-tile qt-rose" @click="go('dev')"><span class="q-ico">⚡</span><b>Redis 工作台</b><span>7 种键类型、TTL、监控、Pub/Sub</span></button>
                  <button class="quick-tile qt-sky" @click="go('ops')"><span class="q-ico">🖥️</span><b>SSH 终端</b><span>多会话、SFTP、快捷命令、服务器监控</span></button>
                  <button class="quick-tile qt-violet" @click="go('test')"><span class="q-ico">🧪</span><b>接口测试</b><span>抓包调试、API 请求、断言与批量运行</span></button>
                  <button class="quick-tile qt-amber" @click="go('tools')"><span class="q-ico">🧰</span><b>工具箱</b><span>JSON、正则、加解密与日常办公小工具</span></button>
                  <button class="quick-tile qt-pink" @click="go('calendar')"><span class="q-ico">📅</span><b>日历待办</b><span>待办、版本、需求看板与工作记录</span></button>
                  <button class="quick-tile qt-cyan" @click="openModal({ type: 'conn-wizard' })"><span class="q-ico">＋</span><b>新建连接</b><span>SSH / MySQL / Redis 与跳板机隧道</span></button>
                  <button class="quick-tile qt-indigo" @click="go('settings')"><span class="q-ico">⚙️</span><b>设置与同步</b><span>主题、AI 助手、坚果云同步、定时任务</span></button>
                </div>
              </div>
            </div>

            <div class="card home-health-card">
              <div class="card-head"><span class="card-dot" style="background:#f59e0b;box-shadow:0 0 0 4px rgba(245,158,11,.12)"></span><span class="card-title">服务健康</span><span class="flex1"></span><span class="badge badge-emerald">● 本地运行</span></div>
              <div class="card-body">
                <div v-for="c in store.connections.slice(0, 5)" :key="c.id" class="health-row" :style="'--hc:' + (isOnline(c) ? '#10b981' : '#94a3b8') + ';--hc2:' + (c.type === 'REDIS' ? '#ec4899' : c.type === 'MYSQL' ? '#06b6d4' : '#6366f1')">
                  <span class="health-name">{{ c.name }}</span>
                  <div class="health-bar"><i :style="{ width: (isOnline(c) ? 88 : 28) + '%' }"></i></div>
                  <span class="health-val">{{ isOnline(c) ? '在线' : '离线' }}</span>
                </div>
                <div v-if="!store.connections.length" class="hint" style="padding:8px 0">还没有连接，点击「新建连接」开始</div>
              </div>
            </div>
          </div>
        </div>
        <template v-if="selected">
          <div class="detail-head">
            <div class="dh-left">
              <div class="ci lg" :class="TYPE_META[selected.type]?.color">{{ TYPE_META[selected.type]?.icon }}</div>
              <div style="min-width: 0">
                <h2>
                  {{ selected.name }}
                  <span class="badge" :class="'badge-' + TYPE_META[selected.type]?.color">{{ TYPE_META[selected.type]?.label }}</span>
                  <span v-if="isOnline(selected)" class="badge badge-emerald">已连接</span>
                </h2>
                <div class="sub">{{ selected.username ? selected.username + '@' : '' }}{{ selected.host }}:{{ selected.port }}{{ selected.type === 'REDIS' ? ' / db' + (selected.database || '0') : '' }}{{ selected.type === 'MYSQL' && selected.database ? ' · ' + selected.database : '' }}</div>
              </div>
            </div>
            <div class="dh-actions">
              <button class="btn btn-sm" :disabled="testingId === selected.id" @click="test(selected)">{{ testingId === selected.id ? '测试中…' : '测试连接' }}</button>
              <button class="btn btn-sm" @click="openModal({ type: 'share', connId: selected.id })">分享</button>
              <button class="btn btn-sm" @click="openModal({ type: 'conn-edit', connId: selected.id })">编辑</button>
              <button class="btn btn-primary btn-sm" @click="openConn(selected)">{{ selected.type === 'SSH' ? '打开终端' : selected.type === 'REDIS' ? '打开 Redis' : '进入工作台' }}</button>
            </div>
          </div>
          <div class="detail-body">
            <div class="info-grid">
              <div class="info-item"><label>连接类型</label><div class="val">{{ TYPE_META[selected.type]?.label }}</div></div>
              <div class="info-item"><label>主机地址</label><div class="val mono">{{ selected.host }}:{{ selected.port }}</div></div>
              <div class="info-item"><label>用户名</label><div class="val">{{ selected.username || '未设置' }}</div></div>
              <div class="info-item"><label>{{ selected.type === 'REDIS' ? 'DB 序号' : '默认数据库' }}</label><div class="val">{{ selected.type === 'SSH' ? '—' : (selected.database || '未指定') }}</div></div>
              <div class="info-item"><label>SSH 隧道</label><div class="val" :title="tunnelName(selected)">{{ tunnelName(selected) }}</div></div>
              <div class="info-item"><label>凭据</label><div class="val">{{ selected.hasPassword ? '已加密 · AES-GCM' : '未设置密码' }}</div></div>
              <div class="info-item"><label>连接状态</label><div class="val">{{ isOnline(selected) ? '已连接' : store.status[selected.id] === 'fail' ? '连接失败' : '未连接' }}</div></div>
              <div class="info-item"><label>创建时间</label><div class="val">{{ new Date(selected.createdAt).toLocaleString() }}</div></div>
            </div>
            <div class="two-col">
              <div class="card">
                <div class="card-head">快捷操作 <span class="spacer"></span><span class="hint">常用入口</span></div>
                <div class="card-body">
                  <div class="set-desc">
                    {{ selected.type === 'SSH' ? '打开终端后会同时显示 SFTP 文件管理（FinalShell 布局），可在同一页面完成命令执行与文件传输。' : selected.type === 'MYSQL' ? '进入数据库工作台后可以浏览库表对象、执行 SQL、查看表结构与索引。' : '进入 Redis 浏览器后可以按模式 SCAN 键、查看并编辑字符串值。' }}
                  </div>
                  <div style="display: flex; gap: 8px; margin-top: 10px; flex-wrap: wrap">
                    <button class="btn btn-primary btn-sm" @click="openConn(selected)">{{ selected.type === 'SSH' ? '打开终端' : selected.type === 'REDIS' ? '打开 Redis' : '进入工作台' }}</button>
                    <button class="btn btn-sm" @click="test(selected)">测试连接</button>
                    <button class="btn btn-sm" @click="openModal({ type: 'conn-edit', connId: selected.id })">编辑连接</button>
                  </div>
                </div>
              </div>
              <div class="card">
                <div class="card-head">共享状态 <span class="spacer"></span><button class="btn btn-ghost btn-sm" @click="openModal({ type: 'share-center', tab: 'mine' })">共享中心</button></div>
                <div class="card-body">
                  <div class="set-desc">可以把连接生成分享码或让同事导入；支持有效期、权限与撤销。</div>
                  <div style="display: flex; gap: 8px; margin-top: 10px; flex-wrap: wrap">
                    <button class="btn btn-primary btn-sm" @click="openModal({ type: 'share', connId: selected.id })">生成分享</button>
                    <button class="btn btn-sm" @click="copyText(selected.host + ':' + selected.port, '地址')">复制地址</button>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </template>
        <div v-else class="ws-empty">
          <div class="we-icon">🔌</div>
          <h3>还没有连接</h3>
          <p>创建你的第一个 SSH、MySQL 或 Redis 连接，支持 SSH 跳板机隧道</p>
          <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建连接</button>
        </div>
      </section>
    </div>
  </div>
</template>
