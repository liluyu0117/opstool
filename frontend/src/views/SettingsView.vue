<script setup>
import { ref, computed } from 'vue'
import { store, openModal } from '../store.js'
import { toast } from '../ui.js'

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
          <div class="set-row"><span class="sk">数据保存位置</span><span class="sv mono">~/.opstool</span></div>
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
          <div class="set-desc">所有连接密码使用 AES-GCM 加密后保存在本机 <code>~/.opstool/connections.json</code>，密钥文件独立存放在 <code>~/.opstool/secret.key</code>；分享给他人时默认不携带密码。</div>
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
          <h4>多端同步（规划）</h4>
          <div class="set-desc">当前为本机模式，数据全部保存在本机。后续版本可配置共享目录 / WebDAV 同步连接与共享记录，不依赖中心服务器。</div>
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
          <div class="set-row"><span class="sk">数据位置</span><span class="sv mono">~/.opstool</span></div>
        </div>
      </template>
    </div>
  </div>
</template>
