// Movies and Shows: continue watching, the grid or list, filters and selecting.
import { block, draw, esc, on, plural, bytes, when, left, pad, toast, close } from './ui.js';
import { ic, play, flex, t, cut, B, sw, box, bar, grow, primary, outl, small, icb, h1, backT, art, thumb, wide, lab, seg, h3, chips, line, table, st2, menu, rows, dialog, cancel, pick, loading, empty } from './kit.js';
import { S, can, linked, jfFor, jfImage, progressOf, statusOf, itemOf, search, setMonitored, upgrade, upgradeAndTell, remove, loadLibrary, refresh, serverOf, serverName, poster, toItem, playingNow } from './data.js';
import { use, stale, radarr } from './api.js';
import { pref } from './prefs.js';
import { topbar } from './shell.js';
import { playItem, playJf } from './play.js';
import { editDialog, addDialog, playOnMenu } from './details.js';
import { selectButton, bulkBar, titleActs, addMany, watchedMany } from './bulk.js';

// ---- the header: Movies, Shows and the view
const st = { filter: '', on: false, sel: new Set(), all: false, upgrading: null };
const stop = () => { st.on = false; st.sel.clear(); };
const flipOf = (key) => () => { st.on = true; if (!st.sel.delete(key)) st.sel.add(key); };
const dim = (s, h) => B(esc(s), `${flex} height: 44px; font-size: 32px; font-weight: 700; letter-spacing: -0.02em; color: var(--mut); white-space: nowrap`, { h });
const viewKey = (kind) => (kind === 'movie' ? 'movieView' : 'showView');
const viewOf = (kind) => pref[viewKey(kind)][0] || 'All';
const label = (kind) => { const n = (pref.unwatched ? 1 : 0) + (st.filter ? 1 : 0); return viewOf(kind) + (n ? ' +' + n : ''); };
const head = (kind) => (kind === 'movie' ? h1('Movies') + dim('Shows', '#/shows') : dim('Movies', '#/movies') + h1('Shows'))
  + B(`<span>${esc(label(kind))}</span>${ic('down', 18)}`, `${flex} gap: 6px; height: 38px; margin-left: 8px; padding: 0 10px 0 14px; border-radius: 10px; background: var(--btn); font-size: 14px; font-weight: 600; white-space: nowrap; flex-shrink: 0`, { l: 'View: ' + label(kind), f: (e, el) => viewMenu(kind, el) })
  + (((kind === 'movie' ? S.movies : S.shows) || []).length && viewOf(kind) !== 'Collections' ? selectButton(() => { st.on = true; }) : '');

const SORTS = [['title', 'Title'], ['added', 'Recently added'], ['year', 'Year'], ['rating', 'Rating'], ['size', 'Size on disk']];
function viewMenu(kind, el) {
  const low = (S.movies || []).filter((x) => x.low).length;
  menu(el, 380, () => `<div style="${flex} height: 44px; flex-shrink: 0">${t('View', 18, 700)}${grow}${B(`${ic('refresh', 17)}<span>Refresh</span>`, `${flex} gap: 7px; height: 38px; padding: 0 14px 0 12px; border-radius: 10px; background: var(--btn); font-size: 14px; font-weight: 600`, { f: () => refresh().then(() => toast('Up to date')) })}</div>
<label style="height: 42px; flex-shrink: 0; box-sizing: border-box; margin-top: 8px; padding: 0 14px; border: 1px solid transparent; border-radius: 12px; background: var(--soft); color: var(--mut); ${flex} gap: 10px">${ic('search', 18)}<input data-first type="text" aria-label="Filter by name" placeholder="Filter by name" value="${esc(st.filter)}"${on('i', (e, x) => { st.filter = x.value; draw(); })}${on('k', () => close())} style="flex-grow: 1; min-width: 0; border: 0; outline: 0; background: none; color: var(--fg); font-size: 15px"></label>
${h3('Show')}${chips(kind === 'movie' ? ['All', 'Missing', 'On disk', 'Collections', ...(low ? [['Cam/TS', 'Cam/TS ' + low]] : [])] : ['All', 'Missing', 'On disk'], [viewOf(kind)], (v) => { pref[viewKey(kind)] = [v]; stop(); })}
<div style="${flex} gap: 12px; height: 62px; flex-shrink: 0; margin-top: 6px"><span style="flex-grow: 1; display: flex; flex-direction: column; gap: 3px">${t('Unwatched only', 15, 600)}${t('Works with Missing and On disk', 13, 500, 'var(--mut)')}</span>${sw(pref.unwatched, 'Unwatched only', (v) => { pref.unwatched = v; })}</div>
${h3('Sort by', 'margin-top: 4px')}${pick('', pref[kind + 'Sort'], SORTS, (v) => { pref[kind + 'Sort'] = v; }, { l: 'Sort by' })}
${h3('Layout')}${seg([['grid', 'Grid'], ['list', 'List']], pref.layout, (v) => { pref.layout = v; })}
${h3('Item size')}${seg([[0, 'Small'], [1, 'Medium'], [2, 'Large']], pref.posterSize, (v) => { pref.posterSize = v; })}`, { pb: 18 });
}

// ---- continue watching, and what plays elsewhere
const cwCard = (n, m, p, pic, o) => `<div style="position: relative; min-width: 0">${B(`${wide(pic, n, 'width: 116px; height: 76px')}<span style="flex-grow: 1; min-width: 0; display: flex; flex-direction: column; gap: 6px">${o.over ? cut(o.over, 13, 600, 'var(--mut)') : ''}<span style="display: flex; gap: 5px; min-width: 0">${cut(n, 15, 600)}${o.code ? t(o.code, 15, 600, 'var(--fg)', 'line-height: 19px') : ''}</span>${m ? cut(m, 13, 500, 'var(--mut)') : ''}${bar(p)}</span><span aria-hidden="true" style="width: 38px; flex-shrink: 0"></span>`, `${flex} width: 100%; gap: 14px; height: 76px; padding-right: 16px; border-radius: 14px; background: var(--soft); overflow: hidden; text-align: left; min-width: 0`, { h: o.h, l: 'Open ' + n })}${B(o.icon || play(16), `position: absolute; right: 16px; top: 19px; width: 38px; height: 38px; border-radius: 50%; background: var(--accent); color: var(--on); ${flex} justify-content: center`, { l: o.l || 'Play ' + n, f: o.f, h: o.fh })}</div>`;
export const jfWide = (x) => (x.type === 'Episode' && x.image ? jfImage(x.id, 'Primary', 160) : x.backdrop ? jfImage(x.backdrop, 'Backdrop', 160) : x.image ? jfImage(x.id, 'Primary', 160) : null);
function watching() {
  if (!S.matches || !pref.continueRow) return [];
  const out = [];
  [...(S.movies || []), ...(S.shows || [])].forEach((it) => { const at = progressOf(jfFor(it)); if (at && at.ep) out.push({ it, at }); });
  return out.sort((a, b) => b.at.last - a.at.last);
}
function continueRow() {
  const now = playingNow(), all = watching(), max = 4 - (now ? 1 : 0), list = st.all ? all : all.slice(0, max);
  if (!all.length && !now) return '';
  const cards = list.map(({ it, at }) => { const e = at.ep; const long = e.code && it.title.length > 9, m = e.resume ? left(e.length - e.at) : long ? 'Next up' : 'Next episode'; return cwCard(it.title, long ? e.code + ' · ' + m : m, e.percent, jfWide(e) || it.poster, { code: long ? '' : e.code, h: `#/${it.kind}/${it.id}`, f: () => playJf(e, e.resume) }); });
  if (now) {
    const n = now.NowPlayingItem, title = n.SeriesName || n.Name, code = n.SeriesName && n.IndexNumber != null ? `S${pad(n.ParentIndexNumber)}E${pad(n.IndexNumber)}` : '';
    cards.unshift(cwCard(title, '', n.RunTimeTicks ? 100 * (now.PlayState.PositionTicks || 0) / n.RunTimeTicks : 0, jfImage(n.Id, n.Type === 'Episode' ? 'Primary' : 'Backdrop', 160), { code, over: 'Playing on ' + now.DeviceName, h: '#/activity/remote', icon: ic('remote', 20), l: 'Open the remote', fh: '#/activity/remote' }));
  }
  const more = all.length > max ? B(esc(st.all ? 'Show less' : `${all.length - max} more`), `${flex} height: 20px; font-size: 13px; font-weight: 600; color: var(--mut)`, { f: () => { st.all = !st.all; } }) : '';
  return `<section style="padding: 4px 48px 24px">${lab(all.length ? 'Continue watching' : 'Playing now', more, 'margin-bottom: 12px')}<div style="display: grid; grid-template-columns: repeat(auto-fill, minmax(max(270px, calc(25% - 18px)), 1fr)); gap: 24px">${cards.join('')}</div></section>`;
}

// ---- the titles
const SIZE = [118, 168, 236];
function visible(kind) {
  const all = (kind === 'movie' ? S.movies : S.shows) || [], v = viewOf(kind), f = st.filter.trim().toLowerCase();
  const watched = (x) => { const j = jfFor(x); return !!j && j.played; };
  const l = all.filter((x) => (v === 'Missing' ? x.missing : v === 'On disk' ? (kind === 'movie' ? x.onDisk : x.have > 0) : v === 'Cam/TS' ? x.low : true) && (!f || x.title.toLowerCase().includes(f)) && (!pref.unwatched || !watched(x)));
  const s = pref[kind + 'Sort'], name = (a, b) => (a.sort < b.sort ? -1 : a.sort > b.sort ? 1 : 0);
  return l.sort(s === 'title' ? name : (a, b) => (b[s] || 0) - (a[s] || 0) || name(a, b));
}
const over = (st2) => `${flex} justify-content: center; pointer-events: auto; ${st2}`;
export function cell(it, o = {}) {
  const sel = st.sel.has(it.key), j = jfFor(it), many = st.on, at = pref.progressOnPosters && j && !j.series && j.resume ? j.percent : 0, own = it.id && !o.plain, may = own || o.pick, flip = flipOf(it.key);
  const big = over('width: 56px; height: 56px; border-radius: 50%; background: var(--accent); color: var(--on)'), skip = ' tabindex="-1"';
  const tickB = may ? B(box(sel), over('position: absolute; left: 10px; top: 10px; width: 28px; height: 28px; border-radius: 9px; background: #0B0B10'), { l: (sel ? 'Unselect ' : 'Select ') + it.title, f: flip, a: skip }) : '';
  const hov = !may ? '' : many ? `<span class="hov show" style="position: absolute; inset: 0; pointer-events: none">${tickB}</span>`
    : !own ? `<span class="hov" style="position: absolute; inset: 0; pointer-events: none">${tickB}</span>` : `<span class="hov" style="position: absolute; inset: 0; border-radius: 12px; background: rgba(11,11,16,0.55); ${flex} justify-content: center; pointer-events: none">${j ? B(play(24), big, { l: 'Play ' + it.title, f: () => playItem(it), a: skip }) : it.missing && can('add') ? B(ic('search', 24), big, { l: 'Search for ' + it.title, f: () => search(it), a: skip }) : ''}${tickB}${B(ic('more', 20), over('position: absolute; right: 8px; bottom: 8px; width: 36px; height: 36px; border-radius: 50%; background: #0B0B10; color: #F4F4F6'), { l: 'More for ' + it.title, f: (e, el) => titleMenu(it, el), a: skip })}</span>`;
  const inner = `<span style="position: relative; display: block; margin-bottom: 8px; border-radius: 12px">${art(it.poster, it.title)}${sel ? '<span style="position: absolute; inset: 0; border-radius: 12px; background: rgba(255,255,255,0.28)"></span>' : ''}${at ? `<span style="position: absolute; left: 8px; right: 8px; bottom: 8px">${bar(at, 4, 'rgba(11,11,16,0.6)')}</span>` : ''}</span>${cut(it.title, 15, 600)}${st2(o.sub || statusOf(it))}`;
  const x = { ...(many && may ? { f: flip } : o.f ? { f: o.f } : { h: `#/${it.kind}/${it.id}` }), l: it.title, a: ` data-cell="${esc(it.key)}"` + (many && may ? ` aria-pressed="${sel}"` : '') + (own ? on('m', (e, el) => titleMenu(it, el)) : '') };
  return `<div class="cell" data-key="${esc(it.key)}">${B(inner, 'width: 100%; min-width: 0; text-align: left; display: flex; flex-direction: column; gap: 4px; border-radius: 12px', x)}<div style="position: absolute; left: 0; right: 0; top: 0; aspect-ratio: 2 / 3; pointer-events: none">${hov}</div></div>`;
}
const gridW = (cells) => `<div style="display: grid; grid-template-columns: repeat(auto-fill, minmax(${SIZE[pref.posterSize]}px, 1fr)); gap: 26px 24px; padding: 0 48px">${cells}</div>`;
export const sec = (s, n) => lab(s, t(n, 13, 500, 'var(--mut)'), 'padding: 0 48px; margin-bottom: 14px');
function listW(kind, l) {
  const s = pref[kind + 'Sort'], by = (k) => () => { pref[kind + 'Sort'] = k; };
  return `<div style="padding: 0 48px">${table('minmax(0, 3fr) 70px minmax(0, 1.5fr) minmax(0, 1.3fr) 90px 90px 84px', [['Title', s === 'title', by('title')], ['Year', s === 'year', by('year')], 'Status', kind === 'movie' ? 'Quality' : 'Seasons', ['Size', s === 'size', by('size')], ['Added', s === 'added', by('added')], ''], l.map((it) => {
    const j = jfFor(it), sel = st.sel.has(it.key), flip = flipOf(it.key);
    const r = [[B(`${st.on ? box(sel) : ''}${thumb(it.poster, it.title, [28, 32, 44][pref.posterSize])}${cut(it.title, 15, 600)}`, `${flex} gap: 14px; min-width: 0; text-align: left`, { ...(st.on ? { f: flip } : { h: `#/${it.kind}/${it.id}` }), a: ` data-cell="${esc(it.key)}"` + on('m', (e, el) => titleMenu(it, el)) })], it.year, [st2(statusOf(it).replace(/^(\d{4}|\d+ seasons?) · /, ''), 14)], kind === 'movie' ? it.quality : it.seasons || '', it.size ? bytes(it.size) : '', it.added ? when(it.added, true) : '',
      [`<span class="act" style="${flex} gap: 2px; margin-left: auto">${j ? icb('playI', 'Play ' + it.title, { g: 18, f: () => playItem(it) }) : can('add') ? icb('search', 'Search for ' + it.title, { g: 18, f: () => search(it) }) : ''}${icb('more', 'More for ' + it.title, { g: 20, f: (e, el) => titleMenu(it, el) })}</span>`]];
    r.key = it.key;
    return r;
  }), { rh: [52, 66, 82][pref.posterSize] })}</div>`;
}

/** Mark a whole movie or show as watched or not. A show that is partly watched can go either way. */
export function watchedRows(x, j) {
  if (!j) return [];
  const seen = !!j.played;
  return [!seen && ['check', 'Mark as watched', () => watchedMany([x], true)], (seen || x.kind === 'show' || j.resume) && ['x', 'Mark as not watched', () => watchedMany([x], false)]];
}
/** The same choices as More on a title's own page. */
export function titleMenu(it, el) {
  menu(el, 320, () => {
    const x = itemOf(it.kind, it.id) || it, j = jfFor(x), film = x.kind === 'movie';
    return rows([
      j && j.playable && j.resume && ['restart', 'Restart', () => playJf(j, false)],
      j && ['tv', 'Play on another device', () => playOnMenu(x, el), { go: 1 }],
      ...watchedRows(x, j),
      can('admin') && ['bookmark', 'Monitored', () => setMonitored(x, !x.monitored), { stay: 1, r: sw(x.monitored, 'Monitored', (v) => setMonitored(x, v)) }],
      can('add') && ['search', film ? 'Search' : 'Search for missing episodes', () => search(x)],
      can('admin') && film && ['list', 'Choose a release', () => { location.hash = '#/releases/movie/' + x.id; }, { go: 1 }],
      can('admin') && film && x.onDisk && ['upgrade', 'Upgrade', () => upgradeAndTell(x)],
      can('admin') && ['sliders', 'Quality and folder', () => editDialog(x), { go: 1 }],
      can('admin') && ['trash', 'Remove', () => removeDialog([x], () => { if (location.hash === `#/${x.kind}/${x.id}`) location.hash = `#/${x.kind}s`; }), { go: 1 }],
      !can('add') && !j && ['info', 'Open details', () => { location.hash = `#/${x.kind}/${x.id}`; }],
    ]);
  }, { align: el.getBoundingClientRect().left > innerWidth / 2 ? 'right' : 'left' });
}
export function removeDialog(items, then) {
  let files = false, never = false;
  const one = items.length === 1 ? items[0] : null, size = items.reduce((n, x) => n + x.size, 0), from = [...new Set(items.map((x) => serverName(x.kind)))].join(' and ');
  dialog(() => ({
    title: one ? `Remove ${one.title}?` : `Remove ${items.length} titles?`, w: 520,
    sub: `${one ? 'It' : 'They'}’ll be removed from ${from}. ` + (files ? 'The files are deleted too.' : 'Files stay on disk, and Jellyfin keeps them.'),
    body: line(null, 'Delete files from disk', size ? bytes(size) + '. This is permanent.' : 'Nothing on disk yet.', sw(files, 'Delete files from disk', (v) => { files = v; }, { dis: !size })) + line(null, 'Don’t add again from lists', '', sw(never, 'Don’t add again from lists', (v) => { never = v; }), { last: 1, min: 56 }),
    foot: grow + cancel() + primary('', 'Remove', { f: async () => { await remove(items, files, never); stop(); close(); if (then) then(); } }),
  }));
}
async function upgradeAll(list) {
  const n = { grabbed: 0, busy: 0, none: 0, failed: 0 };
  for (let i = 0; i < list.length; i++) { st.upgrading = `${i + 1} of ${list.length}`; draw(); try { n[(await upgrade(list[i])).result]++; } catch (e) { n.failed++; } }
  st.upgrading = null;
  const s = [n.grabbed && n.grabbed + ' downloading', n.busy && n.busy + ' already downloading', n.none && n.none + ' with no better release yet', n.failed && n.failed + ' couldn’t be searched'].filter(Boolean).join(', ');
  toast(s[0].toUpperCase() + s.slice(1) + '.');
  draw();
}

// ---- the page
function unreachable(kind) {
  const n = serverName(kind), other = kind === 'movie' ? 'Shows' : 'Movies', fine = !S.err[kind === 'movie' ? 'sonarr' : 'radarr'];
  return `<div style="height: 700px; display: flex; flex-direction: column; justify-content: center; align-items: center; gap: 12px">${h1('Can’t reach ' + n, 26)}<p style="margin: 0 0 14px; font-size: 16px; line-height: 24px; color: var(--sub)">Check your connection, or the address under Settings, Servers.${fine ? ` ${other} still work.` : ''}</p><div style="${flex} gap: 10px">${primary(ic('refresh', 20), 'Try again', { f: () => loadLibrary(kind) })}${can('admin') ? outl(ic('servers', 20), 'Open Servers', { h: '#/settings/servers' }) : ''}</div></div>`;
}
const selectBar = (picked, l) => bulkBar(picked.length, titleActs(picked, stop, { remove: removeDialog, upgrade: upgradeAll }), { done: stop, all: () => l.forEach((x) => st.sel.add(x.key)), none: () => st.sel.clear(), hint: 'Pick some titles' });
function library(kind) {
  const all = kind === 'movie' ? S.movies : S.shows, s = serverOf(kind), film = kind === 'movie';
  if (!linked(s)) return topbar(head(kind)) + `<div style="padding-top: 160px">${empty(serverName(kind) + ' isn’t linked', film ? 'Radarr looks after movies. Link it to see them here.' : 'Sonarr looks after shows. Link it to see them here.', can('admin') ? primary(ic('servers', 20), 'Open Servers', { h: '#/settings/servers' }) : '')}</div>`;
  if (!all || (S.err[s] && !all.length)) return topbar(head(kind)) + (S.err[s] ? unreachable(kind) : loading());
  const v = viewOf(kind);
  if (v === 'Collections' && film) return topbar(head(kind)) + continueRow() + collections();
  const l = visible(kind), top = st.on ? selectBar(all.filter((x) => st.sel.has(x.key)), l) : topbar(head(kind));
  const lowRow = v === 'Cam/TS' ? `<div style="${flex} gap: 20px; padding: 0 48px 20px">${t(plural(l.length, 'cinema recording') + '. Upgrade looks for a proper copy.', 15, 500, 'var(--sub)')}${can('admin') && l.length ? small(st.upgrading ? 'Upgrading ' + st.upgrading : 'Upgrade all', { on: 1, dis: !!st.upgrading, f: () => { upgradeAll(l); } }) : ''}</div>` : '';
  const list = pref.layout === 'list', title = v === 'All' ? (film ? 'All movies' : 'All shows') : v;
  const label2 = lowRow || (list && l.length ? '' : l.length ? sec(title, plural(l.length, film ? 'movie' : 'show')) : '');
  const deps = [kind, S.ver, list, pref.posterSize, pref[kind + 'Sort'], v, st.filter, pref.unwatched, st.on, [...st.sel], pref.progressOnPosters, S.me.role];
  const body = !all.length ? empty('Nothing in the library yet', 'Search for a title at the top to add it.')
    : !l.length ? empty('No matches', '', outl('', 'Show everything', { f: () => { st.filter = ''; pref.unwatched = false; pref[viewKey(kind)] = ['All']; } }))
      : block('titles', deps, () => (list ? listW(kind, l) : gridW(l.map((x) => cell(x)).join(''))));
  return top + (st.on ? '' : continueRow()) + label2 + body + '<div style="height: 48px"></div>';
}

// ---- collections
function collections() {
  const c = use('radarr', 'collection', null, 300000);
  if (!c.data) return c.error ? empty('Radarr didn’t list its collections', c.error.message) : loading();
  const f = st.filter.trim().toLowerCase(), l = c.data.filter((x) => (x.movies || []).length && (!f || x.title.toLowerCase().includes(f))).sort((a, b) => (a.title < b.title ? -1 : 1));
  if (!l.length) return empty('No collections yet', 'Radarr lists a collection once a movie from it is in your library.');
  const have = new Set((S.movies || []).map((m) => m.raw.tmdbId));
  return sec('Collections', plural(l.length, 'collection')) + gridW(l.map((x) => cell({ kind: 'movie', key: 'c' + x.tmdbId, title: x.title, poster: poster(x) }, { plain: 1, sub: `${x.movies.filter((m) => have.has(m.tmdbId)).length} of ${x.movies.length} in your library`, f: () => { location.hash = '#/collection/' + x.tmdbId; } })).join('')) + '<div style="height: 48px"></div>';
}
let adding = ''; // what the button says while a collection is being completed
async function addMissing(c, rest) {
  let n = 0;
  if (adding) return;
  for (const [i, m] of rest.entries()) {
    adding = `Adding ${i + 1} of ${rest.length}`; draw();
    try {
      const full = await radarr.get('movie/lookup/tmdb', { tmdbId: m.raw.tmdbId });
      await radarr.post('movie', { ...full, qualityProfileId: c.qualityProfileId, rootFolderPath: c.rootFolderPath, monitored: true, minimumAvailability: c.minimumAvailability || 'released', addOptions: { searchForMovie: c.searchOnAdd !== false } });
      n++;
    } catch (e) { /* counted below */ }
  }
  adding = '';
  await loadLibrary('movie'); await stale('radarr/collection');
  toast(n === rest.length ? 'Added ' + plural(n, 'movie') : `Added ${n} of ${rest.length}`);
}
export const collectionPage = {
  title: 'Collection', close: stop, esc: () => (st.on ? (stop(), true) : false),
  view: ([id]) => {
    const r = use('radarr', 'collection', null, 300000), c = (r.data || []).find((x) => x.tmdbId === Number(id));
    if (!c) return topbar(backT('Collection')) + (r.error ? empty('Radarr didn’t list its collections', r.error.message) : r.data ? empty('That collection is gone') : loading());
    const own = new Map((S.movies || []).map((m) => [m.raw.tmdbId, m])), mine = c.movies.filter((m) => own.has(m.tmdbId)).map((m) => own.get(m.tmdbId));
    const rest = c.movies.filter((m) => !own.has(m.tmdbId)).map((m) => ({ ...toItem('movie', { ...m, id: 0 }), key: 'n' + m.tmdbId })).sort((a, b) => (a.year || 9999) - (b.year || 9999)), now = new Date().getFullYear();
    const mineOn = mine.filter((x) => st.sel.has(x.key)), restOn = rest.filter((x) => st.sel.has(x.key));
    const top = st.on ? bulkBar(st.sel.size, [can('add') && rest.length && ['plus', restOn.length ? `Add (${restOn.length})` : 'Add', () => addMany(restOn, stop), { dis: !restOn.length }], ...(mineOn.length ? titleActs(mineOn, stop, { remove: removeDialog, upgrade: upgradeAll }) : [])], { done: stop, all: () => [...mine, ...rest].forEach((x) => st.sel.add(x.key)), none: () => st.sel.clear(), hint: 'Pick some movies' }) : topbar(backT(c.title) + selectButton(() => { st.on = true; }));
    return top + `<div style="${flex} gap: 20px; padding: 4px 48px 26px">${can('admin') ? `<span style="display: flex; flex-direction: column; gap: 4px">${t('Follow collection', 15, 600)}${t('Radarr adds new movies in it automatically', 13, 500, 'var(--mut)')}</span>${sw(c.monitored, 'Follow collection', async (v) => { await radarr.put('collection/' + c.id, { ...c, monitored: v }); await stale('radarr/collection'); })}` : ''}${grow}${rest.length && can('admin') ? primary(ic('plus', 20), adding || `Add ${rest.length} missing`, { dis: !!adding, f: () => addMissing(c, rest) }) : ''}</div>`
      + (mine.length ? sec('In your library', `${mine.length} of ${c.movies.length}`) + gridW(mine.map((m) => cell(m)).join('')) + '<div style="height: 34px"></div>' : '')
      + (rest.length ? sec(`Not in your library (${rest.length})`, '') + gridW(rest.map((m) => cell(m, { plain: 1, pick: can('add'), sub: [m.year, !m.year || m.year > now ? 'Not released' : ''].filter(Boolean).join(' · '), f: () => { if (can('add')) addDialog(m); } })).join('')) : '') + '<div style="height: 48px"></div>';
  },
};
const leave = stop;
export const moviesPage = { title: 'Movies', keep: true, view: () => library('movie'), close: leave, esc: () => (st.on ? (stop(), true) : false) };
export const showsPage = { title: 'Shows', keep: true, view: () => library('show'), close: leave, esc: moviesPage.esc };

/** Arrow keys walk the titles; P plays and X selects the one in focus. */
export function libraryKeys(e) {
  const all = [...document.querySelectorAll('[data-cell]')];
  if (!all.length) return false;
  const cur = document.activeElement && document.activeElement.closest('[data-cell]');
  if (/^Arrow/.test(e.key)) {
    if (!cur) {
      if (e.key !== 'ArrowDown' && e.key !== 'ArrowRight') return false;
      (all.find((x) => x.getBoundingClientRect().bottom > 120) || all[0]).focus();
      return true;
    }
    const r = cur.getBoundingClientRect(), cx = r.left + r.width / 2, i = all.indexOf(cur);
    let to = null;
    if (e.key === 'ArrowLeft') to = all[i - 1]; else if (e.key === 'ArrowRight') to = all[i + 1];
    else {
      const dir = e.key === 'ArrowDown' ? 1 : -1;
      let row = null, best = 1e9;
      for (let k = i + dir; k >= 0 && k < all.length; k += dir) {
        const q = all[k].getBoundingClientRect();
        if (Math.abs(q.top - r.top) < 10) continue;
        if (row == null) row = q.top; else if (Math.abs(q.top - row) > 10) break;
        const d = Math.abs(q.left + q.width / 2 - cx);
        if (d < best) { best = d; to = all[k]; }
      }
    }
    if (to) { to.focus({ preventScroll: true }); to.scrollIntoView({ block: 'nearest' }); }
    return true;
  }
  const k = cur && cur.getAttribute('data-cell').split(':'), it = k && itemOf(k[0], k[1]);
  if (!it) return false;
  if (e.key === 'p' || e.key === 'P') { if (jfFor(it)) playItem(it); return true; }
  if ((e.key === 'x' || e.key === 'X') ) { flipOf(it.key)(); draw(); return true; }
  return false;
}
