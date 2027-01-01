// Downloads that can be watched before they are complete. Plundarr Server does the work.
import { json, request } from './http.js';
import { baseUrl } from './store.js';
import { toast } from './ui.js';
import { data } from './data.js';
import { playJellyfin } from './player.js';

/** How far each title's download is, in percent by the title's key: filled in by the library's own check of the queue. */
export const onItsWay = { percent: {}, episodes: {} };
const roots = {};   // by server address: { at, root }, asked again after five minutes

/** Plundarr's address: where Radarr or Sonarr is linked through it, else port 7575 on the same machine, or plundarr.wg beside radarr.wg. `again` asks once more after a "no". */
export function rootOf(client, again) {
  const base = baseUrl(client.config), known = roots[base];
  if (known && (known.root || !again && Date.now() - known.at < 300000)) return Promise.resolve(known.root);
  const through = /^(.*)\/(radarr|sonarr)$/.exec(base), c = client.config;
  const keep = (r) => { roots[base] = { at: Date.now(), root: r }; return r; };
  if (through) return Promise.resolve(through[1]);
  const name = /^[^.:]+\.(.*[a-z].*)$/i.exec(c.host), tries = [];
  if (!c.useHttps) tries.push(baseUrl({ host: c.host, port: 7575, useHttps: false }));
  if (name) tries.push(baseUrl({ host: 'plundarr.' + name[1], port: c.port, useHttps: c.useHttps }));
  return tries.reduce((p, root) => p.then((found) => found || isPlundarr(root).then((yes) => (yes ? root : null))), Promise.resolve(null)).then(keep);
}

/** Asked without the key, so that only goes to something that is Plundarr. */
export const isPlundarr = (root) => request('GET', root + '/plundarr/v1/state', { timeout: 5000 }).then((r) => { const s = JSON.parse(r.text); return !!s.version && 'needsSetup' in s; }).catch(() => false);

/** What is on its way for a title in the library. */
export async function arriving(client, item) {
  const root = await rootOf(client);
  if (!root) return [];
  const engine = item.service === 'RADARR' ? 'radarr' : 'sonarr';
  const r = await json('GET', root + '/plundarr/v1/arriving?engine=' + engine + '&id=' + item.id, { headers: { 'X-Api-Key': client.config.apiKey } });
  return ((r && r.items) || []).filter((a) => a.engine === engine && a.mediaId === item.id);
}

// Plundarr asks every indexer at once and answers within seconds. Without one, or with an older one, Radarr and Sonarr
// search themselves as before. what: { movieId }, { episodeId } or { seriesId, seasonNumber }.
const asked = (what) => Object.assign({ engine: what.movieId ? 'radarr' : 'sonarr' }, what);
const own = (client, method, path, opts) => rootOf(client).then((root) => (root
  ? json(method, root + '/plundarr/v1/' + path, Object.assign({ headers: { 'X-Api-Key': client.config.apiKey }, timeout: 90000 }, opts)) : null))
  .catch((e) => { if (e.status === 404) return null; let why; try { why = JSON.parse(e.body).error; } catch (x) { /* not its own words */ } throw why ? new Error(why) : e; });

/** Finds one movie or episode and starts it. Resolves to what to say about it. */
export async function findNow(client, what, name) {
  const r = await own(client, 'POST', 'get', { json: asked(what) });
  if (!r) { await (what.movieId ? client.searchNow({ id: what.movieId }) : client.searchEpisodes([what.episodeId])); return 'Searching for ' + name; }
  if (r.result === 'grabbed') return name + ': downloading' + (r.quality ? ' ' + r.quality : '');
  if (r.result === 'queued') return name + ' is already downloading';
  return r.found ? 'No release of ' + name + ' fits your quality settings' : 'Nothing found for ' + name + ' yet';
}

/** Every release there is. longer: Radarr or Sonarr looks, which takes up to a minute and can find a little more. */
export async function findReleases(client, what, longer) {
  const r = longer ? null : await own(client, 'GET', 'releases?' + Object.entries(asked(what)).map((x) => x.join('=')).join('&')).catch(() => null);
  return r && r.items && r.items.length ? client.toReleases(r.items) : client.releases(what);
}

/** Downloads one of findReleases. */
export const takeRelease = (client, r, what) => (r.quick ? own(client, 'POST', 'releases', { json: Object.assign(asked(what), { guid: r.guid }), timeout: 240000 }) : client.grab(r, what));

export const whyNot = (a) => ({ soon: 'Ready in a few seconds', slow: 'Too slow to watch yet', waiting: 'Waiting for the download' }[a.state] || 'Ready in a few seconds');

/** What happens to a download once it is all in. */
export const STEPS = { checking: 'Checking the download', unpacking: 'Unpacking', saving: 'Moving to the library' };
/** "Downloading 14%", from how far it is or its step. */
export const comingWords = (x) => STEPS[x] || 'Downloading ' + x + '%';

/** "Downloading 14% · 6 min left" */
export function arrivingWords(a) {
  if (STEPS[a.step]) return STEPS[a.step];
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
