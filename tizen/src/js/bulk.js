// Doing one thing to several titles, downloads or episodes. Everything is a labelled button; nothing hides behind a long press.
import { limited } from './own.js';
import { data, jfFor, reloadLibrary, reloadMatches } from './data.js';
import { h, icon, button, sheet, panel, prow, prose, heading, askPanel, toast } from './ui.js';
import { focus } from './nav.js';
import { lowQuality, formatBytes, nothingToSearch } from './arr.js';
import { matchPanel } from './manage.js';

export function plural(n, one) { return n + ' ' + one + (n === 1 ? '' : 's'); }
export function word(items) { return items.length === 1 ? items[0].title : plural(items.length, items[0].service === 'RADARR' ? 'movie' : 'show'); }

/** Runs [f] for each of [list], one after the other. Resolves to how many failed. */
export function each(list, f) {
  let failed = 0;
  return list.reduce((p, x) => p.then(() => f(x)).catch(() => { failed++; }), Promise.resolve()).then(() => failed);
}

/** Which things are picked, by key. */
export class Picks {
  constructor() { this.on = false; this.keys = {}; }
  has(k) { return this.keys[k] === true; }
  toggle(k) { if (this.keys[k]) delete this.keys[k]; else this.keys[k] = true; return this.has(k); }
  set(list) { this.keys = {}; list.forEach((k) => { this.keys[k] = true; }); }
  stop() { this.on = false; this.keys = {}; }
}

/** The tick on a picture, or (row) at the end of a row. */
export function tickMark(row) { return h('span', { class: row ? 'lpick' : 'tick' }, icon('check', 40, 2.2)); }

/** A Select button; [f] starts picking. */
export function selectButton(f) { const b = button('Select', f, { icon: 'check', small: true }); b.dataset.k = 'select'; return b; }

/**
 * Fills [box] with what can be done with [n] picked things: how many, All, None and Done, and a sheet with the actions.
 * acts: [[icon, label, what it does, cannot be used now]]. The remote stays on the same button when it is filled again.
 */
export function fillBar(box, n, acts, o) {
  const at = Array.prototype.indexOf.call(box.querySelectorAll('.f'), document.activeElement);
  while (box.firstChild) box.removeChild(box.firstChild);
  acts = acts.filter(Boolean);
  const done = button('Done', o.done, { icon: 'check', small: true }), one = acts.length === 1 ? acts[0] : null;
  done.dataset.k = 'done';
  box.appendChild(h('div', { class: 'selhead' }, h('h2', { text: n ? n + ' chosen' : 'Press OK on each one' }),
    one ? button(one[1], () => { if (n && !one[3]) one[2](); }, { icon: one[0], small: true, cls: n && !one[3] ? '' : 'disabled' }) : null,
    one ? null : button('All', o.all, { small: true }), one ? null : button('None', o.none, { small: true }), done));
  if (!one && acts.length) box.appendChild(sheet(acts.map(([i, l, f, off]) => [i, l, f, !n || off])));
  if (at >= 0) { const l = box.querySelectorAll('.f'); focus(l[at] && !l[at].classList.contains('disabled') ? l[at] : done); }
}

/** A few things to do, one under the other: [[icon, label, value]]. */
export function doPanel(title, options, f, text) {
  panel(title, (body, p) => {
    if (text) body.appendChild(prose(text));
    options.forEach(([i, l, v]) => body.appendChild(prow(l, () => { p.close(); f(v); }, { icon: i })));
    body.appendChild(prow('Cancel', p.close, { icon: 'back' }));
  });
}

/** Marks Jellyfin entries as watched or not. A show counts as all of its episodes. */
export function markWatched(ids, v) { return each(ids, (id) => data.jf.setPlayed(id, v)); }
export function askWatched(what, f) { doPanel('Mark ' + what + ' as', [['eye', 'Watched', true], ['restart', 'Not watched', false]], f); }
export function askMonitor(what, kind, f) {
  doPanel('Monitor ' + what + '?', [['markf', 'Monitor', true], ['mark', 'Stop monitoring', false]], f,
    (kind === 'movies' ? 'Monitored movies download by themselves when a copy turns up.' : kind === 'shows' ? 'Episodes of a monitored show download by themselves when a copy turns up.' : 'Monitored episodes download by themselves when a copy turns up.'));
}

/** The quality, and the folder the title could move to. Both are chosen first, then saved. edit(change, message) saves. */
export function qualityPanel(client, items, edit, fail) {
  const same = (k) => (items.every((it) => it.raw[k] === items[0].raw[k]) ? items[0].raw[k] : null);
  Promise.all([client.qualityProfiles(), client.rootFolders().catch(() => [])]).then(([profiles, folders]) => {
    const tidy = (s) => String(s || '').replace(/[\\/]+$/, ''), was = same('qualityProfileId'), here = tidy(same('rootFolderPath'));
    let profile = was, folder = here;
    panel(folders.length > 1 ? 'Quality and folder' : 'Quality', (body, p) => {
      body.appendChild(heading('How good should the copy be?'));
      profiles.forEach((x) => body.appendChild(prow(x.name, () => { profile = x.id; p.draw(); }, { tick: x.id === profile, autofocus: x.id === profile })));
      if (folders.length > 1) {
        body.appendChild(heading('Folder'));
        folders.forEach((x) => body.appendChild(prow(x.path, () => { folder = tidy(x.path); p.draw(); }, { tick: tidy(x.path) === folder })));
      }
      p.foot(button('Save', () => {
        p.close();
        const change = profile !== was && profile != null ? { qualityProfileId: profile } : null;
        const to = folder !== here && folders.filter((x) => tidy(x.path) === folder)[0];
        if (!to) { if (change) edit(change, 'Changed the quality of ' + word(items)); return; }
        askPanel('Move ' + word(items) + '?', { text: 'The files are moved to ' + to.path + ' too. Big ones take a while.', yes: 'Move', icon: 'folder',
          go: () => edit(Object.assign(change || {}, { rootFolderPath: to.path, moveFiles: true }), 'Moving ' + word(items)), onNo: () => { if (change) edit(change, 'Changed the quality of ' + word(items)); } });
      }, { icon: 'check' }), button('Cancel', p.close));
    });
  }).catch(fail);
}

/** The question before titles leave the library. [done] is told when all of them went. */
export function removePanel(client, items, done) {
  let files = false, never = false;
  const many = items.length > 1, movies = client.service === 'RADARR', one = movies ? 'movie' : 'show', disk = many || !movies ? 'files' : 'file';
  const size = items.reduce((n, it) => n + ((it.raw.movieFile && it.raw.movieFile.size) || (it.raw.statistics && it.raw.statistics.sizeOnDisk) || it.raw.sizeOnDisk || 0), 0);
  panel(many ? 'Remove ' + items.length + ' ' + one + 's?' : 'Remove this ' + one + '?', (body, p) => {
    body.appendChild(prose((many ? 'They leave' : items[0].title + ' leaves') + ' your library. ' + (files ? 'What is on the disk is deleted for good.' : 'The ' + disk + (disk === 'files' ? ' stay' : ' stays') + ' on the disk unless you turn this on.')));
    if (many) body.appendChild(h('p', { class: 'prose names', text: items.slice(0, 4).map((it) => it.title).join(', ') + (items.length > 4 ? ' and ' + (items.length - 4) + ' more' : '') }));
    body.appendChild(prow('Delete the ' + disk + ' too', () => { files = !files; p.draw(); }, { on: files, sub: size ? formatBytes(size) + ', gone for good' : 'Gone for good' }));
    body.appendChild(prow(many ? 'Keep them off my lists' : 'Keep it off my lists', () => { never = !never; p.draw(); }, { on: never, sub: "Lists won't add " + (many ? 'them' : 'it') + ' again' }));
    p.foot(button(many ? 'Keep them' : 'Keep it', p.close, { autofocus: true }), button(files ? 'Delete' : 'Remove', () => {
      p.close();
      each(items, (it) => client.remove(it, files, never)).then((failed) => {
        toast(failed ? 'Removed ' + (items.length - failed) + '. ' + failed + " couldn't be removed." : 'Removed ' + word(items)); done(!failed); return reloadLibrary(client.service);
      });
    }, { icon: 'bin' }));
  });
}

/** What can be done with the picked titles of one library. [done] ends selecting; it is told when they were removed. */
export function titleActs(items, service, done) {
  const client = data.clients[service], fail = (e) => toast(e.message);
  if (!client) return [];
  const edit = (change, text) => client.edit(items, change).then(() => { toast(text); done(); return reloadLibrary(service); }).catch(fail);
  const search = () => {
    const able = items.filter((it) => !nothingToSearch(it));
    if (!able.length) { toast('Nothing in ' + (items.length === 1 ? 'this show' : 'these shows') + ' is monitored, so there is nothing to search for.'); return; }
    const go = () => client.searchMany(items).then((failed) => { toast(failed ? 'Searching. ' + failed + " couldn't be started." : 'Searching for ' + word(items)); done(); }, fail);
    if (items.length > 1) askPanel('Search for ' + word(items) + '?', { text: 'Every indexer is asked about each one. Some indexers only allow so many searches a day.', yes: 'Search', icon: 'search', go }); else go();
  };
  const upgrade = () => {
    toast('Looking for better copies. This can take a few minutes.'); done();
    client.upgradeAll(items).then(toast, fail);
  };
  const seen = items.filter((it) => jfFor(it)), movies = service === 'RADARR', less = limited();
  return [
    ['search', 'Search', search],
    movies && !less && ['up', 'Upgrade', upgrade, !items.length || !items.every((it) => lowQuality(it))],
    !less && ['markf', 'Monitor', () => askMonitor(word(items), movies ? 'movies' : 'shows', (v) => edit({ monitored: v }, (v ? 'Monitoring ' : 'Stopped monitoring ') + word(items)))],
    !less && ['film', 'Quality', () => qualityPanel(client, items, edit, fail)],
    data.jf && ['eye', 'Watched', () => askWatched(word(items), (v) => markWatched(seen.map((it) => jfFor(it).id), v).then((failed) => {
      toast('Marked ' + word(seen) + ' as ' + (v ? 'watched' : 'not watched') + (failed ? '. ' + failed + " couldn't be changed." : '')); done(); return reloadMatches();
    })), !seen.length],
    !less && ['bin', 'Remove', () => removePanel(client, items, done)],
  ];
}

/** What can be done with downloads of the queue. [done] runs once one of them has started. */
export function queueActs(list, done) {
  if (limited()) return [null, null, null, null];
  const by = (l, f) => Promise.all(Object.keys(data.clients).map((k) => { const part = l.filter((e) => e.service === k); return part.length ? f(data.clients[k], part) : null; }));
  const n = (l) => (l.length === 1 ? l[0].title : plural(l.length, 'download')), fail = (e) => toast(e.message), many = list.length > 1;
  const imp = list.filter((e) => e.canImport), wait = list.filter((e) => e.phase === 'delayed'), some = (l) => (many ? ' (' + l.length + ')' : '');
  const drop = (block, client, text) => by(list, (c, l) => c.dropFromQueue(l, { block, client, quiet: block === 'quiet' })).then(() => { toast(text); done(); }, fail);
  let gone = true, never = false, still = true;
  const byHand = () => {
    // One download the server can't place: ask what it is.
    if (!many) { matchPanel(data.clients[imp[0].service], imp[0], done); return; }
    toast('Importing');
    by(imp, (c, l) => each(l, (e) => c.importDownload(e))).then((f) => { const bad = f.reduce((a, x) => a + (x || 0), 0); toast(bad ? bad + " couldn't be matched. Open each one and choose Import by hand." : 'Importing ' + n(imp)); done(); }, fail);
  };
  return [
    imp.length ? ['down', 'Import by hand' + some(imp), byHand] : null,
    ['block', 'Block and search', () => askPanel('Block and search?', { text: (many ? plural(list.length, 'download') + ' are' : n(list) + ' is') + ' removed from the downloader and never picked again. Plundarr looks for ' + (many ? 'different copies.' : 'a different copy.'), yes: 'Block and search', icon: 'block', go: () => drop(true, true, 'Blocked. Searching for another copy.') })],
    wait.length ? ['down', 'Grab now' + some(wait), () => by(wait, (c, l) => c.grabNow(l)).then(() => { toast('Grabbing ' + n(wait)); done(); }, fail)] : null,
    ['bin', 'Remove', () => {
      gone = true; never = false; still = true;
      panel(many ? 'Remove ' + list.length + ' from the queue?' : 'Remove from the queue?', (body, p) => {
        if (wait.length < list.length) body.appendChild(prow('Delete the download too', () => { gone = !gone; p.draw(); }, { on: gone, sub: 'Removes it from ' + ((!many && list[0].client) || 'the downloader') }));
        body.appendChild(prow('Never pick ' + (many ? 'these releases' : 'this release') + ' again', () => { never = !never; p.draw(); }, { on: never }));
        // Another copy is only looked for when this one is ruled out.
        body.appendChild(prow("Don't look for another copy", () => { if (never && !still) still = true; else { never = true; still = false; } p.draw(); }, { on: never && !still }));
        p.foot(button(many ? 'Keep them' : 'Keep it', p.close, { autofocus: true }), button('Remove', () => { p.close(); drop(never && (still ? true : 'quiet'), gone, 'Removed ' + n(list)); }, { icon: 'bin' }));
      });
    }],
  ];
}
