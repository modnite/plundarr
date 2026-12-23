// Settings, Plundarr: copying to other devices, backups, and how the servers are doing.
import { esc, draw, toast, close, when, date, clock, bytes, DAYS, on, pad } from './ui.js';
import { ic, flex, grow, t, bar, primary, outl, small, icb, inp, val, line, table, dialog, cancel, ask, seg, loading } from './kit.js';
import { arrs, own, jf, use, stale, NAMES } from './api.js';
import { S, linked } from './data.js';
import { where } from './shell.js';
import { head, sep, para, more, both, waiting } from './set-kit.js';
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
  dialog(() => ({ title: 'This backup has a passphrase', w: 460, body: inp('Passphrase', pass, (v) => { pass = v; }, { pw: 1, err, enter: go }), foot: grow + cancel() + primary('', 'Open', { f: go }) }));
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
    title: 'Copy the setup here', w: 560, sub: 'Plundarr will use these addresses and keys. Nothing changes on the servers themselves.',
    body: l.map((id, i) => line(null, NAMES[id], at(servers[id]), same(id) ? t('Already the same', 14, 500, 'var(--mut)') : small(take.includes(id) ? 'Copy' : 'Leave as it is', { on: take.includes(id), f: () => { const k = take.indexOf(id); if (k < 0) take.push(id); else take.splice(k, 1); } }), { last: i === l.length - 1 })).join('') + (busy ? para(busy, 'margin: 12px 0 0; font-weight: 600', 'var(--acc)') : ''),
    foot: grow + cancel() + primary('', 'Copy', { dis: !take.length, f: async () => {
      busy = '';
      const bad = [];
      for (const id of take) { const s = await own.post(`engines/${id}/test`, { ...servers[id], off: false }); if (!s.ok) bad.push(`${NAMES[id]}: ${s.error}`); }
      if (bad.length) { busy = bad.join(' '); return; }
      for (const id of take) await own.put('engines/' + id, { ...servers[id], off: false });
      S.me = await own.get('me'); await stale('plundarr/', ...take.map((id) => id + '/')); close(); toast('Copied');
    } }),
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
    title: state === 'done' ? 'Backup restored' : 'Restore this backup?', w: 520, sub: state === 'ask' ? (from ? `Made ${from}. ` : '') + 'Settings and watch history in Plundarr, Radarr, Sonarr, Prowlarr and Jellyfin go back to how they were. Later changes are lost. Movies and shows on the disk stay as they are.' : '',
    body: state === 'busy' ? loading('Restoring. The servers restart, which takes a few minutes.') : state === 'done' ? para('The servers are starting again, so give them a minute. You may have to sign in again.') + notes.map((n) => para(n, 'margin: 10px 0 0')).join('') : '',
    foot: state === 'ask' ? grow + cancel() + primary('', 'Restore', { f: async () => { state = 'busy'; draw(); try { notes = (await fn()).notes || []; state = 'done'; } catch (e) { state = 'ask'; throw e; } } }) : state === 'done' ? grow + primary('', 'Start again', { f: () => { location.hash = ''; location.reload(); } }) : '',
  }), { firm: true });
}
export const uploadBackup = (file) => own.post('backups/upload', file, null, { timeout: 18e5 });
export const backup = {
  view() {
    const b = use('plundarr', 'backups'), d = b.data;
    if (d && d.running) follow();
    const open = () => pickFile('.json,.plundarr,.zip,application/json,application/zip', async (f) => { if (/\.zip$/i.test(f.name)) await restoreFrom(() => uploadBackup(f)); else await openPhoneFile(f, copyHere); });
    return head('Copy and back up', '') + sep('Another device', '', 0) + line('share', 'Send', 'Show a code for a phone or TV to scan', outl('', 'Show code', { s: 40, p: 18, f: addDevice })) + line('copy', 'Copy here', 'Bring the setup from a backup file made by the phone app', outl('', 'Choose file', { s: 40, p: 18, f: open }), { last: 1 })
      + sep('Server backup', primary(ic('download', 18), d && d.running ? 'Backing up' : 'Back up now', { s: 40, p: 18, dis: d && d.running, f: async () => { await own.post('backups', {}); await stale('plundarr/backups'); follow(); } })) + para('Settings and watch history from Plundarr, Radarr, Sonarr, Prowlarr and Jellyfin. Your movies and shows are not included.', 'margin: 0 0 8px')
      + (waiting(b) || (d.error ? para(`The last backup failed: ${d.error}.`, 'margin: 0 0 8px; font-weight: 600', 'var(--acc)') : '') + line(null, 'Back up by itself', 'Keeps the last 3', val(d.every, EVERY, async (v) => { await own.put('backups/schedule', { every: v }); await stale('plundarr/backups'); }, { l: 'Back up by itself' }))
        + (d.list.length ? table('minmax(0, 1fr) 120px 300px', ['Made', 'Size', ''], d.list.map((x) => { const r = [[t(madeAt(x.made), 15, 600)], bytes(x.size), [`<span style="${flex} gap: 8px; margin-left: auto">${small('Download', { f: () => { const a = document.createElement('a'); a.href = '/plundarr/v1/backups/' + x.name; a.download = x.name; a.click(); } })}${small('Restore', { f: () => restoreFrom(() => own.post(`backups/${x.name}/restore`, {}, null, { timeout: 18e5 }), madeAt(x.made)) })}${icb('trash', 'Delete backup', { g: 19, f: async () => { if (!await ask('Delete this backup?', madeAt(x.made), 'Delete')) return; await own.del('backups/' + x.name); await stale('plundarr/backups'); } })}</span>`]]; r.key = x.name; return r; }), { rh: 60 }) : para(d.running ? 'Making the first backup.' : 'No backups yet.', 'margin: 16px 0 0', 'var(--mut)')));
  },
};

// ======== system
const TABS = [['', 'Overview', '#/settings/system'], ['tasks', 'Tasks', '#/settings/system/tasks'], ['logs', 'Logs', '#/settings/system/logs']];
const tabs = (i, x) => seg(TABS, i, null, { x: `width: 360px; ${x || 'margin-bottom: 20px'}`, l: 'System' });
const arrList = () => ['radarr', 'sonarr', 'prowlarr'].filter(linked);
const vers = (v) => String(v || '').split('.').slice(0, 2).join('.');

/** Problems the servers report themselves, the same one said by two of them only once. */
function troubles() {
  const out = [], bad = failing(), ix = bad.length ? use('prowlarr', 'indexer', null, 120000).data || [] : [];
  bad.forEach((b) => { const x = ix.find((y) => y.id === b.indexerId); out.push(['indexers', `${x ? x.name : 'An indexer'} is paused after errors`, `Prowlarr tries it again on ${until(b.disabledTill)}`, 'Open Indexers', '#/settings/indexers', 'var(--pw)']); });
  arrList().forEach((s) => (use(s, 'health', null, 60000).data || []).filter((x) => x.type !== 'ok' && !/^(Application)?Update/.test(x.source)).forEach((x) => {
    if (bad.length && /IndexerStatus|IndexerLongTermStatus/.test(x.source)) return;
    const old = out.find((y) => y.msg === x.message);
    if (old) { old[2] += ' and ' + NAMES[s]; return; }
    const to = /indexer/i.test(x.source) ? ['indexers', 'Open Indexers', '#/settings/indexers'] : /download|remotepath|import/i.test(x.source) ? ['download', 'Open Downloaders', '#/settings/downloaders'] : /root|recycle|mount/i.test(x.source) ? ['folder', 'Open Folders', '#/settings/folders'] : /list/i.test(x.source) ? ['lists', 'Open Import lists', '#/settings/lists'] : /notification/i.test(x.source) ? ['bell', 'Open Notifications', '#/settings/notifications'] : ['info', '', ''];
    const o = [to[0], x.message, 'Reported by ' + NAMES[s], to[1], to[2]]; o.msg = x.message; out.push(o);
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
  const st = use('plundarr', 'status', null, 60000), up = use('plundarr', 'updates', null, 36e5), tr = troubles(), dk = disks(), upd = {};
  arrList().forEach((s) => { upd[s] = (use(s, 'update', null, 36e5).data || []).find((x) => x.latest && !x.installed && x.installable !== false); });
  const down = (st.data ? st.data.servers : []).filter((x) => !x.off && !x.ok);
  const word = (n, v) => (n && newer(n, v) ? `[${n} is available` : up.busy && !up.data ? 'Checking' : 'Up to date');
  const cell = (s) => (s[0] === '[' ? [t(s.slice(1), 14, 600, 'var(--acc)')] : s);
  const names = [['Plundarr', S.me.version, word((up.data || {}).plundarr, S.me.version)], ...(st.data ? st.data.servers : []).filter((x) => !x.off).map((x) => [x.name, vers(x.version) || '–', !x.ok ? '[Not connected' : x.id === 'jellyfin' ? word((up.data || {}).jellyfin, x.version) : upd[x.id] ? `[${upd[x.id].version} is available` : 'Up to date'])];
  const needs = [...down.map((x) => ['servers', `${x.name} didn’t answer`, x.error || '', 'Open Servers', '#/settings/servers']), ...tr];
  return tabs('') + `<h3 style="margin: 0; font-size: 16px; font-weight: 700">Needs a look</h3>` + (needs.length ? needs.map(([g, a, b, l, h, c], i) => line(g, a, b, l ? outl('', l, { s: 40, p: 16, h }) : '', { c, last: i === needs.length - 1 })).join('') : para('Nothing right now.', 'margin: 10px 0 0', 'var(--mut)'))
    + sep('Disk space') + (waiting(...both().map((s) => use(s, 'diskspace', null, 60000))) || dk.map((d) => `<div style="padding: 14px 0; border-bottom: 1px solid var(--line); display: flex; flex-direction: column; gap: 10px"><span style="${flex}">${t(d.name, 15, 600)}${grow}${t(`${bytes(d.freeSpace)} free of ${bytes(d.totalSpace)}`, 14, 500, 'var(--mut)')}</span>${bar(100 * (1 - d.freeSpace / d.totalSpace), 6)}</div>`).join(''))
    + sep('Versions', outl(ic('refresh', 18), 'Check again', { s: 40, p: 16, f: async () => { await own.get('updates', { fresh: 1 }).catch(() => {}); await stale('plundarr/updates', 'plundarr/status', ...arrList().map((s) => s + '/update')); toast('Checked'); } })) + (waiting(st) || table('minmax(0, 1fr) 120px minmax(0, 1.4fr)', ['', 'Version', ''], names.map(([a, b, c]) => [[t(a, 15, 600)], b, cell(c)]), { rh: 46 }))
    + para('All five are updated together, after they have been tested as a set. The steps are in the release notes.', 'margin: 14px 0 0', 'var(--mut)');
}

// ---- tasks
const NAME = { RssSync: 'Look for new releases', RefreshMovie: 'Refresh movies and shows', RefreshSeries: 'Refresh movies and shows', RefreshMonitoredDownloads: 'Check downloads', ImportListSync: 'Sync import lists', ApplicationIndexerSync: 'Sync indexers to apps', RefreshLibrary: 'Scan media library', TaskExtractMediaSegments: 'Find intros and credits',
  ApplicationCheckUpdate: 'Check for updates', ApplicationUpdateCheck: 'Check for updates', Backup: 'Make their own backup', CheckHealth: 'Check for problems', CleanUpRecycleBin: 'Empty the recycle bin', ClearExpiredCache: 'Clear old cached data', Housekeeping: 'Tidy the database', MessagingCleanup: 'Clear finished commands', RefreshCollections: 'Refresh collections', UpdateSceneMapping: 'Update episode numbering', CleanUpHistory: 'Clear old history', IndexerDefinitionUpdate: 'Update the list of indexers',
  AudioNormalization: 'Even out the volume', CleanActivityLog: 'Clear old activity', DeleteCacheFiles: 'Clear the cache', CleanLogFiles: 'Clear old logs', DeleteTranscodeFiles: 'Clear converted video', DownloadLyrics: 'Download missing lyrics', DownloadSubtitles: 'Download missing subtitles', RefreshChapterImages: 'Make chapter pictures', RefreshTrickplayImages: 'Make preview pictures', KeyframeExtraction: 'Find keyframes', MoveTrickplayImages: 'Move preview pictures', OptimizeDatabaseTask: 'Tidy the database', RefreshInternetChannels: 'Refresh channels', RefreshGuide: 'Refresh the TV guide', RefreshPeople: 'Refresh people', TmdbRefreshUpcomingEpisodes: 'Refresh upcoming episodes', PluginUpdates: 'Update plugins', CleanupUserDataTask: 'Clear leftover user data' };
const MAIN = ['Look for new releases', 'Refresh movies and shows', 'Check downloads', 'Sync import lists', 'Sync indexers to apps', 'Scan media library', 'Find intros and credits'];
const soon = (d) => { const s = (Date.parse(d) - Date.now()) / 1000, day = (x) => { const y = new Date(x); y.setHours(0, 0, 0, 0); return +y; }; if (!d || Number.isNaN(s)) return '–'; if (s < 5) return 'now'; if (s < 90) return `in ${Math.round(s)} s`; if (s < 5400) return `in ${Math.round(s / 60)} min`; const n = Math.round((day(Date.parse(d)) - day(Date.now())) / 864e5); return !n ? `in ${Math.round(s / 3600)} h` : n === 1 ? 'Tomorrow' : n < 7 ? DAYS[new Date(d).getDay()] : date(d); };
const ago = (d) => { const s = (Date.now() - Date.parse(d)) / 1000; if (!d || Number.isNaN(s) || Date.parse(d) < 9e10) return 'Not yet'; return s < 60 ? `${Math.max(1, Math.round(s))} s ago` : s < 3600 ? `${Math.round(s / 60)} min ago` : when(d); };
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
let all = false, tick = 0;
const nextOwn = (every, last) => { if (!every) return null; const d = new Date(last || Date.now()); d.setHours(3, 0, 0, 0); while (+d <= +new Date(last || Date.now()) || (every === 'week' && d.getDay()) || (every === 'month' && d.getDate() !== 1)) d.setDate(d.getDate() + 1); return d.toISOString(); };
function tasks() {
  const m = taskList(), b = use('plundarr', 'backups', null, 60000).data, w = waiting(...arrList().map((s) => use(s, 'system/task', null, 20000)), ...(linked('jellyfin') ? [use('jellyfin', 'ScheduledTasks', null, 20000)] : []));
  const main = MAIN.filter((n) => m.has(n)).map((n) => m.get(n)), rest = [...m.values()].filter((x) => !MAIN.includes(x.name)).sort((a, z) => a.name.localeCompare(z.name));
  const mine = { name: 'Back up', on: ['All servers'], last: b && b.list[0] && b.list[0].made, next: b && nextOwn(b.every, b.list[0] && b.list[0].made), run: [() => own.post('backups', {})], busy: b && b.running };
  const go = async (x) => { for (const f of x.run) await f(); toast(`Started: ${x.name}`); setTimeout(() => stale(...arrList().map((s) => s + '/system/task'), 'jellyfin/ScheduledTasks', 'plundarr/backups'), 2500); };
  const row = (x) => { const r = [[t(x.name, 15, 600)], x.on.join(', '), ago(x.last), x.busy ? 'Running' : soon(x.next), [small('Run now', { dis: x.busy, f: () => go(x) })]]; r.key = x.name; return r; };
  return tabs('tasks') + (w || table('minmax(0, 1.8fr) minmax(0, 1fr) 130px 130px 110px', ['Task', 'Runs on', 'Last run', 'Next run', ''], [...main, mine, ...(all ? rest : [])].map(row), { rh: 62 }) + `<div style="padding-top: 10px">${more(all ? 'Fewer tasks' : `${rest.length} more`, all, () => { all = !all; })}</div>`);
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
const mono = (s, c = 'var(--sub)', x = '') => `<span style="font-family: ui-monospace, Consolas, monospace; font-size: 13px; color: ${c}; white-space: nowrap; ${x}">${esc(s)}</span>`;
let shownN = 100;
function logs() {
  const l = lines(), day = (n) => new Date(n).toDateString(), today = day(Date.now()), list = l.slice(0, shownN), one = (x) => dialog(() => ({ title: `${x.s}, ${when(x.at)}`, w: 760, body: `<pre class="scroll" style="margin: 0; max-height: 420px; white-space: pre-wrap; overflow-wrap: anywhere; font: 13px/20px ui-monospace, Consolas, monospace; user-select: text">${esc(x.msg + (x.extra ? '\n\n' + x.extra : ''))}</pre>`, foot: grow + cancel('Close') }));
  const save = () => saveFile(new Blob([l.map((x) => `${new Date(x.at).toISOString()} ${x.s} ${x.l} ${x.msg}`).join('\r\n')], { type: 'text/plain' }), `plundarr-log-${new Date().toISOString().slice(0, 10)}.txt`);
  return `<div style="${flex} gap: 10px; margin-bottom: 14px">${tabs('logs', ' ')}${grow}${val(f.s, [['', 'All servers'], ...['Radarr', 'Sonarr', 'Prowlarr', 'Jellyfin'].filter((x) => linked(x.toLowerCase())).map((x) => [x, x]), ['Plundarr', 'Plundarr']], (v) => { f.s = v; shownN = 100; }, { l: 'Server' })}${val(f.l, [['', 'Everything'], ['bad', 'Warnings and errors'], ['error', 'Errors']], (v) => { f.l = v; shownN = 100; }, { l: 'Level', w: 230 })}${outl(ic('download', 18), 'Download', { s: 40, p: 16, f: save })}</div>`
    + (list.length ? table('90px 90px 90px minmax(0, 1fr)', [[`Time`, true], 'Server', 'Level', 'Message'], list.map((x, i) => { const r = [[mono(hms(x.at), 'var(--sub)', '') + ''], [t(x.s, 14, 600)], [t(x.l, 14, 600, x.l === 'Info' || x.l === 'Debug' ? 'var(--mut)' : 'var(--acc)')], [`<span${on('c', () => one(x))} title="${day(x.at) !== today ? esc(when(x.at)) : ''}" style="min-width: 0; overflow: hidden; text-overflow: ellipsis; cursor: pointer">${mono(x.msg.split('\n')[0], 'var(--fg)')}</span>`]]; r.key = x.at + x.s + i; return r; }), { rh: 50 }) + (l.length > shownN ? `<div style="padding-top: 12px">${more('Show more', false, () => { shownN += 200; })}</div>` : '') : para('Nothing here.', 'margin: 16px 0', 'var(--mut)'));
}
export const system = {
  open() { if (!tick) tick = setInterval(() => { if (document.hidden) return; const w = where(); if (w.args[1] === 'tasks') stale(...arrList().map((s) => s + '/system/task'), 'jellyfin/ScheduledTasks'); else if (w.args[1] === 'logs' && !document.querySelector('[data-layer]')) stale(...arrList().map((s) => s + '/log'), 'jellyfin/System/ActivityLog', 'plundarr/logs'); }, 20000); },
  close() { clearInterval(tick); tick = 0; },
  view: (args) => head('System') + (args[0] === 'tasks' ? tasks() : args[0] === 'logs' ? logs() : overview()),
};
