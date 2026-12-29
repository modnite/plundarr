// The library, the queue and what Jellyfin knows about it, shared by every page.
import { draw, pad, plural, toast, date, left } from './ui.js';
import { radarr, sonarr, jf, own, command } from './api.js';

export const S = {
  me: null, movies: null, shows: null, err: {}, queue: [], arriving: [], queueErr: {}, matches: null, sessions: [],
  ver: { lib: 0, queue: 0, match: 0 },
};
export const can = (what) => { const r = S.me && S.me.role; return what === 'admin' ? r === 'admin' : what === 'add' ? r === 'admin' || r === 'add' : true; };
export const linked = (id) => !!(S.me && S.me.linked && S.me.linked[id]);

// ---- Radarr and Sonarr titles
const LOW_NAMES = ['CAM', 'TELESYNC', 'TELECINE', 'WORKPRINT', 'DVDSCR', 'REGIONAL'];
const LOW_SOURCES = { cam: 'CAM', telesync: 'TELESYNC', telecine: 'TELECINE', workprint: 'WORKPRINT' };
export function lowName(q) {
  if (!q) return null;
  const n = String(q.name || '').toUpperCase();
  return LOW_NAMES.includes(n) ? n : LOW_SOURCES[String(q.source || '').toLowerCase()] || null;
}
export const lowWord = (n) => ({ TELESYNC: 'Telesync', TELECINE: 'Telecine', WORKPRINT: 'Workprint', DVDSCR: 'Screener', REGIONAL: 'Regional' }[n] || 'Cam');
const sharp = window.devicePixelRatio > 1.2;
export function poster(raw, big) {
  const i = (raw.images || []).find((x) => x && x.coverType === 'poster');
  if (!i) return null;
  if (raw.id && /MediaCover/.test(i.url || '')) return i.url.replace(/poster(-\d+)?\.jpg/, big || sharp ? 'poster-500.jpg' : 'poster-250.jpg');
  const u = i.remoteUrl || i.url;
  return !u ? null : u.replace(/(image\.tmdb\.org\/t\/p\/)(original|w\d+)\//, big ? '$1w500/' : '$1w342/');
}
/** The large picture of a title: Jellyfin's when it has one, else the one Radarr or Sonarr keeps. */
export function backdrop(item, h = 900) {
  const j = jfFor(item), i = ((item.raw && item.raw.images) || []).find((x) => x && x.coverType === 'fanart');
  if (j && j.backdrop) return jfImage(j.backdrop, 'Backdrop', h);
  if (!i) return null;
  return item.id && /MediaCover/.test(i.url || '') ? (h < 400 ? i.url.replace(/fanart(-\d+)?\.jpg/, 'fanart-360.jpg') : i.url) : (i.remoteUrl || i.url || '').replace(/(image\.tmdb\.org\/t\/p\/)(original|w\d+)\//, h < 400 ? '$1w780/' : '$1w1280/') || null;
}
/** "Season 2, episode 5", or without the season when that is plain from where it stands. */
export const epWords = (s, e) => (s == null || e == null ? '' : s === 0 ? `Special ${e}` : `Season ${s}, episode ${e}`);
export function toItem(kind, raw) {
  const id = raw.id > 0 ? raw.id : null, st = raw.statistics || {}, r = raw.ratings || {};
  const have = st.episodeFileCount || 0, total = st.episodeCount || 0;
  const seasons = (raw.seasons || []).filter((s) => s.seasonNumber > 0).length || st.seasonCount || 0;
  const rating = (r.imdb && r.imdb.value) || (r.tmdb && r.tmdb.value) || r.value || null;
  const low = kind === 'movie' && raw.movieFile && raw.movieFile.quality ? lowName(raw.movieFile.quality.quality) : null;
  return {
    kind, id, key: kind + ':' + (id || raw.tmdbId || raw.tvdbId || raw.title), title: raw.title || 'Untitled', sort: raw.sortTitle || String(raw.title).toLowerCase(),
    year: raw.year > 0 ? raw.year : null, raw, poster: poster(raw), seasons, have, total, low,
    onDisk: kind === 'movie' ? raw.hasFile === true : have > 0, missing: id != null && (kind === 'movie' ? !raw.hasFile : have < total),
    released: kind !== 'movie' || raw.isAvailable !== false, monitored: raw.monitored === true, rating: rating ? Number(rating) : null,
    size: kind === 'movie' ? (raw.movieFile && raw.movieFile.size) || 0 : st.sizeOnDisk || 0,
    added: Date.parse((raw.movieFile && raw.movieFile.dateAdded) || raw.added || '') || 0,
    quality: raw.movieFile && raw.movieFile.quality ? raw.movieFile.quality.quality.name : '',
  };
}
export const itemOf = (kind, id) => ((kind === 'movie' ? S.movies : S.shows) || []).find((x) => x.id === Number(id)) || null;
export const arrOf = (kind) => (kind === 'movie' ? radarr : sonarr);
export const serverOf = (kind) => (kind === 'movie' ? 'radarr' : 'sonarr');
export const serverName = (kind) => (kind === 'movie' ? 'Radarr' : 'Sonarr');

export async function loadLibrary(kind) {
  if (!kind) return Promise.all([loadLibrary('movie'), loadLibrary('show')]);
  const s = serverOf(kind), k = kind === 'movie' ? 'movies' : 'shows';
  if (!linked(s)) { S[k] = []; return; }
  try {
    const list = await arrOf(kind).get(kind === 'movie' ? 'movie' : 'series', null, { timeout: 60000 });
    S[k] = list.map((r) => toItem(kind, r));
    delete S.err[s];
  } catch (e) { S.err[s] = e; }
  S.ver.lib++;
  draw();
}
/** Puts one changed title back in the list without loading everything. */
export function patch(kind, raw) {
  const k = kind === 'movie' ? 'movies' : 'shows', it = toItem(kind, raw), l = S[k] || (S[k] = []), i = l.findIndex((x) => x.id === it.id);
  if (i >= 0) l[i] = it; else l.push(it);
  S.ver.lib++; draw();
  return it;
}
export async function refreshItem(kind, id) { return patch(kind, await arrOf(kind).get((kind === 'movie' ? 'movie/' : 'series/') + id)); }

// ---- the queue
const PHASES = {
  downloading: ['Downloading'], queued: ['Queued in client'], paused: ['Paused'], delayed: ['Delayed'],
  clientUnavailable: ['Client unavailable', 1], importPending: ['Waiting to import'], importing: ['Importing'], importBlocked: ['Import blocked', 1], imported: ['Imported'],
  failedPending: ['Failed, waiting', 1], failed: ['Failed', 1], warning: ['Needs attention', 1], completed: ['Completed'], unknown: ['Unknown'],
};
function phaseOf(o) {
  const st = String(o.status || '').toLowerCase(), s = String(o.trackedDownloadState || '').toLowerCase(), ts = String(o.trackedDownloadStatus || '').toLowerCase();
  if (s === 'importblocked') return 'importBlocked';
  if (s === 'failedpending') return 'failedPending';
  if (s === 'failed' || st === 'failed') return 'failed';
  if (s === 'importing') return 'importing';
  if (s === 'imported') return 'imported';
  if (s === 'importpending') return ts === 'warning' ? 'importBlocked' : 'importPending';
  if (st === 'delay' || st === 'pending') return 'delayed';
  if (st === 'downloadclientunavailable') return 'clientUnavailable';
  if (st === 'paused') return 'paused';
  if (st === 'queued') return 'queued';
  if (ts === 'warning' || ts === 'error' || st === 'warning') return 'warning';
  return st === 'completed' ? 'completed' : st === 'downloading' ? 'downloading' : 'unknown';
}
const messages = (o) => { const out = []; (o.statusMessages || []).forEach((m) => { const l = (m.messages || []).filter(Boolean); if (l.length) out.push(...l); else if (m.title) out.push(m.title); }); if (o.errorMessage) out.push(o.errorMessage); return [...new Set(out)]; };
export const epCode = (s, e) => 'S' + pad(s) + 'E' + pad(e);
/** "12 min left" from Radarr's "00:12:08". */
export function timeleft(s) {
  const m = /^(?:(\d+)\.)?(\d+):(\d+):(\d+)/.exec(s || '');
  if (!m) return '';
  const min = (+(m[1] || 0)) * 1440 + +m[2] * 60 + +m[3] + (+m[4] > 0 ? 1 : 0);
  return !min ? '' : min >= 1440 ? plural(Math.round(min / 1440), 'day') + ' left' : min >= 60 ? `${Math.floor(min / 60)} h ${min % 60} min left` : min + ' min left';
}
const STEPS = { checking: 'Checking the download', unpacking: 'Unpacking', saving: 'Moving to the library' };
/** "Downloading 41%", or what happens to it once it is all in. */
export const coming = (q, percent = q.percent) => (q.step ? q.word : `${q.word} ${Math.round(percent)}%`);
function entry(kind, o) {
  const phase = phaseOf(o), size = o.size || 0, media = kind === 'movie' ? o.movie : o.series, ep = o.episode, lib = itemOf(kind, o.movieId || o.seriesId);
  const done = ['importPending', 'importBlocked', 'importing', 'imported', 'completed'].includes(phase), code = ep ? epCode(ep.seasonNumber, ep.episodeNumber) : '';
  const name = media ? media.title : lib ? lib.title : o.title || 'Unknown';
  return {
    kind, id: o.id, key: kind + ':' + o.id, raw: o, itemId: o.movieId || o.seriesId || null, episodeId: o.episodeId || null, name, code, title: name + (code ? ' ' + code : ''), poster: lib ? lib.poster : media ? poster(media) : null,
    phase, step: (phase === 'downloading' && STEPS[o.step] && o.step) || '', word: (phase === 'downloading' && STEPS[o.step]) || PHASES[phase][0], attention: !!PHASES[phase][1], messages: messages(o), percent: done ? 100 : size > 0 ? Math.max(0, Math.min(100, 100 * (1 - (o.sizeleft || 0) / size))) : 0,
    quality: (o.quality && o.quality.quality && o.quality.quality.name) || '', size, left: timeleft(o.timeleft), release: o.title || '', client: o.downloadClient || '', indexer: cleanIndexer(o.indexer),
    protocol: o.protocol || '', path: o.outputPath || '', downloadId: o.downloadId || null, until: o.estimatedCompletionTime || null, added: o.added || null,
  };
}
/** A season pack is one download, so its episodes become one entry. */
function merge(list) {
  const out = [], by = new Map();
  list.forEach((q) => {
    if (q.ids) { out.push(q); return; }
    q.ids = [q.id]; q.episodeIds = q.episodeId ? [q.episodeId] : []; q.eps = q.raw.episode ? [q.raw.episode] : [];
    const k = q.kind === 'show' && q.downloadId ? q.itemId + ':' + q.downloadId : null, a = k && by.get(k);
    if (!a) { out.push(q); if (k) by.set(k, q); return; }
    a.ids.push(q.id); a.episodeIds.push(...q.episodeIds); a.eps.push(...q.eps); a.messages = [...new Set([...a.messages, ...q.messages])];
  });
  by.forEach((q) => {
    if (q.eps.length < 2) return;
    q.eps.sort((a, b) => a.seasonNumber - b.seasonNumber || a.episodeNumber - b.episodeNumber);
    const a = q.eps[0], z = q.eps[q.eps.length - 1];
    q.code = a.seasonNumber === z.seasonNumber ? `${epCode(a.seasonNumber, a.episodeNumber)}–E${pad(z.episodeNumber)}` : `S${pad(a.seasonNumber)}–S${pad(z.seasonNumber)}`;
    q.title = q.name + ' ' + q.code;
  });
  return out;
}
export const cleanIndexer = (n) => String(n || '').replace(/ \(Prowlarr\)$/, '');
let sigNow = '';
export async function loadQueue(fresh) {
  const one = async (kind) => {
    const s = serverOf(kind);
    if (!linked(s)) return [];
    try {
      if (fresh === true && can('add')) await command(s, { name: 'RefreshMonitoredDownloads' }, 2500).catch(() => null);
      const r = await arrOf(kind).get('queue', kind === 'movie' ? { page: 1, pageSize: 500, includeMovie: true, includeUnknownMovieItems: true } : { page: 1, pageSize: 500, includeSeries: true, includeEpisode: true, includeUnknownSeriesItems: true });
      delete S.queueErr[s];
      return (r.records || []).map((o) => entry(kind, o));
    } catch (e) { S.queueErr[s] = e; return S.queue.filter((x) => x.kind === kind); }
  };
  const next = merge((await Promise.all([one('movie'), one('show')])).flat()), before = S.queue;
  const sig = JSON.stringify(next.map((x) => [x.key, x.phase, x.step, Math.round(x.percent), x.left, x.messages]));
  // Something left the queue, so the library may have changed.
  const gone = before.filter((x) => !next.some((y) => y.key === x.key));
  S.queue = next;
  if (sig !== sigNow) { sigNow = sig; S.ver.queue++; draw(); }
  if (gone.length) { [...new Set(gone.map((x) => x.kind))].forEach((k) => loadLibrary(k)); if (S.matches) setTimeout(loadMatches, 20000); }
  S.queueLoaded = true;
  loadArriving();
}
/** Downloads that can be watched before they are complete, as Plundarr Server sees them. */
let arrivingNow = '';
async function loadArriving(open) {
  if (!open && !S.queue.some((q) => q.phase === 'downloading') && !S.arriving.length) return;
  const l = (await own.get('arriving').catch(() => null) || {}).items || [], sig = JSON.stringify(l.map((a) => [a.hash, a.file, a.state, a.step, Math.round(a.progress * 100), a.item]));
  S.arriving = l;
  if (sig !== arrivingNow) { arrivingNow = sig; S.ver.queue++; draw(); }
}
export const arrivingFor = (item, episodeId) => S.arriving.find((a) => a.engine === serverOf(item.kind) && a.mediaId === item.id && (episodeId == null || (a.episode && a.episode.id === episodeId)));
export const inQueue = (item) => S.queue.filter((q) => q.kind === item.kind && q.itemId === item.id);

// ---- Jellyfin: which titles play, and where you stopped
export const TICKS = 1e7;
export function jfItem(o) {
  const u = o.UserData || {};
  const x = {
    id: o.Id, name: o.Name || 'Untitled', type: o.Type || '', seriesId: o.SeriesId || null, seriesName: o.SeriesName || null, seasonId: o.SeasonId || null, season: o.ParentIndexNumber, episode: o.IndexNumber,
    year: o.ProductionYear || null, overview: o.Overview || '', length: (o.RunTimeTicks || 0) / TICKS, at: (u.PlaybackPositionTicks || 0) / TICKS, played: !!u.Played, lastPlayed: Date.parse(u.LastPlayedDate || '') || 0,
    ids: o.ProviderIds || {}, image: !!(o.ImageTags && o.ImageTags.Primary), backdrop: (o.BackdropImageTags || []).length ? o.Id : (o.ParentBackdropImageTags || []).length ? o.ParentBackdropItemId : null, people: o.People || [],
  };
  x.series = x.type === 'Series'; x.playable = ['Movie', 'Episode', 'Video', 'MusicVideo'].includes(x.type); x.resume = x.at > 0;
  x.percent = x.length > 0 && x.at > 0 ? Math.min(100, 100 * x.at / x.length) : 0;
  x.code = x.season != null && x.episode != null ? epCode(x.season, x.episode) : '';
  return x;
}
const jfItems = (r) => ((r && r.Items) || r || []).map(jfItem);
export const jfImage = (id, type = 'Primary', h = 360) => `/jellyfin/Items/${id}/Images/${type}?fillHeight=${h}&quality=90`;
const uid = () => S.me.userId;

async function index(type) {
  const all = [];
  for (let start = 0; ;) {
    const r = await jf.get('Items', { userId: uid(), IncludeItemTypes: type, Recursive: true, Fields: 'ProviderIds', EnableImages: true, ImageTypeLimit: 1, EnableImageTypes: 'Primary,Backdrop', EnableUserData: true, CollapseBoxSetItems: false, SortBy: 'SortName', SortOrder: 'Ascending', StartIndex: start, Limit: 1000 }, { timeout: 60000 });
    const page = (r && r.Items) || [];
    page.forEach((o) => { if (String(o.LocationType).toLowerCase() !== 'virtual') all.push(jfItem(o)); });
    start += page.length;
    if (!page.length || start >= r.TotalRecordCount) return all;
  }
}
const norm = (t) => String(t || '').toLowerCase().replace(/[^a-z0-9]/g, '');
class ProviderIndex {
  constructor(list) {
    this.tmdb = {}; this.imdb = {}; this.tvdb = {}; this.ty = {}; this.title = {};
    list.forEach((it) => {
      const m = /^(.+?)\s*\((\d{4})\)$/.exec(it.name.trim()), year = it.year || (m ? Number(m[2]) : null), k = norm(m ? m[1] : it.name);
      it._year = year; it._ids = {};
      if (!this.ty[k + '|' + (year || 0)]) this.ty[k + '|' + (year || 0)] = it;
      (this.title[k] = this.title[k] || []).push(it);
      Object.keys(it.ids).forEach((x) => { if (it.ids[x]) it._ids[x.toLowerCase()] = String(it.ids[x]).toLowerCase(); });
      ['tmdb', 'imdb', 'tvdb'].forEach((x) => { if (it._ids[x] && !this[x][it._ids[x]]) this[x][it._ids[x]] = it; });
    });
  }

  find(want, title, year, titleOnly) {
    for (const k of ['tvdb', 'tmdb', 'imdb']) if (want[k] && this[k][want[k]]) return this[k][want[k]];
    // Titles only match when the years are close and no id says it is something else.
    const fine = (c) => c && !Object.keys(want).some((k) => want[k] && c._ids[k] && c._ids[k] !== want[k]), k = norm(title.replace(/\s*\(\d{4}\)$/, ''));
    for (const y of [year || 0, ...(year ? [year - 1, year + 1] : [])]) if (fine(this.ty[k + '|' + y])) return this.ty[k + '|' + y];
    if (titleOnly) { const c = (this.title[k] || []).filter((x) => (!year || !x._year || Math.abs(x._year - year) <= 1) && fine(x)); if (c.length === 1) return c[0]; }
    return null;
  }
}
/** Shows you are in the middle of: a half-watched episode, or a next one after the last you finished. */
async function inProgress() {
  const none = () => [], half = {}, finished = {}, out = {}, pics = { ImageTypeLimit: 1, EnableImageTypes: 'Primary,Backdrop' };
  const [resume, done, next] = await Promise.all([
    jf.get('UserItems/Resume', { userId: uid(), IncludeItemTypes: 'Episode', Limit: 100, ...pics }).then(jfItems).catch(none),
    jf.get('Items', { userId: uid(), IncludeItemTypes: 'Episode', Recursive: true, Filters: 'IsPlayed', SortBy: 'DatePlayed', SortOrder: 'Descending', Limit: 1000, EnableImages: false, EnableUserData: true, EnableTotalRecordCount: false }).then(jfItems).catch(none),
    jf.get('Shows/NextUp', { userId: uid(), Limit: 200, EnableRewatching: false, nextUpDateCutoff: new Date(Date.now() - 365 * 864e5).toISOString(), ...pics }).then(jfItems).catch(none),
  ]);
  resume.forEach((e) => { if (e.seriesId && (!half[e.seriesId] || e.lastPlayed > half[e.seriesId].lastPlayed)) half[e.seriesId] = e; });
  done.forEach((e) => { if (e.seriesId) finished[e.seriesId] = Math.max(finished[e.seriesId] || 0, e.lastPlayed); });
  // An episode left before you watched others of the show isn't where you are now.
  Object.keys(half).forEach((id) => { if (half[id].lastPlayed >= (finished[id] || 0)) out[id] = { last: half[id].lastPlayed, half: half[id].id, ep: half[id] }; });
  next.forEach((e) => {
    if (!e.seriesId || out[e.seriesId] || (e.season === 1 && e.episode === 1 && !e.resume)) return;
    out[e.seriesId] = { last: Math.max(finished[e.seriesId] || 0, e.lastPlayed), half: null, ep: e };
  });
  return out;
}
export async function loadMatches() {
  if (!linked('jellyfin') || !uid()) return;
  try {
    const [movies, series, prog] = await Promise.all([index('Movie'), index('Series'), inProgress()]);
    const newest = (l, f) => l.map((it, i) => ({ it, i, t: f(it) })).sort((a, b) => b.t - a.t || a.i - b.i).map((x) => x.it);
    S.matches = { movies: new ProviderIndex(newest(movies, (m) => m.lastPlayed)), shows: new ProviderIndex(newest(series, (x) => (prog[x.id] ? prog[x.id].last : 0))), prog, found: new Map() };
    delete S.err.jellyfin;
  } catch (e) { S.err.jellyfin = e; }
  S.ver.match++;
  draw();
}
/** The Jellyfin entry of a library title, or null when Jellyfin doesn't have it. */
export function jfFor(item) {
  if (!S.matches || !item || !item.id) return null;
  const c = S.matches.found, k = item.key + '|' + item.onDisk;
  if (c.has(k)) return c.get(k);
  const r = item.raw, want = { tmdb: r.tmdbId > 0 ? String(r.tmdbId) : null, imdb: r.imdbId ? String(r.imdbId).toLowerCase() : null, tvdb: item.kind === 'show' && r.tvdbId > 0 ? String(r.tvdbId) : null };
  const x = (item.kind === 'movie' ? S.matches.movies : S.matches.shows).find(want, item.title, item.year, item.onDisk);
  c.set(k, x);
  return x;
}
export const progressOf = (j) => (j && j.series ? S.matches.prog[j.id] || null : j && j.resume ? { last: j.lastPlayed, ep: j } : null);
export const jfGet = async (id) => jfItem(await jf.get('Items/' + id, { userId: uid() }));
export const jfEpisodes = async (id) => jfItems(await jf.get('Shows/' + id + '/Episodes', { userId: uid(), Fields: 'Overview,ProviderIds' }));
export async function nextUp(id) {
  const at = S.matches && S.matches.prog[id];
  if (at && at.half) { const e = await jfGet(at.half).catch(() => null); if (e && e.resume) return e; }
  return jfItems(await jf.get('Shows/NextUp', { userId: uid(), seriesId: id, Limit: 1, Fields: 'Overview' }))[0] || null;
}
/** The episode after this one that can be played, into the next season. Specials only follow a special. */
export async function episodeAfter(ep) {
  if (!ep.seriesId) return null;
  const l = jfItems(await jf.get('Shows/' + ep.seriesId + '/Episodes', { userId: uid(), startItemId: ep.id, isMissing: false, Limit: 30, Fields: 'Overview' }));
  const here = l.find((e) => e.id === ep.id), special = !!here && here.season === 0;
  return l.find((e) => e.id !== ep.id && (special || e.season !== 0)) || null;
}

/** Players signed in to Jellyfin that this person may control. This browser is left out. */
export async function loadSessions() {
  if (!linked('jellyfin') || !uid()) return;
  const l = await jf.get('Sessions', { ControllableByUserId: uid(), ActiveWithinSeconds: 960 }).catch(() => null);
  if (!l) return;
  const next = l.filter((x) => x.DeviceId !== S.me.deviceId && (x.SupportsRemoteControl || x.NowPlayingItem));
  if (JSON.stringify(next) !== JSON.stringify(S.sessions)) { S.sessions = next; draw(); }
}
export const playingNow = () => S.sessions.find((x) => x.NowPlayingItem && !(x.PlayState && x.PlayState.IsPaused)) || null;

// ---- what can be done with a title
/** Finds one movie or episode and starts it. Plundarr looks itself, and leaves it to Radarr or Sonarr when nothing suits. */
export async function searchOne(what, name) {
  toast('Searching for ' + name);
  const r = await own.post('get', what, null, { timeout: 90000 });
  if (r.result === 'grabbed') toast(`${name}: downloading${r.quality ? ' ' + r.quality : ''}`);
  else if (r.result === 'queued') toast(`${name} is already downloading`);
  else toast(r.found ? `No release of ${name} fits your quality settings` : `Nothing found for ${name} yet`);
  loadArriving(true); setTimeout(loadQueue, 1500);
}
export function search(item) {
  // Sonarr accepts a search for a show with nothing monitored, and then quietly does nothing.
  const st = item.raw.statistics, seasons = item.raw.seasons || [];
  if (item.kind === 'show' && st && seasons.length && !seasons.some((s) => s.monitored) && (st.episodeCount || 0) <= (st.episodeFileCount || 0)) {
    toast('Nothing in this show is monitored, so there is nothing to search for.');
    return Promise.resolve();
  }
  if (item.kind === 'movie') return searchOne({ engine: 'radarr', movieId: item.id }, item.title);
  return arrOf(item.kind).post('command', { name: 'SeriesSearch', seriesId: item.id })
    .then(() => { toast('Searching for missing episodes of ' + item.title); setTimeout(loadQueue, 6000); });
}
export async function setMonitored(item, v) {
  patch(item.kind, await arrOf(item.kind).put((item.kind === 'movie' ? 'movie/' : 'series/') + item.id, { ...item.raw, monitored: v }));
  toast(v ? 'Monitoring ' + item.title : 'Stopped monitoring ' + item.title);
}
const reason = (x) => String((x && x.reason) || x);
/** Swaps a cam copy for a proper one, also when the quality profile has upgrades off. Same as the phone app. */
export async function upgrade(item) {
  if (inQueue(item).length) return { result: 'busy' };
  const all = (await radarr.get('release', { movieId: item.id }, { timeout: 240000 })) || [], w = (r) => (r.releaseWeight == null ? 1e9 : r.releaseWeight);
  const best = all.filter((r) => { const q = r.quality && r.quality.quality; return q && !lowName(q) && q.name !== 'Unknown' && r.downloadAllowed !== false && (r.rejections || []).every((x) => reason(x).toLowerCase().includes('does not allow upgrades')); }).sort((a, b) => w(a) - w(b))[0];
  if (!best) return { result: 'none' };
  await radarr.post('release', { guid: best.guid, indexerId: best.indexerId });
  setTimeout(loadQueue, 3000);
  return { result: 'grabbed', quality: best.quality.quality.name };
}
export async function upgradeAndTell(item) {
  toast('Looking for a better copy of ' + item.title + '. This can take a minute.');
  const r = await upgrade(item);
  toast(r.result === 'grabbed' ? `${item.title}: downloading ${r.quality}. It replaces the old copy when done.` : r.result === 'busy' ? item.title + ' is already downloading.' : item.title + ': no better release yet.');
}
export async function remove(items, files, exclude) {
  let failed = 0;
  for (const it of items) {
    try { await arrOf(it.kind).del((it.kind === 'movie' ? 'movie/' : 'series/') + it.id, it.kind === 'movie' ? { deleteFiles: files, addImportExclusion: exclude } : { deleteFiles: files, addImportListExclusion: exclude }); } catch (e) { failed++; if (items.length === 1) throw e; }
  }
  await Promise.all([...new Set(items.map((x) => x.kind))].map((k) => loadLibrary(k)));
  toast(items.length === 1 ? 'Removed ' + items[0].title : `Removed ${items.length - failed}` + (failed ? `, ${failed} couldn’t be removed` : ''));
}

// ---- words
/** The line under a poster: the thing you'd most want to know first. One that starts with * stands out. */
export function movieStatus(it) {
  const q = inQueue(it).find((x) => x.phase !== 'imported'), j = jfFor(it);
  if (q) return q.phase === 'downloading' ? '*' + coming(q) : '*' + q.word;
  if (j && j.resume) return '*' + left(j.length - j.at);
  if (it.onDisk) return it.low ? lowWord(it.low) + ' copy' : 'On disk';
  return !it.monitored ? 'Not monitored' : it.released ? '*Missing' : 'Not released';
}
export function showStatus(it) {
  const q = inQueue(it).filter((x) => x.phase !== 'imported'), n = q.reduce((a, x) => a + Math.max(1, x.eps.length), 0);
  if (q.length) return n > 1 ? `*Downloading ${n} episodes` : q[0].phase === 'downloading' ? '*' + coming(q[0]) : '*' + q[0].word;
  if (!it.total) return it.raw.status === 'upcoming' ? 'Not released' : it.monitored ? 'Nothing aired yet' : 'Not monitored';
  return !it.have ? '*Missing' : (it.have < it.total ? `${it.have} of ${it.total}` : it.have) + ' on disk';
}
export const statusOf = (it) => (it.kind === 'movie' ? movieStatus(it) : showStatus(it));
/** "Digital release 29 Dec": when a missing movie can next be had. */
export function nextRelease(raw) {
  const at = (k, w) => { const d = Date.parse(raw[k] || ''); return d > Date.now() ? [d, w] : null; };
  const n = [at('digitalRelease', 'Digital release'), at('physicalRelease', 'Disc release')].filter(Boolean).sort((a, b) => a[0] - b[0])[0] || at('inCinemas', 'In cinemas');
  return n ? n[1] + ' ' + date(n[0]) : null;
}

// ---- staying up to date
export const refresh = () => Promise.all([loadLibrary(), loadQueue(true), loadMatches(), loadSessions()]);
let started = false;
export function start() {
  if (started) return;
  started = true;
  const every = (ms, fn) => setInterval(() => { if (!document.hidden && S.me && !S.me.setup) fn(); }, ms);
  every(15000, () => { if (location.hash !== '#/activity') loadQueue(); loadSessions(); });
  // A title page counts along with its download, because the Play now button waits for it.
  every(2500, () => { if (/^#\/(movie|show)\//.test(location.hash)) loadArriving(true); });
  every(180000, () => { loadLibrary(); loadMatches(); });
  let hidden = 0;
  document.addEventListener('visibilitychange', () => { if (document.hidden) hidden = Date.now(); else if (Date.now() - hidden > 60000 && S.me && !S.me.setup) refresh(); });
}
