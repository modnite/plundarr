// Plays the phone's side of "Send to TV" (sync v2) for testing: node fake-phone.js "<QR text>".
// Serves the sealed setup on :47870 until the TV fetches it and replies, like the Android app does.
const http = require('http');
const crypto = require('crypto');

const uri = process.argv[2];
const q = new URL(uri.replace('plundarr://sync', 'http://x/sync')).searchParams;
if (q.get('v') !== '2') throw new Error('not a v2 code');
const sid = q.get('s');
const key = Buffer.from(q.get('k').replace(/-/g, '+').replace(/_/g, '/'), 'base64');
if (key.length !== 32) throw new Error('bad key');

const payload = {
  servers: [
    { service: 'RADARR', host: 'localhost', port: 7878, useHttps: false, apiKey: 'testkey' },
    { service: 'SONARR', host: 'localhost', port: 8989, useHttps: false, apiKey: 'testkey' },
  ],
  jellyfin: { host: 'localhost', port: 8096, auth: 'USER', token: 'phone-token', userId: 'u1', userName: 'Dad', deviceId: 'plundarr-phone' },
  settings: { theme: { mode: 'dark' } },
};

function seal(plain, aad) {
  const iv = crypto.randomBytes(12);
  const c = crypto.createCipheriv('aes-256-gcm', key, iv);
  c.setAAD(Buffer.from(aad));
  const ct = Buffer.concat([c.update(plain), c.final(), c.getAuthTag()]);
  return Buffer.concat([iv, ct]);
}
function open(sealed, aad) {
  const iv = sealed.subarray(0, 12), tag = sealed.subarray(sealed.length - 16), ct = sealed.subarray(12, sealed.length - 16);
  const d = crypto.createDecipheriv('aes-256-gcm', key, iv);
  d.setAAD(Buffer.from(aad)); d.setAuthTag(tag);
  return Buffer.concat([d.update(ct), d.final()]).toString();
}

const body = seal(Buffer.from(JSON.stringify(payload)), 'plundarr-sync-1').toString('base64');
const server = http.createServer((req, res) => {
  const cors = { 'Access-Control-Allow-Origin': '*', 'Content-Type': 'text/plain' };
  if (req.method === 'GET' && req.url === '/sync/' + sid) { console.log('TV fetched setup'); res.writeHead(200, cors); return res.end(body); }
  if (req.method === 'POST' && req.url === '/sync/' + sid + '/reply') {
    let b = '';
    req.on('data', (c) => { b += c; });
    req.on('end', () => {
      let text;
      try { text = open(Buffer.from(b, 'base64'), 'plundarr-sync-1-reply'); } catch (e) { res.writeHead(400, cors); return res.end('Rejected'); }
      console.log('TV replied:', text);
      if (text.indexOf('QC:') === 0) {
        http.request({ host: 'localhost', port: 8096, method: 'POST', path: '/QuickConnect/Authorize?code=' + text.slice(3) + '&userId=u1', headers: { Authorization: 'MediaBrowser Token="jf-token"' } }, (r) => {
          console.log('approved Quick Connect:', r.statusCode);
          res.writeHead(200, cors); res.end('OK');
          server.close();
        }).end();
      } else { res.writeHead(200, cors); res.end('OK'); server.close(); }
    });
    return;
  }
  res.writeHead(404, cors); res.end();
});
server.listen(47870, () => console.log('fake phone waiting on :47870 for session', sid));
