<script setup>
import { onMounted, onBeforeUnmount } from 'vue'

const emit = defineEmits(['close'])

const GROUPS = [
  {
    title: '全局',
    items: [
      ['Ctrl + K', '打开全局命令面板（页面 / 连接 / 笔记 / SQL / 接口 / 日历 / 工具 / 操作）'],
      ['Ctrl + F', '当前页面查找（高亮匹配，Enter 下一个，Shift+Enter 上一个）'],
      ['/', '聚焦当前页面的列表搜索框（无需点击）'],
      ['?', '打开本快捷键帮助'],
      ['Alt + 1..7', '快速切换顶部页面：首页 / 开发 / 运维 / 测试 / 工具箱 / 日历 / 设置'],
      ['Ctrl + 1 / 2 / 3', '开发页快速切换左侧：连接 / SQL 库 / 审计'],
      ['Alt + T', '快速切换浅色 / 深色主题'],
      ['Esc', '关闭查找 / 弹窗 / 右键菜单 / 关闭命令面板']
    ]
  },
  {
    title: '开发页 · MySQL / SQL',
    items: [
      ['Ctrl + Enter / F5', '执行当前查询（有选中则执行选中 SQL）'],
      ['Ctrl + S', '保存 SQL / 保存数据修改'],
      ['Ctrl + T', '新建查询页签 / 新建 API 请求页签'],
      ['Ctrl + W', '关闭当前查询页签 / API 请求页签'],
      ['F2 / Enter', '编辑选中的单元格'],
      ['Insert', '在表格中新增一行'],
      ['Ctrl + C / Ctrl + V', '复制 / 粘贴选中单元格（TSV，可批量填充）']
    ]
  },
  {
    title: 'API 请求 / 接口测试',
    items: [
      ['Ctrl + Enter', '发送当前 API 请求 / 运行当前测试用例'],
      ['Ctrl + S', '保存当前接口 / 保存测试用例'],
      ['Ctrl + T / Ctrl + W', '新建 / 关闭请求页签'],
      ['Ctrl + E', '切换当前 API 环境变量']
    ]
  },
  {
    title: '日历',
    items: [
      ['N', '新建当天待办'],
      ['W', '记录当天工作内容'],
      ['V', '新建版本'],
      ['T', '回到今天']
    ]
  },
  {
    title: 'Redis / 表格设计',
    items: [
      ['Enter', '执行命令行命令 / 确认输入'],
      ['↑ / ↓', '命令行历史记录'],
      ['Ctrl + S', '保存表结构设计']
    ]
  }
]

function onKey(e) {
  if (e.key === 'Escape') {
    e.preventDefault()
    emit('close')
  }
}
onMounted(() => window.addEventListener('keydown', onKey, true))
onBeforeUnmount(() => window.removeEventListener('keydown', onKey, true))
</script>

<template>
  <Teleport to="body">
    <div class="modal-mask shortcuts-mask" @click.self="emit('close')">
      <div class="modal shortcuts-modal">
        <div class="modal-head">
          <h3>快捷键与操作帮助</h3>
          <button class="btn btn-ghost btn-sm" @click="emit('close')">✕</button>
        </div>
        <div class="modal-body shortcuts-body">
          <div v-for="g in GROUPS" :key="g.title" class="shortcuts-group">
            <div class="shortcuts-group-title">{{ g.title }}</div>
            <div v-for="[keys, desc] in g.items" :key="keys" class="shortcuts-row">
              <span class="shortcuts-keys"><kbd v-for="k in keys.split(' + ')" :key="k">{{ k }}</kbd></span>
              <span class="shortcuts-desc">{{ desc }}</span>
            </div>
          </div>
          <div class="hint shortcuts-tip">按 <kbd>?</kbd> 可随时打开本帮助；在输入框内输入文字时，单键快捷键（N/W/V/T/? 和 /）不会触发。</div>
        </div>
        <div class="modal-foot">
          <button class="btn btn-primary" @click="emit('close')">知道了</button>
        </div>
      </div>
    </div>
  </Teleport>
</template>
