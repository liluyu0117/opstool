<script setup>
import { onMounted, onBeforeUnmount, watch } from 'vue'
import { api } from '../api.js'
import { toast as toastApp, askConfirm } from '../ui.js'
import { settings, resolveTheme } from '../settings.js'
import { openCtx, store } from '../store.js'
import Vditor from 'vditor'
import 'vditor/dist/index.css'
import '../calendar.css'

function initCalendarPage() {

  const TODAY = (() => { const d = new Date(); const z = (n) => String(n).padStart(2, '0'); return d.getFullYear() + '-' + z(d.getMonth() + 1) + '-' + z(d.getDate()) })()
  const CATS = [
    { key: 'work', name: '工作', color: '#3b82f6' },
    { key: 'ops', name: '运维', color: '#f59e0b' },
    { key: 'personal', name: '个人', color: '#22c55e' },
    { key: 'study', name: '学习', color: '#8b5cf6' }
  ]
  const PRIO = { normal: '普通', important: '重要', urgent: '紧急' }
  const WD = ['周日', '周一', '周二', '周三', '周四', '周五', '周六']

  let seq = 100
  const state = {
    view: 'month',
    today: TODAY,
    cursor: (() => { const d = new Date(); return new Date(d.getFullYear(), d.getMonth(), 1) })(), // 当前显示月份
    selected: TODAY,
    filter: 'all',
    search: '',
    activeCats: new Set(CATS.map((c) => c.key)),
    todos: [
      { id: 't1', title: '检查 MySQL 慢查询与连接数', date: '2026-12-28', time: '09:30', cat: 'ops', prio: 'important', note: '重点看 t_sdsj_approval_business 相关查询', done: false },
      { id: 't2', title: '发布 OpsTool 0.4.0 测试包并通知同事', date: '2026-12-28', time: '11:00', cat: 'work', prio: 'urgent', note: '', done: false },
      { id: 't3', title: '整理 SQL 审计需求与导出格式', date: '2026-12-28', time: '15:00', cat: 'work', prio: 'normal', note: 'CSV / JSON 两种格式', done: false },
      { id: 't4', title: '健身 40 分钟', date: '2026-12-28', time: '20:00', cat: 'personal', prio: 'normal', note: '', done: true },
      { id: 't5', title: '评审接口测试用例', date: '2026-12-29', time: '10:00', cat: 'work', prio: 'normal', note: '', done: false },
      { id: 't6', title: '备份生产 Redis 数据', date: '2026-12-29', time: '14:00', cat: 'ops', prio: 'important', note: '确认 RDB 已同步到备份盘', done: false },
      { id: 't7', title: '英语阅读 30 分钟', date: '2026-12-29', time: '18:00', cat: 'study', prio: 'normal', note: '', done: false },
      { id: 't8', title: '月度运维报告', date: '2026-12-30', time: '09:00', cat: 'work', prio: 'important', note: '汇总本月故障与巡检记录', done: false },
      { id: 't9', title: '联系运营商确认带宽扩容', date: '2026-12-30', time: '16:00', cat: 'ops', prio: 'normal', note: '', done: false },
      { id: 't10', title: '跨年聚餐', date: '2026-12-31', time: '20:00', cat: 'personal', prio: 'normal', note: '', done: false },
      { id: 't11', title: '上线 OpsTool 0.3.0', date: '2026-12-18', time: '10:00', cat: 'work', prio: 'urgent', note: '', done: true },
      { id: 't12', title: '清理服务器磁盘空间', date: '2026-12-22', time: '14:30', cat: 'ops', prio: 'normal', note: '', done: true },
      { id: 't13', title: '学习 Vue3 组合式 API', date: '2026-12-15', time: '17:00', cat: 'study', prio: 'normal', note: '', done: true },
      { id: 't14', title: '巡检机房与交换机', date: '2026-12-26', time: '09:00', cat: 'ops', prio: 'normal', note: '', done: true },
      { id: 't15', title: '整理云笔记与知识库', date: '2026-12-27', time: '16:00', cat: 'personal', prio: 'normal', note: '', done: true },
      { id: 't16', title: '圣诞休息', date: '2026-12-25', time: '', cat: 'personal', prio: 'normal', note: '', done: true },
      { id: 't17', title: '季度规划与 OKR 对齐', date: '2027-01-05', time: '10:00', cat: 'work', prio: 'important', note: '', done: false },
      { id: 't18', title: '升级 Redis 集群节点', date: '2027-01-08', time: '22:00', cat: 'ops', prio: 'important', note: '灰度先升从节点', done: false },
      { id: 't19', title: '年度总结初稿', date: '2026-12-08', time: '15:00', cat: 'work', prio: 'normal', note: '', done: true },
      { id: 't20', title: '续费云服务器', date: '2026-12-12', time: '10:00', cat: 'ops', prio: 'urgent', note: '', done: false }
    ],
    page: 'todo',
    loaded: false,
    versionId: 'v040',
    versions: [
      {
        id: 'v040', name: 'v0.4.0', date: '2026-12-30', status: 'pending', owner: '我', desc: '日历待办 + 版本记录（本期上线内容）',
        requirements: [
          { id: 'r1', title: '日历待办视图', content: '支持月 / 周 / 日三种视图；按日期记录待办，支持增删改查、完成勾选、分类与优先级、搜索与筛选、快捷添加。\n数据保存在本机 data 目录，并纳入自动备份与坚果云同步。', owner: '我', status: 'done', prio: 'important' },
          { id: 'r2', title: '版本记录与需求管理', content: '以版本为单位归档每次上线内容：版本包含版本号、发布日期、状态、负责人、版本说明；\n版本下可挂多个需求，每个需求记录标题、内容说明、负责人、状态、优先级。\n日历在版本发布日显示版本标记，可点击跳转到版本详情。', owner: '我', status: 'doing', prio: 'important' },
          { id: 'r3', title: '上线注意事项（Markdown）', content: '每个版本维护一份 Markdown 格式的上线注意事项，左侧编辑、右侧实时预览；\n记录发布前检查、发布步骤、回滚方案等，提供标准模板一键插入。', owner: '我', status: 'doing', prio: 'normal' }
        ],
        notes: '# v0.4.0 上线注意事项\n\n## 发布前\n- [x] 备份 data/ 目录（连接、SQL 库、云笔记、待办）\n- [x] 确认后端仅监听 127.0.0.1，无抓包代理残留\n- [ ] 合并 release_0.4.0 到 master 并打 tag\n\n## 发布步骤\n1. 上传安装包并通知测试同事\n2. 升级后首次启动会自动备份到 data/backups/\n3. 检查日历待办与版本记录数据加载是否正常\n\n## 回滚方案\n- 关闭应用，将 data/backups/ 最新备份覆盖回 data/ 后重装上一版本\n\n> 注意：本版本未签名，Windows 首次运行需选择「更多信息 → 仍要运行」；macOS 需右键打开。\n\n## 验证清单\n| 模块 | 验证点 | 负责人 |\n| --- | --- | --- |\n| 日历 | 月/周/日切换、增删改待办、自动保存 | 我 |\n| 版本 | 新建版本、挂需求、编辑上线注意事项 | 我 |\n| 同步 | 待办与版本记录随备份恢复 | 我 |'
      },
      {
        id: 'v031', name: 'v0.3.1', date: '2026-12-22', status: 'online', owner: '我', desc: 'SQL 审计导出与脱敏修复',
        requirements: [
          { id: 'r4', title: 'SQL 审计导出 CSV / JSON', content: '在 SQL 审计侧边栏支持按当前筛选结果导出 CSV / JSON，并支持敏感字段脱敏。', owner: '我', status: 'done', prio: 'normal' },
          { id: 'r5', title: '审计列表右键菜单', content: '审计记录右键支持查看详情、复制 SQL、导出筛选结果。', owner: '我', status: 'done', prio: 'normal' }
        ],
        notes: '# v0.3.1 上线注意事项\n\n- 仅前端 + 审计导出接口改动，无数据结构变更\n- 发布后检查 SQL 审计侧边栏「导出 CSV / JSON」按钮与脱敏开关\n- 回滚：重新安装 v0.3.0 安装包即可'
      },
      {
        id: 'v030', name: 'v0.3.0', date: '2026-12-18', status: 'online', owner: '我', desc: '测试页抓包调试、API 请求、接口导入导出',
        requirements: [
          { id: 'r6', title: 'HTTP/HTTPS 抓包调试', content: '本机代理抓包、HTTPS 证书生成与一键信任、请求列表筛选、详情查看、复制 cURL、导出 HAR、重放到 API 请求。', owner: '我', status: 'done', prio: 'important' },
          { id: 'r7', title: 'API 请求与接口导入导出', content: '支持 Postman / OpenAPI / Swagger / YApi / HAR / Insomnia / OpsTool 备份导入与导出；目录 / 接口级导入导出。', owner: '我', status: 'done', prio: 'important' },
          { id: 'r8', title: '接口测试 MVP', content: '用例集、断言（状态码 / JSONPath / 包含 / 时间 / 响应头）、变量提取与批量运行。', owner: '我', status: 'done', prio: 'normal' }
        ],
        notes: '# v0.3.0 上线注意事项\n\n- 首次使用抓包需在「SSL 证书」中信任根证书；测试完成后请关闭系统代理\n- 升级前保留安装目录下 data/ 目录\n- 出现 TLS 报错时检查系统代理与根证书是否已还原'
      },
      {
        id: 'v050', name: 'v0.5.0', date: '2027-01-05', status: 'plan', owner: '我', desc: '日历提醒与重复待办（规划中）',
        requirements: [
          { id: 'r9', title: '待办提醒与重复规则', content: '支持每天 / 每周 / 每月重复待办，支持桌面通知提醒。', owner: '我', status: 'todo', prio: 'normal' },
          { id: 'r10', title: '版本与待办联动', content: '版本发布日自动生成待办；版本需求可直接转为待办事项。', owner: '我', status: 'todo', prio: 'normal' }
        ],
        notes: '# v0.5.0 上线注意事项（草稿）\n\n- 规划中，发布前补充'
      }
    ],
    backlog: [
      { id: 'r11', title: '待办到期桌面提醒', content: '待办设置提醒时间后，到点弹出桌面通知，支持「稍后提醒」与「标记完成」。', owner: '我', status: 'todo', prio: 'important' },
      { id: 'r12', title: '版本发布日自动生成上线待办', content: '新建或修改版本发布日期时，自动在日历对应日期生成「上线 vX.Y.Z」待办事项。', owner: '我', status: 'todo', prio: 'normal' },
      { id: 'r13', title: '需求关联外部链接 / 文档', content: '需求卡片支持附带设计稿、接口文档链接，方便评审与追溯。', owner: '待分配', status: 'doing', prio: 'normal' }
    ],
    dpTab: 'todo',
    worklogs: [
      { id: 'w1', date: '2026-12-28', reqId: 'r2', content: '开发版本与需求合并页面：完成看板 / 列表切换、需求池筛选与拖拽改状态', hours: 3.5, progress: 75 },
      { id: 'w2', date: '2026-12-28', reqId: 'r3', content: '上线注意事项接入 Vditor 即时渲染，支持模板插入与自动保存', hours: 1.5, progress: 100 },
      { id: 'w3', date: '2026-12-29', reqId: '', content: '整理发布文档：README 功能介绍、截图与 MIT License', hours: 1, progress: 80 },
      { id: 'w4', date: '2026-12-25', reqId: 'r1', content: '完成日历待办月 / 周 / 日视图与待办增删改查', hours: 4, progress: 100 },
      { id: 'w5', date: '2026-12-22', reqId: 'r4', content: 'SQL 审计导出 CSV / JSON 与敏感字段脱敏', hours: 2, progress: 100 }
    ],
    reqView: 'board',
    reqPrioFilter: 'all',
    reqSearch: ''
  }

  /* ---------- helpers ---------- */
  const $ = (s, el) => (el || document).querySelector(s)
  const $$ = (s, el) => [...(el || document).querySelectorAll(s)]
  const genId = (p) => p + Date.now().toString(36) + Math.floor(Math.random() * 1000)
  const docListeners = []
  function onDoc(type, fn, opts) {
    document.addEventListener(type, fn, opts)
    docListeners.push([type, fn, opts])
  }
  let persistTimer = null
  const CAL_UI_KEY = 'ops_cal_ui_v1'
  function readCalUi() {
    try {
      const raw = JSON.parse(localStorage.getItem(CAL_UI_KEY) || 'null')
      return raw && typeof raw === 'object' ? raw : null
    } catch (e) { return null }
  }
  function saveCalUi() {
    try {
      localStorage.setItem(CAL_UI_KEY, JSON.stringify({
        view: state.view,
        page: state.page,
        selected: state.selected,
        filter: state.filter,
        search: state.search,
        activeCats: Array.from(state.activeCats || []),
        versionId: state.versionId,
        reqView: state.reqView,
        reqPrioFilter: state.reqPrioFilter,
        reqSearch: state.reqSearch
      }))
    } catch (e) { /* ignore */ }
  }
  function saveNow() {
    saveCalUi()
    try {
      api.put('/api/plan', { todos: state.todos, versions: state.versions, backlog: state.backlog, worklogs: state.worklogs }).catch((e) => {
        toastApp('保存失败：' + ((e && e.message) || e), 'error', 4000)
      })
    } catch (e) { /* ignore */ }
  }
  function schedulePersist() {
    if (!state.loaded) return
    clearTimeout(persistTimer)
    persistTimer = setTimeout(saveNow, 450)
  }
  const pad2 = (n) => String(n).padStart(2, '0')
  function ymd(d) { return d.getFullYear() + '-' + pad2(d.getMonth() + 1) + '-' + pad2(d.getDate()) }
  function parseYmd(s) { const [y, m, d] = s.split('-').map(Number); return new Date(y, m - 1, d) }
  function addDays(d, n) { const x = new Date(d.getFullYear(), d.getMonth(), d.getDate() + n); return x }
  function startOfWeek(d) { const x = new Date(d.getFullYear(), d.getMonth(), d.getDate()); const wd = (x.getDay() + 6) % 7; return addDays(x, -wd) }
  function sameDay(a, b) { return ymd(a) === ymd(b) }
  function catOf(key) { return CATS.find((c) => c.key === key) || CATS[0] }
  function toast(msg, type) { toastApp(msg, type || 'success', 2000) }
  function escapeHtml(s) { return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c])) }

  /* ---------- 自定义日期选择器（替代原生 input[type=date]） ---------- */
  let dpePop = null
  let dpeInput = null
  let dpeCur = null
  let dpeOutside = null
  let dpeKey = null

  /* ---------- 自定义下拉选择（统一 DropSelect 风格） ---------- */
  const cselDefs = {}
  let cselPop = null
  let cselId = null
  let cselOutside = null
  let cselKey = null
  let cselWin = null
  let cselQuery = ''
  function cselNorm(options) {
    return (options || []).map((o) => {
      if (o == null) return { label: '', value: '', disabled: false, group: '' }
      if (typeof o !== 'object') return { label: String(o), value: String(o), disabled: false, group: '' }
      return {
        label: o.label == null ? String(o.value == null ? '' : o.value) : String(o.label),
        value: o.value == null ? '' : o.value,
        disabled: !!o.disabled,
        group: o.group ? String(o.group) : ''
      }
    })
  }
  function cselLabel(options, value) {
    const hit = cselNorm(options).find((o) => o.value === value)
    return hit ? hit.label : (value === '' || value == null ? '' : String(value))
  }
  function selectFieldHtml(id, options, value, opts) {
    const o = opts || {}
    cselDefs[id] = { options: cselNorm(options), searchable: !!o.searchable, placeholder: o.placeholder || '请选择' }
    const label = cselLabel(options, value)
    const ph = !label
    return '<div class="ds-root ' + (o.className || '') + '">' +
      '<input type="hidden" id="' + id + '" value="' + escapeHtml(String(value == null ? '' : value)) + '" />' +
      '<button type="button" class="ds-trigger' + (o.sm ? ' sm' : '') + '" data-csel="' + id + '" title="' + escapeHtml(label || o.placeholder || '请选择') + '">' +
      '<span class="ds-label' + (ph ? ' placeholder' : '') + '">' + escapeHtml(label || o.placeholder || '请选择') + '</span>' +
      '<svg class="ds-arrow" viewBox="0 0 24 24" width="12" height="12" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M6 9l6 6 6-6" /></svg>' +
      '</button></div>'
  }
  function timeFieldHtml(val) {
    const out = [{ label: '全天（不设置时间）', value: '' }]
    for (let h = 0; h < 24; h++) {
      for (let m = 0; m < 60; m += 30) {
        const v = String(h).padStart(2, '0') + ':' + String(m).padStart(2, '0')
        out.push({ label: v, value: v })
      }
    }
    if (val && !out.some((o) => o.value === val)) out.push({ label: val, value: val })
    return selectFieldHtml('mTime', out, val || '', { searchable: true, placeholder: '全天' })
  }
  function closeCustomSelect() {
    if (cselPop) {
      try { cselPop.remove() } catch (e) { /* ignore */ }
      cselPop = null
    }
    cselId = null
    cselQuery = ''
    if (cselOutside) { document.removeEventListener('mousedown', cselOutside, true); cselOutside = null }
    if (cselKey) { document.removeEventListener('keydown', cselKey, true); cselKey = null }
    if (cselWin) { window.removeEventListener('resize', cselWin); window.removeEventListener('scroll', cselWin, true); cselWin = null }
  }
  function bindCustomSelect(id) {
    const btn = document.querySelector('[data-csel="' + id + '"]')
    if (!btn) return
    btn.addEventListener('click', (ev) => {
      ev.stopPropagation()
      if (cselId === id && cselPop) closeCustomSelect()
      else openCustomSelect(id, btn)
    })
  }
  function openCustomSelect(id, btn) {
    closeCustomSelect()
    const def = cselDefs[id]
    if (!def) return
    cselId = id
    cselQuery = ''
    const panel = document.createElement('div')
    panel.className = 'ds-panel'
    panel.addEventListener('click', (ev) => ev.stopPropagation())
    document.body.appendChild(panel)
    cselPop = panel
    renderCselPanel(btn)
    const r = btn.getBoundingClientRect()
    const w = Math.min(Math.max(r.width, 200), Math.min(460, window.innerWidth - 16))
    let left = r.left
    if (left + w > window.innerWidth - 8) left = window.innerWidth - w - 8
    if (left < 8) left = 8
    const h = panel.offsetHeight || 280
    let top = r.bottom + 6
    if (top + h > window.innerHeight - 8 && r.top - 6 - h > 8) top = r.top - 6 - h
    else if (top + h > window.innerHeight - 8) top = Math.max(8, window.innerHeight - h - 8)
    panel.style.left = left + 'px'
    panel.style.top = top + 'px'
    panel.style.width = w + 'px'
    if (def.searchable) {
      const inp = panel.querySelector('.ds-search-input')
      if (inp) setTimeout(() => inp.focus(), 0)
    }
    cselOutside = (ev) => {
      if (panel && !panel.contains(ev.target) && ev.target !== btn && !btn.contains(ev.target)) closeCustomSelect()
    }
    cselKey = (ev) => { if (ev.key === 'Escape') { ev.stopPropagation(); closeCustomSelect() } }
    cselWin = () => closeCustomSelect()
    window.addEventListener('resize', cselWin)
    window.addEventListener('scroll', cselWin, true)
    setTimeout(() => {
      if (!cselPop) return
      document.addEventListener('mousedown', cselOutside, true)
      document.addEventListener('keydown', cselKey, true)
    }, 0)
  }
  function renderCselPanel(btn) {
    if (!cselPop || !cselId) return
    const def = cselDefs[cselId]
    if (!def) return
    const inp = document.getElementById(cselId)
    const cur = inp ? inp.value : ''
    const q = cselQuery.trim().toLowerCase()
    const all = def.options
    const list = q ? all.filter((o) => o.label.toLowerCase().includes(q) || (o.group && o.group.toLowerCase().includes(q))) : all
    const showSearch = def.searchable || all.length > 10
    let html = ''
    if (showSearch) html += '<div class="ds-search"><input class="ds-search-input" placeholder="搜索…" value="' + escapeHtml(cselQuery) + '" spellcheck="false" /></div>'
    html += '<div class="ds-list" style="max-height:280px">'
    list.forEach((o, i) => {
      const prev = i > 0 ? list[i - 1] : null
      if (o.group && (!prev || prev.group !== o.group)) html += '<div class="ds-group-label">' + escapeHtml(o.group) + '</div>'
      html += '<button type="button" class="ds-item' + (o.value === cur ? ' selected' : '') + (o.disabled ? ' disabled' : '') + '" data-csel-val="' + i + '" title="' + escapeHtml(o.label) + '"' + (o.disabled ? ' disabled' : '') + '><span class="ds-item-label">' + escapeHtml(o.label) + '</span>' + (o.value === cur ? '<svg class="ds-check" viewBox="0 0 24 24" width="13" height="13" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M20 6L9 17l-5-5" /></svg>' : '') + '</button>'
    })
    if (!list.length) html += '<div class="ds-empty">无匹配项</div>'
    html += '</div>'
    cselPop.innerHTML = html
    const search = cselPop.querySelector('.ds-search-input')
    if (search) {
      search.addEventListener('input', () => {
        cselQuery = search.value
        renderCselPanel(btn)
        const again = cselPop && cselPop.querySelector('.ds-search-input')
        if (again) {
          again.focus()
          try { again.setSelectionRange(again.value.length, again.value.length) } catch (e) { /* ignore */ }
        }
      })
      search.addEventListener('keydown', (ev) => {
        if (ev.key === 'Enter') {
          ev.preventDefault()
          const first = list.find((o) => !o.disabled)
          if (first) pickCustomSelect(first.value)
        } else if (ev.key === 'Escape') {
          ev.preventDefault()
          ev.stopPropagation()
          closeCustomSelect()
        }
      })
    }
    cselPop.querySelectorAll('[data-csel-val]').forEach((b) => {
      b.addEventListener('click', () => {
        const item = list[Number(b.dataset.cselVal)]
        if (!item || item.disabled) return
        pickCustomSelect(item.value)
      })
    })
  }
  function pickCustomSelect(val) {
    const id = cselId
    const def = def_for(id)
    const inp = id ? document.getElementById(id) : null
    if (inp) {
      inp.value = val
      try { inp.dispatchEvent(new Event('change', { bubbles: true })) } catch (e) { /* ignore */ }
    }
    const btn = id ? document.querySelector('[data-csel="' + id + '"]') : null
    if (btn && def) {
      const label = cselLabel(def.options, val)
      const span = btn.querySelector('.ds-label')
      if (span) { span.textContent = label || def.placeholder; span.classList.toggle('placeholder', !label) }
      btn.title = label || def.placeholder
    }
    closeCustomSelect()
  }
  function def_for(id) { return cselDefs[id] || null }

  function dateFieldHtml(id, value) {
    return '<div class="dpe-field"><input type="text" readonly id="' + id + '" class="dpe-input" value="' + escapeHtml(value || '') + '" placeholder="选择日期" autocomplete="off" /><span class="dpe-ico">📅</span></div>'
  }
  function closeDatePicker() {
    if (dpePop) {
      try { dpePop.remove() } catch (e) { /* ignore */ }
      dpePop = null
    }
    if (dpeOutside) {
      document.removeEventListener('mousedown', dpeOutside, true)
      dpeOutside = null
    }
    if (dpeKey) {
      document.removeEventListener('keydown', dpeKey, true)
      dpeKey = null
    }
  }
  function bindDatePicker(id) {
    const inp = $('#' + id)
    if (!inp) return
    inp.addEventListener('click', (ev) => {
      ev.stopPropagation()
      if (dpeInput === inp && dpePop) {
        closeDatePicker()
      } else {
        openDatePicker(inp)
      }
    })
    inp.addEventListener('keydown', (ev) => {
      if (ev.key === 'Enter' || ev.key === ' ' || ev.key === 'ArrowDown') {
        ev.preventDefault()
        openDatePicker(inp)
      }
    })
  }
  function openDatePicker(input) {
    closeDatePicker()
    dpeInput = input
    const val = String(input.value || '').trim()
    const base = /^\d{4}-\d{2}-\d{2}$/.test(val) ? parseYmd(val) : parseYmd(TODAY)
    dpeCur = new Date(base.getFullYear(), base.getMonth(), 1)
    const root = document.querySelector('.cal-page') || document.body
    dpePop = document.createElement('div')
    dpePop.className = 'dpe-pop'
    root.appendChild(dpePop)
    renderDatePicker(val)
    positionDatePicker(input)
    dpePop.addEventListener('click', onDpeClick)
    dpeOutside = (ev) => {
      if (dpePop && !dpePop.contains(ev.target) && ev.target !== input) closeDatePicker()
    }
    dpeKey = (ev) => {
      if (ev.key === 'Escape') {
        ev.stopPropagation()
        closeDatePicker()
      }
    }
    setTimeout(() => {
      if (!dpePop) return
      document.addEventListener('mousedown', dpeOutside, true)
      document.addEventListener('keydown', dpeKey, true)
    }, 0)
  }
  function positionDatePicker(input) {
    if (!dpePop || !input) return
    const r = input.getBoundingClientRect()
    const w = dpePop.offsetWidth || 268
    const h = dpePop.offsetHeight || 300
    let left = r.left
    if (left + w > window.innerWidth - 8) left = window.innerWidth - w - 8
    if (left < 8) left = 8
    let top = r.bottom + 6
    if (top + h > window.innerHeight - 8) top = r.top - h - 6
    if (top < 8) top = 8
    dpePop.style.left = left + 'px'
    dpePop.style.top = top + 'px'
  }
  function renderDatePicker(selVal) {
    if (!dpePop || !dpeCur) return
    const y = dpeCur.getFullYear()
    const m = dpeCur.getMonth()
    const first = new Date(y, m, 1)
    const start = startOfWeek(first)
    const today = TODAY
    let html = '<div class="dpe-head"><button type="button" class="dpe-nav" data-dpe-nav="-1" title="上个月">‹</button>' +
      '<div class="dpe-title">' + y + '年' + (m + 1) + '月</div>' +
      '<button type="button" class="dpe-nav" data-dpe-nav="1" title="下个月">›</button></div>' +
      '<div class="dpe-wds"><span>一</span><span>二</span><span>三</span><span>四</span><span>五</span><span>六</span><span>日</span></div><div class="dpe-grid">'
    for (let i = 0; i < 42; i++) {
      const d = addDays(start, i)
      const ds = ymd(d)
      const cls = ['dpe-cell']
      if (d.getMonth() !== m) cls.push('other')
      if (ds === today) cls.push('today')
      if (ds === selVal) cls.push('sel')
      html += '<button type="button" class="' + cls.join(' ') + '" data-dpe-date="' + ds + '">' + d.getDate() + '</button>'
    }
    html += '</div><div class="dpe-foot"><button type="button" class="dpe-quick primary" data-dpe-quick="today">今天</button>' +
      '<button type="button" class="dpe-quick" data-dpe-quick="tomorrow">明天</button><span class="spacer"></span>' +
      '<button type="button" class="dpe-quick" data-dpe-quick="clear">清除</button></div>'
    dpePop.innerHTML = html
  }
  function onDpeClick(ev) {
    const nav = ev.target.closest('[data-dpe-nav]')
    if (nav) {
      ev.stopPropagation()
      const dir = Number(nav.dataset.dpeNav) || 0
      dpeCur = new Date(dpeCur.getFullYear(), dpeCur.getMonth() + dir, 1)
      renderDatePicker(dpeInput ? String(dpeInput.value || '').trim() : '')
      positionDatePicker(dpeInput)
      return
    }
    const cell = ev.target.closest('[data-dpe-date]')
    if (cell) {
      ev.stopPropagation()
      pickDate(cell.dataset.dpeDate)
      return
    }
    const quick = ev.target.closest('[data-dpe-quick]')
    if (quick) {
      ev.stopPropagation()
      const q = quick.dataset.dpeQuick
      if (q === 'clear') {
        pickDate('')
      } else if (q === 'today') {
        pickDate(TODAY)
      } else if (q === 'tomorrow') {
        pickDate(ymd(addDays(parseYmd(TODAY), 1)))
      }
    }
  }
  function pickDate(ds) {
    const inp = dpeInput
    if (inp) {
      inp.value = ds
      try { inp.dispatchEvent(new Event('change', { bubbles: true })) } catch (e) { /* ignore */ }
    }
    closeDatePicker()
  }

  /* ---------- versions ---------- */
  const VER_STATUS = {
    plan: { label: '计划中', cls: 'plan' },
    dev: { label: '开发中', cls: 'dev' },
    pending: { label: '待发布', cls: 'pending' },
    online: { label: '已上线', cls: 'online' }
  }
  const REQ_STATUS = {
    todo: { label: '待开发', cls: 'st-todo' },
    doing: { label: '开发中', cls: 'st-doing' },
    testing: { label: '测试中', cls: 'st-testing' },
    done: { label: '已完成', cls: 'st-done' },
    cancel: { label: '已取消', cls: 'st-cancel' }
  }
  const REQ_PRIO = { normal: '普通', important: '重要', urgent: '紧急' }
  const NOTES_TEMPLATE = '# 上线注意事项\n\n## 发布前\n- [ ] 备份 data/ 目录（连接、SQL 库、云笔记、待办）\n- [ ] 确认系统代理已关闭，无抓包残留\n- [ ] 合并 release 分支到 master 并打 tag\n\n## 发布步骤\n1. 上传安装包并通知测试同事\n2. 升级后首次启动会自动备份到 data/backups/\n3. 检查版本记录与待办数据加载正常\n\n## 回滚方案\n- 关闭应用，将 data/backups/ 最新备份覆盖回 data/ 后重装上一版本\n\n> 注意：未签名版本 Windows 首次运行需选择「更多信息 → 仍要运行」'

  function versionOn(dateStr) { return state.versions.find((v) => v.date === dateStr) }
  function currentVersion() { return state.versions.find((v) => v.id === state.versionId) || state.versions[0] }
  function allReqEntries() {
    const out = []
    for (const v of state.versions) for (const r of v.requirements) out.push({ req: r, version: v })
    for (const r of state.backlog) out.push({ req: r, version: null })
    return out
  }
  function findReqEntry(id) { return allReqEntries().find((e) => e.req.id === id) || null }
  function reqBranchList(req) {
    if (!req || !Array.isArray(req.branches)) return []
    const out = []
    for (const b of req.branches) {
      if (b == null) continue
      if (typeof b === 'string') {
        const name = b.trim()
        if (name) out.push({ side: 'frontend', name })
      } else {
        const name = String(b.name || '').trim()
        if (!name) continue
        const side = (b.side === 'backend') ? 'backend' : 'frontend'
        out.push({ side, name })
      }
    }
    return out
  }
  function reqBranchLabel(b) {
    const side = b.side === 'backend' ? '后端' : '前端'
    return side + ' · ' + b.name
  }
  function reqServiceList(req) {
    if (!req || !Array.isArray(req.services)) return []
    return req.services.map((x) => String(x == null ? '' : x).trim()).filter(Boolean)
  }
  function reqExtraHtml(req) {
    const services = reqServiceList(req)
    const branches = reqBranchList(req)
    if (!services.length && !branches.length) return ''
    let h = '<div class="req-extra">'
    if (services.length) {
      h += '<div class="req-extra-row"><span class="req-extra-k">服务</span>' +
        services.map((x) => '<span class="req-chip svc" title="' + escapeHtml(x) + '">' + escapeHtml(x) + '</span>').join('') + '</div>'
    }
    if (branches.length) {
      h += '<div class="req-extra-row"><span class="req-extra-k">分支</span>' +
        branches.map((b) => '<span class="req-chip branch" title="' + escapeHtml(reqBranchLabel(b)) + '">' + escapeHtml(reqBranchLabel(b)) + '</span>').join('') + '</div>'
    }
    return h + '</div>'
  }
  function removeReqEntry(id) {
    for (const v of state.versions) {
      if (v.requirements.some((r) => r.id === id)) { v.requirements = v.requirements.filter((r) => r.id !== id); return }
    }
    state.backlog = state.backlog.filter((r) => r.id !== id)
  }

  function inlineMd(s) {
    let v = escapeHtml(s)
    v = v.replace(/`([^`]+)`/g, '<code>$1</code>')
    v = v.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
    v = v.replace(/\[([^\]]+)\]\(([^)]+)\)/g, '<a href="$2" target="_blank" rel="noopener" style="color:#1d4ed8">$1</a>')
    return v
  }
  function mdToHtml(md) {
    const lines = String(md || '').split('\n')
    let out = ''
    let inCode = false
    let codeBuf = []
    let inList = false
    let listTag = 'ul'
    let inQuote = false
    const closeList = () => { if (inList) { out += '</' + listTag + '>'; inList = false } }
    const closeQuote = () => { if (inQuote) { out += '</blockquote>'; inQuote = false } }
    const flush = () => { closeList(); closeQuote() }
    for (let i = 0; i < lines.length; i++) {
      const raw = lines[i]
      if (raw.trim().startsWith('```')) {
        if (inCode) { out += '<pre><code>' + escapeHtml(codeBuf.join('\n')) + '</code></pre>'; codeBuf = []; inCode = false } else { flush(); inCode = true }
        continue
      }
      if (inCode) { codeBuf.push(raw); continue }
      const line = raw.trim()
      if (!line) { flush(); continue }
      if (/^### /.test(line)) { flush(); out += '<h3>' + inlineMd(line.slice(4)) + '</h3>'; continue }
      if (/^## /.test(line)) { flush(); out += '<h2>' + inlineMd(line.slice(3)) + '</h2>'; continue }
      if (/^# /.test(line)) { flush(); out += '<h1>' + inlineMd(line.slice(2)) + '</h1>'; continue }
      if (/^> ?/.test(line)) {
        closeList()
        if (!inQuote) { out += '<blockquote>'; inQuote = true } else { out += '<br/>' }
        out += inlineMd(line.replace(/^> ?/, ''))
        continue
      }
      closeQuote()
      const task = /^- \[([ xX])\] (.*)$/.exec(line)
      if (task) {
        if (!inList || listTag !== 'ul') { closeList(); out += '<ul>'; inList = true; listTag = 'ul' }
        out += '<li class="md-check">' + (task[1].trim() ? '☑' : '☐') + ' ' + inlineMd(task[2]) + '</li>'
        continue
      }
      if (/^[-*] /.test(line)) {
        if (!inList || listTag !== 'ul') { closeList(); out += '<ul>'; inList = true; listTag = 'ul' }
        out += '<li>' + inlineMd(line.replace(/^[-*] /, '')) + '</li>'
        continue
      }
      if (/^\d+\. /.test(line)) {
        if (!inList || listTag !== 'ol') { closeList(); out += '<ol>'; inList = true; listTag = 'ol' }
        out += '<li>' + inlineMd(line.replace(/^\d+\. /, '')) + '</li>'
        continue
      }
      if (/^\|/.test(line) && /\|/.test(line.slice(1))) {
        flush()
        const rows = []
        while (i < lines.length && /^\s*\|/.test(lines[i])) { rows.push(lines[i].trim()); i++ }
        i--
        const cells = (r) => r.replace(/^\||\|$/g, '').split('|').map((c) => c.trim())
        let tbl = '<table>'
        rows.forEach((r, ri) => {
          if (ri === 1 && /^[\s:|-]+$/.test(r)) return
          const tag = ri === 0 ? 'th' : 'td'
          tbl += '<tr>' + cells(r).map((c) => '<' + tag + '>' + inlineMd(c) + '</' + tag + '>').join('') + '</tr>'
        })
        out += tbl + '</table>'
        continue
      }
      flush()
      out += '<p>' + inlineMd(line) + '</p>'
    }
    if (inCode) out += '<pre><code>' + escapeHtml(codeBuf.join('\n')) + '</code></pre>'
    flush()
    return out || '<p style="color:var(--text-faint)">（暂无内容，左侧输入 Markdown 后实时预览）</p>'
  }

  /* ---------- 工作记录 ---------- */
  function worklogsOn(dateStr) {
    return (state.worklogs || []).filter((w) => w.date === dateStr)
  }
  function totalHours(list) {
    let h = 0
    for (const w of list || []) h += Number(w.hours) || 0
    return Math.round(h * 10) / 10
  }
  function hoursText(h) {
    const n = Number(h) || 0
    return (Math.round(n * 10) / 10) + 'h'
  }
  function reqInfo(reqId) {
    if (!reqId) return null
    const entry = findReqEntry(reqId)
    if (!entry) return null
    return { title: entry.req.title, version: entry.version ? entry.version.name : '需求池' }
  }
  function reqSelectOptions() {
    const out = [{ label: '不关联需求', value: '' }]
    for (const v of state.versions) {
      if (!v.requirements.length) continue
      for (const r of v.requirements) out.push({ label: r.title, value: r.id, group: v.name + ' · ' + v.date })
    }
    if (state.backlog.length) {
      for (const r of state.backlog) out.push({ label: r.title, value: r.id, group: '需求池（未关联版本）' })
    }
    return out
  }
  function workCardHtml(w) {
    const ri = reqInfo(w.reqId)
    const prog = w.progress === '' || w.progress == null ? null : Math.max(0, Math.min(100, Number(w.progress)))
    return '<div class="wk-card" data-work-id="' + w.id + '">' +
      '<div class="wk-top"><span class="wk-hours">⏱ ' + hoursText(w.hours) + '</span>' +
      (ri ? '<span class="wk-req" title="' + escapeHtml(ri.version + ' · ' + ri.title) + '">🏷 ' + escapeHtml(ri.version) + ' · ' + escapeHtml(ri.title) + '</span>' : '<span class="wk-req none">未关联需求</span>') +
      '<span class="wk-acts"><button type="button" class="wk-act" data-work-del="' + w.id + '">删除</button></span></div>' +
      '<div class="wk-content">' + escapeHtml(w.content) + '</div>' +
      (prog !== null && !isNaN(prog) ? '<div class="wk-prog"><div class="wk-prog-bar"><i style="width:' + prog + '%"></i></div><span>' + prog + '%</span></div>' : '') +
      '</div>'
  }
  function renderWorkPane(ds) {
    const pane = $('#dpWorkPane')
    if (!pane) return
    const wlist = worklogsOn(ds)
    const hrs = totalHours(wlist)
    pane.innerHTML =
      '<div class="wk-summary"><div class="wk-sum-item"><span class="n">' + hoursText(hrs) + '</span><span class="l">当日工时</span></div>' +
      '<div class="wk-sum-item"><span class="n">' + wlist.length + '</span><span class="l">工作记录</span></div>' +
      '<span class="spacer"></span>' +
      '<button type="button" class="btn-primary wk-new-btn" data-work-add="' + ds + '">＋ 记录工作</button></div>' +
      '<div class="dp-list" id="workList">' + (wlist.length ? wlist.map((w) => workCardHtml(w)).join('') : '<div class="dp-empty"><span class="ico">📝</span>这一天还没有工作记录<br/>点击「＋ 记录工作」写下今天开发了什么、完成了多少</div>') + '</div>' +
      '<div class="dp-quick"><input id="workQuickInput" placeholder="今天做了什么？回车快速记一条（默认 1h）" /><button id="workQuickBtn">记录</button></div>'
    const inp = $('#workQuickInput')
    const qbtn = $('#workQuickBtn')
    const addQuickWork = () => {
      const content = String(inp.value || '').trim()
      if (!content) { inp.focus(); return }
      state.worklogs = state.worklogs || []
      state.worklogs.push({ id: genId('w'), date: ds, reqId: '', content, hours: 1, progress: null })
      toast('已记录工作：' + (content.length > 18 ? content.slice(0, 18) + '…' : content))
      render()
    }
    if (qbtn) qbtn.onclick = addQuickWork
    if (inp) inp.addEventListener('keydown', (ev) => { if (ev.key === 'Enter') addQuickWork() })
  }

  function visibleTodos() {
    const kw = state.search.trim().toLowerCase()
    return state.todos.filter((t) => {
      if (!state.activeCats.has(t.cat)) return false
      if (state.filter === 'today' && t.date !== state.today) return false
      if (state.filter === 'done' && !t.done) return false
      if (state.filter === 'important' && !t.done && t.prio === 'normal') return false
      if (state.filter === 'week') {
        const ws = ymd(startOfWeek(new Date())), we = ymd(addDays(startOfWeek(new Date()), 6))
        if (t.date < ws || t.date > we) return false
      }
      if (kw) {
        const hay = (t.title + ' ' + (t.note || '') + ' ' + catOf(t.cat).name).toLowerCase()
        if (!hay.includes(kw)) return false
      }
      return true
    })
  }
  function todosOn(dateStr) {
    return visibleTodos().filter((t) => t.date === dateStr).sort((a, b) => {
      if (a.done !== b.done) return a.done ? 1 : -1
      const ta = a.time || '99:99', tb = b.time || '99:99'
      return ta.localeCompare(tb)
    })
  }

  /* ---------- rendering ---------- */
  function render() {
    renderHeader()
    renderMini()
    renderSideCounts()
    renderMain()
    renderDayPanel()
    renderPage()
    if (state.loaded) schedulePersist()
  }

  function renderPage() {
    const page = state.page
    const tv = $('#todoView')
    const vv = $('#versionView')
    if (tv) tv.hidden = page !== 'todo'
    if (vv) vv.hidden = page !== 'vr'
    $$('#pageTabs button').forEach((b) => b.classList.toggle('on', b.dataset.page === page))
    if (page === 'vr') renderVersionView()
  }

  function renderHeader() {
    const c = state.cursor
    if (state.view === 'day') {
      const d = parseYmd(state.selected)
      $('#monthLabel').textContent = d.getFullYear() + '年' + (d.getMonth() + 1) + '月' + d.getDate() + '日'
    } else {
      $('#monthLabel').textContent = c.getFullYear() + '年' + (c.getMonth() + 1) + '月'
    }
    $$('#viewSeg button').forEach((b) => b.classList.toggle('on', b.dataset.view === state.view))
  }

  function renderMini() {
    const c = state.cursor
    $('#miniTitle').textContent = c.getFullYear() + '年' + (c.getMonth() + 1) + '月'
    const first = new Date(c.getFullYear(), c.getMonth(), 1)
    const start = startOfWeek(first)
    const html = ['一', '二', '三', '四', '五', '六', '日'].map((w) => '<div class="mini-wd">' + w + '</div>').join('')
    let cells = ''
    const todoDates = new Set(state.todos.filter((t) => state.activeCats.has(t.cat)).map((t) => t.date))
    for (const w of state.worklogs || []) todoDates.add(w.date)
    for (let i = 0; i < 42; i++) {
      const d = addDays(start, i)
      const ds = ymd(d)
      const cls = ['mini-day']
      if (d.getMonth() !== c.getMonth()) cls.push('other')
      if (ds === state.today) cls.push('today')
      if (ds === state.selected) cls.push('selected')
      cells += '<button class="' + cls.join(' ') + '" data-date="' + ds + '">' + d.getDate() + (todoDates.has(ds) ? '<span class="mdot"></span>' : '') + '</button>'
    }
    $('#miniGrid').innerHTML = html + cells
  }

  function renderSideCounts() {
    const all = state.todos.filter((t) => state.activeCats.has(t.cat))
    const ws = ymd(startOfWeek(new Date())), we = ymd(addDays(startOfWeek(new Date()), 6))
    $('#cntAll').textContent = all.length
    $('#cntToday').textContent = all.filter((t) => t.date === state.today && !t.done).length
    $('#cntWeek').textContent = all.filter((t) => t.date >= ws && t.date <= we && !t.done).length
    $('#cntImportant').textContent = all.filter((t) => !t.done && t.prio !== 'normal').length
    $('#cntDone').textContent = all.filter((t) => t.done).length
    $$('.side-item[data-filter]').forEach((b) => b.classList.toggle('active', b.dataset.filter === state.filter))
    $('#catList').innerHTML = CATS.map((c) => {
      const n = state.todos.filter((t) => t.cat === c.key).length
      return '<label class="cat-item"><input type="checkbox" data-cat="' + c.key + '" ' + (state.activeCats.has(c.key) ? 'checked' : '') + ' /><span class="cat-dot" style="background:' + c.color + '"></span><span>' + c.name + '</span><span class="cat-count">' + n + '</span></label>'
    }).join('')
  }

  function evChip(t, showTime) {
    const cat = catOf(t.cat)
    return '<div class="ev c-' + t.cat + (t.done ? ' done' : '') + '" data-id="' + t.id + '" title="' + escapeHtml(t.title + (t.time ? ' · ' + t.time : '') + ' · ' + cat.name) + '">' +
      '<input type="checkbox" data-check="' + t.id + '" ' + (t.done ? 'checked' : '') + ' />' +
      (showTime && t.time ? '<span class="ev-time">' + t.time + '</span>' : '') +
      '<span class="ev-title">' + escapeHtml(t.title) + '</span></div>'
  }

  function renderMain() {
    const body = $('#calBody')
    $('#wdRow').style.display = state.view === 'month' ? '' : 'none'
    if (state.view === 'month') renderMonth(body)
    else if (state.view === 'week') renderWeek(body)
    else renderDayView(body)
  }

  function renderMonth(body) {
    const c = state.cursor
    const start = startOfWeek(new Date(c.getFullYear(), c.getMonth(), 1))
    let html = '<div class="month-grid">'
    for (let i = 0; i < 42; i++) {
      const d = addDays(start, i)
      const ds = ymd(d)
      const list = todosOn(ds)
      const ver = versionOn(ds)
      const wlist = worklogsOn(ds)
      const cls = ['day-cell']
      if (d.getMonth() !== c.getMonth()) cls.push('other')
      if (ds === state.today) cls.push('today')
      if (ds === state.selected) cls.push('selected')
      if (i % 7 >= 5) cls.push('weekend')
      const max = (ver || wlist.length) ? 2 : 3
      const shown = list.slice(0, max)
      html += '<button type="button" class="' + cls.join(' ') + '" data-day="' + ds + '">'
      html += '<div class="day-top"><span class="day-num">' + d.getDate() + '</span>' +
        (ds === state.today ? '<span class="day-more-inline" style="background:rgba(32,187,54,0.1);color:#15803d">今天</span>' : '') +
        (d.getDate() === 1 ? '<span class="day-lunar">' + (d.getMonth() + 1) + '月</span>' : '') +
        '</div>'
      if (ver) {
        html += '<div class="ver-chip" data-ver="' + ver.id + '" title="' + escapeHtml(ver.name + ' · ' + ver.requirements.length + ' 个需求 · ' + VER_STATUS[ver.status].label) + '"><span class="vc-dot"></span>' + escapeHtml(ver.name) + ' · ' + ver.requirements.length + ' 个需求</div>'
      }
      if (wlist.length) {
        html += '<div class="work-chip" data-work-day="' + ds + '" title="' + escapeHtml(wlist.length + ' 条工作记录 · ' + hoursText(totalHours(wlist))) + '"><span class="wc-ico">📝</span>' + wlist.length + ' 条 · ' + hoursText(totalHours(wlist)) + '</div>'
      }
      html += '<div class="ev-list">' + shown.map((t) => evChip(t, true)).join('') + '</div>'
      if (list.length > max) html += '<div class="ev-more">还有 ' + (list.length - max) + ' 项 · 点击查看</div>'
      html += '<span class="cell-add" data-add="' + ds + '" title="在 ' + ds + ' 新建待办">＋</span>'
      html += '</button>'
    }
    html += '</div>'
    body.innerHTML = html
  }

  function renderWeek(body) {
    const base = state.view === 'week' ? startOfWeek(parseYmd(state.selected)) : parseYmd(state.selected)
    let html = '<div class="week-view">'
    for (let i = 0; i < 7; i++) {
      const d = addDays(base, i)
      const ds = ymd(d)
      const list = todosOn(ds)
      const ver = versionOn(ds)
      const wlist = worklogsOn(ds)
      html += '<div class="week-col' + (ds === state.today ? ' today' : '') + '" data-day="' + ds + '">'
      html += '<div class="week-col-head" data-day="' + ds + '"><span class="wk-wd">' + WD[d.getDay()] + '</span><span class="wk-num">' + d.getDate() + '</span></div>'
      html += '<div class="week-col-body">'
      if (ver) {
        html += '<div class="ver-chip week" data-ver="' + ver.id + '" title="' + escapeHtml(ver.name + ' · ' + ver.requirements.length + ' 个需求') + '">🚀 ' + escapeHtml(ver.name) + ' · ' + ver.requirements.length + ' 需求</div>'
      }
      if (wlist.length) {
        html += wlist.map((w) => {
          const ri = reqInfo(w.reqId)
          return '<div class="week-work" data-work-id="' + w.id + '" title="' + escapeHtml(w.content) + '"><div class="ww-top"><span class="ww-hours">📝 ' + hoursText(w.hours) + '</span>' + (ri ? '<span class="ww-req">' + escapeHtml(ri.version) + '</span>' : '') + '</div><div class="ww-content">' + escapeHtml(w.content) + '</div></div>'
        }).join('')
      }
      html += list.map((t) => {
        const cat = catOf(t.cat)
        return '<div class="week-ev c-' + t.cat + (t.done ? ' done' : '') + '" data-id="' + t.id + '">' +
          '<div class="we-time">' + (t.time || '全天') + ' · ' + cat.name + (t.prio !== 'normal' ? ' · ' + PRIO[t.prio] : '') + '</div>' +
          '<div class="we-title">' + escapeHtml(t.title) + '</div></div>'
      }).join('')
      html += '<button class="week-add" data-add="' + ds + '">＋ 添加待办</button>'
      html += '</div></div>'
    }
    html += '</div>'
    body.innerHTML = html
  }

  function renderDayView(body) {
    const ds = state.selected
    const d = parseYmd(ds)
    const list = todosOn(ds)
    let html = '<div data-day="' + ds + '" style="flex:1;min-height:0;overflow:auto;padding:14px 16px;display:flex;flex-direction:column;gap:8px">'
    const dver = versionOn(ds)
    html += '<div style="display:flex;align-items:center;gap:8px"><span style="font-size:13px;font-weight:650">' + d.getFullYear() + '年' + (d.getMonth() + 1) + '月' + d.getDate() + '日</span><span style="font-size:11.5px;color:var(--text-faint)">' + WD[d.getDay()] + (ds === state.today ? ' · 今天' : '') + ' · 共 ' + list.length + ' 项</span><span class="spacer"></span><button class="btn-primary" data-add="' + ds + '">＋ 新建待办</button></div>'
    if (dver) html += '<div class="dp-ver" data-ver="' + dver.id + '" style="margin:0"><span class="dv-ico">🚀</span><div class="dv-main"><div class="dv-name">版本 ' + escapeHtml(dver.name) + ' <span class="ver-badge ' + VER_STATUS[dver.status].cls + '" style="margin-left:4px">' + VER_STATUS[dver.status].label + '</span></div><div class="dv-sub">发布日 · 挂载 ' + dver.requirements.length + ' 个需求</div></div><span class="dv-go">查看版本 →</span></div>'
    if (!list.length) html += '<div class="dp-empty"><span class="ico">▤</span>这一天还没有待办，点击右上角「新建待办」开始记录。</div>'
    else {
      html += list.map((t) => {
        const cat = catOf(t.cat)
        return '<div class="dp-item' + (t.done ? ' done' : '') + '" data-id="' + t.id + '" style="padding:10px 12px">' +
          '<input type="checkbox" class="dp-check" data-check="' + t.id + '" ' + (t.done ? 'checked' : '') + ' />' +
          '<div class="dp-main"><div class="dp-title" style="font-size:13px">' + escapeHtml(t.title) + '</div>' +
          '<div class="dp-meta">' + (t.time ? '<span class="dp-time">' + t.time + '</span>' : '<span class="dp-time">全天</span>') +
          '<span class="dp-badge c-' + t.cat + '">' + cat.name + '</span>' +
          (t.prio !== 'normal' ? '<span class="dp-badge pr-' + t.prio + '">' + PRIO[t.prio] + '</span>' : '') + '</div>' +
          (t.note ? '<div class="dp-note">' + escapeHtml(t.note) + '</div>' : '') + '</div></div>'
      }).join('')
    }
    const wlist = worklogsOn(ds)
    html += '<div class="dv-sec-head"><span>工作记录 <span class="hint" style="font-weight:400">' + wlist.length + ' 条 · ' + hoursText(totalHours(wlist)) + '</span></span><button type="button" class="btn" data-work-add="' + ds + '">＋ 记录工作</button></div>'
    if (!wlist.length) html += '<div class="dp-empty" style="padding:14px 10px">这一天还没有工作记录，点击「记录工作」记下做了什么。</div>'
    else html += wlist.map((w) => workCardHtml(w)).join('')
    html += '</div>'
    body.innerHTML = html
  }

  function renderDayPanel() {
    const ds = state.selected
    const d = parseYmd(ds)
    const dver = versionOn(ds)
    const dv = $('#dayVersion')
    if (dv) {
      if (dver) {
        dv.hidden = false
        dv.dataset.ver = dver.id
        dv.innerHTML = '<span class="dv-ico">🚀</span><div class="dv-main"><div class="dv-name">版本 ' + escapeHtml(dver.name) + ' <span class="ver-badge ' + VER_STATUS[dver.status].cls + '" style="margin-left:4px">' + VER_STATUS[dver.status].label + '</span></div><div class="dv-sub">版本发布日 · 挂载 ' + dver.requirements.length + ' 个需求</div></div><span class="dv-go">查看版本 →</span>'
      } else {
        dv.hidden = true
        dv.innerHTML = ''
        delete dv.dataset.ver
      }
    }
    $('#dayTitle').textContent = (d.getMonth() + 1) + '月' + d.getDate() + '日'
    let sub = WD[d.getDay()]
    if (ds === state.today) sub += ' · 今天'
    const list = todosOn(ds)
    const wlist = worklogsOn(ds)
    const done = list.filter((t) => t.done).length
    $('#daySub').textContent = sub + (list.length ? ' · 待办 ' + list.length + ' 项' : '') + (wlist.length ? ' · 工作 ' + hoursText(totalHours(wlist)) : '')
    const seg = $('#dpSeg')
    if (seg) {
      seg.innerHTML = '<button type="button" data-dp-tab="todo" class="' + (state.dpTab !== 'work' ? 'on' : '') + '">待办 <span class="dp-seg-n">' + list.length + '</span></button>' +
        '<button type="button" data-dp-tab="work" class="' + (state.dpTab === 'work' ? 'on' : '') + '">工作记录 <span class="dp-seg-n">' + wlist.length + (wlist.length ? ' · ' + hoursText(totalHours(wlist)) : '') + '</span></button>'
      seg.querySelectorAll('[data-dp-tab]').forEach((b) => {
        b.onclick = () => { state.dpTab = b.dataset.dpTab; renderDayPanel() }
      })
    }
    const todoPane = $('#dpTodoPane')
    const workPane = $('#dpWorkPane')
    const onWork = state.dpTab === 'work'
    if (todoPane) todoPane.hidden = onWork
    if (workPane) workPane.hidden = !onWork
    if (onWork) {
      renderWorkPane(ds)
      return
    }
    const pct = list.length ? Math.round((done / list.length) * 100) : 0
    $('#dpBar').style.width = pct + '%'
    $('#dpProgressText').textContent = list.length ? (done === list.length ? '全部完成，干得漂亮 🎉' : '未完成 ' + (list.length - done) + ' 项') : '暂无待办'
    $('#dpDoneText').textContent = done + ' / ' + list.length
    const wrap = $('#dayList')
    if (!list.length) {
      wrap.innerHTML = '<div class="dp-empty"><span class="ico">☰</span>这一天还没有待办<br/>在下方输入框快速添加，或点击右上角 ＋</div>'
      return
    }
    wrap.innerHTML = list.map((t) => {
      const cat = catOf(t.cat)
      return '<div class="dp-item' + (t.done ? ' done' : '') + '" data-id="' + t.id + '">' +
        '<input type="checkbox" class="dp-check" data-check="' + t.id + '" ' + (t.done ? 'checked' : '') + ' />' +
        '<div class="dp-main">' +
        '<div class="dp-title">' + escapeHtml(t.title) + '</div>' +
        '<div class="dp-meta">' + (t.time ? '<span class="dp-time">' + t.time + '</span>' : '<span class="dp-time">全天</span>') +
        '<span class="dp-badge c-' + t.cat + '">' + cat.name + '</span>' +
        (t.prio !== 'normal' ? '<span class="dp-badge pr-' + t.prio + '">' + PRIO[t.prio] + '</span>' : '') +
        '</div>' +
        (t.note ? '<div class="dp-note">' + escapeHtml(t.note) + '</div>' : '') +
        '</div></div>'
    }).join('')
  }

  /* ---------- actions ---------- */
  function selectDate(ds) {
    state.selected = ds
    const d = parseYmd(ds)
    if (d.getMonth() !== state.cursor.getMonth() || d.getFullYear() !== state.cursor.getFullYear()) {
      state.cursor = new Date(d.getFullYear(), d.getMonth(), 1)
    }
    render()
  }
  function toggleTodo(id) {
    const t = state.todos.find((x) => x.id === id)
    if (!t) return
    t.done = !t.done
    render()
    toast(t.done ? '已完成：' + t.title : '已恢复为未完成：' + t.title)
  }
  function quickAdd() {
    const inp = $('#quickInput')
    const title = inp.value.trim()
    if (!title) { inp.focus(); return }
    const t = { id: genId('n'), title, date: state.selected, time: '', cat: 'work', prio: 'normal', note: '', done: false }
    // 若当天已有分类，沿用第一个分类，方便连续录入
    const first = state.todos.find((x) => x.date === state.selected && state.activeCats.has(x.cat))
    if (first) t.cat = first.cat
    state.todos.push(t)
    inp.value = ''
    render()
    toast('已添加待办：' + title)
  }

  /* ---------- modal ---------- */
  let editingId = null
  let formCat = 'work'
  let formPrio = 'normal'
  function openModal(id, presetDate) {
    editingId = id || null
    const t = id ? state.todos.find((x) => x.id === id) : null
    formCat = t ? t.cat : 'work'
    formPrio = t ? t.prio : 'normal'
    const date = t ? t.date : (presetDate || state.selected)
    $('#modalRoot').innerHTML =
      '<div class="modal-mask" id="modalMask">' +
      '<div class="modal">' +
      '<div class="modal-head"><h3>' + (t ? '编辑待办' : '新建待办') + '</h3><button class="mini-nav" id="modalX" style="border:none;background:transparent;font-size:14px;color:var(--text-faint);padding:4px 6px">✕</button></div>' +
      '<div class="modal-body">' +
      '<div class="form-row"><label>标题</label><input id="mTitle" placeholder="例如：检查 MySQL 慢查询" value="' + escapeHtml(t ? t.title : '') + '" /></div>' +
      '<div class="form-row"><label>日期</label><div class="form-2">' + dateFieldHtml('mDate', date) + timeFieldHtml(t && t.time ? t.time : '') + '</div></div>' +
      '<div class="form-row"><label>分类</label><div class="prio-grp" id="mCats">' + CATS.map((c) => '<button type="button" data-cat="' + c.key + '" class="' + (c.key === formCat ? 'on' : '') + '" style="' + (c.key === formCat ? 'background:' + c.color + '1c;border-color:' + c.color + '88;color:' + c.color + ';font-weight:650' : '') + '">' + c.name + '</button>').join('') + '</div></div>' +
      '<div class="form-row"><label>优先级</label><div class="prio-grp" id="mPrio">' + Object.keys(PRIO).map((p) => '<button type="button" data-p="' + p + '" class="' + (p === formPrio ? 'on' : '') + '">' + PRIO[p] + '</button>').join('') + '</div></div>' +
      '<div class="form-row"><label>备注</label><textarea id="mNote" placeholder="补充说明、子步骤、链接…">' + escapeHtml(t ? t.note || '' : '') + '</textarea></div>' +
      '</div>' +
      '<div class="modal-foot">' +
      (t ? '<button class="btn-danger" id="mDelete">删除</button>' : '') +
      '<span class="spacer"></span>' +
      '<button class="btn" id="mCancel">取消</button>' +
      '<button class="btn-primary" id="mSave">' + (t ? '保存修改' : '创建待办') + '</button>' +
      '</div></div></div>'
    setTimeout(() => { const i = $('#mTitle'); if (i) i.focus() }, 30)
    bindModal()
  }
  function bindModal() {
    bindDatePicker('mDate')
    bindCustomSelect('mTime')
    const mask = $('#modalMask')
    mask.addEventListener('click', (e) => { if (e.target === mask) closeModal() })
    $('#modalX').onclick = closeModal
    $('#mCancel').onclick = closeModal
    $$('#mCats button').forEach((b) => {
      b.onclick = () => {
        formCat = b.dataset.cat
        $$('#mCats button').forEach((x) => {
          const c = catOf(x.dataset.cat)
          const on = x === b
          x.className = on ? 'on' : ''
          x.style.cssText = on ? 'background:' + c.color + '1c;border-color:' + c.color + '88;color:' + c.color + ';font-weight:650' : ''
        })
      }
    })
    $$('#mPrio button').forEach((b) => {
      b.onclick = () => {
        formPrio = b.dataset.p
        $$('#mPrio button').forEach((x) => x.classList.toggle('on', x === b))
      }
    })
    $('#mSave').onclick = saveModal
    if ($('#mDelete')) $('#mDelete').onclick = () => {
      if (!editingId) return
      const t = state.todos.find((x) => x.id === editingId)
      state.todos = state.todos.filter((x) => x.id !== editingId)
      closeModal()
      render()
      toast('已删除待办：' + (t ? t.title : ''))
    }
    mask.addEventListener('keydown', (e) => {
      if (e.key === 'Escape') closeModal()
      if (e.key === 'Enter' && (e.target.id === 'mTitle' || e.target.id === 'mDate' || e.target.id === 'mTime')) saveModal()
    })
  }
  function closeModal() { closeDatePicker(); closeCustomSelect(); $('#modalRoot').innerHTML = '' }
  function saveModal() {
    const title = $('#mTitle').value.trim()
    if (!title) { toast('请输入待办标题'); $('#mTitle').focus(); return }
    const date = $('#mDate').value
    if (!date) { toast('请选择日期'); return }
    const data = { title, date, time: $('#mTime').value, cat: formCat, prio: formPrio, note: $('#mNote').value.trim() }
    if (editingId) {
      const t = state.todos.find((x) => x.id === editingId)
      Object.assign(t, data)
      toast('已保存修改：' + title)
    } else {
      state.todos.push({ id: genId('n'), done: false, ...data })
      toast('已创建待办：' + title)
    }
    state.selected = date
    closeModal()
    render()
  }

  /* ---------- events ---------- */
  /* ---------- version page ---------- */
  function openVersion(id) {
    if (id) state.versionId = id
    state.page = 'vr'
    render()
  }
  const KB_COLS = [
    { key: 'todo', label: '待开发', color: '#94a3b8' },
    { key: 'doing', label: '开发中', color: '#3b82f6' },
    { key: 'testing', label: '测试中', color: '#a855f7' },
    { key: 'done', label: '已完成', color: '#22c55e' },
    { key: 'cancel', label: '已取消', color: '#ef4444' }
  ]

  /* ---------- 上线注意事项：Vditor 即时渲染（Typora 风格，与云笔记一致） ---------- */
  let notesVditor = null
  let notesVditing = false

  function applyNotesVdTheme() {
    if (!notesVditor) return
    try {
      const dark = resolveTheme() === 'dark'
      notesVditor.setTheme(dark ? 'dark' : 'classic', dark ? 'dark' : 'light', dark ? 'native' : 'github')
    } catch (e) { /* ignore */ }
  }

  function destroyNotesVditor() {
    if (!notesVditor) return
    try { notesVditor.destroy() } catch (e) { /* ignore */ }
    notesVditor = null
  }

  function mountNotesEditor(v) {
    const el = $('#verNotesWrap')
    if (!el) {
      destroyNotesVditor()
      return
    }
    destroyNotesVditor()
    notesVditing = true
    try {
      notesVditor = new Vditor(el, {
        mode: 'ir',
        cdn: '/vditor',
        value: v.notes || '',
        height: '420px',
        minHeight: 260,
        placeholder: '# ' + (v.name || '版本') + ' 上线注意事项\n\n## 发布前\n- [ ] 备份 data/ 目录\n- [ ] ...',
        cache: { enable: false },
        icon: 'ant',
        toolbar: ['headings', 'bold', 'italic', 'strike', '|', 'list', 'ordered-list', 'check', 'outdent', 'indent', '|', 'quote', 'line', 'code', 'inline-code', 'link', 'table', '|', 'undo', 'redo'],
        toolbarConfig: { pin: true },
        outline: { enable: false },
        preview: { delay: 100, hljs: { style: 'github', lineNumber: false } },
        input: (value) => {
          if (notesVditing) return
          const cur = state.versions.find((x) => x.id === state.versionId)
          if (cur && cur.id === v.id && cur.notes !== value) {
            cur.notes = value
            schedulePersist()
          }
        },
        after: () => {
          notesVditing = false
          applyNotesVdTheme()
        }
      })
    } catch (e) {
      notesVditor = null
      toast('Markdown 编辑器初始化失败：' + ((e && e.message) || e), 'error', 4000)
    }
  }

  function renderVersionView() {
    const wrap = $('#versionView')
    if (!wrap) return
    const vid = state.versionId
    const entries = allReqEntries()
    const kw = state.reqSearch.trim().toLowerCase()
    const curVer = state.versions.find((v) => v.id === vid) || null
    const isAll = vid === 'all'
    const isBacklog = vid === 'backlog'
    const filtered = entries.filter(({ req, version }) => {
      if (isBacklog) {
        if (version) return false
      } else if (curVer) {
        if (!version || version.id !== curVer.id) return false
      }
      if (state.reqPrioFilter !== 'all' && req.prio !== state.reqPrioFilter) return false
      if (kw) {
        const hay = [
          req.title, req.content, req.owner, version ? version.name : '需求池',
          reqServiceList(req).join(' '), reqBranchList(req).map(reqBranchLabel).join(' ')
        ].join(' ').toLowerCase()
        if (!hay.includes(kw)) return false
      }
      return true
    })
    const prioCount = { urgent: 0, important: 0, normal: 0 }
    entries.forEach(({ req }) => { if (prioCount[req.prio] != null) prioCount[req.prio]++ })

    // ----- left sidebar: 需求视图 + 版本列表 -----
    const sorted = [...state.versions].sort((a, b) => b.date.localeCompare(a.date))
    let left = '<aside class="card ver-side"><div class="vs-head"><span class="vs-title">版本与需求</span><button class="btn" id="newVerBtn" style="height:26px;padding:0 9px;font-size:11.5px">＋ 新建版本</button></div>' +
      '<input class="input rs-search" id="vrSearch" placeholder="搜索需求标题 / 内容 / 负责人" value="' + escapeHtml(state.reqSearch) + '" />' +
      '<div class="vr-top-views">' +
      '<button class="rs-item' + (isAll ? ' active' : '') + '" data-version="all"><span>📋 全部需求</span><span class="n">' + entries.length + '</span></button>' +
      '<button class="rs-item' + (isBacklog ? ' active' : '') + '" data-version="backlog"><span>📥 需求池（未关联）</span><span class="n">' + state.backlog.length + '</span></button>' +
      '</div>' +
      '<div class="vr-prio-row">' +
      '<button class="vr-prio' + (state.reqPrioFilter === 'all' ? ' on' : '') + '" data-rp="all">全部</button>' +
      '<button class="vr-prio' + (state.reqPrioFilter === 'urgent' ? ' on' : '') + '" data-rp="urgent">紧急 ' + prioCount.urgent + '</button>' +
      '<button class="vr-prio' + (state.reqPrioFilter === 'important' ? ' on' : '') + '" data-rp="important">重要 ' + prioCount.important + '</button>' +
      '<button class="vr-prio' + (state.reqPrioFilter === 'normal' ? ' on' : '') + '" data-rp="normal">普通 ' + prioCount.normal + '</button>' +
      '</div>' +
      '<div class="vs-sec-h">版本列表 <span class="hint" style="font-weight:400">' + state.versions.length + ' 个</span></div>' +
      '<div class="vs-list">'
    left += sorted.map((v) => {
      const st = VER_STATUS[v.status] || VER_STATUS.plan
      const done = v.requirements.filter((r) => r.status === 'done').length
      return '<div class="vs-item' + (curVer && v.id === curVer.id ? ' active' : '') + '" data-version="' + v.id + '">' +
        '<div class="vs-top"><span class="vs-name">' + escapeHtml(v.name) + '</span><span class="ver-badge ' + st.cls + '">' + st.label + '</span><span class="vs-date">' + v.date + '</span></div>' +
        '<div class="vs-desc">' + escapeHtml(v.desc || '（无版本说明）') + '</div>' +
        '<div class="vs-meta"><span>需求 ' + v.requirements.length + ' 个</span><span>·</span><span>已完成 ' + done + '</span><span>·</span><span>负责人 ' + escapeHtml(v.owner || '—') + '</span></div></div>'
    }).join('')
    left += '</div><div class="ver-side-foot">版本与需求合并管理：左侧选择版本查看该版本的需求看板与上线注意事项；「全部需求 / 需求池」汇总所有需求，可拖拽修改状态，点击卡片编辑或调整所属版本。</div></aside>'

    // ----- requirement section (看板 / 列表) -----
    const secHtml = (list, opts) => {
      const showVerTag = opts.showVerTag
      let h = '<div class="vd-sec"><div class="vd-sec-head"><span class="vd-sec-title">需求</span><span class="vd-sec-sub">' + list.length + ' 个需求' + (kw ? '（已按搜索过滤）' : '') + ' · 拖拽卡片修改状态</span>' +
        '<div class="seg" id="reqViewSeg" style="margin-left:6px"><button data-rv="board" class="' + (state.reqView === 'board' ? 'on' : '') + '">看板</button><button data-rv="list" class="' + (state.reqView === 'list' ? 'on' : '') + '">列表</button></div>' +
        '<span class="spacer"></span>' +
        '<button class="btn-primary" id="addReqBtn" style="height:28px;padding:0 11px;font-size:12px">＋ 添加需求</button></div><div class="vd-sec-body">'
      if (!list.length) {
        h += '<div class="req-empty">' + (entries.length ? '没有匹配的需求，请调整搜索或筛选条件' : '还没有需求，点击右上角「＋ 添加需求」') + '</div>'
      } else if (state.reqView === 'list') {
        h += '<div class="req-list">' + list.map(({ req, version }, i) => {
          const rs = REQ_STATUS[req.status] || REQ_STATUS.todo
          return '<div class="req-card' + (req.status === 'done' ? ' done' : '') + '"><div class="req-top"><span class="req-idx">' + (i + 1) + '</span><span class="req-title">' + escapeHtml(req.title) + '</span>' +
            '<span class="req-badge ' + rs.cls + '">' + rs.label + '</span>' +
            (req.prio && req.prio !== 'normal' ? '<span class="req-badge pr-' + req.prio + '">' + (REQ_PRIO[req.prio] || req.prio) + '</span>' : '') +
            (showVerTag ? (version ? '<span class="kb-ver">🏷 ' + escapeHtml(version.name) + ' · ' + version.date + '</span>' : '<span class="kb-ver none">未关联版本</span>') : '') +
            '<span class="req-actions"><button class="btn" data-edit-req="' + req.id + '" style="height:24px;padding:0 8px;font-size:11px">编辑</button><button class="btn-danger" data-del-req="' + req.id + '" style="height:24px;padding:0 8px;font-size:11px">删除</button></span></div>' +
            '<div class="req-content">' + escapeHtml(req.content || '（暂无内容说明）') + '</div>' +
            reqExtraHtml(req) +
            '<div class="req-meta"><span>负责人：' + escapeHtml(req.owner || '—') + '</span></div></div>'
        }).join('') + '</div>'
      } else {
        h += '<div class="req-board">' + KB_COLS.map((col) => {
          const colList = list.filter(({ req }) => req.status === col.key)
          return '<div class="kb-col" data-col="' + col.key + '"><div class="kb-head"><span class="kb-dot" style="background:' + col.color + '"></span><span class="kb-title">' + col.label + '</span><span class="kb-count">' + colList.length + '</span></div><div class="kb-body">' +
            (colList.length ? colList.map(({ req, version }) => {
              const rs = REQ_STATUS[req.status] || REQ_STATUS.todo
              return '<div class="kb-card" draggable="true" data-req="' + req.id + '"><div class="kb-card-top"><span class="req-badge ' + rs.cls + '">' + rs.label + '</span>' +
                (req.prio && req.prio !== 'normal' ? '<span class="req-badge pr-' + req.prio + '">' + (REQ_PRIO[req.prio] || req.prio) + '</span>' : '') +
                '<span class="kb-actions"><button class="kb-mini" data-edit-req="' + req.id + '">编辑</button><button class="kb-mini" data-del-req="' + req.id + '">删除</button></span></div>' +
                '<div class="kb-card-title">' + escapeHtml(req.title) + '</div>' +
                '<div class="kb-card-content">' + escapeHtml(req.content || '（暂无内容说明）') + '</div>' +
                reqExtraHtml(req) +
                '<div class="kb-card-foot">' + (showVerTag ? (version ? '<span class="kb-ver">🏷 ' + escapeHtml(version.name) + ' · ' + version.date + '</span>' : '<span class="kb-ver none">未关联版本</span>') : '') + '<span>负责人 ' + escapeHtml(req.owner || '—') + '</span></div></div>'
            }).join('') : '<div class="kb-empty">暂无需求</div>') +
            '</div></div>'
        }).join('') + '</div>'
      }
      h += '</div></div>'
      return h
    }

    let right = ''
    if (curVer) {
      const v = curVer
      const st = VER_STATUS[v.status] || VER_STATUS.plan
      const total = v.requirements.length
      const done = v.requirements.filter((r) => r.status === 'done').length
      const doing = v.requirements.filter((r) => r.status === 'doing').length
      const testing = v.requirements.filter((r) => r.status === 'testing').length
      right = '<section class="card ver-detail"><div class="vd-scroll">' +
        '<div class="vd-head"><div><div style="display:flex;align-items:center;gap:9px;flex-wrap:wrap"><span class="vd-name">' + escapeHtml(v.name) + '</span><span class="ver-badge ' + st.cls + '">' + st.label + '</span></div><div class="vd-sub">发布日期 ' + v.date + ' · 负责人 ' + escapeHtml(v.owner || '—') + ' · 共 ' + total + ' 个需求</div></div>' +
        '<div class="vd-actions">' + selectFieldHtml('vdStatus', Object.keys(VER_STATUS).map((k) => ({ label: '状态：' + VER_STATUS[k].label, value: k })), v.status, { className: 'vd-status-select' }) + '<button class="btn" id="verSvcBranchBtn" title="查看当前版本所有需求的涉及服务与开发分支" style="height:29px;padding:0 10px;font-size:12px">服务 / 分支</button><button class="btn" id="editVerBtn">编辑版本</button><button class="btn-danger" id="delVerBtn" style="height:29px;padding:0 11px;font-size:12px">删除版本</button></div></div>' +
        '<p class="vd-desc">' + escapeHtml(v.desc || '（暂无版本说明）') + '</p>' +
        '<div class="vd-stats"><div class="vd-stat"><span class="n">' + total + '</span><span class="l">需求总数</span></div><div class="vd-stat"><span class="n" style="color:#1d4ed8">' + doing + '</span><span class="l">开发中</span></div><div class="vd-stat"><span class="n" style="color:#7c3aed">' + testing + '</span><span class="l">测试中</span></div><div class="vd-stat"><span class="n" style="color:#15803d">' + done + '</span><span class="l">已完成</span></div><div class="vd-stat"><span class="n">' + (v.notes || '').split('\n').filter((x) => x.trim()).length + '</span><span class="l">上线注意事项行数</span></div></div>' +
        secHtml(filtered, { showVerTag: false }) +
        '<div class="vd-sec"><div class="vd-sec-head"><span class="vd-sec-title">上线注意事项</span><span class="vd-sec-sub">Markdown · 即时渲染（Typora 风格），边写边看</span><span class="spacer"></span><button class="btn" id="notesTplBtn" style="height:26px;padding:0 9px;font-size:11.5px">插入模板</button></div><div class="vd-sec-body"><div class="vd-notes-wrap"><div id="verNotesWrap" class="vd-notes-editor"></div></div><div class="md-hint">直接输入 Markdown：标题、列表、任务清单(- [ ] / - [x])、表格、代码块、引用会即时渲染；内容随版本自动保存。</div></div></div>' +
        '</div></section>'
    } else {
      const title = isBacklog ? '需求池（未关联版本）' : '全部需求'
      const sub = isBacklog ? '暂未分配到版本的需求 · 可在编辑需求时选择所属版本' : '跨版本汇总所有需求 · 点击卡片可修改所属版本'
      const todoN = filtered.filter(({ req }) => req.status === 'todo').length
      const doingN = filtered.filter(({ req }) => req.status === 'doing').length
      const testingN = filtered.filter(({ req }) => req.status === 'testing').length
      const doneN = filtered.filter(({ req }) => req.status === 'done').length
      right = '<section class="card ver-detail"><div class="vd-scroll vd-all-wrap">' +
        '<div class="vd-head"><div><div style="display:flex;align-items:center;gap:9px;flex-wrap:wrap"><span class="vd-name" style="font-family:var(--sans);font-size:17px">' + title + '</span><span class="ver-badge ' + (isBacklog ? 'plan' : 'dev') + '">' + (isBacklog ? '需求池' : '汇总视图') + '</span></div><div class="vd-sub">' + sub + '</div></div></div>' +
        '<div class="vd-stats"><div class="vd-stat"><span class="n">' + filtered.length + '</span><span class="l">需求总数</span></div><div class="vd-stat"><span class="n" style="color:#64748b">' + todoN + '</span><span class="l">待开发</span></div><div class="vd-stat"><span class="n" style="color:#1d4ed8">' + doingN + '</span><span class="l">开发中</span></div><div class="vd-stat"><span class="n" style="color:#7c3aed">' + testingN + '</span><span class="l">测试中</span></div><div class="vd-stat"><span class="n" style="color:#15803d">' + doneN + '</span><span class="l">已完成</span></div></div>' +
        secHtml(filtered, { showVerTag: true }) +
        '</div></section>'
    }
    wrap.innerHTML = '<div class="ver-layout">' + left + right + '</div>'
    bindVersionEvents()
    if (curVer) mountNotesEditor(curVer)
    else destroyNotesVditor()
  }

  function bindVersionEvents() {
    const wrap = $('#versionView')
    if (!wrap) return
    $$('#versionView [data-version]').forEach((el) => {
      el.onclick = () => { state.versionId = el.dataset.version; render() }
    })
    const newBtn = $('#newVerBtn')
    if (newBtn) newBtn.onclick = () => openVersionModal()
    const svcBranchBtn = $('#verSvcBranchBtn')
    if (svcBranchBtn) svcBranchBtn.onclick = () => openVersionServicesModal(state.versionId)
    const editBtn = $('#editVerBtn')
    if (editBtn) editBtn.onclick = () => { const v = state.versions.find((x) => x.id === state.versionId); if (v) openVersionModal(v.id) }
    const delBtn = $('#delVerBtn')
    if (delBtn) delBtn.onclick = async () => {
      const v = state.versions.find((x) => x.id === state.versionId)
      if (!v) return
      const reqCount = v.requirements.length
      const msg = reqCount
        ? `确定删除版本「${v.name}」吗？\n\n版本下的 ${reqCount} 个需求会移动到「需求池（未关联）」，不会丢失。`
        : `确定删除版本「${v.name}」吗？`
      if (!(await askConfirm(msg, '删除版本'))) return
      for (const r of v.requirements) {
        if (!state.backlog.some((x) => x.id === r.id)) state.backlog.push(r)
      }
      state.versions = state.versions.filter((x) => x.id !== v.id)
      state.versionId = state.versions.length ? state.versions[0].id : 'all'
      destroyNotesVditor()
      toast(`已删除版本「${v.name}」` + (reqCount ? `，${reqCount} 个需求已移到需求池` : ''))
      render()
    }
    const stSel = $('#vdStatus')
    if (stSel) stSel.onchange = () => {
      const v = state.versions.find((x) => x.id === state.versionId)
      if (!v) return
      v.status = stSel.value
      toast('版本状态已更新：' + (VER_STATUS[v.status] || {}).label)
      render()
    }
    bindCustomSelect('vdStatus')
    const search = $('#vrSearch')
    if (search) {
      search.addEventListener('input', () => {
        state.reqSearch = search.value
        renderVersionView()
        const again = $('#vrSearch')
        if (again) {
          again.focus()
          try { again.setSelectionRange(again.value.length, again.value.length) } catch (e) { /* ignore */ }
        }
      })
    }
    $$('#versionView [data-rp]').forEach((b) => {
      b.onclick = () => { state.reqPrioFilter = b.dataset.rp; renderVersionView() }
    })
    $$('#versionView #reqViewSeg button[data-rv]').forEach((b) => {
      b.onclick = () => { state.reqView = b.dataset.rv; renderVersionView() }
    })
    const addReq = $('#addReqBtn')
    if (addReq) addReq.onclick = () => {
      const vid = state.versionId
      const preset = vid !== 'all' && vid !== 'backlog' ? vid : 'backlog'
      openReqModal(null, preset)
    }
    $$('#versionView [data-edit-req]').forEach((b) => {
      b.onclick = (e) => { e.stopPropagation(); openReqModal(b.dataset.editReq) }
    })
    $$('#versionView [data-del-req]').forEach((b) => {
      b.onclick = (e) => {
        e.stopPropagation()
        const entry = findReqEntry(b.dataset.delReq)
        removeReqEntry(b.dataset.delReq)
        toast('已删除需求：' + (entry ? entry.req.title : ''))
        render()
      }
    })
    $$('#versionView .kb-card').forEach((card) => {
      card.onclick = (e) => { if (e.target.closest('button')) return; openReqModal(card.dataset.req) }
      card.addEventListener('dragstart', (e) => {
        e.dataTransfer.setData('text/plain', card.dataset.req)
        e.dataTransfer.effectAllowed = 'move'
        card.classList.add('dragging')
      })
      card.addEventListener('dragend', () => card.classList.remove('dragging'))
    })
    $$('#versionView .kb-col').forEach((col) => {
      col.addEventListener('dragover', (e) => { e.preventDefault(); col.classList.add('drag-over') })
      col.addEventListener('dragleave', () => col.classList.remove('drag-over'))
      col.addEventListener('drop', (e) => {
        e.preventDefault()
        col.classList.remove('drag-over')
        const id = e.dataTransfer.getData('text/plain')
        const entry = id ? findReqEntry(id) : null
        if (!entry) return
        const target = col.dataset.col
        if (entry.req.status === target) return
        entry.req.status = target
        toast('需求「' + entry.req.title + '」已移动到「' + (REQ_STATUS[target] || {}).label + '」')
        render()
      })
    })
    const tplBtn = $('#notesTplBtn')
    if (tplBtn) tplBtn.onclick = () => {
      const v = state.versions.find((x) => x.id === state.versionId)
      if (!v) return
      v.notes = (v.notes || '').trim() ? (v.notes.trim() + '\n\n' + NOTES_TEMPLATE) : NOTES_TEMPLATE
      toast('已插入上线注意事项模板')
      render()
    }
  }

  function openVersionServicesModal(versionId) {
    const v = state.versions.find((x) => x.id === versionId) || state.versions.find((x) => x.id === state.versionId)
    if (!v) return
    const reqs = v.requirements || []
    const svcMap = new Map()
    const brMap = new Map()
    reqs.forEach((req) => {
      const branches = reqBranchList(req)
      reqServiceList(req).forEach((sv) => {
        if (!svcMap.has(sv)) svcMap.set(sv, [])
        svcMap.get(sv).push({ req, branches })
      })
      branches.forEach((b) => {
        const key = b.side + '|' + b.name
        if (!brMap.has(key)) brMap.set(key, { side: b.side, name: b.name, reqs: [] })
        brMap.get(key).reqs.push(req)
      })
    })
    const svcRows = Array.from(svcMap.entries()).sort((a, b) => b[1].length - a[1].length || a[0].localeCompare(b[0], 'zh-CN'))
    const sideOrder = { backend: 0, frontend: 1 }
    const brRows = Array.from(brMap.values()).sort((a, b) => (sideOrder[a.side] - sideOrder[b.side]) || a.name.localeCompare(b.name, 'zh-CN'))
    const svcCopy = svcRows.map(([name, entries]) => name + (entries.length ? '：' + entries.map((e) => e.req.title).join('、') : ''))
    const brCopy = brRows.map((b) => (b.side === 'backend' ? '后端' : '前端') + ' ' + b.name + (b.reqs.length ? '：' + b.reqs.map((r) => r.title).join('、') : ''))
    const md = '# ' + v.name + ' 服务与分支汇总\n\n## 涉及服务（' + svcRows.length + '）\n' +
      (svcCopy.length ? svcCopy.map((x) => '- ' + x).join('\n') : '- 暂无') +
      '\n\n## 开发分支（' + brRows.length + '）\n' +
      (brCopy.length ? brCopy.map((x) => '- ' + x).join('\n') : '- 暂无') + '\n'
    const svcHtml = svcRows.length ? svcRows.map(([name, entries], i) =>
      '<div class="vsb-row"><div class="vsb-row-main"><span class="req-chip svc" title="' + escapeHtml(name) + '">' + escapeHtml(name) + '</span>' +
      '<span class="vsb-reqs">' + entries.map((e) => '<span class="vsb-req" title="' + escapeHtml(e.req.title) + '">' + escapeHtml(e.req.title) + '</span>').join('') + '</span></div>' +
      '<button type="button" class="btn vsb-copy" data-copy-svc="' + i + '">复制</button></div>'
    ).join('') : '<div class="vsb-empty">当前版本的需求还没有填写涉及服务</div>'
    const brHtml = brRows.length ? brRows.map((b, i) =>
      '<div class="vsb-row"><div class="vsb-row-main"><span class="req-chip branch" title="' + escapeHtml((b.side === 'backend' ? '后端 · ' : '前端 · ') + b.name) + '">' + (b.side === 'backend' ? '后端 · ' : '前端 · ') + escapeHtml(b.name) + '</span>' +
      '<span class="vsb-reqs">' + b.reqs.map((r) => '<span class="vsb-req" title="' + escapeHtml(r.title) + '">' + escapeHtml(r.title) + '</span>').join('') + '</span></div>' +
      '<button type="button" class="btn vsb-copy" data-copy-br="' + i + '">复制</button></div>'
    ).join('') : '<div class="vsb-empty">当前版本的需求还没有填写开发分支</div>'
    $('#modalRoot').innerHTML =
      '<div class="modal-mask" id="modalMask"><div class="modal" style="width:680px">' +
      '<div class="modal-head"><h3>服务与分支汇总 · ' + escapeHtml(v.name) + '</h3><button id="modalX" style="border:none;background:transparent;font-size:14px;color:var(--text-faint);padding:4px 6px">✕</button></div>' +
      '<div class="modal-body">' +
      '<div class="vsb-summary"><span class="vsb-pill">需求 <b>' + reqs.length + '</b></span><span class="vsb-pill blue">涉及服务 <b>' + svcRows.length + '</b></span><span class="vsb-pill purple">开发分支 <b>' + brRows.length + '</b></span></div>' +
      '<div class="vsb-section"><div class="vsb-sec-head"><span>涉及服务</span><span class="vsb-sec-count">' + svcRows.length + '</span><span class="spacer"></span></div><div class="vsb-rows">' + svcHtml + '</div></div>' +
      '<div class="vsb-section"><div class="vsb-sec-head"><span>开发分支</span><span class="vsb-sec-count">' + brRows.length + '</span><span class="spacer"></span></div><div class="vsb-rows">' + brHtml + '</div></div>' +
      '</div><div class="modal-foot"><span class="hint">按需求汇总当前版本，点击单行可复制</span><span class="spacer"></span><button class="btn" id="vsbCopyAll">复制全部</button><button class="btn-primary" id="vsbClose">关闭</button></div></div></div>'
    const mask = $('#modalMask')
    mask.addEventListener('click', (e) => { if (e.target === mask) closeModal() })
    $('#modalX').onclick = closeModal
    $('#vsbClose').onclick = closeModal
    $('#vsbCopyAll').onclick = () => { copyText(md); toast('已复制服务与分支汇总') }
    $$('.vsb-copy[data-copy-svc]').forEach((b) => {
      b.onclick = () => { copyText(svcCopy[Number(b.dataset.copySvc)] || ''); toast('已复制服务：' + (svcRows[Number(b.dataset.copySvc)] || [''])[0]) }
    })
    $$('.vsb-copy[data-copy-br]').forEach((b) => {
      b.onclick = () => { copyText(brCopy[Number(b.dataset.copyBr)] || ''); toast('已复制分支') }
    })
  }

  function openVersionModal(id, presetDate) {
    const v = id ? state.versions.find((x) => x.id === id) : null
    let vstatus = v ? v.status : 'plan'
    $('#modalRoot').innerHTML =
      '<div class="modal-mask" id="modalMask"><div class="modal">' +
      '<div class="modal-head"><h3>' + (v ? '编辑版本' : '新建版本') + '</h3><button id="modalX" style="border:none;background:transparent;font-size:14px;color:var(--text-faint);padding:4px 6px">✕</button></div>' +
      '<div class="modal-body">' +
      '<div class="form-row"><label>版本号</label><input id="vName" placeholder="如 v0.4.1" value="' + escapeHtml(v ? v.name : '') + '" /></div>' +
      '<div class="form-row"><label>发布日期</label>' + dateFieldHtml('vDate', v ? v.date : (presetDate || state.selected)) + '</div>' +
      '<div class="form-row"><label>负责人</label><input id="vOwner" placeholder="负责人" value="' + escapeHtml(v ? v.owner || '' : '我') + '" /></div>' +
      '<div class="form-row"><label>状态</label><div class="prio-grp" id="vStatusG">' + Object.keys(VER_STATUS).map((k) => '<button type="button" data-s="' + k + '" class="' + (vstatus === k ? 'on' : '') + '">' + VER_STATUS[k].label + '</button>').join('') + '</div></div>' +
      '<div class="form-row"><label>版本说明</label><textarea id="vDesc" placeholder="本次版本主要包含什么…">' + escapeHtml(v ? v.desc || '' : '') + '</textarea></div>' +
      '</div><div class="modal-foot"><span class="spacer"></span><button class="btn" id="mCancel">取消</button><button class="btn-primary" id="mSave">' + (v ? '保存修改' : '创建版本') + '</button></div></div></div>'
    $$('#vStatusG button').forEach((b) => {
      b.onclick = () => {
        vstatus = b.dataset.s
        $$('#vStatusG button').forEach((x) => {
          x.className = x === b ? 'on' : ''
          x.style.cssText = x === b ? 'background:rgba(124,58,237,0.12);border-color:rgba(124,58,237,0.45);color:#6d28d9;font-weight:650' : ''
        })
      }
    })
    const mask = $('#modalMask')
    mask.addEventListener('click', (e) => { if (e.target === mask) closeModal() })
    $('#modalX').onclick = closeModal
    $('#mCancel').onclick = closeModal
    bindDatePicker('vDate')
    $('#mSave').onclick = () => {
      const name = $('#vName').value.trim()
      if (!name) { toast('请输入版本号'); return }
      const date = $('#vDate').value
      if (!date) { toast('请选择发布日期'); return }
      const data = { name, date, owner: $('#vOwner').value.trim(), desc: $('#vDesc').value.trim(), status: vstatus }
      if (v) {
        Object.assign(v, data)
        toast('版本已保存：' + name)
      } else {
        const nv = { id: genId('v'), ...data, requirements: [], notes: '' }
        state.versions.push(nv)
        state.versionId = nv.id
        toast('已创建版本：' + name)
      }
      closeModal()
      render()
    }
    setTimeout(() => { const i = $('#vName'); if (i) i.focus() }, 30)
  }

  function openReqModal(reqId, presetVersionId) {
    const entry = reqId ? findReqEntry(reqId) : null
    const r = entry ? entry.req : null
    let rstatus = r ? r.status : 'todo'
    let rprio = r ? r.prio : 'normal'
    let rServices = r ? reqServiceList(r) : []
    let rBranches = r ? reqBranchList(r).map((b) => ({ side: b.side, name: b.name })) : []
    if (!rBranches.length) rBranches = [{ side: 'backend', name: '' }]
    const verOpts = [{ id: 'backlog', label: '未关联版本（需求池）' }].concat(state.versions.map((v) => ({ id: v.id, label: v.name + ' · ' + v.date + '（' + ((VER_STATUS[v.status] || {}).label || '') + '）' })))
    const curVerId = r ? (entry.version ? entry.version.id : 'backlog') : (presetVersionId || 'backlog')
    $('#modalRoot').innerHTML =
      '<div class="modal-mask" id="modalMask"><div class="modal">' +
      '<div class="modal-head"><h3>' + (r ? '编辑需求' : '新建需求') + '</h3><button id="modalX" style="border:none;background:transparent;font-size:14px;color:var(--text-faint);padding:4px 6px">✕</button></div>' +
      '<div class="modal-body">' +
      '<div class="form-row"><label>需求标题</label><input id="rTitle" placeholder="如 日历待办视图" value="' + escapeHtml(r ? r.title : '') + '" /></div>' +
      '<div class="form-row"><label>需求内容</label><textarea id="rContent" style="height:96px" placeholder="这个需求具体要做什么、验收标准…">' + escapeHtml(r ? r.content || '' : '') + '</textarea></div>' +
      '<div class="form-row"><label>负责人</label><input id="rOwner" placeholder="负责人" value="' + escapeHtml(r ? r.owner || '' : '我') + '" /></div>' +
      '<div class="form-row"><label>所属版本</label>' + selectFieldHtml('rVer', verOpts.map((o) => ({ label: o.label, value: o.id })), curVerId, { searchable: true }) + '</div>' +
      '<div class="form-row"><label>状态</label><div class="prio-grp" id="rStatusG">' + Object.keys(REQ_STATUS).map((k) => '<button type="button" data-s="' + k + '" class="' + (rstatus === k ? 'on' : '') + '">' + REQ_STATUS[k].label + '</button>').join('') + '</div></div>' +
      '<div class="form-row"><label>优先级</label><div class="prio-grp" id="rPrioG">' + Object.keys(REQ_PRIO).map((k) => '<button type="button" data-p="' + k + '" class="' + (rprio === k ? 'on' : '') + '">' + REQ_PRIO[k] + '</button>').join('') + '</div></div>' +
      '<div class="form-row form-row-top"><label>涉及服务</label><div class="req-svc-box" id="rSvcBox"><span class="req-svc-chips" id="rSvcChips"></span><input class="req-tag-input" id="rSvcInput" placeholder="输入服务名后回车添加，可逗号分隔多个" /></div></div>' +
      '<div class="form-row form-row-top"><label>开发分支</label><div class="req-branch-list" id="rBranchList"><div id="rBranchRows"></div><button type="button" class="btn btn-sm req-add-branch" id="rAddBranch">＋ 添加分支</button></div></div>' +
      '</div><div class="modal-foot"><span class="spacer"></span><button class="btn" id="mCancel">取消</button><button class="btn-primary" id="mSave">' + (r ? '保存修改' : '创建需求') + '</button></div></div></div>'

    function renderSvcChips() {
      const box = $('#rSvcChips')
      if (!box) return
      box.innerHTML = rServices.map((sv, i) => '<span class="req-svc-chip" title="' + escapeHtml(sv) + '"><span>' + escapeHtml(sv) + '</span><button type="button" data-rm-svc="' + i + '" title="移除">×</button></span>').join('')
    }
    function addServicesFromInput() {
      const inp = $('#rSvcInput')
      if (!inp) return
      const raw = inp.value || ''
      if (!raw.trim()) return
      const parts = raw.split(/[,，;；\n]+/).map((x) => x.trim()).filter(Boolean)
      let changed = false
      for (const p of parts) {
        const val = p.slice(0, 80)
        if (val && !rServices.includes(val) && rServices.length < 100) {
          rServices.push(val)
          changed = true
        }
      }
      inp.value = ''
      if (changed) renderSvcChips()
    }
    function renderBranchRows() {
      const box = $('#rBranchRows')
      if (!box) return
      if (!rBranches.length) {
        box.innerHTML = '<div class="req-branch-empty">暂无分支记录，点击下方添加</div>'
        return
      }
      box.innerHTML = rBranches.map((b, i) =>
        '<div class="req-branch-row" data-bi="' + i + '">' +
        '<span class="req-branch-side">' +
        '<button type="button" data-bside="frontend" class="' + (b.side !== 'backend' ? 'on' : '') + '">前端</button>' +
        '<button type="button" data-bside="backend" class="' + (b.side === 'backend' ? 'on' : '') + '">后端</button>' +
        '</span>' +
        '<input class="req-branch-name mono" data-bname="' + i + '" placeholder="分支名，如 feature/order-refactor" value="' + escapeHtml(b.name || '') + '" />' +
        '<button type="button" class="req-del-btn" data-del-branch="' + i + '" title="移除该分支">×</button>' +
        '</div>'
      ).join('')
      $$('#rBranchRows [data-bside]').forEach((btn) => {
        btn.onclick = () => {
          const row = btn.closest('.req-branch-row')
          const i = Number(row.dataset.bi)
          const side = btn.dataset.bside === 'backend' ? 'backend' : 'frontend'
          if (rBranches[i]) rBranches[i].side = side
          renderBranchRows()
        }
      })
      $$('#rBranchRows [data-bname]').forEach((inp) => {
        inp.oninput = () => {
          const i = Number(inp.dataset.bname)
          if (rBranches[i]) rBranches[i].name = inp.value
        }
      })
      $$('#rBranchRows [data-del-branch]').forEach((btn) => {
        btn.onclick = () => {
          const i = Number(btn.dataset.delBranch)
          rBranches.splice(i, 1)
          renderBranchRows()
        }
      })
    }
    renderSvcChips()
    renderBranchRows()
    $('#rSvcChips').onclick = (e) => {
      const btn = e.target.closest('[data-rm-svc]')
      if (!btn) return
      rServices.splice(Number(btn.dataset.rmSvc), 1)
      renderSvcChips()
    }
    $('#rSvcInput').addEventListener('keydown', (e) => {
      if (e.key === 'Enter' || e.key === ',' || e.key === '，') {
        e.preventDefault()
        addServicesFromInput()
      } else if (e.key === 'Backspace' && !e.target.value && rServices.length) {
        rServices.pop()
        renderSvcChips()
      }
    })
    $('#rSvcInput').addEventListener('blur', addServicesFromInput)
    $('#rAddBranch').onclick = () => {
      rBranches.push({ side: 'backend', name: '' })
      renderBranchRows()
      const inputs = $$('#rBranchRows .req-branch-name')
      if (inputs.length) inputs[inputs.length - 1].focus()
    }
    $$('#rStatusG button').forEach((b) => {
      b.onclick = () => {
        rstatus = b.dataset.s
        $$('#rStatusG button').forEach((x) => {
          x.className = x === b ? 'on' : ''
          x.style.cssText = x === b ? 'background:rgba(124,58,237,0.12);border-color:rgba(124,58,237,0.45);color:#6d28d9;font-weight:650' : ''
        })
      }
    })
    $$('#rPrioG button').forEach((b) => {
      b.onclick = () => {
        rprio = b.dataset.p
        $$('#rPrioG button').forEach((x) => x.classList.toggle('on', x === b))
      }
    })
    const mask = $('#modalMask')
    mask.addEventListener('click', (e) => { if (e.target === mask) closeModal() })
    $('#modalX').onclick = closeModal
    $('#mCancel').onclick = closeModal
    bindCustomSelect('rVer')
    $('#mSave').onclick = () => {
      const title = $('#rTitle').value.trim()
      if (!title) { toast('请输入需求标题'); return }
      const targetVerId = $('#rVer').value
      const targetVersion = state.versions.find((v) => v.id === targetVerId) || null
      const targetContainer = targetVersion ? targetVersion.requirements : state.backlog
      addServicesFromInput()
      const services = rServices.map((x) => String(x || '').trim()).filter(Boolean).filter((x, i, arr) => arr.indexOf(x) === i)
      const branches = []
      for (const b of rBranches) {
        const name = String(b && b.name != null ? b.name : '').trim()
        if (!name) continue
        const side = b.side === 'backend' ? 'backend' : 'frontend'
        if (!branches.some((x) => x.side === side && x.name === name)) branches.push({ side, name })
      }
      const data = { title, content: $('#rContent').value.trim(), owner: $('#rOwner').value.trim(), status: rstatus, prio: rprio, services, branches }
      if (r) {
        const oldVersion = entry.version
        const wasBacklog = !oldVersion
        const sameContainer = (wasBacklog && !targetVersion) || (oldVersion && targetVersion && oldVersion.id === targetVersion.id)
        if (!sameContainer) {
          if (wasBacklog) state.backlog = state.backlog.filter((x) => x.id !== r.id)
          else oldVersion.requirements = oldVersion.requirements.filter((x) => x.id !== r.id)
          Object.assign(r, data)
          targetContainer.push(r)
          toast('需求已保存并移动到「' + (targetVersion ? targetVersion.name : '需求池') + '」')
        } else {
          Object.assign(r, data)
          toast('需求已保存：' + title)
        }
      } else {
        targetContainer.push({ id: genId('r'), ...data })
        toast('已创建需求：' + title + (targetVersion ? '（' + targetVersion.name + '）' : '（需求池）'))
      }
      closeModal()
      render()
    }
    setTimeout(() => { const i = $('#rTitle'); if (i) i.focus() }, 30)
  }

  function openWorkModal(id, presetDate) {
    const w = id ? (state.worklogs || []).find((x) => x.id === id) : null
    const date = w ? w.date : (presetDate || state.selected)
    const hours = w && w.hours != null ? w.hours : 1
    const progress = w && w.progress != null ? w.progress : ''
    $('#modalRoot').innerHTML =
      '<div class="modal-mask" id="modalMask"><div class="modal">' +
      '<div class="modal-head"><h3>' + (w ? '编辑工作记录' : '记录工作内容') + '</h3><button id="modalX" style="border:none;background:transparent;font-size:14px;color:var(--text-faint);padding:4px 6px">✕</button></div>' +
      '<div class="modal-body">' +
      '<div class="form-row"><label>日期</label>' + dateFieldHtml('wDate', date) + '</div>' +
      '<div class="form-row"><label>关联需求</label>' + selectFieldHtml('wReq', reqSelectOptions(), w ? w.reqId || '' : '', { searchable: true }) + '</div>' +
      '<div class="form-row"><label>工作内容</label><textarea id="wContent" style="height:92px" placeholder="今天做了什么，例如：开发日历工作记录功能，完成数据模型、接口与面板，联调了增删改查">' + escapeHtml(w ? w.content || '' : '') + '</textarea></div>' +
      '<div class="form-row"><label>工时（小时）</label><input type="number" id="wHours" min="0" step="0.5" value="' + escapeHtml(String(hours)) + '" placeholder="如 2.5" /></div>' +
      '<div class="form-row"><label>完成进度（%）</label><input type="number" id="wProgress" min="0" max="100" step="5" value="' + escapeHtml(String(progress)) + '" placeholder="可选，如 80" /></div>' +
      '</div><div class="modal-foot">' +
      (w ? '<button class="btn-danger" id="wDelete">删除</button>' : '') +
      '<span class="spacer"></span><button class="btn" id="mCancel">取消</button><button class="btn-primary" id="mSave">' + (w ? '保存修改' : '保存记录') + '</button></div></div></div>'
    const mask = $('#modalMask')
    mask.addEventListener('click', (e) => { if (e.target === mask) closeModal() })
    $('#modalX').onclick = closeModal
    $('#mCancel').onclick = closeModal
    bindDatePicker('wDate')
    bindCustomSelect('wReq')
    if ($('#wDelete')) $('#wDelete').onclick = () => deleteWorklog(w.id)
    $('#mSave').onclick = () => {
      const content = $('#wContent').value.trim()
      if (!content) { toast('请填写工作内容'); $('#wContent').focus(); return }
      const dateVal = $('#wDate').value
      if (!dateVal) { toast('请选择日期'); return }
      let hv = Number($('#wHours').value)
      if (!Number.isFinite(hv) || hv < 0) hv = 0
      hv = Math.round(hv * 10) / 10
      const pRaw = String($('#wProgress').value || '').trim()
      let pv = null
      if (pRaw !== '') {
        const pn = Number(pRaw)
        if (Number.isFinite(pn)) pv = Math.max(0, Math.min(100, Math.round(pn)))
      }
      const data = { date: dateVal, reqId: $('#wReq').value || '', content, hours: hv, progress: pv }
      state.worklogs = state.worklogs || []
      if (w) {
        Object.assign(w, data)
        toast('工作记录已保存')
      } else {
        state.worklogs.push({ id: genId('w'), ...data })
        toast('已记录工作：' + hoursText(hv))
      }
      state.selected = dateVal
      state.dpTab = 'work'
      closeModal()
      render()
    }
    setTimeout(() => { const i = $('#wContent'); if (i) i.focus() }, 30)
  }
  async function deleteWorklog(id) {
    const w = (state.worklogs || []).find((x) => x.id === id)
    if (!w) return
    if (!(await askConfirm('确定删除这条工作记录吗？删除后不可恢复。', '删除工作记录'))) return
    state.worklogs = (state.worklogs || []).filter((x) => x.id !== id)
    closeModal()
    toast('已删除工作记录')
    render()
  }

  function copyText(text) {
    try {
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).catch(() => fallbackCopy(text))
        return
      }
    } catch (e) { /* ignore */ }
    fallbackCopy(text)
  }
  function fallbackCopy(text) {
    try {
      const ta = document.createElement('textarea')
      ta.value = text
      ta.style.position = 'fixed'
      ta.style.left = '-9999px'
      document.body.appendChild(ta)
      ta.select()
      document.execCommand('copy')
      ta.remove()
    } catch (e) { /* ignore */ }
  }
  function openDateCtxMenu(ev, ds) {
    if (!ds) return
    ev.preventDefault()
    ev.stopPropagation()
    if (state.selected !== ds) {
      state.selected = ds
      const d = parseYmd(ds)
      if (state.view === 'month' && (d.getMonth() !== state.cursor.getMonth() || d.getFullYear() !== state.cursor.getFullYear())) {
        state.cursor = new Date(d.getFullYear(), d.getMonth(), 1)
      }
      render()
    }
    const list = todosOn(ds)
    const pending = list.filter((t) => !t.done).length
    const d = parseYmd(ds)
    const dayLabel = (d.getMonth() + 1) + '月' + d.getDate() + '日'
    const items = [
      { icon: '＋', label: '新建待办（' + dayLabel + '）', action: () => openModal(null, ds) },
      { icon: '📝', label: '记录工作内容（' + dayLabel + '）', action: () => openWorkModal(null, ds) },
      { icon: '🚀', label: '新建版本（' + dayLabel + '发布）', action: () => openVersionModal(null, ds) },
      { sep: true },
      { icon: '📅', label: '查看当天', action: () => { state.view = 'day'; state.cursor = new Date(d.getFullYear(), d.getMonth(), 1); render() } },
      { icon: '✓', label: pending ? '完成当日全部待办（' + pending + '）' : '当日待办已全部完成', disabled: pending === 0, action: () => { todosOn(ds).forEach((t) => { t.done = true }); render(); toast('已完成 ' + dayLabel + ' 的 ' + pending + ' 项待办') } },
      { icon: '🗑', label: list.length ? '清空当日待办（' + list.length + '）' : '清空当日待办', cls: 'danger', disabled: list.length === 0, action: async () => {
        if (!(await askConfirm('确定删除 ' + dayLabel + ' 的 ' + list.length + ' 项待办吗？删除后不可恢复。', '清空当日待办'))) return
        state.todos = state.todos.filter((t) => t.date !== ds)
        render()
        toast('已清空 ' + dayLabel + ' 的待办')
      } },
      { sep: true },
      { icon: '📋', label: '复制日期（' + ds + '）', action: () => { copyText(ds); toast('已复制日期：' + ds) } }
    ]
    openCtx(ev, items)
  }

  function handlePending() {
    const p = store.calendarPending
    if (!p) return
    store.calendarPending = null
    const goDate = (ds) => {
      if (ds && /^\d{4}-\d{2}-\d{2}$/.test(ds)) {
        state.selected = ds
        const d = parseYmd(ds)
        state.cursor = new Date(d.getFullYear(), d.getMonth(), 1)
      }
    }
    if (p.action === 'new-todo') {
      state.page = 'todo'
      goDate(p.date)
      render()
      openModal(null, p.date || state.selected)
      return
    }
    if (p.action === 'new-work') {
      state.page = 'todo'
      state.dpTab = 'work'
      goDate(p.date)
      render()
      openWorkModal(null, p.date || state.selected)
      return
    }
    if (p.action === 'new-version') {
      state.page = 'vr'
      goDate(p.date)
      render()
      openVersionModal(null, p.date || state.selected)
      return
    }
    if (p.reqId) {
      state.page = 'vr'
      if (p.versionId) state.versionId = p.versionId
      state.reqSearch = p.reqTitle || ''
      state.reqPrioFilter = 'all'
      state.reqView = 'board'
      render()
      return
    }
    if (p.versionId) {
      state.page = 'vr'
      state.versionId = p.versionId
      state.reqSearch = ''
      state.reqPrioFilter = 'all'
      render()
      return
    }
    if (p.date) {
      state.page = 'todo'
      goDate(p.date)
      render()
    }
  }

  function bindGlobal() {
    onDoc('click', (e) => {
      const wDel = e.target.closest('[data-work-del]')
      if (wDel) {
        e.stopPropagation()
        deleteWorklog(wDel.dataset.workDel)
        return
      }
      const wAdd = e.target.closest('[data-work-add]')
      if (wAdd) {
        e.stopPropagation()
        openWorkModal(null, wAdd.dataset.workAdd || state.selected)
        return
      }
      const wDay = e.target.closest('[data-work-day]')
      if (wDay) {
        e.stopPropagation()
        state.dpTab = 'work'
        selectDate(wDay.dataset.workDay)
        return
      }
      const wCard = e.target.closest('[data-work-id]')
      if (wCard) {
        e.stopPropagation()
        openWorkModal(wCard.dataset.workId)
        return
      }
      const verEl = e.target.closest('[data-ver]')
      if (verEl) {
        e.stopPropagation()
        openVersion(verEl.dataset.ver)
        return
      }
      const addEl = e.target.closest('[data-add]')
      if (addEl) {
        e.stopPropagation()
        const ds = addEl.dataset.add
        if (ds) state.selected = ds
        openModal(null, ds || state.selected)
        return
      }
      const chk = e.target.closest('[data-check]')
      if (chk) {
        e.stopPropagation()
        toggleTodo(chk.dataset.check)
        return
      }
      const ev = e.target.closest('[data-id]')
      if (ev && !ev.classList.contains('week-col-head')) {
        e.stopPropagation()
        openModal(ev.dataset.id)
        return
      }
      const dayEl = e.target.closest('[data-day]')
      if (dayEl) {
        selectDate(dayEl.dataset.day)
        return
      }
      const mini = e.target.closest('.mini-day')
      if (mini && mini.dataset.date) {
        selectDate(mini.dataset.date)
        return
      }
    })
    // 月视图空白格双击新建
    onDoc('dblclick', (e) => {
      const cell = e.target.closest('.day-cell')
      if (cell && cell.dataset.day && !e.target.closest('.ev') && !e.target.closest('.work-chip') && !e.target.closest('.ver-chip')) {
        state.selected = cell.dataset.day
        openModal(null, cell.dataset.day)
      }
    })
    // 右键日历 / 日期显示快捷功能列表
    onDoc('contextmenu', (e) => {
      if (e.target.closest('.modal-mask, .dpe-pop, input, textarea, select')) return
      if (!e.target.closest('.cal-page')) return
      const el = e.target.closest('[data-day], .mini-day, .day-panel')
      if (!el) return
      let ds = ''
      if (el.classList.contains('mini-day')) ds = el.dataset.date
      else if (el.classList.contains('day-panel')) ds = state.selected
      else ds = el.dataset.day
      if (!ds || !/^\d{4}-\d{2}-\d{2}$/.test(ds)) return
      openDateCtxMenu(e, ds)
    })
    $('#pageTabs').addEventListener('click', (e) => {
      const b = e.target.closest('button[data-page]')
      if (!b) return
      state.page = b.dataset.page
      render()
    })
    $('#viewSeg').addEventListener('click', (e) => {
      const b = e.target.closest('button[data-view]')
      if (!b) return
      state.view = b.dataset.view
      if (state.view === 'week' || state.view === 'day') {
        // 以选中日期为基准
        const d = parseYmd(state.selected)
        state.cursor = new Date(d.getFullYear(), d.getMonth(), 1)
      }
      render()
    })
    $('#todayBtn').onclick = () => {
      state.selected = state.today
      const d = parseYmd(state.today)
      state.cursor = new Date(d.getFullYear(), d.getMonth(), 1)
      render()
      toast('已回到今天')
    }
    $('#prevBtn').onclick = () => shift(-1)
    $('#nextBtn').onclick = () => shift(1)
    function shift(dir) {
      if (state.view === 'month') {
        state.cursor = new Date(state.cursor.getFullYear(), state.cursor.getMonth() + dir, 1)
      } else if (state.view === 'week') {
        const d = addDays(parseYmd(state.selected), dir * 7)
        state.selected = ymd(d)
        state.cursor = new Date(d.getFullYear(), d.getMonth(), 1)
      } else {
        const d = addDays(parseYmd(state.selected), dir)
        state.selected = ymd(d)
        state.cursor = new Date(d.getFullYear(), d.getMonth(), 1)
      }
      render()
    }
    $('#miniPrev').onclick = () => { state.cursor = new Date(state.cursor.getFullYear(), state.cursor.getMonth() - 1, 1); render() }
    $('#miniNext').onclick = () => { state.cursor = new Date(state.cursor.getFullYear(), state.cursor.getMonth() + 1, 1); render() }
    $('#searchInput').addEventListener('input', (e) => { state.search = e.target.value; render() })
    $('#addBtn').onclick = () => openModal(null, state.selected)
    $('#dayAdd').onclick = () => openModal(null, state.selected)
    $('#quickAddBtn').onclick = quickAdd
    $('#quickInput').addEventListener('keydown', (e) => { if (e.key === 'Enter') quickAdd() })
    $$('.side-item[data-filter]').forEach((b) => { b.onclick = () => { state.filter = b.dataset.filter; render() } })
    // 分类 checkbox（用事件委托，因为每次 render 会重建）
    onDoc('change', (e) => {
      const cb = e.target.closest('input[data-cat]')
      if (!cb) return
      const k = cb.dataset.cat
      if (cb.checked) state.activeCats.add(k); else state.activeCats.delete(k)
      render()
    })
    onDoc('keydown', (e) => {
      if (e.key === 'Escape') { closeModal(); return }
      if (store.page !== 'calendar' || e.ctrlKey || e.metaKey || e.altKey || e.shiftKey) return
      const tgt = e.target
      const tag = tgt && tgt.tagName ? tgt.tagName.toLowerCase() : ''
      if (tag === 'input' || tag === 'textarea' || tag === 'select' || (tgt && tgt.isContentEditable)) return
      if (document.querySelector('.cal-page .modal-mask')) return
      const k = String(e.key || '').toLowerCase()
      if (k === 'n') {
        e.preventDefault()
        state.page = 'todo'
        render()
        openModal(null, state.selected)
      } else if (k === 'w') {
        e.preventDefault()
        state.page = 'todo'
        state.dpTab = 'work'
        render()
        openWorkModal(null, state.selected)
      } else if (k === 'v') {
        e.preventDefault()
        state.page = 'vr'
        render()
        openVersionModal(null, state.selected)
      } else if (k === 't') {
        e.preventDefault()
        state.selected = state.today
        const d = parseYmd(state.today)
        state.cursor = new Date(d.getFullYear(), d.getMonth(), 1)
        render()
        toast('已回到今天')
      }
    })
  }

  bindGlobal()
  ;(async () => {
    const savedUi = readCalUi()
    try {
      const res = await api.get('/api/plan')
      if (res && Array.isArray(res.todos)) state.todos = res.todos
      if (res && Array.isArray(res.versions)) state.versions = res.versions
      if (res && Array.isArray(res.backlog)) state.backlog = res.backlog
      if (res && Array.isArray(res.worklogs)) state.worklogs = res.worklogs
      if (savedUi) {
        if (['month', 'week', 'day'].includes(savedUi.view)) state.view = savedUi.view
        if (savedUi.selected && /^\d{4}-\d{2}-\d{2}$/.test(savedUi.selected)) {
          state.selected = savedUi.selected
          const sd = parseYmd(state.selected)
          state.cursor = new Date(sd.getFullYear(), sd.getMonth(), 1)
        }
        if (savedUi.page === 'vr' || savedUi.page === 'todo') state.page = savedUi.page
        if (['all', 'today', 'week', 'important', 'done'].includes(savedUi.filter)) state.filter = savedUi.filter
        if (typeof savedUi.search === 'string') state.search = savedUi.search
        if (Array.isArray(savedUi.activeCats) && savedUi.activeCats.length) {
          const cats = savedUi.activeCats.filter((k) => CATS.some((c) => c.key === k))
          if (cats.length) state.activeCats = new Set(cats)
        }
        if (savedUi.versionId && (savedUi.versionId === 'all' || savedUi.versionId === 'backlog' || state.versions.some((v) => v.id === savedUi.versionId))) {
          state.versionId = savedUi.versionId
        }
        if (['board', 'list'].includes(savedUi.reqView)) state.reqView = savedUi.reqView
        if (['all', 'urgent', 'important', 'normal'].includes(savedUi.reqPrioFilter)) state.reqPrioFilter = savedUi.reqPrioFilter
        if (typeof savedUi.reqSearch === 'string') state.reqSearch = savedUi.reqSearch
      }
      if (state.versionId !== 'all' && state.versionId !== 'backlog' && !state.versions.some((v) => v.id === state.versionId)) {
        state.versionId = state.versions.length ? state.versions[0].id : 'all'
      }
      if (!savedUi) {
        state.reqSearch = ''
        state.reqPrioFilter = 'all'
      }
    } catch (e) {
      toastApp('加载日历/版本数据失败：' + ((e && e.message) || e), 'error', 4000)
    }
    state.loaded = true
    if (store.calendarPending) handlePending()
    render()
  })()

  return {
    applyTheme: applyNotesVdTheme,
    handlePending,
    destroy() {
      saveCalUi()
      closeDatePicker()
      closeCustomSelect()
      destroyNotesVditor()
      for (const [t, f, o] of docListeners) document.removeEventListener(t, f, o)
      docListeners.length = 0
      if (persistTimer) clearTimeout(persistTimer)
      if (state.loaded) saveNow()
    }
  }
}

let instance = null
onMounted(() => { instance = initCalendarPage() })
watch(() => settings.theme, () => { if (instance) instance.applyTheme() })
watch(() => store.calendarPending, (p) => { if (p && instance) instance.handlePending() })
onBeforeUnmount(() => { if (instance) { instance.destroy(); instance = null } })
</script>

<template>
  <div class="page active cal-page">

        <div class="view-tabs" id="pageTabs">
          <button data-page="todo" class="on">📅 日历待办</button>
          <button data-page="vr">🏷 版本与需求</button>
        </div>

        <div id="todoView" class="view-pane">
        <div class="cal-head">
          <div class="cal-title">
            <h1>日历待办</h1>
            <span class="sub">按日期记录待办、运维事项与提醒 · 点击日期查看/添加</span>
          </div>
          <div class="spacer"></div>
          <div class="seg" id="viewSeg">
            <button data-view="month" class="on">月</button>
            <button data-view="week">周</button>
            <button data-view="day">日</button>
          </div>
          <button class="today-btn" id="todayBtn">今天</button>
          <button class="nav-btn" id="prevBtn" title="上一页">‹</button>
          <div class="month-label" id="monthLabel">2026年12月</div>
          <button class="nav-btn" id="nextBtn" title="下一页">›</button>
          <input class="search-box" id="searchInput" placeholder="搜索待办标题 / 备注…" />
          <button class="btn-primary" id="addBtn">＋ 新建待办</button>
        </div>

        <div class="cal-layout">
          <!-- left sidebar -->
          <aside class="cal-side">
            <div class="card mini-card">
              <div class="mini-head">
                <div class="mini-title" id="miniTitle">2026年12月</div>
                <div class="mini-nav">
                  <button id="miniPrev" title="上个月">‹</button>
                  <button id="miniNext" title="下个月">›</button>
                </div>
              </div>
              <div class="mini-grid" id="miniGrid"></div>
            </div>

            <div class="card side-card">
              <div class="side-h">快速筛选</div>
              <button class="side-item active" data-filter="all"><span class="si-ico">▤</span>全部待办<span class="si-count" id="cntAll">0</span></button>
              <button class="side-item" data-filter="today"><span class="si-ico">☀</span>今天<span class="si-count" id="cntToday">0</span></button>
              <button class="side-item" data-filter="week"><span class="si-ico">▦</span>本周<span class="si-count" id="cntWeek">0</span></button>
              <button class="side-item" data-filter="important"><span class="si-ico">!</span>重要 / 紧急<span class="si-count" id="cntImportant">0</span></button>
              <button class="side-item" data-filter="done"><span class="si-ico">✓</span>已完成<span class="si-count" id="cntDone">0</span></button>
            </div>

            <div class="card side-card">
              <div class="side-h">分类</div>
              <div id="catList"></div>
            </div>

            <div class="side-tip">
              <b>原型说明</b>：这是可点击的交互原型 —— 切换月/周/日视图、点击日期、勾选待办、双击空白格或点击 hover 出现的 ＋ 新建待办、点击待办查看/编辑详情。
            </div>
          </aside>

          <!-- main calendar -->
          <section class="cal-main">
            <div class="card cal-card">
              <div class="wd-row" id="wdRow">
                <div class="wd-cell">周一</div><div class="wd-cell">周二</div><div class="wd-cell">周三</div><div class="wd-cell">周四</div><div class="wd-cell">周五</div><div class="wd-cell weekend">周六</div><div class="wd-cell weekend">周日</div>
              </div>
              <div id="calBody" style="flex:1;min-height:0;display:flex;flex-direction:column"></div>
            </div>
          </section>

          <!-- right day panel -->
          <aside class="card day-panel">
            <div class="dp-head">
              <div>
                <div class="dp-date" id="dayTitle">12月28日</div>
                <div class="dp-sub" id="daySub">周一 · 今天</div>
              </div>
              <button class="dp-add" id="dayAdd" title="在当天新建待办">＋</button>
            </div>
            <div class="dp-ver" id="dayVersion" hidden></div>
            <div class="dp-seg" id="dpSeg"></div>
            <div id="dpTodoPane">
              <div class="dp-progress">
                <div class="dp-bar"><i id="dpBar" style="width:0%"></i></div>
                <div class="dp-progress-text"><span id="dpProgressText">未完成 0 项</span><span id="dpDoneText">0 / 0</span></div>
              </div>
              <div class="dp-list" id="dayList"></div>
              <div class="dp-quick">
                <input id="quickInput" placeholder="添加待办，回车保存" />
                <button id="quickAddBtn">添加</button>
              </div>
            </div>
            <div id="dpWorkPane" hidden></div>
          </aside>
        </div>
        </div><!-- /todoView -->

        <div id="versionView" class="view-pane" hidden></div>
  
    <div id="modalRoot"></div>
  </div>
</template>
