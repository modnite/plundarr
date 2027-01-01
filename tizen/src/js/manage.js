// The panels for looking after a title: adding, choosing a release, its files, and importing a download by hand.
import { data, reloadLibrary, reloadMatches } from './data.js';
import { focus, preferred } from './nav.js';
import { h, clear, button, label, spinner, panel, prow, prose, heading, pickPanel, askPanel, field, toast } from './ui.js';
import { formatBytes, sizedImageUrl } from './arr.js';
import { plural } from './bulk.js';
import { findReleases, takeRelease } from './arriving.js';
import { language } from './languages.js';

const serverName = (c) => (c.service === 'RADARR' ? 'Radarr' : 'Sonarr');
const seasonName = (n) => (n === 0 ? 'Specials' : 'Season ' + n);
const bySeason = (a, b) => (a || 1e9) - (b || 1e9);

/** What was chosen the last time something was added, per server. */
function lastAdd(service, now) {
  let all = {};
  try { all = JSON.parse(localStorage.getItem('plundarr.add') || '{}') || {}; } catch (e) { /* first time */ }
  if (now) { all[service] = now; try { localStorage.setItem('plundarr.add', JSON.stringify(all)); } catch (e) { /* full */ } }
  return all[service] || {};
}

const EPISODES = [['all', 'All episodes'], ['future', 'New episodes only'], ['firstSeason', 'First season'], ['latestSeason', 'Latest season'], ['pilot', 'First episode'], ['none', 'None for now']];

/**
 * Quality, which episodes (for a show), folder, and whether to search right away, then the button. o: title, pic, sub,
 * note, yes and icon (the button), search (what the search switch is called), extra ({ label, get, set }: one more
 * switch), go(options) which resolves to the message to show.
 */
function addPanel(client, o) {
  let got = null, error = null, busy = false, profile, folder, monitor, now = lastAdd(client.service).search !== false;
  const ctx = panel(o.title, (box, p) => {
    if (error) { box.appendChild(prose(error)); p.foot(button('Close', p.close)); return; }
    if (!got || busy) { box.appendChild(spinner()); return; }
    if (o.note) box.appendChild(prose(o.note));
    const put = (text, value, f) => box.appendChild(prow(text, f, { value, go: !!f }));
    put('Quality', profile.name, () => pickPanel('Quality', got[0].map((x) => [x, x.name]), profile, (x) => { profile = x; p.draw(); }));
    if (client.service === 'SONARR' && !o.noEpisodes) put('Episodes to get', EPISODES.filter((x) => x[0] === monitor)[0][1], () => pickPanel('Which episodes?', EPISODES, monitor, (x) => { monitor = x; p.draw(); }));
    put('Folder', folder.path, got[1].length > 1 ? () => pickPanel('Folder', got[1].map((x) => [x, x.path]), folder, (x) => { folder = x; p.draw(); }) : null);
    if (o.extra) box.appendChild(prow(o.extra.label, () => { o.extra.set(!o.extra.get()); p.draw(); }, { on: o.extra.get() }));
    box.appendChild(prow(o.search || 'Start searching now', () => { now = !now; p.draw(); }, { on: now }));
    p.foot(button(o.yes || 'Add', () => {
      lastAdd(client.service, { profile: profile.id, folder: folder.path, monitor, search: now });
      busy = true; p.draw(true);
      o.go({ qualityProfileId: profile.id, rootFolderPath: folder.path, monitor, searchNow: now }).then((text) => { p.close(); toast(text); }, (e) => { p.close(); toast((o.fail || "Couldn't add it") + ': ' + e.message); });
    }, { icon: o.icon || 'down', autofocus: true }), button('Cancel', p.close));
  }, { pic: o.pic, sub: o.sub });
  Promise.all([client.qualityProfiles(), client.rootFolders()]).then((res) => {
    if (!res[0].length || !res[1].length) { error = 'Set up a quality profile and a root folder in ' + serverName(client) + ' first.'; return; }
    got = res;
    const was = lastAdd(client.service);
    profile = res[0].filter((x) => x.id === was.profile)[0] || res[0].filter((x) => /HD-1080p/.test(x.name))[0] || res[0][0];
    folder = res[1].filter((x) => x.path === was.folder)[0] || res[1][0];
    monitor = EPISODES.some((x) => x[0] === was.monitor) ? was.monitor : 'all';
  }, (e) => { error = "Can't reach " + serverName(client) + ': ' + e.message; }).then(() => { if (ctx.layer.parentNode) ctx.draw(true); });
}

async function addLooked(client, movies, opts) {
  let bad = 0;
  for (let i = 0; i < movies.length; i++) {
    try { await client.add(await client.lookupTmdb(movies[i]), opts); } catch (e) { bad++; if (e.status === 429) full = e.message; }
  }
  return bad;
}
let full = '';   // the day's titles are used up: what Plundarr said
const countText = (n, bad) => { const why = full || bad + " couldn't be added."; full = ''; return 'Added ' + (n - bad) + (bad ? '. ' + why : ''); };
const followUp = (service) => { reloadLibrary(service).then(() => reloadMatches()); };

/** Add one title, for a movie in a collection also the rest of it. */
export function addTitle(client, item, onAdded) {
  const col = client.service === 'RADARR' && item.raw.collection && item.raw.collection.tmdbId ? item.raw.collection : null;
  const seasons = (item.raw.seasons || []).filter((s) => s.seasonNumber > 0).length;
  let rest = false;
  addPanel(client, {
    title: 'Add ' + item.title, pic: item.poster || '', sub: [item.year, client.service === 'RADARR' ? 'Movie' : 'Show', seasons ? plural(seasons, 'season') : null].filter(Boolean).join(' · '),
    extra: col ? { label: 'Add the rest of its collection', get: () => rest, set: (v) => { rest = v; } } : null,
    go: async (opts) => {
      const added = await client.add(item, opts);
      followUp(client.service);
      onAdded(added);
      let more = '';
      if (rest) {
        const c = await client.collectionSoon(col.tmdbId);
        if (!c || c.movies.length < 2) more = ". Radarr hasn't loaded the rest of the collection yet. Try again from Collections in a minute";
        else {
          const have = {}; (await client.library()).forEach((m) => { have[m.raw.tmdbId] = true; });
          const missing = c.movies.filter((m) => !have[m.raw.tmdbId]), bad = await addLooked(client, missing, opts);
          if (missing.length) more = ' and ' + (missing.length - bad) + ' more' + (bad ? '. ' + bad + " couldn't be added" : '');
          followUp(client.service);
        }
      }
      return 'Added ' + item.title + more + (opts.searchNow && !more ? ' and started searching' : '');
    },
  });
}

/** Add several titles of one server. [then] runs when they are added. */
export function addMany(client, items, then) {
  if (items.length === 1) { addTitle(client, items[0], then); return; }
  addPanel(client, {
    title: 'Add ' + plural(items.length, client.service === 'RADARR' ? 'movie' : 'show'), note: names(items),
    go: async (opts) => {
      let bad = 0;
      for (let i = 0; i < items.length; i++) { try { await client.add(items[i], opts); } catch (e) { bad++; if (e.status === 429) full = e.message; } }
      followUp(client.service);
      then();
      return countText(items.length, bad);
    },
  });
}
const names = (items) => items.slice(0, 6).map((x) => x.title).join(', ') + (items.length > 6 ? ' and ' + (items.length - 6) + ' more' : '');

/** The movies of a collection that aren't in the library. */
export function addCollection(c, title, missing) {
  const client = data.clients.RADARR;
  addPanel(client, {
    title: missing.length === 1 ? 'Add ' + missing[0].title : 'Add ' + plural(missing.length, 'movie'), note: missing.length > 1 ? names(missing) : '', pic: c.poster || '', sub: title + ' collection',
    go: (opts) => addLooked(client, missing, opts).then((bad) => { followUp('RADARR'); return countText(missing.length, bad) + (bad ? '' : ' from ' + title); }),
  });
}

/** Radarr adds the new movies of a collection it follows by itself. */
export function followCollection(c, title) {
  const client = data.clients.RADARR;
  if (c.monitored) { client.followCollection(c, false).then(() => { toast('Stopped following ' + title); reloadLibrary('RADARR'); }, (e) => toast(e.message)); return; }
  addPanel(client, {
    title: 'Follow ' + title + '?', note: 'Radarr adds new movies in it by itself, like this.', yes: 'Follow', icon: 'markf', search: 'Search for them too', fail: "Couldn't follow it",
    go: (opts) => client.followCollection(c, true, opts).then(() => { reloadLibrary('RADARR'); return 'Following ' + title; }),
  });
}

/** What the indexers have for [what] (see ArrClient.releases). OK downloads one. */
export function releasesPanel(client, what, title) {
  let list = null, error = null, shown = 20, longer = false;
  const got = {};
  const ctx = panel('Choose a release', (body, p) => {
    const again = (first) => button('Search again', () => { longer = true; list = null; error = null; ask(); p.draw(true); }, { icon: 'restart', autofocus: first });
    if (error || (list && !list.length)) { body.appendChild(prose(error || 'No indexer has a copy of ' + title + ' right now.')); p.foot(again(true), button('Close', p.close)); return; }
    if (!list) { body.appendChild(prose(longer ? 'Asking every indexer about ' + title + '. This can take a minute.' : 'Asking every indexer about ' + title + '.')); body.appendChild(spinner()); p.foot(button('Close', p.close)); return; }
    list.slice(0, shown).forEach((r) => {
      const take = () => { toast('Getting ' + r.name); takeRelease(client, r, what).then(() => { got[r.guid] = true; toast('Downloading. It shows in Activity.'); if (p.layer.parentNode) p.draw(); }, (e) => toast("Couldn't download it: " + e.message)); };
      body.appendChild(prow(r.name, () => {
        if (got[r.guid]) return;
        if (!r.rejected) { take(); return; }
        const n = /^(B|D)/.test(r.name) ? r.name : r.name.charAt(0).toLowerCase() + r.name.slice(1);
        askPanel('Get it anyway?', { text: 'This ' + n + ' was turned down: ' + (r.why.join('. ') || "it isn't what your rules ask for").replace(/\.$/, '') + '.', yes: 'Get it', icon: 'down', safe: true, go: take });
      }, { sub: [r.line, r.rejected ? r.plainWhy.slice(0, 2).join(' · ') || 'Turned down' : null], bad: r.rejected, tick: !!got[r.guid], end: got[r.guid] ? null : 'down', cls: 'rel' }));
    });
    p.foot(list.length > shown ? button('Show more', () => { shown += 20; p.draw(); }, { icon: 'dn' }) : null, again());
  }, { wide: true });
  function ask() {
    findReleases(client, what, longer).then((l) => { list = l; }, (e) => { error = "Couldn't ask the indexers: " + e.message; }).then(() => { if (ctx.layer.parentNode) ctx.draw(true); });
  }
  ask();
}

/** For a show: a whole season or one missing episode, then the releases. show: { season: [{ number, title, sonarr }] }. */
export function chooseEpisode(client, item, show, season) {
  const seasons = Object.keys(show || {}).map(Number).filter((n) => show[n].some((e) => e.sonarr)).sort(bySeason);
  if (!seasons.length) { toast('No episodes listed yet.'); return; }
  let all = false;
  if (seasons.indexOf(season) < 0) season = seasons[seasons.length - 1];
  panel('Choose a release for', (body, p) => {
    const rows = show[season].filter((e) => e.sonarr), gone = rows.filter((e) => !e.sonarr.hasFile && !(e.sonarr.air > Date.now())), some = all || !gone.length ? rows : gone;
    body.appendChild(prow('All of ' + seasonName(season).toLowerCase(), () => { p.close(); releasesPanel(client, { seriesId: item.id, seasonNumber: season }, item.title + ', ' + seasonName(season)); }, { sub: gone.length ? gone.length + ' of ' + rows.length + ' missing' : 'All ' + rows.length + ' on disk', go: true }));
    some.forEach((e) => body.appendChild(prow(e.number + '. ' + e.title, () => { p.close(); releasesPanel(client, { episodeId: e.sonarr.id }, item.title + ', ' + seasonName(season) + ', ' + e.number + '. ' + e.title); }, { sub: e.sonarr.hasFile ? 'On disk' : e.sonarr.air > Date.now() ? 'Not out yet' : 'Missing', go: true })));
    if (some.length < rows.length) body.appendChild(prow('The other episodes', () => { all = true; p.draw(); }, { sub: plural(rows.length - some.length, 'episode') + ' on disk or not out yet', go: true }));
    if (seasons.length > 1) body.appendChild(prow('Another season', () => pickPanel('Which season?', seasons.map((n) => [n, seasonName(n)]), season, (n) => { season = n; all = false; p.draw(true); }), { sub: seasons.filter((n) => n !== season).map((n) => (n === 0 ? 'specials' : n)).join(', '), go: true }));
  });
}

/** What is in a movie's file: its picture, sound and subtitles. */
function insideFile(item) {
  const mi = item.raw.movieFile && item.raw.movieFile.mediaInfo;
  if (!mi) return [];
  const word = (k) => { const v = mi[k]; return v && String(v) !== '0' ? String(v) : ''; };
  const list = (k) => word(k).split(/[/,]/).map((x) => x.trim()).filter((x, i, a) => x && x !== 'und' && a.indexOf(x) === i).map((c) => { const l = language(c); return (l && l.name) || c; });
  const hdr = word('videoDynamicRangeType') ? word('videoDynamicRangeType').replace(/^DV.*/, 'Dolby Vision') : word('videoDynamicRange'), subs = list('subtitles');
  return [['Picture', [word('resolution').replace('x', ' × '), hdr, word('videoCodec')].filter(Boolean).join(', ')], ['Sound', [list('audioLanguages')[0], word('audioCodec'), word('audioChannels')].filter(Boolean).join(' ')], ['Subtitles', subs.slice(0, 3).join(', ') + (subs.length > 3 ? ' and ' + (subs.length - 3) + ' more' : '')]].filter((x) => x[1]);
}

/** The files of a title. A show's files each have a bin; a movie has one file, with what is in it. */
export function filesPanel(client, item, onChanged, first) {
  const film = client.service === 'RADARR';
  let files = null, error = null;
  const ctx = panel('Files', (body, p) => {
    if (error) { body.appendChild(prose("Couldn't load the files: " + error)); p.foot(button('Close', p.close)); return; }
    if (!files) { body.appendChild(spinner()); return; }
    if (!files.length) { body.appendChild(prose('No files on disk.')); p.foot(button('Done', p.close, { icon: 'check' })); return; }
    const drop = (list, what) => askPanel(list.length === 1 ? 'Delete this file?' : 'Delete ' + list.length + ' files?', {
      text: what + ', ' + formatBytes(list.reduce((n, f) => n + f.size, 0)) + ', is deleted from the disk for good. ' + (film ? 'The movie stays in your list as missing, so it may download again.' : 'The show stays in your list with ' + (list.length === 1 ? 'it missing, so it' : 'them missing, so they') + ' may download again.'),
      yes: 'Delete', icon: 'bin', no: list.length === 1 ? 'Keep it' : 'Keep them', safe: true,
      go: () => client.deleteFiles(list.map((f) => f.id)).then(() => { files = files.filter((f) => list.indexOf(f) < 0); toast('Deleted ' + (list.length === 1 ? what : list.length + ' files')); onChanged(); if (p.layer.parentNode) p.draw(true); }, (e) => toast("Couldn't delete: " + e.message)),
    });
    if (film && files.length === 1) {
      const f = files[0];
      body.appendChild(h('div', { class: 'fileof' }, h('div', { class: 'pname', text: item.title }), h('div', { class: 'psub', text: f.sub })));
      insideFile(item).forEach(([k, v]) => body.appendChild(h('div', { class: 'factrow' }, k, h('span', { text: v }))));
      p.foot(button('Done', p.close, { icon: 'check' }), button('Delete file', () => drop([f], item.title), { icon: 'bin' }));
      return;
    }
    const seasons = files.map((f) => f.season).filter((n, i, a) => a.indexOf(n) === i).sort((a, b) => (b === first) - (a === first) || bySeason(a, b));
    seasons.forEach((n) => {
      const of = files.filter((f) => f.season === n);
      if (n != null) body.appendChild(prow('All of ' + seasonName(n).toLowerCase(), () => drop(of, item.title + ', ' + seasonName(n).toLowerCase()), { sub: plural(of.length, 'file') + ' · ' + formatBytes(of.reduce((a, f) => a + f.size, 0)), end: 'bin' }));
      of.forEach((f) => body.appendChild(prow(f.name, () => drop([f], f.name.replace(/^[\d, ]+\. /, '')), { sub: f.sub, end: 'bin' })));
    });
    p.foot(button('Done', p.close, { icon: 'check' }));
  });
  client.files(item).then((l) => { files = l; }, (e) => { error = e.message; }).then(() => { if (ctx.layer.parentNode) ctx.draw(true); });
}

/** Picks one title of a library. The ones that look like [hint] come first; "Type a name" finds any other. */
function pickTitle(title, hint, list, now, onPick) {
  let words = '';
  const plain = (s) => String(s).toLowerCase().replace(/[^a-z0-9]+/g, ' ').trim(), like = ' ' + plain(hint) + ' ';
  const best = list.filter((it) => like.indexOf(' ' + plain(it.title) + ' ') >= 0).sort((a, b) => b.title.length - a.title.length);
  const rest = list.filter((it) => best.indexOf(it) < 0).sort((a, b) => ((b.raw.added || '') > (a.raw.added || '') ? 1 : -1));
  panel(title, (body, p) => {
    const f = field('', words, { cls: 'hidden', onDone: (t) => { f.classList.add('hidden'); words = t.trim(); p.draw(true); } });
    body.appendChild(f);
    const hit = (now ? [now] : []).concat(best, rest).filter((it, i, a) => a.indexOf(it) === i && (!words || plain(it.title).indexOf(plain(words)) >= 0));
    if (!hit.length) body.appendChild(prose('Nothing in your library is called "' + words + '".'));
    hit.slice(0, 30).forEach((it) => body.appendChild(prow(it.title, () => { p.close(); onPick(it); }, { pic: it.poster || '', sub: it.year ? String(it.year) : null, tick: it === now, autofocus: it === now })));
    p.foot(button('Type a name', () => { f.classList.remove('hidden'); focus(f); f.click(); }, { icon: 'search' }));
  });
}

/** Picks an episode: the seasons as words over its episodes. */
function pickEpisode(eps, now, onPick) {
  const seasons = eps.map((e) => e.season).filter((n, i, a) => a.indexOf(n) === i).sort(bySeason);
  let season = now ? now.season : seasons[0];
  panel('Which episode?', (body, p) => {
    body.appendChild(h('div', { class: 'seasons side2', dataset: { marginX: '80' } }, seasons.map((n) => {
      const w = h('div', { class: 'season f' + (n === season ? ' on' : ''), tabindex: '-1' }, label(seasonName(n)));
      w.addEventListener('click', () => { season = n; p.draw(); });
      return w;
    })));
    eps.filter((e) => e.season === season).forEach((e) => body.appendChild(prow(e.number + '. ' + e.title, () => { p.close(); onPick(e); }, { tick: !!now && e.id === now.id, autofocus: now ? e.id === now.id : false })));
  });
}

const MODES = (client) => [['auto', serverName(client) + ' decides'], ['move', 'Move the file'], ['copy', 'Copy the file']];

/** Says by hand what a finished download is. Plundarr's best guess is filled in; OK on a line changes it. */
export function matchPanel(client, entry, done) {
  const film = client.service === 'RADARR', library = (film ? data.movies : data.shows) || [], short = (f) => String(f.relativePath || f.path || '').replace(/^.*[\\/]/, '');
  let files = null, error = null, title = library.filter((x) => x.id === entry.itemId)[0] || null, eps = [], mode = 'auto', head = null;
  const known = (t) => { title = t; if (film || !t) return Promise.resolve(); return client.episodes(t).then((l) => { eps = l; }, () => { eps = []; }); };
  const ctx = panel('Import by hand', (body, p) => {
    if (error) { body.appendChild(prose(error)); p.foot(button('Close', p.close)); return; }
    if (!files) { body.appendChild(prose('Looking at the files.')); body.appendChild(spinner()); p.foot(button('Cancel', p.close)); return; }
    if (title && (title.fanart || title.poster)) body.appendChild(h('div', { class: 'guess', style: 'background-image:url("' + (title.fanart ? sizedImageUrl(title.fanart, 780) : title.poster) + '")' }));
    body.appendChild(prose(title ? "Plundarr's best guess is below. Press OK on a line to change it." : 'Plundarr has no guess. Press OK on a line to say what it is.'));
    const put = (text, value, f, o) => body.appendChild(prow(text, f, Object.assign({ value, go: true }, o)));
    put(film ? 'Movie' : 'Show', title ? title.title : 'Choose it', () => pickTitle(film ? 'Which movie is this?' : 'Which show is this?', entry.release + ' ' + short(files[0]), library, title, (t) => { files.forEach((f) => { f.ep = null; }); known(t).then(() => { files.forEach(guess); p.draw(); }); }));
    files.forEach((f, i) => {
      const one = files.length === 1, e = f.ep;
      if (!film) put(one ? 'Episode' : short(f), f.skip ? 'Skip it' : e ? 'Season ' + e.season + ', ' + e.number + '. ' + e.title : 'Choose it', () => { if (!title) { toast('Choose the show first.'); return; } if (one || !f.ep || f.skip) { f.skip = false; pickEpisode(eps, f.ep, (x) => { f.ep = x; p.draw(); }); } else pickPanel(short(f), [['pick', 'Another episode'], ['skip', 'Skip this file']], null, (w) => { if (w === 'skip') { f.skip = true; p.draw(); } else pickEpisode(eps, f.ep, (x) => { f.ep = x; p.draw(); }); }); }, one ? null : { cls: 'stack' });
      if (i === files.length - 1) put('Quality', files[0].quality.quality.name, () => client.call('GET', 'qualitydefinition').then((l) => pickPanel('Which quality is it?', l.map((x) => x.quality).filter((q) => q && q.name !== 'Unknown').reverse().map((q) => [q.id, q.name]), files[0].quality.quality.id, (id) => { const q = l.filter((x) => x.quality.id === id)[0].quality; files.forEach((x) => { x.quality = Object.assign({}, x.quality, { quality: q }); }); p.draw(); }), (x) => toast(x.message)));
    });
    put('When importing', MODES(client).filter((m) => m[0] === mode)[0][1], () => pickPanel('When importing', MODES(client), mode, (m) => { mode = m; p.draw(); }));
    const ready = title && (film || files.some((f) => f.ep && !f.skip));
    p.foot(button('Import', () => {
      if (!ready) { toast(title ? 'Choose the episode first.' : 'Choose the ' + (film ? 'movie' : 'show') + ' first.'); return; }
      p.close();
      const list = film ? [[files[0], { movieId: title.id }]] : files.filter((f) => f.ep && !f.skip).map((f) => [f, { seriesId: title.id, episodeIds: f.more && f.ep === f.first ? f.more : [f.ep.id] }]);
      client.importAs(entry, list, mode).then(() => { toast('Importing ' + entry.title); done(); }, (e) => toast(e.message));
    }, { icon: 'hand', autofocus: true }), button('Cancel', p.close));
  });
  /** The server's own match, else the season and episode in the file's name, else the episode the download is for. */
  const guess = (f) => {
    if (film || f.ep) return;
    const own = f.series && title && f.series.id === title.id && f.episodes && f.episodes.length ? f.episodes : null;
    if (own) { f.more = own.map((x) => x.id); f.ep = f.first = eps.filter((e) => e.id === own[0].id)[0] || null; return; }
    const m = /s(\d{1,2})[ ._-]?e(\d{1,3})/i.exec(short(f)) || /(?:^|\D)(\d{1,2})x(\d{2,3})(?:\D|$)/.exec(short(f));
    f.ep = (m && eps.filter((e) => e.season === +m[1] && e.number === +m[2])[0]) || (files.length === 1 && eps.filter((e) => e.id === entry.episodeId)[0]) || null;
  };
  client.importFiles(entry).then((l) => {
    l = l.filter((f) => f.quality && f.quality.quality);
    if (!l.length) { error = 'There is no video in this download.'; return null; }
    // The biggest file is the movie; samples and extras stay behind.
    if (film) l = [l.sort((a, b) => (b.size || 0) - (a.size || 0))[0]];
    const own = film ? l[0].movie : (l.filter((f) => f.series)[0] || {}).series;
    return known((own && library.filter((x) => x.id === own.id)[0]) || title).then(() => { files = l; files.forEach(guess); });
  }, (e) => { error = "Can't look at the files: " + e.message; }).then(() => { if (ctx.layer.parentNode) ctx.draw(true); });
}
