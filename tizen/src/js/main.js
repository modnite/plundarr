// Plundarr for Samsung TVs: a menu across the top, the libraries, full-screen title pages and a built-in Jellyfin player.
import './compat.js';
import { store } from './store.js';
import { data, onData, offData, loadAll } from './data.js';
import { KEY, move, focus, preferred, topScope, registerTvKeys } from './nav.js';
import { h, clear, label, toast, fadeLong } from './ui.js';
import { apply } from './look.js';
import { welcome, settingsPage } from './setup.js';
import { APP_VERSION } from './jellyfin.js';
import { safeAddress } from './safe.js';
import { checkOwn } from './own.js';
import { shell, here, syncBar, stopPicking } from './shell.js';
import { renderLibrary } from './library.js';
import { renderSearch } from './search.js';
import { renderActivity, startQueueBadge, drawBadge } from './activity.js';

// The pages, each a word in the menu across the top.
const SECTIONS = [
  { id: 'movies', label: 'Movies', needs: 'RADARR' },
  { id: 'shows', label: 'Shows', needs: 'SONARR' },
  { id: 'activity', label: 'Activity' },
  { id: 'search', label: 'Search' },
  { id: 'settings', label: 'Settings' },
];

const root = document.getElementById('app');

/** Takes the opening screen away: with the library there, after four seconds, or at once when a key is pressed. */
function opened() {
  const boot = document.getElementById('boot');
  if (!boot) return;
  const off = () => { clearTimeout(limit); offData(look); window.removeEventListener('keydown', off, true); boot.remove(); };
  const look = () => {
    const waits = shell.up && (shell.section === 'movies' ? !data.movies && !data.movieError : shell.section === 'shows' && !data.shows && !data.showError);
    if (!waits) raf(() => raf(off));
  };
  const limit = setTimeout(off, 4000);
  window.addEventListener('keydown', off, true);
  onData(look);
  look();
}
let clockTimer = 0;

function start() {
  apply();
  registerTvKeys();
  document.addEventListener('keydown', onKey);
  store.onChange(() => { if (!store.servers.length) showWelcome(); });
  if (!store.servers.length) showWelcome();
  else openMain();
  opened();
  updateNotice();
  setTimeout(() => safeAddress(), 8000);
  checkOwn().then((changed) => { if (changed) { if (shell.up) loadAll(); else openMain(); } });
  setInterval(() => safeAddress(), 3600000);
}

// A brief "Plundarr updated to X" the first time the app opens after an update was installed.
// Installs from before 1.0.10 kept no version, so a set-up app with none stored counts as updated.
function updateNotice() {
  const SEEN = 'plundarr.lastVersion';
  let last = null;
  try { last = localStorage.getItem(SEEN); localStorage.setItem(SEEN, APP_VERSION); } catch (e) { return; }
  if (last === APP_VERSION || (!last && !store.servers.length)) return;
  setTimeout(() => toast('Plundarr updated to ' + APP_VERSION), 800);
}

function showWelcome() {
  shell.up = false; shell.views = {};
  document.querySelectorAll('.layer, .page').forEach((l) => l.remove());
  clear(root).appendChild(welcome(() => openMain()));
  setTimeout(() => focus(preferred(topScope())), 0);
}

export function openMain() {
  clear(root);
  shell.section = startSection();
  shell.top = h('header', { class: 'topbar' });
  shell.content = h('section', { class: 'content' });
  shell.main = h('div', { class: 'main scope' }, shell.content, shell.top);
  shell.views = {}; shell.up = true; shell.show = show;
  root.appendChild(shell.main);
  buildTop();
  show(shell.section, true);
  loadAll();
  startQueueBadge();
}

/** The app opens on the libraries: Movies, or Shows when there's no Radarr. */
function startSection() {
  if (data.clients.RADARR || store.server('RADARR')) return 'movies';
  if (data.clients.SONARR || store.server('SONARR')) return 'shows';
  return 'activity';
}

/** The top of every page: Movies, Shows, Activity with its count, Search, Settings and the time. */
function buildTop() {
  clear(shell.top);
  const menu = h('nav', { class: 'menu' });
  SECTIONS.forEach((s) => {
    if (s.needs && !(data.clients[s.needs] || store.server(s.needs))) return;
    const w = h('div', { class: 'tword f' + (s.id === shell.section ? ' on' : ''), tabindex: '-1', dataset: { id: s.id } }, label(s.label), s.id === 'activity' ? h('b', { style: 'display:none' }) : null);
    w.addEventListener('click', () => {
      show(s.id, false);
      // Search starts typing straight away: the TV keyboard has its own microphone for saying the title.
      if (s.id === 'search') shell.views.search._type(); else enterContent();
    });
    if (s.id === 'activity') shell.act = w;
    menu.appendChild(w);
  });
  const time = h('span', { class: 'tclock' });
  menu.appendChild(h('div', { class: 'grow' })); menu.appendChild(time);
  const tick = () => { time.textContent = new Date().toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }); };
  clearInterval(clockTimer); clockTimer = setInterval(tick, 5000); tick();
  shell.selbar = h('div', { class: 'selbar' });
  shell.top.appendChild(menu); shell.top.appendChild(shell.selbar);
  shell.menu = menu;
  drawBadge();
}

function enterContent() {
  const v = here(), was = v && v._last;
  const target = (was && document.body.contains(was) && was.offsetParent && was) || (v && ((v._enter && v._enter()) || preferred(v)));
  if (target) focus(target);
}

function show(id, takeFocus) {
  const was = here();
  if (was && was._picks && was._picks.on) stopPicking(was);
  shell.section = id;
  Array.prototype.forEach.call(shell.menu.querySelectorAll('.tword'), (w) => w.classList.toggle('on', w.dataset.id === id));
  Object.keys(shell.views).forEach((k) => { shell.views[k].style.display = k === id ? '' : 'none'; });
  let v = shell.views[id];
  if (!v) {
    v = h('div', { class: 'view view-' + id });
    v.addEventListener('focusin', (e) => { v._last = e.target; });
    shell.views[id] = v;
    shell.content.appendChild(v);
    renderers[id](v);
  } else { if (v._refresh) v._refresh(); fadeLong(v); }   // the text size may have changed meanwhile
  syncBar();
  if (takeFocus) setTimeout(enterContent, 0);
}

function renderSettings(v) {
  const now = () => [data.movieError, data.showError, store.servers.length].join('|');
  let sig = '';
  const page = settingsPage(v, () => { buildTop(); loadAll(); });
  const draw = () => { sig = now(); page.draw(); };
  v._refresh = draw;
  v._enter = page.enter;
  v._back = page.back;
  onData(() => { if (shell.views.settings === v && shell.section === 'settings' && sig !== now()) draw(); });
  draw();
}

const renderers = {
  movies: renderLibrary('RADARR'),
  shows: renderLibrary('SONARR'),
  search: renderSearch,
  activity: renderActivity,
  settings: renderSettings,
};

// ---------- Keys ----------

let moveBusy = false;
const raf = window.requestAnimationFrame ? window.requestAnimationFrame.bind(window) : (f) => setTimeout(f, 16);

function onKey(e) {
  shell.lastKeyAt = Date.now();
  const k = e.keyCode;
  const scope = topScope();
  // The player handles its own keys.
  if (scope._keys && scope._keys(e) === true) { e.preventDefault(); return; }
  if (k === KEY.LEFT || k === KEY.RIGHT || k === KEY.UP || k === KEY.DOWN) {
    e.preventDefault();
    const dir = k === KEY.LEFT ? 'left' : k === KEY.RIGHT ? 'right' : k === KEY.UP ? 'up' : 'down';
    // A held key repeats faster than a slow TV can draw: skip repeats until the last move has been drawn, so the focus
    // doesn't keep running after the key is let go.
    if (e.repeat && moveBusy) return;
    moveBusy = true;
    raf(() => { moveBusy = false; });
    // Down from the menu lands on the page, where you last were in it, not on whatever is right below.
    const a = document.activeElement;
    if (dir === 'down' && a && a.closest && a.closest('.menu')) enterContent();
    else move(dir);
    return;
  }
  if (k === KEY.ENTER) {
    const a = document.activeElement;
    if (a && a.classList.contains('f')) { e.preventDefault(); a.click(); }
    return;
  }
  if (k === KEY.BACK || k === KEY.ESC || (k === KEY.BACKSPACE && !/INPUT|TEXTAREA/.test((document.activeElement || {}).tagName))) {
    e.preventDefault();
    back();
  }
}

function back() {
  const scope = topScope();
  if (scope._back) { scope._back(); return; }
  if (!shell.up) { exitApp(); return; }
  const v = here();
  if (v && v._back && v._back()) return;
  const home = startSection();
  if (shell.section !== home) { show(home, true); return; }
  // On the home library the first Back goes up to the menu, the next one leaves.
  if (!shell.top.contains(document.activeElement)) {
    const w = shell.top.querySelector('.tword.on') || preferred(shell.top);
    if (w) { focus(w); return; }
  }
  exitApp();
}

/** Says goodbye for as long as the TV takes to close the app; where it doesn't close, how to leave. */
function exitApp() {
  const layer = h('div', { class: 'layer leaving' }, h('div', null, h('h2', { text: 'Leaving Plundarr?' }), h('p', { text: 'Press Exit or Home on the remote.' })));
  try { tizen.application.getCurrentApplication().exit(); } catch (e) { document.body.appendChild(layer); setTimeout(() => layer.remove(), 4000); }
}

window.addEventListener('load', start);
