<script setup>
import { computed, ref } from 'vue'
import { copyText } from '../ui.js'

const props = defineProps({ tool: { type: String, default: 'http-status' } })
function copyVal(v) {
  copyText(String(v == null ? '' : v), '内容')
}

/* ============ HTTP 状态码查询 ============ */
const HTTP_CODES = [
  { code: 100, name: 'Continue', cls: '1xx', desc: '继续。客户端应继续其请求。' },
  { code: 101, name: 'Switching Protocols', cls: '1xx', desc: '切换协议（如升级到 WebSocket）。' },
  { code: 200, name: 'OK', cls: '2xx', desc: '请求成功，响应中包含请求的资源。' },
  { code: 201, name: 'Created', cls: '2xx', desc: '资源已创建，通常用于 POST / PUT 后返回。' },
  { code: 202, name: 'Accepted', cls: '2xx', desc: '请求已接受但尚未处理完成（异步任务）。' },
  { code: 204, name: 'No Content', cls: '2xx', desc: '请求成功但无响应体，常见于 DELETE / PUT。' },
  { code: 206, name: 'Partial Content', cls: '2xx', desc: '部分内容，用于断点续传 / Range 请求。' },
  { code: 301, name: 'Moved Permanently', cls: '3xx', desc: '永久重定向，后续请求应使用新地址。' },
  { code: 302, name: 'Found', cls: '3xx', desc: '临时重定向，浏览器会请求 Location 中的地址。' },
  { code: 303, name: 'See Other', cls: '3xx', desc: '查看其他地址，常用于 POST 后跳转到 GET 页面。' },
  { code: 304, name: 'Not Modified', cls: '3xx', desc: '资源未修改，可使用本地缓存。' },
  { code: 307, name: 'Temporary Redirect', cls: '3xx', desc: '临时重定向，保持原请求方法不变。' },
  { code: 308, name: 'Permanent Redirect', cls: '3xx', desc: '永久重定向，保持原请求方法不变。' },
  { code: 400, name: 'Bad Request', cls: '4xx', desc: '请求参数错误或格式不合法。' },
  { code: 401, name: 'Unauthorized', cls: '4xx', desc: '未认证，需要登录或提供有效凭据。' },
  { code: 403, name: 'Forbidden', cls: '4xx', desc: '已认证但无权限访问该资源。' },
  { code: 404, name: 'Not Found', cls: '4xx', desc: '请求的资源不存在。' },
  { code: 405, name: 'Method Not Allowed', cls: '4xx', desc: '请求方法不被允许（如对只读接口发 POST）。' },
  { code: 406, name: 'Not Acceptable', cls: '4xx', desc: '无法满足 Accept 头要求的响应格式。' },
  { code: 408, name: 'Request Timeout', cls: '4xx', desc: '请求超时。' },
  { code: 409, name: 'Conflict', cls: '4xx', desc: '请求与当前资源状态冲突（如重复创建）。' },
  { code: 410, name: 'Gone', cls: '4xx', desc: '资源已被永久删除。' },
  { code: 413, name: 'Payload Too Large', cls: '4xx', desc: '请求体过大。' },
  { code: 414, name: 'URI Too Long', cls: '4xx', desc: '请求 URL 过长。' },
  { code: 415, name: 'Unsupported Media Type', cls: '4xx', desc: '不支持的请求体类型（Content-Type）。' },
  { code: 418, name: "I'm a teapot", cls: '4xx', desc: '愚人节彩蛋状态码。' },
  { code: 422, name: 'Unprocessable Entity', cls: '4xx', desc: '请求格式正确但语义校验失败。' },
  { code: 429, name: 'Too Many Requests', cls: '4xx', desc: '请求过于频繁，已被限流。' },
  { code: 500, name: 'Internal Server Error', cls: '5xx', desc: '服务器内部错误。' },
  { code: 501, name: 'Not Implemented', cls: '5xx', desc: '服务器不支持该请求方法或功能。' },
  { code: 502, name: 'Bad Gateway', cls: '5xx', desc: '网关从上游服务器收到无效响应。' },
  { code: 503, name: 'Service Unavailable', cls: '5xx', desc: '服务暂不可用（过载或维护中）。' },
  { code: 504, name: 'Gateway Timeout', cls: '5xx', desc: '网关等待上游服务器响应超时。' },
  { code: 505, name: 'HTTP Version Not Supported', cls: '5xx', desc: '不支持的 HTTP 版本。' }
]
const statusQ = ref('')
const statusFilter = ref('all')
const statusList = computed(() => {
  const q = statusQ.value.trim().toLowerCase()
  return HTTP_CODES.filter((s) => {
    if (statusFilter.value !== 'all' && s.cls !== statusFilter.value) return false
    if (!q) return true
    return String(s.code).includes(q) || s.name.toLowerCase().includes(q) || s.desc.toLowerCase().includes(q)
  })
})

/* ============ URL 解析 ============ */
const urlIn = ref('https://ops:secret@example.com:8443/api/orders?page=1&size=20&keyword=ops%20tool#detail')
const urlParsed = computed(() => {
  const s = String(urlIn.value || '').trim()
  if (!s) return { ok: false, error: '请输入 URL' }
  let u
  try { u = new URL(s) } catch (e) {
    try { u = new URL('http://' + s) } catch (e2) { return { ok: false, error: 'URL 格式不正确：' + (e2.message || e.message) } }
  }
  const params = []
  u.searchParams.forEach((v, k) => params.push({ k, v }))
  const rows = [
    { k: '协议 protocol', v: u.protocol.replace(':', '') },
    { k: '主机名 hostname', v: u.hostname },
    { k: '端口 port', v: u.port || '（默认端口）' },
    { k: '主机 host', v: u.host },
    { k: '来源 origin', v: u.origin },
    { k: '路径 pathname', v: u.pathname },
    { k: '查询 query', v: u.search || '（无）' },
    { k: '锚点 hash', v: u.hash || '（无）' },
    { k: '用户名 username', v: u.username || '（无）' },
    { k: '密码 password', v: u.password ? '******' : '（无）' }
  ]
  return { ok: true, rows, params }
})

/* ============ User-Agent 解析 ============ */
const uaIn = ref('Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36')
const uaParsed = computed(() => {
  const s = String(uaIn.value || '').trim()
  if (!s) return null
  let browser = '未知浏览器'
  let ver = ''
  const rules = [
    [/Edg(?:e|A|iOS)?\/([\d.]+)/, 'Microsoft Edge'],
    [/OPR\/([\d.]+)/, 'Opera'],
    [/MicroMessenger\/([\d.]+)/, '微信内置浏览器'],
    [/QQBrowser\/([\d.]+)/, 'QQ 浏览器'],
    [/Firefox\/([\d.]+)/, 'Firefox'],
    [/Chrome\/([\d.]+)/, 'Chrome'],
    [/Version\/([\d.]+).*Safari/, 'Safari'],
    [/MSIE ([\d.]+)/, 'Internet Explorer'],
    [/Trident\/.*rv:([\d.]+)/, 'Internet Explorer'],
    [/curl\/([\d.]+)/, 'curl'],
    [/PostmanRuntime\/([\d.]+)/, 'Postman'],
    [/python-requests\/([\d.]+)/, 'Python requests']
  ]
  for (const [re, name] of rules) {
    const m = s.match(re)
    if (m) { browser = name; ver = m[1] || ''; break }
  }
  let engine = '未知'
  if (/AppleWebKit/.test(s)) engine = /Chrome|Chromium|Edg|OPR/.test(s) ? 'Blink' : 'WebKit'
  else if (/Gecko\//.test(s) && /Firefox/.test(s)) engine = 'Gecko'
  else if (/Trident/.test(s)) engine = 'Trident'
  let os = '未知系统'
  const win = s.match(/Windows NT ([\d.]+)/)
  if (win) os = { '10.0': 'Windows 10 / 11', '6.3': 'Windows 8.1', '6.2': 'Windows 8', '6.1': 'Windows 7', '6.0': 'Windows Vista', '5.1': 'Windows XP' }[win[1]] || ('Windows NT ' + win[1])
  else if (/Android ([\d.]+)/.test(s)) os = 'Android ' + s.match(/Android ([\d.]+)/)[1]
  else if (/(iPhone|iPad|iPod).*OS ([\d_]+)/.test(s)) os = 'iOS ' + s.match(/OS ([\d_]+)/)[1].replace(/_/g, '.')
  else if (/Mac OS X ([\d_]+)/.test(s)) os = 'macOS ' + s.match(/Mac OS X ([\d_]+)/)[1].replace(/_/g, '.')
  else if (/Windows/.test(s)) os = 'Windows'
  else if (/Linux/.test(s)) os = 'Linux'
  else if (/CrOS/.test(s)) os = 'ChromeOS'
  let device = '桌面设备'
  if (/iPad|Tablet/i.test(s)) device = '平板'
  else if (/Mobi|iPhone|Android.*Mobile/i.test(s)) device = '手机'
  return {
    rows: [
      { k: '浏览器', v: browser + (ver ? ' ' + ver : '') },
      { k: '渲染引擎', v: engine },
      { k: '操作系统', v: os },
      { k: '设备类型', v: device },
      { k: '原始长度', v: s.length + ' 字符' }
    ],
    raw: s
  }
})
function useCurrentUa() {
  uaIn.value = navigator.userAgent || ''
}

/* ============ MIME 类型查询 ============ */
const MIME_LIST = [
  ['json', 'application/json', 'JSON 数据'], ['txt', 'text/plain', '纯文本'], ['html', 'text/html', 'HTML 页面'], ['htm', 'text/html', 'HTML 页面'], ['css', 'text/css', '样式表'],
  ['js', 'application/javascript', 'JavaScript 脚本'], ['mjs', 'application/javascript', 'ES Module'], ['ts', 'text/typescript', 'TypeScript 源码'], ['jsx', 'text/jsx', 'React JSX'], ['vue', 'text/plain', 'Vue 单文件组件'],
  ['xml', 'application/xml', 'XML 文档'], ['csv', 'text/csv', 'CSV 表格'], ['md', 'text/markdown', 'Markdown 文档'], ['yaml', 'text/yaml', 'YAML 配置'], ['yml', 'text/yaml', 'YAML 配置'],
  ['ini', 'text/plain', 'INI 配置'], ['log', 'text/plain', '日志文件'], ['sql', 'application/sql', 'SQL 脚本'], ['sh', 'text/x-shellscript', 'Shell 脚本'], ['bat', 'application/x-msdownload', 'Windows 批处理'],
  ['png', 'image/png', 'PNG 图片'], ['jpg', 'image/jpeg', 'JPEG 图片'], ['jpeg', 'image/jpeg', 'JPEG 图片'], ['gif', 'image/gif', 'GIF 图片'], ['webp', 'image/webp', 'WebP 图片'],
  ['svg', 'image/svg+xml', 'SVG 矢量图'], ['ico', 'image/x-icon', '图标文件'], ['bmp', 'image/bmp', 'Bitmap 图片'], ['tif', 'image/tiff', 'TIFF 图片'], ['avif', 'image/avif', 'AVIF 图片'],
  ['mp3', 'audio/mpeg', 'MP3 音频'], ['wav', 'audio/wav', 'WAV 音频'], ['ogg', 'audio/ogg', 'Ogg 音频'], ['flac', 'audio/flac', 'FLAC 无损音频'], ['aac', 'audio/aac', 'AAC 音频'],
  ['mp4', 'video/mp4', 'MP4 视频'], ['webm', 'video/webm', 'WebM 视频'], ['mov', 'video/quicktime', 'QuickTime 视频'], ['avi', 'video/x-msvideo', 'AVI 视频'], ['mkv', 'video/x-matroska', 'MKV 视频'],
  ['pdf', 'application/pdf', 'PDF 文档'], ['zip', 'application/zip', 'ZIP 压缩包'], ['gz', 'application/gzip', 'Gzip 压缩包'], ['tar', 'application/x-tar', 'Tar 归档'], ['7z', 'application/x-7z-compressed', '7-Zip 压缩包'], ['rar', 'application/vnd.rar', 'RAR 压缩包'],
  ['doc', 'application/msword', 'Word 文档'], ['docx', 'application/vnd.openxmlformats-officedocument.wordprocessingml.document', 'Word 文档'], ['xls', 'application/vnd.ms-excel', 'Excel 表格'], ['xlsx', 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', 'Excel 表格'],
  ['ppt', 'application/vnd.ms-powerpoint', 'PowerPoint 演示'], ['pptx', 'application/vnd.openxmlformats-officedocument.presentationml.presentation', 'PowerPoint 演示'],
  ['woff', 'font/woff', 'WOFF 字体'], ['woff2', 'font/woff2', 'WOFF2 字体'], ['ttf', 'font/ttf', 'TrueType 字体'], ['otf', 'font/otf', 'OpenType 字体'],
  ['wasm', 'application/wasm', 'WebAssembly 模块'], ['jar', 'application/java-archive', 'Java 归档'], ['exe', 'application/vnd.microsoft.portable-executable', 'Windows 可执行文件'], ['apk', 'application/vnd.android.package-archive', 'Android 安装包'], ['iso', 'application/x-iso9660-image', '光盘镜像']
]
const mimeQ = ref('')
const mimeList = computed(() => {
  const q = mimeQ.value.trim().toLowerCase().replace(/^\./, '')
  if (!q) return MIME_LIST
  return MIME_LIST.filter(([ext, mime, desc]) => ext.includes(q) || mime.toLowerCase().includes(q) || desc.toLowerCase().includes(q))
})

/* ============ Cookie 格式化 ============ */
const cookieIn = ref('session_id=abc123; theme=dark; lang=zh-CN; token=eyJhbGciOiJIUzI1NiJ9.payload.sig')
const COOKIE_ATTRS = /^(path|domain|expires|max-age|secure|httponly|samesite|priority|partitioned)$/i
const cookieParsed = computed(() => {
  const parts = String(cookieIn.value || '').split(';').map((s) => s.trim()).filter(Boolean)
  return parts.map((p) => {
    const i = p.indexOf('=')
    if (i < 0) return { k: p, v: '', attr: COOKIE_ATTRS.test(p), raw: p }
    const k = p.slice(0, i).trim()
    const v = p.slice(i + 1).trim()
    return { k, v, attr: COOKIE_ATTRS.test(k), raw: p }
  })
})
const cookieNormalized = computed(() => cookieParsed.value.map((p) => (p.v !== '' ? p.k + '=' + p.v : p.k)).join('; '))
const cookieOnlyPairs = computed(() => cookieParsed.value.filter((p) => !p.attr))
const cookieAttrs = computed(() => cookieParsed.value.filter((p) => p.attr))
function cookieToLines() {
  cookieIn.value = cookieOnlyPairs.value.map((p) => p.k + '=' + p.v).join('\n')
}
</script>

<template>
  <!-- HTTP 状态码查询 -->
  <template v-if="tool === 'http-status'">
    <div class="tool-pane">
      <div class="pane-head">HTTP 状态码查询</div>
      <div class="tool-pane-body">
        <div class="field-row">
          <input v-model="statusQ" class="input" style="flex: 1" placeholder="输入状态码、英文名或中文说明，如 404 / timeout" />
          <div class="seg">
            <button :class="{ on: statusFilter === 'all' }" @click="statusFilter = 'all'">全部</button>
            <button v-for="c in ['1xx', '2xx', '3xx', '4xx', '5xx']" :key="c" :class="{ on: statusFilter === c }" @click="statusFilter = c">{{ c }}</button>
          </div>
        </div>
        <div class="status-list">
          <div v-for="s in statusList" :key="s.code" class="status-row" @click="copyVal(s.code + ' ' + s.name)">
            <span class="status-code" :class="'sc-' + s.cls.slice(0, 1)">{{ s.code }}</span>
            <div class="status-main">
              <div class="status-name">{{ s.name }}</div>
              <div class="status-desc">{{ s.desc }}</div>
            </div>
            <span class="badge badge-gray">{{ s.cls }}</span>
            <button class="btn btn-ghost btn-sm" @click.stop="copyVal(s.code + ' ' + s.name)">复制</button>
          </div>
          <div v-if="!statusList.length" class="lp-empty">没有匹配的状态码</div>
        </div>
      </div>
    </div>
  </template>

  <!-- URL 解析 -->
  <template v-else-if="tool === 'url-parse'">
    <div class="tool-pane">
      <div class="pane-head">URL 解析</div>
      <div class="tool-pane-body">
        <input v-model="urlIn" class="input mono" placeholder="粘贴完整 URL，如 https://example.com/path?a=1#hash" />
        <div v-if="!urlParsed.ok" class="hint" style="color: #b91c1c">{{ urlParsed.error }}</div>
        <template v-else>
          <div class="kv-list">
            <div v-for="r in urlParsed.rows" :key="r.k" class="kv-row">
              <span class="kv-k">{{ r.k }}</span><span class="kv-v">{{ r.v }}</span>
              <button class="btn btn-ghost btn-sm" @click="copyVal(r.v)">复制</button>
            </div>
          </div>
          <h4>查询参数（{{ urlParsed.params.length }}）</h4>
          <div v-if="urlParsed.params.length" class="kv-list">
            <div v-for="(p, i) in urlParsed.params" :key="i" class="kv-row">
              <span class="kv-k" style="color:#1d4ed8">{{ p.k }}</span>
              <span class="kv-v">{{ p.v }}</span>
              <button class="btn btn-ghost btn-sm" @click="copyVal(p.v)">复制值</button>
            </div>
          </div>
          <div v-else class="lp-empty">没有查询参数</div>
        </template>
      </div>
    </div>
  </template>

  <!-- User-Agent 解析 -->
  <template v-else-if="tool === 'ua'">
    <div class="tool-pane">
      <div class="pane-head">User-Agent 解析 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="useCurrentUa">使用当前浏览器 UA</button></div>
      <div class="tool-pane-body">
        <textarea v-model="uaIn" class="tool-textarea mono" style="min-height: 90px" spellcheck="false" placeholder="粘贴 User-Agent 字符串"></textarea>
        <template v-if="uaParsed">
          <div class="stat-grid">
            <div v-for="r in uaParsed.rows.slice(0, 4)" :key="r.k" class="stat-card">
              <div class="sc-k">{{ r.k }}</div>
              <div class="sc-v" style="font-size: 13.5px; font-family: var(--sans); margin-top: 5px">{{ r.v }}</div>
            </div>
          </div>
          <div class="kv-list">
            <div v-for="r in uaParsed.rows" :key="'k-' + r.k" class="kv-row">
              <span class="kv-k">{{ r.k }}</span><span class="kv-v" style="font-family: var(--sans)">{{ r.v }}</span>
              <button class="btn btn-ghost btn-sm" @click="copyVal(r.v)">复制</button>
            </div>
          </div>
        </template>
      </div>
    </div>
  </template>

  <!-- MIME 类型查询 -->
  <template v-else-if="tool === 'mime'">
    <div class="tool-pane">
      <div class="pane-head">MIME 类型查询 <span class="flex1"></span><span class="hint">共 {{ MIME_LIST.length }} 条</span></div>
      <div class="tool-pane-body">
        <input v-model="mimeQ" class="input" placeholder="输入扩展名、MIME 类型或说明，如 png / json / image" />
        <div class="status-list">
          <div v-for="[ext, mime, desc] in mimeList" :key="ext" class="status-row" @click="copyVal(mime)">
            <span class="mime-ext mono">.{{ ext }}</span>
            <div class="status-main">
              <div class="status-name mono" style="font-size: 12px">{{ mime }}</div>
              <div class="status-desc">{{ desc }}</div>
            </div>
            <button class="btn btn-ghost btn-sm" @click.stop="copyVal(mime)">复制</button>
          </div>
          <div v-if="!mimeList.length" class="lp-empty">没有匹配的 MIME 类型</div>
        </div>
      </div>
    </div>
  </template>

  <!-- Cookie 格式化 -->
  <template v-else-if="tool === 'cookie'">
    <div class="tool-pane">
      <div class="pane-head">Cookie 格式化 <span class="flex1"></span>
        <button class="btn btn-ghost btn-sm" @click="copyVal(cookieNormalized)">复制规范化</button>
        <button class="btn btn-ghost btn-sm" @click="cookieToLines">转为每行一个</button>
      </div>
      <div class="tool-pane-body">
        <textarea v-model="cookieIn" class="tool-textarea mono" style="min-height: 100px" spellcheck="false" placeholder="粘贴 Cookie 字符串，如 a=1; b=2; Path=/"></textarea>
        <div class="kv-row" style="align-items: flex-start">
          <span class="kv-k">规范化</span>
          <span class="kv-v">{{ cookieNormalized }}</span>
          <button class="btn btn-ghost btn-sm" @click="copyVal(cookieNormalized)">复制</button>
        </div>
        <h4>Cookie 键值（{{ cookieOnlyPairs.length }}）</h4>
        <div v-if="cookieOnlyPairs.length" class="kv-list">
          <div v-for="(p, i) in cookieOnlyPairs" :key="i" class="kv-row">
            <span class="kv-k" style="color:#1d4ed8">{{ p.k }}</span>
            <span class="kv-v">{{ p.v }}</span>
            <button class="btn btn-ghost btn-sm" @click="copyVal(p.v)">复制</button>
          </div>
        </div>
        <div v-else class="lp-empty">没有解析到键值对</div>
        <template v-if="cookieAttrs.length">
          <h4>属性（{{ cookieAttrs.length }}）</h4>
          <div class="kv-list">
            <div v-for="(p, i) in cookieAttrs" :key="'a' + i" class="kv-row">
              <span class="kv-k">{{ p.k }}</span><span class="kv-v">{{ p.v || '（是）' }}</span>
            </div>
          </div>
        </template>
      </div>
    </div>
  </template>
</template>
