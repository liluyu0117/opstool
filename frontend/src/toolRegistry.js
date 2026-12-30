// Shared tool registry used by the toolbox page and the global command palette (Ctrl+K).
export const DEV_TOOLS = [
  { key: 'json', icon: '{}', name: 'JSON 解析', desc: '格式化、压缩、转义与校验 JSON' },
  { key: 'git', icon: '⑂', name: 'Git 备忘录', desc: '常用 Git 命令速查，点击即可复制' },
  { key: 'regex-note', icon: '*', name: '正则备忘录', desc: '元字符、量词、断言与常用示例速查' },
  { key: 'regex-test', icon: '⌕', name: '正则测试', desc: '实时匹配、高亮结果并查看分组' },
  { key: 'url-timing', icon: '⇥', name: 'URL 请求计时分析', desc: '测量请求响应与内容下载耗时' },
  { key: 'file-info', icon: '▤', name: '文件信息', desc: '查看文件大小、类型并计算 SHA-256' },
  { key: 'port-kill', icon: '⏻', name: '端口查杀', desc: '查询端口占用进程并按确认结束进程' },
  { key: 'chmod', icon: '⚙', name: 'Chmod 计算器', desc: 'rwx 勾选与数字 / 符号权限实时互转' },
  { key: 'cron', icon: '◷', name: 'Cron 表达式解析器', desc: '解析 5 位 Cron 表达式并推算下次执行时间' },
  { key: 'diff', icon: '±', name: '差异对比', desc: '两段文本逐行对比，高亮新增与删除' },
  { key: 'ws', icon: '⇄', name: 'WebSocket / SSE 连接', desc: '连接地址、收发消息并查看连接日志（演示）' }
]

export const CATS = [
  { key: 'dev', label: '开发', icon: '⌨', tools: DEV_TOOLS },
  {
    key: 'convert',
    label: '转换器',
    icon: '⇄',
    tools: [
      { key: 'ts', icon: '◷', name: '时间戳 ↔ 日期', desc: 'Unix 秒 / 毫秒时间戳与本机时间、ISO、UTC 互转' },
      { key: 'base64', icon: 'B64', name: 'Base64 编解码', desc: 'UTF-8 文本 Base64 编码与解码' },
      { key: 'url', icon: '%', name: 'URL 编解码', desc: 'encodeURIComponent / encodeURI 编码与解码' },
      { key: 'radix', icon: '#', name: '进制转换', desc: '二 / 八 / 十 / 十六进制互转，支持大整数' },
      { key: 'json-yaml', icon: '⇄', name: 'JSON ↔ YAML', desc: 'JSON 与 YAML 配置文件互转' },
      { key: 'naming', icon: 'Aa', name: '命名风格转换', desc: 'camelCase / snake_case / kebab-case 等风格互转' }
    ]
  },
  {
    key: 'encrypt',
    label: '加密',
    icon: '🔐',
    tools: [
      { key: 'hash', icon: '#', name: 'Hash 计算', desc: 'MD5 / SHA-1 / SHA-256 / SHA-512 哈希计算' },
      { key: 'aes', icon: '🔒', name: 'AES 加解密', desc: 'AES-GCM / AES-CBC 文本加解密（本地 WebCrypto）' },
      { key: 'jwt', icon: 'JWT', name: 'JWT 解析', desc: '解码 Header / Payload 并检查过期时间' },
      { key: 'password', icon: '🔑', name: '随机密码 / 密钥', desc: '可配置长度与字符集的随机密码生成' },
      { key: 'rsa', icon: 'RSA', name: 'RSA 密钥对生成', desc: '本地生成 RSA 2048 / 4096 公私钥 PEM' }
    ]
  },
  {
    key: 'web',
    label: 'Web',
    icon: '🌐',
    tools: [
      { key: 'http-status', icon: 'HTTP', name: 'HTTP 状态码查询', desc: '常用 HTTP 状态码含义与使用场景' },
      { key: 'url-parse', icon: '⌕', name: 'URL 解析', desc: '拆分协议、主机、路径、查询参数与锚点' },
      { key: 'ua', icon: 'UA', name: 'User-Agent 解析', desc: '识别浏览器、渲染引擎、系统与设备类型' },
      { key: 'mime', icon: 'MIME', name: 'MIME 类型查询', desc: '按扩展名查询 Content-Type' },
      { key: 'cookie', icon: '🍪', name: 'Cookie 格式化', desc: '解析 Cookie 键值、属性并规范化输出' }
    ]
  },
  {
    key: 'office',
    label: '日常办公',
    icon: '📋',
    tools: [
      { key: 'word-count', icon: '123', name: '字数统计', desc: '字符、中英文词数、行数、段落与字节数统计' },
      { key: 'todo', icon: '✓', name: '待办 / 便签', desc: '本地保存的轻量待办清单' },
      { key: 'pomodoro', icon: '🍅', name: '番茄钟', desc: '专注 25 分钟 / 休息 5 分钟倒计时' },
      { key: 'calculator', icon: '±', name: '计算器', desc: '支持括号、幂与常用函数的表达式计算' }
    ]
  }
]

export const TOOL_CATS = CATS
export const ALL_TOOLS = CATS.flatMap((c) => (c.tools || []).map((t) => ({ ...t, catKey: c.key, catLabel: c.label, catIcon: c.icon })))

