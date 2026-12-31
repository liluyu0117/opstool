import { reactive } from 'vue'

// 全局用户设置（localStorage 持久化）：主题 + API 请求默认项
const KEY = 'ops_settings_v1'
const DEFAULTS = {
  theme: 'light', // light | dark | system
  accent: 'mint', // mint | ocean | violet | sunset | forest
  defaultTimeoutSec: 30,
  followRedirect: true,
  ignoreSsl: false,
  proxyUrl: ''
}

function load() {
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) || '{}')
    return raw && typeof raw === 'object' ? raw : {}
  } catch (e) {
    return {}
  }
}

export const settings = reactive({ ...DEFAULTS, ...load() })

function clamp() {
  const t = Number(settings.defaultTimeoutSec)
  settings.defaultTimeoutSec = Number.isFinite(t) && t > 0 ? Math.max(1, Math.min(300, Math.round(t))) : DEFAULTS.defaultTimeoutSec
  settings.followRedirect = settings.followRedirect !== false
  settings.ignoreSsl = settings.ignoreSsl === true
  settings.theme = ['light', 'dark', 'system'].includes(settings.theme) ? settings.theme : 'light'
  settings.accent = ['mint', 'ocean', 'violet', 'sunset', 'forest'].includes(settings.accent) ? settings.accent : 'mint'
  settings.proxyUrl = String(settings.proxyUrl || '').trim()
}

export function resolveTheme() {
  if (settings.theme === 'system') {
    try {
      return window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'
    } catch (e) {
      return 'light'
    }
  }
  return settings.theme === 'dark' ? 'dark' : 'light'
}

export function applyTheme() {
  if (typeof document === 'undefined') return
  const t = resolveTheme()
  document.documentElement.dataset.theme = t
  document.documentElement.dataset.accent = settings.accent || 'mint'
  document.documentElement.style.colorScheme = t
}

export function saveSettings() {
  try {
    localStorage.setItem(KEY, JSON.stringify({
      theme: settings.theme,
      accent: settings.accent,
      defaultTimeoutSec: settings.defaultTimeoutSec,
      followRedirect: settings.followRedirect,
      ignoreSsl: settings.ignoreSsl,
      proxyUrl: settings.proxyUrl
    }))
  } catch (e) {
    /* ignore */
  }
}

export function updateSettings(patch) {
  Object.assign(settings, patch || {})
  clamp()
  applyTheme()
  saveSettings()
}

export function resetSettings() {
  Object.assign(settings, DEFAULTS)
  applyTheme()
  saveSettings()
}

clamp()
applyTheme()
if (typeof window !== 'undefined' && window.matchMedia) {
  try {
    window.matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
      if (settings.theme === 'system') applyTheme()
    })
  } catch (e) {
    /* ignore */
  }
}
