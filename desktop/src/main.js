const { app, BrowserWindow, ipcMain, session, shell } = require('electron');
const path = require('path');

let win;
function createWindow() {
  win = new BrowserWindow({
    width: 1400, height: 900, minWidth: 980, minHeight: 640,
    backgroundColor: '#f4f4fb',
    title: 'Agentic',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      webviewTag: true,
    },
  });
  win.loadFile(path.join(__dirname, 'index.html'));
  win.webContents.setWindowOpenHandler(({ url }) => {
    shell.openExternal(url);
    return { action: 'deny' };
  });
}
app.whenReady().then(createWindow);
app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });
app.on('activate', () => { if (BrowserWindow.getAllWindows().length === 0) createWindow(); });

// Direct / Proxy switch: applies a SOCKS/HTTP proxy to every account partition.
ipcMain.handle('set-proxy', async (_e, proxyRules) => {
  const partitions = ['persist:agentic-default'];
  // Renderer sends partition names it uses; apply to each known session.
  for (const name of global.__partitions || partitions) {
    const ses = session.fromPartition(name);
    if (proxyRules) await ses.setProxy({ proxyRules, proxyBypassRules: '127.0.0.1,localhost' });
    else await ses.setProxy({ mode: 'direct' });
  }
  return true;
});
ipcMain.handle('register-partitions', (_e, names) => { global.__partitions = names; return true; });
