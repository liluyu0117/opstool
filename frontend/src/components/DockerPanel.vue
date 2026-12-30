<script setup>
import { ref, reactive, computed, onMounted, watch } from 'vue'
import { api } from '../api.js'
import { store, openModal, openCtx, loadConnections } from '../store.js'
import { toast, copyText, fmtSize, askConfirm } from '../ui.js'
import PanelResizer from './PanelResizer.vue'
import { usePanelWidth } from '../resize.js'

const listW = usePanelWidth('docker-list', 282, 220, 480)
const conns = ref([])
const selected = ref('')
const connected = ref('')
const tab = ref('containers')
const search = ref('')
const filter = ref('')
const loading = ref(false)
const data = reactive({ containers: [], images: [], volumes: [], networks: [] })

const logsModal = reactive({ open: false, name: '', loading: false, text: '', error: '' })
async function openLogs(c) {
  logsModal.open = true
  logsModal.name = c.name || c.id
  logsModal.loading = true
  logsModal.text = ''
  logsModal.error = ''
  try {
    const res = await api.get(`/api/docker/connections/${connected.value}/containers/${c.id}/logs?tail=300`)
    logsModal.text = (res && res.logs) || '(暂无日志)'
  } catch (e) {
    logsModal.error = e.message || '读取日志失败'
  } finally {
    logsModal.loading = false
  }
}
function copyLogs() {
  copyText(logsModal.text || '', '容器日志')
}

const filteredConns = computed(() => {
  const q = search.value.trim().toLowerCase()
  return conns.value.filter((d) => !q || (d.name + ' ' + d.endpoint).toLowerCase().includes(q))
})
const current = computed(() => conns.value.find((d) => d.id === selected.value) || null)
const filteredContainers = computed(() => {
  const q = filter.value.trim().toLowerCase()
  return (data.containers || []).filter((c) => !q || (c.name + ' ' + c.image).toLowerCase().includes(q))
})
const runningCount = computed(() => (data.containers || []).filter((c) => c.state === 'running').length)

async function loadConns() {
  try {
    conns.value = await api.get('/api/docker/connections')
    if (selected.value && !conns.value.some((d) => d.id === selected.value)) selected.value = ''
    if (!selected.value) selected.value = store.dockerSelected || (conns.value[0]?.id || '')
    if (connected.value && !conns.value.some((d) => d.id === connected.value)) connected.value = ''
    if (store.dockerConnected && conns.value.some((d) => d.id === store.dockerConnected) && selected.value === store.dockerConnected) connected.value = store.dockerConnected
  } catch (e) {
    toast(e.message, 'error')
  }
}

function selectDocker(d) {
  selected.value = d.id
  store.dockerSelected = d.id
  if (connected.value !== d.id) connected.value = ''
}

function openDocker(d) {
  selected.value = d.id
  store.dockerSelected = d.id
  connect()
}

async function connect() {
  const d = current.value
  if (!d) return
  connected.value = d.id
  store.dockerConnected = d.id
  tab.value = 'containers'
  await loadTab('containers')
}

function disconnect() {
  connected.value = ''
  store.dockerConnected = null
  toast('已断开 Docker 连接')
}

async function loadTab(t) {
  const d = current.value
  if (!d || connected.value !== d.id) return
  loading.value = true
  try {
    if (t === 'containers') data.containers = await api.get(`/api/docker/connections/${d.id}/containers`)
    else if (t === 'images') data.images = await api.get(`/api/docker/connections/${d.id}/images`)
    else if (t === 'volumes') data.volumes = await api.get(`/api/docker/connections/${d.id}/volumes`)
    else if (t === 'networks') data.networks = await api.get(`/api/docker/connections/${d.id}/networks`)
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    loading.value = false
  }
}

function setTab(t) {
  tab.value = t
  loadTab(t)
}

async function toggleContainer(c) {
  const d = current.value
  if (!d) return
  const action = c.state === 'running' ? 'stop' : 'start'
  try {
    await api.post(`/api/docker/connections/${d.id}/containers/${encodeURIComponent(c.id)}/${action}`)
    toast(`${c.name} 已${action === 'start' ? '启动' : '停止'}`, 'success')
    await loadTab('containers')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

function dockerCtx(ev, d) {
  openCtx(ev, [
    { label: '连接', icon: '▶', cls: 'load', action: () => openDocker(d) },
    { label: '测试连接', icon: '✓', action: () => testDocker(d) },
    { sep: true },
    { label: '复制地址', icon: '⎘', action: () => copyText(d.endpoint, '地址') },
    { label: '编辑', icon: '✎', action: () => openModal({ type: 'docker', dockerId: d.id }) },
    { label: '删除', icon: '✕', cls: 'danger', action: () => removeDocker(d) }
  ])
}

async function testDocker(d) {
  try {
    const res = await api.post(`/api/docker/connections/${d.id}/test`)
    toast(res.message || '连接成功', 'success')
  } catch (e) {
    toast(e.message, 'error', 6000)
  }
}

async function removeDocker(d) {
  if (!(await askConfirm(`确定删除 Docker 连接「${d.name}」吗？`, '删除连接'))) return
  try {
    await api.del(`/api/docker/connections/${d.id}`)
    if (connected.value === d.id) disconnect()
    if (selected.value === d.id) selected.value = ''
    await loadConns()
    toast('已删除', 'success')
  } catch (e) {
    toast(e.message, 'error')
  }
}

function modeBadge(m) {
  return m === 'ssh' ? ['badge-purple', 'SSH'] : m === 'tcp' ? ['badge-cyan', 'TCP'] : ['badge-gray', 'Socket']
}

onMounted(loadConns)
watch(() => store.dockerVersion, loadConns)
</script>

<template>
  <div class="split">
    <aside class="list-panel docker-side" :style="{ width: listW + 'px' }">
      <div class="lp-head">
        <div class="lp-title">Docker 连接 <span class="count">{{ conns.length }}</span></div>
        <button class="btn btn-primary btn-sm" @click="openModal({ type: 'docker' })">＋ 新建</button>
      </div>
      <div class="lp-search"><input v-model="search" class="input" placeholder="搜索连接" /></div>
      <div class="lp-scroll">
        <div
          v-for="d in filteredConns"
          :key="d.id"
          class="conn-row"
          :class="{ selected: selected === d.id }"
          @click="selectDocker(d)"
          @dblclick="openDocker(d)"
          @contextmenu="dockerCtx($event, d)"
        >
          <div class="ci cyan">DKR</div>
          <div class="cr-main">
            <div class="cr-top"><span class="cr-name">{{ d.name }}</span><span v-if="connected === d.id" class="dot ok"></span></div>
            <div class="cr-sub">{{ d.endpoint }}</div>
          </div>
          <div class="cr-right"><span class="badge" :class="modeBadge(d.mode)[0]">{{ modeBadge(d.mode)[1] }}</span></div>
        </div>
        <div v-if="!filteredConns.length" class="lp-empty" style="padding: 14px 8px">{{ search.trim() ? '没有匹配的连接' : '点击「新建」添加远程连接' }}</div>
      </div>
      <div class="lp-foot">支持 TCP / SSH 隧道连接 Docker 守护进程</div>
    </aside>
    <PanelResizer v-model="listW" :min="220" :max="480" :default-width="282" />

    <section class="main-panel docker-main">
      <template v-if="!current">
        <div class="ws-empty">
          <div class="we-icon">🐳</div>
          <h3>Docker 管理</h3>
          <p>双击左侧连接，查看容器、镜像、存储卷和网络</p>
        </div>
      </template>

      <template v-else-if="connected !== current.id">
        <div class="ws-empty">
          <div class="we-icon">🐳</div>
          <h3>Docker 管理</h3>
          <p>双击左侧连接，查看容器、镜像、存储卷和网络</p>
          <div class="ws-conn-card">
            <div class="ci cyan">DKR</div>
            <div><div class="name">{{ current.name }}</div><div class="sub">{{ current.endpoint }}</div></div>
            <button class="btn btn-primary btn-sm" @click="connect">连接</button>
          </div>
          <div class="we-actions">
            <button class="btn btn-sm" @click="testDocker(current)">测试连接</button>
            <button class="btn btn-sm" @click="openModal({ type: 'docker', dockerId: current.id })">编辑连接</button>
            <button class="btn btn-sm" @click="openModal({ type: 'docker' })">新建连接</button>
          </div>
        </div>
      </template>

      <template v-else>
        <div class="wb-top">
          <div class="wb-title"><span class="dot ok"></span> {{ current.name }} <span class="mono">{{ current.endpoint }}</span> <span class="badge badge-emerald">已连接</span></div>
          <div class="wb-top-right">
            <button class="btn btn-sm" @click="loadTab(tab)">刷新</button>
            <button class="btn btn-sm" @click="disconnect">断开</button>
          </div>
        </div>
        <div class="docker-ws">
          <div class="wb-tabs docker-tabs">
            <button class="wb-tab" :class="{ active: tab === 'containers' }" @click="setTab('containers')">容器 <span class="tab-count">{{ data.containers.length }}</span></button>
            <button class="wb-tab" :class="{ active: tab === 'images' }" @click="setTab('images')">镜像 <span class="tab-count">{{ data.images.length }}</span></button>
            <button class="wb-tab" :class="{ active: tab === 'volumes' }" @click="setTab('volumes')">存储卷 <span class="tab-count">{{ data.volumes.length }}</span></button>
            <button class="wb-tab" :class="{ active: tab === 'networks' }" @click="setTab('networks')">网络 <span class="tab-count">{{ data.networks.length }}</span></button>
          </div>

          <template v-if="tab === 'containers'">
            <div class="docker-toolbar">
              <div class="tt-left">
                <input v-model="filter" class="input" placeholder="筛选容器名称 / 镜像" />
                <span class="hint">运行中 {{ runningCount }} / {{ data.containers.length }}</span>
              </div>
              <div class="tt-right"><button class="btn btn-sm" @click="loadTab('containers')">{{ loading ? '加载中…' : '刷新' }}</button></div>
            </div>
            <div class="grid-scroll">
              <table class="data-table">
                <thead><tr><th>名称</th><th>镜像</th><th>状态</th><th>端口映射</th><th>创建时间</th><th style="text-align: right">操作</th></tr></thead>
                <tbody>
                  <tr v-for="c in filteredContainers" :key="c.id">
                    <td style="font-weight: 600; color: var(--text)">{{ c.name }}</td>
                    <td>{{ c.image }}</td>
                    <td><span class="state-badge" :class="c.state === 'running' ? 'state-running' : 'state-exited'"><span class="dot" :class="{ ok: c.state === 'running' }"></span>{{ c.state === 'running' ? '运行中' : c.state }}</span></td>
                    <td class="docker-port">{{ c.ports }}</td>
                    <td>{{ c.created }}</td>
                    <td>
                      <div class="row-actions">
                        <button class="btn btn-ghost btn-sm" @click="toggleContainer(c)">{{ c.state === 'running' ? '停止' : '启动' }}</button>
                        <button class="btn btn-ghost btn-sm" @click="openLogs(c)">日志</button>
                      </div>
                    </td>
                  </tr>
                  <tr v-if="!filteredContainers.length && !loading"><td colspan="6" style="text-align: center; color: var(--text-faint); padding: 24px">没有容器</td></tr>
                </tbody>
              </table>
            </div>
          </template>

          <template v-else-if="tab === 'images'">
            <div class="docker-toolbar"><div class="tt-left"><span class="hint">共 {{ data.images.length }} 个镜像</span></div></div>
            <div class="grid-scroll">
              <table class="data-table">
                <thead><tr><th>仓库</th><th>标签</th><th>镜像 ID</th><th>大小</th><th>创建时间</th></tr></thead>
                <tbody>
                  <tr v-for="im in data.images" :key="im.id">
                    <td style="font-weight: 600; color: var(--text)">{{ im.repo }}</td>
                    <td><span class="badge badge-gray">{{ im.tag }}</span></td>
                    <td>{{ im.id.slice(0, 12) }}</td><td>{{ im.size }}</td><td>{{ im.created }}</td>
                  </tr>
                  <tr v-if="!data.images.length && !loading"><td colspan="5" style="text-align: center; color: var(--text-faint); padding: 24px">没有镜像</td></tr>
                </tbody>
              </table>
            </div>
          </template>

          <template v-else-if="tab === 'volumes'">
            <div class="docker-toolbar"><div class="tt-left"><span class="hint">共 {{ data.volumes.length }} 个存储卷</span></div></div>
            <div class="grid-scroll">
              <table class="data-table">
                <thead><tr><th>名称</th><th>驱动</th><th>挂载点</th><th>创建时间</th></tr></thead>
                <tbody>
                  <tr v-for="v in data.volumes" :key="v.name">
                    <td style="font-weight: 600; color: var(--text)">{{ v.name }}</td><td><span class="badge badge-gray">{{ v.driver }}</span></td><td>{{ v.mount }}</td><td>{{ v.created }}</td>
                  </tr>
                  <tr v-if="!data.volumes.length && !loading"><td colspan="4" style="text-align: center; color: var(--text-faint); padding: 24px">没有存储卷</td></tr>
                </tbody>
              </table>
            </div>
          </template>

          <template v-else>
            <div class="docker-toolbar"><div class="tt-left"><span class="hint">共 {{ data.networks.length }} 个网络</span></div></div>
            <div class="grid-scroll">
              <table class="data-table">
                <thead><tr><th>名称</th><th>驱动</th><th>子网</th><th>网关</th><th>容器数</th></tr></thead>
                <tbody>
                  <tr v-for="n in data.networks" :key="n.name">
                    <td style="font-weight: 600; color: var(--text)">{{ n.name }}</td><td><span class="badge badge-gray">{{ n.driver }}</span></td><td>{{ n.subnet }}</td><td>{{ n.gateway }}</td><td>{{ n.containers }}</td>
                  </tr>
                  <tr v-if="!data.networks.length && !loading"><td colspan="5" style="text-align: center; color: var(--text-faint); padding: 24px">没有网络</td></tr>
                </tbody>
              </table>
            </div>
          </template>
        </div>
      </template>
    </section>
    <div v-if="logsModal.open" class="modal-mask" @click.self="logsModal.open = false">
      <div class="modal" style="width: min(920px, 92vw)">
        <div class="modal-head">
          <h3>容器日志 · {{ logsModal.name }} <span class="hint" style="font-weight:400">最近 300 行</span></h3>
          <button class="btn btn-ghost btn-sm" @click="logsModal.open = false">✕</button>
        </div>
        <div class="modal-body" style="gap:8px">
          <div v-if="logsModal.error" class="err-banner">{{ logsModal.error }}</div>
          <div v-else-if="logsModal.loading" class="loading-box"><span class="spin lg"></span><span>正在读取容器日志…</span></div>
          <pre v-else class="docker-logs-pre">{{ logsModal.text }}</pre>
        </div>
        <div class="modal-foot">
          <button class="btn btn-sm" :disabled="!logsModal.text" @click="copyLogs">复制日志</button>
          <span class="spacer"></span>
          <button class="btn btn-primary" @click="logsModal.open = false">关闭</button>
        </div>
      </div>
    </div>
  </div>
</template>
