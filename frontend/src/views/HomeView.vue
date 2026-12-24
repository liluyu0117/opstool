<script setup>
import { computed, onMounted, ref } from 'vue'
import { api } from '../api.js'
import { store, loadConnections, findConn, openModal, openCtx, markStatus, openConn } from '../store.js'
import { toast, TYPE_META, copyText, askConfirm } from '../ui.js'
import PanelResizer from '../components/PanelResizer.vue'
import { usePanelWidth } from '../resize.js'

const testingId = ref('')
const listW = usePanelWidth('home-list', 300, 220, 600)

const filtered = computed(() => {
  const q = store.homeSearch.trim().toLowerCase()
  return store.connections.filter((c) => !q || (c.name + ' ' + c.host + ' ' + c.type + ' ' + c.port).toLowerCase().includes(q))
})
const isOnline = (c) => store.status[c.id] === 'ok' || (store.devTabs || []).includes(c.id) || store.opsTerminalConn === c.id
const onlineList = computed(() => filtered.value.filter(isOnline))
const offlineList = computed(() => filtered.value.filter((c) => !isOnline(c)))
const selected = computed(() => findConn(store.selectedHome))
const activeCount = computed(() => store.connections.filter(isOnline).length)

function select(c) {
  store.selectedHome = c.id
}

function test(c) {
  testingId.value = c.id
  api.post(`/api/connections/${c.id}/test`)
    .then((res) => {
      markStatus(c.id, 'ok')
      toast(res.message || '连接成功', 'success')
    })
    .catch((e) => {
      markStatus(c.id, 'fail')
      toast(e.message, 'error', 5000)
    })
    .finally(() => { testingId.value = '' })
}

function connCtx(ev, c) {
  const isSsh = c.type === 'SSH'
  openCtx(ev, [
    { label: isSsh ? '打开终端' : c.type === 'REDIS' ? '打开 Redis' : '进入工作台', icon: '▶', cls: 'load', action: () => openConn(c) },
    { label: '测试连接', icon: '✓', action: () => test(c) },
    { label: '分享', icon: '↗', action: () => openModal({ type: 'share', connId: c.id }) },
    { label: '编辑', icon: '✎', action: () => openModal({ type: 'conn-edit', connId: c.id }) },
    { sep: true },
    { label: '复制地址', icon: '⎘', action: () => copyText(c.host + ':' + c.port, '地址') },
    { label: '删除', icon: '✕', cls: 'danger', action: () => remove(c) }
  ])
}

async function remove(c) {
  if (!(await askConfirm(`确定删除连接「${c.name}」吗？`, '删除连接'))) return
  try {
    await api.del(`/api/connections/${c.id}`)
    if (store.devConn === c.id) { store.devConn = null; store.devSub = null }
    store.devTabs = (store.devTabs || []).filter((id) => id !== c.id)
    if (store.opsTerminalConn === c.id) store.opsTerminalConn = null
    await loadConnections()
    toast('连接已删除', 'success')
  } catch (e) {
    toast(e.message, 'error')
  }
}

const tunnelName = (c) => {
  if (!c.sshTunnelId) return '不使用'
  const t = findConn(c.sshTunnelId)
  return t ? t.name : '（已删除）'
}

onMounted(() => {
  loadConnections().catch((e) => toast(e.message, 'error'))
})
</script>

<template>
  <div class="page active">
    <div class="split">
      <aside class="list-panel" :style="{ width: listW + 'px' }">
        <div class="lp-head">
          <div class="lp-title">我的连接 <span class="count">{{ store.connections.length }}</span></div>
          <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建</button>
        </div>
        <div class="lp-search">
          <input v-model="store.homeSearch" class="input" placeholder="搜索名称、地址或类型" />
        </div>
        <div class="lp-scroll">
          <div class="lp-group">
            <div class="lp-group-head">已连接 <span class="cnt">{{ activeCount }}</span><span class="lp-group-sub">双击进入工作台</span></div>
            <div
              v-for="c in onlineList"
              :key="c.id"
              class="conn-row"
              :class="{ selected: store.selectedHome === c.id }"
              @click="select(c)"
              @dblclick="openConn(c)"
              @contextmenu="connCtx($event, c)"
            >
              <div class="ci" :class="TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.icon }}</div>
              <div class="cr-main">
                <div class="cr-top"><span class="cr-name">{{ c.name }}</span><span class="dot ok"></span></div>
                <div class="cr-sub">{{ c.username ? c.username + '@' : '' }}{{ c.host }}:{{ c.port }}{{ c.type === 'REDIS' ? ' / db' + (c.database || '0') : '' }}</div>
              </div>
              <div class="cr-right"><span class="badge" :class="'badge-' + TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.label }}</span></div>
            </div>
            <div v-if="!onlineList.length" class="lp-empty">暂无已连接的会话</div>
          </div>
          <div class="lp-group">
            <div class="lp-group-head">未连接 <span class="cnt">{{ offlineList.length }}</span></div>
            <div
              v-for="c in offlineList"
              :key="c.id"
              class="conn-row"
              :class="{ selected: store.selectedHome === c.id }"
              @click="select(c)"
              @dblclick="openConn(c)"
              @contextmenu="connCtx($event, c)"
            >
              <div class="ci" :class="TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.icon }}</div>
              <div class="cr-main">
                <div class="cr-top"><span class="cr-name">{{ c.name }}</span></div>
                <div class="cr-sub">{{ c.username ? c.username + '@' : '' }}{{ c.host }}:{{ c.port }}{{ c.type === 'REDIS' ? ' / db' + (c.database || '0') : '' }}</div>
              </div>
              <div class="cr-right"><span class="badge" :class="'badge-' + TYPE_META[c.type]?.color">{{ TYPE_META[c.type]?.label }}</span></div>
            </div>
            <div v-if="!offlineList.length && !filtered.length" class="lp-empty">没有匹配的连接</div>
          </div>
        </div>
        <div class="lp-foot">凭据使用 AES-GCM 加密存储在本机</div>
      </aside>
      <PanelResizer v-model="listW" :min="220" :max="600" :default-width="300" />

      <section class="main-panel" style="overflow: auto">
        <template v-if="selected">
          <div class="detail-head">
            <div class="dh-left">
              <div class="ci lg" :class="TYPE_META[selected.type]?.color">{{ TYPE_META[selected.type]?.icon }}</div>
              <div style="min-width: 0">
                <h2>
                  {{ selected.name }}
                  <span class="badge" :class="'badge-' + TYPE_META[selected.type]?.color">{{ TYPE_META[selected.type]?.label }}</span>
                  <span v-if="isOnline(selected)" class="badge badge-emerald">已连接</span>
                </h2>
                <div class="sub">{{ selected.username ? selected.username + '@' : '' }}{{ selected.host }}:{{ selected.port }}{{ selected.type === 'REDIS' ? ' / db' + (selected.database || '0') : '' }}{{ selected.type === 'MYSQL' && selected.database ? ' · ' + selected.database : '' }}</div>
              </div>
            </div>
            <div class="dh-actions">
              <button class="btn btn-sm" :disabled="testingId === selected.id" @click="test(selected)">{{ testingId === selected.id ? '测试中…' : '测试连接' }}</button>
              <button class="btn btn-sm" @click="openModal({ type: 'share', connId: selected.id })">分享</button>
              <button class="btn btn-sm" @click="openModal({ type: 'conn-edit', connId: selected.id })">编辑</button>
              <button class="btn btn-primary btn-sm" @click="openConn(selected)">{{ selected.type === 'SSH' ? '打开终端' : selected.type === 'REDIS' ? '打开 Redis' : '进入工作台' }}</button>
            </div>
          </div>
          <div class="detail-body">
            <div class="info-grid">
              <div class="info-item"><label>连接类型</label><div class="val">{{ TYPE_META[selected.type]?.label }}</div></div>
              <div class="info-item"><label>主机地址</label><div class="val mono">{{ selected.host }}:{{ selected.port }}</div></div>
              <div class="info-item"><label>用户名</label><div class="val">{{ selected.username || '未设置' }}</div></div>
              <div class="info-item"><label>{{ selected.type === 'REDIS' ? 'DB 序号' : '默认数据库' }}</label><div class="val">{{ selected.type === 'SSH' ? '—' : (selected.database || '未指定') }}</div></div>
              <div class="info-item"><label>SSH 隧道</label><div class="val" :title="tunnelName(selected)">{{ tunnelName(selected) }}</div></div>
              <div class="info-item"><label>凭据</label><div class="val">{{ selected.hasPassword ? '已加密 · AES-GCM' : '未设置密码' }}</div></div>
              <div class="info-item"><label>连接状态</label><div class="val">{{ isOnline(selected) ? '已连接' : store.status[selected.id] === 'fail' ? '连接失败' : '未连接' }}</div></div>
              <div class="info-item"><label>创建时间</label><div class="val">{{ new Date(selected.createdAt).toLocaleString() }}</div></div>
            </div>
            <div class="two-col">
              <div class="card">
                <div class="card-head">快捷操作 <span class="spacer"></span><span class="hint">常用入口</span></div>
                <div class="card-body">
                  <div class="set-desc">
                    {{ selected.type === 'SSH' ? '打开终端后会同时显示 SFTP 文件管理（FinalShell 布局），可在同一页面完成命令执行与文件传输。' : selected.type === 'MYSQL' ? '进入数据库工作台后可以浏览库表对象、执行 SQL、查看表结构与索引。' : '进入 Redis 浏览器后可以按模式 SCAN 键、查看并编辑字符串值。' }}
                  </div>
                  <div style="display: flex; gap: 8px; margin-top: 10px; flex-wrap: wrap">
                    <button class="btn btn-primary btn-sm" @click="openConn(selected)">{{ selected.type === 'SSH' ? '打开终端' : selected.type === 'REDIS' ? '打开 Redis' : '进入工作台' }}</button>
                    <button class="btn btn-sm" @click="test(selected)">测试连接</button>
                    <button class="btn btn-sm" @click="openModal({ type: 'conn-edit', connId: selected.id })">编辑连接</button>
                  </div>
                </div>
              </div>
              <div class="card">
                <div class="card-head">共享状态 <span class="spacer"></span><button class="btn btn-ghost btn-sm" @click="openModal({ type: 'share-center', tab: 'mine' })">共享中心</button></div>
                <div class="card-body">
                  <div class="set-desc">可以把连接生成分享码或让同事导入；支持有效期、权限与撤销。</div>
                  <div style="display: flex; gap: 8px; margin-top: 10px; flex-wrap: wrap">
                    <button class="btn btn-primary btn-sm" @click="openModal({ type: 'share', connId: selected.id })">生成分享</button>
                    <button class="btn btn-sm" @click="copyText(selected.host + ':' + selected.port, '地址')">复制地址</button>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </template>
        <div v-else class="ws-empty">
          <div class="we-icon">🔌</div>
          <h3>还没有连接</h3>
          <p>创建你的第一个 SSH、MySQL 或 Redis 连接，支持 SSH 跳板机隧道</p>
          <button class="btn btn-primary btn-sm" @click="openModal({ type: 'conn-wizard' })">＋ 新建连接</button>
        </div>
      </section>
    </div>
  </div>
</template>
