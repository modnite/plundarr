// Full-screen title page: facts, Play or Resume through Jellyfin, everything you can do with the title, and a show's episodes.
import { limited } from './own.js';
import { data, jfFor, onData, offData, reloadLibrary, reloadMatches } from './data.js';
import { KEY, focus, preferred, topScope } from './nav.js';
import { h, clear, icon, button, sheet, label, panel, prow, prose, bar, askPanel, fit, fitRow, toast, clock, runtimeText, minutesText, leftText } from './ui.js';
import { playJellyfin } from './player.js';
import { lowQuality, formatBytes, nothingToSearch, sizedImageUrl } from './arr.js';
import { addTitle, releasesPanel, chooseEpisode, filesPanel } from './manage.js';
import { arriving, findNow, arrivingWords, comingWords, onItsWay as downloads, whyNot, playArriving } from './arriving.js';
import { Picks, tickMark, selectButton, fillBar, askMonitor, askWatched, markWatched, plural, titleActs } from './bulk.js';
import { store } from './store.js';
import { shell } from './shell.js';
import { look } from './look.js';
import { jellyfinSetup } from './setup.js';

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
  document.body.appendChild(el);
  build(el, close);
  if (!el.contains(document.activeElement)) focus(preferred(el));
  setTimeout(() => { if (el.parentNode && topScope() === el && !el.contains(document.activeElement)) focus(preferred(el)); }, 0);
  return el;
}

/** Closes every page and goes to one of the main ones. */
export function goTo(section) {
  Array.prototype.slice.call(document.querySelectorAll('.page')).reverse().forEach((p) => { p.remove(); if (p._onClose) p._onClose(); });
  shell.show(section, true);
}

const upgradesRunning = {};   // by title, so a page opened again still knows
const pictureOf = (item, width) => (item.fanart ? sizedImageUrl(item.fanart, width) : item.poster);

/** The page of one title, with everything you can do with it in sight. A show has its seasons and episodes underneath. */
export function openDetails(item, opts) {
  opts = opts || {};
  const client = data.clients[item.service], isShow = () => item.service === 'SONARR' && item.inLibrary && !!item.id;
  page(isShow() ? 'series' : 'film', (el, closePage) => {
    const art = h('div', { class: 'art' }), body = h('div');
    el.appendChild(art); el.appendChild(body);
    // What the page knows of a show; its episodes page looks at the same.
    const S = { item, client, show: null, season: null, next: null, error: null, coming: [], sub: null, reload: () => loadShow(), play: (a) => playComing(a) };
    let cast = [], searching = false, drawnFor = '', starting = false, timer = 0, looking = isShow() && !!jfFor(item), added = false;
    const stateOf = (jf) => (jf ? [jf.id, jf.positionTicks, jf.played].join(':') : '') + '|' + !!data.jf + !!data.matches + '|' + [item.id, item.monitored, item.missing, item.raw.qualityProfileId, item.raw.path, item.raw.movieFile && item.raw.movieFile.id].join(':');

    const search = () => {
      if (searching) return;
      if (nothingToSearch(item)) { toast('Nothing in this show is monitored, so there is nothing to search for.'); return; }
      searching = true; draw();
      toast('Searching for ' + item.title);
      (item.service === 'RADARR' ? findNow(client, { movieId: item.id }, item.title) : client.searchNow(item).then(() => 'Searching for missing episodes of ' + item.title)).then(toast, (e) => toast(e.message)).then(() => { searching = false; draw(); });
    };
    const setMonitored = () => client.setMonitored(item, !item.monitored).then((updated) => {
      toast(updated.monitored ? 'Monitoring ' + item.title : 'Stopped monitoring ' + item.title);
      reloadLibrary(item.service);
      S.item = item = updated;
      draw();
    }, (e) => toast(e.message));
    const upgrade = () => {
      if (upgradesRunning[item.key]) return;
      const key = item.key, name = item.title;
      upgradesRunning[key] = true; draw();
      toast('Looking for a better copy. This can take a minute.');
      client.upgrade(item).then((r) => {
        toast(r.result === 'grabbed' ? name + ': downloading ' + r.quality + '. It replaces the old copy when done.'
          : r.result === 'busy' ? name + ': already downloading.' : name + ': no better release yet.');
      }, (e) => toast("Couldn't search for an upgrade: " + e.message)).then(() => { delete upgradesRunning[key]; draw(); });
    };

    const castPanel = () => panel(cast.length ? 'Actors' : item.title, (box, p) => {
      if (isShow()) { box.appendChild(h('p', { class: 'prose', text: item.overview || 'No summary available.' })); if (metaLine(item)) box.appendChild(h('p', { class: 'prose names', text: metaLine(item) })); }
      cast.forEach((c) => box.appendChild(prow(c.name, null, { face: c.photo || '', sub: c.character, cls: 'actor' })));
      if (!cast.length) p.foot(button('Close', p.close));
    });

    /** The download to offer: the movie, or of a show the first episode on its way. */
    const comingUp = () => (jfFor(item) && !isShow() || isShow() && S.next ? null : S.coming.slice().sort((a, b) => (a.episode ? a.episode.season * 1e4 + a.episode.episode : 0) - (b.episode ? b.episode.season * 1e4 + b.episode.episode : 0))[0] || null);
    const playComing = (a) => { if (starting) return; starting = true; draw(); playArriving(client, a).then(() => { starting = false; draw(); }); };
    let seenPct = downloads.percent[item.key];
    const watchComing = () => {
      clearTimeout(timer);
      if (!document.body.contains(el)) return;
      const again = (ms) => { timer = setTimeout(watchComing, ms); };
      if (!client || !item.inLibrary || (item.service === 'RADARR' && !item.missing)) { again(10000); return; }
      arriving(client, item).then((l) => {
        const sig = (x) => JSON.stringify(x.map((a) => [a.hash, a.file, a.state, a.step, Math.round(a.progress * 100), Math.ceil(a.left / 60)])), pct = downloads.percent[item.key], changed = sig(l) !== sig(S.coming) || pct !== seenPct;
        seenPct = pct;
        S.coming = l;
        if (changed) { draw(); if (S.sub) S.sub(); }
        again(2500);
      }, () => again(10000));
    };

    /** Play (or what stands in for it) with what goes with watching it, and what looks after the title. */
    const buttons = () => {
      const jf = jfFor(item), a = comingUp(), movie = item.service === 'RADARR', low = movie && item.inLibrary && lowQuality(item);
      const watch = [], main = (text, go, glyph, first) => { const b = button(text, go, { icon: glyph, autofocus: first !== false }); watch.push(b); return b; };
      const acts = {};
      if (item.inLibrary && client) titleActs([item], item.service, (gone) => { if (gone) closePage(); }).filter(Boolean).forEach(([, text, f, off]) => { if (!off) acts[text] = f; });
      const releases = () => { if (isShow()) chooseEpisode(client, item, S.show, S.season); else releasesPanel(client, { movieId: item.id }, item.title); };
      const one = isShow() ? S.next : jf, signedIn = store.jellyfin && store.jellyfin.token;
      let plain = false;
      const less = limited();
      if (!item.inLibrary && client) { if (added) main('Added', () => {}, 'check'); else main('Add to ' + (movie ? 'Radarr' : 'Sonarr'), () => addTitle(client, item, (now) => { added = true; if (opts.onAdded) opts.onAdded(); if (now && now.inLibrary) { S.item = item = now; el.className = 'page scope ' + (isShow() ? 'series' : 'film'); start(); } draw(); }), 'down'); }
      else if (a) {
        const ready = a.state === 'ready' && !starting;
        const b = main(starting ? 'Starting' : ready ? 'Play now' + (a.episode ? ', episode ' + a.episode.episode : '') : whyNot(a), () => { if (ready) playComing(a); }, 'play', ready);
        if (!ready) b.classList.add('disabled');
        main('See the download', () => goTo('activity'), 'act', !ready);
      } else if (one && (one.isPlayable || isShow())) {
        main(isShow() ? (one.canResume ? 'Resume' : 'Play') + (one.episode != null ? ' episode ' + one.episode : '') : one.canResume ? 'Resume from ' + clock(one.positionTicks) : one.played ? 'Play again' : 'Play', () => playJellyfin(one, one.canResume), 'play');
      } else if (looking) main('Loading', () => {}, 'play');
      else if (!data.jf && client && !(movie && item.missing)) main(signedIn ? 'Jellyfin settings' : 'Sign in to Jellyfin', () => (signedIn ? goTo('settings') : jellyfinSetup(() => reloadMatches())), 'srv');
      else if (client) { plain = true; main(searching ? 'Searching' : 'Search', search, 'search'); if (!less) main('Choose a release', releases, 'list', false); }
      if (low && !less) main(upgradesRunning[item.key] ? 'Looking for a better copy' : 'Look for a better copy', upgrade, 'up', false);
      if (one && one.canResume) main('Start over', () => playJellyfin(one, false), 'restart', false);
      if (one && acts.Watched) main('Watched', acts.Watched, 'eye', false);
      if (!item.inLibrary && cast.length) main('Actors', castPanel, 'people', false);
      const files = isShow() ? ((item.raw.statistics || {}).episodeFileCount || 0) > 0 : !item.missing;
      const care = !item.inLibrary || !client || !look.all.manage ? [] : [
        !less && [item.monitored ? 'markf' : 'mark', item.monitored ? 'Monitored' : 'Monitor', setMonitored],
        !plain && ['search', searching ? 'Searching' : 'Search', search],
        movie && !less && !item.missing && !low && ['up', upgradesRunning[item.key] ? 'Searching' : 'Upgrade', upgrade],
        !plain && !less && ['list', 'Releases', releases],
        !less && ['film', 'Quality', acts.Quality],
        !one && acts.Watched && ['eye', 'Watched', acts.Watched],
        files && !less && ['folder', 'Files', () => filesPanel(client, item, () => { reloadLibrary(item.service); if (isShow()) loadShow(); }, S.season)],
        (cast.length || isShow()) && ['people', cast.length ? 'Actors' : 'About', castPanel],
        !less && ['bin', 'Remove', acts.Remove],
      ].filter(Boolean);
      return { row: h('div', { class: 'buttons' }, watch), care };
    };

    /** Why there is no Play button, when that isn't obvious. */
    const noPlay = () => {
      const jf = jfFor(item);
      if (!item.inLibrary || (item.service === 'RADARR' && item.missing) || (isShow() ? S.next : jf)) return '';
      if (!data.jf) return store.jellyfin && store.jellyfin.token ? '' : 'Sign in to Jellyfin to play here.';
      if (!data.matches) return data.matchesError ? "Can't reach Jellyfin. Check its address in Settings." : '';
      if (!jf) return "Jellyfin doesn't have this yet.";
      return jf.played && !looking ? 'All watched' : '';
    };

    const draw = () => {
      if (!document.body.contains(el)) return;
      const jf = jfFor(item), a = comingUp(), s = statusWords(item), f = document.activeElement, mine = body.contains(f);
      drawnFor = stateOf(jf);
      // The remote stays on the same button, found again by its name; the main one is the first, whatever it says.
      const all = () => Array.prototype.slice.call(body.querySelectorAll('.f')), at = mine ? all().indexOf(f) : -1, was = mine ? f.textContent : '', inSheet = mine && !!f.closest('.sheet'), onMain = mine && f.dataset.autofocus !== undefined;
      const pic = pictureOf(item, 1280);
      art.style.backgroundImage = pic ? 'url("' + pic + '")' : '';
      const { row, care } = buttons(), why = noPlay(), title = h('h1', { text: item.title }), facts = h('div', { class: 'facts' }, title);
      const panelOf = () => sheet(care, care.length > 5 ? '' : 'few');
      clear(body); body.appendChild(facts);
      const put = (x) => { if (x) facts.appendChild(x); };
      if (isShow()) {
        const next = a ? arrivingWords(a) : S.next ? 'Next: ' + [S.next.episode != null ? 'episode ' + S.next.episode : '', S.next.name].filter(Boolean).join(', ') : why;
        put(h('div', { class: 'meta', text: [s[0], next].filter(Boolean).join(' · ') }));
        put(row);
        put(care.length ? panelOf() : h('p', { class: 'overview', text: item.overview || 'No summary available.' }));
        body.appendChild(strip(S, pic, () => { focus(body.querySelector('.buttons .f:not(.disabled)')); episodesPage(S); }));
      } else {
        el.classList.toggle('simple', !care.length);
        if (metaLine(item)) put(h('div', { class: 'meta', text: metaLine(item) }));
        put(h('div', { class: 'sline', text: a ? arrivingWords(a) : s[0] }));
        if (a) put(bar(a.progress, 'dbar'));
        put(h('p', { class: 'overview' + (why ? ' less' : ''), text: a ? 'You can start watching while the rest arrives. It is ready in a few seconds.' : item.overview || 'No summary available.' }));
        if (why) put(h('div', { class: 'sline why', text: why }));
        put(row);
        if (care.length) body.appendChild(h('div', { class: 'manage' }, h('h3', { class: 'sec', text: 'Manage' }), panelOf()));
      }
      fit(title, 0.5); fitRow(row);
      Array.prototype.forEach.call(body.querySelectorAll('.meta, .sline'), (x) => fit(x, 0.7));
      if (!mine && !(f === document.body && topScope() === el)) return;
      const now = all().filter((x) => !x.classList.contains('disabled') && !x.classList.contains('epstrip'));
      focus((onMain && body.querySelector('[data-autofocus]')) || now.filter((x) => x.textContent === was && !!x.closest('.sheet') === inSheet)[0] || (at >= 0 && now[Math.min(at, now.length - 1)]) || preferred(el));
    };

    // What the page still needs from the servers: the cast, a show's episodes, and the one to play next.
    const start = () => {
      if (!client) return;
      client.cast(item).then((c) => { if (c.length) { cast = c; draw(); } }, () => null);
      if (isShow()) loadShow();
    };
    const loadShow = () => {
      const jf = jfFor(item);
      return Promise.all([
        client.episodes(item).then((l) => { S.error = null; return l; }, (e) => { S.error = e.message; return []; }),
        jf ? data.jf.episodes(jf.id).catch(() => []) : [],
        jf ? data.jf.nextUp(jf.id).catch(() => null) : null,
      ]).then(([known, playable, next]) => {
        looking = false;
        if (!(S.error && S.show && Object.keys(S.show).length)) {   // else what is up stays
          S.show = seasonsOf(known, playable);
          S.next = next;
          if (S.season == null || !S.show[S.season]) S.season = startSeason(S.show, next);
        }
        draw();
        if (S.sub) S.sub();
      });
    };
    // Coming back from the player: Resume and the episodes follow what was just watched.
    const onChange = () => {
      const now = item.inLibrary && ((item.service === 'RADARR' ? data.movies : data.shows) || []).filter((x) => x.id === item.id)[0];
      if (now) S.item = item = now;
      if (stateOf(jfFor(item)) === drawnFor && item.service === 'RADARR') return;
      if (isShow()) loadShow(); else draw();
    };
    onData(onChange);
    el._onClose = () => { offData(onChange); clearTimeout(timer); };
    S.redraw = draw;
    draw();
    start();
    setTimeout(watchComing, 0);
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
const nameOf = (e) => (e.number == null ? '' : e.number + '. ') + e.title;
const comingFor = (S, e) => (e.sonarr && !e.jf && S.coming.filter((x) => x.episode && x.episode.id === e.sonarr.id)[0]) || null;
const seasonsIn = (show) => Object.keys(show).map(Number).sort((a, b) => (a || 1e9) - (b || 1e9));

/** Where an episode stands: { text, hot (as bright as its name), missing }. */
function episodeLine(S, e) {
  const jf = e.jf, upcoming = e.sonarr && e.sonarr.air > Date.now(), missing = !jf && !(e.sonarr && e.sonarr.hasFile) && !upcoming, a = comingFor(S, e), left = leftText(jf);
  const text = left || (jf ? (jf.played ? 'Watched' : jf.runTimeTicks ? minutesText(jf.runTimeTicks) : 'On disk')
    : a ? arrivingWords(a) : missing && downloads.episodes[e.sonarr.id] != null ? comingWords(downloads.episodes[e.sonarr.id]) : e.sonarr.hasFile ? 'On disk' : upcoming ? new Date(e.sonarr.air).toLocaleDateString([], { day: 'numeric', month: 'short' }) : 'Missing');
  return { text, missing, hot: missing || !!left };
}

/** An episode that isn't there yet has the show's picture, dimmed. */
function episodePicture(e, showPic, lazy) {
  const own = e.jf && e.jf.hasPrimary ? data.jf.imageUrl(e.jf.id, 260) : '', src = own || showPic;
  const box = h('div', { class: 'shot' + (own ? '' : ' dimpic') });
  if (src) { const img = h('img', { alt: '', decoding: 'async' }); img.onerror = () => img.remove(); if (lazy) img.dataset.src = src; else img.src = src; box.appendChild(img); }
  return box;
}

/** The seasons as words and four episodes from where you are. Moving down onto it opens the episodes. */
function strip(S, showPic, enter) {
  if (!S.show || S.season == null) {
    const box = h('div', { class: 'epstrip' }, h('div', { class: 'epnote' }, S.error ? "Couldn't load the episodes: " + S.error : S.show ? 'No episodes listed yet.' : 'Loading episodes'));
    if (S.error) box.firstChild.appendChild(h('div', null, button('Try again', () => { S.error = null; S.redraw(); S.reload(); }, { icon: 'restart', small: true })));
    return box;
  }
  const numbers = seasonsIn(S.show), rows = S.show[S.season], clamp = (x, hi) => Math.max(0, Math.min(x, Math.max(0, hi)));
  const from = clamp(numbers.indexOf(S.season) - 2, numbers.length - 6), at = clamp(rows.findIndex((e) => S.next && e.jf && e.jf.id === S.next.id) - 2, rows.length - 4);
  const el = h('div', { class: 'epstrip f', tabindex: '-1' },
    h('div', { class: 'epbar' }, h('div', { class: 'seasons' }, numbers.slice(from, from + 6).map((n) => h('div', { class: 'season' + (n === S.season ? ' on' : ''), text: seasonName(n) }))), h('div', { class: 'btn small' }, icon('check', 34), label('Select'))),
    h('div', { class: 'eps4' }, rows.slice(at, at + 4).map((e) => {
      const pic = episodePicture(e, showPic), l = episodeLine(S, e);
      if (e.jf && e.jf.canResume && e.jf.progress) pic.appendChild(bar(e.jf.progress));
      return h('div', { class: 'card' }, pic, h('div', { class: 'cname', text: nameOf(e) }), h('div', { class: 'csub' + (l.hot ? ' hot' : ''), text: l.text }));
    })));
  el.addEventListener('focus', () => setTimeout(enter, 0));
  setTimeout(() => Array.prototype.forEach.call(el.querySelectorAll('.cname'), (n) => fit(n, 0.7)), 0);
  return el;
}

/** Every episode of a season, one to a line, with what it is about beside the one the remote is on. Back, or up past the top, returns to the show. */
function episodesPage(S) {
  page('series epage', (el) => {
    const picks = new Picks(), top = h('div', { class: 'eptop' }), tabs = h('div', { class: 'seasons', dataset: { group: 'row', marginX: '200' } }), list = h('div'), scroller = h('div', { class: 'rows', dataset: { lines: '', marginY: '20' } }, list), selbar = h('div', { class: 'selbar' });
    [top, tabs, selbar, scroller].forEach((x) => el.appendChild(x));
    const title = h('h1', { text: S.item.title }), keyOf = (e) => S.season + ':' + e.number + ':' + (e.sonarr ? e.sonarr.id : e.jf.id), showPic = pictureOf(S.item, 500);
    top.appendChild(title);
    top.appendChild(selectButton(() => { picks.on = true; mark(); focus(list.contains(last) ? last : list.firstChild); }));
    fit(title, 0.6);
    let last = null;

    const nothing = (e) => panel(nameOf(e), (box, p) => {
      const a = comingFor(S, e), l = episodeLine(S, e), id = e.sonarr.id;
      box.appendChild(prose(a ? arrivingWords(a) + (a.state === 'ready' ? '' : '. ' + whyNot(a)) : l.missing || !e.sonarr.hasFile ? (e.sonarr.air > Date.now() ? 'Comes out ' + l.text : l.text) : "On disk. Jellyfin doesn't have it yet."));
      if (a && a.state === 'ready') box.appendChild(prow('Play now', () => { p.close(); S.play(a); }, { icon: 'play' }));
      box.appendChild(prow('Search', () => { p.close(); toast('Searching for ' + e.title); findNow(S.client, { episodeId: id }, e.title).then(toast, (x) => toast(x.message)); }, { icon: 'search' }));
      if (!limited()) box.appendChild(prow('Choose a release', () => { p.close(); releasesPanel(S.client, { episodeId: id }, S.item.title + ', ' + seasonName(e.sonarr.season) + ', ' + nameOf(e)); }, { icon: 'list' }));
    });

    /** What can be done with the picked episodes. */
    const acts = (some) => {
      const known = some.filter((e) => e.sonarr), ids = known.map((e) => e.sonarr.id), seen = some.filter((e) => e.jf), n = plural(some.length, 'episode');
      const files = known.map((e) => e.sonarr.fileId).filter((x, i, a) => x && a.indexOf(x) === i), fail = (e) => toast(e.message);
      const done = (text, changed) => { toast(text); stop(); if (changed) reloadLibrary('SONARR'); S.reload(); };
      return [
        ['search', 'Search', () => S.client.searchEpisodes(ids).then(() => done('Searching for ' + n), fail), !ids.length],
        data.jf && ['eye', 'Watched', () => askWatched(n, (v) => markWatched(seen.map((e) => e.jf.id), v).then((bad) => { done('Marked ' + plural(seen.length - bad, 'episode') + ' as ' + (v ? 'watched' : 'not watched')); reloadMatches(); })), !seen.length],
        !limited() && ['markf', 'Monitor', () => askMonitor(n, 'episodes', (v) => S.client.monitorEpisodes(ids, v).then(() => done((v ? 'Monitoring ' : 'Stopped monitoring ') + n), fail)), !ids.length],
        !limited() && ['bin', 'Delete files', () => askPanel('Delete ' + plural(files.length, 'file') + '?', { text: 'This is permanent. The episodes stay in Sonarr as missing.', yes: 'Delete', icon: 'bin', no: files.length === 1 ? 'Keep it' : 'Keep them', safe: true, go: () => S.client.deleteEpisodeFiles(files).then(() => done(plural(files.length, 'file') + ' deleted', true), fail) }), !files.length],
      ];
    };
    const stop = () => { if (!picks.on) return; const inBar = selbar.contains(document.activeElement); picks.stop(); mark(); if (inBar || !el.contains(document.activeElement)) focus(top.querySelector('.btn')); };
    const mark = () => {
      const rows = S.show[S.season];
      el.classList.toggle('picking', picks.on);
      rows.forEach((e, i) => { if (list.children[i]) list.children[i].classList.toggle('picked', picks.has(keyOf(e))); });
      if (!picks.on) { clear(selbar); return; }
      const some = rows.filter((e) => picks.has(keyOf(e)));
      fillBar(selbar, some.length, acts(some), { done: stop, all: () => { picks.set(rows.map(keyOf)); mark(); }, none: () => { picks.set([]); mark(); } });
    };
    const near = (r) => {
      const i = Array.prototype.indexOf.call(list.children, r);
      for (let k = Math.max(0, i - 6); k < Math.min(list.children.length, i + 9); k++) Array.prototype.forEach.call(list.children[k].querySelectorAll('img[data-src]'), (img) => { img.src = img.dataset.src; img.removeAttribute('data-src'); });
    };
    list.addEventListener('focusin', (e) => { last = e.target; near(last); });

    const draw = (fresh) => {
      const rows = S.show[S.season], a = document.activeElement, at = list.contains(a) ? Array.prototype.indexOf.call(list.children, a) : -1, onTab = tabs.contains(a);
      clear(tabs);
      seasonsIn(S.show).forEach((n) => {
        const w = h('div', { class: 'season f' + (n === S.season ? ' on' : ''), tabindex: '-1' }, label(seasonName(n)));
        w.addEventListener('click', () => { if (n === S.season) return; S.season = n; draw(true); S.redraw(); });
        tabs.appendChild(w);
      });
      const on = tabs.querySelector('.on');
      tabs._last = on;   // Up from the episodes lands on the open season
      if (on) tabs.scrollLeft = on.offsetLeft - 600;
      clear(list);
      rows.forEach((e) => {
        const l = episodeLine(S, e), pic = episodePicture(e, showPic, true), c = comingFor(S, e), part = e.jf && e.jf.canResume ? e.jf.progress : c ? c.progress : 0;
        if (part) pic.appendChild(bar(part));
        const r = h('div', { class: 'erow f', tabindex: '-1', dataset: { line: '' } }, pic, h('div', { class: 'etext' }, h('div', { class: 'ename', text: nameOf(e) }), h('div', { class: 'esub' + (l.hot ? ' hot' : ''), text: l.text })),
          h('div', { class: 'eover', text: (e.jf && e.jf.overview) || (e.sonarr && e.sonarr.overview) || '' }), tickMark(true));
        r.addEventListener('click', () => { if (picks.on) { picks.toggle(keyOf(e)); mark(); } else if (e.jf) playJellyfin(e.jf, e.jf.canResume); else nothing(e); });
        list.appendChild(r);
      });
      Array.prototype.forEach.call(list.querySelectorAll('.ename'), (n, i) => { if (i < 40) fit(n, 0.7); });
      mark();
      const start = Math.max(0, rows.findIndex((e) => S.next && e.jf && e.jf.id === S.next.id));
      if (fresh) { scroller._gscrollTop = null; scroller.scrollTop = 0; }
      near(list.children[start]);
      if (onTab) focus(on);
      else if (at >= 0) focus(list.children[Math.min(at, rows.length - 1)]);
      else if (fresh) { list.children[start].dataset.autofocus = ''; focus(list.children[start]); }
    };
    S.sub = () => { if (S.show && S.show[S.season]) draw(); };
    el._onClose = () => { S.sub = null; };
    const leave = el._back;
    // Back while picking episodes: first up to the buttons, then out of picking, then out of the page.
    el._back = () => { if (!picks.on) leave(); else if (selbar.contains(document.activeElement)) stop(); else focus(selbar.querySelector('[data-k="done"]')); };
    el._keys = (e) => { if (e.keyCode !== KEY.UP || !top.contains(document.activeElement)) return false; leave(); return true; };
    draw(true);
  });
}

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

/** "2024 · 2h 08m · PG-13 · Drama · ★ 7.4"; for a show, the seasons in place of the running time. */
function metaLine(item) {
  const raw = item.raw || {};
  const n = (raw.seasons || []).filter((s) => s.seasonNumber > 0).length || raw.seasonCount || (raw.statistics && raw.statistics.seasonCount);
  return [item.year, item.service === 'SONARR' && n ? n + (n === 1 ? ' season' : ' seasons') : item.runtime ? runtimeText(item.runtime) : null, item.certification]
    .concat((item.genres || []).slice(0, 2), item.rating ? '★ ' + item.rating.toFixed(1) : null, item.network || raw.studio).filter(Boolean).join(' · ');
}

/** The one line that says where a title stands, and whether there is something to watch. */
function statusWords(item) {
  if (!item.inLibrary) return ['Not in your library', false];
  const off = item.monitored ? null : 'Unmonitored';
  const pct = downloads.percent[item.key], coming = pct == null ? null : comingWords(pct);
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
