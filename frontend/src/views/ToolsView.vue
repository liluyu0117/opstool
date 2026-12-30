<script setup>
import { computed, ref, onMounted, watch } from 'vue'
import { store } from '../store.js'
import { toast } from '../ui.js'
import DevTools from '../components/DevTools.vue'
import ConvertTools from '../components/ConvertTools.vue'
import EncryptTools from '../components/EncryptTools.vue'
import WebTools from '../components/WebTools.vue'
import OfficeTools from '../components/OfficeTools.vue'
import NotesPanel from '../components/NotesPanel.vue'
import PanelResizer from '../components/PanelResizer.vue'
import { usePanelWidth } from '../resize.js'
import { CATS as TOOL_CATS_REG, DEV_TOOLS as DEV_TOOLS_REG, ALL_TOOLS } from '../toolRegistry.js'

const toolsW = usePanelWidth('tools-side', 212, 160, 420)
const CATS = TOOL_CATS_REG
const DEV_TOOLS = DEV_TOOLS_REG

// The toolbox sidebar can be folded into a slim icon rail in ANY category (including 云笔记).
// It only collapses when the user clicks «; the choice is remembered across reloads.
const RAIL_KEY = 'ops_tools_rail_collapsed'
const railCollapsed = ref((() => {
  try { return localStorage.getItem(RAIL_KEY) === '1' } catch (e) { return false }
})())
const railMode = computed(() => railCollapsed.value)

function persistRail() {
  try { localStorage.setItem(RAIL_KEY, railCollapsed.value ? '1' : '0') } catch (e) { /* ignore */ }
}
function collapseRail() {
  railCollapsed.value = true
  persistRail()
}
function expandRail() {
  railCollapsed.value = false
  persistRail()
}

const currentCat = computed(() => CATS.find((c) => c.key === store.toolCat) || CATS[0])
const currentTool = computed(() => {
  if (store.toolCat === 'notes') return { key: 'notes', icon: '📝', name: '云笔记', desc: '' }
  const c = currentCat.value
  return (c.tools || []).find((t) => t.key === store.toolKey) || (c.tools || [])[0] || DEV_TOOLS[0]
})

const collapsedCats = ref([])
function isCatCollapsed(k) {
  return collapsedCats.value.includes(k)
}
function ensureToolForCat(k) {
  const c = CATS.find((x) => x.key === k)
  if (!c || !c.tools) return
  if (!c.tools.some((t) => t.key === store.toolKey)) {
    store.toolKey = c.tools[0].key
  }
}
function toggleCat(k) {
  if (store.toolCat === k) {
    const i = collapsedCats.value.indexOf(k)
    if (i >= 0) collapsedCats.value.splice(i, 1)
    else collapsedCats.value.push(k)
  } else {
    store.toolCat = k
    const i = collapsedCats.value.indexOf(k)
    if (i >= 0) collapsedCats.value.splice(i, 1)
    ensureToolForCat(k)
  }
}
function setCat(k) {
  if (k === 'notes') {
    store.toolCat = 'notes'
    return
  }
  store.toolCat = k
  const i = collapsedCats.value.indexOf(k)
  if (i >= 0) collapsedCats.value.splice(i, 1)
  ensureToolForCat(k)
}
const toolSearch = ref('')
const FAV_KEY = 'ops_tool_fav_v1'
const RECENT_KEY = 'ops_tool_recent_v1'
function readList(key) {
  try {
    const arr = JSON.parse(localStorage.getItem(key) || '[]')
    return Array.isArray(arr) ? arr.filter((x) => typeof x === 'string') : []
  } catch (e) { return [] }
}
const favIds = ref(readList(FAV_KEY))
const recentIds = ref(readList(RECENT_KEY))
const ALL_SEARCH = computed(() => [
  { id: 'notes:notes', catKey: 'notes', key: 'notes', icon: '📝', name: '云笔记', catLabel: '云笔记', desc: 'Markdown / 文档 / 协同表格' },
  ...ALL_TOOLS.map((t) => ({ id: t.catKey + ':' + t.key, catKey: t.catKey, key: t.key, icon: t.icon, name: t.name, catLabel: t.catLabel, desc: t.desc }))
])
const currentId = computed(() => store.toolCat === 'notes' ? 'notes:notes' : (store.toolCat + ':' + store.toolKey))
const isCurrentFav = computed(() => favIds.value.includes(currentId.value))
function persistFav() { try { localStorage.setItem(FAV_KEY, JSON.stringify(favIds.value)) } catch (e) { /* ignore */ } }
function persistRecent() { try { localStorage.setItem(RECENT_KEY, JSON.stringify(recentIds.value)) } catch (e) { /* ignore */ } }
function toggleFav(id) {
  const i = favIds.value.indexOf(id)
  if (i >= 0) favIds.value.splice(i, 1)
  else favIds.value.push(id)
  persistFav()
  toast(i >= 0 ? '已取消收藏' : '已收藏工具', 'success', 1500)
}
function rememberTool(id) {
  if (!id) return
  const arr = [id, ...recentIds.value.filter((x) => x !== id)].slice(0, 6)
  recentIds.value = arr
  persistRecent()
}
function openById(id) {
  const it = ALL_SEARCH.value.find((x) => x.id === id)
  if (!it) return
  toolSearch.value = ''
  if (it.catKey === 'notes') setCat('notes')
  else openTool(it.key, it.catKey)
}
const searchResults = computed(() => {
  const tokens = toolSearch.value.trim().toLowerCase().split(/\s+/).filter(Boolean)
  if (!tokens.length) return []
  return ALL_SEARCH.value.filter((t) => {
    const hay = (t.name + ' ' + t.desc + ' ' + t.catLabel).toLowerCase()
    return tokens.every((tk) => hay.includes(tk))
  })
})
const favItems = computed(() => favIds.value.map((id) => ALL_SEARCH.value.find((x) => x.id === id)).filter(Boolean))
const recentItems = computed(() => recentIds.value.map((id) => ALL_SEARCH.value.find((x) => x.id === id)).filter(Boolean))

function openTool(k, catKey) {
  store.toolCat = catKey
  store.toolKey = k
  rememberTool(catKey + ':' + k)
  if (catKey !== 'notes') {
    const i = collapsedCats.value.indexOf(catKey)
    if (i >= 0) collapsedCats.value.splice(i, 1)
  }
}

watch(() => [store.toolCat, store.toolKey], () => {
  if (store.toolCat) rememberTool(store.toolCat === 'notes' ? 'notes:notes' : (store.toolCat + ':' + store.toolKey))
})

onMounted(() => {
  if (store.toolCat && store.toolCat !== 'notes') ensureToolForCat(store.toolCat)
  rememberTool(currentId.value)
})
</script>

<template>
  <div class="page active">
    <div class="split" :class="{ 'notes-tool': store.toolCat === 'notes' }">
      <aside class="list-panel tools-side" :class="{ 'tools-rail-mode': railMode }" :style="{ width: (railMode ? 58 : toolsW) + 'px' }">
        <div v-if="railMode" class="tools-rail">
          <button class="rail-btn rail-toggle" title="展开工具箱" @click="expandRail">☰</button>
          <button class="rail-btn" :class="{ active: store.toolCat === 'notes' }" title="云笔记" @click="setCat('notes')">📝</button>
          <button v-for="c in CATS" :key="c.key" class="rail-btn" :class="{ active: store.toolCat === c.key }" :title="c.label" @click="setCat(c.key)">{{ c.icon }}</button>
        </div>
        <template v-else>
        <div class="lp-head">
          <div class="lp-title">工具箱</div>
          <button class="btn btn-ghost btn-sm icon-only" title="收起工具箱为图标栏，给右侧内容腾出更多空间" @click="collapseRail">«</button>
        </div>
        <div class="lp-search">
          <input v-model="toolSearch" class="input" placeholder="搜索工具名称 / 说明" data-global-search />
        </div>
        <div class="lp-scroll tools-tree">
          <template v-if="toolSearch.trim()">
            <div class="tool-section-title">搜索结果 <span>{{ searchResults.length }}</span></div>
            <button v-for="t in searchResults" :key="t.id" class="tool-search-item" :class="{ active: currentId === t.id }" @click="openById(t.id)">
              <span class="tool-ico">{{ t.icon }}</span>
              <span class="tool-search-main"><span class="tool-item-name">{{ t.name }}</span><span class="tool-search-cat">{{ t.catLabel }} · {{ t.desc }}</span></span>
              <span class="tool-fav-btn" :class="{ on: favIds.includes(t.id) }" title="收藏 / 取消收藏" @click.stop="toggleFav(t.id)">{{ favIds.includes(t.id) ? '★' : '☆' }}</span>
            </button>
            <div v-if="!searchResults.length" class="lp-empty">没有匹配的工具</div>
          </template>
          <template v-else>
            <template v-if="favItems.length">
              <div class="tool-section-title">收藏 <span>{{ favItems.length }}</span></div>
              <button v-for="t in favItems" :key="'fav-' + t.id" class="tool-item" :class="{ active: currentId === t.id }" title="右键取消收藏" @click="openById(t.id)" @contextmenu.prevent="toggleFav(t.id)">
                <span class="tool-ico">{{ t.icon }}</span><span class="tool-item-name">{{ t.name }}</span><span class="tool-fav-mark">★</span>
              </button>
              <div class="tool-sep"></div>
            </template>
            <template v-if="recentItems.length">
              <div class="tool-section-title">最近使用</div>
              <button v-for="t in recentItems" :key="'rec-' + t.id" class="tool-item" :class="{ active: currentId === t.id }" @click="openById(t.id)">
                <span class="tool-ico">{{ t.icon }}</span><span class="tool-item-name">{{ t.name }}</span>
              </button>
              <div class="tool-sep"></div>
            </template>
            <div class="tool-cat-block">
              <button class="tool-cat" :class="{ active: store.toolCat === 'notes' }" @click="setCat('notes')">
                <span class="cat-caret"></span><span class="tool-cat-ico">📝</span><span class="tool-cat-name">云笔记</span>
              </button>
            </div>
            <div class="tool-sep"></div>
            <div v-for="c in CATS" :key="c.key" class="tool-cat-block">
              <button
                class="tool-cat"
                :class="{ active: store.toolCat === c.key }"
                :title="store.toolCat === c.key ? (isCatCollapsed(c.key) ? '点击展开 ' + c.label + ' 工具列表' : '点击折叠 ' + c.label + ' 工具列表') : c.label"
                @click="toggleCat(c.key)"
              >
                <span class="cat-caret">{{ store.toolCat === c.key ? (isCatCollapsed(c.key) ? '▸' : '▾') : '▸' }}</span>
                <span class="tool-cat-ico">{{ c.icon }}</span>
                <span class="tool-cat-name">{{ c.label }}</span>
              </button>
              <div v-if="store.toolCat === c.key && !isCatCollapsed(c.key)" class="tool-cat-list">
                <button v-for="t in c.tools" :key="t.key" class="tool-item" :class="{ active: store.toolKey === t.key }" @click="openTool(t.key, c.key)">
                  <span class="tool-ico">{{ t.icon }}</span><span class="tool-item-name">{{ t.name }}</span>
                </button>
              </div>
            </div>
          </template>
        </div>
        <div class="lp-foot">工具全部在本地运行 · 不依赖外部服务</div>
        </template>
      </aside>
      <PanelResizer v-if="!railMode" v-model="toolsW" :min="160" :max="420" :default-width="212" />

      <NotesPanel v-if="store.toolCat === 'notes'" />

      <section v-else class="main-panel tool-main">
        <div class="tool-head">
          <div class="tool-ic">{{ currentTool.icon }}</div>
          <div style="min-width:0"><h2>{{ currentTool.name }}</h2><p>{{ currentTool.desc }}</p></div>
          <button class="tool-head-fav" :class="{ on: isCurrentFav }" :title="isCurrentFav ? '取消收藏' : '收藏当前工具'" @click="toggleFav(currentId)">{{ isCurrentFav ? '★ 已收藏' : '☆ 收藏' }}</button>
        </div>
        <div class="tool-body" :class="{ 'tool-body-fill': store.toolCat === 'dev' && currentTool.key === 'json' }">
          <DevTools v-if="store.toolCat === 'dev'" :tool="currentTool.key" />
          <ConvertTools v-else-if="store.toolCat === 'convert'" :tool="currentTool.key" />
          <EncryptTools v-else-if="store.toolCat === 'encrypt'" :tool="currentTool.key" />
          <WebTools v-else-if="store.toolCat === 'web'" :tool="currentTool.key" />
          <OfficeTools v-else-if="store.toolCat === 'office'" :tool="currentTool.key" />
        </div>
      </section>
    </div>
  </div>
</template>
