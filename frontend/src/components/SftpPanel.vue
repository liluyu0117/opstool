<script setup>
import { ref, computed, onMounted, watch } from 'vue'
import { api } from '../api.js'
import { toast, fmtSize, fmtTime, askText, askConfirm } from '../ui.js'

const props = defineProps({ connId: { type: String, required: true } })

const path = ref('')
const parent = ref('/')
const entries = ref([])
const loaded = ref(false)
const loading = ref(false)
const busy = ref(false)
const uploadName = ref('')
const fileInput = ref(null)
const error = ref('')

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
        <input ref="fileInput" type="file" style="display: none" @change="onFileChange" />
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
                <span class="fname" @click="enter(e)">{{ e.name }}</span>
              </span>
            </td>
            <td class="file-meta">{{ e.dir ? '-' : fmtSize(e.size) }}</td>
            <td class="file-meta">{{ fmtTime(e.modified) }}</td>
            <td class="perm">{{ e.permissions }}</td>
            <td>
              <div class="row-actions">
                <button v-if="!e.dir" class="btn btn-ghost btn-sm" @click="download(e)">下载</button>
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
  </div>
</template>
