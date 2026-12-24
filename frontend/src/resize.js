import { ref, watch } from 'vue'

// Persisted, clamped pixel width for a resizable side panel.
export function usePanelWidth(key, def, min = 180, max = 640) {
  let start = def
  try {
    const raw = localStorage.getItem('ops_panel_w_' + key)
    const n = raw === null ? NaN : Number(raw)
    if (!Number.isNaN(n) && n >= min && n <= max) start = Math.round(n)
  } catch (e) { /* localStorage unavailable */ }
  const width = ref(start)
  watch(width, (v) => {
    const n = Math.round(Math.min(max, Math.max(min, Number(v) || def)))
    try { localStorage.setItem('ops_panel_w_' + key, String(n)) } catch (e) { /* ignore */ }
  })
  return width
}
