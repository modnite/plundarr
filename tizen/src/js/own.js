// Movies and shows for anyone who signs in to Jellyfin through Plundarr Server: it gives this TV a key of its own that can do
// what that account may. Servers linked another way (copied from a phone, typed in) are left alone. Same as the Android app's OwnKey.
import { json } from './http.js';
import { store, baseUrl } from './store.js';
import { isPlundarr } from './arriving.js';
import { authHeader, publicInfo } from './jellyfin.js';

const KEY = 'plundarr.own';
const read = () => { try { return JSON.parse(localStorage.getItem(KEY) || 'null'); } catch (e) { return null; } };
const keep = (o) => { try { if (o) localStorage.setItem(KEY, JSON.stringify(o)); else localStorage.removeItem(KEY); } catch (e) { /* full */ } };
const linked = () => store.servers.filter((s) => s.service !== 'PROWLARR');
const mine = () => { const o = read(); return o ? linked().filter((s) => s.apiKey === o.key) : []; };
const rootOfJf = (j) => { const m = j && j.token && j.auth === 'USER' && /^(.*)\/jellyfin$/.exec(baseUrl(j)); return m ? m[1] : null; };

/** This account can't look after the library (remove, monitor, choose releases), so those buttons stay away. */
export const limited = () => mine().length > 0 && read().role !== 'admin';

/** Where Jellyfin is for an address someone typed: a name without a port is tried securely first, and under /jellyfin when it is Plundarr. */
export async function findJellyfin(s, typed) {
  const ways = [s], name = /[a-z]/i.test(s.host) && s.host.indexOf('.') > 0;
  if (name && !typed && s.port === 8096 && !s.useHttps) ways.unshift(Object.assign({}, s, { port: 443, useHttps: true }));
  let why = null;
  for (let i = 0; i < ways.length; i++) {
    let w = ways[i];
    try {
      if (!String(w.urlBase || '').replace(/\//g, '') && await isPlundarr(baseUrl(w))) w = Object.assign({}, w, { urlBase: '/jellyfin' });
      const info = await publicInfo(w);
      if (!info || !info.Version) throw new Error('No Jellyfin there.');
      return Object.assign({ version: info.Version }, w);
    } catch (e) { why = e; }
  }
  throw why;
}

async function link(j) {
  const had = mine(), root = rootOfJf(j);
  if (linked().length > had.length) return false;   // linked another way
  if (!root) { forgetOwn(); return false; }
  if (!await isPlundarr(root)) return false;
  let got;
  try { got = await json('POST', root + '/plundarr/v1/link', { headers: { Authorization: authHeader(j.token) }, json: {}, timeout: 15000 }); }
  catch (e) { if (e.status === 404) return false; throw e; }   // 404: an older Plundarr Server
  const list = ((got && got.file && got.file.servers) || []).filter((s) => s.service === 'RADARR' || s.service === 'SONARR');
  if (!list.length) return false;
  keep({ key: list[0].apiKey, role: got.role });
  store.setServers(store.servers.filter((s) => s.service === 'PROWLARR').concat(list));
  return true;
}

/** After signing in. Fails when there is nothing to browse yet and Plundarr didn't answer. */
export const signedIn = (j) => link(j).catch(() => { if (!linked().length) throw new Error("Signed in, but the movies and shows didn't answer. Try again."); });

/** When the app opens: a key that no longer works is replaced, and what the account may do can have changed. True when the links changed. */
export async function checkOwn() {
  const j = store.jellyfin, root = rootOfJf(j), had = mine();
  if (!root) return false;
  try {
    if (had.length) {
      if (baseUrl(had[0]).replace(/\/[^/]*$/, '') !== root) return false;
      try {
        const me = await json('GET', root + '/plundarr/v1/me', { headers: { 'X-Api-Key': had[0].apiKey }, timeout: 15000 });
        if (me && me.role) keep({ key: had[0].apiKey, role: me.role });
        return false;
      } catch (e) { if (e.status !== 401) return false; }
    }
    return await link(j);
  } catch (e) { return false; }
}

/** Signed out of Jellyfin: the key ended with it. */
export function forgetOwn() {
  const gone = mine();
  keep(null);
  if (gone.length) store.setServers(store.servers.filter((s) => gone.indexOf(s) < 0));
}
