// Movies and Shows. Movies open on the one you are in the middle of, with its picture; then what came in last, and every
// title in a grid. Shows open on what you are watching, as wide pictures. The row the remote moves onto settles at the
// top of the list.
import { limited } from './own.js';
import { onItsWay as downloads, comingWords, STEPS } from './arriving.js';
import { data, onData, offData, reloadLibrary, reloadMatches, jfFor } from './data.js';
import { focus, preferred } from './nav.js';
import { h, clear, button, poster, name, bar, fadeLong, fit, leftText, runtimeText, spinner, emptyPage, pickPanel, toast } from './ui.js';
import { lowQuality, sizedImageUrl } from './arr.js';
import { openDetails, page } from './details.js';
import { playJellyfin } from './player.js';
import { addCollection, followCollection } from './manage.js';
import { Picks, tickMark, selectButton, fillBar, titleActs } from './bulk.js';
import { shell, syncBar, stopPicking, backFromPicking } from './shell.js';
import { look } from './look.js';

// What the library can show; the same choices as on the phone, kept between launches.
const VIEWS = [['home', 'Home'], ['all', null], ['have', 'On disk'], ['missing', 'Missing'], ['unwatched', 'Unwatched'], ['low', 'Cam and telesync copies'], ['collections', 'Collections']];
const nounOf = (service) => (service === 'RADARR' ? 'movies' : 'shows');
const viewName = (id, service) => (id === 'all' ? 'All ' + nounOf(service) : VIEWS.filter((v) => v[0] === id)[0][1]);

export function sortTitle(it) { return it.title.toLowerCase().replace(/^the /, ''); }
function byTitle(a, b) { return sortTitle(a) < sortTitle(b) ? -1 : sortTitle(a) > sortTitle(b) ? 1 : 0; }
const newest = (list) => list.slice().sort((a, b) => ((b.raw.added || '') > (a.raw.added || '') ? 1 : (b.raw.added || '') < (a.raw.added || '') ? -1 : 0));

// ---------- What a title says under its picture ----------

// Where each title's line is on screen, so a download's progress can be written into it.
const lines = {};             // item key -> [element]
let percent = {};             // item key -> how far its download is

/** The line under a poster, the thing you'd most want to know first: arriving, how much is left, missing, watched or on disk. */
export function tileStatus(it) {
  const jf = jfFor(it), now = jf && data.matches ? data.matches.current(jf) || jf : jf, st = it.raw && it.raw.statistics, low = lowQuality(it);
  const left = now && now.type !== 'Episode' ? leftText(now) : '';
  let text;
  if (percent[it.key] != null) text = comingWords(percent[it.key]);
  else if (left) text = left;
  else if (it.service === 'SONARR' && st && st.episodeCount > 0) text = st.episodeFileCount ? st.episodeFileCount + ' of ' + st.episodeCount + ' on disk' : 'Missing';
  else if (low) text = /tele/i.test(low) ? 'Telesync copy' : 'Cam copy';
  else if (jf && jf.played && !it.missing) text = 'Watched';
  else text = it.missing ? it.status || 'Missing' : 'On disk';
  return { text, hot: percent[it.key] != null || /^Missing$|left$/.test(text) };
}

export function setPercent(service, entries) {
  const next = {};
  Object.keys(percent).forEach((k) => { if (k.indexOf(service) !== 0) next[k] = percent[k]; });
  entries.forEach((e) => { if (e.phase === 'downloading' && e.itemId) { const k = service + ':' + e.itemId; const n = Math.round(e.progress * 100); next[k] = e.step && (next[k] == null || STEPS[next[k]]) ? e.step : Math.max(+next[k] || 0, n); } });
  const touched = Object.keys(Object.assign({}, percent, next)).filter((k) => percent[k] !== next[k]);
  percent = next; downloads.percent = next;
  if (service === 'SONARR') {
    downloads.episodes = {};
    entries.forEach((e) => { if (e.phase === 'downloading' && e.episodeId) downloads.episodes[e.episodeId] = e.step || Math.round(e.progress * 100); });
  }
  touched.forEach((k) => (lines[k] || []).forEach((l) => { const st = tileStatus(l._item); l.textContent = st.text; l.classList.toggle('hot', st.hot); }));
}

// ---------- The rows ----------

/** Gives the pictures of rows near [row] their address; the rest wait, so a big library opens fast. */
function loadNear(rows, row) {
  const all = rows.children, at = Math.max(0, Array.prototype.indexOf.call(all, row));
  for (let i = Math.max(0, at - 2); i < Math.min(all.length, at + 4); i++) {
    if (all[i]._loaded) continue;
    all[i]._loaded = true;
    Array.prototype.forEach.call(all[i].querySelectorAll('img[data-src]'), (img) => { img.src = img.dataset.src; img.removeAttribute('data-src'); });
    fadeLong(all[i]);
  }
}

/** The list that holds a page's rows. */
function rowList(v) {
  const rows = h('div', { class: 'librows' }), scroller = h('div', { class: 'rows', dataset: { snapTop: '20' } }, rows);
  v.appendChild(scroller);
  rows.addEventListener('focusin', (e) => { const r = e.target.closest('[data-row]'); if (r) loadNear(rows, r); });
  return { rows, scroller };
}

/** One poster of a row; [picks] puts a tick on it. */
function tile(it, onOpen, picks, status) {
  const c = poster(it, () => onOpen(it), null, { lazy: true, status: status || tileStatus(it) }), box = c.firstChild;
  box._item = c.lastChild._item = it;
  if (picks) { box.appendChild(tickMark()); c.classList.toggle('picked', picks.has(it.key)); }
  if (!status) (lines[it.key] = (lines[it.key] || []).filter((l) => document.body.contains(l))).push(c.lastChild);
  return c;
}

/** A wide picture with a name and a line under it. */
export function wideCard(src, title, sub, onClick, o) {
  o = o || {};
  const img = src ? h('img', { alt: '', decoding: 'async' }) : null;
  if (img) { img.dataset.src = src; img.onerror = () => img.remove(); }
  const shot = h('div', { class: 'shot f', tabindex: '-1' }, img, o.progress ? bar(o.progress) : null);
  shot.addEventListener('click', onClick);
  return h('div', { class: 'card wide' + (o.cls ? ' ' + o.cls : '') }, shot, name(title), h('div', { class: 'csub' + (/left$/.test(sub) ? ' hot' : ''), text: sub }));
}

/** Something you are in the middle of. */
function watchCard(it, onOpen) {
  const now = data.matches.current(jfFor(it)), ep = now && now.type === 'Episode', left = leftText(now);
  const at = ep && now.episode != null ? 'episode ' + now.episode : '';
  const src = ep && now.hasPrimary ? data.jf.imageUrl(now.id, 320) : it.fanart ? sizedImageUrl(it.fanart, 780) : it.poster;
  const c = wideCard(src, it.title, at && !left ? 'Next: ' + at : [at && at.charAt(0).toUpperCase() + at.slice(1), left].filter(Boolean).join(' · ') || 'Next episode', () => onOpen(it), { progress: now && now.canResume ? now.progress : 0 });
  c.firstChild._item = it;
  return c;
}

const shelf = (key, ...lines) => h('div', { dataset: { row: key } }, lines);
const line = (cls, ...inside) => h('div', { class: 'line ' + cls, dataset: { line: '' } }, inside);

export function renderLibrary(service) {
  const movies = service === 'RADARR', what = nounOf(service), KEEP = 'plundarr.view.' + service;
  return (v) => {
    let last = '', view = movies ? 'all' : 'home', hero = null, only = false;
    // Unwatched only: narrows On disk, Missing and Cam copies.
    const canNarrow = () => !!data.jf && (view === 'have' || view === 'missing' || view === 'low'), narrowed = () => only && canNarrow();
    // Something missing that Jellyfin doesn't know hasn't been watched either.
    const unseen = (it) => { const jf = jfFor(it); return jf ? (jf.isSeries && jf.unplayed != null ? jf.unplayed > 0 : !jf.played) : it.missing; };
    try { const was = localStorage.getItem(KEEP); if (VIEWS.some((x) => x[0] === was)) view = was; } catch (e) { /* first time */ }
    const picks = v._picks = new Picks();
    const art = h('div', { class: 'art' });
    v.appendChild(art);
    const { rows, scroller } = rowList(v);
    const all = () => (movies ? data.movies : data.shows) || [];
    const active = () => shell.section === (movies ? 'movies' : 'shows');
    const allowed = (list) => VIEWS.filter(([id]) => (id === 'unwatched' ? !!data.jf : id === 'low' ? movies && list.some(lowQuality) : id === 'collections' ? movies : true));
    const flip = (it) => { picks.toggle(it.key); mark(); };
    const open = (it) => (picks.on ? flip(it) : it.group ? openCollection(it.group) : openDetails(it));
    const redraw = (k) => { last = ''; draw(); if (k) { const b = rows.querySelector('[data-k="' + k + '"]'); if (b) focus(b); } };

    const sorted = (list) => {
      const pick = view === 'have' ? (it) => !it.missing : view === 'missing' ? (it) => it.missing : view === 'low' ? lowQuality : view === 'unwatched' ? unseen : () => true;
      return list.filter((it) => pick(it) && (!narrowed() || unseen(it))).sort(byTitle);
    };

    /** A heading; the first one of a page has what it shows, Select and (over the grid) Refresh at the right. */
    const heading = (text, big, head) => {
      if (big && picks.on && !rows.firstChild) return null;   // the count takes its place
      const key = (b, k) => { b.dataset.k = k; return b; };
      return line('headrow' + (big ? ' gridhead' : ''), h('h3', { text }), head && !picks.on ? [
        view === 'low' && !limited() ? upgradeAllButton(all().filter(lowQuality)) : null,
        key(button(viewName(view === 'low' ? 'low' : view, service).replace(' and telesync', ''), choose, { after: 'dn', small: true }), 'view'),
        view !== 'collections' ? selectButton(() => { picks.on = true; redraw(); const p = rows.querySelector('.poster.f'); if (p) focus(p); }) : null,
        big && view !== 'low' ? key(button('Refresh', () => { toast('Asking ' + (movies ? 'Radarr' : 'Sonarr') + ' again'); reloadLibrary(service); reloadMatches(); }, { icon: 'restart', small: true }), 'again') : null,
      ] : null);
    };
    const short = () => viewName(view, service).replace(' and telesync', '');
    const choose = () => pickPanel(movies ? 'Which movies?' : 'Which shows?', allowed(all()).map(([id]) => [id, viewName(id, service)]), view, (id) => {
      if (id === view) return;
      view = id; try { localStorage.setItem(KEEP, id); } catch (e) { /* full */ }
      redraw('view');
    }, null, canNarrow() ? [{ label: 'Unwatched only', sub: 'In “' + short() + '”', on: only, set: () => { only = !only; redraw('view'); } }] : null);

    const grid = (list, title, head) => {
      const n = look.columns;
      for (let i = 0; i < list.length; i += n) rows.appendChild(shelf('all' + i, i ? null : heading(title, true, head), i || view !== 'low' || picks.on ? null : h('div', { class: 'line note', text: (list.length === 1 ? '1 cinema recording.' : list.length + ' cinema recordings.') + ' Upgrade looks for a proper copy.' }), line('cards', list.slice(i, i + n).map((it) => tile(it, open, picks.on ? picks : null)))));
      if (!list.length) rows.appendChild(shelf('none', heading(title, true, head), !narrowed() && view === 'missing' ? emptyPage('complete', 'Nothing is missing') : view === 'unwatched' ? emptyPage('watched', "You've watched everything") : h('div', { class: 'line note', text: view === 'collections' ? 'Radarr lists a collection once a movie from it is in your library.' : 'None right now.' })));
    };

    const heroRow = (it) => {
      const jf = jfFor(it), now = data.matches.current(jf) || jf, key = (b, k) => { b.dataset.k = k; b._item = it; return b; };
      const r = shelf('hero', line('hero', h('div', { class: 'over', text: 'Continue watching' }), h('h1', { text: it.title }), h('div', { class: 'meta', text: [it.year, (it.genres || [])[0], leftText(now)].filter(Boolean).join(' · ') }),
        h('div', { class: 'buttons' }, key(button('Resume', () => playJellyfin(jf, true), { icon: 'play' }), 'resume'), key(button('Start over', () => playJellyfin(jf, false), { icon: 'restart' }), 'over'))));
      return r;
    };

    const fill = (list) => {
      const resume = data.matches ? list.filter((it) => data.matches.inProgress(jfFor(it))).sort((a, b) => data.matches.lastWatched(jfFor(b)) - data.matches.lastWatched(jfFor(a))) : [];
      hero = movies && view === 'all' && !picks.on ? resume[0] || null : null;
      if (picks.on) { grid(sorted(list), null, false); return; }
      if (view === 'collections') {
        const cols = collectionEntries(list);
        if (!cols.length) { grid([], 'Collections', true); return; }
        for (let i = 0; i < cols.length; i += 3) rows.appendChild(shelf('all' + i, i ? null : heading('Collections', true, true), line('cards', cols.slice(i, i + 3).map((c) => { const w = wideCard(c.fanart || c.poster, c.title, c.status, () => open(c), { cls: 'colcard' }); w.firstChild._item = c; return w; }))));
      } else if (view === 'home') {
        if (resume.length) rows.appendChild(shelf('resume', heading('Continue watching', false, true), line('cards scroll wides', resume.slice(0, 30).map((it) => watchCard(it, open)))));
        const recent = newest(list).slice(0, look.columns * 5), n = look.columns;
        for (let i = 0; i < recent.length; i += n) rows.appendChild(shelf('recent' + i, i ? null : heading('Recently added', false, !resume.length), line('cards', recent.slice(i, i + n).map((it) => tile(it, open)))));
      } else {
        if (hero) {
          rows.appendChild(heroRow(hero));
          const r = shelf('recent', heading('Recently added', false, true), line('cards scroll short', newest(list).filter((it) => resume.indexOf(it) < 0).slice(0, 30).map((it) => tile(it, open))));
          r.dataset.atTop = '';
          rows.appendChild(r);
          if (resume.length > 1) rows.appendChild(shelf('also', heading('Also started', false, false), line('cards scroll wides', resume.slice(1).map((it) => watchCard(it, open)))));
        }
        grid(sorted(list), short() + (narrowed() ? ', unwatched' : ''), true);
      }
    };

    const draw = () => {
      const sig = [data.version, look.all.posters, picks.on, view].join();
      if (last === sig) return;
      last = sig;
      const list = movies ? data.movies : data.shows, err = movies ? data.movieError : data.showError;
      // Keep the remote on the same title when the rows are rebuilt.
      const a = document.activeElement, mine = a && v.contains(a), had = mine && a._item, rowOf = had && a.closest('[data-row]'), hadRow = rowOf && rowOf.dataset.row, hadKey = mine && a.dataset.k;
      clear(rows);
      scroller._gscrollTop = null; scroller.scrollTop = 0;
      hero = null;
      rows.style.setProperty('--cw', (1728 - 24 * (look.columns - 1)) / look.columns + 'px');
      rows.style.setProperty('--ch', Math.round((1728 - 24 * (look.columns - 1)) / look.columns * 200 / 134) + 'px');
      const say = (el) => { rows.appendChild(el); picture(); if (active() && (mine || !a || a === document.body)) focus(preferred(v) || preferred(shell.top)); };
      if (!list) { rows.appendChild(spinner()); picture(); return; }
      if (err && !list.length) {
        const status = /\b[45]\d\d\b/.test(err), again = button('Try again', () => { data[movies ? 'movies' : 'shows'] = null; last = ''; draw(); reloadLibrary(service); }, { icon: 'restart', w: 360 });
        say(emptyPage(status ? 'srv' : 'offline', status ? (movies ? 'Radarr' : 'Sonarr') + " didn't open the library" : "Can't reach your " + what, status ? err : '', [again, button('Servers', () => shell.show('settings', true), { icon: 'set', w: 320 })]));
        return;
      }
      if (!list.length) { say(emptyPage('empty', 'Nothing here yet', '', [button('Search', () => shell.show('search', true), { icon: 'search' })])); return; }
      if (!allowed(list).some((x) => x[0] === view)) view = 'all';
      fill(list);
      if (data.matchesError && !data.matches) rows.firstChild.insertBefore(h('div', { class: 'line note', text: data.matchesError }), rows.firstChild.firstChild.nextSibling);
      picture();
      if (active()) syncBar();
      loadNear(rows, rows.firstChild);
      const h1 = rows.querySelector('.hero h1'); if (h1 && active()) fit(h1, 0.5);
      if (!active() || !(mine || !a || a === document.body)) return;
      const same = had && Array.prototype.filter.call(rows.querySelectorAll('.f'), (b) => b._item && b._item.key === had.key && (!hadKey || b.dataset.k === hadKey) && b.closest('[data-row]').dataset.row === hadRow)[0];
      // Until a key is pressed the remote belongs on the first thing, also when Continue watching arrives later.
      focus((shell.lastKeyAt && (same || (hadKey && rows.querySelector('[data-k="' + hadKey + '"]')))) || firstThing());
    };
    const firstThing = () => rows.querySelector('.hero .btn, .poster.f, .shot.f') || preferred(v);
    const picture = () => { art.style.backgroundImage = hero && hero.fanart ? 'url("' + sizedImageUrl(hero.fanart, 1280) + '")' : ''; v.classList.toggle('away', !hero); };
    rows.addEventListener('focusin', (e) => { const w = e.target.closest('[data-row]'), r = w && w.dataset.row; v.classList.toggle('away', !hero || (r !== 'hero' && r !== 'recent')); });

    const mark = () => { Array.prototype.forEach.call(rows.querySelectorAll('.poster.f'), (b) => b.parentNode.classList.toggle('picked', picks.has(b._item.key))); syncBar(); };
    v._enter = firstThing;
    v._refresh = draw;
    v._redraw = () => redraw();
    v._back = () => backFromPicking(v);
    v._fillBar = (box) => {
      const items = all().filter((it) => picks.has(it.key));
      fillBar(box, items.length, titleActs(items, service, () => { if (picks.on) stopPicking(v); }), {
        done: () => stopPicking(v), all: () => { picks.set(sorted(all()).map((it) => it.key)); mark(); }, none: () => { picks.set([]); mark(); },
      });
    };
    // Redraw when data arrives, but not under the viewer's feet: while you are browsing it waits until the remote has
    // been still for 3 s (the remote stays on the same title).
    let timer = 0;
    const whenStill = () => {
      clearTimeout(timer);
      const quiet = Date.now() - shell.lastKeyAt;
      if (quiet < 3000 && v.contains(document.activeElement)) { timer = setTimeout(whenStill, 3000 - quiet + 50); return; }
      draw();
    };
    onData(() => { if (!shell.up || shell.views[movies ? 'movies' : 'shows'] !== v) return; if (!v.contains(document.activeElement) || !rows.querySelector('.poster')) draw(); else whenStill(); });
    draw();
  };
}

/** Upgrades each cinema recording in turn, then says how it went. */
function upgradeAllButton(items) {
  let busy = false;
  const b = button('Upgrade all', () => {
    const client = data.clients.RADARR;
    if (busy || !client) return;
    busy = true;
    client.upgradeAll(items, (n, total) => setText('Upgrading ' + n + ' of ' + total)).then((msg) => toast(msg), (e) => toast(e.message)).then(() => { busy = false; setText('Upgrade all'); });
  }, { icon: 'up', small: true });
  const setText = (t) => { const l = b.querySelector('.label'); l.textContent = t; l.dataset.t = t; };
  b.dataset.k = 'upgrade';
  return b;
}

// ---------- Collections ----------

function colId(it) { return it.raw && it.raw.collection && it.raw.collection.tmdbId > 0 ? it.raw.collection.tmdbId : null; }
function byYear(a, b) { return ((a.year || 9999) - (b.year || 9999)) || (a.title.toLowerCase() < b.title.toLowerCase() ? -1 : 1); }
function membersOf(id) { return (data.movies || []).filter((m) => colId(m) === id).sort(byYear); }
const colName = (c, first) => ((c && c.title) || first.raw.collection.title || 'Collection').replace(/ Collection$/, '');
function missingOf(c) {
  const owned = {};
  (data.movies || []).forEach((m) => { if (m.raw.tmdbId) owned[m.raw.tmdbId] = true; });
  return c ? c.movies.filter((m) => !owned[m.raw.tmdbId]).sort(byYear) : [];
}
const howMany = (c, have) => (c ? c.movies.length - missingOf(c).length + ' of ' + c.movies.length : have.length) + ' in your library';

/** One picture per collection with a movie in [list], in title order. */
function collectionEntries(list) {
  const groups = {};
  list.forEach((m) => { const id = colId(m); if (id) (groups[id] = groups[id] || []).push(m); });
  return Object.keys(groups).map((id) => {
    const have = groups[id].sort(byYear), c = (data.collections || {})[id];
    return { service: 'RADARR', key: 'col:' + id, group: Number(id), title: colName(c, have[0]), poster: (c && c.poster) || have[0].poster, fanart: (c && c.fanart) || have[0].fanart, status: howMany(c, have), raw: {} };
  }).sort(byTitle);
}

function openCollection(id) {
  page('colpage', (el) => {
    const picks = new Picks(), art = h('div', { class: 'art' }), facts = h('div', { class: 'facts' }), selbar = h('div', { class: 'selbar' });
    [art, facts, selbar].forEach((x) => el.appendChild(x));
    const { rows, scroller } = rowList(el);
    let dirty = false;
    const stop = () => { const inBar = selbar.contains(document.activeElement); picks.stop(); draw(); if (inBar || !el.contains(document.activeElement)) focus(facts.querySelector('[data-k="select"]') || preferred(el)); };
    const mark = () => {
      el.classList.toggle('picking', picks.on);
      Array.prototype.forEach.call(rows.querySelectorAll('.poster.f'), (b) => b.parentNode.classList.toggle('picked', picks.has(b._item.key)));
      if (!picks.on) { clear(selbar); return; }
      const have = membersOf(id), items = have.filter((it) => picks.has(it.key));
      fillBar(selbar, items.length, titleActs(items, 'RADARR', () => { if (picks.on) stop(); }), { done: stop, all: () => { picks.set(have.map((it) => it.key)); mark(); }, none: () => { picks.set([]); mark(); } });
    };
    const draw = () => {
      const a = document.activeElement, mine = a && el.contains(a), hadKey = mine && a.dataset.k, had = mine && a._item;
      const have = membersOf(id), c = (data.collections || {})[id];
      if (!have.length) { setTimeout(() => el._back(), 0); return; }
      const missing = missingOf(c), src = (c && c.fanart) || have[0].fanart, name = colName(c, have[0]);
      if (src) art.style.backgroundImage = 'url("' + sizedImageUrl(src, 1280) + '")';
      const key = (b, k) => { b.dataset.k = k; return b; };
      clear(facts);
      [h('h1', { text: name }), h('div', { class: 'meta', text: howMany(c, have) }), h('div', { class: 'buttons' },
        missing.length ? key(button(missing.length === 1 ? 'Add the missing one' : 'Add the ' + missing.length + ' missing', () => addCollection(c, name, missing), { icon: 'down' }), 'add') : null,
        c && !limited() ? key(button(c.monitored ? 'Following' : 'Follow', () => followCollection(c, name), { icon: c.monitored ? 'markf' : 'mark' }), 'follow') : null,
        have.length > 1 ? key(button('Select', () => { picks.on = true; draw(); const p = rows.querySelector('.poster.f'); if (p) focus(p); }, { icon: 'check' }), 'select') : null)].forEach((x) => facts.appendChild(x));
      fit(facts.firstChild, 0.5);
      clear(rows); scroller._gscrollTop = null; scroller.scrollTop = 0;
      const go = (it) => { if (picks.on) { picks.toggle(it.key); mark(); } else openFromCollection(it); };
      const group = (title, list, away) => h('div', { class: 'colgroup' }, h('h3', { text: title }), h('div', { class: 'cards' }, list.map((it) => tile(it, go, picks.on && !away ? picks : null, away ? { text: [it.year, runtimeText(it.runtime)].filter(Boolean).join(' · ') || 'Not out yet' } : null))));
      rows.appendChild(h('div', { dataset: { row: 'all' } }, h('div', { class: 'line cards scroll', dataset: { line: '' } }, group('In your library', have), missing.length && !picks.on ? group('Not in your library', missing, true) : null)));
      loadNear(rows, rows.firstChild);
      mark();
      if (!mine) return;
      const again = hadKey ? facts.querySelector('[data-k="' + hadKey + '"]') : had && Array.prototype.filter.call(rows.querySelectorAll('.f'), (b) => b._item.raw.tmdbId === had.raw.tmdbId)[0];
      focus(again || preferred(el));
    };
    // After adding a movie from here the library reloads: redraw now if the remote is on this page, otherwise once it
    // comes back to it.
    const onChange = () => { dirty = true; if (el.contains(document.activeElement)) { dirty = false; draw(); } };
    el.addEventListener('focusin', () => { if (dirty) { dirty = false; draw(); } });
    onData(onChange);
    el._onClose = () => offData(onChange);
    const leave = el._back;
    el._back = () => { if (!picks.on) leave(); else if (selbar.contains(document.activeElement)) stop(); else focus(selbar.querySelector('[data-k="done"]')); };
    draw();
  });
}

/** A movie in a collection: its page, or for one not in the library yet, Radarr's lookup of it (ready to add). */
function openFromCollection(it) {
  if (it.inLibrary) { openDetails(it); return; }
  const c = data.clients.RADARR, opts = { onAdded: () => reloadLibrary('RADARR') };
  if (!c) { openDetails(it, opts); return; }
  c.lookupTmdb(it).then((full) => openDetails(full, opts), () => openDetails(it, opts));
}
