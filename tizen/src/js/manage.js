// The panels for looking after a title: adding, choosing a release, its files, and matching a download by hand.
import { data, reloadLibrary, reloadMatches } from './data.js';
import { focus, preferred } from './nav.js';
import { h, clear, button, spinner, panel, prow, pickPanel, field, toast } from './ui.js';
import { formatBytes } from './arr.js';
import { askPanel, plural } from './bulk.js';
import { findReleases, takeRelease } from './arriving.js';

const serverName = (c) => (c.service === 'RADARR' ? 'Radarr' : 'Sonarr');
const heading = (text) => h('h3', { class: 'panelhead', text });

/** What was chosen the last time something was added, per server. */
function lastAdd(service, now) {
  let all = {};
  try { all = JSON.parse(localStorage.getItem('plundarr.add') || '{}') || {}; } catch (e) { /* first time */ }
  if (now) { all[service] = now; try { localStorage.setItem('plundarr.add', JSON.stringify(all)); } catch (e) { /* full */ } }
  return all[service] || {};
}

const EPISODES = [['all', 'All episodes'], ['future', 'New episodes only'], ['firstSeason', 'First season'], ['latestSeason', 'Latest season'], ['pilot', 'First episode'], ['none', 'None for now']];

/**
 * Quality, folder and (for a show) which episodes, then the buttons. o: title, note, yes ([[label, searchNow]]),
 * extra ({ label, get, set }: one more switch), go(options) which resolves to the message to show.
 */
export function addPanel(client, o) {
  panel(o.title, (box, p) => {
    box.appendChild(spinner());
    const sorry = (text) => { clear(box).appendChild(h('p', { class: 'pnote', text })); box.appendChild(prow('Close', p.close, { last: true })); focus(preferred(box)); };
    Promise.all([client.qualityProfiles(), client.rootFolders()]).then(([profiles, folders]) => {
      if (!profiles.length || !folders.length) { sorry('Set up a quality profile and a root folder in ' + serverName(client) + ' first.'); return; }
      const was = lastAdd(client.service);
      let profile = profiles.find((x) => x.id === was.profile) || profiles.find((x) => /HD-1080p/.test(x.name)) || profiles[0];
      let folder = folders.find((x) => x.path === was.folder) || folders[0];
      let monitor = EPISODES.some((x) => x[0] === was.monitor) ? was.monitor : 'all';
      const go = (searchNow) => {
        lastAdd(client.service, { profile: profile.id, folder: folder.path, monitor });
        clear(box).appendChild(spinner());
        o.go({ qualityProfileId: profile.id, rootFolderPath: folder.path, monitor, searchNow })
          .then((text) => { p.close(); toast(text); }, (e) => { p.close(); toast((o.fail || "Couldn't add it") + ': ' + e.message); });
      };
      const form = (first) => {
        clear(box);
        if (o.note) box.appendChild(h('p', { class: 'pnote', text: o.note }));
        const rows = [
          prow('Quality', () => pickPanel('Quality', profiles.map((x) => [x, x.name]), profile, (x) => { profile = x; form(0); }), { value: profile.name, go: true }),
          prow('Folder', () => { if (folders.length > 1) pickPanel('Folder', folders.map((x) => [x, x.path]), folder, (x) => { folder = x; form(1); }); }, { value: folder.path, go: folders.length > 1 }),
        ];
        if (client.service === 'SONARR') rows.push(prow('Episodes to get', () => pickPanel('Episodes to get', EPISODES, monitor, (x) => { monitor = x; form(2); }), { value: EPISODES.find((x) => x[0] === monitor)[1], go: true }));
        if (o.extra) { const n = rows.length; rows.push(prow(o.extra.label, () => { o.extra.set(!o.extra.get()); form(n); }, { on: o.extra.get() })); }
        const yes = o.yes.map(([label, s], i) => button(label, () => go(s), { kind: i ? '' : 'primary', cls: 'wide' }));
        rows.concat(yes).forEach((x) => box.appendChild(x));
        focus(first == null ? yes[0] : rows[first]);
      };
      form();
    }, (e) => sorry(e.message));
  });
}

const SEARCH_OR_NOT = [['Add and search', true], ['Just add', false]];

/** Adds movies of a collection that only Radarr's collection knows: each is looked up first. Resolves to how many failed. */
async function addLooked(client, movies, opts) {
  let bad = 0;
  for (let i = 0; i < movies.length; i++) {
    try { await client.add(await client.lookupTmdb(movies[i]), opts); } catch (e) { bad++; }
  }
  return bad;
}
const countText = (n, bad) => 'Added ' + (n - bad) + (bad ? '. ' + bad + " couldn't be added." : '');
const followUp = (service) => { reloadLibrary(service).then(() => reloadMatches()); };

/** Add one title, for a movie in a collection also the rest of it. */
export function addTitle(client, item, onAdded) {
  const col = client.service === 'RADARR' && item.raw.collection && item.raw.collection.tmdbId ? item.raw.collection : null;
  let rest = false;
  addPanel(client, {
    title: 'Add ' + item.title, yes: SEARCH_OR_NOT,
    extra: col ? { label: 'Also add the rest of ' + (col.title || col.name || 'its collection'), get: () => rest, set: (v) => { rest = v; } } : null,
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

/** Add several titles of one server. [then] runs when the panel is done with, added or not. */
export function addMany(client, items, then) {
  addPanel(client, {
    title: 'Add ' + (items.length === 1 ? items[0].title : plural(items.length, client.service === 'RADARR' ? 'movie' : 'show')),
    note: items.length > 1 ? items.map((x) => x.title).join(', ') : '', yes: SEARCH_OR_NOT,
    go: async (opts) => {
      let bad = 0;
      for (let i = 0; i < items.length; i++) { try { await client.add(items[i], opts); } catch (e) { bad++; if (items.length === 1) throw e; } }
      followUp(client.service);
      then();
      return items.length === 1 ? 'Added ' + items[0].title : countText(items.length, bad);
    },
  });
}

/** A collection: follow it, or add the movies that are missing. */
export function collectionPanel(c, missing) {
  const client = data.clients.RADARR;
  panel(c.title, (body, p) => {
    if (c.overview) body.appendChild(h('p', { class: 'pnote', text: c.overview }));
    body.appendChild(prow('Follow collection', () => {
      p.close();
      if (c.monitored) client.followCollection(c, false).then(() => { toast('Stopped following ' + c.title); reloadLibrary('RADARR'); }, (e) => toast(e.message));
      else addPanel(client, { title: 'Follow ' + c.title, fail: "Couldn't follow it", note: 'Radarr adds new movies in it by itself, like this.', yes: [['Follow and search', true], ['Follow, no searching', false]], go: (opts) => client.followCollection(c, true, opts).then(() => { reloadLibrary('RADARR'); return 'Following ' + c.title; }) });
    }, { on: c.monitored, sub: 'Radarr adds new movies in it by itself', last: !missing.length }));
    if (missing.length) body.appendChild(prow('Add ' + missing.length + ' missing', () => {
      p.close();
      addPanel(client, { title: 'Add ' + missing.length + ' from ' + c.title, note: missing.map((m) => m.title).join(', '), yes: SEARCH_OR_NOT, go: (opts) => addLooked(client, missing, opts).then((bad) => { followUp('RADARR'); return countText(missing.length, bad) + (bad ? '' : ' from ' + c.title); }) });
    }, { icon: 'plus', go: true, last: true }));
  });
}

/** What the indexers have for [what] (see ArrClient.releases). OK downloads one. */
export function releasesPanel(client, what, name) {
  let list = null, error = null, shown = 30, longer = false;
  const got = {};
  const ctx = panel('Choose a release', (body, p) => {
    body.appendChild(h('p', { class: 'pnote', text: name }));
    if (error) { body.appendChild(h('p', { class: 'pnote', text: error })); body.appendChild(prow('Try again', () => { error = null; ask(p); p.draw(true); }, { last: true })); return; }
    if (!list) { body.appendChild(h('p', { class: 'pnote', text: longer ? 'Asking every indexer. This can take a minute.' : 'Asking every indexer.' })); body.appendChild(spinner()); body.appendChild(prow('Close', p.close, { last: true })); return; }
    if (!list.length) { body.appendChild(h('p', { class: 'pnote', text: 'No indexer has a copy right now.' })); body.appendChild(prow('Close', p.close, { last: true })); return; }
    list.slice(0, shown).forEach((r) => {
      const take = () => takeRelease(client, r, what).then(() => { got[r.guid] = true; toast('Downloading. It shows in Activity.'); if (p.layer.parentNode) p.draw(); }, (e) => toast("Couldn't download it: " + e.message));
      const row = prow(r.title.replace(/([._])/g, '$1\u200b'), () => { if (got[r.guid]) return; if (r.rejected) askPanel('Download it anyway?', r.why.join('\n') || serverName(client) + ' turned this one down.', 'Download', take); else take(); }, { sub: r.line + '\n' + r.from + (r.rejected ? '\nTurned down: ' + (r.why[0] || 'no reason given') : ''), tick: !!got[r.guid] });
      row.classList.add('rel');
      body.appendChild(row);
    });
    if (list.length > shown) body.appendChild(prow('Show more', () => { shown += 30; p.draw(); }, { value: String(list.length - shown), last: true }));
    else if (list.some((r) => r.quick)) body.appendChild(prow('Search longer', () => { longer = true; list = null; ask(p); p.draw(true); }, { last: true }));
  });
  function ask(p) {
    findReleases(client, what, longer).then((l) => { list = l; }, (e) => { error = "Couldn't ask the indexers: " + e.message; }).then(() => { if (p.layer.parentNode) p.draw(true); });
  }
  ask(ctx);
}

/** For a show: a whole season or one episode, then the releases. show: { season: [{ number, title, sonarr }] }. */
export function chooseEpisode(client, item, show) {
  const label = (n) => (n === 0 ? 'Specials' : 'Season ' + n);
  const seasons = Object.keys(show || {}).map(Number).filter((n) => show[n].some((e) => e.sonarr)).sort((a, b) => (b || -1) - (a || -1));
  if (!seasons.length) { toast('No episodes listed yet.'); return; }
  pickPanel('Choose a release', seasons.map((n) => [n, label(n)]), null, (n) => {
    pickPanel(label(n), [[null, 'The whole season']].concat(show[n].filter((e) => e.sonarr).map((e) => [e, e.number + '. ' + e.title])), undefined, (e) => {
      if (e) releasesPanel(client, { episodeId: e.sonarr.id }, item.title + ', ' + label(n) + ', ' + e.number + '. ' + e.title);
      else releasesPanel(client, { seriesId: item.id, seasonNumber: n }, item.title + ', ' + label(n));
    });
  });
}

/** The files of a title. OK on one deletes it, after asking. */
export function filesPanel(client, item, onChanged) {
  panel('Files', (body, p) => {
    body.appendChild(spinner());
    client.files(item).then((files) => {
      const fill = () => {
        clear(body);
        body.appendChild(h('p', { class: 'pnote', text: files.length ? item.title + ' · ' + plural(files.length, 'file') + ' · ' + formatBytes(files.reduce((n, f) => n + f.size, 0)) : 'No files on disk.' }));
        const drop = (list, what) => askPanel('Delete ' + what + '?', 'This is permanent. ' + serverName(client) + ' keeps the title and marks it missing.', 'Delete', () => client.deleteFiles(list.map((f) => f.id)).then(() => {
          files = files.filter((f) => list.indexOf(f) < 0); toast('Deleted ' + what); onChanged();
          if (p.layer.parentNode) { fill(); focus(preferred(body)); }
        }, (e) => toast("Couldn't delete: " + e.message)));
        let season = null;
        files.forEach((f) => {
          if (f.season != null && f.season !== season) {
            season = f.season;
            const of = files.filter((x) => x.season === f.season), name = f.season === 0 ? 'Specials' : 'Season ' + f.season;
            body.appendChild(heading(name + ' · ' + formatBytes(of.reduce((n, x) => n + x.size, 0))));
            if (of.length > 1) body.appendChild(prow('Delete all of ' + name, () => drop(of, plural(of.length, 'file')), { icon: 'trash' }));
          }
          body.appendChild(prow(f.name, () => drop([f], f.season == null ? 'the file' : f.name), { sub: f.sub, icon: 'trash' }));
        });
        body.appendChild(prow('Done', p.close, { last: true, autofocus: !files.length }));
      };
      fill();
      if (p.layer.parentNode) focus(preferred(body));
    }, (e) => { clear(body).appendChild(h('p', { class: 'pnote', text: "Couldn't load the files: " + e.message })); body.appendChild(prow('Close', p.close, { last: true })); focus(preferred(body)); });
  });
}

/** Picks one title of a library, with a box to filter by name. */
function pickTitle(title, note, list, onPick) {
  let words = '';
  panel(title, (body, p) => {
    if (note) body.appendChild(h('p', { class: 'pnote', text: note }));
    const f = field('Filter by name', words, { onDone: (t) => { if (t.trim() !== words) { words = t.trim(); p.draw(); } } });
    body.appendChild(f);
    const hit = list.filter((it) => it.title.toLowerCase().indexOf(words.toLowerCase()) >= 0);
    hit.slice(0, 40).forEach((it) => body.appendChild(prow(it.title, () => { p.close(); onPick(it); }, { value: it.year ? String(it.year) : null })));
    body.appendChild(h('p', { class: 'pnote', text: !hit.length ? 'No matches.' : hit.length > 40 ? 'Showing 40 of ' + hit.length + '. Type part of the name to see others.' : '' }));
  });
}

/** Says by hand what a finished download is, when the server can't tell. */
export function matchPanel(client, entry, done) {
  toast('Looking at the files');
  client.importFiles(entry).then((files) => {
    files = files.filter((f) => f.quality);
    if (!files.length) { toast('No video files in this download.'); return; }
    const film = client.service === 'RADARR', short = (f) => String(f.relativePath || f.path || '').replace(/^.*[\\/]/, '');
    const send = (list) => client.importAs(entry, list).then(() => { toast('Importing ' + entry.title); done(); }, (e) => toast(e.message));
    if (film) {
      // The biggest file is the movie; samples and extras stay behind.
      const main = files.slice().sort((a, b) => (b.size || 0) - (a.size || 0))[0];
      pickTitle('Which movie is this?', short(main), data.movies || [], (m) => send([[main, { movieId: m.id }]]));
      return;
    }
    const withShow = (s) => client.episodes(s).then((eps) => {
      const out = [];
      const next = (i) => {
        if (i >= files.length) { if (out.length) send(out); else toast('Nothing was matched.'); return; }
        const f = files[i], known = f.series && f.series.id === s.id && f.episodes && f.episodes.length;
        if (known) { out.push([f, { seriesId: s.id, episodeIds: f.episodes.map((x) => x.id) }]); next(i + 1); return; }
        const seasons = eps.map((e) => e.season).filter((n, k, a) => a.indexOf(n) === k).sort((a, b) => (a || 1e9) - (b || 1e9));
        pickPanel('Which season?', seasons.map((n) => [n, n === 0 ? 'Specials' : 'Season ' + n]).concat([[-1, 'Skip this file']]), null, (n) => {
          if (n === -1) { next(i + 1); return; }
          pickPanel('Which episode?', eps.filter((e) => e.season === n).map((e) => [e, e.number + '. ' + e.title]), null, (e) => { out.push([f, { seriesId: s.id, episodeIds: [e.id] }]); next(i + 1); }, short(f));
        }, short(f) + (files.length > 1 ? ' (' + (i + 1) + ' of ' + files.length + ')' : ''));
      };
      next(0);
    }, (e) => toast(e.message));
    const known = (data.shows || []).find((x) => x.id === entry.itemId);
    if (known) withShow(known); else pickTitle('Which show is this?', short(files[0]), data.shows || [], withShow);
  }, (e) => toast(e.message));
}
