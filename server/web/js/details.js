// One movie or show, choosing a release for it, adding it, and changing where it is kept.
import { block, draw, esc, bytes, date, plural, length, left, timecode, toast, close } from './ui.js';
import { narrow, phone, upright, turned, tile, tall, cut2, lab, flex, t, cut, prose, B, sw, box, bar, bb, big, grow, primary, panel, hd, backB, art, wide, scene, face, words, line, table, two, dialog, mrow, choose, thumb, cancel, closeB, pick, val, inp, cols, row, gap, loading, empty, ask } from './kit.js';
import { S, can, linked, jfFor, jfImage, jfItem, itemOf, arrOf, serverOf, serverName, backdrop, inQueue, search, searchOne, setMonitored, upgradeAndTell, refreshItem, loadLibrary, loadMatches, loadQueue, loadSessions, nextRelease, poster, lowWord, epCode, patch, cleanIndexer, arrivingFor, coming } from './data.js';
import { use, need, stale, radarr, sonarr, jf, own } from './api.js';
import { page } from './shell.js';
import { pref } from './prefs.js';
import { playJf, playItem, playOn, download, QUALITIES } from './play.js';
import { removeDialog, watchedRows, titleH, topbarOn, phoneVeil, unreachable } from './library.js';
import { selectButton, bulkBar, bulkRoom, markWatched, watchedMany, watchedMenu, monitorMenu } from './bulk.js';

const names = (() => { try { return new Intl.DisplayNames(['en'], { type: 'language' }); } catch (e) { return null; } })();
/** "English" from eng, en or English. */
export function langName(c) { if (!c || c === 'und') return ''; try { return names.of(c.toLowerCase()) || c; } catch (e) { return c; } }

// ---- pieces both pages use
const profileName = (it) => { const l = use(serverOf(it.kind), 'qualityprofile', null, 300000).data; const p = l && l.find((x) => x.id === it.raw.qualityProfileId); return p ? p.name : ''; };
const castOf = (l) => l.map((c) => { const i = (c.images || []).find((x) => x && x.remoteUrl); return { name: c.personName, role: c.character, photo: i ? i.remoteUrl.replace(/\/t\/p\/(original|w\d+)\//, '/t/p/w185/') : null }; });
const peopleOf = (j) => ((j && j.People) || []).filter((p) => p.Type === 'Actor' || p.Type === 'GuestStar').map((p) => ({ name: p.Name, role: p.Role, photo: p.PrimaryImageTag ? jfImage(p.Id, 'Primary', 120) : null }));
/** Who is in it, and what else there is to know about it. */
const actorsDialog = (all, about, text) => dialog(() => ({ title: all.length ? 'Actors' : 'About', w: 620, body: (text ? prose(text, 'margin-bottom: 10px') : '') + (all.length ? cols(2, all.map((c) => `<div style="${flex} gap: 14px; height: 60px">${face(c.name, c.photo)}${two(c.name, c.role, { z: 16.5 })}</div>`).join('')) : '') + about.filter((x) => x[1]).map(([k, v]) => line(null, k, '', '', { v })).join(''), foot: closeB() }));
const video = (c) => ({ x264: 'H.264', h264: 'H.264', avc: 'H.264', x265: 'HEVC', h265: 'HEVC', hevc: 'HEVC', av1: 'AV1', mpeg2: 'MPEG-2', xvid: 'Xvid', vp9: 'VP9' }[String(c || '').toLowerCase()] || c || '');
const subsText = (s) => { const l = [...new Set(String(s || '').split(/[/,]/).map((x) => langName(x.trim())).filter(Boolean))]; return !l.length ? 'None' : l.length > 2 ? `${l[0]}, ${l.length - 1} more` : l.join(', '); };
const audio = (m) => [langName(String(m.audioLanguages || '').split(/[/,]/)[0].trim()), m.audioCodec, m.audioChannels ? Number(m.audioChannels).toFixed(1) : ''].filter(Boolean).join(' ');
const picture = (m) => [m.resolution ? String(m.resolution).replace('x', ' × ') : '', m.videoDynamicRange || '', video(m.videoCodec)].filter(Boolean).join(', ');
const fileName = (f) => (f.relativePath || f.path || '').split(/[\\/]/).pop();
const delFile = (f, del) => (can('admin') ? bb('trash', 'Delete file', { f: () => del(f) }) : '');
/** The files of a title. One file shows everything about it, several get a line each. */
const filesDialog = (get, del) => dialog(() => {
  const l = get(), one = l.length === 1 ? l[0] : null, m = (one && one.mediaInfo) || {}, q = (f) => (f.quality ? f.quality.quality.name : '');
  return { title: 'Files', w: one || !l.length ? 560 : 760, foot: closeB(),
    body: one ? line(null, fileName(one), bytes(one.size), delFile(one, del), { min: 66 }) + [['Quality', q(one)], ['Video', picture(m)], ['Audio', audio(m)], ['Subtitles', subsText(m.subtitles)]].filter((x) => x[1]).map(([k, v]) => line(null, k, '', '', { v, min: 44 })).join('')
      : l.length ? l.map((f) => line(null, fileName(f), [q(f), bytes(f.size), picture(f.mediaInfo || {}), audio(f.mediaInfo || {}), subsText((f.mediaInfo || {}).subtitles)].filter(Boolean).join(' · '), delFile(f, del), { min: 66, z: 16 })).join('') : t('Nothing on the disk yet.', 16, 400, 'var(--mut)') };
});
const isPhone = (x) => /phone|galaxy|iphone|pixel|android/i.test(x.DeviceName + x.Client) && !/tv/i.test(x.DeviceName + x.Client);
export async function playOnDialog(it) {
  await loadSessions();
  const j = jfFor(it) || it, l = S.sessions.filter((x) => x.SupportsRemoteControl);
  dialog(() => ({ title: 'Play on another device', foot: cancel(l.length ? 'Cancel' : 'Close'),
    body: l.length ? l.map((x) => line(isPhone(x) ? 'phone' : 'tv', x.DeviceName, x.NowPlayingItem ? 'Playing ' + (x.NowPlayingItem.SeriesName || x.NowPlayingItem.Name) : x.Client + ' · Ready', '', { min: 66, f: () => { close(); return playOn(x, j); } })).join('') : t('No players found. Open Plundarr or Jellyfin on the device first.', 16, 400, 'var(--sub)', 'white-space: normal; line-height: 1.5') }));
}
const heightOf = (f) => { const m = /x(\d+)/.exec((f && f.mediaInfo && f.mediaInfo.resolution) || ''); return m ? Number(m[1]) : (f && f.quality && f.quality.quality.resolution) || 0; };

function downloadDialog(j, name, size, height) {
  const all = [['As it is on the disk', size ? bytes(size) : '', null], ...QUALITIES.filter((q) => !height || q[1] <= height + 40).map((q) => [`${q[0]}, ${q[2]} Mbps`, 'About ' + bytes((q[2] + 0.2) * 1e6 / 8 * j.length), q])];
  dialog(() => ({ title: phone() ? 'Save to this phone' : 'Save to this computer', body: all.map(([a, b, q]) => line('download', a, '', '', { v: b, f: () => { close(); return download(j, q, name); } })).join(''), foot: cancel() }));
}

// ---- watching a download before it is complete
const notYet = { soon: 'Ready in a few seconds', slow: 'Too slow to watch yet', waiting: 'Waiting for the download' };
let starting = null;
export async function playArriving(a) {
  if (starting) return;
  starting = a.hash + a.file; draw();
  try { playJf({ id: (await own.post('arriving/play', { hash: a.hash, file: a.file })).item }, true); } finally { starting = null; draw(); }
}
/** Play now, or in grey why not yet. */
const arrivingButton = (a, word = 'Play now') => { const busy = starting === a.hash + a.file; return big('play', a.state === 'ready' && !busy ? word : busy ? 'Starting' : notYet[a.state] || notYet.soon, { on: a.state === 'ready' && !busy, dis: a.state !== 'ready' || busy, f: () => playArriving(a) }); };
const arrivingLine = (a) => `<div role="status" style="max-width: 420px; margin: 4px 0 8px">${bar(a.progress * 100, 5)}</div>`;

// ---- every button of a title, in sight on its page
/** Watched, and playing it somewhere else. A title that can go either way asks which. */
function watchButtons(it, j, save = '') {
  if (!j) return '';
  const ways = watchedRows(it, j).filter(Boolean);
  return (phone() ? '' : save) + big('eye', j.played && ways.length < 2 ? 'Not watched' : 'Watched', { f: (e, el) => (ways.length > 1 ? watchedMenu(el, (v) => watchedMany([it], v)) : ways[0][2]()) }) + (phone() ? save : '') + (phone() && !narrow() && it.kind === 'show' ? '' : big('tv', 'Another device', { f: () => playOnDialog(it) }));
}
/** Looking after it, in one panel. [first]: searching is already the big button. */
function manage(it, { first, files, actors, releases }, x) {
  if (!pref.manage) return '';
  const film = it.kind === 'movie', l = [
    can('admin') && [it.monitored ? 'markf' : 'bookmark', it.monitored ? 'Monitored' : 'Monitor', { f: () => setMonitored(it, !it.monitored) }],
    can('add') && !first && ['search', 'Search', { tip: film ? '' : 'Search for missing episodes', f: () => search(it) }],
    can('admin') && film && it.onDisk && ['upgrade', 'Upgrade', { f: () => upgradeAndTell(it) }],
    can('admin') && (film || releases) && ['list', 'Releases', { h: film ? '#/releases/movie/' + it.id : releases }],
    can('admin') && ['film', 'Quality', { f: () => editDialog(it) }],
    files && ['folder', 'Files', { f: files }],
    [!film && phone() ? 'info' : 'people', actors.any && !(phone() && !film) ? 'Actors' : 'About', { f: actors.open }],
    can('admin') && ['trash', 'Remove', { f: () => removeDialog([it], () => { if (location.hash === `#/${it.kind}/${it.id}`) location.hash = `#/${it.kind}s`; }) }],
  ].filter(Boolean);
  if (phone()) return `<section aria-label="Manage">${lab('Manage', '', 'margin: 0 0 8px', 14.5)}${panel(l, x)}</section>`;
  return panel(l, `width: ${Math.min(1000, l.length * 125)}px; max-width: 100%; box-sizing: border-box; ${x || ''}`, film ? { h: 78, pad: 9, z: 15 } : {});
}
/** The large buttons of a page, a little closer on a phone so that two fit next to each other. */
const phoneActs = (s) => s.replace(/padding: 0 20px/g, 'padding: 0 10px').replace(/height: 54px/g, `height: ${upright() ? 54 : 50}px`).replace(/font-size: 16.5px/g, 'font-size: 16px').replace(/gap: 10px/g, 'gap: 8px');
const fact = (s, w = 400, c = 'var(--meta)') => (s ? `<div style="font-size: ${phone() ? 16 : 17}px; line-height: 1.5; font-weight: ${w}; color: ${c}">${esc(s)}</div>` : '');
const SIDE = 'linear-gradient(90deg, var(--veil), color-mix(in srgb, var(--veil) 55%, transparent) 26%, transparent 55%)', DOWN = 'linear-gradient(color-mix(in srgb, var(--veil) 45%, transparent), transparent 22%)';

// ---- a movie
function moviePage([id]) {
  const it = itemOf('movie', id);
  if (!it && !S.movies && S.err[serverOf('movie')]) return unreachable('movie');
  if (!it) return page(row(backB('Movies')) + (S.movies ? empty('That movie isn’t in your library') : loading()));
  const r = it.raw, j = jfFor(it), q = inQueue(it).find((x) => x.phase !== 'imported'), credits = use('radarr', 'credit', { movieId: it.id }, 3600000).data || [], f = r.movieFile;
  const cast = castOf(credits.filter((c) => c.type === 'cast').sort((a, b) => a.order - b.order)), a = !j && !it.onDisk ? arrivingFor(it) : null;
  const meta = [it.year, r.runtime ? length(r.runtime * 60) : null, r.certification, (r.genres || [])[0], it.rating && !phone() ? '★ ' + it.rating.toFixed(1) : null].filter(Boolean).join(' · ');
  const state = q ? [q.phase === 'downloading' ? coming(q, a ? a.progress * 100 : q.percent) : q.word, a ? (a.left ? left(a.left) : '') : q.left].filter(Boolean).join(' · ')
    : a ? 'Downloading' : it.onDisk ? phone() && j && j.resume ? [it.low ? lowWord(it.low) + ' copy' : 'On disk', left(j.length - j.at), it.rating ? '★\u00A0' + it.rating.toFixed(1) : '', it.monitored ? null : 'Not monitored'].filter(Boolean).join(' · ') : [it.low ? lowWord(it.low) + ' copy' : 'On disk', it.quality, bytes(it.size), phone() && it.rating ? '★\u00A0' + it.rating.toFixed(1) : '', it.monitored ? null : 'Not monitored'].filter(Boolean).join(' · ')
      : [it.monitored ? (it.released ? 'Missing' : 'Not released') : 'Not monitored', nextRelease(r)].filter(Boolean).join(' · ');
  const why = it.onDisk && !linked('jellyfin') ? 'Link Jellyfin to play it here.' : it.onDisk && S.matches && !j ? 'Jellyfin hasn’t found it yet.' : '';
  const acts = (a ? arrivingButton(a) : j ? big('play', j.resume ? phone() ? 'Resume' : 'Resume from ' + timecode(j.at) : j.played ? 'Play again' : 'Play', { on: 1, f: () => playJf(j, j.resume) }) + (j.resume ? big('refresh', 'Start over', { f: () => playJf(j, false) }) : '') + watchButtons(it, j, big('download', 'Download', { f: () => downloadDialog(j, it.title, it.size, heightOf(f)) }))
    : it.onDisk ? (can('admin') && linked('jellyfin') && S.matches ? big('refresh', 'Scan Jellyfin', { on: 1, f: async () => { await jf.post('Library/Refresh'); toast('Jellyfin is looking for new files'); setTimeout(loadMatches, 15000); } }) : '')
      : can('add') ? big('search', 'Search', { on: 1, f: () => search(it) }) + (can('admin') ? big('list', 'Choose a release', { h: '#/releases/movie/' + it.id }) : '') : '')
    + (it.low && can('admin') ? big('upgrade', 'Look for a better copy', { f: () => upgradeAndTell(it) }) : '');
  const del = async (x) => { if (await ask('Delete this file?', `${it.title}, ${bytes(x.size)}, is deleted from the disk for good. The movie stays in your list as missing.`, ['trash', 'Delete'], { keep: 'Keep it' })) { await radarr.del('moviefile/' + x.id); close(); await refreshItem('movie', it.id); toast('File deleted'); } };
  const about = [['Studio', r.studio], ['Quality profile', profileName(it)], ['Added', date(r.added, true)], ['Collection', r.collection && r.collection.title]];
  if (phone()) {
    const files = f && (() => filesDialog(() => { const n = itemOf('movie', id); return n && n.raw.movieFile ? [n.raw.movieFile] : []; }, del));
    return topbarOn(upright() ? tall(backdrop(it), 400) : scene(backdrop(it), '100%', phoneVeil(), '50% 22%'),
      `${row(backB('Movies'))}<div style="margin-top: ${upright() ? 'clamp(24px, calc(50dvh - 300px), 120px)' : '12px'}">${titleH(it.title, upright() ? 36 : 34)}${fact(meta)}${fact(state, 500, 'var(--fg)')}${a ? arrivingLine(a) : ''}${why ? fact(why, 500, 'var(--fg)') : ''}</div><div class="acts2" style="margin-top: 12px">${phoneActs(acts)}</div><p style="margin: 16px 0; font-size: 16px; line-height: 1.45; color: var(--sub)">${esc(a ? 'You can start watching while the rest arrives.' : r.overview || 'No summary available.')}</p>`
      + manage(it, { first: !a && !j && !it.onDisk, files, actors: { any: cast.length, open: () => actorsDialog(cast, about) } }), '', { alone: 1 });
  }
  return topbarOn(scene(backdrop(it), 'max(620px, calc(100vh / var(--z)))', `${SIDE}, ${DOWN}, linear-gradient(transparent 60%, color-mix(in srgb, var(--veil) 70%, transparent))`, '50% 20%'),
    `<div style="margin-top: 44px">${titleH(it.title, 54, 'max-width: 820px')}${fact(meta)}${fact(state, 500, 'var(--fg)')}${a ? arrivingLine(a) : ''}<p style="margin: 8px 0 0; max-width: 540px; font-size: 17px; line-height: 1.5; color: var(--sub)">${esc(a ? 'You can start watching while the rest arrives.' : r.overview || 'No summary available.')}</p>${why ? fact(why, 500, 'var(--fg)') : ''}<div style="${flex} flex-wrap: wrap; gap: 12px; margin-top: 20px">${acts}</div></div>`
    + manage(it, { first: !a && !j && !it.onDisk, files: f && (() => filesDialog(() => { const n = itemOf('movie', id); return n && n.raw.movieFile ? [n.raw.movieFile] : []; }, del)), actors: { any: cast.length, open: () => actorsDialog(cast, about) } }, 'margin-top: auto'),
    'box-sizing: border-box; min-height: calc(100vh / var(--z) - 66px); display: flex; flex-direction: column; gap: 32px');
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
  if (!(await ask('Delete this file?', `${it.title}, season ${e.s.seasonNumber}, episode ${e.n}${e.s.episodeFile ? `, ${bytes(e.s.episodeFile.size)}` : ''}, is deleted from the disk for good. The episode stays in your list as missing.`, ['trash', 'Delete'], { keep: 'Keep it' }))) return;
  await sonarr.del('episodefile/' + e.s.episodeFileId);
  await Promise.all([stale('sonarr/episode'), refreshItem('show', it.id)]);
  toast('File deleted');
}
const mon = async (e) => { e.s.monitored = !e.s.monitored; draw(); try { await sonarr.put('episode/monitor', { episodeIds: [e.s.id], monitored: e.s.monitored }); } catch (x) { e.s.monitored = !e.s.monitored; draw(); throw x; } };
const seen = async (e) => { const j = e.j; await jf[j.played ? 'del' : 'post']('UserPlayedItems/' + j.id, undefined, j.played ? undefined : { userId: S.me.userId }); await stale('jellyfin/Shows'); loadMatches(); };
const findEp = (it, e) => searchOne({ engine: 'sonarr', episodeId: e.s.id }, `${it.title}, episode ${e.n}`);
const saveEp = (it, e) => downloadDialog(e.j, `${it.title} ${epCode(e.s.seasonNumber, e.n)}`, e.s.episodeFile && e.s.episodeFile.size, heightOf(e.s.episodeFile));
/** What an episode is about, and everything it can do. */
function episodeDialog(it, e0) {
  dialog(() => {
    const l = episodesOf(it, jfFor(it)).list, e = (l && Object.values(l).flat().find((x) => x.s.id === e0.s.id)) || e0, j = e.j, then = (f) => () => { close(); return f(); };
    return { title: `${e.n}. ${e.title}`, w: 560, foot: closeB(),
      body: t([seasonName(e.s.seasonNumber), e.air ? date(e.air, true) : 'No date yet', e.s.episodeFile ? bytes(e.s.episodeFile.size) : ''].filter(Boolean).join(' · '), 15, 400, 'var(--mut)') + `<p style="margin: 8px 0 14px; font-size: 16px; line-height: 1.5; color: var(--sub)">${esc((j && j.overview) || e.s.overview || 'No summary available.')}</p>` + cols(2, [
        j && bb('play', j.resume ? 'Resume' : 'Play', { on: 1, f: then(() => playJf(j, j.resume)) }), j && j.resume && bb('refresh', 'Start over', { f: then(() => playJf(j, false)) }), j && bb('tv', 'Another device', { f: then(() => playOnDialog(j)) }), j && bb('download', 'Download', { f: then(() => saveEp(it, e)) }), j && bb('eye', j.played ? 'Not watched' : 'Watched', { f: () => seen(e) }),
        can('admin') && bb(e.s.monitored ? 'markf' : 'bookmark', e.s.monitored ? 'Monitored' : 'Monitor', { f: () => mon(e) }), can('add') && bb('search', 'Search', { f: then(() => findEp(it, e)) }), can('admin') && bb('list', 'Releases', { h: '#/releases/episode/' + e.s.id }), can('admin') && e.s.hasFile && bb('trash', 'Delete file', { f: then(() => deleteFile(it, e)) }),
      ].filter(Boolean).join('')).replace('gap: 14px 12px', 'gap: 10px').replace('grid-template-columns: minmax(0, 1fr)', 'grid-template-columns: repeat(2, minmax(0, 1fr))') };
  });
}
function episodeRow(it, e) {
  const j = e.j, up = e.air > Date.now() || !e.air, miss = !e.s.hasFile && !j, name = `${e.n}. ${e.title}`, a = miss ? arrivingFor(it, e.s.id) : null, now = a && a.state === 'ready';
  const st = e.q ? (e.q.phase === 'downloading' ? '*' + coming(e.q, a ? a.progress * 100 : e.q.percent) : '*' + e.q.word) : j && j.resume ? '*' + left(j.length - j.at) : j && j.played ? 'Watched' : j && j.length ? length(j.length) : !miss ? 'On disk' : up ? (e.air ? date(e.air) : 'No date yet') : e.s.monitored ? '*Missing' : 'Not monitored';
  const pic = wide(j && j.image ? jfImage(j.id, 'Primary', 180) : backdrop(it, 300), it.title, `width: 124px; height: 70px; border-radius: 12px${j ? '' : '; opacity: 0.5'}`, j && j.resume ? `<span style="position: absolute; left: 8px; right: 8px; bottom: 7px">${bar(j.percent, 4, '#FFFFFF55')}</span>` : '');
  if (phone()) {
    const main = `${pic.replace('width: 124px; height: 70px', 'width: 104px; height: 60px')}<span style="flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px">${cut2(name, 16.5, 500)}${cut(st.replace(/^\*/, ''), 14.5, 400, st[0] === '*' ? 'var(--fg)' : 'var(--mut)')}</span>`, v = sel && sel.has(e.s.id), o = { h: 58, z: 12.5, is: 21, x: 'width: 68px; flex-shrink: 0' };
    const b = sel ? box(v) : j ? tile('download', 'Download', { ...o, l: 'Download ' + name, f: () => saveEp(it, e) }) : now ? tile('play', 'Play now', { ...o, on: 1, l: 'Play now ' + name, f: () => playArriving(a) }) : miss && !e.q && !up && can('add') ? tile('search', 'Search', { ...o, l: 'Search for ' + name, f: () => findEp(it, e) }) : '';
    return `<div data-key="e${e.s.id}" class="row" style="min-height: 74px; ${flex} gap: 8px">${B(main + (sel ? b : ''), `${flex} gap: 12px; flex: 1; min-width: 0; text-align: left; border-radius: 12px`, sel ? { l: name, f: () => { if (!sel.delete(e.s.id)) sel.add(e.s.id); }, a: ` role="checkbox" aria-checked="${v}"` } : { l: 'About ' + name, f: () => episodeDialog(it, e) })}${sel ? '' : b}</div>`;
  }
  const main = `${pic}${two(name, st.replace(/^\*/, ''), { z: 17.5, z2: 15.5, c: st[0] === '*' ? 'var(--fg)' : 'var(--mut)' })}`, mst = `${flex} gap: 18px; min-width: 0; text-align: left; border-radius: 12px`;
  if (sel) { const v = sel.has(e.s.id); return `<div data-key="e${e.s.id}" class="row" style="height: 98px; ${flex}">${B(main.replace('124px; height: 70px', '150px; height: 84px') + grow + box(v), mst + '; width: 100%', { l: name, f: () => { if (!sel.delete(e.s.id)) sel.add(e.s.id); }, a: ` role="checkbox" aria-checked="${v}"` })}</div>`; }
  const x = { g: 8 }, b = j ? bb('play', 'Play', { ...x, l: 'Play ' + name, f: () => playJf(j, j.resume) }) + bb('download', 'Download', { ...x, l: 'Download ' + name, f: () => saveEp(it, e) }) + bb('eye', j.played ? 'Not watched' : 'Watched', { ...x, f: () => seen(e) }) + (can('admin') && e.s.hasFile ? bb('trash', 'Delete', { ...x, l: 'Delete ' + name, f: () => deleteFile(it, e) }) : '')
    : (now ? bb('play', 'Play now', { ...x, on: 1, l: 'Play now ' + name, f: () => playArriving(a) }) : '') + (miss && !e.q ? (can('add') && !up ? bb('search', 'Search', { ...x, l: 'Search for ' + name, f: () => findEp(it, e) }) : '') + (can('admin') && !up ? bb('list', 'Releases', { ...x, l: 'Releases for ' + name, h: '#/releases/episode/' + e.s.id }) : '') : '');
  return `<div data-key="e${e.s.id}" class="row" style="height: 80px; ${flex} gap: 10px">${B(main, mst + '; flex: 1', { l: 'About ' + name, f: () => episodeDialog(it, e) })}${b}</div>`;
}
/** What can be done with the picked episodes. They may be from several seasons. */
function episodeActs(it, l) {
  const done = () => { sel = null; }, n = plural(l.length, 'episode'), files = l.filter((e) => e.s.episodeFileId), seen = l.filter((e) => e.j);
  return [
    can('add') && ['search', 'Search', async () => { await sonarr.post('command', { name: 'EpisodeSearch', episodeIds: l.map((e) => e.s.id) }); toast(`Searching for ${n} of ${it.title}`); setTimeout(loadQueue, 6000); done(); }],
    linked('jellyfin') && ['eye', 'Watched', (x, el) => watchedMenu(el, async (v) => { const bad = await markWatched(seen.map((e) => e.j.id), v); toast(`Marked ${plural(seen.length - bad, 'episode')} as ${v ? 'watched' : 'not watched'}` + (bad ? `. ${bad} couldn’t be changed.` : '')); done(); }), { dis: !seen.length }],
    can('admin') && ['markf', 'Monitor', (x, el) => monitorMenu(el, async (v) => { await sonarr.put('episode/monitor', { episodeIds: l.map((e) => e.s.id), monitored: v }); await stale('sonarr/episode'); toast((v ? 'Monitoring ' : 'Stopped monitoring ') + n); done(); })],
    can('admin') && ['trash', 'Delete files', async () => {
      const ids = [...new Set(files.map((e) => e.s.episodeFileId))], size = files.filter((e, i) => files.findIndex((y) => y.s.episodeFileId === e.s.episodeFileId) === i).reduce((a, e) => a + (e.s.episodeFile ? e.s.episodeFile.size : 0), 0);
      if (!(await ask(ids.length === 1 ? 'Delete this file?' : `Delete ${ids.length} files?`, `${it.title}, ${bytes(size)}, ${ids.length === 1 ? 'is' : 'are'} deleted from the disk for good. The episodes stay in your list as missing.`, ['trash', 'Delete'], { keep: ids.length === 1 ? 'Keep it' : 'Keep them' }))) return;
      await sonarr.del('episodefile/bulk', null, { episodeFileIds: ids });
      await Promise.all([stale('sonarr/episode'), refreshItem('show', it.id)]);
      toast(plural(ids.length, 'file') + ' deleted'); done();
    }, { dis: !files.length }],
  ];
}
function showPage([id]) {
  const it = itemOf('show', id);
  if (!it && !S.shows && S.err[serverOf('show')]) return unreachable('show');
  if (!it) return page(row(backB('Shows', '#/shows')) + (S.shows ? empty('That show isn’t in your library') : loading()));
  const r = it.raw, j = jfFor(it), at = j && S.matches.prog[j.id], { list, error } = episodesOf(it, j), all = list ? Object.keys(list).map(Number).sort((a, b) => (a || 1e9) - (b || 1e9)) : [];
  // Without anything watched yet, the first episode is the one to play.
  const first = list && all.filter((n) => n > 0).flatMap((n) => list[n]).find((e) => e.j && !e.j.played), next = at ? at.ep : first ? first.j : null;
  if (list && (season[it.id] == null || !list[season[it.id]])) season[it.id] = startSeason(list, next);
  const cur = season[it.id], eps = (list && list[cur]) || [];
  const picker = all.length ? (all.length > (upright() ? 3 : phone() ? 5 : 9) ? val(cur, all.map((n) => [n, seasonName(n), `${list[n].filter((e) => e.s.hasFile || e.j).length} of ${list[n].length} on disk`]), (n) => { season[it.id] = n; }, { l: 'Season', align: 'left', w: 260 }) : words(all.map((n) => [n, seasonName(n)]), cur, (n) => { season[it.id] = n; }, { l: 'Season', g: phone() ? 12 : 24, z: upright() ? 15 : phone() ? 16.5 : 18 })) : '';
  const listed = list ? (eps.length ? eps.map((e) => episodeRow(it, e)).join('') : empty('No episodes listed yet')) : error ? empty('Sonarr didn’t list the episodes', error.message, bb('refresh', 'Try again', { f: () => stale('sonarr/episode') })) : loading();
  if (sel) {
    const picked = list ? Object.values(list).flat().filter((e) => sel.has(e.s.id)) : [];
    return bulkBar(picked.length, episodeActs(it, picked), { done: () => { sel = null; }, all: () => eps.forEach((e) => sel.add(e.s.id)), none: () => sel.clear(), hint: 'Choose some episodes' }) + `<main class="pg0">${picker}<div class="eps">${listed}</div>${bulkRoom()}</main>`;
  }
  const full = j ? use('jellyfin', 'Items/' + j.id, { userId: S.me.userId }, 3600000).data : null, cast = peopleOf(full), word = { continuing: 'Continuing', ended: 'Ended', upcoming: 'Not released', deleted: 'Deleted' }[r.status] || '';
  // Nothing to watch yet, but an episode is on its way.
  const coming = !next && !j && list ? Object.values(list).flat().filter((e) => !e.s.hasFile).map((e) => [e, arrivingFor(it, e.s.id)]).filter((x) => x[1]).sort((x, y) => x[0].s.seasonNumber - y[0].s.seasonNumber || x[0].n - y[0].n)[0] : null;
  const nextWords = coming ? '' : next ? `Next: episode ${next.episode}, ${next.name}` : it.have && !linked('jellyfin') ? 'Link Jellyfin to play it here' : it.have && S.matches && !j ? 'Jellyfin hasn’t found it yet' : '';
  const acts = (coming ? arrivingButton(coming[1], 'Play now, episode ' + coming[0].n) : next ? big('play', `${next.resume ? 'Resume' : 'Play'} episode ${next.episode}`, { on: 1, f: () => playJf(next, next.resume) }) : j ? big('play', 'Play', { on: 1, f: () => playItem(it) }) : can('add') ? big('search', 'Search', { on: 1, f: () => search(it) }) : '') + (next && next.resume ? big('refresh', 'Start over', { f: () => playJf(next, false) }) : '') + watchButtons(it, j);
  const files = () => { const l = episodesOf(it, jfFor(it)).list || {}, out = new Map(); Object.keys(l).map(Number).sort((a, b) => a - b).forEach((n) => l[n].forEach((e) => { if (e.s.episodeFile && !out.has(e.s.episodeFileId)) out.set(e.s.episodeFileId, { ...e.s.episodeFile, _e: e }); })); return [...out.values()]; };
  const about = [['Year', it.year], ['Genre', (r.genres || []).slice(0, 2).join(', ')], ['Rating', it.rating ? '★ ' + it.rating.toFixed(1) : ''], ['Network', r.network], ['Quality profile', profileName(it)]];
  const seasonSearch = () => sonarr.post('command', { name: 'SeasonSearch', seriesId: it.id, seasonNumber: cur }).then(() => { toast(`Searching for ${it.title}, ${seasonName(cur).toLowerCase()}`); setTimeout(loadQueue, 6000); });
  if (phone()) {
    const searchRow = eps.length ? `<div style="${flex} flex-wrap: wrap; gap: 8px; margin-top: 14px">${can('add') ? bb('search', 'Search season', { f: seasonSearch }) : ''}${can('admin') ? bb('list', 'Season release', { h: `#/releases/season/${it.id}/${cur}` }) : ''}</div>` : '';
    return topbarOn(scene(backdrop(it), upright() ? '340px' : 'min(100%, 340px)', upright() ? 'linear-gradient(#00000066, transparent 22%, color-mix(in srgb, var(--veil) 60%, transparent) 55%, var(--veil))' : `${phoneVeil()}, linear-gradient(transparent 50%, var(--veil))`, '50% 15%'),
      `<div style="${flex} justify-content: space-between; gap: 8px">${backB('Shows', '#/shows')}${j && !narrow() ? bb('tv', 'Another device', { f: () => playOnDialog(it) }) : ''}</div><div style="margin-top: ${upright() ? 'clamp(16px, calc(50dvh - 330px), 90px)' : '12px'}">${titleH(it.title, upright() ? 36 : 34)}${fact([word, it.total ? `${it.have} of ${it.total} on disk` : null, it.monitored ? null : 'Not monitored'].filter(Boolean).join(' · '))}${fact([nextWords, next && next.resume ? left(next.length - next.at) : ''].filter(Boolean).join(' · '), 500, 'var(--fg)')}${coming ? arrivingLine(coming[1]) : ''}</div><div class="acts2" style="margin: 12px 0 14px">${phoneActs(acts)}</div>`
      + manage(it, { first: !coming && !next && !j, files: it.have ? () => filesDialog(files, (f) => deleteFile(it, f._e)) : null, actors: { any: cast.length, open: () => actorsDialog(cast, about, r.overview) }, releases: cur == null ? null : `#/releases/season/${it.id}/${cur}` })
      + `<div style="${flex} flex-wrap: wrap; justify-content: space-between; gap: 4px 6px; min-height: 42px; margin: 12px 0 8px">${picker}${eps.length ? selectButton(() => { sel = new Set(); }, { p: 11, g: 6 }) : ''}</div><div class="eps">${listed}</div>${searchRow}`);
  }
  return topbarOn(scene(backdrop(it), '470px', `${SIDE}, ${DOWN}, linear-gradient(transparent 45%, var(--veil))`, '50% 15%'),
    `<div style="margin-top: 2px">${titleH(it.title, 50, 'max-width: 900px')}${fact([word, it.total ? `${it.have} of ${it.total} on disk` : null, it.monitored ? null : 'Not monitored', nextWords].filter(Boolean).join(' · '))}${coming ? arrivingLine(coming[1]) : ''}<div style="${flex} flex-wrap: wrap; gap: 12px; margin-top: 12px">${acts}</div></div>${gap(16)}${manage(it, { first: !coming && !next && !j, files: it.have ? () => filesDialog(files, (f) => deleteFile(it, f._e)) : null, actors: { any: cast.length, open: () => actorsDialog(cast, about, r.overview) }, releases: cur == null ? null : `#/releases/season/${it.id}/${cur}` })}<div style="${flex} flex-wrap: wrap; gap: 10px; min-height: 42px; margin: 15px 0 12px">${picker}${grow}${eps.length && can('add') ? bb('search', 'Search season', { f: seasonSearch }) : ''}${eps.length && can('admin') ? bb('list', 'Season release', { h: `#/releases/season/${it.id}/${cur}` }) : ''}${eps.length ? selectButton(() => { sel = new Set(); }) : ''}</div>${listed}`);
}
export const showView = { close: () => { sel = null; }, esc: () => (sel ? ((sel = null), true) : false), title: ([id]) => (itemOf('show', id) || { title: 'Show' }).title, view: showPage, open: ([id]) => { sel = null; if (S.shows) refreshItem('show', id).catch(() => {}); stale('jellyfin/Shows'); } };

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
    title: 'Quality and folder',
    body: phone() && profiles.length < 6 ? lab('How good should the copy be?', '', 'margin: 0 0 4px', 14.5) + profiles.map((x) => mrow(null, x.name, '', { on: x.id === profile, f: () => { profile = x.id; }, a: ` role="radio" aria-checked="${x.id === profile}"` })).join('') + lab('Folder', '', 'margin: 14px 0 4px', 14.5) + [...new Set([...own, at])].map((x) => mrow(null, x, '', { on: x === root, f: () => { root = x; }, a: ` role="radio" aria-checked="${x === root}"` })).join('') + `<p style="margin: 6px 0 14px; font-size: 14px; color: var(--mut)">Changing the folder moves the files.</p>` + inp('Tags', words, (v) => { words = v; }, { enter: save }) : cols(1, pick('Quality', profile, profiles.map((x) => [x.id, x.name]), (v) => { profile = v; }) + pick('Folder', root, [...new Set([...own, at])].map((x) => [x, x]), (v) => { root = v; }, { help: 'Changing the folder moves the files.' }) + inp('Tags', words, (v) => { words = v; }, { enter: save })),
    foot: primary('check', 'Save', { f: save }) + cancel(),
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
    let more = 0, why = '';
    if (rest && others) for (const o of others) { try { const f = o.titleSlug ? o : await radarr.get('movie/lookup/tmdb', { tmdbId: o.tmdbId }); await radarr.post('movie', { ...f, ...opts.get(), minimumAvailability: 'released', addOptions: { searchForMovie: now } }); more++; } catch (e) { if (e.code === 429) { why = ' ' + e.message; break; } } }
    try { const k = JSON.parse(localStorage.getItem('plundarr.add') || '{}'); k[it.kind] = { profile, root, now, ...(film ? {} : { watch }) }; localStorage.setItem('plundarr.add', JSON.stringify(k)); } catch (e) { /* private window */ }
    patch(it.kind, made); loadLibrary(it.kind); stale('radarr/collection');
    close();
    toast(`Added ${it.title}` + (more ? ` and ${more} more` : '') + (now ? ', and started searching' : '') + (why && '.' + why), ['Open', () => { location.hash = `#/${it.kind}/${made.id}`; }]);
    if (now) setTimeout(loadQueue, 8000);
    if (then) then(made);
  };
  const addPhone = () => {
    const n = others ? others.length : 0, list = (l, v, set) => l.map(([k, s]) => mrow(null, s, '', { on: k === v, f: () => set(k), a: ` role="radio" aria-checked="${k === v}"` })).join(''), head = (s, m = 14) => lab(s, '', `margin: ${m}px 0 4px`, 14.5);
    const WATCH = [['all', 'All episodes'], ['future', 'New episodes only'], ['firstSeason', 'First season'], ['latestSeason', 'Latest season'], ['pilot', 'First episode'], ['none', 'None for now']], open1 = (name, l, v, set) => `<div style="padding: 0 14px">${line(null, (l.find((x) => x[0] === v) || l[0])[1], '', '', { v: 'Change', a: ` aria-label="${esc(name)}: ${esc((l.find((x) => x[0] === v) || l[0])[1])}"`, f: (e, el) => choose(el, l, v, set, { t: name }) })}</div>`;
    const quals = profiles.map((x) => [x.id, x.name]), dirs = roots.map((x) => [x.path, trimS(x.path), x.freeSpace ? bytes(x.freeSpace) + ' free' : '']);
    return `<div style="${flex} gap: 14px; margin-bottom: 14px">${thumb(poster(raw, true) || it.poster, it.title, 54)}<span style="min-width: 0"><h2 style="margin: 0 0 4px; font-size: 22px; line-height: 1.2; font-weight: 500; overflow-wrap: anywhere">Add ${esc(it.title)}</h2><span style="font-size: 15px; color: var(--lt)">${esc([it.year, film ? 'Movie' : 'Show'].filter(Boolean).join(' · '))}</span></span></div>`
      + head('How good should the copy be?', 0) + (quals.length > 5 ? open1('Quality', quals, profile, (v) => { profile = v; }) : list(quals, profile, (v) => { profile = v; })) + (film ? '' : head('Which episodes?') + open1('Which episodes?', WATCH, watch, (v) => { watch = v; })) + head('Folder') + open1('Folder', dirs, root, (v) => { root = v; })
      + `<div style="padding: 0 14px">${line(null, 'Start searching now', '', sw(now, 'Start searching now', (v) => { now = v; }))}${n ? line(null, `Add the rest of ${(col.title || col.name || 'the collection').replace(/ collection$/i, '')} too`, plural(n, 'more movie', 'more movies'), sw(rest, 'Add the rest of the collection too', (v) => { rest = v; })) : ''}</div>`;
  };
  dialog(() => {
    const n = others ? others.length : 0;
    return {
      title: phone() ? '' : 'Add ' + it.title, w: 640,
      body: phone() ? addPhone() : `<div style="display: grid; grid-template-columns: 180px minmax(0, 1fr); gap: 40px"><span>${art(poster(raw, true) || it.poster, it.title, 14)}</span><div style="display: flex; flex-direction: column; gap: 14px">${pick('Quality', profile, profiles.map((x) => [x.id, x.name]), (v) => { profile = v; })}${film ? '' : pick('Episodes to get', watch, [['all', 'All episodes'], ['future', 'New episodes only'], ['firstSeason', 'First season'], ['latestSeason', 'Latest season'], ['pilot', 'First episode'], ['none', 'None for now']], (v) => { watch = v; })}${pick('Folder', root, roots.map((x) => [x.path, trimS(x.path), x.freeSpace ? bytes(x.freeSpace) + ' free' : '']), (v) => { root = v; }, { text: trimS(root) })}${line(null, 'Start searching now', '', sw(now, 'Start searching now', (v) => { now = v; }))}${n ? line(null, `Add the rest of ${(col.title || col.name || 'the collection').replace(/ collection$/i, '')} too`, plural(n, 'more movie', 'more movies'), sw(rest, 'Add the rest of the collection too', (v) => { rest = v; })) : ''}</div></div>`,
      foot: primary('plus', 'Add', { f: add }) + cancel(),
    };
  });
}

// ---- choosing a release
const rel = { key: '', list: null, error: null, indexer: '', quality: '', busy: false, sort: 'score', done: new Set() };
const ageText = (r) => { const h = r.ageHours || (r.age || 0) * 24; return h < 24 ? 'New today' : h < 48 ? plural(Math.round(h), 'hour') : h < 24 * 14 ? plural(Math.round(h / 24), 'day') : h < 24 * 60 ? plural(Math.round(h / 168), 'week') : h < 24 * 730 ? plural(Math.round(h / 730), 'month') : plural(Math.round(h / 8760), 'year'); };
/** "1080p Blu-ray, x265": what a copy is, without the file name's code. */
export function copyName(r) {
  const q = (r.quality && r.quality.quality && r.quality.quality.name) || '', w = q.toLowerCase(), size = (/\d{3,4}p/.exec(q) || [''])[0].replace('2160p', '4K');
  if (!q) return r.title || '';
  const kind = /remux/.test(w) ? 'Blu-ray, full size' : /bluray|br-disk/.test(w) ? 'Blu-ray' : /web/.test(w) ? 'web copy' : /hdtv|sdtv/.test(w) ? 'TV recording' : /dvd/.test(w) ? 'DVD' : /telesync|telecine/.test(w) ? 'telesync copy' : /cam/.test(w) ? 'cam copy' : '';
  if (!kind) return q;
  const first = [size, kind].filter(Boolean).join(' '), spoken = (r.languages || []).map((l) => l.name).filter((x) => x && !['English', 'Unknown', 'Original'].includes(x)).slice(0, 2);
  return [first.charAt(0).toUpperCase() + first.slice(1), /[xh]\.?265|hevc/i.test(r.title || '') ? 'x265' : null, ...spoken].filter(Boolean).join(', ');
}
/** Why a release was turned down, in plain words where the server's own are known. */
function plainWhy(s) {
  const w = s.toLowerCase();
  return /larger than|maximum allowed/.test(w) ? 'Bigger than your limit' : /smaller than|minimum allowed/.test(w) ? 'Smaller than your limit'
    : /not wanted in profile/.test(w) || (/quality profile/.test(w) && /not/.test(w)) ? 'Not a quality you want' : /language/.test(w) && /wanted|not/.test(w) ? 'Not in the language you want'
      : /existing file|cutoff/.test(w) || (/already/.test(w) && !/queue/.test(w)) ? 'You have one as good' : /queue/.test(w) ? 'Already downloading' : /blocklist|blacklist/.test(w) ? 'Blocked before'
        : /custom format/.test(w) ? 'Not the kind you prefer' : /seeders/.test(w) ? 'Too few seeders' : s.replace(/\.$/, '');
}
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
    const again = () => { findReleases([kind, id, n], true); }, sub = ep ? `Season ${ep.seasonNumber}, ${ep.episodeNumber}. ${ep.title}` : whole ? seasonName(Number(n)) : '';
    const all = rel.list || [], src = [...new Set(all.map((r) => r.indexer))].sort(), quals = [...new Set(all.map((r) => r.quality.quality.name))];
    const top = `<div style="margin-bottom: 16px">${backB(it ? it.title : sh ? sh.title : 'Back', film ? '#/movie/' + id : sh ? '#/show/' + sh.id : '#/shows')}</div>` + hd('Choose a release', rel.busy || rel.error ? '' : (all.length ? val(rel.indexer, [['', 'All indexers'], ...src.map((x) => [x, cleanIndexer(x)])], (v) => { rel.indexer = v; }, { l: 'Indexer', w: 260 }) + val(rel.quality, [['', 'Any quality'], ...quals.map((x) => [x, x])], (v) => { rel.quality = v; }, { l: 'Quality', w: 260 }) : '') + bb('refresh', 'Search again', { f: again }), [sub, { score: 'Best match first', size: 'Biggest first', age: 'Newest first' }[rel.sort]].filter(Boolean).join(' · '));
    if (rel.busy) return page(top + loading('Asking every indexer.' + (rel.slow ? ' This can take a minute.' : '')));
    if (rel.error) return page(top + empty('The search didn’t work', rel.error.message, bb('refresh', 'Search again', { on: 1, f: again }), 'search'));
    if (!all.length) return page(top + empty('Nothing found', 'None of your indexers has it right now.', '', 'search'));
    const w = (r) => (r.releaseWeight == null ? 1e9 : r.releaseWeight), by = { score: (a, b) => (a.rejected ? 1 : 0) - (b.rejected ? 1 : 0) || w(a) - w(b), size: (a, b) => b.size - a.size, age: (a, b) => (a.ageHours || 0) - (b.ageHours || 0) }[rel.sort];
    const l = all.filter((r) => (!rel.indexer || r.indexer === rel.indexer) && (!rel.quality || r.quality.quality.name === rel.quality)).sort(by);
    const grab = async (r) => { const body = { guid: r.guid, indexerId: r.indexerId }; if (r.rejected && film) body.movieId = Number(id); if (r.rejected && !film && ep) { body.episodeId = ep.id; } if (r.rejected && whole) { body.seriesId = Number(id); body.seasonNumber = Number(n); } if (r.quick) await own.post('releases', { engine: film ? 'radarr' : 'sonarr', guid: r.guid, ...(film ? { movieId: Number(id) } : whole ? { seriesId: Number(id), seasonNumber: Number(n) } : { episodeId: Number(id) }) }, null, { timeout: 240000 }); else await (film ? radarr : sonarr).post('release', body); rel.done.add(r.guid); toast('On its way. It shows up in Activity.', ['Activity', () => { location.hash = '#/activity'; }]); setTimeout(loadQueue, 3000); };
    const head = (w1, k) => [w1, rel.sort === k, () => { rel.sort = rel.sort === k && k !== 'score' ? 'score' : k; }], best = l.find((r) => !r.rejected);
    if (phone()) return page(top + `<div style="margin-bottom: 6px">${bb('', 'Order: ' + { score: 'Best match first', size: 'Biggest first', age: 'Newest first' }[rel.sort], { after: 'down', f: (e, el) => choose(el, [['score', 'Best match first'], ['size', 'Biggest first'], ['age', 'Newest first']], rel.sort, (v) => { rel.sort = v; }, { t: 'Order' }) })}</div>` + block('rels', [l.length, rel.sort, rel.indexer, rel.quality, rel.at, [...rel.done], turned()], () => l.map((r) => {
      const why = (r.rejections || []).map((x) => String((x && x.reason) || x)), name = copyName(r);
      return `<div data-key="${esc(r.guid)}" class="row" style="${flex} gap: 12px; min-height: 74px; padding: 6px 0; box-sizing: border-box"><span style="flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px">${cut2(name, 16.5, 500)}<span style="font-size: 14.5px; line-height: 1.35; color: var(--lt)">${esc([bytes(r.size), r.protocol === 'torrent' ? `${r.seeders == null ? '?' : r.seeders} seeders` : 'Usenet', ageText(r), cleanIndexer(r.indexer)].join(' · '))}</span>${why.length ? `<span style="font-size: 14.5px; line-height: 1.35; color: var(--bad)">${esc(plainWhy(why[0]))}</span>` : ''}</span>${rel.done.has(r.guid) ? t('On its way', 15, 500) : bb('download', 'Get', { on: r === best, l: `Get ${name}`, f: async () => { if (!r.rejected || await ask('Get it anyway?', `This copy was turned down: ${plainWhy(why[0] || '').toLowerCase()}.`, ['download', 'Get it'])) await grab(r); } })}</div>`;
    }).join('')), 'alone');
    return page(top + table('minmax(0, 1fr) 90px 130px 90px 90px 128px', [head('Release', 'score'), head('Size', 'size'), 'Found on', 'Seeders', head('Age', 'age'), ''], l.map((r) => {
      const why = (r.rejections || []).map((x) => String((x && x.reason) || x)), words1 = `<span title="${esc([r.title, ...why, r.customFormatScore ? 'Score ' + r.customFormatScore : ''].filter(Boolean).join('\n'))}" style="display: flex; flex-direction: column; gap: 2px; min-width: 0"><span class="cut" style="font-size: 16.5px; font-weight: 500; white-space: nowrap">${esc(copyName(r))}</span>${why.length ? `<span class="cut" style="font-size: 14px; white-space: nowrap; color: var(--bad)">${esc(plainWhy(why[0]))}</span>` : ''}</span>`;
      const cells = [[r.infoUrl && /^https?:/i.test(r.infoUrl) ? `<a href="${esc(r.infoUrl)}" target="_blank" rel="noreferrer noopener" style="min-width: 0; color: inherit; text-decoration: none; border-radius: 8px">${words1}</a>` : words1], bytes(r.size), cleanIndexer(r.indexer), r.protocol === 'torrent' ? String(r.seeders == null ? '?' : r.seeders) : 'Usenet', ageText(r),
        [`<span style="margin-left: auto">${rel.done.has(r.guid) ? t('On its way', 15.5, 500) : bb('download', r.rejected ? 'Anyway' : 'Get', { s: 40, on: r === best, tip: r.rejected ? 'Get it anyway' : '', f: () => grab(r) })}</span>`]];
      cells.key = r.guid;
      return cells;
    }), { rh: 66 }));
  },
};
