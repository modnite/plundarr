// Where the app starts: sign-in or setup first, then the pages and the keyboard.
import { draw, drawn, setView, layers, esc } from './ui.js';
import { onSignedOut, own, forget } from './api.js';
import { S, start, refresh, linked } from './data.js';
import { route, startRouter, where, escape, dock } from './shell.js';
import { moviesPage, showsPage, collectionPage, libraryKeys } from './library.js';
import { movieView, showView, releasesPage } from './details.js';
import { searchPage } from './search.js';
import { signIn, gate } from './signin.js';
import { shortcuts } from './shortcuts.js';
import { startNotify } from './notify.js';
import { havePage } from './have.js';
import { listen } from './sync.js';

const pages = { movies: moviesPage, shows: showsPage, collection: collectionPage, movie: movieView, show: showView, releases: releasesPage, search: searchPage, files: havePage };
Object.keys(pages).forEach((k) => route(k, pages[k]));
const later = { activity: () => import('./activity.js').then((m) => m.activityPage), play: () => import('./player.js').then((m) => m.playerPage), settings: () => import('./settings.js').then((m) => m.settingsPage) };
let ready = false;

const layered = (html) => html + layers.map((l, i) => l.view(i)).join('');
function view() {
  if (!ready) return '';
  const g = gate();
  if (g) return `<div data-key="gate">${layered(g)}</div>`;
  const w = where();
  if (!w.page) return '';
  let body;
  try { body = w.page.view(w.args); } catch (e) { console.error(e); body = `<div class="pg" style="font-size: 16px">This page couldn’t be shown: ${esc(e.message)}</div>`; }
  return `<div data-key="${w.name === 'play' ? 'play' : 'page'}">${body}</div>${dock(body)}` + layers.map((l, i) => l.view(i)).join('');
}

/** Loads everything for the person who just signed in and opens the page in the address. */
export async function enter() {
  forget();
  start();
  startNotify();
  refresh();
  await Promise.all(Object.keys(later).map(async (k) => route(k, await later[k]())));
  startRouter();
  if (linked('jellyfin')) listen();
  draw();
}
onSignedOut(async () => {
  if (!S.me || S.me.setup) return;
  // The library servers may refuse for another reason, so ask Plundarr itself first.
  const me = await own.get('me', null, { open: true }).catch((e) => e);
  if (me && me.code === 401) { S.me = null; signIn('Sign in again to continue.'); draw(); }
});

// The page behind a dialog stays where it is.
document.addEventListener('wheel', (e) => { if (layers.some((l) => l.dialog) && !(e.target.closest && e.target.closest('[data-layer]'))) e.preventDefault(); }, { passive: false });
document.addEventListener('keydown', (e) => {
  if (e.defaultPrevented || e.ctrlKey || e.metaKey || e.altKey) return;
  const typing = e.target.matches && e.target.matches('input:not([type=range]),textarea,select');
  if (e.key === 'Escape') { if (where().page && !gate()) { escape(); e.preventDefault(); } return; }
  if (typing || gate() || !where().page) return;
  const page = where().page;
  if (!layers.length && page.keys && page.keys(e)) { e.preventDefault(); return; }
  if (layers.length || where().name === 'play') { if (e.key === '?' && where().name !== 'play') return; if (layers.length) return; }
  if ((where().name === 'movies' || where().name === 'shows' || where().name === 'collection') && libraryKeys(e)) { e.preventDefault(); return; }
  const to = { m: '#/movies', s: '#/shows', a: '#/activity', ',': '#/settings' }[e.key.toLowerCase()];
  if (e.key === '/') { const f = document.getElementById('find'); if (f) { f.focus(); f.select(); e.preventDefault(); } } else if (e.key === '?') { shortcuts(); e.preventDefault(); } else if (to && where().name !== 'play') { location.hash = to; e.preventDefault(); }
});

(async () => {
  setView(view);
  const st = await own.get('state', null, { open: true }).catch((e) => ({ error: e.message }));
  ready = true;
  if (st.user && !st.setup) { S.me = st; await enter(); own.get('me').then((m) => { S.me = m; draw(); }).catch(() => {}); } else signIn('', st);
  draw();
  opened();
})();

/** Takes the opening screen away: with the library there if that is where it opens, and at once when someone touches it. */
function opened() {
  const boot = document.getElementById('boot'), until = Date.now() + 4000, off = () => { boot.remove(); ['pointerdown', 'keydown', 'wheel'].forEach((k) => removeEventListener(k, off, true)); };
  ['pointerdown', 'keydown', 'wheel'].forEach((k) => addEventListener(k, off, true));
  const look = () => {
    if (!boot.isConnected) return;
    const p = gate() ? '' : where().name, waits = p === 'movies' ? !S.movies && !S.err.radarr && linked('radarr') : p === 'shows' ? !S.shows && !S.err.sonarr && linked('sonarr') : false;
    if (waits && Date.now() < until) { setTimeout(look, 30); return; }
    drawn(() => requestAnimationFrame(off));
  };
  look();
}
