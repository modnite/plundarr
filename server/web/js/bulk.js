// Doing one thing to several titles or episodes: the Select button, the bar with what can be done, and the work itself.
import { plural, toast, close, bytes, draw } from './ui.js';
import { ic, flex, sw, grow, primary, outl, small, icb, h1, line, menu, rows, dialog, cancel, pick, cols, ask } from './kit.js';
import { S, can, arrOf, serverOf, serverName, jfFor, loadLibrary, loadMatches, loadQueue } from './data.js';
import { need, stale, radarr, sonarr, jf } from './api.js';

/** The button that starts selecting. It always says so in words. */
export const selectButton = (f, o = {}) => outl(ic('select', 18), 'Select', { s: 38, p: 14, f, ...o });

/** The bar shown while selecting; it stays in sight while the page scrolls. acts: [icon, label, what it does, {menu, dis}] */
export const bulkBar = (n, acts, o) => `<header style="${flex} flex-wrap: wrap; gap: 10px; min-height: 88px; box-sizing: border-box; padding: 12px ${o.inset == null ? 48 : o.inset}px; position: sticky; top: 0; z-index: 5; background: var(--bg)">${icb('x', 'Stop selecting', { f: o.done, x: 'margin-left: -10px' })}${h1(n ? n + ' selected' : o.hint || 'Pick some titles', 24)}<span style="width: 4px"></span>${small(o.allName || 'All', { f: o.all })}${small('None', { f: o.none, dis: !n })}${grow}${acts.filter(Boolean).map(([g, s, f, x = {}]) => outl(ic(g, 18), s, { s: 38, p: 14, f, dis: !n || x.dis, danger: x.danger }) + '').join('')}</header>`;

const kinds = (items) => ['movie', 'show'].map((k) => [k, items.filter((x) => x.kind === k)]).filter((x) => x[1].length);
const names = (items) => { const [[k, l], other] = kinds(items); return other ? plural(items.length, 'title') : items.length === 1 ? l[0].title : plural(l.length, k); };

export async function searchMany(items) {
  if (items.length > 10 && !(await ask(`Search for ${names(items)}?`, 'Every indexer is asked about each one. Some indexers only allow so many searches a day.', 'Search'))) return false;
  let failed = 0;
  for (const [k, l] of kinds(items)) {
    if (k === 'movie') await radarr.post('command', { name: 'MoviesSearch', movieIds: l.map((x) => x.id) });
    else for (const x of l) { try { await sonarr.post('command', { name: 'SeriesSearch', seriesId: x.id }); } catch (e) { failed++; if (l.length === 1) throw e; } }
  }
  toast(failed ? `Searching for ${items.length - failed}. ${failed} couldn’t be started.` : 'Searching for ' + names(items));
  setTimeout(loadQueue, 6000);
  return true;
}
/** Changes the same settings on all of them with one call for each server. */
async function edit(items, change) {
  for (const [k, l] of kinds(items)) await arrOf(k).put(k === 'movie' ? 'movie/editor' : 'series/editor', { [k === 'movie' ? 'movieIds' : 'seriesIds']: l.map((x) => x.id), ...change(k) });
  await Promise.all(kinds(items).map(([k]) => loadLibrary(k)));
}
export async function monitorMany(items, v) { await edit(items, () => ({ monitored: v })); toast((v ? 'Monitoring ' : 'Stopped monitoring ') + names(items)); }

/** Marks Jellyfin entries as watched or not, one after the other. A show counts as all of its episodes. */
export async function markWatched(ids, v) {
  let failed = 0;
  for (const id of ids) { try { await (v ? jf.post('UserPlayedItems/' + id, undefined, { userId: S.me.userId }) : jf.del('UserPlayedItems/' + id, { userId: S.me.userId })); } catch (e) { failed++; if (ids.length === 1) throw e; } }
  await Promise.all([stale('jellyfin/Shows'), loadMatches()]);
  return failed;
}
export async function watchedMany(items, v) {
  const l = items.filter(jfFor), failed = await markWatched(l.map((x) => jfFor(x).id), v), off = items.length - l.length;
  toast(`Marked ${names(l)} as ${v ? 'watched' : 'not watched'}` + (off ? `. ${off} not in Jellyfin.` : '') + (failed ? `. ${failed} couldn’t be changed.` : ''));
}
export const watchedMenu = (el, f) => menu(el, 240, () => rows([['check', 'Watched', () => f(true)], ['x', 'Not watched', () => f(false)]]), { align: 'right' });
export const monitorMenu = (el, f) => menu(el, 240, () => rows([['bookmark', 'Monitor', () => f(true)], ['x', 'Stop monitoring', () => f(false)]]), { align: 'right' });

async function qualityMany(items, done) {
  const l = kinds(items), lists = await Promise.all(l.map(([k]) => Promise.all([need(serverOf(k), 'qualityprofile'), need(serverOf(k), 'rootfolder')])));
  const want = l.map(() => ({ profile: 0, root: '' }));
  dialog(() => ({
    title: 'Quality and folder', sub: names(items), w: 480,
    body: cols(1, l.map(([k], i) => pick(l.length > 1 ? serverName(k) + ' quality profile' : 'Quality profile', want[i].profile, [[0, 'Leave as they are'], ...lists[i][0].map((x) => [x.id, x.name])], (v) => { want[i].profile = v; })
      + pick(l.length > 1 ? serverName(k) + ' folder' : 'Folder', want[i].root, [['', 'Leave as they are'], ...lists[i][1].map((x) => [x.path, x.path])], (v) => { want[i].root = v; }, { help: 'Changing the folder moves the files.' })).join('')),
    foot: grow + cancel() + primary('', 'Save', { dis: !want.some((w) => w.profile || w.root), f: async () => {
      const at = (k) => want[l.findIndex((x) => x[0] === k)], part = items.filter((x) => at(x.kind).profile || at(x.kind).root);
      await edit(part, (k) => { const w = at(k); return { ...(w.profile ? { qualityProfileId: w.profile } : {}), ...(w.root ? { rootFolderPath: w.root, moveFiles: true } : {}) }; });
      close(); toast(want.some((w) => w.root) ? 'Saved. The files are being moved.' : 'Changed ' + names(part)); done();
    } }),
  }));
}

/** What can be done with the picked titles. [done] ends selecting; [o.remove] and [o.upgrade] come from the library page. */
export function titleActs(items, done, o) {
  const low = items.filter((x) => x.low), seen = items.some(jfFor);
  return [
    can('add') && ['search', 'Search', async () => { if (await searchMany(items)) done(); }],
    can('admin') && ['bookmark', 'Monitor', (e, el) => monitorMenu(el, async (v) => { await monitorMany(items, v); done(); })],
    can('admin') && ['sliders', 'Quality and folder', () => qualityMany(items, done)],
    can('admin') && low.length && ['upgrade', `Upgrade (${low.length})`, () => { done(); o.upgrade(low); }],
    S.me.linked.jellyfin && ['eye', 'Watched', (e, el) => watchedMenu(el, async (v) => { await watchedMany(items, v); done(); }), { dis: !seen }],
    can('admin') && ['trash', 'Remove', () => o.remove(items), { danger: 1 }],
  ];
}

/** Adds several titles with the same quality and folder. */
export async function addMany(items, then) {
  const l = kinds(items), lists = await Promise.all(l.map(([k]) => Promise.all([need(serverOf(k), 'qualityprofile'), need(serverOf(k), 'rootfolder', null, 10000)])));
  const none = l.find((x, i) => !lists[i][1].length);
  if (none) { toast(`${serverName(none[0])} has no folder for ${none[0]}s yet.`, can('admin') ? ['Folders', () => { location.hash = '#/settings/folders'; }] : null); return; }
  let last = {}; try { last = JSON.parse(localStorage.getItem('plundarr.add') || '{}'); } catch (e) { /* first time */ }
  const want = l.map(([k], i) => { const was = last[k] || {}, [p, r] = lists[i]; return { profile: p.some((x) => x.id === was.profile) ? was.profile : (p.find((x) => /HD-1080p/.test(x.name)) || p[0]).id, root: r.some((x) => x.path === was.root) ? was.root : r[0].path }; });
  let now = !l.some(([k]) => last[k] && last[k].now === false), at = 0;
  const add = async () => {
    let n = 0; const bad = [];
    for (const [i, [k, part]] of l.entries()) for (const it of part) {
      at++; draw();
      const body = { qualityProfileId: want[i].profile, rootFolderPath: want[i].root, monitored: true };
      try {
        if (k === 'movie') { const full = await radarr.get('movie/lookup/tmdb', { tmdbId: it.raw.tmdbId }).catch(() => null); await radarr.post('movie', { ...(full || it.raw), ...body, minimumAvailability: 'released', addOptions: { searchForMovie: now } }); }
        else await sonarr.post('series', { ...it.raw, ...body, seasonFolder: true, addOptions: { monitor: 'all', searchForMissingEpisodes: now, searchForCutoffUnmetEpisodes: false } });
        n++;
      } catch (e) { bad.push(it.title); }
    }
    try { l.forEach(([k], i) => { last[k] = { ...last[k], ...want[i], now }; }); localStorage.setItem('plundarr.add', JSON.stringify(last)); } catch (e) { /* private window */ }
    await Promise.all(l.map(([k]) => loadLibrary(k))); stale('radarr/collection');
    close();
    toast((n ? 'Added ' + plural(n, 'title') + (now ? ', and started searching' : '') + '. ' : '') + (bad.length ? 'Couldn’t add ' + bad.join(', ') + '.' : ''));
    if (now) setTimeout(loadQueue, 8000);
    then();
  };
  dialog(() => ({
    title: 'Add ' + names(items), sub: items.length > 1 ? items.map((x) => x.title).slice(0, 6).join(', ') + (items.length > 6 ? ` and ${items.length - 6} more` : '') : '', w: 520,
    body: cols(1, l.map(([k], i) => pick(l.length > 1 ? (k === 'movie' ? 'Movies: ' : 'Shows: ') + 'quality profile' : 'Quality profile', want[i].profile, lists[i][0].map((x) => [x.id, x.name]), (v) => { want[i].profile = v; })
      + pick(l.length > 1 ? (k === 'movie' ? 'Movies: ' : 'Shows: ') + 'folder' : 'Folder', want[i].root, lists[i][1].map((x) => [x.path, x.path, x.freeSpace ? bytes(x.freeSpace) + ' free' : '']), (v) => { want[i].root = v; })).join('')) + '<div style="height: 10px"></div>' + line(null, 'Start searching now', '', sw(now, 'Start searching now', (v) => { now = v; }), { min: 52, last: 1 }),
    foot: grow + cancel() + primary(ic('plus', 20), at ? `Adding ${at} of ${items.length}` : 'Add ' + items.length, { dis: at > 0, f: add }),
  }));
}
