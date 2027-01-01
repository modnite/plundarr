// Settings, Connections: the servers behind Plundarr, downloaders, indexers, and people with their phones and TVs.
import { esc, draw, toast, close, when, debounce, DAYS, clock } from './ui.js';
import { flex, t, B, sw, primary, outl, inp, pick, cols, line, status, table, dialog, cancel, ask, menu, rows, mrow, seg, step, findBox, bb, ic, face, two, go, empty } from './kit.js';
import { arrs, own, jf, use, need, stale, NAMES } from './api.js';
import { S, linked, can } from './data.js';
import { head, sep, para, bad, gap, more, cho, goLine, both, forWhat, clone, waiting, changes, DIFFER, valueOf, fieldOf, fieldInput, fieldsForm, hasFields, saveProvider, mild, HIDDEN, plain, tagNames, tagIds, tagPick, browse } from './set-kit.js';

const anyway = (f) => outl('', 'Save anyway', { f });
/** Test, or save: what a server or downloader said last. */
const said = (st, ok) => (st ? `<div style="min-height: 24px; margin-top: 14px">${status(st.ok ? ok : st.error || st.why || 'It didn’t answer', !st.ok)}</div>` : '');

// ======== servers
const SERVERS = [['radarr', 'film', 'Movies'], ['sonarr', 'tv', 'Shows'], ['jellyfin', 'play', 'Watching'], ['prowlarr', 'servers', 'Indexers']];
export const PORT = { radarr: 7878, sonarr: 8989, prowlarr: 9696, jellyfin: 8096 };
const vers = (v) => String(v || '').split('.').slice(0, 2).join('.');
async function editServer(id) {
  const name = NAMES[id], saved = (await need('plundarr', 'engines'))[id] || {};
  const d = { host: saved.host || '', port: saved.port || PORT[id], https: !!saved.https, urlBase: saved.urlBase || '', key: '', off: !!saved.off };
  const word = SERVERS.find((x) => x[0] === id)[2];
  let st = null;
  const send = () => ({ host: d.host, port: Number(d.port) || 0, https: d.https, urlBase: d.urlBase, key: d.key, off: d.off });
  const test = async () => { st = await own.post(`engines/${id}/test`, { ...send(), off: false }); };
  if (saved.host && !saved.off) test().catch(() => {}).then(draw);
  dialog(() => ({
    title: word, w: 500,
    body: cols('minmax(0, 1fr) 120px', inp('Address', d.host, (v) => { d.host = v; }, { ph: id }) + inp('Port', d.port, (v) => { d.port = v; }, { num: true })) + gap(12)
      + cols(1, (id === 'jellyfin' ? '' : inp('API key', d.key, (v) => { d.key = v; }, { pw: true, ph: saved.saved ? 'Saved on the server' : '', help: `In ${name}, under Settings, General.${saved.saved ? ' Leave it as it is to keep it.' : ''}` })) + inp('URL base', d.urlBase, (v) => { d.urlBase = v; }, { ph: 'Empty', help: 'Leave empty unless you set one.' })) + gap(10)
      + line(null, 'Use HTTPS', '', sw(d.https, 'Use HTTPS', (v) => { d.https = v; })) + (saved.host || d.off ? line(null, `Use ${name}`, '', sw(!d.off, `Use ${name}`, (v) => { d.off = !v; })) : '') + said(st, `${name} answered`),
    foot: primary('check', 'Save', { f: async () => {
      const r = await own.put('engines/' + id, send());
      S.me = await own.get('me');
      await stale('plundarr/', id + '/');
      close();
      toast(r.ok || d.off ? 'Saved' : `Saved, but ${name} didn’t answer: ${r.error}`);
    } }) + outl('refresh', 'Test', { f: test }) + cancel(),
  }));
}
/** The key for movie details. The server never gives it back, so the field stays empty. */
async function filmKey() {
  const had = (await need('plundarr', 'tmdb')).set;
  let key = '';
  const save = async (k, word) => { await own.put('tmdb', { key: k }); await stale('plundarr/tmdb'); close(); toast(word); };
  dialog(() => ({
    title: 'Movie details', w: 500,
    body: para('With a key from TMDB, you can find and add movies even when Radarr is down.') + gap(12)
      + inp('TMDB API key', key, (v) => { key = v; }, { pw: true, ph: had ? 'Saved on the server' : '', help: 'Free for personal use. Make an account at themoviedb.org, then look under Settings, API.' }),
    foot: primary('check', 'Save', { f: async () => { if (!key.trim()) { toast(had ? 'Type a new key, or close this' : 'Type the key first'); return; } await save(key.trim(), 'Saved. TMDB accepts the key'); } })
      + (had ? outl('', 'Remove', { f: () => save('', 'Key removed') }) : '') + cancel(),
  }));
}
/** Which apps Prowlarr hands its indexers to. */
function apps() {
  const LEVEL = [['fullSync', 'Add, change and remove'], ['addOnly', 'Add and remove only'], ['disabled', 'Off']];
  dialog(() => { const a = use('prowlarr', 'applications'); return { title: 'Apps that get the indexers', w: 560, body: waiting(a) || a.data.map((x) => cho(null, x.name, valueOf(x, 'baseUrl') || '', x.syncLevel, LEVEL, async (v) => { await arrs.prowlarr.put('applications/' + x.id, { ...x, syncLevel: v }); await stale('prowlarr/applications'); })).join('') || para('Prowlarr has no apps yet.'), foot: primary('', 'Close', { f: () => close() }) }; });
}
/** The profiles that say how each indexer may be used. */
function profiles() {
  dialog(() => { const pr = use('prowlarr', 'appprofile'); return { title: 'Sync profiles', w: 520, sub: 'Which searches each app may use.', body: waiting(pr) || pr.data.map((x) => goLine(x.name, ['enableRss', 'enableAutomaticSearch', 'enableInteractiveSearch'].map((k, i) => (x[k] ? ['New releases', 'Automatic search', 'Choosing yourself'][i] : '')).filter(Boolean).join(', ') || 'Not used', () => editProfile(x))).join(''), foot: primary('plus', 'New profile', { f: () => editProfile({ name: '', enableRss: true, enableAutomaticSearch: true, enableInteractiveSearch: true, minimumSeeders: 1 }) }) + cancel('Close') }; });
}
function editProfile(x) {
  const p = clone(x), after = async () => { await stale('prowlarr/appprofile'); close(); };
  dialog(() => ({
    title: p.id ? 'Sync profile' : 'New sync profile', w: 500,
    body: inp('Name', p.name, (v) => { p.name = v; }) + gap(10) + [['enableRss', 'Look for new releases'], ['enableAutomaticSearch', 'Automatic search'], ['enableInteractiveSearch', 'Choosing a release yourself']].map(([k, n]) => line(null, n, '', sw(p[k], n, (v) => { p[k] = v; }))).join('')
      + line(null, 'Fewest seeders', '', step(String(p.minimumSeeders || 0), p.minimumSeeders > 0 ? () => { p.minimumSeeders--; } : null, () => { p.minimumSeeders = (p.minimumSeeders || 0) + 1; }, { l: 'Fewest seeders' })),
    foot: primary('check', 'Save', { f: async () => { if (p.id) await arrs.prowlarr.put('appprofile/' + p.id, p); else await arrs.prowlarr.post('appprofile', p); await after(); } }) + (p.id ? outl('trash', 'Remove', { f: async () => { await arrs.prowlarr.del('appprofile/' + p.id); await after(); } }) : '') + cancel(),
  }));
}
const HW = [['none', 'Off', 'Uses the processor'], ['qsv', 'Intel Quick Sync'], ['nvenc', 'NVIDIA'], ['amf', 'AMD'], ['vaapi', 'VAAPI', 'Intel and AMD on Linux'], ['videotoolbox', 'Apple'], ['rkmpp', 'Rockchip'], ['v4l2m2m', 'V4L2', 'Small computers such as a Raspberry Pi']];
function hardware(now) {
  let v = String(now.HardwareAccelerationType || 'none').toLowerCase();
  dialog(() => ({
    title: 'Hardware video conversion', w: 500,
    body: `<div style="margin: 0 -14px">${HW.map(([k, n, sub]) => mrow(null, n, '', { sub, h2: sub ? 60 : 48, on: k === v, f: () => { v = k; }, a: ` role="radio" aria-checked="${k === v}"` })).join('')}</div>`,
    foot: primary('check', 'Save', { f: async () => { await jf.post('System/Configuration/encoding', { ...now, HardwareAccelerationType: v, EnableHardwareEncoding: v !== 'none' }); await stale('jellyfin/System/Configuration/encoding'); close(); toast('Saved'); } }) + cancel(),
  }));
}
export const servers = {
  view() {
    use('plundarr', 'engines');
    const tm = use('plundarr', 'tmdb', null, 60000);
    const e = use('plundarr', 'status', null, 60000), list = e.data ? e.data.servers : [];
    const jfUp = (list.find((x) => x.id === 'jellyfin') || {}).ok, lib = jfUp ? use('jellyfin', 'Library/VirtualFolders', null, 60000) : {}, enc = jfUp ? use('jellyfin', 'System/Configuration/encoding', null, 60000) : {}, libs = (lib.data || []).filter((x) => ['movies', 'tvshows', undefined].includes(x.CollectionType)), hw = enc.data && String(enc.data.HardwareAccelerationType || 'none').toLowerCase();
    const scan = async (x) => { await jf.post(`Items/${x.ItemId}/Refresh`, undefined, { Recursive: true, ImageRefreshMode: 'Default', MetadataRefreshMode: 'Default', ReplaceAllImages: false, ReplaceAllMetadata: false }); toast(`Jellyfin is scanning ${x.Name}`); };
    return head('Servers', 'You set them up here and never need to open their own pages.', bb('check', 'Test all', { f: async () => { await stale('plundarr/status'); const no = (use('plundarr', 'status').data || { servers: [] }).servers.filter((x) => !x.ok && !x.off); toast(no.length ? `${no.map((x) => x.name).join(' and ')} didn’t answer` : 'All servers answered'); } }))
      + (waiting(e) || SERVERS.map(([id, g, s]) => {
        const x = list.find((y) => y.id === id) || {}, no = !x.off && !x.ok;
        return line(g, s, `${NAMES[id]} · ${x.off ? 'Not used' : x.ok ? 'Connected' : x.error || 'Not connected'}`, '', { f: () => editServer(id), sc: no ? 'var(--bad)' : '', min: 66, a: x.version ? ` title="${esc(NAMES[id])} ${esc(vers(x.version))}"` : '' });
      }).join(''))
      + (tm.data && linked('radarr') ? line('info', 'Movie details', `TMDB · ${tm.data.set ? 'Connected' : 'No key yet'}`, '', tm.data.fixed ? { min: 66 } : { f: filmKey, min: 66 }) : '')
      + (jfUp ? sep('Jellyfin libraries') + (waiting(lib) || libs.map((x) => { const live = x.LibraryOptions && x.LibraryOptions.EnableRealtimeMonitor; return line(null, x.Name, live ? `Updates when ${x.CollectionType === 'tvshows' ? 'an episode' : 'a movie'} is added` : 'Updates with the daily scan', bb('refresh', 'Scan now', { l: `Scan ${x.Name} now`, tip: (x.Locations || []).join(', '), f: () => scan(x) })); }).join(''))
        + (enc.data ? line(null, 'Hardware video conversion', 'Uses the graphics chip when a browser cannot play the original', '', { v: (HW.find((x) => x[0] === hw) || [0, hw])[1], f: () => hardware(enc.data) }) : '') : '');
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
export async function testClients(tell) {
  const l = {};
  await Promise.all(both().map(async (s) => { const r = await arrs[s].post('downloadclient/testall', undefined, null, { timeout: 90000 }).catch((e) => (Array.isArray(e.body) ? e.body : [])); (r || []).forEach((x) => { l[s + x.id] = { ok: x.isValid !== false, why: ((x.validationFailures || [])[0] || {}).errorMessage }; }); }));
  tested.clients = l; tested.at = Date.now();
  if (tell) { const bad = Object.values(l).filter((x) => !x.ok).length; toast(bad ? 'A downloader didn’t pass its test' : 'All downloaders passed'); }
  draw();
}
export function addDownloader() {
  const a = both()[0], sch = use(a, 'downloadclient/schema', null, 6e5);
  dialog(() => ({
    title: 'Add a downloader', w: 560,
    body: waiting(sch) || cols(2, ['usenet', 'torrent'].map((p) => `<div style="min-width: 0"><div style="font-size: 15px; font-weight: 500; color: var(--lt); margin-bottom: 4px">${p === 'usenet' ? 'Usenet' : 'Torrents'}</div>${sch.data.filter((x) => x.protocol === p).sort((x, y) => rank(x) - rank(y) || x.implementationName.localeCompare(y.implementationName)).map((x) => goLine(x.implementationName, '', async () => { const m = await freshClient(x.implementation); close(); editDownloader(m, x.implementationName); })).join('')}</div>`).join(''), 'gap: 0 40px'),
    foot: cancel('Close'),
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
  let onFor = [...x.on], adv = false, st = x.fresh ? null : resultOf(x), bad2 = false;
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
    try { for (const [s, m] of wanted) at[s] = { ...m, id: (await saveProvider(s, 'downloadclient', m, force) || m).id || m.id }; } catch (e) { st = { ok: false, why: e.message }; bad2 = mild(e); draw(); return; }
    for (const s of x.on) if (!onFor.includes(s) && at[s].id) await arrs[s].del('downloadclient/' + at[s].id);
    await stale(...both().map((s) => s + '/downloadclient'));
    close(); toast('Saved'); testClients();
  };
  dialog(() => {
    const cats = onFor.map((s) => [s, catOf(s)]).filter((y) => y[1]);
    return {
      title: x.fresh ? title : c.name, w: 560,
      body: (h ? cols('minmax(0, 1fr) 120px', fieldInput(h, { label: 'Address', help: '', ph: c.implementationName.toLowerCase() }) + (p ? fieldInput(p, { help: '' }) : '')) + gap(12) : '')
        + cols(rest.length === 1 ? 1 : 2, rest.map((f) => fieldInput(f, { help: /folder/i.test(f.name) ? undefined : '', ph: /username/i.test(f.name) ? `Your ${c.implementationName} username` : '' })).join('')) + gap(12)
        + cols(2, cats.map(([s, f]) => fieldInput(f, { label: s === 'radarr' ? 'Category for movies' : 'Category for shows', help: '' })).join('')) + gap(12)
        + cols('minmax(0, 1fr) 120px', (both().length > 1 ? pick('Used for', onFor.length > 1 ? 'both' : onFor[0], [['both', 'Movies and shows'], ['radarr', 'Movies'], ['sonarr', 'Shows']], (v) => { onFor = v === 'both' ? both() : [v]; }) : inp('Name', c.name, (v) => { c.name = v; })) + inp('Order', c.priority, (v) => { c.priority = v; }, { num: true })) + gap(8)
        + line(null, 'Use it', '', sw(c.enable, 'Use it', (v) => { c.enable = v; })) + more('Advanced settings', adv, () => { adv = !adv; })
        + (adv ? (ssl ? line(null, 'Use HTTPS', '', sw(ssl.value === true, 'Use HTTPS', (v) => { ssl.value = v; })) : '') + cols(2, (both().length > 1 ? inp('Name', c.name, (v) => { c.name = v; }) : '') + tagPick('Only for these tags', both(), tags, () => {}, 'Everything')) + gap(6) + fieldsForm(c, first, 'downloadclient', { skip }) : '') + said(st, `${c.implementationName} answered`),
      foot: primary('check', 'Test and save', { f: () => save(false) }) + (x.fresh ? '' : outl('trash', 'Remove', { f: async () => { if (!await ask(`Remove ${c.name}?`, 'Downloads already in it stay there. Radarr and Sonarr stop using it.', ['trash', 'Remove'], { keep: 'Keep it' })) return; for (const s of x.on) await arrs[s].del('downloadclient/' + x.at[s].id); await stale(...both().map((s) => s + '/downloadclient')); close(); toast(`Removed ${c.name}`); } })) + (bad2 ? anyway(() => save(true)) : cancel()),
    };
  });
}
export const resultOf = (x) => { if (!tested.clients) return null; const l = x.on.map((s) => tested.clients[s + x.at[s].id]).filter(Boolean); return l.find((y) => !y.ok) || l[0] || null; };
const cc = changes();
export const downloaders = {
  open() { if (!tested.clients || Date.now() - tested.at > 60000) testClients(); },
  view() {
    const e = both().map((s) => use(s, 'downloadclient')), cfg = both().map((s) => use(s, 'config/downloadclient', null, 60000)), maps = both().map((s) => use(s, 'remotepathmapping')), mine = use('plundarr', 'downloads', null, 60000);
    const list = mergeClients(), keep = async (f, v) => { cc.set('config/downloadclient', f, v); await cc.save(); }, all = list.length > 0 && list.every((x) => x.on.every((s) => x.at[s].removeCompletedDownloads));
    const setAll = async (x, o) => { for (const s of x.on) await arrs[s].put('downloadclient/' + x.at[s].id, { ...x.at[s], ...o }, { forceSave: true }); await stale(...x.on.map((s) => s + '/downloadclient')); };
    const doneW = 'config/downloadclient';
    return head('Downloaders', 'Add each one once. Movies and shows both use it.', bb('check', 'Test all', { f: () => testClients(true) }) + bb('plus', 'Add downloader', { f: addDownloader }))
      + (waiting(...e) || (list.length ? list.map((x) => {
        const on = x.on.some((s) => x.at[s].enable), r = resultOf(x), no = on && r && !r.ok;
        return `<div data-key="dc${x.on[0]}${x.c.id}">${line(ic(!on ? 'info' : no ? 'block' : 'check', 22, no ? 'color: var(--bad)' : '', '', 2), x.c.name, [x.c.protocol === 'usenet' ? 'Usenet' : 'Torrents', x.on.length < both().length ? forWhat(x.on) : '', !on ? 'Off' : !r ? 'Checking' : r.ok ? 'Connected' : r.why || 'Not connected'].filter(Boolean).join(' · '), '', { f: () => editDownloader(x), sc: no ? 'var(--bad)' : '', min: 66 })}</div>`;
      }).join('') : empty('No downloader yet', 'Add the one you already use, such as qBittorrent, SABnzbd or NZBGet.')))
      + sep('After a download') + (waiting(...cfg) || ((mine.data || {}).possible ? cho(null, 'Save downloads', mine.data.own ? 'Plundarr sends them and puts them in your library right away' : 'Radarr and Sonarr do it, which takes longer', !!mine.data.own, [[true, 'Plundarr', 'Fastest'], [false, 'Radarr and Sonarr', 'As before']], async (v) => { await own.put('downloads', { own: v }); await stale('plundarr/downloads'); }) : '')
        + line(null, 'Import finished downloads', cc.differs(doneW, 'enableCompletedDownloadHandling') ? DIFFER : 'Moves them into your library by itself', sw(cc.get(doneW, 'enableCompletedDownloadHandling'), 'Import finished downloads', (v) => keep('enableCompletedDownloadHandling', v)))
        + line(null, 'Remove finished downloads', 'Torrents go after they reach their seeding goal', sw(all, 'Remove finished downloads', async (v) => { for (const x of list) await setAll(x, { removeCompletedDownloads: v }); }, { dis: !list.length }))
        + cho(null, 'When a download fails', cc.differs(doneW, 'autoRedownloadFailed') ? DIFFER : cc.get(doneW, 'autoRedownloadFailed') ? 'Blocks the release and looks for another' : 'Blocks the release', !!cc.get(doneW, 'autoRedownloadFailed'), [[true, 'Search again', 'Blocks the release and looks for another'], [false, 'Only block it', 'You choose what happens next']], (v) => keep('autoRedownloadFailed', v))
        + folderMaps(maps));
  },
};
function folderMaps(maps) {
  const l = []; both().forEach((s, i) => (maps[i].data || []).forEach((m) => { const o = l.find((x) => x.m.host === m.host && x.m.remotePath === m.remotePath && x.m.localPath === m.localPath); if (o) o.at[s] = m.id; else l.push({ m, at: { [s]: m.id } }); }));
  const edit = (x) => {
    const m = x ? clone(x.m) : { host: valueOf((mergeClients()[0] || { c: {} }).c, 'host') || '', remotePath: '', localPath: '' };
    dialog(() => ({
      title: 'Folder difference', w: 500, sub: 'When a downloader names a folder differently, say here which folder it means.',
      body: cols(1, inp('Downloader’s address', m.host, (v) => { m.host = v; }) + inp('Folder as the downloader names it', m.remotePath, (v) => { m.remotePath = v; }, { ph: '/downloads/' }) + inp('The same folder in Radarr and Sonarr', m.localPath, (v) => { m.localPath = v; }, { ph: '/data/downloads/', r: bb('', 'Browse', { s: 40, x: 'background: none; margin-right: -12px', f: () => browse(both()[0], m.localPath || '/', 'Folder on the server', async (p) => { m.localPath = p.replace(/\/?$/, '/'); }) }) })),
      foot: primary('check', 'Save', { f: async () => { for (const s of x ? Object.keys(x.at) : both()) { const o = { host: m.host, remotePath: m.remotePath, localPath: m.localPath }; if (x) await arrs[s].put('remotepathmapping/' + x.at[s], { ...o, id: x.at[s] }); else await arrs[s].post('remotepathmapping', o); } await stale('radarr/remotepath', 'sonarr/remotepath'); close(); } }) + (x ? outl('trash', 'Remove', { f: async () => { for (const s of Object.keys(x.at)) await arrs[s].del('remotepathmapping/' + x.at[s]); await stale('radarr/remotepath', 'sonarr/remotepath'); close(); } }) : '') + cancel(),
    }));
  };
  return sep('Folder differences') + l.map((x) => goLine(`${x.m.remotePath} is ${x.m.localPath}`, x.m.host, () => edit(x))).join('') + line(null, 'Only needed when a downloader runs on another computer', '', bb('plus', 'Add', { l: 'Add a folder difference', f: () => edit() }), { z: 16 });
}

// ======== indexers
const cap = (s) => (s || '').replace(/^./, (x) => x.toUpperCase());
export const PRIV = { public: 'Public', semiPrivate: 'Semi-private', private: 'Private' };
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
  dialog(() => {
    const all = sch.data || [], words = q.toLowerCase().split(/\s+/).filter(Boolean), have = use('prowlarr', 'indexer').data || [];
    const generic = (x) => /^generic|newznab|torznab/i.test(x.name) && /^(newznab|torznab)$/i.test(x.implementation);
    const l = all.filter((x) => (kind === 'All' || cap(x.protocol) === kind) && words.every((w) => (x.name + ' ' + plain(x.description)).toLowerCase().includes(w))).sort((a, b) => (generic(b) ? 1 : 0) - (generic(a) ? 1 : 0) || a.name.localeCompare(b.name));
    return {
      title: 'Add an indexer', w: 560,
      body: findBox(q, (v) => { q = v; }, sch.data ? `Search ${all.length.toLocaleString('en-US')} sites` : 'Search by name', { x: 'margin-bottom: 14px' }) + seg([['All', 'All'], ['Usenet', 'Usenet'], ['Torrent', 'Torrents']], kind, (v) => { kind = v; }, { l: 'Kind', h: 38 })
        + `<div class="scroll" style="height: 340px; margin: 10px -14px 0">${waiting(sch) || (l.length ? l.slice(0, 120).map((x) => `<div data-key="s${esc(x.name + x.implementation)}">${mrow(null, generic(x) ? `${x.implementation}, any site` : x.name, go, { sub: [PRIV[x.privacy], x.protocol === 'usenet' && kind !== 'Usenet' ? 'Usenet' : '', generic(x) || /^en/i.test(x.language || 'en') ? '' : langName(x.language), have.some((y) => y.definitionName === x.definitionName && y.definitionName && !generic(x)) ? 'In your list' : ''].filter(Boolean).join(' · ') || 'Any site', f: () => { close(); editIndexer({ ...clone(x), enable: true, name: generic(x) ? '' : x.name }); } })}</div>`).join('') : t('Nothing with that name', 16, 400, 'var(--mut)', 'display: block; padding: 14px'))}</div>`,
      foot: cancel('Close'),
    };
  });
}
const langName = (l) => { if (!l) return ''; try { return new Intl.DisplayNames(['en'], { type: 'language' }).of(l.split('-')[0]); } catch (e) { return l; } };
export function editIndexer(ix) {
  const m = clone(ix), pr = use('prowlarr', 'appprofile'), dc = use('prowlarr', 'downloadclient');
  let adv = false, msg = '', bad2 = false;
  const tags = tagNames('prowlarr', m.tags);
  if (!m.id && !m.appProfileId) m.appProfileId = ((pr.data || [])[0] || {}).id || 1;
  const save = async (force) => {
    if (!m.name.trim()) { msg = 'Give it a name.'; return; }
    if (!(m.priority >= 1 && m.priority <= 50)) { msg = 'Priority must be a number from 1 to 50.'; return; }
    try { await saveProvider('prowlarr', 'indexer', { ...m, tags: await tagIds('prowlarr', tags) }, force); } catch (e) { msg = e.message; bad2 = mild(e); return; }
    if (m.id) delete tested.ix[m.id];
    await stale('prowlarr/indexer');
    close(); toast(`Saved ${m.name}`);
  };
  dialog(() => {
    const profs = (pr.data || []).map((x) => [x.id, x.name]), cl = [[0, 'Prowlarr’s default'], ...(dc.data || []).filter((x) => x.protocol === m.protocol).map((x) => [x.id, x.name])];
    return {
      title: m.name || m.implementationName, w: 580,
      body: line(null, 'Enabled', '', sw(m.enable, 'Enabled', (v) => { m.enable = v; }), { min: 46 }) + (m.supportsRedirect ? line(null, 'Send grabs straight to the site', '', sw(m.redirect, 'Send grabs straight to the site', (v) => { m.redirect = v; }), { min: 46 }) : '')
        + cols('minmax(0, 1fr) 120px', inp('Name', m.name, (v) => { m.name = v; }) + inp('Priority', m.priority, (v) => { m.priority = v; }, { num: true, help: 'Lower wins' })) + gap(4)
        + fieldsForm(m, 'prowlarr', 'indexer', { advanced: false }) + gap(4)
        + cols(2, pick('Sync profile', m.appProfileId, profs, (v) => { m.appProfileId = v; }) + pick('Download client', m.downloadClientId || 0, cl, (v) => { m.downloadClientId = v; })) + gap(12) + tagPick('Tags', ['prowlarr'], tags, () => {}, 'None') + gap(6)
        + (hasFields(m, true) ? more('Advanced settings', adv, () => { adv = !adv; }) + (adv ? fieldsForm(m, 'prowlarr', 'indexer', { advanced: true }) : '') : '') + bad(msg),
      foot: primary('check', 'Test and save', { f: () => save(false) }) + (m.id ? outl('trash', 'Remove', { f: async () => { if (!await ask(`Remove ${m.name}?`, 'Prowlarr deletes it, and the next sync removes it from Radarr and Sonarr too.', ['trash', 'Remove'], { keep: 'Keep it' })) return; await arrs.prowlarr.del('indexer/' + m.id); await stale('prowlarr/indexer'); close(); toast(`Removed ${m.name}`); } }) : '') + (bad2 ? anyway(() => save(true)) : cancel()),
    };
  });
}
function editProxy(x) {
  const m = clone(x), tags = tagNames('prowlarr', m.tags); let msg = '', bad2 = false;
  const save = async (force) => { try { await saveProvider('prowlarr', 'indexerproxy', { ...m, tags: await tagIds('prowlarr', tags) }, force); } catch (e) { msg = e.message; bad2 = mild(e); return; } await stale('prowlarr/indexerproxy'); close(); toast('Saved'); };
  dialog(() => ({
    title: m.name || m.implementationName, w: 500,
    body: inp('Name', m.name, (v) => { m.name = v; }) + gap(6) + fieldsForm(m, 'prowlarr', 'indexerproxy') + gap(6) + tagPick('Tag', ['prowlarr'], tags, () => {}, 'Indexers with this tag go through it') + bad(msg),
    foot: primary('check', 'Test and save', { f: () => save(false) }) + (m.id ? outl('trash', 'Remove', { f: async () => { await arrs.prowlarr.del('indexerproxy/' + m.id); await stale('prowlarr/indexerproxy'); close(); } }) : '') + (bad2 ? anyway(() => save(true)) : cancel()),
  }));
}
export const indexers = {
  view() {
    const e = use('prowlarr', 'indexer'), stE = use('prowlarr', 'indexerstatus', null, 60000), px = use('prowlarr', 'indexerproxy'), hl = use('prowlarr', 'health', null, 60000).data || [];
    use('prowlarr', 'tag', null, 60000); use('prowlarr', 'appprofile', null, 60000); use('prowlarr', 'downloadclient', null, 60000);
    const paused = {}; (stE.data || []).forEach((s) => { if (s.disabledTill && Date.parse(s.disabledTill) > Date.now()) paused[s.indexerId] = s.disabledTill; });
    const list = [...(e.data || [])].sort((a, b) => (b.enable ? 1 : 0) - (a.enable ? 1 : 0) || a.priority - b.priority || a.name.localeCompare(b.name)), profs = use('prowlarr', 'appprofile', null, 60000).data || [];
    // Who asks the sites, and who looks for what is new: Plundarr itself, or the servers behind it. Only with a server that can.
    const ask1 = use('plundarr', 'indexers', null, 60000).data, watch = use('plundarr', 'watching', null, 60000).data, direct = ask1 && Array.isArray(ask1.direct) ? ask1.direct.length : null;
    const turn = (k) => async (v) => { await own.put(k, { own: v }); await stale('plundarr/' + k); };
    const addProxy = (ev, el) => arrs.prowlarr.get('indexerproxy/schema').then((l) => menu(el, 240, () => rows(l.map((x) => [null, x.implementationName, () => editProxy({ ...x, name: x.implementationName })])), { align: 'right' }));
    return head('Indexers', 'The sites Plundarr searches for movies and shows.', bb('check', 'Test all', { f: testIndexers }) + bb('copy', 'Sync apps', { f: async () => { await arrs.prowlarr.post('command', { name: 'ApplicationIndexerSync' }); toast('Sync started'); } }) + bb('plus', 'Add indexer', { f: addIndexer }))
      + (waiting(e) || (list.length ? table('minmax(0, 230fr) minmax(0, 310fr) 100px 70px 1fr', ['Name', 'Last test', 'Priority', 'On', ''], list.map((x) => {
        const r = tested.ix[x.id], no = x.enable && (paused[x.id] || (r && !r.ok)), s = !x.enable ? 'Not used' : paused[x.id] ? `Paused by errors until ${until(paused[x.id])}` : r ? (r.ok ? 'Passed' : r.why || 'Failed') : 'No errors', open = { f: () => editIndexer(x), l: 'Change ' + x.name };
        const row = [[B(two(x.name, ''), 'width: 100%; min-height: 48px; text-align: left', { ...open, tip: `${kindOf(x)} · ${usedFor(x)}` })], [`<span class="cut" title="${esc(s)}" style="font-size: 15.5px; white-space: nowrap; color: ${no ? 'var(--bad)' : 'var(--lt)'}">${esc(s)}</span>`], x.priority, [sw(x.enable, x.name, async (v) => { await arrs.prowlarr.put('indexer/' + x.id, { ...x, enable: v }, { forceSave: true }); await stale('prowlarr/indexer'); })], [B(go, `width: 100%; height: 48px; ${flex} justify-content: flex-end`, open)]];
        row.key = 'ix' + x.id; return row;
      }), { rh: 62, say: ['Priority'] }) : empty('No indexers yet', 'Add the sites Plundarr should search.')))
      + (ask1 ? cho(null, 'Search indexers', ask1.own ? (direct && direct < list.filter((x) => x.enable).length ? `Plundarr asks ${direct} of them itself, Prowlarr the others` : 'Plundarr asks them itself') : 'Prowlarr asks them, which takes longer', !!ask1.own, [[true, 'Plundarr', 'Fastest'], [false, 'Prowlarr', 'As before']], turn('indexers')) : '')
      + (watch ? cho(null, 'Watch for new releases', watch.own ? 'Plundarr reads what is new and gets what you are missing' : 'Radarr and Sonarr do it', !!watch.own, [[true, 'Plundarr'], [false, 'Radarr and Sonarr', 'As before']], turn('watching')) : '')
      + sep('FlareSolverr and proxies', bb('plus', 'Add', { l: 'Add a proxy', f: addProxy })) + (waiting(px) || px.data.map((x) => { const no = hl.find((h) => /proxy/i.test(h.source || '') && (h.message || '').includes(x.name)); return goLine(x.name, `${x.tags.length ? `Used by indexers with the tag ${tagNames('prowlarr', x.tags).join(', ')}` : 'Not used until it has a tag'} · ${no ? 'Not connected' : 'Connected'}`, () => editProxy(x), no ? { sc: 'var(--bad)' } : {}); }).join('') || para('Only needed for sites that check for a browser first.', 'margin: 0 0 8px', 'var(--mut)'))
      + line(null, 'Sync profiles', 'Which searches each app may use', '', { v: profs.length === 1 ? profs[0].name : profs.length ? String(profs.length) : '', f: profiles }) + goLine('Apps that get the indexers', 'Radarr and Sonarr, and what the sync may change', apps);
  },
};

// ======== people and devices
const ROLES = [['admin', 'Can change settings'], ['add', 'Can watch and add titles'], ['guest', 'Can watch and add a few titles a day'], ['watch', 'Can watch only']];
const roleOf = (u, roles) => (u.Policy.IsAdministrator ? 'admin' : roles[u.Id] || (/^guest$/i.test(u.Name) ? 'guest' : 'add'));
const taken = (name, but) => (use('jellyfin', 'Users').data || []).some((x) => x.Id !== but && x.Name.toLowerCase() === name.toLowerCase());
function person(u, roles, libs) {
  const d = u ? { name: u.Name, role: roleOf(u, roles), all: u.Policy.EnableAllFolders, libs: [...(u.Policy.EnabledFolders || [])], off: u.Policy.IsDisabled, pw: '' } : { name: '', role: 'add', all: true, libs: [], off: false, pw: '' };
  const me = u && u.Id === S.me.userId;
  d.most = Number(roles.most) || 3;
  let made = null; // added already, when only what comes after it went wrong
  dialog(() => ({
    title: u ? u.Name : 'Add person', w: 500,
    body: cols(1, inp('Name', d.name, (v) => { d.name = v; }) + inp(u ? 'New password' : 'Password', d.pw, (v) => { d.pw = v; }, { pw: true, ph: u ? 'Leave empty to keep the present one' : '', help: u ? '' : 'They sign in with this here, on phones and TVs, and in Jellyfin.' }))
      + `<div style="margin: 14px 0 6px; font-size: 15px; font-weight: 500; color: var(--lt)">What they can do</div>` + (me ? para('You can’t change your own.', '', 'var(--mut)') : `<div role="radiogroup" aria-label="What they can do">${[...ROLES].reverse().map(([k, n]) => mrow(null, n, '', { on: d.role === k, h2: 48, f: () => { d.role = k; }, a: ` role="radio" aria-checked="${d.role === k}"` })).join('')}</div>`) + gap(6)
      + (d.role === 'guest' && !me ? line(null, 'Titles a day', 'For each device', step(String(d.most), d.most > 1 ? () => { d.most--; } : null, () => { d.most++; }, { l: 'Titles a day', w: 34 }), { min: 46 }) : '')
      + (d.role === 'admin' ? '' : line(null, 'All libraries', '', sw(d.all, 'All libraries', (v) => { d.all = v; if (!v && !d.libs.length) d.libs = libs.map((x) => x.ItemId); }), { min: 46 }) + (d.all ? '' : libs.map((x) => line(null, x.Name, '', sw(d.libs.includes(x.ItemId), x.Name, (v) => { d.libs = v ? [...d.libs, x.ItemId] : d.libs.filter((i) => i !== x.ItemId); }), { min: 46, x: 'padding-left: 14px' })).join('')))
      + (u && !me ? line(null, 'Can sign in', '', sw(!d.off, 'Can sign in', (v) => { d.off = !v; }), { min: 46 }) : ''),
    foot: primary(u ? 'check' : 'plus', u ? 'Save' : 'Add', { f: async () => {
      const name = d.name.trim();
      if (!name) throw new Error('Give them a name.');
      if (!/^[\p{L}\p{M}\p{N}_ '.@+-]+$/u.test(name) || /^\.\.?$/.test(name)) throw new Error('Use only letters, numbers, spaces and - _ . @ + \' in the name.');
      if (taken(name, (u || made || {}).Id)) throw new Error(`There is already someone called ${name}.`);
      const old = u || made, x = old || (made = await jf.post('Users/New', { Name: name, Password: d.pw || undefined }));
      if (old && name !== old.Name) { await jf.post('Users', { ...old, Name: name }, { userId: old.Id }); old.Name = name; }
      if (old && d.pw) await jf.post('Users/Password', { NewPw: d.pw }, { userId: old.Id });
      if (!me) await jf.post(`Users/${x.Id}/Policy`, { ...x.Policy, IsAdministrator: d.role === 'admin', EnableAllFolders: d.role === 'admin' || d.all, EnabledFolders: d.all ? [] : d.libs, IsDisabled: d.off });
      if (!me) await own.put('roles/' + x.Id, { role: d.role === 'admin' ? '' : d.role, signOut: d.off, most: d.role === 'guest' ? d.most : 0 });
      await stale('jellyfin/Users', 'plundarr/roles', 'plundarr/sessions');
      close(); toast(u ? 'Saved' : `Added ${d.name.trim()}`);
    } }) + (u && !me ? outl('trash', 'Remove', { f: async () => { if (!await ask(`Remove ${u.Name}?`, 'Their watched marks and resume points are deleted too. This can’t be undone.', ['trash', 'Remove'], { keep: 'Keep them' })) return; await jf.del('Users/' + u.Id); await own.put('roles/' + u.Id, { role: '', signOut: true }); await stale('jellyfin/Users', 'plundarr/roles', 'plundarr/sessions'); close(); } }) : '') + cancel(),
  }));
}
export function addDevice() {
  const d = { name: 'New phone or TV', code: '', err: '' };
  let gone = false;
  const make = async () => { const name = d.name.trim(); if (!name) { d.code = ''; draw(); return; } try { const r = await own.post('devices/code', { name }); d.code = r.code; d.mark = r.certificate; d.to = r.address || location.origin; d.err = ''; d.at = Date.now(); } catch (e) { d.err = e.message; } draw(); }, soon = debounce(make, 700);
  make();
  const t0 = setInterval(async () => {
    if (gone || !d.code || document.hidden) return;
    const s = await own.get('devices/code/' + d.code).catch(() => null);
    if (gone || !s) return;
    if (s.used) { close(); stale('plundarr/devices'); toast(`${d.name.trim()} is connected`); } else if (s.gone) make();
  }, 2500);
  dialog(() => ({
    title: 'New phone or TV', w: 620,
    body: `<div style="display: flex; gap: 28px; align-items: center">${d.code ? qr(`plundarr://server?u=${encodeURIComponent(d.to)}&c=${d.code}${d.mark ? '&f=' + d.mark : ''}`, 230) : `<span style="width: 230px; height: 230px; flex-shrink: 0; border-radius: 16px; background: var(--gl); ${flex} justify-content: center; text-align: center">${t(d.err || 'Making a code', 16, 400, 'var(--mut)', 'white-space: normal; padding: 0 14px')}</span>`}<div style="min-width: 0"><ol style="list-style: none; margin: 0; padding: 0">${['Open Plundarr on the device', 'Choose Plundarr Server', 'Point it at this code'].map((x, i) => `<li style="${flex} gap: 18px; height: 42px"><span aria-hidden="true" style="font-size: 22px; color: var(--mut)">${i + 1}</span><span style="font-size: 17px">${x}</span></li>`).join('')}</ol>`
      + para(/^https?:\/\/(localhost|127\.)/.test(d.to || '') ? 'This page is open on the server itself, so the code would only work there. Open Plundarr by its network address first.' : 'The code works once and stops after 10 minutes. A TV has no camera: there, choose Copy from my phone and scan its code with a phone that has Plundarr.', 'margin-top: 8px') + '</div></div>' + gap(14) + inp('Name', d.name, (v) => { d.name = v; soon(); }),
    foot: primary('check', 'Done', { f: () => close() }) + outl('download', 'Download setup file', { f: async () => { const r = await own.post('devices', { name: d.name.trim() || 'New device' }); saveFile(new Blob([JSON.stringify(r.file, null, 2)], { type: 'application/json' }), `plundarr-${r.name.toLowerCase().replace(/[^a-z0-9]+/g, '-')}.json`); stale('plundarr/devices'); toast('Open the file on the device with Restore a backup'); } }),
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
    return head('People and devices', 'Everyone signs in with one account, here and in Jellyfin.')
      + sep('People', bb('plus', 'Add person', { f: () => person(null, r.data || {}, l) }), 0) + (waiting(u, r) || people.map((x) => line(face(x.Name, x.PrimaryImageTag ? `/jellyfin/Users/${x.Id}/Images/Primary?fillHeight=92&quality=90` : ''), x.Name, x.Policy.IsDisabled ? 'Can’t sign in' : ROLES.find((y) => y[0] === roleOf(x, r.data))[1], '', { f: () => person(x, r.data, l) })).join(''))
      + sep('Phones and TVs', bb('plus', 'Add a device', { f: addDevice })) + (waiting(d) || d.data.map((x) => line(isTv(x.name) ? 'tv' : 'phone', x.name, x.lastSeen ? `Last used ${low(when(x.lastSeen))}` : 'Not used yet', bb('', 'Remove', { l: 'Remove ' + x.name, f: async () => { if (!await ask(`Remove ${x.name}?`, 'It is signed out and needs a new code to come back.', ['trash', 'Remove'], { keep: 'Keep it' })) return; await own.del('devices/' + x.id); await stale('plundarr/devices'); } }))).join('') || para('None yet.', '', 'var(--mut)'))
      + sep('Browsers', browsers.length > 1 ? bb('logout', 'Sign out the others', { f: async () => { if (!await ask('Sign out the other browsers?', 'This one stays signed in. Phones and TVs are not affected.', ['logout', 'Sign them out'], { keep: 'Leave them' })) return; for (const x of browsers) if (!x.current) await own.del('sessions/' + x.id); await stale('plundarr/sessions'); } }) : '') + (waiting(b) || browsers.slice(0, all ? 999 : 5).map((x) => line('screen', x.current ? 'This browser' : x.agent || 'Browser', x.current ? `${S.me.user} · Signed in now` : `${x.user} · Last used ${low(when(x.lastSeen))}`, x.current ? '' : bb('', 'Sign out', { l: `Sign out ${x.agent || 'this browser'}`, f: async () => { await own.del('sessions/' + x.id); await stale('plundarr/sessions'); } }))).join('') + (browsers.length > 5 && !all ? bb('down', `Show all ${browsers.length}`, { f: () => { all = true; } }) : ''));
  },
};
const low = (s) => s.replace(/^(Today|Yesterday)/, (x) => x.toLowerCase());
