<script setup>
import { computed, ref, watch } from 'vue'
import { store } from '../store.js'
import DevTools from '../components/DevTools.vue'
import NotesPanel from '../components/NotesPanel.vue'
import PanelResizer from '../components/PanelResizer.vue'
import { usePanelWidth } from '../resize.js'

const toolsW = usePanelWidth('tools-side', 212, 160, 420)
// In 云笔记 mode the toolbox sidebar collapses to a slim icon rail so the editor gets more room
const railOpen = ref(false)
const railMode = computed(() => store.toolCat === 'notes' && !railOpen.value)
watch(() => store.toolCat, (k) => {
  if (k === 'notes') railOpen.value = false
})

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

const PLANNED = {
  convert: [
    { name: '时间戳 ↔ 日期', level: 'easy', desc: 'Unix 秒 / 毫秒与本地时间互转' },
    { name: 'Base64 编解码', level: 'easy', desc: '文本 Base64 编码与解码' },
    { name: 'URL 编解码', level: 'easy', desc: 'encodeURIComponent 与解码' },
    { name: '进制转换', level: 'easy', desc: '二 / 八 / 十 / 十六进制互转' },
    { name: 'JSON ↔ YAML', level: 'easy', desc: '配置文件格式互转' },
    { name: '命名风格转换', level: 'easy', desc: 'camelCase / snake_case / kebab-case' }
  ],
  encrypt: [
    { name: 'Hash 计算', level: 'easy', desc: 'MD5 / SHA-1 / SHA-256 / SHA-512' },
    { name: 'AES 加解密', level: 'easy', desc: 'AES-GCM / CBC 文本加解密' },
    { name: 'JWT 解析', level: 'easy', desc: '解析 Header / Payload 并检查过期时间' },
    { name: '随机密码 / 密钥', level: 'easy', desc: '可配置长度与字符集' },
    { name: 'RSA 密钥对生成', level: 'easy', desc: '生成公私钥并支持导出' }
  ],
  web: [
    { name: 'HTTP 状态码查询', level: 'easy', desc: '常用状态码含义与使用场景' },
    { name: 'URL 解析', level: 'easy', desc: '拆分协议、主机、路径与查询参数' },
    { name: 'User-Agent 解析', level: 'easy', desc: '浏览器 / 系统 / 设备识别' },
    { name: 'MIME 类型查询', level: 'easy', desc: '按扩展名查询 Content-Type' },
    { name: 'Cookie 格式化', level: 'easy', desc: 'Cookie 字符串与 JSON 互转' }
  ],
  office: [
    { name: '字数统计', level: 'easy', desc: '字符、词数、行数统计' },
    { name: '待办 / 便签', level: 'easy', desc: '本地保存的轻量待办' },
    { name: '番茄钟', level: 'easy', desc: '专注计时与提醒' },
    { name: '计算器', level: 'easy', desc: '表达式计算与科学函数' }
  ]
}

const CATS = [
  { key: 'dev', label: '开发', icon: '⌨' },
  { key: 'convert', label: '转换器', icon: '⇄' },
  { key: 'encrypt', label: '加密', icon: '🔐' },
  { key: 'web', label: 'Web', icon: '🌐' },
  { key: 'office', label: '日常办公', icon: '📋' }
]

const currentTool = computed(() => DEV_TOOLS.find((t) => t.key === store.toolKey) || DEV_TOOLS[0])
const catLabel = computed(() => (CATS.find((c) => c.key === store.toolCat) || {}).label || '')

function setCat(k) {
  store.toolCat = k
}
function openTool(k) {
  store.toolCat = 'dev'
  store.toolKey = k
}
function levelMeta(l) {
  if (l === 'easy') return ['可直接实现', 'badge-emerald']
  if (l === 'backend') return ['需后端 / 配置', 'badge-amber']
  return ['较重', 'badge-red']
}
</script>

<template>
  <div class="page active">
    <div class="split" :class="{ 'notes-tool': store.toolCat === 'notes' }">
      <aside class="list-panel tools-side" :class="{ 'tools-rail-mode': railMode }" :style="{ width: (railMode ? 58 : toolsW) + 'px' }">
        <div v-if="railMode" class="tools-rail">
          <button class="rail-btn rail-toggle" title="展开工具箱" @click="railOpen = true">☰</button>
          <button class="rail-btn" :class="{ active: store.toolCat === 'notes' }" title="云笔记" @click="setCat('notes')">📝</button>
          <button v-for="c in CATS" :key="c.key" class="rail-btn" :class="{ active: store.toolCat === c.key }" :title="c.label" @click="setCat(c.key)">{{ c.icon }}</button>
        </div>
        <template v-else>
        <div class="lp-head">
          <div class="lp-title">工具箱</div>
          <button v-if="store.toolCat === 'notes'" class="btn btn-ghost btn-sm icon-only" title="收起工具箱为图标栏，给笔记腾出更多空间" @click="railOpen = false">«</button>
        </div>
        <div class="lp-scroll tools-tree">
          <div class="tool-cat-block">
            <button class="tool-cat" :class="{ active: store.toolCat === 'notes' }" @click="setCat('notes')">
              <span class="cat-caret"></span><span class="tool-cat-ico">📝</span><span class="tool-cat-name">云笔记</span>
            </button>
          </div>
          <div class="tool-sep"></div>
          <div v-for="c in CATS" :key="c.key" class="tool-cat-block">
            <button class="tool-cat" :class="{ active: store.toolCat === c.key }" @click="setCat(c.key)">
              <span class="cat-caret">{{ c.key === 'dev' ? (store.toolCat === 'dev' ? '▾' : '▸') : '' }}</span>
              <span class="tool-cat-ico">{{ c.icon }}</span>
              <span class="tool-cat-name">{{ c.label }}</span>
            </button>
            <div v-if="c.key === 'dev' && store.toolCat === 'dev'" class="tool-cat-list">
              <button v-for="t in DEV_TOOLS" :key="t.key" class="tool-item" :class="{ active: store.toolKey === t.key }" @click="openTool(t.key)">
                <span class="tool-ico">{{ t.icon }}</span><span class="tool-item-name">{{ t.name }}</span>
              </button>
            </div>
          </div>
        </div>
        <div class="lp-foot">离线工具在前端本地运行 · 系统 / 网络类由后端提供</div>
        </template>
      </aside>
      <PanelResizer v-if="!railMode" v-model="toolsW" :min="160" :max="420" :default-width="212" />

      <NotesPanel v-if="store.toolCat === 'notes'" />

      <section v-else class="main-panel tool-main">
        <template v-if="store.toolCat === 'dev'">
          <div class="tool-head">
            <div class="tool-ic">{{ currentTool.icon }}</div>
            <div><h2>{{ currentTool.name }}</h2><p>{{ currentTool.desc }}</p></div>
          </div>
          <div class="tool-body">
            <DevTools :tool="currentTool.key" />
          </div>
        </template>
        <template v-else>
          <div class="tool-head">
            <div class="tool-ic">{{ (CATS.find((c) => c.key === store.toolCat) || {}).icon }}</div>
            <div><h2>{{ catLabel }} <span class="badge badge-gray">规划中</span></h2><p>以下工具可按优先级逐步加入工具箱</p></div>
          </div>
          <div class="tool-body">
            <div class="planned-list">
              <div v-for="p in (PLANNED[store.toolCat] || [])" :key="p.name" class="planned-row">
                <div class="planned-main">
                  <div class="planned-name">{{ p.name }}</div>
                  <div class="planned-desc">{{ p.desc }}</div>
                </div>
                <span class="badge" :class="levelMeta(p.level)[1]">{{ levelMeta(p.level)[0] }}</span>
              </div>
            </div>
          </div>
        </template>
      </section>
    </div>
  </div>
</template>
