// OpsTool desktop shell: starts the bundled Spring Boot backend on a local port
// and shows the UI in a native application window (no browser, no address bar).
const { app, BrowserWindow, Menu, session, shell, dialog } = require('electron')
const { spawn, spawnSync } = require('node:child_process')
const path = require('node:path')
const fs = require('node:fs')
const net = require('node:net')
const http = require('node:http')

const APP_NAME = 'OpsTool'
let javaProc = null
let mainWindow = null
let backendUrl = ''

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
  let logFile = useDataDir ? path.join(dataDir, 'backend.log') : path.join(app.getPath('userData'), 'backend.log')
  try {
    fs.mkdirSync(path.dirname(logFile), { recursive: true })
  } catch (e) {
    /* ignore */
  }
  let out = 'ignore'
  try {
    out = fs.openSync(logFile, 'w')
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
  createWindow()
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1440,
    height: 900,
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
      spellcheck: false
    }
  })
  mainWindow.once('ready-to-show', () => {
    if (mainWindow) mainWindow.show()
  })
  mainWindow.loadURL(backendUrl)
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
  app.on('window-all-closed', () => {
    stopBackend()
    app.quit()
  })
  app.on('before-quit', () => stopBackend())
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
