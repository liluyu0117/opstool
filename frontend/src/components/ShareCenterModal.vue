<script setup>
import { ref, computed, onMounted } from 'vue'
import { api } from '../api.js'
import { store, closeModal, loadConnections, openConn } from '../store.js'
import { toast, copyText, fmtTime, TYPE_META, askConfirm } from '../ui.js'

const props = defineProps({ initialTab: { type: String, default: 'mine' } })
const tab = ref(props.initialTab || 'mine')
const data = ref({ mine: [], imported: [] })
const loading = ref(false)
const code = ref('')
const importing = ref(false)

const activeMine = computed(() => (data.value.mine || []).filter((r) => !r.revoked))

async function load() {
  loading.value = true
  try {
    data.value = await api.get('/api/shares')
  } catch (e) {
    toast(e.message, 'error')
  } finally {
    loading.value = false
  }
}

async function revoke(r) {
  if (!(await askConfirm(`确定撤销对「${r.name}」的分享吗？`, '撤销分享'))) return
  try {
    await api.del(`/api/shares/${r.id}`)
    toast('已撤销分享', 'success')
    await load()
  } catch (e) {
    toast(e.message, 'error')
  }
}

async function doImport() {
  if (!code.value.trim()) return toast('请粘贴分享码', 'info')
  importing.value = true
  try {
    const res = await api.post('/api/shares/import', { code: code.value.trim() })
    await loadConnections()
    await load()
    code.value = ''
    toast(res.message || '导入成功', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    importing.value = false
  }
}

function openImported(r) {
  const c = store.connections.find((x) => x.id === r.connectionId)
  closeModal()
  if (c) openConn(c)
  else toast('对应的连接已被删除', 'error')
}

const permLabel = (p) => (p === 'readonly' ? '只读' : p === 'edit' ? '可编辑' : '可使用')

onMounted(load)
</script>

<template>
  <div class="modal-mask" @click.self="closeModal">
    <div class="modal wide">
      <div class="modal-head">
        <h3>共享中心</h3>
        <button class="btn btn-ghost btn-sm" @click="closeModal">✕</button>
      </div>
      <div class="tabs-line">
        <button :class="{ active: tab === 'mine' }" @click="tab = 'mine'">我分享的 {{ activeMine.length }}</button>
        <button :class="{ active: tab === 'shared' }" @click="tab = 'shared'">共享给我的 {{ data.imported.length }}</button>
        <button :class="{ active: tab === 'import' }" @click="tab = 'import'">导入连接</button>
      </div>
      <div class="modal-body" style="padding-top: 14px; gap: 10px">
        <template v-if="tab === 'mine'">
          <div v-if="loading" class="hint">加载中…</div>
          <div v-else-if="!activeMine.length" class="hint" style="padding: 12px 0">还没有分享记录，可在连接详情或右键菜单中点击「分享」创建。</div>
          <div v-for="r in activeMine" :key="r.id" class="share-item">
            <div class="ci" :class="TYPE_META[r.type]?.color || 'cyan'">{{ TYPE_META[r.type]?.icon || 'C' }}</div>
            <div class="share-main">
              <div class="name">
                {{ r.name }}
                <span class="badge" :class="'badge-' + (TYPE_META[r.type]?.color || 'gray')">{{ TYPE_META[r.type]?.label || r.type }}</span>
                <span class="badge" :class="r.expired ? 'badge-red' : 'badge-emerald'">{{ r.expired ? '已过期' : '有效' }}</span>
              </div>
              <div class="share-sub">
                {{ permLabel(r.perm) }} · {{ r.expiresAt ? '到期 ' + fmtTime(r.expiresAt) : '永久有效' }} · 已使用 {{ r.usedCount }} 次 · {{ r.includePassword ? '含加密凭据' : '不含密码' }}{{ r.note ? ' · ' + r.note : '' }}
              </div>
            </div>
            <div class="share-actions">
              <button class="btn btn-sm" @click="copyText(r.code, '分享码')">复制分享码</button>
              <button class="btn btn-sm btn-danger" @click="revoke(r)">撤销</button>
            </div>
          </div>
        </template>

        <template v-else-if="tab === 'shared'">
          <div v-if="!data.imported.length" class="hint" style="padding: 12px 0">还没有从别人那里导入过连接。</div>
          <div v-for="r in data.imported" :key="r.id" class="share-item">
            <div class="ci" :class="TYPE_META[r.type]?.color || 'cyan'">{{ TYPE_META[r.type]?.icon || 'C' }}</div>
            <div class="share-main">
              <div class="name">{{ r.name }} <span class="badge badge-purple">来自分享</span><span class="badge badge-gray">{{ permLabel(r.perm) }}</span></div>
              <div class="share-sub">{{ r.host }}:{{ r.port }} · 导入于 {{ fmtTime(r.importedAt) }}</div>
            </div>
            <div class="share-actions">
              <button class="btn btn-primary btn-sm" @click="openImported(r)">打开</button>
            </div>
          </div>
        </template>

        <template v-else>
          <div class="set-desc">粘贴同事发来的分享码，导入后会生成一份新的连接配置，不会覆盖已有连接。</div>
          <textarea v-model="code" class="import-box" spellcheck="false" placeholder="OPS-SHARE-XXXX-XXXX-XXXX-XXXX"></textarea>
          <div style="display: flex; gap: 8px; flex-wrap: wrap">
            <button class="btn btn-primary btn-sm" :disabled="importing" @click="doImport">{{ importing ? '导入中…' : '导入连接' }}</button>
          </div>
        </template>
      </div>
      <div class="modal-foot">
        <span class="hint">分享码保存在本机 ~/.opstool/shares.json</span>
        <span class="flex1"></span>
        <button class="btn btn-primary" @click="closeModal">完成</button>
      </div>
    </div>
  </div>
</template>
