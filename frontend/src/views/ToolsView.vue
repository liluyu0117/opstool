<script setup>
import { computed, ref, onMounted } from 'vue'
import { store } from '../store.js'
import DevTools from '../components/DevTools.vue'
import ConvertTools from '../components/ConvertTools.vue'
import EncryptTools from '../components/EncryptTools.vue'
import WebTools from '../components/WebTools.vue'
import OfficeTools from '../components/OfficeTools.vue'
import NotesPanel from '../components/NotesPanel.vue'
import PanelResizer from '../components/PanelResizer.vue'
import { usePanelWidth } from '../resize.js'

const toolsW = usePanelWidth('tools-side', 212, 160, 420)

// The toolbox sidebar can be folded into a slim icon rail in ANY category (including 云笔记).
// It only collapses when the user clicks «; the choice is remembered across reloads.
const RAIL_KEY = 'ops_tools_rail_collapsed'
const railCollapsed = ref((() => {
  try { return localStorage.getItem(RAIL_KEY) === '1' } catch (e) { return false }
})())
const railMode = computed(() => railCollapsed.value)

function persistRail() {
  try { localStorage.setItem(RAIL_KEY, railCollapsed.value ? '1' : '0') } catch (e) { /* ignore */ }
}
function collapseRail() {
  railCollapsed.value = true
  persistRail()
}
function expandRail() {
  railCollapsed.value = false
  persistRail()
}

const DEV_TOOLS = [
  { key: 'json', icon: '{}', name: 'JSON 解析', desc: '格式化、压缩、转义与校验 JSON' },
  { key: 'git', icon: '⑂', name: 'Git 备忘录', desc: '常用 Git 命令速查，点击即可复制' },
  { key: 'regex-note', icon: '*', name: '正则备忘录', desc: '元字符、量词、断言与常用示例速查' },
  { key: 'regex-test', icon: '⌕', name: '正则测试', desc: '实时匹配、高亮结果并查看分组' },
  { key: 'url-timing', icon: '⇥', name: 'URL 请求计时分析', desc: '测量请求响应与内容下载耗时' },
  { key: 'file-info', icon: '▤', name: '文件信息', desc: '查看文件大小、类型并计算 SHA-256' },
  { key: 'port-kill', icon: '⏻', name: '端口查杀', desc: '查询端口占用进程并按确认结束进程' },
  { key: 'chmod', icon: '⚙', name: 'Chmod 计算器', desc: 'rwx 勾选与数字 / 符号权限实时互转' },
  { key: 'cron', icon: '◷', name: 'Cron 表达式解析器', desc: '解析 5 位 Cron 表达式并推算下次执行时间' },
  { key: 'diff', icon: '±', name: '差异对比', desc: '两段文本逐行对比，高亮新增与删除' },
  { key: 'ws', icon: '⇄', name: 'WebSocket / SSE 连接', desc: '连接地址、收发消息并查看连接日志（演示）' }
]

const CATS = [
  { key: 'dev', label: '开发', icon: '⌨', tools: DEV_TOOLS },
  {
    key: 'convert',
    label: '转换器',
    icon: '⇄',
    tools: [
      { key: 'ts', icon: '◷', name: '时间戳 ↔ 日期', desc: 'Unix 秒 / 毫秒时间戳与本机时间、ISO、UTC 互转' },
      { key: 'base64', icon: 'B64', name: 'Base64 编解码', desc: 'UTF-8 文本 Base64 编码与解码' },
      { key: 'url', icon: '%', name: 'URL 编解码', desc: 'encodeURIComponent / encodeURI 编码与解码' },
      { key: 'radix', icon: '#', name: '进制转换', desc: '二 / 八 / 十 / 十六进制互转，支持大整数' },
      { key: 'json-yaml', icon: '⇄', name: 'JSON ↔ YAML', desc: 'JSON 与 YAML 配置文件互转' },
      { key: 'naming', icon: 'Aa', name: '命名风格转换', desc: 'camelCase / snake_case / kebab-case 等风格互转' }
    ]
  },
  {
    key: 'encrypt',
    label: '加密',
    icon: '🔐',
    tools: [
      { key: 'hash', icon: '#', name: 'Hash 计算', desc: 'MD5 / SHA-1 / SHA-256 / SHA-512 哈希计算' },
      { key: 'aes', icon: '🔒', name: 'AES 加解密', desc: 'AES-GCM / AES-CBC 文本加解密（本地 WebCrypto）' },
      { key: 'jwt', icon: 'JWT', name: 'JWT 解析', desc: '解码 Header / Payload 并检查过期时间' },
      { key: 'password', icon: '🔑', name: '随机密码 / 密钥', desc: '可配置长度与字符集的随机密码生成' },
      { key: 'rsa', icon: 'RSA', name: 'RSA 密钥对生成', desc: '本地生成 RSA 2048 / 4096 公私钥 PEM' }
    ]
  },
  {
    key: 'web',
    label: 'Web',
    icon: '🌐',
    tools: [
      { key: 'http-status', icon: 'HTTP', name: 'HTTP 状态码查询', desc: '常用 HTTP 状态码含义与使用场景' },
      { key: 'url-parse', icon: '⌕', name: 'URL 解析', desc: '拆分协议、主机、路径、查询参数与锚点' },
      { key: 'ua', icon: 'UA', name: 'User-Agent 解析', desc: '识别浏览器、渲染引擎、系统与设备类型' },
      { key: 'mime', icon: 'MIME', name: 'MIME 类型查询', desc: '按扩展名查询 Content-Type' },
      { key: 'cookie', icon: '🍪', name: 'Cookie 格式化', desc: '解析 Cookie 键值、属性并规范化输出' }
    ]
  },
  {
    key: 'office',
    label: '日常办公',
    icon: '📋',
    tools: [
      { key: 'word-count', icon: '123', name: '字数统计', desc: '字符、中英文词数、行数、段落与字节数统计' },
      { key: 'todo', icon: '✓', name: '待办 / 便签', desc: '本地保存的轻量待办清单' },
      { key: 'pomodoro', icon: '🍅', name: '番茄钟', desc: '专注 25 分钟 / 休息 5 分钟倒计时' },
      { key: 'calculator', icon: '±', name: '计算器', desc: '支持括号、幂与常用函数的表达式计算' }
    ]
  }
]

const currentCat = computed(() => CATS.find((c) => c.key === store.toolCat) || CATS[0])
const currentTool = computed(() => {
  if (store.toolCat === 'notes') return { key: 'notes', icon: '📝', name: '云笔记', desc: '' }
  const c = currentCat.value
  return (c.tools || []).find((t) => t.key === store.toolKey) || (c.tools || [])[0] || DEV_TOOLS[0]
})

const collapsedCats = ref([])
function isCatCollapsed(k) {
  return collapsedCats.value.includes(k)
}
function ensureToolForCat(k) {
  const c = CATS.find((x) => x.key === k)
  if (!c || !c.tools) return
  if (!c.tools.some((t) => t.key === store.toolKey)) {
    store.toolKey = c.tools[0].key
  }
}
function toggleCat(k) {
  if (store.toolCat === k) {
    const i = collapsedCats.value.indexOf(k)
    if (i >= 0) collapsedCats.value.splice(i, 1)
    else collapsedCats.value.push(k)
  } else {
    store.toolCat = k
    const i = collapsedCats.value.indexOf(k)
    if (i >= 0) collapsedCats.value.splice(i, 1)
    ensureToolForCat(k)
  }
}
function setCat(k) {
  if (k === 'notes') {
    store.toolCat = 'notes'
    return
  }
  store.toolCat = k
  const i = collapsedCats.value.indexOf(k)
  if (i >= 0) collapsedCats.value.splice(i, 1)
  ensureToolForCat(k)
}
function openTool(k, catKey) {
  store.toolCat = catKey
  store.toolKey = k
}

onMounted(() => {
  if (store.toolCat && store.toolCat !== 'notes') ensureToolForCat(store.toolCat)
})
</script>

<template>
  <div class="page active">
    <div class="split" :class="{ 'notes-tool': store.toolCat === 'notes' }">
      <aside class="list-panel tools-side" :class="{ 'tools-rail-mode': railMode }" :style="{ width: (railMode ? 58 : toolsW) + 'px' }">
        <div v-if="railMode" class="tools-rail">
          <button class="rail-btn rail-toggle" title="展开工具箱" @click="expandRail">☰</button>
          <button class="rail-btn" :class="{ active: store.toolCat === 'notes' }" title="云笔记" @click="setCat('notes')">📝</button>
          <button v-for="c in CATS" :key="c.key" class="rail-btn" :class="{ active: store.toolCat === c.key }" :title="c.label" @click="setCat(c.key)">{{ c.icon }}</button>
        </div>
        <template v-else>
        <div class="lp-head">
          <div class="lp-title">工具箱</div>
          <button class="btn btn-ghost btn-sm icon-only" title="收起工具箱为图标栏，给右侧内容腾出更多空间" @click="collapseRail">«</button>
        </div>
        <div class="lp-scroll tools-tree">
          <div class="tool-cat-block">
            <button class="tool-cat" :class="{ active: store.toolCat === 'notes' }" @click="setCat('notes')">
              <span class="cat-caret"></span><span class="tool-cat-ico">📝</span><span class="tool-cat-name">云笔记</span>
            </button>
          </div>
          <div class="tool-sep"></div>
          <div v-for="c in CATS" :key="c.key" class="tool-cat-block">
            <button
              class="tool-cat"
              :class="{ active: store.toolCat === c.key }"
              :title="store.toolCat === c.key ? (isCatCollapsed(c.key) ? '点击展开 ' + c.label + ' 工具列表' : '点击折叠 ' + c.label + ' 工具列表') : c.label"
              @click="toggleCat(c.key)"
            >
              <span class="cat-caret">{{ store.toolCat === c.key ? (isCatCollapsed(c.key) ? '▸' : '▾') : '▸' }}</span>
              <span class="tool-cat-ico">{{ c.icon }}</span>
              <span class="tool-cat-name">{{ c.label }}</span>
            </button>
            <div v-if="store.toolCat === c.key && !isCatCollapsed(c.key)" class="tool-cat-list">
              <button v-for="t in c.tools" :key="t.key" class="tool-item" :class="{ active: store.toolKey === t.key }" @click="openTool(t.key, c.key)">
                <span class="tool-ico">{{ t.icon }}</span><span class="tool-item-name">{{ t.name }}</span>
              </button>
            </div>
          </div>
        </div>
        <div class="lp-foot">工具全部在本地运行 · 不依赖外部服务</div>
        </template>
      </aside>
      <PanelResizer v-if="!railMode" v-model="toolsW" :min="160" :max="420" :default-width="212" />

      <NotesPanel v-if="store.toolCat === 'notes'" />

      <section v-else class="main-panel tool-main">
        <div class="tool-head">
          <div class="tool-ic">{{ currentTool.icon }}</div>
          <div><h2>{{ currentTool.name }}</h2><p>{{ currentTool.desc }}</p></div>
        </div>
        <div class="tool-body" :class="{ 'tool-body-fill': store.toolCat === 'dev' && currentTool.key === 'json' }">
          <DevTools v-if="store.toolCat === 'dev'" :tool="currentTool.key" />
          <ConvertTools v-else-if="store.toolCat === 'convert'" :tool="currentTool.key" />
          <EncryptTools v-else-if="store.toolCat === 'encrypt'" :tool="currentTool.key" />
          <WebTools v-else-if="store.toolCat === 'web'" :tool="currentTool.key" />
          <OfficeTools v-else-if="store.toolCat === 'office'" :tool="currentTool.key" />
        </div>
      </section>
    </div>
  </div>
</template>
