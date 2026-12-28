import { reactive, computed } from 'vue'

// API 请求多环境变量：localStorage `ops_api_envs_v1`
// { active: '默认', environments: [{ name, vars: [{key, value}] }] }
// 兼容旧版单套变量 `ops_api_vars`，首次加载自动迁移到「默认」环境。
const KEY = 'ops_api_envs_v1'
const OLD_KEY = 'ops_api_vars'

function normalizeVars(arr) {
  if (!Array.isArray(arr)) return []
  return arr
    .filter((v) => v && typeof v === 'object')
    .map((v) => ({ key: String(v.key != null ? v.key : ''), value: String(v.value != null ? v.value : '') }))
}

function normalizeState(raw) {
  const envs = []
  if (raw && Array.isArray(raw.environments)) {
    for (const e of raw.environments) {
      if (!e || typeof e !== 'object') continue
      const name = String(e.name || '').trim() || '未命名环境'
      if (envs.some((x) => x.name === name)) continue
      envs.push({ name, vars: normalizeVars(e.vars) })
    }
  }
  if (!envs.length) envs.push({ name: '默认', vars: [] })
  let active = raw && raw.active ? String(raw.active) : envs[0].name
  if (!envs.some((e) => e.name === active)) active = envs[0].name
  return { active, environments: envs }
}

function load() {
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) || 'null')
    if (raw && Array.isArray(raw.environments) && raw.environments.length) {
      return normalizeState(raw)
    }
  } catch (e) { /* ignore */ }
  // 从旧版 ops_api_vars 迁移
  let migrated = []
  try { migrated = normalizeVars(JSON.parse(localStorage.getItem(OLD_KEY) || '[]')) } catch (e) { migrated = [] }
  const state = normalizeState({ active: '默认', environments: [{ name: '默认', vars: migrated }] })
  try { localStorage.setItem(KEY, JSON.stringify(state)) } catch (e) { /* ignore */ }
  return state
}

export const apiEnvState = reactive(load())

export function persistEnvs() {
  try {
    localStorage.setItem(KEY, JSON.stringify({ active: apiEnvState.active, environments: apiEnvState.environments }))
  } catch (e) { /* ignore */ }
}

export const envNames = computed(() => apiEnvState.environments.map((e) => e.name))

export function getActiveEnv() {
  return apiEnvState.environments.find((e) => e.name === apiEnvState.active) || apiEnvState.environments[0]
}

export const activeVars = computed(() => getActiveEnv().vars || [])

export function envVarMap(envName) {
  const env = envName ? apiEnvState.environments.find((e) => e.name === envName) : getActiveEnv()
  const m = {}
  for (const v of (env && env.vars) || []) {
    const k = String(v.key || '').trim()
    if (k) m[k] = String(v.value != null ? v.value : '')
  }
  return m
}

export function setActiveEnv(name) {
  if (apiEnvState.environments.some((e) => e.name === name)) {
    apiEnvState.active = name
    persistEnvs()
  }
}

export function addEnv(name) {
  const n = String(name || '').trim()
  if (!n) return { ok: false, error: '环境名称不能为空' }
  if (n.length > 30) return { ok: false, error: '环境名称不能超过 30 个字符' }
  if (apiEnvState.environments.some((e) => e.name === n)) return { ok: false, error: '环境已存在：' + n }
  apiEnvState.environments.push({ name: n, vars: [] })
  apiEnvState.active = n
  persistEnvs()
  return { ok: true }
}

export function renameEnv(oldName, newName) {
  const to = String(newName || '').trim()
  if (!to) return { ok: false, error: '环境名称不能为空' }
  if (to.length > 30) return { ok: false, error: '环境名称不能超过 30 个字符' }
  const env = apiEnvState.environments.find((e) => e.name === oldName)
  if (!env) return { ok: false, error: '环境不存在' }
  if (to !== oldName && apiEnvState.environments.some((e) => e.name === to)) return { ok: false, error: '环境已存在：' + to }
  env.name = to
  if (apiEnvState.active === oldName) apiEnvState.active = to
  persistEnvs()
  return { ok: true }
}

export function deleteEnv(name) {
  if (apiEnvState.environments.length <= 1) return { ok: false, error: '至少保留一个环境' }
  const idx = apiEnvState.environments.findIndex((e) => e.name === name)
  if (idx < 0) return { ok: false, error: '环境不存在' }
  apiEnvState.environments.splice(idx, 1)
  if (apiEnvState.active === name) apiEnvState.active = apiEnvState.environments[0].name
  persistEnvs()
  return { ok: true }
}

export function setEnvVars(vars, envName) {
  const env = envName ? apiEnvState.environments.find((e) => e.name === envName) : getActiveEnv()
  if (!env) return
  env.vars = normalizeVars(vars)
  persistEnvs()
}

export function addVarRow() {
  getActiveEnv().vars.push({ key: '', value: '' })
}

export function removeVarRow(i) {
  const env = getActiveEnv()
  env.vars.splice(i, 1)
  persistEnvs()
}

/** 合并（导入备份 / 环境文件）：同名环境按 key 覆盖/追加。 */
export function mergeEnvs(list) {
  if (!Array.isArray(list)) return 0
  let added = 0
  for (const raw of list) {
    if (!raw || typeof raw !== 'object') continue
    const name = String(raw.name || '').trim() || '默认'
    const vars = normalizeVars(raw.vars)
    let env = apiEnvState.environments.find((e) => e.name === name)
    if (!env) {
      env = { name, vars: [] }
      apiEnvState.environments.push(env)
    }
    for (const v of vars) {
      const k = String(v.key || '').trim()
      if (!k) continue
      const hit = env.vars.find((x) => String(x.key || '').trim() === k)
      if (hit) hit.value = v.value
      else env.vars.push({ key: k, value: v.value })
      added++
    }
  }
  persistEnvs()
  return added
}

export function envsForBackup() {
  return JSON.parse(JSON.stringify(apiEnvState.environments.map((e) => ({ name: e.name, vars: e.vars }))))
}
