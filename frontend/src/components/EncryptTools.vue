<script setup>
import { ref, computed, watch, onMounted } from 'vue'
import { copyText, toast } from '../ui.js'

const props = defineProps({ tool: { type: String, default: 'hash' } })

function copyVal(v) {
  copyText(String(v == null ? '' : v), '内容')
}

/* ============ Hash 计算 ============ */
const hashIn = ref('OpsTool')
const hashAlgo = ref('SHA-256')
const hashAlgos = ['MD5', 'SHA-1', 'SHA-256', 'SHA-512']
const hashOut = ref('')
const hashMsg = ref('')
let hashSeq = 0

function md5(input) {
  const bytes = new TextEncoder().encode(String(input))
  const len = bytes.length
  const bitLen = len * 8
  const withPad = new Uint8Array((((len + 8) >> 6) + 1) << 6)
  withPad.set(bytes)
  withPad[len] = 0x80
  const dv = new DataView(withPad.buffer)
  dv.setUint32(withPad.length - 8, bitLen >>> 0, true)
  dv.setUint32(withPad.length - 4, Math.floor(bitLen / 0x100000000), true)
  let a0 = 0x67452301
  let b0 = 0xefcdab89
  let c0 = 0x98badcfe
  let d0 = 0x10325476
  const S = [7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21]
  const K = new Uint32Array(64)
  for (let i = 0; i < 64; i++) K[i] = Math.floor(Math.abs(Math.sin(i + 1)) * 0x100000000)
  for (let off = 0; off < withPad.length; off += 64) {
    const M = new Uint32Array(16)
    for (let i = 0; i < 16; i++) M[i] = dv.getUint32(off + i * 4, true)
    let A = a0
    let B = b0
    let C = c0
    let D = d0
    for (let i = 0; i < 64; i++) {
      let F, g
      if (i < 16) { F = (B & C) | (~B & D); g = i }
      else if (i < 32) { F = (D & B) | (~D & C); g = (5 * i + 1) % 16 }
      else if (i < 48) { F = B ^ C ^ D; g = (3 * i + 5) % 16 }
      else { F = C ^ (B | ~D); g = (7 * i) % 16 }
      F = (F + A + K[i] + M[g]) >>> 0
      const tmp = D
      D = C
      C = B
      B = (B + ((F << S[i]) | (F >>> (32 - S[i])))) >>> 0
      A = tmp
    }
    a0 = (a0 + A) >>> 0
    b0 = (b0 + B) >>> 0
    c0 = (c0 + C) >>> 0
    d0 = (d0 + D) >>> 0
  }
  const out = new Uint8Array(16)
  const odv = new DataView(out.buffer)
  odv.setUint32(0, a0, true)
  odv.setUint32(4, b0, true)
  odv.setUint32(8, c0, true)
  odv.setUint32(12, d0, true)
  return [...out].map((b) => b.toString(16).padStart(2, '0')).join('')
}
function toHex(buf) {
  return [...new Uint8Array(buf)].map((b) => b.toString(16).padStart(2, '0')).join('')
}
async function computeHash() {
  const seq = ++hashSeq
  const text = hashIn.value || ''
  hashMsg.value = ''
  try {
    let out
    if (hashAlgo.value === 'MD5') out = md5(text)
    else {
      const buf = await crypto.subtle.digest(hashAlgo.value, new TextEncoder().encode(text))
      out = toHex(buf)
    }
    if (seq !== hashSeq) return
    hashOut.value = out
    hashMsg.value = hashAlgo.value + ' · ' + (text.length) + ' 字符 → ' + out.length + ' 位十六进制'
  } catch (e) {
    if (seq !== hashSeq) return
    hashOut.value = '计算失败：' + (e.message || e)
  }
}
watch([hashIn, hashAlgo], computeHash)
onMounted(computeHash)

/* ============ AES 加解密 ============ */
const aesMode = ref('GCM')
const aesPass = ref('my-secret-password')
const aesIn = ref('OpsTool 加密测试文本')
const aesOut = ref('')
const aesMsg = ref('')
const aesErr = ref(false)
const aesBusy = ref(false)
function bytesToB64(bytes) {
  let bin = ''
  for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000))
  return btoa(bin)
}
function b64ToBytes(b64) {
  const bin = atob(String(b64 || '').replace(/\s+/g, ''))
  return Uint8Array.from(bin, (c) => c.charCodeAt(0))
}
async function deriveAesKey(pass, salt) {
  const baseKey = await crypto.subtle.importKey('raw', new TextEncoder().encode(pass), 'PBKDF2', false, ['deriveKey'])
  return crypto.subtle.deriveKey(
    { name: 'PBKDF2', salt, iterations: 100000, hash: 'SHA-256' },
    baseKey,
    { name: 'AES-' + aesMode.value, length: 256 },
    false,
    ['encrypt', 'decrypt']
  )
}
async function runAes(mode) {
  if (aesBusy.value) return
  aesErr.value = false
  aesMsg.value = ''
  const pass = String(aesPass.value || '')
  if (!pass) { aesErr.value = true; aesOut.value = '请输入密码'; return }
  aesBusy.value = true
  try {
    const algoName = 'AES-' + aesMode.value
    if (mode === 'encrypt') {
      const salt = crypto.getRandomValues(new Uint8Array(16))
      const ivLen = aesMode.value === 'GCM' ? 12 : 16
      const iv = crypto.getRandomValues(new Uint8Array(ivLen))
      const key = await deriveAesKey(pass, salt)
      const enc = await crypto.subtle.encrypt({ name: algoName, iv, ...(aesMode.value === 'GCM' ? { tagLength: 128 } : {}) }, key, new TextEncoder().encode(aesIn.value || ''))
      const combined = new Uint8Array(salt.length + iv.length + enc.byteLength)
      combined.set(salt, 0)
      combined.set(iv, salt.length)
      combined.set(new Uint8Array(enc), salt.length + iv.length)
      aesOut.value = bytesToB64(combined)
      aesMsg.value = '加密完成（' + aesMode.value + ' · 输出格式：salt + iv + 密文，Base64）'
    } else {
      const raw = b64ToBytes(aesIn.value)
      const ivLen = aesMode.value === 'GCM' ? 12 : 16
      if (raw.length <= 16 + ivLen) throw new Error('密文格式不正确（需要 salt + iv + 密文）')
      const salt = raw.slice(0, 16)
      const iv = raw.slice(16, 16 + ivLen)
      const data = raw.slice(16 + ivLen)
      const key = await deriveAesKey(pass, salt)
      const dec = await crypto.subtle.decrypt({ name: algoName, iv, ...(aesMode.value === 'GCM' ? { tagLength: 128 } : {}) }, key, data)
      aesOut.value = new TextDecoder().decode(dec)
      aesMsg.value = '解密完成（' + aesMode.value + '）'
    }
  } catch (e) {
    aesErr.value = true
    aesOut.value = '操作失败：' + (e.message || (mode === 'decrypt' ? '密码错误或密文已损坏' : '加密失败'))
    aesMsg.value = ''
  } finally {
    aesBusy.value = false
  }
}
function swapAes() {
  const t = aesIn.value
  aesIn.value = aesOut.value
  aesOut.value = t
  aesMsg.value = ''
  aesErr.value = false
}

/* ============ JWT 解析 ============ */
const jwtIn = ref('eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiJvcHRvb2wiLCJuYW1lIjoiT3BzVG9vbCIsImlhdCI6MTcwMDAwMDAwMCwiZXhwIjoxOTAwMDAwMDAwfQ.signature')
const jwtResult = computed(() => {
  const token = String(jwtIn.value || '').trim().replace(/^Bearer\s+/i, '')
  if (!token) return { ok: false, error: '请输入 JWT Token' }
  const parts = token.split('.')
  if (parts.length < 2) return { ok: false, error: 'JWT 格式不正确，应为 header.payload.signature' }
  try {
    const dec = (s) => {
      let t = s.replace(/-/g, '+').replace(/_/g, '/')
      t += '='.repeat((4 - (t.length % 4)) % 4)
      const bin = atob(t)
      return new TextDecoder().decode(Uint8Array.from(bin, (c) => c.charCodeAt(0)))
    }
    const header = JSON.parse(dec(parts[0]))
    const payload = JSON.parse(dec(parts[1]))
    const items = []
    for (const k of ['iss', 'sub', 'aud', 'iat', 'nbf', 'exp']) {
      if (payload[k] !== undefined) {
        const v = payload[k]
        const isTime = ['iat', 'nbf', 'exp'].includes(k) && typeof v === 'number'
        let extra = ''
        if (isTime) {
          const d = new Date(v * 1000)
          extra = isNaN(d.getTime()) ? '' : ' (' + d.toLocaleString() + ')'
        }
        items.push({ k, v: String(v) + extra })
      }
    }
    let status = ''
    if (typeof payload.exp === 'number') {
      const now = Date.now() / 1000
      status = payload.exp <= now ? '已过期（exp ' + new Date(payload.exp * 1000).toLocaleString() + '）' : '未过期（剩余 ' + Math.round(payload.exp - now) + ' 秒）'
    }
    return {
      ok: true,
      header: JSON.stringify(header, null, 2),
      payload: JSON.stringify(payload, null, 2),
      sig: parts[2] || '（无签名部分）',
      items,
      status,
      expired: typeof payload.exp === 'number' && payload.exp <= Date.now() / 1000
    }
  } catch (e) {
    return { ok: false, error: '解析失败：' + (e.message || '不是合法的 JWT') }
  }
})

/* ============ 随机密码 / 密钥 ============ */
const pwLen = ref(16)
const pwOpts = ref({ upper: true, lower: true, digits: true, symbols: true, noAmbiguous: false })
const pwOut = ref('')
const pwMsg = ref('')
function randomInt(max) {
  const arr = new Uint32Array(1)
  const limit = Math.floor(0x100000000 / max) * max
  let v
  do { crypto.getRandomValues(arr); v = arr[0] } while (v >= limit)
  return v % max
}
function genPassword() {
  const len = Math.max(4, Math.min(128, Number(pwLen.value) || 16))
  pwLen.value = len
  const pools = []
  if (pwOpts.value.upper) pools.push('ABCDEFGHIJKLMNOPQRSTUVWXYZ')
  if (pwOpts.value.lower) pools.push('abcdefghijklmnopqrstuvwxyz')
  if (pwOpts.value.digits) pools.push('0123456789')
  if (pwOpts.value.symbols) pools.push('!@#$%^&*()-_=+[]{};:,.?/~')
  let pool = pools.join('')
  if (pwOpts.value.noAmbiguous) pool = pool.replace(/[Il1O0o]/g, '')
  if (!pool) {
    pwOut.value = ''
    pwMsg.value = '请至少选择一种字符类型'
    return
  }
  let out = ''
  for (let i = 0; i < len; i++) out += pool[randomInt(pool.length)]
  pwOut.value = out
  const bits = Math.round(len * Math.log2(pool.length))
  pwMsg.value = '字符集 ' + pool.length + ' 个 · 约 ' + bits + ' 位熵 · ' + (bits < 50 ? '强度：弱' : bits < 80 ? '强度：中' : bits < 120 ? '强度：强' : '强度：极强')
}
const pwStrengthClass = computed(() => {
  const m = /约 (\d+) 位熵/.exec(pwMsg.value)
  if (!m) return ''
  const bits = Number(m[1])
  return bits < 50 ? 'weak' : bits < 80 ? 'mid' : 'strong'
})
watch(pwOpts, genPassword, { deep: true })
watch(pwLen, genPassword)
onMounted(genPassword)

/* ============ RSA 密钥对生成 ============ */
const rsaBits = ref('2048')
const rsaBusy = ref(false)
const rsaPub = ref('')
const rsaPriv = ref('')
const rsaMsg = ref('')
function toPem(label, buf) {
  const b64 = bytesToB64(new Uint8Array(buf))
  const lines = b64.match(/.{1,64}/g) || []
  return '-----BEGIN ' + label + '-----\n' + lines.join('\n') + '\n-----END ' + label + '-----'
}
async function genRsa() {
  if (rsaBusy.value) return
  rsaBusy.value = true
  rsaMsg.value = '正在生成 RSA 密钥对…'
  rsaPub.value = ''
  rsaPriv.value = ''
  try {
    const kp = await crypto.subtle.generateKey(
      { name: 'RSASSA-PKCS1-v1_5', modulusLength: Number(rsaBits.value) || 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: 'SHA-256' },
      true,
      ['sign', 'verify']
    )
    const pub = await crypto.subtle.exportKey('spki', kp.publicKey)
    const priv = await crypto.subtle.exportKey('pkcs8', kp.privateKey)
    rsaPub.value = toPem('PUBLIC KEY', pub)
    rsaPriv.value = toPem('PRIVATE KEY', priv)
    rsaMsg.value = '已生成 RSA-' + rsaBits.value + ' 密钥对（仅保存在当前页面内存中）'
  } catch (e) {
    rsaMsg.value = '生成失败：' + (e.message || e)
  } finally {
    rsaBusy.value = false
  }
}
</script>

<template>
  <!-- Hash 计算 -->
  <template v-if="tool === 'hash'">
    <div class="tool-pane">
      <div class="pane-head">Hash 计算 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="copyVal(hashOut)">复制结果</button></div>
      <div class="tool-pane-body">
        <div class="field-row">
          <label>算法</label>
          <div class="seg">
            <button v-for="a in hashAlgos" :key="a" :class="{ on: hashAlgo === a }" @click="hashAlgo = a">{{ a }}</button>
          </div>
        </div>
        <textarea v-model="hashIn" class="tool-textarea mono" style="min-height: 130px" spellcheck="false" placeholder="输入要计算 Hash 的文本"></textarea>
        <div class="kv-row" style="align-items: flex-start">
          <span class="kv-k">{{ hashAlgo }} 结果</span>
          <span class="kv-v" style="font-size: 12.5px">{{ hashOut }}</span>
          <button class="btn btn-ghost btn-sm" @click="copyVal(hashOut)">复制</button>
        </div>
        <div class="hint">{{ hashMsg }}</div>
      </div>
    </div>
  </template>

  <!-- AES 加解密 -->
  <template v-else-if="tool === 'aes'">
    <div class="tool-pane">
      <div class="pane-head">AES 加解密 <span class="flex1"></span>
        <div class="seg">
          <button :class="{ on: aesMode === 'GCM' }" @click="aesMode = 'GCM'">AES-GCM</button>
          <button :class="{ on: aesMode === 'CBC' }" @click="aesMode = 'CBC'">AES-CBC</button>
        </div>
      </div>
      <div class="tool-pane-body">
        <div class="field-row">
          <label>密码</label>
          <input v-model="aesPass" type="password" class="input mono" style="flex: 1" placeholder="加密 / 解密使用的口令（PBKDF2 派生密钥）" />
        </div>
        <div class="tool-grid-2 auto" style="gap: 10px">
          <div class="tool-pane" style="min-height: 190px">
            <div class="pane-head">输入明文 / 密文</div>
            <div class="tool-pane-body"><textarea v-model="aesIn" class="tool-textarea mono" spellcheck="false"></textarea></div>
          </div>
          <div class="tool-pane" style="min-height: 190px">
            <div class="pane-head">输出密文 / 明文 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="swapAes">交换</button><button class="btn btn-ghost btn-sm" @click="copyVal(aesOut)">复制结果</button></div>
            <div class="tool-pane-body"><pre class="tool-pre mono" :class="{ err: aesErr }" style="min-height: 120px">{{ aesOut }}</pre></div>
          </div>
        </div>
        <div class="tool-actions">
          <button class="btn btn-primary btn-sm" :disabled="aesBusy" @click="runAes('encrypt')">加密</button>
          <button class="btn btn-sm" :disabled="aesBusy" @click="runAes('decrypt')">解密</button>
          <span class="hint" :style="aesErr ? 'color:#b91c1c' : ''">{{ aesMsg }}</span>
        </div>
      </div>
    </div>
  </template>

  <!-- JWT 解析 -->
  <template v-else-if="tool === 'jwt'">
    <div class="tool-pane">
      <div class="pane-head">JWT 解析（仅解码，不校验签名）</div>
      <div class="tool-pane-body">
        <textarea v-model="jwtIn" class="tool-textarea mono" style="min-height: 90px" spellcheck="false" placeholder="粘贴 JWT Token（可带 Bearer 前缀）"></textarea>
        <div v-if="!jwtResult.ok" class="hint" style="color: #b91c1c">{{ jwtResult.error }}</div>
        <template v-else>
          <div v-if="jwtResult.status" class="kv-row" :style="jwtResult.expired ? 'border-color:#fecaca;background:#fef2f2;color:#b91c1c' : ''">
            <span class="kv-k">Token 状态</span><span class="kv-v">{{ jwtResult.status }}</span>
          </div>
          <div class="tool-grid-2 auto" style="gap: 10px">
            <div class="tool-pane" style="min-height: 160px">
              <div class="pane-head">Header <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="copyVal(jwtResult.header)">复制</button></div>
              <div class="tool-pane-body"><pre class="tool-pre mono" style="min-height: 100px">{{ jwtResult.header }}</pre></div>
            </div>
            <div class="tool-pane" style="min-height: 160px">
              <div class="pane-head">Payload <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="copyVal(jwtResult.payload)">复制</button></div>
              <div class="tool-pane-body"><pre class="tool-pre mono" style="min-height: 100px">{{ jwtResult.payload }}</pre></div>
            </div>
          </div>
          <div v-if="jwtResult.items.length" class="kv-list">
            <div v-for="it in jwtResult.items" :key="it.k" class="kv-row">
              <span class="kv-k">{{ it.k }}</span><span class="kv-v">{{ it.v }}</span>
            </div>
          </div>
          <div class="kv-row">
            <span class="kv-k">Signature</span><span class="kv-v" style="word-break: break-all">{{ jwtResult.sig }}</span>
          </div>
        </template>
      </div>
    </div>
  </template>

  <!-- 随机密码 / 密钥 -->
  <template v-else-if="tool === 'password'">
    <div class="tool-pane">
      <div class="pane-head">随机密码 / 密钥 <span class="flex1"></span><button class="btn btn-ghost btn-sm" @click="copyVal(pwOut)">复制</button></div>
      <div class="tool-pane-body">
        <div class="field-row">
          <label>长度</label>
          <input v-model.number="pwLen" type="range" min="4" max="64" style="flex: 1; max-width: 280px" />
          <input v-model.number="pwLen" type="number" min="4" max="128" class="input mono" style="width: 72px" />
          <button class="btn btn-primary btn-sm" @click="genPassword">重新生成</button>
        </div>
        <div class="field-row">
          <label>字符集</label>
          <label class="chk"><input type="checkbox" v-model="pwOpts.upper" /> 大写 A-Z</label>
          <label class="chk"><input type="checkbox" v-model="pwOpts.lower" /> 小写 a-z</label>
          <label class="chk"><input type="checkbox" v-model="pwOpts.digits" /> 数字 0-9</label>
          <label class="chk"><input type="checkbox" v-model="pwOpts.symbols" /> 符号</label>
          <label class="chk"><input type="checkbox" v-model="pwOpts.noAmbiguous" /> 排除易混淆字符 (Il1O0o)</label>
        </div>
        <div class="pw-display mono" :class="pwStrengthClass">{{ pwOut || '—' }}</div>
        <div class="hint">{{ pwMsg }}</div>
      </div>
    </div>
  </template>

  <!-- RSA 密钥对生成 -->
  <template v-else-if="tool === 'rsa'">
    <div class="tool-pane">
      <div class="pane-head">RSA 密钥对生成 <span class="flex1"></span>
        <div class="seg">
          <button :class="{ on: rsaBits === '2048' }" @click="rsaBits = '2048'">2048 位</button>
          <button :class="{ on: rsaBits === '4096' }" @click="rsaBits = '4096'">4096 位</button>
        </div>
        <button class="btn btn-primary btn-sm" :disabled="rsaBusy" @click="genRsa">{{ rsaBusy ? '生成中…' : '生成密钥对' }}</button>
      </div>
      <div class="tool-pane-body">
        <div class="hint">{{ rsaMsg || '点击右上角「生成密钥对」，使用浏览器 WebCrypto 在本地生成，不会上传服务器。' }}</div>
        <div class="tool-grid-2 auto" style="gap: 10px">
          <div class="tool-pane" style="min-height: 220px">
            <div class="pane-head">公钥（PKCS#8 / SPKI PEM） <span class="flex1"></span><button class="btn btn-ghost btn-sm" :disabled="!rsaPub" @click="copyVal(rsaPub)">复制</button></div>
            <div class="tool-pane-body"><pre class="tool-pre mono" style="min-height: 150px">{{ rsaPub || '尚未生成' }}</pre></div>
          </div>
          <div class="tool-pane" style="min-height: 220px">
            <div class="pane-head">私钥（PKCS#8 PEM） <span class="flex1"></span><button class="btn btn-ghost btn-sm" :disabled="!rsaPriv" @click="copyVal(rsaPriv)">复制</button></div>
            <div class="tool-pane-body"><pre class="tool-pre mono" style="min-height: 150px">{{ rsaPriv || '尚未生成' }}</pre></div>
          </div>
        </div>
      </div>
    </div>
  </template>
</template>
