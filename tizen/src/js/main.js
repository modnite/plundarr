// Plundarr for Samsung TVs: a menu across the top, the library grid, full-screen details and a built-in Jellyfin player.
import { onItsWay as downloads } from './arriving.js';
import './compat.js';
import { store } from './store.js';
import { data, onData, offData, loadAll, reloadLibrary, reloadMatches, jfFor, allTitles } from './data.js';
import { KEY, move, focus, preferred, topScope, registerTvKeys } from './nav.js';
import { h, clear, icon, button, setLabel, poster, bar, panel, prow, leftText, spinner, field, toast } from './ui.js';
import { lowQuality, sizedImageUrl, formatBytes } from './arr.js';
import { openDetails, page } from './details.js';
import { welcome, settingsPage } from './setup.js';
import { APP_VERSION } from './jellyfin.js';
import { addMany, collectionPanel } from './manage.js';
import { Picks, tickMark, fillBar, titleActs, queueActs } from './bulk.js';

// The pages, each a word in the menu across the top.
const SECTIONS = [
  { id: 'search', label: 'Search' },
  { id: 'movies', label: 'Movies', needs: 'RADARR' },
  { id: 'shows', label: 'Shows', needs: 'SONARR' },
  { id: 'activity', label: 'Activity' },
  { id: 'settings', label: 'Settings' },
];

const root = document.getElementById('app');
let section = 'movies';
let shell = null;           // { main, top, content, views: {} }
let clockTimer = 0;

function start() {
  registerTvKeys();
  document.addEventListener('keydown', onKey);
  store.onChange(() => { if (!store.servers.length) showWelcome(); });
  if (!store.servers.length) showWelcome();
  else openMain();
  updateNotice();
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
  shell = null;
  document.querySelectorAll('.layer, .page').forEach((l) => l.remove());
  clear(root).appendChild(welcome(() => openMain()));
  setTimeout(() => focus(preferred(topScope())), 0);
}

export function openMain() {
  clear(root);
  section = startSection();
  const top = h('header', { class: 'topbar' });
  const content = h('section', { class: 'content' });
  const main = h('div', { class: 'main scope' }, top, content);
  root.appendChild(main);
  shell = { main, top, content, views: {} };
  buildTop();
  show(section, true);
  loadAll();
  startQueueBadge();
}

/** The app opens on the libraries: Movies, or Shows when there's no Radarr. */
function startSection() {
  if (data.clients.RADARR || store.server('RADARR')) return 'movies';
  if (data.clients.SONARR || store.server('SONARR')) return 'shows';
  return 'activity';
}

/**
 * The top of every page, as on Android TV: the menu (Movies, Shows, Activity with its count, Search, Settings and
 * the time), and under it a second row with the page's own buttons.
 */
function buildTop() {
  clear(shell.top);
  const menu = h('nav', { class: 'menu' });
  ['movies', 'shows', 'activity', 'search', 'settings'].map((id) => SECTIONS.filter((s) => s.id === id)[0]).forEach((s) => {
    if (s.needs && !(data.clients[s.needs] || store.server(s.needs))) return;
    const w = h('div', { class: 'tword f', tabindex: '-1', dataset: { id: s.id } }, s.id === 'search' ? icon('search') : null, h('span', { class: 'label', text: s.label }));
    w.addEventListener('click', () => {
      show(s.id, false);
      // Search starts typing straight away: the TV keyboard has its own microphone for saying the title.
      const fld = s.id === 'search' && shell.views.search.querySelector('.field');
      if (fld) { focus(fld); fld.click(); }
    });
    if (s.id === 'activity') shell.act = w;
    menu.appendChild(w);
  });
  const time = h('span', { class: 'tclock' });
  menu.appendChild(h('div', { class: 'grow' })); menu.appendChild(time);
  const tick = () => { time.textContent = new Date().toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }); };
  clearInterval(clockTimer); clockTimer = setInterval(tick, 5000); tick();
  // Which titles the library shows; it opens a panel.
  const view = button('All movies', () => { const v = shell.views[section]; if (v && v._openView) v._openView(); }, { cls: 'viewbtn' });
  view.appendChild(icon('down'));
  const again = button('Refresh', () => { const v = shell.views.activity; if (v && v._again) v._again(); }, { icon: 'refresh' });
  const stamp = h('span', { class: 'qstamp' });
  // Starts picking several titles or downloads. It stays in sight, with its name on it.
  const pick = button('Select', () => { const v = shell.views[section]; if (v && v._select) v._select(); }, { icon: 'check', cls: 'pick' });
  // In a library Select stands at the right end (see .pick.end), in Activity it comes first.
  const tools = h('div', { class: 'tools' }, view, pick, again, stamp, h('div', { class: 'grow' }));
  shell.selbar = h('div', { class: 'selbar' });
  [shell.selbar, menu, tools].forEach((x) => shell.top.appendChild(x));
  shell.menu = menu; shell.tools = tools; shell.view = view; shell.pick = pick; shell.again = again; shell.stamp = stamp;
  syncTop();
  drawBadge();
}

function syncTop() {
  const lib = section === 'movies' || section === 'shows', activity = section === 'activity';
  shell.tools.style.display = lib || activity ? '' : 'none';
  shell.main.classList.toggle('tooled', lib || activity);
  shell.view.style.display = lib ? '' : 'none';
  shell.again.style.display = shell.stamp.style.display = activity ? '' : 'none';
  shell.pick.classList.toggle('end', lib);
  syncView();
  syncBar();
  Array.prototype.forEach.call(shell.menu.querySelectorAll('.tword'), (w) => w.classList.toggle('on', w.dataset.id === section));
}

function syncView() {
  const v = shell && shell.views[section];
  if (shell) setLabel(shell.view, v && v._viewLabel ? v._viewLabel() : section === 'shows' ? 'All shows' : 'All movies');
}

/** While picking, the menu and the row under it make way for what can be done with the picked ones. */
function syncBar() {
  const v = shell && shell.views[section];
  if (!shell) return;
  const picking = !!(v && v._picks && v._picks.on);
  shell.top.classList.toggle('selecting', picking);
  const can = !!(v && v._canSelect && v._canSelect()), wasOn = document.activeElement === shell.pick;
  shell.pick.style.display = can ? '' : 'none';
  if (!can && wasOn) focus(preferred(shell.top));
  if (picking) v._fillBar(shell.selbar); else clear(shell.selbar);
}

/** Leaves picking and puts the remote back on the Select button, or on [el] when it is still there. */
function stopPicking(v) {
  const inBar = shell.selbar.contains(document.activeElement);
  v._picks.stop();
  v._redraw();
  syncBar();
  if (inBar || !document.activeElement || document.activeElement === document.body) focus(v._pickButton || (shell.pick.style.display === 'none' ? preferred(shell.top) : shell.pick));
}

/** Back while picking: first up to the buttons, then out. */
function backFromPicking(v) {
  if (!v._picks || !v._picks.on) return false;
  if (shell.selbar.contains(document.activeElement)) stopPicking(v); else focus(preferred(shell.selbar));
  return true;
}

function enterContent() {
  const v = shell.views[section];
  const target = (v && v._last && document.body.contains(v._last) && v._last) || (v && (v.querySelector('.f[data-autofocus], .rcard.f, .poster.f, .qrow.f, .srow.f') || preferred(v)));
  if (target) focus(target);
}

function show(id, takeFocus) {
  const was = shell.views[section];
  if (was && was._picks && was._picks.on) stopPicking(was);
  section = id;
  syncTop();
  Object.keys(shell.views).forEach((k) => { shell.views[k].style.display = k === id ? '' : 'none'; });
  let v = shell.views[id];
  if (!v) {
    v = h('div', { class: 'view view-' + id });
    v.addEventListener('focusin', (e) => { v._last = e.target; });
    shell.views[id] = v;
    shell.content.appendChild(v);
    renderers[id](v);
    syncTop();
  } else if (v._refresh) {
    v._refresh();
  }
  if (takeFocus) setTimeout(() => enterContent(), 0);
}

// ---------- Shared ----------

function withProgress(item) {
  if (item.group) return item;
  const jf = jfFor(item);
  return jf && jf.progress ? Object.assign({}, item, { progress: jf.progress }) : item;
}

// ---------- Movies / Shows ----------
// Same layout as the Android TV app: "Continue watching" and "Recently added" rows when they have something,
// then every title in a six-column grid with its title and status under each poster. The View button beside the
// page title picks which titles. The row you move onto settles at the top of the list.

const PER_ROW = 6;            // posters across, like the Android TV app

// What the View panel offers; the same names as the phone's.
const FILTERS = [
  { id: 'all', label: 'All' }, { id: 'have', label: 'On disk' }, { id: 'missing', label: 'Missing' },
  { id: 'low', label: 'Cam/TS' }, { id: 'collections', label: 'Collections' },
];

function filtersFor(service, list) {
  return FILTERS.filter((f) => (f.id === 'low' ? service === 'RADARR' && list.some((it) => lowQuality(it))
    : f.id === 'collections' ? service === 'RADARR' : true));
}

function shelvesFor(service, list, filter, unwatched, picking) {
  const out = [];
  let title, grid, lead = null;
  // Something missing that Jellyfin doesn't know hasn't been watched either.
  const az = (l) => (unwatched ? l.filter((it) => { const jf = jfFor(it); return jf ? !jf.played : it.missing; }) : l.slice()).sort(byTitle);
  if (filter === 'missing') { title = 'Missing'; grid = az(list.filter((it) => it.missing)); }
  else if (filter === 'have') { title = 'On disk'; grid = az(list.filter((it) => !it.missing)); }
  else if (filter === 'low') { const low = list.filter((it) => lowQuality(it)); title = 'Cam and telesync copies'; grid = az(low); if (low.length) lead = upgradeAllButton(low); }
  else if (filter === 'collections') { title = 'Collections'; grid = collectionEntries(list); }
  else if (unwatched) { title = 'Unwatched'; grid = az(list); }
  else {
    if (data.matches && !picking) {
      const resume = list.filter((it) => data.matches.inProgress(jfFor(it)))
        .sort((a, b) => data.matches.lastWatched(jfFor(b)) - data.matches.lastWatched(jfFor(a)));
      if (resume.length) out.push({ title: 'Continue watching', items: resume.slice(0, 30), key: 'resume' });
    }
    const recent = list.slice().sort((a, b) => ((b.raw.added || '') > (a.raw.added || '') ? 1 : (b.raw.added || '') < (a.raw.added || '') ? -1 : 0)).slice(0, 30);
    if (recent.length && !picking) out.push({ title: 'Recently added', items: recent, key: 'recent' });
    title = 'All ' + (service === 'RADARR' ? 'movies' : 'shows');
    grid = az(list);
  }
  if (!grid.length) { out.push({ title: 'Nothing here.', items: [], key: 'empty' }); return out; }
  for (let i = 0; i < grid.length; i += PER_ROW) {
    out.push({ title: i === 0 ? title + ' · ' + grid.length : null, items: grid.slice(i, i + PER_ROW), key: 'all' + i, grid: true, lead: i === 0 ? lead : null });
  }
  return out;
}

/** "Upgrade all" beside the Cam/TS heading: upgrades each in turn, then says how it went. */
function upgradeAllButton(items) {
  let busy = false;
  const b = button('Upgrade all', () => {
    const client = data.clients.RADARR;
    if (busy || !client) return;
    busy = true;
    client.upgradeAll(items, (n, total) => setLabel(b, 'Upgrading ' + n + ' of ' + total)).then((msg) => toast(msg), (e) => toast(e.message))
      .then(() => { busy = false; setLabel(b, 'Upgrade all'); });
  }, { icon: 'upgrade', cls: 'small' });
  return b;
}

function sortTitle(it) { return it.title.toLowerCase().replace(/^the /, ''); }
function byTitle(a, b) { return sortTitle(a) < sortTitle(b) ? -1 : sortTitle(a) > sortTitle(b) ? 1 : 0; }

/** Gives the posters of rows near [row] their pictures; the rest wait, so a big library opens fast. */
function loadImagesNear(rows, row) {
  const all = rows.children;
  const at = Math.max(0, Array.prototype.indexOf.call(all, row));
  for (let i = Math.max(0, at - 2); i < Math.min(all.length, at + 4); i++) {
    if (all[i]._loaded) continue;
    all[i]._loaded = true;
    Array.prototype.forEach.call(all[i].querySelectorAll('img[data-src]'), (img) => { img.src = img.dataset.src; img.removeAttribute('data-src'); });
  }
}

// Where each title's status line is on screen, so a download's progress can be written into it.
const statusLines = {};        // item key -> [element]
let percent = {};              // item key -> how far its download is

function posterStatus(it) {
  if (percent[it.key] != null) return { text: 'Downloading ' + percent[it.key] + '%', hot: true };
  // With the year in front, "21/24 episodes" doesn't fit under a poster.
  return { text: [it.group || / episodes$/.test(it.status || '') ? null : it.year, it.status].filter(Boolean).join(' · ') };
}

function setPercent(service, entries) {
  const next = {};
  Object.keys(percent).forEach((k) => { if (k.indexOf(service) !== 0) next[k] = percent[k]; });
  entries.forEach((e) => { if (e.phase === 'downloading' && e.itemId) { const k = service + ':' + e.itemId; next[k] = Math.max(next[k] || 0, Math.round(e.progress * 100)); } });
  const touched = Object.keys(Object.assign({}, percent, next)).filter((k) => percent[k] !== next[k]);
  percent = next; downloads.percent = next;
  if (service === 'SONARR') {
    downloads.episodes = {};
    entries.forEach((e) => { if (e.phase === 'downloading' && e.episodeId) downloads.episodes[e.episodeId] = Math.round(e.progress * 100); });
  }
  touched.forEach((k) => (statusLines[k] || []).forEach((l) => {
    const st = posterStatus(l._item);
    l.textContent = st.text; l.classList.toggle('hot', !!st.hot);
  }));
}

/** "Continue watching": the picture, the title with its episode, how much is left, and the bar. */
function resumeCard(it, onOpen) {
  const now = data.matches.current(jfFor(it));
  const label = now && now.type === 'Episode' ? now.label : '';
  const pic = h('span', { class: 'rpic' });
  const src = label && now.hasPrimary ? data.jf.imageUrl(now.id, 250) : it.fanart ? sizedImageUrl(it.fanart, 342) : it.poster;
  if (src) pic.style.backgroundImage = 'url("' + src + '")';
  const c = h('div', { class: 'rcard f', tabindex: '-1' }, pic, h('span', { class: 'rtext' },
    h('div', { class: 'rtitle', text: [it.title, label].filter(Boolean).join(' ') }),
    h('div', { class: 'rleft', text: leftText(now) || 'Next episode' }),
    now && now.canResume && now.progress ? bar(now.progress) : null));
  c.addEventListener('click', () => onOpen(it));
  c._item = it;
  return c;
}

/** The list of rows of a library page (flat: no backdrop); the libraries and a collection share it. */
function libFrame(v) {
  v.classList.add('lib');
  const rows = h('div', { class: 'librows' });
  const scroller = h('div', { class: 'rows', dataset: { snapTop: '0' } }, rows);
  v.appendChild(scroller);
  const onPosterFocus = (it, box) => { loadImagesNear(rows, box.closest('[data-row]')); };
  return { rows, scroller, onPosterFocus };
}

/** Puts [shelves] into the frame's rows. Returns the poster now showing [had] (from shelf [hadShelf]), if any. */
function fillShelves(f, shelves, onOpen, had, hadShelf, picks) {
  let refocus = null;
  shelves.forEach((sh) => {
    const row = h('div', { class: 'row' + (sh.grid ? ' gridrow' : '') });
    sh.items.forEach((it) => {
      let c, box;
      if (sh.key === 'resume') c = box = resumeCard(it, onOpen);
      else {
        c = poster(withProgress(it), () => onOpen(it), f.onPosterFocus, { lazy: true, status: posterStatus(it) });
        box = c.firstChild;
        box._item = it;
        if (picks) { box.appendChild(tickMark()); box.classList.toggle('picked', picks.has(it.key)); }
        c.lastChild._item = it;
        (statusLines[it.key] = (statusLines[it.key] || []).filter((l) => document.body.contains(l))).push(c.lastChild);
      }
      if (had && it.key === had.key && sh.key === hadShelf) refocus = box;
      row.appendChild(c);
    });
    const head = sh.title ? (sh.lead ? h('div', { class: 'shead' }, h('h3', { text: sh.title }), sh.lead) : h('h3', { text: sh.title })) : null;
    f.rows.appendChild(h('div', { class: 'shelf' + (sh.grid && sh.title == null ? ' cont' : ''), dataset: { row: sh.key } }, head, sh.items.length ? row : null));
  });
  loadImagesNear(f.rows, f.rows.firstChild);
  return refocus;
}

function renderLibrary(service) {
  return (v) => {
    let lastVersion = -1;
    let filter = 'all', unwatched = false;
    const picks = v._picks = new Picks();
    const everything = service === 'RADARR' ? 'All movies' : 'All shows';
    const f = libFrame(v);
    const rows = f.rows, scroller = f.scroller;
    // Above the rows, so it stays in sight while they scroll under the remote.
    const note = h('div', { class: 'jfnote' });
    v.appendChild(note);

    const draw = () => {
      if (lastVersion === data.version) return;
      lastVersion = data.version;
      const list = service === 'RADARR' ? data.movies : data.shows;
      const err = service === 'RADARR' ? data.movieError : data.showError;
      // Keep the remote on the same title when the rows are rebuilt.
      const had = document.activeElement && v.contains(document.activeElement) && document.activeElement._item;
      const hadShelf = had && document.activeElement.closest('[data-row]').dataset.row;
      note.textContent = (!data.matches && data.matchesError) || '';
      v.classList.toggle('noted', !!note.textContent);
      clear(rows);
      scroller._gscrollTop = null; scroller.scrollTop = 0;
      if (!list) { rows.appendChild(spinner()); return; }
      if (err) rows.appendChild(h('div', { class: 'empty', text: err }));
      if (!list.length) {
        if (!err) rows.appendChild(h('div', { class: 'empty', text: 'Nothing in your ' + (service === 'RADARR' ? 'Radarr' : 'Sonarr') + ' library yet. Use Search to add some.' }));
        return;
      }
      if (!filtersFor(service, list).some((x) => x.id === filter)) filter = 'all';
      if (!data.jf) unwatched = false;
      syncView();
      const refocus = fillShelves(f, shelvesFor(service, list, filter, unwatched, picks.on), (it) => (picks.on ? flip(it) : it.group ? openCollection(it.group) : openDetails(it)), had, hadShelf, picks.on ? picks : null);
      syncBar();
      // Until a key is pressed the remote belongs on the first card, also when Continue watching arrives later.
      if (refocus && lastKeyAt) { focus(refocus); return; }
      // On first open the posters arrive after the app has started: land on the first one.
      const a = document.activeElement;
      if (section === (service === 'RADARR' ? 'movies' : 'shows') && (!a || a === document.body || v.contains(a))) {
        const first = rows.querySelector('.rcard.f, .poster.f');
        if (first) focus(first);
      }
    };
    v._refresh = draw;
    // ---- picking several titles
    const all = () => (service === 'RADARR' ? data.movies : data.shows) || [];
    const shown = () => { const out = []; shelvesFor(service, all(), filter, unwatched, true).forEach((sh) => sh.items.forEach((it) => out.push(it))); return out; };
    const mark = () => { Array.prototype.forEach.call(rows.querySelectorAll('.poster.f'), (b) => b.classList.toggle('picked', picks.has(b._item.key))); syncBar(); };
    const flip = (it) => { picks.toggle(it.key); mark(); };
    v._redraw = () => { lastVersion = -1; draw(); };
    v._canSelect = () => all().length > 0 && filter !== 'collections';
    v._select = () => { picks.on = true; v._redraw(); const p = rows.querySelector('.poster.f'); if (p) focus(p); };
    v._back = () => backFromPicking(v);
    v._fillBar = (box) => {
      const items = all().filter((it) => picks.has(it.key)), list = shown();
      fillBar(box, items.length, titleActs(items, service, () => stopPicking(v)), {
        hint: 'Press OK to pick', done: () => stopPicking(v), allOn: items.length > 0 && items.length === list.length,
        all: () => { picks.set(list.map((it) => it.key)); mark(); }, none: () => { picks.set([]); mark(); },
      });
    };
    v._viewLabel = () => {
      const name = filter === 'all' ? everything : FILTERS.filter((x) => x.id === filter)[0].label;
      return !unwatched || filter === 'collections' ? name : filter === 'all' ? 'Unwatched' : name + ', unwatched';
    };
    v._openView = () => {
      const list = (service === 'RADARR' ? data.movies : data.shows) || [];
      const redraw = () => { lastVersion = -1; draw(); };
      panel('Show', (body, p) => {
        const filters = filtersFor(service, list);
        filters.forEach((x, i) => body.appendChild(prow(x.id === 'all' ? everything : x.label, () => { p.close(); if (filter !== x.id) { filter = x.id; redraw(); } }, {
          tick: x.id === filter, autofocus: x.id === filter, last: i === filters.length - 1 && !data.jf,
          value: x.id === 'low' && x.id !== filter ? String(list.filter((it) => lowQuality(it)).length) : null,
        })));
        if (data.jf) body.appendChild(prow('Unwatched only', () => { unwatched = !unwatched; if (unwatched && filter === 'collections') filter = 'all'; redraw(); p.draw(); }, { on: unwatched, last: true, apart: true }));
      });
    };
    // Redraw when data arrives, but not under the viewer's feet (unless there was nothing to show yet).
    // When you're browsing it, the redraw waits until the remote has been still for 3 s (the remote stays
    // on the same title), so the library still follows the queue without moving under your feet.
    let waitTimer = 0;
    const whenStill = () => {
      clearTimeout(waitTimer);
      if (lastVersion === data.version) return;
      const quiet = Date.now() - lastKeyAt;
      if (quiet < 3000 && v.contains(document.activeElement)) { waitTimer = setTimeout(whenStill, 3000 - quiet + 50); return; }
      draw();
    };
    onData(() => { if (!v.contains(document.activeElement) || !rows.querySelector('.poster')) draw(); else whenStill(); });
    draw();
  };
}

// ---------- Collections ----------
// Radarr collections as a row of their own, as in the Android app: "Star Wars Collection" is one poster,
// and opening it shows its movies, then the ones not in the library yet. The A to Z rows stay ungrouped.

function colId(it) { return it.raw && it.raw.collection && it.raw.collection.tmdbId > 0 ? it.raw.collection.tmdbId : null; }
function byYear(a, b) { return ((a.year || 9999) - (b.year || 9999)) || (a.title.toLowerCase() < b.title.toLowerCase() ? -1 : 1); }
function membersOf(id) { return (data.movies || []).filter((m) => colId(m) === id).sort(byYear); }

/** One poster per collection with a movie in [list], in title order. */
function collectionEntries(list) {
  const groups = {};
  list.forEach((m) => { const id = colId(m); if (id) (groups[id] = groups[id] || []).push(m); });
  return Object.keys(groups).map((id) => standIn(Number(id), groups[id].slice().sort(byYear))).sort(byTitle);
}

function standIn(id, movies) {
  const c = (data.collections || {})[id];
  const first = movies[0];
  const years = movies.map((m) => m.year).filter(Boolean);
  const lo = Math.min.apply(null, years), hi = Math.max.apply(null, years);
  return {
    service: 'RADARR', key: 'col:' + id, group: id, count: movies.length,
    title: ((c && c.title) || first.raw.collection.title || 'Collection').replace(/ Collection$/, ''),
    overview: (c && c.overview) || '',
    poster: (c && c.poster) || first.poster,
    fanart: (c && c.fanart) || first.fanart,
    status: movies.length + (movies.length === 1 ? ' movie' : ' movies') + (years.length ? ' · ' + (lo === hi ? lo : lo + '–' + hi) : ''),
    inLibrary: true, missing: false, monitored: true, raw: {},
  };
}

function openCollection(id) {
  page('lib colpage', (el) => {
    const heading = h('h1', { class: 'pagetitle' });
    // Beside the name: following it or adding what is missing, and picking several.
    const picks = new Picks();
    let missingNow = [];
    const manage = button('Manage', () => { const c = (data.collections || {})[id]; if (c) collectionPanel(c, missingNow); }, { icon: 'sliders' });
    const select = button('Select', () => { picks.on = true; draw(); const p = f.rows.querySelector('.poster.f'); if (p) focus(p); }, { icon: 'check' });
    const selbar = h('div', { class: 'selbar' });
    const head = h('div', { class: 'colhead' }, heading, manage, select, selbar);
    el.appendChild(head);
    const stop = () => { const inBar = selbar.contains(document.activeElement); picks.stop(); draw(); if (inBar || !el.contains(document.activeElement)) focus(select); };
    const mark = () => {
      const members = membersOf(id), items = members.filter((it) => picks.has(it.key));
      head.classList.toggle('selecting', picks.on);
      Array.prototype.forEach.call(f.rows.querySelectorAll('.poster.f'), (b) => b.classList.toggle('picked', picks.has(b._item.key)));
      if (!picks.on) { clear(selbar); return; }
      fillBar(selbar, items.length, titleActs(items, 'RADARR', stop), {
        hint: 'Press OK to pick', done: stop, allOn: items.length > 0 && items.length === members.length,
        all: () => { picks.set(members.map((it) => it.key)); mark(); }, none: () => { picks.set([]); mark(); },
      });
    };
    const f = libFrame(el);
    let dirty = false;
    const draw = () => {
      const a = document.activeElement;
      const had = a && el.contains(a) && a._item;
      const hadShelf = had && a.closest('[data-row]').dataset.row;
      clear(f.rows);
      f.scroller._gscrollTop = null; f.scroller.scrollTop = 0;
      const members = membersOf(id);
      if (!members.length) { setTimeout(() => el._back(), 0); return; }
      const c = (data.collections || {})[id];
      const name = (c && c.title) || members[0].raw.collection.title || 'Collection';
      heading.textContent = name;
      const owned = {};
      (data.movies || []).forEach((m) => { if (m.raw.tmdbId) owned[m.raw.tmdbId] = true; });
      const missing = c ? c.movies.filter((m) => !owned[m.raw.tmdbId]).sort(byYear) : [];
      missingNow = missing;
      manage.style.display = c ? '' : 'none';
      const shelves = [];
      for (let i = 0; i < members.length; i += PER_ROW) {
        shelves.push({ title: i === 0 ? 'In your library · ' + members.length : null, items: members.slice(i, i + PER_ROW), key: 'all' + i, grid: true });
      }
      if (missing.length && !picks.on) shelves.push({ title: 'Not in your library · ' + missing.length, items: missing, key: 'missing' });
      const refocus = fillShelves(f, shelves, (it) => { if (picks.on) { picks.toggle(it.key); mark(); } else openFromCollection(it); }, had, hadShelf, picks.on ? picks : null);
      mark();
      if (refocus) focus(refocus);
      else if (had) { const p = f.rows.querySelector('.poster.f'); if (p) focus(p); }
    };
    // After adding a movie from here the library reloads: redraw now if the remote is on this page,
    // otherwise once it comes back to it.
    const onChange = () => { dirty = true; if (el.contains(document.activeElement)) { dirty = false; draw(); } };
    el.addEventListener('focusin', () => { if (dirty) { dirty = false; draw(); } });
    onData(onChange);
    el._onClose = () => offData(onChange);
    const leave = el._back;
    el._back = () => { if (!picks.on) leave(); else if (selbar.contains(document.activeElement)) stop(); else focus(preferred(selbar)); };
    draw();
    const first = f.rows.querySelector('.poster.f'); if (first) first.dataset.autofocus = '';
  });
}

/** A movie in a collection: its page, or for one not in the library yet, Radarr's lookup of it (ready to add). */
function openFromCollection(it) {
  if (it.inLibrary) { openDetails(it); return; }
  const c = data.clients.RADARR;
  const opts = { onAdded: () => reloadLibrary('RADARR') };
  if (!c) { openDetails(it, opts); return; }
  c.lookupTmdb(it).then((full) => openDetails(full, opts), () => openDetails(it, opts));
}

// ---------- Search ----------

function renderSearch(v) {
  let seq = 0;
  const results = h('div', { class: 'searchresults' });
  const input = field('Search for a movie or show', '', {
    cls: 'searchfield',
    onDone: (text) => run(text),
  });
  input.dataset.autofocus = '';
  // Picking several results to add at once.
  const picks = v._picks = new Picks();
  let free = [];
  const pick = button('Select', () => { picks.on = true; v._redraw(); const p = results.querySelector('.poster.free'); if (p) focus(p); }, { icon: 'check' });
  const mark = () => { Array.prototype.forEach.call(results.querySelectorAll('.poster.f'), (b) => b.classList.toggle('picked', picks.has(b._item.key))); syncBar(); };
  v._redraw = () => { results.classList.toggle('picking', picks.on); pick.style.display = free.length > 1 && !picks.on ? '' : 'none'; mark(); };
  v._pickButton = pick;
  v._back = () => backFromPicking(v);
  v._fillBar = (box) => {
    const items = free.filter((it) => picks.has(it.key));
    fillBar(box, items.length, [['Add', () => {
      const parts = Object.keys(data.clients).map((k) => [data.clients[k], items.filter((it) => it.service === k)]).filter((x) => x[1].length);
      stopPicking(v);
      // Movies first, then shows: each server has its own qualities and folders.
      const next = () => { const p = parts.shift(); if (p) setTimeout(() => addMany(p[0], p[1], () => { if (parts.length) setTimeout(next, 0); else run(lastText); }), 0); };
      next();
    }]], {
      hint: 'Press OK to pick', done: () => stopPicking(v), allOn: items.length > 0 && items.length === free.length,
      all: () => { picks.set(free.map((it) => it.key)); mark(); }, none: () => { picks.set([]); mark(); },
    });
  };
  let lastText = '';
  v.appendChild(h('div', { class: 'searchhead' }, input, pick));
  pick.style.display = 'none';
  v.appendChild(h('div', { class: 'rows scrollrows', dataset: { snapTop: '0' } }, results));
  results.appendChild(h('div', { class: 'empty soft', text: 'Press OK on the box above to type. Results come from your Radarr and Sonarr.' }));

  const run = (text) => {
    text = text.trim();
    if (!text) return;
    const my = ++seq;
    lastText = text; free = [];
    if (picks.on) stopPicking(v); else v._redraw();
    clear(results).appendChild(spinner());
    const local = allTitles();
    const jobs = Object.keys(data.clients).map((k) => data.clients[k].lookup(text).then((list) => ({ k, list }), (e) => ({ k, list: [], error: e.message })));
    Promise.all(jobs).then((parts) => {
      if (my !== seq) return;
      clear(results);
      let any = false;
      parts.sort((a, b) => (a.k === 'RADARR' ? -1 : 1)).forEach((p) => {
        // Titles already in the library open their library entry (with Play, monitoring and so on).
        const items = p.list.slice(0, 30).map((it) => {
          const owned = local.find((x) => x.service === it.service && x.inLibrary && ((it.raw.tmdbId && x.raw.tmdbId === it.raw.tmdbId) || (it.raw.tvdbId && x.raw.tvdbId === it.raw.tvdbId)));
          return owned || it;
        });
        if (p.error) results.appendChild(h('div', { class: 'empty', text: (p.k === 'RADARR' ? 'Movies: ' : 'Shows: ') + p.error }));
        if (!items.length) return;
        any = true;
        const row = h('div', { class: 'row', dataset: { group: 'row' } });
        items.forEach((it) => {
          const c = poster(withProgress(it), () => { if (!picks.on) openDetails(it, { onAdded: () => run(text) }); else if (!it.inLibrary) { picks.toggle(it.key); mark(); } }, null, { status: { text: [it.year, it.inLibrary ? 'In library' : 'Add'].filter(Boolean).join(' · '), hot: it.inLibrary } });
          c.firstChild._item = it;
          if (!it.inLibrary) { free.push(it); c.firstChild.classList.add('free'); c.firstChild.appendChild(tickMark()); }
          row.appendChild(c);
        });
        results.appendChild(h('div', { class: 'shelf', dataset: { row: p.k } }, h('h3', { text: p.k === 'RADARR' ? 'Movies' : 'Shows' }), row));
      });
      v._redraw();
      // A new search ends on what it found, unless the remote has gone somewhere else meanwhile.
      const at = document.activeElement, first = results.querySelector('.f');
      if (first && (!at || at === document.body || v.contains(at) && !results.contains(at) && at.closest('.field'))) first.focus();
      if (!any) results.appendChild(h('div', { class: 'empty', text: 'Nothing found for "' + text + '".' }));
    });
  };
}

// ---------- Queue badge ----------
// One count on the Activity pill: what is downloading plus what needs a hand. It turns red (or amber) while
// something needs attention.

const badge = {};            // service -> { downloading, attention, serious, phases }
let badgeTimer = 0;

function startQueueBadge() {
  clearTimeout(badgeTimer);
  const tick = () => {
    const keys = Object.keys(data.clients);
    // The Queue screen keeps the badge current itself while it's open.
    const work = section === 'activity' || !keys.length ? Promise.resolve()
      : Promise.all(keys.map((k) => data.clients[k].queue().then((q) => setBadge(k, q), () => {})));
    work.then(() => { badgeTimer = setTimeout(tick, 10000); });
  };
  tick();
}

function attentionReason(entries) {
  const counts = {}, order = [];
  entries.forEach((e) => { if (!e.attention) return; if (!counts[e.status]) { counts[e.status] = 0; order.push(e.status); } counts[e.status]++; });
  return order.sort((a, b) => counts[b] - counts[a]).map((k) => counts[k] + ' ' + k.toLowerCase()).join(' · ');
}

// Libraries follow the queue, like the phone app: when a title joins the queue (grabbed), leaves it
// (imported) or finishes importing, that library reloads, and Jellyfin's matches a little later.
const queueSeen = {};
const libraryTimers = {};
let matchesTimer = 0;
function queueChanged(service, entries) {
  const sig = entries.filter((e) => !e.error).map((e) => e.key + (e.phase === 'imported' || e.phase === 'completed' ? '+' : '')).sort().join('|');
  const before = queueSeen[service];
  queueSeen[service] = sig;
  if (before == null || before === sig) return;
  clearTimeout(libraryTimers[service]);
  libraryTimers[service] = setTimeout(() => reloadLibrary(service), 1500);
  clearTimeout(matchesTimer);
  matchesTimer = setTimeout(() => reloadMatches(), 10000);
}

function setBadge(service, entries) {
  queueChanged(service, entries);
  setPercent(service, entries);
  badge[service] = {
    downloading: entries.filter((e) => e.phase === 'downloading').length,
    attention: entries.filter((e) => e.attention).length,
    serious: entries.some((e) => e.serious),
    reason: attentionReason(entries),
  };
  drawBadge();
}

function drawBadge() {
  const item = shell && shell.act;
  if (!item) return;
  let box = item.querySelector('.qb');
  if (!box) { box = h('span', { class: 'qb' }); item.appendChild(box); }
  const all = Object.keys(badge).map((k) => badge[k]);
  const attention = all.reduce((n, b) => n + b.attention, 0);
  const total = all.reduce((n, b) => n + b.downloading, attention);
  box.textContent = total > 99 ? '99+' : String(total);
  box.className = 'qb' + (attention ? (all.some((b) => b.serious) ? ' bad' : ' warn') : '');
  box.style.display = total ? '' : 'none';
}

// ---------- Queue ----------

// Every 3 s while it's open, like the phone app: ask the servers to re-check the download clients, wait for
// that (well under a second), then read the queue. Radarr/Sonarr only update queue progress when they
// re-check, once a minute on their own, so a plain re-read showed the same numbers for up to a minute.
const QUEUE_POLL_MS = 3000;

function timeLeftText(t) {
  // Radarr/Sonarr send "hh:mm:ss" or "d.hh:mm:ss".
  const m = /^(?:(\d+)\.)?(\d+):(\d+):(\d+)/.exec(t || '');
  if (!m) return '';
  const hrs = (+m[1] || 0) * 24 + (+m[2]), mins = +m[3];
  if (hrs) return hrs + 'h ' + ('0' + mins).slice(-2) + 'm left';
  if (mins) return mins + ' min left';
  return 'under a minute left';
}

/** The grey line of a queue row: what is wrong with it, or its quality, size and time left. */
function queueLine(e) {
  if (e.attention || ['downloading', 'paused', 'queued'].indexOf(e.phase) < 0) return [e.status, (e.messages[0] || '').trim().replace(/\.$/, '')].filter(Boolean).join(' · ');
  return [e.quality, e.size ? formatBytes(e.size) : null, e.timeleft ? timeLeftText(e.timeleft) : e.phase === 'downloading' ? null : e.status].filter(Boolean).join(' · ');
}

/** Everything about one download, to read. */
function queuePanel(e, reload) {
  panel(e.title, (body, p) => {
    [['Release', e.release], ['Status', e.status], ['Message', e.messages.join('\n')], ['Quality', e.quality], ['Size', e.size ? formatBytes(e.size) : ''], ['Client', e.client], ['Indexer', e.indexer]]
      .forEach(([name, text]) => { if (text) body.appendChild(h('div', { class: 'pfact' }, h('div', { class: 'fname', text: name }), h('div', { class: 'fval', text }))); });
    queueActs([e], reload).filter(Boolean).forEach(([label, f]) => body.appendChild(prow(label, () => { p.close(); f(); }, { go: true })));
    body.appendChild(prow('Close', p.close, { last: true, autofocus: true }));
  });
}

function renderQueue(v) {
  const list = h('div', { class: 'list' });
  v.appendChild(h('div', { class: 'scroller', dataset: { marginY: '120' } }, list));
  const rows = {}, heads = {}, picks = new Picks();
  let entriesNow = [];
  let timer = 0, busy = false, firstLoad = true;

  const rowFor = (e) => {
    let r = rows[e.key];
    if (!r) {
      r = { title: h('div', { class: 'qtitle' }), detail: h('div', { class: 'qdetail' }), bar: h('i') };
      r.thin = h('div', { class: 'thin' }, r.bar);
      const pic = h('span', { class: 'qpic' });
      if (e.poster) pic.style.backgroundImage = 'url("' + e.poster + '")';
      r.el = h('div', { class: 'qrow f', tabindex: '-1' }, tickMark(), pic, h('span', { class: 'qtext' }, r.title, r.detail, r.thin));
      r.el.addEventListener('click', () => { if (picks.on) { picks.toggle(r.e.key); mark(); } else queuePanel(r.e, () => load(true)); });
      // A download that needs attention has what to do about it in sight, under it.
      const act = (label, i) => button(label, () => { const a = queueActs([r.e], () => load(true))[i]; if (a) a[1](); }, { cls: 'small' });
      r.imp = act('Import by hand', 0); r.block = act('Block and search', 1);
      r.acts = h('div', { class: 'qacts', dataset: { group: 'row' } }, r.imp, r.block, act('Remove', 3));
      r.acts._last = e.canImport ? r.imp : r.block;   // Down from the download lands on the first
      rows[e.key] = r;
    }
    r.e = e;
    r.imp.style.display = e.canImport ? '' : 'none'; r.block.style.display = e.canImport ? 'none' : '';
    r.title.textContent = e.title;
    r.detail.textContent = queueLine(e);
    r.thin.style.display = e.attention || (e.phase !== 'downloading' && !e.progress) ? 'none' : '';
    r.bar.style.width = (e.progress * 100).toFixed(1) + '%';
    r.bar.className = e.phase === 'downloading' ? 'live' : '';
    return r.el;
  };
  const headFor = (id, text) => { const x = heads[id] = heads[id] || h('h3', { class: 'qhead' }); x.textContent = text; return x; };

  // ---- picking several downloads
  const mark = () => {
    list.classList.toggle('picking', picks.on);
    Object.keys(rows).forEach((k) => rows[k].el.classList.toggle('picked', picks.has(k)));
    syncBar();
  };
  v._picker = {
    picks,
    can: () => entriesNow.length > 0,
    redraw: mark,
    select: () => { picks.on = true; mark(); const f = list.querySelector('.qrow.f'); if (f) focus(f); },
    fill: (box, stop) => {
      const items = entriesNow.filter((e) => picks.has(e.key));
      fillBar(box, items.length, queueActs(items, () => { stop(); load(true); }), {
        hint: 'Press OK to pick', done: stop, allOn: items.length > 0 && items.length === entriesNow.length,
        all: () => { picks.set(entriesNow.map((e) => e.key)); mark(); }, none: () => { picks.set([]); mark(); },
      });
    },
  };

  const render = (entries) => {
    const had = document.activeElement;
    const focusedIdx = list.contains(had) ? Array.prototype.indexOf.call(list.querySelectorAll('.f'), had) : -1;
    const keep = {};
    const els = [];
    entries.filter((e) => e.error).forEach((e) => els.push(h('div', { class: 'qrow f', tabindex: '-1' }, h('div', { class: 'qtitle', text: (e.service === 'RADARR' ? 'Movies: ' : 'Shows: ') + e.error }))));
    const good = entries.filter((e) => !e.error);
    const group = (id, title, part) => {
      if (!part.length) return;
      els.push(headFor(id, title));
      part.forEach((e) => { keep[e.key] = true; els.push(rowFor(e)); if (e.attention) els.push(rows[e.key].acts); });
    };
    // Problems first, so they're the first thing you land on, with what they are in the heading.
    const bad = good.filter((e) => e.attention);
    group('bad', 'Needs attention' + (bad.length > 1 ? ' · ' + attentionReason(bad) : ''), bad);
    group('live', 'Downloading', good.filter((e) => !e.attention && e.phase === 'downloading'));
    group('rest', 'Waiting', good.filter((e) => !e.attention && e.phase !== 'downloading'));
    Object.keys(rows).forEach((k) => { if (!keep[k]) delete rows[k]; });
    entriesNow = good;
    if (picks.on) picks.set(good.filter((e) => picks.has(e.key)).map((e) => e.key));
    if (!els.length) els.push(headFor('none', 'Downloads'), h('div', { class: 'empty', text: 'Nothing downloading right now.' }));
    // Put rows in order without rebuilding them, so bars slide instead of jumping and focus stays put.
    els.forEach((el, i) => { if (list.children[i] !== el) list.insertBefore(el, list.children[i] || null); });
    while (list.children.length > els.length) list.removeChild(list.lastChild);
    if (focusedIdx >= 0 && document.activeElement !== had) {
      const f = list.querySelectorAll('.f');
      if (list.contains(had)) focus(had); else if (f.length) focus(f[Math.min(focusedIdx, f.length - 1)]); else focus(shell.again);
    }
    mark();
  };

  const load = (nudge) => {
    clearTimeout(timer);
    if (section !== 'activity' && !firstLoad) return Promise.resolve();
    const keys = Object.keys(data.clients);
    const started = Date.now();
    if (firstLoad && !list.children.length) list.appendChild(spinner());
    const fresh = nudge ? Promise.all(keys.map((k) => data.clients[k].refreshDownloadsAndWait().catch(() => {}))) : Promise.resolve();
    return fresh.then(() => Promise.all(keys.map((k) => data.clients[k].queue().catch((e) => [{ error: e.message, service: k }]))))
      .then((parts) => {
        firstLoad = false;
        parts.forEach((p, i) => { if (!(p[0] && p[0].error)) setBadge(keys[i], p); });
        const entries = [].concat.apply([], parts);
        entries.sort((a, b) => (b.serious ? 2 : b.attention ? 1 : 0) - (a.serious ? 2 : a.attention ? 1 : 0));
        render(entries);
        if (shell) shell.stamp.textContent = 'Updated ' + new Date().toLocaleTimeString([], { hour: 'numeric', minute: '2-digit', second: '2-digit' });
      })
      .then(() => { if (section === 'activity') timer = setTimeout(() => load(true), Math.max(1000, QUEUE_POLL_MS - (Date.now() - started))); });
  };

  v._again = () => {
    if (busy) return;
    busy = true;
    clearTimeout(timer);
    shell.stamp.textContent = 'Checking downloads';
    load(true).then(() => { busy = false; }, () => { busy = false; });
  };
  v._refresh = () => load(true);
  load(true);
}

// ---------- Calendar ----------

const DAY = 864e5;

/** Two weeks at a time from today; the arrows move it a week. */
function renderCalendar(v) {
  const list = h('div', { class: 'list' });
  const title = h('h3', { text: 'Coming up' });
  let weeks = 0, seq = 0;
  const arrow = (name, d) => { const b = h('div', { class: 'carrow f', tabindex: '-1' }, icon(name)); b.addEventListener('click', () => { weeks += d; load(); }); return b; };
  v.appendChild(h('div', { class: 'chead' }, title, arrow('back', -1), arrow('right', 1)));
  v.appendChild(h('div', { class: 'scroller', dataset: { marginY: '120' } }, list));
  const load = () => {
    const my = ++seq, bad = [];
    const start = new Date(); start.setHours(0, 0, 0, 0); start.setDate(start.getDate() + weeks * 7);
    const end = new Date(start.getTime() + 15 * DAY);
    const day = (d) => d.toLocaleDateString([], { month: 'short', day: 'numeric' });
    title.textContent = weeks ? day(start) + ' – ' + day(new Date(end.getTime() - DAY)) : 'Coming up';
    if (!list.children.length) list.appendChild(spinner());
    Promise.all(Object.keys(data.clients).map((k) => data.clients[k].calendar(start, end).catch((e) => { bad.push((k === 'RADARR' ? 'Movies: ' : 'Shows: ') + e.message); return []; }))).then((parts) => {
      if (my !== seq) return;
      const all = [].concat.apply([], parts).sort((a, b) => a.date - b.date);
      const at = Array.prototype.indexOf.call(list.querySelectorAll('.f'), document.activeElement);
      clear(list);
      bad.forEach((t) => list.appendChild(h('div', { class: 'empty', text: t })));
      if (!all.length && !bad.length) list.appendChild(h('div', { class: 'empty', text: 'Nothing scheduled in these two weeks.' }));
      const today = new Date().toDateString();
      all.forEach((e) => {
        // Release dates have no time and come as midnight UTC, so they are read in UTC.
        const zone = e.timed ? {} : { timeZone: 'UTC' };
        const time = e.timed ? (e.date.toDateString() === today ? 'Today ' : '') + e.date.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }) : '';
        const row = h('div', { class: 'crow f', tabindex: '-1' },
          h('span', { class: 'cday' }, h('div', { text: e.date.toLocaleDateString([], Object.assign({ weekday: 'short' }, zone)) }),
            h('b', { text: e.date.toLocaleDateString([], Object.assign({ day: 'numeric' }, zone)).replace(/\D/g, '') })),
          h('span', { class: 'ctext' }, h('div', { class: 'qtitle', text: e.title }),
            h('div', { class: 'qdetail', text: [e.service === 'RADARR' ? 'Movie' : null, e.detail, e.hasFile ? 'Downloaded' : time].filter(Boolean).join(' · ') })));
        // OK opens the title.
        row.addEventListener('click', () => { if (e.titleId) data.clients[e.service].title(e.titleId).then((it) => openDetails(it), (x) => toast("Couldn't open it: " + x.message)); });
        list.appendChild(row);
      });
      const f = list.querySelectorAll('.f');
      if (at >= 0) focus(f[Math.min(at, f.length - 1)] || shell.again);
    });
  };
  v._refresh = load;
  load();
}

// ---------- Activity ----------
// Downloads on the left, what is coming up on the right, as on Android TV. Refresh sits in the second row.

function renderActivity(v) {
  const left = h('div', { class: 'acol l' }), right = h('div', { class: 'acol r' });
  v.appendChild(left); v.appendChild(right);
  renderQueue(left); renderCalendar(right);
  v._refresh = () => { left._refresh(); right._refresh(); };
  v._again = () => { left._again(); right._refresh(); };
  const q = left._picker;
  v._picks = q.picks; v._canSelect = q.can; v._select = q.select; v._redraw = q.redraw;
  v._fillBar = (box) => q.fill(box, () => stopPicking(v));
  v._back = () => backFromPicking(v);
}

// ---------- Settings ----------

function renderSettings(v) {
  const state = { page: 0 };
  let sig = '';
  const now = () => [data.movieError, data.showError, store.servers.length].join('|');
  const draw = () => {
    sig = now();
    // Keep the remote on the same row when a setting changes.
    const a = document.activeElement;
    const side = a && v.contains(a) ? (a.closest('.spane') ? '.spane' : '.sleft') : null;
    const at = side ? Array.prototype.indexOf.call(v.querySelectorAll(side + ' .f'), a) : -1;
    clear(v).appendChild(settingsPage(state, () => { buildTop(); loadAll(); draw(); }));
    if (at >= 0) { const again = v.querySelectorAll(side + ' .f'); focus(again[Math.min(at, again.length - 1)] || v.querySelector('.srow.selected')); }
  };
  v._refresh = draw;
  // Back in a page returns to the list first.
  v._back = () => { const a = document.activeElement; if (!a || !a.closest('.spane')) return false; focus(v.querySelector('.srow.selected')); return true; };
  onData(() => { if (section === 'settings' && sig !== now()) draw(); });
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
const raf2 = window.requestAnimationFrame ? window.requestAnimationFrame.bind(window) : (f) => setTimeout(f, 16);

let lastKeyAt = 0;   // when the remote was last pressed, so redraws can wait until you pause

function onKey(e) {
  lastKeyAt = Date.now();
  const k = e.keyCode;
  const scope = topScope();
  // The player handles its own keys.
  if (scope._keys && scope._keys(e) === true) { e.preventDefault(); return; }
  if (k === KEY.LEFT || k === KEY.RIGHT || k === KEY.UP || k === KEY.DOWN) {
    e.preventDefault();
    const dir = k === KEY.LEFT ? 'left' : k === KEY.RIGHT ? 'right' : k === KEY.UP ? 'up' : 'down';
    // A held key repeats faster than a slow TV can draw: skip repeats until the last move has been drawn,
    // so the focus doesn't keep running after the key is let go.
    if (e.repeat && moveBusy) return;
    moveBusy = true;
    raf2(() => { moveBusy = false; });
    // From the menu, Down lands on the first button under it, or straight on the page when it has none. From there
    // it lands on the list (or where you last were in it), not on whatever is right below.
    const a = document.activeElement, at = dir === 'down' && a && a.closest ? (a.closest('.menu') ? 'menu' : a.closest('.tools') ? 'tools' : a.closest('.topbar .selbar') ? 'picks' : '') : '';
    if (at === 'menu' && shell.tools.style.display !== 'none') focus(preferred(shell.tools));
    else if (at === 'menu' || at === 'picks' || (at === 'tools' && section === 'activity')) enterContent();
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
  if (!shell) { exitApp(); return; }
  const v = shell.views[section];
  if (v && v._back && v._back()) return;
  const home = startSection();
  if (section !== home) { show(home, true); return; }
  // On the home library the first Back goes up to the menu, the next one leaves.
  if (!shell.top.contains(document.activeElement)) {
    const w = shell.top.querySelector('.tword.on') || preferred(shell.top);
    if (w) { focus(w); return; }
  }
  exitApp();
}

function exitApp() {
  try { tizen.application.getCurrentApplication().exit(); } catch (e) { toast('Press Home or Exit on the remote to leave.'); }
}

window.addEventListener('load', start);
