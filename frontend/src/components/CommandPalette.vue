<script setup>
import { computed, nextTick, onMounted, onBeforeUnmount, ref, watch } from 'vue'
import { api } from '../api.js'
import { store, go, openConn, openModal } from '../store.js'
import { toast, TYPE_META } from '../ui.js'
import { ALL_TOOLS } from '../toolRegistry.js'
import { sqlLib, loadSqlLib, newSqlScript } from '../sqlLib.js'
import { settings, updateSettings } from '../settings.js'

const emit = defineEmits(['close'])
const q = ref('')
const active = ref(0)
const inputEl = ref(null)
const loading = ref(false)

const notes = ref([])
const apiSaved = ref([])
const plan = ref({ versions: [], backlog: [], todos: [] })

const RECENT_KEY = 'ops_palette_recent_v1'
function readRecent() {
  try {
    const arr = JSON.parse(localStorage.getItem(RECENT_KEY) || '[]')
    return Array.isArray(arr) ? arr.filter((x) => typeof x === 'string') : []
  } catch (e) { return [] }
}
const recentKeys = ref(readRecent())

const NAV_ITEMS = [
  { key: 'home', icon: '⌂', label: '首页' },
  { key: 'dev', icon: '⌨', label: '开发' },
  { key: 'ops', icon: '🖥', label: '运维' },
  { key: 'test', icon: '🧪', label: '测试' },
  { key: 'tools', icon: '🧰', label: '工具箱' },
  { key: 'calendar', icon: '📅', label: '日历' },
  { key: 'settings', icon: '⚙', label: '设置' }
]

function flattenNotes(nodes, out) {
  for (const n of (nodes || [])) {
    if (!n) continue
    if (n.type === 'folder') flattenNotes(n.children || [], out)
    else out.push(n)
  }
}

function mk(key, group, icon, title, sub, keywords, run, tag) {
  return { key, group, icon: icon || '•', title, sub: sub || '', tag: tag || '', run, search: (title + ' ' + (sub || '') + ' ' + (keywords || '') + ' ' + (tag || '')).toLowerCase() }
}

const allItems = computed(() => {
  const items = []
  // pages
  for (const n of NAV_ITEMS) {
    items.push(mk('page:' + n.key, '页面', n.icon, n.label, '切换到「' + n.label + '」页面', '页面 导航 ' + n.label, () => go(n.key), '页面'))
  }
  for (const [key, label] of [['capture', '抓包调试'], ['api', 'API 请求'], ['test', '接口测试']]) {
    items.push(mk('test:' + key, '页面', key === 'capture' ? '◉' : (key === 'api' ? '⇄' : '☰'), label, '测试 → ' + label, '测试 ' + label, () => { store.testTab = key; go('test') }, '测试'))
  }
  for (const [key, label] of [['conn', '开发 · 连接'], ['sql', '开发 · SQL 库'], ['audit', '开发 · 审计']]) {
    items.push(mk('dev:' + key, '页面', key === 'sql' ? '⌗' : (key === 'audit' ? '▤' : '🗄'), label, '开发 → ' + label, '开发 连接 SQL库 审计', () => { store.devLeftTab = key; go('dev') }, '开发'))
  }

  // quick actions
  items.push(mk('action:new-conn', '快捷操作', '＋', '新建连接', '新建 MySQL / Redis / SSH 连接', '新建 连接 conn mysql redis ssh', () => openModal({ type: 'conn-wizard' }), '操作'))
  items.push(mk('action:new-note', '快捷操作', '📝', '新建笔记', '在云笔记中新建 Markdown 笔记', '新建 笔记 note markdown', () => { store.toolCat = 'notes'; go('notes'); openModal({ type: 'note', noteType: 'markdown', parentId: '' }) }, '操作'))
  items.push(mk('action:new-sql', '快捷操作', '⌗', '新建 SQL 脚本', '在 SQL 库中新建全局 SQL 脚本', '新建 sql 脚本 脚本库', async () => { store.devLeftTab = 'sql'; go('dev'); await newSqlScript() }, '操作'))
  items.push(mk('action:new-todo', '快捷操作', '✓', '新建待办', '快速在日历中新建待办事项', '新建 待办 todo 日历', () => { store.calendarPending = { nonce: Date.now(), action: 'new-todo', date: '' }; go('calendar') }, '操作'))
  items.push(mk('action:new-work', '快捷操作', '📝', '记录工作内容', '快速记录今天做了什么、工时与关联需求', '记录 工作 工作记录 工时', () => { store.calendarPending = { nonce: Date.now(), action: 'new-work', date: '' }; go('calendar') }, '操作'))
  items.push(mk('action:new-version', '快捷操作', '🚀', '新建版本', '快速新建版本发布记录', '新建 版本 release', () => { store.calendarPending = { nonce: Date.now(), action: 'new-version', date: '' }; go('calendar') }, '操作'))
  items.push(mk('action:theme', '快捷操作', '☾', '切换浅色 / 深色主题', '当前：' + (settings.theme === 'dark' ? '深色' : settings.theme === 'system' ? '跟随系统' : '浅色'), '主题 theme 深色 浅色 切换', () => {
    const next = settings.theme === 'dark' ? 'light' : 'dark'
    updateSettings({ theme: next })
    toast('界面主题已切换为：' + (next === 'dark' ? '深色' : '浅色'), 'success', 1800)
  }, '操作'))
  items.push(mk('action:backup', '快捷操作', '▤', '立即备份数据', '把数据目录备份到 data/backups', '备份 backup 数据', async () => {
    try {
      const r = await api.post('/api/system/backup', {})
      if (r && r.ok) toast('已备份 ' + r.files + ' 个文件', 'success', 3000)
      else toast((r && r.error) || '备份失败', 'error', 4000)
    } catch (e) { toast(e.message || '备份失败', 'error', 4000) }
  }, '操作'))
  items.push(mk('action:sync', '快捷操作', '☁', '同步到坚果云', '立即把本地数据推送到云盘', '同步 云盘 坚果云 sync', async () => {
    try {
      const r = await api.post('/api/sync/push')
      toast('已同步到坚果云' + (r && r.syncedAt ? ' · ' + new Date(r.syncedAt).toLocaleTimeString() : ''), 'success', 3000)
    } catch (e) { toast(e.message || '同步失败', 'error', 5000) }
  }, '操作'))
  items.push(mk('action:shortcuts', '快捷操作', '?', '快捷键与操作帮助', '查看全局快捷键说明', '快捷键 帮助 shortcut help', () => window.dispatchEvent(new CustomEvent('ops-open-shortcuts')), '操作'))

  // connections
  for (const c of (store.connections || [])) {
    const meta = TYPE_META[c.type] || {}
    items.push(mk('conn:' + c.id, '连接', meta.icon || '🗄', c.name || c.host, (meta.label || c.type) + ' · ' + (c.username ? c.username + '@' : '') + c.host + ':' + c.port, '连接 connection ' + c.type + ' ' + c.name + ' ' + c.host + ' ' + c.port, () => openConn(c), meta.label || c.type))
  }

  // notes
  for (const n of notes.value) {
    items.push(mk('note:' + n.id, '云笔记', n.type === 'sheet' ? '▦' : (n.type === 'markdown' ? '📝' : '📄'), n.name || '未命名笔记', '云笔记 · ' + (n.type === 'sheet' ? '表格' : n.type === 'markdown' ? 'Markdown' : '文档') + (n.content ? ' · ' + String(n.content).slice(0, 28) : ''), '笔记 note ' + n.name, () => { store.toolCat = 'notes'; store.toolKey = 'notes'; store.page = 'tools'; store.noteId = n.id; store.notesVersion = (store.notesVersion || 0) + 1 }, '云笔记'))
  }

  // sql library scripts
  for (const s of (sqlLib.scripts || [])) {
    items.push(mk('sql:' + s.id, 'SQL 库', '⌗', s.name || '未命名 SQL', 'SQL 库 · ' + (s.category || '未分类') + ' · ' + String(s.sql || '').replace(/\s+/g, ' ').slice(0, 38), 'sql 脚本 脚本库 ' + s.name + ' ' + (s.category || ''), () => { sqlLib.activeId = s.id; store.devLeftTab = 'sql'; go('dev') }, s.category || 'SQL'))
  }

  // saved API requests
  for (const it of apiSaved.value) {
    const r = it.request || {}
    items.push(mk('api:' + it.id, 'API 接口', '⇄', (r.method || 'GET') + ' ' + (it.name || '未命名接口'), (it.group || '默认') + ' · ' + (r.url || ''), 'api 接口 请求 ' + it.name + ' ' + (r.method || '') + ' ' + (r.url || ''), () => { store.apiPendingSaved = { nonce: Date.now(), item: it }; store.testTab = 'api'; go('test') }, (r.method || 'API')))
  }

  // calendar versions / requirements / todos
  for (const v of (plan.value.versions || [])) {
    items.push(mk('calver:' + v.id, '日历 / 版本', '🚀', '版本 ' + v.name + ' · ' + v.date, (v.desc || '') + ' · ' + (v.requirements || []).length + ' 个需求', '版本 版本记录 release ' + v.name, () => { store.calendarPending = { nonce: Date.now(), versionId: v.id }; go('calendar') }, '版本'))
    for (const r of (v.requirements || [])) {
      items.push(mk('calreq:' + r.id, '日历 / 版本', '🏷', r.title || '未命名需求', '需求 · ' + v.name + ' · ' + (r.status || ''), '需求 requirement ' + r.title + ' ' + (r.content || ''), () => { store.calendarPending = { nonce: Date.now(), versionId: v.id, reqId: r.id, reqTitle: r.title || '' }; go('calendar') }, v.name))
    }
  }
  for (const r of (plan.value.backlog || [])) {
    items.push(mk('calreq:' + r.id, '日历 / 版本', '🏷', r.title || '未命名需求', '需求池 · ' + (r.owner || '待分配'), '需求 需求池 ' + r.title + ' ' + (r.content || ''), () => { store.calendarPending = { nonce: Date.now(), versionId: 'backlog', reqId: r.id, reqTitle: r.title || '' }; go('calendar') }, '需求池'))
  }
  for (const t of (plan.value.todos || [])) {
    items.push(mk('caltodo:' + t.id, '日历 / 版本', t.done ? '✓' : '◻', t.title || '未命名待办', '待办 · ' + t.date + (t.time ? ' ' + t.time : ''), '待办 todo 日历 ' + t.title + ' ' + t.date, () => { store.calendarPending = { nonce: Date.now(), date: t.date }; go('calendar') }, '待办'))
  }

  // tools
  for (const t of ALL_TOOLS) {
    items.push(mk('tool:' + t.catKey + ':' + t.key, '工具箱', t.icon || '🧰', t.name, t.catLabel + ' · ' + (t.desc || ''), '工具 tool ' + t.catLabel + ' ' + t.name + ' ' + (t.desc || ''), () => { store.toolCat = t.catKey; store.toolKey = t.key; go('tools') }, t.catLabel))
  }
  return items
})

const GROUP_ORDER = ['最近使用', '页面', '快捷操作', '连接', '云笔记', 'SQL 库', 'API 接口', '日历 / 版本', '工具箱']

const groups = computed(() => {
  const tokens = q.value.trim().toLowerCase().split(/\s+/).filter(Boolean)
  let list = allItems.value
  if (tokens.length) list = list.filter((it) => tokens.every((t) => it.search.includes(t)))
  const rank = new Map(recentKeys.value.map((k, i) => [k, i]))
  if (!tokens.length) {
    const recent = recentKeys.value.map((k) => allItems.value.find((x) => x.key === k)).filter(Boolean)
    if (recent.length) {
      const set = new Set(recent.map((x) => x.key))
      const rest = list.filter((x) => !set.has(x.key))
      const map = new Map()
      for (const it of rest) {
        if (!map.has(it.group)) map.set(it.group, [])
        map.get(it.group).push(it)
      }
      const out = [{ label: '最近使用', items: recent.slice(0, 8) }]
      for (const g of GROUP_ORDER) {
        if (g !== '最近使用' && map.has(g)) out.push({ label: g, items: map.get(g) })
      }
      return out
    }
  } else {
    list = list.slice().sort((a, b) => {
      const ra = rank.has(a.key) ? rank.get(a.key) : 9999
      const rb = rank.has(b.key) ? rank.get(b.key) : 9999
      return ra - rb
    })
  }
  const map = new Map()
  for (const it of list) {
    if (!map.has(it.group)) map.set(it.group, [])
    map.get(it.group).push(it)
  }
  const out = []
  for (const g of GROUP_ORDER) {
    if (g !== '最近使用' && map.has(g)) out.push({ label: g, items: map.get(g) })
  }
  for (const [g, arr] of map) {
    if (!GROUP_ORDER.includes(g)) out.push({ label: g, items: arr })
  }
  return out
})
const flat = computed(() => groups.value.flatMap((g) => g.items))

watch(q, () => {
  active.value = 0
  nextTick(scrollActive)
})

function scrollActive() {
  nextTick(() => {
    const el = document.querySelector('.cmdk-item.active')
    if (el && el.scrollIntoView) el.scrollIntoView({ block: 'nearest' })
  })
}
function move(delta) {
  const list = flat.value
  if (!list.length) return
  active.value = (active.value + delta + list.length) % list.length
  scrollActive()
}
function selectByKey(key) {
  const i = flat.value.findIndex((x) => x.key === key)
  if (i >= 0) active.value = i
}
function remember(key) {
  const arr = [key, ...recentKeys.value.filter((x) => x !== key)].slice(0, 12)
  recentKeys.value = arr
  try { localStorage.setItem(RECENT_KEY, JSON.stringify(arr)) } catch (e) { /* ignore */ }
}
function runItem(it) {
  if (!it) return
  remember(it.key)
  emit('close')
  try {
    const res = it.run()
    if (res && typeof res.catch === 'function') res.catch((e) => toast((e && e.message) || '操作失败', 'error', 5000))
  } catch (e) {
    toast((e && e.message) || '操作失败', 'error', 5000)
  }
}
function onKey(e) {
  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
    e.preventDefault()
    move(e.key === 'ArrowDown' ? 1 : -1)
  } else if (e.key === 'Enter') {
    e.preventDefault()
    runItem(flat.value[active.value])
  } else if (e.key === 'Escape') {
    e.preventDefault()
    e.stopPropagation()
    emit('close')
  } else if (e.key === 'Tab') {
    e.preventDefault()
  }
}

function onGlobalKey(e) {
  const mod = e.ctrlKey || e.metaKey
  if (mod && !e.altKey && !e.shiftKey && (e.key === 'k' || e.key === 'K')) {
    e.preventDefault()
    e.stopPropagation()
    emit('close')
  }
}

onMounted(async () => {
  window.addEventListener('keydown', onGlobalKey, true)
  nextTick(() => { if (inputEl.value) inputEl.value.focus() })
  loading.value = true
  const tasks = [
    api.get('/api/notes').then((tree) => { const out = []; flattenNotes(Array.isArray(tree) ? tree : [], out); notes.value = out }).catch(() => {}),
    api.get('/api/api-request/saved').then((res) => { apiSaved.value = (res && res.items) || [] }).catch(() => {}),
    api.get('/api/plan').then((res) => { plan.value = { versions: (res && res.versions) || [], backlog: (res && res.backlog) || [], todos: (res && res.todos) || [] } }).catch(() => {}),
    loadSqlLib(true)
  ]
  await Promise.allSettled(tasks)
  loading.value = false
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onGlobalKey, true)
})
</script>

<template>
  <Teleport to="body">
    <div class="cmdk-mask" @mousedown.self="emit('close')">
      <div class="cmdk">
        <div class="cmdk-head">
          <span class="cmdk-ico">⌕</span>
          <input
            ref="inputEl"
            v-model="q"
            class="cmdk-input"
            placeholder="搜索页面、连接、笔记、SQL 库、接口、日历、工具或操作…"
            spellcheck="false"
            @keydown="onKey"
          />
          <span v-if="loading" class="cmdk-loading">加载中…</span>
          <span class="cmdk-esc">Esc</span>
        </div>
        <div class="cmdk-list">
          <template v-if="flat.length">
            <template v-for="g in groups" :key="g.label">
              <div class="cmdk-group">{{ g.label }} <span>{{ g.items.length }}</span></div>
              <button
                v-for="it in g.items"
                :key="it.key"
                type="button"
                class="cmdk-item"
                :class="{ active: flat[active] && flat[active].key === it.key }"
                @mouseenter="selectByKey(it.key)"
                @click="runItem(it)"
              >
                <span class="cmdk-item-ico">{{ it.icon }}</span>
                <span class="cmdk-item-main">
                  <span class="cmdk-item-title">{{ it.title }}</span>
                  <span v-if="it.sub" class="cmdk-item-sub">{{ it.sub }}</span>
                </span>
                <span v-if="it.tag" class="cmdk-item-tag">{{ it.tag }}</span>
              </button>
            </template>
          </template>
          <div v-else class="cmdk-empty">{{ loading ? '正在加载可搜索内容…' : '没有找到匹配项' }}</div>
        </div>
        <div class="cmdk-foot">
          <span>↑↓ 选择</span><span>Enter 打开</span><span>Esc 关闭</span>
          <span class="spacer"></span><span>Ctrl+K 随时唤起</span>
        </div>
      </div>
    </div>
  </Teleport>
</template>
