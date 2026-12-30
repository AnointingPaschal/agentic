const { app, BrowserWindow, ipcMain, session, shell } = require('electron');
const path = require('path');
const http = require('http');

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
app.whenReady().then(() => {
  createWindow();
  // Backend Google OAuth returns here with a session token.
  const server = http.createServer((req, res) => {
    const u = new URL(req.url, 'http://127.0.0.1:8765');
    if (u.pathname === '/oauth2callback') {
      const token = u.searchParams.get('token') || '';
      const email = u.searchParams.get('email') || '';
      if (win) { win.webContents.send('oauth-result', { token, email }); win.focus(); }
      res.writeHead(200, { 'content-type': 'text/html' });
      res.end('<h2>Signed in to Agentic</h2><p>You can close this tab and return to the app.</p>');
    } else { res.writeHead(404); res.end(); }
  });
  server.listen(8765, '127.0.0.1');
});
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
