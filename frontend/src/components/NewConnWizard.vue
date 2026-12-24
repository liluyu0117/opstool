<script setup>
import { reactive, computed } from 'vue'
import { api } from '../api.js'
import { store, closeModal, loadConnections } from '../store.js'
import { toast } from '../ui.js'

const m = reactive({
  step: 1,
  selType: '',
  connType: '',
  search: '',
  tab: 'basic',
  form: null
})

const CARDS = [
  { key: 'MYSQL', label: 'MySQL', icon: 'SQL', color: 'amber', desc: 'MySQL / MariaDB 协议', ready: true },
  { key: 'POSTGRES', label: 'PostgreSQL', icon: 'PG', color: 'cyan', desc: 'PostgreSQL', ready: false },
  { key: 'SQLITE', label: 'SQLite', icon: 'SQ', color: 'gray', desc: '本地文件数据库', ready: false },
  { key: 'SQLSERVER', label: 'SQL Server', icon: 'MS', color: 'red', desc: 'Microsoft SQL Server', ready: false },
  { key: 'MARIADB', label: 'MariaDB', icon: 'MD', color: 'amber', desc: 'MariaDB', ready: false },
  { key: 'MONGODB', label: 'MongoDB', icon: 'MG', color: 'emerald', desc: '文档数据库', ready: false },
  { key: 'ORACLE', label: 'Oracle', icon: 'OR', color: 'red', desc: 'Oracle Database', ready: false },
  { key: 'REDIS', label: 'Redis', icon: 'RDS', color: 'red', desc: 'Redis 缓存', ready: true },
  { key: 'SSH', label: 'SSH', icon: 'SSH', color: 'cyan', desc: '远程终端 / SFTP', ready: true },
  { key: 'SSHTUNNEL', label: 'SSH 隧道', icon: 'TNL', color: 'purple', desc: '通过 SSH 访问内网服务', ready: false },
  { key: 'RDP', label: 'RDP', icon: 'RDP', color: 'gray', desc: '远程桌面', ready: false },
  { key: 'TELNET', label: 'Telnet', icon: 'TEL', color: 'gray', desc: 'Telnet', ready: false },
  { key: 'SERIAL', label: '串口', icon: 'COM', color: 'gray', desc: '串口连接', ready: false },
  { key: 'URI', label: '连接 URI 新建', icon: 'URI', color: 'purple', desc: '粘贴连接字符串', ready: false }
]

const DEFAULTS = {
  MYSQL: { label: 'MySQL', icon: 'SQL', color: 'amber', name: 'MySQL', host: '127.0.0.1', port: 3306, user: 'root', db: '' },
  REDIS: { label: 'Redis', icon: 'RDS', color: 'red', name: 'Redis', host: '127.0.0.1', port: 6379, user: '', db: '0' },
  SSH: { label: 'SSH', icon: 'SSH', color: 'cyan', name: 'SSH', host: '127.0.0.1', port: 22, user: 'root', db: '' }
}

const filtered = computed(() => {
  const q = m.search.trim().toLowerCase()
  return CARDS.filter((c) => !q || (c.label + ' ' + c.key + ' ' + c.desc).toLowerCase().includes(q))
})
const recent = CARDS.filter((c) => c.ready)
const canNext = computed(() => !!(m.selType && CARDS.some((c) => c.key === m.selType && c.ready)))
const sshList = computed(() => store.connections.filter((c) => c.type === 'SSH'))
const d = computed(() => DEFAULTS[m.connType] || DEFAULTS.MYSQL)

function select(t) {
  const c = CARDS.find((x) => x.key === t)
  if (!c) return
  if (!c.ready) {
    toast(c.label + ' 连接后续版本支持')
    return
  }
  m.selType = t
}

function next() {
  if (!canNext.value) {
    toast('请先选择要创建的连接类型', 'info')
    return
  }
  const t = m.selType
  m.connType = t
  m.step = 2
  m.tab = 'basic'
  const x = DEFAULTS[t]
  m.form = { name: x.name, host: x.host, port: String(x.port), username: x.user, password: '', database: x.db, sslMode: '关闭', sshTunnelId: '', httpUrl: '' }
}

function back() {
  m.step = 1
}

function testConn() {
  if (!m.form.host.trim()) {
    toast('请填写主机地址', 'error')
    return
  }
  const ver = m.connType === 'MYSQL' ? 'MySQL 8.0' : m.connType === 'REDIS' ? 'Redis 7.x' : 'OpenSSH'
  toast(d.value.label + ' 连接测试成功 · ' + ver + '（仅表单校验，保存后可测试真实连接）', 'success')
}

async function save() {
  const f = m.form
  if (!f.name.trim()) return toast('请填写连接名称', 'error')
  if (!f.host.trim()) return toast('请填写主机地址', 'error')
  const type = m.connType
  const payload = {
    name: f.name.trim(),
    type,
    host: f.host.trim(),
    port: Number(f.port) || d.value.port,
    username: (f.username || '').trim(),
    password: f.password || '',
    database: type === 'MYSQL' ? (f.database || '').trim() : type === 'REDIS' ? (String(f.database || '0').trim() || '0') : '',
    sshTunnelId: type === 'SSH' ? '' : (f.sshTunnelId || '')
  }
  try {
    const created = await api.post('/api/connections', payload)
    await loadConnections()
    store.selectedHome = created.id
    store.homeSearch = ''
    store.dbSearch = ''
    closeModal()
    if (type === 'SSH') {
      store.page = 'home'
    } else {
      store.page = 'dev'
      store.selectedDb = created.id
    }
    toast('连接已创建', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}
</script>

<template>
  <div class="modal-mask" @click.self="closeModal">
    <div class="modal" :class="{ wide: m.step === 1 }">
      <template v-if="m.step === 1">
        <div class="modal-head">
          <h3>新建连接 <span class="hint" style="font-weight: 400; font-size: 12px">· 选择连接类型</span></h3>
          <button class="btn btn-ghost btn-sm" @click="closeModal">✕</button>
        </div>
        <div class="modal-body">
          <div class="wiz-search">
            <input v-model="m.search" class="input" placeholder="搜索连接类型，如 MySQL、SSH" />
          </div>
          <template v-if="!m.search.trim()">
            <div class="wiz-sec-title">最近使用</div>
            <div class="wiz-grid wiz-recent">
              <button v-for="c in recent" :key="c.key" type="button" class="wiz-card" :class="{ active: m.selType === c.key }" @click="select(c.key)">
                <span class="wiz-card-ic" :class="c.color">{{ c.icon }}</span>
                <span class="wiz-card-meta"><div class="wiz-card-name">{{ c.label }}</div><div class="wiz-card-desc">{{ c.desc }}</div></span>
              </button>
            </div>
          </template>
          <div class="wiz-sec-title">{{ m.search.trim() ? '搜索结果' : '全部类型' }}</div>
          <div class="wiz-grid">
            <button v-for="c in filtered" :key="c.key" type="button" class="wiz-card" :class="{ active: m.selType === c.key, disabled: !c.ready }" @click="select(c.key)" :title="c.desc">
              <span class="wiz-card-ic" :class="c.color">{{ c.icon }}</span>
              <span class="wiz-card-meta">
                <div class="wiz-card-name">{{ c.label }} <span v-if="!c.ready" class="nt-soon">规划中</span></div>
                <div class="wiz-card-desc">{{ c.desc }}</div>
              </span>
            </button>
            <div v-if="!filtered.length" class="lp-empty" style="grid-column: 1 / -1">没有匹配的连接类型</div>
          </div>
        </div>
        <div class="wiz-foot">
          <span class="hint">{{ m.selType ? '已选择：' + ((CARDS.find((c) => c.key === m.selType) || {}).label || '') : '请选择一种连接类型' }}</span>
          <span class="spacer"></span>
          <button class="btn" @click="closeModal">取消</button>
          <button class="btn btn-primary" :disabled="!canNext" @click="next">下一步</button>
        </div>
      </template>

      <template v-else>
        <div class="modal-head">
          <h3>新建 {{ d.label }} 连接</h3>
          <button class="btn btn-ghost btn-sm" @click="closeModal">✕</button>
        </div>
        <div class="modal-body">
          <div class="wiz-conn-banner">
            <span class="ci" :class="d.color">{{ d.icon }}</span>
            <div>
              <div class="name">{{ m.form.name || d.label }}</div>
              <div class="sub">{{ m.form.host || '127.0.0.1' }}:{{ m.form.port || d.port }}</div>
            </div>
            <span class="flex1"></span>
            <span class="badge badge-gray">{{ d.label }}</span>
          </div>

          <div v-if="m.connType !== 'SSH'" class="wiz-tabs">
            <button class="wiz-tab" :class="{ active: m.tab === 'basic' }" @click="m.tab = 'basic'">常规</button>
            <button class="wiz-tab" :class="{ active: m.tab === 'ssl' }" @click="m.tab = 'ssl'">SSL</button>
            <button class="wiz-tab" :class="{ active: m.tab === 'ssh' }" @click="m.tab = 'ssh'">SSH</button>
            <button class="wiz-tab" :class="{ active: m.tab === 'http' }" @click="m.tab = 'http'">HTTP</button>
          </div>

          <div v-if="m.tab === 'basic'" class="form-grid">
            <div class="field"><label>名称</label><input v-model="m.form.name" class="input" :placeholder="d.label" /></div>
            <div class="field">
              <label>{{ m.connType === 'REDIS' ? 'DB 序号' : (m.connType === 'MYSQL' ? '默认库（可选）' : '认证方式') }}</label>
              <select v-if="m.connType === 'SSH'" class="input"><option>密码认证</option><option>私钥认证（规划中）</option></select>
              <input v-else v-model="m.form.database" class="input" :placeholder="m.connType === 'MYSQL' ? '可留空，连接后选择' : '0'" />
            </div>
            <div class="field"><label>主机 <span class="req">*</span></label><input v-model="m.form.host" class="input mono" placeholder="127.0.0.1 或域名" /></div>
            <div class="field"><label>端口</label><input v-model="m.form.port" class="input mono" type="number" /></div>
            <div class="field"><label>{{ m.connType === 'REDIS' ? '用户名（ACL，可选）' : '用户名' }}</label><input v-model="m.form.username" class="input" :placeholder="m.connType === 'REDIS' ? 'default（可选）' : 'root'" /></div>
            <div class="field"><label>密码</label><input v-model="m.form.password" class="input" type="password" placeholder="连接密码" autocomplete="new-password" /></div>
          </div>

          <template v-else-if="m.tab === 'ssl'">
            <div class="field">
              <label>SSL 模式</label>
              <select v-model="m.form.sslMode" class="input"><option>关闭</option><option>首选</option><option>要求</option><option>验证 CA</option><option>双向验证</option></select>
            </div>
            <div class="form-grid">
              <div class="field"><label>CA 证书路径</label><input class="input mono" placeholder="/path/to/ca.pem" /></div>
              <div class="field"><label>客户端证书</label><input class="input mono" placeholder="/path/to/client-cert.pem" /></div>
              <div class="field"><label>客户端私钥</label><input class="input mono" placeholder="/path/to/client-key.pem" /></div>
            </div>
            <div class="hint">SSL 证书配置将在后续版本接入连接参数。</div>
          </template>

          <template v-else-if="m.tab === 'ssh'">
            <div class="field">
              <label>SSH 隧道 / 跳板机</label>
              <select v-model="m.form.sshTunnelId" class="input">
                <option value="">不使用隧道，直连目标</option>
                <option v-for="s in sshList" :key="s.id" :value="s.id">{{ s.name }}（{{ s.username }}@{{ s.host }}:{{ s.port }}）</option>
              </select>
              <span class="hint">目标数据库在内网时，选择一台 SSH 服务器建立本地端口转发；连接配置保存后会自动复用该隧道。</span>
            </div>
            <div v-if="!sshList.length" class="err-box">还没有 SSH 连接，请先创建一个 SSH 连接作为跳板机。</div>
          </template>

          <template v-else>
            <div class="hint">通过 HTTP 代理连接数据库（规划中，仅保留入口）。</div>
            <div class="field"><label>代理 URL</label><input v-model="m.form.httpUrl" class="input mono" placeholder="https://proxy.example.com" /></div>
          </template>
        </div>
        <div class="wiz-foot">
          <button class="btn btn-sm" @click="testConn">测试连接</button>
          <span class="spacer"></span>
          <button class="btn" @click="back">上一步</button>
          <button class="btn" @click="closeModal">取消</button>
          <button class="btn btn-primary" @click="save">创建连接</button>
        </div>
      </template>
    </div>
  </div>
</template>
