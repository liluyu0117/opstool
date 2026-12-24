<script setup>
import { ref } from 'vue'
import { api } from '../api.js'
import { store, closeModal } from '../store.js'
import { toast } from '../ui.js'

const props = defineProps({ noteType: { type: String, default: 'markdown' }, parentId: { type: String, default: '' } })
const type = ref(props.noteType || 'markdown')
const name = ref('')
const saving = ref(false)

const TYPES = [
  { key: 'doc', label: '空白文档', desc: '纯文本简单记录', icon: '📄', ready: true },
  { key: 'markdown', label: 'Markdown', desc: '标题、列表、代码', icon: '📝', ready: true },
  { key: 'mind', label: '脑图', desc: '后续支持', icon: '🧠', ready: false },
  { key: 'flow', label: '流程图', desc: '后续支持', icon: '◇', ready: false },
  { key: 'sheet', label: '协同表格', desc: '单元格与公式', icon: '▦', ready: true },
  { key: 'whiteboard', label: '白板', desc: '后续支持', icon: '◻', ready: false },
  { key: 'folder', label: '文件夹', desc: '用于归类笔记', icon: '📁', ready: true }
]

function pick(t) {
  if (!t.ready) {
    toast(t.label + ' 类型后续版本支持')
    return
  }
  type.value = t.key
}

async function create() {
  saving.value = true
  try {
    const node = await api.post('/api/notes', { type: type.value, name: name.value.trim(), parentId: props.parentId || '' })
    store.notesVersion = (store.notesVersion || 0) + 1
    if (node.type !== 'folder') store.noteId = node.id
    closeModal()
    toast(node.type === 'folder' ? '文件夹已创建' : '笔记已创建', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="modal-mask" @click.self="closeModal">
    <div class="modal" style="width: 680px">
      <div class="modal-head">
        <h3>新建笔记</h3>
        <button class="btn btn-ghost btn-sm" @click="closeModal">✕</button>
      </div>
      <div class="modal-body">
        <div class="note-type-grid">
          <button v-for="t in TYPES" :key="t.key" type="button" class="note-type-card" :class="{ active: type === t.key, disabled: !t.ready }" @click="pick(t)">
            <div class="nt-icon">{{ t.icon }}</div>
            <div class="nt-name">{{ t.label }}<span v-if="!t.ready" class="nt-soon">规划中</span></div>
            <div class="nt-desc">{{ t.desc }}</div>
          </button>
        </div>
        <div class="field">
          <label>{{ type === 'folder' ? '文件夹名称' : '文件名称' }}</label>
          <input v-model="name" class="input" :placeholder="type === 'folder' ? '文件夹名称' : '文件名称'" @keyup.enter="create" />
        </div>
        <div class="hint">留空将使用默认名称（无标题 / 新建文件夹）</div>
      </div>
      <div class="modal-foot">
        <button class="btn" @click="closeModal">取消</button>
        <button class="btn btn-primary" :disabled="saving" @click="create">{{ saving ? '创建中…' : '创建' }}</button>
      </div>
    </div>
  </div>
</template>
