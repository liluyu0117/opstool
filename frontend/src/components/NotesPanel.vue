<script setup>
import { ref, reactive, computed, onMounted, watch, onBeforeUnmount, nextTick } from 'vue'
import { api } from '../api.js'
import { store, openModal, openCtx, closeCtx } from '../store.js'
import { toast, copyText, fmtTime, askText, askConfirm } from '../ui.js'
import PanelResizer from './PanelResizer.vue'
import { usePanelWidth } from '../resize.js'
import { settings, resolveTheme } from '../settings.js'
import Vditor from 'vditor'
import 'vditor/dist/index.css'

const notesW = usePanelWidth('notes-side', 252, 200, 480)
const tree = ref([])
const loading = ref(false)
const selCell = ref('A1')
const saveTimers = new Map()

const SHEET_COLS = ['A', 'B', 'C', 'D', 'E', 'F', 'G']
const SHEET_ROWS = 16
const SHEET_DEFAULT = { A1: '名称', B1: '数量', C1: '备注', A2: '示例 A', B2: '1', C2: '可编辑单元格', A3: '示例 B', B3: '2', C3: '点击单元格查看公式栏' }

function findNode(nodes, id) {
  for (const n of nodes || []) {
    if (n.id === id) return n
    if (n.type === 'folder') {
      const r = findNode(n.children, id)
      if (r) return r
    }
  }
  return null
}
function firstNoteId(nodes, preferMarkdown = true) {
  if (preferMarkdown) {
    for (const n of nodes || []) {
      if (n.type === 'markdown') return n.id
      if (n.type === 'folder') {
        const r = firstNoteId(n.children, true)
        if (r) return r
      }
    }
  }
  for (const n of nodes || []) {
    if (n.type !== 'folder') return n.id
    if (n.type === 'folder') {
      const r = firstNoteId(n.children, false)
      if (r) return r
    }
  }
  return ''
}

const filterTree = computed(() => {
  const q = (store.noteSearch || '').trim().toLowerCase()
  if (!q) return tree.value
  const filt = (nodes) => {
    const out = []
    for (const n of nodes || []) {
      if (n.type === 'folder') {
        const kids = filt(n.children || [])
        if ((n.name || '').toLowerCase().includes(q) || kids.length) out.push({ ...n, children: kids })
      } else if (((n.name || '') + ' ' + (n.content || '')).toLowerCase().includes(q)) out.push(n)
    }
    return out
  }
  return filt(tree.value)
})

const flatRows = computed(() => {
  const out = []
  const searching = !!(store.noteSearch || '').trim()
  const walk = (nodes, depth) => {
    for (const n of nodes || []) {
      out.push({ node: n, depth })
      if (n.type === 'folder') {
        if (searching || n.expanded) walk(n.children, depth + 1)
      }
    }
  }
  walk(filterTree.value, 0)
  return out
})

const selected = computed(() => {
  const n = findNode(tree.value, store.noteId)
  return n && n.type !== 'folder' ? n : null
})

const noteEmpty = computed(() => !firstNoteId(tree.value))

function preview(n) {
  if (n.type === 'folder') return (n.children?.length || 0) + ' 个笔记'
  if (n.type === 'sheet') return '协同表格'
  const txt = (n.content || '').replace(/[#>*`\-\[\]!()]/g, ' ').replace(/\s+/g, ' ').trim()
  return txt.slice(0, 34) || (n.type === 'markdown' ? '空白笔记' : '空白文档')
}

const ICONS = { folder: '📁', doc: '📄', markdown: '📝', sheet: '▦' }

async function loadTree() {
  loading.value = true
  try {
    tree.value = await api.get('/api/notes')
    if (!findNode(tree.value, store.noteId) || findNode(tree.value, store.noteId)?.type === 'folder') {
      store.noteId = firstNoteId(tree.value) || ''
    }
  } catch (e) {
    toast(e.message, 'error')
  } finally {
    loading.value = false
  }
}

async function toggleFolder(n) {
  if (!n.type === 'folder') return
  n.expanded = !n.expanded
  try {
    await api.put(`/api/notes/${encodeURIComponent(n.id)}`, { expanded: n.expanded })
  } catch (e) {
    toast(e.message, 'error')
  }
}

function openNote(n) {
  if (n.type === 'folder') {
    toggleFolder(n)
    return
  }
  store.noteId = n.id
}

function scheduleSave(note) {
  const id = note.id
  clearTimeout(saveTimers.get(id))
  saveTimers.set(id, setTimeout(() => { saveNote(note) }, 700))
}

async function saveNote(note) {
  try {
    const body = { name: note.name || '无标题', content: note.content || '' }
    if (note.type === 'sheet') body.cells = note.cells || {}
    await api.put(`/api/notes/${encodeURIComponent(note.id)}`, body)
  } catch (e) {
    toast('保存失败: ' + e.message, 'error')
  }
}

function onTitleInput(note) {
  scheduleSave(note)
}

function insertImage() {
  const n = selected.value
  if (!n) return
  if (n.type === 'markdown') {
    if (vditor) {
      vditor.insertValue('\n![图片](https://example.com/demo.png)\n')
    } else {
      n.content = (n.content || '') + '\n![图片](https://example.com/demo.png)\n'
      scheduleSave(n)
    }
    toast('已插入图片占位', 'success')
  } else {
    toast('仅 Markdown 笔记支持插入图片')
  }
}

async function togglePin(n) {
  try {
    n.pinned = !n.pinned
    await api.put(`/api/notes/${encodeURIComponent(n.id)}`, { pinned: n.pinned })
    toast(n.pinned ? '已置顶' : '已取消置顶')
    await loadTree()
  } catch (e) {
    toast(e.message, 'error')
  }
}

function noteCtx(ev, n) {
  openCtx(ev, [
    { label: '打开笔记', icon: '▤', cls: 'load', action: () => openNote(n) },
    { label: n.pinned ? '取消置顶' : '置顶', icon: '★', action: () => togglePin(n) },
    { sep: true },
    { label: '命名', icon: '✎', action: () => renameNode(n) },
    { label: '创建副本', icon: '⧉', action: () => duplicateNote(n) },
    { label: '复制标题', icon: '⎘', action: () => copyText(n.name || '', '标题') },
    { sep: true },
    { label: '删除笔记', icon: '✕', cls: 'danger', action: () => deleteNote(n) }
  ])
}

function folderCtx(ev, n) {
  openCtx(ev, [
    { label: '打开文件夹', icon: '▤', cls: 'load', action: () => { n.expanded = true; api.put(`/api/notes/${n.id}`, { expanded: true }).catch(() => {}) } },
    { label: '命名', icon: '✎', action: () => renameNode(n) },
    { label: '复制名称', icon: '⎘', action: () => copyText(n.name || '', '名称') },
    { sep: true },
    { label: '删除文件夹', icon: '✕', cls: 'danger', action: () => deleteNote(n) }
  ])
}

function treeCtx(ev) {
  openCtx(ev, [
    { label: '新建笔记', icon: '📝', cls: 'load', action: () => openModal({ type: 'note', noteType: 'markdown', parentId: '' }) },
    { label: '新建文件夹', icon: '📁', action: () => openModal({ type: 'note', noteType: 'folder', parentId: '' }) },
    { sep: true },
    { label: '刷新', icon: '↻', action: () => loadTree() }
  ])
}

async function renameNode(n) {
  const name = await askText(n.type === 'folder' ? '重命名文件夹' : '重命名笔记', n.name || '无标题')
  if (!name || !name.trim()) return
  try {
    await api.put(`/api/notes/${encodeURIComponent(n.id)}`, { name: name.trim() })
    n.name = name.trim()
    toast('已重命名', 'success')
  } catch (e) {
    toast(e.message, 'error')
  }
}

async function duplicateNote(n) {
  try {
    const copy = await api.post(`/api/notes/${encodeURIComponent(n.id)}/duplicate`)
    await loadTree()
    if (copy && copy.type !== 'folder') store.noteId = copy.id
    toast('已创建副本', 'success')
  } catch (e) {
    toast(e.message, 'error')
  }
}

async function deleteNote(n) {
  const isFolder = n.type === 'folder'
  const tip = isFolder ? `确定删除文件夹「${n.name}」及其中的笔记吗？` : `确定删除笔记「${n.name || '无标题'}」吗？`
  if (!(await askConfirm(tip, isFolder ? '删除文件夹' : '删除笔记'))) return
  try {
    await api.del(`/api/notes/${encodeURIComponent(n.id)}`)
    if (store.noteId === n.id) store.noteId = ''
    await loadTree()
    toast(isFolder ? '已删除文件夹' : '已删除笔记', 'success')
  } catch (e) {
    toast(e.message, 'error')
  }
}

// ---------- markdown：Vditor 即时渲染（IR 模式，Typora 风格所见即所得） ----------
const vdRef = ref(null)
let vditor = null
let vditing = false

function applyVdTheme() {
  if (!vditor) return
  try {
    const dark = resolveTheme() === 'dark'
    vditor.setTheme(dark ? 'dark' : 'classic', dark ? 'dark' : 'light', dark ? 'native' : 'github')
  } catch (e) { /* ignore */ }
}

function destroyVditor() {
  if (!vditor) return
  try { vditor.destroy() } catch (e) { /* ignore */ }
  vditor = null
}

function initVditor() {
  const n = selected.value
  if (!n || n.type !== 'markdown' || !vdRef.value) {
    destroyVditor()
    return
  }
  destroyVditor()
  vditing = true
  try {
    vditor = new Vditor(vdRef.value, {
      mode: 'ir',
      cdn: '/vditor',
      value: n.content || '',
      height: '100%',
      minHeight: 240,
      placeholder: '支持 Markdown，可以写标题、列表、代码，也可以插入图片…（即时渲染，边写边看）',
      cache: { enable: false },
      icon: 'ant',
      toolbar: ['headings', 'bold', 'italic', 'strike', '|', 'list', 'ordered-list', 'check', 'outdent', 'indent', '|', 'quote', 'line', 'code', 'inline-code', 'link', 'table', '|', 'undo', 'redo'],
      toolbarConfig: { pin: true },
      outline: { enable: false },
      preview: { delay: 100, hljs: { style: 'github', lineNumber: false } },
      input: (value) => {
        if (!vditing && selected.value && selected.value.type === 'markdown' && selected.value.id === n.id) {
          if (selected.value.content !== value) {
            selected.value.content = value
            scheduleSave(selected.value)
          }
        }
      },
      after: () => {
        vditing = false
        applyVdTheme()
      }
    })
  } catch (e) {
    vditor = null
    toast('Markdown 编辑器初始化失败：' + ((e && e.message) || e), 'error', 4000)
  }
}

watch(
  () => [store.noteId, selected.value && selected.value.type],
  async () => {
    await nextTick()
    initVditor()
  },
  { immediate: true }
)
watch(() => settings.theme, () => applyVdTheme())

// ---------- sheet ----------
function cellVal(ref) {
  const n = selected.value
  if (!n) return ''
  const cells = { ...SHEET_DEFAULT, ...(n.cells || {}) }
  return cells[ref] ?? ''
}
function setCell(ref, val) {
  const n = selected.value
  if (!n) return
  if (!n.cells) n.cells = {}
  n.cells = { ...SHEET_DEFAULT, ...n.cells, [ref]: val }
  scheduleSave(n)
}
function setCellFromBar(ref, val) {
  setCell(ref, val)
}
function selCellVal() {
  return cellVal(selCell.value)
}

onMounted(loadTree)
watch(() => store.notesVersion, async () => {
  await loadTree()
  if (store.noteId && !findNode(tree.value, store.noteId)) store.noteId = firstNoteId(tree.value) || ''
})
watch(() => store.noteId, () => { selCell.value = 'A1' })
onBeforeUnmount(() => {
  for (const t of saveTimers.values()) clearTimeout(t)
  destroyVditor()
})
</script>

<template>
  <aside class="list-panel notes-side" :style="{ width: notesW + 'px' }">
    <div class="lp-head">
      <div class="lp-title">云笔记</div>
      <button class="btn btn-primary btn-sm" @click="openModal({ type: 'note', noteType: 'markdown', parentId: '' })">＋ 新建</button>
    </div>
    <div class="lp-search">
      <input v-model="store.noteSearch" class="input" placeholder="搜索笔记" />
    </div>
    <div class="lp-scroll" @contextmenu="treeCtx($event)">
      <template v-for="row in flatRows" :key="row.node.id">
        <div
          class="note-row"
          :class="{ active: store.noteId === row.node.id }"
          :style="{ paddingLeft: 6 + row.depth * 16 + 'px' }"
          @click="openNote(row.node)"
          @contextmenu="(ev) => { ev.stopPropagation(); (row.node.type === 'folder' ? folderCtx : noteCtx)(ev, row.node) }"
        >
          <span class="note-caret">{{ row.node.type === 'folder' ? ((row.node.expanded || store.noteSearch) ? '▾' : '▸') : '' }}</span>
          <span class="note-ico">{{ ICONS[row.node.type] || '📄' }}</span>
          <div class="note-main">
            <div class="note-title"><span class="note-title-txt">{{ row.node.name || '无标题' }}</span><span v-if="row.node.pinned" class="pin-badge">置顶</span></div>
            <div class="note-preview">{{ preview(row.node) }}</div>
          </div>
          <span class="note-time">{{ row.node.updated ? fmtTime(row.node.updated).slice(5, 16) : '' }}</span>
        </div>
      </template>
      <div v-if="!flatRows.length" class="lp-empty" style="padding: 20px 10px; text-align: center">{{ store.noteSearch.trim() ? '没有匹配的笔记' : '还没有笔记' }}</div>
    </div>
    <div class="lp-foot">已保存在本机数据目录 notes.json（应用安装目录/data）</div>
  </aside>
  <PanelResizer v-model="notesW" :min="200" :max="480" :default-width="252" />

  <section class="main-panel notes-main">
    <template v-if="selected">
      <div class="note-editor-head">
        <div class="ne-left">
          <input v-model="selected.name" class="note-title-input" placeholder="无标题" spellcheck="false" @input="onTitleInput(selected)" />
          <div class="note-sync"><span class="dot ok"></span> 已保存在本机 <span class="hint">· {{ selected.type === 'sheet' ? '协同表格' : selected.type === 'markdown' ? 'Markdown' : '空白文档' }}</span></div>
        </div>
        <div class="ne-actions">
          <button class="btn btn-sm" @click="insertImage">🖼 图片</button>
          <button class="btn btn-sm" :class="selected.pinned ? 'toggle on' : 'toggle'" @click="togglePin(selected)">{{ selected.pinned ? '已置顶' : '置顶' }}</button>
        </div>
      </div>

      <div v-if="selected.type === 'markdown'" class="md-wrap md-wysiwyg">
        <div ref="vdRef" class="md-vditor"></div>
      </div>

      <textarea v-else-if="selected.type === 'doc'" v-model="selected.content" class="doc-edit" spellcheck="false" placeholder="开始输入内容…" @input="scheduleSave(selected)"></textarea>

      <div v-else-if="selected.type === 'sheet'" class="sheet-wrap">
        <div class="sheet-toolbar">
          <button class="sheet-tabbtn on">开始</button>
          <button class="sheet-tabbtn" @click="toast('公式（后续版本支持）')">公式</button>
          <button class="sheet-tabbtn" @click="toast('视图（后续版本支持）')">视图</button>
          <span class="hint">协同表格 · 点击单元格直接编辑，自动保存</span>
        </div>
        <div class="sheet-formula">
          <span class="sheet-namebox">{{ selCell }}</span>
          <span class="sheet-fx">fx</span>
          <input class="input" :value="selCellVal()" placeholder="单元格内容" @change="setCellFromBar(selCell, $event.target.value)" />
        </div>
        <div class="sheet-grid">
          <table class="sheet-table">
            <colgroup><col style="width: 38px" /><col v-for="c in SHEET_COLS" :key="c" style="width: 120px" /></colgroup>
            <thead>
              <tr><th class="sheet-rh"></th><th v-for="c in SHEET_COLS" :key="c">{{ c }}</th></tr>
            </thead>
            <tbody>
              <tr v-for="r in SHEET_ROWS" :key="r">
                <th class="sheet-rh">{{ r }}</th>
                <td v-for="c in SHEET_COLS" :key="c" :class="{ sel: selCell === c + r }">
                  <input
                    class="sheet-input"
                    :data-ref="c + r"
                    :value="cellVal(c + r)"
                    @focus="selCell = c + r"
                    @change="setCell(c + r, $event.target.value)"
                  />
                </td>
              </tr>
            </tbody>
          </table>
        </div>
        <div class="sheet-foot">
          <span class="sheet-sheet-tab">Sheet1</span>
          <span class="flex1"></span>
          <span>{{ SHEET_COLS.length }} 列 × {{ SHEET_ROWS }} 行</span>
        </div>
      </div>
    </template>

    <div v-else-if="noteEmpty" class="ws-empty">
      <div class="we-icon">📝</div>
      <h3>还是空的</h3>
      <p>创建第一篇笔记</p>
      <button class="btn btn-primary btn-sm" @click="openModal({ type: 'note', noteType: 'markdown', parentId: '' })">＋ 新建笔记</button>
    </div>
    <div v-else class="ws-empty">
      <div class="we-icon">📝</div>
      <h3>选择或创建一篇笔记</h3>
      <p>在左侧选择笔记，或新建空白文档 / Markdown / 协同表格</p>
      <button class="btn btn-primary btn-sm" @click="openModal({ type: 'note', noteType: 'markdown', parentId: '' })">＋ 新建笔记</button>
    </div>
  </section>
</template>
