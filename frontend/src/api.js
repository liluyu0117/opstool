async function request(method, url, body, extra) {
  const opts = { method, headers: {}, ...(extra || {}) }
  if (body instanceof FormData) {
    opts.body = body
  } else if (body !== undefined) {
    opts.headers['Content-Type'] = 'application/json'
    opts.body = JSON.stringify(body)
  }
  let res
  try {
    res = await fetch(url, opts)
  } catch (e) {
    if (e && e.name === 'AbortError') throw e
    const err = new Error('无法连接后端服务，请确认 OpsTool 已启动且网络正常')
    err.detail = (e && e.message) ? String(e.message) : ''
    err.network = true
    throw err
  }
  const text = await res.text()
  let data = null
  if (text) {
    try {
      data = JSON.parse(text)
    } catch {
      data = text
    }
  }
  if (!res.ok) {
    const err = new Error((data && data.error) || `请求失败 (${res.status})`)
    err.status = res.status
    if (data && typeof data === 'object' && data.detail) err.detail = String(data.detail)
    throw err
  }
  return data
}

export const api = {
  get: (url, extra) => request('GET', url, undefined, extra),
  post: (url, body, extra) => request('POST', url, body ?? {}, extra),
  put: (url, body) => request('PUT', url, body ?? {}),
  del: (url) => request('DELETE', url)
}
