// Plundarr for Samsung TVs: side menu, poster rows, full-screen details and a built-in Jellyfin player.
import './compat.js';
import { store } from './store.js';
import { data, onData, offData, loadAll, reloadLibrary, reloadMatches, jfFor, allTitles } from './data.js';
import { KEY, move, focus, preferred, topScope, registerTvKeys } from './nav.js';
import { h, clear, icon, button, setLabel, poster, spinner, field, runtimeText, toast } from './ui.js';
import { lowQuality } from './arr.js';
import { openDetails, playItem, page } from './details.js';
import { welcome, settingsPage } from './setup.js';
import { APP_VERSION } from './jellyfin.js';

const SECTIONS = [
  { id: 'search', label: 'Search', icon: 'search' },
  { id: 'movies', label: 'Movies', icon: 'movie', needs: 'RADARR' },
  { id: 'shows', label: 'Shows', icon: 'tv', needs: 'SONARR' },
  { id: 'queue', label: 'Queue', icon: 'download' },
  { id: 'calendar', label: 'Calendar', icon: 'calendar' },
  { id: 'settings', label: 'Settings', icon: 'settings' },
];

const root = document.getElementById('app');
let section = 'movies';
let shell = null;           // { main, menu, content, views: {} }
let menuEntered = false;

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
  const menu = h('nav', { class: 'menu', dataset: { group: 'menu' } });
  const content = h('section', { class: 'content' });
  const main = h('div', { class: 'main scope' }, menu, content);
  root.appendChild(main);
  shell = { main, menu, content, views: {} };
  menu.addEventListener('focusin', () => menu.classList.add('open'));
  menu.addEventListener('focusout', (e) => { if (!menu.contains(e.relatedTarget)) menu.classList.remove('open'); });
  buildMenu();
  show(section, true);
  loadAll();
  startQueueBadge();
}

/** The app opens on the libraries: Movies, or Shows when there's no Radarr. */
function startSection() {
  if (data.clients.RADARR || store.server('RADARR')) return 'movies';
  if (data.clients.SONARR || store.server('SONARR')) return 'shows';
  return 'queue';
}

function buildMenu() {
  clear(shell.menu);
  SECTIONS.filter((s) => !s.needs || data.clients[s.needs] || store.server(s.needs)).forEach((s) => {
    const item = h('div', { class: 'mitem f' + (s.id === section ? ' selected' : ''), tabindex: '-1', dataset: { id: s.id } },
      icon(s.icon), h('span', { class: 'label', text: s.label }));
    // Like the TV's own home screen: landing on an entry opens it, Right goes into it. A short pause
    // first, so running down the menu doesn't build every page on the way.
    item.addEventListener('focus', () => menuLanded(item));
    item.addEventListener('click', () => enterContent());
    shell.menu.appendChild(item);
  });
}

const MENU_SETTLE_MS = 180;
let menuTimer = 0;

function menuLanded(item) {
  clearTimeout(menuTimer);
  if (item.dataset.id === section) return;
  menuTimer = setTimeout(() => { if (document.activeElement === item && shell && shell.menu.contains(item)) show(item.dataset.id, false); }, MENU_SETTLE_MS);
}

function enterContent() {
  const v = shell.views[section];
  const target = (v && v._last && document.body.contains(v._last) && v._last) || (v && (v.querySelector('.f[data-autofocus], .heroMain, .poster.f, .qrow.f, .srow.f') || preferred(v)));
  if (target) focus(target);
}

function show(id, takeFocus) {
  section = id;
  Array.prototype.forEach.call(shell.menu.children, (m) => m.classList.toggle('selected', m.dataset.id === id));
  Object.keys(shell.views).forEach((k) => { shell.views[k].style.display = k === id ? '' : 'none'; });
  let v = shell.views[id];
  if (!v) {
    v = h('div', { class: 'view view-' + id });
    v.addEventListener('focusin', (e) => { v._last = e.target; });
    shell.views[id] = v;
    shell.content.appendChild(v);
    renderers[id](v);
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

export function meta(item, minutesLeft) {
  return [
    item.year,
    item.runtime ? runtimeText(item.runtime) : null,
    item.certification,
    item.service === 'SONARR' ? item.network : null,
    item.rating ? '★ ' + item.rating.toFixed(1) : null,
    minutesLeft > 0 ? runtimeText(minutesLeft) + ' left' : null,
  ].filter(Boolean).join(' · ');
}

// ---------- Movies / Shows ----------
// Same layout as the Android TV app: the focused title's backdrop and summary on top, rows of posters
// underneath ("Continue watching", "Recently added", "Not downloaded yet", then everything A to Z).
// The row you move onto settles at the top of the list.

const PER_ROW = 6;            // posters across, like the Android TV app on a 1080p set
const HERO_DELAY_MS = 350;    // backdrop and summary follow focus once you stop for a moment

function shelvesFor(service, list) {
  const out = [];
  if (data.matches) {
    const resume = list.filter((it) => data.matches.inProgress(jfFor(it)))
      .sort((a, b) => data.matches.rank(jfFor(a)) - data.matches.rank(jfFor(b)));
    if (resume.length) out.push({ title: 'Continue watching', items: resume.slice(0, 30), key: 'resume' });
  }
  const recent = list.slice().sort((a, b) => ((b.raw.added || '') > (a.raw.added || '') ? 1 : (b.raw.added || '') < (a.raw.added || '') ? -1 : 0)).slice(0, 30);
  if (recent.length) out.push({ title: 'Recently added', items: recent, key: 'recent' });
  const missing = list.filter((it) => it.missing && it.monitored);
  if (missing.length) out.push({ title: 'Not downloaded yet', items: missing.slice(0, 60), key: 'missing' });
  // Cam and telesync copies, with an "Upgrade all" button in front.
  const low = service === 'RADARR' ? list.filter((it) => lowQuality(it)) : [];
  if (low.length) out.push({ title: 'Cam and telesync copies (' + low.length + ')', items: low, key: 'lowq', lead: upgradeAllButton(low) });
  // Collections as a category of their own: one poster each, opening to its movies.
  if (service === 'RADARR') {
    const cols = collectionEntries(list);
    if (cols.length) out.push({ title: 'Collections (' + cols.length + ')', items: cols, key: 'collections' });
  }
  const az = list.slice().sort(byTitle);
  for (let i = 0; i < az.length; i += PER_ROW) {
    out.push({ title: i === 0 ? 'All ' + (service === 'RADARR' ? 'movies' : 'shows') + ' (' + list.length + ')' : null, items: az.slice(i, i + PER_ROW), key: 'all' + i, grid: true });
  }
  return out;
}

/** "Upgrade all" in front of the cam row: upgrades each in turn, then says how it went. */
function upgradeAllButton(items) {
  let busy = false;
  const b = button('Upgrade all', () => {
    const client = data.clients.RADARR;
    if (busy || !client) return;
    busy = true;
    client.upgradeAll(items, (n, total) => setLabel(b, 'Upgrading ' + n + ' of ' + total)).then((msg) => toast(msg), (e) => toast(e.message))
      .then(() => { busy = false; setLabel(b, 'Upgrade all'); });
  }, { icon: 'upgrade', cls: 'rowlead' });
  return h('div', { class: 'leadwrap' }, b);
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

/** Backdrop, hero and the list of rows of a library page: the libraries and a collection share it. */
function libFrame(v) {
  let heroTimer = 0, shownKey = null;
  v.classList.add('lib');
  const bdImg = h('img', { alt: '' });
  const backdrop = h('div', { class: 'backdrop' }, bdImg, h('div', { class: 'fade' }));
  const title = h('div', { class: 'title' });
  const metaLine = h('div', { class: 'meta' });
  const overview = h('p', { class: 'overview clamp3' });
  const hero = h('div', { class: 'libhero' }, title, metaLine, overview);
  const rows = h('div', { class: 'librows' });
  const scroller = h('div', { class: 'rows', dataset: { snapTop: '0' } }, rows);
  v.appendChild(backdrop); v.appendChild(hero); v.appendChild(scroller);
  bdImg.onerror = () => { bdImg.style.visibility = 'hidden'; };
  bdImg.onload = () => { bdImg.style.visibility = ''; };

  const showHero = (it) => {
    if (!it || it.key === shownKey) return;
    shownKey = it.key;
    title.textContent = it.title;
    metaLine.textContent = [meta(it), it.status].filter(Boolean).join(' · ');
    overview.textContent = it.overview || 'No summary available.';
    if (it.fanart) { if (bdImg.getAttribute('src') !== it.fanart) bdImg.src = it.fanart; backdrop.style.display = ''; } else backdrop.style.display = 'none';
  };
  const onPosterFocus = (it, box) => {
    clearTimeout(heroTimer);
    heroTimer = setTimeout(() => showHero(it), HERO_DELAY_MS);
    loadImagesNear(rows, box.closest('[data-row]'));
  };
  return { rows, scroller, showHero, onPosterFocus };
}

/** Puts [shelves] into the frame's rows. Returns the poster now showing [had] (from shelf [hadShelf]), if any. */
function fillShelves(f, shelves, onOpen, had, hadShelf) {
  let refocus = null;
  shelves.forEach((sh) => {
    const row = h('div', { class: 'row' + (sh.grid ? ' gridrow' : '') });
    if (sh.lead) row.appendChild(sh.lead);
    sh.items.forEach((it) => {
      const c = poster(withProgress(it), () => onOpen(it), f.onPosterFocus, { lazy: true });
      const box = c.firstChild;
      box._item = it;
      if (had && it.key === had.key && sh.key === hadShelf) refocus = box;
      row.appendChild(c);
    });
    f.rows.appendChild(h('div', { class: 'shelf' + (sh.grid && sh.title == null ? ' cont' : ''), dataset: { row: sh.key } }, sh.title ? h('h3', { text: sh.title }) : null, row));
  });
  loadImagesNear(f.rows, f.rows.firstChild);
  const first = f.rows.querySelector('.poster');
  f.showHero(first ? first._item : null);
  return refocus;
}

function renderLibrary(service) {
  return (v) => {
    let lastVersion = -1;
    const f = libFrame(v);
    const rows = f.rows, scroller = f.scroller;

    const draw = () => {
      if (lastVersion === data.version) return;
      lastVersion = data.version;
      const list = service === 'RADARR' ? data.movies : data.shows;
      const err = service === 'RADARR' ? data.movieError : data.showError;
      // Keep the remote on the same title when the rows are rebuilt.
      const had = document.activeElement && v.contains(document.activeElement) && document.activeElement._item;
      const hadShelf = had && document.activeElement.closest('[data-row]').dataset.row;
      clear(rows);
      scroller._gscrollTop = null; scroller.scrollTop = 0;
      if (!list) { rows.appendChild(spinner()); return; }
      if (err) rows.appendChild(h('div', { class: 'empty', text: err }));
      if (!list.length) {
        if (!err) rows.appendChild(h('div', { class: 'empty', text: 'Nothing in your ' + (service === 'RADARR' ? 'Radarr' : 'Sonarr') + ' library yet. Use Search to add some.' }));
        return;
      }
      const refocus = fillShelves(f, shelvesFor(service, list), (it) => (it.group ? openCollection(it.group) : openDetails(it)), had, hadShelf);
      if (refocus) { focus(refocus); return; }
      // On first open the posters arrive after the app has started: land on the first one.
      const a = document.activeElement;
      if (section === (service === 'RADARR' ? 'movies' : 'shows') && (!a || a === document.body || v.contains(a))) {
        const first = rows.querySelector('.poster.f');
        if (first) focus(first);
      }
    };
    v._refresh = draw;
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
    title: (c && c.title) || first.raw.collection.title || 'Collection',
    overview: (c && c.overview) || '',
    poster: (c && c.poster) || first.poster,
    fanart: (c && c.fanart) || first.fanart,
    status: movies.length + (movies.length === 1 ? ' movie' : ' movies') + (years.length ? ' · ' + (lo === hi ? lo : lo + '–' + hi) : ''),
    inLibrary: true, missing: false, monitored: true, raw: {},
  };
}

function openCollection(id) {
  page('lib colpage', (el) => {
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
      const owned = {};
      (data.movies || []).forEach((m) => { if (m.raw.tmdbId) owned[m.raw.tmdbId] = true; });
      const missing = c ? c.movies.filter((m) => !owned[m.raw.tmdbId]).sort(byYear) : [];
      const shelves = [];
      for (let i = 0; i < members.length; i += PER_ROW) {
        shelves.push({ title: i === 0 ? name + ' (' + members.length + ')' : null, items: members.slice(i, i + PER_ROW), key: 'all' + i, grid: true });
      }
      if (missing.length) shelves.push({ title: 'Not in your library (' + missing.length + ')', items: missing, key: 'missing' });
      const refocus = fillShelves(f, shelves, openFromCollection, had, hadShelf);
      if (refocus) focus(refocus);
      else if (had) { const p = f.rows.querySelector('.poster.f'); if (p) focus(p); }
    };
    // After adding a movie from here the library reloads: redraw now if the remote is on this page,
    // otherwise once it comes back to it.
    const onChange = () => { dirty = true; if (el.contains(document.activeElement)) { dirty = false; draw(); } };
    el.addEventListener('focusin', () => { if (dirty) { dirty = false; draw(); } });
    onData(onChange);
    el._onClose = () => offData(onChange);
    draw();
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
  v.appendChild(h('div', { class: 'searchhead' }, input));
  v.appendChild(h('div', { class: 'rows scrollrows', dataset: { snapTop: '0' } }, results));
  results.appendChild(h('div', { class: 'empty soft', text: 'Press OK on the box above to type. Results come from your Radarr and Sonarr.' }));

  const run = (text) => {
    text = text.trim();
    if (!text) return;
    const my = ++seq;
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
          const c = poster(withProgress(it), () => openDetails(it, { onAdded: () => run(text) }));
          // Titles you already have get a clear pill on the poster (it grows with the poster in focus).
          if (it.inLibrary) c.firstChild.appendChild(h('div', { class: 'inlib', text: '✓ In library' }));
          row.appendChild(c);
        });
        results.appendChild(h('div', { class: 'shelf', dataset: { row: p.k } }, h('h3', { text: p.k === 'RADARR' ? 'Movies' : 'Shows' }), row));
      });
      if (!any) results.appendChild(h('div', { class: 'empty', text: 'Nothing found for "' + text + '".' }));
    });
  };
}

// ---------- Queue badge ----------
// Same idea as the phone's Queue tab: a yellow count for movies downloading, a blue one for shows,
// and a warning triangle (red when something failed or is blocked) with the reason in the open menu.

const SERVICE_COLOR = { RADARR: '#FFC230', SONARR: '#35C5F4' };
const badge = {};            // service -> { downloading, attention, serious, phases }
let badgeTimer = 0;

function startQueueBadge() {
  clearTimeout(badgeTimer);
  const tick = () => {
    const keys = Object.keys(data.clients);
    // The Queue screen keeps the badge current itself while it's open.
    const work = section === 'queue' || !keys.length ? Promise.resolve()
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
  badge[service] = {
    downloading: entries.filter((e) => e.phase === 'downloading').length,
    attention: entries.filter((e) => e.attention).length,
    serious: entries.some((e) => e.serious),
    reason: attentionReason(entries),
  };
  drawBadge();
}

function badgeReason() {
  return Object.keys(badge).filter((k) => badge[k].attention)
    .map((k) => (k === 'RADARR' ? 'Movies: ' : 'Shows: ') + badge[k].reason).join('   ');
}

function drawBadge() {
  const item = shell && shell.menu.querySelector('.mitem[data-id="queue"]');
  if (!item) return;
  let box = item.querySelector('.qbadges');
  if (!box) { box = h('span', { class: 'qbadges' }); item.appendChild(box); }
  clear(box);
  let attention = 0, serious = false;
  ['RADARR', 'SONARR'].forEach((k) => {
    const b = badge[k];
    if (!b) return;
    if (b.downloading) box.appendChild(h('span', { class: 'qb', style: 'background:' + SERVICE_COLOR[k], text: String(b.downloading) }));
    attention += b.attention; serious = serious || b.serious;
  });
  if (attention) box.appendChild(icon('warning', 'qwarn' + (serious ? ' bad' : '')));
  const label = item.querySelector('.label');
  const reason = badgeReason();
  label.textContent = 'Queue';
  if (reason) label.appendChild(h('span', { class: 'qreason' + (serious ? ' bad' : ''), text: attention + ' need' + (attention === 1 ? 's' : '') + ' you' }));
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

function renderQueue(v) {
  const list = h('div', { class: 'list' });
  const stamp = h('span', { class: 'soft qstamp' });
  const refreshBtn = button('Refresh', () => refreshNow(), { icon: 'replay', cls: 'small' });
  const banner = h('div', { class: 'qbanner', style: 'display:none' });
  v.appendChild(h('div', { class: 'pagehead' }, h('h2', { text: 'Queue' }), refreshBtn, stamp));
  v.appendChild(banner);
  v.appendChild(h('div', { class: 'scroller', dataset: { marginY: '120' } }, list));
  const rows = {};
  let timer = 0, busy = false, firstLoad = true;

  const rowFor = (e) => {
    let r = rows[e.key];
    if (!r) {
      r = { title: h('span', { class: 'qtitle' }), status: h('span', { class: 'qstatus' }), detail: h('div', { class: 'qdetail soft' }), bar: h('i') };
      r.el = h('div', { class: 'qrow f', tabindex: '-1' }, h('div', { class: 'qtop' }, r.title, r.status), r.detail, h('div', { class: 'thin wide' }, r.bar));
      rows[e.key] = r;
    }
    r.title.textContent = e.title;
    r.status.textContent = e.status + (e.status === 'Downloading' && e.timeleft ? ' · ' + timeLeftText(e.timeleft) : '');
    r.status.className = 'qstatus' + (e.serious ? ' bad' : e.attention ? ' warn' : '');
    r.detail.textContent = e.attention && e.messages && e.messages.length ? e.messages[0] : e.detail;
    r.detail.className = 'qdetail ' + (e.attention && e.messages && e.messages.length ? 'qmsg' : 'soft');
    r.bar.style.width = (e.progress * 100).toFixed(1) + '%';
    r.bar.className = e.status === 'Downloading' ? 'live' : '';
    return r;
  };

  const render = (entries) => {
    const had = document.activeElement;
    const focusedIdx = list.contains(had) ? Array.prototype.indexOf.call(list.children, had) : -1;
    const keep = {};
    const els = entries.map((e) => {
      if (e.error) return h('div', { class: 'qrow f', tabindex: '-1' }, h('div', { class: 'qtitle', text: (e.service === 'RADARR' ? 'Movies: ' : 'Shows: ') + e.error }));
      keep[e.key] = true;
      return rowFor(e).el;
    });
    Object.keys(rows).forEach((k) => { if (!keep[k]) delete rows[k]; });
    if (!els.length) els.push(h('div', { class: 'empty', text: 'Nothing downloading right now.' }));
    // Put rows in order without rebuilding them, so bars slide instead of jumping and focus stays put.
    els.forEach((el, i) => { if (list.children[i] !== el) list.insertBefore(el, list.children[i] || null); });
    while (list.children.length > els.length) list.removeChild(list.lastChild);
    if (focusedIdx >= 0 && !list.contains(had)) {
      const next = list.children[Math.min(focusedIdx, list.children.length - 1)];
      if (next && next.classList.contains('f')) focus(next);
    }
  };

  const load = (nudge) => {
    clearTimeout(timer);
    if (section !== 'queue' && !firstLoad) return Promise.resolve();
    const keys = Object.keys(data.clients);
    const started = Date.now();
    if (firstLoad && !list.children.length) list.appendChild(spinner());
    const fresh = nudge ? Promise.all(keys.map((k) => data.clients[k].refreshDownloadsAndWait().catch(() => {}))) : Promise.resolve();
    return fresh.then(() => Promise.all(keys.map((k) => data.clients[k].queue().catch((e) => [{ error: e.message, service: k }]))))
      .then((parts) => {
        firstLoad = false;
        parts.forEach((p, i) => { if (!(p[0] && p[0].error)) setBadge(keys[i], p); });
        const entries = [].concat.apply([], parts);
        // Problems first, like the phone app, so they're the first thing you land on.
        entries.sort((a, b) => (b.serious ? 2 : b.attention ? 1 : 0) - (a.serious ? 2 : a.attention ? 1 : 0));
        render(entries);
        const reason = badgeReason();
        banner.textContent = reason;
        banner.className = 'qbanner' + (Object.keys(badge).some((k) => badge[k].serious) ? ' bad' : '');
        banner.style.display = reason ? '' : 'none';
        const d = new Date();
        stamp.textContent = 'Updated ' + d.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit', second: '2-digit' });
      })
      .then(() => { if (section === 'queue') timer = setTimeout(() => load(true), Math.max(1000, QUEUE_POLL_MS - (Date.now() - started))); });
  };

  function refreshNow() {
    if (busy) return;
    busy = true;
    clearTimeout(timer);
    stamp.textContent = 'Checking downloads…';
    load(true)
      .then(() => { busy = false; }, () => { busy = false; });
  }

  v._refresh = () => load(true);
  load(true);
}

// ---------- Calendar ----------

function renderCalendar(v) {
  const list = h('div', { class: 'list' });
  v.appendChild(h('div', { class: 'pagehead' }, h('h2', { text: 'Coming up' }), h('span', { class: 'soft', text: 'Next two weeks' })));
  v.appendChild(h('div', { class: 'scroller', dataset: { marginY: '120' } }, list));
  const load = () => {
    const start = new Date(); start.setHours(0, 0, 0, 0);
    const end = new Date(start.getTime() + 15 * 864e5);
    clear(list).appendChild(spinner());
    const jobs = Object.keys(data.clients).map((k) => data.clients[k].calendar(start, end).catch(() => []));
    Promise.all(jobs).then((parts) => {
      const all = [].concat.apply([], parts).sort((a, b) => a.date - b.date);
      clear(list);
      if (!all.length) { list.appendChild(h('div', { class: 'empty', text: 'Nothing scheduled in the next two weeks.' })); return; }
      let day = '';
      all.forEach((e) => {
        const d = e.date.toDateString();
        if (d !== day) {
          day = d;
          list.appendChild(h('div', { class: 'day', text: dayLabel(e.date) }));
        }
        const time = e.timed ? e.date.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' }) : '';
        list.appendChild(h('div', { class: 'qrow f', tabindex: '-1' },
          h('div', { class: 'qtop' }, h('span', { class: 'qtitle', text: e.title }), h('span', { class: 'qstatus' + (e.hasFile ? ' ok' : ''), text: e.hasFile ? 'Downloaded' : time })),
          h('div', { class: 'qdetail soft', text: e.detail })));
      });
    });
  };
  v._refresh = load;
  load();
}

function dayLabel(d) {
  const today = new Date(); today.setHours(0, 0, 0, 0);
  const diff = Math.round((new Date(d.getFullYear(), d.getMonth(), d.getDate()) - today) / 864e5);
  if (diff === 0) return 'Today';
  if (diff === 1) return 'Tomorrow';
  return d.toLocaleDateString([], { weekday: 'long', month: 'long', day: 'numeric' });
}

// ---------- Settings ----------

function renderSettings(v) {
  const draw = () => {
    // Keep the remote on the same row when a setting changes.
    const rows = v.querySelectorAll('.srow');
    const at = Array.prototype.indexOf.call(rows, document.activeElement);
    clear(v);
    v.appendChild(settingsPage(() => { buildMenu(); loadAll(); draw(); }));
    if (at >= 0) { const again = v.querySelectorAll('.srow'); focus(again[Math.min(at, again.length - 1)]); }
  };
  v._refresh = draw;
  draw();
}

const renderers = {
  movies: renderLibrary('RADARR'),
  shows: renderLibrary('SONARR'),
  search: renderSearch,
  queue: renderQueue,
  calendar: renderCalendar,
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
    // Right out of the menu goes back to where you were in the section (or its first item), opening the
    // entry first if the remote only just landed on it.
    if (dir === 'right' && shell && scope === shell.main && shell.menu.contains(document.activeElement)) {
      const a = document.activeElement;
      clearTimeout(menuTimer);
      if (a.dataset.id && a.dataset.id !== section) show(a.dataset.id, true); else enterContent();
      return;
    }
    move(dir);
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
  const home = startSection();
  if (shell.menu.contains(document.activeElement)) {
    if (section !== home) { show(home, true); return; }
    exitApp(); return;
  }
  // First Back goes to the menu, like the TV's own apps.
  const m = shell.menu.querySelector('.selected');
  if (m) { focus(m); return; }
  exitApp();
}

function exitApp() {
  try { tizen.application.getCurrentApplication().exit(); } catch (e) { toast('Press Home or Exit on the remote to leave.'); }
}

window.addEventListener('load', start);
