// 把 Vditor 运行时需要的静态资源复制到 public/vditor（离线可用，打包后随静态资源一起提供）
// 只需要核心资源：lute 解析器、i18n、icons、highlight.js 代码高亮、内容主题与图片；不复制 mermaid/katex/mathjax 等大型渲染库。
import fs from 'node:fs'
import path from 'node:path'

const root = path.resolve('node_modules/vditor/dist')
const out = path.resolve('public/vditor/dist')
const items = ['js/lute', 'js/i18n', 'js/icons', 'js/highlight.js', 'css/content-theme', 'images']

for (const it of items) {
  const src = path.join(root, it)
  const dst = path.join(out, it)
  if (!fs.existsSync(src)) continue
  fs.mkdirSync(path.dirname(dst), { recursive: true })
  fs.cpSync(src, dst, { recursive: true })
}
const indexCss = path.join(root, 'index.css')
if (fs.existsSync(indexCss)) {
  fs.mkdirSync(out, { recursive: true })
  fs.copyFileSync(indexCss, path.join(out, 'index.css'))
}
console.log('[copy-vditor] assets copied to public/vditor/dist')
