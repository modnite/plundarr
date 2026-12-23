// Notifications from this browser while Plundarr is open in a tab. The same thirteen kinds as the phone app.
import { pref, defaults } from './prefs.js';
import { pad, clock } from './ui.js';
import { arrs, own, NAMES } from './api.js';
import { S, linked, can, jfFor, loadMatches, itemOf, jfEpisodes, epCode } from './data.js';

export const KINDS = [
  ['Downloads', [['grabbed', 'Release grabbed', 'A release was sent to your download client', false], ['imported', 'Download finished', 'A movie or episode was imported', true], ['jellyfin', 'Ready to watch on Jellyfin', 'It shows up in your Jellyfin library', true], ['failed', 'Download failed', 'The download client reported a failure', true], ['attention', 'Needs attention', 'Import blocked, waiting on you, or a queue warning', true]]],
  ['Releases and updates', [['upcoming', 'Releasing today', 'Once a day: what is airing or releasing today', false], ['update', 'Plundarr updates', 'Once a day: a new version of Plundarr is out', true]]],
  ['Server health', [['unreachable', 'Server unreachable', 'Radarr or Sonarr couldn’t be reached for a while, and when it’s back', true], ['indexers', 'Indexer problems', 'An indexer is failing or unavailable', true], ['client', 'Download client problems', 'Radarr or Sonarr can’t reach or use the download client', true], ['disk', 'Disk space and folders', 'A media folder is missing or nearly full', true], ['servers', 'Server updates', 'A new version of Radarr, Sonarr or Prowlarr is available', false], ['other', 'Other server warnings', 'Anything else the servers warn about', false]]],
];
const ALL = KINDS.flatMap(([, l]) => l);
defaults({ notifyHere: false, notifyKinds: {} });
export const isOn = (k) => (k in pref.notifyKinds ? pref.notifyKinds[k] : ALL.find((x) => x[0] === k)[3]);
export const turn = (k, v) => { pref.notifyKinds = { ...pref.notifyKinds, [k]: v }; };
export const total = () => [ALL.filter((x) => isOn(x[0])).length, ALL.length];
export const possible = () => 'Notification' in window && isSecureContext;
export const allowed = () => possible() && Notification.permission === 'granted';
export async function askLeave() { return possible() && (await Notification.requestPermission()) === 'granted'; }

export function show(title, body, o = {}) {
  if (!allowed()) return;
  const n = new Notification(title, { body, icon: o.icon || '/icon.png', tag: o.tag, silent: false });
  n.onclick = () => { window.focus(); if (o.to) location.hash = o.to; n.close(); };
}

const KEEP = 'plundarr.notify';
let m = {};
const load = () => { try { m = JSON.parse(localStorage.getItem(KEEP)) || {}; } catch (e) { m = {}; } };
const save = () => { try { localStorage.setItem(KEEP, JSON.stringify(m)); } catch (e) { /* private window */ } };
const say = (kind, title, body, o) => { if (isOn(kind)) show(title, body, o); };

async function history(s) {
  const since = m['h_' + s];
  if (!since) { m['h_' + s] = new Date().toISOString(); return; }
  const l = await arrs[s].get('history/since', s === 'radarr' ? { date: since, includeMovie: true } : { date: since, includeSeries: true, includeEpisode: true }), film = s === 'radarr', groups = new Map();
  (l || []).filter((h) => Date.parse(h.date) > Date.parse(since)).sort((a, b) => Date.parse(a.date) - Date.parse(b.date)).forEach((h) => {
    if (Date.parse(h.date) > Date.parse(m['h_' + s])) m['h_' + s] = h.date;
    const kind = { grabbed: 'grabbed', downloadFolderImported: 'imported', downloadFailed: 'failed' }[h.eventType], k = kind + '|' + (h.downloadId || h.id);
    if (kind) groups.set(k, [...(groups.get(k) || []), h]);
  });
  groups.forEach((g, k) => {
    const kind = k.split('|')[0], h = g[0], it = itemOf(film ? 'movie' : 'show', h.movieId || h.seriesId), name = film ? (h.movie || it || {}).title : (h.series || it || {}).title, ep = h.episode, what = film ? '' : g.length > 1 ? `${g.length} episodes` : ep ? `${epCode(ep.seasonNumber, ep.episodeNumber)} ${ep.title || ''}`.trim() : '';
    const q = h.quality && h.quality.quality && h.quality.quality.name, o = { icon: it && it.poster ? it.poster : undefined, to: film ? `#/movie/${h.movieId}` : `#/show/${h.seriesId}`, tag: k };
    say(kind, name || h.sourceTitle, [what, { grabbed: 'Downloading', imported: 'Finished downloading', failed: 'The download failed' }[kind] + (q ? `, ${q}` : '')].filter(Boolean).join(' · '), o);
    if (kind === 'imported') g.forEach((x) => { m.wait = [...(m.wait || []), { film, id: x.movieId || x.seriesId, s: x.episode && x.episode.seasonNumber, e: x.episode && x.episode.episodeNumber, at: Date.now(), name }]; });
  });
}
async function ready() {
  const l = (m.wait || []).filter((x) => Date.now() - x.at < 3 * 36e5);
  m.wait = l;
  if (!l.length || !linked('jellyfin')) return;
  await loadMatches();
  const seen = {}, done = [];
  for (const x of l) {
    const it = itemOf(x.film ? 'movie' : 'show', x.id), j = it && jfFor(it);
    if (!j) continue;
    if (x.film) { done.push(x); say('jellyfin', x.name, 'Ready to watch on Jellyfin', { icon: it.poster, to: `#/movie/${x.id}`, tag: 'j' + it.key }); continue; }
    const eps = seen[j.id] || (seen[j.id] = await jfEpisodes(j.id).catch(() => []));
    if (eps.some((e) => e.season === x.s && e.episode === x.e)) { done.push(x); say('jellyfin', x.name, `S${pad(x.s)}E${pad(x.e)} is ready to watch on Jellyfin`, { icon: it.poster, to: `#/show/${x.id}`, tag: 'j' + it.key + x.s + x.e }); }
  }
  m.wait = l.filter((x) => !done.includes(x));
}
function attention() {
  const now = S.queue.filter((q) => q.attention).map((q) => q.key), old = m.att;
  m.att = now;
  if (old) S.queue.filter((q) => q.attention && !old.includes(q.key)).forEach((q) => say('attention', q.title, q.messages[0] || q.word, { icon: q.poster, to: '#/activity', tag: 'a' + q.key }));
}
const kindOf = (src) => (/indexer/i.test(src) ? 'indexers' : /downloadclient|remotepath|import(mechanism)?check/i.test(src) ? 'client' : /rootfolder|disk|recycl|mount/i.test(src) ? 'disk' : /update/i.test(src) ? 'servers' : 'other');
async function health(s) {
  let l;
  const down = 'down_' + s;
  try { l = await arrs[s].get('health'); } catch (e) {
    if (e.code && e.code < 500) return;
    if (!m[down]) m[down] = { at: Date.now() };
    else if (!m[down].told && Date.now() - m[down].at > 5 * 6e4) { m[down].told = true; if (s !== 'prowlarr') say('unreachable', `${NAMES[s]} can’t be reached`, `No answer since ${clock(m[down].at)}`, { to: '#/settings/servers', tag: down }); }
    return;
  }
  if (m[down] && m[down].told && s !== 'prowlarr') say('unreachable', `${NAMES[s]} is back`, '', { tag: down });
  delete m[down];
  const now = l.filter((x) => x.type !== 'ok' && x.type !== 'notice').map((x) => x.source + '|' + x.message), old = m['w_' + s];
  m['w_' + s] = now;
  if (old) now.filter((x) => !old.includes(x)).forEach((x) => { const [src, ...msg] = x.split('|'); say(kindOf(src), NAMES[s], msg.join('|'), { to: '#/settings/system', tag: s + src }); });
}
async function daily() {
  const day = new Date().toDateString();
  if (m.day === day || new Date().getHours() < 8) return;
  m.day = day;
  if (isOn('upcoming')) {
    const a = new Date(); a.setHours(0, 0, 0, 0); const b = new Date(+a + 864e5), p = { start: a.toISOString(), end: b.toISOString() }, out = [];
    if (linked('sonarr')) (await arrs.sonarr.get('calendar', { ...p, includeSeries: true }).catch(() => [])).forEach((e) => out.push(`${e.series ? e.series.title : ''} ${epCode(e.seasonNumber, e.episodeNumber)}`));
    if (linked('radarr')) (await arrs.radarr.get('calendar', p).catch(() => [])).forEach((x) => out.push(x.title));
    if (out.length) say('upcoming', 'Releasing today', out.slice(0, 4).join(', ') + (out.length > 4 ? ` and ${out.length - 4} more` : ''), { to: '#/activity/calendar', tag: 'today' });
  }
  if (isOn('update') && can('admin')) { const u = await own.get('updates').catch(() => ({})); if (u.plundarr && newer(u.plundarr, S.me.version) && m.told !== u.plundarr) { m.told = u.plundarr; say('update', `Plundarr ${u.plundarr} is out`, 'The steps are in the release notes.', { to: '#/settings/system', tag: 'update' }); } }
}
export const newer = (a, b) => { const x = String(a).split('.').map(Number), y = String(b).split('.').map(Number); for (let i = 0; i < Math.max(x.length, y.length); i++) if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) > (y[i] || 0); return false; };

async function round() {
  if (!pref.notifyHere || !allowed() || !S.me || S.me.setup || !S.queueLoaded) return;
  load();
  const steps = [...['radarr', 'sonarr'].filter(linked).map((s) => () => history(s)), ready, async () => attention(), ...(can('admin') ? ['radarr', 'sonarr', 'prowlarr'].filter(linked).map((s) => () => health(s)) : []), daily];
  for (const f of steps) await f().catch(() => {});
  save();
}
let started = false;
/** One tab does the looking, however many are open. */
export function startNotify() {
  if (started) return;
  started = true;
  const loop = () => { setTimeout(round, 5000); setInterval(round, 60000); return new Promise(() => {}); };
  if (navigator.locks) navigator.locks.request('plundarr-notify', loop); else loop();
}
