// Settings, Plundarr: copying to other devices, backups, and how the servers are doing.
import { esc, draw, toast, close, when, date, clock, bytes, DAYS, pad, daysAgo } from './ui.js';
import { phone, cut2, flex, t, B, bb, box, bar, primary, outl, inp, val, line, table, dialog, cancel, closeB, ask, words, loading, empty } from './kit.js';
import { arrs, own, jf, use, stale, NAMES } from './api.js';
import { S, linked } from './data.js';
import { where, replace } from './shell.js';
import { head, sep, para, bad, cho, both, waiting } from './set-kit.js';
import { addDevice, saveFile, until, failing } from './set-connect.js';
import { newer } from './notify.js';

// ======== copy and back up
/** Opens the browser's file window and hands over what was picked. */
export function pickFile(accept, fn) {
  const i = document.createElement('input');
  i.type = 'file'; i.accept = accept;
  i.onchange = () => { if (i.files[0]) Promise.resolve(fn(i.files[0])).catch((e) => toast(e.message)).then(draw); };
  i.click();
}
/** Reads a backup made by the phone app and gives back its server addresses, asking for the passphrase when it has one. */
export async function openPhoneFile(file, done) {
  let body;
  try { if (file.size > 9e5) throw 0; body = JSON.parse(await file.text()); } catch (e) { throw new Error('That file isn’t a Plundarr backup.'); }
  const r = await own.post('open-backup', { file: body, passphrase: '' });
  if (!r.needsPassphrase) { await done(r.servers); return; }
  let pass = '', err = '';
  const go = async () => { err = ''; let x; try { x = await own.post('open-backup', { file: body, passphrase: pass }); } catch (e) { err = e.message; return; } close(); await done(x.servers); };
  dialog(() => ({ title: 'This backup has a passphrase', w: 500, body: inp('Passphrase', pass, (v) => { pass = v; }, { pw: 1, err, enter: go }), foot: primary('folder', 'Open', { f: go }) + cancel() }));
}
const ORDER = ['radarr', 'sonarr', 'prowlarr', 'jellyfin'];
const at = (a) => `${a.https ? 'https://' : ''}${a.host}:${a.port}`;
async function copyHere(servers) {
  const l = ORDER.filter((id) => servers[id] && servers[id].host);
  if (!l.length) throw new Error('There are no servers in that backup.');
  const now = await own.get('engines'), same = (id) => now[id] && now[id].host === servers[id].host && now[id].port === servers[id].port && !!now[id].https === !!servers[id].https;
  const take = l.filter((id) => id !== 'jellyfin' && !same(id));
  let busy = '';
  dialog(() => ({
    title: 'Copy the setup here', w: 500, sub: 'Plundarr will use these addresses and keys. Nothing changes on the servers themselves.',
    body: l.map((id) => { const no = id === 'jellyfin' || same(id), v = take.includes(id); return B(line(null, NAMES[id], [at(servers[id]), same(id) ? 'Already the same' : id === 'jellyfin' ? 'Change it under Servers' : ''].filter(Boolean).join(' · '), box(v)), 'width: 100%; display: block; text-align: left; border-radius: 12px', { dis: no, l: NAMES[id], a: ` role="checkbox" aria-checked="${v}"`, f: () => { const k = take.indexOf(id); if (k < 0) take.push(id); else take.splice(k, 1); } }); }).join('') + bad(busy),
    foot: primary('copy', 'Copy', { dis: !take.length, f: async () => {
      busy = '';
      const bad = [];
      for (const id of take) { const s = await own.post(`engines/${id}/test`, { ...servers[id], off: false }); if (!s.ok) bad.push(`${NAMES[id]}: ${s.error}`); }
      if (bad.length) { busy = bad.join(' '); return; }
      for (const id of take) await own.put('engines/' + id, { ...servers[id], off: false });
      S.me = await own.get('me'); await stale('plundarr/', ...take.map((id) => id + '/')); close(); toast('Copied');
    } }) + cancel('Leave as it is'),
  }));
}
const EVERY = [['', 'Never'], ['day', 'Every day'], ['week', 'Every week'], ['month', 'Every month']];
const madeAt = (d) => { const x = new Date(d); return `${['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'][x.getDay()]} ${date(x)}, ${clock(x)}`; };
let watching = 0;
function follow() {
  if (watching) return;
  watching = setInterval(async () => { await stale('plundarr/backups'); const b = use('plundarr', 'backups').data; if (b && !b.running) { clearInterval(watching); watching = 0; toast(b.error ? 'The backup failed' : 'Backup made'); draw(); } }, 2500);
}
export async function restoreFrom(fn, from) {
  let state = 'ask', notes = [];
  dialog(() => ({
    title: state === 'done' ? 'Backup restored' : 'Restore this backup?', w: 500, sub: state === 'ask' ? (from ? `Made ${from}. ` : '') + 'Settings and watch history go back to how they were, and later changes are lost. Your movies and shows stay. The servers restart, which takes a few minutes, and you may have to sign in again.' : '',
    body: state === 'busy' ? loading('Restoring. The servers restart, which takes a few minutes.') : state === 'done' ? para('The servers are starting again, so give them a minute. You may have to sign in again.') + notes.map((n) => para(n, 'margin: 10px 0 0')).join('') : '',
    foot: state === 'ask' ? primary('', 'Cancel', { f: () => close() }) + outl('refresh', 'Restore', { f: async () => { state = 'busy'; draw(); try { notes = (await fn()).notes || []; state = 'done'; } catch (e) { state = 'ask'; throw e; } } }) : state === 'done' ? primary('refresh', 'Start again', { f: () => { location.hash = ''; location.reload(); } }) : '',
  }), { firm: true });
}
export const uploadBackup = (file) => own.post('backups/upload', file, null, { timeout: 18e5 });
export const backup = {
  view() {
    const b = use('plundarr', 'backups'), d = b.data;
    if (d && d.running) follow();
    const open = () => pickFile('.json,.plundarr,.zip,application/json,application/zip', async (f) => { if (/\.zip$/i.test(f.name)) await restoreFrom(() => uploadBackup(f)); else await openPhoneFile(f, copyHere); });
    const load = (x) => { const a = document.createElement('a'); a.href = '/plundarr/v1/backups/' + x.name; a.download = x.name; a.click(); };
    return head('Copy and back up') + sep('Another device', '', 0) + line('copy', 'Send', 'Show a code for a phone or TV to scan', bb('', 'Show code', { f: addDevice })) + line('download', 'Copy here', 'Bring the setup from a backup file made by the phone app', bb('folder', 'Choose file', { f: open }))
      + sep('Server backup', bb('folder', d && d.running ? 'Backing up' : 'Back up now', { dis: d && d.running, f: async () => { await own.post('backups', {}); await stale('plundarr/backups'); follow(); } })) + para('Settings and watch history. Your movies and shows are not included.', 'color: var(--fg)')
      + (waiting(b) || (d.error ? bad(`The last backup failed: ${d.error}.`) : '') + cho(null, 'Back up by itself', 'Keeps the last 3', d.every, EVERY, async (v) => { await own.put('backups/schedule', { every: v }); await stale('plundarr/backups'); })
        + (d.list.length ? table('minmax(0, 1fr) 90px 350px', ['Made', 'Size', ''], d.list.map((x) => { const n = madeAt(x.made), r = [n, bytes(x.size), [`<span style="${flex} gap: 8px; margin-left: auto">${bb('download', 'Download', { l: `Download the backup of ${n}`, f: () => load(x) })}${bb('refresh', 'Restore', { l: `Restore the backup of ${n}`, f: () => restoreFrom(() => own.post(`backups/${x.name}/restore`, {}, null, { timeout: 18e5 }), n) })}${bb('trash', 'Delete', { l: `Delete the backup of ${n}`, f: async () => { if (!await ask('Delete this backup?', `Made ${n}.`, ['trash', 'Delete'], { keep: 'Keep it' })) return; await own.del('backups/' + x.name); await stale('plundarr/backups'); } })}</span>`]]; r.key = x.name; return r; }), { rh: 54 }) : para(d.running ? 'Making the first backup.' : 'No backups yet.', 'margin-top: 10px', 'var(--mut)')));
  },
};

// ======== system
const tabs = (v, right = '') => `<div class="tabs">${words([['', 'Overview'], ['tasks', 'Tasks'], ['logs', 'Logs']], v, (k) => replace('#/settings/system' + (k ? '/' + k : '')), { l: 'System', x: 'flex: 1' })}${right}</div>`;
const arrList = () => ['radarr', 'sonarr', 'prowlarr'].filter(linked);
const vers = (v) => String(v || '').split('.').slice(0, 2).join('.');

/** Problems the servers report themselves, the same one said by two of them only once. */
function troubles(down) {
  const away = (s) => down.some((x) => x.id === s), by = (s) => (away(s) ? 'Plundarr' : NAMES[s]);
  const out = [], bad = failing(), ix = bad.length ? use('prowlarr', 'indexer', null, 120000).data || [] : [];
  bad.forEach((b) => { const x = ix.find((y) => y.id === b.indexerId); out.push(['indexers', `${x ? x.name : 'An indexer'} is paused after errors`, `Prowlarr tries it again on its own, ${until(b.disabledTill)}`, 'Open Indexers', '#/settings/indexers', 'var(--pw)']); });
  arrList().forEach((s) => (use(s, 'health', null, 60000).data || []).filter((x) => x.type !== 'ok' && !/^(Application)?Update/.test(x.source) && !(away(s) && x.source === 'ServerAwayCheck')).forEach((x) => {
    if (bad.length && /IndexerStatus|IndexerLongTermStatus/.test(x.source)) return;
    const old = out.find((y) => y.msg === x.message);
    if (old) { if (!old[2].endsWith(by(s))) old[2] += ' and ' + by(s); return; }
    const to = /indexer/i.test(x.source) ? ['indexers', 'Open Indexers', '#/settings/indexers'] : /download|remotepath|import/i.test(x.source) ? ['download', 'Open Downloaders', '#/settings/downloaders'] : /root|recycle|mount/i.test(x.source) ? ['folder', 'Open Folders', '#/settings/folders'] : /list/i.test(x.source) ? ['lists', 'Open Import lists', '#/settings/lists'] : /notification/i.test(x.source) ? ['bell', 'Open Notifications', '#/settings/notifications'] : ['info', '', ''];
    const o = [to[0], x.message, x.source === 'JellyfinFixCheck' ? 'Found in Jellyfin’s own changes' : 'Reported by ' + by(s), to[1], to[2]]; o.msg = x.message; out.push(o);
  }));
  return out;
}
function disks() {
  const roots = both().flatMap((s) => (use(s, 'rootfolder', null, 60000).data || []).map((r) => r.path)), l = [];
  both().forEach((s) => (use(s, 'diskspace', null, 60000).data || []).forEach((d) => {
    if (!(d.totalSpace > 0)) return;
    // The same disk can be shared into a container more than once.
    const o = l.find((x) => x.paths.includes(d.path) || (x.totalSpace === d.totalSpace && Math.abs(x.freeSpace - d.freeSpace) < 5e8));
    if (o) o.paths.push(d.path); else l.push({ ...d, paths: [d.path] });
  }));
  const within = (p, d) => p === d || p.startsWith(d.replace(/\/?$/, '/')), best = (p) => l.flatMap((d) => d.paths.filter((x) => within(p, x)).map((x) => [x.length, d])).sort((a, b) => b[0] - a[0])[0]?.[1];
  roots.forEach((r) => { const d = best(r); if (d) { d.media = true; d.root = d.root || r; } });
  const conf = best('/config'); if (conf) conf.conf = true;
  const many = l.filter((d) => d.media).length > 1;
  l.forEach((d) => { d.name = d.media ? (many ? d.root : !d.conf ? 'Movies and shows' : l.length > 1 ? 'Movies, shows and settings' : 'Everything') : d.conf ? 'Settings and databases' : d.paths.includes('/') ? 'System' : d.path; });
  return l.sort((a, b) => !!b.media - !!a.media || !!b.conf - !!a.conf);
}
function overview() {
  const st = use('plundarr', 'status', null, 60000), up = use('plundarr', 'updates', null, 36e5), down = (st.data ? st.data.servers : []).filter((x) => !x.off && !x.ok), tr = troubles(down), dk = disks(), upd = {};
  arrList().forEach((s) => { upd[s] = (use(s, 'update', null, 36e5).data || []).find((x) => x.latest && !x.installed && x.installable !== false); });
  const word = (n, v) => (n && newer(n, v) ? `*${n} is available` : up.busy && !up.data ? 'Checking' : 'Up to date');
  const names = [['Plundarr', S.me.version, word((up.data || {}).plundarr, S.me.version)], ...(st.data ? st.data.servers : []).filter((x) => !x.off).map((x) => [x.name, vers(x.version) || '–', !x.ok ? '*Not connected' : x.id === 'jellyfin' ? word((up.data || {}).jellyfin, x.version) : upd[x.id] ? `*${upd[x.id].version} is available` : 'Up to date'])];
  const needs = [...down.map((x) => ['servers', `${x.name} didn’t answer`, /^(rad|son)arr$/.test(x.id) ? 'Plundarr does its work until it is back' : x.error || '', 'Open Servers', '#/settings/servers']), ...tr];
  return tabs('') + sep('Needs a look', '', 0) + (needs.map(([, a, b, l, h]) => (phone() ? line('info', a, b, '', { whole: true }) + (l ? `<div style="${flex} padding: 2px 0 10px 40px">${bb('', l, { h })}</div>` : '') : line('info', a, b, l ? bb('', l, { h }) : '', { whole: true }))).join('') || para('Nothing right now.', '', 'var(--mut)'))
    + sep('Disk space') + (waiting(...both().map((s) => use(s, 'diskspace', null, 60000))) || dk.map((d) => `<div style="padding: 4px 0 12px"><div style="${flex}${phone() ? ' flex-wrap: wrap; gap: 0 10px;' : ''} margin-bottom: 9px">${t(d.name, 16.5, 500, '', 'flex: 1')}${t(`${bytes(d.freeSpace)} free of ${bytes(d.totalSpace)}`, 15.5, 400)}</div>${bar(100 * (1 - d.freeSpace / d.totalSpace), 6)}</div>`).join(''))
    + sep('Versions', bb('refresh', 'Check again', { f: async () => { await own.get('updates', { fresh: 1 }).catch(() => {}); await stale('plundarr/updates', 'plundarr/status', ...arrList().map((s) => s + '/update')); toast('Checked'); } }), 8) + (waiting(st) || names.map(([a, b, c]) => line(null, a, '', t(`${b} · ${c.replace('*', '')}`, 15.5, c[0] === '*' ? 600 : 400, c[0] === '*' ? 'var(--fg)' : 'var(--lt)'), { min: 42, w: 500, z: 16.5 })).join(''))
    + para('All five are updated together, after they have been tested as a set. The steps are in the release notes.', 'margin-top: 10px; font-size: 14.5px', 'var(--mut)')
    + sep('Credits') + `<div style="display: flex; align-items: center; gap: 18px; padding: 4px 0 14px"><img src="/tmdb.svg" alt="TMDB" width="56" style="flex: none">${para('This product uses the TMDB API but is not endorsed or certified by TMDB.')}</div>`
    + para('Some show details and episode lists come from TVmaze.com, under CC BY-SA.');
}

// ---- tasks
const NAME = { RssSync: 'Look for new releases', RefreshMovie: 'Refresh movies and shows', RefreshSeries: 'Refresh movies and shows', RefreshMonitoredDownloads: 'Check downloads', ImportListSync: 'Sync import lists', ApplicationIndexerSync: 'Sync indexers to apps', RefreshLibrary: 'Scan media library', TaskExtractMediaSegments: 'Find intros and credits',
  ApplicationCheckUpdate: 'Check for updates', ApplicationUpdateCheck: 'Check for updates', Backup: 'Make their own backup', CheckHealth: 'Check for problems', CleanUpRecycleBin: 'Empty the recycle bin', ClearExpiredCache: 'Clear old cached data', Housekeeping: 'Tidy the database', MessagingCleanup: 'Clear finished commands', RefreshCollections: 'Refresh collections', UpdateSceneMapping: 'Update episode numbering', CleanUpHistory: 'Clear old history', IndexerDefinitionUpdate: 'Update the list of indexers',
  AudioNormalization: 'Even out the volume', CleanActivityLog: 'Clear old activity', DeleteCacheFiles: 'Clear the cache', CleanLogFiles: 'Clear old logs', DeleteTranscodeFiles: 'Clear converted video', DownloadLyrics: 'Download missing lyrics', DownloadSubtitles: 'Download missing subtitles', RefreshChapterImages: 'Make chapter pictures', RefreshTrickplayImages: 'Make preview pictures', KeyframeExtraction: 'Find keyframes', MoveTrickplayImages: 'Move preview pictures', OptimizeDatabaseTask: 'Tidy the database', RefreshInternetChannels: 'Refresh channels', RefreshGuide: 'Refresh the TV guide', RefreshPeople: 'Refresh people', TmdbRefreshUpcomingEpisodes: 'Refresh upcoming episodes', PluginUpdates: 'Update plugins', CleanupUserDataTask: 'Clear leftover user data' };
const MAIN = ['Look for new releases', 'Refresh movies and shows', 'Check downloads', 'Sync import lists', 'Sync indexers to apps', 'Scan media library', 'Find intros and credits'];
const soon = (d) => { const s = (Date.parse(d) - Date.now()) / 1000, day = (x) => { const y = new Date(x); y.setHours(0, 0, 0, 0); return +y; }; if (!d || Number.isNaN(s)) return '–'; if (s < 5) return 'now'; if (s < 90) return `in ${Math.round(s)} s`; if (s < 5400) return `in ${Math.round(s / 60)} min`; const n = Math.round((day(Date.parse(d)) - day(Date.now())) / 864e5); return !n ? `in ${Math.round(s / 3600)} h` : n === 1 ? 'Tomorrow' : n < 7 ? DAYS[new Date(d).getDay()] : date(d); };
const ago = (d) => { const s = (Date.now() - Date.parse(d)) / 1000; if (!d || Number.isNaN(s) || Date.parse(d) < 9e10) return 'Not yet'; return s < 60 ? `${Math.max(1, Math.round(s))} s ago` : s < 3600 ? `${Math.round(s / 60)} min ago` : s < 12 * 3600 || daysAgo(d) === 0 ? `${Math.round(s / 3600)} h ago` : daysAgo(d) === 1 ? 'Yesterday' : date(d); };
/** Jellyfin only says how often a task runs, so the next time is worked out here. */
function nextJf(x) {
  const last = Date.parse((x.LastExecutionResult || {}).EndTimeUtc || '') || Date.now(), l = (x.Triggers || []).map((r) => { const ty = String(r.Type || '').replace('Trigger', ''); if (ty === 'Interval') return Math.max(Date.now() + 5000, last + r.IntervalTicks / 1e4); if (ty !== 'Daily' && ty !== 'Weekly') return null; const d = new Date(); d.setHours(0, 0, 0, 0); let n = +d + r.TimeOfDayTicks / 1e4; const want = ty === 'Weekly' ? ['Sunday', 'Monday', 'Tuesday', 'Wednesday', 'Thursday', 'Friday', 'Saturday'].indexOf(r.DayOfWeek) : -1; for (let i = 0; i < 8 && (n < Date.now() || (want >= 0 && new Date(n).getDay() !== want)); i++) n += 864e5; return n; }).filter(Boolean);
  return l.length ? new Date(Math.min(...l)).toISOString() : null;
}
function taskList() {
  const m = new Map(), put = (name, s, last, next, run, busy) => { const o = m.get(name) || { name, on: [], last: null, next: null, run: [], busy: false }; o.on.push(NAMES[s] || s); if (last && (!o.last || last > o.last)) o.last = last; if (next && (!o.next || next < o.next)) o.next = next; o.run.push(run); o.busy = o.busy || busy; m.set(name, o); };
  arrList().forEach((s) => (use(s, 'system/task', null, 20000).data || []).forEach((x) => put(NAME[x.taskName] || x.name, s, x.lastExecution, x.interval ? x.nextExecution : null, () => arrs[s].post('command', { name: x.taskName }), false)));
  if (linked('jellyfin')) (use('jellyfin', 'ScheduledTasks', null, 20000).data || []).filter((x) => !x.IsHidden).forEach((x) => put(/intro/i.test(x.Key) ? 'Find intros and credits' : NAME[x.Key] || x.Name, 'jellyfin', (x.LastExecutionResult || {}).EndTimeUtc, nextJf(x), () => jf.post('ScheduledTasks/Running/' + x.Id), x.State !== 'Idle'));
  return m;
}
let all = false, tick = 0, only = '';
const nextOwn = (every, last) => { if (!every) return null; const d = new Date(last || Date.now()); d.setHours(3, 0, 0, 0); while (+d <= +new Date(last || Date.now()) || (every === 'week' && d.getDay()) || (every === 'month' && d.getDate() !== 1)) d.setDate(d.getDate() + 1); return d.toISOString(); };
function tasks() {
  const m = taskList(), b = use('plundarr', 'backups', null, 60000).data, w = waiting(...arrList().map((s) => use(s, 'system/task', null, 20000)), ...(linked('jellyfin') ? [use('jellyfin', 'ScheduledTasks', null, 20000)] : []));
  const main = MAIN.filter((n) => m.has(n)).map((n) => m.get(n)), rest = [...m.values()].filter((x) => !MAIN.includes(x.name)).sort((a, z) => a.name.localeCompare(z.name));
  const mine = { name: 'Back up', on: ['All servers'], last: b && b.list[0] && b.list[0].made, next: b && nextOwn(b.every, b.list[0] && b.list[0].made), run: [() => own.post('backups', {})], busy: b && b.running };
  const go = async (x) => { for (const f of x.run) await f(); toast(`Started: ${x.name}`); setTimeout(() => stale(...arrList().map((s) => s + '/system/task'), 'jellyfin/ScheduledTasks', 'plundarr/backups'), 2500); };
  const row = (x) => { const r = [x.name, x.on.length > 2 && !only ? `${x.on.length} servers` : x.on.join(', '), ago(x.last), x.busy ? 'Running' : soon(x.next), [bb('play', 'Run', { l: 'Run now: ' + x.name, x: 'margin-left: auto', dis: x.busy, f: () => go(x) })]]; r.key = x.name; return r; }, fits = (x) => !only || x.on.includes(only) || x === mine;
  return tabs('tasks', val(only, [['', 'All servers'], ...[...arrList(), ...(linked('jellyfin') ? ['jellyfin'] : [])].map((s) => [NAMES[s], NAMES[s]])], (v) => { only = v; }, { l: 'Server', w: 240 })) + (w || table('minmax(0, 300fr) minmax(0, 150fr) minmax(0, 140fr) minmax(0, 110fr) 90px', ['Task', 'Runs on', 'Last run', 'Next run', ''], [...main, mine, ...(all || only ? rest : [])].filter(fits).map(row), { rh: 62 }) + (only ? '' : `<div style="padding-top: 10px">${bb(all ? 'up' : 'down', all ? 'Show fewer' : `Show ${rest.length} more`, { f: () => { all = !all; } })}</div>`));
}

// ---- logs
const f = { s: '', l: '' }, LV = { info: 'Info', warn: 'Warning', warning: 'Warning', error: 'Error', fatal: 'Error', debug: 'Debug', trace: 'Debug', critical: 'Error', information: 'Info' };
function lines() {
  const out = [], put = (s, time, level, msg, extra) => out.push({ s, at: Date.parse(time), l: LV[String(level).toLowerCase()] || 'Info', msg: String(msg || ''), extra });
  arrList().forEach((s) => ((use(s, 'log', { page: 1, pageSize: 200, sortKey: 'time', sortDirection: 'descending' }, 15000).data || {}).records || []).forEach((x) => put(NAMES[s], x.time, x.level, x.message, x.exception)));
  if (linked('jellyfin')) ((use('jellyfin', 'System/ActivityLog/Entries', { limit: 200 }, 15000).data || {}).Items || []).forEach((x) => put('Jellyfin', x.Date, x.Severity, x.Name, x.ShortOverview));
  (use('plundarr', 'logs', null, 15000).data || []).forEach((x) => put('Plundarr', x.time, x.level, x.message));
  return out.filter((x) => (!f.s || x.s === f.s) && (!f.l || (f.l === 'bad' ? x.l === 'Warning' || x.l === 'Error' : x.l === 'Error'))).sort((a, b) => b.at - a.at);
}
const hms = (n) => { const d = new Date(n); return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`; };
let shownN = 100;
function logs() {
  const l = lines(), day = (n) => new Date(n).toDateString(), today = day(Date.now()), list = l.slice(0, shownN), one = (x) => dialog(() => ({ title: `${x.s}, ${when(x.at)}`, w: 760, body: `<pre class="scroll" style="margin: 0; max-height: 420px; white-space: pre-wrap; overflow-wrap: anywhere; font: inherit; font-size: 15.5px; line-height: 1.5; user-select: text">${esc(x.msg + (x.extra ? '\n\n' + x.extra : ''))}</pre>`, foot: closeB() }));
  const save = () => saveFile(new Blob([l.map((x) => `${new Date(x.at).toISOString()} ${x.s} ${x.l} ${x.msg}`).join('\r\n')], { type: 'text/plain' }), `plundarr-log-${new Date().toISOString().slice(0, 10)}.txt`);
  return tabs('logs', val(f.l, [['', 'Every message'], ['bad', 'Warnings and errors'], ['error', 'Errors']], (v) => { f.l = v; shownN = 100; }, { l: 'Level', w: 240 }) + val(f.s, [['', 'All servers'], ...['Radarr', 'Sonarr', 'Prowlarr', 'Jellyfin'].filter((x) => linked(x.toLowerCase())).map((x) => [x, x]), ['Plundarr', 'Plundarr']], (v) => { f.s = v; shownN = 100; }, { l: 'Server', w: 240 }) + bb('download', 'Save', { f: save }))
    + (phone() && list.length ? `<div>${list.map((x, i) => `<div data-key="${x.at + x.s + i}" class="row">${B(`<span style="font-size: 14.5px; color: var(--mut)">${esc([day(x.at) === today ? hms(x.at) : date(x.at), x.s, x.l].join(' · '))}</span>${cut2(x.msg.split('\n')[0], 15.5, 400, x.l === 'Error' ? 'var(--bad)' : 'var(--fg)')}`, 'width: 100%; min-height: 60px; padding: 8px 0; box-sizing: border-box; display: flex; flex-direction: column; gap: 3px; text-align: left; border-radius: 10px', { f: () => one(x) })}</div>`).join('')}</div>` + (l.length > shownN ? `<div style="padding-top: 12px">${bb('down', 'Show more', { f: () => { shownN += 200; } })}</div>` : '') : list.length ? table('90px 100px 90px minmax(0, 1fr)', ['Time', 'Server', 'Level', 'Message'], list.map((x, i) => { const first = x.msg.split('\n')[0], r = [[`<span title="${esc(when(x.at))}" style="font-size: 16px; font-weight: 500">${day(x.at) === today ? hms(x.at) : date(x.at)}</span>`], x.s, x.l, [B(`<span class="cut" style="display: block; font-size: 15.5px; white-space: nowrap; color: ${x.l === 'Error' ? 'var(--bad)' : 'var(--lt)'}">${esc(first)}</span>`, 'width: 100%; min-height: 48px; text-align: left', { f: () => one(x) })]]; r.key = x.at + x.s + i; return r; }), { rh: 56 }) + (l.length > shownN ? `<div style="padding-top: 12px">${bb('down', 'Show more', { f: () => { shownN += 200; } })}</div>` : '') : empty('Nothing here', 'Messages from the servers show up here.'));
}
export const system = {
  open() { if (!tick) tick = setInterval(() => { if (document.hidden) return; const w = where(); if (w.args[1] === 'tasks') stale(...arrList().map((s) => s + '/system/task'), 'jellyfin/ScheduledTasks'); else if (w.args[1] === 'logs' && !document.querySelector('[data-layer]')) stale(...arrList().map((s) => s + '/log'), 'jellyfin/System/ActivityLog', 'plundarr/logs'); }, 20000); },
  close() { clearInterval(tick); tick = 0; },
  view: (args) => head('System') + (args[0] === 'tasks' ? tasks() : args[0] === 'logs' ? logs() : overview()),
};
