<script setup>
import { computed, onMounted, onBeforeUnmount, reactive, ref } from 'vue'
import { api } from '../api.js'
import { toast, askConfirm } from '../ui.js'
import DropSelect from './DropSelect.vue'
import { apiEnvState, envNames, envVarMap, setActiveEnv } from '../apiEnv.js'

const METHODS = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD', 'OPTIONS']
const methodOptions = METHODS.map((m) => ({ label: m, value: m }))
const ASSERT_TYPES = [
  { label: '状态码', value: 'status' },
  { label: 'JSONPath', value: 'jsonpath' },
  { label: '响应包含文本', value: 'contains' },
  { label: '响应时间', value: 'time' },
  { label: '响应头', value: 'header' }
]
const OP_OPTIONS = {
  status: [{ label: '= 等于', value: 'eq' }, { label: '≠ 不等于', value: 'ne' }, { label: '> 大于', value: 'gt' }, { label: '< 小于', value: 'lt' }],
  jsonpath: [{ label: '= 等于', value: 'eq' }, { label: '≠ 不等于', value: 'ne' }, { label: '包含', value: 'contains' }, { label: '存在', value: 'exists' }, { label: '> 大于', value: 'gt' }, { label: '< 小于', value: 'lt' }],
  contains: [{ label: '包含', value: 'contains' }, { label: '不包含', value: 'not_contains' }],
  time: [{ label: '< 小于', value: 'lt' }, { label: '> 大于', value: 'gt' }],
  header: [{ label: '存在', value: 'exists' }, { label: '= 等于', value: 'eq' }, { label: '包含', value: 'contains' }, { label: '不包含', value: 'not_contains' }]
}

function blankCase() {
  return {
    id: null,
    name: '',
    suite: '默认用例集',
    method: 'GET',
    url: '',
    headers: [],
    bodyType: 'none',
    body: '',
    assertions: [{ type: 'status', op: 'eq', path: '', value: '200' }],
    extracts: []
  }
}

const cases = ref([])
const searchQ = ref('')
const batchOnlyFailed = ref(false)
const form = reactive(blankCase())
const loading = ref(false)
const running = ref(false)
const batchRunning = ref(false)
const runResult = ref(null)
const batchResult = ref(null)
const editorTab = ref('assertions')
const statusByKey = reactive({})

const suiteOpen = ref(false)
const suiteOptions = computed(() => {
  const names = [...new Set(suites.value.map((x) => x.name).filter(Boolean))]
  const cur = String(form.suite || '').trim()
  const q = cur.toLowerCase()
  const list = !q || names.includes(cur) ? names : names.filter((n) => n.toLowerCase().includes(q))
  return list.slice(0, 10)
})
function pickSuite(name) {
  form.suite = name
  suiteOpen.value = false
}

const envVars = computed(() => envVarMap())
const envCount = computed(() => Object.keys(envVars.value).length)
const envOptions = computed(() => envNames.value.map((n) => ({ label: n, value: n })))
function changeEnv(n) {
  setActiveEnv(n)
  toast('当前测试环境：' + n, 'success')
}

function normalizeCase(data) {
  const d = data && typeof data === 'object' ? data : {}
  const r = d.request && typeof d.request === 'object' ? d.request : {}
  const c = blankCase()
  c.id = d.id || null
  c.name = String(d.name || '')
  c.suite = String(d.suite || '默认用例集')
  c.method = METHODS.includes(String(r.method || '').toUpperCase()) ? String(r.method).toUpperCase() : 'GET'
  c.url = String(r.url || '')
  c.headers = Array.isArray(r.headers)
    ? r.headers.map((h) => ({ key: String((h && h.key) || ''), value: String((h && h.value) || ''), enabled: !h || h.enabled !== false }))
    : []
  c.bodyType = ['none', 'json', 'raw'].includes(r.bodyType) ? r.bodyType : 'none'
  c.body = String(r.body || '')
  c.assertions = Array.isArray(d.assertions) && d.assertions.length
    ? d.assertions.map((a) => ({ type: (a && a.type) || 'status', op: (a && a.op) || 'eq', path: String((a && a.path) || ''), value: String((a && a.value) != null ? a.value : '') }))
    : [{ type: 'status', op: 'eq', path: '', value: '200' }]
  c.extracts = Array.isArray(d.extracts)
    ? d.extracts.map((e) => ({ name: String((e && e.name) || ''), path: String((e && e.path) || '') }))
    : []
  return c
}

function loadCase(c) {
  Object.assign(form, normalizeCase(c))
  runResult.value = null
  editorTab.value = form.assertions.length ? 'assertions' : 'headers'
}

async function loadCases(keepActive = false) {
  loading.value = true
  try {
    const old = form.id
    cases.value = (await api.get('/api/api-tests/saved')) || []
    if (keepActive && old) {
      const found = cases.value.find((c) => c.id === old)
      if (found) loadCase(found)
    } else if (!cases.value.length) {
      Object.assign(form, blankCase())
    }
  } catch (e) {
    toast(e.message || '加载测试用例失败', 'error', 4000)
  } finally {
    loading.value = false
  }
}
onMounted(() => loadCases())

const suites = computed(() => {
  const q = searchQ.value.trim().toLowerCase()
  const map = new Map()
  for (const c of cases.value) {
    if (q && !(String(c.name || '') + ' ' + String(c.suite || '') + ' ' + String((c.request && c.request.url) || '')).toLowerCase().includes(q)) continue
    const s = String(c.suite || '默认用例集')
    if (!map.has(s)) map.set(s, [])
    map.get(s).push(c)
  }
  return [...map.entries()].map(([name, list]) => ({ name, list }))
})

function newCase() {
  Object.assign(form, blankCase())
  runResult.value = null
  batchResult.value = null
  editorTab.value = 'assertions'
}

function toRequest() {
  return {
    method: form.method,
    url: form.url.trim(),
    params: [],
    headers: form.headers.filter((h) => String(h.key || '').trim()).map((h) => ({ key: String(h.key).trim(), value: h.value || '', enabled: h.enabled !== false })),
    bodyType: form.bodyType,
    body: form.bodyType === 'none' ? '' : form.body,
    rawContentType: form.bodyType === 'raw' ? 'text/plain' : 'application/json',
    formFields: [],
    auth: { type: 'none', token: '', username: '', password: '', apiKeyName: '', apiKeyValue: '', apiKeyIn: 'header' },
    options: { timeoutSec: 30, followRedirect: true, ignoreSsl: false }
  }
}

function toPayload() {
  return {
    id: form.id || undefined,
    name: form.name.trim() || (form.url.trim() ? form.url.trim() : '未命名用例'),
    suite: form.suite.trim() || '默认用例集',
    request: toRequest(),
    assertions: form.assertions.filter((a) => a.type).map((a) => ({ type: a.type, op: a.op || 'eq', path: (a.path || '').trim(), value: String(a.value == null ? '' : a.value) })),
    extracts: form.extracts.filter((e) => String(e.name || '').trim() && String(e.path || '').trim()).map((e) => ({ name: e.name.trim(), path: e.path.trim() }))
  }
}

async function saveCase(silent = false) {
  if (!form.url.trim()) {
    toast('请先填写请求 URL', 'info')
    return false
  }
  try {
    const payload = toPayload()
    const res = form.id ? await api.put('/api/api-tests/saved/' + form.id, payload) : await api.post('/api/api-tests/saved', payload)
    form.id = res.id
    form.name = res.name
    await loadCases(true)
    if (!silent) toast('测试用例已保存', 'success')
    return true
  } catch (e) {
    toast(e.message || '保存失败', 'error', 4000)
    return false
  }
}

async function removeCase(c) {
  const target = c || form
  if (!target || !target.id) return
  if (!(await askConfirm(`确定删除测试用例「${target.name || '未命名用例'}」吗？`, '删除用例'))) return
  try {
    await api.del('/api/api-tests/saved/' + target.id)
    if (form.id === target.id) Object.assign(form, blankCase())
    await loadCases()
    batchResult.value = null
    toast('测试用例已删除', 'success')
  } catch (e) {
    toast(e.message || '删除失败', 'error', 4000)
  }
}

async function runCurrent() {
  if (running.value) return
  if (!form.url.trim()) {
    toast('请先填写请求 URL', 'info')
    return
  }
  running.value = true
  batchResult.value = null
  try {
    const res = await api.post('/api/api-tests/run', { case: toPayload(), vars: envVars.value })
    const r = (res && res.results && res.results[0]) || null
    runResult.value = r
    if (r) statusByKey[form.id || form.name || form.url] = r.ok
    if (r && r.ok) toast('用例通过', 'success')
    else toast(r ? (r.error || '用例断言未通过') : '运行结果为空', 'error', 4000)
  } catch (e) {
    toast(e.message || '运行失败', 'error', 5000)
  } finally {
    running.value = false
  }
}

async function runAll() {
  if (batchRunning.value) return
  if (!cases.value.length) {
    toast('还没有可运行的测试用例', 'info')
    return
  }
  batchRunning.value = true
  runResult.value = null
  try {
    const res = await api.post('/api/api-tests/run', { cases: cases.value, vars: envVars.value })
    batchResult.value = res
    for (const r of res.results || []) {
      const hit = cases.value.find((c) => c.name === r.name && (c.suite || '') === (r.suite || '')) || cases.value.find((c) => c.name === r.name)
      if (hit) statusByKey[hit.id] = r.ok
    }
    toast(`批量运行完成：通过 ${res.passed} / ${res.total}${res.failed ? '，失败 ' + res.failed : ''}`, res.failed ? 'error' : 'success', 4000)
  } catch (e) {
    toast(e.message || '批量运行失败', 'error', 5000)
  } finally {
    batchRunning.value = false
  }
}

function addHeader() {
  form.headers.push({ key: '', value: '', enabled: true })
}
function removeHeader(i) {
  form.headers.splice(i, 1)
}
function addAssertion() {
  form.assertions.push({ type: 'status', op: 'eq', path: '', value: '200' })
}
function removeAssertion(i) {
  form.assertions.splice(i, 1)
}
function onAssertTypeChange(a, type) {
  a.type = type
  const ops = OP_OPTIONS[type] || OP_OPTIONS.status
  a.op = ops[0].value
  if (type === 'status' && !a.value) a.value = '200'
  if (type === 'time' && !a.value) a.value = '1000'
  if (type === 'jsonpath' && !a.path) a.path = 'data'
}
function opsFor(type) {
  return OP_OPTIONS[type] || OP_OPTIONS.status
}
function addExtract() {
  form.extracts.push({ name: '', path: '' })
}
function removeExtract(i) {
  form.extracts.splice(i, 1)
}
function statusClass(r) {
  if (!r) return 'bad'
  const n = Number(r.status || 0)
  if (!r.ok) return 'bad'
  if (n >= 500) return 'bad'
  if (n >= 400) return 'warn'
  return 'ok'
}

function onKeydown(e) {
  const mod = e.ctrlKey || e.metaKey
  if (mod && !e.altKey && !e.shiftKey) {
    if (e.key === 'Enter') {
      e.preventDefault()
      runCurrent()
    } else if (e.key === 's' || e.key === 'S') {
      e.preventDefault()
      saveCase()
    }
  }
}
window.addEventListener('keydown', onKeydown)
onBeforeUnmount(() => window.removeEventListener('keydown', onKeydown))
</script>

<template>
  <div class="tr-root">
    <aside class="tr-side">
      <div class="tr-side-head">
        <span class="tr-side-title">测试用例 <span class="cnt">{{ cases.length }}</span></span>
        <button class="btn btn-primary btn-sm" title="新建测试用例" @click="newCase">＋ 新建</button>
      </div>
      <div class="tr-side-tools">
        <input v-model="searchQ" class="input tr-search" placeholder="搜索用例名称 / URL" />
        <button class="btn btn-sm" :disabled="batchRunning || !cases.length" title="运行全部测试用例" @click="runAll">{{ batchRunning ? '运行中…' : '▶ 全部运行' }}</button>
      </div>
      <div class="tr-list">
        <div v-if="!suites.length" class="lp-empty">{{ searchQ.trim() ? '没有匹配的用例' : '还没有测试用例，点击「＋ 新建」创建第一条；按 Ctrl+Enter 可快速运行当前用例。' }}</div>
        <div v-for="s in suites" :key="s.name" class="tr-suite">
          <div class="tr-suite-head"><span class="tr-suite-name">{{ s.name }}</span><span class="cg-count">{{ s.list.length }}</span></div>
          <div
            v-for="c in s.list"
            :key="c.id"
            class="tr-item"
            :class="{ active: form.id === c.id }"
            :title="(c.request && c.request.method) + ' ' + c.name + '\n' + ((c.request && c.request.url) || '')"
            @click="loadCase(c)"
          >
            <span class="tr-dot" :class="statusByKey[c.id] === true ? 'ok' : (statusByKey[c.id] === false ? 'bad' : '')"></span>
            <span class="cap-method" :class="'m-' + String((c.request && c.request.method) || 'get').toLowerCase()">{{ (c.request && c.request.method) || 'GET' }}</span>
            <span class="tr-item-name">{{ c.name }}</span>
          </div>
        </div>
      </div>
      <div class="tr-side-foot">
        <div class="tr-side-env">
          <span class="hint">环境</span>
          <div style="width: 118px"><DropSelect size="sm" :model-value="apiEnvState.active" :options="envOptions" @update:model-value="changeEnv" /></div>
          <span class="hint">{{ envCount }} 个变量</span>
        </div>
        <div class="hint">与「API 请求」共用环境变量，支持 <code v-pre>{{var}}</code> 引用</div>
      </div>
    </aside>

    <section class="tr-main">
      <div class="tr-top">
        <input v-model="form.name" class="input tr-name" placeholder="用例名称，如 登录成功" />
        <div class="tr-suite-combo" @focusout="suiteOpen = false">
          <input v-model="form.suite" class="input tr-suite-input" placeholder="用例集（目录）" autocomplete="off" @focus="suiteOpen = true" @keydown.esc="suiteOpen = false" />
          <div v-if="suiteOpen && suiteOptions.length" class="tr-suite-pop">
            <button v-for="n in suiteOptions" :key="n" type="button" class="tr-suite-opt" @mousedown.prevent="pickSuite(n)">{{ n }}</button>
          </div>
        </div>
        <button class="btn btn-primary btn-sm" :disabled="running" title="运行当前用例（Ctrl+Enter）" @click="runCurrent">▶ {{ running ? '运行中…' : '运行' }}</button>
        <button class="btn btn-sm" title="保存用例（Ctrl+S）" @click="saveCase()">保存</button>
        <button v-if="form.id" class="btn btn-sm btn-danger" @click="removeCase()">删除</button>
      </div>
      <div class="tr-reqbar">
        <div class="tr-method"><DropSelect size="sm" mono :model-value="form.method" :options="methodOptions" @update:model-value="(v) => (form.method = v)" /></div>
        <input v-model="form.url" class="input mono tr-url" placeholder="请求 URL，如 {{baseUrl}}/api/login" />
      </div>
      <div class="tr-tabs">
        <button class="api-tab" :class="{ active: editorTab === 'headers' }" @click="editorTab = 'headers'">请求头 <span class="api-tab-cnt">{{ form.headers.length }}</span></button>
        <button class="api-tab" :class="{ active: editorTab === 'body' }" @click="editorTab = 'body'">请求体 <span v-if="form.bodyType !== 'none'" class="api-tab-dot">●</span></button>
        <button class="api-tab" :class="{ active: editorTab === 'assertions' }" @click="editorTab = 'assertions'">断言 <span class="api-tab-cnt">{{ form.assertions.length }}</span></button>
        <button class="api-tab" :class="{ active: editorTab === 'extracts' }" @click="editorTab = 'extracts'">变量提取 <span class="api-tab-cnt">{{ form.extracts.length }}</span></button>
      </div>
      <div class="tr-editor">
        <template v-if="editorTab === 'headers'">
          <div class="api-kv-head"><span></span><span>Header 名称</span><span>Header 值</span><span></span></div>
          <div v-for="(h, i) in form.headers" :key="i" class="api-kv-row">
            <input type="checkbox" v-model="h.enabled" />
            <input class="input mono" v-model="h.key" placeholder="如 Content-Type" />
            <input class="input mono" v-model="h.value" placeholder="值" />
            <button class="btn btn-ghost btn-sm" @click="removeHeader(i)">✕</button>
          </div>
          <div class="api-kv-actions"><button class="btn btn-sm" @click="addHeader">＋ 添加请求头</button></div>
        </template>
        <template v-else-if="editorTab === 'body'">
          <div class="tr-seg">
            <button :class="{ on: form.bodyType === 'none' }" @click="form.bodyType = 'none'">none</button>
            <button :class="{ on: form.bodyType === 'json' }" @click="form.bodyType = 'json'">JSON</button>
            <button :class="{ on: form.bodyType === 'raw' }" @click="form.bodyType = 'raw'">raw</button>
          </div>
          <textarea v-if="form.bodyType !== 'none'" v-model="form.body" class="tool-textarea mono tr-body" spellcheck="false" placeholder='{ "key": "value" }'></textarea>
          <div v-else class="api-none-tip">该用例没有请求体</div>
        </template>
        <template v-else-if="editorTab === 'assertions'">
          <div class="tr-assert-row tr-assert-head"><span>类型</span><span>字段路径 / 响应头名</span><span>比较</span><span>期望值</span><span></span></div>
          <div v-for="(a, i) in form.assertions" :key="i" class="tr-assert-row">
            <DropSelect size="sm" :model-value="a.type" :options="ASSERT_TYPES" @update:model-value="(v) => onAssertTypeChange(a, v)" />
            <input v-if="a.type === 'jsonpath'" class="input mono" v-model="a.path" placeholder="如 data.token 或 $.items[0].id" />
            <input v-else-if="a.type === 'header'" class="input mono" v-model="a.path" placeholder="如 Content-Type" />
            <span v-else class="hint tr-na">—</span>
            <DropSelect size="sm" :model-value="a.op" :options="opsFor(a.type)" @update:model-value="(v) => (a.op = v)" />
            <input v-if="a.op !== 'exists'" class="input mono" v-model="a.value" :placeholder="a.type === 'status' ? '200' : (a.type === 'time' ? '毫秒，如 1000' : '期望值')" />
            <span v-else class="hint tr-na">—</span>
            <button class="btn btn-ghost btn-sm" @click="removeAssertion(i)">✕</button>
          </div>
          <div class="api-kv-actions"><button class="btn btn-sm" @click="addAssertion">＋ 添加断言</button><span class="hint">JSONPath 支持 data.token、$.data.items[0].id</span></div>
        </template>
        <template v-else>
          <div class="tr-assert-row tr-extract-row tr-assert-head"><span>变量名</span><span>JSONPath（从响应 JSON 中提取）</span><span></span></div>
          <div v-for="(e, i) in form.extracts" :key="i" class="tr-assert-row tr-extract-row">
            <input class="input mono" v-model="e.name" placeholder="如 token" />
            <input class="input mono" v-model="e.path" placeholder="如 data.token" />
            <button class="btn btn-ghost btn-sm" @click="removeExtract(i)">✕</button>
          </div>
          <div class="api-kv-actions"><button class="btn btn-sm" @click="addExtract">＋ 添加变量提取</button><span class="hint">提取的变量可在后续用例中用 <code v-pre>{{name}}</code> 引用</span></div>
        </template>
      </div>

      <div class="tr-result">
        <div class="tr-result-head">
          <span class="tr-result-title">运行结果</span>
          <span v-if="runResult" class="cap-status" :class="statusClass(runResult)">{{ runResult.status || 'ERR' }} {{ runResult.statusText }}</span>
          <span v-if="runResult" class="api-resp-meta">{{ runResult.durationMs }} ms</span>
          <span v-if="runResult" class="tr-verdict" :class="runResult.ok ? 'ok' : 'bad'">{{ runResult.ok ? '✓ 通过' : '✗ 失败' }}</span>
          <span class="flex1"></span>
          <span v-if="runResult && runResult.ok" class="hint">{{ runResult.assertions ? runResult.assertions.length : 0 }} 条断言全部通过</span>
        </div>
        <div class="tr-result-body">
          <template v-if="batchResult">
            <div class="tr-batch-summary">共 {{ batchResult.total }} 条：通过 <b class="tr-ok">{{ batchResult.passed }}</b>，失败 <b class="tr-bad">{{ batchResult.failed }}</b><button v-if="batchResult.failed" class="btn btn-ghost btn-sm" style="margin-left:8px" @click="batchOnlyFailed = !batchOnlyFailed">{{ batchOnlyFailed ? '显示全部' : '只看失败' }}</button></div>
            <div v-for="(r, i) in (batchOnlyFailed ? batchResult.results.filter((x) => !x.ok) : batchResult.results)" :key="i" class="tr-batch-row" :class="{ bad: !r.ok }">
              <span class="tr-verdict" :class="r.ok ? 'ok' : 'bad'">{{ r.ok ? '✓' : '✗' }}</span>
              <span class="tr-batch-name">{{ r.name }}</span>
              <span class="cap-status" :class="statusClass(r)">{{ r.status || 'ERR' }}</span>
              <span class="api-resp-meta">{{ r.durationMs }} ms</span>
              <span v-if="r.error" class="tr-err-text">{{ r.error }}</span>
              <span v-else class="hint">{{ r.assertions.filter((a) => a.ok).length }}/{{ r.assertions.length }} 断言通过<span v-if="r.assertions.some((a) => !a.ok)"> · {{ r.assertions.find((a) => !a.ok).message }}</span></span>
            </div>
          </template>
          <template v-else-if="runResult">
            <div v-if="runResult.error" class="api-resp-error">{{ runResult.error }}</div>
            <div v-for="(a, i) in runResult.assertions" :key="i" class="tr-assert-result" :class="a.ok ? 'ok' : 'bad'">{{ a.message }}</div>
            <div v-if="runResult.extracts && runResult.extracts.length" class="tr-extract-results">
              <div v-for="(e, i) in runResult.extracts" :key="i" class="tr-extract-result" :class="e.ok ? 'ok' : 'bad'">提取变量：{{ e.message }}</div>
            </div>
            <pre v-if="runResult.bodyPreview" class="tr-preview mono">{{ runResult.bodyPreview }}</pre>
          </template>
          <div v-else class="tr-result-empty">点击右上角「运行」执行当前用例（Ctrl+Enter），或「全部运行」批量执行并查看通过/失败情况。</div>
        </div>
      </div>
    </section>
  </div>
</template>
