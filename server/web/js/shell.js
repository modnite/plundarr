// The line at the top of every page, and where you are in the app.
import { draw, esc, on, closeAll, layers, close, flush } from './ui.js';
import { flex, B, ic, grow, findBox, phone, upright } from './kit.js';
import { S } from './data.js';

export const find = { q: '' };
let typed = () => {};
export const onType = (fn) => { typed = fn; };
export function setFind(q) { find.q = q; typed(q); }

export const waitingNow = () => S.queue.filter((x) => x.phase !== 'imported').length;
const PART = { movies: 'movies', movie: 'movies', collection: 'movies', shows: 'shows', show: 'shows', activity: 'activity', settings: 'settings', files: 'settings' };
/** Movies, Shows, Activity and Settings, and the box to search or add. */
export function topbar() {
  if (phone()) return '';
  const n = waitingNow(), at = now.name === 'releases' ? (now.args[0] === 'movie' ? 'movies' : 'shows') : PART[now.name];
  const word = (k, s, x = '') => B(esc(s) + x, `display: inline-flex; align-items: center; gap: 6px; height: 44px; font-size: 18px; font-weight: ${at === k ? 600 : 500}; color: ${at === k ? 'var(--fg)' : 'var(--nav)'}; white-space: nowrap; flex-shrink: 0`, { h: '#/' + k, a: at === k ? ' aria-current="page"' : '' });
  const search = findBox(find.q, (q) => { setFind(q); if (q && !location.hash.startsWith('#/search')) location.hash = '#/search'; }, 'Search or add', { id: 'find', first: false, x: 'width: 300px', enter: () => { typed(find.q, true); if (find.q && !location.hash.startsWith('#/search')) location.hash = '#/search'; } });
  return `<header data-key="nav" style="${flex} gap: 34px; height: 44px; padding: 22px 48px 0"><nav aria-label="Plundarr" style="${flex} gap: 34px">${word('movies', 'Movies')}${word('shows', 'Shows')}${word('activity', 'Activity', n ? ` <b style="color: var(--pink); font-weight: 600">${n > 99 ? '99+' : n}</b>` : '')}${word('settings', 'Settings')}</nav>${grow}${search}</header>`;
}
/** A page under that line. */
export const page = (body, x = '') => topbar() + `<main data-key="body" class="pg${x === 'alone' ? ' alone' : ''}" style="${x === 'alone' ? '' : x}">${body}</main>`;
/** The same five on a phone: along the bottom, or down the left side when it is turned. Pages with their own Back button go without it upright. */
const ALONE = ['movie', 'releases', 'collection'];
export function dock(html = '') {
  if (!phone() || now.name === 'play' || (upright() && (ALONE.includes(now.name) || (now.name === 'activity' && now.args[0] === 'remote' && now.args[1]))) || (upright() && html.startsWith('<header data-key="picking"'))) return '';
  const n = waitingNow(), at = now.name === 'search' ? 'search' : now.name === 'releases' ? (now.args[0] === 'movie' ? 'movies' : 'shows') : PART[now.name] || 'movies';
  const item = (k, g, s) => B(`<span style="position: relative; display: flex">${ic(g, 23, '', '', at === k ? 2 : 1.6)}${k === 'activity' && n ? `<b class="dot">${n > 99 ? '99+' : n}</b>` : ''}</span><span>${s}</span>`, `color: ${at === k ? 'var(--fg)' : 'var(--mut)'}; font-weight: ${at === k ? 600 : 500}`, { h: '#/' + k, a: at === k ? ' aria-current="page"' : '', l: k === 'activity' && n ? `${s}, ${n} downloading` : '' });
  return `<nav data-key="dock" class="dock" aria-label="Plundarr">${item('movies', 'film', 'Movies')}${item('shows', 'tv', 'Shows')}${item('activity', 'activity', 'Activity')}${item('search', 'search', 'Search')}${item('settings', 'sliders', 'Settings')}</nav>`;
}
/** The box to search and add, on a page of its own on a phone. */
export const searchBox = () => findBox(find.q, (q) => setFind(q), 'Search or add', { id: 'find', first: false, s: 52, enter: () => { typed(find.q, true); document.activeElement.blur(); } });

// ---- addresses: #/name/arg/arg
const routes = {};
export const route = (name, page) => { routes[name] = page; };
let now = { name: '', args: [], page: null };
export const where = () => now;
const spots = new Map();
export function parse() { const p = (location.hash.replace(/^#\/?/, '') || 'movies').split('/').map(decodeURIComponent); return { name: p[0], args: p.slice(1) }; }

let count = 0;
function enter(e) {
  // Each step in the app is numbered, so Back knows whether there is a page of ours to go to.
  if (!history.state || history.state.n == null) history.replaceState({ n: count++ }, '');
  else if (e) count = history.state.n + 1;
  const to = parse(), page = routes[to.name] || routes.movies, old = now;
  const goingBack = history.state.n < (old.n == null ? -1 : old.n);
  if (old.page) spots.set(old.at, scrollY);
  closeAll();
  if (old.page && old.page !== page && old.page.close) old.page.close(old.args);
  now = { ...to, page, at: location.hash, n: history.state.n };
  if (to.name !== 'search') find.q = '';
  document.title = (page.title ? (typeof page.title === 'function' ? page.title(to.args) : page.title) + ' · ' : '') + 'Plundarr';
  if (page.open) page.open(to.args, old);
  flush();
  scrollTo(0, goingBack || page.keep ? spots.get(now.at) || 0 : 0);
  if (old.page && !document.activeElement.matches('input')) { const h = document.querySelector('#app h1'); if (h) { h.tabIndex = -1; h.style.outline = '0'; h.focus({ preventScroll: true }); } }
}
export function startRouter() {
  history.scrollRestoration = 'manual';
  addEventListener('hashchange', enter);
  enter();
}
/** Goes somewhere without leaving the present page in the history. */
export function replace(hash) { history.replaceState(history.state, '', hash); enter(); }

/** Escape: what is on top closes first, then the page may use it, then it goes back. */
export function escape(fallback) {
  if (layers.length) { close(); return; }
  if (now.page && now.page.esc && now.page.esc()) { draw(); return; }
  if (document.activeElement && document.activeElement.matches('input')) { document.activeElement.blur(); return; }
  if (now.name === 'movies' || now.name === 'shows') return;
  if (history.state && history.state.n > 0) history.back(); else location.hash = fallback || '#/movies';
}
