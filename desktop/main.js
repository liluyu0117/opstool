// OpsTool desktop shell: starts the bundled Spring Boot backend on a local port
// and shows the UI in a native application window (no browser, no address bar).
const { app, BrowserWindow, Menu, session, shell, dialog, ipcMain, screen } = require('electron')
const { spawn, spawnSync } = require('node:child_process')
const path = require('node:path')
const fs = require('node:fs')
const net = require('node:net')
const http = require('node:http')

const APP_NAME = 'OpsTool'
let javaProc = null
let mainWindow = null
let backendUrl = ''
let logFilePath = ''

// ---------- 自动更新（electron-updater，发布在 GitHub Releases） ----------
let autoUpdater = null
try {
  autoUpdater = require('electron-updater').autoUpdater
} catch (e) {
  autoUpdater = null
}
let updateStatus = { state: 'idle', message: '尚未检查更新', version: '', percent: 0 }
function friendlyUpdateError(err) {
  const raw = String((err && err.message) || err || '')
  if (/latest(-mac)?\.ya?ml/i.test(raw) && /404|Cannot find/i.test(raw)) {
    return '未找到当前版本的更新清单文件（latest.yml），该版本发布时可能未上传自动更新元数据，请前往 GitHub Releases 手动下载最新安装包或稍后重试'
  }
  if (/HttpError:\s*404|status code 404/i.test(raw)) {
    return '未找到更新资源（404），请确认最新版本已完整发布，或前往 GitHub Releases 手动下载安装包'
  }
  if (/ENOTFOUND|ETIMEDOUT|ECONN|EAI_AGAIN|network|socket hang up/i.test(raw)) {
    return '网络连接失败，无法检查更新，请检查网络或代理后重试'
  }
  return raw.length > 240 ? raw.slice(0, 240) + '…' : raw
}
function sendUpdateStatus(patch) {
  updateStatus = { ...updateStatus, ...patch }
  try {
    if (mainWindow && !mainWindow.isDestroyed()) mainWindow.webContents.send('opstool:update-status', updateStatus)
  } catch (e) {
    /* ignore */
  }
}
if (autoUpdater) {
  autoUpdater.autoDownload = false
  autoUpdater.autoInstallOnAppQuit = true
  autoUpdater.on('checking-for-update', () => sendUpdateStatus({ state: 'checking', message: '正在检查更新…', percent: 0 }))
  autoUpdater.on('update-available', (info) => sendUpdateStatus({ state: 'available', message: '发现新版本 v' + (info && info.version), version: (info && info.version) || '' }))
  autoUpdater.on('update-not-available', () => sendUpdateStatus({ state: 'none', message: '当前已是最新版本' }))
  autoUpdater.on('download-progress', (p) => sendUpdateStatus({ state: 'downloading', message: '正在下载更新…', percent: Math.round((p && p.percent) || 0) }))
  autoUpdater.on('update-downloaded', (info) => sendUpdateStatus({ state: 'downloaded', message: '更新已下载，重启后安装 v' + (info && info.version), version: (info && info.version) || '', percent: 100 }))
  autoUpdater.on('error', (err) => sendUpdateStatus({ state: 'error', message: friendlyUpdateError(err) }))
}

function resourcesDir() {
  if (app.isPackaged) return process.resourcesPath
  return path.join(__dirname, '..', 'dist', 'electron-resources')
}

// Data (notes / SQL library / connections / sync config) lives next to the installed app, never in ~/.opstool on C:.
function dataDirPath() {
  if (app.isPackaged) {
    if (process.platform === 'win32') {
      return path.join(path.dirname(app.getPath('exe')), 'data')
    }
    if (process.platform === 'darwin') {
      // <folder containing OpsTool.app>/OpsTool-Data
      const exe = app.getPath('exe')
      const appDir = path.dirname(path.dirname(path.dirname(exe)))
      return path.join(path.dirname(appDir), 'OpsTool-Data')
    }
    return path.join(app.getPath('userData'), 'data')
  }
  return path.join(__dirname, '..', 'data')
}

// If the NSIS uninstaller preserved data in %LOCALAPPDATA%\OpsToolDataPreserve (for example
// when the installer could not finish restoring it), bring the complete data folder back on startup.
function restoreDataFromVaultIfNeeded(dataDir) {
  if (process.platform !== 'win32') return
  const base = process.env.LOCALAPPDATA || ''
  if (!base) return
  const vault = path.join(base, 'OpsToolDataPreserve')
  try {
    if (!fs.existsSync(vault)) return
    const markers = [
      'notes.json', 'sql_library.json', 'connections.json', 'connection_groups.json',
      'sql_audit.json', 'plan.json', 'api_requests.json', 'api_history.json', 'api_tests.json',
      'shares.json', 'docker.json', 'secret.key', 'sync.json', 'meta.json'
    ]
    const hasData = markers.some((m) => {
      try { return fs.existsSync(path.join(dataDir, m)) } catch (e) { return false }
    })
    if (hasData) return
    const entries = fs.readdirSync(vault)
    if (!entries.length) return
    fs.mkdirSync(dataDir, { recursive: true })
    fs.cpSync(vault, dataDir, { recursive: true, force: true })
    if (markers.some((m) => fs.existsSync(path.join(dataDir, m))) || fs.readdirSync(dataDir).length > 0) {
      try { fs.rmSync(vault, { recursive: true, force: true }) } catch (e) { /* ignore */ }
    }
  } catch (e) {
    /* best-effort recovery; backend will still start with an empty data folder if this fails */
  }
}

function pickPort(port) {
  return new Promise((resolve) => {
    const tryPort = (p) => {
      const srv = net.createServer()
      srv.once('error', () => tryPort(p + 1))
      srv.once('listening', () => srv.close(() => resolve(p)))
      srv.listen(p, '127.0.0.1')
    }
    tryPort(port)
  })
}

function probe(url) {
  return new Promise((resolve) => {
    const req = http.get(url, { timeout: 1000 }, (res) => {
      res.resume()
      resolve(res.statusCode === 200)
    })
    req.on('error', () => resolve(false))
    req.on('timeout', () => {
      req.destroy()
      resolve(false)
    })
  })
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

function startBackend(port) {
  const dir = resourcesDir()
  const java = path.join(dir, 'jre', 'bin', process.platform === 'win32' ? 'java.exe' : 'java')
  const jar = path.join(dir, 'app.jar')
  const dataDir = dataDirPath()
  let useDataDir = true
  try {
    fs.mkdirSync(dataDir, { recursive: true })
  } catch (e) {
    useDataDir = false
  }
  if (useDataDir) restoreDataFromVaultIfNeeded(dataDir)
  let logFile = useDataDir ? path.join(dataDir, 'backend.log') : path.join(app.getPath('userData'), 'backend.log')
  try {
    fs.mkdirSync(path.dirname(logFile), { recursive: true })
  } catch (e) {
    /* ignore */
  }
  logFilePath = logFile
  // 日志轮转：超过 5MB 时把旧日志重命名为 backend.log.old，仅保留一份
  try {
    if (fs.existsSync(logFile) && fs.statSync(logFile).size > 5 * 1024 * 1024) {
      const old = logFile + '.old'
      try { fs.rmSync(old, { force: true }) } catch (e) { /* ignore */ }
      fs.renameSync(logFile, old)
    }
  } catch (e) {
    /* ignore */
  }
  let out = 'ignore'
  try {
    out = fs.openSync(logFile, 'a')
  } catch (e) {
    /* ignore */
  }
  const args = ['-Xmx512m', '-Dfile.encoding=UTF-8']
  if (useDataDir) args.push('-Dopstool.data.dir=' + dataDir)
  args.push('-jar', jar, '--server.port=' + port, '--opstool.open-browser=false')
  if (process.platform === 'win32') {
    javaProc = spawn(java, args, { windowsHide: true, stdio: ['ignore', out, out] })
  } else {
    javaProc = spawn(java, args, { stdio: ['ignore', out, out] })
  }
  javaProc.on('exit', () => {
    javaProc = null
  })
  return logFile
}

function stopBackend() {
  const proc = javaProc
  javaProc = null
  if (!proc || proc.pid === undefined) return
  try {
    if (process.platform === 'win32') {
      spawnSync('taskkill', ['/PID', String(proc.pid), '/T', '/F'], { windowsHide: true })
    } else {
      proc.kill('SIGTERM')
    }
  } catch (e) {
    /* ignore */
  }
}

async function boot() {
  const port = await pickPort(18080)
  startBackend(port)
  backendUrl = 'http://127.0.0.1:' + port + '/'
  const deadline = Date.now() + 60000
  while (Date.now() < deadline) {
    if (!javaProc) break
    if (await probe(backendUrl + 'api/connections')) break
    await sleep(200)
  }
  // 清除历史版本的 HTTP 缓存，避免升级后仍显示旧版前端页面
  try {
    await session.defaultSession.clearCache()
  } catch (e) {
    /* ignore */
  }
  createWindow()
}

// ---------- 窗口状态记忆（大小 / 位置 / 最大化） ----------
function windowStateFile() {
  return path.join(dataDirPath(), 'window-state.json')
}
function loadWindowState() {
  const def = { width: 1440, height: 900, maximized: false }
  try {
    const file = windowStateFile()
    if (!fs.existsSync(file)) return def
    const raw = JSON.parse(fs.readFileSync(file, 'utf8')) || {}
    const st = {
      width: Math.max(1024, Number(raw.width) || def.width),
      height: Math.max(680, Number(raw.height) || def.height),
      maximized: !!raw.maximized
    }
    const rx = Number(raw.x)
    const ry = Number(raw.y)
    if (Number.isFinite(rx) && Number.isFinite(ry)) {
      // only restore position when the saved rectangle is still visible on a connected display
      const visible = screen.getAllDisplays().some((d) => {
        const wa = d.workArea
        return rx < wa.x + wa.width - 80 && rx + st.width > wa.x + 80 && ry < wa.y + wa.height - 40 && ry + st.height > wa.y + 40
      })
      if (visible) {
        st.x = rx
        st.y = ry
      }
    }
    return st
  } catch (e) {
    return def
  }
}
let windowSaveTimer = null
function saveWindowState() {
  if (!mainWindow || mainWindow.isDestroyed()) return
  try {
    const maximized = mainWindow.isMaximized()
    const b = maximized ? mainWindow.getNormalBounds() : mainWindow.getBounds()
    const dir = dataDirPath()
    fs.mkdirSync(dir, { recursive: true })
    const file = windowStateFile()
    const tmp = file + '.tmp'
    fs.writeFileSync(tmp, JSON.stringify({ width: b.width, height: b.height, x: b.x, y: b.y, maximized }))
    fs.renameSync(tmp, file)
  } catch (e) {
    /* window state persistence is best-effort */
  }
}
function scheduleSaveWindowState() {
  if (windowSaveTimer) clearTimeout(windowSaveTimer)
  windowSaveTimer = setTimeout(() => {
    windowSaveTimer = null
    saveWindowState()
  }, 350)
}

function createWindow() {
  const ws = loadWindowState()
  const winOpts = {
    width: ws.width,
    height: ws.height,
    minWidth: 1024,
    minHeight: 680,
    title: APP_NAME,
    icon: path.join(__dirname, 'icon.ico'),
    show: false,
    backgroundColor: '#f4f6f8',
    autoHideMenuBar: true,
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      spellcheck: false,
      preload: path.join(__dirname, 'preload.js')
    }
  }
  if (ws.x !== undefined && ws.y !== undefined) {
    winOpts.x = ws.x
    winOpts.y = ws.y
  }
  mainWindow = new BrowserWindow(winOpts)
  mainWindow.once('ready-to-show', () => {
    if (!mainWindow) return
    if (ws.maximized) {
      try { mainWindow.maximize() } catch (e) { /* ignore */ }
    }
    mainWindow.show()
  })
  mainWindow.on('resize', scheduleSaveWindowState)
  mainWindow.on('move', scheduleSaveWindowState)
  mainWindow.on('maximize', scheduleSaveWindowState)
  mainWindow.on('unmaximize', scheduleSaveWindowState)
  mainWindow.on('close', () => {
    if (windowSaveTimer) {
      clearTimeout(windowSaveTimer)
      windowSaveTimer = null
    }
    saveWindowState()
  })
  // 带上版本号查询参数，确保每次升级后一定重新加载最新的前端入口页
  mainWindow.loadURL(backendUrl + '?v=' + encodeURIComponent(app.getVersion()))
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//i.test(url) && !url.startsWith(backendUrl)) shell.openExternal(url)
    return { action: 'deny' }
  })
  mainWindow.webContents.on('will-navigate', (e, url) => {
    if (!url.startsWith(backendUrl)) {
      e.preventDefault()
      if (/^https?:\/\//i.test(url)) shell.openExternal(url)
    }
  })
  mainWindow.on('closed', () => {
    mainWindow = null
  })
}

// ---------- 桌面能力（给页面的安全桥） ----------
ipcMain.handle('opstool:open-data-dir', async () => {
  const dir = dataDirPath()
  try { fs.mkdirSync(dir, { recursive: true }) } catch (e) { /* ignore */ }
  const err = await shell.openPath(dir)
  return { ok: !err, error: err || '', path: dir }
})
ipcMain.handle('opstool:open-log-file', async () => {
  const file = logFilePath || path.join(dataDirPath(), 'backend.log')
  if (!fs.existsSync(file)) return { ok: false, error: '日志文件不存在', path: file }
  const err = await shell.openPath(file)
  return { ok: !err, error: err || '', path: file }
})
ipcMain.handle('opstool:open-external', async (_e, url) => {
  const u = String(url || '')
  if (!/^https?:\/\//i.test(u)) return { ok: false, error: '仅支持 http/https 链接' }
  await shell.openExternal(u)
  return { ok: true }
})
ipcMain.handle('opstool:runtime', async () => ({
  version: app.getVersion(),
  platform: process.platform,
  packaged: app.isPackaged,
  dataDir: dataDirPath(),
  logFile: logFilePath || path.join(dataDirPath(), 'backend.log')
}))
ipcMain.handle('opstool:update-status', async () => updateStatus)
ipcMain.handle('opstool:update-check', async () => {
  if (!app.isPackaged) {
    return { ok: false, message: '开发模式不支持检查更新，请使用安装版', status: updateStatus }
  }
  if (!autoUpdater) {
    return { ok: false, message: '当前环境不支持自动更新', status: updateStatus }
  }
  try {
    await autoUpdater.checkForUpdates()
    return { ok: true, status: updateStatus }
  } catch (e) {
    const msg = friendlyUpdateError(e)
    sendUpdateStatus({ state: 'error', message: msg })
    return { ok: false, message: msg, status: updateStatus }
  }
})
ipcMain.handle('opstool:update-download', async () => {
  if (!autoUpdater) return { ok: false, message: '当前环境不支持自动更新' }
  try {
    await autoUpdater.downloadUpdate()
    return { ok: true }
  } catch (e) {
    const msg = friendlyUpdateError(e)
    sendUpdateStatus({ state: 'error', message: msg })
    return { ok: false, message: msg }
  }
})
ipcMain.handle('opstool:update-install', async () => {
  if (!autoUpdater) return { ok: false, message: '当前环境不支持自动更新' }
  try {
    setTimeout(() => {
      try { autoUpdater.quitAndInstall() } catch (e) { /* ignore */ }
    }, 100)
    return { ok: true }
  } catch (e) {
    return { ok: false, message: String((e && e.message) || e) }
  }
})

const gotLock = app.requestSingleInstanceLock()
if (!gotLock) {
  app.quit()
} else {
  app.on('second-instance', () => {
    if (mainWindow) {
      if (mainWindow.isMinimized()) mainWindow.restore()
      mainWindow.focus()
    }
  })
  let quitting = false
  // 退出前先请求后端停止抓包（还原系统代理），再结束后端进程
  const gracefulQuit = () => {
    if (quitting) return
    quitting = true
    let done = false
    const finish = () => {
      if (done) return
      done = true
      stopBackend()
      app.exit(0)
    }
    try {
      if (backendUrl) {
        const req = http.request(backendUrl + 'api/capture/stop', { method: 'POST', headers: { 'Content-Type': 'application/json' }, timeout: 800 }, () => finish())
        req.on('error', finish)
        req.on('timeout', () => { try { req.destroy() } catch (e) { /* ignore */ } ; finish() })
        req.end('{}')
        setTimeout(finish, 1500)
        return
      }
    } catch (e) {
      /* ignore */
    }
    finish()
  }
  app.on('window-all-closed', () => gracefulQuit())
  app.on('before-quit', (e) => {
    if (!quitting) {
      e.preventDefault()
      gracefulQuit()
    }
  })
  process.on('exit', () => stopBackend())
  app.whenReady().then(() => {
    if (process.platform === 'win32') app.setAppUserModelId('com.opstool.desktop')
    Menu.setApplicationMenu(null)
    const ses = session.defaultSession
    ses.setPermissionRequestHandler((wc, permission, callback) => {
      const allow = ['clipboard-read', 'clipboard-sanitized-write', 'fullscreen', 'notifications']
      callback(allow.includes(permission))
    })
    ses.setPermissionCheckHandler((wc, permission) => ['clipboard-read', 'clipboard-sanitized-write'].includes(permission))
    boot().catch((e) => {
      dialog.showErrorBox('OpsTool 启动失败', String((e && e.message) || e))
      app.quit()
    })
  })
}
