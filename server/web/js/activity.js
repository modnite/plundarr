// Activity: the queue, the calendar, history and the blocklist.
import { draw, bytes, plural, clock, when, date, dayStart, toast, close, MONTHS, DAYS, daysAgo } from './ui.js';
import { ic, flex, t, cut, B, sw, box, bar, grow, primary, outl, small, icb, backT, thumb, wide, lab, seg, line, table, status, two, menu, rows, dialog, cancel, val, loading, empty, ask, tick } from './kit.js';
import { S, can, linked, itemOf, arrOf, serverOf, serverName, loadQueue, epCode, loadLibrary, cleanIndexer } from './data.js';
import { use, need, stale, command, radarr, sonarr } from './api.js';
import { topbar } from './shell.js';
import { selectButton, bulkBar } from './bulk.js';
import { remoteView, remoteOpen, remoteClose } from './remote.js';

const TABS = { '': 'Queue', calendar: 'Calendar', history: 'History', blocklist: 'Blocklist' };
const act = (at, right, body) => {
  const n = S.queue.filter((x) => x.phase !== 'imported').length;
  return topbar(backT('Activity'), { on: 'activity' }) + `<div style="${flex} gap: 12px; padding: 0 48px 18px">${seg(Object.keys(TABS).map((k) => [k, k === '' && n ? 'Queue ' + n : TABS[k], '#/activity' + (k ? '/' + k : '')]), at, null, { x: 'width: 480px' })}${grow}${right}</div>${body}<div style="height: 48px"></div>`;
};
const remoteB = () => (linked('jellyfin') ? outl(ic('remote', 20), 'Jellyfin remote', { h: '#/activity/remote', p: 18 }) : '');
const problems = (errs) => Object.keys(errs).map((s) => `<div style="padding: 0 48px 14px">${status(`${s === 'radarr' ? 'Radarr' : 'Sonarr'} didn’t answer. ${errs[s].message}`, 1)}</div>`).join('');

// ---- queue
const st = { show: '', at: null, sel: null };
const metaOf = (q) => {
  if (q.phase === 'delayed') return [q.quality, q.size ? bytes(q.size) : '', q.until ? 'Waiting for a better release until ' + (daysAgo(q.until) === 0 ? clock(q.until) : when(q.until)) : 'Delayed'].filter(Boolean).join(' · ');
  if (q.phase === 'downloading') return [q.quality, q.size ? bytes(q.size) : '', q.left || Math.round(q.percent) + '%'].filter(Boolean).join(' · ');
  return [q.word, q.attention ? q.messages[0] : [q.quality, q.size ? bytes(q.size) : ''].filter(Boolean).join(' · ')].filter(Boolean).join(' · ');
};
const done = (q) => ['importPending', 'importBlocked', 'completed', 'warning'].includes(q.phase) && !!q.downloadId;
const why = (q) => {
  const s = serverName(q.kind);
  if (q.messages.length) return q.messages.join('\n');
  return { downloading: '', queued: `${q.client || 'The downloader'} has it and will start it when there is room.`, paused: `Paused in ${q.client || 'the downloader'}.`, delayed: `A delay profile in ${s} waits before it picks a release.`, clientUnavailable: `${s} can’t reach ${q.client || 'the downloader'}.`, importPending: `Finished. ${s} picks it up in a moment.`, importing: `${s} is moving the file into the library.`, importBlocked: `${s} found the file but could not match it.`, failed: 'The download failed.', failedPending: 'The download failed.', completed: 'Finished downloading.' }[q.phase] || '';
};
const pathTo = (q) => (q.itemId ? `#/${q.kind}/${q.itemId}` : null);
async function grabNow(list) {
  for (const k of ['movie', 'show']) { const ids = list.filter((q) => q.kind === k).flatMap((q) => q.ids); if (ids.length) await arrOf(k).post('queue/grab/bulk', { ids }); }
  toast(list.length === 1 ? 'Grabbing ' + list[0].title : `Grabbing ${list.length} releases`); st.sel = null; setTimeout(() => loadQueue(true), 1500);
}
async function drop(list, o) {
  for (const k of ['movie', 'show']) { const ids = list.filter((q) => q.kind === k).flatMap((q) => q.ids); if (ids.length) await arrOf(k).del('queue/bulk', { removeFromClient: o.client, blocklist: o.block, skipRedownload: o.skip }, { ids }); }
  st.sel = null; st.at = null;
  await loadQueue(true);
}
const blockAndSearch = async (list) => { if (list.length > 1 && !(await ask(`Block ${list.length} releases?`, 'They are removed from the downloader, won’t be picked again, and new ones are searched for.', 'Block & search'))) return; await drop(list, { client: true, block: true, skip: false }); toast(list.length === 1 ? `Blocked. Searching for another ${list[0].title}.` : 'Blocked. Searching for others.'); };
function removeFromQueue(list) {
  const o = { client: true, block: false, skip: false }, one = list.length === 1 ? list[0] : null, from = [...new Set(list.map((q) => q.client).filter(Boolean))];
  const waiting = list.every((q) => q.phase === 'delayed');
  dialog(() => ({
    title: 'Remove from queue', sub: one ? one.title : plural(list.length, 'download'), w: 520,
    body: (waiting ? '' : line(null, 'Delete the download too', from.length ? 'Removes it from ' + from.join(' and ') : '', sw(o.client, 'Delete the download too', (v) => { o.client = v; }))) + line(null, 'Blocklist this release', 'It will not be picked again', sw(o.block, 'Blocklist this release', (v) => { o.block = v; }))
      + line(null, 'Don’t search for a replacement', '', sw(o.skip || !o.block, 'Don’t search for a replacement', (v) => { o.skip = v; }, { dis: !o.block }), { last: 1, min: 56 }),
    foot: grow + cancel() + primary('', 'Remove', { f: async () => { await drop(list, o); close(); toast('Removed'); } }),
  }));
}
const queueMenu = (q, el) => menu(el, 300, () => rows([
  pathTo(q) && [q.kind === 'movie' ? 'film' : 'tv', 'Open ' + q.name, () => { location.hash = pathTo(q); }, { go: 1 }],
  q.phase === 'delayed' && can('admin') && ['download', 'Grab now', () => grabNow([q])],
  done(q) && can('admin') && ['folder', 'Import by hand', () => manualImport(q), { go: 1 }],
  can('admin') && ['refresh', 'Block & search', () => blockAndSearch([q])],
  can('admin') && ['trash', 'Remove', () => removeFromQueue([q]), { go: 1 }],
]), { align: 'right' });
function row(q) {
  const picked = st.sel && st.sel.has(q.key), on = st.sel ? picked : st.at === q.key;
  const text = `${thumb(q.poster, q.name, 48)}<span style="flex-grow: 1; min-width: 0; display: flex; flex-direction: column; gap: 8px">${cut(q.title, 16, 600)}${cut(metaOf(q), 14, 500, 'var(--mut)')}${q.phase === 'downloading' ? bar(q.percent, 4) : ''}</span>`;
  const right = st.sel ? '' : q.phase === 'delayed' && can('admin') ? small('Grab now', { f: () => grabNow([q]) }) : q.phase === 'importBlocked' && done(q) && can('admin') ? small('Import by hand', { on: 1, f: () => manualImport(q) }) : icb('more', 'More for ' + q.title, { f: (e, el) => queueMenu(q, el) });
  return `<div data-key="${q.key}" style="${flex} gap: 18px; padding: 12px 14px; margin: 0 -14px 8px; border-radius: 16px; ${on ? 'background: var(--soft)' : ''}">${B((st.sel ? box(picked) : '') + text, `${flex} gap: 18px; flex-grow: 1; min-width: 0; text-align: left`, { l: q.title, f: () => { if (st.sel) { if (picked) st.sel.delete(q.key); else st.sel.add(q.key); } else st.at = q.key; }, a: st.sel ? ` aria-pressed="${!!picked}"` : on ? ' aria-current="true"' : '' })}${right}</div>`;
}
const GROUPS = [['Needs attention', (q) => q.attention], ['Importing', (q) => !q.attention && ['importPending', 'importing', 'completed'].includes(q.phase)], ['Downloading', (q) => ['downloading', 'queued', 'paused', 'unknown'].includes(q.phase)], ['Delayed', (q) => q.phase === 'delayed']];
const drow = ([a, b]) => `<div style="display: grid; grid-template-columns: 96px minmax(0, 1fr); gap: 12px; padding: 9px 0; border-top: 1px solid var(--line)">${t(a, 14, 500, 'var(--mut)')}${t(b, 14, 600, 'var(--fg)', 'white-space: normal; line-height: 20px; overflow-wrap: anywhere')}</div>`;
function panel(q) {
  const text = why(q);
  return `<aside style="padding: 22px 24px 20px; border-radius: 20px; border: 1px solid var(--line); align-self: start; position: sticky; top: 20px"><div style="${flex} gap: 12px; margin-bottom: 14px">${thumb(q.poster, q.name, 44)}${two(q.title, q.word)}</div>${text ? `<p style="margin: 0 0 14px; font-size: 14px; line-height: 21px; color: var(--sub); white-space: pre-line; overflow-wrap: anywhere">${t(text, 14, 400, 'inherit', 'white-space: pre-line')}</p>` : ''}${[['Release', q.release], ['Quality', q.quality], ['Size', q.size ? bytes(q.size) : ''], ['Protocol', q.protocol ? q.protocol[0].toUpperCase() + q.protocol.slice(1) : ''], ['Client', q.client], ['Indexer', q.indexer], ['Path', q.path], ['State', q.word]].filter((x) => x[1]).map(drow).join('')}${can('admin') ? `<div style="${flex} gap: 10px; padding-top: 16px; border-top: 1px solid var(--line)">${outl('', 'Block & search', { s: 40, p: 16, f: () => blockAndSearch([q]) })}${outl('', 'Remove', { s: 40, p: 16, f: () => removeFromQueue([q]) })}</div>` : ''}</aside>`;
}
function queue() {
  const l = S.queue.filter((q) => q.phase !== 'imported' && (!st.show || q.kind === st.show));
  if (st.sel) st.sel = new Set([...st.sel].filter((k) => l.some((q) => q.key === k)));
  const lists = GROUPS.map(([n, f]) => [n, l.filter(f)]).filter((g) => g[1].length), html = lists.map(([n, g], i) => (i ? '<div style="height: 22px"></div>' : '') + lab(n, '', `margin: ${i ? 0 : 6}px 0 6px`) + g.map(row).join('')).join('');
  if (st.sel) {
    const p = l.filter((q) => st.sel.has(q.key)), imp = p.filter(done), gr = p.filter((q) => q.phase === 'delayed');
    return bulkBar(p.length, can('admin') ? [imp.length && ['folder', `Import (${imp.length})`, () => importAll(imp)], ['refresh', 'Block & search', () => blockAndSearch(p)], gr.length && ['download', `Grab (${gr.length})`, () => grabNow(gr)], ['trash', 'Remove', () => removeFromQueue(p), { danger: 1 }]] : [], { done: () => { st.sel = null; }, all: () => { st.sel = new Set(l.map((q) => q.key)); }, none: () => { st.sel = new Set(); }, hint: 'Pick some downloads' }) + `<div style="padding: 0 48px 48px; max-width: 960px">${html}</div>`;
  }
  const right = remoteB() + val(st.show, [['', 'All'], ['movie', 'Movies'], ['show', 'Shows']], (v) => { st.show = v; }, { text: 'Show: ' + ({ movie: 'Movies', show: 'Shows' }[st.show] || 'All') }) + icb('refresh', 'Refresh now', { f: () => loadQueue(true) }) + (can('admin') && l.length ? selectButton(() => { st.sel = new Set(); }) : '');
  if (!l.length) return act('', right, problems(S.queueErr) + (S.queueLoaded ? empty('Nothing is downloading', 'Searches and downloads show up here.') : loading()));
  const at = l.find((q) => q.key === st.at) || lists[0][1][0];
  if (st.at !== at.key) { st.at = at.key; draw(); }
  return act('', right, problems(S.queueErr) + `<div style="display: grid; grid-template-columns: minmax(0, 1fr) 460px; gap: 56px; padding: 0 48px"><div>${html}</div>${panel(at)}</div>`);
}

// ---- manual import
const rejections = (f) => (f.rejections || []).map((r) => r.reason || r).filter(Boolean);
const body = (f, q) => ({
  path: f.path, folderName: f.folderName, releaseGroup: f.releaseGroup, quality: f.quality, languages: f.languages, indexerFlags: f.indexerFlags || 0, downloadId: q.downloadId,
  ...(q.kind === 'movie' ? { movieId: f.movie.id } : { seriesId: f.series.id, episodeIds: f.episodes.map((e) => e.id), releaseType: f.releaseType }),
});
const matched = (f, q) => (q.kind === 'movie' ? !!f.movie : !!(f.series && f.episodes && f.episodes.length)) && !!f.quality;
async function filesOf(q) {
  const l = await arrOf(q.kind).get('manualimport', { downloadId: q.downloadId, filterExistingFiles: true }, { timeout: 120000 }), it = q.itemId && itemOf(q.kind, q.itemId);
  // What the queue already knows about the download fills in what the file name didn't say.
  (l || []).forEach((f) => { if (q.kind === 'movie') { if (!f.movie && it) f.movie = it.raw; } else if (!f.series && it) f.series = it.raw; });
  return l || [];
}
async function send(q, files, mode) {
  await command(serverOf(q.kind), { name: 'ManualImport', files: files.map((f) => body(f, q)), importMode: mode }, 600000);
  await loadQueue(true); loadLibrary(q.kind); stale(serverOf(q.kind) + '/episode');
}
async function importAll(list) {
  let ok = 0; const bad = [];
  for (const q of list) { try { const f = (await filesOf(q)).filter((x) => matched(x, q)); if (!f.length) throw new Error('no match'); await send(q, f, 'auto'); ok += f.length; } catch (e) { bad.push(q.title); } }
  st.sel = null;
  toast([ok ? 'Imported ' + plural(ok, 'file') : '', bad.length ? 'Use Import by hand for ' + bad.join(', ') : ''].filter(Boolean).join('. '));
}
function manualImport(q) {
  let files = null, err = null, mode = 'auto', on = new Set(), busy = false, quals = [];
  Promise.all([filesOf(q), need(serverOf(q.kind), 'qualitydefinition', null, 600000)]).then(([l, d]) => { files = l; quals = d.map((x) => x.quality); l.forEach((f, i) => { if (matched(f, q) && !rejections(f).some((r) => /sample/i.test(r))) on.add(i); }); draw(); }, (e) => { err = e; draw(); });
  const film = q.kind === 'movie', titles = ((film ? S.movies : S.shows) || []).slice().sort((a, b) => (a.sort < b.sort ? -1 : 1)).map((x) => [x.id, x.title, x.year ? String(x.year) : '']);
  const epsOf = (f) => (f.series ? use('sonarr', 'episode', { seriesId: f.series.id }, 60000).data || [] : []);
  dialog(() => {
    const ready = files ? files.filter((f) => matched(f, q)).length : 0, sel = files ? [...on].filter((i) => matched(files[i], q)) : [];
    const cells = (f, i) => {
      const ok = matched(f, q), name = f.relativePath || f.name || f.path, no = rejections(f), flip = () => { if (on.has(i)) on.delete(i); else on.add(i); };
      const file = [`<span style="display: flex; flex-direction: column; gap: 3px; min-width: 0">${cut(name.split(/[\\/]/).pop(), 14, 600, on.has(i) ? 'var(--fg)' : 'var(--mut)')}${no.length ? cut(no.join(' · '), 13, 500, 'var(--acc)') : ''}</span>`];
      const ql = [val(f.quality && f.quality.quality.id, quals.map((x) => [x.id, x.name]), (v) => { f.quality = { quality: quals.find((x) => x.id === v), revision: (f.quality && f.quality.revision) || { version: 1, real: 0, isRepack: false } }; }, { max: 96, w: 240, l: 'Quality', ph: 'Choose' })];
      const pickT = [val(film ? f.movie && f.movie.id : f.series && f.series.id, titles, (v) => { if (film) f.movie = itemOf('movie', v).raw; else { f.series = itemOf('show', v).raw; f.episodes = []; f.seasonNumber = null; } }, { max: film ? 200 : 130, w: 340, align: 'left', l: film ? 'Movie' : 'Series', ph: 'Not matched' })];
      const c = [[tick(on.has(i) && ok, 'Import ' + name, ok ? flip : null)], file, pickT];
      if (!film) {
        const all = epsOf(f), sn = f.seasonNumber != null ? f.seasonNumber : f.episodes && f.episodes[0] ? f.episodes[0].seasonNumber : null, ns = [...new Set(all.map((e) => e.seasonNumber))].sort((a, b) => a - b), ep = f.episodes || [];
        c.push(f.series ? [val(sn, ns.map((n) => [n, String(n)]), (v) => { f.seasonNumber = v; f.episodes = []; }, { l: 'Season', w: 200, ph: '–' })] : '');
        c.push(f.series && sn != null ? [val(ep.length ? ep[0].id : null, all.filter((e) => e.seasonNumber === sn).map((e) => [e.id, `${e.episodeNumber} · ${e.title || 'TBA'}`]), (v) => { f.episodes = [all.find((e) => e.id === v)]; on.add(i); }, { l: 'Episode', max: 150, w: 340, ph: 'Choose', text: ep.length > 1 ? 'Episodes ' + ep.map((e) => e.episodeNumber).join(', ') : ep.length ? `${ep[0].episodeNumber} · ${ep[0].title || 'TBA'}` : null })] : '');
      }
      return [...c, ql, f.size ? bytes(f.size) : ''];
    };
    return {
      title: 'Import by hand', w: 1180, sub: '',
      body: err ? empty('The files couldn’t be read', err.message) : !files ? loading('Reading the files') : !files.length ? empty('No video files found', 'The download may be empty, packed, or already moved.')
        : `<div style="${flex} gap: 16px; padding-bottom: 8px">${status(`All matched files (${ready} of ${files.length})`, ready ? 0 : 'off')}${grow}${t('When importing', 14, 500, 'var(--mut)')}${seg([['auto', 'Auto'], ['move', 'Move'], ['copy', 'Copy']], mode, (v) => { mode = v; })}</div><div class="scroll" style="max-height: 56vh">${table(film ? '24px minmax(0, 2.6fr) minmax(0, 1.6fr) 150px 70px' : '24px minmax(0, 2.6fr) minmax(0, 1.3fr) 90px minmax(0, 1.7fr) 150px 70px', film ? ['', 'File', 'Movie', 'Quality', 'Size'] : ['', 'File', 'Series', 'Season', 'Episode', 'Quality', 'Size'], files.map(cells), { rh: 68 })}</div>`,
      foot: t('Pick the files, check the match, import', 14, 500, 'var(--mut)') + grow + cancel() + primary('', busy ? 'Importing' : 'Import ' + plural(sel.length, 'file'), { dis: !sel.length || busy, f: async () => { busy = true; draw(); try { await send(q, sel.map((i) => files[i]), mode); close(); toast('Imported ' + plural(sel.length, 'file')); } finally { busy = false; } } }),
    };
  });
}

// ---- calendar
let week = 0;
const monday = () => { const d = dayStart(Date.now()); d.setDate(d.getDate() - (d.getDay() + 6) % 7 + week * 7); return d; };
const plus = (d, n) => { const x = new Date(d); x.setDate(x.getDate() + n); return x; };
const fan = (raw) => { const i = (raw && raw.images || []).find((x) => x.coverType === 'fanart'); return i && i.url && /MediaCover/.test(i.url) ? i.url.replace(/fanart(-\d+)?\.jpg/, 'fanart-360.jpg') : i ? i.remoteUrl : null; };
function calendar() {
  const from = monday(), to = plus(from, 14), q = { start: from.toISOString(), end: to.toISOString(), unmonitored: false }, m = linked('radarr') ? use('radarr', 'calendar', q, 120000) : {}, e = linked('sonarr') ? use('sonarr', 'calendar', { ...q, includeSeries: true }, 120000) : {};
  const days = [...Array(14)].map(() => []), put = (at, x) => { const n = Math.round((dayStart(at) - from) / 864e5); if (n >= 0 && n < 14) days[n].push({ at: new Date(at), ...x }); };
  (m.data || []).forEach((r) => {
    const own = itemOf('movie', r.id), x = { name: r.title, img: fan(r), h: '#/movie/' + r.id, done: own ? own.onDisk : r.hasFile };
    [['inCinemas', 'In cinemas'], ['digitalRelease', 'Digital release'], ['physicalRelease', 'Disc release']].forEach(([k, w]) => { if (r[k]) put(r[k], { ...x, note: w }); });
  });
  (e.data || []).forEach((r) => { const s = r.series || (itemOf('show', r.seriesId) || {}).raw || {}, fin = { series: 'Series finale', season: 'Season finale', midseason: 'Midseason finale' }[r.finaleType]; put(r.airDateUtc, { name: `${s.title || ''} ${epCode(r.seasonNumber, r.episodeNumber)}`, img: fan(s), h: '#/show/' + r.seriesId, done: r.hasFile, note: fin || clock(r.airDateUtc), tip: r.title }); });
  const today = dayStart(Date.now()).getTime();
  const cellD = (l, i) => {
    const d = plus(from, i), now = d.getTime() === today, many = l.length > 2;
    return `<div class="scroll" style="min-width: 0; height: 330px; box-sizing: border-box; padding: 12px 10px; border-radius: 16px; ${now ? 'background: var(--soft); border: 1px solid transparent' : 'border: 1px solid var(--line)'}; display: flex; flex-direction: column; gap: 10px"><span style="${flex} gap: 6px; padding: 0 2px">${t(DAYS[d.getDay()], 13, 600, 'var(--mut)')}${t(d.getDate(), 16, 700)}${grow}${now ? t('Today', 13, 700, 'var(--acc)') : ''}</span>${l.sort((a, b) => a.at - b.at).map((x) => B(`${many ? '' : wide(x.img, x.name, 'display: block; width: 100%; height: 58px; border-radius: 8px')}<span style="font-size: 13px; line-height: 17px; font-weight: 600; overflow-wrap: anywhere">${t(x.name, 13, 600, 'inherit', 'white-space: normal')}</span><span style="${flex} gap: 4px; min-width: 0">${x.done ? ic('check', 14, 'color: var(--acc)') : ''}${cut(x.done ? 'Downloaded' : x.note, 13, 500, 'var(--mut)')}</span>`, 'width: 100%; flex-shrink: 0; display: flex; flex-direction: column; gap: 5px; text-align: left', { h: x.h, tip: x.tip })).join('')}</div>`;
  };
  const day = (d) => `${MONTHS[d.getMonth()]} ${d.getDate()}`, errs = {};
  if (m.error) errs.radarr = m.error; if (e.error) errs.sonarr = e.error;
  return act('calendar', icb('back', 'Previous week', { f: () => { week--; } }) + t(`${day(from)} – ${day(plus(from, 13))}`, 16, 700) + icb('right', 'Next week', { f: () => { week++; } }) + small('This week', { f: () => { week = 0; } }) + remoteB(), problems(errs) + `<div style="padding: 0 48px; display: grid; grid-template-columns: repeat(7, minmax(0, 1fr)); gap: 12px">${days.map(cellD).join('')}</div>`);
}

// ---- history
const hs = { kind: '', what: '', n: 60 };
const KINDS = [['', 'Movies and shows'], ['movie', 'Movies'], ['show', 'Shows']];
const WHAT = [['', 'Everything'], ['grabbed', 'Grabbed'], ['imported', 'Imported'], ['failed', 'Download failed'], ['deleted', 'File deleted'], ['renamed', 'File renamed'], ['ignored', 'Download ignored']];
const EV = { movie: { grabbed: 1, imported: 3, failed: 4, deleted: 6, renamed: 8, ignored: 9 }, show: { grabbed: 1, imported: 3, failed: 4, deleted: 5, renamed: 6, ignored: 7 } };
const evName = (r) => { const e = r.eventType, d = r.data || {}; if (/Imported$/.test(e)) return 'Imported'; if (e === 'grabbed') return 'Grabbed'; if (e === 'downloadFailed') return 'Download failed'; if (/FileDeleted$/.test(e)) return d.reason === 'Upgrade' ? 'Replaced by a better copy' : 'File deleted'; if (/Renamed$/.test(e)) return 'File renamed'; if (e === 'downloadIgnored') return 'Download ignored'; return 'Other'; };
const nameOf = (k, r) => { const m = k === 'movie' ? r.movie || (itemOf('movie', r.movieId) || {}).raw : r.series || (itemOf('show', r.seriesId) || {}).raw; return { it: m && itemOf(k, m.id), title: (m ? m.title : r.sourceTitle || 'Unknown') + (r.episode ? ' ' + epCode(r.episode.seasonNumber, r.episode.episodeNumber) : '') }; };
const titleCell = (it, title, key) => [B(`${thumb(it && it.poster, title, 32)}${cut(title, 15, 600)}`, `${flex} gap: 14px; min-width: 0; text-align: left`, { h: it ? `#/${it.kind}/${it.id}` : null, a: key || '' })];
const hq = (k) => ({ page: 1, pageSize: hs.n, sortKey: 'date', sortDirection: 'descending', ...(k === 'movie' ? { includeMovie: true } : { includeSeries: true, includeEpisode: true }), ...(hs.what ? { eventType: EV[k][hs.what] } : {}) });
function both(path, params) {
  const out = [], errs = {}; let busy = false, total = 0;
  ['movie', 'show'].filter((k) => linked(serverOf(k)) && (!hs.kind || hs.kind === k)).forEach((k) => { const e = use(serverOf(k), path, params(k), 20000); if (e.data) { total += e.data.totalRecords || 0; e.data.records.forEach((r) => out.push({ k, r })); } else if (e.error) errs[serverOf(k)] = e.error; else busy = true; });
  return { l: out.sort((a, b) => new Date(b.r.date) - new Date(a.r.date)), errs, busy, total };
}
const detail = (k, r, title) => dialog(() => ({ title: evName(r), sub: `${title} · ${when(r.date)}`, w: 640, body: `<div>${[['Release', r.sourceTitle], ['Quality', r.quality && r.quality.quality.name], ['Languages', (r.languages || []).map((x) => x.name).join(', ')], ['Indexer', cleanIndexer(r.data && r.data.indexer)], ['Client', r.data && (r.data.downloadClientName || r.data.downloadClient)], ['Reason', r.data && (r.data.message || r.data.reason)], ['From', r.data && r.data.droppedPath], ['To', r.data && r.data.importedPath], ['Score', r.customFormatScore ? String(r.customFormatScore) : '']].filter((x) => x[1]).map(drow).join('')}</div>`, foot: grow + outl('', 'Close', { f: () => close() }) }));
function history() {
  const { l, errs, busy, total } = both('history', hq), shown = l.slice(0, hs.n);
  const rowsH = shown.map(({ k, r }) => {
    const { it, title } = nameOf(k, r), e = evName(r);
    const c = [titleCell(it, title), [t(e, 14, 600, e === 'Download failed' ? 'var(--acc)' : 'var(--fg)')], r.quality && r.quality.quality.name, cleanIndexer(r.data && r.data.indexer), when(r.date), [`<span style="margin-left: auto">${icb('more', 'More for ' + title, { g: 20, f: (x, el) => menu(el, 300, () => rows([['info', 'Details', () => detail(k, r, title), { go: 1 }], it && [k === 'movie' ? 'film' : 'tv', 'Open ' + it.title, () => { location.hash = `#/${k}/${it.id}`; }, { go: 1 }], r.eventType === 'grabbed' && can('admin') && ['refresh', 'Mark as failed and search again', async () => { await arrOf(k).post('history/failed/' + r.id); toast('Marked as failed. Searching for another.'); stale(serverOf(k) + '/history'); }]]), { align: 'right' }) })}</span>`]];
    c.key = k + r.id;
    return c;
  });
  return act('history', val(hs.kind, KINDS, (v) => { hs.kind = v; hs.n = 60; }) + val(hs.what, WHAT, (v) => { hs.what = v; hs.n = 60; }), problems(errs) + `<div style="padding: 0 48px">${shown.length ? table('minmax(0, 2fr) minmax(0, 1.2fr) minmax(0, 1fr) minmax(0, 1fr) 150px 44px', ['Title', 'What happened', 'Quality', 'Indexer', ['When', 1, null], ''], rowsH, { rh: 68 }) + (total > shown.length ? `<div style="${flex} justify-content: center; padding-top: 20px">${outl('', 'Show more', { f: () => { hs.n += 100; } })}</div>` : '') : busy ? loading() : empty('Nothing here yet')}</div>`);
}

// ---- blocklist
function blocklist() {
  const { l, errs, busy } = both('blocklist', () => ({ page: 1, pageSize: 500, sortKey: 'date', sortDirection: 'descending' }));
  const clear = async () => {
    const ks = [...new Set(l.map((x) => x.k))];
    if (!(await ask('Clear the blocklist?', `${plural(l.length, 'release')} may be picked again.`, 'Clear'))) return;
    for (const k of ks) await arrOf(k).del('blocklist/bulk', null, { ids: l.filter((x) => x.k === k).map((x) => x.r.id) });
    await stale('radarr/blocklist', 'sonarr/blocklist'); toast('Blocklist cleared');
  };
  const allow = async (some) => {
    for (const k of ['movie', 'show']) { const ids = some.filter((x) => x.k === k).map((x) => x.r.id); if (ids.length) await arrOf(k).del('blocklist/bulk', null, { ids }); }
    st.sel = null; await stale('radarr/blocklist', 'sonarr/blocklist'); toast(some.length === 1 ? 'That release may be picked again' : `${some.length} releases may be picked again`);
  };
  const idOf = (x) => x.k + x.r.id, p = st.sel ? l.filter((x) => st.sel.has(idOf(x))) : [];
  const trash = async (k, r) => { await arrOf(k).del('blocklist/' + r.id); await stale(serverOf(k) + '/blocklist'); toast('That release may be picked again'); };
  const wrap = (right, body) => (st.sel ? bulkBar(p.length, [['check', 'Allow again', () => allow(p)]], { done: () => { st.sel = null; }, all: () => { st.sel = new Set(l.map(idOf)); }, none: () => { st.sel = new Set(); }, hint: 'Pick some releases' }) + body : act('blocklist', right, body));
  return wrap(val(hs.kind, KINDS, (v) => { hs.kind = v; }) + (l.length && can('admin') ? selectButton(() => { st.sel = new Set(); }) + outl('', 'Clear blocklist', { s: 40, p: 16, f: clear }) : ''), problems(errs) + `<div style="padding: 0 48px">${l.length ? table((st.sel ? '28px ' : '') + 'minmax(0, 1.4fr) minmax(0, 2.6fr) 130px 110px 150px 44px', [...(st.sel ? [''] : []), 'Title', 'Release', 'Quality', 'Indexer', ['Blocked', 1, null], ''], l.map(({ k, r }) => {
    const { it, title } = nameOf(k, { ...r, episode: null }), c = [titleCell(it, title), r.sourceTitle, r.quality && r.quality.quality.name, cleanIndexer(r.indexer), when(r.date), [can('admin') ? icb('trash', 'Allow this release again', { g: 19, f: () => trash(k, r) }) : '']];
    if (st.sel) c.unshift([tick(st.sel.has(k + r.id), 'Select ' + title, () => { if (!st.sel.delete(k + r.id)) st.sel.add(k + r.id); })]);
    c.key = k + r.id;
    return c;
  }), { rh: 68 }) : busy ? loading() : empty('Nothing is blocked', 'Releases that failed or that you blocked are listed here.')}</div>`);
}

let timer = 0;
export const activityPage = {
  title: ([a]) => (a === 'remote' ? 'Jellyfin remote' : TABS[a || ''] || 'Activity'),
  view: ([a, b]) => (a === 'remote' ? remoteView(b) : a === 'calendar' ? calendar() : a === 'history' ? history() : a === 'blocklist' ? blocklist() : queue()),
  open: ([a, b]) => {
    clearInterval(timer); st.sel = null; remoteClose();
    if (a === 'remote') remoteOpen(b); else if (a === 'history') stale('radarr/history', 'sonarr/history'); else if (a === 'blocklist') stale('radarr/blocklist', 'sonarr/blocklist');
    else if (!a) { loadQueue(true); timer = setInterval(() => { if (!document.hidden) loadQueue(true); }, 5000); }
  },
  close: () => { clearInterval(timer); st.sel = null; remoteClose(); },
  esc: () => (st.sel ? ((st.sel = null), true) : false),
};
