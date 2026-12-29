<script setup>
import { ref, computed, onMounted } from 'vue'
import DropSelect from './DropSelect.vue'
import { api } from '../api.js'
import { toast, fmtSize, fmtTime, askText, askConfirm } from '../ui.js'

const props = defineProps({ target: Object })
const emit = defineEmits(['navigate'])

const conns = ref([])
const connId = ref('')
const path = ref('')
const inputPath = ref('')
const parent = ref('/')
const entries = ref([])
const loading = ref(false)
const loaded = ref(false)
const busy = ref(false)
const uploadName = ref('')
const fileInput = ref(null)

const sshList = computed(() => conns.value.filter((c) => c.type === 'SSH'))
const sshOptions = computed(() => sshList.value.map((c) => ({ label: `${c.name} — ${c.username}@${c.host}:${c.port}`, value: c.id })))

function join(dir, name) {
  if (!dir) return '/' + name
  return (dir.endsWith('/') ? dir : dir + '/') + name
}

async function load(p) {
  if (!connId.value) return
  loading.value = true
  try {
    const res = await api.get(`/api/sftp/list?connId=${encodeURIComponent(connId.value)}&path=${encodeURIComponent(p || '')}`)
    path.value = res.path
    inputPath.value = res.path
    parent.value = res.parent
    entries.value = res.entries
    loaded.value = true
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    loading.value = false
  }
}

function onConnChange() {
  entries.value = []
  loaded.value = false
  load('')
}

function enter(entry) {
  if (entry.dir) load(entry.path)
}

function goInput() {
  load(inputPath.value.trim() || '/')
}

function up() {
  load(parent.value || '/')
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
    await api.post(`/api/sftp/upload?connId=${encodeURIComponent(connId.value)}&path=${encodeURIComponent(path.value)}`, fd)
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
    const res = await fetch(`/api/sftp/download?connId=${encodeURIComponent(connId.value)}&path=${encodeURIComponent(entry.path)}`)
    if (!res.ok) {
      let msg = `下载失败 (${res.status})`
      try { const j = await res.json(); if (j.error) msg = j.error } catch { /* ignore */ }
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

async function mkdir() {
  const name = await askText('新建文件夹', '', '文件夹名称')
  if (!name || !name.trim()) return
  try {
    await api.post('/api/sftp/mkdir', { connId: connId.value, path: join(path.value, name.trim()) })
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
    await api.post('/api/sftp/rename', { connId: connId.value, from: entry.path, to: join(path.value, name.trim()) })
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
    await api.post('/api/sftp/delete', { connId: connId.value, path: entry.path })
    toast('已删除', 'success')
    await load(path.value)
  } catch (e) {
    toast(e.message, 'error')
  }
}

onMounted(async () => {
  try {
    conns.value = await api.get('/api/connections')
  } catch (e) {
    toast(e.message, 'error')
  }
  const targetId = props.target?.connId
  const preferred = sshList.value.find((c) => c.id === targetId)
  if (preferred) connId.value = preferred.id
  else if (sshList.value.length) connId.value = sshList.value[0].id
  if (connId.value) await load('')
})
</script>

<template>
  <div class="view">
    <div v-if="!sshList.length" class="empty-state">
      <div class="empty-emoji">📁</div>
      <h3>还没有 SSH 连接</h3>
      <p>SFTP 复用 SSH 连接，请先在「连接管理」中添加一台 SSH 主机。</p>
      <button class="btn btn-primary" @click="emit('navigate', 'connections')">去新建连接</button>
    </div>

    <template v-else>
      <div class="toolbar">
        <div class="toolbar-left">
          <div style="width: 260px; flex-shrink: 0"><DropSelect v-model="connId" :options="sshOptions" @change="onConnChange" /></div>
          <span v-if="busy" class="status-pill connecting">上传中 · {{ uploadName }}</span>
        </div>
        <div class="toolbar-right">
          <button class="btn btn-sm" :disabled="loading" @click="load(path)">刷新</button>
          <button class="btn btn-sm" :disabled="busy" @click="mkdir">新建文件夹</button>
          <button class="btn btn-primary btn-sm" :disabled="busy" @click="pickUpload">上传文件</button>
          <input ref="fileInput" type="file" style="display: none" @change="onFileChange" />
        </div>
      </div>

      <div class="sftp-body">
        <div class="path-bar">
          <button class="btn btn-sm" @click="up" title="上级目录">↑ 上级</button>
          <input
            class="input"
            v-model="inputPath"
            placeholder="/path/to/dir"
            spellcheck="false"
            @keyup.enter="goInput"
          />
          <button class="btn btn-sm" @click="goInput">跳转</button>
        </div>

        <div class="file-scroll">
          <table class="file-table">
            <thead>
              <tr>
                <th style="width: 46%">名称</th>
                <th style="width: 12%">大小</th>
                <th style="width: 18%">修改时间</th>
                <th style="width: 12%">权限</th>
                <th style="width: 12%; text-align: right">操作</th>
              </tr>
            </thead>
            <tbody>
              <tr v-if="loading">
                <td colspan="5" style="text-align: center; color: var(--text-faint); padding: 30px">加载中…</td>
              </tr>
              <tr v-else-if="loaded && !entries.length">
                <td colspan="5" style="text-align: center; color: var(--text-faint); padding: 30px">目录为空</td>
              </tr>
              <tr v-for="e in entries" :key="e.path">
                <td>
                  <div class="file-name" :class="{ dir: e.dir }">
                    <span class="file-icon" :class="{ dir: e.dir }">{{ e.dir ? '📁' : '📄' }}</span>
                    <span class="fname" :title="e.path" @click="enter(e)">{{ e.name }}</span>
                  </div>
                </td>
                <td class="file-meta">{{ e.dir ? '-' : fmtSize(e.size) }}</td>
                <td class="file-meta">{{ fmtTime(e.modified) }}</td>
                <td class="perm">{{ e.permissions }}</td>
                <td>
                  <div class="row-actions">
                    <button v-if="!e.dir" class="btn btn-ghost btn-sm" @click="download(e)">下载</button>
                    <button class="btn btn-ghost btn-sm" @click="rename(e)">重命名</button>
                    <button class="btn btn-ghost btn-sm" style="color: #f0a0a0" @click="remove(e)">删除</button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </template>
  </div>
</template>
