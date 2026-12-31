<script setup>
import { computed, defineAsyncComponent, onMounted, onBeforeUnmount, reactive, ref, nextTick, watch } from 'vue'
import { store, go, closeModal, closeCtx, handleCtxItem, loadConnections, openModal, ctxMenuHeight, openCtx } from './store.js'
import { ui, toast, answerAsk } from './ui.js'
import { applyTheme, settings, updateSettings } from './settings.js'
import { pageFind, openPageFind, closePageFind, runPageFind, nextPageFind } from './pageFind.js'

// 页面按需懒加载，减小首屏体积
const HomeView = defineAsyncComponent(() => import('./views/HomeView.vue'))
const OpsView = defineAsyncComponent(() => import('./views/OpsView.vue'))
const TestView = defineAsyncComponent(() => import('./views/TestView.vue'))
const ToolsView = defineAsyncComponent(() => import('./views/ToolsView.vue'))
const CalendarView = defineAsyncComponent(() => import('./views/CalendarView.vue'))
const SettingsView = defineAsyncComponent(() => import('./views/SettingsView.vue'))
import DevView from './views/DevView.vue'
import NewConnWizard from './components/NewConnWizard.vue'
import ConnEditModal from './components/ConnEditModal.vue'
import ShareModal from './components/ShareModal.vue'
import ShareCenterModal from './components/ShareCenterModal.vue'
import DockerModal from './components/DockerModal.vue'
import NoteModal from './components/NoteModal.vue'
import CommandPalette from './components/CommandPalette.vue'
import ShortcutsHelp from './components/ShortcutsHelp.vue'

const views = { home: HomeView, dev: DevView, ops: OpsView, test: TestView, tools: ToolsView, calendar: CalendarView, settings: SettingsView }
// Keep visited top-level pages mounted (hidden with v-show) so switching tabs never loses page state.
const visited = reactive({ [store.page]: true })
const paletteOpen = ref(false)
const shortcutsOpen = ref(false)
watch(() => store.page, (p) => {
  if (p) visited[p] = true
  if (pageFind.open) closePageFind()
})
const navs = [
  { key: 'home', label: '首页', icon: '🏠' },
  { key: 'dev', label: '开发', icon: '🗄️' },
  { key: 'ops', label: '运维', icon: '🖥️' },
  { key: 'test', label: '测试', icon: '🧪' },
  { key: 'tools', label: '工具箱', icon: '🧰' },
  { key: 'calendar', label: '日历', icon: '📅' },
  { key: 'settings', label: '设置', icon: '⚙️' }
]
const ACCENTS = [
  { key: 'mint', label: '薄荷绿' },
  { key: 'ocean', label: '海洋蓝' },
  { key: 'violet', label: '紫罗兰' },
  { key: 'sunset', label: '落日橙' },
  { key: 'forest', label: '森林绿' }
]
function setAccent(key) {
  updateSettings({ accent: key })
  const m = ACCENTS.find((a) => a.key === key)
  toast('已切换主题色：' + (m ? m.label : key), 'success', 1600)
}

const ctxStyle = computed(() => {
  if (!store.ctx) return {}
  const h = ctxMenuHeight(store.ctx.items)
  const x = Math.max(6, Math.min(store.ctx.x, window.innerWidth - 244))
  const y = Math.max(6, Math.min(store.ctx.y, window.innerHeight - h - 6))
  return { left: x + 'px', top: y + 'px' }
})
const ctxSubSide = computed(() => (store.ctx && store.ctx.x > window.innerWidth - 470 ? 'left' : 'right'))

const THEME_META = {
  light: { label: '浅色', icon: '☀' },
  dark: { label: '深色', icon: '☾' },
  system: { label: '跟随系统', icon: '◐' }
}
const themeMeta = computed(() => THEME_META[settings.theme] || THEME_META.light)
function setTheme(t) {
  updateSettings({ theme: t })
  const m = THEME_META[t] || THEME_META.light
  toast('界面主题已切换为：' + m.label, 'success', 1800)
}
function openThemeMenu(ev) {
  const rect = ev.currentTarget ? ev.currentTarget.getBoundingClientRect() : null
  const cur = settings.theme
  openCtx(ev, [
    { label: (cur === 'light' ? '✓ ' : '') + '☀ 浅色', action: () => setTheme('light') },
    { label: (cur === 'dark' ? '✓ ' : '') + '☾ 深色', action: () => setTheme('dark') },
    { label: (cur === 'system' ? '✓ ' : '') + '◐ 跟随系统', action: () => setTheme('system') },
    { sep: true },
    { label: '更多主题设置…', icon: '⚙', action: () => go('settings') }
  ], rect ? { anchorRect: rect } : {})
}

const askValue = ref('')
const askInput = ref(null)
watch(() => ui.ask, (v) => {
  if (!v) return
  askValue.value = v.kind === 'text' ? (v.value || '') : ''
  nextTick(() => {
    if (askInput.value) {
      askInput.value.focus()
      askInput.value.select()
    }
  })
})
function answerAskOk() {
  if (!ui.ask) return
  answerAsk(ui.ask.kind === 'confirm' ? true : askValue.value)
}

const findInputRef = ref(null)
function showPageFind() {
  openPageFind()
  try {
    const sel = window.getSelection && window.getSelection().toString().trim()
    if (sel && sel.length <= 120 && !sel.includes('\n')) {
      pageFind.query = sel
      runPageFind(sel)
    }
  } catch (e) { /* ignore */ }
  nextTick(() => {
    if (findInputRef.value) {
      findInputRef.value.focus()
      findInputRef.value.select()
    }
  })
}
function onFindInput(e) {
  runPageFind(e.target.value)
}

function isTypingTarget(t) {
  if (!t) return false
  const tag = (t.tagName || '').toLowerCase()
  if (tag === 'input' || tag === 'textarea' || tag === 'select') return true
  return !!(t.isContentEditable || (t.closest && t.closest('[contenteditable="true"]')))
}
function focusCurrentSearch() {
  const pages = Array.from(document.querySelectorAll('main > .page')).filter((p) => {
    const cs = getComputedStyle(p)
    return cs.display !== 'none' && cs.visibility !== 'hidden'
  })
  const root = pages[pages.length - 1]
  if (!root) return false
  const sels = [
    '.lp-search input', '.api-side-search input', '.search-box', '.cal-head input',
    'input[placeholder*="搜索"]', 'input[placeholder*="查找"]', 'input[placeholder*="筛选"]',
    '.audit-filters input', '.tr-top input[placeholder*="搜索"]', 'input[data-global-search]'
  ]
  for (const sel of sels) {
    const els = Array.from(root.querySelectorAll(sel)).filter((el) => {
      if (el.disabled || el.readOnly || el.type === 'hidden' || el.type === 'checkbox' || el.type === 'radio') return false
      const r = el.getBoundingClientRect()
      return r.width > 4 && r.height > 4 && getComputedStyle(el).visibility !== 'hidden'
    })
    if (els.length) {
      const el = els[0]
      el.focus()
      try { el.select() } catch (e) { /* ignore */ }
      return true
    }
  }
  return false
}
function toggleQuickTheme() {
  const next = settings.theme === 'dark' ? 'light' : 'dark'
  updateSettings({ theme: next })
  toast('界面主题已切换为：' + (next === 'dark' ? '深色' : '浅色'), 'success', 1600)
}

function onKey(e) {
  if (e.key === 'Escape') {
    if (paletteOpen.value) { paletteOpen.value = false; e.preventDefault(); return }
    if (shortcutsOpen.value) { shortcutsOpen.value = false; e.preventDefault(); return }
    if (pageFind.open) { closePageFind(); e.preventDefault(); return }
    if (ui.ask) answerAsk(null)
    else if (store.ctx) closeCtx()
    else if (store.modal) closeModal()
    window.dispatchEvent(new CustomEvent('ops-esc'))
    return
  }
  const mod = e.ctrlKey || e.metaKey
  const alt = e.altKey
  // Ctrl+K: global command palette
  if (mod && !alt && !e.shiftKey && (e.key === 'k' || e.key === 'K')) {
    e.preventDefault()
    e.stopPropagation()
    paletteOpen.value = !paletteOpen.value
    return
  }
  // Alt+1..7: top-level page shortcuts
  if (alt && !mod && !e.shiftKey && /^[1-7]$/.test(e.key || '')) {
    e.preventDefault()
    const target = navs[Number(e.key) - 1]
    if (target) go(target.key)
    return
  }
  // Alt+T: toggle light/dark theme
  if (alt && !mod && !e.shiftKey && (e.key === 't' || e.key === 'T')) {
    e.preventDefault()
    toggleQuickTheme()
    return
  }
  // Ctrl+1/2/3: dev left sidebar tabs
  if (mod && !alt && !e.shiftKey && /^[123]$/.test(e.key || '')) {
    e.preventDefault()
    const tabs = ['conn', 'sql', 'audit']
    store.devLeftTab = tabs[Number(e.key) - 1]
    go('dev')
    return
  }
  if (mod && !alt && !e.shiftKey) {
    const key = String(e.key || '').toLowerCase()
    if (key === 'f') {
      e.preventDefault()
      e.stopPropagation()
      paletteOpen.value = false
      showPageFind()
      return
    }
    if (key === 't') {
      e.preventDefault()
      if (paletteOpen.value) { paletteOpen.value = false; return }
      return
    }
    if (key === 'w') {
      e.preventDefault()
      if (paletteOpen.value) { paletteOpen.value = false; return }
      return
    }
  }
  if (!mod && !alt && !isTypingTarget(e.target)) {
    if (e.key === '/') {
      if (paletteOpen.value || shortcutsOpen.value) return
      if (focusCurrentSearch()) e.preventDefault()
      return
    }
    if (e.key === '?') {
      e.preventDefault()
      paletteOpen.value = false
      shortcutsOpen.value = true
    }
  }
}

function onOpenShortcuts() {
  shortcutsOpen.value = true
}

onMounted(() => {
  applyTheme()
  loadConnections().catch((e) => toast(e.message, 'error'))
  document.addEventListener('keydown', onKey, true)
  document.addEventListener('click', closeCtx)
  window.addEventListener('ops-open-shortcuts', onOpenShortcuts)
})

onBeforeUnmount(() => {
  document.removeEventListener('keydown', onKey, true)
  document.removeEventListener('click', closeCtx)
  window.removeEventListener('ops-open-shortcuts', onOpenShortcuts)
})
</script>

<template>
  <div class="app">
    <header class="topbar">
      <div class="brand" style="cursor: pointer" @click="go('home')">
        <div class="brand-mark">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round">
            <path d="M5 8l4 4-4 4M12 16h7" />
          </svg>
        </div>
        <div>
          <div class="brand-name">OpsTool</div>
          <div class="brand-sub">开发运维工作台</div>
        </div>
      </div>
      <nav class="topnav">
        <button v-for="n in navs" :key="n.key" :class="{ active: store.page === n.key }" @click="go(n.key)"><span class="ni">{{ n.icon }}</span>{{ n.label }}</button>
      </nav>
      <div class="top-actions">
        <div class="accent-switcher" title="切换界面强调色">
          <button v-for="a in ACCENTS" :key="a.key" class="accent-sw" :class="'as-' + a.key + (settings.accent === a.key ? ' on' : '')" :title="a.label" @click="setAccent(a.key)"></button>
        </div>
        <span class="env-pill"><span class="dot ok"></span> 本地模式</span>
        <button class="btn btn-ghost btn-sm top-cmdk-btn" title="全局命令面板（Ctrl+K）" @click="paletteOpen = true"><span class="cmdk-btn-ico">⌕</span> 搜索 <kbd>Ctrl K</kbd></button>
        <button class="btn btn-ghost btn-sm top-theme-btn" title="切换界面主题（浅色 / 深色 / 跟随系统）" @click="openThemeMenu($event)">{{ themeMeta.icon }} {{ themeMeta.label }}</button>
        <button class="btn btn-ghost btn-sm" @click="openModal({ type: 'share-center', tab: 'mine' })">⇄ 共享中心</button>
        <div class="avatar" title="本地用户">本</div>
      </div>
    </header>

    <div v-if="pageFind.open" class="find-bar" @keydown.stop>
      <span class="find-ico">⌕</span>
      <input
        ref="findInputRef"
        class="find-input"
        :value="pageFind.query"
        placeholder="在当前页面查找…（Enter 下一个 / Shift+Enter 上一个 / Esc 关闭）"
        spellcheck="false"
        @input="onFindInput"
        @keydown.enter.prevent="nextPageFind($event.shiftKey)"
        @keydown.esc.prevent.stop="closePageFind()"
      />
      <span class="find-count" :class="{ none: pageFind.query && !pageFind.total }">{{ pageFind.query ? (pageFind.total ? (pageFind.index + 1) + ' / ' + pageFind.total : '无结果') : '' }}</span>
      <button type="button" class="find-btn" title="上一个 (Shift+Enter)" :disabled="!pageFind.total" @click="nextPageFind(true)">↑</button>
      <button type="button" class="find-btn" title="下一个 (Enter)" :disabled="!pageFind.total" @click="nextPageFind(false)">↓</button>
      <button type="button" class="find-btn" title="关闭 (Esc)" @click="closePageFind()">✕</button>
    </div>

    <main>
      <!-- 所有已访问的顶部页面保持挂载：切换 tab 时保留各自页面的打开状态、筛选、编辑内容、弹窗与工作台信息 -->
      <template v-for="n in navs" :key="n.key">
        <component :is="views[n.key]" v-if="visited[n.key]" v-show="store.page === n.key" />
      </template>
    </main>

    <NewConnWizard v-if="store.modal?.type === 'conn-wizard'" />
    <ConnEditModal v-if="store.modal?.type === 'conn-edit'" :conn-id="store.modal.connId" />
    <ShareModal v-if="store.modal?.type === 'share'" :conn-id="store.modal.connId" />
    <ShareCenterModal v-if="store.modal?.type === 'share-center'" :initial-tab="store.modal.tab || 'mine'" />
    <DockerModal v-if="store.modal?.type === 'docker'" :docker-id="store.modal.dockerId" />
    <NoteModal v-if="store.modal?.type === 'note'" :note-type="store.modal.noteType" :parent-id="store.modal.parentId" />

    <div v-if="ui.ask" class="modal-mask" style="z-index: 430" @click.self="answerAsk(null)">
      <div class="modal" style="width: 440px">
        <div class="modal-head">
          <h3>{{ ui.ask.title }}</h3>
          <button class="btn btn-ghost btn-sm" @click="answerAsk(null)">✕</button>
        </div>
        <div class="modal-body" style="gap: 10px">
          <div v-if="ui.ask.kind === 'confirm'" style="font-size: 13px; color: var(--text); white-space: pre-wrap; line-height: 1.6">{{ ui.ask.message }}</div>
          <input
            v-else
            ref="askInput"
            class="input"
            v-model="askValue"
            :placeholder="ui.ask.placeholder || ''"
            @keydown.enter.prevent="answerAskOk"
            @keydown.esc.prevent="answerAsk(null)"
          />
        </div>
        <div class="modal-foot">
          <button class="btn" @click="answerAsk(null)">取消</button>
          <button class="btn btn-primary" @click="answerAskOk">{{ ui.ask.okLabel || '确定' }}</button>
        </div>
      </div>
    </div>

    <div v-if="store.ctx" class="ctx-menu" :style="ctxStyle" @click.stop>
      <template v-for="(it, i) in store.ctx.items" :key="i">
        <div v-if="it.sep" class="ctx-sep"></div>
        <div v-else-if="it.submenu" class="ctx-sub-wrap">
          <button class="ctx-item" :class="it.cls" :disabled="it.disabled">
            <span class="ci-ico">{{ it.icon || '' }}</span><span class="flex1">{{ it.label }}</span><span class="ctx-sub-arrow">▸</span>
          </button>
          <div class="ctx-sub" :class="'to-' + ctxSubSide">
            <button v-for="(s, j) in it.submenu" :key="j" class="ctx-item" :class="s.cls" :disabled="s.disabled" @click.stop="handleCtxItem(s)">
              <span class="ci-ico">{{ s.icon || '' }}</span><span>{{ s.label }}</span>
            </button>
          </div>
        </div>
        <button v-else class="ctx-item" :class="it.cls" :disabled="it.disabled" @click.stop="handleCtxItem(it)">
          <span class="ci-ico">{{ it.icon || '' }}</span><span>{{ it.label }}</span>
        </button>
      </template>
    </div>

    <CommandPalette v-if="paletteOpen" @close="paletteOpen = false" />
    <ShortcutsHelp v-if="shortcutsOpen" @close="shortcutsOpen = false" />

    <div class="toast-stack">
      <div v-for="t in ui.toasts" :key="t.id" class="toast" :class="'toast-' + t.type">
        <span class="toast-dot"></span><span>{{ t.message }}</span>
      </div>
    </div>
  </div>
</template>
