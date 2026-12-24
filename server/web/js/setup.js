// First-time setup: either everything new, or linking servers that already run. The page keeps no password outside its memory.
import { esc, draw, toast, close, debounce, plural, bytes } from './ui.js';
import { ic, flex, grow, t, B, h1, primary, outl, small, linkb, inp, pick, cols, tile, line, status, two, dialog, cancel, loading, menu, rows } from './kit.js';
import { arrs, own, jf, use, need, stale, forget, NAMES } from './api.js';
import { S, linked } from './data.js';
import { pref } from './prefs.js';
import { LANGUAGES } from './stream.js';
import { logo, done as leaveGate } from './signin.js';
import { both, para, gap, clone, fieldOf, fieldInput, saveProvider, browse, clean } from './set-kit.js';
import { freshClient, rank, mergeClients, editDownloader, addIndexer, editIndexer, tested, addDevice, PORT } from './set-connect.js';
import { profiles, differences, compare } from './set-quality.js';
import { pickFile, openPhoneFile, uploadBackup, restoreFrom } from './set-system.js';
import { lookForFiles, haveList, addB } from './have.js';

const NEW = ['Owner account', 'Folders', 'Downloaders', 'Indexers', 'Quality', 'Finish'], LINK = ['Servers', 'Check', 'Finish'];
const st = { page: 'start', link: false, user: '', pass: '', pass2: '', err: '', folders: { movies: '/data/media/movies', shows: '/data/media/shows', downloads: '/data/downloads' }, seen: {}, drafts: [], choice: 'small', audio: 'eng', subs: 'eng', jobs: [], servers: null, warn: '' };
const KEEP = 'plundarr.setup';
const keep = () => { try { sessionStorage.setItem(KEEP, JSON.stringify({ page: st.page, link: st.link, user: st.user, folders: st.folders, choice: st.choice, audio: st.audio, subs: st.subs })); } catch (e) { /* private window */ } };
const go = (page) => { st.page = page; st.err = ''; keep(); if (page === 'folders') checkFolders(); if (page === 'link') openLink(); if (page === 'check') lookAt(); if (page === 'import') lookForFiles().catch((e) => { st.err = e.message; draw(); }); window.scrollTo(0, 0); draw(); };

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
const title = (s, sub) => `<h1 style="margin: 0 0 10px; font-size: 32px; line-height: 40px; font-weight: 700; letter-spacing: -0.02em">${s}</h1><p style="margin: 0 0 28px; font-size: 16px; line-height: 25px; color: var(--sub)">${sub}</p>`;
const mark = (n, i) => `<span style="width: 28px; height: 28px; box-sizing: border-box; border-radius: 50%; ${flex} justify-content: center; font-size: 14px; font-weight: 700; ${n < i ? 'background: var(--accent); color: var(--on)' : n === i ? 'background: var(--inv); color: var(--invFg)' : 'border: 2px solid var(--track); color: var(--mut)'}">${n < i ? ic('check', 16) : n + 1}</span>`;
const wiz = (i, body, foot) => `<div data-key="wiz" style="display: grid; grid-template-columns: 340px minmax(0, 1fr); min-height: 100vh"><aside style="box-sizing: border-box; padding: 48px 40px; background: var(--soft)"><div style="position: sticky; top: 48px"><div style="${flex} gap: 14px; margin-bottom: 48px">${logo(48)}${t('Plundarr', 24, 700)}</div><ol style="list-style: none; margin: 0; padding: 0">${(st.link ? LINK : NEW).map((s, n) => `<li${n === i ? ' aria-current="step"' : ''} style="${flex} gap: 14px; height: 52px">${mark(n, i)}${t(s, 16, n === i ? 700 : 500, n > i ? 'var(--mut)' : 'var(--fg)')}</li>`).join('')}</ol></div></aside><main data-key="w-${st.page}" style="display: flex; justify-content: center; align-items: center; padding: 40px 48px; box-sizing: border-box"><div style="width: 680px; max-width: 100%">${body}${st.err ? `<p role="alert" style="margin: 16px 0 0; font-size: 14px; line-height: 21px; font-weight: 600; color: var(--acc)">${esc(st.err)}</p>` : ''}<div style="${flex} gap: 12px; padding-top: 32px">${foot}</div></div></main></div>`;
/** Runs a step and shows what went wrong on the page instead of in a note. */
const run = (fn) => async () => { st.err = ''; try { await fn(); } catch (e) { st.err = e.message; } };
const nx = (s, f, o = {}) => primary('', s, { s: 48, p: 28, f: run(f), ...o }), bk = (p) => outl('', 'Back', { s: 48, p: 24, f: () => go(p) });
const skip = (p) => outl('', 'Skip for now', { s: 48, f: () => go(p) });
const choice = (g, a, b, f) => B(`${tile(g, 'var(--acc)', 56)}<span style="flex-grow: 1; display: flex; flex-direction: column; gap: 6px"><span style="font-size: 18px; font-weight: 700">${a}</span><span style="font-size: 15px; line-height: 22px; color: var(--sub)">${b}</span></span>${ic('right', 22, 'color: var(--mut)')}`, `width: 100%; ${flex} gap: 20px; padding: 22px 24px; border-radius: 20px; border: 1px solid var(--line); text-align: left; margin-bottom: 14px`, { f: run(f) });

// ---- how to start
const P = {};
P.start = () => `<div style="min-height: 100vh; display: flex; flex-direction: column; align-items: center; justify-content: center"><div style="width: 680px"><div style="${flex} gap: 18px; margin-bottom: 30px">${logo(72)}${h1('Set up Plundarr', 34)}</div>${choice('newest', 'Set up everything new', 'Answer a few questions. Plundarr sets up Radarr, Sonarr, Prowlarr and Jellyfin for you.', async () => {
  await claim(); st.link = false;
  if (!linked('jellyfin') || !both().length) throw new Error('This Plundarr was started without servers of its own. Link the ones you have, or start it with the full compose file.');
  go('owner');
})}${choice('link', 'Link servers I already have', 'Nothing is moved or changed. You need each address and its API key.', async () => { await claim(); st.link = true; go('link'); })}${choice('restart', 'Restore from backup', 'Use a backup from Plundarr Server or from the phone app.', async () => { await claim(); fromFile(); })}${st.err ? `<p role="alert" style="margin: 6px 0 0; font-size: 14px; line-height: 21px; font-weight: 600; color: var(--acc)">${esc(st.err)}</p>` : ''}</div></div>`;
function fromFile() {
  pickFile('.zip,.json,.plundarr,application/zip,application/json', async (f) => {
    st.err = '';
    if (/\.zip$/i.test(f.name)) { await restoreFrom(() => uploadBackup(f)); return; }
    await openPhoneFile(f, async (s) => { st.link = true; st.servers = null; go('link'); await openLink(s); });
  });
}

// ---- 1 owner account
P.owner = () => wiz(0, title('Make your account', 'You use it here, in the phone and TV apps, and in Jellyfin. It can change settings and add other people.') + cols(1, inp('Username', st.user, (v) => { st.user = v; }, { ph: 'Pick a name', auto: 'username' }) + inp('Password', st.pass, (v) => { st.pass = v; }, { pw: 1, help: 'At least 10 characters', auto: 'new-password' }) + inp('Password again', st.pass2, (v) => { st.pass2 = v; }, { pw: 1, auto: 'new-password', enter: run(ownerNext) })), bk('start') + grow + nx('Next', ownerNext));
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
function folderWord(k) {
  const x = st.seen[k], m = st.seen.movies || {}, s = st.seen.shows || {};
  if (!x) return ['Looking', 'off'];
  if (x.bad) return [x.bad, 1];
  if (k === 'downloads' && x.disk && m.disk) return x.disk === m.disk && x.disk === (s.disk || x.disk) ? ['Same disk as your movies and shows'] : ['On another disk, so finished files are copied instead of moved', 1];
  const free = x.free ? `, ${bytes(x.free)} free` : '';
  return [(x.found ? 'Found' : 'Plundarr makes this folder') + free];
}
P.folders = () => wiz(1, title('Where do things go?', 'Movies, shows and downloads should be on the same disk, so finished files can be moved without copying.') + FOLD.map(([g, n, k]) => `<div style="${flex} gap: 16px; align-items: flex-end; padding-bottom: 20px">${tile(g, 'var(--acc)', 44)}${inp(n, st.folders[k], (v) => { st.folders[k] = v; lookSoon[k](); }, { x: 'flex-grow: 1' })}${outl(ic('folder', 18), 'Browse', { s: 44, p: 16, f: () => browse(both()[0], st.seen[k] && st.seen[k].found ? st.folders[k] : '/data', n, async (p) => { st.folders[k] = p; await lookFolder(k); }) })}</div><div style="margin: -12px 0 20px 60px">${status(...folderWord(k))}</div>`).join(''), bk('owner') + grow + nx('Next', async () => {
  await Promise.all(FOLD.map((x) => lookFolder(x[2])));
  const f = st.folders; FOLD.forEach(([, , k]) => { f[k] = trim(f[k]); });
  if (new Set(Object.values(f)).size < 3) throw new Error('Pick three different folders.');
  const bad = FOLD.find((x) => st.seen[x[2]].bad); if (bad) throw new Error(`${bad[1]}: ${st.seen[bad[2]].bad}`);
  for (const [, , k] of FOLD) if (!st.seen[k].found) { await own.post('setup/folder', { path: f[k] }); await lookFolder(k); }
  go('downloaders');
}));

// ---- 3 downloaders
const SMALL = ['NZBGet', 'SABnzbd', 'Transmission', 'Deluge', 'qBittorrent'];
async function addDraft(impl) { const d = await freshClient(impl); d.st = null; st.drafts.push(d); }
const firstOf = (d) => d.at[Object.keys(d.at)[0]];
const okay = (d) => JSON.stringify(firstOf(d).fields.map((f) => f.value));
async function testDraft(d) {
  const s = Object.keys(d.at)[0]; d.busy = true; draw();
  try { await arrs[s].post('downloadclient/test', clean(d.at[s]), null, { timeout: 60000 }); d.st = { ok: true, of: okay(d) }; } catch (e) { d.st = { ok: false, why: e.message, of: okay(d) }; } finally { d.busy = false; }
  return d.st.ok;
}
async function saveDrafts() {
  for (const d of [...st.drafts]) {
    if (!await testDraft(d)) throw new Error(`${firstOf(d).name} didn’t pass its test. Fix it, or take it off the list.`);
    const a = Object.keys(d.at)[0], m = d.at[a];
    for (const s of d.on) {
      const x = d.at[s];
      if (s !== a) m.fields.forEach((f) => { const y = fieldOf(x, f.name); if (y && !/category|priority/i.test(f.name)) y.value = f.value; });
      if (!x.id) { const r = await saveProvider(s, 'downloadclient', x, false); x.id = r.id; }
    }
    st.drafts.splice(st.drafts.indexOf(d), 1);
  }
  await stale(...both().map((s) => s + '/downloadclient'));
}
function draftCard(d) {
  const c = firstOf(d), usenet = c.protocol === 'usenet', f = (n) => fieldOf(c, n), sab = c.implementation === 'Sabnzbd';
  const names = sab ? ['apiKey'] : ['username', 'password', 'apiKey', 'secretToken', 'torrentFolder', 'nzbFolder', 'watchFolder'], l = names.map(f).filter((x) => x && !(x.name === 'apiKey' && !sab && f('password')));
  const s = d.busy ? status('Testing', 'off') : d.st && d.st.of === okay(d) ? (d.st.ok ? status('Test passed') : status('Test failed', 1)) : small('Test', { f: () => testDraft(d) });
  return `<div data-key="${c.implementation}" style="padding: 20px 22px 22px; border-radius: 20px; border: 1px solid var(--line); margin-bottom: 14px"><div style="${flex} gap: 14px; margin-bottom: 16px">${tile('download', 'var(--acc)', 44)}${two(c.name, usenet ? 'Usenet' : 'Torrents')}${grow}${s}${B(ic('x', 18), `width: 36px; height: 36px; margin-right: -8px; ${flex} justify-content: center; color: var(--mut)`, { l: `Take ${c.name} off the list`, tip: 'Take off the list', f: () => { st.drafts.splice(st.drafts.indexOf(d), 1); } })}</div>${f('host') ? cols('minmax(0, 1fr) 110px', fieldInput(f('host'), { label: 'Address', help: '', live: 1, ph: c.implementation.toLowerCase() }) + fieldInput(f('port'), { help: '', live: 1 })) + gap(14) : ''}${cols(l.length > 1 ? 2 : 1, l.map((x) => fieldInput(x, { help: '', live: 1, ph: x.name === 'username' ? 'Its own username' : '' })).join(''))}${d.st && !d.st.ok && d.st.of === okay(d) ? para(d.st.why, 'margin: 14px 0 0; font-weight: 600', 'var(--acc)') : ''}</div>`;
}
P.downloaders = () => {
  const sch = use(both()[0], 'downloadclient/schema', null, 6e5), have = (both().forEach((s) => use(s, 'downloadclient')), mergeClients()), used = [...st.drafts.map((d) => firstOf(d).implementationName), ...have.map((x) => x.c.implementationName)];
  const all = (sch.data || []).map((x) => [x.implementation, x.implementationName]), quick = SMALL.filter((n) => !used.includes(n)).slice(0, used.length ? 4 : 5).map((n) => all.find((x) => x[1] === n)).filter(Boolean), rest = all.filter((x) => !quick.includes(x) && !used.includes(x[1])).sort((a, b) => a[1].localeCompare(b[1]));
  return wiz(2, title('Link your downloaders', 'Plundarr does not include one. Add the ones you already use, each only once.') + have.map((x) => `<div data-key="h${esc(x.k)}" style="padding: 20px 22px; border-radius: 20px; border: 1px solid var(--line); margin-bottom: 14px; ${flex} gap: 14px">${tile('download', 'var(--acc)', 44)}${two(x.c.name, x.c.protocol === 'usenet' ? 'Usenet' : 'Torrents')}${grow}${status('Test passed')}${small('Edit', { f: () => editDownloader(x) })}</div>`).join('') + st.drafts.map(draftCard).join('')
    + `<div style="${flex} gap: 10px; flex-wrap: wrap">${quick.map(([i, n]) => outl(ic('plus', 16), n, { s: 40, p: 14, f: () => addDraft(i) })).join('')}${rest.length ? linkb(`${rest.length} more`, { f: (e, el) => menu(el, 260, () => rows(rest.map(([i, n]) => [null, n, () => addDraft(i)]))) }) : ''}</div>`, bk('folders') + (st.drafts.length || have.length ? '' : skip('indexers')) + grow + nx('Next', async () => { await saveDrafts(); go('indexers'); }, { dis: !st.drafts.length && !have.length }));
};

// ---- 4 indexers
const PRIV = { public: 'Public', semiPrivate: 'Semi-private', private: 'Private' };
P.indexers = () => {
  const l = linked('prowlarr') ? use('prowlarr', 'indexer').data || [] : [];
  return wiz(3, title('Add your indexers', 'These are the sites Plundarr searches. You can add more later in Settings.') + l.map((x) => { const r = tested.ix[x.id]; return line('indexers', x.name, [x.protocol === 'usenet' ? 'Usenet' : 'Torrent', PRIV[x.privacy]].filter(Boolean).join(' · '), (r && !r.ok ? status('Failed', 1) : status('Passed')) + small('Edit', { f: () => editIndexer(x) }), { c: 'var(--pw)', min: 72 }); }).join('') + `<div style="padding-top: ${l.length ? 18 : 0}px">${outl(ic('plus', 18), 'Add indexer', { s: 44, f: addIndexer })}</div>`, bk('downloaders') + (l.length ? '' : skip('quality')) + grow + nx('Next', async () => go('quality'), { dis: !l.length }));
};

// ---- 5 quality
const QC = [['small', '1080p, smaller files', 'Good picture, prefers x265', 'about 4 GB a movie'], ['best', '1080p, best copy', 'Prefers Blu-ray with surround sound', 'about 10 GB a movie'], ['4k', '4K', 'Needs a 4K screen and a fast connection', 'about 20 GB a movie']];
P.quality = () => wiz(4, title('What should it look for?', 'This sets the quality profile for movies and shows. Every detail can be changed in Settings.') + `<div role="radiogroup" aria-label="Quality">${QC.map(([k, a, b, sz]) => { const o = st.choice === k; return B(`<span aria-hidden="true" style="width: 24px; height: 24px; box-sizing: border-box; border-radius: 50%; flex-shrink: 0; ${o ? 'border: 7px solid var(--accent)' : 'border: 2px solid var(--track)'}"></span><span style="flex-grow: 1; display: flex; flex-direction: column; gap: 5px">${t(a, 17, 700)}${t(b, 14, 500, 'var(--sub)')}</span>${t(sz, 14, 600, 'var(--mut)')}`, `width: 100%; ${flex} gap: 18px; height: 84px; padding: 0 22px; border-radius: 18px; ${o ? 'background: var(--soft); border: 1px solid transparent' : 'border: 1px solid var(--line)'}; text-align: left; margin-bottom: 12px`, { f: () => { st.choice = k; keep(); }, a: ` role="radio" aria-checked="${o}"` }); }).join('')}</div>` + gap(10)
  + cols(2, pick('Audio language', st.audio, [['', 'Any language'], ...LANGUAGES.map((l) => [l.code, l.name])], (v) => { st.audio = v; keep(); }) + pick('Subtitles', st.subs, [['', 'Off'], ...LANGUAGES.map((l) => [l.code, l.name])], (v) => { st.subs = v; keep(); })), bk('indexers') + grow + nx('Set everything up', async () => { go('working'); work(); }));

// ---- 6 the work
const ISO = (c) => { const l = LANGUAGES.find((x) => x.code === c); return l ? l.also.find((x) => x.length === 2) || 'en' : 'en'; };
const country = () => { try { return new Intl.Locale(navigator.language).maximize().region || 'US'; } catch (e) { return 'US'; } };
function plan() {
  const lang = (LANGUAGES.find((l) => l.code === st.audio) || {}).name || '', arr = (s, root) => () => own.post('setup/arr/' + s, { root, choice: st.choice, language: lang }, null, { timeout: 3e5 }), l = [];
  if (linked('jellyfin')) l.push(['Jellyfin', 'Your account and two libraries', async () => {
    S.me = await own.post('setup/jellyfin', { username: st.user, password: st.pass, language: ISO(st.audio || 'eng'), country: country(), movies: st.folders.movies, shows: st.folders.shows }, null, { timeout: 3e5 });
    st.pass = st.pass2 = '';
    pref.audioLanguage = st.audio; pref.autoSubtitles = !!st.subs; if (st.subs) pref.subtitleLanguage = st.subs;
    const u = await jf.get('Users/' + S.me.userId);
    await jf.post('Users/Configuration', { ...u.Configuration, AudioLanguagePreference: st.audio || null, PlayDefaultAudioTrack: !st.audio, SubtitleLanguagePreference: st.subs || null, SubtitleMode: st.subs ? 'Default' : 'None' }, { userId: S.me.userId });
  }]);
  const dl = mergeClients().length ? 'Folder, naming, quality and downloader' : 'Folder, naming and quality';
  if (linked('radarr')) l.push(['Radarr', dl, arr('radarr', st.folders.movies)]);
  if (linked('sonarr')) l.push(['Sonarr', dl, arr('sonarr', st.folders.shows)]);
  if (linked('prowlarr')) l.push(['Prowlarr', 'Indexers, shared with Radarr and Sonarr', () => own.post('setup/prowlarr', {}, null, { timeout: 3e5 })]);
  l.push(['Final check', 'Folders, permissions and a test of every connection', async () => { const bad = (await own.post('setup/check', {}, null, { timeout: 3e5 })).filter((x) => !x.ok); st.warn = bad.map((x) => `${x.name}: ${x.note || 'didn’t pass'}`).join(' '); await own.post('setup/finish', {}); }]);
  return l.map(([name, sub, fn]) => ({ name, sub, fn, at: 0, err: '' }));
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
  return wiz(5, title('Setting everything up', 'This takes a minute or two. You can leave this page open.') + `<div aria-live="polite">${st.jobs.map((j) => `<div style="${flex} gap: 16px; min-height: 68px; border-bottom: 1px solid var(--line)"><span aria-hidden="true"${j.at === 1 ? ' class="spin"' : ''} style="width: 28px; height: 28px; box-sizing: border-box; border-radius: 50%; flex-shrink: 0; ${flex} justify-content: center; ${j.at === 2 ? 'background: var(--accent); color: var(--on)' : j.at === 1 ? 'border: 4px solid var(--accent); border-right-color: transparent' : 'border: 2px solid var(--track)'}">${j.at === 2 ? ic('check', 16) : ''}</span>${j.err ? `<span style="flex-grow: 1; padding: 12px 0; display: flex; flex-direction: column; gap: 4px">${t(j.name, 15, 600)}<span style="font-size: 14px; line-height: 20px; font-weight: 600; color: var(--acc)">${esc(j.err)}</span></span>` : two(j.name, j.sub) + grow}${t(j.err ? 'Stopped' : ['Waiting', 'Working', 'Done'][j.at], 14, 600, 'var(--mut)')}</div>`).join('')}</div>`,
    (bad ? outl('', 'Back', { s: 48, p: 24, f: () => { st.jobs = st.jobs[0].at === 2 ? st.jobs : []; go(st.jobs.length ? 'quality' : 'owner'); } }) : '') + grow + (bad ? nx('Try again', async () => { work(); }) : nx('Next', async () => go('done'), all ? {} : { dis: true })));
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
P.done = () => wiz(6, title('Ready', st.warn ? `Everything is set up, but this didn’t pass its test. ${esc(st.warn)}` : 'Everything passed its test.') + choice('search', 'Add your first movie or show', 'Search by name and press Add.', async () => { await finish('#/movies'); setTimeout(() => { const f = document.getElementById('find'); if (f) f.focus(); }, 400); }) + choice('phone', 'Add a phone or TV', 'Scan one code. The app fills in the rest.', addDevice) + choice('folder', 'Bring in files you already have', 'Plundarr matches what is in your movie and show folders.', async () => go('import')), grow + nx('Open library', () => finish('#/movies')));
P.import = () => wiz(6, title('Files you already have', 'Check the matches, then add them. Files stay where they are.') + haveList('max-height: calc(100vh - 460px); min-height: 200px'), bk('done') + grow + outl('', 'Open library', { s: 48, p: 24, f: () => finish('#/movies') }) + addB({ s: 48, p: 28 }));

// ---- linking servers that already run
const ROW = [['radarr', 'film', 'var(--acc)'], ['sonarr', 'tv', 'var(--acc)'], ['prowlarr', 'indexers', 'var(--pw)'], ['jellyfin', 'screen', 'var(--jf)']];
async function openLink(from) {
  if (!st.servers) { const e = await own.get('engines').catch(() => ({})); st.servers = {}; ROW.forEach(([id]) => { const x = e[id] || {}; st.servers[id] = { host: x.host || '', port: x.port || PORT[id], https: !!x.https, urlBase: x.urlBase || '', key: '', saved: !!x.saved, st: null }; }); }
  if (from) Object.keys(from).forEach((id) => { if (st.servers[id] && from[id].host) Object.assign(st.servers[id], from[id], { st: null }); });
  draw();
  ROW.forEach(([id]) => tryLink(id));
}
const ready = (id) => { const d = st.servers[id]; return d.host.trim() && Number(d.port) && (id === 'jellyfin' || d.key || d.saved); };
async function tryLink(id) {
  const d = st.servers[id];
  if (!ready(id)) { d.st = null; draw(); return; }
  const url = /^(https?):\/\/([^/:]+)(?::(\d+))?(\/.*)?$/i.exec(d.host.trim());
  if (url) { d.https = url[1].toLowerCase() === 'https'; d.host = url[2]; d.port = Number(url[3]) || (d.https ? 443 : 80); d.urlBase = (url[4] || '').replace(/^\/|\/$/g, ''); }
  const n = d.n = (d.n || 0) + 1; d.busy = true; draw();
  const r = await own.post(`engines/${id}/test`, send(id)).catch((e) => ({ ok: false, error: e.message }));
  if (n !== d.n) return;
  d.busy = false; d.st = r; draw();
}
const send = (id) => { const d = st.servers[id]; return { host: d.host.trim(), port: Number(d.port) || 0, https: d.https, urlBase: d.urlBase, key: d.key.trim(), off: false }; };
const later = {}; ROW.forEach(([id]) => { later[id] = debounce(() => tryLink(id), 700); });
const signed = () => S.me && !S.me.setup;
async function saveLinks() { for (const [id] of ROW) { const d = st.servers[id]; if (ready(id) && d.st && d.st.ok) { await own.put('engines/' + id, send(id)); d.saved = true; } } }
function jellyfinSignIn() {
  let user = '', pass = '', err = '';
  const go2 = async () => {
    err = '';
    try {
      await own.put('engines/jellyfin', send('jellyfin'));
      const me = await own.post('login', { username: user.trim(), password: pass }, null, { open: true });
      if (me.role !== 'admin') { err = 'That account isn’t an administrator in Jellyfin.'; await own.post('logout').catch(() => {}); return; }
      S.me = me; close();
    } catch (e) { err = e.message; pass = ''; }
  };
  dialog(() => ({ title: 'Sign in to Jellyfin', sub: 'Use an administrator account. You sign in to Plundarr with it from now on.', w: 460, body: cols(1, inp('Username', user, (v) => { user = v; }, { auto: 'username' }) + inp('Password', pass, (v) => { pass = v; }, { pw: 1, auto: 'current-password', enter: go2, err })), foot: grow + cancel() + primary('', 'Sign in', { f: go2 }) }));
}
function linkWord(id) {
  const d = st.servers[id], r = d.st;
  if (d.busy) return ['Looking', 'off'];
  if (!r) return null;
  if (!r.ok) return [r.error || 'No answer', 1];
  if (id === 'jellyfin') return signed() ? [`Connected, signed in as ${S.me.user}`] : ['Found. Sign in with an administrator account.', 1];
  return ['Connected' + (r.count != null ? ', ' + plural(r.count, id === 'radarr' ? 'movie' : 'show') : '')];
}
P.link = () => wiz(0, title('Link your servers', 'Nothing is moved or changed on them. To undo this later, remove Plundarr.') + (!st.servers ? loading() : ROW.map(([id, g, c]) => {
  const d = st.servers[id], w = linkWord(id), set = (k) => (v) => { d[k] = v; later[id](); };
  return `<div data-key="lk${id}" style="padding: 16px 0; border-bottom: 1px solid var(--line)"><div style="display: grid; grid-template-columns: 44px minmax(0, 1.3fr) 84px minmax(0, 1.2fr); gap: 14px; align-items: end">${tile(g, c, 44)}${inp(NAMES[id] + ' address', d.host, set('host'), { ph: '203.0.113.5 or a name' })}${inp('Port', d.port, set('port'), { num: true })}${id === 'jellyfin' ? `<span>${outl('', signed() ? 'Signed in' : 'Sign in', { s: 44, p: 22, dis: signed() || !d.st || !d.st.ok, f: jellyfinSignIn })}</span>` : inp('API key', d.key, set('key'), { pw: 1, ph: d.saved ? '••••••••••••' : '' })}</div>${w ? `<div style="margin: 10px 0 0 58px">${status(...w)}</div>` : ''}</div>`;
}).join('')), bk('start') + outl('', 'Fill in from a backup file', { s: 48, f: fromFile }) + grow + nx('Next', async () => {
  const s = st.servers, up = (id) => s[id].st && s[id].st.ok;
  if (!up('jellyfin') || !signed()) throw new Error('Link Jellyfin and sign in to it. That account opens Plundarr too.');
  if (!up('radarr') && !up('sonarr')) throw new Error('Link Radarr, Sonarr or both.');
  const bad = ROW.find(([id]) => ready(id) && !up(id)); if (bad) throw new Error(`${NAMES[bad[0]]} doesn’t answer. Fix it, or empty its address to leave it out.`);
  await saveLinks();
  for (const [id] of ROW) if (!s[id].host.trim()) await own.put('engines/' + id, { host: '', port: 0, https: false, urlBase: '', key: '', off: true });
  S.me = await own.get('me'); forget(); go('check');
}, { dis: !st.servers }));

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
  const pr = profiles(), diff = pr.filter((e) => differences(e).length), last = (l) => l.map((x, i) => line(x[0], x[1], x[2], x[3], { min: 72, c: x[4], last: i === l.length - 1 })).join('');
  return wiz(1, title('What we found', 'Your downloaders, folders and quality profiles come from the servers you linked.') + last([
    ['download', plural(c.length, 'downloader'), c.length ? `${and(c.map((x) => x.c.name))}${both().length > 1 ? (c.every((x) => x.on.length > 1) ? `, used by ${c.length > 1 ? 'both' : 'movies and shows'}` : '') : ''}` : 'Add one in Settings, Downloaders', !c.length ? status('None', 1) : found.clients == null ? status('Checking', 'off') : status(found.clients ? 'A test failed' : c.length === 1 ? 'Connected' : c.length === 2 ? 'Both connected' : 'All connected', !!found.clients)],
    ...(linked('prowlarr') ? [['indexers', plural((ix.data || []).length, 'indexer'), 'From Prowlarr', ix.data ? status(stt ? `${stt} failing` : 'No errors', !!stt) : status('Checking', 'off'), 'var(--pw)']] : []),
    ['folder', plural(roots.length, 'folder'), lost.length ? `Jellyfin doesn’t have ${and(lost)}` : roots.length === 2 ? 'Jellyfin can see both' : roots.length ? 'Jellyfin can see them' : 'Add one in Settings, Folders and naming', found.libs == null ? status('Checking', 'off') : status(!roots.length ? 'None' : lost.length ? 'No match' : 'Match', !roots.length || !!lost.length)],
    ['star', plural(pr.length, 'quality profile'), diff.length ? `${diff[0].name} is different in Radarr and Sonarr` : both().length > 1 ? 'The same in Radarr and Sonarr, or used by one' : '', diff.length ? small('Compare', { f: () => compare(diff[0]) }) : status('Fine')],
  ]), bk('link') + grow + nx('Finish', async () => { st.warn = found.clients ? 'A downloader didn’t pass its test. Look in Settings, Downloaders.' : ''; await own.post('setup/finish', {}).catch(() => {}); go('done'); }));
};

export const view = () => P[st.page]();
