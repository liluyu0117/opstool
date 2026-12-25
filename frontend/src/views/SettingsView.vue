<script setup>
import { ref, computed, onMounted } from 'vue'
import { api } from '../api.js'
import { store, openModal, loadConnections } from '../store.js'
import { toast, askConfirm, fmtTime } from '../ui.js'
import { loadSqlLib } from '../sqlLib.js'

const tab = ref('share')
const tabs = [
  ['general', '通用'],
  ['security', '安全与凭据'],
  ['share', '共享与同步'],
  ['package', '打包与关于']
]

const backendAddr = location.host
const exportedSize = computed(() => JSON.stringify(store.connections || []).length)

function exportAll() {
  const payload = {
    exportedAt: new Date().toISOString(),
    note: '不包含密码，仅导出连接配置',
    connections: (store.connections || []).map((c) => ({
      name: c.name, type: c.type, host: c.host, port: c.port, username: c.username, database: c.database, sshTunnelId: c.sshTunnelId
    }))
  }
  const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = 'opstool-connections.json'
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
  toast('已导出连接配置（不含密码）', 'success')
}

// ---------- 坚果云 WebDAV 云盘同步 ----------
const dataDir = ref('')
const sync = ref({ url: 'https://dav.jianguoyun.com/dav/', username: '', password: '', remoteDir: 'OpsTool', hasPassword: false, lastSyncAt: 0, lastRestoreAt: 0 })
const syncBusy = ref('')
const syncResult = ref(null)
const REPORT_LABELS = { notes: '云笔记', sqlLibrary: 'SQL 库', connections: '连接信息' }

async function loadSyncConfig() {
  try {
    const c = await api.get('/api/sync/config')
    sync.value = { ...sync.value, ...c, password: '' }
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}
onMounted(async () => {
  loadSyncConfig()
  try {
    const p = await api.get('/api/system/paths')
    dataDir.value = (p && p.dataDir) || ''
  } catch (e) { /* ignore */ }
})

function syncPayload() {
  return { url: sync.value.url, username: sync.value.username, password: sync.value.password || '', remoteDir: sync.value.remoteDir }
}

async function saveSync(silent = false) {
  try {
    const c = await api.put('/api/sync/config', syncPayload())
    sync.value = { ...sync.value, ...c, password: '' }
    if (!silent) toast('同步配置已保存', 'success')
    return true
  } catch (e) {
    toast(e.message, 'error', 5000)
    return false
  }
}

async function testSync() {
  if (syncBusy.value) return
  syncBusy.value = 'test'
  syncResult.value = null
  try {
    const res = await api.post('/api/sync/test', syncPayload())
    toast(res.message || '坚果云 WebDAV 连接成功', 'success')
  } catch (e) {
    syncResult.value = { type: 'error', message: e.message }
    toast(e.message, 'error', 5000)
  } finally {
    syncBusy.value = ''
  }
}

async function pushSync() {
  if (syncBusy.value) return
  if (!(await saveSync(true))) return
  syncBusy.value = 'push'
  syncResult.value = null
  try {
    const res = await api.post('/api/sync/push')
    syncResult.value = { type: 'push', ...res }
    toast('已同步到坚果云', 'success')
    await loadSyncConfig()
  } catch (e) {
    syncResult.value = { type: 'error', message: e.message }
    toast(e.message, 'error', 5000)
  } finally {
    syncBusy.value = ''
  }
}

async function restoreSync() {
  if (syncBusy.value) return
  if (!(await saveSync(true))) return
  const ok = await askConfirm('将从坚果云下载备份并与本地数据「合并恢复」：\n\n· 云盘记录较新 → 更新本地\n· 本地记录较新 → 保留本地\n· 云盘独有 → 新增到本地\n· 本地独有 → 保留不删除\n· 时间相同但内容不同 → 保留本地并列出冲突\n\n恢复前会自动备份当前本地数据到 ~/.opstool/backups。继续吗？', '从云盘恢复（合并）')
  if (!ok) return
  syncBusy.value = 'restore'
  syncResult.value = null
  try {
    const res = await api.post('/api/sync/restore')
    syncResult.value = { type: 'restore', ...res }
    await loadConnections().catch(() => {})
    loadSqlLib(true)
    store.notesVersion = (store.notesVersion || 0) + 1
    toast('已从云盘合并恢复', 'success')
    await loadSyncConfig()
    if (res.warnings && res.warnings.length) toast('部分数据有警告：' + res.warnings[0], 'info', 5000)
  } catch (e) {
    syncResult.value = { type: 'error', message: e.message }
    toast(e.message, 'error', 5000)
  } finally {
    syncBusy.value = ''
  }
}

function reportRows(report) {
  if (!report) return []
  const rows = []
  for (const key of ['notes', 'sqlLibrary', 'connections']) {
    const r = report[key]
    if (!r) continue
    rows.push({ key, label: REPORT_LABELS[key], added: r.added || 0, updated: r.updated || 0, keptLocal: r.keptLocal || 0, unchanged: r.unchanged || 0, conflicts: r.conflicts || [] })
  }
  return rows
}
</script>

<template>
  <div class="page active">
    <div class="pill-tabs">
      <button v-for="t in tabs" :key="t[0]" class="pill-tab" :class="{ active: tab === t[0] }" @click="tab = t[0]">{{ t[1] }}</button>
    </div>
    <div class="settings-wrap">
      <template v-if="tab === 'general'">
        <div class="set-card">
          <h4>工作区</h4>
          <div class="set-row"><span class="sk">启动时打开</span><span class="sv">首页（我的连接）</span></div>
          <div class="set-row"><span class="sk">界面主题</span><span class="sv">浅色（Xboard 风格）</span></div>
          <div class="set-row"><span class="sk">数据保存位置</span><span class="sv mono" :title="dataDir">{{ dataDir || '应用安装目录/data' }}</span></div>
        </div>
        <div class="set-card">
          <h4>工作台默认行为</h4>
          <div class="set-row"><span class="sk">SQL 查询最大返回行数</span><span class="sv">500（后端限制）</span></div>
          <div class="set-row"><span class="sk">查询超时（秒）</span><span class="sv">30</span></div>
          <div class="set-row"><span class="sk">表格数据预览上限</span><span class="sv">200 行</span></div>
        </div>
      </template>

      <template v-else-if="tab === 'security'">
        <div class="set-card">
          <h4>凭据保护</h4>
          <div class="set-desc">所有连接密码使用 AES-GCM 加密后保存在本机数据目录 <code>connections.json</code>，密钥文件独立存放在 <code>secret.key</code>（数据目录默认位于应用安装目录下的 <code>data</code>，不占用 C 盘用户目录）；分享给他人时默认不携带密码。</div>
          <div class="set-row"><span class="sk">凭据存储</span><span class="sv"><span class="badge badge-emerald">AES-GCM 已启用</span></span></div>
          <div class="set-row"><span class="sk">分享默认策略</span><span class="sv">默认不携带密码、有效期 7 天</span></div>
        </div>
      </template>

      <template v-else-if="tab === 'share'">
        <div class="set-card">
          <h4>连接共享</h4>
          <div class="set-desc">把连接以「分享码」形式共享给同事，接收方在共享中心导入；支持有效期、权限（只读 / 可使用 / 可编辑）与撤销。分享记录保存在 <code>~/.opstool/shares.json</code>。</div>
          <div class="set-row"><span class="sk">共享中心</span><span class="sv"><button class="btn btn-sm" @click="openModal({ type: 'share-center', tab: 'mine' })">打开共享中心</button></span></div>
          <div class="set-row"><span class="sk">导入连接</span><span class="sv"><button class="btn btn-sm" @click="openModal({ type: 'share-center', tab: 'import' })">粘贴分享码导入</button></span></div>
          <div class="set-row"><span class="sk">导出全部连接（不含密码）</span><span class="sv"><span class="hint">{{ store.connections.length }} 个连接 · {{ exportedSize }} 字节</span><button class="btn btn-sm" @click="exportAll">导出 JSON</button></span></div>
        </div>
        <div class="set-card">
          <h4>云盘同步（坚果云 WebDAV）</h4>
          <div class="set-desc">通过坚果云 WebDAV 将 <b>云笔记 / SQL 库 / 连接信息</b> 备份到云端（坚果云 → 账户信息 → 安全选项 → 第三方应用管理 → 添加应用，获取「应用密码」，不是登录密码）。恢复采用「合并」策略：按记录更新时间取较新的一份，本地独有数据不会删除，冲突保留本地并列出，恢复前自动把当前本地数据备份到数据目录下的 <code>backups</code>。</div>
          <div class="sync-form">
            <div class="sync-row"><label>WebDAV 地址</label><input class="input" v-model.trim="sync.url" placeholder="https://dav.jianguoyun.com/dav/" /></div>
            <div class="sync-row"><label>账号</label><input class="input" v-model.trim="sync.username" placeholder="坚果云登录邮箱" /></div>
            <div class="sync-row"><label>应用密码</label><input class="input" type="password" v-model="sync.password" autocomplete="new-password" :placeholder="sync.hasPassword ? '已保存（留空表示不修改）' : '坚果云第三方应用密码'" /></div>
            <div class="sync-row"><label>远程目录</label><input class="input" v-model.trim="sync.remoteDir" placeholder="OpsTool" /></div>
          </div>
          <div class="sync-actions">
            <button class="btn btn-sm" :disabled="!!syncBusy" @click="saveSync()">保存配置</button>
            <button class="btn btn-sm" :disabled="!!syncBusy" @click="testSync">{{ syncBusy === 'test' ? '测试中…' : '测试连接' }}</button>
            <button class="btn btn-primary btn-sm" :disabled="!!syncBusy" @click="pushSync">{{ syncBusy === 'push' ? '同步中…' : '同步到云盘' }}</button>
            <button class="btn btn-sm" :disabled="!!syncBusy" @click="restoreSync">{{ syncBusy === 'restore' ? '恢复中…' : '从云盘恢复（合并）' }}</button>
          </div>
          <div class="set-row"><span class="sk">上次同步到云盘</span><span class="sv mono">{{ sync.lastSyncAt ? fmtTime(sync.lastSyncAt) : '从未同步' }}</span></div>
          <div class="set-row"><span class="sk">上次从云盘恢复</span><span class="sv mono">{{ sync.lastRestoreAt ? fmtTime(sync.lastRestoreAt) : '从未恢复' }}</span></div>

          <div v-if="syncResult" class="sync-result" :class="{ fail: syncResult.type === 'error' }">
            <template v-if="syncResult.type === 'push'">
              <div class="sync-result-title">✓ 已同步到云盘 <span class="hint">· {{ fmtTime(syncResult.syncedAt) }} · 目录 {{ syncResult.remoteDir }}</span></div>
              <div class="hint">云笔记 {{ syncResult.notesCount }} 个顶层条目 · SQL 库 {{ syncResult.sqlCount }} 个脚本 · 连接 {{ syncResult.connCount }} 个 · 文件：{{ (syncResult.files || []).join('、') }}</div>
            </template>
            <template v-else-if="syncResult.type === 'restore'">
              <div class="sync-result-title">✓ 合并恢复完成 <span class="hint">· 本次恢复 {{ fmtTime(syncResult.restoredAt) }}{{ syncResult.remoteSyncedAt ? ' · 云盘备份时间 ' + fmtTime(syncResult.remoteSyncedAt) : '' }}</span></div>
              <table class="sync-report">
                <thead><tr><th>模块</th><th>新增</th><th>更新</th><th>保留本地较新</th><th>未变化</th></tr></thead>
                <tbody>
                  <tr v-for="row in reportRows(syncResult.report)" :key="row.key">
                    <td>{{ row.label }}</td><td class="mono">{{ row.added }}</td><td class="mono">{{ row.updated }}</td><td class="mono">{{ row.keptLocal }}</td><td class="mono">{{ row.unchanged }}</td>
                  </tr>
                </tbody>
              </table>
              <div v-for="row in reportRows(syncResult.report).filter(r => r.conflicts && r.conflicts.length)" :key="'c-' + row.key" class="sync-conflicts">
                <span class="hint">{{ row.label }}冲突（保留本地）：</span>{{ row.conflicts.join('、') }}
              </div>
              <div class="hint">恢复前本地数据已备份到：<code>{{ syncResult.backupDir }}</code></div>
              <div v-for="(w, i) in (syncResult.warnings || [])" :key="'w-' + i" class="sync-warning">⚠ {{ w }}</div>
            </template>
            <template v-else>
              <div class="sync-result-title">✕ 操作失败</div>
              <div class="sync-err-msg">{{ syncResult.message }}</div>
            </template>
          </div>
        </div>
      </template>

      <template v-else>
        <div class="set-card">
          <h4>Windows 桌面版（exe）</h4>
          <div class="set-desc">应用将打包为可直接运行的 Windows exe：内置 JRE 17 与前端页面，双击启动后由内嵌 Spring Boot 提供本地服务并打开应用窗口，不要求用户预装 Java。</div>
          <div class="root-callout">
            <div>打包方案：<code>jpackage</code>（JDK 17 自带）+ 内嵌 JRE</div>
            <div>安装版：<code>OpsTool-0.2.0.exe</code>（开始菜单快捷方式 / 可选开机自启）</div>
            <div>绿色版：<code>OpsTool-portable.zip</code>（解压后运行 <code>OpsTool.exe</code>）</div>
            <div>桌面窗口：以默认浏览器打开 <code>127.0.0.1:端口</code>，后续可加 Tauri/WebView2 壳</div>
          </div>
          <div class="set-row"><span class="sk">打包状态</span><span class="sv"><span class="badge badge-amber">待打包</span></span></div>
        </div>
        <div class="set-card">
          <h4>关于</h4>
          <div class="set-row"><span class="sk">OpsTool</span><span class="sv">v0.2.0 · Spring Boot 3 + Vue 3</span></div>
          <div class="set-row"><span class="sk">后端地址</span><span class="sv mono">{{ backendAddr }}</span></div>
          <div class="set-row"><span class="sk">数据位置</span><span class="sv mono" :title="dataDir">{{ dataDir || '应用安装目录/data' }}</span></div>
        </div>
      </template>
    </div>
  </div>
</template>
