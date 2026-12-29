<script setup>
import { reactive, ref, computed } from 'vue'
import DropSelect from './DropSelect.vue'
import { api } from '../api.js'
import { store, findConn, closeModal } from '../store.js'
import { toast, copyText } from '../ui.js'

const props = defineProps({ connId: String })
const conn = computed(() => findConn(props.connId))
const form = reactive({ perm: 'use', expireDays: '7', includePassword: false, note: '' })
const EXPIRE_OPTIONS = [
  { label: '7 天', value: '7' },
  { label: '24 小时', value: '1' },
  { label: '30 天', value: '30' },
  { label: '永久', value: '0' }
]
const PERM_OPTIONS = [
  { label: '可使用（不显示密码）', value: 'use' },
  { label: '只读查看配置', value: 'readonly' },
  { label: '可编辑', value: 'edit' }
]
const created = ref(null)
const busy = ref(false)

async function create() {
  busy.value = true
  try {
    created.value = await api.post('/api/shares', {
      connId: props.connId,
      perm: form.perm,
      expireDays: Number(form.expireDays) || 0,
      includePassword: form.includePassword,
      note: form.note
    })
    toast('分享已创建', 'success')
  } catch (e) {
    toast(e.message, 'error', 5000)
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <div class="modal-mask" @click.self="closeModal">
    <div class="modal">
      <div class="modal-head">
        <h3>分享连接 · {{ conn?.name || '' }}</h3>
        <button class="btn btn-ghost btn-sm" @click="closeModal">✕</button>
      </div>
      <div class="modal-body">
        <template v-if="!created">
          <div class="form-grid">
            <div class="field">
              <label>有效期</label>
              <DropSelect v-model="form.expireDays" :options="EXPIRE_OPTIONS" />
            </div>
            <div class="field">
              <label>权限</label>
              <DropSelect v-model="form.perm" :options="PERM_OPTIONS" />
            </div>
            <div class="field span2">
              <label>包含凭据</label>
              <div class="switch-row">
                <button type="button" class="toggle" :class="{ on: form.includePassword }" @click="form.includePassword = !form.includePassword">{{ form.includePassword ? '携带加密密码' : '不携带密码' }}</button>
                <span class="hint">接收方导入后可直接连接（需要密码）</span>
              </div>
            </div>
            <div class="field span2">
              <label>备注（可选）</label>
              <input v-model="form.note" class="input" placeholder="例如：给张三排查问题时使用" />
            </div>
          </div>
          <div class="hint">把生成的分享码发给同事，对方在「共享中心 → 导入连接」粘贴即可使用；你可以在共享中心随时撤销。</div>
        </template>
        <template v-else>
          <div class="share-preview">
            <div class="sp-label">分享码</div>
            <div class="sp-code mono">{{ created.code }}</div>
            <button class="btn btn-sm" @click="copyText(created.code, '分享码')">复制分享码</button>
          </div>
          <div class="hint">权限：{{ created.perm }} · 有效期：{{ created.expiresAt ? '至 ' + new Date(created.expiresAt).toLocaleString() : '永久' }} · {{ created.includePassword ? '已携带加密密码' : '未携带密码' }}</div>
        </template>
      </div>
      <div class="modal-foot">
        <template v-if="!created">
          <button class="btn" @click="closeModal">取消</button>
          <button class="btn btn-primary" :disabled="busy" @click="create">{{ busy ? '生成中…' : '生成分享' }}</button>
        </template>
        <button v-else class="btn btn-primary" @click="closeModal">完成</button>
      </div>
    </div>
  </div>
</template>
