<script setup>
import { reactive, computed, onMounted, ref } from 'vue'
import DropSelect from './DropSelect.vue'
import { api } from '../api.js'
import { store, closeModal } from '../store.js'
import { toast } from '../ui.js'

const props = defineProps({ dockerId: String })
const mode = ref('tcp')
const form = reactive({ name: '', host: '127.0.0.1', port: 2375, socketPath: '/var/run/docker.sock', sshTunnelId: '' })
const saving = ref(false)
const sshList = computed(() => store.connections.filter((c) => c.type === 'SSH'))
const sshOptions = computed(() => [
  { label: '请选择 SSH 服务器', value: '' },
  ...sshList.value.map((s) => ({ label: `${s.name}（${s.username}@${s.host}:${s.port}）`, value: s.id }))
])

onMounted(async () => {
  if (props.dockerId) {
    try {
      const list = await api.get('/api/docker/connections')
      const d = list.find((x) => x.id === props.dockerId)
      if (d) {
        mode.value = d.mode
        form.name = d.name
        form.host = d.host || '127.0.0.1'
        form.port = d.port || 2375
        form.socketPath = d.socketPath || '/var/run/docker.sock'
        form.sshTunnelId = d.sshTunnelId || ''
      }
    } catch (e) {
      toast(e.message, 'error')
    }
  }
})

async function save() {
  if (!form.name.trim()) return toast('请填写连接名称', 'error')
  if (mode.value === 'ssh' && !form.sshTunnelId) return toast('请选择一台 SSH 服务器', 'error')
  saving.value = true
  try {
    const body = { name: form.name.trim(), mode: mode.value, host: form.host.trim() || '127.0.0.1', port: Number(form.port) || 2375, socketPath: form.socketPath, sshTunnelId: form.sshTunnelId }
    let res
    if (props.dockerId) res = await api.put(`/api/docker/connections/${props.dockerId}`, body)
    else res = await api.post('/api/docker/connections', body)
    store.opsTab = 'docker'
    store.dockerSelected = res.id
    store.dockerConnected = null
    store.dockerVersion = (store.dockerVersion || 0) + 1
    closeModal()
    toast(props.dockerId ? 'Docker 连接已更新' : 'Docker 连接已创建', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <div class="modal-mask" @click.self="closeModal">
    <div class="modal">
      <div class="modal-head">
        <h3>{{ dockerId ? '编辑 Docker 连接' : '新建 Docker 连接' }}</h3>
        <button class="btn btn-ghost btn-sm" @click="closeModal">✕</button>
      </div>
      <div class="modal-body">
        <div class="field">
          <label>连接方式</label>
          <div class="type-picker" style="grid-template-columns: repeat(3, 1fr)">
            <button type="button" class="type-option" :class="{ active: mode === 'socket' }" @click="mode = 'socket'"><span class="badge badge-gray">Socket</span><span><div class="t-name">本地 Socket</div><div class="t-desc">unix:///docker.sock</div></span></button>
            <button type="button" class="type-option" :class="{ active: mode === 'tcp' }" @click="mode = 'tcp'"><span class="badge badge-cyan">TCP</span><span><div class="t-name">远程 TCP</div><div class="t-desc">tcp://host:2375</div></span></button>
            <button type="button" class="type-option" :class="{ active: mode === 'ssh' }" @click="mode = 'ssh'"><span class="badge badge-purple">SSH</span><span><div class="t-name">SSH 隧道</div><div class="t-desc">复用 SSH 服务器</div></span></button>
          </div>
        </div>
        <div class="form-grid">
          <div class="field span2"><label>连接名称 <span class="req">*</span></label><input v-model="form.name" class="input" placeholder="例如：本地 Docker / 生产 Docker" /></div>
          <template v-if="mode === 'socket'">
            <div class="field span2"><label>Socket 路径</label><input v-model="form.socketPath" class="input mono" /></div>
            <div class="hint span2" style="grid-column: 1 / -1">当前版本暂不支持本地 Unix Socket 直连；Windows 下请使用 TCP（Docker Desktop 设置中开启「Expose daemon on tcp://localhost:2375」）或 SSH 隧道。</div>
          </template>
          <template v-else-if="mode === 'tcp'">
            <div class="field"><label>主机地址</label><input v-model="form.host" class="input mono" /></div>
            <div class="field"><label>端口</label><input v-model="form.port" class="input mono" type="number" /></div>
          </template>
          <template v-else>
            <div class="field span2">
              <label>SSH 服务器</label>
              <DropSelect v-model="form.sshTunnelId" :options="sshOptions" />
              <span class="hint">通过 SSH 端口转发访问目标机器的 Docker TCP 端口（默认 2375）。</span>
            </div>
            <div class="field"><label>Docker 主机（相对 SSH 服务器）</label><input v-model="form.host" class="input mono" placeholder="127.0.0.1" /></div>
            <div class="field"><label>Docker 端口</label><input v-model="form.port" class="input mono" type="number" /></div>
          </template>
        </div>
      </div>
      <div class="modal-foot">
        <button class="btn" @click="closeModal">取消</button>
        <button class="btn btn-primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存' }}</button>
      </div>
    </div>
  </div>
</template>
