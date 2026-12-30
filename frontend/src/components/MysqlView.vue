<script setup>
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import DropSelect from './DropSelect.vue'
import { EditorView, keymap } from '@codemirror/view'
import { basicSetup } from 'codemirror'
import { sql, MySQL } from '@codemirror/lang-sql'
import { oneDark } from '@codemirror/theme-one-dark'
import { api } from '../api.js'
import { toast } from '../ui.js'

const props = defineProps({ target: Object })
const emit = defineEmits(['navigate'])

const DEFAULT_SQL = '-- 在左侧选择数据库和数据表，或直接输入 SQL\n-- Ctrl / Cmd + Enter 执行\nSELECT VERSION();'

const conns = ref([])
const connId = ref('')
const connected = ref(false)
const connecting = ref(false)
const databases = ref([])
const activeDb = ref('')
const tables = ref([])
const loadingTables = ref(false)
const result = ref(null)
const error = ref('')
const running = ref(false)

const editorHost = ref(null)
const sqlText = ref(DEFAULT_SQL)
let editorView = null

const mysqlList = computed(() => conns.value.filter((c) => c.type === 'MYSQL'))
const activeConn = computed(() => mysqlList.value.find((c) => c.id === connId.value))
const connOptions = computed(() => mysqlList.value.map((c) => ({ label: `${c.name} — ${c.host}:${c.port}`, value: c.id })))

function initEditor() {
  if (!editorHost.value || editorView) return
  editorView = new EditorView({
    parent: editorHost.value,
    doc: sqlText.value,
    extensions: [
      basicSetup,
      sql({ dialect: MySQL }),
      oneDark,
      EditorView.theme({
        '&': { backgroundColor: 'transparent', height: '100%' },
        '.cm-gutters': { backgroundColor: 'rgba(10, 15, 23, 0.7)', borderRight: '1px solid #18202d' },
        '.cm-activeLine': { backgroundColor: 'rgba(255, 255, 255, 0.03)' },
        '.cm-activeLineGutter': { backgroundColor: 'rgba(255, 255, 255, 0.03)' }
      }),
      keymap.of([
        {
          key: 'Mod-Enter',
          run: () => {
            runQuery()
            return true
          }
        }
      ]),
      EditorView.updateListener.of((update) => {
        if (update.docChanged) {
          sqlText.value = update.state.doc.toString()
        }
      })
    ]
  })
}

function setEditor(text) {
  sqlText.value = text
  if (editorView) {
    editorView.dispatch({
      changes: { from: 0, to: editorView.state.doc.length, insert: text }
    })
    editorView.focus()
  }
}

function resetSession() {
  connected.value = false
  databases.value = []
  activeDb.value = ''
  tables.value = []
  result.value = null
  error.value = ''
}

async function connect() {
  if (!connId.value) return
  resetSession()
  connecting.value = true
  try {
    const dbs = await api.get(`/api/mysql/databases?connId=${encodeURIComponent(connId.value)}`)
    databases.value = dbs
    connected.value = true
    const def = activeConn.value?.database
    if (def && dbs.some((d) => d.name === def)) {
      activeDb.value = def
      await loadTables()
    } else {
      toast('连接成功，请选择左侧数据库', 'success')
    }
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    connecting.value = false
  }
}

function onConnChange() {
  connect()
}

async function selectDb(name) {
  activeDb.value = name
  await loadTables()
}

async function loadTables() {
  tables.value = []
  if (!activeDb.value) return
  loadingTables.value = true
  try {
    tables.value = await api.get(
      `/api/mysql/tables?connId=${encodeURIComponent(connId.value)}&database=${encodeURIComponent(activeDb.value)}`
    )
  } catch (e) {
    toast(e.message, 'error')
  } finally {
    loadingTables.value = false
  }
}

function onTableClick(t) {
  setEditor(`SELECT * FROM \`${t.name.replace(/`/g, '``')}\` LIMIT 100;`)
  runQuery()
}

async function runQuery() {
  if (!connId.value || !connected.value) {
    toast('请先连接 MySQL', 'info')
    return
  }
  if (running.value) return
  const text = sqlText.value.trim()
  if (!text) {
    toast('SQL 不能为空', 'info')
    return
  }
  running.value = true
  error.value = ''
  try {
    const res = await api.post('/api/mysql/query', {
      connId: connId.value,
      database: activeDb.value || '',
      sql: text
    })
    result.value = res
    if (res.kind === 'update') {
      toast(`执行成功，影响 ${res.updateCount} 行`, 'success')
    }
  } catch (e) {
    result.value = null
    error.value = e.message
  } finally {
    running.value = false
  }
}

function exportCsv() {
  if (!result.value || result.value.kind !== 'rows' || !result.value.rows.length) return
  const esc = (v) => {
    if (v === null || v === undefined) return ''
    const s = String(v)
    return /[",\r\n]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s
  }
  const lines = [result.value.columns.map((c) => esc(c.label)).join(',')]
  for (const row of result.value.rows) {
    lines.push(row.map(esc).join(','))
  }
  const blob = new Blob(['\ufeff' + lines.join('\r\n')], { type: 'text/csv;charset=utf-8;' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = 'query-result.csv'
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
  toast('已导出 CSV', 'success')
}

onMounted(async () => {
  try {
    conns.value = await api.get('/api/connections')
  } catch (e) {
    toast(e.message, 'error')
  }
  const targetId = props.target?.connId
  const preferred = mysqlList.value.find((c) => c.id === targetId)
  if (preferred) connId.value = preferred.id
  else if (mysqlList.value.length) connId.value = mysqlList.value[0].id
  await nextTick()
  initEditor()
  if (connId.value) await connect()
})

onBeforeUnmount(() => {
  if (editorView) {
    editorView.destroy()
    editorView = null
  }
})
</script>

<template>
  <div class="view">
    <div v-if="!mysqlList.length" class="empty-state">
      <div class="empty-emoji">🗄️</div>
      <h3>还没有 MySQL 连接</h3>
      <p>在「连接管理」中添加 MySQL 连接；如果数据库在内网，可以绑定一台 SSH 跳板机自动建立隧道。</p>
      <button class="btn btn-primary" @click="emit('navigate', 'connections')">去新建连接</button>
    </div>

    <template v-else>
      <div class="toolbar">
        <div class="toolbar-left">
          <div style="width: 250px; flex-shrink: 0"><DropSelect v-model="connId" :options="connOptions" @change="onConnChange" /></div>
          <span class="status-pill" :class="{ connected: connected, connecting: connecting }">
            <span class="dot" :class="connected ? 'ok' : connecting ? 'warn' : ''"></span>
            {{ connected ? '已连接' : connecting ? '连接中…' : '未连接' }}
          </span>
          <span v-if="activeDb" class="badge badge-amber">当前库: {{ activeDb }}</span>
          <span v-if="activeConn?.sshTunnelId" class="tunnel-chip">⛓ {{ activeConn.sshTunnelName }}</span>
        </div>
        <div class="toolbar-right">
          <span class="hint"><span class="kbd">Ctrl</span> + <span class="kbd">Enter</span> 执行</span>
          <button class="btn btn-primary btn-sm" :class="{ loading: running }" :disabled="running || !connected" @click="runQuery">
            <span v-if="running" class="spin sm on-accent"></span><span v-else>▶</span>
            {{ running ? '执行中…' : '运行' }}
          </button>
        </div>
      </div>

      <div class="workbench">
        <aside class="wb-side">
          <div class="side-section db-section">
            <div class="side-title">数据库 <span class="count">{{ databases.length }}</span></div>
            <div class="side-scroll">
              <button
                v-for="d in databases"
                :key="d.name"
                class="db-item"
                :class="{ active: d.name === activeDb }"
                @click="selectDb(d.name)"
                :title="d.name"
              >🗄 {{ d.name }}</button>
              <div v-if="!databases.length" class="hint" style="padding: 8px 10px">
                {{ connected ? '暂无数据库' : '连接后显示' }}
              </div>
            </div>
          </div>
          <div class="side-section table-section">
            <div class="side-title">表 <span class="count">{{ tables.length }}</span></div>
            <div class="side-scroll">
              <button
                v-for="t in tables"
                :key="t.name"
                class="table-item"
                :class="{ view: t.type === 'VIEW' }"
                :title="(t.comment || t.name) + ' · 点击查询前 100 行'"
                @click="onTableClick(t)"
              >
                <span class="t-name">{{ t.type === 'VIEW' ? '👁' : '▦' }} {{ t.name }}</span>
                <span class="t-rows">{{ t.rows ?? '' }}</span>
              </button>
              <div v-if="loadingTables" class="loading-inline" style="padding: 8px 10px"><span class="spin sm"></span><span>加载中…</span></div>
              <div v-else-if="activeDb && !tables.length" class="hint" style="padding: 8px 10px">无数据表</div>
              <div v-else-if="!activeDb" class="hint" style="padding: 8px 10px">选择数据库后显示</div>
            </div>
          </div>
        </aside>

        <div class="wb-main">
          <div class="editor-panel">
            <div class="panel-head">
              <span class="panel-title">SQL 编辑器</span>
              <span v-if="activeDb" class="badge badge-gray">{{ activeDb }}</span>
              <span class="spacer"></span>
              <button class="btn btn-ghost btn-sm" @click="setEditor('')">清空</button>
            </div>
            <div ref="editorHost" class="editor-host"></div>
          </div>

          <div class="result-panel">
            <div v-if="running" class="exec-overlay">
              <div class="exec-card">
                <span class="spin lg"></span>
                <div class="exec-text">
                  <strong>正在执行 SQL…</strong>
                  <span class="hint">请稍候</span>
                  <div class="exec-progress"><i></i></div>
                </div>
              </div>
            </div>
            <div class="panel-head">
              <span class="panel-title">执行结果</span>
              <template v-if="result && result.kind === 'rows'">
                <span class="result-meta">
                  {{ result.rows.length }} 行 · {{ result.elapsedMs }} ms{{ result.truncated ? ' · 已截断（最多 500 行）' : '' }}
                </span>
              </template>
              <template v-else-if="result && result.kind === 'update'">
                <span class="result-meta">影响 {{ result.updateCount }} 行 · {{ result.elapsedMs }} ms</span>
              </template>
              <span class="spacer"></span>
              <button
                v-if="result && result.kind === 'rows' && result.rows.length"
                class="btn btn-ghost btn-sm"
                @click="exportCsv"
              >导出 CSV</button>
            </div>
            <div class="result-body">
              <div v-if="error" class="err-box">{{ error }}</div>
              <div v-else-if="!result" class="result-empty">
                运行 SQL 后在此查看结果 · 点击左侧表名可快速查询前 100 行
              </div>
              <div v-else-if="result.kind === 'update'" class="update-ok">
                ✓ 执行成功，影响 {{ result.updateCount }} 行，耗时 {{ result.elapsedMs }} ms
              </div>
              <template v-else>
                <table v-if="result.rows.length" class="data-table">
                  <thead>
                    <tr>
                      <th class="row-idx">#</th>
                      <th v-for="(c, i) in result.columns" :key="i">
                        {{ c.label }}<span class="col-type">{{ c.type }}</span>
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr v-for="(row, ri) in result.rows" :key="ri">
                      <td class="row-idx">{{ ri + 1 }}</td>
                      <td v-for="(v, ci) in row" :key="ci" :title="v ?? ''">
                        <span v-if="v === null" class="null-cell">NULL</span>
                        <template v-else>{{ v }}</template>
                      </td>
                    </tr>
                  </tbody>
                </table>
                <div v-else class="result-empty">查询成功，返回 0 行</div>
              </template>
            </div>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>
