// Local SOCKS5 -> pinned-TLS Oracle tunnel (same protocol as mobile).
const net = require('net');
const tls = require('tls');
const crypto = require('crypto');
let config = {};
try { config = require('./proxy-config.json'); } catch {}

function startTunnel() {
  const server = net.createServer((client) => {
    let stage = 0, buf = Buffer.alloc(0);
    client.on('error', () => client.destroy());
    client.on('data', (chunk) => {
      if (stage === 2) return; // relaying, handled by pipe
      buf = Buffer.concat([buf, chunk]);
      if (stage === 0) {
        if (buf.length < 2) return;
        const n = buf[1];
        if (buf.length < 2 + n) return;
        buf = buf.subarray(2 + n);
        client.write(Buffer.from([5, 0]));
        stage = 1;
      }
      if (stage === 1) {
        if (buf.length < 4) return;
        const cmd = buf[1], atyp = buf[3];
        let host, offset;
        if (atyp === 1) { if (buf.length < 10) return; host = [...buf.subarray(4, 8)].join('.'); offset = 8; }
        else if (atyp === 3) { const len = buf[4]; if (buf.length < 5 + len + 2) return; host = buf.subarray(5, 5 + len).toString(); offset = 5 + len; }
        else if (atyp === 4) { if (buf.length < 22) return; host = buf.subarray(4, 20).toString('hex').match(/.{4}/g).join(':'); offset = 20; }
        else { client.destroy(); return; }
        const port = buf.readUInt16BE(offset);
        const rest = buf.subarray(offset + 2);
        stage = 2;
        if (cmd !== 1 || !config.host || !config.token) { client.destroy(); return; }
        const upstream = tls.connect({ host: config.host, port: 8443, rejectUnauthorized: false }, () => {
          const cert = upstream.getPeerCertificate(true);
          if (config.fingerprint && cert && cert.raw) {
            const fp = crypto.createHash('sha256').update(cert.raw).digest('hex');
            if (fp.toLowerCase() !== String(config.fingerprint).replace(/:/g, '').toLowerCase()) {
              upstream.destroy(); client.destroy(); return;
            }
          }
          upstream.write(`VEIL1 ${config.token} ${host} ${port}\n`);
        });
        upstream.on('error', () => client.destroy());
        let head = Buffer.alloc(0), ready = false;
        upstream.on('data', (data) => {
          if (ready) { client.write(data); return; }
          head = Buffer.concat([head, data]);
          const idx = head.indexOf(10);
          if (idx < 0) return;
          const line = head.subarray(0, idx).toString().trim();
          if (line !== 'OK') { upstream.destroy(); client.destroy(); return; }
          ready = true;
          client.write(Buffer.from([5, 0, 0, 1, 127, 0, 0, 1, 0, 0]));
          const extra = head.subarray(idx + 1);
          if (extra.length) client.write(extra);
          if (rest.length) upstream.write(rest);
          client.pipe(upstream); upstream.pipe(client);
        });
        client.on('close', () => upstream.destroy());
      }
    });
  });
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => resolve(server.address().port));
    server.on('error', () => resolve(9)); // fail closed
  });
}
module.exports = { startTunnel, configured: () => !!(config.host && config.token) };
