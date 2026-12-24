// Lightweight hover tooltip directive (Navicat-style): v-tip="'保存数据 (Ctrl+S)'"
// Shows a small dark hint right above the element instead of waiting for the native title tooltip.
let tipEl = null

function ensureTip() {
  if (!tipEl) {
    tipEl = document.createElement('div')
    tipEl.className = 'ui-tip'
    document.body.appendChild(tipEl)
  }
  return tipEl
}

function showTip(el, text) {
  if (!text) return
  const t = ensureTip()
  t.textContent = text
  t.style.display = 'block'
  const r = el.getBoundingClientRect()
  const tr = t.getBoundingClientRect()
  let left = r.left + r.width / 2 - tr.width / 2
  left = Math.max(6, Math.min(window.innerWidth - tr.width - 6, left))
  let top = r.top - tr.height - 8
  if (top < 4) top = r.bottom + 8
  t.style.left = Math.round(left) + 'px'
  t.style.top = Math.round(top) + 'px'
}

function hideTip() {
  if (tipEl) tipEl.style.display = 'none'
}

export const tip = {
  mounted(el, binding) {
    const st = { text: binding.value, timer: null }
    el.__tip = st
    el.__tipEnter = () => {
      clearTimeout(st.timer)
      st.timer = setTimeout(() => showTip(el, st.text), 120)
    }
    el.__tipLeave = () => {
      clearTimeout(st.timer)
      hideTip()
    }
    el.__tipDown = () => {
      clearTimeout(st.timer)
      hideTip()
    }
    el.addEventListener('mouseenter', el.__tipEnter)
    el.addEventListener('mouseleave', el.__tipLeave)
    el.addEventListener('mousedown', el.__tipDown)
  },
  updated(el, binding) {
    if (el.__tip) el.__tip.text = binding.value
  },
  unmounted(el) {
    if (el.__tip) clearTimeout(el.__tip.timer)
    el.removeEventListener('mouseenter', el.__tipEnter)
    el.removeEventListener('mouseleave', el.__tipLeave)
    el.removeEventListener('mousedown', el.__tipDown)
    hideTip()
  }
}
