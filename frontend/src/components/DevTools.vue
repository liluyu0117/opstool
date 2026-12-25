<script setup>
import { ref, reactive, computed, watch, onBeforeUnmount } from 'vue'
import { api } from '../api.js'
import { toast, copyText, fmtSize, fmtTime, askConfirm } from '../ui.js'
import JsonTree from './JsonTree.vue'

const props = defineProps({ tool: { type: String, default: 'json' } })

function escHtml(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]))
}

/* ============ JSON ============ */
const jsonSample = '{"name":"OpsTool","version":"0.2.0","features":["mysql","redis","ssh","sftp","notes"],"enabled":true,"config":{"timeout":30,"retries":2}}'
const jsonIn = ref(jsonSample)
const jsonOut = ref('')
const jsonMsg = ref('')
const jsonErr = ref(false)
const jsonParsed = ref(null)
const treeSignal = ref({ v: 0, open: true })
function treeExpandAll(open) {
  treeSignal.value = { v: treeSignal.value.v + 1, open }
}

function jsonRun(mode = 'format') {
  try {
    let val = JSON.parse(jsonIn.value)
    if (mode === 'unescape') {
      if (typeof val === 'string') {
        val = JSON.parse(val)
        jsonIn.value = JSON.stringify(val, null, 2)
      } else {
        throw new Error('当前内容不是被转义的 JSON 字符串')
      }
    }
    let text
    if (mode === 'minify') text = JSON.stringify(val)
    else if (mode === 'escape') text = JSON.stringify(JSON.stringify(val))
    else if (mode === 'stats') {
      const count = (v) => (typeof v === 'object' && v !== null) ? Object.values(v).reduce((a, b) => a + count(b), 0) + 1 : 1
      text = '校验通过 ✓\n\n节点数量: ' + count(val) + '\n顶层类型: ' + (Array.isArray(val) ? 'Array' : typeof val) + '\n序列化长度: ' + JSON.stringify(val).length + ' 字符'
    } else text = JSON.stringify(val, null, 2)
    jsonOut.value = text
    jsonErr.value = false
    jsonParsed.value = val !== null && typeof val === 'object' && mode !== 'escape' && mode !== 'stats' ? val : null
    jsonMsg.value = mode === 'escape' || mode === 'stats' ? '' : '校验通过 · ' + text.length + ' 字符'
  } catch (e) {
    jsonOut.value = '解析失败：' + e.message
    jsonErr.value = true
    jsonParsed.value = null
    jsonMsg.value = ''
  }
}
jsonRun('format')

/* ============ Git / 正则备忘录 ============ */
const GIT_NOTES = [
  { group: '基础操作', items: [
    ['git init', '初始化本地仓库'], ['git clone <url>', '克隆远程仓库'], ['git status', '查看工作区与暂存区状态'],
    ['git add .', '暂存所有改动'], ['git commit -m "msg"', '提交并填写说明'], ['git log --oneline --graph --decorate', '图形化查看提交历史']
  ] },
  { group: '分支与合并', items: [
    ['git switch -c feat/login', '创建并切换到新分支'], ['git switch main', '切换分支'], ['git branch -a', '查看所有分支（含远程）'],
    ['git merge feat/login', '把分支合并到当前分支'], ['git rebase main', '将当前分支变基到 main'], ['git branch -d feat/login', '删除已合并的分支']
  ] },
  { group: '撤销与回退', items: [
    ['git restore <file>', '撤销工作区中该文件的修改'], ['git restore --staged <file>', '取消暂存（保留工作区修改）'],
    ['git reset --soft HEAD~1', '撤销最近一次提交，保留改动在暂存区'], ['git revert <commit>', '生成一次反向提交，安全撤销历史提交'],
    ['git stash', '临时储藏当前改动'], ['git stash pop', '恢复最近一次储藏的改动']
  ] },
  { group: '远程同步', items: [
    ['git remote -v', '查看远程仓库地址'], ['git fetch origin', '拉取远程更新但不合并'], ['git pull --rebase', '以变基方式拉取并合并'],
    ['git push -u origin feat/login', '推送分支并建立跟踪关系'], ['git push --force-with-lease', '更安全地强制推送']
  ] }
]
const REGEX_NOTES = [
  { group: '元字符', items: [
    ['.', '任意单个字符（默认不含换行）'], ['^ / $', '行首 / 行尾（多行模式下为每行）'], ['\\d / \\D', '数字 / 非数字'],
    ['\\w / \\W', '字母数字下划线 / 非单词字符'], ['\\s / \\S', '空白字符 / 非空白字符'], ['\\b / \\B', '单词边界 / 非单词边界']
  ] },
  { group: '量词', items: [
    ['*', '0 次或多次'], ['+', '1 次或多次'], ['?', '0 次或 1 次'], ['{n}', '恰好 n 次'],
    ['{n,} / {n,m}', '至少 n 次 / n 到 m 次'], ['*? / +?', '懒惰匹配（尽可能少匹配）']
  ] },
  { group: '字符类', items: [
    ['[abc]', '匹配 a、b 或 c 中的任意一个'], ['[^abc]', '不匹配 a、b、c 中的任意一个'], ['[a-z0-9]', '范围：小写字母或数字'], ['[\\u4e00-\\u9fa5]', '常用中文字符范围']
  ] },
  { group: '分组与引用', items: [
    ['(abc)', '捕获分组，可在结果中取组'], ['(?:abc)', '非捕获分组，仅用于分组'], ['(?<name>abc)', '命名分组'], ['\\1', '反向引用第 1 个捕获分组'], ['a|b', '或：匹配 a 或 b']
  ] },
  { group: '零宽断言', items: [
    ['(?=abc)', '先行断言：后面紧跟 abc'], ['(?!abc)', '负先行：后面不是 abc'], ['(?<=abc)', '后行断言：前面是 abc'], ['(?<!abc)', '负后行：前面不是 abc']
  ] },
  { group: '常用示例', items: [
    ['^[\\w.+-]+@[\\w-]+\\.[\\w.-]+$', '邮箱'], ['^1[3-9]\\d{9}$', '中国大陆手机号'], ['^(\\d{1,3}\\.){3}\\d{1,3}$', 'IPv4 地址'],
    ['^https?://[\\w.-]+(?::\\d+)?(/.*)?$', 'HTTP(S) URL'], ['^\\d{4}-\\d{2}-\\d{2}$', '日期 YYYY-MM-DD']
  ] }
]
const cheatSearch = ref('')
const cheatGroups = computed(() => {
  const groups = props.tool === 'git' ? GIT_NOTES : REGEX_NOTES
  const q = cheatSearch.value.trim().toLowerCase()
  if (!q) return groups
  return groups.map((g) => ({ ...g, items: g.items.filter((it) => (it[0] + ' ' + it[1]).toLowerCase().includes(q)) })).filter((g) => g.items.length)
})
watch(() => props.tool, () => { cheatSearch.value = '' })

/* ============ 正则测试 ============ */
const rePattern = ref('\\b\\w+@\\w+\\.\\w+\\b')
const reFlags = reactive({ g: true, i: false, m: false })
const reText = ref('联系邮箱：alice@example.com、bob@test.org；电话：138-0013-8000；备用邮箱 ops@opstool.dev')
const reResult = computed(() => {
  try {
    const flags = (reFlags.g ? 'g' : '') + (reFlags.i ? 'i' : '') + (reFlags.m ? 'm' : '')
    const re = new RegExp(rePattern.value, flags)
    const all = []
    let m
    if (flags.includes('g')) {
      let guard = 0
      while ((m = re.exec(reText.value)) !== null) {
        all.push({ index: m.index, text: m[0], groups: m.slice(1) })
        if (m[0] === '') re.lastIndex++
        if (++guard > 5000) break
      }
    } else if ((m = re.exec(reText.value)) !== null) {
      all.push({ index: m.index, text: m[0], groups: m.slice(1) })
    }
    let html = ''
    let last = 0
    for (const hit of all) {
      html += escHtml(reText.value.slice(last, hit.index)) + '<mark>' + escHtml(hit.text) + '</mark>'
      last = hit.index + hit.text.length
    }
    html += escHtml(reText.value.slice(last))
    const detail = all.map((h, i) => '#' + (i + 1) + '  [' + h.index + '-' + (h.index + h.text.length) + ']  "' + h.text + '"' +
      (h.groups.length ? '\n    ' + h.groups.map((g, gi) => '组' + (gi + 1) + ': ' + (g === undefined ? '(未参与)' : g)).join('  ') : '')).join('\n')
    return { ok: true, html, detail: detail || '没有匹配到任何内容', msg: '共 ' + all.length + ' 处匹配' }
  } catch (e) {
    return { ok: false, error: '正则语法错误：' + e.message, html: '', detail: '', msg: '' }
  }
})

const reHtml = computed(() => (reResult.value.ok ? reResult.value.html : '<span class="null-cell">' + escHtml(reResult.value.error) + '</span>'))

/* ============ URL 请求计时 ============ */
const utUrl = ref('https://example.com/api/orders?page=1')
const utRes = ref(null)
const utLoading = ref(false)
const utErr = ref('')
const utBars = computed(() => {
  if (!utRes.value) return []
  const parts = [{ name: '等待响应 (TTFB)', ms: utRes.value.waitMs }, { name: '内容下载', ms: utRes.value.downloadMs }]
  const max = Math.max(1, ...parts.map((p) => p.ms))
  return parts.map((p) => ({ ...p, width: Math.max(6, Math.round((p.ms / max) * 100)) }))
})
async function runUrlTiming() {
  utLoading.value = true
  utErr.value = ''
  utRes.value = null
  try {
    utRes.value = await api.post('/api/tools/url-timing', { url: utUrl.value.trim() })
  } catch (e) {
    utErr.value = e.message
  } finally {
    utLoading.value = false
  }
}

/* ============ 文件信息 ============ */
const fiInput = ref(null)
const fiInfo = ref(null)
const fiSha = ref('')
function pickFile() { fiInput.value?.click() }
async function onFileChange(e) {
  const f = e.target.files?.[0]
  e.target.value = ''
  if (!f) return
  fiInfo.value = { name: f.name, size: f.size, type: f.type || '未知', modified: f.lastModified }
  fiSha.value = '计算中…'
  try {
    const buf = await f.arrayBuffer()
    const hash = await crypto.subtle.digest('SHA-256', buf)
    fiSha.value = Array.from(new Uint8Array(hash)).map((b) => b.toString(16).padStart(2, '0')).join('')
  } catch (err) {
    fiSha.value = '无法计算：' + err.message
  }
}

/* ============ 端口查杀 ============ */
const pkPort = ref('8080')
const pkRows = ref([])
const pkLoading = ref(false)
const pkSearched = ref(false)
async function runPortCheck() {
  const p = pkPort.value.trim()
  if (!/^\d{1,5}$/.test(p) || Number(p) < 1 || Number(p) > 65535) {
    toast('请输入 1-65535 的端口号', 'error')
    return
  }
  pkLoading.value = true
  try {
    pkRows.value = await api.get('/api/tools/ports?port=' + p)
    pkSearched.value = true
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    pkLoading.value = false
  }
}
async function killPort(r) {
  if (!(await askConfirm(`确定结束进程 ${r.process} (PID ${r.pid}) 吗？`, '结束进程'))) return
  try {
    const res = await api.post('/api/tools/ports/kill', { pid: r.pid })
    toast(res.message, res.ok ? 'success' : 'error', 5000)
    await runPortCheck()
  } catch (e) {
    toast(e.message, 'error')
  }
}

/* ============ Chmod ============ */
const bits = reactive({ u: { r: true, w: true, x: true }, g: { r: true, w: false, x: true }, o: { r: true, w: false, x: true } })
const special = reactive({ suid: false, sgid: false, sticky: false })
const chmodInput = ref('755')
const chmodMsg = ref('')
const chmodOctal = computed(() => {
  const b = (g) => (bits[g].r ? 4 : 0) + (bits[g].w ? 2 : 0) + (bits[g].x ? 1 : 0)
  const sp = (special.suid ? 4 : 0) + (special.sgid ? 2 : 0) + (special.sticky ? 1 : 0)
  return (sp ? String(sp) : '') + b('u') + b('g') + b('o')
})
const chmodSymbol = computed(() => {
  const sym = (g, mode) => {
    const v = bits[g]
    let x = v.x ? 'x' : '-'
    if (mode === 's') x = v.x ? 's' : 'S'
    if (mode === 't') x = v.x ? 't' : 'T'
    return (v.r ? 'r' : '-') + (v.w ? 'w' : '-') + x
  }
  return '-' + sym('u', special.suid ? 's' : '') + sym('g', special.sgid ? 's' : '') + sym('o', special.sticky ? 't' : '')
})
function onChmodChange() {
  chmodInput.value = chmodOctal.value
  chmodMsg.value = ''
}
function setFromOctal(v) {
  chmodInput.value = v
  if (!/^[0-7]{3,4}$/.test(v)) {
    chmodMsg.value = '请输入 3~4 位八进制数（0-7）'
    return
  }
  chmodMsg.value = ''
  let s = v
  let sp = 0
  if (s.length === 4) { sp = Number(s[0]); s = s.slice(1) }
  special.suid = !!(sp & 4)
  special.sgid = !!(sp & 2)
  special.sticky = !!(sp & 1)
  ;['u', 'g', 'o'].forEach((g, i) => {
    const n = Number(s[i])
    bits[g].r = !!(n & 4)
    bits[g].w = !!(n & 2)
    bits[g].x = !!(n & 1)
  })
}

/* ============ Cron ============ */
const cronExpr = ref('0 2 * * *')
const cronError = ref('')
const cronFields = ref([])
const cronNext = ref([])
function cronFieldMatch(expr, value, min, max) {
  for (const part of expr.split(',')) {
    let step = 1
    let range = part
    if (part.includes('/')) {
      const seg = part.split('/')
      range = seg[0]
      step = Number(seg[1])
      if (!step || step <= 0) return false
    }
    let lo, hi
    if (range === '*') { lo = min; hi = max }
    else if (range.includes('-')) { const ab = range.split('-').map(Number); lo = ab[0]; hi = ab[1] }
    else { lo = Number(range); hi = part.includes('/') ? max : lo }
    if (Number.isNaN(lo) || Number.isNaN(hi) || lo < min || hi > max || lo > hi) return false
    for (let v = lo; v <= hi; v += step) { if (v === value) return true }
  }
  return false
}
function cronParse(expr) {
  const f = expr.trim().split(/\s+/)
  if (f.length !== 5) return { error: '需要 5 个字段（分 时 日 月 周），当前 ' + f.length + ' 个' }
  const ranges = [[0, 59], [0, 23], [1, 31], [1, 12], [0, 7]]
  for (let i = 0; i < 5; i++) {
    if (!/^(\*|\d+(-\d+)?)(\/\d+)?(,(\*|\d+(-\d+)?)(\/\d+)?)*$/.test(f[i])) return { error: '第 ' + (i + 1) + ' 个字段格式不正确：' + f[i] }
    for (const part of f[i].split(',')) {
      const r = part.split('/')[0]
      const nums = r === '*' ? [] : r.split('-').map(Number)
      for (const n of nums) {
        if (n < ranges[i][0] || n > ranges[i][1]) return { error: '第 ' + (i + 1) + ' 个字段超出范围（' + ranges[i][0] + '-' + ranges[i][1] + '）：' + n }
      }
    }
  }
  return { fields: f }
}
function runCron() {
  const parsed = cronParse(cronExpr.value)
  if (parsed.error) {
    cronError.value = parsed.error
    cronFields.value = []
    cronNext.value = []
    return
  }
  cronError.value = ''
  const f = parsed.fields
  cronFields.value = f
  const nexts = []
  const d = new Date()
  d.setSeconds(0, 0)
  d.setMinutes(d.getMinutes() + 1)
  for (let i = 0; i < 366 * 24 * 60 && nexts.length < 5; i++) {
    const dow = d.getDay()
    const dowOk = cronFieldMatch(f[4], dow, 0, 7) || (dow === 0 && cronFieldMatch(f[4], 7, 0, 7))
    if (cronFieldMatch(f[0], d.getMinutes(), 0, 59) && cronFieldMatch(f[1], d.getHours(), 0, 23) && cronFieldMatch(f[2], d.getDate(), 1, 31) && cronFieldMatch(f[3], d.getMonth() + 1, 1, 12) && dowOk) {
      nexts.push(new Date(d))
    }
    d.setMinutes(d.getMinutes() + 1)
  }
  const days = ['日', '一', '二', '三', '四', '五', '六']
  const fmt = (x) => {
    const p = (n) => String(n).padStart(2, '0')
    return x.getFullYear() + '-' + p(x.getMonth() + 1) + '-' + p(x.getDate()) + ' ' + p(x.getHours()) + ':' + p(x.getMinutes()) + '  周' + days[x.getDay()]
  }
  cronNext.value = nexts.map(fmt)
}
runCron()
const CRON_NAMES = ['分钟', '小时', '日', '月', '周']

/* ============ 差异对比 ============ */
const diffA = ref('server {\n  listen 80;\n  server_name old.example.com;\n  root /var/www/old;\n}')
const diffB = ref('server {\n  listen 80;\n  listen 443 ssl;\n  server_name new.example.com;\n  root /var/www/new;\n  gzip on;\n}')
const diffRows = ref([])
const diffMsg = ref('')
function runDiff() {
  const a = diffA.value.split('\n')
  const b = diffB.value.split('\n')
  if (a.length * b.length > 4000000) {
    diffMsg.value = '文本过长，请控制在 1000 行以内'
    return
  }
  const n = a.length
  const m = b.length
  const dp = Array.from({ length: n + 1 }, () => new Uint16Array(m + 1))
  for (let i = n - 1; i >= 0; i--) {
    for (let j = m - 1; j >= 0; j--) {
      dp[i][j] = a[i] === b[j] ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1])
    }
  }
  let i = 0
  let j = 0
  let add = 0
  let del = 0
  const rows = []
  while (i < n && j < m) {
    if (a[i] === b[j]) { rows.push(['=', a[i]]); i++; j++ }
    else if (dp[i + 1][j] >= dp[i][j + 1]) { rows.push(['-', a[i]]); i++; del++ }
    else { rows.push(['+', b[j]]); j++; add++ }
  }
  while (i < n) { rows.push(['-', a[i++]]); del++ }
  while (j < m) { rows.push(['+', b[j++]]); add++ }
  diffRows.value = rows
  diffMsg.value = '新增 ' + add + ' 行 · 删除 ' + del + ' 行 · 未变化 ' + (rows.length - add - del) + ' 行'
}
runDiff()

/* ============ WebSocket / SSE（演示） ============ */
const wsUrl = ref('wss://echo.websocket.org')
const wsMsg = ref('{"type":"ping"}')
const wsLogs = ref([])
const wsConnected = ref(false)
let wsTimer = null
let wsTimer2 = null
function pushLog(line, cls) {
  wsLogs.value.push({ time: new Date().toLocaleTimeString('zh-CN', { hour12: false }), line, cls: cls || '' })
  if (wsLogs.value.length > 200) wsLogs.value.shift()
}
function wsToggle() {
  if (wsConnected.value) {
    wsConnected.value = false
    clearTimeout(wsTimer)
    clearTimeout(wsTimer2)
    pushLog('连接已关闭', 'wl-dim')
    return
  }
  const url = wsUrl.value.trim()
  if (!/^(wss?|https?):\/\//.test(url)) {
    pushLog('地址格式不正确，应以 ws://、wss://、http:// 或 https:// 开头', 'wl-err')
    return
  }
  wsConnected.value = true
  pushLog('正在连接 ' + url + ' …', 'wl-dim')
  wsTimer = setTimeout(() => {
    if (!wsConnected.value) return
    pushLog('已连接 (101 Switching Protocols) · 握手耗时 42 ms', 'wl-ok')
    wsTimer2 = setTimeout(() => { if (wsConnected.value) pushLog('← 收到: pong (12 B)', 'wl-in') }, 500)
  }, 350)
}
function wsSend() {
  if (!wsConnected.value) {
    pushLog('未连接，请先点击「连接」', 'wl-err')
    return
  }
  const m = wsMsg.value || ''
  pushLog('→ 发送: ' + m, 'wl-out')
  wsTimer2 = setTimeout(() => { if (wsConnected.value) pushLog('← 收到: ' + m + ' (回显 · ' + m.length + ' B)', 'wl-in') }, 280)
}
function wsClear() { wsLogs.value = [] }
watch(() => props.tool, (t) => {
  if (t !== 'ws') {
    wsConnected.value = false
    clearTimeout(wsTimer)
    clearTimeout(wsTimer2)
  }
})
onBeforeUnmount(() => { clearTimeout(wsTimer); clearTimeout(wsTimer2) })

const portKnown = null
</script>

<template>
  <!-- JSON -->
  <template v-if="tool === 'json'">
    <div class="tool-grid-2 json-grid">
      <div class="tool-pane">
        <div class="pane-head">输入 JSON</div>
        <textarea v-model="jsonIn" class="tool-textarea mono" spellcheck="false"></textarea>
      </div>
      <div class="tool-pane">
        <div class="pane-head">解析结果
          <span class="flex1"></span>
          <template v-if="!jsonErr && jsonParsed !== null">
            <button class="btn btn-ghost btn-sm" title="展开全部节点" @click="treeExpandAll(true)">展开全部</button>
            <button class="btn btn-ghost btn-sm" title="折叠全部节点" @click="treeExpandAll(false)">折叠全部</button>
          </template>
          <button class="btn btn-ghost btn-sm" @click="copyText(jsonOut, '结果')">复制结果</button>
        </div>
        <pre v-if="jsonErr || jsonParsed === null" class="tool-pre mono" :class="{ err: jsonErr }">{{ jsonOut }}</pre>
        <div v-else class="tool-pre json-tree-wrap"><JsonTree :value="jsonParsed" :signal="treeSignal" /></div>
      </div>
    </div>
    <div class="tool-actions">
      <button class="btn btn-primary btn-sm" @click="jsonRun('format')">格式化</button>
      <button class="btn btn-sm" @click="jsonRun('minify')">压缩</button>
      <button class="btn btn-sm" @click="jsonRun('escape')">转义</button>
      <button class="btn btn-sm" @click="jsonRun('unescape')">去转义</button>
      <button class="btn btn-sm" @click="jsonRun('stats')">统计</button>
      <span class="hint">{{ jsonMsg }}</span>
    </div>
  </template>

  <!-- Git / 正则 备忘录 -->
  <template v-else-if="tool === 'git' || tool === 'regex-note'">
    <div class="cheat-toolbar">
      <input v-model="cheatSearch" class="input" :placeholder="tool === 'git' ? '搜索 Git 命令或说明' : '搜索正则语法或示例'" />
      <span class="hint">点击右侧按钮复制</span>
    </div>
    <div class="cheat-scroll">
      <div v-for="g in cheatGroups" :key="g.group" class="cheat-group">
        <div class="cheat-title">{{ g.group }}</div>
        <div v-for="it in g.items" :key="it[0]" class="cheat-row">
          <code>{{ it[0] }}</code>
          <span class="cheat-desc">{{ it[1] }}</span>
          <button class="btn btn-ghost btn-sm" @click="copyText(it[0], '内容')">复制</button>
        </div>
      </div>
      <div v-if="!cheatGroups.length" class="result-empty">没有匹配的内容</div>
    </div>
  </template>

  <!-- 正则测试 -->
  <template v-else-if="tool === 'regex-test'">
    <div class="form-row">
      <span class="form-label">表达式</span>
      <input v-model="rePattern" class="input mono" style="flex: 1; min-width: 220px" spellcheck="false" />
      <label class="chk"><input v-model="reFlags.g" type="checkbox" /> g</label>
      <label class="chk"><input v-model="reFlags.i" type="checkbox" /> i</label>
      <label class="chk"><input v-model="reFlags.m" type="checkbox" /> m</label>
    </div>
    <div class="tool-pane">
      <div class="pane-head">测试文本</div>
      <textarea v-model="reText" class="tool-textarea" style="height: 88px"></textarea>
    </div>
    <div class="tool-pane">
      <div class="pane-head">匹配高亮 <span class="flex1"></span><span class="hint">{{ reResult.msg }}</span></div>
      <div class="tool-pre re-preview" v-html="reHtml"></div>
    </div>
    <div class="tool-pane">
      <div class="pane-head">匹配结果</div>
      <pre class="tool-pre mono">{{ reResult.ok ? reResult.detail : reResult.error }}</pre>
    </div>
  </template>

  <!-- URL 计时 -->
  <template v-else-if="tool === 'url-timing'">
    <div class="form-row">
      <span class="form-label">URL</span>
      <input v-model="utUrl" class="input mono" style="flex: 1; min-width: 260px" spellcheck="false" />
      <button class="btn btn-primary btn-sm" :disabled="utLoading" @click="runUrlTiming">{{ utLoading ? '请求中…' : '开始分析' }}</button>
    </div>
    <div class="ut-result">
      <div v-if="utErr" class="err-box">{{ utErr }}</div>
      <template v-else-if="utRes">
        <div class="ut-summary">
          <span class="badge" :class="utRes.status < 400 ? 'badge-emerald' : 'badge-red'">{{ utRes.status }}</span>
          <span class="mono">{{ utRes.finalUrl }}</span>
          <span class="flex1"></span>
          <span class="mono">总计 {{ utRes.totalMs }} ms</span>
          <span class="hint">{{ fmtSize(utRes.size) }} · {{ utRes.contentType }}</span>
        </div>
        <div class="ut-bars">
          <div v-for="(b, i) in utBars" :key="b.name" class="ut-row">
            <span class="ut-name">{{ b.name }}</span>
            <div class="ut-track"><div class="ut-bar" :class="'ut-c' + (i + 1)" :style="{ width: b.width + '%' }"></div></div>
            <span class="ut-ms mono">{{ b.ms }} ms</span>
          </div>
        </div>
      </template>
      <div v-else class="result-empty" style="flex: none">输入 URL 并点击「开始分析」，由后端发起请求并测量真实耗时</div>
    </div>
    <div class="hint">后端测量：等待响应（DNS + 连接 + TLS + TTFB）与内容下载两个阶段。</div>
  </template>

  <!-- 文件信息 -->
  <template v-else-if="tool === 'file-info'">
    <div class="file-drop" @click="pickFile">
      <div class="fd-ico">📁</div>
      <div>点击选择文件</div>
      <div class="hint">在浏览器本地读取并计算，不会上传到服务器</div>
      <input ref="fiInput" type="file" style="display: none" @change="onFileChange" />
    </div>
    <div v-if="fiInfo" class="info-grid" style="margin-top: 12px">
      <div class="info-item"><label>文件名</label><div class="val" :title="fiInfo.name">{{ fiInfo.name }}</div></div>
      <div class="info-item"><label>大小</label><div class="val mono">{{ fmtSize(fiInfo.size) }} ({{ fiInfo.size }} B)</div></div>
      <div class="info-item"><label>类型</label><div class="val">{{ fiInfo.type }}</div></div>
      <div class="info-item"><label>最后修改</label><div class="val mono">{{ fmtTime(fiInfo.modified) }}</div></div>
      <div class="info-item" style="grid-column: span 2"><label>SHA-256</label><div class="val mono" style="font-size: 11px">{{ fiSha }}</div></div>
    </div>
  </template>

  <!-- 端口查杀 -->
  <template v-else-if="tool === 'port-kill'">
    <div class="form-row">
      <span class="form-label">端口</span>
      <input v-model="pkPort" class="input mono" style="width: 140px" placeholder="如 8080" @keyup.enter="runPortCheck" />
      <button class="btn btn-primary btn-sm" :disabled="pkLoading" @click="runPortCheck">{{ pkLoading ? '查询中…' : '查询占用' }}</button>
      <span class="hint">由本机 netstat / lsof 查询，结束进程前会二次确认</span>
    </div>
    <div>
      <div v-if="pkSearched && !pkRows.length" class="result-empty" style="flex: none">端口 {{ pkPort }} 当前没有被占用</div>
      <table v-else-if="pkRows.length" class="data-table">
        <thead><tr><th>端口</th><th>进程</th><th>PID</th><th>监听地址</th><th>状态</th><th style="text-align: right">操作</th></tr></thead>
        <tbody>
          <tr v-for="r in pkRows" :key="r.address + r.pid">
            <td>{{ r.port }}</td><td>{{ r.process }}</td><td>{{ r.pid }}</td><td>{{ r.address }}</td>
            <td><span class="badge badge-emerald">{{ r.state }}</span></td>
            <td><div class="row-actions">
              <button class="btn btn-ghost btn-sm" @click="copyText(String(r.pid), 'PID')">复制 PID</button>
              <button class="btn btn-ghost btn-sm danger" @click="killPort(r)">结束进程</button>
            </div></td>
          </tr>
        </tbody>
      </table>
    </div>
  </template>

  <!-- Chmod -->
  <template v-else-if="tool === 'chmod'">
    <div class="chmod-grid">
      <div class="chmod-head"></div><div class="chmod-head">r 读</div><div class="chmod-head">w 写</div><div class="chmod-head">x 执行</div>
      <template v-for="r in [['u', '所有者'], ['g', '用户组'], ['o', '其他']]" :key="r[0]">
        <div class="chmod-row-label">{{ r[1] }} ({{ r[0] }})</div>
        <label v-for="p in ['r', 'w', 'x']" :key="p" class="chk chk-center">
          <input v-model="bits[r[0]][p]" type="checkbox" @change="onChmodChange" />
        </label>
      </template>
    </div>
    <div class="chmod-special">
      <label class="chk"><input v-model="special.suid" type="checkbox" @change="onChmodChange" /> setuid (4)</label>
      <label class="chk"><input v-model="special.sgid" type="checkbox" @change="onChmodChange" /> setgid (2)</label>
      <label class="chk"><input v-model="special.sticky" type="checkbox" @change="onChmodChange" /> sticky (1)</label>
    </div>
    <div class="chmod-out">
      <div class="info-item"><label>数字权限</label><div class="val mono" style="font-size: 20px">{{ chmodOctal }}</div></div>
      <div class="info-item"><label>符号权限</label><div class="val mono" style="font-size: 20px">{{ chmodSymbol }}</div></div>
    </div>
    <div class="form-row">
      <span class="form-label">八进制</span>
      <input class="input mono" style="width: 110px" :value="chmodInput" @input="setFromOctal($event.target.value)" />
      <span class="hint">输入 3~4 位八进制自动勾选，如 755 / 644 / 4755</span>
      <span class="hint" style="color: var(--danger)">{{ chmodMsg }}</span>
    </div>
  </template>

  <!-- Cron -->
  <template v-else-if="tool === 'cron'">
    <div class="form-row">
      <span class="form-label">表达式</span>
      <input v-model="cronExpr" class="input mono" style="flex: 1; min-width: 240px" placeholder="分 时 日 月 周，例如 */5 * * * *" @keyup.enter="runCron" />
      <button class="btn btn-primary btn-sm" @click="runCron">解析</button>
    </div>
    <div class="hint">5 位标准格式：分钟 (0-59) 小时 (0-23) 日 (1-31) 月 (1-12) 周 (0-7，0 和 7 都表示周日) · 支持 * 、 */n 、a-b 、a,b</div>
    <div v-if="cronError" class="err-box">{{ cronError }}</div>
    <template v-else>
      <div class="cron-fields">
        <div v-for="(f, i) in cronFields" :key="i" class="cron-field"><label>{{ CRON_NAMES[i] }}</label><span class="mono">{{ f }}</span></div>
      </div>
      <div class="tool-pane" style="margin-top: 10px">
        <div class="pane-head">接下来 5 次执行时间</div>
        <pre class="tool-pre mono" style="min-height: 40px">{{ cronNext.length ? cronNext.join('\n') : '未来一年内没有匹配的执行时间' }}</pre>
      </div>
    </template>
  </template>

  <!-- 差异对比 -->
  <template v-else-if="tool === 'diff'">
    <div class="tool-grid-2">
      <div class="tool-pane"><div class="pane-head">原始文本</div><textarea v-model="diffA" class="tool-textarea mono" spellcheck="false"></textarea></div>
      <div class="tool-pane"><div class="pane-head">修改后文本</div><textarea v-model="diffB" class="tool-textarea mono" spellcheck="false"></textarea></div>
    </div>
    <div class="tool-actions">
      <button class="btn btn-primary btn-sm" @click="runDiff">对比</button>
      <span class="hint">{{ diffMsg }}</span>
    </div>
    <div class="tool-pane">
      <div class="pane-head">对比结果</div>
      <div class="diff-view mono">
        <div v-for="(r, i) in diffRows" :key="i" class="diff-line" :class="r[0] === '+' ? 'diff-add' : r[0] === '-' ? 'diff-del' : 'diff-same'">
          <span class="dl">{{ r[0] === '=' ? ' ' : r[0] }}</span><span class="dt">{{ r[1] || ' ' }}</span>
        </div>
      </div>
    </div>
  </template>

  <!-- WebSocket / SSE -->
  <template v-else-if="tool === 'ws'">
    <div class="form-row">
      <span class="form-label">地址</span>
      <input v-model="wsUrl" class="input mono" style="flex: 1; min-width: 260px" spellcheck="false" />
      <button class="btn btn-primary btn-sm" @click="wsToggle">{{ wsConnected ? '断开' : '连接' }}</button>
      <button class="btn btn-sm" @click="wsSend">发送</button>
      <button class="btn btn-sm" @click="wsClear">清空日志</button>
    </div>
    <div class="form-row">
      <span class="form-label">消息</span>
      <input v-model="wsMsg" class="input mono" style="flex: 1; min-width: 220px" spellcheck="false" />
      <span class="hint">原型以模拟过程展示连接与回显；正式版可直连真实地址</span>
    </div>
    <div class="tool-pane">
      <div class="pane-head">连接日志</div>
      <div class="tool-pre mono ws-log">
        <div v-if="!wsLogs.length" class="wl-dim">// 点击「连接」开始测试</div>
        <div v-for="(l, i) in wsLogs" :key="i" :class="l.cls">[{{ l.time }}] {{ l.line }}</div>
      </div>
    </div>
  </template>
</template>
