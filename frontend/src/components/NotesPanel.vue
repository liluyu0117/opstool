<script setup>
import { ref, reactive, computed, onMounted, watch, onBeforeUnmount } from 'vue'
import { api } from '../api.js'
import { store, openModal, openCtx, closeCtx } from '../store.js'
import { toast, copyText, fmtTime, askText, askConfirm } from '../ui.js'
import PanelResizer from './PanelResizer.vue'
import { usePanelWidth } from '../resize.js'

const notesW = usePanelWidth('notes-side', 252, 200, 480)
const mdWrapRef = ref(null)
const mdRatio = ref((() => {
  const v = Number(localStorage.getItem('ops_md_ratio') || 0.5)
  return v >= 0.2 && v <= 0.8 ? v : 0.5
})())
let mdDragging = false
function mdDown(e) {
  if (e.button !== 0) return
  e.preventDefault()
  mdDragging = true
  document.body.classList.add('panel-resizing')
  window.addEventListener('mousemove', mdMove)
  window.addEventListener('mouseup', mdUp)
}
function mdMove(e) {
  if (!mdDragging || !mdWrapRef.value) return
  const r = mdWrapRef.value.getBoundingClientRect()
  const ratio = Math.min(0.8, Math.max(0.2, (e.clientX - r.left) / r.width))
  mdRatio.value = Math.round(ratio * 100) / 100
}
function mdUp() {
  if (!mdDragging) return
  mdDragging = false
  document.body.classList.remove('panel-resizing')
  window.removeEventListener('mousemove', mdMove)
  window.removeEventListener('mouseup', mdUp)
  try { localStorage.setItem('ops_md_ratio', String(mdRatio.value)) } catch (e) { /* ignore */ }
}
function mdReset() {
  mdRatio.value = 0.5
  try { localStorage.setItem('ops_md_ratio', '0.5') } catch (e) { /* ignore */ }
}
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
    n.content = (n.content || '') + '\n![图片](https://example.com/demo.png)\n'
    scheduleSave(n)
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

// ---------- markdown ----------
function escHtml(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]))
}
function inlineMd(s) {
  return s
    .replace(/!\[([^\]]*)\]\(([^)]+)\)/g, '<span class="md-img">🖼 $1</span>')
    .replace(/\[([^\]]+)\]\(([^)]+)\)/g, '<span class="md-link">$1</span>')
    .replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    .replace(/`([^`]+)`/g, '<code class="md-ic">$1</code>')
}
function mdToHtml(md) {
  const lines = String(md || '').split('\n')
  let html = ''
  let inCode = false
  for (const raw of lines) {
    const line = escHtml(raw)
    if (line.trim().startsWith('```')) {
      if (inCode) { html += '</code></pre>'; inCode = false } else { html += '<pre class="md-code"><code>'; inCode = true }
      continue
    }
    if (inCode) { html += line + '\n'; continue }
    if (/^### /.test(line)) html += '<h3>' + inlineMd(line.slice(4)) + '</h3>'
    else if (/^## /.test(line)) html += '<h2>' + inlineMd(line.slice(3)) + '</h2>'
    else if (/^# /.test(line)) html += '<h1>' + inlineMd(line.slice(2)) + '</h1>'
    else if (/^\s*[-*] /.test(line)) html += '<div class="md-li">• ' + inlineMd(line.replace(/^\s*[-*] /, '')) + '</div>'
    else if (line.trim() === '') html += '<div class="md-p"></div>'
    else html += '<div class="md-p">' + inlineMd(line) + '</div>'
  }
  if (inCode) html += '</code></pre>'
  return html
}

const mdPreviewHtml = computed(() => {
  const n = selected.value
  if (!n) return ''
  return n.content ? mdToHtml(n.content) : '<div class="md-ph">支持 Markdown，可以写标题、列表、代码，也可以插入图片。</div>'
})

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
  if (mdDragging) mdUp()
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

      <div v-if="selected.type === 'markdown'" ref="mdWrapRef" class="md-wrap">
        <textarea v-model="selected.content" class="md-edit" :style="{ width: (mdRatio * 100) + '%', flex: '0 0 auto' }" spellcheck="false" placeholder="支持 Markdown，可以写标题、列表、代码，也可以插入图片。" @input="scheduleSave(selected)"></textarea>
        <div class="md-splitter" title="拖动调整编辑/预览宽度，双击恢复 1:1" @mousedown="mdDown" @dblclick="mdReset"></div>
        <div class="md-preview" v-html="mdPreviewHtml"></div>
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
