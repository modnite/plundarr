// Torrents that can be watched before they have finished downloading. Plundarr Server does the work.
import { json, request } from './http.js';
import { baseUrl } from './store.js';
import { toast } from './ui.js';
import { data } from './data.js';
import { playJellyfin } from './player.js';

/** How far each title's download is, in percent by the title's key: filled in by the library's own check of the queue. */
export const onItsWay = { percent: {}, episodes: {} };
const roots = {};   // by server address: { at, root }, asked again after five minutes

/** Plundarr's address: where Radarr or Sonarr is linked through it, else port 7575 on the same machine, or plundarr.wg beside radarr.wg. */
function rootOf(client) {
  const base = baseUrl(client.config), known = roots[base];
  if (known && (known.root || Date.now() - known.at < 300000)) return Promise.resolve(known.root);
  const through = /^(.*)\/(radarr|sonarr)$/.exec(base), c = client.config;
  const keep = (r) => { roots[base] = { at: Date.now(), root: r }; return r; };
  if (through) return Promise.resolve(through[1]);
  const name = /^[^.:]+\.(.*[a-z].*)$/i.exec(c.host), tries = [];
  if (!c.useHttps) tries.push(baseUrl({ host: c.host, port: 7575, useHttps: false }));
  if (name) tries.push(baseUrl({ host: 'plundarr.' + name[1], port: c.port, useHttps: c.useHttps }));
  // Asked without the key, so that only goes to something that is Plundarr.
  const is = (root) => request('GET', root + '/plundarr/v1/state', { timeout: 5000 }).then((r) => { const s = JSON.parse(r.text); return !!s.version && 'needsSetup' in s; }).catch(() => false);
  return tries.reduce((p, root) => p.then((found) => found || is(root).then((yes) => (yes ? root : null))), Promise.resolve(null)).then(keep);
}

/** What is on its way for a title in the library. */
export async function arriving(client, item) {
  const root = await rootOf(client);
  if (!root) return [];
  const engine = item.service === 'RADARR' ? 'radarr' : 'sonarr';
  const r = await json('GET', root + '/plundarr/v1/arriving?engine=' + engine + '&id=' + item.id, { headers: { 'X-Api-Key': client.config.apiKey } });
  return ((r && r.items) || []).filter((a) => a.engine === engine && a.mediaId === item.id);
}

export const whyNot = (a) => ({ soon: 'Ready in a few seconds', slow: 'Too slow to watch yet', waiting: 'Waiting for the download' }[a.state] || 'Ready in a few seconds');

/** "Downloading 14% · 6 min left" */
export function arrivingWords(a) {
  const m = Math.ceil((a.left || 0) / 60);
  return 'Downloading ' + Math.round(a.progress * 100) + '%' + (!m ? '' : ' · ' + (m < 60 ? m + ' min' : Math.round(m / 60) + ' h') + ' left');
}

export async function playArriving(client, a) {
  if (!data.jf) { toast('Sign in to Jellyfin in Settings to play here.'); return; }
  try {
    const root = await rootOf(client);
    const r = await json('POST', root + '/plundarr/v1/arriving/play', { headers: { 'X-Api-Key': client.config.apiKey }, json: { hash: a.hash, file: a.file }, timeout: 40000 });
    const jf = await data.jf.item(r.item);
    playJellyfin(jf, jf.canResume);
  } catch (e) {
    let why = ''; try { why = JSON.parse(e.body).error; } catch (x) { /* not Plundarr's own words */ }
    toast(why || e.message);
  }
}
