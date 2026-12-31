<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { api } from '../api.js'
import { store, loadConnections, findConn, openModal, openCtx, markStatus } from '../store.js'
import { toast, copyText, TYPE_META, askConfirm } from '../ui.js'
import TerminalWorkspace from '../components/TerminalWorkspace.vue'
import SftpPanel from '../components/SftpPanel.vue'
import DockerPanel from '../components/DockerPanel.vue'
import PanelResizer from '../components/PanelResizer.vue'
import DropSelect from '../components/DropSelect.vue'
import { usePanelWidth } from '../resize.js'

const filesW = usePanelWidth('ops-files-list', 300, 220, 600)

const fileConnId = ref('')

const serverQ = ref('')
const sshList = computed(() => store.connections.filter((c) => c.type === 'SSH'))
const filteredSsh = computed(() => {
  const q = serverQ.value.trim().toLowerCase()
  if (!q) return sshList.value
  return sshList.value.filter((c) => (c.name + ' ' + c.host + ' ' + c.port + ' ' + (c.username || '')).toLowerCase().includes(q))
})
const onlineCount = computed(() => sshList.value.filter((c) => store.status[c.id] === 'ok' || store.opsTerminalConn === c.id).length)
const termConn = computed(() => (store.opsTerminalConn ? findConn(store.opsTerminalConn) : null))
const tunnelConns = computed(() => store.connections.filter((c) => c.sshTunnelId))

function setTab(t) {
  store.opsTab = t
  if (t === 'tunnels') loadAdTunnels()
}

const adTunnels = ref([])
const adLoading = ref(false)
const tunnelForm = reactive({ connId: '', type: 'local', localPort: '', remoteHost: '127.0.0.1', remotePort: '' })
const sshOptions = computed(() => sshList.value.map((c) => ({ label: c.name + ' (' + c.host + ':' + c.port + ')', value: c.id })))
async function loadAdTunnels() {
  try { adTunnels.value = (await api.get('/api/ssh/tunnels')) || [] } catch (e) { /* ignore */ }
}
async function createAdTunnel() {
  if (!tunnelForm.connId) return toast('请选择 SSH 服务器', 'error')
  adLoading.value = true
  try {
    await api.post('/api/ssh/tunnels', { connId: tunnelForm.connId, type: tunnelForm.type, localPort: Number(tunnelForm.localPort) || 0, remoteHost: tunnelForm.remoteHost.trim(), remotePort: Number(tunnelForm.remotePort) || 0 })
    toast('隧道已创建', 'success')
    await loadAdTunnels()
  } catch (e) { toast(e.message, 'error', 6000) } finally { adLoading.value = false }
}
async function stopAdTunnel(t) {
  try { await api.del('/api/ssh/tunnels/' + encodeURIComponent(t.id)); toast('隧道已停止', 'info'); await loadAdTunnels() } catch (e) { toast(e.message, 'error', 5000) }
}

function openTerminal(c) {
  store.opsTerminalConn = c.id
  markStatus(c.id, 'ok')
  store.opsTab = 'servers'
}

function closeTerminal() {
  store.opsTerminalConn = null
}

function testConn(c) {
  api.post(`/api/connections/${c.id}/test`)
    .then((res) => { markStatus(c.id, 'ok'); toast(res.message || '连接成功', 'success') })
    .catch((e) => { markStatus(c.id, 'fail'); toast(e.message, 'error', 5000) })
}

function serverCtx(ev, c) {
  openCtx(ev, [
    { label: '打开终端', icon: '▶', cls: 'load', action: () => openTerminal(c) },
    { label: '测试连接', icon: '✓', action: () => testConn(c) },
    { label: '分享', icon: '↗', action: () => openModal({ type: 'share', connId: c.id }) },
    { label: '编辑', icon: '✎', action: () => openModal({ type: 'conn-edit', connId: c.id }) },
    { sep: true },
    { label: '复制地址', icon: '⎘', action: () => copyText(c.host + ':' + c.port, '地址') },
    { label: '删除', icon: '✕', cls: 'danger', action: () => removeConn(c) }
  ])
}

async function removeConn(c) {
  if (!(await askConfirm(`确定删除连接「${c.name}」吗？`, '删除连接'))) return
  try {
    await api.del(`/api/connections/${c.id}`)
    if (store.opsTerminalConn === c.id) store.opsTerminalConn = null
    await loadConnections()
    toast('连接已删除', 'success')
  } catch (e) {
    toast(e.message, 'error')
  }
}

const tunnelName = (id) => {
  const t = findConn(id)
  return t ? t.name : '（已删除）'
}

onMounted(async () => {
  if (!store.connections.length) await loadConnections().catch((e) => toast(e.message, 'error'))
  if (!fileConnId.value && sshList.value.length) fileConnId.value = sshList.value[0].id
  if (store.opsTab === 'files' && !fileConnId.value && sshList.value.length) fileConnId.value = sshList.value[0].id
  if (!tunnelForm.connId && sshList.value.length) tunnelForm.connId = sshList.value[0].id
  if (store.opsTab === 'tunnels') loadAdTunnels()
})
</script>

<template>
  <div class="page active">
    <div class="pill-tabs">
      <button class="pill-tab" :class="{ active: store.opsTab === 'servers' }" @click="setTab('servers')">服务器</button>
      <button class="pill-tab" :class="{ active: store.opsTab === 'docker' }" @click="setTab('docker')">Docker</button>
      <button class="pill-tab" :class="{ active: store.opsTab === 'files' }" @click="setTab('files')">文件传输</button>
      <button class="pill-tab" :class="{ active: store.opsTab === 'tunnels' }" @click="setTab('tunnels')">端口转发</button>
    </div>

    <!-- 服务器 -->
    <template v-if="store.opsTab === 'servers'">
      <TerminalWorkspace
        v-if="termConn"
        :conn="termConn"
        @close="closeTerminal"
        @select="(id) => { store.opsTerminalConn = id }"
      />
      <template v-else>
        <div class="sec-block">
          <div>
            <h2>服务器 <span class="muted">{{ onlineCount }} / {{ sshList.length }} 在线</span></h2>
            <p>保存 SSH 主机，一键打开终端与 SFTP（合并在同一页面）；数据库和 Redis 可复用这些服务器做端口转发访问内网服务。</p>
          </div>
          <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建连接</button>
        </div>
        <div v-if="sshList.length" class="lp-search ops-srv-search">
          <input v-model="serverQ" class="input" placeholder="搜索服务器名称 / 主机 / 用户名" data-global-search />
        </div>
        <div class="srv-list">
          <div v-for="c in filteredSsh" :key="c.id" class="srv-card" @contextmenu="serverCtx($event, c)">
            <div class="srv-main">
              <div class="srv-name"><span class="dot" :class="{ ok: store.status[c.id] === 'ok' || store.opsTerminalConn === c.id }"></span> {{ c.name }} <span class="badge badge-cyan">SSH</span></div>
              <div class="srv-sub">{{ c.username }}@{{ c.host }}:{{ c.port }}</div>
              <div class="srv-tags"><span>最近使用：{{ store.status[c.id] === 'ok' ? '刚刚' : '-' }}</span><span>认证：密码</span><span v-if="c.sshTunnelId">被用作跳板机</span></div>
            </div>
            <div class="srv-actions">
              <button class="btn btn-primary btn-sm" @click="openTerminal(c)">打开终端</button>
              <button class="btn btn-sm" @click="openTerminal(c)">SFTP</button>
              <button class="btn btn-sm" @click="testConn(c)">测试</button>
              <button class="btn btn-sm" @click="openModal({ type: 'share', connId: c.id })">分享</button>
              <button class="btn btn-ghost btn-sm" @click="openModal({ type: 'conn-edit', connId: c.id })">编辑</button>
              <button class="btn btn-ghost btn-sm danger" @click="removeConn(c)">删除</button>
            </div>
          </div>
          <div v-if="sshList.length && !filteredSsh.length" class="lp-empty" style="padding:18px">没有匹配的服务器</div>
          <div v-if="!sshList.length" class="ws-empty">
            <div class="we-icon">🖥️</div>
            <h3>还没有 SSH 连接</h3>
            <p>新建 SSH 连接后可以打开终端与 SFTP 文件管理，也可以作为数据库 / Redis 的跳板机</p>
            <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建连接</button>
          </div>
        </div>
      </template>
    </template>

    <!-- Docker -->
    <DockerPanel v-else-if="store.opsTab === 'docker'" />

    <!-- 文件传输 -->
    <template v-else-if="store.opsTab === 'files'">
      <div v-if="!sshList.length" class="ws-empty">
        <div class="we-icon">📁</div>
        <h3>还没有 SSH 连接</h3>
        <p>SFTP 复用 SSH 连接，请先新建一台 SSH 主机</p>
        <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建连接</button>
      </div>
      <div v-else class="split">
        <aside class="list-panel fs-sessions" :style="{ width: filesW + 'px' }">
          <div class="lp-head"><div class="lp-title">SSH 连接 <span class="count">{{ sshList.length }}</span></div></div>
          <div class="lp-scroll">
            <button v-for="s in sshList" :key="s.id" class="fs-sess-row" :class="{ active: fileConnId === s.id }" @click="fileConnId = s.id">
              <span class="dot" :class="{ ok: store.status[s.id] === 'ok' }"></span>
              <span style="min-width: 0; flex: 1"><div class="fs-name">{{ s.name }}</div><div class="fs-addr">{{ s.username }}@{{ s.host }}:{{ s.port }}</div></span>
            </button>
          </div>
          <div class="lp-foot">与终端共享同一套 SFTP 能力</div>
        </aside>
        <PanelResizer v-model="filesW" :min="220" :max="600" :default-width="300" />
        <section class="main-panel" style="display: flex; flex-direction: column; overflow: hidden">
          <SftpPanel v-if="fileConnId" :conn-id="fileConnId" />
        </section>
      </div>
    </template>

    <!-- 端口转发 -->
    <template v-else>
      <div class="sec-block">
        <div>
          <h2>端口转发 <span class="muted">{{ adTunnels.filter((t) => t.running).length }} 个临时隧道运行中 · {{ tunnelConns.length }} 个连接配置了 SSH 隧道</span></h2>
          <p>支持本地转发（本机端口 → 远程目标）、远程转发、动态 SOCKS5 代理；也可以给数据库/Redis 连接配置固定 SSH 跳板机。</p>
        </div>
      </div>
      <div class="card" style="flex-shrink: 0">
        <div class="card-head">新建临时 SSH 隧道</div>
        <div class="card-body">
          <div class="map-row">
            <label>SSH 服务器</label>
            <div style="width: 220px"><DropSelect size="sm" :model-value="tunnelForm.connId" :options="sshOptions" @update:model-value="(v) => (tunnelForm.connId = v)" /></div>
            <label>类型</label>
            <div style="width: 160px"><DropSelect size="sm" :model-value="tunnelForm.type" :options="[{ label: '本地转发 -L', value: 'local' }, { label: '远程转发 -R', value: 'remote' }, { label: '动态 SOCKS5 -D', value: 'dynamic' }]" @update:model-value="(v) => (tunnelForm.type = v)" /></div>
            <template v-if="tunnelForm.type === 'local'">
              <label>本机端口（0 自动）</label><input v-model="tunnelForm.localPort" class="input mono" style="width: 110px; height: 28px" placeholder="如 13306" />
              <label>目标主机</label><input v-model="tunnelForm.remoteHost" class="input mono" style="width: 160px; height: 28px" placeholder="10.0.0.5" />
              <label>目标端口</label><input v-model="tunnelForm.remotePort" class="input mono" style="width: 90px; height: 28px" placeholder="3306" />
            </template>
            <template v-else-if="tunnelForm.type === 'remote'">
              <label>远程监听端口</label><input v-model="tunnelForm.localPort" class="input mono" style="width: 110px; height: 28px" placeholder="如 18080" />
              <label>转发到主机</label><input v-model="tunnelForm.remoteHost" class="input mono" style="width: 160px; height: 28px" placeholder="127.0.0.1" />
              <label>转发到端口</label><input v-model="tunnelForm.remotePort" class="input mono" style="width: 100px; height: 28px" placeholder="如 80" />
            </template>
            <template v-else>
              <label>SOCKS5 本机端口</label><input v-model="tunnelForm.localPort" class="input mono" style="width: 110px; height: 28px" placeholder="1080" />
            </template>
            <button class="btn btn-primary btn-sm" :disabled="adLoading" @click="createAdTunnel">{{ adLoading ? '创建中…' : '创建隧道' }}</button>
          </div>
        </div>
      </div>
      <div v-if="adTunnels.length" class="card" style="flex-shrink: 0">
        <div class="card-head">临时隧道 <span class="hint">· {{ adTunnels.length }} 个</span></div>
        <div class="card-body">
          <div v-for="t in adTunnels" :key="t.id" class="tunnel-card" style="margin-bottom: 6px">
            <div class="tunnel-main">
              <div class="tunnel-name"><span class="dot" :class="{ ok: t.running }"></span> {{ t.connName }} <span class="badge badge-purple">{{ t.type === 'local' ? '本地转发' : t.type === 'remote' ? '远程转发' : 'SOCKS5' }}</span></div>
              <div class="tunnel-flow">
                <template v-if="t.type === 'local'">127.0.0.1:{{ t.localPort }} → {{ t.remoteHost }}:{{ t.remotePort }}</template>
                <template v-else-if="t.type === 'remote'">远程 :{{ t.remotePort }} → {{ t.remoteHost }}:{{ t.localPort }}</template>
                <template v-else>SOCKS5 代理 127.0.0.1:{{ t.localPort }}</template>
                · {{ t.running ? '运行中' : '已停止' }}
              </div>
            </div>
            <div class="tunnel-actions">
              <button v-if="t.type === 'local'" class="btn btn-sm" @click="copyText('127.0.0.1:' + t.localPort, '本机地址')">复制本机地址</button>
              <button class="btn btn-danger btn-sm" @click="stopAdTunnel(t)">停止</button>
            </div>
          </div>
        </div>
      </div>
      <div class="sec-block" style="flex-shrink: 0">
        <div><h2 style="font-size: 13px">数据库 / Redis 固定隧道 <span class="muted">{{ tunnelConns.length }} 个</span></h2></div>
      </div>
      <div class="tunnel-list">
        <div v-for="c in tunnelConns" :key="c.id" class="tunnel-card">
          <div class="tunnel-main">
            <div class="tunnel-name">
              <span class="dot"></span> {{ c.name }}
              <span class="badge" :class="'badge-' + TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.label }}</span>
            </div>
            <div class="tunnel-flow">
              本机端口（自动分配）→ <span class="chip">{{ c.host }}:{{ c.port }}</span> 经 <span class="chip">{{ tunnelName(c.sshTunnelId) }}</span>
            </div>
          </div>
          <div class="tunnel-actions">
            <button class="btn btn-sm" @click="copyText(c.host + ':' + c.port, '目标地址')">复制目标地址</button>
            <button class="btn btn-sm" @click="openModal({ type: 'conn-edit', connId: c.id })">编辑隧道配置</button>
          </div>
        </div>
        <div v-if="!tunnelConns.length" class="ws-empty">
          <div class="we-icon">⛓</div>
          <h3>还没有配置 SSH 隧道的连接</h3>
          <p>在新建数据库 / Redis 连接时，切换「SSH」页签选择跳板机即可</p>
        </div>
      </div>
    </template>
  </div>
</template>
