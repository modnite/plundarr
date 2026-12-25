// Full-screen title page: facts, Play/Resume through Jellyfin, episodes, add, search and monitoring.
import { data, jfFor, onData, offData, reloadLibrary, reloadMatches } from './data.js';
import { focus, preferred, topScope } from './nav.js';
import { h, clear, button, setLabel, panel, prow, pickPanel, bar, toast, clock, runtimeText, minutesText, leftText } from './ui.js';
import { playJellyfin } from './player.js';
import { lowQuality, formatBytes, nothingToSearch } from './arr.js';
import { addTitle, releasesPanel, chooseEpisode, filesPanel } from './manage.js';
import { arriving, findNow, arrivingWords, onItsWay as downloads, whyNot, playArriving } from './arriving.js';
import { Picks, tickMark, fillBar, askPanel, askMonitor, askWatched, markWatched, plural, titleActs } from './bulk.js';

/** Opens a page over everything else. Back (or close()) removes it and puts focus back. */
export function page(cls, build) {
  const before = document.activeElement;
  const el = h('div', { class: 'page scope ' + (cls || '') });
  const close = () => {
    el.remove();
    if (el._onClose) el._onClose();
    if (before && document.body.contains(before)) focus(before); else focus(preferred(topScope()));
  };
  el._back = close;
  build(el, close);
  document.body.appendChild(el);
  setTimeout(() => focus(preferred(el)), 0);
  return el;
}

const upgradesRunning = {};   // by title, so a page opened again still knows

/** The page of one title, with everything you can do with it in sight. A show has its seasons and episodes underneath. */
export function openDetails(item, opts) {
  opts = opts || {};
  const client = data.clients[item.service];
  page('details', (el, closePage) => {
    const body = h('div', { class: 'dbody' });
    el.appendChild(h('div', { class: 'dscroll', dataset: { marginY: '110' } }, body));
    let cast = [], show = null, season = null, nextEp = null, searching = false, drawnFor = '', lastButton = null, showError = null, coming = [], starting = false, timer = 0;
    const picks = new Picks();
    const isShow = () => item.service === 'SONARR' && item.inLibrary && !!item.id;
    const stateOf = (jf) => (jf ? [jf.id, jf.positionTicks, jf.played].join(':') : '') + '|' + !!data.jf + '|' + [item.id, item.monitored, item.missing, item.raw.qualityProfileId, item.raw.path, item.raw.movieFile && item.raw.movieFile.id].join(':');

    const search = () => {
      if (searching) return;
      if (nothingToSearch(item)) { toast('Nothing in this show is monitored, so there is nothing to search for.'); return; }
      searching = true;
      toast('Searching for ' + item.title);
      (item.service === 'RADARR' ? findNow(client, { movieId: item.id }, item.title) : client.searchNow(item).then(() => 'Searching for missing episodes of ' + item.title)).then(toast, (e) => toast(e.message)).then(() => { searching = false; });
    };
    const setMonitored = () => client.setMonitored(item, !item.monitored).then((updated) => {
      toast(updated.monitored ? 'Monitoring ' + item.title : 'Stopped monitoring ' + item.title);
      reloadLibrary(item.service);
      item = updated;
      draw();
    }, (e) => toast(e.message));
    const upgrade = (b) => {
      if (upgradesRunning[item.key]) return;
      const key = item.key, name = item.title;
      upgradesRunning[key] = true;
      setLabel(b, 'Searching');
      toast('Looking for an upgrade. This can take a minute.');
      client.upgrade(item).then((r) => {
        toast(r.result === 'grabbed' ? name + ': downloading ' + r.quality + '. It replaces the old copy when done.'
          : r.result === 'busy' ? name + ': already downloading.' : name + ': no better release yet.');
      }, (e) => toast("Couldn't search for an upgrade: " + e.message)).then(() => { delete upgradesRunning[key]; if (document.body.contains(el) && !picks.on) draw(); });
    };

    const castPanel = () => panel('Actors', (box, p) => cast.forEach((c, i) => {
      const photo = h('span', { class: 'face' });
      if (c.photo) photo.style.backgroundImage = 'url("' + c.photo + '")';
      const r = prow(c.name, () => p.close(), { sub: c.character, last: i === cast.length - 1 });
      r.insertBefore(photo, r.firstChild);
      box.appendChild(r);
    }));

    /** The rest of what you can do with a title in the library. */
    /** An episode there is nothing to play of. */
    const episodePanel = (e, why) => panel((e.number == null ? '' : e.number + '. ') + e.title, (box, p) => {
      const a = e.sonarr && coming.filter((x) => x.episode && x.episode.id === e.sonarr.id)[0];
      box.appendChild(h('p', { class: 'pnote', text: a ? arrivingWords(a) + (a.state === 'ready' ? '' : '. ' + whyNot(a)) : why }));
      if (a && a.state === 'ready') box.appendChild(prow('Play now', () => { p.close(); playComing(a); }, { icon: 'play' }));
      box.appendChild(prow('Search', () => { p.close(); toast('Searching for ' + e.title); findNow(client, { episodeId: e.sonarr.id }, e.title).then(toast, (x) => toast(x.message)); }, { icon: 'search' }));
      box.appendChild(prow('Choose a release', () => { p.close(); releasesPanel(client, { episodeId: e.sonarr.id }, item.title + ', ' + seasonName(e.sonarr.season) + ', ' + e.number + '. ' + e.title); }, { icon: 'download', last: true }));
    });

    /** What can be done with the picked episodes. */
    const episodeActs = (list) => {
      const known = list.filter((e) => e.sonarr), ids = known.map((e) => e.sonarr.id), seen = list.filter((e) => e.jf), n = plural(list.length, 'episode');
      const files = known.map((e) => e.sonarr.fileId).filter((x, i, a) => x && a.indexOf(x) === i);
      const fail = (e) => toast(e.message);
      const done = (text, changed) => { toast(text); picks.stop(); if (changed) reloadLibrary('SONARR'); loadShow('select'); };
      return [
        ['Search', () => client.searchEpisodes(ids).then(() => done('Searching for ' + n), fail), !ids.length],
        ['Monitor', () => askMonitor((v) => client.monitorEpisodes(ids, v).then(() => done((v ? 'Monitoring ' : 'Stopped monitoring ') + n), fail)), !ids.length],
        data.jf && ['Watched', () => askWatched((v) => markWatched(seen.map((e) => e.jf.id), v).then((bad) => { done('Marked ' + plural(seen.length - bad, 'episode') + ' as ' + (v ? 'watched' : 'not watched')); reloadMatches(); })), !seen.length],
        ['Delete files', () => askPanel('Delete ' + plural(files.length, 'file') + '?', 'This is permanent. The episodes stay in Sonarr as missing.', 'Delete', () => client.deleteEpisodeFiles(files).then(() => done(plural(files.length, 'file') + ' deleted', true), fail)), !files.length],
      ];
    };

    /**
     * Everything you can do with the title, in sight. A movie has two rows: watching it, then looking after it
     * (with how far you are between them). A show has it all in one, above its episodes.
     */
    /** The download to offer: the movie, or of a show the first episode on its way. */
    const comingUp = () => (jfFor(item) && !isShow() || isShow() && nextEp ? null : coming.slice().sort((a, b) => (a.episode ? a.episode.season * 1e4 + a.episode.episode : 0) - (b.episode ? b.episode.season * 1e4 + b.episode.episode : 0))[0] || null);
    const playComing = (a) => { if (starting) return; starting = true; draw(); playArriving(client, a).then(() => { starting = false; if (document.body.contains(el)) draw(); }); };
    const codeOf = (a) => (a.episode ? ' S' + ('0' + a.episode.season).slice(-2) + 'E' + ('0' + a.episode.episode).slice(-2) : '');
    let seenPct = downloads.percent[item.key];
    const watchComing = () => {
      clearTimeout(timer);
      if (!document.body.contains(el)) return;
      const again = (ms) => { timer = setTimeout(watchComing, ms); };
      if (!client || !item.inLibrary || (item.service === 'RADARR' && !item.missing)) { again(10000); return; }
      arriving(client, item).then((l) => {
        const sig = (x) => JSON.stringify(x.map((a) => [a.hash, a.file, a.state, Math.round(a.progress * 100), Math.ceil(a.left / 60)])), pct = downloads.percent[item.key], changed = sig(l) !== sig(coming) || pct !== seenPct;
        seenPct = pct;
        coming = l;
        if (changed && !picks.on && document.body.contains(el)) draw();
        again(2500);
      }, () => again(10000));
    };
    const buttons = () => {
      const jf = jfFor(item), a = comingUp(), low = item.service === 'RADARR' && item.inLibrary && lowQuality(item);
      const watch = [], care = [], size = { cls: isShow() ? '' : 'big' };
      const main = (label, go, name) => { const b = button(label, go, Object.assign({ icon: name, kind: 'primary' }, size)); b.dataset.autofocus = ''; watch.push(b); };
      const over = (go) => watch.push(button('Start over', go, Object.assign({ icon: 'restart' }, size)));
      if (a) {
        if (a.state === 'ready' && !starting) main('Play now' + codeOf(a), () => playComing(a), 'play');
        else watch.push(h('div', { class: 'btn off' + (isShow() ? '' : ' big') }, h('span', { class: 'label', text: starting ? 'Starting' : whyNot(a) })));
      } else if (jf && jf.isPlayable) {
        main(jf.canResume ? 'Resume from ' + clock(jf.positionTicks) : jf.played ? 'Play again' : 'Play', () => playJellyfin(jf, jf.canResume), 'play');
        if (jf.canResume) over(() => playJellyfin(jf, false));
      } else if (jf && jf.isSeries) {
        main(nextEp ? (nextEp.canResume ? 'Resume ' : 'Play ') + nextEp.label : 'Play', () => playItem(item, jf, true), 'play');
        if (nextEp && nextEp.canResume) over(() => playJellyfin(nextEp, false));
      } else if (!item.inLibrary && client) main('Add', () => addTitle(client, item, (added) => { if (opts.onAdded) opts.onAdded(); item = added; start(); draw(); }), 'plus');
      else if (item.inLibrary && client) main('Search', search, 'search');
      if (item.inLibrary && client) {
        care.push(button(item.monitored ? 'Monitored' : 'Monitor', () => setMonitored(), { icon: item.monitored ? 'check' : 'bookmark' }));
        if (jf || a) care.push(button('Search', search, { icon: 'search' }));
        if (low || (item.service === 'RADARR' && !item.missing)) care.push(button(upgradesRunning[item.key] ? 'Searching' : 'Upgrade', upgrade, { icon: 'upgrade' }));
      }
      if (cast.length) care.push(button('Actors', castPanel, { icon: 'people' }));
      // Looking after the title itself has a row of its own. Nothing is behind a menu.
      const keep = [];
      if (item.inLibrary && client) {
        const acts = {};
        titleActs([item], item.service, (gone) => { if (gone) closePage(); }).filter(Boolean).forEach(([label, f, off]) => { if (!off) acts[label] = f; });
        if (acts.Watched) (isShow() ? keep : watch).push(button('Watched', acts.Watched, Object.assign({ icon: 'eye' }, size)));
        if (acts.Quality) keep.push(button('Quality', acts.Quality, { icon: 'film' }));
        keep.push(button('Releases', () => { if (isShow()) chooseEpisode(client, item, show); else releasesPanel(client, { movieId: item.id }, item.title); }, { icon: 'download' }));
        if (isShow() ? ((item.raw.statistics || {}).episodeFileCount || 0) > 0 : !item.missing) keep.push(button('Files', () => filesPanel(client, item, () => { reloadLibrary(item.service); if (isShow()) loadShow(); }), { icon: 'folder' }));
        if (acts.Remove) keep.push(button('Remove', acts.Remove, { icon: 'trash' }));
      }
      const under = keep.length ? h('div', { class: 'buttons keep' }, keep) : null;
      if (isShow()) return [h('div', { class: 'buttons' }, watch, care), under];
      return [watch.length ? h('div', { class: 'buttons' }, watch) : null, a ? bar(a.progress, 'dprog') : jf && jf.canResume && jf.progress ? bar(jf.progress, 'dprog') : null, care.length ? h('div', { class: 'buttons' }, care) : null, under];
    };

    /** Why there is no Play button, when that isn't obvious. */
    const noPlay = () => (!item.inLibrary || jfFor(item) || item.missing && item.service === 'RADARR' || downloads.percent[item.key] != null ? ''
      : !data.jf ? 'Sign in to Jellyfin in Settings to play here.' : data.matches ? "Jellyfin doesn't have this yet." : '');

    /** Which button of which row, so a button that comes or goes in one row doesn't move the remote in another. */
    const buttonAt = (b) => { const row = b.closest('.buttons'), i = (l, x) => Array.prototype.indexOf.call(l, x); return row ? [i(body.querySelectorAll('.buttons'), row), i(row.querySelectorAll('.f'), b)] : null; };
    const sameButton = (p) => { const row = p && body.querySelectorAll('.buttons')[p[0]], l = row ? row.querySelectorAll('.f') : []; return l[Math.min(p ? p[1] : 0, l.length - 1)]; };

    const draw = (toEpisode) => {
      const jf = jfFor(item);
      drawnFor = stateOf(jf);
      const mine = el.contains(document.activeElement);
      const at = mine ? buttonAt(document.activeElement) : null;
      // Below a grey button the remote waits for it. Any other button is found again by its name, as the main one comes and goes.
      const waits = mine && !!body.querySelector('.buttons .off') && body.querySelector('.buttons .f') === document.activeElement;
      const name = at && !document.activeElement.classList.contains('primary') ? document.activeElement.textContent : null;
      const onSelect = mine && !!document.activeElement.closest('.epbar .btn'), onSeason = mine && !!document.activeElement.closest('.season');
      const card = mine ? Array.prototype.indexOf.call(body.querySelectorAll('.epthumb'), document.activeElement) : -1;
      const a = comingUp(), s = a ? [arrivingWords(a) + ' · ' + formatBytes(a.size), true] : statusWords(item);
      clear(body);
      const title = h('h1', { class: 'title', text: item.title });
      const meta = h('div', { class: 'meta', text: metaLine(item) });
      if (isShow()) {
        body.appendChild(h('div', { class: 'stop' }, detailPoster(item), h('div', { class: 'dfacts' }, title, meta,
          h('div', { class: 'sline', text: [s && s[0], a ? '' : noPlay()].filter(Boolean).join(' · ') }), buttons())));
        body.appendChild(episodes(show, season, nextEp, (n) => { season = n; picks.stop(); draw('season'); }, picks, episodeActs, episodePanel, showError && (() => { showError = null; show = null; draw(); loadShow(); }), showError, (e) => { const c = !e.jf && e.sonarr && coming.filter((x) => x.episode && x.episode.id === e.sonarr.id)[0]; return c ? arrivingWords(c) : ''; }));
        // Read in full with OK.
        const about = h('div', { class: 'about f', tabindex: '-1' }, h('p', { class: 'overview clamp3', text: item.overview || 'No summary available.' }));
        about.addEventListener('click', () => panel(item.title, (box, p) => { box.appendChild(h('p', { class: 'ptext', text: item.overview || 'No summary available.' })); box.appendChild(prow('Close', p.close, { last: true })); }));
        body.appendChild(about);
      } else {
        const col = h('div', { class: 'dfacts' }, title, meta,
          s ? h('div', { class: 'sline' }, h('span', { class: 'sdot' + (s[1] ? ' good' : '') }), h('span', { text: s[0] })) : null,
          h('p', { class: 'overview clamp4', text: item.overview || 'No summary available.' }), buttons());
        const why = noPlay(); if (why) col.appendChild(h('div', { class: 'meta', text: why }));
        body.appendChild(h('div', { class: 'dtop' }, detailPoster(item), col));
      }
      // Drawn again under an open panel: closing it goes back to the button that opened it.
      const under = !mine && lastButton && topScope() !== el && sameButton(lastButton);
      if (under) { const was = body.querySelector('[data-autofocus]'); if (was) delete was.dataset.autofocus; under.dataset.autofocus = ''; }
      if (mine || (el.parentNode && document.activeElement === document.body && topScope() === el)) {
        const b = body.querySelectorAll('.buttons .f'), named = name && Array.prototype.filter.call(b, (x) => x.textContent === name)[0];
        focus(waits && body.querySelector('.buttons .primary') || (onSelect || toEpisode === 'select') && body.querySelector('.epbar .btn') || (onSeason || toEpisode === 'season') && body.querySelector('.season.on') || body.querySelectorAll('.epthumb')[card] || named || sameButton(at) || b[0] || preferred(el));
      }
    };

    // What the page still needs from the servers: the cast, a show's episodes, and the one to play next.
    const start = () => {
      if (!client || !item.inLibrary) return;
      client.cast(item).then((c) => { if (c.length) { cast = c; draw(); } }, () => null);
      if (isShow()) loadShow();
    };
    const loadShow = (toEpisode) => {
      const jf = jfFor(item);
      Promise.all([
        client.episodes(item).then((l) => { showError = null; return l; }, (e) => { showError = e.message; return []; }),
        jf ? data.jf.episodes(jf.id).catch(() => []) : [],
        jf ? data.jf.nextUp(jf.id).catch(() => null) : null,
      ]).then(([known, playable, next]) => {
        if (showError && show && Object.keys(show).length) return;   // keep what is up
        show = seasonsOf(known, playable);
        nextEp = next;
        if (season == null || !show[season]) season = startSeason(show, next);
        if (!picks.on) draw(toEpisode);
      });
    };
    body.addEventListener('focusin', (e) => { lastButton = buttonAt(e.target); });
    // Coming back from the player: Resume and the episodes follow what was just watched.
    const onChange = () => {
      if (picks.on) return;   // it is all loaded again when picking ends
      const fresh = item.inLibrary && (item.service === 'RADARR' ? data.movies : data.shows || []) || [];
      const now = fresh.find((x) => x.id === item.id);
      if (now) item = now;
      if (stateOf(jfFor(item)) === drawnFor && item.service === 'RADARR') return;
      if (isShow()) loadShow(); else draw();
    };
    onData(onChange);
    el._onClose = () => { offData(onChange); clearTimeout(timer); };
    setTimeout(watchComing, 0);
    // Back while picking episodes: first up to the buttons, then out of picking, then out of the page.
    const leave = el._back;
    el._back = () => {
      const bar = body.querySelector('.epbar .selbar');
      if (!picks.on || !bar) { leave(); return; }
      if (bar.contains(document.activeElement)) bar.querySelector('.f').click(); else focus(preferred(bar));
    };
    draw();
    start();
  });
}

/** Plays a library title: the movie, or for a show the next episode to watch. */
export function playItem(item, jf, resume) {
  if (!jf) return;
  if (jf.isPlayable) { playJellyfin(jf, resume && jf.canResume); return; }
  data.jf.nextUp(jf.id).then((ep) => {
    if (ep) playJellyfin(ep, ep.canResume);
    else return data.jf.episodes(jf.id).then((list) => { if (list[0]) playJellyfin(list[0], false); else toast('No episodes to play.'); });
  }, (e) => toast(e.message));
}

const seasonName = (n) => (n === 0 ? 'Specials' : 'Season ' + n);
const onDiskText = (rows) => rows.filter((e) => (e.sonarr ? e.sonarr.hasFile : e.jf)).length + ' of ' + rows.length + ' on disk';

/** A show's episodes by season, from Sonarr (what exists and what is on disk) and Jellyfin (what can play). */
function seasonsOf(known, playable) {
  const out = {}, inJf = {};
  const put = (n, row) => (out[n] = out[n] || []).push(row);
  playable.forEach((e) => { const k = e.season + ':' + e.episode; if (!inJf[k]) inJf[k] = e; });
  known.forEach((e) => { const k = e.season + ':' + e.number; put(e.season, { number: e.number, title: e.title, sonarr: e, jf: inJf[k] || null }); if (inJf[k]) inJf[k]._used = true; });
  playable.forEach((e) => { if (!inJf[e.season + ':' + e.episode]._used) put(e.season || 0, { number: e.episode, title: e.name, sonarr: null, jf: e }); });
  Object.keys(out).forEach((n) => out[n].sort((a, b) => (a.number == null ? 1e9 : a.number) - (b.number == null ? 1e9 : b.number)));
  return out;
}

/** The season you are in, then the first with something unwatched, then the newest. */
function startSeason(show, next) {
  const all = Object.keys(show).map(Number).sort((a, b) => a - b);
  if (next && show[next.season]) return next.season;
  const open = all.filter((n) => n > 0 && show[n].some((e) => e.jf && !e.jf.played))[0];
  if (open != null) return open;
  const last = all.filter((n) => n > 0).pop();
  return last != null ? last : all.length ? all[0] : null;
}

/** The seasons as words with how much of the open one is on disk, then its episodes; the row opens at the one you are on. Select picks several. */
function episodes(show, season, next, onSeason, picks, acts, onNothing, again, error, onItsWay) {
  const wrap = h('div', { class: 'episodes' });
  if (!show || season == null) {
    wrap.appendChild(h('h3', { text: again ? "Couldn't load episodes: " + error : show ? 'No episodes listed yet.' : 'Loading episodes' }));
    if (again) wrap.appendChild(h('div', { class: 'epagain' }, button('Try again', again, { icon: 'refresh' })));
    return wrap;
  }
  const rows = show[season];
  const tabsNow = () => { const tabs = h('div', { class: 'seasons', dataset: { marginX: '60', group: 'row' } }, Object.keys(show).map(Number).sort((a, b) => (a || 1e9) - (b || 1e9)).map((n) => {
    const w = h('div', { class: 'season f' + (n === season ? ' on' : ''), tabindex: '-1', text: seasonName(n) });
    w.addEventListener('click', () => { if (n !== season) onSeason(n); });
    return w;
  }));
  setTimeout(() => { const on = tabs.querySelector('.on'); if (on) tabs.scrollLeft = on.offsetLeft - tabs.offsetLeft - 200; }, 0);
  tabs._last = tabs.querySelector('.on');   // Down from the buttons lands on the open season
  return tabs; };
  const head = h('div', { class: 'epbar' });
  wrap.appendChild(head);
  const list = h('div', { class: 'row eprowlist', dataset: { marginX: '96', group: 'row' } });
  const keyOf = (e) => season + ':' + e.number + ':' + (e.sonarr ? e.sonarr.id : e.jf.id);
  const mark = () => {
    const was = head.contains(document.activeElement), bar = head.querySelector('.selbar');
    wrap.classList.toggle('picking', picks.on);
    rows.forEach((e, i) => list.children[i].firstChild.classList.toggle('picked', picks.has(keyOf(e))));
    if (!picks.on) {
      clear(head);
      [tabsNow(), h('h3', { text: onDiskText(rows) }), h('div', { class: 'grow' })].forEach((x) => head.appendChild(x));
      const b = button('Select', () => { picks.on = true; mark(); focus(list._last && list.contains(list._last) ? list._last : list.querySelector('.f')); }, { icon: 'check' });
      head.appendChild(b);
      if (was) focus(b);
      return;
    }
    const some = rows.filter((e) => picks.has(keyOf(e)));
    const box = bar || clear(head).appendChild(h('div', { class: 'selbar' }));
    fillBar(box, some.length, acts(some), {
      hint: 'Press OK to pick', done: () => { picks.stop(); mark(); }, allOn: some.length === rows.length,
      all: () => { picks.set(rows.map(keyOf)); mark(); }, none: () => { picks.set([]); mark(); },
    });
  };
  rows.forEach((e) => list.appendChild(episodeCard(e, () => { if (!picks.on) return false; picks.toggle(keyOf(e)); mark(); return true; }, onNothing, onItsWay(e))));
  mark();
  wrap.appendChild(list);
  const at = next ? rows.findIndex((e) => e.jf && e.jf.id === next.id) : -1;
  if (at >= 0) list._last = list.children[at].firstChild;
  if (at > 1) setTimeout(() => { list.scrollLeft = (at - 1) * 432; }, 0);
  return wrap;
}

function episodeCard(e, onPick, onNothing, onItsWay) {
  const jf = e.jf, now = Date.now();
  const upcoming = e.sonarr && e.sonarr.air > now;
  const missing = !jf && !(e.sonarr && e.sonarr.hasFile) && !upcoming;
  const line = leftText(jf) || (jf ? (jf.played ? 'Watched' : jf.runTimeTicks ? minutesText(jf.runTimeTicks) : 'On disk')
    : onItsWay ? onItsWay : missing && downloads.episodes[e.sonarr.id] != null ? 'Downloading ' + downloads.episodes[e.sonarr.id] + '%' : e.sonarr.hasFile ? 'On disk' : upcoming ? new Date(e.sonarr.air).toLocaleDateString([], { day: 'numeric', month: 'short' }) : 'Missing');
  const box = h('div', { class: 'epthumb f', tabindex: '-1' });
  const number = () => h('div', { class: 'eplabel', text: e.number == null ? '' : String(e.number) });
  if (jf && jf.hasPrimary) {
    const img = h('img', { alt: '', decoding: 'async' });
    img.onerror = () => { img.remove(); box.appendChild(number()); };
    img.src = data.jf.imageUrl(jf.id, 300);
    box.appendChild(img);
  } else box.appendChild(number());
  box.appendChild(tickMark());
  box.addEventListener('click', () => { if (onPick()) return; if (jf) playJellyfin(jf, jf.canResume); else onNothing(e, missing ? (downloads.episodes[e.sonarr.id] != null ? 'Downloading ' + downloads.episodes[e.sonarr.id] + '%' : 'Missing') : e.sonarr.hasFile ? "On disk. Jellyfin doesn't have it yet." : 'Not out yet'); });
  return h('div', { class: 'epcard' }, box, h('div', { class: 'epname', text: (e.number == null ? '' : e.number + '. ') + e.title }),
    h('div', { class: 'eplab' + (missing ? ' hot' : ''), text: line }), jf && jf.canResume && jf.progress ? bar(jf.progress) : null);
}

function detailPoster(item) {
  const box = h('div', { class: 'dposter' });
  if (item.poster) {
    const img = h('img', { alt: '', src: item.poster, decoding: 'async' });
    img.onerror = () => { img.remove(); box.appendChild(h('div', { class: 'ptitle', text: item.title })); };
    box.appendChild(img);
  } else box.appendChild(h('div', { class: 'ptitle', text: item.title }));
  return box;
}

/** "2024 · 2h 08m · PG-13 · Drama · ★ 7.4"; for a show, the seasons in place of the running time. */
function metaLine(item) {
  const raw = item.raw || {};
  const n = (raw.seasons || []).filter((s) => s.seasonNumber > 0).length || raw.seasonCount || (raw.statistics && raw.statistics.seasonCount);
  return [item.year, item.service === 'SONARR' && n ? n + (n === 1 ? ' season' : ' seasons') : item.runtime ? runtimeText(item.runtime) : null, item.certification]
    .concat((item.genres || []).slice(0, 2), item.rating ? '★ ' + item.rating.toFixed(1) : null, item.network || raw.studio).filter(Boolean).join(' · ');
}

/** The one line that says where a title stands, and whether there is something to watch (the dot takes the accent). */
function statusWords(item) {
  if (!item.inLibrary) return ['Not in your library', false];
  const off = item.monitored ? null : 'Unmonitored';
  const pct = downloads.percent[item.key], coming = pct == null ? null : 'Downloading ' + pct + '%';
  if (item.service === 'RADARR') {
    if (item.missing && coming) return [[coming, off].filter(Boolean).join(' · '), true];
    const low = lowQuality(item);
    if (low) return [['This copy is a ' + low, fileText(item), off].filter(Boolean).join(' · '), true];
    return [[item.missing ? (item.notReleased ? 'Not released' : 'Missing') : 'On disk', item.missing ? nextRelease(item.raw) : fileText(item), off].filter(Boolean).join(' · '), !item.missing];
  }
  const st = item.raw.statistics || {};
  const word = item.raw.status ? item.raw.status.charAt(0).toUpperCase() + item.raw.status.slice(1) : null;
  const have = st.episodeFileCount || 0;
  return [[word, st.episodeCount && (have || !coming) ? have + ' of ' + st.episodeCount + ' on disk' : null, have ? null : coming, off].filter(Boolean).join(' · '), have > 0 || !!coming];
}

/** "Bluray-1080p · 5.6 GB" */
function fileText(item) {
  const file = item.raw && item.raw.movieFile;
  return file ? [file.quality && file.quality.quality && file.quality.quality.name, file.size ? formatBytes(file.size) : null].filter(Boolean).join(' · ') : null;
}

/** "Digital release 29 Dec": the next date a missing movie can be had from. */
function nextRelease(raw) {
  const at = (k, word) => { const d = Date.parse(raw[k] || ''); return d > Date.now() ? [d, word] : null; };
  const next = [at('digitalRelease', 'Digital release'), at('physicalRelease', 'Disc release')].filter(Boolean).sort((a, b) => a[0] - b[0])[0] || at('inCinemas', 'In cinemas');
  return next ? next[1] + ' ' + new Date(next[0]).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', timeZone: 'UTC' }) : null;
}
