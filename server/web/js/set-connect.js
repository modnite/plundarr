// Settings, Connections: the servers behind Plundarr, downloaders, indexers, and people with their phones and TVs.
import { esc, draw, toast, close, when, date, ago, plural, debounce, DAYS, clock, on } from './ui.js';
import { ic, flex, grow, t, B, sw, primary, outl, small, icb, linkb, inp, pick, val, cols, tile, line, status, table, two, dialog, cancel, ask, chip, menu, rows, choose } from './kit.js';
import { arrs, own, jf, use, need, stale, NAMES } from './api.js';
import { S, linked, can } from './data.js';
import { head, sep, para, gap, more, both, forWhat, clone, waiting, changes, DIFFER, valueOf, setField, fieldOf, fieldInput, fieldsForm, hasFields, clean, saveProvider, mild, freshOptions, HIDDEN, plain, tagsOf, tagNames, tagIds, tagPick, browse, secret } from './set-kit.js';

const A = 'var(--acc)', J = 'var(--jf)', P = 'var(--pw)';
const refreshB = (s, f) => outl(ic('refresh', 18), s, { s: 40, p: 16, f });
const anyway = (f) => outl('', 'Save anyway', { f });

// ======== servers
const SERVERS = [['radarr', 'film', A, 'Movies'], ['sonarr', 'tv', A, 'Shows'], ['jellyfin', 'screen', J, 'Playback and remote'], ['prowlarr', 'indexers', P, 'Indexers']];
export const PORT = { radarr: 7878, sonarr: 8989, prowlarr: 9696, jellyfin: 8096 };
const vers = (v) => String(v || '').split('.').slice(0, 2).join('.');
async function editServer(id) {
  const name = NAMES[id], saved = (await need('plundarr', 'engines'))[id] || {};
  const d = { host: saved.host || '', port: saved.port || PORT[id], https: !!saved.https, urlBase: saved.urlBase || '', key: '', off: !!saved.off };
  let st = null, adv = false;
  const send = () => ({ host: d.host, port: Number(d.port) || 0, https: d.https, urlBase: d.urlBase, key: d.key, off: d.off });
  const test = async () => { st = await own.post(`engines/${id}/test`, { ...send(), off: false }); };
  if (saved.host && !saved.off) test().catch(() => {}).then(draw);
  dialog(() => ({
    title: name, w: 540,
    body: line(null, `Use ${name}`, '', sw(!d.off, `Use ${name}`, (v) => { d.off = !v; }), { min: 48 }) + gap(16)
      + cols('minmax(0, 1fr) 120px', inp('Address', d.host, (v) => { d.host = v; }, { ph: id }) + inp('Port', d.port, (v) => { d.port = v; }, { num: true })) + gap(6)
      + line(null, 'HTTPS', '', sw(d.https, 'HTTPS', (v) => { d.https = v; }), { min: 52 }) + gap(16)
      + cols(1, (id === 'jellyfin' ? '' : inp('API key', d.key, (v) => { d.key = v; }, { pw: true, ph: saved.saved ? '••••••••••••••••' : '', help: saved.saved ? 'Saved on the server. Leave as it is to keep it.' : `In ${name} under Settings, General` })) + inp('URL base (optional)', d.urlBase, (v) => { d.urlBase = v; }, { ph: 'Leave empty unless you set one' }))
      + `<div style="${flex} gap: 14px; padding-top: 18px; min-height: 22px">${st ? status(st.ok ? `Connected, version ${vers(st.version)}` : st.error, !st.ok) : ''}</div>${id === 'prowlarr' ? more('Apps and sync profiles', adv, () => { adv = !adv; }) + (adv ? apps() : '') : ''}`,
    foot: outl('', `Test ${name}`, { f: test }) + grow + cancel() + primary('', 'Save', { f: async () => {
      const r = await own.put('engines/' + id, send());
      S.me = await own.get('me');
      await stale('plundarr/', id + '/');
      close();
      toast(r.ok || d.off ? 'Saved' : `Saved, but ${name} didn’t answer: ${r.error}`);
    } }),
  }));
}
/** Which apps Prowlarr hands its indexers to, and the profiles that say how they are used. */
function apps() {
  const a = use('prowlarr', 'applications'), pr = use('prowlarr', 'appprofile'), LEVEL = [['fullSync', 'Add, change and remove'], ['addOnly', 'Add and remove only'], ['disabled', 'Off']];
  return waiting(a, pr) || a.data.map((x) => line(null, x.name, valueOf(x, 'baseUrl'), val(x.syncLevel, LEVEL, async (v) => { await arrs.prowlarr.put('applications/' + x.id, { ...x, syncLevel: v }); await stale('prowlarr/applications'); }, { l: x.name }))).join('')
    + pr.data.map((x) => line(null, `Profile: ${x.name}`, ['enableRss', 'enableAutomaticSearch', 'enableInteractiveSearch'].map((k, i) => (x[k] ? ['New releases', 'Automatic search', 'Choosing yourself'][i] : '')).filter(Boolean).join(', ') || 'Not used', small('Edit', { f: () => editProfile(x) }))).join('')
    + `<div style="padding-top: 6px">${linkb('Add a sync profile', { f: () => editProfile({ name: '', enableRss: true, enableAutomaticSearch: true, enableInteractiveSearch: true, minimumSeeders: 1 }) })}</div>`;
}
function editProfile(x) {
  const p = clone(x);
  dialog(() => ({
    title: p.id ? 'Edit sync profile' : 'New sync profile', w: 540,
    body: cols('minmax(0, 1fr) 160px', inp('Name', p.name, (v) => { p.name = v; }) + inp('Fewest seeders', p.minimumSeeders, (v) => { p.minimumSeeders = v; }, { num: true })) + gap(8) + [['enableRss', 'Look for new releases'], ['enableAutomaticSearch', 'Automatic search'], ['enableInteractiveSearch', 'Choosing a release yourself']].map(([k, n], i) => line(null, n, '', sw(p[k], n, (v) => { p[k] = v; }), { min: 52, last: i === 2 })).join(''),
    foot: (p.id ? outl(ic('trash', 18), 'Remove', { f: async () => { await arrs.prowlarr.del('appprofile/' + p.id); await stale('prowlarr/appprofile'); close(); } }) : '') + grow + cancel() + primary('', 'Save', { f: async () => { if (p.id) await arrs.prowlarr.put('appprofile/' + p.id, p); else await arrs.prowlarr.post('appprofile', p); await stale('prowlarr/appprofile'); close(); } }),
  }));
}
const HW = [['none', 'Off'], ['qsv', 'Intel Quick Sync'], ['nvenc', 'Nvidia NVENC'], ['vaapi', 'VAAPI'], ['amf', 'AMD AMF'], ['videotoolbox', 'Apple VideoToolbox'], ['rkmpp', 'Rockchip'], ['v4l2m2m', 'V4L2']];
export const servers = {
  view() {
    use('plundarr', 'engines');
    const e = use('plundarr', 'status', null, 60000), list = e.data ? e.data.servers : [];
    const jfUp = (list.find((x) => x.id === 'jellyfin') || {}).ok, lib = jfUp ? use('jellyfin', 'Library/VirtualFolders', null, 60000) : {}, enc = jfUp ? use('jellyfin', 'System/Configuration/encoding', null, 60000) : {}, libs = (lib.data || []).filter((x) => ['movies', 'tvshows', undefined].includes(x.CollectionType));
    const scan = async (x) => { await jf.post(`Items/${x.ItemId}/Refresh`, undefined, { Recursive: true, ImageRefreshMode: 'Default', MetadataRefreshMode: 'Default', ReplaceAllImages: false, ReplaceAllMetadata: false }); toast(`Jellyfin is scanning ${x.Name}`); };
    return head('Servers', 'These run behind Plundarr. You set them up here and never need to open their own pages.', refreshB('Test all', async () => { await stale('plundarr/status'); const bad = (use('plundarr', 'status').data || { servers: [] }).servers.filter((x) => !x.ok && !x.off); toast(bad.length ? `${bad.map((x) => x.name).join(' and ')} didn’t answer` : 'All servers answered'); }))
      + (waiting(e) || SERVERS.map(([id, g, c, sub], i) => {
        const x = list.find((y) => y.id === id) || {}, n = id === 'prowlarr' && x.ok && linked('prowlarr') ? use('prowlarr', 'indexer', null, 120000).data : null;
        return `<div style="${flex} gap: 16px; height: 80px; ${i === 3 ? '' : 'border-bottom: 1px solid var(--line)'}">${tile(g, c, 48)}${two(NAMES[id], [n ? plural(n.length, 'indexer') : sub, x.version ? 'version ' + vers(x.version) : ''].filter(Boolean).join(' · '))}${grow}${status(x.off ? 'Not used' : x.ok ? 'Connected' : x.error || 'Not connected', x.off ? 'off' : !x.ok)}${outl('', x.off ? 'Set up' : 'Edit', { s: 40, p: 18, f: () => editServer(id), l: `Edit ${NAMES[id]}` })}</div>`;
      }).join(''))
      + (jfUp ? sep('Jellyfin libraries') + (waiting(lib) || libs.map((x) => { const live = x.LibraryOptions && x.LibraryOptions.EnableRealtimeMonitor; return line(x.CollectionType === 'tvshows' ? 'tv' : 'film', x.Name, [(x.Locations || []).join(', '), live ? `Updates when ${x.CollectionType === 'tvshows' ? 'an episode' : 'a movie'} is added` : 'Updates with the daily scan'].filter(Boolean).join(' · '), outl('', 'Scan now', { s: 40, p: 16, f: () => scan(x) })); }).join(''))
        + (enc.data ? line(null, 'Hardware video conversion', 'Uses the graphics chip when a browser cannot play the original', val(String(enc.data.HardwareAccelerationType || 'none').toLowerCase(), HW, async (v) => { await jf.post('System/Configuration/encoding', { ...enc.data, HardwareAccelerationType: v, EnableHardwareEncoding: v !== 'none' }); await stale('jellyfin/System/Configuration/encoding'); toast('Saved'); }, { l: 'Hardware video conversion', align: 'right' }), { last: 1 }) : '') : '');
  },
};

// ======== downloaders
const twin = (n, to) => (to === 'sonarr' ? n.replace('Movie', 'Tv').replace('movie', 'tv') : n.replace('Tv', 'Movie').replace('tv', 'movie'));
const isCat = (n) => /category$/i.test(n) && !/imported/i.test(n);
const BASIC = ['host', 'port', 'username', 'password', 'apikey', 'usessl', 'secrettoken', 'rpcpath'];
export function mergeClients() {
  const out = [];
  both().forEach((s) => (use(s, 'downloadclient').data || []).forEach((c) => {
    const k = [c.implementation, String(valueOf(c, 'host') || valueOf(c, 'watchFolder') || '').toLowerCase(), valueOf(c, 'port') || ''].join('|'), old = out.find((x) => x.k === k && !x.at[s]);
    if (old) old.at[s] = c; else out.push({ k, at: { [s]: c } });
  }));
  out.forEach((x) => { x.on = Object.keys(x.at); x.c = x.at.radarr || x.at.sonarr; });
  return out.sort((a, b) => a.c.priority - b.c.priority || (a.c.protocol < b.c.protocol ? 1 : -1));
}
export const tested = { clients: null, ix: {} };
async function testClients(tell) {
  const l = {};
  await Promise.all(both().map(async (s) => { const r = await arrs[s].post('downloadclient/testall', undefined, null, { timeout: 90000 }).catch((e) => (Array.isArray(e.body) ? e.body : [])); (r || []).forEach((x) => { l[s + x.id] = { ok: x.isValid !== false, why: ((x.validationFailures || [])[0] || {}).errorMessage }; }); }));
  tested.clients = l; tested.at = Date.now();
  if (tell) { const bad = Object.values(l).filter((x) => !x.ok).length; toast(bad ? 'A downloader didn’t pass its test' : 'All downloaders passed'); }
  draw();
}
function addDownloader() {
  const a = both()[0], sch = use(a, 'downloadclient/schema', null, 6e5);
  dialog(() => ({
    title: 'Add downloader', w: 560,
    body: waiting(sch) || `<div class="scroll" style="max-height: 460px">${['usenet', 'torrent'].map((p) => `<h3 style="margin: 12px 0 2px; font-size: 14px; font-weight: 600; color: var(--mut)">${p === 'usenet' ? 'Usenet' : 'Torrents'}</h3>` + sch.data.filter((x) => x.protocol === p).sort((x, y) => rank(x) - rank(y) || x.implementationName.localeCompare(y.implementationName)).map((x) => line(null, x.implementationName, '', outl('', 'Add', { s: 38, p: 18, f: async () => { const m = await freshClient(x.implementation); close(); editDownloader(m, x.implementationName); } }), { min: 54 })).join('')).join('')}</div>`,
    foot: grow + cancel('Close'),
  }));
}
export const rank = (x) => { const i = ['SABnzbd', 'NZBGet', 'qBittorrent', 'Transmission', 'Deluge'].indexOf(x.implementationName); return i < 0 ? 9 : i; };
export async function freshClient(impl) {
  const at = {};
  for (const s of both()) { const m = (await arrs[s].get('downloadclient/schema')).find((x) => x.implementation === impl); if (m) { at[s] = { ...m, enable: true }; } }
  Object.values(at).forEach((m) => { m.name = m.implementationName; const h = fieldOf(m, 'host'); if (h && h.value === 'localhost') h.value = ''; });
  return { at, on: Object.keys(at), fresh: true };
}
export function editDownloader(x, title) {
  const at = clone(x.at), first = Object.keys(at)[0], c = at[first];
  let onFor = [...x.on], adv = false, st = x.fresh ? null : resultOf(x), bad = false;
  const tags = tagNames(first, c.tags);
  const catOf = (s) => at[s] && (at[s].fields || []).find((f) => isCat(f.name));
  const spare = fieldOf(c, 'apiKey') && fieldOf(c, 'password') ? (c.implementation === 'Sabnzbd' ? ['username', 'password'] : ['apikey']) : [];
  const main = (c.fields || []).filter((f) => !spare.includes(f.name.toLowerCase())).filter((f) => BASIC.includes(f.name.toLowerCase()) || /^(torrentfolder|nzbfolder|watchfolder)$/i.test(f.name));
  const h = fieldOf(c, 'host'), p = fieldOf(c, 'port'), ssl = fieldOf(c, 'useSsl'), rest = main.filter((f) => ![h, p, ssl].includes(f)), skip = [...main.map((f) => f.name), ...(c.fields || []).filter((f) => isCat(f.name)).map((f) => f.name)];
  const save = async (force) => {
    const wanted = [];
    for (const s of onFor) {
      if (!at[s]) at[s] = { ...(await freshClient(c.implementation)).at[s] };
      const m = at[s];
      if (s !== first) {
        Object.assign(m, { name: c.name, enable: c.enable, priority: c.priority, removeCompletedDownloads: c.removeCompletedDownloads, removeFailedDownloads: c.removeFailedDownloads });
        c.fields.forEach((f) => { const y = fieldOf(m, twin(f.name, s)); if (y && !isCat(f.name) && !/imported/i.test(f.name)) { if (!m.id && f.value === HIDDEN) throw new Error(`Type the ${f.label.toLowerCase()} again to use it for ${s === 'radarr' ? 'movies' : 'shows'} too.`); y.value = f.value; } });
      }
      m.tags = await tagIds(s, tags);
      wanted.push([s, m]);
    }
    try { for (const [s, m] of wanted) at[s] = { ...m, id: (await saveProvider(s, 'downloadclient', m, force) || m).id || m.id }; } catch (e) { st = { ok: false, why: e.message }; bad = mild(e); draw(); return; }
    for (const s of x.on) if (!onFor.includes(s) && at[s].id) await arrs[s].del('downloadclient/' + at[s].id);
    await stale(...both().map((s) => s + '/downloadclient'));
    close(); toast('Saved'); testClients();
  };
  dialog(() => {
    const cats = onFor.map((s) => [s, catOf(s)]).filter((y) => y[1]);
    return {
      title: x.fresh ? title : c.name, sub: c.protocol === 'usenet' ? 'Usenet' : 'Torrents', w: 580,
      body: (h ? cols('minmax(0, 1fr) 120px', fieldInput(h, { label: 'Address', help: '', ph: c.implementationName.toLowerCase() }) + (p ? fieldInput(p, { help: '' }) : '')) + gap(16) : '')
        + cols(rest.length === 1 ? 1 : 2, rest.map((f) => fieldInput(f, { help: /folder/i.test(f.name) ? undefined : '', ph: /username/i.test(f.name) ? `Your ${c.implementationName} username` : '' })).join('')) + gap(6)
        + (ssl ? line(null, 'HTTPS', '', sw(ssl.value === true, 'HTTPS', (v) => { ssl.value = v; }), { min: 52 }) + gap(16) : '')
        + cols(2, cats.map(([s, f]) => fieldInput(f, { label: s === 'radarr' ? 'Category for movies' : 'Category for shows', help: '' })).join(''))
        + `<div style="${flex} gap: 12px; padding-top: 14px">${more('Advanced', adv, () => { adv = !adv; })}${adv ? '' : t(c.protocol === 'usenet' ? 'Name, priority, URL base, tags' : 'Priority, start paused, sequential order, tags', 14, 500, 'var(--mut)')}</div>`
        + (adv ? cols(2, inp('Name', c.name, (v) => { c.name = v; }) + inp('Order', c.priority, (v) => { c.priority = v; }, { num: true, help: 'The lowest number is used first' }) + (both().length > 1 ? pick('Used for', onFor.length > 1 ? 'both' : onFor[0], [['both', 'Movies and shows'], ['radarr', 'Movies'], ['sonarr', 'Shows']], (v) => { onFor = v === 'both' ? both() : [v]; }) : '') + tagPick('Only for these tags', both(), tags, () => {}, 'Empty means everything')) + gap(6) + fieldsForm(c, first, 'downloadclient', { skip }) : '')
        + `<div style="padding-top: 8px; min-height: 22px">${st ? (st.ok ? status('Test passed') : `<span style="font-size: 14px; line-height: 20px; font-weight: 600; color: var(--acc)">${esc(st.why || 'The test failed')}</span>`) : ''}</div>`,
      foot: (x.fresh ? '' : outl(ic('trash', 18), 'Remove', { f: async () => { if (!await ask(`Remove ${c.name}?`, 'Downloads already in it stay there. Radarr and Sonarr stop using it.', 'Remove')) return; for (const s of x.on) await arrs[s].del('downloadclient/' + x.at[s].id); await stale(...both().map((s) => s + '/downloadclient')); close(); toast(`Removed ${c.name}`); } })) + grow + (bad ? anyway(() => save(true)) : cancel()) + primary('', 'Test and save', { f: () => save(false) }),
    };
  });
}
const resultOf = (x) => { if (!tested.clients) return null; const l = x.on.map((s) => tested.clients[s + x.at[s].id]).filter(Boolean); return l.find((y) => !y.ok) || l[0] || null; };
const cc = changes();
export const downloaders = {
  open() { if (!tested.clients || Date.now() - tested.at > 60000) testClients(); },
  view() {
    const e = both().map((s) => use(s, 'downloadclient')), cfg = both().map((s) => use(s, 'config/downloadclient', null, 60000)), maps = both().map((s) => use(s, 'remotepathmapping')), mine = use('plundarr', 'downloads', null, 60000);
    const list = mergeClients(), keep = async (f, v) => { cc.set('config/downloadclient', f, v); await cc.save(); }, all = list.length > 0 && list.every((x) => x.on.every((s) => x.at[s].removeCompletedDownloads));
    const setAll = async (x, o) => { for (const s of x.on) await arrs[s].put('downloadclient/' + x.at[s].id, { ...x.at[s], ...o }, { forceSave: true }); await stale(...x.on.map((s) => s + '/downloadclient')); };
    const used = {}; list.forEach((x) => { used[x.c.protocol] = (used[x.c.protocol] || 0) + 1; });
    const prof = (use(both()[0], 'delayprofile', null, 60000).data || []).find((d) => d.id === 1), firstP = prof && prof.preferredProtocol;
    return head('Downloaders', 'Add each one once. Plundarr gives it to Radarr and Sonarr with its own category for movies and shows.', refreshB('Test all', () => testClients(true)) + primary(ic('plus', 18), 'Add downloader', { s: 40, p: 18, f: addDownloader }))
      + (waiting(...e) || (list.length ? list.map((x, i) => {
        const on = x.on.some((s) => x.at[s].enable), r = resultOf(x), us = x.c.protocol === 'usenet';
        return `<div data-key="dc${x.on[0]}${x.c.id}" style="${flex} gap: 16px; height: 84px; ${i === list.length - 1 ? '' : 'border-bottom: 1px solid var(--line)'}">${tile('download', A, 48)}${two(x.c.name, [us ? 'Usenet' : 'Torrents', used.usenet && used.torrent && firstP === x.c.protocol ? 'used first' : '', x.c.name !== x.c.implementationName ? x.c.implementationName : ''].filter(Boolean).join(' · '))}${grow}<span class="roomy">${t(forWhat(x.on), 14, 500, 'var(--mut)')}</span>${status(!on ? 'Off' : !r ? 'Checking' : r.ok ? 'Connected' : r.why || 'Not connected', !on || !r ? 'off' : !r.ok)}${sw(on, x.c.name, (v) => setAll(x, { enable: v }))}${outl('', 'Edit', { s: 40, p: 18, f: () => editDownloader(x) })}</div>`;
      }).join('') : para('No downloader yet. Add the one you already use, such as qBittorrent, SABnzbd or NZBGet.', 'margin: 14px 0')))
      + sep('After a download') + (waiting(...cfg) || ((mine.data || {}).possible ? line(null, 'Save Usenet downloads', mine.data.own ? 'Plundarr sends them and puts them in your library right away' : 'Radarr and Sonarr do it, which takes longer', val(mine.data.own, [[true, 'Plundarr', 'Fastest'], [false, 'Radarr and Sonarr', 'As before']], async (v) => { await own.put('downloads', { own: v }); await stale('plundarr/downloads'); }, { l: 'Save Usenet downloads', w: 320 })) : '')
        + line(null, 'Import finished downloads', cc.differs('config/downloadclient', 'enableCompletedDownloadHandling') ? DIFFER : 'Moves them into your library by itself', sw(cc.get('config/downloadclient', 'enableCompletedDownloadHandling'), 'Import finished downloads', (v) => keep('enableCompletedDownloadHandling', v)))
        + line(null, 'Remove finished downloads', 'Torrents are removed after they reach their seeding goal', sw(all, 'Remove finished downloads', async (v) => { for (const x of list) await setAll(x, { removeCompletedDownloads: v }); }, { dis: !list.length }))
        + line(null, 'When a download fails', cc.differs('config/downloadclient', 'autoRedownloadFailed') ? DIFFER : 'Blocklists the release and looks for another', val(!!cc.get('config/downloadclient', 'autoRedownloadFailed'), [[true, 'Search again', 'Blocklists the release and looks for another'], [false, 'Only blocklist it', 'You choose what happens next']], (v) => keep('autoRedownloadFailed', v), { l: 'When a download fails', w: 320 }))
        + folderMaps(maps));
  },
};
function folderMaps(maps) {
  const l = []; both().forEach((s, i) => (maps[i].data || []).forEach((m) => { const o = l.find((x) => x.m.host === m.host && x.m.remotePath === m.remotePath && x.m.localPath === m.localPath); if (o) o.at[s] = m.id; else l.push({ m, at: { [s]: m.id } }); }));
  const edit = (x) => {
    const m = x ? clone(x.m) : { host: valueOf((mergeClients()[0] || { c: {} }).c, 'host') || '', remotePath: '', localPath: '' };
    dialog(() => ({
      title: 'Folder difference', w: 560, sub: 'When a downloader names a folder differently from Radarr and Sonarr, say here which folder it means.',
      body: cols(1, inp('Downloader’s address', m.host, (v) => { m.host = v; }, { help: 'Exactly as in the downloader’s settings' }) + inp('Folder as the downloader names it', m.remotePath, (v) => { m.remotePath = v; }, { ph: '/downloads/' }) + inp('The same folder in Radarr and Sonarr', m.localPath, (v) => { m.localPath = v; }, { ph: '/data/downloads/', r: small('Browse', { p: 12, x: 'height: 30px; margin-right: -6px', f: () => browse(both()[0], m.localPath || '/', 'Choose the folder', async (p) => { m.localPath = p.replace(/\/?$/, '/'); }) }) })),
      foot: (x ? outl(ic('trash', 18), 'Remove', { f: async () => { for (const s of Object.keys(x.at)) await arrs[s].del('remotepathmapping/' + x.at[s]); await stale('radarr/remotepath', 'sonarr/remotepath'); close(); } }) : '') + grow + cancel() + primary('', 'Save', { f: async () => { for (const s of x ? Object.keys(x.at) : both()) { const o = { host: m.host, remotePath: m.remotePath, localPath: m.localPath }; if (x) await arrs[s].put('remotepathmapping/' + x.at[s], { ...o, id: x.at[s] }); else await arrs[s].post('remotepathmapping', o); } await stale('radarr/remotepath', 'sonarr/remotepath'); close(); } }),
    }));
  };
  return line(null, 'Folder differences', 'Only needed when a downloader runs on another computer', small('Add', { f: () => edit() }), { last: !l.length }) + l.map((x, i) => line(null, `${x.m.remotePath} is ${x.m.localPath}`, x.m.host, small('Edit', { f: () => edit(x) }), { last: i === l.length - 1 })).join('');
}

// ======== indexers
const cap = (s) => (s || '').replace(/^./, (x) => x.toUpperCase());
const PRIV = { public: 'Public', semiPrivate: 'Semi-private', private: 'Private' };
const kindOf = (x) => [cap(x.protocol), PRIV[x.privacy]].filter(Boolean).join(' · ');
function usedFor(x) {
  const ids = []; const walk = (l) => (l || []).forEach((c) => { ids.push(c.id); walk(c.subCategories); }); walk(x.capabilities && x.capabilities.categories);
  const m = ids.some((i) => i >= 2000 && i < 3000), s = ids.some((i) => i >= 5000 && i < 6000);
  return m && s ? 'Movies and shows' : m ? 'Movies' : s ? 'Shows' : ids.length ? 'Other' : 'Movies and shows';
}
export const until = (d) => { const x = new Date(d); return `${DAYS[x.getDay()]} ${clock(x)}`; };
export const failing = () => { const s = can('admin') && linked('prowlarr') ? use('prowlarr', 'indexerstatus', null, 120000).data : null; return (s || []).filter((x) => x.disabledTill && Date.parse(x.disabledTill) > Date.now()); };
async function testIndexers() {
  const r = await arrs.prowlarr.post('indexer/testall', undefined, null, { timeout: 180000 }).catch((e) => { if (Array.isArray(e.body)) return e.body; throw e; });
  (r || []).forEach((x) => { const why = ((x.validationFailures || []).find((v) => v.errorMessage) || {}).errorMessage; tested.ix[x.id] = { ok: x.isValid !== false && !why, why }; });
  await stale('prowlarr/indexerstatus');
  const bad = (r || []).filter((x) => !tested.ix[x.id].ok).length;
  toast(bad ? `${bad} of ${r.length} failed` : r && r.length ? (r.length === 1 ? 'It passed' : `All ${r.length} passed`) : 'There are no indexers to test');
}
export function addIndexer() {
  let q = '', kind = 'All';
  const sch = use('prowlarr', 'indexer/schema', null, 36e5);
  const fits = (x) => kind === 'All' || cap(x.protocol) === kind || PRIV[x.privacy] === kind;
  dialog(() => {
    const all = sch.data || [], words = q.toLowerCase().split(/\s+/).filter(Boolean);
    const generic = (x) => /^generic|newznab|torznab/i.test(x.name) && /^(newznab|torznab)$/i.test(x.implementation);
    const l = all.filter((x) => fits(x) && words.every((w) => (x.name + ' ' + plain(x.description)).toLowerCase().includes(w))).sort((a, b) => (generic(b) ? 1 : 0) - (generic(a) ? 1 : 0) || a.name.localeCompare(b.name));
    return {
      title: 'Add indexer', w: 620,
      body: `<label style="height: 44px; flex-shrink: 0; padding: 0 14px; border: 1px solid transparent; border-radius: 12px; background: var(--soft); color: var(--mut); ${flex} gap: 10px">${ic('search', 18)}<input data-first type="text" aria-label="Search by name" placeholder="Search by name" value="${esc(q)}"${on('i', (e, el) => { q = el.value; draw(); })} style="flex-grow: 1; min-width: 0; border: 0; outline: 0; background: none; color: var(--fg); font-size: 15px"></label><div style="${flex} gap: 8px; padding: 14px 0 8px">${['All', 'Usenet', 'Torrent', 'Public', 'Semi-private', 'Private'].map((k) => chip(k, kind === k, () => { kind = k; })).join('')}</div>`
        + `<div class="scroll" style="height: 340px">${waiting(sch) || (l.length ? l.slice(0, 120).map((x, i) => `<div data-key="s${esc(x.name + x.implementation)}">${line(null, generic(x) ? `${x.implementation}, any site` : x.name, [kindOf(x), generic(x) ? '' : langName(x.language)].filter(Boolean).join(' · '), outl('', 'Add', { s: 38, p: 18, f: () => { close(); editIndexer({ ...clone(x), enable: true, name: generic(x) ? '' : x.name }); } }), { last: i === Math.min(l.length, 120) - 1 })}</div>`).join('') : para('Nothing with that name.', 'margin: 16px 0'))}</div>`,
      foot: t(sch.data ? `${l.length.toLocaleString('en-US')} to choose from` : '', 14, 500, 'var(--mut)') + grow + cancel('Close'),
    };
  });
}
const langName = (l) => { if (!l) return ''; try { return new Intl.DisplayNames(['en'], { type: 'language' }).of(l.split('-')[0]); } catch (e) { return l; } };
export function editIndexer(ix) {
  const m = clone(ix), pr = use('prowlarr', 'appprofile'), dc = use('prowlarr', 'downloadclient');
  let adv = false, msg = '', bad = false;
  const tags = tagNames('prowlarr', m.tags);
  if (!m.id && !m.appProfileId) m.appProfileId = ((pr.data || [])[0] || {}).id || 1;
  const save = async (force) => {
    if (!m.name.trim()) { msg = 'Give it a name.'; return; }
    if (!(m.priority >= 1 && m.priority <= 50)) { msg = 'Priority must be a number from 1 to 50.'; return; }
    try { await saveProvider('prowlarr', 'indexer', { ...m, tags: await tagIds('prowlarr', tags) }, force); } catch (e) { msg = e.message; bad = mild(e); return; }
    if (m.id) delete tested.ix[m.id];
    await stale('prowlarr/indexer');
    close(); toast(`Saved ${m.name}`);
  };
  dialog(() => {
    const profs = (pr.data || []).map((x) => [x.id, x.name]), cl = [[0, 'Prowlarr’s default'], ...(dc.data || []).filter((x) => x.protocol === m.protocol).map((x) => [x.id, x.name])];
    return {
      title: m.id ? 'Edit indexer' : 'Add ' + (m.name || m.implementationName), sub: kindOf(m), w: 600,
      body: cols(2, inp('Name', m.name, (v) => { m.name = v; }) + inp('Priority', m.priority, (v) => { m.priority = v; }, { num: true, help: 'Lower wins when two have the same release' })) + gap(6)
        + fieldsForm(m, 'prowlarr', 'indexer', { advanced: false }) + gap(6)
        + cols(2, pick('Sync profile', m.appProfileId, profs, (v) => { m.appProfileId = v; }) + pick('Download client', m.downloadClientId || 0, cl, (v) => { m.downloadClientId = v; })) + gap(6)
        + line(null, 'Enabled', '', sw(m.enable, 'Enabled', (v) => { m.enable = v; }), { min: 52 })
        + (m.supportsRedirect ? line(null, 'Redirect', 'Send grabs straight to the site instead of through Prowlarr', sw(m.redirect, 'Redirect', (v) => { m.redirect = v; })) : '')
        + `<div style="padding-top: 8px">${more(adv ? 'Hide advanced settings' : 'Show advanced settings', adv, () => { adv = !adv; })}</div>`
        + (adv ? tagPick('Tags', ['prowlarr'], tags, () => {}, 'Link it to a proxy such as FlareSolverr, or limit which apps get it') + gap(6) + fieldsForm(m, 'prowlarr', 'indexer', { advanced: true }) : '')
        + (msg ? para(msg, 'margin: 10px 0 0; font-weight: 600', 'var(--acc)') : ''),
      foot: (m.id ? outl(ic('trash', 18), 'Remove', { f: async () => { if (!await ask(`Remove ${m.name}?`, 'Prowlarr deletes it, and the next sync removes it from Radarr and Sonarr too.', 'Remove')) return; await arrs.prowlarr.del('indexer/' + m.id); await stale('prowlarr/indexer'); close(); toast(`Removed ${m.name}`); } }) : '') + grow + (bad ? anyway(() => save(true)) : cancel()) + primary('', 'Test and save', { f: () => save(false) }),
    };
  });
}
function editProxy(x) {
  const m = clone(x), tags = tagNames('prowlarr', m.tags); let msg = '', bad = false;
  const save = async (force) => { try { await saveProvider('prowlarr', 'indexerproxy', { ...m, tags: await tagIds('prowlarr', tags) }, force); } catch (e) { msg = e.message; bad = mild(e); return; } await stale('prowlarr/indexerproxy'); close(); toast('Saved'); };
  dialog(() => ({
    title: m.id ? m.name : 'Add ' + m.implementationName, w: 560,
    body: cols(2, inp('Name', m.name, (v) => { m.name = v; }) + tagPick('For indexers tagged', ['prowlarr'], tags, () => {})) + gap(6) + fieldsForm(m, 'prowlarr', 'indexerproxy') + (msg ? para(msg, 'margin: 10px 0 0; font-weight: 600', 'var(--acc)') : ''),
    foot: (m.id ? outl(ic('trash', 18), 'Remove', { f: async () => { await arrs.prowlarr.del('indexerproxy/' + m.id); await stale('prowlarr/indexerproxy'); close(); } }) : '') + grow + (bad ? anyway(() => save(true)) : cancel()) + primary('', 'Test and save', { f: () => save(false) }),
  }));
}
export const indexers = {
  view() {
    const e = use('prowlarr', 'indexer'), stE = use('prowlarr', 'indexerstatus', null, 60000), px = use('prowlarr', 'indexerproxy'), hl = use('prowlarr', 'health', null, 60000).data || [];
    use('prowlarr', 'tag', null, 60000); use('prowlarr', 'appprofile', null, 60000); use('prowlarr', 'downloadclient', null, 60000);
    const paused = {}; (stE.data || []).forEach((s) => { if (s.disabledTill && Date.parse(s.disabledTill) > Date.now()) paused[s.indexerId] = s.disabledTill; });
    const list = [...(e.data || [])].sort((a, b) => (b.enable ? 1 : 0) - (a.enable ? 1 : 0) || a.priority - b.priority || a.name.localeCompare(b.name)), np = list.filter((x) => paused[x.id] && x.enable).length;
    const addProxy = (ev, el) => arrs.prowlarr.get('indexerproxy/schema').then((l) => menu(el, 240, () => rows(l.map((x) => [null, x.implementationName, () => editProxy({ ...x, name: x.implementationName })])), { align: 'right' }));
    return head('Indexers', `${plural(list.length, 'indexer')}${np ? ` · ${np} failing` : ''}. Prowlarr looks after them and hands them to Radarr and Sonarr.`, refreshB('Sync apps', async () => { await arrs.prowlarr.post('command', { name: 'ApplicationIndexerSync' }); toast('Sync started'); }) + outl('', 'Test all', { s: 40, p: 16, f: testIndexers }) + primary(ic('plus', 18), 'Add indexer', { s: 40, p: 18, f: addIndexer }))
      + (waiting(e) || (list.length ? table('minmax(0, 1.5fr) 80px minmax(0, 1fr) minmax(0, 1.6fr) 60px 80px', ['Name', '^Priority', 'Used for', 'Last test', 'On', ''].map((s) => (s[0] === '^' ? [s.slice(1), true] : s)), list.map((x) => {
        const r = tested.ix[x.id], bad = x.enable && (paused[x.id] || (r && !r.ok)), s = !x.enable ? 'Off' : paused[x.id] ? `Paused after errors until ${until(paused[x.id])}` : r ? (r.ok ? 'Passed' : r.why || 'Failed') : 'No errors';
        const row = [[two(x.name, kindOf(x))], x.priority, usedFor(x), [`<span title="${esc(s)}" style="font-size: 14px; line-height: 19px; font-weight: ${bad ? 600 : 500}; color: ${bad ? 'var(--acc)' : 'var(--sub)'}; overflow: hidden; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical">${esc(s)}</span>`], [sw(x.enable, x.name, async (v) => { await arrs.prowlarr.put('indexer/' + x.id, { ...x, enable: v }, { forceSave: true }); await stale('prowlarr/indexer'); })], [outl('', 'Edit', { s: 38, p: 16, f: () => editIndexer(x) })]];
        row.key = 'ix' + x.id; return row;
      }), { rh: 72, keep: 1 }) : para('No indexers yet. Add the sites Radarr and Sonarr should search.', 'margin: 14px 0')))
      + sep('FlareSolverr and proxies', small('Add', { f: addProxy })) + (waiting(px) || (px.data.length ? px.data.map((x, i) => { const bad = hl.find((h) => /proxy/i.test(h.source || '') && (h.message || '').includes(x.name)); return line(null, x.name, x.tags.length ? `Used by indexers with the tag ${tagNames('prowlarr', x.tags).map((n) => `"${n}"`).join(', ')}` : 'Not used until it has a tag', status(bad ? 'Not connected' : 'Connected', bad) + small('Edit', { f: () => editProxy(x) }), { last: i === px.data.length - 1 }); }).join('') : para('Only needed for sites that check for a browser first.', 'margin: 6px 0 0', 'var(--mut)')));
  },
};

// ======== people and devices
const ROLES = [['admin', 'Can change settings'], ['add', 'Can watch and add titles'], ['watch', 'Can watch only']];
const roleOf = (u, roles) => (u.Policy.IsAdministrator ? 'admin' : roles[u.Id] || 'add');
function person(u, roles, libs) {
  const d = u ? { name: u.Name, role: roleOf(u, roles), all: u.Policy.EnableAllFolders, libs: [...(u.Policy.EnabledFolders || [])], off: u.Policy.IsDisabled, pw: '' } : { name: '', role: 'add', all: true, libs: [], off: false, pw: '' };
  const me = u && u.Id === S.me.userId;
  dialog(() => ({
    title: u ? u.Name : 'Add person', w: 520,
    body: cols(1, (u ? '' : inp('Name', d.name, (v) => { d.name = v; })) + inp(u ? 'New password' : 'Password', d.pw, (v) => { d.pw = v; }, { pw: true, help: u ? 'Leave empty to keep the present one.' : 'They sign in with this here, on phones and TVs, and in Jellyfin.' }) + pick('What they can do', d.role, ROLES, (v) => { d.role = v; }, { dis: me, help: me ? 'You can’t change your own.' : '' })) + gap(8)
      + (d.role === 'admin' ? '' : line(null, 'All libraries', '', sw(d.all, 'All libraries', (v) => { d.all = v; if (!v && !d.libs.length) d.libs = libs.map((x) => x.ItemId); }), { min: 52 }) + (d.all ? '' : libs.map((x) => line(null, x.Name, '', sw(d.libs.includes(x.ItemId), x.Name, (v) => { d.libs = v ? [...d.libs, x.ItemId] : d.libs.filter((i) => i !== x.ItemId); }), { min: 48 })).join('')))
      + (u && !me ? line(null, 'Can sign in', '', sw(!d.off, 'Can sign in', (v) => { d.off = !v; }), { min: 52, last: 1 }) : ''),
    foot: (u && !me ? outl(ic('trash', 18), 'Remove', { f: async () => { if (!await ask(`Remove ${u.Name}?`, 'Their watched marks and resume points are deleted too. This can’t be undone.', 'Remove')) return; await jf.del('Users/' + u.Id); await own.put('roles/' + u.Id, { role: '', signOut: true }); await stale('jellyfin/Users', 'plundarr/roles', 'plundarr/sessions'); close(); } }) : '') + grow + cancel() + primary('', u ? 'Save' : 'Add', { f: async () => {
      if (!u && !d.name.trim()) throw new Error('Give them a name.');
      const x = u || await jf.post('Users/New', { Name: d.name.trim(), Password: d.pw || undefined });
      if (u && d.pw) await jf.post('Users/Password', { NewPw: d.pw }, { userId: u.Id });
      if (!me) await jf.post(`Users/${x.Id}/Policy`, { ...x.Policy, IsAdministrator: d.role === 'admin', EnableAllFolders: d.role === 'admin' || d.all, EnabledFolders: d.all ? [] : d.libs, IsDisabled: d.off });
      if (!me) await own.put('roles/' + x.Id, { role: d.role === 'admin' ? '' : d.role, signOut: d.off });
      await stale('jellyfin/Users', 'plundarr/roles', 'plundarr/sessions');
      close(); toast(u ? 'Saved' : `Added ${d.name.trim()}`);
    } }),
  }));
}
export function addDevice() {
  const d = { name: 'New phone or TV', code: '', err: '' };
  let gone = false;
  const make = async () => { const name = d.name.trim(); if (!name) { d.code = ''; draw(); return; } try { const r = await own.post('devices/code', { name }); d.code = r.code; d.mark = r.certificate; d.err = ''; d.at = Date.now(); } catch (e) { d.err = e.message; } draw(); }, soon = debounce(make, 700);
  make();
  const t0 = setInterval(async () => {
    if (gone || !d.code || document.hidden) return;
    const s = await own.get('devices/code/' + d.code).catch(() => null);
    if (gone || !s) return;
    if (s.used) { close(); stale('plundarr/devices'); toast(`${d.name.trim()} is connected`); } else if (s.gone) make();
  }, 2500);
  dialog(() => ({
    title: 'Add a device', w: 660,
    body: inp('Name', d.name, (v) => { d.name = v; soon(); }) + `<div style="display: flex; gap: 28px; padding: 22px 0 6px">${d.code ? qr(`plundarr://server?u=${encodeURIComponent(location.origin)}&c=${d.code}${d.mark ? '&f=' + d.mark : ''}`) : `<span style="width: 220px; height: 220px; flex-shrink: 0; border-radius: 14px; background: var(--soft); ${flex} justify-content: center; text-align: center">${t(d.err || 'Making a code', 14, 500, 'var(--mut)', 'white-space: normal; padding: 0 14px')}</span>`}<ol style="margin: 0; padding: 0 0 0 20px; font-size: 15px; line-height: 23px; color: var(--sub); display: flex; flex-direction: column; gap: 10px"><li>Open Plundarr on the phone.</li><li>Choose Plundarr Server and scan this code.</li><li>Sign in once. Radarr, Sonarr, Jellyfin and Prowlarr are filled in for you.</li><li>For a TV, choose Copy from another device on the TV, then scan its code with a phone that already has Plundarr.</li></ol></div>`
      + para(/^(localhost|127\.)/.test(location.hostname) ? 'This page is open on the server itself, so the code would only work there. Open Plundarr by its network address first.' : 'The code works once and stops after 10 minutes.', 'margin: 12px 0 0', 'var(--mut)'),
    foot: outl(ic('download', 18), 'Download setup file', { f: async () => { const r = await own.post('devices', { name: d.name.trim() || 'New device' }); saveFile(new Blob([JSON.stringify(r.file, null, 2)], { type: 'application/json' }), `plundarr-${r.name.toLowerCase().replace(/[^a-z0-9]+/g, '-')}.json`); stale('plundarr/devices'); toast('Open the file on the device with Restore from backup'); } }) + grow + primary('', 'Done', { f: () => close() }),
  }), { closed: () => { gone = true; clearInterval(t0); stale('plundarr/devices'); } });
}
export function saveFile(blob, name) { const a = document.createElement('a'); a.href = URL.createObjectURL(blob); a.download = name; document.body.append(a); a.click(); a.remove(); setTimeout(() => URL.revokeObjectURL(a.href), 60000); }
let QR = null;
export function qr(text, size = 220) {
  if (!QR) { QR = 1; const s = document.createElement('script'); s.src = '/js/vendor/qrcode.js'; s.onload = () => { QR = window.qrcode; draw(); }; document.head.append(s); }
  if (typeof QR !== 'function') return `<span style="width: ${size}px; height: ${size}px; flex-shrink: 0; border-radius: 14px; background: #FFFFFF"></span>`;
  const q = QR(0, 'M'); q.addData(text); q.make();
  const n = q.getModuleCount(); let p = '';
  for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) if (q.isDark(y, x)) p += `M${x} ${y}h1v1h-1z`;
  return `<svg role="img" aria-label="Code to scan" width="${size}" height="${size}" viewBox="-2 -2 ${n + 4} ${n + 4}" style="border-radius: 14px; background: #FFFFFF; flex-shrink: 0" shape-rendering="crispEdges"><path d="${p}" fill="#0B0B10"/></svg>`;
}
let all = false;
export const devices = {
  close() { all = false; },
  view() {
    const u = use('jellyfin', 'Users'), r = use('plundarr', 'roles'), l = use('jellyfin', 'Library/VirtualFolders', null, 60000).data || [], d = use('plundarr', 'devices'), b = use('plundarr', 'sessions');
    const people = [...(u.data || [])].sort((a, c) => (c.Id === S.me.userId) - (a.Id === S.me.userId) || c.Policy.IsAdministrator - a.Policy.IsAdministrator || a.Name.localeCompare(c.Name)), browsers = [...(b.data || [])].sort((a, c) => c.current - a.current || (a.lastSeen < c.lastSeen ? 1 : -1));
    const isTv = (n) => /\btv\b|television|chromecast|shield|fire ?stick|samsung|living|bedroom/i.test(n);
    return head('People and devices', 'Everyone signs in with one account, here and in Jellyfin.', primary(ic('plus', 18), 'Add person', { s: 40, p: 18, f: () => person(null, r.data || {}, l) }))
      + (waiting(u, r) || people.map((x, i) => line('user', x.Name, x.Policy.IsDisabled ? 'Can’t sign in' : ROLES.find((y) => y[0] === roleOf(x, r.data))[1], outl('', 'Edit', { s: 40, p: 18, f: () => person(x, r.data, l) }), { last: i === people.length - 1 })).join(''))
      + sep('Phones and TVs', primary(ic('plus', 18), 'Add a device', { s: 40, p: 18, f: addDevice })) + para('Each device gets its own key, so you can remove one without touching the others.')
      + (waiting(d) || d.data.map((x) => line(isTv(x.name) ? 'tv' : 'phone', x.name, x.lastSeen ? `Last used ${low(when(x.lastSeen))}` : 'Not used yet', outl('', 'Remove', { s: 40, p: 18, f: async () => { if (!await ask(`Remove ${x.name}?`, 'It stops working with this server until you add it again.', 'Remove')) return; await own.del('devices/' + x.id); await stale('plundarr/devices'); } }))).join(''))
      + sep('Browsers', browsers.length > 2 ? outl('', 'Sign out the others', { s: 40, p: 18, f: async () => { if (!await ask('Sign out every other browser?', 'People using them have to sign in again.', 'Sign out')) return; for (const x of browsers) if (!x.current) await own.del('sessions/' + x.id); await stale('plundarr/sessions'); } }) : '') + (waiting(b) || browsers.slice(0, all ? 999 : 5).map((x, i, l) => line('screen', x.current ? 'This browser' : x.agent || 'Browser', x.current ? x.agent : `${x.user} · last used ${low(when(x.lastSeen))}`, x.current ? t('Signed in now', 14, 600, 'var(--mut)') : outl('', 'Sign out', { s: 40, p: 18, f: async () => { await own.del('sessions/' + x.id); await stale('plundarr/sessions'); } }), { last: i === l.length - 1 })).join('') + (browsers.length > 5 && !all ? `<div style="padding-top: 6px">${linkb(`Show all ${browsers.length}`, { f: () => { all = true; } })}</div>` : ''));
  },
};
const low = (s) => s.replace(/^(Today|Yesterday)/, (x) => x.toLowerCase());
