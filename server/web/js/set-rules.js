// Settings, Library: which releases are taken and when, and lists that add titles by themselves.
import { esc, draw, toast, close, when, plural, debounce } from './ui.js';
import { ic, flex, grow, t, primary, outl, small, icb, inp, pick, val, cols, line, sw, seg, table, two, dialog, cancel, ask, menu, rows, mrow, chip, thumb, loading } from './kit.js';
import { arrs, use, stale } from './api.js';
import { linked, poster } from './data.js';
import { head, sep, gap, para, add, more, both, clone, waiting, changes, saveB, leaving, DIFFER, tagsOf, tagNames, tagIds, tagPick, fieldsForm, hasFields, saveProvider, mild } from './set-kit.js';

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
const removeB = (path, was, title, sub) => outl(ic('trash', 18), 'Remove', { f: async () => { if (title && !await ask(title, sub, 'Remove')) return; for (const s of Object.keys(was)) await arrs[s].del(`${path}/${was[s].id}`); await flash(both(), path); close(); } });

// ======== release rules
function delayRule(e) {
  const was = e ? e.at : {}, d = e ? clone(e.x) : { enableUsenet: true, enableTorrent: true, preferredProtocol: 'usenet', usenetDelay: 0, torrentDelay: 0, bypassIfHighestQuality: true, bypassIfAboveCustomFormatScore: false, minimumCustomFormatScore: 0, order: 1 };
  const tags = e ? tagNames(e.on[0], e.x.tags) : []; let onFor = e ? e.on : both();
  dialog(() => ({
    title: e ? 'Rule for a tag' : 'Add a rule for a tag', w: 560, sub: 'Titles with this tag follow this instead of the waiting times on the page.',
    body: cols(2, tagPick('Tags', both(), tags, () => {}) + usedOn('Used for', onFor, (v) => { onFor = v; })) + gap(10) + protoLines(d, (k, v) => { d[k] = v; }),
    foot: (e ? removeB(DP, was) : '') + grow + cancel() + primary('', 'Save', { f: async () => { if (!tags.length) throw new Error('Choose a tag first.'); await saveOn(DP, was, onFor, async (s) => ({ ...d, id: was[s] ? was[s].id : undefined, tags: await tagIds(s, tags) })); close(); toast('Saved'); } }),
  }));
}
function protoLines(d, set) {
  const one = d.enableUsenet && d.enableTorrent ? null : d.enableUsenet ? 'usenet' : 'torrent';
  const w = (k, label, sub, en) => line(null, label, sub, val(d[en] ? d[k] : -1, [...withNow(WAITS, d[k], waitText), [-1, k === 'usenetDelay' ? 'Don’t use Usenet' : 'Don’t use torrents']], (v) => { if (v === -1) { set(en, false); if (one) toast('One of the two has to stay on.'); if (one) set(en, true); else set('preferredProtocol', k === 'usenetDelay' ? 'torrent' : 'usenet'); } else { set(en, true); set(k, v); } }, { l: label, w: 240 }));
  return line(null, 'Try first', '', seg([['usenet', 'Usenet'], ['torrent', 'Torrent']], d.preferredProtocol, (v) => { set(v === 'usenet' ? 'enableUsenet' : 'enableTorrent', true); set('preferredProtocol', v); }, { x: 'width: 220px' }))
    + w('usenetDelay', 'Wait for Usenet', d.preferredProtocol === 'torrent' && d.usenetDelay ? 'Gives torrents time to turn up first' : '', 'enableUsenet') + w('torrentDelay', 'Wait for torrents', d.preferredProtocol === 'usenet' && d.torrentDelay ? 'Gives Usenet time to turn up first' : '', 'enableTorrent')
    + line(null, 'Skip the wait for the best quality', '', sw(d.bypassIfHighestQuality, 'Skip the wait for the best quality', (v) => set('bypassIfHighestQuality', v)))
    + (d.bypassIfAboveCustomFormatScore ? line(null, 'Skip the wait above a score', 'The total of its custom formats', `<span style="${flex} gap: 12px"><span style="width: 100px">${inp('', d.minimumCustomFormatScore, (v) => set('minimumCustomFormatScore', v || 0), { num: true, live: 1, l: 'Score' })}</span>${sw(true, 'Skip the wait above a score', () => set('bypassIfAboveCustomFormatScore', false))}</span>`) : '');
}
function words(e) {
  const was = e ? e.at : {}, d = e ? { name: e.x.name || '', enabled: e.x.enabled, required: list(e.x.required).join(', '), ignored: list(e.x.ignored).join(', ') } : { name: '', enabled: true, required: '', ignored: '' };
  const tags = e ? tagNames(e.on[0], e.x.tags) : []; let onFor = e ? e.on : both();
  dialog(() => ({
    title: e ? 'Words in release names' : 'Add words', w: 600,
    body: cols(1, inp('Name', d.name, (v) => { d.name = v; }) + inp('Must have one of these', d.required, (v) => { d.required = v; }, { help: 'Separate with commas. A pattern between slashes works too, such as /2160p.*HDR/' }) + inp('Must not have any of these', d.ignored, (v) => { d.ignored = v; })) + gap(18)
      + cols(2, usedOn('Used for', onFor, (v) => { onFor = v; }) + tagPick('Only for these tags', both(), tags, () => {}, 'Empty means everything')) + gap(6) + line(null, 'On', '', sw(d.enabled, 'On', (v) => { d.enabled = v; }), { min: 52, last: 1 }),
    foot: (e ? removeB('releaseprofile', was) : '') + grow + cancel() + primary('', 'Save', { f: async () => {
      const cut = (x) => (x.match(/\/(?:[^/\\]|\\.)+\/i?|[^,]+/g) || []).map((y) => y.trim()).filter(Boolean);
      if (!cut(d.required).length && !cut(d.ignored).length) throw new Error('Type at least one word.');
      await saveOn('releaseprofile', was, onFor, async (s) => ({ name: d.name.trim() || cut(d.required + ',' + d.ignored)[0], enabled: d.enabled, required: cut(d.required), ignored: cut(d.ignored), indexerId: was[s] ? was[s].indexerId : 0, tags: await tagIds(s, tags) }));
      close(); toast('Saved');
    } }),
  }));
}
const list = (x) => (Array.isArray(x) ? x : x ? String(x).split(',') : []);
/** Fewest seeders is kept by Prowlarr, which hands it to Radarr and Sonarr with each indexer. */
const seed = { v: null };
const seedsNow = () => { const l = linked('prowlarr') ? use('prowlarr', 'appprofile', null, 60000).data || [] : []; return [...new Set(l.map((x) => x.minimumSeeders))].sort((a, b) => a - b); };
let moreLimits = false;
const AGE = [0, 100, 365, 1000, 2000, 3000, 4000, 5000];
export const rules = {
  close() { leaving(c, 'Release rules', '#/settings/rules', c.dirty() || seed.v != null); },
  view() {
    const w = waiting(...both().flatMap((s) => [use(s, DP, null, 60000), use(s, IX, null, 60000), use(s, MM, null, 60000), use(s, 'releaseprofile', null, 60000)]));
    both().forEach((s) => use(s, 'tag/detail', null, 60000));
    const save = async () => {
      await c.save();
      if (seed.v != null) { for (const p of await arrs.prowlarr.get('appprofile')) if (p.minimumSeeders !== seed.v) await arrs.prowlarr.put('appprofile/' + p.id, { ...p, minimumSeeders: seed.v }); seed.v = null; await stale('prowlarr/appprofile'); await arrs.prowlarr.post('command', { name: 'ApplicationIndexerSync' }); }
    };
    const top = head('Release rules', 'These apply to movies and shows unless you say otherwise.', saveB(c, save, () => seed.v != null)) + sep('Waiting for a better release', '', 8);
    if (w) return top + w;
    const FL = ['enableUsenet', 'enableTorrent', 'preferredProtocol', 'usenetDelay', 'torrentDelay', 'bypassIfHighestQuality', 'bypassIfAboveCustomFormatScore', 'minimumCustomFormatScore'], d = {}; FL.forEach((f) => { d[f] = c.get(DP, f); });
    const extra = joined(DP, (s, x) => (x.id === 1 ? null : [tagNames(s, x.tags).sort(), x.preferredProtocol, x.usenetDelay, x.torrentDelay, x.enableUsenet, x.enableTorrent].join('|'))).filter((x) => x.k !== null), rel = joined('releaseprofile', (s, x) => [x.name, list(x.required), list(x.ignored), tagNames(s, x.tags).sort()].join('|'));
    const flip = async (x, v) => { for (const s of x.on) await arrs[s].put('releaseprofile/' + x.at[s].id, { ...x.at[s], enabled: v }); await flash(x.on, 'releaseprofile'); };
    const seeds = seedsNow(), age = c.get(IX, 'retention');
    return top + (FL.some((f) => c.differs(DP, f)) ? para(DIFFER, 'margin: 0 0 4px', 'var(--mut)') : '') + protoLines(d, (k, v) => c.set(DP, k, v))
      + extra.map((x) => line(null, `Tag: ${tagNames(x.on[0], x.x.tags).join(', ')}`, [x.on.length < both().length ? KIND[x.on[0]] : '', `${x.x.preferredProtocol === 'usenet' ? 'Usenet' : 'Torrents'} first`, x.x.usenetDelay ? `Usenet waits ${waitText(x.x.usenetDelay)}` : '', x.x.torrentDelay ? `torrents wait ${waitText(x.x.torrentDelay)}` : '', !x.x.enableUsenet ? 'no Usenet' : '', !x.x.enableTorrent ? 'no torrents' : ''].filter(Boolean).join(' · '), icb('edit', 'Edit', { g: 19, f: () => delayRule(x) }))).join('')
      + `<div style="padding: 6px 0 0">${add('Add a rule for a tag', () => delayRule())}</div>`
      + sep('Words in release names', small('Add', { f: () => words() })) + (rel.length ? table('minmax(0, 1.2fr) minmax(0, 1.4fr) minmax(0, 1.4fr) 140px 60px 44px', ['Name', 'Must have', 'Must not have', 'Used for', 'On', ''], rel.map((x) => { const tg = tagNames(x.on[0], x.x.tags); return [[t(x.x.name || 'No name', 15, 600, 'var(--fg)', 'overflow: hidden; text-overflow: ellipsis')], list(x.x.required).join(', '), list(x.x.ignored).join(', '), tg.length ? `Tag: ${tg.join(', ')}` : x.on.length < both().length ? KIND[x.on[0]] : 'All', [sw(x.x.enabled, x.x.name || 'On', (v) => flip(x, v))], [icb('edit', 'Edit', { g: 19, f: () => words(x) })]]; }), { rh: 58 }) : para('Releases can be required to have certain words, or turned down for others.', 'margin: 4px 0 0', 'var(--mut)'))
      + sep('Limits') + (seeds.length ? line(null, 'Fewest seeders', seeds.length > 1 && seed.v == null ? `Your sync profiles differ: ${seeds.join(', ')}. Changing it sets all of them.` : '', val(seed.v != null ? seed.v : seeds[0], withNow([0, 1, 2, 3, 5, 10, 20, 50], seed.v != null ? seed.v : seeds[0], (x) => (x ? String(x) : 'Any')), (v) => { seed.v = seeds.length === 1 && seeds[0] === v ? null : v; }, { l: 'Fewest seeders' })) : '')
      + line(null, 'Usenet age limit', c.differs(IX, 'retention') ? DIFFER : 'Match this to your provider', val(age, withNow(AGE, age, (x) => (x ? `${x.toLocaleString('en-US')} days` : 'No limit')), (v) => c.set(IX, 'retention', v), { l: 'Usenet age limit' }))
      + line(null, 'Proper and repack releases', c.differs(MM, 'downloadPropersAndRepacks') ? DIFFER : '', val(c.get(MM, 'downloadPropersAndRepacks'), [['preferAndUpgrade', 'Upgrade', 'Replaces a file with the fixed copy'], ['doNotUpgrade', 'Prefer, don’t upgrade', 'Only when there is no file yet'], ['doNotPrefer', 'Treat like any other', 'Custom format scores decide']], (v) => c.set(MM, 'downloadPropersAndRepacks', v), { l: 'Proper and repack releases', w: 320 }), { last: !moreLimits })
      + (moreLimits ? limits() : '') + `<div style="padding-top: 4px">${more(moreLimits ? 'Fewer limits' : 'More limits', moreLimits, () => { moreLimits = !moreLimits; })}</div>`
      + sep('Tags', small('New tag', { f: newTag })) + tagChips();
  },
};
function limits() {
  const R = ['radarr'], num = (f, l, sub, unit, on, none = 'Off') => line(null, l, c.differs(IX, f, on || both()) ? DIFFER : sub, `<span style="width: 150px">${inp('', c.get(IX, f, on || both()), (v) => c.set(IX, f, v || 0, on || both()), { num: true, live: 1, unit, l, ph: none })}</span>`);
  return num('minimumAge', 'Usenet releases younger than this wait', 'Gives new posts time to reach your provider. 0 is off.', 'minutes') + num('maximumSize', 'Largest release', '0 means no limit', 'MB') + num('rssSyncInterval', 'Look for new releases every', '0 turns it off. Then nothing is found by itself.', 'minutes')
    + (linked('radarr') ? num('availabilityDelay', 'Movies count as out', 'Days after the date. Negative numbers mean before it.', 'days', R) + line(null, 'Prefer freeleech and other flags', 'Movies', sw(c.get(IX, 'preferIndexerFlags', R), 'Prefer freeleech and other flags', (v) => c.set(IX, 'preferIndexerFlags', v, R))) + line(null, 'Allow hard subtitles', 'Movies', sw(c.get(IX, 'allowHardcodedSubs', R), 'Allow hard subtitles', (v) => c.set(IX, 'allowHardcodedSubs', v, R)), { last: 1 }) : '');
}

// ---- tags
const SRV = () => [...both(), ...(linked('prowlarr') ? ['prowlarr'] : [])];
const USES = { movieIds: 'movie', seriesIds: 'show', indexerIds: 'indexer', indexerProxyIds: 'proxy', delayProfileIds: 'waiting rule', restrictionIds: 'word rule', releaseProfileIds: 'word rule', importListIds: 'import list', notificationIds: 'notification', downloadClientIds: 'downloader', applicationIds: 'app' };
function tagUse() {
  const l = new Map();
  SRV().forEach((s) => (use(s, 'tag/detail', null, 60000).data || []).forEach((x) => { const o = l.get(x.label) || { label: x.label, at: {}, n: {} }; o.at[s] = x; Object.keys(USES).forEach((k) => { const n = (x[k] || []).length; if (n) o.n[USES[k]] = k === 'movieIds' || k === 'seriesIds' ? n : Math.max(o.n[USES[k]] || 0, n); }); l.set(x.label, o); }));
  return [...l.values()].sort((a, b) => a.label.localeCompare(b.label));
}
function tagChips() {
  const l = tagUse();
  if (!l.length) return para('No tags yet. Tags link titles to rules, lists and indexers.', 'margin: 4px 0 0', 'var(--mut)');
  return `<div style="display: flex; flex-wrap: wrap; gap: 8px; padding-top: 8px">${l.map((x) => {
    const n = Object.values(x.n).reduce((a, b) => a + b, 0);
    return small(`${x.label} · ${n}`, { f: (e, el) => menu(el, 300, () => `<div style="padding: 4px 0 10px; font-size: 13px; line-height: 19px; color: var(--mut)">${esc(Object.keys(x.n).map((k) => plural(x.n[k], k, k === 'proxy' ? 'proxies' : undefined)).join(', ') || 'Not used by anything')}</div>` + rows([['edit', 'Rename', () => renameTag(x)], ['trash', 'Delete', async () => { if (n && !await ask(`Delete the tag ${x.label}?`, 'It is taken off everything that has it.', 'Delete')) return; for (const s of Object.keys(x.at)) await arrs[s].del('tag/' + x.at[s].id); await stale(...SRV().map((s) => s + '/tag')); }]])) });
  }).join('')}</div>`;
}
function tagName(title, v, done) {
  const go = async () => { const n = v.trim().toLowerCase(); if (!n) return; await done(n); await stale(...SRV().map((s) => s + '/tag')); close(); };
  dialog(() => ({ title, w: 440, body: inp('Name', v, (x) => { v = x; }, { enter: go }), foot: grow + cancel() + primary('', 'Save', { f: go }) }));
}
const newTag = () => tagName('New tag', '', async (n) => { for (const s of SRV()) if (!tagsOf(s).some((x) => x.label === n)) await arrs[s].post('tag', { label: n }); });
const renameTag = (x) => tagName('Rename tag', x.label, async (n) => { for (const s of Object.keys(x.at)) await arrs[s].put('tag/' + x.at[s].id, { id: x.at[s].id, label: n }); });

// ======== import lists
const LT = { trakt: 'Trakt', tmdb: 'TMDb', plex: 'Plex', simkl: 'Simkl', program: 'Another server', other: 'Other sites', advanced: 'Your own' };
const isOn = (s, x) => (s === 'radarr' ? x.enabled : x.enableAutomaticAdd);
const from = (x) => LT[x.listType] && ['trakt', 'tmdb', 'plex', 'simkl'].includes(x.listType) ? LT[x.listType] : x.implementationName;
function addList() {
  const sch = both().map((s) => [s, use(s, 'importlist/schema', null, 6e5)]);
  dialog(() => ({
    title: 'Add list', w: 600,
    body: waiting(...sch.map((x) => x[1])) || `<div class="scroll" style="max-height: 480px">${Object.keys(LT).map((k) => {
      const l = new Map(); sch.forEach(([s, e]) => e.data.filter((x) => x.listType === k).forEach((x) => { const n = x.implementationName.replace(/s$/, '').replace(/^Custom List$/, 'Custom list'); l.set(n, [...(l.get(n) || []), [s, x]]); }));
      return l.size ? `<h3 style="margin: 12px 0 2px; font-size: 14px; font-weight: 600; color: var(--mut)">${LT[k]}</h3>` + [...l.entries()].map(([n, a]) => line(null, n, '', a.map(([s, x]) => small(KIND[s], { f: () => { close(); editList(s, { ...clone(x), id: undefined, name: n }); } })).join(''), { min: 54 })).join('') : '';
    }).join('')}</div>`,
    foot: grow + cancel('Close'),
  }));
}
const MONITOR = { radarr: [['movieOnly', 'The movie'], ['movieAndCollection', 'The movie and its collection'], ['none', 'Nothing']], sonarr: [['all', 'All episodes'], ['future', 'Future episodes'], ['missing', 'Missing episodes'], ['existing', 'Episodes on disk'], ['recent', 'Recent episodes'], ['pilot', 'The first episode'], ['firstSeason', 'The first season'], ['lastSeason', 'The latest season'], ['none', 'Nothing']] };
function editList(s, x) {
  const film = s === 'radarr', m = clone(x), roots = use(s, 'rootfolder', null, 60000), profs = use(s, 'qualityprofile', null, 60000), tags = tagNames(s, m.tags);
  let msg = '', bad = false, adv = false;
  if (!m.id) { if (film) { m.enabled = true; m.enableAuto = true; m.minimumAvailability = 'released'; } else { m.enableAutomaticAdd = true; m.seasonFolder = true; m.shouldMonitor = 'all'; } m.searchOnAdd = true; m.searchForMissingEpisodes = true; }
  if (m.shouldMonitor === 'unknown') m.shouldMonitor = 'all';
  const save = async (force) => { try { await saveProvider(s, 'importlist', { ...m, tags: await tagIds(s, tags) }, force); } catch (e) { msg = e.message; bad = mild(e); return; } await flash([s], 'importlist'); close(); toast('Saved'); };
  dialog(() => {
    if (!m.rootFolderPath && roots.data && roots.data[0]) m.rootFolderPath = roots.data[0].path;
    if (!m.qualityProfileId && profs.data && profs.data[0]) m.qualityProfileId = profs.data[0].id;
    return {
      title: m.id ? m.name : 'Add ' + m.name, sub: `Adds ${film ? 'movies' : 'shows'} · ${m.implementationName}`, w: 620,
      body: cols(1, inp('Name', m.name, (v) => { m.name = v; })) + gap(8) + fieldsForm(m, s, 'importlist', { advanced: false }) + gap(8)
        + cols(2, pick('Quality profile', m.qualityProfileId, (profs.data || []).map((p) => [p.id, p.name]), (v) => { m.qualityProfileId = v; }) + pick('Folder', m.rootFolderPath, (roots.data || []).map((r) => [r.path, r.path]), (v) => { m.rootFolderPath = v; })
          + (film ? pick('Monitor', m.monitor, MONITOR.radarr, (v) => { m.monitor = v; }) + pick('Get it when it is', m.minimumAvailability, [['announced', 'Announced'], ['inCinemas', 'In cinemas'], ['released', 'Released']], (v) => { m.minimumAvailability = v; }) : pick('Monitor', m.shouldMonitor, MONITOR.sonarr, (v) => { m.shouldMonitor = v; }) + pick('Kind of show', m.seriesType, [['standard', 'Standard'], ['daily', 'Daily'], ['anime', 'Anime']], (v) => { m.seriesType = v; }))) + gap(6)
        + (film ? line(null, 'Search right away', '', sw(m.searchOnAdd, 'Search right away', (v) => { m.searchOnAdd = v; }), { min: 52 }) + line(null, 'Add by itself', 'When off, titles only show up as suggestions in Radarr', sw(m.enableAuto, 'Add by itself', (v) => { m.enableAuto = v; })) : line(null, 'Search for missing episodes', '', sw(m.searchForMissingEpisodes, 'Search for missing episodes', (v) => { m.searchForMissingEpisodes = v; }), { min: 52 }) + line(null, 'Season folders', '', sw(m.seasonFolder, 'Season folders', (v) => { m.seasonFolder = v; }), { min: 52 }))
        + `<div style="padding-top: 6px">${more('Advanced', adv, () => { adv = !adv; })}</div>` + (adv ? tagPick('Give titles these tags', [s], tags, () => {}) + (film ? '' : line(null, 'Monitor new seasons', '', sw(m.monitorNewItems !== 'none', 'Monitor new seasons', (v) => { m.monitorNewItems = v ? 'all' : 'none'; }), { min: 52 })) + (hasFields(m, true) ? fieldsForm(m, s, 'importlist', { advanced: true }) : '') : '') + (msg ? para(msg, 'margin: 10px 0 0; font-weight: 600', 'var(--acc)') : ''),
      foot: (m.id ? outl(ic('trash', 18), 'Remove', { f: async () => { if (!await ask(`Remove ${m.name}?`, 'What it added stays in your library.', 'Remove')) return; await arrs[s].del('importlist/' + m.id); await flash([s], 'importlist'); close(); } }) : '') + grow + (bad ? outl('', 'Save anyway', { f: () => save(true) }) : cancel()) + primary('', 'Test and save', { f: () => save(false) }),
    };
  });
}
const LEAVE = [['disabled', 'Keep it'], ['logOnly', 'Keep it, note it in the log'], ['keepAndUnmonitor', 'Keep it, stop monitoring'], ['removeAndKeep', 'Remove it, keep the files']];
const EXC = { radarr: 'exclusions', sonarr: 'importlistexclusion' };
function exclude() {
  let q = '', kind = both()[0], res = null, busy = false;
  const look = debounce(async () => { if (q.trim().length < 2) { res = null; draw(); return; } busy = true; draw(); const at = q; const l = await arrs[kind].get(kind === 'radarr' ? 'movie/lookup' : 'series/lookup', { term: q }).catch(() => []); if (at === q) { res = l.slice(0, 20); busy = false; } draw(); }, 400);
  dialog(() => ({
    title: 'Never add', w: 560,
    body: (both().length > 1 ? seg([['radarr', 'Movies'], ['sonarr', 'Shows']], kind, (v) => { kind = v; res = null; look(); }, { x: 'width: 220px; margin-bottom: 14px' }) : '') + inp('Title', q, (v) => { q = v; look(); }) + `<div class="scroll" style="height: 320px; margin-top: 12px">${busy ? loading('Searching') : (res || []).map((x) => mrow(null, `${x.title}${x.year ? ` (${x.year})` : ''}`, thumb(poster(x), x.title, 28), { f: async () => { await arrs[kind].post(EXC[kind], kind === 'radarr' ? { tmdbId: x.tmdbId, movieTitle: x.title, movieYear: x.year } : { tvdbId: x.tvdbId, title: x.title }); await flash([kind], EXC[kind]); close(); toast(`${x.title} won’t be added by lists`); } })).join('')}</div>`,
    foot: grow + cancel('Close'),
  }));
}
export const lists = {
  view() {
    const e = both().map((s) => use(s, 'importlist')), ex = both().map((s) => use(s, EXC[s] + '/paged', { pageSize: 1000 })), cfg = both().map((s) => use(s, 'config/importlist', null, 60000)), w = waiting(...e);
    both().forEach((s) => { use(s, 'tag', null, 60000); use(s, 'qualityprofile', null, 60000); use(s, 'rootfolder', null, 60000); });
    const all = both().flatMap((s, i) => (e[i].data || []).map((x) => [s, x])), last = (s) => ((use(s, 'system/task', null, 60000).data || []).find((x) => x.taskName === 'ImportListSync') || {}).lastExecution, prof = (s, id) => ((use(s, 'qualityprofile', null, 60000).data || []).find((p) => p.id === id) || {}).name;
    const flip = async (s, x, v) => { await arrs[s].put('importlist/' + x.id, { ...x, ...(s === 'radarr' ? { enabled: v } : { enableAutomaticAdd: v }) }, { forceSave: true }); await flash([s], 'importlist'); };
    const level = (cfg[0].data || {}).listSyncLevel, mixed = cfg[1] && cfg[1].data && cfg[1].data.listSyncLevel !== level;
    const never = both().flatMap((s, i) => ((ex[i].data || {}).records || []).map((x) => [s, x]));
    return head('Import lists', 'Titles on these lists are added to your library by themselves.', primary(ic('plus', 18), 'Add list', { s: 40, p: 18, f: addList }))
      + (w || (all.length ? table('minmax(0, 1.6fr) 110px minmax(0, 1fr) minmax(0, 1fr) 60px 84px', ['List', 'Adds', 'Quality profile', 'Last checked', 'On', ''], all.map(([s, x]) => { const r = [[two(x.name, from(x))], KIND[s], prof(s, x.qualityProfileId), when(last(s)) || 'Not yet', [sw(isOn(s, x), x.name, (v) => flip(s, x, v))], [outl('', 'Edit', { s: 38, p: 16, f: () => editList(s, x) })]]; r.key = s + x.id; return r; }), { rh: 72 }) : para('No lists yet. Trakt, TMDb, IMDb and Plex watchlists all work.', 'margin: 14px 0')))
      + sep('When a title leaves a list') + (waiting(...cfg) || line(null, 'Library', mixed ? DIFFER : 'Your files are never deleted by this', val(level, LEAVE, async (v) => { for (const s of both()) { const n = await arrs[s].get('config/importlist'); await arrs[s].put('config/importlist/' + n.id, { ...n, listSyncLevel: v }); } await flash(both(), 'config/importlist'); toast('Saved'); }, { l: 'When a title leaves a list', text: level === 'removeAndDelete' ? 'Remove it with its files' : '', w: 300 })))
      + sep('Never add these', small('Add', { f: exclude })) + (never.length ? never.map(([s, x], i) => line(null, s === 'radarr' ? `${x.movieTitle}${x.movieYear ? ` (${x.movieYear})` : ''}` : x.title, both().length > 1 ? KIND[s] : '', icb('x', 'Allow it again', { g: 19, f: async () => { await arrs[s].del(`${EXC[s]}/${x.id}`); await flash([s], EXC[s]); } }), { last: i === never.length - 1 })).join('') : para('Titles you remove can be kept off the lists too.', 'margin: 4px 0 0', 'var(--mut)'));
  },
};
