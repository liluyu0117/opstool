import { reactive } from 'vue'

// Page-level find (Ctrl+F) for the currently visible top-level page.
// Searches rendered text nodes and visible input/textarea/select values; it is a pure
// browser-style page search and is completely separate from MySQL WHERE/filter conditions.
export const pageFind = reactive({
  open: false,
  query: '',
  total: 0,
  index: 0,
  highlightSupported: true
})

let matches = []
let activeFieldEl = null
let fieldEls = []

function canUseHighlights() {
  return typeof CSS !== 'undefined' && CSS.highlights && typeof Highlight !== 'undefined'
}

function activePageRoot() {
  const pages = Array.from(document.querySelectorAll('main > .page'))
  for (const p of pages) {
    const cs = window.getComputedStyle(p)
    if (cs.display === 'none' || cs.visibility === 'hidden') continue
    if (p.getClientRects().length === 0) continue
    return p
  }
  return null
}

function isVisibleEl(el) {
  if (!el) return false
  if (el.closest('script,style,noscript,template')) return false
  if (el.closest('.find-bar, .ds-panel, .dtp-pop, .ctx-menu')) return false
  const cs = window.getComputedStyle(el)
  if (cs.display === 'none' || cs.visibility === 'hidden') return false
  if (el.getClientRects().length === 0) return false
  return true
}

function clearFieldMarks() {
  for (const el of fieldEls) {
    try { el.classList.remove('find-hit') } catch (e) { /* ignore */ }
  }
  fieldEls = []
  if (activeFieldEl) {
    try { activeFieldEl.classList.remove('find-hit-active') } catch (e) { /* ignore */ }
    activeFieldEl = null
  }
}

function clearHighlights() {
  if (canUseHighlights()) {
    try {
      CSS.highlights.delete('ops-find')
      CSS.highlights.delete('ops-find-active')
    } catch (e) { /* ignore */ }
  }
  clearFieldMarks()
}

function clearMatchesInternal() {
  clearHighlights()
  matches = []
  pageFind.total = 0
  pageFind.index = 0
}

function collectMatches(root, query) {
  const q = String(query || '')
  const ql = q.toLowerCase()
  const out = []
  if (!q) return out
  const MAX = 3000

  // text nodes in the active page (skips display:none / v-show hidden panes)
  const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, {
    acceptNode(node) {
      if (!node.nodeValue || !node.nodeValue.trim()) return NodeFilter.FILTER_REJECT
      const parent = node.parentElement
      if (!parent || !isVisibleEl(parent)) return NodeFilter.FILTER_REJECT
      return NodeFilter.FILTER_ACCEPT
    }
  })
  const textNodes = []
  let n
  while ((n = walker.nextNode())) textNodes.push(n)

  for (const node of textNodes) {
    if (out.length >= MAX) break
    const text = node.nodeValue || ''
    const low = text.toLowerCase()
    let from = 0
    while (from <= low.length - ql.length) {
      const at = low.indexOf(ql, from)
      if (at < 0) break
      const range = document.createRange()
      range.setStart(node, at)
      range.setEnd(node, at + q.length)
      out.push({ kind: 'text', node, range })
      from = at + Math.max(1, q.length)
      if (out.length >= MAX) break
    }
  }

  // values of visible editable fields (grid cells, search boxes, textareas, selects)
  const fields = root.querySelectorAll('input, textarea, select')
  for (const el of fields) {
    if (out.length >= MAX) break
    if (!isVisibleEl(el)) continue
    if (el.tagName === 'SELECT') continue
    const type = (el.getAttribute('type') || 'text').toLowerCase()
    if (['hidden', 'password', 'file', 'checkbox', 'radio', 'button', 'submit', 'reset', 'image', 'range', 'color'].includes(type)) continue
    const val = String(el.value == null ? '' : el.value)
    if (!val) continue
    if (val.toLowerCase().includes(ql)) {
      out.push({ kind: 'field', el, range: null })
      fieldEls.push(el)
    }
  }
  return out
}

function applyHighlights() {
  if (!canUseHighlights()) return
  try {
    const ranges = matches.filter((m) => m.kind === 'text' && m.range).slice(0, 600).map((m) => m.range)
    if (ranges.length) CSS.highlights.set('ops-find', new Highlight(...ranges))
    else CSS.highlights.delete('ops-find')
    const cur = matches[pageFind.index]
    if (cur && cur.kind === 'text' && cur.range) CSS.highlights.set('ops-find-active', new Highlight(cur.range))
    else CSS.highlights.delete('ops-find-active')
  } catch (e) {
    pageFind.highlightSupported = false
  }
}

function applyFieldMarks() {
  for (const el of fieldEls) {
    try { el.classList.add('find-hit') } catch (e) { /* ignore */ }
  }
  if (activeFieldEl) {
    try { activeFieldEl.classList.add('find-hit-active') } catch (e) { /* ignore */ }
  }
}

function focusActive() {
  if (!matches.length) {
    pageFind.total = 0
    pageFind.index = 0
    applyHighlights()
    return
  }
  const i = ((pageFind.index % matches.length) + matches.length) % matches.length
  pageFind.index = i
  const cur = matches[i]
  if (activeFieldEl) {
    try { activeFieldEl.classList.remove('find-hit-active') } catch (e) { /* ignore */ }
    activeFieldEl = null
  }
  if (cur && cur.kind === 'text') {
    const el = cur.node && cur.node.parentElement
    if (el && el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'nearest' })
  } else if (cur && cur.kind === 'field' && cur.el) {
    activeFieldEl = cur.el
    if (cur.el.scrollIntoView) cur.el.scrollIntoView({ block: 'center', inline: 'nearest' })
  }
  applyHighlights()
}

export function runPageFind(query) {
  pageFind.query = query == null ? '' : String(query)
  clearMatchesInternal()
  const root = activePageRoot()
  if (!root || !pageFind.query.trim()) {
    applyHighlights()
    return
  }
  matches = collectMatches(root, pageFind.query)
  pageFind.total = matches.length
  pageFind.index = 0
  if (matches.length) {
    applyFieldMarks()
    focusActive()
  } else {
    applyHighlights()
  }
}

export function nextPageFind(backward = false) {
  if (!pageFind.open) return
  if (!matches.length) {
    if (pageFind.query) runPageFind(pageFind.query)
    return
  }
  pageFind.index = pageFind.index + (backward ? -1 : 1)
  focusActive()
}

export function rerunPageFindIfOpen() {
  if (pageFind.open && pageFind.query) runPageFind(pageFind.query)
}

export function openPageFind() {
  pageFind.open = true
  if (pageFind.query) runPageFind(pageFind.query)
  else {
    matches = []
    pageFind.total = 0
    pageFind.index = 0
    clearHighlights()
  }
}

export function closePageFind() {
  pageFind.open = false
  clearMatchesInternal()
  pageFind.query = ''
}
