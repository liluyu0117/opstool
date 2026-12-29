<script setup>
import { reactive, computed, ref } from 'vue'
import DropSelect from './DropSelect.vue'
import { api } from '../api.js'
import { store, findConn, closeModal, loadConnections } from '../store.js'
import { toast, TYPE_META, defaultPort } from '../ui.js'

const props = defineProps({ connId: String })
const conn = computed(() => findConn(props.connId))
const form = reactive({
  name: conn.value?.name || '',
  type: conn.value?.type || 'MYSQL',
  host: conn.value?.host || '',
  port: conn.value?.port || 0,
  username: conn.value?.username || '',
  password: '',
  database: conn.value?.database || '',
  sshTunnelId: conn.value?.sshTunnelId || ''
})
const saving = ref(false)
const sshList = computed(() => store.connections.filter((c) => c.type === 'SSH' && c.id !== props.connId))
const sshOptions = computed(() => [
  { label: '不使用隧道，直连目标', value: '' },
  ...sshList.value.map((s) => ({ label: `${s.name}（${s.username}@${s.host}:${s.port}）`, value: s.id }))
])

async function save() {
  if (!form.name.trim()) return toast('请填写连接名称', 'error')
  if (!form.host.trim()) return toast('请填写主机地址', 'error')
  if (form.type !== 'REDIS' && !form.username.trim()) return toast('请填写用户名', 'error')
  saving.value = true
  try {
    await api.put(`/api/connections/${props.connId}`, {
      name: form.name.trim(),
      type: form.type,
      host: form.host.trim(),
      port: Number(form.port) || defaultPort(form.type),
      username: form.username.trim(),
      password: form.password || '',
      database: form.type === 'SSH' ? '' : String(form.database ?? '').trim(),
      sshTunnelId: form.type === 'SSH' ? '' : (form.sshTunnelId || '')
    })
    await loadConnections()
    closeModal()
    toast('连接已更新', 'success')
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
        <h3>编辑连接 <span v-if="conn" class="badge" :class="'badge-' + (TYPE_META[conn.type]?.color || 'gray')" style="margin-left: 6px">{{ TYPE_META[conn.type]?.label || conn.type }}</span></h3>
        <button class="btn btn-ghost btn-sm" @click="closeModal">✕</button>
      </div>
      <div class="modal-body">
        <div class="form-grid">
          <div class="field span2"><label>连接名称 <span class="req">*</span></label><input v-model="form.name" class="input" /></div>
          <div class="field"><label>主机地址 <span class="req">*</span></label><input v-model="form.host" class="input mono" /></div>
          <div class="field"><label>端口</label><input v-model="form.port" class="input mono" type="number" /></div>
          <div class="field"><label>{{ form.type === 'REDIS' ? '用户名（ACL，可选）' : '用户名' }}</label><input v-model="form.username" class="input" /></div>
          <div class="field"><label>密码</label><input v-model="form.password" class="input" type="password" placeholder="留空表示不修改" autocomplete="new-password" /></div>
          <div v-if="form.type === 'MYSQL'" class="field"><label>默认库（可选）</label><input v-model="form.database" class="input mono" /></div>
          <div v-if="form.type === 'REDIS'" class="field"><label>DB 序号</label><input v-model="form.database" class="input mono" /></div>
          <div v-if="form.type !== 'SSH'" class="field" :class="{ span2: form.type === 'MYSQL' }">
            <label>SSH 跳板机 / 隧道（可选）</label>
            <DropSelect v-model="form.sshTunnelId" :options="sshOptions" />
          </div>
        </div>
      </div>
      <div class="modal-foot">
        <button class="btn" @click="closeModal">取消</button>
        <button class="btn btn-primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存' }}</button>
      </div>
    </div>
  </div>
</template>
