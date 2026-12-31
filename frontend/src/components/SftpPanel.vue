<script setup>
import { ref, reactive, computed, onMounted, watch, nextTick } from 'vue'
import { api } from '../api.js'
import { toast, fmtSize, fmtTime, askText, askConfirm, copyText } from '../ui.js'

const props = defineProps({ connId: { type: String, required: true } })

const path = ref('')
const parent = ref('/')
const entries = ref([])
const loaded = ref(false)
const loading = ref(false)
const busy = ref(false)
const uploadName = ref('')
const fileInput = ref(null)
const dirInput = ref(null)
const error = ref('')
const archiveBusy = ref(false)
const editor = reactive({ open: false, path: '', name: '', content: '', orig: '', loading: false, saving: false, search: '', replace: '', msg: '' })

const crumbs = computed(() => {
  const parts = (path.value || '/').split('/').filter(Boolean)
  const out = []
  let acc = ''
  for (const p of parts) {
    acc += '/' + p
    out.push({ name: p, path: acc })
  }
  return out
})

async function load(p) {
  if (!props.connId) return
  loading.value = true
  error.value = ''
  try {
    const res = await api.get(`/api/sftp/list?connId=${encodeURIComponent(props.connId)}&path=${encodeURIComponent(p || '')}`)
    path.value = res.path
    parent.value = res.parent
    entries.value = res.entries || []
    loaded.value = true
  } catch (e) {
    error.value = e.message
    entries.value = []
    loaded.value = true
    toast(e.message, 'error', 5000)
  } finally {
    loading.value = false
  }
}

function go(p) {
  load(p)
}

function up() {
  load(parent.value || '/')
}

function enter(entry) {
  if (entry.dir) load(entry.path)
}

function join(dir, name) {
  return (dir.endsWith('/') ? dir : dir + '/') + name
}

function pickUpload() {
  fileInput.value?.click()
}

async function onFileChange(ev) {
  const file = ev.target.files?.[0]
  ev.target.value = ''
  if (!file) return
  uploadName.value = file.name
  busy.value = true
  const fd = new FormData()
  fd.append('file', file)
  try {
    await api.post(`/api/sftp/upload?connId=${encodeURIComponent(props.connId)}&path=${encodeURIComponent(path.value)}`, fd)
    toast(`已上传 ${file.name}`, 'success')
    await load(path.value)
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    busy.value = false
    uploadName.value = ''
  }
}

async function download(entry) {
  try {
    const res = await fetch(`/api/sftp/download?connId=${encodeURIComponent(props.connId)}&path=${encodeURIComponent(entry.path)}`)
    if (!res.ok) {
      let msg = '下载失败 (' + res.status + ')'
      try { const j = await res.json(); if (j.error) msg = j.error } catch (e) { /* ignore */ }
      throw new Error(msg)
    }
    const blob = await res.blob()
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = entry.name
    document.body.appendChild(a)
    a.click()
    a.remove()
    URL.revokeObjectURL(url)
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

function pickFolder() { dirInput.value?.click() }
async function onFolderChange(ev) {
  const files = Array.from(ev.target.files || [])
  ev.target.value = ''
  if (!files.length) return
  busy.value = true
  const fd = new FormData()
  const rel = []
  for (const f of files) {
    fd.append('files', f)
    rel.push(f.webkitRelativePath || f.name)
  }
  fd.append('paths', rel.join('\n'))
  try {
    const res = await api.post(`/api/sftp/upload-batch?connId=${encodeURIComponent(props.connId)}&path=${encodeURIComponent(path.value)}`, fd)
    toast('已上传 ' + (res.uploaded || 0) + ' 个文件' + ((res.errors || []).length ? '，失败 ' + res.errors.length + ' 个' : ''), (res.errors || []).length ? 'info' : 'success', 3500)
    await load(path.value)
  } catch (e) { toast(e.message, 'error', 6000) } finally { busy.value = false }
}
async function downloadArchive(entry) {
  if (archiveBusy.value) return
  archiveBusy.value = true
  try {
    const res = await fetch(`/api/sftp/archive?connId=${encodeURIComponent(props.connId)}&path=${encodeURIComponent(entry.path)}`)
    if (!res.ok) {
      let msg = '打包下载失败 (' + res.status + ')'
      try { const j = await res.json(); if (j.error) msg = j.error } catch (e) { /* ignore */ }
      throw new Error(msg)
    }
    const blob = await res.blob()
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = entry.name + '.tar.gz'
    document.body.appendChild(a); a.click(); a.remove()
    setTimeout(() => URL.revokeObjectURL(url), 2000)
    toast('已下载 ' + entry.name + '.tar.gz', 'success')
  } catch (e) { toast(e.message, 'error', 6000) } finally { archiveBusy.value = false }
}
async function openEditor(entry) {
  if (!entry || entry.dir) return
  editor.open = true
  editor.loading = true
  editor.path = entry.path
  editor.name = entry.name
  editor.content = ''
  editor.orig = ''
  editor.search = ''
  editor.replace = ''
  editor.msg = ''
  try {
    const res = await api.get(`/api/sftp/read?connId=${encodeURIComponent(props.connId)}&path=${encodeURIComponent(entry.path)}`)
    editor.content = res.content || ''
    editor.orig = editor.content
  } catch (e) {
    editor.open = false
    toast(e.message, 'error', 6000)
  } finally { editor.loading = false }
}
async function saveEditor() {
  if (editor.saving) return
  editor.saving = true
  try {
    const res = await api.post('/api/sftp/write', { connId: props.connId, path: editor.path, content: editor.content, backup: true })
    editor.orig = editor.content
    editor.msg = '已保存' + (res.backupPath ? '，原文件备份为 ' + res.backupPath.split('/').pop() : '')
    toast('文件已保存' + (res.backupPath ? '（已自动备份原文件）' : ''), 'success', 3000)
    load(path.value)
  } catch (e) { toast(e.message, 'error', 6000) } finally { editor.saving = false }
}
function replaceAllInEditor() {
  if (!editor.search) return toast('请输入查找内容', 'info')
  const count = editor.content.split(editor.search).length - 1
  if (!count) return toast('未找到匹配内容', 'info')
  editor.content = editor.content.split(editor.search).join(editor.replace)
  toast('已替换 ' + count + ' 处', 'success', 2000)
}
function closeEditor() {
  if (editor.content !== editor.orig && !window.confirm('文件有未保存修改，确定关闭吗？')) return
  editor.open = false
}

async function mkdir() {
  const name = await askText('新建文件夹', '', '文件夹名称')
  if (!name || !name.trim()) return
  try {
    await api.post('/api/sftp/mkdir', { connId: props.connId, path: join(path.value, name.trim()) })
    toast('文件夹已创建', 'success')
    await load(path.value)
  } catch (e) {
    toast(e.message, 'error')
  }
}

async function rename(entry) {
  const name = await askText('重命名', entry.name)
  if (!name || !name.trim() || name.trim() === entry.name) return
  try {
    await api.post('/api/sftp/rename', { connId: props.connId, from: entry.path, to: join(path.value, name.trim()) })
    toast('已重命名', 'success')
    await load(path.value)
  } catch (e) {
    toast(e.message, 'error')
  }
}

async function remove(entry) {
  const tip = entry.dir ? `确定删除空目录「${entry.name}」吗？` : `确定删除文件「${entry.name}」吗？`
  if (!(await askConfirm(tip, '删除'))) return
  try {
    await api.post('/api/sftp/delete', { connId: props.connId, path: entry.path })
    toast('已删除', 'success')
    await load(path.value)
  } catch (e) {
    toast(e.message, 'error')
  }
}

onMounted(() => load(''))
watch(() => props.connId, () => { loaded.value = false; entries.value = []; load('') })
</script>

<template>
  <div class="fs-sftp">
    <div class="fs-sftp-head">
      <div class="fs-sftp-title">文件管理 <span class="hint">· SFTP 与终端同步</span></div>
      <div class="fs-sftp-actions">
        <button class="btn btn-sm" @click="up">↑ 上级</button>
        <button class="btn btn-sm" :disabled="loading" @click="load(path)">刷新</button>
        <button class="btn btn-sm" :disabled="busy" @click="mkdir">新建文件夹</button>
        <button class="btn btn-primary btn-sm" :disabled="busy" @click="pickUpload">{{ busy ? '上传中…' : '上传文件' }}</button>
        <button class="btn btn-sm" :disabled="busy" @click="pickFolder">{{ busy ? '处理中…' : '上传文件夹' }}</button>
        <input ref="fileInput" type="file" style="display: none" @change="onFileChange" />
        <input ref="dirInput" type="file" webkitdirectory multiple style="display: none" @change="onFolderChange" />
      </div>
    </div>
    <div class="fs-crumbs">
      <button class="fs-crumb" :class="{ cur: !crumbs.length }" @click="go('/')">/</button>
      <template v-for="c in crumbs" :key="c.path">
        <span class="fs-crumb-sep">/</span>
        <button class="fs-crumb" :class="{ cur: c.path === path }" @click="go(c.path)">{{ c.name }}</button>
      </template>
    </div>
    <div class="fs-files">
      <div v-if="error" class="err-box" style="margin: 10px">{{ error }}</div>
      <div v-else-if="loading && !loaded" class="result-empty">加载中…</div>
      <table v-else-if="entries.length" class="file-table">
        <thead>
          <tr><th style="width: 48%">名称</th><th>大小</th><th>修改时间</th><th>权限</th><th style="text-align: right">操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="e in entries" :key="e.path">
            <td>
              <span class="file-name" :class="{ dir: e.dir }">
                <span class="file-icon" :class="{ dir: e.dir }">{{ e.dir ? '📁' : '📄' }}</span>
                <span class="fname" :title="e.dir ? '单击进入目录' : '双击编辑文本文件'" @click="enter(e)" @dblclick="openEditor(e)">{{ e.name }}</span>
              </span>
            </td>
            <td class="file-meta">{{ e.dir ? '-' : fmtSize(e.size) }}</td>
            <td class="file-meta">{{ fmtTime(e.modified) }}</td>
            <td class="perm">{{ e.permissions }}</td>
            <td>
              <div class="row-actions">
                <button v-if="!e.dir" class="btn btn-ghost btn-sm" @click="download(e)">下载</button>
                <button v-if="!e.dir" class="btn btn-ghost btn-sm" @click="openEditor(e)">编辑</button>
                <button v-if="e.dir" class="btn btn-ghost btn-sm" :disabled="archiveBusy" @click="downloadArchive(e)">打包下载</button>
                <button class="btn btn-ghost btn-sm" @click="rename(e)">重命名</button>
                <button class="btn btn-ghost btn-sm danger" @click="remove(e)">删除</button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
      <div v-else class="result-empty">目录为空</div>
    </div>
    <div class="fs-sftp-foot">
      <span>{{ path }}</span>
      <span>{{ entries.length }} 个对象</span>
    </div>
    <div v-if="editor.open" class="modal-mask" @click.self="closeEditor">
      <div class="modal" style="width: 860px; max-height: 90vh">
        <div class="modal-head">
          <h3>远程编辑 <span class="hint mono" style="font-weight: 400; font-size: 12px">· {{ editor.path }}</span></h3>
          <button class="btn btn-ghost btn-sm" @click="closeEditor">✕</button>
        </div>
        <div class="modal-body" style="gap: 8px; min-height: 0">
          <div class="sftp-editor-bar">
            <input v-model="editor.search" class="input mono" style="height: 27px; flex: 1; min-width: 120px; font-size: 12px" placeholder="查找内容" />
            <input v-model="editor.replace" class="input mono" style="height: 27px; flex: 1; min-width: 120px; font-size: 12px" placeholder="替换为" />
            <button class="btn btn-sm" :disabled="!editor.search" @click="replaceAllInEditor">全部替换</button>
            <span class="flex1"></span>
            <span class="hint" :style="editor.msg ? 'color:#15803d' : ''">{{ editor.msg || (editor.content === editor.orig ? '未修改' : '有未保存修改') }}</span>
          </div>
          <div v-if="editor.loading" class="loading-box" style="min-height: 240px"><span class="spin lg"></span><span>正在读取文件…</span></div>
          <textarea v-else v-model="editor.content" class="sftp-editor mono" spellcheck="false" wrap="off"></textarea>
          <div class="hint">UTF-8 编码；保存时会在服务器同目录生成 .bak-时间戳 备份文件。</div>
        </div>
        <div class="modal-foot">
          <span class="hint">{{ editor.content.length }} 字符</span>
          <span class="spacer"></span>
          <button class="btn" @click="closeEditor">关闭</button>
          <button class="btn btn-primary" :disabled="editor.saving || editor.loading || editor.content === editor.orig" @click="saveEditor">{{ editor.saving ? '保存中…' : '保存到服务器' }}</button>
        </div>
      </div>
    </div>
  </div>
</template>
