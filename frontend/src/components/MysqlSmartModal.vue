<script setup>
import { ref, reactive, computed, onMounted, watch } from 'vue'
import { api } from '../api.js'
import { store } from '../store.js'
import { toast, copyText, askConfirm } from '../ui.js'
import DropSelect from './DropSelect.vue'

const props = defineProps({
  connId: { type: String, required: true },
  database: { type: String, default: '' },
  currentSql: { type: String, default: '' },
  initialTab: { type: String, default: 'snippets' }
})
const emit = defineEmits(['close', 'insert'])

const TABS = [
  { key: 'snippets', label: 'SQL 片段' },
  { key: 'builder', label: '查询构建' },
  { key: 'ai', label: 'AI 助手' }
]
const tab = ref(props.initialTab || 'snippets')
const SNIPPET_KEY = 'ops_sql_snippets_v1'
const DEFAULT_SNIPPETS = [
  { name: '查询前 100 行', sql: 'SELECT * FROM `table_name`\nLIMIT 100;' },
  { name: '统计行数', sql: 'SELECT COUNT(*) AS total FROM `table_name`;' },
  { name: '按条件更新（注意 WHERE）', sql: "UPDATE `table_name`\nSET `status` = 'done', `updated_at` = NOW()\nWHERE `id` = 1;" },
  { name: '按条件删除（注意 WHERE）', sql: 'DELETE FROM `table_name`\nWHERE `id` = 1;' },
  { name: '新增字段', sql: 'ALTER TABLE `database`.`table`\n  ADD COLUMN `new_col` VARCHAR(64) NULL COMMENT \'\';' },
  { name: '创建索引', sql: 'CREATE INDEX `idx_table_col` ON `database`.`table` (`col`);' },
  { name: '分组统计', sql: 'SELECT `category`, COUNT(*) AS cnt\nFROM `table_name`\nGROUP BY `category`\nORDER BY cnt DESC;' },
  { name: '两表关联', sql: 'SELECT a.*, b.`name`\nFROM `table_a` a\nLEFT JOIN `table_b` b ON b.`id` = a.`b_id`\nLIMIT 100;' }
]
function loadSnippets() {
  try {
    const arr = JSON.parse(localStorage.getItem(SNIPPET_KEY) || 'null')
    if (Array.isArray(arr) && arr.length) return arr
  } catch (e) { /* ignore */ }
  return DEFAULT_SNIPPETS.map((s) => ({ ...s, builtin: true }))
}
const snippets = ref(loadSnippets())
function saveSnippets() { try { localStorage.setItem(SNIPPET_KEY, JSON.stringify(snippets.value)) } catch (e) { /* ignore */ } }
const newSnip = reactive({ name: '', sql: '' })
function addSnippet() {
  if (!newSnip.name.trim() || !newSnip.sql.trim()) return toast('请填写片段名称和 SQL', 'error')
  snippets.value = [{ name: newSnip.name.trim(), sql: newSnip.sql, builtin: false }, ...snippets.value]
  newSnip.name = ''; newSnip.sql = ''
  saveSnippets(); toast('已保存片段', 'success')
}
async function removeSnippet(s) {
  if (!(await askConfirm('确定删除片段「' + s.name + '」吗？', '删除片段'))) return
  snippets.value = snippets.value.filter((x) => x !== s)
  saveSnippets()
}
function insertSql(sql) {
  emit('insert', sql)
  emit('close')
}

/* ---------- builder ---------- */
const bld = reactive({ tables: [], table: '', columns: [], all: true, wheres: [], orderBy: '', orderDir: 'DESC', limit: 100, joins: [] })
const tableOptions = computed(() => bld.tables.map((t) => ({ label: t, value: t })))
const cols = ref([])
async function loadTables() {
  if (!props.database) return
  try {
    const res = await api.get('/api/mysql/objects?connId=' + encodeURIComponent(props.connId) + '&database=' + encodeURIComponent(props.database))
    bld.tables = (res.tables || []).map((t) => t.name)
    if (!bld.table && bld.tables.length) bld.table = bld.tables[0]
  } catch (e) { toast(e.message, 'error', 4000) }
}
async function loadCols() {
  cols.value = []
  if (!bld.table) return
  try {
    const res = await api.get('/api/mysql/table-meta?connId=' + encodeURIComponent(props.connId) + '&database=' + encodeURIComponent(props.database) + '&table=' + encodeURIComponent(bld.table))
    cols.value = (res.columns || []).map((c) => c.name || c.label || c)
  } catch (e) { /* ignore */ }
}
watch(() => bld.table, () => { bld.columns = []; bld.wheres = []; bld.orderBy = ''; loadCols() })
function addWhere() { bld.wheres.push({ field: cols.value[0] || '', op: '=', value: '', logic: 'AND' }) }
function quoteId(s) { return '`' + String(s).replace(/`/g, '``') + '`' }
function lit(v) { return /^-?\d+(\.\d+)?$/.test(String(v).trim()) && String(v).trim() !== '' ? String(v).trim() : "'" + String(v).replace(/'/g, "''") + "'" }
const builtSql = computed(() => {
  if (!bld.table) return ''
  let s = 'SELECT ' + (bld.all || !bld.columns.length ? '*' : bld.columns.map(quoteId).join(', '))
  s += '\nFROM ' + quoteId(bld.table)
  for (const j of bld.joins) {
    if (!j.table) continue
    s += '\n' + (j.type || 'LEFT JOIN') + ' ' + quoteId(j.table) + ' ON ' + (j.on || '1 = 1')
  }
  const ws = bld.wheres.filter((w) => w.field && String(w.value).trim() !== '')
  if (ws.length) {
    s += '\nWHERE ' + ws.map((w, i) => (i > 0 ? (w.logic || 'AND') + ' ' : '') + quoteId(w.field) + ' ' + (w.op === 'IN' ? 'IN (' + String(w.value) : (w.op === 'LIKE' ? "LIKE " + lit('%' + String(w.value).replace(/^%|%$/g, '') + '%') : w.op + ' ' + lit(w.value))) + (w.op === 'IN' ? ')' : '')).join(' ')
  }
  if (bld.orderBy) s += '\nORDER BY ' + quoteId(bld.orderBy) + ' ' + bld.orderDir
  if (bld.limit) s += '\nLIMIT ' + Number(bld.limit)
  return s + ';'
})

/* ---------- AI ---------- */
const ai = reactive({ prompt: '', loading: false, answer: '', model: '', configured: null })
async function loadAiConfig() {
  try { const c = await api.get('/api/ai/config'); ai.configured = !!c.hasKey; ai.model = c.model || '' } catch (e) { ai.configured = false }
}
async function askAi(preset) {
  if (preset) ai.prompt = preset.replace('{{sql}}', props.currentSql || '')
  if (!ai.prompt.trim()) return toast('请输入要问 AI 的内容', 'error')
  if (ai.configured === false) return toast('请先在 设置 → AI 助手 中配置接口地址和 API Key', 'info', 4000)
  ai.loading = true
  ai.answer = ''
  try {
    const res = await api.post('/api/ai/chat', { prompt: ai.prompt })
    ai.answer = res.content || ''
    ai.model = res.model || ai.model
  } catch (e) { toast(e.message, 'error', 7000) } finally { ai.loading = false }
}
function extractCode() {
  const m = /```(?:sql|mysql)?\s*([\s\S]*?)```/i.exec(ai.answer || '')
  return m ? m[1].trim() : (ai.answer || '')
}
onMounted(() => {
  loadTables().then(() => loadCols())
  loadAiConfig()
})
</script>

<template>
  <div class="modal-mask" @click.self="emit('close')">
    <div class="modal" style="width: 880px; max-height: 88vh">
      <div class="modal-head">
        <h3>SQL 助手与查询工具</h3>
        <button class="btn btn-ghost btn-sm" @click="emit('close')">✕</button>
      </div>
      <div class="map-tabs">
        <button v-for="t in TABS" :key="t.key" class="map-tab" :class="{ active: tab === t.key }" @click="tab = t.key">{{ t.label }}</button>
        <span class="flex1"></span>
        <span class="hint">{{ props.database || '未选择数据库' }}</span>
      </div>
      <div class="modal-body" style="min-height: 340px">
        <template v-if="tab === 'snippets'">
          <div class="smart-snip-grid">
            <div v-for="s in snippets" :key="s.name" class="smart-snip-card">
              <div class="smart-snip-head">
                <b>{{ s.name }}</b>
                <span class="flex1"></span>
                <button class="btn btn-primary btn-sm" @click="insertSql(s.sql)">插入</button>
                <button class="btn btn-ghost btn-sm" @click="copyText(s.sql, 'SQL')">复制</button>
                <button v-if="!s.builtin" class="btn btn-ghost btn-sm" @click="removeSnippet(s)">删除</button>
              </div>
              <pre class="smart-snip-sql mono">{{ s.sql }}</pre>
            </div>
          </div>
          <div class="smart-add-snip">
            <input v-model="newSnip.name" class="input" style="width: 180px; height: 30px" placeholder="片段名称" />
            <textarea v-model="newSnip.sql" class="map-textarea mono" style="height: 70px" spellcheck="false" placeholder="SQL 内容"></textarea>
            <button class="btn btn-primary btn-sm" @click="addSnippet">保存为片段</button>
          </div>
        </template>

        <template v-else-if="tab === 'builder'">
          <div class="map-row">
            <label>数据表</label>
            <div style="width: 220px"><DropSelect size="sm" mono :model-value="bld.table" :options="tableOptions" searchable @update:model-value="(v) => (bld.table = v)" /></div>
            <label class="map-check"><input type="checkbox" v-model="bld.all" /> 查询全部字段</label>
            <label>排序</label>
            <div style="width: 150px"><DropSelect size="sm" mono :model-value="bld.orderBy" :options="[{ label: '不排序', value: '' }, ...cols.map((c) => ({ label: c, value: c }))]" @update:model-value="(v) => (bld.orderBy = v)" /></div>
            <div class="seg"><button :class="{ on: bld.orderDir === 'DESC' }" @click="bld.orderDir = 'DESC'">DESC</button><button :class="{ on: bld.orderDir === 'ASC' }" @click="bld.orderDir = 'ASC'">ASC</button></div>
            <label>LIMIT</label>
            <input v-model.number="bld.limit" type="number" min="1" max="10000" class="input mono" style="width: 78px; height: 28px" />
          </div>
          <div v-if="!bld.all" class="map-row map-col">
            <label>选择字段</label>
            <div class="map-check-grid">
              <label v-for="c in cols" :key="c" class="map-check"><input type="checkbox" :value="c" v-model="bld.columns" /> {{ c }}</label>
            </div>
          </div>
          <div class="map-row map-col">
            <div class="map-row" style="padding: 0">
              <label>WHERE 条件</label>
              <button class="btn btn-sm" @click="addWhere">＋ 添加条件</button>
              <button class="btn btn-sm" @click="bld.joins.push({ type: 'LEFT JOIN', table: '', on: '' })">＋ 添加 JOIN</button>
            </div>
            <div v-for="(w, i) in bld.wheres" :key="'w' + i" class="map-row" style="padding: 2px 0">
              <span v-if="i > 0" class="seg"><button :class="{ on: (w.logic || 'AND') === 'AND' }" @click="w.logic = 'AND'">AND</button><button :class="{ on: w.logic === 'OR' }" @click="w.logic = 'OR'">OR</button></span>
              <div style="width: 160px"><DropSelect size="xs" mono :model-value="w.field" :options="cols" @update:model-value="(v) => (w.field = v)" /></div>
              <div style="width: 110px"><DropSelect size="xs" :model-value="w.op" :options="['=', '!=', '>', '>=', '<', '<=', 'LIKE', 'IN']" @update:model-value="(v) => (w.op = v)" /></div>
              <input v-model="w.value" class="input mono" style="flex: 1; height: 28px" :placeholder="w.op === 'IN' ? '多个值用逗号分隔，不需要引号' : '条件值'" />
              <button class="btn btn-ghost btn-sm" @click="bld.wheres.splice(i, 1)">×</button>
            </div>
            <div v-for="(j, i) in bld.joins" :key="'j' + i" class="map-row" style="padding: 2px 0">
              <div style="width: 130px"><DropSelect size="xs" :model-value="j.type" :options="['LEFT JOIN', 'INNER JOIN', 'RIGHT JOIN']" @update:model-value="(v) => (j.type = v)" /></div>
              <div style="width: 160px"><DropSelect size="xs" mono :model-value="j.table" :options="tableOptions" @update:model-value="(v) => (j.table = v)" /></div>
              <input v-model="j.on" class="input mono" style="flex: 1; height: 28px" placeholder="关联条件，如 b.id = a.b_id" />
              <button class="btn btn-ghost btn-sm" @click="bld.joins.splice(i, 1)">×</button>
            </div>
          </div>
          <pre class="map-pre" style="min-height: 100px">{{ builtSql || '-- 选择表后自动生成 SQL' }}</pre>
          <div class="map-row">
            <button class="btn btn-primary btn-sm" :disabled="!builtSql" @click="insertSql(builtSql)">插入到查询</button>
            <button class="btn btn-sm" :disabled="!builtSql" @click="copyText(builtSql, 'SQL')">复制 SQL</button>
          </div>
        </template>

        <template v-else>
          <div class="ai-tools">
            <button class="btn btn-sm" @click="askAi('请解释下面这段 SQL 的作用、关键步骤和潜在风险：\n{{sql}}')">解释当前 SQL</button>
            <button class="btn btn-sm" @click="askAi('请优化下面这段 SQL 的性能和可读性，说明优化点并给出改写后的 SQL：\n{{sql}}')">优化当前 SQL</button>
            <button class="btn btn-sm" @click="askAi('请检查下面这段 SQL 可能的语法错误、索引问题和风险：\n{{sql}}')">检查当前 SQL</button>
            <span class="flex1"></span>
            <span class="hint">{{ ai.configured === false ? '尚未配置 AI（设置 → AI 助手）' : '模型 ' + (ai.model || '-') }}</span>
          </div>
          <textarea v-model="ai.prompt" class="map-textarea" style="height: 90px" placeholder="描述你的问题，例如：根据订单表生成近 7 天每天订单量统计 SQL"></textarea>
          <div class="map-row">
            <button class="btn btn-primary btn-sm" :disabled="ai.loading" @click="askAi()">{{ ai.loading ? 'AI 思考中…' : '发送给 AI' }}</button>
          </div>
          <pre v-if="ai.answer" class="map-pre" style="min-height: 140px; white-space: pre-wrap">{{ ai.answer }}</pre>
          <div v-if="ai.answer" class="map-row">
            <button class="btn btn-primary btn-sm" @click="insertSql(extractCode())">插入生成 SQL / 内容</button>
            <button class="btn btn-sm" @click="copyText(ai.answer, 'AI 回复')">复制回复</button>
          </div>
        </template>
      </div>
    </div>
  </div>
</template>
