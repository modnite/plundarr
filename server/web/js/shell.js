// The bar at the top of every page, and where you are in the app.
import { draw, esc, on, closeAll, layers, close, flush } from './ui.js';
import { ic, flex, B, grow, icb, key } from './kit.js';
import { S } from './data.js';

export const find = { q: '' };
let typed = () => {};
export const onType = (fn) => { typed = fn; };
export function setFind(q) { find.q = q; typed(q); }

const attention = () => S.queue.filter((x) => x.phase !== 'imported').length;
const tab = (inner, active, h, pads) => B(inner, `${flex} gap: 9px; height: 44px; padding: ${pads}; ${active ? 'box-shadow: inset 0 -3px 0 var(--fg)' : 'color: var(--mut)'}; font-size: 15px; font-weight: ${active ? 700 : 600}; flex-shrink: 0`, { h, a: active ? ' aria-current="page"' : '' });
export function topbar(left, o = {}) {
  const n = attention();
  return `<header style="${flex} gap: 14px; height: 88px; padding: 0 48px"><div style="${flex} gap: 14px; min-width: 0">${left}</div>${grow}<label style="width: clamp(150px, calc(100vw - 775px), 360px); height: 44px; box-sizing: border-box; padding: 0 12px 0 16px; border-radius: 10px; border: 1px solid transparent; background: var(--btn); color: var(--mut); ${flex} gap: 10px; flex-shrink: 0">${ic('search', 20)}<input id="find" type="text" autocomplete="off" spellcheck="false" aria-label="Search or add" placeholder="Search or add" value="${esc(find.q)}"${on('i', (e, el) => { setFind(el.value); if (!location.hash.startsWith('#/search')) location.hash = '#/search'; draw(); })}${on('k', () => { typed(find.q, true); if (find.q && !location.hash.startsWith('#/search')) location.hash = '#/search'; })} style="flex-grow: 1; min-width: 0; width: 100%; border: 0; outline: 0; background: none; color: var(--fg); font-size: 15px">${find.q ? icb('x', 'Clear', { s: 28, g: 16, f: () => { setFind(''); document.getElementById('find').focus(); } }) : key('/')}</label>${tab(`${ic('activity', 20)}<span>Activity</span>${n ? `<span style="min-width: 22px; height: 22px; box-sizing: border-box; padding: 0 5px; border-radius: 11px; background: var(--accent); color: var(--on); font-size: 13px; font-weight: 700; line-height: 22px; text-align: center">${n > 99 ? '99+' : n}</span>` : ''}`, o.on === 'activity', '#/activity', n ? '0 12px 0 16px' : '0 18px 0 16px')}${tab(`${ic('sliders', 20)}<span>Settings</span>`, o.on === 'settings', '#/settings', '0 18px 0 16px')}</header>`;
}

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
