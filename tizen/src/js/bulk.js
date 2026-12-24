// Doing one thing to several titles, downloads or episodes. Everything is a labelled button; nothing hides behind a long press.
import { data, jfFor, reloadLibrary, reloadMatches } from './data.js';
import { h, button, panel, prow, pickPanel, toast } from './ui.js';
import { focus } from './nav.js';
import { lowQuality, formatBytes, nothingToSearch } from './arr.js';
import { matchPanel } from './manage.js';

export function plural(n, one) { return n + ' ' + one + (n === 1 ? '' : 's'); }
function word(items) { return items.length === 1 ? items[0].title : plural(items.length, items[0].service === 'RADARR' ? 'movie' : 'show'); }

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

export function tickMark() { return h('span', { class: 'tick' }); }

/**
 * Fills [box] with what can be done with [n] picked things: how many, Done, All (or None), then the actions.
 * acts: [[label, what it does, cannot be used now]]. The remote stays on the same button when it is filled again.
 */
export function fillBar(box, n, acts, o) {
  const at = Array.prototype.indexOf.call(box.querySelectorAll('.f'), document.activeElement);
  while (box.firstChild) box.removeChild(box.firstChild);
  box.appendChild(h('span', { class: 'selcount', text: n ? n + ' selected' : o.hint }));
  box.appendChild(button('Done', o.done));
  box.appendChild(button(o.allOn ? 'None' : 'All', o.allOn ? o.none : o.all));
  acts.filter(Boolean).forEach(([label, f, off]) => box.appendChild(button(label, () => { if (n && !off) f(); }, { cls: (/^(Remove|Delete)/.test(label) ? 'danger' : '') + (!n || off ? ' disabled' : '') })));
  if (at >= 0) { const l = box.querySelectorAll('.f'); focus(l[at] && !l[at].classList.contains('disabled') ? l[at] : l[0]); }
}

/** A question with one thing to do, in the side panel. [rows] may add switches. Cancel comes first. */
export function askPanel(title, text, yes, onYes, rows) {
  panel(title, (body, p) => {
    if (text) body.appendChild(h('p', { class: 'pnote', text: typeof text === 'function' ? text() : text }));
    (rows || []).forEach((r) => body.appendChild(prow(r.label, () => { r.set(!r.get()); p.draw(); }, { on: r.get(), sub: r.sub, last: true })));
    body.appendChild(button('Cancel', p.close, { cls: 'wide', autofocus: true }));
    body.appendChild(button(yes, () => { p.close(); onYes(); }, { cls: 'wide', kind: 'primary' }));
  });
}
const twoWays = (title, a, b, f) => pickPanel(title, [[true, a], [false, b]], null, f);

/** Marks Jellyfin entries as watched or not. A show counts as all of its episodes. */
export function markWatched(ids, v) { return each(ids, (id) => data.jf.setPlayed(id, v)); }
export function askWatched(f) { twoWays('Mark as', 'Watched', 'Not watched', f); }
export function askMonitor(f) { twoWays('Monitoring', 'Monitor', 'Stop monitoring', f); }

/** Quality profiles, then the folders the title could move to. edit(change, message) saves. */
function qualityPanel(client, items, edit, fail) {
  const same = (k) => (items.every((it) => it.raw[k] === items[0].raw[k]) ? items[0].raw[k] : null);
  Promise.all([client.qualityProfiles(), client.rootFolders().catch(() => [])]).then(([profiles, folders]) => panel('Quality', (body, p) => {
    const now = same('qualityProfileId'), tidy = (s) => String(s || '').replace(/[\\/]+$/, ''), here = tidy(same('rootFolderPath'));
    const row = (label, f, o) => body.appendChild(prow(label, () => { p.close(); f(); }, o));
    profiles.forEach((x) => row(x.name, () => { if (x.id !== now) edit({ qualityProfileId: x.id }, 'Changed the quality of ' + word(items)); }, { tick: x.id === now, autofocus: x.id === now }));
    if (folders.length < 2) return;
    body.appendChild(h('h3', { class: 'panelhead', text: 'Move to another folder' }));
    folders.forEach((x) => row(x.path, () => { if (tidy(x.path) !== here) askPanel('Move ' + word(items) + '?', 'The files move to ' + x.path + '. Big ones take a while.', 'Move', () => edit({ rootFolderPath: x.path, moveFiles: true }, 'Moving ' + word(items) + ' to ' + x.path)); }, { tick: !!here && tidy(x.path) === here }));
  }), fail);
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
    if (items.length > 10) askPanel('Search for ' + word(items) + '?', 'Every indexer is asked about each one. Some indexers only allow so many searches a day.', 'Search', go); else go();
  };
  const upgrade = () => {
    toast('Looking for better copies. This can take a few minutes.'); done();
    client.upgradeAll(items).then(toast, fail);
  };
  const seen = items.filter((it) => jfFor(it));
  let files = false, never = false;
  const size = items.reduce((n, it) => n + ((it.raw.movieFile && it.raw.movieFile.size) || (it.raw.statistics && it.raw.statistics.sizeOnDisk) || it.raw.sizeOnDisk || 0), 0);
  return [
    items.length && items.every((it) => lowQuality(it)) ? ['Upgrade', upgrade] : ['Search', search],
    ['Monitor', () => askMonitor((v) => edit({ monitored: v }, (v ? 'Monitoring ' : 'Stopped monitoring ') + word(items)))],
    ['Quality', () => qualityPanel(client, items, edit, fail)],
    data.jf && ['Watched', () => askWatched((v) => markWatched(seen.map((it) => jfFor(it).id), v).then((failed) => {
      toast('Marked ' + word(seen) + ' as ' + (v ? 'watched' : 'not watched') + (failed ? '. ' + failed + " couldn't be changed." : '')); done(); return reloadMatches();
    })), !seen.length],
    ['Remove', () => { files = never = false; askPanel('Remove ' + word(items) + '?', () => (files ? 'The files are deleted too. This is permanent.' : 'Files stay on disk, and Jellyfin keeps them.'), 'Remove', () => each(items, (it) => client.remove(it, files, never)).then((failed) => {
      toast(failed ? 'Removed ' + (items.length - failed) + '. ' + failed + " couldn't be removed." : 'Removed ' + word(items)); done(!failed); return reloadLibrary(service);
    }), [size ? { label: 'Delete the files too', sub: formatBytes(size), get: () => files, set: (v) => { files = v; } } : null,
      { label: "Don't add again from lists", get: () => never, set: (v) => { never = v; } }].filter(Boolean)); }],
  ];
}

/** What can be done with the picked downloads of the queue. */
export function queueActs(list, done) {
  const by = (l, f) => Promise.all(Object.keys(data.clients).map((k) => { const part = l.filter((e) => e.service === k); return part.length ? f(data.clients[k], part) : null; }));
  const n = (l) => (l.length === 1 ? l[0].title : plural(l.length, 'download')), fail = (e) => toast(e.message);
  const imp = list.filter((e) => e.canImport), wait = list.filter((e) => e.phase === 'delayed');
  const drop = (block, client, text) => by(list, (c, l) => c.dropFromQueue(l, { block, client, quiet: block === 'quiet' })).then(() => { toast(text); done(); }, fail);
  let gone = true, never = false;
  // One download the server can't place: ask what it is.
  const one = list.length === 1 && imp.length === 1;
  return [
    imp.length ? [list.length > 1 ? 'Import (' + imp.length + ')' : 'Import by hand', () => { toast('Importing'); by(imp, (c, l) => each(l, (e) => c.importDownload(e))).then((f) => { const bad = f.reduce((a, x) => a + (x || 0), 0); if (bad && one) { matchPanel(data.clients[imp[0].service], imp[0], done); return; } toast(bad ? bad + " couldn't be matched. Open each one and choose Import." : 'Importing ' + n(imp)); done(); }, fail); }] : null,
    ['Block and search', () => askPanel('Block ' + n(list) + '?', "Removed from the downloader and not picked again. Another copy is searched for.", 'Block and search', () => drop(true, true, 'Blocked. Searching for another copy.'))],
    wait.length ? ['Grab now' + (list.length > 1 ? ' (' + wait.length + ')' : ''), () => by(wait, (c, l) => c.grabNow(l)).then(() => { toast('Grabbing ' + n(wait)); done(); }, fail)] : null,
    ['Remove', () => { gone = true; never = false; askPanel('Remove ' + n(list) + '?', () => (never ? 'It leaves the queue, and this release is never picked again.' : 'It leaves the queue. It can be picked again later.'), 'Remove', () => drop(never ? 'quiet' : false, gone, 'Removed ' + n(list)), [{ label: 'Delete the download too', get: () => gone, set: (v) => { gone = v; } }, { label: 'Never pick this release again', get: () => never, set: (v) => { never = v; } }]); }],
  ];
}
