<script setup>
import { ref, reactive, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { api } from '../api.js'
import { store, findConn } from '../store.js'
import { toast, askText, askConfirm, copyText, fmtTime } from '../ui.js'
import Icon from './Icon.vue'
import DropSelect from './DropSelect.vue'
import { sqlLib, findScript, newSqlScript, saveScript, deleteScript, recordExecution, openInQuery } from '../sqlLib.js'

const draft = reactive({ id: '', name: '', description: '', category: '', tagsText: '', sql: '' })
const showVersions = ref(false)
const varModal = ref(null) // { vars: { name: value } }
const runResult = ref(null) // { ok, kind, summary, error, columns, rows, elapsedMs }
const running = ref(false)
// target connection / database selected in the toolbar (like the query tab toolbar), remembered per script
const targetConnId = ref('')
const targetDb = ref('')
const dbs = ref([])
const loadingDbs = ref(false)

const current = computed(() => findScript(sqlLib.activeId))

function syncDraft(s) {
  draft.id = s ? s.id : ''
  draft.name = s ? (s.name || '') : ''
  draft.description = s ? (s.description || '') : ''
  draft.category = s ? (s.category || '') : ''
  draft.tagsText = s ? (s.tags || []).join(', ') : ''
  draft.sql = s ? (s.sql || '') : ''
}

// ---------- 未保存草稿自动保存（切换脚本 / 重开页面后恢复） ----------
const DRAFT_PREFIX = 'ops_sqllib_draft_'
let draftTimer = null
function draftStorageKey(id) { return DRAFT_PREFIX + id }
function readLocalDraft(id) {
  if (!id) return null
  try {
    const d = JSON.parse(localStorage.getItem(draftStorageKey(id)) || 'null')
    return d && typeof d === 'object' ? d : null
  } catch (e) { return null }
}
function clearLocalDraft(id) {
  if (!id) return
  try { localStorage.removeItem(draftStorageKey(id)) } catch (e) { /* ignore */ }
}
function draftMatchesScript(d) {
  const s = findScript(d.id)
  if (!s) return true
  return d.name === (s.name || '') &&
    d.description === (s.description || '') &&
    d.category === (s.category || '') &&
    d.tagsText === (s.tags || []).join(', ') &&
    d.sql === (s.sql || '')
}
function persistLocalDraft() {
  if (!draft.id) return
  if (draftMatchesScript(draft)) {
    clearLocalDraft(draft.id)
    return
  }
  try {
    localStorage.setItem(draftStorageKey(draft.id), JSON.stringify({
      name: draft.name, description: draft.description, category: draft.category,
      tagsText: draft.tagsText, sql: draft.sql, at: Date.now()
    }))
  } catch (e) { /* quota */ }
}
function applyRemoteDraft(id) {
  const local = readLocalDraft(id)
  if (!local) return false
  const saved = findScript(id)
  if (!saved) return false
  const diff = local.name !== (saved.name || '') || local.description !== (saved.description || '') ||
    local.category !== (saved.category || '') || local.tagsText !== (saved.tags || []).join(', ') ||
    local.sql !== (saved.sql || '')
  if (!diff) {
    clearLocalDraft(id)
    return false
  }
  draft.name = String(local.name || '')
  draft.description = String(local.description || '')
  draft.category = String(local.category || '')
  draft.tagsText = String(local.tagsText || '')
  draft.sql = String(local.sql || '')
  return true
}

watch(draft, () => {
  if (!draft.id) return
  if (draftTimer) clearTimeout(draftTimer)
  draftTimer = setTimeout(() => {
    draftTimer = null
    persistLocalDraft()
  }, 300)
}, { deep: true })

watch(() => [sqlLib.activeId, sqlLib.loaded], ([id, loaded], [oldId, oldLoaded]) => {
  const idChanged = id !== oldId
  if (idChanged) {
    if (oldId && draft.id === oldId) {
      if (draftTimer) { clearTimeout(draftTimer); draftTimer = null }
      persistLocalDraft()
    }
    showVersions.value = false
    varModal.value = null
    runResult.value = null
  }
  // restored activeId on startup: wait until the script list is loaded before syncing the editor
  if (id && !loaded) return
  if (!idChanged && oldLoaded === loaded) return
  syncDraft(findScript(id))
  const restored = applyRemoteDraft(id)
  if (restored) toast('已恢复该脚本上次未保存的草稿', 'info', 2600)
  loadTargetForScript(id)
}, { immediate: true })

function onSqlLibKeydown(e) {
  if (store.page !== 'dev' || store.devLeftTab !== 'sql') return
  const mod = e.ctrlKey || e.metaKey
  if (mod && !e.altKey && !e.shiftKey && (e.key === 's' || e.key === 'S')) {
    e.preventDefault()
    if (draft.id && dirty.value) saveDraft()
  }
}
onMounted(() => window.addEventListener('keydown', onSqlLibKeydown))
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onSqlLibKeydown)
  if (draftTimer) { clearTimeout(draftTimer); draftTimer = null }
  persistLocalDraft()
})

const dirty = computed(() => {
  const s = current.value
  if (!s) return false
  return draft.name !== (s.name || '') ||
    draft.description !== (s.description || '') ||
    draft.category !== (s.category || '') ||
    draft.tagsText !== (s.tags || []).join(', ') ||
    draft.sql !== (s.sql || '')
})

const vars = computed(() => {
  const names = []
  const re = /\{\{\s*([A-Za-z0-9_\u4e00-\u9fa5.-]+)\s*\}\}/g
  let m
  while ((m = re.exec(draft.sql || ''))) {
    if (!names.includes(m[1])) names.push(m[1])
  }
  return names
})

function stripSqlComments(sql) {
  return (sql || '').replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/--[^\n\r]*/g, ' ').replace(/#[^\n\r]*/g, ' ')
}

const sqlRisk = computed(() => {
  const raw = stripSqlComments(draft.sql || '').trim()
  if (!raw) return { level: 'none', text: '' }
  const stmts = raw.split(';').map((s) => s.trim()).filter(Boolean)
  const writeRe = /^(update|delete|insert|replace|alter|drop|truncate|create|rename|grant|revoke|call|load)\b/i
  const write = stmts.some((s) => writeRe.test(s))
  const noWhere = stmts.some((s) => /^(update|delete)\b/i.test(s) && !/\bwhere\b/i.test(s))
  const hard = stmts.some((s) => /^(drop|truncate)\b/i.test(s))
  if (noWhere) return { level: 'high', text: '高风险：UPDATE / DELETE 缺少 WHERE 条件' }
  if (hard) return { level: 'high', text: '高风险：包含 DROP / TRUNCATE' }
  if (write) return { level: 'mid', text: '写操作：将在目标数据库上修改数据或结构' }
  return { level: 'low', text: '只读查询' }
})

function categoryOptions() {
  const opts = sqlLib.categories.map((c) => ({ label: c, value: c }))
  opts.push({ label: '＋ 新建分类…', value: '__new__' })
  return opts
}

async function onPickCategory(v) {
  if (v === '__new__') {
    const name = await askText('新建分类', '', '分类名称，如 发布检查')
    const t = String(name || '').trim()
    if (t) {
      if (!sqlLib.categories.includes(t)) sqlLib.categories.push(t)
      draft.category = t
    }
    return
  }
  draft.category = v
}

async function saveDraft() {
  if (!draft.id) return
  if (!draft.name.trim()) {
    toast('请输入脚本名称', 'info')
    return
  }
  const tags = draft.tagsText.split(/[,，\s]+/).map((x) => x.trim()).filter(Boolean)
  try {
    const s = await saveScript(draft.id, { name: draft.name.trim(), description: draft.description, category: draft.category || '未分类', tags, sql: draft.sql })
    clearLocalDraft(draft.id)
    syncDraft(s)
    toast('已保存到 SQL 库', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

async function removeDraft() {
  if (!draft.id) return
  if (!(await askConfirm(`确定删除 SQL 脚本「${draft.name || '未命名 SQL'}」吗？`, '删除脚本'))) return
  try {
    const removedId = draft.id
    await deleteScript(removedId)
    clearLocalDraft(removedId)
    toast('已删除脚本', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

function restoreVersion(v) {
  draft.sql = v.sql || ''
  showVersions.value = false
  toast('已载入历史版本 v' + v.version + ' 到编辑器，点击「保存」后生效', 'info')
}

// ---------- target connection / database selectors in the toolbar (like a query tab) ----------
const mysqlConns = computed(() => (store.connections || []).filter((c) => c.type === 'MYSQL'))
const connOptions = computed(() => mysqlConns.value.map((c) => ({ label: c.name + '  (' + c.host + ':' + c.port + ')', value: c.id })))
const dbOptions = computed(() => (dbs.value || []).map((d) => ({ label: d, value: d })))
const connLabel = computed(() => {
  const c = findConn(targetConnId.value)
  return (c ? c.name : '未选择连接') + ' / ' + (targetDb.value || '未选择数据库')
})

function targetKey(id) {
  return 'ops_sqllib_target_' + id
}

function saveTarget() {
  if (!draft.id) return
  try {
    localStorage.setItem(targetKey(draft.id), JSON.stringify({ connId: targetConnId.value, db: targetDb.value }))
  } catch (e) { /* ignore */ }
}

async function loadScriptDbs(connId, preferDb) {
  loadingDbs.value = true
  dbs.value = []
  try {
    const res = await api.get(`/api/mysql/databases?connId=${encodeURIComponent(connId)}`)
    if (targetConnId.value !== connId) return
    dbs.value = (res || []).map((x) => x.name)
    if (preferDb && dbs.value.includes(preferDb)) targetDb.value = preferDb
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    if (targetConnId.value === connId) loadingDbs.value = false
  }
}

async function loadTargetForScript(id) {
  targetConnId.value = ''
  targetDb.value = ''
  dbs.value = []
  loadingDbs.value = false
  if (!id) return
  let saved = null
  try {
    saved = JSON.parse(localStorage.getItem(targetKey(id)) || 'null')
  } catch (e) {
    saved = null
  }
  if (!saved || !saved.connId) return
  if (!mysqlConns.value.some((c) => c.id === saved.connId)) return
  targetConnId.value = saved.connId
  await loadScriptDbs(saved.connId, saved.db || '')
}

function onConnPick(connId) {
  targetConnId.value = connId
  targetDb.value = ''
  dbs.value = []
  saveTarget()
  if (connId) loadScriptDbs(connId, '')
}

function onDbPick(db) {
  targetDb.value = db
  saveTarget()
}

// ---------- run ----------
function startRun() {
  if (!draft.id || running.value) return
  if (!targetConnId.value || !targetDb.value) {
    toast('请选择连接或数据库', 'info')
    return
  }
  if (vars.value.length) {
    const m = {}
    for (const v of vars.value) m[v] = ''
    varModal.value = { vars: m }
    return
  }
  executeNow(null)
}

async function executeFromVarModal() {
  const m = varModal.value
  if (!m) return
  const vals = { ...m.vars }
  varModal.value = null
  await executeNow(vals)
}

async function executeNow(vals) {
  if (running.value || !draft.id) return
  const connId = targetConnId.value
  const db = targetDb.value
  if (!connId || !db) {
    toast('请选择连接或数据库', 'info')
    return
  }
  const conn = findConn(connId)
  if (sqlRisk.value.level === 'high' || sqlRisk.value.level === 'mid') {
    const ok = await askConfirm(`即将在「${conn ? conn.name : ''} / ${db}」执行 SQL。\n\n${sqlRisk.value.text}\n\n确定继续执行吗？`, '确认执行')
    if (!ok) return
  }
  let sql = draft.sql || ''
  for (const v of vars.value) {
    const val = vals ? (vals[v] ?? '') : ''
    const esc = v.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
    sql = sql.replace(new RegExp('\\{\\{\\s*' + esc + '\\s*\\}\\}', 'g'), val)
  }
  running.value = true
  runResult.value = null
  let rec = null
  try {
    const res = await api.post('/api/mysql/query', { connId, database: db, sql, source: 'SQL 库' })
    const summary = res.kind === 'rows'
      ? `查询成功：返回 ${res.rows.length} 条记录` + (res.truncated ? '（已截断）' : '')
      : `执行成功：影响 ${res.updateCount} 行`
    runResult.value = {
      ok: true, kind: res.kind, columns: res.columns || [], rows: res.rows || [],
      updateCount: res.updateCount, elapsedMs: res.elapsedMs || 0, summary
    }
    rec = { connId, connName: conn ? conn.name : '', host: conn ? conn.host + ':' + conn.port : '', db, elapsedMs: res.elapsedMs || 0, success: true, summary, error: '' }
    toast(summary, 'success')
  } catch (e) {
    const msg = e.message || '执行失败'
    runResult.value = { ok: false, error: msg }
    rec = { connId, connName: conn ? conn.name : '', host: conn ? conn.host + ':' + conn.port : '', db, elapsedMs: 0, success: false, summary: '', error: msg }
    toast('执行失败：' + msg, 'error', 5000)
  } finally {
    running.value = false
    if (rec) recordExecution(draft.id, rec)
  }
}

function openInQueryNow() {
  if (!draft.id) return
  if (!targetConnId.value || !targetDb.value) {
    toast('请选择连接或数据库', 'info')
    return
  }
  openInQuery(targetConnId.value, targetDb.value, draft.sql, draft.name || 'SQL 库', draft.id)
  toast('已在查询页签中打开', 'success')
}
</script>

<template>
  <div class="sqlw-root">
    <div v-if="!current" class="ws-empty">
      <div class="we-icon">⌗</div>
      <h3>SQL 库</h3>
      <p>存放上线前执行、取数等复用 SQL，不绑定连接与数据库；在编辑区上方选择连接和库后可直接运行</p>
      <button class="btn btn-primary btn-sm" @click="newSqlScript">＋ 新建脚本</button>
    </div>

    <div v-else class="sqlw">
      <div class="sqlw-head">
        <input v-model.trim="draft.name" class="input sqlw-name" placeholder="脚本名称，如 上线前-修正订单状态" />
        <span class="sqlw-cat">
          <DropSelect size="sm" :model-value="draft.category" :options="categoryOptions()" placeholder="选择分类" @update:model-value="onPickCategory" />
        </span>
        <input v-model="draft.tagsText" class="input sqlw-tags" placeholder="标签，逗号分隔" />
        <span class="flex1"></span>
        <span v-if="current.version" class="hint" title="当前版本号">v{{ current.version }}</span>
        <button class="btn btn-primary btn-sm" :disabled="!dirty" @click="saveDraft"><Icon name="save" :size="13" /><span>保存</span></button>
      </div>
      <div class="sqlw-desc-row">
        <input v-model="draft.description" class="input sqlw-desc" placeholder="描述 / 使用说明（可选）" />
      </div>

      <div class="sqlw-bar">
        <button class="btn btn-primary btn-sm" :class="{ loading: running }" :disabled="running" @click="startRun"><span v-if="running" class="spin sm on-accent"></span><Icon v-else name="play" :size="12" /><span>{{ running ? '执行中…' : '运行' }}</span></button>
        <button class="btn btn-sm" :disabled="running" @click="openInQueryNow">在查询中打开</button>
        <button class="btn btn-sm" @click="copyText(draft.sql || '', 'SQL')"><Icon name="copy" :size="12" /><span>复制</span></button>
        <button class="btn btn-sm" :disabled="!(current.versions || []).length" @click="showVersions = true">版本历史{{ (current.versions || []).length ? ' (' + current.versions.length + ')' : '' }}</button>
        <span class="flex1"></span>
        <span class="sqlw-sel" title="目标连接">
          <DropSelect size="sm" :model-value="targetConnId" :options="connOptions" placeholder="选择连接" @update:model-value="onConnPick" />
        </span>
        <span class="sqlw-sel sqlw-sel-db" title="目标数据库">
          <DropSelect size="sm" mono :model-value="targetDb" :options="dbOptions" :placeholder="loadingDbs ? '加载中…' : '选择数据库'" @update:model-value="onDbPick" />
        </span>
        <button class="btn btn-sm btn-danger" @click="removeDraft"><Icon name="trash" :size="12" /><span>删除</span></button>
      </div>

      <div class="sqlw-meta-row">
        <span v-if="sqlRisk.level !== 'none'" class="sql-risk" :class="'risk-' + sqlRisk.level">{{ sqlRisk.text }}</span>
        <template v-if="vars.length">
          <span class="hint">变量：</span>
          <span v-for="v in vars" :key="v" class="sql-var-chip" title="运行时填写">&#123;&#123; {{ v }} &#125;&#125;</span>
        </template>
        <span v-if="dirty" class="sqlw-dirty">● 有未保存的修改（草稿已自动保存）</span>
      </div>

      <div class="sqlw-editor-wrap">
        <div v-if="running" class="exec-overlay passive">
          <div class="exec-card">
            <span class="spin lg"></span>
            <div class="exec-text">
              <strong>正在执行 SQL…</strong>
              <span class="hint">{{ connLabel }}</span>
              <div class="exec-progress"><i></i></div>
            </div>
          </div>
        </div>
        <textarea
          v-model="draft.sql"
          class="sqlw-editor"
          spellcheck="false"
          wrap="off"
          placeholder="-- 在这里编写 SQL，例如：&#10;-- SELECT * FROM t_order WHERE status = 'paid' LIMIT 100;&#10;-- 支持 {{变量}} 占位符，运行前会提示填写"
        ></textarea>
      </div>

      <div v-if="runResult" class="sqlw-result-panel" :class="{ fail: !runResult.ok }">
        <div class="sqlw-result-head">
          <span v-if="runResult.ok" class="sqlw-run-sum">✓ {{ runResult.summary }} · {{ runResult.elapsedMs }} ms</span>
          <span v-else class="sqlw-run-err">✕ {{ runResult.error }}</span>
          <span class="flex1"></span>
          <button class="btn btn-ghost btn-sm icon-only" title="关闭结果" @click="runResult = null">✕</button>
        </div>
        <div v-if="runResult.ok && runResult.kind === 'rows'" class="sqlw-run-table-wrap">
          <table class="data-table">
            <thead><tr><th class="row-idx">#</th><th v-for="(c, ci) in runResult.columns" :key="ci">{{ c.label }}</th></tr></thead>
            <tbody>
              <tr v-for="(r, ri) in runResult.rows.slice(0, 200)" :key="ri">
                <td class="row-idx">{{ ri + 1 }}</td>
                <td v-for="(v, ci) in r" :key="ci"><span v-if="v === null" class="null-cell">NULL</span><template v-else>{{ v }}</template></td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <div class="sqlw-history">
        <div class="sqlw-sec-title">执行记录 <span class="hint">· 最近 {{ (current.executions || []).length }} 条</span></div>
        <div v-if="!(current.executions || []).length" class="sqlw-history-empty">还没有执行记录：在工具栏选择连接和数据库后点击「运行」</div>
        <div v-for="(ex, i) in (current.executions || []).slice(0, 10)" :key="i" class="sqlw-ex" :class="{ fail: !ex.success }">
          <span class="sqlw-ex-ico">{{ ex.success ? '✓' : '✕' }}</span>
          <span class="sqlw-ex-time">{{ fmtTime(ex.at) }}</span>
          <span class="sqlw-ex-target">{{ ex.connName || ex.host }} / {{ ex.db }}</span>
          <span class="sqlw-ex-sum">{{ ex.success ? (ex.summary + ' · ' + ex.elapsedMs + ' ms') : ex.error }}</span>
        </div>
      </div>
    </div>

    <!-- 版本历史 -->
    <div v-if="showVersions" class="modal-mask" @click.self="showVersions = false">
      <div class="modal" style="width: 660px">
        <div class="modal-head">
          <h3>版本历史 · {{ draft.name }}</h3>
          <button class="btn btn-ghost btn-sm" @click="showVersions = false">✕</button>
        </div>
        <div class="modal-body" style="gap: 8px; max-height: 460px; overflow: auto">
          <div v-if="!(current.versions || []).length" class="lp-empty">暂无可恢复的历史版本（修改 SQL 并保存后会保留旧版本）</div>
          <div v-for="(v, i) in (current.versions || [])" :key="i" class="sqlw-ver">
            <div class="sqlw-ver-head">
              <b>v{{ v.version }}</b><span class="hint">{{ fmtTime(v.updatedAt) }}</span>
              <span class="flex1"></span>
              <button class="btn btn-sm" @click="restoreVersion(v)">载入此版本</button>
            </div>
            <pre class="sqlw-ver-sql">{{ v.sql }}</pre>
          </div>
        </div>
        <div class="modal-foot"><button class="btn" @click="showVersions = false">关闭</button></div>
      </div>
    </div>

    <!-- 填写变量 -->
    <div v-if="varModal" class="modal-mask" @click.self="varModal = null">
      <div class="modal" style="width: 560px">
        <div class="modal-head">
          <h3>填写变量 · {{ draft.name }}</h3>
          <button class="btn btn-ghost btn-sm" @click="varModal = null">✕</button>
        </div>
        <div class="modal-body" style="gap: 10px">
          <div class="sqlw-vars-title">目标：{{ connLabel }} · 变量按原文替换，字符串请自行加引号</div>
          <div v-for="v in vars" :key="v" class="rd-form-row">
            <label class="mono" style="width: auto; max-width: 160px; overflow: hidden; text-overflow: ellipsis">&#123;&#123; {{ v }} &#125;&#125;</label>
            <input class="input mono" v-model="varModal.vars[v]" :placeholder="'请输入 ' + v + ' 的值'" @keydown.enter.prevent="executeFromVarModal" />
          </div>
          <div v-if="sqlRisk.level === 'mid' || sqlRisk.level === 'high'" class="sqlw-risk-warn" :class="'risk-' + sqlRisk.level">
            ⚠ {{ sqlRisk.text }}，执行前会再次确认
          </div>
        </div>
        <div class="modal-foot">
          <button class="btn" @click="varModal = null">取消</button>
          <button class="btn btn-primary" :disabled="running" @click="executeFromVarModal">{{ sqlRisk.level === 'high' ? '仍然执行' : '执行' }}</button>
        </div>
      </div>
    </div>
  </div>
</template>
