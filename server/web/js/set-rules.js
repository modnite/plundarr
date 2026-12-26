// Settings, Library: which releases are taken and when, and lists that add titles by themselves.
import { draw, toast, close, when, plural, debounce, daysAgo, clock } from './ui.js';
import { t, B, bb, primary, outl, inp, pick, cols, line, sw, seg, words as wordsB, table, two, dialog, cancel, ask, mrow, thumb, loading, step, backB, go, empty } from './kit.js';
import { arrs, use, stale } from './api.js';
import { linked, poster } from './data.js';
import { head, sep, gap, para, bad, more, cho, goLine, numLine, both, clone, waiting, changes, saveBar, leaving, DIFFER, tagsOf, tagNames, tagIds, tagPick, fieldsForm, hasFields, saveProvider, mild } from './set-kit.js';

const c = changes(), DP = 'delayprofile', IX = 'config/indexer', MM = 'config/mediamanagement';
const KIND = { radarr: 'Movies', sonarr: 'Shows' };
const WAITS = [0, 15, 30, 60, 120, 180, 360, 720, 1440, 2880];
const waitText = (m) => (!m ? 'No wait' : m % 1440 === 0 ? plural(m / 1440, 'day') : m % 60 === 0 ? plural(m / 60, 'hour') : plural(m, 'minute'));
const withNow = (l, v, text) => (l.includes(v) || v == null ? l : [...l, v].sort((a, b) => a - b)).map((x) => [x, text(x)]);
const flash = (servers, p) => stale(...servers.map((s) => `${s}/${p}`));

/** Lists of the same thing in Radarr and Sonarr, joined when [key] says they are the same. */
function joined(path, key) {
  const out = [];
  both().forEach((s) => (use(s, path, null, 60000).data || []).forEach((x) => { const k = key(s, x), o = out.find((y) => y.k === k && !y.at[s]); if (o) o.at[s] = x; else out.push({ k, at: { [s]: x } }); }));
  out.forEach((o) => { o.on = Object.keys(o.at); o.x = o.at[o.on[0]]; });
  return out;
}
const usedOn = (label, onFor, set) => (both().length > 1 ? pick(label, onFor.length > 1 ? 'both' : onFor[0], [['both', 'Movies and shows'], ['radarr', 'Movies'], ['sonarr', 'Shows']], (v) => set(v === 'both' ? both() : [v])) : '');
/** Saves one thing to the servers in [onFor], and removes it from the ones it was on before. */
async function saveOn(path, was, onFor, make) {
  for (const s of onFor) { const o = await make(s, was[s]); if (was[s]) await arrs[s].put(`${path}/${was[s].id}`, { ...was[s], ...o }); else await arrs[s].post(path, o); }
  for (const s of Object.keys(was)) if (!onFor.includes(s)) await arrs[s].del(`${path}/${was[s].id}`);
  await flash(both(), path);
}
const removeB = (path, was) => outl('trash', 'Remove', { f: async () => { for (const s of Object.keys(was)) await arrs[s].del(`${path}/${was[s].id}`); await flash(both(), path); close(); } });

// ======== release rules
const RULE = { enableUsenet: true, enableTorrent: true, preferredProtocol: 'usenet', usenetDelay: 0, torrentDelay: 0, bypassIfHighestQuality: true, bypassIfAboveCustomFormatScore: false, minimumCustomFormatScore: 0, order: 1 };
/** How long a release waits for a better one: for everything, or only for titles with a tag. */
function delayRule(e, main) {
  const was = e ? e.at : {}, d = e ? clone(e.x) : { ...RULE }, tags = e ? tagNames(e.on[0], e.x.tags) : [];
  let onFor = e ? e.on : both(), msg = '';
  const wait = (l, k, en, no) => pick(l, d[en] ? d[k] : -1, [...withNow(WAITS, d[k], waitText), [-1, no]], (v) => { if (v === -1) { d[en] = false; if (!d.enableUsenet && !d.enableTorrent) { d[en] = true; toast('One of the two has to stay on.'); } else d.preferredProtocol = k === 'usenetDelay' ? 'torrent' : 'usenet'; } else { d[en] = true; d[k] = v; } });
  dialog(() => ({
    title: main ? 'Waiting for a better release' : 'Rule for a tag', w: 560, sub: main ? '' : 'Titles with this tag follow this instead of the waiting times on the page.',
    body: (main ? '' : cols(2, tagPick('Tag', both(), tags, () => {}) + usedOn('Used for', onFor, (v) => { onFor = v; })) + gap(12))
      + `<div style="margin-bottom: 6px; font-size: 15px; font-weight: 500; color: var(--lt)">Try first</div>` + seg([['usenet', 'Usenet'], ['torrent', 'Torrents']], d.preferredProtocol, (v) => { d[v === 'usenet' ? 'enableUsenet' : 'enableTorrent'] = true; d.preferredProtocol = v; }, { l: 'Try first' }) + gap(12)
      + cols(2, wait('Usenet waits', 'usenetDelay', 'enableUsenet', 'Don’t use Usenet') + wait('Torrents wait', 'torrentDelay', 'enableTorrent', 'Don’t use torrents')) + gap(6)
      + line(null, 'Skip the wait for the best quality', '', sw(d.bypassIfHighestQuality, 'Skip the wait for the best quality', (v) => { d.bypassIfHighestQuality = v; }), { min: 46 }) + line(null, 'Skip the wait above a score', '', sw(d.bypassIfAboveCustomFormatScore, 'Skip the wait above a score', (v) => { d.bypassIfAboveCustomFormatScore = v; }), { min: 46 })
      + (d.bypassIfAboveCustomFormatScore ? inp('Score', d.minimumCustomFormatScore, (v) => { d.minimumCustomFormatScore = v || 0; }, { num: true, help: 'The total of its custom formats' }) : '') + bad(msg),
    foot: primary('check', 'Save', { f: async () => { if (!main && !tags.length) { msg = 'Choose a tag first.'; return; } await saveOn(DP, was, onFor, async (s) => ({ ...d, id: was[s] ? was[s].id : undefined, order: was[s] ? was[s].order : d.order, tags: main ? [] : await tagIds(s, tags) })); close(); toast('Saved'); } }) + (e && !main ? removeB(DP, was) : '') + cancel(),
  }));
}
/** A waiting rule in words. */
const inWords = (x) => {
  const one = (on, n, m, a) => (!on ? '' : !m ? `${n} ${a} wait` : `${n} wait${n === 'Usenet' ? 's' : ''} ${waitText(m)}`), u = one(x.enableUsenet, 'Usenet', x.usenetDelay, 'doesn’t'), to = one(x.enableTorrent, x.enableUsenet ? 'torrents' : 'Torrents', x.torrentDelay, 'don’t');
  return !x.enableUsenet || !x.enableTorrent ? `${x.enableUsenet ? 'Usenet' : 'Torrents'} only, ${(x.enableUsenet ? x.usenetDelay : x.torrentDelay) ? 'waits ' + waitText(x.enableUsenet ? x.usenetDelay : x.torrentDelay) : 'no wait'}` : !x.usenetDelay && !x.torrentDelay ? 'Nothing waits' : `${u}, ${to}`;
};
function words(e) {
  const was = e ? e.at : {}, d = e ? { name: e.x.name || '', enabled: e.x.enabled, required: list(e.x.required).join(', '), ignored: list(e.x.ignored).join(', ') } : { name: '', enabled: true, required: '', ignored: '' };
  const tags = e ? tagNames(e.on[0], e.x.tags) : []; let onFor = e ? e.on : both(), msg = '';
  dialog(() => ({
    title: e ? 'Words in release names' : 'Add words', w: 560,
    body: cols(1, inp('Name', d.name, (v) => { d.name = v; }) + inp('Must have one of these', d.required, (v) => { d.required = v; }, { ph: 'Empty means anything' }) + inp('Must not have any of these', d.ignored, (v) => { d.ignored = v; }, { help: 'Separate with commas. A pattern between slashes works too.' })) + gap(12)
      + cols(2, tagPick('Only for these tags', both(), tags, () => {}, 'Everything') + usedOn('Used for', onFor, (v) => { onFor = v; })) + gap(6) + line(null, 'On', '', sw(d.enabled, 'On', (v) => { d.enabled = v; })) + bad(msg),
    foot: primary('check', 'Save', { f: async () => {
      const cut = (x) => (x.match(/\/(?:[^/\\]|\\.)+\/i?|[^,]+/g) || []).map((y) => y.trim()).filter(Boolean);
      if (!cut(d.required).length && !cut(d.ignored).length) { msg = 'Type at least one word.'; return; }
      await saveOn('releaseprofile', was, onFor, async (s) => ({ name: d.name.trim() || cut(d.required + ',' + d.ignored)[0], enabled: d.enabled, required: cut(d.required), ignored: cut(d.ignored), indexerId: was[s] ? was[s].indexerId : 0, tags: await tagIds(s, tags) }));
      close(); toast('Saved');
    } }) + (e ? removeB('releaseprofile', was) : '') + cancel(),
  }));
}
const list = (x) => (Array.isArray(x) ? x : x ? String(x).split(',') : []);
/** Fewest seeders is kept by Prowlarr, which hands it to Radarr and Sonarr with each indexer. */
const seed = { v: null };
const seedsNow = () => { const l = linked('prowlarr') ? use('prowlarr', 'appprofile', null, 60000).data || [] : []; return [...new Set(l.map((x) => x.minimumSeeders))].sort((a, b) => a - b); };
const AGE = [0, 100, 365, 1000, 2000, 3000, 4000, 5000];
const saveRules = async () => {
  await c.save();
  if (seed.v != null) { for (const p of await arrs.prowlarr.get('appprofile')) if (p.minimumSeeders !== seed.v) await arrs.prowlarr.put('appprofile/' + p.id, { ...p, minimumSeeders: seed.v }); seed.v = null; await stale('prowlarr/appprofile'); await arrs.prowlarr.post('command', { name: 'ApplicationIndexerSync' }); }
}, undoRules = () => { c.drop(); seed.v = null; }, dirtyRules = () => c.dirty() || seed.v != null;
export const rules = {
  close() { leaving(dirtyRules(), 'the release rules', '#/settings/rules', saveRules, undoRules); },
  view(args) {
    const w = waiting(...both().flatMap((s) => [use(s, DP, null, 60000), use(s, IX, null, 60000), use(s, MM, null, 60000), use(s, 'releaseprofile', null, 60000)]));
    both().forEach((s) => use(s, 'tag/detail', null, 60000));
    if (args[0] === 'limits') return `<div style="margin-bottom: 10px">${backB('Release rules', '#/settings/rules')}</div>` + head('More limits and tags') + (w || limits()) + saveBar(dirtyRules(), saveRules, undoRules);
    const top = head('Release rules', 'These apply to movies and shows unless you say otherwise.');
    if (w) return top + w;
    const main = { at: {} }; both().forEach((s) => { const x = (use(s, DP, null, 60000).data || []).find((y) => y.id === 1); if (x) main.at[s] = x; }); main.on = Object.keys(main.at); main.x = main.at[main.on[0]] || { ...RULE };
    const FL = Object.keys(RULE).filter((f) => f !== 'order'), differ = FL.some((f) => c.differs(DP, f));
    const extra = joined(DP, (s, x) => (x.id === 1 ? null : [tagNames(s, x.tags).sort(), x.preferredProtocol, x.usenetDelay, x.torrentDelay, x.enableUsenet, x.enableTorrent].join('|'))).filter((x) => x.k !== null), rel = joined('releaseprofile', (s, x) => [x.name, list(x.required), list(x.ignored), tagNames(s, x.tags).sort()].join('|'));
    const seeds = seedsNow(), sv = seed.v != null ? seed.v : seeds[0], age = c.get(IX, 'retention'), edit = (l, f) => bb('', 'Edit', { l: 'Edit ' + l, f }), setSeed = (n) => () => { seed.v = seeds.length === 1 && seeds[0] === n ? null : n; };
    const what = (x) => [list(x.x.required).length ? `Must have: ${list(x.x.required).join(', ')}` : '', list(x.x.ignored).length ? `Must not have: ${list(x.x.ignored).join(', ')}` : '', tagNames(x.on[0], x.x.tags).length ? `Tag: ${tagNames(x.on[0], x.x.tags).join(', ')}` : '', x.on.length < both().length ? KIND[x.on[0]] + ' only' : '', x.x.enabled ? '' : 'Off'].filter(Boolean).join(' · ');
    return top + sep('Waiting for a better release', bb('plus', 'Rule for a tag', { f: () => delayRule() }), 0) + line(null, main.x.preferredProtocol === 'usenet' ? 'Usenet first' : 'Torrents first', differ ? DIFFER : inWords(main.x), edit('the waiting times', () => delayRule(main, true)))
      + extra.map((x) => { const n = 'Tag: ' + tagNames(x.on[0], x.x.tags).join(', '); return line(null, n, inWords(x.x) + (x.on.length < both().length ? ` · ${KIND[x.on[0]]} only` : ''), edit(n, () => delayRule(x))); }).join('')
      + sep('Words in release names', bb('plus', 'Add words', { f: () => words() })) + (rel.map((x) => line(null, x.x.name || 'No name', what(x), edit(x.x.name || 'these words', () => words(x)))).join('') || para('Releases can be required to have certain words, or turned down for others.', '', 'var(--mut)'))
      + sep('Limits') + (seeds.length ? line(null, 'Fewest seeders', seeds.length > 1 && seed.v == null ? `Your sync profiles differ: ${seeds.join(', ')}. Changing it sets all of them.` : '', step(String(sv), sv > 0 ? setSeed(sv - 1) : null, setSeed(sv + 1), { l: 'Fewest seeders' })) : '')
      + cho(null, 'Usenet age limit', c.differs(IX, 'retention') ? DIFFER : 'Match this to your provider', age, withNow(AGE, age, (x) => (x ? `${x.toLocaleString('en-US')} days` : 'No limit')), (v) => c.set(IX, 'retention', v))
      + cho(null, 'Proper and repack releases', c.differs(MM, 'downloadPropersAndRepacks') ? DIFFER : { preferAndUpgrade: 'Replaces a file with the fixed copy', doNotUpgrade: 'Only when there is no file yet', doNotPrefer: 'Custom format scores decide' }[c.get(MM, 'downloadPropersAndRepacks')], c.get(MM, 'downloadPropersAndRepacks'), [['preferAndUpgrade', 'Upgrade', 'Replaces a file with the fixed copy'], ['doNotUpgrade', 'Prefer, don’t upgrade', 'Only when there is no file yet'], ['doNotPrefer', 'Treat like any other', 'Custom format scores decide']], (v) => c.set(MM, 'downloadPropersAndRepacks', v))
      + line(null, 'More limits and tags', '', '', { h: '#/settings/rules/limits' }) + saveBar(dirtyRules(), saveRules, undoRules);
  },
};
function limits() {
  const R = ['radarr'], num = (f, l, sub, show, unit, on) => numLine(l, c.differs(IX, f, on || both()) ? DIFFER : sub, c.get(IX, f, on || both()), show, (v) => c.set(IX, f, v, on || both()), { unit });
  const l = tagUse();
  return num('minimumAge', 'New Usenet posts wait', 'Gives them time to reach your provider', (n) => (n ? `${n} min` : 'Off'), 'minutes') + num('maximumSize', 'Largest release', '0 means no limit', (n) => (n ? (n % 1024 ? `${n} MB` : `${n / 1024} GB`) : 'No limit'), 'MB') + num('rssSyncInterval', 'Look for new releases every', '0 turns it off, and then nothing is found by itself', (n) => (n ? `${n} min` : 'Off'), 'minutes')
    + (linked('radarr') ? num('availabilityDelay', 'Movies count as out', 'Days after the date, or before it with a minus', (n) => plural(n, 'day'), 'days', R) + line(null, 'Prefer freeleech', '', sw(c.get(IX, 'preferIndexerFlags', R), 'Prefer freeleech', (v) => c.set(IX, 'preferIndexerFlags', v, R)), { min: 54 }) + line(null, 'Allow hard subtitles', '', sw(c.get(IX, 'allowHardcodedSubs', R), 'Allow hard subtitles', (v) => c.set(IX, 'allowHardcodedSubs', v, R)), { min: 54 }) : '')
    + sep('Tags', bb('plus', 'New tag', { f: newTag })) + (l.map((x) => line(null, x.label, '', '', { min: 48, v: usesOf(x) || 'Not used', f: () => oneTag(x) })).join('') || para('No tags yet. Tags link titles to rules, lists and indexers.', '', 'var(--mut)'));
}

// ---- tags
const SRV = () => [...both(), ...(linked('prowlarr') ? ['prowlarr'] : [])];
const USES = { movieIds: 'movie', seriesIds: 'show', indexerIds: 'indexer', indexerProxyIds: 'proxy', delayProfileIds: 'waiting rule', restrictionIds: 'word rule', releaseProfileIds: 'word rule', importListIds: 'import list', notificationIds: 'notification', downloadClientIds: 'downloader', applicationIds: 'app' };
function tagUse() {
  const l = new Map();
  SRV().forEach((s) => (use(s, 'tag/detail', null, 60000).data || []).forEach((x) => { const o = l.get(x.label) || { label: x.label, at: {}, n: {} }; o.at[s] = x; Object.keys(USES).forEach((k) => { const n = (x[k] || []).length; if (n) o.n[USES[k]] = k === 'movieIds' || k === 'seriesIds' ? n : Math.max(o.n[USES[k]] || 0, n); }); l.set(x.label, o); }));
  return [...l.values()].sort((a, b) => a.label.localeCompare(b.label));
}
const usesOf = (x) => { const m = x.n.movie || 0, w = x.n.show || 0, rest = Object.keys(x.n).filter((k) => k !== 'movie' && k !== 'show').map((k) => plural(x.n[k], k, k === 'proxy' ? 'proxies' : undefined)); return [m && w ? plural(m + w, 'title') : m ? plural(m, 'movie') : w ? plural(w, 'show') : '', ...rest].filter(Boolean).join(', '); };
function tagName(title, v, done, extra = '') {
  const save = async () => { const n = v.trim().toLowerCase(); if (!n) return; await done(n); await stale(...SRV().map((s) => s + '/tag')); close(); };
  dialog(() => ({ title, w: 460, body: inp('Name', v, (x) => { v = x; }, { enter: save }), foot: primary('check', 'Save', { f: save }) + extra + cancel() }));
}
const newTag = () => tagName('New tag', '', async (n) => { for (const s of SRV()) if (!tagsOf(s).some((x) => x.label === n)) await arrs[s].post('tag', { label: n }); });
const oneTag = (x) => tagName('Tag', x.label, async (n) => { for (const s of Object.keys(x.at)) await arrs[s].put('tag/' + x.at[s].id, { id: x.at[s].id, label: n }); }, outl('trash', 'Remove', { f: async () => { if (usesOf(x) && !await ask(`Remove the tag ${x.label}?`, 'It is taken off everything that has it.', ['trash', 'Remove'], { keep: 'Keep it' })) return; for (const s of Object.keys(x.at)) await arrs[s].del('tag/' + x.at[s].id); await stale(...SRV().map((s) => s + '/tag')); close(); } }));

// ======== import lists
const LT = { trakt: 'Trakt', tmdb: 'TMDb', plex: 'Plex', simkl: 'Simkl', program: 'Another server', other: 'Other sites', advanced: 'Your own' };
const isOn = (s, x) => (s === 'radarr' ? x.enabled : x.enableAutomaticAdd);
const from = (x) => LT[x.listType] && ['trakt', 'tmdb', 'plex', 'simkl'].includes(x.listType) ? LT[x.listType] : x.implementationName;
function addList() {
  const sch = both().map((s) => [s, use(s, 'importlist/schema', null, 6e5)]), order = Object.keys(LT);
  dialog(() => ({
    title: 'Add a list', w: 560,
    body: waiting(...sch.map((x) => x[1])) || cols(sch.length, sch.map(([s, e]) => `<div style="min-width: 0"><div style="font-size: 15px; font-weight: 500; color: var(--lt); margin-bottom: 4px">For ${KIND[s].toLowerCase()}</div>${[...e.data].sort((a, b) => order.indexOf(a.listType) - order.indexOf(b.listType) || a.implementationName.localeCompare(b.implementationName)).map((x) => goLine(x.implementationName.replace(/^Custom Lists?$/, 'Your own address').replace(/^(Radarr|Sonarr)$/, 'Another $1'), '', () => { close(); editList(s, { ...clone(x), id: undefined, name: x.implementationName }); }, { min: 48 })).join('')}</div>`).join(''), 'gap: 0 40px'),
    foot: cancel('Close'),
  }));
}
const MONITOR = { radarr: [['movieOnly', 'The movie'], ['movieAndCollection', 'The movie and its collection'], ['none', 'Nothing']], sonarr: [['all', 'All episodes'], ['future', 'Future episodes'], ['missing', 'Missing episodes'], ['existing', 'Episodes on disk'], ['recent', 'Recent episodes'], ['pilot', 'The first episode'], ['firstSeason', 'The first season'], ['lastSeason', 'The latest season'], ['none', 'Nothing']] };
function editList(s, x) {
  const film = s === 'radarr', m = clone(x), roots = use(s, 'rootfolder', null, 60000), profs = use(s, 'qualityprofile', null, 60000), tags = tagNames(s, m.tags);
  let msg = '', bad2 = false, adv = false;
  if (!m.id) { if (film) { m.enabled = true; m.enableAuto = true; m.minimumAvailability = 'released'; } else { m.enableAutomaticAdd = true; m.seasonFolder = true; m.shouldMonitor = 'all'; } m.searchOnAdd = true; m.searchForMissingEpisodes = true; }
  if (m.shouldMonitor === 'unknown') m.shouldMonitor = 'all';
  const save = async (force) => { try { await saveProvider(s, 'importlist', { ...m, tags: await tagIds(s, tags) }, force); } catch (e) { msg = e.message; bad2 = mild(e); return; } await flash([s], 'importlist'); close(); toast('Saved'); };
  dialog(() => {
    if (!m.rootFolderPath && roots.data && roots.data[0]) m.rootFolderPath = roots.data[0].path;
    if (!m.qualityProfileId && profs.data && profs.data[0]) m.qualityProfileId = profs.data[0].id;
    return {
      title: m.name || m.implementationName, w: 640,
      body: fieldsForm(m, s, 'importlist', { advanced: false, first: inp('Name', m.name, (v) => { m.name = v; }) }) + gap(6)
        + cols(2, pick('Quality', m.qualityProfileId, (profs.data || []).map((p) => [p.id, p.name]), (v) => { m.qualityProfileId = v; }) + pick('Folder', m.rootFolderPath, (roots.data || []).map((r) => [r.path, r.path]), (v) => { m.rootFolderPath = v; })
          + (film ? pick('Monitor', m.monitor, MONITOR.radarr, (v) => { m.monitor = v; }) + pick('Get it when it is', m.minimumAvailability, [['announced', 'Announced'], ['inCinemas', 'In cinemas'], ['released', 'Released']], (v) => { m.minimumAvailability = v; }) : pick('Monitor', m.shouldMonitor, MONITOR.sonarr, (v) => { m.shouldMonitor = v; }) + pick('Kind of show', m.seriesType, [['standard', 'Standard'], ['daily', 'Daily'], ['anime', 'Anime']], (v) => { m.seriesType = v; }))) + gap(8)
        + (film ? line(null, 'Add by itself', 'When off, titles only show up as suggestions', sw(m.enableAuto, 'Add by itself', (v) => { m.enableAuto = v; })) + line(null, 'Search right away', '', sw(m.searchOnAdd, 'Search right away', (v) => { m.searchOnAdd = v; })) : line(null, 'Search for missing episodes', '', sw(m.searchForMissingEpisodes, 'Search for missing episodes', (v) => { m.searchForMissingEpisodes = v; })) + line(null, 'Season folders', '', sw(m.seasonFolder, 'Season folders', (v) => { m.seasonFolder = v; })) + line(null, 'Monitor new seasons', '', sw(m.monitorNewItems !== 'none', 'Monitor new seasons', (v) => { m.monitorNewItems = v ? 'all' : 'none'; })))
        + more('Advanced settings', adv, () => { adv = !adv; }) + (adv ? tagPick('Give titles these tags', [s], tags, () => {}) + gap(6) + (hasFields(m, true) ? fieldsForm(m, s, 'importlist', { advanced: true }) : '') : '') + bad(msg),
      foot: primary('check', 'Test and save', { f: () => save(false) }) + (m.id ? outl('trash', 'Remove', { f: async () => { if (!await ask(`Remove ${m.name}?`, 'What it added stays in your library.', ['trash', 'Remove'], { keep: 'Keep it' })) return; await arrs[s].del('importlist/' + m.id); await flash([s], 'importlist'); close(); } }) : '') + (bad2 ? outl('', 'Save anyway', { f: () => save(true) }) : cancel()),
    };
  });
}
const LEAVE = [['disabled', 'Keep it'], ['logOnly', 'Keep it, note it in the log'], ['keepAndUnmonitor', 'Keep it, stop monitoring'], ['removeAndKeep', 'Remove it, keep the files']];
const EXC = { radarr: 'exclusions', sonarr: 'importlistexclusion' };
function exclude() {
  let q = '', kind = both()[0], res = null, busy = false;
  const look = debounce(async () => { if (q.trim().length < 2) { res = null; draw(); return; } busy = true; draw(); const at = q; const l = await arrs[kind].get(kind === 'radarr' ? 'movie/lookup' : 'series/lookup', { term: q }).catch(() => []); if (at === q) { res = l.slice(0, 20); busy = false; } draw(); }, 400);
  dialog(() => ({
    title: 'Never add a title', w: 560,
    body: (both().length > 1 ? wordsB([['radarr', 'Movies'], ['sonarr', 'Shows']], kind, (v) => { kind = v; res = null; look(); }, { l: 'Movies or shows' }) : '') + inp('', q, (v) => { q = v; look(); }, { l: 'Title', ph: 'Name of the title' }) + `<div class="scroll" style="height: 320px; margin: 12px -14px 0">${busy ? loading('Searching') : (res || []).map((x) => mrow(thumb(poster(x), x.title, 32), x.title, '', { sub: x.year ? String(x.year) : ' ', h2: 62, f: async () => { await arrs[kind].post(EXC[kind], kind === 'radarr' ? { tmdbId: x.tmdbId, movieTitle: x.title, movieYear: x.year } : { tvdbId: x.tvdbId, title: x.title }); await flash([kind], EXC[kind]); close(); toast(`${x.title} won’t be added by lists`); } })).join('')}</div>`,
    foot: cancel('Close'),
  }));
}
export const lists = {
  view() {
    const e = both().map((s) => use(s, 'importlist')), ex = both().map((s) => use(s, EXC[s] + '/paged', { pageSize: 1000 })), cfg = both().map((s) => use(s, 'config/importlist', null, 60000)), w = waiting(...e);
    both().forEach((s) => { use(s, 'tag', null, 60000); use(s, 'qualityprofile', null, 60000); use(s, 'rootfolder', null, 60000); });
    const all = both().flatMap((s, i) => (e[i].data || []).map((x) => [s, x])), last = (s) => ((use(s, 'system/task', null, 60000).data || []).find((x) => x.taskName === 'ImportListSync') || {}).lastExecution, seen = (d) => (!d || Date.parse(d) < 9e10 ? 'Not yet' : daysAgo(d) === 0 ? clock(d) : when(d));
    const flip = async (s, x, v) => { await arrs[s].put('importlist/' + x.id, { ...x, ...(s === 'radarr' ? { enabled: v } : { enableAutomaticAdd: v }) }, { forceSave: true }); await flash([s], 'importlist'); };
    const level = (cfg[0].data || {}).listSyncLevel, mixed = cfg[1] && cfg[1].data && cfg[1].data.listSyncLevel !== level, sync = async () => { for (const s of both()) await arrs[s].post('command', { name: 'ImportListSync' }); toast('Checking the lists'); setTimeout(() => stale(...both().map((s) => s + '/system/task')), 4000); };
    const never = both().flatMap((s, i) => ((ex[i].data || {}).records || []).map((x) => [s, x]));
    return head('Import lists', 'Titles on these lists are added to your library by themselves.', (all.length ? bb('refresh', 'Sync now', { f: sync }) : '') + bb('plus', 'Add list', { f: addList }))
      + (w || (all.length ? table('minmax(0, 280fr) minmax(0, 230fr) minmax(0, 160fr) 60px 1fr', ['List', 'Adds', 'Last checked', 'On', ''], all.map(([s, x]) => { const open = { f: () => editList(s, x), l: 'Change ' + x.name, tip: from(x) }, r = [[B(two(x.name, ''), 'width: 100%; min-height: 48px; text-align: left', open)], KIND[s], seen(last(s)), [sw(isOn(s, x), x.name, (v) => flip(s, x, v))], [B(go, 'width: 100%; height: 48px; display: flex; align-items: center; justify-content: flex-end', open)]]; r.key = s + x.id; return r; }), { rh: 62 }) : empty('No lists yet', 'Trakt, TMDb, IMDb and Plex watchlists all work.')))
      + gap(8) + (waiting(...cfg) || cho(null, 'When a title leaves a list', mixed ? DIFFER : 'Your files are never deleted by this', level, LEAVE, async (v) => { for (const s of both()) { const n = await arrs[s].get('config/importlist'); await arrs[s].put('config/importlist/' + n.id, { ...n, listSyncLevel: v }); } await flash(both(), 'config/importlist'); toast('Saved'); }, { text: level === 'removeAndDelete' ? 'Remove it with its files' : '' }))
      + sep('Never add these', bb('plus', 'Add a title', { f: exclude })) + (never.map(([s, x]) => line(null, s === 'radarr' ? `${x.movieTitle}${x.movieYear ? `, ${x.movieYear}` : ''}` : x.title, '', bb('check', 'Allow it again', { l: `Allow ${x.movieTitle || x.title} again`, f: async () => { await arrs[s].del(`${EXC[s]}/${x.id}`); await flash([s], EXC[s]); } }), { min: 54 })).join('') || para('Titles you remove can be kept off the lists too.', '', 'var(--mut)'));
  },
};
