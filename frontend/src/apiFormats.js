// API 接口导入 / 导出格式转换。
// 第一版支持主流格式：
//   - 导入：Postman Collection (v2.1/v2.0)、OpenAPI 3.x、Swagger 2.0（JSON / YAML）、
//           YApi JSON、HAR、Insomnia 导出、OpsTool 备份文件
//   - 导出：Postman Collection v2.1、OpenAPI 3.0（JSON / YAML）、OpsTool 备份文件
// 所有解析与生成都在前端完成，再通过 /api/api-request/import 合并到「已保存接口」。
import yaml from 'js-yaml'
import { downloadText, fileStamp, safeFileName } from './exporters.js'

const METHODS = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE', 'HEAD', 'OPTIONS']
const HTTP_METHOD_KEYS = ['get', 'post', 'put', 'patch', 'delete', 'head', 'options']

function cleanName(s, fallback) {
  const v = String(s == null ? '' : s).replace(/\s+/g, ' ').trim()
  return (v || fallback || '未命名接口').slice(0, 120)
}

function cleanGroup(s) {
  const v = String(s == null ? '' : s).replace(/\s+/g, ' ').trim()
  return v ? v.slice(0, 40) : '默认'
}

function makeCollector(groups) {
  return (name) => {
    const g = cleanGroup(name)
    if (!groups.includes(g)) groups.push(g)
    return g
  }
}

function parseQueryString(qs) {
  const out = []
  if (!qs) return out
  for (const part of String(qs).split('&')) {
    if (!part) continue
    const i = part.indexOf('=')
    const rk = i < 0 ? part : part.slice(0, i)
    const rv = i < 0 ? '' : part.slice(i + 1)
    let k = rk
    let v = rv
    try { k = decodeURIComponent(rk.replace(/\+/g, ' ')) } catch (e) { /* ignore */ }
    try { v = decodeURIComponent(rv.replace(/\+/g, ' ')) } catch (e) { /* ignore */ }
    out.push({ key: k, value: v, enabled: true })
  }
  return out
}

function splitUrlParams(rawUrl) {
  const s = String(rawUrl || '').trim()
  const qi = s.indexOf('?')
  if (qi < 0) return { url: s, params: [] }
  let qs = s.slice(qi + 1)
  const hi = qs.indexOf('#')
  if (hi >= 0) qs = qs.slice(0, hi)
  return { url: s.slice(0, qi), params: parseQueryString(qs) }
}

function buildFullUrl(url, params) {
  const base = String(url || '')
  const enabled = (params || []).filter((p) => p && p.enabled !== false && String(p.key || '').trim())
  if (!enabled.length) return base
  const qs = enabled
    .map((p) => encodeURIComponent(String(p.key).trim()) + '=' + encodeURIComponent(p.value == null ? '' : String(p.value)))
    .join('&')
  return base + (base.includes('?') ? '&' : '?') + qs
}

function looksJson(s) {
  const t = String(s || '').trim()
  return /^[\[{]/.test(t)
}

function toPathTemplate(p) {
  return String(p || '').replace(/\{([^}/]+)\}/g, (_, n) => '{{' + String(n).trim() + '}}')
}

function joinUrl(base, path) {
  const b = String(base || '').replace(/\/+$/, '')
  let p = String(path || '')
  if (!p) p = ''
  if (b && p && !p.startsWith('/')) p = '/' + p
  return b + p
}

function mkItem(o = {}) {
  const method = METHODS.includes(String(o.method || '').toUpperCase()) ? String(o.method).toUpperCase() : 'GET'
  const rawParams = Array.isArray(o.params) ? o.params : []
  const sp = splitUrlParams(o.url || '')
  const url = sp.url
  const params = [...rawParams, ...sp.params]
    .filter((p) => p && String(p.key || '').trim())
    .map((p) => ({ key: String(p.key).trim(), value: p.value == null ? '' : String(p.value), enabled: p.enabled !== false }))
  const headers = (Array.isArray(o.headers) ? o.headers : [])
    .filter((h) => h && String(h.key || '').trim() && !/^:(authority|method|path|scheme)$/i.test(String(h.key).trim()))
    .map((h) => ({ key: String(h.key).trim(), value: h.value == null ? '' : String(h.value), enabled: h.enabled !== false }))
  let bodyType = ['none', 'json', 'form-urlencoded', 'form-data', 'raw'].includes(o.bodyType) ? o.bodyType : 'none'
  let body = o.body == null ? '' : (typeof o.body === 'string' ? o.body : JSON.stringify(o.body, null, 2))
  let rawContentType = String(o.rawContentType || 'text/plain')
  let formFields = (Array.isArray(o.formFields) ? o.formFields : [])
    .filter((f) => f && String(f.key || '').trim())
    .map((f) => ({ key: String(f.key).trim(), value: f.value == null ? '' : String(f.value), enabled: f.enabled !== false }))
  const ct = headers.find((h) => /^content-type$/i.test(h.key))
  if (bodyType === 'none' && (body || formFields.length)) {
    if (formFields.length) bodyType = 'form-urlencoded'
    else if (ct && /json/i.test(ct.value)) bodyType = 'json'
    else if (ct && /x-www-form-urlencoded/i.test(ct.value)) { bodyType = 'form-urlencoded'; formFields = parseQueryString(body); body = '' }
    else if (ct && /multipart\/form-data/i.test(ct.value)) bodyType = 'form-data'
    else if (looksJson(body)) bodyType = 'json'
    else { bodyType = 'raw'; if (ct && ct.value) rawContentType = ct.value.split(';')[0].trim() }
  }
  if (bodyType === 'form-urlencoded' && !formFields.length && body) {
    formFields = parseQueryString(body)
    body = ''
  }
  if (bodyType === 'form-urlencoded' || bodyType === 'form-data') body = ''
  const a = o.auth && typeof o.auth === 'object' ? o.auth : {}
  const auth = {
    type: ['none', 'bearer', 'basic', 'apikey'].includes(a.type) ? a.type : 'none',
    token: String(a.token == null ? '' : a.token),
    username: String(a.username == null ? '' : a.username),
    password: String(a.password == null ? '' : a.password),
    apiKeyName: String(a.apiKeyName == null ? '' : a.apiKeyName),
    apiKeyValue: String(a.apiKeyValue == null ? '' : a.apiKeyValue),
    apiKeyIn: a.apiKeyIn === 'query' ? 'query' : 'header'
  }
  const name = cleanName(o.name, method + ' ' + (url || '/'))
  return {
    name,
    group: cleanGroup(o.group),
    tags: Array.isArray(o.tags) ? o.tags.map(String).filter(Boolean) : [],
    request: { method, url, params, headers, bodyType, body, rawContentType, formFields, auth, options: { timeoutSec: 30, followRedirect: true, ignoreSsl: false } }
  }
}

function wrapResult(format, label, groups, items) {
  if (!items.length) throw new Error('文件中没有找到可导入的接口')
  const allGroups = ['默认', ...(groups || [])]
  const uniq = []
  for (const g of allGroups) {
    const n = cleanGroup(g)
    if (!uniq.includes(n)) uniq.push(n)
  }
  for (const it of items) {
    if (!uniq.includes(it.group)) uniq.push(it.group)
  }
  return { format, label, groups: uniq, items }
}

// ---------- cURL (used when a .txt file containing a curl command is imported) ----------
export function parseCurl(text) {
  let s = String(text || '').trim()
  if (!s) throw new Error('请粘贴 cURL 命令')
  s = s.replace(/\\\r?\n/g, ' ')
  const tokens = []
  let cur = ''
  let q = null
  for (let i = 0; i < s.length; i++) {
    const ch = s[i]
    if (q) {
      if (ch === q) q = null
      else if (ch === '\\' && q === '"' && i + 1 < s.length) cur += s[++i]
      else cur += ch
    } else if (ch === '"' || ch === "'") q = ch
    else if (/\s/.test(ch)) {
      if (cur) {
        tokens.push(cur)
        cur = ''
      }
    } else cur += ch
  }
  if (cur) tokens.push(cur)
  if (!tokens.length) throw new Error('不是有效的 cURL 命令')
  if (/^curl(\.exe)?$/i.test(tokens[0])) tokens.shift()
  else if (tokens[0] === '$' && /^curl/i.test(tokens[1] || '')) {
    tokens.shift()
    tokens.shift()
  } else if (/^curl/i.test(tokens[0])) tokens.shift()
  else throw new Error('不是有效的 cURL 命令（应以 curl 开头）')
  let method = ''
  let url = ''
  const headers = []
  const dataParts = []
  let user = ''
  let cookie = ''
  let getMode = false
  const next = () => tokens[++i] || ''
  for (var i = 0; i < tokens.length; i++) {
    const t = tokens[i]
    if (t === '-X' || t === '--request') method = next().toUpperCase()
    else if (t === '-H' || t === '--header') {
      const h = next()
      const ci = h.indexOf(':')
      if (ci > 0) headers.push({ key: h.slice(0, ci).trim(), value: h.slice(ci + 1).trim(), enabled: true })
    } else if (t === '-d' || t === '--data' || t === '--data-raw' || t === '--data-binary' || t === '--data-ascii' || t === '--data-urlencode') dataParts.push(next())
    else if (t === '-u' || t === '--user') user = next()
    else if (t === '-b' || t === '--cookie') cookie = next()
    else if (t === '-A' || t === '--user-agent') headers.push({ key: 'User-Agent', value: next(), enabled: true })
    else if (t === '-e' || t === '--referer') headers.push({ key: 'Referer', value: next(), enabled: true })
    else if (t === '-G' || t === '--get') getMode = true
    else if (t === '-I' || t === '--head') method = 'HEAD'
    else if (t === '--url') url = next()
    else if (t.startsWith('-')) { /* ignore unknown flags */ }
    else if (!url) url = t
  }
  if (!url) throw new Error('cURL 中未找到 URL')
  if (cookie) headers.push({ key: 'Cookie', value: cookie, enabled: true })
  let body = dataParts.join('&')
  const ctHeader = headers.find((h) => h.key.toLowerCase() === 'content-type')
  const ct = ctHeader ? ctHeader.value.toLowerCase() : ''
  let bodyType = 'none'
  let rawContentType = 'text/plain'
  let formFields = []
  let auth = { type: 'none' }
  if (user) {
    const ci = user.indexOf(':')
    auth = { type: 'basic', username: ci < 0 ? user : user.slice(0, ci), password: ci < 0 ? '' : user.slice(ci + 1) }
  }
  if (body) {
    if (getMode) {
      url += (url.includes('?') ? '&' : '?') + body
      body = ''
    } else if (ct.includes('json') || looksJson(body)) {
      bodyType = 'json'
    } else if (ct.includes('x-www-form-urlencoded')) {
      bodyType = 'form-urlencoded'
      formFields = parseQueryString(body)
      body = ''
    } else {
      bodyType = 'raw'
      if (ctHeader && !ctHeader.value.includes(';')) rawContentType = ctHeader.value
    }
  }
  if (method && !METHODS.includes(method)) method = 'GET'
  return { method: method || 'GET', url, headers, bodyType, body, rawContentType, auth, formFields }
}

// ---------- Postman Collection v2.1 / v2.0 ----------
function parsePostmanAuth(a) {
  if (!a || typeof a !== 'object') return { type: 'none' }
  const val = (arr, k) => {
    if (!Array.isArray(arr)) return ''
    const f = arr.find((x) => x && x.key === k)
    return f ? String(f.value == null ? '' : f.value) : ''
  }
  if (a.type === 'bearer') return { type: 'bearer', token: val(a.bearer, 'token') }
  if (a.type === 'basic') return { type: 'basic', username: val(a.basic, 'username'), password: val(a.basic, 'password') }
  if (a.type === 'apikey') {
    const loc = (a.apikey || []).find((x) => x && x.key === 'in')
    return { type: 'apikey', apiKeyName: val(a.apikey, 'key'), apiKeyValue: val(a.apikey, 'value'), apiKeyIn: loc && loc.value === 'query' ? 'query' : 'header' }
  }
  return { type: 'none' }
}

function postmanItem(node, group, inheritedAuth) {
  const r = node.request
  const name = cleanName(node.name, '未命名接口')
  if (typeof r === 'string') return mkItem({ name, group, method: 'GET', url: r })
  const method = r.method || 'GET'
  let url = ''
  let params = []
  if (typeof r.url === 'string') {
    const sp = splitUrlParams(r.url)
    url = sp.url
    params = sp.params
  } else if (r.url && typeof r.url === 'object') {
    const u = r.url
    if (u.raw) {
      const sp = splitUrlParams(u.raw)
      url = sp.url
      params = sp.params
    } else {
      const proto = u.protocol ? u.protocol + '://' : ''
      const host = Array.isArray(u.host) ? u.host.join('.') : (u.host || '')
      const port = u.port ? ':' + u.port : ''
      const path = Array.isArray(u.path) ? '/' + u.path.join('/') : (u.path || '')
      url = proto + host + port + path
    }
    if (Array.isArray(u.query)) {
      const qp = []
      for (const q of u.query) {
        if (q && !q.disabled && q.key) qp.push({ key: q.key, value: q.value == null ? '' : String(q.value), enabled: true })
      }
      if (qp.length) params = qp
    }
    if (Array.isArray(u.variable)) {
      for (const v of u.variable) {
        if (v && v.key) url = url.replace(':' + v.key, '{{' + v.key + '}}')
      }
    }
  }
  const headers = (Array.isArray(r.header) ? r.header : [])
    .filter((h) => h && !h.disabled)
    .map((h) => ({ key: h.key, value: h.value == null ? '' : String(h.value), enabled: true }))
  let bodyType = 'none'
  let body = ''
  let rawContentType = 'text/plain'
  let formFields = []
  const b = r.body
  if (b && typeof b === 'object') {
    const mode = b.mode
    if (mode === 'raw') {
      body = String(b.raw == null ? '' : b.raw)
      const lang = b.options && b.options.raw && b.options.raw.language
      const ct = headers.find((h) => /^content-type$/i.test(h.key))
      if (lang === 'json' || (ct && /json/i.test(ct.value)) || looksJson(body)) bodyType = 'json'
      else if (body) {
        bodyType = 'raw'
        if (ct && ct.value) rawContentType = ct.value.split(';')[0].trim()
      }
    } else if (mode === 'urlencoded') {
      bodyType = 'form-urlencoded'
      formFields = (b.urlencoded || []).filter((x) => x && !x.disabled).map((x) => ({ key: x.key || '', value: x.value == null ? '' : String(x.value), enabled: true }))
    } else if (mode === 'formdata') {
      bodyType = 'form-data'
      formFields = (b.formdata || []).filter((x) => x && !x.disabled && x.type !== 'file').map((x) => ({ key: x.key || '', value: x.value == null ? '' : String(x.value), enabled: true }))
    } else if (mode === 'graphql') {
      bodyType = 'json'
      body = JSON.stringify(b.graphql || {}, null, 2)
    }
  } else if (typeof b === 'string' && b) {
    body = b
    bodyType = looksJson(b) ? 'json' : 'raw'
  }
  let auth = r.auth && typeof r.auth === 'object' ? parsePostmanAuth(r.auth) : (inheritedAuth || { type: 'none' })
  return mkItem({ name, group, method, url, params, headers, bodyType, body, rawContentType, formFields, auth })
}

function parsePostman(data) {
  const groups = []
  const items = []
  const addGroup = makeCollector(groups)
  const inheritedAuth = parsePostmanAuth(data.auth)
  const walk = (list, path) => {
    for (const node of Array.isArray(list) ? list : []) {
      if (!node || typeof node !== 'object') continue
      if (Array.isArray(node.item)) {
        const nm = cleanName(node.name, '目录')
        walk(node.item, [...path, nm])
      } else if (node.request) {
        const g = path.length ? addGroup(path.join(' / ')) : addGroup('默认')
        items.push(postmanItem(node, g, inheritedAuth))
      }
    }
  }
  walk(data.item, [])
  return wrapResult('postman', 'Postman Collection', groups, items)
}

// ---------- OpenAPI 3.x ----------
function resolveRef(obj, doc, depth = 0) {
  if (!obj || typeof obj !== 'object' || depth > 8) return obj
  if (!obj.$ref || typeof obj.$ref !== 'string') return obj
  const ref = obj.$ref
  if (!ref.startsWith('#/')) return obj
  let cur = doc
  for (const seg of ref.slice(2).split('/')) {
    const key = seg.replace(/~1/g, '/').replace(/~0/g, '~')
    if (cur && typeof cur === 'object' && key in cur) cur = cur[key]
    else return obj
  }
  return resolveRef(cur, doc, depth + 1)
}

function sampleFromSchema(schema, doc, depth = 0) {
  if (!schema || typeof schema !== 'object' || depth > 6) return undefined
  schema = resolveRef(schema, doc)
  if (schema.example !== undefined) return schema.example
  if (schema.default !== undefined) return schema.default
  if (Array.isArray(schema.enum) && schema.enum.length) return schema.enum[0]
  if (Array.isArray(schema.oneOf) && schema.oneOf.length) return sampleFromSchema(schema.oneOf[0], doc, depth + 1)
  if (Array.isArray(schema.anyOf) && schema.anyOf.length) return sampleFromSchema(schema.anyOf[0], doc, depth + 1)
  if (Array.isArray(schema.allOf) && schema.allOf.length) {
    const merged = {}
    let isObj = false
    for (const part of schema.allOf) {
      const v = sampleFromSchema(part, doc, depth + 1)
      if (v && typeof v === 'object' && !Array.isArray(v)) {
        Object.assign(merged, v)
        isObj = true
      }
    }
    return isObj ? merged : sampleFromSchema(schema.allOf[0], doc, depth + 1)
  }
  const type = schema.type || (schema.properties ? 'object' : (schema.items ? 'array' : ''))
  if (type === 'object' || schema.properties) {
    const o = {}
    for (const [k, v] of Object.entries(schema.properties || {})) {
      const val = sampleFromSchema(v, doc, depth + 1)
      o[k] = val === undefined ? '' : val
    }
    return o
  }
  if (type === 'array') {
    const it = sampleFromSchema(schema.items || {}, doc, depth + 1)
    return [it === undefined ? '' : it]
  }
  if (type === 'integer' || type === 'number') return 0
  if (type === 'boolean') return true
  if (type === 'string') {
    const fmt = schema.format
    if (fmt === 'date') return '2024-01-01'
    if (fmt === 'date-time') return '2024-01-01T00:00:00Z'
    if (fmt === 'email') return 'user@example.com'
    if (fmt === 'uuid') return '00000000-0000-0000-0000-000000000000'
    return ''
  }
  return undefined
}

function schemaToForm(schema, doc) {
  schema = resolveRef(schema, doc)
  const out = []
  for (const [k, v] of Object.entries((schema && schema.properties) || {})) {
    const val = sampleFromSchema(v, doc)
    out.push({ key: k, value: val === undefined ? '' : (typeof val === 'object' ? JSON.stringify(val) : String(val)), enabled: true })
  }
  return out
}

function serverUrl(s) {
  if (!s || typeof s !== 'object' || !s.url) return ''
  let url = String(s.url)
  if (s.variables && typeof s.variables === 'object') {
    url = url.replace(/\{([^}]+)\}/g, (m, k) => {
      const v = s.variables[k]
      return v && v.default !== undefined ? String(v.default) : m
    })
  }
  return url
}

function paramValue(pm, doc) {
  if (pm.example !== undefined) return pm.example
  if (pm.default !== undefined) return pm.default
  const sch = pm.schema ? resolveRef(pm.schema, doc) : null
  if (sch) {
    if (sch.example !== undefined) return sch.example
    if (sch.default !== undefined) return sch.default
    if (Array.isArray(sch.enum) && sch.enum.length) return sch.enum[0]
    const s = sampleFromSchema(sch, doc)
    if (s !== undefined) return s
  }
  return ''
}

function parseOpenApi3(doc) {
  const groups = []
  const items = []
  const addGroup = makeCollector(groups)
  const rootBase = serverUrl((doc.servers || [])[0]) || ''
  for (const [p, pathItemRaw] of Object.entries(doc.paths || {})) {
    const pathItem = resolveRef(pathItemRaw, doc)
    if (!pathItem || typeof pathItem !== 'object') continue
    const pathParams = Array.isArray(pathItem.parameters) ? pathItem.parameters : []
    const pathBase = serverUrl((pathItem.servers || [])[0]) || rootBase
    for (const m of HTTP_METHOD_KEYS) {
      const op = pathItem[m]
      if (!op || typeof op !== 'object') continue
      const name = cleanName(op.summary || op.operationId, m.toUpperCase() + ' ' + p)
      const tag = Array.isArray(op.tags) && op.tags.length ? String(op.tags[0]).trim() : ''
      const g = addGroup(tag || 'OpenAPI 导入')
      const base = serverUrl((op.servers || [])[0]) || pathBase
      const fullPath = toPathTemplate(p)
      const url = joinUrl(base, fullPath)
      const params = []
      const headers = []
      let auth = { type: 'none' }
      for (const raw of [...pathParams, ...(Array.isArray(op.parameters) ? op.parameters : [])]) {
        const pm = resolveRef(raw, doc)
        if (!pm || typeof pm !== 'object') continue
        const nm = String(pm.name || '').trim()
        if (!nm) continue
        const val = paramValue(pm, doc)
        const v = val === undefined || val === null ? '' : (typeof val === 'object' ? JSON.stringify(val) : String(val))
        if (pm.in === 'query') params.push({ key: nm, value: v, enabled: true })
        else if (pm.in === 'header') headers.push({ key: nm, value: v, enabled: true })
        else if (pm.in === 'cookie') headers.push({ key: 'Cookie', value: nm + '=' + v, enabled: true })
      }
      let bodyType = 'none'
      let body = ''
      let rawContentType = 'text/plain'
      let formFields = []
      if (op.requestBody) {
        const rb = resolveRef(op.requestBody, doc) || {}
        const content = rb.content || {}
        const types = Object.keys(content)
        const pick = types.find((t) => /json/i.test(t)) || types.find((t) => /x-www-form-urlencoded/i.test(t)) || types.find((t) => /multipart\/form-data/i.test(t)) || types[0]
        if (pick) {
          const media = content[pick] || {}
          const sch = resolveRef(media.schema || {}, doc)
          if (/json/i.test(pick)) {
            bodyType = 'json'
            let val
            if (media.example !== undefined) val = media.example
            else if (media.examples && typeof media.examples === 'object') {
              const first = Object.values(media.examples)[0]
              if (first && first.value !== undefined) val = first.value
            }
            if (val === undefined) val = sampleFromSchema(sch, doc)
            body = val === undefined ? '' : (typeof val === 'string' ? val : JSON.stringify(val, null, 2))
          } else if (/x-www-form-urlencoded/i.test(pick)) {
            bodyType = 'form-urlencoded'
            formFields = schemaToForm(sch, doc)
          } else if (/multipart\/form-data/i.test(pick)) {
            bodyType = 'form-data'
            formFields = schemaToForm(sch, doc)
          } else if (media.example !== undefined) {
            bodyType = 'raw'
            body = typeof media.example === 'string' ? media.example : JSON.stringify(media.example, null, 2)
            rawContentType = pick.split(';')[0].trim()
          }
        }
      }
      const sec = (Array.isArray(op.security) ? op.security : (Array.isArray(doc.security) ? doc.security : []))[0]
      if (sec && typeof sec === 'object') {
        const sname = Object.keys(sec)[0]
        const schemes = (doc.components && doc.components.securitySchemes) || {}
        const sc = resolveRef(schemes[sname], doc)
        if (sc) {
          if (sc.type === 'http' && /^bearer$/i.test(sc.scheme || '')) auth.type = 'bearer'
          else if (sc.type === 'http' && /^basic$/i.test(sc.scheme || '')) auth.type = 'basic'
          else if (sc.type === 'apiKey') auth = { type: 'apikey', apiKeyName: sc.name || '', apiKeyValue: '', apiKeyIn: sc.in === 'query' ? 'query' : 'header' }
          else if (sc.type === 'oauth2' || sc.type === 'openIdConnect') auth.type = 'bearer'
        }
      }
      items.push(mkItem({ name, group: g, method: m.toUpperCase(), url, params, headers, bodyType, body, rawContentType, formFields, auth }))
    }
  }
  return wrapResult('openapi3', 'OpenAPI 3', groups, items)
}

// ---------- Swagger 2.0 ----------
function parseSwagger2(doc) {
  const groups = []
  const items = []
  const addGroup = makeCollector(groups)
  const schemes = Array.isArray(doc.schemes) && doc.schemes.length ? doc.schemes : ['https']
  let base = ''
  if (doc.host) base = schemes[0] + '://' + doc.host + (doc.basePath || '')
  else if (doc.basePath) base = doc.basePath
  const globalConsumes = Array.isArray(doc.consumes) && doc.consumes.length ? doc.consumes : ['application/json']
  const globalParams = doc.parameters || {}
  const resolveParam = (p) => {
    if (p && p.$ref) {
      const m = /^#\/parameters\/(.+)$/.exec(p.$ref)
      if (m && globalParams[m[1]]) return resolveRef(globalParams[m[1]], doc)
    }
    return p
  }
  for (const [p, pathItem] of Object.entries(doc.paths || {})) {
    if (!pathItem || typeof pathItem !== 'object') continue
    const pathParams = (Array.isArray(pathItem.parameters) ? pathItem.parameters : []).map(resolveParam)
    for (const m of HTTP_METHOD_KEYS) {
      const op = pathItem[m]
      if (!op || typeof op !== 'object') continue
      const name = cleanName(op.summary || op.operationId, m.toUpperCase() + ' ' + p)
      const tag = Array.isArray(op.tags) && op.tags.length ? String(op.tags[0]).trim() : ''
      const g = addGroup(tag || 'Swagger 导入')
      const url = joinUrl(base, toPathTemplate(p))
      const params = []
      const headers = []
      let bodyType = 'none'
      let body = ''
      let rawContentType = 'text/plain'
      const formFields = []
      const consumes = Array.isArray(op.consumes) && op.consumes.length ? op.consumes : globalConsumes
      const allParams = [...pathParams, ...(Array.isArray(op.parameters) ? op.parameters : []).map(resolveParam)]
      for (const pm of allParams) {
        if (!pm || typeof pm !== 'object') continue
        if (pm.in === 'body') {
          let val = pm.example !== undefined ? pm.example : undefined
          if (val === undefined) val = sampleFromSchema(pm.schema || {}, doc)
          if (val !== undefined) {
            const ct = String(consumes[0] || 'application/json')
            if (/json/i.test(ct)) bodyType = 'json'
            else if (/x-www-form-urlencoded/i.test(ct)) {
              bodyType = 'form-urlencoded'
              if (val && typeof val === 'object') {
                for (const [k, v] of Object.entries(val)) formFields.push({ key: k, value: v == null ? '' : (typeof v === 'object' ? JSON.stringify(v) : String(v)), enabled: true })
              }
              continue
            } else {
              bodyType = 'raw'
              rawContentType = ct.split(';')[0].trim()
            }
            body = typeof val === 'string' ? val : JSON.stringify(val, null, 2)
          }
        } else if (pm.in === 'formData') {
          const val = pm.example !== undefined ? pm.example : (pm.default !== undefined ? pm.default : (pm['x-example'] !== undefined ? pm['x-example'] : ''))
          formFields.push({ key: pm.name || '', value: val == null ? '' : String(val), enabled: true })
        } else if (pm.in === 'query' || pm.in === 'header') {
          const val = paramValue(pm, doc)
          const v = val === undefined || val === null ? '' : (typeof val === 'object' ? JSON.stringify(val) : String(val))
          if (pm.in === 'query') params.push({ key: pm.name || '', value: v, enabled: true })
          else headers.push({ key: pm.name || '', value: v, enabled: true })
          if (pm.type === 'file') pm._file = true
        }
      }
      if (formFields.length) {
        const hasFile = allParams.some((x) => x && x.in === 'formData' && x.type === 'file')
        bodyType = hasFile || consumes.some((c) => /multipart/i.test(String(c))) ? 'form-data' : 'form-urlencoded'
      }
      const secDefs = doc.securityDefinitions || {}
      const sec = (Array.isArray(op.security) ? op.security : (Array.isArray(doc.security) ? doc.security : []))[0]
      let auth = { type: 'none' }
      if (sec && typeof sec === 'object') {
        const sd = secDefs[Object.keys(sec)[0]]
        if (sd) {
          if (sd.type === 'apiKey') auth = { type: 'apikey', apiKeyName: sd.name || '', apiKeyValue: '', apiKeyIn: sd.in === 'query' ? 'query' : 'header' }
          else if (sd.type === 'basic') auth = { type: 'basic' }
          else if (sd.type === 'oauth2') auth = { type: 'bearer' }
        }
      }
      items.push(mkItem({ name, group: g, method: m.toUpperCase(), url, params, headers, bodyType, body, rawContentType, formFields, auth }))
    }
  }
  return wrapResult('swagger2', 'Swagger 2.0', groups, items)
}

// ---------- HAR ----------
function parseHar(doc) {
  const groups = []
  const addGroup = makeCollector(groups)
  const g = addGroup('HAR 导入')
  const entries = doc && doc.log && Array.isArray(doc.log.entries) ? doc.log.entries : []
  const items = []
  const seen = new Set()
  for (const e of entries) {
    if (items.length >= 500) break
    const req = e && e.request
    if (!req || !req.url) continue
    const method = String(req.method || 'GET').toUpperCase()
    const key = method + ' ' + req.url
    if (seen.has(key)) continue
    seen.add(key)
    const sp = splitUrlParams(req.url)
    const headers = (Array.isArray(req.headers) ? req.headers : [])
      .filter((h) => h && h.name && !/^(content-length|host|connection|accept-encoding)$/i.test(h.name))
      .map((h) => ({ key: h.name, value: h.value == null ? '' : String(h.value), enabled: true }))
    let bodyType = 'none'
    let body = ''
    let rawContentType = 'text/plain'
    let formFields = []
    const pd = req.postData
    if (pd) {
      const mime = String(pd.mimeType || '').toLowerCase()
      if (Array.isArray(pd.params) && pd.params.length && (mime.includes('x-www-form-urlencoded') || mime.includes('multipart'))) {
        bodyType = mime.includes('multipart') ? 'form-data' : 'form-urlencoded'
        formFields = pd.params.filter((x) => x && !x.fileName).map((x) => ({ key: x.name || '', value: x.value == null ? '' : String(x.value), enabled: true }))
      } else {
        const text = pd.text != null ? String(pd.text) : (Array.isArray(pd.params) ? pd.params.map((x) => (x.name || '') + '=' + (x.value || '')).join('&') : '')
        if (text) {
          if (mime.includes('json') || looksJson(text)) { bodyType = 'json'; body = text }
          else if (mime.includes('x-www-form-urlencoded')) { bodyType = 'form-urlencoded'; formFields = parseQueryString(text) }
          else { bodyType = 'raw'; body = text; rawContentType = (pd.mimeType || 'text/plain').split(';')[0].trim() }
        }
      }
    }
    let seg = ''
    try { seg = new URL(req.url).pathname } catch (err) { seg = sp.url }
    seg = String(seg || '').replace(/\/+$/, '').split('/').pop() || 'root'
    items.push(mkItem({ name: method + ' ' + seg, group: g, method, url: sp.url, params: sp.params, headers, bodyType, body, rawContentType, formFields }))
  }
  return wrapResult('har', 'HAR', groups, items)
}

// ---------- YApi ----------
function isYApiArray(arr) {
  if (!Array.isArray(arr) || !arr.length) return false
  const first = arr.find((x) => x && typeof x === 'object')
  if (!first) return false
  return typeof first.path === 'string' && typeof first.method === 'string' && (
    'req_body_type' in first || 'req_query' in first || 'req_headers' in first || 'catid' in first || 'project_id' in first || 'desc' in first
  )
}

function parseYApi(list) {
  const groups = []
  const items = []
  const addGroup = makeCollector(groups)
  const formList = (arr) => (Array.isArray(arr) ? arr : []).filter((x) => x && (x.name || x.key)).map((x) => ({
    key: String(x.name || x.key || '').trim(),
    value: x.example != null ? String(x.example) : (x.value != null ? String(x.value) : ''),
    enabled: true
  }))
  for (const it of list) {
    if (!it || typeof it !== 'object') continue
    const rawPath = String(it.path || '')
    const method = String(it.method || 'GET').toUpperCase()
    const url = toPathTemplate(rawPath)
    const params = formList(it.req_query)
    const headers = (Array.isArray(it.req_headers) ? it.req_headers : []).filter((h) => h && (h.name || h.key)).map((h) => ({
      key: String(h.name || h.key || '').trim(),
      value: h.value != null ? String(h.value) : (h.example != null ? String(h.example) : ''),
      enabled: true
    }))
    let bodyType = 'none'
    let body = ''
    let rawContentType = 'text/plain'
    let formFields = []
    const bt = String(it.req_body_type || '').toLowerCase()
    if (bt === 'json') {
      bodyType = 'json'
      body = it.req_body_other == null ? '' : String(it.req_body_other)
    } else if (bt === 'form') {
      bodyType = 'form-urlencoded'
      formFields = formList(it.req_body_form)
    } else if (bt === 'file') {
      bodyType = 'form-data'
      formFields = formList(it.req_body_form)
    } else if (bt === 'raw') {
      const ct = it.req_body_other != null && typeof it.req_body_other === 'object' ? '' : ''
      bodyType = 'raw'
      rawContentType = ct || 'text/plain'
      body = it.req_body_other == null ? '' : String(it.req_body_other)
    }
    const g = addGroup(it.catname || it.category || 'YApi 导入')
    items.push(mkItem({ name: it.name || it.title || (method + ' ' + rawPath), group: g, method, url, params, headers, bodyType, body, rawContentType, formFields }))
  }
  return wrapResult('yapi', 'YApi', groups, items)
}

// ---------- Insomnia ----------
function parseInsomnia(doc) {
  const groups = []
  const items = []
  const addGroup = makeCollector(groups)
  const resources = Array.isArray(doc.resources) ? doc.resources : []
  const byId = new Map()
  for (const r of resources) {
    if (r && r._id) byId.set(r._id, r)
  }
  const groupPath = (parentId) => {
    const names = []
    let cur = parentId
    let guard = 0
    while (cur && byId.has(cur) && guard++ < 12) {
      const g = byId.get(cur)
      if (g._type === 'request_group' && g.name) names.unshift(String(g.name))
      cur = g.parentId
    }
    return names.length ? names.join(' / ') : 'Insomnia 导入'
  }
  const fixVars = (s) => String(s || '').replace(/\{\{\s*_\.([A-Za-z0-9_]+)\s*\}\}/g, '{{$1}}')
  for (const r of resources) {
    if (!r || r._type !== 'request') continue
    const method = String(r.method || 'GET').toUpperCase()
    const url = fixVars(r.url || '')
    const headers = (Array.isArray(r.headers) ? r.headers : []).filter((h) => h && !h.disabled && h.name).map((h) => ({ key: h.name, value: h.value == null ? '' : String(h.value), enabled: true }))
    const params = (Array.isArray(r.parameters) ? r.parameters : []).filter((p) => p && !p.disabled && p.name).map((p) => ({ key: p.name, value: p.value == null ? '' : String(p.value), enabled: true }))
    let bodyType = 'none'
    let body = ''
    let rawContentType = 'text/plain'
    let formFields = []
    const b = r.body
    if (b && typeof b === 'object') {
      const mime = String(b.mimeType || '').toLowerCase()
      if (mime.includes('json')) {
        bodyType = 'json'
        body = b.text == null ? '' : String(b.text)
      } else if (mime.includes('x-www-form-urlencoded')) {
        bodyType = 'form-urlencoded'
        formFields = (Array.isArray(b.params) ? b.params : []).filter((x) => x && !x.disabled && x.name).map((x) => ({ key: x.name, value: x.value == null ? '' : String(x.value), enabled: true }))
      } else if (mime.includes('multipart')) {
        bodyType = 'form-data'
        formFields = (Array.isArray(b.params) ? b.params : []).filter((x) => x && !x.disabled && x.name && x.type !== 'file').map((x) => ({ key: x.name, value: x.value == null ? '' : String(x.value), enabled: true }))
      } else if (b.text) {
        bodyType = 'raw'
        body = String(b.text)
        rawContentType = (b.mimeType || 'text/plain').split(';')[0].trim()
      }
    }
    let auth = { type: 'none' }
    const a = r.authentication
    if (a && typeof a === 'object') {
      if (a.type === 'bearer') auth = { type: 'bearer', token: String(a.token || '') }
      else if (a.type === 'basic') auth = { type: 'basic', username: String(a.username || ''), password: String(a.password || '') }
      else if (a.type === 'apikey') auth = { type: 'apikey', apiKeyName: String(a.key || ''), apiKeyValue: String(a.value || ''), apiKeyIn: a.addTo === 'query' ? 'query' : 'header' }
    }
    items.push(mkItem({ name: r.name || (method + ' ' + url), group: addGroup(groupPath(r.parentId)), method, url, params, headers, bodyType, body, rawContentType, formFields, auth }))
  }
  return wrapResult('insomnia', 'Insomnia', groups, items)
}

// ---------- OpsTool backup ----------
function parseOpsTool(doc) {
  const groups = []
  const addGroup = makeCollector(groups)
  const items = []
  for (const it of doc.items || []) {
    if (!it || typeof it !== 'object') continue
    const r = it.request && typeof it.request === 'object' ? it.request : {}
    const g = addGroup(it.group || '默认')
    items.push(mkItem({
      name: it.name,
      group: g,
      tags: Array.isArray(it.tags) ? it.tags : [],
      method: r.method,
      url: r.url,
      params: r.params,
      headers: r.headers,
      bodyType: r.bodyType,
      body: r.body,
      rawContentType: r.rawContentType,
      formFields: r.formFields,
      auth: r.auth
    }))
  }
  const result = wrapResult('opstool', 'OpsTool 备份文件', groups, items)
  if (Array.isArray(doc.environments)) result.environments = doc.environments
  return result
}

function convertDetected(doc) {
  if (Array.isArray(doc)) {
    if (isYApiArray(doc)) return parseYApi(doc)
    const harArr = doc.filter((x) => x && x.request && x.request.url)
    if (harArr.length) return parseHar({ log: { entries: doc } })
    throw new Error('无法识别该 JSON 格式：支持 Postman Collection、OpenAPI 3 / Swagger 2（JSON / YAML）、YApi、HAR、Insomnia、OpsTool 备份文件')
  }
  if (doc && typeof doc === 'object') {
    // Postman Environment（{ name, values: [{key, value, enabled}] }）
    if (!doc.item && !doc.openapi && !doc.swagger && Array.isArray(doc.values) && (doc._postman_variable_scope || doc.name || doc.id)) {
      const variables = doc.values
        .filter((v) => v && v.enabled !== false && v.key != null && String(v.key).trim())
        .map((v) => ({ key: String(v.key).trim(), value: v.value == null ? '' : String(v.value) }))
      if (variables.length) {
        return { format: 'postman-env', label: 'Postman 环境变量', groups: ['默认'], items: [], variables, suggestedName: String(doc.name || '') }
      }
    }
    if (typeof doc.openapi === 'string') return parseOpenApi3(doc)
    if (typeof doc.swagger === 'string') return parseSwagger2(doc)
    if (doc.log && Array.isArray(doc.log.entries)) return parseHar(doc)
    if (doc._type === 'export' && Array.isArray(doc.resources)) return parseInsomnia(doc)
    if (doc.format === 'opstool-api' && Array.isArray(doc.items)) return parseOpsTool(doc)
    if (doc.info && Array.isArray(doc.item)) return parsePostman(doc)
    if (Array.isArray(doc.data) && isYApiArray(doc.data)) return parseYApi(doc.data)
    if (Array.isArray(doc.apis) && isYApiArray(doc.apis)) return parseYApi(doc.apis)
  }
  throw new Error('无法识别该格式：支持 Postman Collection、OpenAPI 3 / Swagger 2（JSON / YAML）、YApi、HAR、Insomnia、OpsTool 备份文件')
}

/**
 * 解析导入文本。返回 { format, label, groups, items }。
 */
export function parseImportText(text, filename = '') {
  const raw = String(text == null ? '' : text).replace(/^\uFEFF/, '').trim()
  if (!raw) throw new Error('文件内容为空')
  if (/^curl\s/i.test(raw)) {
    const r = parseCurl(raw)
    return wrapResult('curl', 'cURL 命令', ['默认'], [mkItem({ name: 'cURL 导入', group: '默认', ...r })])
  }
  const lower = String(filename || '').toLowerCase()
  let doc = null
  let parsed = false
  try {
    doc = JSON.parse(raw)
    parsed = true
  } catch (e) {
    parsed = false
  }
  if (!parsed) {
    let yamlDoc = null
    try { yamlDoc = yaml.load(raw) } catch (e) { yamlDoc = null }
    if (yamlDoc && typeof yamlDoc === 'object') {
      doc = yamlDoc
      parsed = true
    } else if (lower.endsWith('.yaml') || lower.endsWith('.yml')) {
      throw new Error('YAML 解析失败，请检查文件内容是否完整')
    }
  }
  if (!parsed || !doc || typeof doc !== 'object') {
    throw new Error('无法识别该格式：支持 Postman Collection、OpenAPI 3 / Swagger 2（JSON / YAML）、YApi、HAR、Insomnia、OpsTool 备份文件')
  }
  return convertDetected(doc)
}

// ======================= 导出 =======================

function enabledRows(rows) {
  return (Array.isArray(rows) ? rows : []).filter((r) => r && r.enabled !== false && String(r.key || '').trim())
}

function parseJsonLoose(s) {
  const t = String(s || '').trim()
  if (!t) return undefined
  try { return JSON.parse(t) } catch (e) { return t }
}

function postmanUrlObject(fullUrl, params) {
  const obj = { raw: fullUrl }
  const enabled = enabledRows(params)
  if (enabled.length) obj.query = enabled.map((p) => ({ key: String(p.key).trim(), value: p.value == null ? '' : String(p.value) }))
  const m = /^(https?):\/\/([^/?#]+)([^?#]*)/i.exec(fullUrl)
  if (m) {
    obj.protocol = m[1].toLowerCase()
    let hostPort = m[2]
    const pm = /^(.*):(\d+)$/.exec(hostPort)
    if (pm) {
      hostPort = pm[1]
      obj.port = pm[2]
    }
    obj.host = hostPort.split('.')
    obj.path = String(m[3] || '/').split('/').filter(Boolean)
  }
  return obj
}

function postmanItemFromSaved(it) {
  const r = (it && it.request) || {}
  const method = METHODS.includes(String(r.method || '').toUpperCase()) ? String(r.method).toUpperCase() : 'GET'
  const params = Array.isArray(r.params) ? r.params : []
  const headers = enabledRows(r.headers).map((h) => ({ key: String(h.key).trim(), value: h.value == null ? '' : String(h.value), type: 'text' }))
  const fullUrl = buildFullUrl(r.url || '', params)
  const request = { method, header: headers, url: postmanUrlObject(fullUrl, params) }
  const bodyType = r.bodyType || 'none'
  if (bodyType === 'json' || bodyType === 'raw') {
    const body = r.body == null ? '' : String(r.body)
    if (body) {
      request.body = { mode: 'raw', raw: body }
      if (bodyType === 'json') {
        request.body.options = { raw: { language: 'json' } }
        if (!headers.some((h) => /^content-type$/i.test(h.key))) request.header.push({ key: 'Content-Type', value: 'application/json', type: 'text' })
      } else if (!headers.some((h) => /^content-type$/i.test(h.key)) && r.rawContentType) {
        request.header.push({ key: 'Content-Type', value: String(r.rawContentType), type: 'text' })
      }
    }
  } else if (bodyType === 'form-urlencoded') {
    request.body = { mode: 'urlencoded', urlencoded: enabledRows(r.formFields).map((f) => ({ key: String(f.key).trim(), value: f.value == null ? '' : String(f.value), type: 'text' })) }
  } else if (bodyType === 'form-data') {
    request.body = { mode: 'formdata', formdata: enabledRows(r.formFields).map((f) => ({ key: String(f.key).trim(), value: f.value == null ? '' : String(f.value), type: 'text' })) }
  }
  const a = r.auth || {}
  if (a.type === 'bearer') request.auth = { type: 'bearer', bearer: [{ key: 'token', value: String(a.token || ''), type: 'string' }] }
  else if (a.type === 'basic') request.auth = { type: 'basic', basic: [{ key: 'username', value: String(a.username || ''), type: 'string' }, { key: 'password', value: String(a.password || ''), type: 'string' }] }
  else if (a.type === 'apikey') request.auth = { type: 'apikey', apikey: [{ key: 'key', value: String(a.apiKeyName || ''), type: 'string' }, { key: 'value', value: String(a.apiKeyValue || ''), type: 'string' }, { key: 'in', value: a.apiKeyIn === 'query' ? 'query' : 'header', type: 'string' }] }
  if (Array.isArray(it.tags) && it.tags.length) request.description = 'tags: ' + it.tags.join(', ')
  return { name: it.name || '未命名接口', request }
}

export function buildPostmanCollection(groups, items) {
  const names = Array.isArray(groups) && groups.length ? groups : ['默认']
  const buckets = new Map(names.map((g) => [g, []]))
  if (!buckets.has('默认')) buckets.set('默认', [])
  for (const it of items || []) {
    const g = buckets.has(it.group) ? it.group : '默认'
    buckets.get(g).push(it)
  }
  const root = []
  for (const [g, list] of buckets) {
    if (g === '默认') root.push(...list.map(postmanItemFromSaved))
    else if (list.length) root.push({ name: g, item: list.map(postmanItemFromSaved) })
  }
  return {
    info: {
      _postman_id: 'opstool-' + Date.now().toString(36),
      name: 'OpsTool API Collection',
      description: '由 OpsTool 导出的接口集合',
      schema: 'https://schema.getpostman.com/json/collection/v2.1.0/collection.json'
    },
    item: root
  }
}

function toOpenApiPath(rawUrl) {
  let s = String(rawUrl || '').trim()
  s = s.replace(/^https?:\/\/[^/]+/i, '')
  const qi = s.indexOf('?')
  if (qi >= 0) s = s.slice(0, qi)
  s = s.replace(/\{\{\s*([^}]+?)\s*\}\}/g, (_, n) => '{' + String(n).trim() + '}')
  if (!s) s = '/'
  if (!s.startsWith('/')) s = '/' + s
  try { return encodeURI(decodeURI(s)).replace(/%7B/g, '{').replace(/%7D/g, '}') } catch (e) { return s }
}

function originOf(rawUrl) {
  const m = /^(https?):\/\/([^/?#]+)/i.exec(String(rawUrl || '').trim())
  return m ? m[1].toLowerCase() + '://' + m[2] : ''
}

export function buildOpenApi3(groups, items) {
  const tagNames = []
  for (const g of groups || []) {
    const n = cleanGroup(g)
    if (!tagNames.includes(n)) tagNames.push(n)
  }
  const doc = {
    openapi: '3.0.3',
    info: { title: 'OpsTool 导出接口', description: '由 OpsTool 导出的 OpenAPI 3.0 文档', version: '1.0.0' },
    servers: [{ url: 'http://localhost:8080' }],
    tags: [],
    paths: {},
    components: { securitySchemes: {} }
  }
  const usedOpIds = new Set()
  const servers = []
  const addServer = (s) => { if (s && !servers.includes(s)) servers.push(s) }
  for (const it of items || []) {
    const r = (it && it.request) || {}
    const method = String(r.method || 'GET').toLowerCase()
    if (!HTTP_METHOD_KEYS.includes(method)) continue
    const group = cleanGroup(it.group || '默认')
    if (!tagNames.includes(group)) tagNames.push(group)
    const origin = originOf(r.url)
    if (origin) addServer(origin)
    let path = toOpenApiPath(r.url)
    // 同一 path + method 冲突时追加编号，避免覆盖
    let finalPath = path
    let n = 1
    while (doc.paths[finalPath] && doc.paths[finalPath][method]) {
      n++
      finalPath = path.replace(/\/$/, '') + '/_v' + n
    }
    path = finalPath
    const parameters = []
    const seenParam = new Set()
    const addParam = (p) => {
      const key = p.in + ':' + p.name
      if (!p.name || seenParam.has(key)) return
      seenParam.add(key)
      parameters.push(p)
    }
    for (const raw of (Array.isArray(r.params) ? r.params : [])) {
      if (!raw || raw.enabled === false || !String(raw.key || '').trim()) continue
      addParam({ name: String(raw.key).trim(), in: 'query', required: false, schema: { type: 'string' }, example: raw.value == null ? '' : String(raw.value) })
    }
    const pathVars = []
    const re = /\{([^}]+)\}/g
    let m
    while ((m = re.exec(path))) {
      if (!pathVars.includes(m[1])) pathVars.push(m[1])
    }
    for (const v of pathVars) {
      addParam({ name: String(v).trim(), in: 'path', required: true, schema: { type: 'string' } })
    }
    const a = r.auth || { type: 'none' }
    const authHeaderKeys = new Set()
    if (a.type === 'bearer' || a.type === 'basic') authHeaderKeys.add('authorization')
    if (a.type === 'apikey' && a.apiKeyIn !== 'query') authHeaderKeys.add(String(a.apiKeyName || '').toLowerCase())
    for (const h of enabledRows(r.headers)) {
      const k = String(h.key).trim()
      const lk = k.toLowerCase()
      if (lk === 'content-type' || authHeaderKeys.has(lk)) continue
      addParam({ name: k, in: 'header', required: false, schema: { type: 'string' }, example: h.value == null ? '' : String(h.value) })
    }
    const op = {
      tags: [group],
      summary: String(it.name || (method.toUpperCase() + ' ' + path)),
      operationId: '',
      parameters,
      responses: { '200': { description: 'OK' } }
    }
    let base = (String(it.name || 'op') + '_' + method).replace(/[^A-Za-z0-9_]+/g, '_').replace(/^_+|_+$/g, '') || ('op_' + method)
    let opId = base
    let k = 1
    while (usedOpIds.has(opId)) opId = base + '_' + (++k)
    usedOpIds.add(opId)
    op.operationId = opId
    const bodyType = r.bodyType || 'none'
    if (bodyType === 'json' && String(r.body || '').trim()) {
      let example = parseJsonLoose(r.body)
      op.requestBody = { required: true, content: { 'application/json': { schema: { type: typeof example === 'object' && example !== null ? (Array.isArray(example) ? 'array' : 'object') : 'string' }, example } } }
    } else if (bodyType === 'raw' && String(r.body || '').trim()) {
      const ct = String(r.rawContentType || 'text/plain').trim() || 'text/plain'
      const example = /json/i.test(ct) ? parseJsonLoose(r.body) : String(r.body)
      op.requestBody = { required: true, content: { [ct]: { schema: { type: typeof example === 'object' ? 'object' : 'string' }, example } } }
    } else if (bodyType === 'form-urlencoded' && enabledRows(r.formFields).length) {
      const fields = enabledRows(r.formFields)
      const props = {}
      const example = {}
      for (const f of fields) {
        props[String(f.key).trim()] = { type: 'string' }
        example[String(f.key).trim()] = f.value == null ? '' : String(f.value)
      }
      op.requestBody = { required: true, content: { 'application/x-www-form-urlencoded': { schema: { type: 'object', properties: props }, example } } }
    } else if (bodyType === 'form-data' && enabledRows(r.formFields).length) {
      const fields = enabledRows(r.formFields)
      const props = {}
      const example = {}
      for (const f of fields) {
        props[String(f.key).trim()] = { type: 'string' }
        example[String(f.key).trim()] = f.value == null ? '' : String(f.value)
      }
      op.requestBody = { required: true, content: { 'multipart/form-data': { schema: { type: 'object', properties: props }, example } } }
    }
    if (a.type === 'bearer') {
      doc.components.securitySchemes.bearerAuth = { type: 'http', scheme: 'bearer' }
      op.security = [{ bearerAuth: [] }]
    } else if (a.type === 'basic') {
      doc.components.securitySchemes.basicAuth = { type: 'http', scheme: 'basic' }
      op.security = [{ basicAuth: [] }]
    } else if (a.type === 'apikey') {
      doc.components.securitySchemes.apiKeyAuth = { type: 'apiKey', in: a.apiKeyIn === 'query' ? 'query' : 'header', name: String(a.apiKeyName || 'X-API-Key') }
      op.security = [{ apiKeyAuth: [] }]
    }
    if (origin && origin !== 'http://localhost:8080') op.servers = [{ url: origin }]
    if (!doc.paths[path]) doc.paths[path] = {}
    doc.paths[path][method] = op
  }
  if (servers.length) {
    doc.servers = servers.map((u) => ({ url: u }))
    for (const [p, pi] of Object.entries(doc.paths)) {
      for (const mk of Object.keys(pi)) {
        const op = pi[mk]
        if (op && op.servers && servers.length === 1) delete op.servers
      }
    }
  }
  doc.tags = tagNames.map((n) => ({ name: n }))
  if (!Object.keys(doc.components.securitySchemes).length) delete doc.components
  return doc
}

export function buildOpsToolBackup(groups, items, envs) {
  const out = {
    format: 'opstool-api',
    version: 1,
    exportedAt: new Date().toISOString(),
    groups: Array.isArray(groups) && groups.length ? groups : ['默认'],
    items: (items || []).map((it) => ({
      name: it.name,
      group: it.group || '默认',
      tags: Array.isArray(it.tags) ? it.tags : [],
      request: it.request || {}
    }))
  }
  if (Array.isArray(envs) && envs.length) out.environments = envs
  return out
}

export function exportApiData(kind, groups, items, nameHint = '', extra = {}) {
  const stamp = fileStamp()
  const hint = String(nameHint || '').trim() ? '-' + safeFileName(String(nameHint).trim(), 'api') : ''
  if (kind === 'postman') {
    const data = buildPostmanCollection(groups, items)
    const filename = `opstool-api${hint}-postman-${stamp}.json`
    downloadText(filename, JSON.stringify(data, null, 2), 'application/json;charset=utf-8')
    return { count: (items || []).length, filename }
  }
  if (kind === 'openapi-json') {
    const data = buildOpenApi3(groups, items)
    const filename = `opstool-api${hint}-openapi-${stamp}.json`
    downloadText(filename, JSON.stringify(data, null, 2), 'application/json;charset=utf-8')
    return { count: (items || []).length, filename }
  }
  if (kind === 'openapi-yaml') {
    const data = buildOpenApi3(groups, items)
    const text = yaml.dump(data, { noRefs: true, lineWidth: -1, noCompatMode: true })
    const filename = `opstool-api${hint}-openapi-${stamp}.yaml`
    downloadText(filename, text, 'application/x-yaml;charset=utf-8')
    return { count: (items || []).length, filename }
  }
  if (kind === 'opstool') {
    const data = buildOpsToolBackup(groups, items, extra && extra.envs)
    const filename = `opstool-api${hint}-backup-${stamp}.json`
    downloadText(filename, JSON.stringify(data, null, 2), 'application/json;charset=utf-8')
    return { count: (items || []).length, filename }
  }
  throw new Error('不支持的导出格式')
}
