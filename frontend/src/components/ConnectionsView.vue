<script setup>
import { ref, reactive, computed, onMounted } from 'vue'
import DropSelect from './DropSelect.vue'
import { api } from '../api.js'
import { toast, TYPE_META, defaultPort, askConfirm } from '../ui.js'

const props = defineProps({ target: Object })
const emit = defineEmits(['navigate'])

const connections = ref([])
const loading = ref(false)
const modalOpen = ref(false)
const editing = ref(null)
const saving = ref(false)
const testingId = ref('')

const form = reactive({
  name: '',
  type: 'SSH',
  host: '',
  port: 22,
  username: '',
  password: '',
  database: '',
  sshTunnelId: ''
})

const sshList = computed(() => connections.value.filter((c) => c.type === 'SSH'))
const sshOptions = computed(() => [
  { label: '不使用隧道，直连目标', value: '' },
  ...sshList.value.map((s) => ({ label: `${s.name}（${s.username}@${s.host}:${s.port}）`, value: s.id }))
])
const ICONS = { SSH: 'SSH', MYSQL: 'SQL', REDIS: 'RDS' }
const PORT_DEFAULTS = [22, 3306, 6379]

async function load() {
  loading.value = true
  try {
    connections.value = await api.get('/api/connections')
  } catch (e) {
    toast(e.message, 'error')
  } finally {
    loading.value = false
  }
}

function resetForm(type = 'SSH') {
  Object.assign(form, {
    name: '',
    type,
    host: '',
    port: defaultPort(type),
    username: '',
    password: '',
    database: type === 'REDIS' ? '0' : '',
    sshTunnelId: '',
    username: type === 'REDIS' ? '' : 'root'
  })
}

function openCreate() {
  editing.value = null
  resetForm('SSH')
  modalOpen.value = true
}

function openEdit(c) {
  editing.value = c
  Object.assign(form, {
    name: c.name,
    type: c.type,
    host: c.host,
    port: c.port,
    username: c.username || (c.type === 'REDIS' ? '' : 'root'),
    password: '',
    database: c.database || '',
    sshTunnelId: c.sshTunnelId || ''
  })
  modalOpen.value = true
}

function changeType(type) {
  if (form.type === type) return
  const prevPort = Number(form.port)
  if (!form.port || PORT_DEFAULTS.includes(prevPort) || prevPort === defaultPort(form.type)) {
    form.port = defaultPort(type)
  }
  if (form.type === 'REDIS' && form.database === '0') form.database = ''
  form.type = type
  if (type === 'SSH') {
    form.database = ''
    form.sshTunnelId = ''
  }
  if (type === 'REDIS' && !form.database) form.database = '0'
  if (type !== 'REDIS' && !form.username) form.username = 'root'
  if (type === 'REDIS' && form.username === 'root') form.username = ''
}

async function save() {
  if (!form.name.trim()) return toast('请填写连接名称', 'error')
  if (!form.host.trim()) return toast('请填写主机地址', 'error')
  if (form.type !== 'REDIS' && !form.username.trim()) return toast('请填写用户名', 'error')
  saving.value = true
  const payload = {
    name: form.name.trim(),
    type: form.type,
    host: form.host.trim(),
    port: Number(form.port) || defaultPort(form.type),
    username: form.username.trim(),
    password: form.password,
    database: form.type === 'SSH' ? '' : String(form.database ?? '').trim(),
    sshTunnelId: form.type === 'SSH' ? '' : (form.sshTunnelId || '')
  }
  try {
    if (editing.value) {
      await api.put(`/api/connections/${editing.value.id}`, payload)
      toast('连接已更新', 'success')
    } else {
      await api.post('/api/connections', payload)
      toast('连接已创建', 'success')
    }
    modalOpen.value = false
    await load()
  } catch (e) {
    toast(e.message, 'error')
  } finally {
    saving.value = false
  }
}

async function test(c) {
  testingId.value = c.id
  try {
    const res = await api.post(`/api/connections/${c.id}/test`)
    toast(res.message || '连接成功', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    testingId.value = ''
  }
}

async function remove(c) {
  if (!(await askConfirm(`确定删除连接「${c.name}」吗？`, '删除连接'))) return
  try {
    await api.del(`/api/connections/${c.id}`)
    toast('连接已删除', 'success')
    await load()
  } catch (e) {
    toast(e.message, 'error')
  }
}

function open(view, c) {
  emit('navigate', view, c.id)
}

onMounted(load)
</script>

<template>
  <div class="view view-scroll">
    <div class="toolbar">
      <div class="toolbar-left">
        <span class="hint">共 {{ connections.length }} 个连接 · 密码使用 AES-GCM 加密存储在本机</span>
      </div>
      <div class="toolbar-right">
        <button class="btn" @click="load">刷新</button>
        <button class="btn btn-primary" @click="openCreate">＋ 新建连接</button>
      </div>
    </div>

    <div v-if="loading && !connections.length" class="empty-state">
      <div class="empty-emoji">⏳</div>
      <p>加载中...</p>
    </div>

    <div v-else-if="!connections.length" class="empty-state">
      <div class="empty-emoji">🗂️</div>
      <h3>还没有连接</h3>
      <p>创建你的第一个 SSH、MySQL 或 Redis 连接。MySQL / Redis 还可以绑定一台 SSH 跳板机，通过隧道访问内网服务。</p>
      <button class="btn btn-primary" @click="openCreate">＋ 新建连接</button>
    </div>

    <div v-else class="conn-grid">
      <div v-for="c in connections" :key="c.id" class="conn-card">
        <div class="conn-card-head">
          <div class="conn-icon" :class="TYPE_META[c.type]?.color">{{ ICONS[c.type] }}</div>
          <div style="min-width: 0; flex: 1">
            <div style="display: flex; align-items: center; gap: 8px">
              <div class="conn-name">{{ c.name }}</div>
              <span class="badge" :class="'badge-' + (TYPE_META[c.type]?.color || 'gray')">{{ TYPE_META[c.type]?.label || c.type }}</span>
            </div>
            <div class="conn-addr">{{ c.username ? c.username + '@' : '' }}{{ c.host }}:{{ c.port }}</div>
          </div>
        </div>

        <div class="conn-meta">
          <span v-if="c.type === 'MYSQL' && c.database">数据库: <span class="mono">{{ c.database }}</span></span>
          <span v-if="c.type === 'REDIS'">DB <span class="mono">{{ c.database || '0' }}</span></span>
          <span v-if="c.type === 'SSH'">远程终端 · SFTP</span>
          <span v-if="c.sshTunnelId" class="tunnel-chip">⛓ 跳板机: {{ c.sshTunnelName || '未知' }}</span>
        </div>

        <div class="conn-actions">
          <template v-if="c.type === 'SSH'">
            <button class="btn btn-primary btn-sm" @click="open('terminal', c)">打开终端</button>
            <button class="btn btn-sm" @click="open('sftp', c)">SFTP 文件</button>
          </template>
          <template v-else-if="c.type === 'MYSQL'">
            <button class="btn btn-primary btn-sm" @click="open('mysql', c)">打开工作台</button>
          </template>
          <template v-else-if="c.type === 'REDIS'">
            <button class="btn btn-primary btn-sm" @click="open('redis', c)">打开浏览器</button>
          </template>
          <span class="spacer"></span>
          <button class="btn btn-sm" :disabled="testingId === c.id" @click="test(c)">
            {{ testingId === c.id ? '测试中…' : '测试' }}
          </button>
          <button class="btn btn-ghost btn-sm" @click="openEdit(c)">编辑</button>
          <button class="btn btn-ghost btn-sm" style="color: #f0a0a0" @click="remove(c)">删除</button>
        </div>
      </div>
    </div>

    <div v-if="modalOpen" class="modal-mask" @click.self="modalOpen = false">
      <div class="modal">
        <div class="modal-head">
          <h3>{{ editing ? '编辑连接' : '新建连接' }}</h3>
          <button class="btn btn-ghost btn-sm" @click="modalOpen = false">✕</button>
        </div>

        <div class="modal-body">
          <div class="field">
            <label>连接类型</label>
            <div class="type-picker">
              <button
                v-for="t in ['SSH', 'MYSQL', 'REDIS']"
                :key="t"
                type="button"
                class="type-option"
                :class="{ active: form.type === t }"
                @click="changeType(t)"
              >
                <span class="badge" :class="'badge-' + TYPE_META[t].color">{{ TYPE_META[t].label }}</span>
                <span>
                  <div class="t-name">{{ t === 'SSH' ? 'SSH 主机' : t === 'MYSQL' ? 'MySQL' : 'Redis' }}</div>
                  <div class="t-desc">{{ TYPE_META[t].desc }}</div>
                </span>
              </button>
            </div>
          </div>

          <div class="form-grid">
            <div class="field span2">
              <label>连接名称 <span class="req">*</span></label>
              <input v-model="form.name" class="input" placeholder="例如：生产库 / 测试跳板机" />
            </div>

            <div class="field">
              <label>主机地址 <span class="req">*</span></label>
              <input v-model="form.host" class="input" placeholder="127.0.0.1 或域名" spellcheck="false" />
            </div>

            <div class="field">
              <label>端口</label>
              <input v-model="form.port" class="input" type="number" min="1" max="65535" />
            </div>

            <div class="field">
              <label>{{ form.type === 'REDIS' ? '用户名（ACL，可选）' : '用户名' }}</label>
              <input v-model="form.username" class="input" :placeholder="form.type === 'REDIS' ? 'default（可选）' : 'root'" spellcheck="false" />
            </div>

            <div class="field">
              <label>密码</label>
              <input v-model="form.password" class="input" type="password" :placeholder="editing ? '留空表示不修改' : '连接密码'" autocomplete="new-password" />
            </div>

            <div v-if="form.type === 'MYSQL'" class="field span2">
              <label>默认数据库（可选）</label>
              <input v-model="form.database" class="input" placeholder="可留空，连接后在左侧选择数据库" spellcheck="false" />
            </div>

            <div v-if="form.type === 'REDIS'" class="field">
              <label>DB 序号</label>
              <input v-model="form.database" class="input" type="number" min="0" placeholder="0" />
            </div>

            <div v-if="form.type !== 'SSH'" class="field" :class="{ span2: form.type === 'REDIS' }">
              <label>SSH 跳板机 / 隧道（可选）</label>
              <DropSelect v-model="form.sshTunnelId" :options="sshOptions" />
              <span class="hint">目标在内网时，可先添加 SSH 连接，再通过它做本地端口转发。</span>
            </div>
          </div>
        </div>

        <div class="modal-foot">
          <button class="btn" @click="modalOpen = false">取消</button>
          <button class="btn btn-primary" :disabled="saving" @click="save">{{ saving ? '保存中…' : '保存连接' }}</button>
        </div>
      </div>
    </div>
  </div>
</template>
