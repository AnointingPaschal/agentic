const { contextBridge, ipcRenderer } = require('electron');
contextBridge.exposeInMainWorld('agenticDesktop', {
  setProxy: (rules) => ipcRenderer.invoke('set-proxy', rules),
  registerPartitions: (names) => ipcRenderer.invoke('register-partitions', names),
});
