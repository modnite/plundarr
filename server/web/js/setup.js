// First-time setup: either everything new, or linking servers that already run. The page keeps no password outside its memory.
import { esc, draw, debounce, plural, bytes } from './ui.js';
import { flex, grow, t, bar, box, bb, big, inp, pick, cols, line, mrow, findBox, loading, ic, GL } from './kit.js';
import { arrs, own, jf, use, need, stale, forget, NAMES } from './api.js';
import { S, linked } from './data.js';
import { pref } from './prefs.js';
import { LANGUAGES } from './stream.js';
import { hero, wrong, done as leaveGate } from './signin.js';
import { both, gap, clone, saveProvider, browse } from './set-kit.js';
import { mergeClients, editDownloader, addDownloader, testClients, resultOf, tested, editIndexer, addDevice, PRIV, PORT } from './set-connect.js';
import { profiles, differences, compare } from './set-quality.js';
import { pickFile, openPhoneFile, uploadBackup, restoreFrom } from './set-system.js';
import { lookForFiles, haveTabs, haveQuality, haveList, addB } from './have.js';

const NEW = ['Your account', 'Folders', 'Downloaders', 'Indexers', 'Quality', 'Finish'], LINK = ['Servers', 'Sign in', 'Check'];
const st = { page: 'start', link: false, user: '', pass: '', pass2: '', err: '', folders: { movies: '/data/media/movies', shows: '/data/media/shows', downloads: '/data/downloads' }, seen: {}, find: '', adding: '', choice: 'small', audio: 'eng', subs: 'eng', jobs: [], servers: null, warn: '' };
const KEEP = 'plundarr.setup';
const keep = () => { try { sessionStorage.setItem(KEEP, JSON.stringify({ page: st.page, link: st.link, user: st.user, folders: st.folders, choice: st.choice, audio: st.audio, subs: st.subs })); } catch (e) { /* private window */ } };
const go = (page) => { st.page = page; st.err = ''; keep(); if (page === 'folders') checkFolders(); if (page === 'link') openLink(); if (page === 'check') lookAt(); if (page === 'downloaders' && !tested.clients) testClients().then(draw); if (page === 'import') lookForFiles().catch((e) => { st.err = e.message; draw(); }); window.scrollTo(0, 0); draw(); };

export async function begin() {
  let old = null;
  try { old = JSON.parse(sessionStorage.getItem(KEEP)); } catch (e) { /* nothing kept */ }
  const me = await own.get('me', null, { open: true }).catch(() => null);
  if (me) S.me = me;
  if (!me || !old || old.page === 'start') return;
  Object.assign(st, old);
  // The password isn't kept, so a reload before the account exists asks for it again.
  go(!st.link && me.setup && !['done', 'import'].includes(st.page) ? 'owner' : st.page === 'working' ? 'quality' : st.page);
}
async function claim() { await own.post('setup/claim', {}, null, { open: true }); S.me = await own.get('me', null, { open: true }); }

// ---- the frame
const title = (s, sub) => `<h1 style="margin: 0; font-size: 32px; line-height: 1.25; font-weight: 400; letter-spacing: -0.6px">${s}</h1><p style="margin: 4px 0 22px; max-width: 620px; font-size: 16.5px; line-height: 1.45; color: var(--lt)">${sub}</p>`;
const wiz = (i, body, foot, w = 640) => `<div data-key="wiz" class="wiz"><aside><div style="padding: 0 12px 50px">${t('Plundarr', 24, 500)}</div><ol style="list-style: none; margin: 0; padding: 0">${(st.link ? LINK : NEW).map((s, n) => `<li${n === i ? ' aria-current="step" class="blur"' : ''} style="${flex} gap: 12px; height: 48px; padding: 0 12px; border-radius: 14px; ${n === i ? GL : ''}; color: ${n > i ? 'var(--mut)' : 'var(--fg)'}">${n < i ? ic('check', 19, '', '', 2.2) : t(String(n + 1), 16.5, 500, 'inherit', 'width: 19px; text-align: center')}${t(s, 17, n === i ? 600 : 400, 'inherit')}</li>`).join('')}</ol></aside><main data-key="w-${st.page}" style="max-width: ${w}px">${body}${wrong(st.err)}<div class="wizfoot">${foot}</div></main></div>`;
/** Runs a step and shows what went wrong on the page instead of in a note. */
const run = (fn) => async () => { st.err = ''; try { await fn(); } catch (e) { st.err = e.message; } };
const nx = (s, f, o = {}) => big('', s, { on: 1, after: s === 'Next' ? 'right' : '', x: `width: ${s.length > 8 ? 230 : 160}px`, f: run(f), ...o }), bk = (p) => big('back', 'Back', { x: 'width: 130px', f: () => go(p) });
const skip = (p) => big('', 'Skip for now', { x: 'width: 160px', f: () => go(p) });

// ---- how to start
const P = {};
P.start = () => hero('Your movies and shows, found, sorted and played in one place.', [['plus', 'Set up from nothing', async () => {
  await claim(); st.link = false;
  if (!linked('jellyfin') || !both().length) throw new Error('This Plundarr was started without servers of its own. Link the ones you have, or start it with the full compose file.');
  go('owner');
}, 1], ['servers', 'Link the servers I have', async () => { await claim(); st.link = true; go('link'); }], ['folder', 'Restore a backup file', async () => { await claim(); fromFile(); }]].map(([g, n, f, on]) => big(g, n, { on, s: 58, x: 'width: 100%; margin-bottom: 12px', f: run(f) })).join('') + wrong(st.err));
function fromFile() {
  pickFile('.zip,.json,.plundarr,application/zip,application/json', async (f) => {
    st.err = '';
    if (/\.zip$/i.test(f.name)) { await restoreFrom(() => uploadBackup(f)); return; }
    await openPhoneFile(f, async (s) => { st.link = true; st.servers = null; go('link'); await openLink(s); });
  });
}

// ---- 1 owner account
P.owner = () => wiz(0, title('Make your account', 'You use it here, in the phone and TV apps, and in Jellyfin. It can change settings and add other people.') + cols(1, inp('Username', st.user, (v) => { st.user = v; }, { ph: 'Pick a name', auto: 'username' }) + inp('Password', st.pass, (v) => { st.pass = v; }, { pw: 1, help: 'At least 10 characters.', auto: 'new-password' }) + inp('Password again', st.pass2, (v) => { st.pass2 = v; }, { pw: 1, auto: 'new-password', enter: run(ownerNext) })), bk('start') + grow + nx('Next', ownerNext));
async function ownerNext() {
  st.user = st.user.trim();
  if (!st.user) throw new Error('Pick a name.');
  if (st.pass.length < 10) throw new Error('The password needs at least 10 characters.');
  if (st.pass !== st.pass2) throw new Error('The two passwords aren’t the same.');
  go('folders');
}

// ---- 2 folders
const FOLD = [['film', 'Movies', 'movies'], ['tv', 'Shows', 'shows'], ['download', 'Finished downloads', 'downloads']];
const trim = (p) => p.trim().replace(/(.)\/+$/, '$1');
async function lookFolder(k) {
  const p = trim(st.folders[k]), s = both()[0];
  if (!p.startsWith('/')) { st.seen[k] = { bad: 'Start with a slash, such as /data/media' }; return; }
  const up = p.slice(0, p.lastIndexOf('/')) || '/';
  try {
    const [l, d] = await Promise.all([arrs[s].get('filesystem', { path: up + (up === '/' ? '' : '/'), includeFiles: false }), arrs[s].get('diskspace').catch(() => [])]);
    const disk = d.filter((x) => x.path !== '/' && (p === x.path || p.startsWith(x.path + '/'))).sort((a, b) => b.path.length - a.path.length)[0];
    st.seen[k] = { path: p, found: (l.directories || []).some((x) => trim(x.path) === p), disk: disk ? disk.path : '', free: disk ? disk.freeSpace : 0 };
  } catch (e) { st.seen[k] = { bad: e.message }; }
}
const checkFolders = () => Promise.all(FOLD.map((x) => lookFolder(x[2]))).then(draw);
const lookSoon = {}; FOLD.forEach(([, , k]) => { lookSoon[k] = debounce(() => lookFolder(k).then(draw), 500); });
/** What to say about a folder under its field, and what about the three of them together. */
const folderHelp = (k) => { const x = st.seen[k]; return !x ? {} : x.bad ? { err: x.bad } : x.found ? {} : { help: 'Plundarr makes this folder.' }; };
function diskWord() {
  const l = FOLD.map((x) => st.seen[x[2]]);
  if (l.some((x) => !x)) return ['info', 'Looking'];
  if (l.some((x) => x.bad || !x.disk)) return null;
  const free = l[0].free ? `, ${bytes(l[0].free)} free` : '';
  return l.every((x) => x.disk === l[0].disk) ? ['check', 'All on the same disk' + free] : ['info', 'Not on the same disk, so finished files are copied instead of moved'];
}
P.folders = () => { const w = diskWord(); return wiz(1, title('Where do things go?', 'Movies, shows and downloads should be on the same disk, so finished files can be moved without copying.') + FOLD.map(([, n, k]) => `<div style="${flex} gap: 10px; align-items: flex-start; padding-bottom: 14px">${inp(n, st.folders[k], (v) => { st.folders[k] = v; lookSoon[k](); }, { x: 'flex: 1', ...folderHelp(k) })}${bb('folder', 'Browse', { s: 50, r: 14, x: 'margin-top: 25px', l: `Browse for ${n.toLowerCase()}`, f: () => browse(both()[0], st.seen[k] && st.seen[k].found ? st.folders[k] : '/data', n, async (p) => { st.folders[k] = p; await lookFolder(k); }) })}</div>`).join('') + (w ? `<div style="${flex} gap: 10px; margin-top: 4px">${ic(w[0], 20, '', '', 2)}${t(w[1], 16.5, 500)}</div>` : ''), bk('owner') + grow + nx('Next', async () => {
  await Promise.all(FOLD.map((x) => lookFolder(x[2])));
  const f = st.folders; FOLD.forEach(([, , k]) => { f[k] = trim(f[k]); });
  if (new Set(Object.values(f)).size < 3) throw new Error('Pick three different folders.');
  const bad = FOLD.find((x) => st.seen[x[2]].bad); if (bad) throw new Error(`${bad[1]}: ${st.seen[bad[2]].bad}`);
  for (const [, , k] of FOLD) if (!st.seen[k].found) { await own.post('setup/folder', { path: f[k] }); await lookFolder(k); }
  go('downloaders');
})); };

// ---- 3 downloaders
P.downloaders = () => {
  both().forEach((s) => use(s, 'downloadclient'));
  const l = mergeClients(), val = (c, n) => ((c.fields || []).find((f) => f.name === n) || {}).value;
  return wiz(2, title('Link your downloaders', 'Plundarr does not include one. Add the ones you already use, each only once.') + l.map((x) => {
    const r = resultOf(x), no = r && !r.ok, kind = x.c.protocol === 'usenet' ? 'Usenet' : 'Torrents', at = val(x.c, 'host') ? `${val(x.c, 'host')}, port ${val(x.c, 'port')}` : '';
    return line(no ? 'block' : 'check', x.c.name, (no ? [kind, r.why || 'Its test failed'] : [kind, at, r ? 'Test passed' : '']).filter(Boolean).join(' · '), bb('', 'Edit', { l: 'Edit ' + x.c.name, f: () => editDownloader(x) }), { min: 72, z: 18, sc: no ? 'var(--bad)' : '' });
  }).join('') + `<div style="padding-top: 12px">${bb('plus', 'Add a downloader', { f: addDownloader })}</div>`, bk('folders') + grow + (l.length ? '' : skip('indexers')) + nx('Next', async () => go('indexers'), { dis: !l.length }));
};

// ---- 4 indexers
/** Adds or takes off a site from its box. One that needs a key opens its own questions first. */
async function flipSite(x, own2) {
  if (own2) { await arrs.prowlarr.del('indexer/' + own2.id); await stale('prowlarr/indexer'); return; }
  if (x.privacy !== 'public') { editIndexer({ ...clone(x), enable: true }); return; }
  st.adding = x.name; draw();
  try { await saveProvider('prowlarr', 'indexer', { ...clone(x), enable: true, appProfileId: ((await need('prowlarr', 'appprofile'))[0] || {}).id || 1, tags: [] }, false); await stale('prowlarr/indexer'); } catch (e) { throw new Error(`${x.name}: ${e.message}`); } finally { st.adding = ''; }
}
P.indexers = () => {
  const on = linked('prowlarr'), l = on ? use('prowlarr', 'indexer').data || [] : [], sch = on ? use('prowlarr', 'indexer/schema', null, 36e5) : {}, all = sch.data || [], ws = st.find.toLowerCase().split(/\s+/).filter(Boolean);
  const mine = (x) => l.find((y) => (x.definitionName ? y.definitionName === x.definitionName : false) && !/^(newznab|torznab)$/i.test(x.implementation)), rank = (x) => (mine(x) ? 0 : x.privacy === 'public' ? 1 : 2);
  const extra = l.filter((y) => !all.some((x) => mine(x) === y)), seen = all.filter((x) => ws.every((w) => x.name.toLowerCase().includes(w))).sort((a, b) => rank(a) - rank(b) || a.name.localeCompare(b.name)).slice(0, 80);
  const row = (x, has) => { const need1 = x.privacy !== 'public' && !has; return `<div data-key="i${esc(x.name + (x.implementation || ''))}">${mrow(null, x.name || x.implementation, st.adding === x.name ? t('Testing', 15, 400, 'var(--mut)') : box(!!has), { sub: [PRIV[x.privacy], x.protocol === 'usenet' ? 'Usenet' : 'Torrents', need1 ? 'Needs a key' : ''].filter(Boolean).join(' · '), h2: 66, f: run(() => flipSite(x, has)), a: ` role="checkbox" aria-checked="${!!has}"` })}</div>`; };
  return wiz(3, title('Add your indexers', 'These are the sites Plundarr searches. You can add more later in Settings.') + findBox(st.find, (v) => { st.find = v; }, all.length ? `Search ${all.length.toLocaleString('en-US')} sites` : 'Search by name', { first: false }) + `<div class="scroll" style="height: 340px; margin: 8px -14px 0">${on && !sch.data ? loading() : (ws.length ? '' : extra.map((x) => row(x, x)).join('')) + (seen.map((x) => row(x, mine(x))).join('') || t('Nothing with that name', 16, 400, 'var(--mut)', 'display: block; padding: 14px'))}</div>`, bk('downloaders') + grow + (l.length ? '' : skip('quality')) + nx('Next', async () => go('quality'), { dis: !l.length }));
};

// ---- 5 quality
const QC = [['small', '1080p, smaller files', 'Good picture · about 4 GB a movie'], ['best', '1080p, best copy', 'Prefers Blu-ray with surround sound · about 10 GB a movie'], ['4k', '4K', 'Needs a 4K screen and a fast connection · about 20 GB a movie']];
P.quality = () => wiz(4, title('What should it look for?', 'This sets the quality for movies and shows. Every detail can be changed later.') + `<div role="radiogroup" aria-label="Quality">${QC.map(([k, a, b]) => mrow(null, a, '', { on: st.choice === k, sub: b, h2: 68, f: () => { st.choice = k; keep(); }, a: ` role="radio" aria-checked="${st.choice === k}"` })).join('')}</div>` + gap(16)
  + cols(2, pick('Audio language', st.audio, [['', 'Any language'], ...LANGUAGES.map((l) => [l.code, l.name])], (v) => { st.audio = v; keep(); }) + pick('Subtitles', st.subs, [['', 'Off'], ...LANGUAGES.map((l) => [l.code, l.name])], (v) => { st.subs = v; keep(); })), bk('indexers') + grow + nx('Set everything up', async () => { go('working'); work(); }));

// ---- 6 the work
const ISO = (c) => { const l = LANGUAGES.find((x) => x.code === c); return l ? l.also.find((x) => x.length === 2) || 'en' : 'en'; };
const country = () => { try { return new Intl.Locale(navigator.language).maximize().region || 'US'; } catch (e) { return 'US'; } };
function plan() {
  const lang = (LANGUAGES.find((l) => l.code === st.audio) || {}).name || '', arr = (s, root) => () => own.post('setup/arr/' + s, { root, choice: st.choice, language: lang }, null, { timeout: 3e5 }), l = [];
  if (linked('jellyfin')) l.push(['Your account and libraries', async () => {
    S.me = await own.post('setup/jellyfin', { username: st.user, password: st.pass, language: ISO(st.audio || 'eng'), country: country(), movies: st.folders.movies, shows: st.folders.shows }, null, { timeout: 3e5 });
    st.pass = st.pass2 = '';
    pref.audioLanguage = st.audio; pref.autoSubtitles = !!st.subs; if (st.subs) pref.subtitleLanguage = st.subs;
    const u = await jf.get('Users/' + S.me.userId);
    await jf.post('Users/Configuration', { ...u.Configuration, AudioLanguagePreference: st.audio || null, PlayDefaultAudioTrack: !st.audio, SubtitleLanguagePreference: st.subs || null, SubtitleMode: st.subs ? 'Default' : 'None' }, { userId: S.me.userId });
  }]);
  if (linked('radarr')) l.push(['Movies: folder, naming and quality', arr('radarr', st.folders.movies)]);
  if (linked('sonarr')) l.push(['Shows: folder, naming and quality', arr('sonarr', st.folders.shows)]);
  if (linked('prowlarr')) l.push(['Indexers', () => own.post('setup/prowlarr', {}, null, { timeout: 3e5 })]);
  l.push(['Final check', async () => { const bad = (await own.post('setup/check', {}, null, { timeout: 3e5 })).filter((x) => !x.ok); st.warn = bad.map((x) => `${x.name}: ${x.note || 'didn’t pass'}`).join(' '); await own.post('setup/finish', {}); }]);
  return l.map(([name, fn]) => ({ name, fn, at: 0, err: '' }));
}
async function work() {
  if (!st.jobs.length) st.jobs = plan();
  for (const j of st.jobs) {
    if (j.at === 2) continue;
    j.at = 1; j.err = ''; draw();
    try { await j.fn(); j.at = 2; } catch (e) { j.at = 0; j.err = e.message; draw(); return; }
    draw();
  }
}
P.working = () => {
  const bad = st.jobs.find((j) => j.err), all = st.jobs.length > 0 && st.jobs.every((j) => j.at === 2);
  return wiz(5, title('Setting everything up', 'This takes a minute or two. You can leave this page open.') + `<div aria-live="polite">${st.jobs.map((j) => line(j.err ? 'block' : ['list', 'restart', 'check'][j.at], j.name, j.err, t(j.err ? 'Stopped' : ['Waiting', 'Working', 'Done'][j.at], 16, 400, 'var(--lt)'), { min: 58, z: 18, sc: j.err ? 'var(--bad)' : '' })).join('')}</div><div style="margin-top: 20px">${bar((100 * st.jobs.reduce((n, j) => n + j.at / 2, 0)) / (st.jobs.length || 1), 6)}</div>`,
    bad ? big('back', 'Back', { x: 'width: 130px', f: () => { st.jobs = st.jobs[0].at === 2 ? st.jobs : []; go(st.jobs.length ? 'quality' : 'owner'); } }) + grow + nx('Try again', async () => { work(); }) : all ? grow + nx('Next', async () => go('done')) : '');
};

// ---- ready
async function finish(hash) {
  if (st.link) await own.post('setup/finish', {}).catch(() => {});
  S.me = await own.get('me');
  try { sessionStorage.removeItem(KEEP); } catch (e) { /* private window */ }
  st.jobs = []; st.page = 'start'; st.servers = null; leaveGate(); forget();
  location.hash = hash;
  const { enter } = await import('./main.js');
  await enter();
}
const openB = (o) => big('film', 'Open the library', { on: 1, x: 'width: 230px', f: run(() => finish('#/movies')), ...o });
P.done = () => wiz(6, title('Ready', st.warn ? `Everything is set up, but this didn’t pass its test. ${esc(st.warn)}` : 'Everything passed its test.') + [['search', 'Add your first movie or show', 'Search by name and press Add', async () => { await finish('#/movies'); setTimeout(() => { const f = document.getElementById('find'); if (f) f.focus(); }, 400); }], ['tv', 'Add a phone or TV', 'Scan one code, and the app fills in the rest', async () => addDevice()], ['folder', 'Bring in files you already have', 'Plundarr matches what is in your folders', async () => go('import')]].map(([g, n, sub, f]) => line(g, n, sub, '', { f: run(f), min: 80, z: 19 })).join(''), openB());
P.import = () => { const tb = haveTabs(), q = haveQuality(); return wiz(6, title('Files you already have', 'Check the matches, then add them. Files stay where they are.') + (tb || q ? `<div style="${flex} gap: 12px; margin-bottom: 10px"><div style="flex: 1">${tb}</div>${q}</div>` : '') + haveList('max-height: calc(100vh - 400px); min-height: 260px'), bk('done') + grow + openB({ on: 0 }) + addB({ s: 54, r: 16, z: 16.5, p: 20 }), 852); };

// ---- linking servers that already run
const ROW = [['radarr', 'Movies'], ['sonarr', 'Shows'], ['jellyfin', 'Watching'], ['prowlarr', 'Indexers']];
const addrOf = (d) => (d.host ? `${d.https ? 'https' : 'http'}://${d.host}${d.port ? ':' + d.port : ''}${d.urlBase ? '/' + d.urlBase.replace(/^\//, '') : ''}` : '');
/** Splits what was typed into its parts. Without a port, the usual one of that server is meant. */
function readAddr(id, v) {
  const d = st.servers[id], m = /^\s*(?:(https?):\/\/)?([^/:\s]+)?(?::(\d+))?(\/\S*)?\s*$/i.exec(v);
  d.addr = v;
  if (!m || !m[2]) { d.host = m ? '' : v.trim(); return; }
  Object.assign(d, { https: /https/i.test(m[1] || ''), host: m[2], port: Number(m[3]) || (m[1] && /https/i.test(m[1]) ? 443 : PORT[id]), urlBase: (m[4] || '').replace(/^\/|\/$/g, '') });
}
async function openLink(from) {
  if (!st.servers) { const e = await own.get('engines').catch(() => ({})); st.servers = {}; ROW.forEach(([id]) => { const x = e[id] || {}; st.servers[id] = { host: x.host || '', port: x.port || PORT[id], https: !!x.https, urlBase: x.urlBase || '', key: '', saved: !!x.saved, st: null }; }); }
  if (from) Object.keys(from).forEach((id) => { if (st.servers[id] && from[id].host) Object.assign(st.servers[id], from[id], { st: null }); });
  ROW.forEach(([id]) => { st.servers[id].addr = addrOf(st.servers[id]); });
  draw();
  ROW.forEach(([id]) => tryLink(id));
}
const ready = (id) => { const d = st.servers[id]; return d.host.trim() && Number(d.port) && (id === 'jellyfin' || d.key || d.saved); };
async function tryLink(id) {
  const d = st.servers[id];
  if (!ready(id)) { d.st = null; draw(); return; }
  const n = d.n = (d.n || 0) + 1; d.busy = true; draw();
  const r = await own.post(`engines/${id}/test`, send(id)).catch((e) => ({ ok: false, error: e.message }));
  if (n !== d.n) return;
  d.busy = false; d.st = r; draw();
}
const send = (id) => { const d = st.servers[id]; return { host: d.host.trim(), port: Number(d.port) || 0, https: d.https, urlBase: d.urlBase, key: d.key.trim(), off: false }; };
const later = {}; ROW.forEach(([id]) => { later[id] = debounce(() => tryLink(id), 700); });
const signed = () => S.me && !S.me.setup;
async function saveLinks() { for (const [id] of ROW) { const d = st.servers[id]; if (ready(id) && d.st && d.st.ok) { await own.put('engines/' + id, send(id)); d.saved = true; } } }
const who = { user: '', pass: '' };
async function linkUp() {
  await saveLinks();
  for (const [id] of ROW) if (!st.servers[id].host.trim()) await own.put('engines/' + id, { host: '', port: 0, https: false, urlBase: '', key: '', off: true });
  S.me = await own.get('me'); forget(); go('check');
}
async function signNext() {
  const user = who.user.trim(), pass = who.pass; who.pass = '';
  await own.put('engines/jellyfin', send('jellyfin'));
  const me = await own.post('login', { username: user, password: pass }, null, { open: true });
  if (me.role !== 'admin') { await own.post('logout').catch(() => {}); throw new Error('That account isn’t an administrator in Jellyfin.'); }
  S.me = me; await linkUp();
}
P.sign = () => wiz(1, title('Sign in to Jellyfin', 'Use an administrator account. You sign in to Plundarr with it from now on.') + cols(1, inp('Username', who.user, (v) => { who.user = v; }, { auto: 'username' }) + inp('Password', who.pass, (v) => { who.pass = v; }, { pw: 1, auto: 'current-password', enter: run(signNext) })), bk('link') + grow + nx('Next', signNext));
function linkWord(id) {
  const d = st.servers[id], r = d.st;
  if (!d.host.trim()) return id === 'prowlarr' ? 'Optional' : '';
  if (d.busy) return 'Looking';
  if (!ready(id)) return 'Needs its key';
  return !r ? '' : !r.ok ? 'No answer' : id === 'jellyfin' && !signed() ? 'Found, sign in next' : 'Connected';
}
P.link = () => wiz(0, title('Link your servers', 'Nothing is moved or changed on them. To undo this later, remove Plundarr.') + (!st.servers ? loading() : ROW.map(([id, n]) => {
  const d = st.servers[id], bad = d.st && !d.st.ok && !d.busy;
  return `<div data-key="lk${id}" style="padding: 11px 0"><div class="linkrow"><span style="display: flex; flex-direction: column; gap: 2px">${t(n, 17.5, 500)}${t(NAMES[id], 14.5, 400, 'var(--mut)')}</span>${inp('', d.addr, (v) => { readAddr(id, v); later[id](); }, { l: `Address of ${NAMES[id]}`, ph: 'Address' })}${id === 'jellyfin' ? '<span></span>' : inp('', d.key, (v) => { d.key = v; later[id](); }, { l: `API key of ${NAMES[id]}`, pw: 1, ph: d.saved ? 'Key is saved' : 'API key' })}${t(linkWord(id), 15, 400, bad ? 'var(--bad)' : 'var(--lt)')}</div>${bad && d.st.error ? `<p style="margin: 6px 0 0 126px; font-size: 14.5px; line-height: 1.4; color: var(--bad)">${esc(d.st.error)}</p>` : ''}</div>`;
}).join('')) + `<p style="margin: 8px 0 14px; font-size: 14.5px; color: var(--mut)">Each key is in that server under Settings, General.</p><div>${bb('folder', 'Fill in from a backup file', { f: fromFile })}</div>`, bk('start') + grow + nx('Next', async () => {
  const s = st.servers, up = (id) => s[id].st && s[id].st.ok;
  if (!up('jellyfin')) throw new Error('Link Jellyfin first. Its account opens Plundarr too.');
  if (!up('radarr') && !up('sonarr')) throw new Error('Link Radarr, Sonarr or both.');
  const bad = ROW.find(([id]) => s[id].host.trim() && !up(id)); if (bad) throw new Error(`${NAMES[bad[0]]} doesn’t answer yet. Fix it, or empty its address to leave it out.`);
  if (signed()) await linkUp(); else go('sign');
}, { dis: !st.servers }), 800);

// ---- what was found on them
const found = { clients: null, libs: null, bad: 0 };
async function lookAt() {
  Object.assign(found, { clients: null, libs: null });
  await Promise.all(both().flatMap((s) => [need(s, 'downloadclient'), need(s, 'rootfolder'), need(s, 'qualityprofile')].map((p) => p.catch(() => null))));
  const res = await Promise.all(both().map((s) => arrs[s].post('downloadclient/testall', undefined, null, { timeout: 90000 }).catch((e) => (Array.isArray(e.body) ? e.body : []))));
  found.clients = res.flat().filter((x) => x && x.isValid === false).length;
  found.libs = ((await jf.get('Library/VirtualFolders').catch(() => [])) || []).flatMap((x) => x.Locations || []).map(trim);
  draw();
}
const and = (l) => (l.length > 1 ? l.slice(0, -1).join(', ') + ' and ' + l[l.length - 1] : l[0] || '');
P.check = () => {
  const c = mergeClients(), ix = linked('prowlarr') ? use('prowlarr', 'indexer') : { data: null }, stt = linked('prowlarr') ? (use('prowlarr', 'indexerstatus').data || []).filter((x) => x.disabledTill && Date.parse(x.disabledTill) > Date.now()).length : 0;
  const roots = [...new Set(both().flatMap((s) => (use(s, 'rootfolder').data || []).map((r) => trim(r.path))))], lost = (found.libs || []).length || found.libs ? roots.filter((r) => !found.libs.some((l) => r === l || r.startsWith(l + '/') || l.startsWith(r + '/'))) : [];
  const pr = profiles(), diff = pr.filter((e) => differences(e).length), n = c.length, one = (g, a, sub, r = '') => line(g, a, sub, r, { min: 76, z: 18.5 });
  return wiz(2, title('What we found', 'Your downloaders, folders and quality profiles come from the servers you linked.')
    + one(!n || found.clients ? 'info' : 'check', 'Downloaders', !n ? 'None yet. Add one in Settings, Downloaders.' : `${and(c.map((x) => x.c.name))}, ${found.clients == null ? 'checking' : found.clients ? 'a test failed' : n === 1 ? 'connected' : n === 2 ? 'both connected' : 'all connected'}`)
    + (linked('prowlarr') ? one(stt || !ix.data ? 'info' : 'check', 'Indexers', ix.data ? `${ix.data.length} from Prowlarr, ${stt ? `${stt} failing` : 'no errors'}` : 'Checking') : '')
    + one(!roots.length || lost.length || !found.libs ? 'info' : 'check', 'Folders', !roots.length ? 'None yet. Add one in Settings, Folders and naming.' : found.libs == null ? 'Checking' : lost.length ? `Jellyfin doesn’t have ${and(lost)}` : roots.length === 2 ? 'Jellyfin can see both' : 'Jellyfin can see them')
    + one(diff.length ? 'info' : 'check', 'Quality profiles', diff.length ? `${diff[0].name} is different in Radarr and Sonarr` : both().length > 1 ? 'The same in Radarr and Sonarr, or used by one' : plural(pr.length, 'profile'), diff.length ? bb('', 'Compare', { f: () => compare(diff[0]) }) : ''),
    bk('link') + grow + nx('Open the library', async () => { await own.post('setup/finish', {}).catch(() => {}); await finish('#/movies'); }));
};

export const view = () => P[st.page]();
