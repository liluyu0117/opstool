<script setup>
import { computed, ref } from 'vue'
import { copyText, toast } from '../ui.js'

const props = defineProps({ tool: { type: String, default: 'ts' } })

/* ============ 时间戳 ↔ 日期 ============ */
const tsInput = ref(String(Math.floor(Date.now() / 1000)))
const tsResult = ref([])
const tsMsg = ref('')
const pad2 = (n) => String(n).padStart(2, '0')
function fmtDate(d) {
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())} ${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`
}
function toDtLocal(d) {
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}T${pad2(d.getHours())}:${pad2(d.getMinutes())}:${pad2(d.getSeconds())}`
}
function tsToDate() {
  tsMsg.value = ''
  const raw = String(tsInput.value || '').trim()
  if (!raw) { tsResult.value = []; tsMsg.value = '请输入时间戳'; return }
  if (!/^-?\d{9,16}$/.test(raw)) { tsResult.value = []; tsMsg.value = '时间戳格式不正确（10 位秒或 13 位毫秒）'; return }
  const n = Number(raw)
  const ms = raw.replace('-', '').length <= 10 ? n * 1000 : n
  const d = new Date(ms)
  if (isNaN(d.getTime())) { tsResult.value = []; tsMsg.value = '无法解析为有效时间'; return }
  const off = -d.getTimezoneOffset() / 60
  tsResult.value = [
    { k: '本地时间', v: fmtDate(d) },
    { k: 'ISO 8601', v: d.toISOString() },
    { k: 'UTC 时间', v: d.toUTCString() },
    { k: '秒时间戳', v: String(Math.floor(ms / 1000)) },
    { k: '毫秒时间戳', v: String(ms) },
    { k: '时区偏移', v: (off >= 0 ? '+' : '') + off + ' 小时' }
  ]
}
function tsFromNow() {
  const now = Date.now()
  tsInput.value = String(Math.floor(now / 1000))
  tsToDate()
}

const dtInput = ref(toDtLocal(new Date()))
const dtResult = ref([])
function dateToTs() {
  dtResult.value = []
  if (!dtInput.value) return
  const d = new Date(dtInput.value)
  if (isNaN(d.getTime())) return
  dtResult.value = [
    { k: '秒时间戳', v: String(Math.floor(d.getTime() / 1000)) },
    { k: '毫秒时间戳', v: String(d.getTime()) },
    { k: 'ISO 8601', v: d.toISOString() },
    { k: 'UTC 时间', v: d.toUTCString() }
  ]
}
function setDtNow() {
  dtInput.value = toDtLocal(new Date())
  dateToTs()
}
tsToDate()
dateToTs()

/* ============ Base64 编解码 ============ */
const b64In = ref('')
const b64Out = ref('')
const b64Msg = ref('')
const b64Err = ref(false)
function b64Encode(str) {
  const bytes = new TextEncoder().encode(String(str))
  let bin = ''
  for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000))
  return btoa(bin)
}
function b64Decode(b64) {
  const clean = String(b64 || '').replace(/\s+/g, '').replace(/-/g, '+').replace(/_/g, '/')
  const pad = clean.length % 4 === 0 ? '' : '='.repeat(4 - (clean.length % 4))
  const bin = atob(clean + pad)
  const bytes = Uint8Array.from(bin, (c) => c.charCodeAt(0))
  return new TextDecoder('utf-8').decode(bytes)
}
function runB64(mode) {
  b64Err.value = false
  b64Msg.value = ''
  try {
    if (mode === 'encode') {
      b64Out.value = b64Encode(b64In.value)
      b64Msg.value = '编码完成 · ' + b64Out.value.length + ' 字符'
    } else {
      b64Out.value = b64Decode(b64In.value)
      b64Msg.value = '解码完成 · ' + b64Out.value.length + ' 字符'
    }
  } catch (e) {
    b64Err.value = true
    b64Out.value = '处理失败：' + (e.message || '不是合法的 Base64 内容')
    b64Msg.value = ''
  }
}
function swapB64() {
  const t = b64In.value
  b64In.value = b64Out.value
  b64Out.value = t
  b64Msg.value = ''
  b64Err.value = false
}

/* ============ URL 编解码 ============ */
const urlIn = ref('')
const urlOut = ref('')
const urlMsg = ref('')
const urlErr = ref(false)
function runUrl(mode) {
  urlErr.value = false
  urlMsg.value = ''
  try {
    const v = urlIn.value
    if (mode === 'encode') urlOut.value = encodeURIComponent(v)
    else if (mode === 'decode') urlOut.value = decodeURIComponent(v.replace(/\+/g, ' '))
    else if (mode === 'encodeAll') urlOut.value = encodeURI(v)
    else if (mode === 'decodeAll') urlOut.value = decodeURI(v)
    urlMsg.value = '转换完成 · ' + urlOut.value.length + ' 字符'
  } catch (e) {
    urlErr.value = true
    urlOut.value = '转换失败：' + (e.message || '包含非法的百分号编码')
    urlMsg.value = ''
  }
}

/* ============ 进制转换 ============ */
const radixIn = ref('255')
const radixFrom = ref(10)
const radixTo = ref(16)
const RADIX_OPTS = [2, 8, 10, 16]
const radixOut = computed(() => {
  try {
    const v = parseRadix(radixIn.value, radixFrom.value)
    return { ok: true, text: v.toString(radixTo.value).toUpperCase(), dec: v.toString(10) }
  } catch (e) {
    return { ok: false, text: e.message || '转换失败', dec: '' }
  }
})
function parseRadix(s, base) {
  s = String(s || '').trim()
  if (!s) throw new Error('请输入数值')
  let sign = 1n
  if (s.startsWith('-')) { sign = -1n; s = s.slice(1).trim() }
  if (s.startsWith('+')) s = s.slice(1).trim()
  if (base === 16 && /^0x/i.test(s)) s = s.slice(2)
  if (base === 2 && /^0b/i.test(s)) s = s.slice(2)
  if (base === 8 && /^0o/i.test(s)) s = s.slice(2)
  if (!s) throw new Error('请输入数值')
  let v = 0n
  const b = BigInt(base)
  for (const ch of s.toLowerCase()) {
    const d = parseInt(ch, 36)
    if (Number.isNaN(d) || d >= base) throw new Error('包含非法的 ' + base + ' 进制字符: ' + ch)
    v = v * b + BigInt(d)
  }
  return sign * v
}
function swapRadix() {
  const a = radixFrom.value
  radixFrom.value = radixTo.value
  radixTo.value = a
  radixIn.value = radixOut.value.ok ? radixOut.value.text : ''
}

/* ============ JSON ↔ YAML ============ */
const jyIn = ref('{\n  "name": "OpsTool",\n  "version": "0.2.0",\n  "features": ["mysql", "redis", "ssh"],\n  "enabled": true\n}')
const jyOut = ref('')
const jyMsg = ref('')
const jyErr = ref(false)
function yamlScalar(v) {
  if (v === null || v === undefined) return 'null'
  if (typeof v === 'boolean' || typeof v === 'number') return String(v)
  const s = String(v)
  if (s === '' || /^\s|\s$/.test(s) || /[\n\r]/.test(s) || /[:#\-?\[\]{},&*!|>'"%@`]/.test(s) || /^(true|false|null|yes|no|on|off|~)$/i.test(s) || /^-?\d+(\.\d+)?$/.test(s)) {
    return "'" + s.replace(/'/g, "''") + "'"
  }
  return s
}
function toYaml(v, indent = 0) {
  const pad = '  '.repeat(indent)
  if (Array.isArray(v)) {
    if (!v.length) return '[]'
    return v
      .map((item) => {
        if (item !== null && typeof item === 'object') {
          const inner = toYaml(item, indent + 1)
          const lines = inner.split('\n')
          return pad + '- ' + lines[0] + (lines.length > 1 ? '\n' + lines.slice(1).join('\n') : '')
        }
        return pad + '- ' + yamlScalar(item)
      })
      .join('\n')
  }
  if (v !== null && typeof v === 'object') {
    const keys = Object.keys(v)
    if (!keys.length) return '{}'
    return keys
      .map((k) => {
        const val = v[k]
        if (val !== null && typeof val === 'object') {
          if (Array.isArray(val) && !val.length) return pad + yamlScalar(k) + ': []'
          if (!Array.isArray(val) && !Object.keys(val).length) return pad + yamlScalar(k) + ': {}'
          return pad + yamlScalar(k) + ':\n' + toYaml(val, indent + 1)
        }
        return pad + yamlScalar(k) + ': ' + yamlScalar(val)
      })
      .join('\n')
  }
  return pad + yamlScalar(v)
}
function parseYaml(text) {
  const lines = String(text || '')
    .replace(/\r\n/g, '\n')
    .split('\n')
    .map((l) => l.replace(/\s+#.*$/, ''))
    .filter((l) => l.trim() && !l.trim().startsWith('#'))
    .map((l) => ({ indent: l.match(/^\s*/)[0].length, text: l.trim() }))
  let idx = 0
  const parseKey = (s) => {
    s = s.trim()
    if ((s.startsWith('"') && s.endsWith('"')) || (s.startsWith("'") && s.endsWith("'"))) return s.slice(1, -1)
    return s
  }
  const scalar = (s) => {
    s = String(s).trim()
    if (s === '' || s === '~' || /^null$/i.test(s)) return null
    if (/^(true|yes|on)$/i.test(s)) return true
    if (/^(false|no|off)$/i.test(s)) return false
    if (/^-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?$/.test(s)) return Number(s)
    if (s.startsWith('"') && s.endsWith('"')) {
      try { return JSON.parse(s) } catch (e) { return s.slice(1, -1) }
    }
    if (s.startsWith("'") && s.endsWith("'")) return s.slice(1, -1).replace(/''/g, "'")
    if ((s.startsWith('[') && s.endsWith(']')) || (s.startsWith('{') && s.endsWith('}'))) {
      try { return JSON.parse(s.replace(/([{,]\s*)([A-Za-z_$][\w$]*)\s*:/g, '$1"$2":').replace(/'/g, '"')) } catch (e) { /* fall through */ }
    }
    return s
  }
  function parseMap(indent) {
    const obj = {}
    while (idx < lines.length && lines[idx].indent === indent && !lines[idx].text.startsWith('- ')) {
      const line = lines[idx].text
      const ci = line.indexOf(':')
      if (ci < 0) { idx++; continue }
      const k = parseKey(line.slice(0, ci))
      const rest = line.slice(ci + 1).trim()
      idx++
      if (rest === '') {
        if (idx < lines.length && (lines[idx].indent > indent || (lines[idx].indent === indent && lines[idx].text.startsWith('- ')))) {
          obj[k] = parseBlock(lines[idx].indent)
        } else obj[k] = null
      } else obj[k] = scalar(rest)
    }
    return obj
  }
  function parseSeq(indent) {
    const arr = []
    while (idx < lines.length && lines[idx].indent === indent && (lines[idx].text.startsWith('- ') || lines[idx].text === '-')) {
      const rest = lines[idx].text === '-' ? '' : lines[idx].text.slice(2).trim()
      idx++
      if (!rest) {
        arr.push(idx < lines.length && lines[idx].indent > indent ? parseBlock(lines[idx].indent) : null)
        continue
      }
      const m = rest.match(/^([^:\s][^:]*):(?:\s+(.*))?$/)
      const hasChild = idx < lines.length && lines[idx].indent > indent
      if (m && hasChild) {
        const obj = {}
        const k = parseKey(m[1])
        if (m[2] !== undefined && m[2] !== '') obj[k] = scalar(m[2])
        else obj[k] = parseBlock(lines[idx].indent)
        if (idx < lines.length && lines[idx].indent > indent) {
          Object.assign(obj, parseMap(lines[idx].indent))
        }
        arr.push(obj)
      } else if (m && m[2] !== undefined && m[2] !== '') {
        arr.push({ [parseKey(m[1])]: scalar(m[2]) })
      } else {
        arr.push(scalar(rest))
      }
    }
    return arr
  }
  function parseBlock(indent) {
    if (idx >= lines.length || lines[idx].indent < indent) return null
    if (lines[idx].text.startsWith('- ') || lines[idx].text === '-') return parseSeq(lines[idx].indent)
    return parseMap(lines[idx].indent)
  }
  const out = parseBlock(lines.length ? lines[0].indent : 0)
  return out
}
function jsonToYaml() {
  jyErr.value = false
  jyMsg.value = ''
  try {
    const v = JSON.parse(jyIn.value)
    jyOut.value = toYaml(v)
    jyMsg.value = '已转换为 YAML'
  } catch (e) {
    jyErr.value = true
    jyOut.value = '转换失败：' + e.message
    jyMsg.value = ''
  }
}
function yamlToJson() {
  jyErr.value = false
  jyMsg.value = ''
  try {
    const v = parseYaml(jyIn.value)
    jyOut.value = JSON.stringify(v, null, 2)
    jyMsg.value = '已转换为 JSON'
  } catch (e) {
    jyErr.value = true
    jyOut.value = '转换失败：' + (e.message || 'YAML 格式不正确')
    jyMsg.value = ''
  }
}
function fmtJy() {
  jyErr.value = false
  jyMsg.value = ''
  try {
    jyOut.value = JSON.stringify(JSON.parse(jyIn.value), null, 2)
    jyMsg.value = '格式化完成'
  } catch (e) {
    jyErr.value = true
    jyOut.value = '格式化失败：' + e.message
  }
}

/* ============ 命名风格转换 ============ */
const namingIn = ref('user order detail')
const namingRows = computed(() => {
  const s = String(namingIn.value || '').trim()
  if (!s) return []
  const words = s
    .replace(/([a-z0-9])([A-Z])/g, '$1 $2')
    .replace(/([A-Z]+)([A-Z][a-z])/g, '$1 $2')
    .split(/[^A-Za-z0-9]+/)
    .filter(Boolean)
    .map((w) => w.toLowerCase())
  if (!words.length) return []
  const cap = (w) => w.charAt(0).toUpperCase() + w.slice(1)
  return [
    { k: 'camelCase', v: words[0] + words.slice(1).map(cap).join('') },
    { k: 'PascalCase', v: words.map(cap).join('') },
    { k: 'snake_case', v: words.join('_') },
    { k: 'kebab-case', v: words.join('-') },
    { k: 'CONSTANT_CASE', v: words.map((w) => w.toUpperCase()).join('_') },
    { k: 'dot.case', v: words.join('.') },
    { k: 'Train-Case', v: words.map(cap).join('-') }
  ]
})

function copyVal(v) {
  copyText(String(v == null ? '' : v), '内容')
}
</script>

<template>
  <!-- 时间戳 ↔ 日期 -->
  <template v-if="tool === 'ts'">
    <div class="tool-grid-2 auto">
      <div class="tool-pane">
        <div class="pane-head">时间戳 → 日期 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="tsFromNow">当前时间</button></div>
        <div class="tool-pane-body">
          <div class="field-row">
            <input v-model="tsInput" class="input mono" style="flex: 1" placeholder="秒或毫秒时间戳，如 1766600000 / 1766600000000" @keyup.enter="tsToDate" />
            <button class="btn btn-primary btn-sm" @click="tsToDate">转换</button>
          </div>
          <div v-if="tsMsg" class="hint" style="color: #b91c1c">{{ tsMsg }}</div>
          <div v-if="tsResult.length" class="kv-list">
            <div v-for="r in tsResult" :key="r.k" class="kv-row">
              <span class="kv-k">{{ r.k }}</span><span class="kv-v">{{ r.v }}</span>
              <button class="btn btn-ghost btn-sm" @click="copyVal(r.v)">复制</button>
            </div>
          </div>
        </div>
      </div>
      <div class="tool-pane">
        <div class="pane-head">日期 → 时间戳 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="setDtNow">现在</button></div>
        <div class="tool-pane-body">
          <div class="field-row">
            <input v-model="dtInput" type="datetime-local" step="1" class="input mono" style="flex: 1" />
            <button class="btn btn-primary btn-sm" @click="dateToTs">转换</button>
          </div>
          <div v-if="dtResult.length" class="kv-list">
            <div v-for="r in dtResult" :key="r.k" class="kv-row">
              <span class="kv-k">{{ r.k }}</span><span class="kv-v">{{ r.v }}</span>
              <button class="btn btn-ghost btn-sm" @click="copyVal(r.v)">复制</button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </template>

  <!-- Base64 编解码 -->
  <template v-else-if="tool === 'base64'">
    <div class="tool-grid-2 auto">
      <div class="tool-pane">
        <div class="pane-head">输入内容</div>
        <div class="tool-pane-body">
          <textarea v-model="b64In" class="tool-textarea mono" spellcheck="false" placeholder="输入要编码的文本，或粘贴 Base64 内容后点击「解码」"></textarea>
        </div>
      </div>
      <div class="tool-pane">
        <div class="pane-head">转换结果 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="swapB64">交换</button><button class="btn btn-ghost btn-sm" @click="copyVal(b64Out)">复制结果</button></div>
        <div class="tool-pane-body">
          <pre class="tool-pre mono" :class="{ err: b64Err }" style="flex: 1">{{ b64Out }}</pre>
        </div>
      </div>
    </div>
    <div class="tool-actions">
      <button class="btn btn-primary btn-sm" @click="runB64('encode')">编码为 Base64</button>
      <button class="btn btn-sm" @click="runB64('decode')">Base64 解码</button>
      <span class="hint" :style="b64Err ? 'color:#b91c1c' : ''">{{ b64Msg }}</span>
    </div>
  </template>

  <!-- URL 编解码 -->
  <template v-else-if="tool === 'url'">
    <div class="tool-grid-2 auto">
      <div class="tool-pane">
        <div class="pane-head">输入内容</div>
        <div class="tool-pane-body">
          <textarea v-model="urlIn" class="tool-textarea mono" spellcheck="false" placeholder="输入需要编码或解码的 URL / 参数"></textarea>
        </div>
      </div>
      <div class="tool-pane">
        <div class="pane-head">转换结果 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="copyVal(urlOut)">复制结果</button></div>
        <div class="tool-pane-body">
          <pre class="tool-pre mono" :class="{ err: urlErr }" style="flex: 1">{{ urlOut }}</pre>
        </div>
      </div>
    </div>
    <div class="tool-actions">
      <button class="btn btn-primary btn-sm" @click="runUrl('encode')">encodeURIComponent</button>
      <button class="btn btn-sm" @click="runUrl('decode')">decodeURIComponent</button>
      <button class="btn btn-sm" @click="runUrl('encodeAll')">encodeURI</button>
      <button class="btn btn-sm" @click="runUrl('decodeAll')">decodeURI</button>
      <span class="hint" :style="urlErr ? 'color:#b91c1c' : ''">{{ urlMsg }}</span>
    </div>
  </template>

  <!-- 进制转换 -->
  <template v-else-if="tool === 'radix'">
    <div class="tool-pane">
      <div class="pane-head">进制转换（支持大整数）<span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="copyVal(radixOut.text)">复制结果</button></div>
      <div class="tool-pane-body">
        <div class="field-row">
          <label>输入值</label>
          <input v-model="radixIn" class="input mono" style="flex: 1" placeholder="输入数值，16 进制可带 0x，二进制可带 0b" />
        </div>
        <div class="field-row">
          <label>从</label>
          <div class="seg">
            <button v-for="b in RADIX_OPTS" :key="b" :class="{ on: radixFrom === b }" @click="radixFrom = b">{{ b }} 进制</button>
          </div>
          <button class="btn btn-sm" title="交换源进制和目标进制" @click="swapRadix">⇄ 交换</button>
          <label>到</label>
          <div class="seg">
            <button v-for="b in RADIX_OPTS" :key="b" :class="{ on: radixTo === b }" @click="radixTo = b">{{ b }} 进制</button>
          </div>
        </div>
        <div class="kv-list">
          <div class="kv-row">
            <span class="kv-k">转换结果</span>
            <span class="kv-v" :style="radixOut.ok ? 'font-size:15px;font-weight:650' : 'color:#b91c1c'">{{ radixOut.text }}</span>
            <button v-if="radixOut.ok" class="btn btn-ghost btn-sm" @click="copyVal(radixOut.text)">复制</button>
          </div>
          <div class="kv-row">
            <span class="kv-k">十进制</span>
            <span class="kv-v">{{ radixOut.dec || '-' }}</span>
            <button v-if="radixOut.dec" class="btn btn-ghost btn-sm" @click="copyVal(radixOut.dec)">复制</button>
          </div>
        </div>
      </div>
    </div>
  </template>

  <!-- JSON ↔ YAML -->
  <template v-else-if="tool === 'json-yaml'">
    <div class="tool-grid-2 auto">
      <div class="tool-pane">
        <div class="pane-head">输入 JSON / YAML</div>
        <div class="tool-pane-body">
          <textarea v-model="jyIn" class="tool-textarea mono" spellcheck="false"></textarea>
        </div>
      </div>
      <div class="tool-pane">
        <div class="pane-head">输出 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="copyVal(jyOut)">复制结果</button></div>
        <div class="tool-pane-body">
          <pre class="tool-pre mono" :class="{ err: jyErr }" style="flex: 1">{{ jyOut }}</pre>
        </div>
      </div>
    </div>
    <div class="tool-actions">
      <button class="btn btn-primary btn-sm" @click="jsonToYaml">JSON → YAML</button>
      <button class="btn btn-sm" @click="yamlToJson">YAML → JSON</button>
      <button class="btn btn-sm" @click="fmtJy">格式化 JSON</button>
      <span class="hint" :style="jyErr ? 'color:#b91c1c' : ''">{{ jyMsg }}</span>
    </div>
  </template>

  <!-- 命名风格转换 -->
  <template v-else-if="tool === 'naming'">
    <div class="tool-pane">
      <div class="pane-head">命名风格转换</div>
      <div class="tool-pane-body">
        <div class="field-row">
          <label>输入</label>
          <input v-model="namingIn" class="input mono" style="flex: 1" placeholder="输入任意风格的名称，如 user_order_detail / UserOrderDetail" />
        </div>
        <div class="kv-list">
          <div v-for="r in namingRows" :key="r.k" class="kv-row">
            <span class="kv-k">{{ r.k }}</span><span class="kv-v">{{ r.v }}</span>
            <button class="btn btn-ghost btn-sm" @click="copyVal(r.v)">复制</button>
          </div>
          <div v-if="!namingRows.length" class="lp-empty">请输入要转换的名称</div>
        </div>
      </div>
    </div>
  </template>
</template>
