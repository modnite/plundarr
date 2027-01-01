// Movies and Shows: what you were watching, the posters or the list, and selecting.
import { block, draw, esc, on, plural, bytes, left, toast, close } from './ui.js';
import { phone, upright, turned, seg, cut2, closeB, choose, ic, flex, t, cut, B, sw, box, bar, bb, big, grow, gap, primary, outl, h1, hd, backB, art, thumb, wide, scene, two, lab, line, table, st2, menu, mrow, rows, dialog, val, row, loading, empty, GL } from './kit.js';
import { S, can, linked, jfFor, jfImage, backdrop, epWords, progressOf, statusOf, itemOf, search, setMonitored, upgrade, upgradeAndTell, remove, loadLibrary, refresh, serverOf, serverName, toItem, playingNow, TICKS } from './data.js';
import { use, stale, radarr } from './api.js';
import { pref, zoom } from './prefs.js';
import { topbar, page } from './shell.js';
import { playItem, playJf } from './play.js';
import { editDialog, addDialog, playOnDialog } from './details.js';
import { selectButton, bulkBar, bulkRoom, titleActs, addMany, watchedMany } from './bulk.js';

const st = { on: false, sel: new Set(), upgrading: null };
const stop = () => { st.on = false; st.sel.clear(); };
const flipOf = (key) => () => { st.on = true; if (!st.sel.delete(key)) st.sel.add(key); };

// ---- what is shown, and in which order
const viewKey = (kind) => (kind === 'movie' ? 'movieView' : 'showView');
const OLD = { All: 'all', Missing: 'missing', 'On disk': 'have', Collections: 'collections', 'Cam/TS': 'low', Home: 'home' };
const viewOf = (kind) => { const v = pref[viewKey(kind)][0] || 'home'; return OLD[v] || v; };
const setView = (kind) => (v) => { pref[viewKey(kind)] = [v]; stop(); scrollTo(0, 0); };
const VIEWS = (film) => [['home', 'Home'], ['all', film ? 'All movies' : 'All shows'], ['have', 'On disk'], ['missing', 'Missing'], ['unwatched', 'Unwatched'], ...(film ? [['low', 'Cam and telesync'], ['collections', 'Collections']] : [])].filter((v) => (v[0] !== 'unwatched' || linked('jellyfin')));
const nameOf = (kind) => (VIEWS(kind === 'movie').find((x) => x[0] === viewOf(kind)) || ['', 'Home'])[1];
// Unwatched only: narrows On disk, Missing and Cam copies.
const canNarrow = (kind) => linked('jellyfin') && ['have', 'missing', 'low'].includes(viewOf(kind)), narrowed = (kind) => pref.unwatched && canNarrow(kind);
const NAMES = { low: 'Cam and telesync copies' };
/** What to show, in which order and how, in one sheet on a phone. */
const viewSheet = (kind) => (e, el) => menu(el, 0, () => VIEWS(kind === 'movie').map(([k, n]) => mrow(null, NAMES[k] || n, '', { on: k === viewOf(kind), f: () => setView(kind)(k), a: ` role="menuitemradio" aria-checked="${k === viewOf(kind)}"` })).join('')
  + (canNarrow(kind) ? `<div style="padding: 0 14px">${line(null, 'Unwatched only', '', sw(pref.unwatched, 'Unwatched only', (v) => { pref.unwatched = v; }))}</div>` : '')
  + `<div style="padding: 0 14px">${line(null, 'Order', '', '', { v: (SORTS.find((x) => x[0] === pref[kind + 'Sort']) || SORTS[0])[1], f: (e2, el2) => choose(el2, SORTS, pref[kind + 'Sort'], (v) => { pref[kind + 'Sort'] = v; }, { t: 'Order' }) })}</div>`
  + lab('Show them as', '', 'margin: 8px 0', 14.5) + `<div style="display: flex; gap: 10px">${seg([['grid', 'Posters'], ['list', 'List']], pref.layout === 'list' ? 'list' : 'grid', (v) => { pref.layout = v; }, { l: 'Show them as', x: 'flex: 1' })}${seg([[0, 'S'], [1, 'M'], [2, 'L']], pref.posterSize, (v) => { pref.posterSize = v; }, { l: 'Size', x: 'width: 150px; box-sizing: border-box', p: 6 })}</div>`,
{ t: kind === 'movie' ? 'Which movies?' : 'Which shows?', foot: () => primary('check', 'Done', { f: () => close() }) + outl('refresh', 'Refresh', { f: () => refresh().then(() => { close(); toast('Up to date'); }) }) });
const viewB = (kind) => (phone() ? bb('', nameOf(kind), { after: 'down', p: 12, g: 6, f: viewSheet(kind) }) : val(viewOf(kind), VIEWS(kind === 'movie'), setView(kind), { l: 'Show', w: 280, more: () => (canNarrow(kind) ? `<div style="padding: 0 14px">${line(null, 'Unwatched only', `In “${nameOf(kind)}”`, sw(pref.unwatched, 'Unwatched only', (v) => { pref.unwatched = v; }), { min: 60 })}</div>` : '') }));
const SORTS = [['title', 'A to Z'], ['added', 'Recently added'], ['year', 'Year'], ['rating', 'Rating'], ['size', 'Size on disk']];
const refreshB = () => bb('refresh', 'Refresh', { f: () => refresh().then(() => toast('Up to date')) });
const selectB = (kind) => (((kind === 'movie' ? S.movies : S.shows) || []).length ? selectButton(() => { st.on = true; }) : '');
const tools = (kind) => (phone() ? viewB(kind) + selectB(kind) : viewB(kind) + val(pref[kind + 'Sort'], SORTS, (v) => { pref[kind + 'Sort'] = v; }, { l: 'Order', w: 260 }) + bb('list', pref.layout === 'list' ? 'Posters' : 'List', { f: () => { pref.layout = pref.layout === 'list' ? 'grid' : 'list'; } }) + refreshB() + selectB(kind));

// ---- home: what you were watching and what is new
export const jfWide = (x) => (x.type === 'Episode' && x.image ? jfImage(x.id, 'Primary', 300) : x.backdrop ? jfImage(x.backdrop, 'Backdrop', 300) : x.image ? jfImage(x.id, 'Primary', 300) : null);
function watching(kind) {
  if (!S.matches) return [];
  const out = [];
  ((kind === 'movie' ? S.movies : S.shows) || []).forEach((it) => { const at = progressOf(jfFor(it)); if (at && at.ep) out.push({ it, at }); });
  return out.sort((a, b) => b.at.last - a.at.last);
}
/** What plays on a TV or phone now, with the way to its remote. */
function elsewhere() {
  const now = playingNow();
  if (!now) return '';
  const n = now.NowPlayingItem, rest = n.RunTimeTicks ? left((n.RunTimeTicks - (now.PlayState.PositionTicks || 0)) / TICKS) : '';
  if (phone()) return `<div data-key="now" class="blur" style="${flex} gap: 12px; min-height: 62px; border-radius: 18px; padding: 8px 10px 8px 14px; margin-bottom: 14px; ${GL}">${ic('tv', 22)}<span style="flex: 1; min-width: 0">${two(n.SeriesName || n.Name, `On ${now.DeviceName}${rest ? ' · ' + rest : ''}`, { z: 16.5, z2: 14.5 })}</span>${bb('', 'Remote', { h: '#/activity/remote/' + now.Id })}</div>`;
  return `<div data-key="now" class="blur" style="${flex} gap: 16px; height: 62px; border-radius: 20px; padding: 0 12px 0 20px; margin-bottom: 12px; ${GL}">${ic('tv', 22)}<span style="flex: 1; min-width: 0">${two(`${n.SeriesName || n.Name} is playing on ${now.DeviceName}`, [n.SeriesName ? epWords(n.ParentIndexNumber, n.IndexNumber) : n.ProductionYear, rest].filter(Boolean).join(' · '), { z: 17.5, z2: 15, c: 'var(--lt)' })}</span>${bb('tv', 'Open the remote', { h: '#/activity/remote/' + now.Id })}</div>`;
}
/** A wide picture with a name under it. */
export const card = (src, name, sub, o = {}) => B(`${wide(src, name, 'display: block; width: 100%; aspect-ratio: 267 / 140; border-radius: 14px', o.p ? `<span style="position: absolute; left: 12px; right: 12px; bottom: 9px">${bar(o.p, 5, '#FFFFFF55')}</span>` : '')}${cut(name, 17.5, 500, 'inherit', 'margin-top: 9px')}${cut(sub, 15, 400, 'var(--mut)', 'margin-top: 1px')}`, 'width: 100%; min-width: 0; text-align: left; border-radius: 14px', o);
const cards = (inner, n = 4) => `<div class="cards" style="display: grid; grid-template-columns: repeat(auto-fill, minmax(max(230px, calc(${100 / n}% - 12px)), 1fr)); gap: 22px 12px">${inner}</div>`;
const nextWords = ({ at }) => { const e = at.ep; return e.code ? (e.resume ? `Episode ${e.episode} · ${left(e.length - e.at)}` : e.season > 1 && e.episode === 1 ? epWords(e.season, 1) : 'Next: episode ' + e.episode) : e.resume ? left(e.length - e.at) : 'Next'; };
/** What you're in the middle of: always one row that scrolls sideways, with the next card showing at the edge. */
const SIDE = 48, GAP = 12;
let end = 'start'; // where the row is: at its start, at its end, or between ('')
const leave = () => { stop(); end = 'start'; };
const slide = (d) => (e, el) => { const s = el.parentNode.querySelector('.strip'); s.scrollBy({ left: d * Math.max(260, s.clientWidth * 0.75), behavior: 'smooth' }); };
const arrow = (d, y) => B(ic(d < 0 ? 'back' : 'right', 24, '', '', 2), `position: absolute; ${d < 0 ? 'left' : 'right'}: -${SIDE - 12}px; top: ${y}px; ${flex} justify-content: center; width: 48px; height: 64px; border-radius: 16px; background: #1C1C1FE6; color: #FFFFFF`, { l: d < 0 ? 'Back along the row' : 'Further along the row', f: slide(d), a: ` data-key="arrow${d}"` });
/** A picture with its words on it, for the sideways row of a phone. */
const onPic = (src, name, sub, p, o) => B(`${wide(src, name, 'position: absolute; inset: 0', '<span style="position: absolute; inset: 0; background: linear-gradient(transparent 25%, #000000CC)"></span>')}<span style="position: absolute; left: 16px; right: 16px; bottom: 16px; color: #FFFFFF">${cut(name, 20, 500, 'inherit')}${cut(sub, 15, 400, 'inherit', 'opacity: .92; margin-top: 2px')}</span><span style="position: absolute; left: 0; right: 0; bottom: 0; height: 5px; background: #FFFFFF3A"><span style="display: block; height: 5px; width: ${Math.max(0, Math.min(100, p || 0))}%; background: var(--accent)"></span></span>`, 'position: relative; display: block; width: 100%; height: 162px; border-radius: 20px; overflow: hidden; text-align: left', o);
function resumeCards(l) {
  if (phone()) return `<div data-key="going" class="strip">${l.map((x) => `<div data-key="${esc(x.it.key)}" style="flex: 0 0 ${turned() ? 276 : 288}px; max-width: 86%">${onPic(jfWide(x.at.ep) || backdrop(x.it, 300) || x.it.poster, x.it.title, nextWords(x), x.at.ep.percent, { f: () => playJf(x.at.ep, x.at.ep.resume), l: `Resume ${x.it.title}` })}</div>`).join('')}</div>`;
  const room = document.documentElement.clientWidth / zoom() - 2 * SIDE, w = Math.round(Math.max(230, Math.min(420, (room - 4 * GAP) / 4.35))), more = l.length * (w + GAP) - GAP > room, y = Math.round((w * 140) / 267 / 2 - 32);
  return `<div data-key="going" style="position: relative"><div class="strip">${l.map((x) => `<div data-key="${esc(x.it.key)}" style="flex: 0 0 ${w}px; min-width: 0">${card(jfWide(x.at.ep) || backdrop(x.it, 300) || x.it.poster, x.it.title, nextWords(x), { p: x.at.ep.percent, h: `#/${x.it.kind}/${x.it.id}`, f: () => playJf(x.at.ep, x.at.ep.resume), l: `Resume ${x.it.title}`, a: on('m', (e, el) => titleMenu(x.it, el)) })}</div>`).join('')}</div>${more && end !== 'start' ? arrow(-1, y) : ''}${more && end !== 'end' ? arrow(1, y) : ''}</div>`;
}
addEventListener('scroll', (e) => {
  const s = e.target;
  if (!s.classList || !s.classList.contains('strip')) return;
  const now = s.scrollLeft < 8 ? 'start' : s.scrollLeft + s.clientWidth > s.scrollWidth - 8 ? 'end' : '';
  if (now !== end) { end = now; draw(); }
}, true);
let sized = 0;
addEventListener('resize', () => { clearTimeout(sized); sized = setTimeout(() => { if (document.querySelector('.strip')) draw(); }, 120); });
const newest = (all) => all.slice().sort((a, b) => b.added - a.added || (a.sort < b.sort ? -1 : 1));
function home(kind, all) {
  if (phone()) {
    const going = watching(kind), fresh = newest(all).slice(0, 24);
    return page(hd(kind === 'movie' ? 'Movies' : 'Shows', tools(kind)) + elsewhere() + (going.length ? lab('Continue watching', '', 'margin: 0 0 10px', 16.5) + resumeCards(going) : '')
      + lab('Recently added', '', `margin: ${going.length ? 20 : 0}px 0 10px`, 16.5) + `<div data-key="fresh" class="strip">${fresh.map((x) => `<div data-key="n${esc(x.key)}" style="flex: 0 0 142px">${cell(x)}</div>`).join('')}</div>`);
  }
  const film = kind === 'movie', going = watching(kind), first = film && going[0], tail = viewB(kind) + (first ? '' : refreshB()) + selectB(kind);
  const recent = newest(first ? all.filter((x) => x !== first.it) : all).slice(0, film ? 24 : 18), grid = gridW(recent.map((x) => cell(x)).join(''));
  if (first) {
    const { it, at } = first, r = it.raw, e = at.ep;
    return topbarOn(scene(backdrop(it), 'max(540px, 42vw)', 'linear-gradient(90deg, var(--veil), transparent 48%), linear-gradient(color-mix(in srgb, var(--veil) 60%, transparent), transparent 24%), linear-gradient(transparent 34%, color-mix(in srgb, var(--veil) 80%, transparent) 60%, var(--veil))'),
      elsewhere() + `<section data-key="hero" style="margin-top: ${playingNow() ? 8 : -6}px">${t('Continue watching', 15.5, 500, 'var(--lt)')}<a href="#/movie/${it.id}" style="display: block; width: fit-content; color: inherit; text-decoration: none; border-radius: 10px">${titleH(it.title, 46)}</a><div style="font-size: 16.5px; color: var(--sub); margin-bottom: 14px">${esc([it.year, (r.genres || [])[0], left(e.length - e.at)].filter(Boolean).join(' · '))}</div>${row(big('play', 'Resume', { on: 1, s: 50, z: 17.5, x: 'min-width: 158px', f: () => playJf(e, true) }) + big('refresh', 'Start over', { s: 50, z: 17, x: 'min-width: 158px', f: () => playJf(e, false) }), 'gap: 12px')}</section>`
      + lab('Recently added', tail, 'margin: 24px 0 10px', 17) + grid + (going.length > 1 ? lab('Also continue watching', '', 'margin: 26px 0 12px', 19) + resumeCards(going.slice(1)) : ''));
  }
  return page(elsewhere() + (going.length ? hd('Continue watching', tail) + resumeCards(going) + lab('Recently added', '', 'margin: 16px 0 10px', 19) : hd('Recently added', tail)) + grid);
}
/** The name of a title in large letters. */
export const titleH = (s, z, x = '') => `<h1 style="margin: 0; font-size: ${z}px; line-height: 1.2; font-weight: 400; letter-spacing: ${-z / 40}px; overflow-wrap: anywhere; ${x}">${esc(s)}</h1>`;
/** A page with a large picture behind its top. */
export const topbarOn = (art1, body, x = '', o = {}) => `<div data-key="scened" style="position: relative">${art1}<div>${topbar()}<main class="pg${o.alone && upright() ? ' alone' : ''}" style="${x}">${body}</main></div></div>`;

// ---- the titles
const SIZE = [116, 145, 196];
function visible(kind) {
  const all = (kind === 'movie' ? S.movies : S.shows) || [], v = viewOf(kind), watched = (x) => { const j = jfFor(x); return !!j && j.played; };
  const l = all.filter((x) => (v === 'missing' ? x.missing : v === 'have' ? (kind === 'movie' ? x.onDisk : x.have > 0) : v === 'low' ? x.low : v === 'unwatched' ? (kind === 'movie' ? x.onDisk : x.have > 0) && !watched(x) : true) && (!narrowed(kind) || !watched(x)));
  const s = pref[kind + 'Sort'], name = (a, b) => (a.sort < b.sort ? -1 : a.sort > b.sort ? 1 : 0);
  return l.sort(s === 'title' ? name : (a, b) => (b[s] || 0) - (a[s] || 0) || name(a, b));
}
const st2w = (it) => statusOf(it).replace(/^\*/, '');
const mark = (on1) => `<span aria-hidden="true" style="width: 32px; height: 32px; border-radius: 50%; ${flex} justify-content: center; ${on1 ? 'background: var(--accent); color: var(--on)' : 'background: #000000AA; color: #FFFFFF'}">${on1 ? ic('check', 19, '', '', 2.2) : ''}</span>`;
export function cell(it, o = {}) {
  const sel = st.sel.has(it.key), j = jfFor(it), many = st.on, at = j && !j.series && j.resume ? j.percent : 0, own = it.id && !o.plain, may = own || o.pick, flip = flipOf(it.key), skip = ' tabindex="-1"';
  const act = own && !many ? (j ? ['play', 'Play', () => playItem(it)] : it.missing && can('add') ? ['search', 'Search', () => search(it)] : null) : null;
  const tickB = may ? B(mark(sel), 'position: absolute; right: 8px; top: 8px; border-radius: 50%; pointer-events: auto', { l: (sel ? 'Unselect ' : 'Select ') + it.title, f: flip, a: skip }) : '';
  const hov = !may ? '' : `<span class="hov${many ? ' show' : ''}" style="position: absolute; inset: 0; border-radius: 12px; pointer-events: none; ${many ? '' : 'background: #00000077'}">${tickB}${act ? `<span style="position: absolute; left: 8px; right: 8px; bottom: 8px; pointer-events: auto">${primary(act[0], act[1], { s: 44, is: 20, g: 10, x: 'width: 100%', l: `${act[1]} ${it.title}`, f: act[2], a: skip })}</span>` : ''}</span>`;
  const inner = `<span style="position: relative; display: block">${art(it.poster, it.title)}${at ? `<span style="position: absolute; left: 8px; right: 8px; bottom: 8px">${bar(at, 4, '#FFFFFF55')}</span>` : ''}</span>${cut(it.title, 16, 500, 'inherit', 'margin-top: 9px')}<span style="display: block; margin-top: 1px">${st2(o.sub || statusOf(it))}</span>`;
  const x = { ...(many && may ? { f: flip } : o.f ? { f: o.f } : { h: `#/${it.kind}/${it.id}` }), l: it.title, a: ` data-cell="${esc(it.key)}"` + (many && may ? ` aria-pressed="${sel}"` : '') + (own ? on('m', (e, el) => titleMenu(it, el)) : '') };
  return `<div class="cell" data-key="${esc(it.key)}">${B(inner, 'width: 100%; min-width: 0; text-align: left; display: block; border-radius: 12px', x)}<div style="position: absolute; left: 0; right: 0; top: 0; aspect-ratio: 2 / 3; pointer-events: none">${hov}</div></div>`;
}
const PSIZE = [94, 142, 240], TSIZE = [92, 118, 150];
const gridW = (cells) => `<div style="display: grid; grid-template-columns: repeat(auto-fill, minmax(${phone() ? `min(100%, ${(turned() ? TSIZE : PSIZE)[pref.posterSize]}px)` : SIZE[pref.posterSize] + 'px'}, 1fr)); gap: ${phone() ? '18px 10px' : '18px 14px'}">${cells}</div>`;
function listW(kind, l) {
  if (phone()) {
    const w = [46, 60, 72][pref.posterSize];
    return `<div style="display: grid; grid-template-columns: repeat(${turned() ? 2 : 1}, minmax(0, 1fr)); gap: 0 14px">${l.map((it) => { const sel = st.sel.has(it.key), j = jfFor(it); return `<div data-key="${esc(it.key)}" class="row" style="${flex} min-height: ${Math.round(w * 1.5) + 12}px">${B(thumb(it.poster, it.title, w) + two(it.title, st2w(it), { z: 18, z2: 15, c: statusOf(it)[0] === '*' ? 'var(--fg)' : 'var(--mut)' }) + (st.on ? grow + box(sel) : ''), `${flex} gap: 14px; flex: 1; min-width: 0; text-align: left; border-radius: 10px`, { ...(st.on ? { f: flipOf(it.key), a: ` aria-pressed="${sel}"` } : { h: `#/${it.kind}/${it.id}` }), l: it.title })}</div>`; }).join('')}</div>`;
  }
  const s = pref[kind + 'Sort'], by = (k) => () => { pref[kind + 'Sort'] = k; };
  return table('minmax(0, 430fr) minmax(0, 200fr) minmax(0, 190fr) 90px 110px 120px', [['Name', s === 'title', by('title')], 'Status', kind === 'movie' ? 'Quality' : 'Seasons', ['Year', s === 'year', by('year')], ['Size', s === 'size', by('size')], ''], l.map((it) => {
    const j = jfFor(it), sel = st.sel.has(it.key), flip = flipOf(it.key);
    const r = [[B(`${thumb(it.poster, it.title, [36, 44, 56][pref.posterSize])}${cut(it.title, 17, 500)}`, `${flex} gap: 16px; min-width: 0; text-align: left; border-radius: 10px`, { ...(st.on ? { f: flip } : { h: `#/${it.kind}/${it.id}` }), a: ` data-cell="${esc(it.key)}"` + on('m', (e, el) => titleMenu(it, el)) })], statusOf(it).replace(/^\*/, ''), kind === 'movie' ? it.quality || 'Not yet' : it.seasons || '–', it.year, it.size ? bytes(it.size) : '0 GB',
      [`<span style="margin-left: auto">${st.on ? B(box(sel), 'border-radius: 8px', { l: 'Select ' + it.title, f: flip, a: ` role="checkbox" aria-checked="${sel}"` }) : j ? bb('play', 'Play', { s: 40, l: 'Play ' + it.title, f: () => playItem(it) }) : it.missing && can('add') ? bb('search', 'Search', { s: 40, l: 'Search for ' + it.title, f: () => search(it) }) : ''}</span>`]];
    r.key = it.key;
    return r;
  }), { rh: [62, 74, 92][pref.posterSize] });
}

/** Mark a whole movie or show as watched or not. A show that is partly watched can go either way. */
export function watchedRows(x, j) {
  if (!j) return [];
  const seen = !!j.played;
  return [!seen && ['eye', 'Mark as watched', () => watchedMany([x], true)], (seen || x.kind === 'show' || j.resume) && ['x', 'Mark as not watched', () => watchedMany([x], false)]];
}
/** A right click on a title: a shortcut to what its own page shows as buttons. */
export function titleMenu(it, el) {
  menu(el, 320, () => {
    const x = itemOf(it.kind, it.id) || it, j = jfFor(x), film = x.kind === 'movie';
    return rows([
      j && j.playable && j.resume && ['refresh', 'Start over', () => playJf(j, false)],
      j && ['tv', 'Another device', () => playOnDialog(x)],
      ...watchedRows(x, j),
      can('admin') && [x.monitored ? 'markf' : 'bookmark', 'Monitored', () => setMonitored(x, !x.monitored), { stay: 1, r: sw(x.monitored, 'Monitored', (v) => setMonitored(x, v)) }],
      can('add') && ['search', film ? 'Search' : 'Search for missing episodes', () => search(x)],
      can('admin') && film && ['list', 'Choose a release', () => { location.hash = '#/releases/movie/' + x.id; }, {}],
      can('admin') && film && x.onDisk && ['upgrade', 'Upgrade', () => upgradeAndTell(x)],
      can('admin') && ['film', 'Quality and folder', () => editDialog(x), {}],
      can('admin') && ['trash', 'Remove', () => removeDialog([x], () => { if (location.hash === `#/${x.kind}/${x.id}`) location.hash = `#/${x.kind}s`; }), {}],
      !can('add') && !j && ['info', 'Open details', () => { location.hash = `#/${x.kind}/${x.id}`; }],
    ]);
  }, { align: el.getBoundingClientRect().left > innerWidth / 2 ? 'right' : 'left' });
}
export function removeDialog(items, then) {
  let files = false, never = false;
  const one = items.length === 1 ? items[0] : null, size = items.reduce((n, x) => n + x.size, 0), kind = items.every((x) => x.kind === 'movie') ? 'movie' : items.every((x) => x.kind === 'show') ? 'show' : 'title';
  dialog(() => ({
    title: one ? (phone() ? `Remove ${one.title}?` : `Remove this ${kind}?`) : `Remove ${items.length} ${kind}s?`,
    sub: one ? `${phone() ? 'It' : one.title} leaves your library. ${kind === 'show' ? 'The files stay' : 'The file stays'} on the disk unless you turn this on.` : 'They leave your library. The files stay on the disk unless you turn this on.',
    body: line(null, one && kind === 'movie' ? 'Delete the file too' : 'Delete the files too', size ? bytes(size) + ', gone for good' : 'Nothing on the disk yet', sw(files, 'Delete the files too', (v) => { files = v; }, { dis: !size }), { min: 66 }) + line(null, one ? 'Keep it off my lists' : 'Keep them off my lists', one ? 'Lists won’t add it again' : 'Lists won’t add them again', sw(never, 'Keep off my lists', (v) => { never = v; }), { min: 66 }),
    foot: primary('', one ? 'Keep it' : 'Keep them', { f: () => close() }) + outl('trash', 'Remove', { f: async () => { await remove(items, files, never); stop(); close(); if (then) then(); } }),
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
const wall = (g, s, sub, r) => page(`<div style="padding-top: 52px">${empty(s, sub, r, g)}</div>`);
export function unreachable(kind) {
  const n = serverName(kind), fine = !S.err[kind === 'movie' ? 'sonarr' : 'radarr'];
  return wall('servers', `Can’t reach your ${kind}s`, `${n} isn’t answering.${fine ? ' Everything else still works.' : ''}`, bb('refresh', 'Try again', { on: 1, f: () => loadLibrary(kind) }) + (can('admin') ? bb('servers', 'Servers', { h: '#/settings/servers' }) : ''));
}
const selectBar = (picked, l) => bulkBar(picked.length, titleActs(picked, stop, { remove: removeDialog, upgrade: upgradeAll }), { done: stop, all: () => l.forEach((x) => st.sel.add(x.key)), none: () => st.sel.clear(), hint: 'Choose some titles' });
function library(kind) {
  const all = kind === 'movie' ? S.movies : S.shows, s = serverOf(kind), film = kind === 'movie';
  if (!linked(s)) return wall('servers', serverName(kind) + ' isn’t linked', film ? 'Radarr looks after movies. Link it to see them here.' : 'Sonarr looks after shows. Link it to see them here.', can('admin') ? bb('servers', 'Servers', { on: 1, h: '#/settings/servers' }) : '');
  if (!all || (S.err[s] && !all.length)) return S.err[s] ? unreachable(kind) : page(loading());
  if (!all.length) return wall(film ? 'film' : 'tv', 'Nothing here yet', phone() ? 'Open Search, type a name, then press Add.' : 'Type a name in the box at the top, then press Add.', can('admin') ? bb('folder', 'Files I already have', { h: '#/files' }) : '');
  const v = viewOf(kind);
  if (v === 'collections' && film && !st.on) return collections();
  if (v === 'home' && !st.on) return home(kind, all);
  const l = v === 'home' || v === 'collections' ? newest(all) : visible(kind), list = pref.layout === 'list' && v !== 'home';
  const lowB = v === 'low' && can('admin') && l.length ? bb('upgrade', st.upgrading ? 'Upgrading ' + st.upgrading : 'Upgrade all', { dis: !!st.upgrading, f: () => { upgradeAll(l); } }) : '';
  const deps = [kind, S.ver, list, pref.posterSize, pref[kind + 'Sort'], v, pref.unwatched, st.on, [...st.sel], S.me.role];
  const body = !l.length ? empty(narrowed(kind) ? 'None left to watch here' : v === 'missing' ? 'Nothing is missing' : v === 'unwatched' ? 'You’ve watched everything' : v === 'low' ? 'No cam or telesync copies' : 'Nothing here', '', bb('', film ? 'All movies' : 'All shows', { f: () => setView(kind)('all') }))
    : block('titles', deps, () => (list ? listW(kind, l) : gridW(l.map((x) => cell(x)).join(''))));
  if (st.on) return selectBar(all.filter((x) => st.sel.has(x.key)), l) + `<main class="pg0">${body}${bulkRoom()}</main>`;
  if (phone()) return page(hd(film ? 'Movies' : 'Shows', tools(kind)) + elsewhere() + (lowB ? `<div style="margin-bottom: 14px">${lowB}</div>` : '') + body);
  return page(hd(nameOf(kind) + (narrowed(kind) ? ', unwatched' : ''), lowB + tools(kind)) + body);
}

// ---- collections
const fanOf = (c) => { const i = (c.images || []).find((x) => x.coverType === 'fanart') || (c.images || [])[0], u = i && (i.remoteUrl || i.url); return u ? u.replace(/(image\.tmdb\.org\/t\/p\/)(original|w\d+)\//, '$1w780/') : null; };
/** The wide picture of a collection: its own, or that of a movie in it you have. */
const colArt = (c, h) => { const m = (S.movies || []).find((x) => (c.movies || []).some((y) => y.tmdbId === x.raw.tmdbId)); return (m && backdrop(m, h)) || fanOf(c); };
function collections() {
  const c = use('radarr', 'collection', null, 300000), top = hd(phone() ? 'Movies' : 'Collections', viewB('movie') + (phone() ? '' : refreshB()));
  if (!c.data) return page(top + (c.error ? empty('Radarr didn’t list its collections', c.error.message) : loading()));
  const l = c.data.filter((x) => (x.movies || []).length).sort((a, b) => (a.title < b.title ? -1 : 1)), have = new Set((S.movies || []).map((m) => m.raw.tmdbId));
  if (!l.length) return page(top + empty('No collections yet', 'Radarr lists a collection once a movie from it is in your library.'));
  return page(top + cards(l.map((x) => card(colArt(x, 300), x.title.replace(/ Collection$/, ''), `${x.movies.filter((m) => have.has(m.tmdbId)).length} of ${x.movies.length} in your library`, { h: '#/collection/' + x.tmdbId })).join('')));
}
let adding = ''; // what the button says while a collection is being completed
async function addMissing(c, rest) {
  let n = 0, why = '';
  if (adding) return;
  for (const [i, m] of rest.entries()) {
    adding = `Adding ${i + 1} of ${rest.length}`; draw();
    try {
      const full = await radarr.get('movie/lookup/tmdb', { tmdbId: m.raw.tmdbId });
      await radarr.post('movie', { ...full, qualityProfileId: c.qualityProfileId, rootFolderPath: c.rootFolderPath, monitored: true, minimumAvailability: c.minimumAvailability || 'released', addOptions: { searchForMovie: c.searchOnAdd !== false } });
      n++;
    } catch (e) { if (e.code === 429) { why = ' ' + e.message; break; } }
  }
  adding = '';
  await loadLibrary('movie'); await stale('radarr/collection');
  toast(n === rest.length ? 'Added ' + plural(n, 'movie') : `Added ${n} of ${rest.length}.${why}`);
}
const follow = (c) => sw(c.monitored, 'Follow collection', async (v) => { await radarr.put('collection/' + c.id, { ...c, monitored: v }); await stale('radarr/collection'); });
const collectionPhone = (c, name, mine, rest, backTo, body, h) => topbarOn(scene(colArt(c, 900), upright() ? '330px' : '100%', phoneVeil(), '60% 10%'),
  `${backTo}${h(name, 36, `margin-top: ${upright() ? 100 : 20}px`)}<div style="font-size: 16px; color: var(--lt); margin: 2px 0 14px">${mine.length} of ${c.movies.length} in your library</div>${rest.length && can('admin') ? `<div class="acts2">${big('plus', adding || (rest.length === 1 ? 'Add the missing one' : `Add the ${rest.length} missing`), { on: 1, dis: !!adding, f: () => addMissing(c, rest) })}</div>` : ''}${can('admin') ? line(null, 'Follow collection', 'New ones are added by themselves', follow(c), { min: 72 }) : ''}<div style="margin: 6px 0 16px">${selectButton(() => { st.on = true; })}</div>${body}`, '', { alone: 1 });
/** What darkens the picture of a phone's page: downwards when upright, from the left when turned. */
export const phoneVeil = () => (upright() ? 'linear-gradient(#00000066, transparent 30%, var(--veil))' : 'linear-gradient(90deg, var(--veil), color-mix(in srgb, var(--veil) 50%, transparent) 45%, transparent), linear-gradient(transparent 40%, color-mix(in srgb, var(--veil) 65%, transparent))');
export const collectionPage = {
  title: 'Collection', close: stop, esc: () => (st.on ? (stop(), true) : false),
  view: ([id]) => {
    const r = use('radarr', 'collection', null, 300000), c = (r.data || []).find((x) => x.tmdbId === Number(id)), backTo = row(backB('Collections'));
    if (!c) return page(backTo + (r.error ? empty('Radarr didn’t list its collections', r.error.message) : r.data ? empty('That collection is gone') : loading()));
    const own = new Map((S.movies || []).map((m) => [m.raw.tmdbId, m])), mine = c.movies.filter((m) => own.has(m.tmdbId)).map((m) => own.get(m.tmdbId));
    const rest = c.movies.filter((m) => !own.has(m.tmdbId)).map((m) => ({ ...toItem('movie', { ...m, id: 0 }), key: 'n' + m.tmdbId })).sort((a, b) => (a.year || 9999) - (b.year || 9999)), now = new Date().getFullYear();
    const mineOn = mine.filter((x) => st.sel.has(x.key)), restOn = rest.filter((x) => st.sel.has(x.key)), name = c.title.replace(/ Collection$/, '');
    const restCells = rest.map((m) => cell(m, { plain: 1, pick: can('add'), sub: !m.year || m.year > now ? 'Not released' : String(m.year), f: () => { if (can('add')) addDialog(m); } })).join(''), group = (s, inner, n) => `<section style="${phone() ? 'width: 100%' : ''}; flex: ${n} 1 ${Math.min(n, 6) * 145 + 14 * (Math.min(n, 6) - 1)}px; max-width: ${n * 196 + 14 * (n - 1)}px; min-width: 145px">${lab(s, '', 'margin-bottom: 12px')}${inner}</section>`;
    const body = `<div style="display: flex; flex-wrap: wrap; gap: 26px 50px; align-items: flex-start">${mine.length ? group('In your library', gridW(mine.map((m) => cell(m)).join('')), mine.length) : ''}${rest.length ? group('Not in your library', gridW(restCells), rest.length) : ''}</div>`;
    if (st.on) return bulkBar(st.sel.size, [can('add') && rest.length && ['plus', 'Add', () => addMany(restOn, stop), { dis: !restOn.length }], ...(mineOn.length ? titleActs(mineOn, stop, { remove: removeDialog, upgrade: upgradeAll }) : [])], { done: stop, all: () => [...mine, ...rest].forEach((x) => st.sel.add(x.key)), none: () => st.sel.clear(), hint: 'Choose some movies' }) + `<main class="pg0">${body}${bulkRoom()}</main>`;
    if (phone()) return collectionPhone(c, name, mine, rest, backTo, body, titleH);
    return topbarOn(scene(colArt(c, 900), 'max(420px, 35vw)', 'linear-gradient(90deg, var(--veil), transparent 50%), linear-gradient(transparent 40%, var(--veil))', '50% 10%'),
      `<div style="margin-top: 18px">${backTo}${titleH(name, 52, 'margin-top: 26px')}<div style="font-size: 17px; color: var(--lt); margin: 4px 0 18px">${mine.length} of ${c.movies.length} in your library</div>${row((rest.length && can('admin') ? big('plus', adding || (rest.length === 1 ? 'Add the missing one' : `Add the ${rest.length} missing`), { on: 1, dis: !!adding, f: () => addMissing(c, rest) }) : '') + (can('admin') ? row(t('Follow collection', 16.5, 500) + sw(c.monitored, 'Follow collection', async (v) => { await radarr.put('collection/' + c.id, { ...c, monitored: v }); await stale('radarr/collection'); }), `gap: 14px; margin-left: ${rest.length ? 12 : 0}px; height: 54px`) : '') + grow + selectButton(() => { st.on = true; }), 'gap: 12px')}</div><div style="height: 40px"></div>${body}`);
  },
};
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
