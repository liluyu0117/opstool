<script setup>
import { ref, computed, onMounted } from 'vue'
import DropSelect from './DropSelect.vue'
import { api } from '../api.js'
import { toast, fmtTtl, askConfirm } from '../ui.js'

const props = defineProps({ target: Object })
const emit = defineEmits(['navigate'])

const TYPE_CLASS = { string: 'emerald', hash: 'purple', list: 'cyan', set: 'amber', zset: 'red', stream: 'gray' }

const conns = ref([])
const connId = ref('')
const connected = ref(false)
const connecting = ref(false)
const info = ref(null)

const pattern = ref('*')
const cursor = ref('0')
const keys = ref([])
const finished = ref(false)
const loadingKeys = ref(false)

const selectedKey = ref('')
const detail = ref(null)
const loadingDetail = ref(false)
const editValue = ref('')
const saving = ref(false)

let scanSeq = 0

const redisList = computed(() => conns.value.filter((c) => c.type === 'REDIS'))
const activeConn = computed(() => redisList.value.find((c) => c.id === connId.value))
const connOptions = computed(() => redisList.value.map((c) => ({ label: `${c.name} — ${c.host}:${c.port} / db${c.database || 0}`, value: c.id })))

async function loadInfo() {
  info.value = await api.get(`/api/redis/info?connId=${encodeURIComponent(connId.value)}`)
}

async function connect() {
  if (!connId.value) return
  connecting.value = true
  connected.value = false
  info.value = null
  keys.value = []
  cursor.value = '0'
  finished.value = false
  selectedKey.value = ''
  detail.value = null
  scanSeq++
  try {
    await loadInfo()
    connected.value = true
    await scan(true)
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    connecting.value = false
  }
}

async function scan(reset = false) {
  if (!connId.value || !connected.value) return
  if (!reset && (finished.value || loadingKeys.value)) return
  if (reset) {
    cursor.value = '0'
    keys.value = []
    finished.value = false
    selectedKey.value = ''
    detail.value = null
  }
  const mySeq = ++scanSeq
  loadingKeys.value = true
  try {
    const res = await api.get(
      `/api/redis/scan?connId=${encodeURIComponent(connId.value)}&pattern=${encodeURIComponent(pattern.value || '*')}&cursor=${encodeURIComponent(cursor.value)}&limit=200`
    )
    if (mySeq !== scanSeq) return
    const seen = new Set(keys.value.map((k) => k.key))
    for (const item of res.keys || []) {
      if (!seen.has(item.key)) {
        keys.value.push(item)
        seen.add(item.key)
      }
    }
    cursor.value = res.cursor
    finished.value = res.finished
  } catch (e) {
    if (mySeq === scanSeq) toast(e.message, 'error', 5000)
  } finally {
    if (mySeq === scanSeq) loadingKeys.value = false
  }
}

async function selectKey(item) {
  const key = item.key
  selectedKey.value = key
  loadingDetail.value = true
  detail.value = null
  try {
    const res = await api.get(`/api/redis/key?connId=${encodeURIComponent(connId.value)}&key=${encodeURIComponent(key)}`)
    if (selectedKey.value !== key) return
    detail.value = res
    editValue.value = res.type === 'string' && res.value != null ? res.value : ''
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    loadingDetail.value = false
  }
}

function refreshDetail() {
  if (selectedKey.value) selectKey({ key: selectedKey.value })
}

async function saveString() {
  saving.value = true
  try {
    await api.post('/api/redis/string', {
      connId: connId.value,
      key: selectedKey.value,
      value: editValue.value
    })
    if (detail.value) {
      detail.value.value = editValue.value
      detail.value.size = new Blob([editValue.value]).size
    }
    toast('已保存', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    saving.value = false
  }
}

async function removeKey() {
  if (!selectedKey.value) return
  if (!(await askConfirm(`确定删除 key「${selectedKey.value}」吗？`, '删除 Key'))) return
  const key = selectedKey.value
  try {
    await api.post('/api/redis/delete', { connId: connId.value, key })
    toast('已删除', 'success')
    keys.value = keys.value.filter((k) => k.key !== key)
    selectedKey.value = ''
    detail.value = null
    await loadInfo().catch(() => {})
  } catch (e) {
    toast(e.message, 'error', 5000)
  }
}

onMounted(async () => {
  try {
    conns.value = await api.get('/api/connections')
  } catch (e) {
    toast(e.message, 'error')
  }
  const targetId = props.target?.connId
  const preferred = redisList.value.find((c) => c.id === targetId)
  if (preferred) connId.value = preferred.id
  else if (redisList.value.length) connId.value = redisList.value[0].id
  if (connId.value) await connect()
})
</script>

<template>
  <div class="view">
    <div v-if="!redisList.length" class="empty-state">
      <div class="empty-emoji">⚡</div>
      <h3>还没有 Redis 连接</h3>
      <p>在「连接管理」中添加 Redis 连接；如果需要通过跳板机访问内网 Redis，可以绑定一台 SSH 连接。</p>
      <button class="btn btn-primary" @click="emit('navigate', 'connections')">去新建连接</button>
    </div>

    <template v-else>
      <div class="toolbar">
        <div class="toolbar-left">
          <div style="width: 250px; flex-shrink: 0"><DropSelect v-model="connId" :options="connOptions" @change="connect" /></div>
          <span class="status-pill" :class="{ connected: connected, connecting: connecting }">
            <span class="dot" :class="connected ? 'ok' : connecting ? 'warn' : ''"></span>
            {{ connected ? '已连接' : connecting ? '连接中…' : '未连接' }}
          </span>
          <span v-if="activeConn?.sshTunnelId" class="tunnel-chip">⛓ {{ activeConn.sshTunnelName }}</span>
        </div>
        <div class="toolbar-right">
          <button class="btn btn-sm" :disabled="!connected" @click="loadInfo().catch((e) => toast(e.message, 'error'))">刷新信息</button>
          <button class="btn btn-sm" :disabled="connecting" @click="connect">重连</button>
        </div>
      </div>

      <div v-if="connected" class="stats-strip">
        <div class="stat-card">
          <div class="stat-label">版本</div>
          <div class="stat-value">{{ info?.redis_version || '-' }}</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">模式</div>
          <div class="stat-value">{{ info?.redis_mode || '-' }}</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">总键数</div>
          <div class="stat-value">{{ info?.total_keys ?? '-' }}</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">内存占用</div>
          <div class="stat-value">{{ info?.used_memory_human || '-' }}</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">连接客户端</div>
          <div class="stat-value">{{ info?.connected_clients || '-' }}</div>
        </div>
        <div class="stat-card">
          <div class="stat-label">运行天数</div>
          <div class="stat-value">{{ info?.uptime_in_days ?? '-' }}</div>
        </div>
      </div>

      <div v-if="connected" class="redis-layout">
        <aside class="keys-panel">
          <div class="keys-toolbar">
            <div class="row">
              <input
                class="input"
                v-model="pattern"
                placeholder="匹配模式，如 user:*"
                spellcheck="false"
                @keyup.enter="scan(true)"
              />
              <button class="btn btn-sm btn-primary" :disabled="loadingKeys" @click="scan(true)">扫描</button>
            </div>
          </div>
          <div class="keys-list">
            <button
              v-for="k in keys"
              :key="k.key"
              class="key-item"
              :class="{ active: selectedKey === k.key }"
              @click="selectKey(k)"
            >
              <span class="key-name" :title="k.key">{{ k.key }}</span>
              <span class="badge" :class="'badge-' + (TYPE_CLASS[k.type] || 'gray')">{{ k.type }}</span>
            </button>
            <div v-if="!keys.length && !loadingKeys" class="redis-placeholder">
              <div>没有匹配的 key</div>
              <div class="hint">尝试修改匹配模式或点击扫描</div>
            </div>
          </div>
          <div class="keys-foot">
            <span class="hint">已加载 {{ keys.length }} 个</span>
            <button v-if="!finished" class="btn btn-sm" :disabled="loadingKeys" @click="scan(false)">
              {{ loadingKeys ? '加载中…' : '加载更多' }}
            </button>
            <span v-else-if="keys.length" class="hint">已扫描完</span>
          </div>
        </aside>

        <section class="detail-panel">
          <template v-if="selectedKey">
            <div class="detail-head">
              <span class="detail-key" :title="selectedKey">{{ selectedKey }}</span>
              <span v-if="detail" class="badge" :class="'badge-' + (TYPE_CLASS[detail.type] || 'gray')">{{ detail.type }}</span>
              <button class="btn btn-sm" @click="refreshDetail">刷新</button>
              <button class="btn btn-sm btn-danger" @click="removeKey">删除</button>
            </div>

            <div v-if="detail && detail.exists" class="detail-sub">
              <span>TTL: <b>{{ fmtTtl(detail.ttl) }}</b></span>
              <span>大小: <b>{{ detail.size }}</b>{{ detail.type === 'string' ? ' 字节' : ' 项' }}</span>
            </div>

            <div class="detail-body">
              <div v-if="loadingDetail" class="redis-placeholder">加载中…</div>
              <div v-else-if="!detail" class="redis-placeholder">选择 key 查看内容</div>
              <div v-else-if="!detail.exists" class="redis-placeholder">键不存在或已过期</div>

              <div v-else-if="detail.type === 'string'" class="string-editor">
                <textarea v-model="editValue" spellcheck="false" placeholder="空字符串"></textarea>
                <div style="display: flex; justify-content: flex-end; gap: 8px">
                  <button class="btn btn-ghost btn-sm" @click="selectKey({ key: selectedKey })">重置</button>
                  <button class="btn btn-primary btn-sm" :disabled="saving" @click="saveString">
                    {{ saving ? '保存中…' : '保存' }}
                  </button>
                </div>
              </div>

              <table v-else-if="detail.type === 'hash'" class="kv-table">
                <thead><tr><th class="idx">#</th><th>Field</th><th>Value</th></tr></thead>
                <tbody>
                  <tr v-for="(row, i) in detail.value" :key="i">
                    <td class="idx">{{ i + 1 }}</td>
                    <td class="field">{{ row.field }}</td>
                    <td>{{ row.value }}</td>
                  </tr>
                </tbody>
              </table>

              <table v-else-if="detail.type === 'list'" class="kv-table">
                <thead><tr><th class="idx">#</th><th>Value</th></tr></thead>
                <tbody>
                  <tr v-for="(v, i) in detail.value" :key="i">
                    <td class="idx">{{ i }}</td>
                    <td>{{ v }}</td>
                  </tr>
                </tbody>
              </table>

              <table v-else-if="detail.type === 'set'" class="kv-table">
                <thead><tr><th class="idx">#</th><th>Member</th></tr></thead>
                <tbody>
                  <tr v-for="(v, i) in detail.value" :key="i">
                    <td class="idx">{{ i + 1 }}</td>
                    <td>{{ v }}</td>
                  </tr>
                </tbody>
              </table>

              <table v-else-if="detail.type === 'zset'" class="kv-table">
                <thead><tr><th class="idx">#</th><th>Member</th><th>Score</th></tr></thead>
                <tbody>
                  <tr v-for="(row, i) in detail.value" :key="i">
                    <td class="idx">{{ row.rank }}</td>
                    <td>{{ row.member }}</td>
                    <td>{{ row.score }}</td>
                  </tr>
                </tbody>
              </table>

              <div v-else class="redis-placeholder">暂不支持预览 {{ detail.type }} 类型</div>
            </div>
          </template>

          <div v-else class="redis-placeholder">
            <div style="font-size: 28px">🔑</div>
            <div>从左侧选择一个 key 查看详情</div>
            <div class="hint">使用 SCAN 游标遍历，避免阻塞 Redis</div>
          </div>
        </section>
      </div>

      <div v-else class="empty-state">
        <div class="empty-emoji">⚡</div>
        <h3>Redis 未连接</h3>
        <p>选择连接后点击「连接」，加载服务器信息与键列表。</p>
        <button class="btn btn-primary" :disabled="connecting" @click="connect">
          {{ connecting ? '连接中…' : '连接' }}
        </button>
      </div>
    </template>
  </div>
</template>
