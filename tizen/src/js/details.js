// Full-screen title page: facts, Play/Resume through Jellyfin, episodes, add, search and monitoring.
import { data, jfFor, onData, offData, reloadLibrary, reloadMatches } from './data.js';
import { focus, preferred, topScope } from './nav.js';
import { h, clear, button, setLabel, spinner, panel, prow, pickPanel, bar, toast, clock, runtimeText, minutesText, leftText } from './ui.js';
import { playJellyfin } from './player.js';
import { lowQuality, formatBytes } from './arr.js';
import { Picks, tickMark, fillBar, askPanel, askMonitor, askWatched, markWatched, plural } from './bulk.js';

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

/** The page of one title, with everything you can do with it in sight. A show has its seasons and episodes underneath. */
export function openDetails(item, opts) {
  opts = opts || {};
  const client = data.clients[item.service];
  page('details', (el) => {
    const body = h('div', { class: 'dbody' });
    el.appendChild(h('div', { class: 'dscroll', dataset: { marginY: '110' } }, body));
    let cast = [], show = null, season = null, nextEp = null, searching = false, upgrading = false, drawnFor = '';
    const picks = new Picks();
    const isShow = () => item.service === 'SONARR' && item.inLibrary && !!item.id;
    const stateOf = (jf) => (jf ? [jf.id, jf.positionTicks, jf.played].join(':') : '') + '|' + !!data.jf;

    const search = () => {
      if (searching) return;
      searching = true;
      client.searchNow(item).then(() => toast((item.service === 'RADARR' ? 'Searching for ' : 'Searching for missing episodes of ') + item.title), (e) => toast(e.message)).then(() => { searching = false; });
    };
    const setMonitored = () => client.setMonitored(item, !item.monitored).then((updated) => {
      toast(updated.monitored ? 'Monitoring ' + item.title : 'Stopped monitoring ' + item.title);
      reloadLibrary(item.service);
      item = updated;
      draw();
    }, (e) => toast(e.message));
    const upgrade = (b) => {
      if (upgrading) return;
      upgrading = true;
      setLabel(b, 'Searching');
      toast('Looking for an upgrade. This can take a minute.');
      client.upgrade(item).then((r) => {
        toast(r.result === 'grabbed' ? item.title + ': downloading ' + r.quality + '. It replaces the old copy when done.'
          : r.result === 'busy' ? item.title + ': already downloading.' : item.title + ': no better release yet.');
      }, (e) => toast("Couldn't search for an upgrade: " + e.message)).then(() => { upgrading = false; setLabel(b, 'Upgrade'); });
    };

    const castPanel = () => panel('Actors', (box, p) => cast.forEach((c, i) => {
      const photo = h('span', { class: 'face' });
      if (c.photo) photo.style.backgroundImage = 'url("' + c.photo + '")';
      const r = prow(c.name, () => p.close(), { sub: c.character, last: i === cast.length - 1 });
      r.insertBefore(photo, r.firstChild);
      box.appendChild(r);
    }));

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
    const buttons = () => {
      const jf = jfFor(item), low = item.service === 'RADARR' && item.inLibrary && lowQuality(item);
      const watch = [], care = [], size = { cls: isShow() ? '' : 'big' };
      const main = (label, go, name) => { const b = button(label, go, Object.assign({ icon: name, kind: 'primary' }, size)); b.dataset.autofocus = ''; watch.push(b); };
      const over = (go) => watch.push(button('Start over', go, Object.assign({ icon: 'restart' }, size)));
      if (jf && jf.isPlayable) {
        main(jf.canResume ? 'Resume from ' + clock(jf.positionTicks) : jf.played ? 'Play again' : 'Play', () => playJellyfin(jf, jf.canResume), 'play');
        if (jf.canResume) over(() => playJellyfin(jf, false));
      } else if (jf && jf.isSeries) {
        main(nextEp ? (nextEp.canResume ? 'Resume ' : 'Play ') + nextEp.label : 'Play', () => playItem(item, jf, true), 'play');
        if (nextEp && nextEp.canResume) over(() => playJellyfin(nextEp, false));
      } else if (!item.inLibrary && client) main('Add', () => addFlow(client, item, (added) => { if (opts.onAdded) opts.onAdded(); item = added; start(); draw(); }), 'plus');
      else if (item.inLibrary && client) main('Search', search, 'search');
      if (item.inLibrary && client) {
        care.push(button(item.monitored ? 'Monitored' : 'Monitor', () => setMonitored(), { icon: item.monitored ? 'check' : 'bookmark' }));
        if (jf) care.push(button('Search', search, { icon: 'search' }));
        if (low || (item.service === 'RADARR' && !item.missing)) care.push(button('Upgrade', upgrade, { icon: 'upgrade' }));
      }
      if (cast.length) care.push(button('Actors', castPanel, { icon: 'people' }));
      if (isShow()) return [h('div', { class: 'buttons' }, watch, care)];
      return [watch.length ? h('div', { class: 'buttons' }, watch) : null, jf && jf.canResume && jf.progress ? bar(jf.progress, 'dprog') : null, care.length ? h('div', { class: 'buttons' }, care) : null];
    };

    /** Why there is no Play button, when that isn't obvious. */
    const noPlay = () => (!item.inLibrary || jfFor(item) || item.missing && item.service === 'RADARR' ? ''
      : !data.jf ? 'Sign in to Jellyfin in Settings to play here.' : data.matches ? "Jellyfin doesn't have this yet." : '');

    const draw = (toEpisode) => {
      const jf = jfFor(item);
      drawnFor = stateOf(jf);
      const mine = el.contains(document.activeElement);
      const at = mine ? Array.prototype.indexOf.call(body.querySelectorAll('.buttons .f'), document.activeElement) : -1;
      const onSelect = mine && !!document.activeElement.closest('.epbar .btn'), onSeason = mine && !!document.activeElement.closest('.season');
      const card = mine ? Array.prototype.indexOf.call(body.querySelectorAll('.epthumb'), document.activeElement) : -1;
      const s = statusWords(item);
      clear(body);
      const title = h('h1', { class: 'title', text: item.title });
      const meta = h('div', { class: 'meta', text: metaLine(item) });
      if (isShow()) {
        body.appendChild(h('div', { class: 'stop' }, detailPoster(item), h('div', { class: 'dfacts' }, title, meta,
          h('div', { class: 'sline', text: [s && s[0], noPlay()].filter(Boolean).join(' · ') }), buttons())));
        body.appendChild(episodes(show, season, nextEp, (n) => { season = n; picks.stop(); draw('season'); }, picks, episodeActs, (e) => client.searchEpisodes([e.sonarr.id]).then(() => toast('Searching for ' + e.title), (x) => toast(x.message))));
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
      if (mine || (el.parentNode && document.activeElement === document.body && topScope() === el)) {
        const b = body.querySelectorAll('.buttons .f');
        focus((onSelect || toEpisode === 'select') && body.querySelector('.epbar .btn') || (onSeason || toEpisode === 'season') && body.querySelector('.season.on') || body.querySelectorAll('.epthumb')[card] || b[Math.max(0, Math.min(at, b.length - 1))] || preferred(el));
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
        client.episodes(item).catch(() => []),
        jf ? data.jf.episodes(jf.id).catch(() => []) : [],
        jf ? data.jf.nextUp(jf.id).catch(() => null) : null,
      ]).then(([known, playable, next]) => {
        show = seasonsOf(known, playable);
        nextEp = next;
        if (season == null || !show[season]) season = startSeason(show, next);
        if (!picks.on) draw(toEpisode);
      });
    };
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
    el._onClose = () => offData(onChange);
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
function episodes(show, season, next, onSeason, picks, acts, onSearch) {
  const wrap = h('div', { class: 'episodes' });
  if (!show || season == null) { wrap.appendChild(h('h3', { text: show ? 'No episodes listed yet.' : 'Loading episodes' })); return wrap; }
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
      hint: 'Press OK on each one you want', done: () => { picks.stop(); mark(); }, allOn: some.length === rows.length,
      all: () => { picks.set(rows.map(keyOf)); mark(); }, none: () => { picks.set([]); mark(); },
    });
  };
  rows.forEach((e) => list.appendChild(episodeCard(e, () => { if (!picks.on) return false; picks.toggle(keyOf(e)); mark(); return true; }, onSearch)));
  mark();
  wrap.appendChild(list);
  const at = next ? rows.findIndex((e) => e.jf && e.jf.id === next.id) : -1;
  if (at >= 0) list._last = list.children[at].firstChild;
  if (at > 1) setTimeout(() => { list.scrollLeft = (at - 1) * 432; }, 0);
  return wrap;
}

function episodeCard(e, onPick, onSearch) {
  const jf = e.jf, now = Date.now();
  const upcoming = e.sonarr && e.sonarr.air > now;
  const missing = !jf && !(e.sonarr && e.sonarr.hasFile) && !upcoming;
  const line = leftText(jf) || (jf ? (jf.played ? 'Watched' : jf.runTimeTicks ? minutesText(jf.runTimeTicks) : 'On disk')
    : e.sonarr.hasFile ? 'On disk' : upcoming ? new Date(e.sonarr.air).toLocaleDateString([], { day: 'numeric', month: 'short' }) : 'Missing');
  const box = h('div', { class: 'epthumb f', tabindex: '-1' });
  const number = () => h('div', { class: 'eplabel', text: e.number == null ? '' : String(e.number) });
  if (jf && jf.hasPrimary) {
    const img = h('img', { alt: '', decoding: 'async' });
    img.onerror = () => { img.remove(); box.appendChild(number()); };
    img.src = data.jf.imageUrl(jf.id, 300);
    box.appendChild(img);
  } else box.appendChild(number());
  box.appendChild(tickMark());
  box.addEventListener('click', () => { if (onPick()) return; if (jf) playJellyfin(jf, jf.canResume); else if (missing) onSearch(e); else toast(e.sonarr.hasFile ? "Jellyfin doesn't have this episode yet." : 'Not out yet.'); });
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
  if (item.service === 'RADARR') {
    const low = lowQuality(item);
    if (low) return [['This copy is a ' + low, fileText(item), off].filter(Boolean).join(' · '), true];
    return [[item.missing ? (item.notReleased ? 'Not released' : 'Missing') : 'On disk', item.missing ? nextRelease(item.raw) : fileText(item), off].filter(Boolean).join(' · '), !item.missing];
  }
  const st = item.raw.statistics || {};
  const word = item.raw.status ? item.raw.status.charAt(0).toUpperCase() + item.raw.status.slice(1) : null;
  return [[word, st.episodeCount ? (st.episodeFileCount || 0) + ' of ' + st.episodeCount + ' on disk' : null, off].filter(Boolean).join(' · '), st.episodeFileCount > 0];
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

/** Add: quality and folder, then Add and search or Just add. */
function addFlow(client, item, onAdded) {
  panel('Add ' + item.title, (box, p) => {
    box.appendChild(spinner());
    Promise.all([client.qualityProfiles(), client.rootFolders()]).then(([profiles, folders]) => {
      if (!profiles.length || !folders.length) {
        clear(box).appendChild(h('p', { class: 'pnote', text: 'Set up a quality profile and a root folder in ' + (client.service === 'RADARR' ? 'Radarr' : 'Sonarr') + ' first.' }));
        box.appendChild(prow('Close', p.close, { last: true }));
        focus(preferred(box));
        return;
      }
      let profile = profiles[0], folder = folders[0];
      const go = (searchNow) => {
        clear(box).appendChild(spinner());
        client.add(item, { qualityProfileId: profile.id, rootFolderPath: folder.path, searchNow }).then((added) => {
          p.close();
          toast('Added ' + item.title + (searchNow ? ' and started searching' : ''));
          reloadLibrary(item.service).then(() => reloadMatches());
          onAdded(added);
        }, (e) => { p.close(); toast("Couldn't add it: " + e.message); });
      };
      const form = (first) => {
        clear(box);
        const q = prow('Quality', () => pickPanel('Quality', profiles.map((x) => [x, x.name]), profile, (x) => { profile = x; form(0); }), { value: profile.name, go: true });
        const f = prow('Folder', () => { if (folders.length > 1) pickPanel('Folder', folders.map((x) => [x, x.path]), folder, (x) => { folder = x; form(1); }); }, { value: folder.path, go: folders.length > 1 });
        const main = button('Add and search', () => go(true), { kind: 'primary', cls: 'wide' });
        [q, f, main, button('Just add', () => go(false), { cls: 'wide' })].forEach((x) => box.appendChild(x));
        focus(first == null ? main : [q, f][first]);
      };
      form();
    }, (e) => { clear(box).appendChild(h('p', { class: 'pnote', text: e.message })); box.appendChild(prow('Close', p.close, { last: true })); focus(preferred(box)); });
  });
}
