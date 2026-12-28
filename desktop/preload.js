// 安全的渲染进程桥：只暴露少量桌面能力，页面通过 window.opstool 使用
const { contextBridge, ipcRenderer } = require('electron')

contextBridge.exposeInMainWorld('opstool', {
  isDesktop: true,
  runtime: () => ipcRenderer.invoke('opstool:runtime'),
  openDataDir: () => ipcRenderer.invoke('opstool:open-data-dir'),
  openLogFile: () => ipcRenderer.invoke('opstool:open-log-file'),
  openExternal: (url) => ipcRenderer.invoke('opstool:open-external', url),
  updateStatus: () => ipcRenderer.invoke('opstool:update-status'),
  checkUpdate: () => ipcRenderer.invoke('opstool:update-check'),
  downloadUpdate: () => ipcRenderer.invoke('opstool:update-download'),
  installUpdate: () => ipcRenderer.invoke('opstool:update-install'),
  onUpdateStatus: (cb) => {
    ipcRenderer.on('opstool:update-status', (_e, s) => {
      try { cb(s) } catch (e) { /* ignore */ }
    })
  }
})
