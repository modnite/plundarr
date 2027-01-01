// Moves this TV to Plundarr Server's own https address when it has one that works everywhere, as the Android app does.
// The links move once every one of them answers there, and stay as they are when one doesn't. The TV stays signed in.
import { json, request } from './http.js';
import { store, baseUrl, SERVICES } from './store.js';
import { rootOf } from './arriving.js';
import { loadAll } from './data.js';

const plain = (u) => String(u || '').replace(/\/+$/, '').replace(/^(https:\/\/[^/]+):443$/, '$1');
const key = (s) => ({ 'X-Api-Key': s.apiKey });
const idOf = (j) => json('GET', baseUrl(j) + '/System/Info/Public', { timeout: 8000 }).then((r) => (r && r.Id) || null).catch(() => null);

/** True when Plundarr couldn't be reached, so that it is worth another try soon. Once a key was asked for it isn't. */
async function move() {
  let changed = false;
  // Not while something plays: its address is in use.
  if (document.querySelector('video')) return;
  let link = null, root = null;
  for (const s of store.servers.filter((x) => x.service !== 'PROWLARR')) {
    root = await rootOf({ config: s }, true);
    if (root) { link = s; break; }
  }
  if (!root) return true;
  const said = await json('GET', root + '/plundarr/v1/address', { headers: key(link), timeout: 8000 });
  const m = /^https:\/\/([a-z0-9.-]+)(?::(\d+))?$/i.exec(plain(said && said.address));
  if (!m) return;
  const to = m[0], at = { host: m[1], port: Number(m[2]) || 443, useHttps: true };
  if ((await request('GET', to + '/healthz', { timeout: 8000 }).catch(() => ({}))).status !== 200) return true;
  if (plain(root) !== plain(to)) {
    const through = (s) => baseUrl(s) === root + '/' + s.service.toLowerCase();
    let moved = store.servers.filter(through).map((s) => Object.assign({}, s, at));
    const direct = store.servers.filter((s) => !through(s) && s.apiKey);
    if (direct.length) {
      const keys = {};
      direct.forEach((s) => { keys[s.service.toLowerCase()] = s.apiKey; });
      const got = await json('POST', to + '/plundarr/v1/adopt', { json: { name: 'Samsung TV', keys, code: said.code }, timeout: 10000 }).catch(() => null);
      const own = (got && got.file && got.file.servers) || [];
      moved = moved.concat(own.filter((s) => direct.some((d) => d.service === s.service)));
    }
    if (!moved.length) return;
    // Every one has to answer there first, with its key.
    await Promise.all(moved.map((s) => json('GET', baseUrl(s) + '/api/' + SERVICES[s.service].api + '/system/status', { headers: key(s), timeout: 10000 })));
    store.setServers(store.servers.filter((s) => !moved.some((n) => n.service === s.service)).concat(moved));
    changed = true;
  }
  const j = store.jellyfin, next = j && Object.assign({}, j, at, { urlBase: '/jellyfin' });
  if (j && baseUrl(next) !== baseUrl(j)) {
    const here = await idOf(j);
    // Only when it is the same Jellyfin, so the sign-in stays good.
    if (here && here === await idOf(next)) { store.setJellyfin(next); changed = true; }
  }
  if (changed) loadAll();
}

const pauses = [15000, 60000, 180000, 600000];
export function safeAddress(tries) {
  const n = tries || 0;
  return move().catch(() => false).then((soon) => {   // else asked again in an hour
    if (soon && n < pauses.length) setTimeout(() => safeAddress(n + 1), pauses[n]);
  });
}
