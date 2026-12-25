// One movie or show, choosing a release for it, adding it, and changing where it is kept.
import { draw, esc, bytes, date, plural, length, left, timecode, toast, close, pad, clock, daysAgo } from './ui.js';
import { ic, play, flex, t, cut, B, sw, bar, grow, primary, outl, small, icb, backT, art, tint, wide, lab, seg, h3, line, table, status, two, menu, rows, mrow, go, dialog, cancel, pick, val, inp, cols, loading, empty, ask, tick } from './kit.js';
import { S, can, linked, jfFor, jfImage, jfItem, itemOf, arrOf, serverOf, serverName, inQueue, search, searchOne, setMonitored, upgradeAndTell, refreshItem, loadLibrary, loadMatches, loadQueue, loadSessions, nextRelease, poster, lowWord, epCode, patch, cleanIndexer, arrivingFor } from './data.js';
import { use, need, stale, radarr, sonarr, jf, own } from './api.js';
import { topbar } from './shell.js';
import { playJf, playItem, playOn, download, QUALITIES } from './play.js';
import { removeDialog, watchedRows } from './library.js';
import { selectButton, bulkBar, markWatched, watchedMany, watchedMenu, monitorMenu } from './bulk.js';

const names = (() => { try { return new Intl.DisplayNames(['en'], { type: 'language' }); } catch (e) { return null; } })();
/** "English" from eng, en or English. */
export function langName(c) { if (!c || c === 'und') return ''; try { return names.of(c.toLowerCase()) || c; } catch (e) { return c; } }

// ---- pieces both pages use
const mediaPoster = (it) => `<div style="width: 100%; aspect-ratio: 2 / 3; align-self: start; position: relative">${art(poster(it.raw, true), it.title, 16)}</div>`;
const facts = (a) => `<div style="display: flex; gap: 44px; padding-top: 4px">${a.filter((x) => x[1]).map(([k, v]) => `<span style="display: flex; flex-direction: column; gap: 5px">${t(k, 13, 500, 'var(--mut)')}${t(v, 15, 600)}</span>`).join('')}</div>`;
const profileName = (it) => { const l = use(serverOf(it.kind), 'qualityprofile', null, 300000).data; const p = l && l.find((x) => x.id === it.raw.qualityProfileId); return p ? p.name : ''; };
const face = (src, name) => `<span aria-hidden="true" class="wide" style="position: relative; overflow: hidden; width: 48px; height: 48px; flex-shrink: 0; border-radius: 50%; background: ${tint(name)}">${src ? `<img src="${esc(src)}" alt="" loading="lazy" referrerpolicy="no-referrer">` : ''}</span>`;
const castOf = (l) => l.map((c) => { const i = (c.images || []).find((x) => x && x.remoteUrl); return { name: c.personName, role: c.character, photo: i ? i.remoteUrl.replace(/\/t\/p\/(original|w\d+)\//, '/t/p/w185/') : null }; });
const peopleOf = (j) => ((j && j.People) || []).filter((p) => p.Type === 'Actor' || p.Type === 'GuestStar').map((p) => ({ name: p.Name, role: p.Role, photo: p.PrimaryImageTag ? jfImage(p.Id, 'Primary', 120) : null }));
const castDialog = (title, all) => dialog(() => ({ title: 'Cast', sub: title, w: 560, body: `<div class="scroll" style="max-height: 60vh; margin-right: -12px; padding-right: 12px">${all.map((c, i) => `<div style="${flex} gap: 14px; height: 68px; ${i ? 'border-top: 1px solid var(--line)' : ''}">${face(c.photo, c.name)}${two(c.name, c.role)}</div>`).join('')}</div>`, foot: grow + outl('', 'Close', { f: () => close() }) }));
const castRow = (title, all) => { if (!all.length) return ''; const l = all.slice(0, all.length > 6 ? 5 : 6); return lab('Cast') + `<div style="display: grid; grid-template-columns: repeat(6, minmax(0, 1fr)); gap: 16px">${l.map((c) => `<span style="${flex} gap: 12px; min-width: 0">${face(c.photo, c.name)}${two(c.name, c.role)}</span>`).join('')}${all.length > 6 ? B(`${face(null, '+')}${two(all.length - 5 + ' more', 'Show all')}`, `${flex} gap: 12px; min-width: 0; text-align: left`, { f: () => castDialog(title, all) }) : ''}</div>`; };
const video = (c) => ({ x264: 'H.264', h264: 'H.264', avc: 'H.264', x265: 'HEVC', h265: 'HEVC', hevc: 'HEVC', av1: 'AV1', mpeg2: 'MPEG-2', xvid: 'Xvid', vp9: 'VP9' }[String(c || '').toLowerCase()] || c || '');
const subsText = (s) => { const l = [...new Set(String(s || '').split(/[/,]/).map((x) => langName(x.trim())).filter(Boolean))]; return !l.length ? 'None' : l.length > 2 ? `${l[0]}, ${l.length - 1} more` : l.join(', '); };
const fileRow = (f, del) => { const m = f.mediaInfo || {}; return [f.relativePath ? f.relativePath.split(/[\\/]/).pop() : f.path, f.quality && f.quality.quality.name, bytes(f.size), video(m.videoCodec), [m.audioCodec, m.audioChannels ? Number(m.audioChannels).toFixed(1) : ''].filter(Boolean).join(' '), subsText(m.subtitles), [can('admin') ? icb('trash', 'Delete file', { g: 19, f: del }) : '']]; };
const fileTable = (l, del) => table('minmax(0, 3fr) 130px 90px 90px 120px 130px 44px', ['File', 'Quality', 'Size', 'Video', 'Audio', 'Subtitles', ''], l.map((f) => fileRow(f, () => del(f))), { rh: 52 });
const O = { s: 52, p: 24 };

export async function playOnMenu(it, el) {
  await loadSessions();
  const j = jfFor(it) || it, l = S.sessions.filter((x) => x.SupportsRemoteControl);
  menu(el, 320, () => `<div style="height: 40px; flex-shrink: 0; ${flex}">${t('Play on another device', 16, 700)}</div>` + (l.length ? rows(l.map((x) => [/phone|galaxy|iphone|pixel|android/i.test(x.DeviceName + x.Client) && !/tv/i.test(x.DeviceName + x.Client) ? 'phone' : 'tv', x.DeviceName, () => playOn(x, j), { sub: x.NowPlayingItem ? 'Playing: ' + x.NowPlayingItem.Name : x.Client }])) : `<p style="margin: 6px 0 4px; font-size: 14px; line-height: 21px; color: var(--sub)">No players found. Open Plundarr or Jellyfin on the device first.</p>`));
}
function downloadMenu(j, name, size, height, el) {
  const all = [['Original', size ? bytes(size) : '', null], ...QUALITIES.filter((q) => !height || q[1] <= height + 40).map((q) => [`${q[0]}, ${q[2]} Mbps`, bytes((q[2] + 0.2) * 1e6 / 8 * j.length), q])];
  menu(el, 320, () => `<div style="height: 40px; flex-shrink: 0; ${flex}">${t('Save to this computer', 16, 700)}</div>` + rows(all.map(([a, b, q]) => [null, a, () => download(j, q, name), { r: t(b, 14, 500, 'var(--mut)') }])));
}
const heightOf = (f) => { const m = /x(\d+)/.exec((f && f.mediaInfo && f.mediaInfo.resolution) || ''); return m ? Number(m[1]) : (f && f.quality && f.quality.quality.resolution) || 0; };

// ---- watching a download before it is complete
const notYet = { soon: 'Ready in a few seconds', slow: 'Too slow to watch yet', waiting: 'Waiting for the download' };
let starting = null;
async function playArriving(a) {
  if (starting) return;
  starting = a.hash + a.file; draw();
  try { playJf({ id: (await own.post('arriving/play', { hash: a.hash, file: a.file })).item }, true); } finally { starting = null; draw(); }
}
/** Play now, or in grey why not yet, with how much has arrived under it. */
const arrivingButton = (a, code) => { const busy = starting === a.hash + a.file, on = a.state === 'ready' && !busy; return `<span style="display: flex; flex-direction: column; gap: 10px; position: relative">${on ? primary(play(18), code ? 'Play now ' + code : 'Play now', { s: 52, p: 28, f: () => playArriving(a) }) : `<span role="status" style="${flex} justify-content: center; height: 52px; padding: 0 28px; border-radius: 10px; background: var(--btn); color: var(--mut); font-size: 15px; font-weight: 600; white-space: nowrap">${busy ? 'Starting' : notYet[a.state] || notYet.soon}</span>`}<span style="position: absolute; left: 0; right: 0; top: 62px">${bar(a.progress * 100)}</span></span>`; };

// ---- every button of a title, in sight on its page
/** Watched, and playing it somewhere else. A title that can go either way asks which. */
function watchButtons(it, j) {
  if (!j) return '';
  const ways = watchedRows(it, j).filter(Boolean);
  return outl(ic(j.played ? 'check' : 'eye', 20), 'Watched', { ...O, f: (e, el) => (ways.length > 1 ? watchedMenu(el, (v) => watchedMany([it], v)) : ways[0][2]()) }) + outl(ic('tv', 20), 'Another device', { ...O, f: (e, el) => playOnMenu(it, el) });
}
/** Looking after it. [first]: searching is already the big button. [files]: opens a show's files. */
function careButtons(it, { first, files }) {
  const film = it.kind === 'movie', o = { s: 44, p: 16 }, z = 19;
  const l = [
    can('admin') && outl(ic(it.monitored ? 'check' : 'bookmark', z), it.monitored ? 'Monitored' : 'Monitor', { ...o, f: () => setMonitored(it, !it.monitored) }),
    can('add') && !first && outl(ic('search', z), 'Search', { ...o, tip: film ? '' : 'Search for missing episodes', f: () => search(it) }),
    can('admin') && film && it.onDisk && outl(ic('upgrade', z), 'Upgrade', { ...o, f: () => upgradeAndTell(it) }),
    can('admin') && outl(ic('sliders', z), 'Quality and folder', { ...o, f: () => editDialog(it) }),
    can('admin') && film && outl(ic('list', z), 'Releases', { ...o, h: '#/releases/movie/' + it.id }),
    files && outl(ic('file', z), 'Files', { ...o, f: files }),
    can('admin') && outl(ic('trash', z), 'Remove', { ...o, f: () => removeDialog([it], () => { if (location.hash === `#/${it.kind}/${it.id}`) location.hash = `#/${it.kind}s`; }) }),
  ].filter(Boolean);
  return l.length ? `<div style="${flex} flex-wrap: wrap; gap: 10px">${l.join('')}</div>` : '';
}

// ---- a movie
function moviePage([id]) {
  const it = itemOf('movie', id), back = topbar(backT('', '#/movies'));
  if (!it) return back + (S.movies ? empty('That movie isn’t in your library') : loading());
  const r = it.raw, j = jfFor(it), q = inQueue(it).find((x) => x.phase !== 'imported'), credits = use('radarr', 'credit', { movieId: it.id }, 3600000).data || [];
  const cast = castOf(credits.filter((c) => c.type === 'cast').sort((a, b) => a.order - b.order)), f = r.movieFile, rated = it.rating ? '★ ' + it.rating.toFixed(1) : null;
  const meta = [it.year, r.runtime ? length(r.runtime * 60) : null, r.certification, (r.genres || [])[0], rated].filter(Boolean).join(' · ');
  const a = !j && !it.onDisk ? arrivingFor(it) : null;
  const words = q ? [q.word + (q.phase === 'downloading' ? ` ${Math.round(a ? a.progress * 100 : q.percent)}%` : ''), a ? (a.left ? left(a.left) : '') : q.left].filter(Boolean).join(' · ')
    : a ? 'Downloading' : it.onDisk ? ['On disk', j && j.resume ? left(j.length - j.at) : j && j.played ? 'Watched' : !linked('jellyfin') ? 'Link Jellyfin to play it here' : S.matches && !j ? 'Jellyfin hasn’t found it yet' : null, it.monitored ? null : 'Not monitored'].filter(Boolean).join(' · ')
      : [it.monitored ? (it.released ? 'Missing' : 'Not released') : 'Not monitored', nextRelease(r)].filter(Boolean).join(' · ');
  const acts = a ? arrivingButton(a) : j ? primary(play(18), j.resume ? 'Resume ' + timecode(j.at) : j.played ? 'Play again' : 'Play', { s: 52, p: 28, f: () => playJf(j, j.resume) }) + (j.resume ? outl(ic('restart', 20), 'Start over', { ...O, f: () => playJf(j, false) }) : '') + outl(ic('download', 20), 'Download', { ...O, f: (e, el) => downloadMenu(j, it.title, it.size, heightOf(f), el) }) + watchButtons(it, j, null)
    : it.onDisk ? (can('admin') && linked('jellyfin') && S.matches ? primary(ic('refresh', 20), 'Scan Jellyfin', { s: 52, p: 28, f: async () => { await jf.post('Library/Refresh'); toast('Jellyfin is looking for new files'); setTimeout(loadMatches, 15000); } }) : '')
      : (can('add') ? primary(ic('search', 20), 'Search', { s: 52, p: 28, f: () => search(it) }) : '');
  const low = it.low ? `<div style="${flex} align-self: flex-start; gap: 24px; padding: 8px 8px 8px 18px; border-radius: 26px; background: var(--soft)">${t(`This copy is a ${lowWord(it.low)}.`, 15, 600)}${can('admin') ? small('Upgrade', { on: 1, f: () => upgradeAndTell(it) }) : ''}</div>` : '';
  const del = async (x) => { if (await ask('Delete this file?', `${bytes(x.size)}. This is permanent. ${it.title} stays in Radarr as missing.`, 'Delete')) { await radarr.del('moviefile/' + x.id); await refreshItem('movie', it.id); toast('File deleted'); } };
  return `${back}<div class="withposter" style="display: grid; grid-template-columns: 300px minmax(0, 1fr); gap: 48px; padding: 4px 48px 0">${mediaPoster(it)}<div style="display: flex; flex-direction: column; gap: 14px; justify-content: center"><h1 style="margin: 0; font-size: 48px; line-height: 54px; font-weight: 700; letter-spacing: -0.02em; overflow-wrap: anywhere">${esc(it.title)}</h1>${t(meta, 16, 500, 'var(--mut)')}${status(words, it.onDisk || q ? 0 : 'off')}${low}<div style="${flex} flex-wrap: wrap; gap: 12px; padding: 6px 0 ${a ? 18 : 0}px">${acts}</div>${careButtons(it, { first: !a && !j && !it.onDisk })}<p style="margin: 0; max-width: 720px; font-size: 16px; line-height: 26px; color: var(--sub)">${esc(r.overview || 'No summary available.')}</p>${facts([['Studio', r.studio], ['Quality profile', profileName(it)], ['Added', date(r.added, true)], ['Collection', r.collection && r.collection.title]])}</div></div><div style="padding: 30px 48px 48px; display: flex; flex-direction: column; gap: 14px">${f ? lab('Files') + fileTable([f], del) + '<div style="height: 8px"></div>' : ''}${castRow(it.title, cast)}</div>`;
}
export const movieView = { title: ([id]) => (itemOf('movie', id) || { title: 'Movie' }).title, view: moviePage, open: ([id]) => { if (S.movies) refreshItem('movie', id).catch(() => {}); } };

// ---- a show
const season = {};
let sel = null; // the ids of the episodes picked, while selecting
const seasonName = (n) => (n === 0 ? 'Specials' : 'Season ' + n);
const jfEps = (j) => (j ? use('jellyfin', `Shows/${j.id}/Episodes`, { userId: S.me.userId, Fields: 'Overview' }, 60000) : { data: null });
function episodesOf(it, j) {
  const e = use('sonarr', 'episode', { seriesId: it.id, includeEpisodeFile: true }, 30000), p = jfEps(j), out = {}, inJf = {};
  ((p.data && p.data.Items) || []).map(jfItem).forEach((x) => { const k = x.season + ':' + x.episode; if (!inJf[k]) inJf[k] = x; });
  (e.data || []).forEach((x) => { (out[x.seasonNumber] = out[x.seasonNumber] || []).push({ n: x.episodeNumber, title: x.title || 'TBA', air: Date.parse(x.airDateUtc || '') || 0, s: x, j: inJf[x.seasonNumber + ':' + x.episodeNumber] || null, q: S.queue.find((y) => y.kind === 'show' && y.episodeIds.includes(x.id) && y.phase !== 'imported') }); });
  Object.values(out).forEach((l) => l.sort((a, b) => a.n - b.n));
  return { list: e.data ? out : null, error: e.error };
}
function startSeason(list, next) {
  const all = Object.keys(list).map(Number).sort((a, b) => a - b);
  if (next && list[next.season]) return next.season;
  const open = all.find((n) => n > 0 && list[n].some((e) => e.j && !e.j.played));
  const last = all.filter((n) => n > 0 && list[n].some((e) => e.air && e.air < Date.now())).pop();
  return open != null ? open : last != null ? last : all.length ? all[all.length - 1] : null;
}
async function deleteFile(it, e) {
  if (!(await ask('Delete this file?', `${it.title} ${epCode(e.s.seasonNumber, e.n)}, ${bytes(e.s.episodeFile ? e.s.episodeFile.size : 0)}. This is permanent.`, 'Delete'))) return;
  await sonarr.del('episodefile/' + e.s.episodeFileId);
  await Promise.all([stale('sonarr/episode'), refreshItem('show', it.id)]);
  toast('File deleted');
}
let openEp = 0; // the episode whose buttons are open
/** Everything one episode can do, as buttons under its row. */
function episodeButtons(it, e) {
  const j = e.j, o = { s: 40, p: 14 }, z = 18;
  return (j && j.overview ? `<p style="margin: 0 0 14px; max-width: 760px; font-size: 14px; line-height: 21px; color: var(--sub)">${esc(j.overview)}</p>` : '') + `<div style="${flex} flex-wrap: wrap; gap: 10px">` + [
    j && j.resume && outl(ic('restart', z), 'Start over', { ...o, f: () => playJf(j, false) }),
    j && outl(ic('tv', z), 'Another device', { ...o, f: (x, el) => playOnMenu(j, el) }),
    j && outl(ic(j.played ? 'check' : 'eye', z), j.played ? 'Mark not watched' : 'Mark watched', { ...o, f: async () => { await jf[j.played ? 'del' : 'post']('UserPlayedItems/' + j.id, undefined, j.played ? undefined : { userId: S.me.userId }); await stale('jellyfin/Shows'); loadMatches(); } }),
    can('admin') && outl(ic(e.s.monitored ? 'check' : 'bookmark', z), e.s.monitored ? 'Monitored' : 'Monitor', { ...o, f: () => mon(e) }),
    can('add') && outl(ic('search', z), 'Search', { ...o, f: () => searchOne({ engine: 'sonarr', episodeId: e.s.id }, `${it.title} ${epCode(e.s.seasonNumber, e.n)}`) }),
    can('admin') && outl(ic('list', z), 'Releases', { ...o, h: '#/releases/episode/' + e.s.id }),
    can('admin') && e.s.hasFile && outl(ic('trash', z), 'Delete file', { ...o, f: () => deleteFile(it, e) }),
  ].filter(Boolean).join('') + '</div>';
}
const mon = async (e) => { e.s.monitored = !e.s.monitored; draw(); try { await sonarr.put('episode/monitor', { episodeIds: [e.s.id], monitored: e.s.monitored }); } catch (x) { e.s.monitored = !e.s.monitored; draw(); throw x; } };
function episodeRow(it, e) {
  const j = e.j, up = e.air > Date.now() || !e.air, miss = !e.s.hasFile && !j, name = e.title;
  const a = !j && !e.s.hasFile ? arrivingFor(it, e.s.id) : null, can1 = a && a.state === 'ready';
  const st = e.q ? (e.q.phase === 'downloading' ? Math.round(a ? a.progress * 100 : e.q.percent) + '%' : e.q.word) : j && j.resume ? 'In progress' : j && j.played ? 'Watched' : !miss ? 'On disk' : up ? 'Not aired' : e.s.monitored ? 'Missing' : 'Skipped';
  const sub = j && j.resume ? left(j.length - j.at) : j && j.length ? Math.max(1, Math.round(j.length / 60)) + ' min' : (e.s.runtime || it.raw.runtime) ? (e.s.runtime || it.raw.runtime) + ' min' : '';
  const pic = wide(j && j.image ? jfImage(j.id, 'Primary', 160) : null, it.title + e.n, 'width: 92px; height: 52px; border-radius: 8px', j && j.resume ? `<span style="position: absolute; left: 6px; right: 6px; bottom: 5px">${bar(j.percent, 3, 'rgba(255,255,255,0.35)')}</span>` : '');
  const main = `${pic}${two(name, sub)}`, r = [[t(e.n, 15, 600, 'var(--mut)')], [j ? B(main, `${flex} gap: 16px; min-width: 0; text-align: left`, { l: 'Play ' + name, f: () => playJf(j, j.resume) }) : can1 ? B(main, `${flex} gap: 16px; min-width: 0; text-align: left`, { l: 'Play now ' + name, f: () => playArriving(a) }) : `<span style="${flex} gap: 16px; min-width: 0">${main}</span>`], e.air ? date(e.air) : 'TBA', e.s.episodeFile ? bytes(e.s.episodeFile.size) : '', [t(st, 14, 600, st === 'Missing' || e.q ? 'var(--acc)' : 'var(--sub)')],
    [`<span style="${flex} gap: 2px; margin-left: auto">${j ? icb('playI', 'Play ' + name, { g: 18, f: () => playJf(j, j.resume) }) + icb('download', 'Download ' + name, { g: 20, f: (x, el) => downloadMenu(j, `${it.title} ${epCode(e.s.seasonNumber, e.n)}`, e.s.episodeFile && e.s.episodeFile.size, heightOf(e.s.episodeFile), el) }) : can1 ? icb('playI', 'Play now ' + name, { g: 18, f: () => playArriving(a) }) : miss && !up && can('add') ? icb('search', 'Search for ' + name, { g: 19, f: () => searchOne({ engine: 'sonarr', episodeId: e.s.id }, name) }) : ''}${j || can('add') ? icb('down', (openEp === e.s.id ? 'Close ' : 'All buttons for ') + name, { g: 20, x: openEp === e.s.id ? 'transform: rotate(180deg)' : '', a: ` aria-expanded="${openEp === e.s.id}"`, f: () => { openEp = openEp === e.s.id ? 0 : e.s.id; } }) : ''}</span>`]];
  if (!sel && openEp === e.s.id) { r[1] = [`<span style="min-width: 0; padding: 10px 0; ${flex}">${r[1][0]}</span>`]; r.under = episodeButtons(it, e); }
  if (sel) { const f = () => { if (!sel.delete(e.s.id)) sel.add(e.s.id); }; r.unshift([tick(sel.has(e.s.id), 'Select ' + name, f)]); r[2] = [B(main, `${flex} gap: 16px; min-width: 0; text-align: left`, { l: name, f })]; r[r.length - 1] = ''; }
  r.key = 'e' + e.s.id;
  return r;
}
/** What can be done with the picked episodes. They may be from several seasons. */
function episodeActs(it, l) {
  const done = () => { sel = null; }, n = plural(l.length, 'episode'), files = l.filter((e) => e.s.episodeFileId), seen = l.filter((e) => e.j);
  return [
    can('add') && ['search', 'Search', async () => { await sonarr.post('command', { name: 'EpisodeSearch', episodeIds: l.map((e) => e.s.id) }); toast(`Searching for ${n} of ${it.title}`); setTimeout(loadQueue, 6000); done(); }],
    can('admin') && ['bookmark', 'Monitor', (x, el) => monitorMenu(el, async (v) => { await sonarr.put('episode/monitor', { episodeIds: l.map((e) => e.s.id), monitored: v }); await stale('sonarr/episode'); toast((v ? 'Monitoring ' : 'Stopped monitoring ') + n); done(); })],
    linked('jellyfin') && ['eye', 'Watched', (x, el) => watchedMenu(el, async (v) => { const bad = await markWatched(seen.map((e) => e.j.id), v); toast(`Marked ${plural(seen.length - bad, 'episode')} as ${v ? 'watched' : 'not watched'}` + (bad ? `. ${bad} couldn’t be changed.` : '')); done(); }), { dis: !seen.length }],
    can('admin') && ['trash', files.length ? `Delete files (${files.length})` : 'Delete files', async () => {
      const ids = [...new Set(files.map((e) => e.s.episodeFileId))], size = files.filter((e, i) => files.findIndex((y) => y.s.episodeFileId === e.s.episodeFileId) === i).reduce((a, e) => a + (e.s.episodeFile ? e.s.episodeFile.size : 0), 0);
      if (!(await ask(`Delete ${plural(ids.length, 'file')}?`, `${it.title}, ${bytes(size)}. This is permanent.`, 'Delete'))) return;
      await sonarr.del('episodefile/bulk', null, { episodeFileIds: ids });
      await Promise.all([stale('sonarr/episode'), refreshItem('show', it.id)]);
      toast(plural(ids.length, 'file') + ' deleted'); done();
    }, { dis: !files.length, danger: 1 }],
  ];
}
const filesDialog = (it, list) => dialog(() => {
  const l = Object.keys(list).map(Number).sort((a, b) => a - b).flatMap((n) => list[n].filter((e) => e.s.episodeFile));
  return { title: 'Files', sub: `${it.title} · ${plural(l.length, 'file')}, ${bytes(it.size)}`, w: 1080, body: `<div class="scroll" style="max-height: 62vh">${l.length ? fileTable(l.map((e) => ({ ...e.s.episodeFile, _e: e })), (f) => deleteFile(it, f._e)) : t('Nothing on disk yet.', 15, 500, 'var(--mut)')}</div>`, foot: grow + outl('', 'Close', { f: () => close() }) };
});
function showPage([id]) {
  const it = itemOf('show', id), back = topbar(backT('', '#/shows'));
  if (!it) return back + (S.shows ? empty('That show isn’t in your library') : loading());
  const r = it.raw, j = jfFor(it), at = j && S.matches.prog[j.id], { list, error } = episodesOf(it, j), all = list ? Object.keys(list).map(Number).sort((a, b) => a - b) : [];
  // Without anything watched yet, the first episode is the one to play.
  const first = list && Object.keys(list).map(Number).filter((n) => n > 0).sort((a, b) => a - b).flatMap((n) => list[n]).find((e) => e.j && !e.j.played), next = at ? at.ep : first ? first.j : null;
  if (list && (season[it.id] == null || !list[season[it.id]])) season[it.id] = startSeason(list, next);
  const picked = sel && list ? Object.values(list).flat().filter((e) => sel.has(e.s.id)) : [];
  const cur = season[it.id], eps = (list && list[cur]) || [], have = eps.filter((e) => e.s.hasFile || e.j).length;
  const full = j ? use('jellyfin', 'Items/' + j.id, { userId: S.me.userId }, 3600000).data : null, cast = peopleOf(full), word = { continuing: 'Continuing', ended: 'Ended', upcoming: 'Upcoming', deleted: 'Deleted' }[r.status] || '';
  const picker = all.length > 6 ? val(cur, all.map((n) => [n, seasonName(n), `${list[n].filter((e) => e.s.hasFile || e.j).length} of ${list[n].length} on disk`]), (n) => { season[it.id] = n; }, { l: 'Season', align: 'left' }) : all.length ? seg(all.map((n) => [n, seasonName(n)]), cur, (n) => { season[it.id] = n; }) : '';
  const side = [['Network', r.network], ['Status', word], ['Quality profile', profileName(it)]].filter((x) => x[1]).map(([a, b]) => `<span style="${flex} gap: 12px">${t(a, 14, 500, 'var(--mut)')}${grow}${cut(b, 14, 600)}</span>`).join('');
  const nextWords = next ? `Next up: ${next.name}` + (next.resume ? ', ' + left(next.length - next.at) : '') : it.have && !linked('jellyfin') ? 'Link Jellyfin to play it here' : it.have && S.matches && !j ? 'Jellyfin hasn’t found it yet' : '';
  // Nothing to watch yet, but an episode is on its way.
  const coming = !next && !j && list ? Object.values(list).flat().filter((e) => !e.s.hasFile).map((e) => [e, arrivingFor(it, e.s.id)]).filter((x) => x[1]).sort((x, y) => x[0].s.seasonNumber - y[0].s.seasonNumber || x[0].n - y[0].n)[0] : null;
  const acts = (coming ? arrivingButton(coming[1], epCode(coming[0].s.seasonNumber, coming[0].n)) : next ? primary(play(18), (next.resume ? 'Resume ' : 'Play ') + next.code, { s: 52, p: 28, f: () => playJf(next, next.resume) }) : j ? primary(play(18), 'Play', { s: 52, p: 28, f: () => playItem(it) }) : can('add') ? primary(ic('search', 20), 'Search', { s: 52, p: 28, f: () => search(it) }) : '') + (next && next.resume ? outl(ic('restart', 20), 'Start over', { ...O, f: () => playJf(next, false) }) : '') + watchButtons(it, j);
  return `${back}<div class="withposter" style="display: grid; grid-template-columns: 300px minmax(0, 1fr); gap: 48px; padding: 4px 48px 48px"><div style="display: flex; flex-direction: column; gap: 18px">${mediaPoster(it)}${side}${cast.length ? `<span style="${flex} gap: 12px">${t('Cast', 14, 500, 'var(--mut)')}${grow}${B(cut(cast[0].name + (cast.length > 1 ? `, ${cast.length - 1} more` : ''), 14, 600), `${flex} min-width: 0`, { f: () => castDialog(it.title, cast) })}</span>` : ''}</div><div style="display: flex; flex-direction: column; gap: 12px; min-width: 0"><h1 style="margin: 0; font-size: 44px; line-height: 50px; font-weight: 700; letter-spacing: -0.02em; overflow-wrap: anywhere">${esc(it.title)}</h1>${t([it.year, it.seasons ? plural(it.seasons, 'season') : null, (r.genres || [])[0], it.rating ? '★ ' + it.rating.toFixed(1) : null].filter(Boolean).join(' · '), 16, 500, 'var(--mut)')}<div style="${flex} gap: 24px">${status([word, it.total ? `${it.have} of ${it.total} on disk` : null, it.monitored ? null : 'Not monitored'].filter(Boolean).join(' · '), it.have ? 0 : 'off')}${nextWords ? cut(nextWords, 14, 500, 'var(--mut)') : ''}</div><div style="${flex} flex-wrap: wrap; gap: 12px; padding: 6px 0 ${coming ? 16 : 0}px">${acts}</div>${careButtons(it, { first: !coming && !next && !j, files: () => filesDialog(it, list || {}) })}<div style="${flex} flex-wrap: wrap; gap: 10px 16px; min-height: 44px; margin-top: 8px">${picker}${grow}${eps.length ? t(`${have} of ${eps.length} on disk`, 14, 500, 'var(--mut)') : ''}${eps.length && !sel ? selectButton(() => { sel = new Set(); }) : ''}${eps.length && !sel && can('add') ? outl(ic('search', 18), 'Search season', { s: 40, p: 16, f: () => sonarr.post('command', { name: 'SeasonSearch', seriesId: it.id, seasonNumber: cur }).then(() => { toast(`Searching for ${it.title}, ${seasonName(cur).toLowerCase()}`); setTimeout(loadQueue, 6000); }) }) : ''}${eps.length && !sel && can('admin') ? outl(ic('list', 18), 'Choose a release', { s: 40, p: 16, h: `#/releases/season/${it.id}/${cur}` }) : ''}</div>${sel ? bulkBar(picked.length, episodeActs(it, picked), { inset: 0, done: () => { sel = null; }, allName: 'All of ' + (cur === 0 ? 'specials' : seasonName(cur).toLowerCase()), all: () => eps.forEach((e) => sel.add(e.s.id)), none: () => sel.clear(), hint: 'Pick some episodes' }) : ''}${list ? (eps.length ? table((sel ? '28px ' : '') + '24px minmax(0, 1fr) 100px 76px 90px ' + (sel ? '0' : '128px'), [...(sel ? [''] : []), '', 'Episode', 'Aired', 'Size', 'Status', ''], eps.map((e) => episodeRow(it, e)), { rh: 72, keep: 1, cls: 'eps' + (sel ? ' picking' : '') }) : empty('No episodes listed yet')) : error ? empty('Sonarr didn’t list the episodes', error.message) : loading()}</div></div>`;
}
export const showView = { close: () => { sel = null; }, esc: () => (sel ? ((sel = null), true) : false), title: ([id]) => (itemOf('show', id) || { title: 'Show' }).title, view: showPage, open: ([id]) => { sel = null; openEp = 0; if (S.shows) refreshItem('show', id).catch(() => {}); stale('jellyfin/Shows'); } };

// ---- quality profile and folder
const slash = (p) => (p && p.includes('\\') && !p.includes('/') ? '\\' : '/');
const trimS = (p) => String(p || '').replace(/[\\/]+$/, '');
export async function editDialog(it) {
  const s = serverOf(it.kind), [profiles, roots, tags] = await Promise.all([need(s, 'qualityprofile'), need(s, 'rootfolder'), need(s, 'tag')]);
  const r = it.raw, at = trimS(r.rootFolderPath || r.path.slice(0, r.path.lastIndexOf(slash(r.path)))), own = roots.map((x) => trimS(x.path));
  let profile = r.qualityProfileId, root = own.includes(at) ? at : at, words = (r.tags || []).map((i) => (tags.find((x) => x.id === i) || {}).label).filter(Boolean).join(', ');
  const save = async () => {
    const ids = [];
    for (const w of words.split(',').map((x) => x.trim().toLowerCase()).filter(Boolean)) { let g = tags.find((x) => x.label === w); if (!g) g = await arrOf(it.kind).post('tag', { label: w }); ids.push(g.id); }
    const body = { ...r, qualityProfileId: profile, tags: ids }, moved = root !== at;
    if (moved) { body.rootFolderPath = root; body.path = root + slash(root) + trimS(r.path).split(/[\\/]/).pop(); }
    patch(it.kind, await arrOf(it.kind).put((it.kind === 'movie' ? 'movie/' : 'series/') + it.id, body, moved ? { moveFiles: true } : undefined));
    stale(s + '/tag'); close(); toast(moved ? 'Saved. The files are being moved.' : 'Saved');
  };
  dialog(() => ({
    title: 'Quality and folder', sub: it.title, w: 480,
    body: cols(1, pick('Quality profile', profile, profiles.map((x) => [x.id, x.name]), (v) => { profile = v; }) + pick('Folder', root, [...new Set([...own, at])].map((x) => [x, x]), (v) => { root = v; }, { help: 'Changing the folder moves the files.' }) + inp('Tags', words, (v) => { words = v; }, { enter: save })),
    foot: grow + cancel() + primary('', 'Save', { f: save }),
  }));
}

// ---- adding
export async function addDialog(it, then) {
  const s = serverOf(it.kind), film = it.kind === 'movie', [profiles, roots, full] = await Promise.all([need(s, 'qualityprofile'), need(s, 'rootfolder', null, 10000), film && it.raw.tmdbId ? radarr.get('movie/lookup/tmdb', { tmdbId: it.raw.tmdbId }).catch(() => null) : null]);
  if (!roots.length) { toast(`${serverName(it.kind)} has no folder for ${film ? 'movies' : 'shows'} yet.`, can('admin') ? ['Folders', () => { location.hash = '#/settings/folders'; }] : null); return; }
  const raw = full || it.raw, col = film && raw.collection && raw.collection.tmdbId ? raw.collection : null, last = {}; try { Object.assign(last, JSON.parse(localStorage.getItem('plundarr.add') || '{}')[it.kind]); } catch (e) { /* first time */ }
  let profile = profiles.some((x) => x.id === last.profile) ? last.profile : (profiles.find((x) => /HD-1080p/.test(x.name)) || profiles[0]).id, root = roots.some((x) => x.path === last.root) ? last.root : roots[0].path, now = last.now !== false, rest = false, others = null, watch = last.watch || 'all';
  if (col) need('radarr', 'collection', null, 300000).then(async (l) => {
    let c = l.find((x) => x.tmdbId === col.tmdbId), m = c && c.movies;
    if (!m) { const r = await radarr.get('movie/lookup', { term: col.title || col.name }).catch(() => []); m = r.filter((x) => x.collection && x.collection.tmdbId === col.tmdbId); }
    const have = new Set((S.movies || []).map((x) => x.raw.tmdbId));
    others = m.filter((x) => x.tmdbId !== raw.tmdbId && !have.has(x.tmdbId)); draw();
  }).catch(() => {});
  const opts = { film, get: () => ({ qualityProfileId: profile, rootFolderPath: root, monitored: true }) };
  const add = async () => {
    const body = { ...raw, ...opts.get() };
    let made;
    if (film) { made = await radarr.post('movie', { ...body, minimumAvailability: 'released', addOptions: { searchForMovie: now } }); } else {
      made = await sonarr.post('series', { ...body, seasonFolder: true, addOptions: { monitor: watch, searchForMissingEpisodes: now, searchForCutoffUnmetEpisodes: false } });
    }
    let more = 0;
    if (rest && others) for (const o of others) { try { const f = o.titleSlug ? o : await radarr.get('movie/lookup/tmdb', { tmdbId: o.tmdbId }); await radarr.post('movie', { ...f, ...opts.get(), minimumAvailability: 'released', addOptions: { searchForMovie: now } }); more++; } catch (e) { /* told below */ } }
    try { const k = JSON.parse(localStorage.getItem('plundarr.add') || '{}'); k[it.kind] = { profile, root, now, ...(film ? {} : { watch }) }; localStorage.setItem('plundarr.add', JSON.stringify(k)); } catch (e) { /* private window */ }
    patch(it.kind, made); loadLibrary(it.kind); stale('radarr/collection');
    close();
    toast(`Added ${it.title}` + (more ? ` and ${more} more` : '') + (now ? ', and started searching' : ''), ['Open', () => { location.hash = `#/${it.kind}/${made.id}`; }]);
    if (now) setTimeout(loadQueue, 8000);
    if (then) then(made);
  };
  dialog(() => {
    const r = roots.find((x) => x.path === root), n = others ? others.length : 0;
    return {
      title: 'Add ' + it.title, sub: [film ? 'Movie' : 'Show', it.year, !film && it.seasons ? plural(it.seasons, 'season') : null].filter(Boolean).join(' · '), w: 600,
      body: `<div style="display: grid; grid-template-columns: 150px minmax(0, 1fr); gap: 26px"><span>${art(poster(raw, true) || it.poster, it.title, 12)}</span><div style="display: flex; flex-direction: column; gap: 16px">${pick('Quality profile', profile, profiles.map((x) => [x.id, x.name]), (v) => { profile = v; })}${pick('Folder', root, roots.map((x) => [x.path, trimS(x.path), x.freeSpace ? bytes(x.freeSpace) + ' free' : '']), (v) => { root = v; }, { text: trimS(root) })}${film ? '' : pick('Episodes to get', watch, [['all', 'All episodes'], ['future', 'New episodes only'], ['firstSeason', 'First season'], ['latestSeason', 'Latest season'], ['pilot', 'First episode'], ['none', 'None for now']], (v) => { watch = v; })}<span style="${flex}">${t(r && r.freeSpace ? bytes(r.freeSpace) + ' free' : '', 13, 500, 'var(--mut)')}</span></div></div><div style="height: 12px"></div>${line(null, 'Start searching now', '', sw(now, 'Start searching now', (v) => { now = v; }), { min: 52, last: !n })}${n ? line(null, `Also add the rest of ${(col.title || col.name || 'the collection').replace(/^(?!the )/i, (m, o, x) => (/collection$/i.test(x) ? 'the ' : ''))}`, `${plural(n, 'more movie', 'more movies')}`, sw(rest, 'Also add the rest of the collection', (v) => { rest = v; }), { last: 1 }) : ''}`,
      foot: grow + cancel() + primary(ic('plus', 20), 'Add', { f: add }),
    };
  });
}

// ---- choosing a release
const rel = { key: '', list: null, error: null, indexer: '', quality: '', busy: false, sort: 'score', done: new Set() };
const ageText = (r) => { const h = r.ageHours || (r.age || 0) * 24; return h < 1 ? 'New' : h < 48 ? plural(Math.round(h), 'hour') : h < 24 * 14 ? plural(Math.round(h / 24), 'day') : h < 24 * 60 ? plural(Math.round(h / 168), 'week') : h < 24 * 730 ? plural(Math.round(h / 730), 'month') : plural(Math.round(h / 8760), 'year'); };
async function findReleases([kind, id, n], again) {
  const k = kind + id + (n || '');
  if (!again && rel.key === k && rel.list && Date.now() - rel.at < 600000) return;
  Object.assign(rel, { key: k, list: null, error: null, busy: true, slow: !!again, indexer: '', quality: '', done: new Set() }); draw();
  try {
    // Plundarr's own search takes a few seconds. "Search again" has Radarr or Sonarr look, which can find a little more.
    const what = kind === 'movie' ? { engine: 'radarr', movieId: id } : kind === 'season' ? { engine: 'sonarr', seriesId: id, seasonNumber: n } : { engine: 'sonarr', episodeId: id };
    let l = again ? [] : await own.get('releases', what, { timeout: 60000 }).then((r) => r.items, () => []);
    if (!l.length && !rel.slow && rel.key === k) { rel.slow = true; draw(); }
    if (!l.length) l = kind === 'movie' ? await radarr.get('release', { movieId: id }, { timeout: 300000 }) : await sonarr.get('release', kind === 'season' ? { seriesId: id, seasonNumber: n } : { episodeId: id }, { timeout: 300000 });
    if (rel.key === k) { rel.list = l || []; rel.at = Date.now(); }
  } catch (e) { if (rel.key === k) rel.error = e; }
  rel.busy = false; draw();
}
export const releasesPage = {
  title: 'Choose a release', open: (a) => { findReleases(a); },
  view: ([kind, id, n]) => {
    const film = kind === 'movie', it = film ? itemOf('movie', id) : null, whole = kind === 'season', ep = film || whole ? null : use('sonarr', 'episode/' + id, null, 300000).data, sh = whole ? itemOf('show', id) : ep && itemOf('show', ep.seriesId);
    const name = it ? it.title : ep ? `${sh ? sh.title : ''} ${epCode(ep.seasonNumber, ep.episodeNumber)}` : whole && sh ? `${sh.title}, ${seasonName(Number(n)).toLowerCase()}` : 'Choose a release', bar2 = topbar(backT(name, film ? '#/movie/' + id : sh ? '#/show/' + sh.id : '#/shows'));
    if (rel.busy) return bar2 + `<div style="padding-top: 120px">${loading('Asking every indexer.' + (rel.slow ? ' This can take a minute.' : ''))}</div>`;
    if (rel.error) return bar2 + empty('The search didn’t work', rel.error.message, outl(ic('refresh', 18), 'Search again', { f: () => findReleases([kind, id, n], true) }));
    const all = rel.list || [], src = [...new Set(all.map((r) => r.indexer))].sort(), quals = [...new Set(all.map((r) => r.quality.quality.name))];
    const w = (r) => (r.releaseWeight == null ? 1e9 : r.releaseWeight), by = { score: (a, b) => (a.rejected ? 1 : 0) - (b.rejected ? 1 : 0) || w(a) - w(b), size: (a, b) => b.size - a.size, age: (a, b) => (a.ageHours || 0) - (b.ageHours || 0) }[rel.sort];
    const l = all.filter((r) => (!rel.indexer || r.indexer === rel.indexer) && (!rel.quality || r.quality.quality.name === rel.quality)).sort(by);
    const grab = async (r) => { const body = { guid: r.guid, indexerId: r.indexerId }; if (r.rejected && film) body.movieId = Number(id); if (r.rejected && !film && ep) { body.episodeId = ep.id; } if (r.rejected && whole) { body.seriesId = Number(id); body.seasonNumber = Number(n); } if (r.quick) await own.post('releases', { engine: film ? 'radarr' : 'sonarr', guid: r.guid, ...(film ? { movieId: Number(id) } : whole ? { seriesId: Number(id), seasonNumber: Number(n) } : { episodeId: Number(id) }) }, null, { timeout: 240000 }); else await (film ? radarr : sonarr).post('release', body); rel.done.add(r.guid); toast('Grabbed. It shows up in Activity.', ['Activity', () => { location.hash = '#/activity'; }]); setTimeout(loadQueue, 3000); };
    const head = (s, k) => [s, rel.sort === k, () => { rel.sort = k; }];
    return bar2 + `<div style="padding: 0 48px 48px"><div style="${flex} gap: 14px; height: 52px; margin-bottom: 6px">${t(plural(l.length, 'release') + ' found', 15, 600)}${grow}${all.length ? val(rel.indexer, [['', 'All indexers'], ...src.map((x) => [x, cleanIndexer(x)])], (v) => { rel.indexer = v; }, { l: 'Indexer' }) + val(rel.quality, [['', 'Any quality'], ...quals.map((x) => [x, x])], (v) => { rel.quality = v; }, { l: 'Quality' }) : ''}${outl(ic('refresh', 18), 'Search again', { s: 40, p: 16, f: () => { findReleases([kind, id, n], true); } })}</div>${!all.length ? empty('Nothing found', 'None of your indexers has it right now.') : table('minmax(0, 4fr) 130px 84px 70px 116px 110px 80px 118px', ['Release', 'Quality', head('Size', 'size'), head('Score', 'score'), 'Source', 'Indexer', head('Age', 'age'), ''], l.map((r) => {
      const why = (r.rejections || []).map((x) => (x && x.reason) || x), cells = [[`<span style="display: flex; flex-direction: column; gap: 3px; min-width: 0">${r.infoUrl ? `<a href="${esc(r.infoUrl)}" target="_blank" rel="noreferrer noopener" class="cut" title="${esc(r.title)}" style="display: block; font-size: 14px; line-height: 18px; font-weight: 600; white-space: nowrap; text-decoration: none; color: ${r.rejected ? 'var(--mut)' : 'var(--fg)'}">${esc(r.title)}</a>` : cut(r.title, 14, 600, r.rejected ? 'var(--mut)' : 'var(--fg)')}${why.length ? cut(why.join(' · '), 13, 500, 'var(--acc)') : ''}</span>`], r.quality.quality.name, bytes(r.size), String(r.customFormatScore || 0).replace('-', '−'), r.protocol === 'torrent' ? 'Torrent · ' + (r.seeders == null ? '?' : r.seeders) : 'Usenet', cleanIndexer(r.indexer), ageText(r),
        [`<span style="margin-left: auto">${rel.done.has(r.guid) ? t('Grabbed', 14, 600, 'var(--acc)') : small(r.rejected ? 'Grab anyway' : 'Grab', { p: r.rejected ? 12 : 20, f: () => grab(r) })}</span>`]];
      cells.key = r.guid;
      return cells;
    }), { rh: 62, cls: 'rels' })}</div>`;
  },
};
