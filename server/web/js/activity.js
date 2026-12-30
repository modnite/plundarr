// Activity: the queue, the calendar, history and the blocklist.
import { draw, esc, bytes, plural, clock, when, date, dayStart, toast, close, DAYS, daysAgo } from './ui.js';
import { narrow, phone, upright, turned, big, h1, cut2, mrow, flex, t, cut, B, sw, box, bar, bb, grow, primary, outl, words, wide, thumb, lab, line, table, two, dialog, cancel, closeB, val, pick, cols, gap, loading, empty, ask, tick } from './kit.js';
import { S, can, linked, itemOf, arrOf, serverOf, serverName, loadQueue, epWords, loadLibrary, cleanIndexer, epCode, arrivingFor, backdrop } from './data.js';
import { use, need, stale, command } from './api.js';
import { page, waitingNow } from './shell.js';
import { selectButton, bulkBar, bulkRoom } from './bulk.js';
import { playArriving, copyName } from './details.js';
import { remoteView, remoteOpen, remoteClose } from './remote.js';
import { zoom } from './prefs.js';

const TABS = { '': 'Queue', calendar: 'Calendar', history: 'History', blocklist: 'Blocklist', remote: 'TV remote' };
/** A page of Activity: its parts as words, and its buttons on the right. */
const act = (at, right, body) => (phone() ? actPhone(at, right, body) : page(`<div data-key="tabs" style="${flex} flex-wrap: wrap; gap: 10px; min-height: 44px; margin-bottom: 14px">${words(Object.keys(TABS).filter((k) => k !== 'remote' || linked('jellyfin')).map((k) => [k, k === '' && waitingNow() ? 'Queue ' + waitingNow() : TABS[k], '#/activity' + (k ? '/' + k : '')]), at, null, { l: 'Activity' })}${grow}${right}</div>${body}`));
/** On a phone: the heading with the way to the remote, the four parts as words, and the buttons of the part under them. */
function actPhone(at, right, body) {
  const n = waitingNow(), tabs = words(Object.keys(TABS).filter((k) => k !== 'remote').map((k) => [k, k === '' && n ? 'Queue ' + n : TABS[k], '#/activity' + (k ? '/' + k : '')]), at, null, { l: 'Activity', g: narrow() ? 5 : upright() ? 10 : 12, z: narrow() ? 14 : upright() ? 16 : 15.5, x: upright() ? 'justify-content: space-between; margin: -4px 0 6px' : '' }), tv = linked('jellyfin') ? bb('tv', 'TV remote', { h: '#/activity/remote', p: turned() ? 9 : 14, g: 6 }) : '';
  return page(upright() ? `<div data-key="tabs"><div style="${flex} justify-content: space-between; min-height: 42px">${h1('Activity', 30)}${tv}</div>${tabs}<div style="${flex} flex-wrap: wrap; gap: 8px; margin-bottom: 14px">${right.replace(/padding: 0 14px/g, 'padding: 0 11px')}</div></div>${body}` : `<div data-key="tabs" style="${flex} flex-wrap: wrap; gap: 6px 14px; min-height: 42px; margin-bottom: 12px">${tabs}<span style="${flex} flex-wrap: wrap; gap: 6px; margin-left: auto">${right.replace(/padding: 0 14px/g, 'padding: 0 9px')}${tv}</span></div>${body}`);
}
const problems = (errs) => Object.keys(errs).map((s) => line('info', `${s === 'radarr' ? 'Radarr' : 'Sonarr'} didn’t answer`, errs[s].message, '', { sc: 'var(--bad)' })).join('');

// ---- queue
const st = { show: '', sel: null };
const waits = (q) => (q.until ? 'For a better release, until ' + (daysAgo(q.until) === 0 ? clock(q.until) : when(q.until)) : 'For a better release');
/** "1.2 of 4.0 GB", or "900 MB of 4.0 GB". */
const sizeOf = (done, all) => { const [n, u] = bytes(done).split(' '), b = bytes(all); return `${b.endsWith(' ' + u) ? n : `${n} ${u}`} of ${b}`; };
const metaOf = (q) => (q.phase === 'delayed' ? waits(q) : q.phase === 'downloading' && !q.step ? [q.left || Math.round(q.percent) + '%', q.size ? sizeOf(q.size * q.percent / 100, q.size) : ''].filter(Boolean).join(' · ') : [q.word, q.size ? bytes(q.size) : ''].filter(Boolean).join(' · '));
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
const blockAndSearch = async (list) => { if (!(await ask('Block and search?', `${list.length === 1 ? list[0].title + ' is' : `These ${list.length} are`} removed from the downloader and never picked again. Plundarr looks for a different copy.`, ['block', 'Block and search']))) return; await drop(list, { client: true, block: true, skip: false }); toast(list.length === 1 ? `Blocked. Searching for another ${list[0].title}.` : 'Blocked. Searching for others.'); };
const troubleOf = (q) => (q.phase === 'importBlocked' && /match|unknown|unexpected|not found|sample|parse|import.*manual/i.test(q.messages[0] || 'match') ? `Downloaded, but Plundarr isn’t sure which ${q.kind === 'movie' ? 'movie' : 'episode'} it is` : (q.messages[0] || why(q) || q.word));
function removeFromQueue(list, then) {
  const o = { client: true, block: false, skip: false }, from = [...new Set(list.map((q) => q.client).filter(Boolean))], waiting = list.every((q) => q.phase === 'delayed');
  dialog(() => ({
    title: 'Remove from the queue?', sub: list.length === 1 ? list[0].title : plural(list.length, 'download'),
    body: (waiting ? '' : line(null, 'Delete the download too', from.length ? 'Removes it from ' + from.join(' and ') : '', sw(o.client, 'Delete the download too', (v) => { o.client = v; }), { min: 62 })) + line(null, 'Never pick this release again', '', sw(o.block, 'Never pick this release again', (v) => { o.block = v; }), { min: 56 })
      + line(null, 'Don’t look for another copy', '', sw(o.skip || !o.block, 'Don’t look for another copy', (v) => { o.skip = v; }, { dis: !o.block }), { min: 56 }),
    foot: primary('', list.length === 1 ? 'Keep it' : 'Keep them', { f: () => close() }) + outl('trash', 'Remove', { f: async () => { await drop(list, o); close(); toast('Removed'); if (then) then(); } }),
  }));
}
/** Everything known about a download, and what can be done with it. */
function about(q0) {
  dialog(() => {
    const q = S.queue.find((x) => x.key === q0.key) || q0, text = why(q), then = (f) => () => { close(); return f(); }, own = can('admin');
    const b = [pathTo(q) && bb('film', 'Open', { h: pathTo(q) }), own && q.phase === 'delayed' && bb('download', 'Grab now', { f: then(() => grabNow([q])) }), own && done(q) && bb('download', 'Import by hand', { f: then(() => manualImport(q)) }), own && bb('block', 'Block and search', { f: then(() => blockAndSearch([q])) }), own && bb('trash', 'Remove', { f: then(() => removeFromQueue([q])) })].filter(Boolean).join('');
    return { title: q.title, w: 620, foot: closeB(),
      body: (text ? `<p style="margin: 0 0 8px; font-size: 16px; line-height: 1.5; color: var(--sub); white-space: pre-line; overflow-wrap: anywhere">${esc(text)}</p>` : '') + facts([['State', q.word], ['Release', q.release], ['Quality', q.quality], ['Size', q.size ? bytes(q.size) : ''], ['Downloader', [q.client, q.protocol === 'torrent' ? 'torrent' : q.protocol].filter(Boolean).join(', ')], ['Found on', q.indexer], ['Folder', q.path]]) + (b ? `<div style="${flex} flex-wrap: wrap; gap: 10px; margin-top: 16px">${b}</div>` : '') };
  });
}
const facts = (l) => l.filter((x) => x[1]).map(([a, b]) => `<div style="display: grid; grid-template-columns: ${phone() ? 100 : 130}px minmax(0, 1fr); gap: 12px; padding: 7px 0; font-size: 16px; line-height: 1.4"><span style="color: var(--mut)">${esc(a)}</span><span style="overflow-wrap: anywhere">${esc(b)}</span></div>`).join('');
const arrivingOf = (q) => { const it = q.itemId && itemOf(q.kind, q.itemId); return it ? arrivingFor(it, q.kind === 'show' ? q.episodeId : null) : null; };
const name = (q, inner, x = '') => B(inner, `min-width: 0; text-align: left; border-radius: 10px; ${x}`, { l: 'About ' + q.title, f: () => about(q) });
const removeB = (q, o) => (can('admin') ? bb('', 'Remove', { l: 'Remove ' + q.title, f: () => removeFromQueue([q]), ...o }) : '');
/** What needs a hand, large and with its picture. */
function trouble(q) {
  const it = q.itemId && itemOf(q.kind, q.itemId), src = (it && backdrop(it, 700)) || q.poster, o = { s: 50, r: 15, z: 16, is: 19, g: 10 };
  const first = q.phase === 'importBlocked' || done(q) ? bb('download', 'Import by hand', { ...o, on: 1, f: () => manualImport(q) }) : '';
  if (phone()) return `<div data-key="t${q.key}" class="wide" style="position: relative; min-height: 250px; border-radius: 20px; overflow: hidden; background: var(--gl); display: flex; align-items: flex-end">${src ? `<img src="${esc(src)}" alt="">` : ''}<span aria-hidden="true" style="position: absolute; inset: 0; background: linear-gradient(#00000022, #000000AA 45%, #000000DD)"></span><div class="glassy" style="position: relative; width: 100%; box-sizing: border-box; padding: 70px 14px 14px; color: #FFFFFF; --fg: #FFFFFF; --sub: #FFFFFF; --mut: #FFFFFF">${name(q, cut2(q.title, 22, 500, 'inherit') + `<span style="display: block; margin-top: 3px; font-size: 15px; line-height: 1.35">${esc(troubleOf(q))}</span>`, 'max-width: 100%; display: block')}${can('admin') ? `<div style="display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px">${first ? first.replace('flex-shrink: 0', 'flex: 1 0 100%') : ''}${bb('block', 'Block and search', { ...o, p: 10, g: 7, z: 15.5, on: !first, x: 'flex: 1 1 auto', f: () => blockAndSearch([q]) })}${bb('trash', 'Remove', { ...o, p: 10, g: 7, z: 15.5, x: 'flex: 1 1 auto', l: 'Remove ' + q.title, f: () => removeFromQueue([q]) })}</div>` : ''}</div></div>`;
  return `<div data-key="t${q.key}" class="wide" style="position: relative; height: 330px; border-radius: 20px; overflow: hidden; background: var(--gl)">${src ? `<img src="${esc(src)}" alt="">` : ''}<span aria-hidden="true" style="position: absolute; inset: 0; background: linear-gradient(transparent 25%, #000000D9 82%)"></span><div class="glassy" style="position: absolute; left: 22px; right: 22px; bottom: 16px; color: #FFFFFF; --fg: #FFFFFF; --sub: #FFFFFF; --mut: #FFFFFF">${name(q, cut(q.title, 25, 400, 'inherit') + cut(troubleOf(q), 15.5, 400, 'inherit', 'margin-top: 2px'), 'max-width: 100%; display: block')}${can('admin') ? `<div style="${flex} flex-wrap: wrap; gap: 9px; margin-top: 12px">${first}${bb('block', 'Block and search', { ...o, on: !first, f: () => blockAndSearch([q]) })}${removeB(q, o)}</div>` : ''}</div></div>`;
}
/** A download with how far it is, and watching it already. */
function coming(q) {
  const a = arrivingOf(q), ready = a && a.state === 'ready';
  if (phone()) return `<div data-key="${q.key}" style="${flex} gap: 14px; min-height: 93px; padding: 6px 0">${thumb(q.poster, q.name, 54)}<div style="flex: 1; min-width: 0">${name(q, cut2(q.title, 17, 500) + `<span style="display: block; margin-top: 3px; font-size: 15px; line-height: 1.3; color: var(--lt)">${esc(metaOf(q))}</span>`, 'display: block; width: 100%')}${q.phase === 'downloading' ? `<div style="margin-top: 7px">${bar(q.percent, 4)}</div>` : ''}${a ? `<div style="margin-top: 10px">${bb('play', ready ? 'Play now' : a.state === 'slow' ? 'Too slow to watch yet' : 'Ready in a few seconds', { on: ready, dis: !ready, f: () => playArriving(a) })}</div>` : ''}</div></div>`;
  return `<div data-key="${q.key}" style="${flex} gap: 18px; min-height: 124px">${thumb(q.poster, q.name, 72)}<div style="flex: 1; min-width: 0">${name(q, cut(q.title, 18, 500) + cut(metaOf(q), 15.5, 400, 'var(--lt)', 'margin-top: 3px'), 'display: block; width: 100%')}${q.phase === 'downloading' ? `<div style="margin-top: 6px">${bar(q.percent, 4)}</div>` : ''}<div style="${flex} gap: 8px; margin-top: 11px">${a ? bb('play', ready ? 'Play now' : a.state === 'slow' ? 'Too slow to watch yet' : 'Ready in a few seconds', { s: 38, r: 12, dis: !ready, f: () => playArriving(a) }) : ''}${removeB(q, { s: 38, r: 12 })}</div></div></div>`;
}
/** One that waits, or is being put in its place. */
const waitingRow = (q) => (phone() ? `<div data-key="${q.key}" style="${flex} flex-wrap: wrap; gap: 8px; min-height: 84px; padding: 4px 0">${name(q, thumb(q.poster, q.name, 46) + two(q.title, metaOf(q), { z: 17, z2: 14.5 }), `flex: 1 1 150px; ${flex} gap: 14px`)}${q.phase === 'delayed' && can('admin') ? bb('download', 'Grab now', { f: () => grabNow([q]) }) : done(q) && can('admin') ? bb('download', 'Import by hand', { f: () => manualImport(q) }) : ''}</div>` : `<div data-key="${q.key}" style="${flex} gap: 10px; min-height: 92px">${name(q, thumb(q.poster, q.name, 48) + two(q.title, metaOf(q), { z: 17.5, z2: 15.5 }), `flex: 1; ${flex} gap: 14px`)}${q.phase === 'delayed' && can('admin') ? bb('download', 'Grab now', { f: () => grabNow([q]) }) : done(q) && can('admin') ? bb('download', 'Import by hand', { f: () => manualImport(q) }) : ''}${pathTo(q) ? bb('film', 'Open', { h: pathTo(q), l: 'Open ' + q.title }) : ''}${removeB(q)}</div>`);
const GROUPS = [['Downloading', (q) => !q.attention && ['downloading', 'queued', 'paused', 'unknown'].includes(q.phase)], ['Being added to your library', (q) => !q.attention && ['importPending', 'importing', 'completed'].includes(q.phase)], ['Waiting', (q) => q.phase === 'delayed']];
function queue() {
  const l = S.queue.filter((q) => q.phase !== 'imported' && (!st.show || q.kind === st.show));
  if (st.sel) {
    st.sel = new Set([...st.sel].filter((k) => l.some((q) => q.key === k)));
    const p = l.filter((q) => st.sel.has(q.key)), imp = p.filter(done), gr = p.filter((q) => q.phase === 'delayed');
    return bulkBar(p.length, can('admin') ? [['download', 'Import by hand', () => (imp.length === 1 ? manualImport(imp[0]) : importAll(imp)), { dis: !imp.length }], ['download', 'Grab now', () => grabNow(gr), { dis: !gr.length }], ['block', 'Block and search', () => blockAndSearch(p)], ['trash', 'Remove', () => removeFromQueue(p)]] : [], { done: () => { st.sel = null; }, all: () => { st.sel = new Set(l.map((q) => q.key)); }, none: () => { st.sel = new Set(); }, hint: 'Choose some downloads' })
      + `<main class="pg0" style="padding-top: 10px">${l.slice().sort((a, b) => b.attention - a.attention).map((q) => { const v = st.sel.has(q.key); return `<div data-key="${q.key}" style="height: 116px; ${flex}">${B(thumb(q.poster, q.name, 64) + two(q.title, q.phase === 'delayed' ? 'Waiting for a better release' : q.phase === 'downloading' ? q.left || Math.round(q.percent) + '%' : q.attention ? 'Needs attention' : q.word, { z: 17.5, z2: 15.5 }) + grow + box(v), `${flex} width: 100%; gap: 14px; min-width: 0; text-align: left; border-radius: 12px`, { l: q.title, f: () => { if (!st.sel.delete(q.key)) st.sel.add(q.key); }, a: ` role="checkbox" aria-checked="${v}"` })}</div>`; }).join('')}${bulkRoom()}</main>`;
  }
  const right = val(st.show, [['', 'All'], ['movie', 'Movies'], ['show', 'Shows']], (v) => { st.show = v; }, { l: 'Show', w: 220 }) + bb('refresh', 'Refresh', { f: () => loadQueue(true) }) + (can('admin') && l.length ? selectButton(() => { st.sel = new Set(); }) : '');
  if (!l.length) return act('', right, problems(S.queueErr) + (S.queueLoaded ? empty('Nothing is downloading', 'Searches and downloads show up here.', '', 'download') : loading()));
  const bad = l.filter((q) => q.attention), [down, add, wait] = GROUPS.map((g) => l.filter(g[1])), list = (s, g, f, x) => (g.length ? lab(s, '', x || 'margin: 20px 0 6px', phone() ? 16 : 18) + g.map(f).join('') : '');
  const side = list('Downloading', down, coming, 'margin: 0 0 10px');
  if (phone()) return act('', right, problems(S.queueErr) + (bad.length ? `<div class="${turned() && side ? 'qp' : ''}"><div style="display: grid; gap: 14px; ${turned() && !side ? 'grid-template-columns: repeat(2, minmax(0, 1fr))' : ''}">${bad.map(trouble).join('')}</div>${side ? `<div>${list('Downloading', down, coming, upright() ? 'margin: 20px 0 4px' : 'margin: 0 0 4px')}</div>` : ''}</div>` : down.length ? `${lab('Downloading', '', 'margin: 0 0 4px', 16)}<div class="twos">${down.map(coming).join('')}</div>` : '') + list(GROUPS[1][0], add, waitingRow) + list('Waiting', wait, waitingRow));
  return act('', right, problems(S.queueErr) + (bad.length ? `<div class="qg" style="display: grid; grid-template-columns: minmax(0, 520fr) minmax(0, ${side ? 545 : 520}fr); gap: 20px 40px; align-items: start"><div style="display: grid; gap: 20px">${(side ? bad : bad.filter((x, i) => i % 2 === 0)).map(trouble).join('')}</div><div${side ? '' : ' style="display: grid; gap: 20px"'}>${side || bad.filter((x, i) => i % 2).map(trouble).join('')}</div></div>` : down.length > 1 ? lab('Downloading', '', 'margin: 0 0 10px') + `<div style="display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 40px">${down.map(coming).join('')}</div>` : side) + list(GROUPS[1][0], add, waitingRow) + list('Waiting', wait, waitingRow));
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
  const film = q.kind === 'movie', titles = ((film ? S.movies : S.shows) || []).slice().sort((a, b) => (a.sort < b.sort ? -1 : 1)).map((x) => [x.id, x.title]);
  const epsOf = (f) => (f.series ? use('sonarr', 'episode', { seriesId: f.series.id }, 60000).data || [] : []);
  const one = (f, i) => {
    const ok = matched(f, q), file = (f.relativePath || f.name || f.path).split(/[\\/]/).pop(), no = rejections(f), flip = () => { if (!on.delete(i)) on.add(i); };
    const quality = pick('Quality', f.quality && f.quality.quality.id, quals.map((x) => [x.id, x.name]), (v) => { f.quality = { quality: quals.find((x) => x.id === v), revision: (f.quality && f.quality.revision) || { version: 1, real: 0, isRepack: false } }; });
    const title = pick(film ? 'Movie' : 'Show', film ? f.movie && f.movie.id : f.series && f.series.id, titles, (v) => { if (film) f.movie = itemOf('movie', v).raw; else { f.series = itemOf('show', v).raw; f.episodes = []; f.seasonNumber = null; } on.add(i); }, { ph: 'Which one is it?' });
    let more = cols('minmax(0, 1fr) 190px', title + quality);
    if (!film) {
      const all = epsOf(f), sn = f.seasonNumber != null ? f.seasonNumber : f.episodes && f.episodes[0] ? f.episodes[0].seasonNumber : null, ns = [...new Set(all.map((e) => e.seasonNumber))].sort((a, b) => a - b), ep = f.episodes || [];
      more = cols('minmax(0, 1fr) 120px', title + pick('Season', sn, ns.map((n) => [n, String(n)]), (v) => { f.seasonNumber = v; f.episodes = []; }, { dis: !f.series, ph: '–', w: 120 })) + gap(12)
        + cols('minmax(0, 1fr) 190px', pick('Episode', ep.length ? ep[0].id : null, all.filter((e) => e.seasonNumber === sn).map((e) => [e.id, `${e.episodeNumber}. ${e.title || 'TBA'}`]), (v) => { f.episodes = [all.find((e) => e.id === v)]; on.add(i); }, { dis: sn == null, ph: 'Choose', text: ep.length > 1 ? 'Episodes ' + ep.map((e) => e.episodeNumber).join(', ') : ep.length ? `${ep[0].episodeNumber}. ${ep[0].title || 'TBA'}` : null }) + quality);
    }
    return `<div data-key="f${i}" style="margin-top: ${i ? 22 : 4}px"><div style="${flex} gap: 14px; min-height: 44px">${tick(on.has(i) && ok, 'Import ' + file, ok ? flip : null)}<span style="flex: 1; min-width: 0">${cut(file, 16.5, 500)}${no.length ? cut(no.join(' · '), 14, 400, 'var(--bad)') : ''}</span>${f.size ? t(bytes(f.size), 15, 400, 'var(--mut)') : ''}</div>${gap(8)}${more}</div>`;
  };
  dialog(() => {
    const sel = files ? [...on].filter((i) => matched(files[i], q)) : [], some = files && files.length;
    return {
      title: 'Import by hand', w: 620, sub: some ? 'Check the match, then import.' : '',
      body: err ? empty('The files couldn’t be read', err.message) : !files ? loading('Reading the files') : !some ? empty('No video files found', 'The download may be empty, packed, or already moved.')
        : files.map(one).join('') + gap(14) + line(null, 'When importing', '', val(mode, [['auto', 'Let Plundarr decide'], ['move', 'Move the files'], ['copy', 'Copy the files']], (v) => { mode = v; }, { l: 'When importing', w: 240 })),
      foot: some ? primary('download', busy ? 'Importing' : sel.length > 1 ? `Import ${sel.length} files` : 'Import', { dis: !sel.length || busy, f: async () => { busy = true; draw(); try { await send(q, sel.map((i) => files[i]), mode); close(); toast('Imported ' + plural(sel.length, 'file')); } finally { busy = false; } } }) + cancel() : cancel('Close'),
    };
  });
}

// ---- calendar
const cal = { week: 0, kind: '' };
const plus = (d, n) => { const x = new Date(d); x.setDate(x.getDate() + n); return x; };
function calendar() {
  const span = phone() ? 14 : 7, from = plus(dayStart(Date.now()), cal.week * span), to = plus(from, span), q = { start: from.toISOString(), end: to.toISOString(), unmonitored: false };
  const m = linked('radarr') && cal.kind !== 'show' ? use('radarr', 'calendar', q, 120000) : {}, e = linked('sonarr') && cal.kind !== 'movie' ? use('sonarr', 'calendar', { ...q, includeSeries: true }, 120000) : {};
  const days = [...Array(span)].map(() => []), put = (at, x) => { const n = Math.round((dayStart(at) - from) / 864e5); if (n >= 0 && n < span) days[n].push({ at: new Date(at), ...x }); }, img = (kind, raw) => backdrop(itemOf(kind, raw.id) || { kind, id: raw.id, raw }, 300);
  (m.data || []).forEach((r) => {
    const own = itemOf('movie', r.id), x = { name: r.title, img: img('movie', r), h: '#/movie/' + r.id, done: own ? own.onDisk : r.hasFile };
    [['inCinemas', 'In cinemas'], ['digitalRelease', 'Digital copy'], ['physicalRelease', 'On disc']].forEach(([k, w]) => { if (r[k]) put(r[k], { ...x, note: w }); });
  });
  (e.data || []).forEach((r) => { const s = r.series || (itemOf('show', r.seriesId) || {}).raw || {}, fin = { series: 'Last episode', season: 'Season finale', midseason: 'Midseason finale' }[r.finaleType]; put(r.airDateUtc, { name: s.title || '', img: img('show', { ...s, id: r.seriesId }), h: '#/show/' + r.seriesId, done: r.hasFile, note: fin || (r.episodeNumber === 1 ? seasonName(r.seasonNumber) : clock(r.airDateUtc)), tip: `${epWords(r.seasonNumber, r.episodeNumber)}: ${r.title || 'TBA'}, ${clock(r.airDateUtc)}` }); });
  const errs = {}, now = dayStart(Date.now()).getTime();
  if (m.error) errs.radarr = m.error; if (e.error) errs.sonarr = e.error;
  const dayD = (l, i) => { const d = plus(from, i), today = d.getTime() === now, first = i === 0 || d.getDate() === 1; return `<section style="min-width: 0"><div style="${flex} align-items: baseline; gap: 8px; height: 36px">${t(d.getDate(), 25, 400)}${t(today ? 'Today' : DAYS[d.getDay()] + (cal.week && first ? ', ' + date(d).split(' ')[1] : ''), 15, today ? 600 : 400, today ? 'var(--fg)' : 'var(--lt)')}</div>${l.sort((a, b) => a.at - b.at).map((x) => B(`${wide(x.img, x.name, 'display: block; width: 100%; aspect-ratio: 148 / 84; border-radius: 12px')}${cut(x.name, 16, 500, 'inherit', 'margin-top: 7px')}${cut(x.done ? 'On disk' : x.note, 14.5, 400, 'var(--mut)', 'margin-top: 1px')}`, 'display: block; width: 100%; margin-bottom: 14px; text-align: left; border-radius: 12px', { h: x.h, tip: x.tip, l: `${x.name}, ${x.tip || x.note}` })).join('')}</section>`; };
  if (phone()) {
    const ends = plus(to, -1), mon = (d) => date(d).split(' ')[1], range = `${from.getDate()}${mon(from) === mon(ends) ? '' : ' ' + mon(from)} to ${ends.getDate()} ${mon(ends)}`, l = days.flatMap((x, i) => x.sort((a, b) => a.at - b.at).map((y) => [y, i]));
    const one = ([x, i]) => { const d = plus(from, i), today = d.getTime() === now; return B(`${wide(x.img, x.name, 'position: absolute; inset: 0', '<span style="position: absolute; inset: 0; background: linear-gradient(90deg, #000000E6, #00000099 55%, #00000040)"></span>')}<span style="position: relative; width: 64px; flex-shrink: 0; display: flex; flex-direction: column; gap: 2px"><span style="font-size: 15px; font-weight: ${today ? 600 : 500}">${today ? 'Today' : DAYS[d.getDay()]}</span><span style="font-size: 26px; line-height: 1.1">${d.getDate()}</span></span><span style="position: relative; flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px">${cut2(x.name, 18.5, 500, 'inherit')}<span style="font-size: 15px">${esc(x.done ? 'On disk' : x.note)}</span></span>`, `position: relative; ${flex} gap: 6px; width: 100%; height: 108px; padding: 0 18px; border-radius: 20px; overflow: hidden; text-align: left; color: #FFFFFF`, { h: x.h, l: `${x.name}, ${date(d)}, ${x.tip || x.note}` }); };
    const steps = `<span style="${flex} flex-wrap: wrap; justify-content: space-between; gap: 8px; ${upright() ? 'width: 100%' : ''}">${bb('back', 'Earlier', { p: 11, f: () => { cal.week--; } })}<span style="font-size: 15.5px; font-weight: 500; white-space: nowrap${narrow() ? '; order: -1; flex: 1 0 100%' : ''}">${range}</span>${bb('', 'Later', { p: 11, after: 'right', f: () => { cal.week++; } })}</span>`;
    return act('calendar', upright() ? steps : '',
      problems(errs) + `<div style="${flex} flex-wrap: wrap; gap: 8px; margin-bottom: 14px">${turned() ? steps : ''}${val(cal.kind, [['', 'Movies and shows'], ['movie', 'Movies'], ['show', 'Shows']], (v) => { cal.kind = v; }, { l: 'Show' })}${cal.week ? bb('', 'Today', { f: () => { cal.week = 0; } }) : ''}</div>` + `<div class="twos" style="display: grid; gap: 10px">${l.map(one).join('')}</div>` + (l.length ? '' : m.busy || e.busy ? loading() : t('Nothing comes out in these days.', 16, 400, 'var(--mut)', 'display: block; margin-top: 30px; text-align: center; white-space: normal')));
  }
  return act('calendar', val(cal.kind, [['', 'Everything'], ['movie', 'Movies'], ['show', 'Shows']], (v) => { cal.kind = v; }, { l: 'Show', w: 220 }) + bb('back', 'Earlier', { f: () => { cal.week--; } }) + (cal.week || innerWidth / zoom() >= 1160 ? bb('', 'This week', { dis: !cal.week, f: () => { cal.week = 0; } }) : '') + bb('', 'Later', { after: 'right', f: () => { cal.week++; } }),
    problems(errs) + `<div style="display: grid; grid-template-columns: repeat(7, minmax(0, 1fr)); gap: 10px">${days.map(dayD).join('')}</div>` + (m.busy || e.busy || days.some((x) => x.length) ? '' : t('Nothing comes out in these days.', 16, 400, 'var(--mut)', 'display: block; margin-top: 30px; text-align: center')));
}
const seasonName = (n) => (n === 0 ? 'Special' : 'Season ' + n);

// ---- history
const hs = { kind: '', what: '', n: 60 };
const KINDS = [['', 'Movies and shows'], ['movie', 'Movies'], ['show', 'Shows']];
const WHAT = [['', 'Everything'], ['grabbed', 'Grabbed'], ['imported', 'Imported'], ['failed', 'Download failed'], ['deleted', 'File deleted'], ['renamed', 'File renamed'], ['ignored', 'Download ignored']];
const EV = { movie: { grabbed: 1, imported: 3, failed: 4, deleted: 6, renamed: 8, ignored: 9 }, show: { grabbed: 1, imported: 3, failed: 4, deleted: 5, renamed: 6, ignored: 7 } };
const evName = (r) => { const e = r.eventType, d = r.data || {}; if (/Imported$/.test(e)) return 'Imported'; if (e === 'grabbed') return 'Grabbed'; if (e === 'downloadFailed') return 'Download failed'; if (/FileDeleted$/.test(e)) return d.reason === 'Upgrade' ? 'Upgrade' : 'File deleted'; if (/Renamed$/.test(e)) return 'File renamed'; if (e === 'downloadIgnored') return 'Download ignored'; return 'Other'; };
const nameOf = (k, r) => { const m = k === 'movie' ? r.movie || (itemOf('movie', r.movieId) || {}).raw : r.series || (itemOf('show', r.seriesId) || {}).raw; return { it: m && itemOf(k, m.id), title: (m ? m.title : r.sourceTitle || 'Unknown') + (r.episode ? `, season ${r.episode.seasonNumber}, episode ${r.episode.episodeNumber}` : '') }; };
const hq = (k) => ({ page: 1, pageSize: hs.n, sortKey: 'date', sortDirection: 'descending', ...(k === 'movie' ? { includeMovie: true } : { includeSeries: true, includeEpisode: true }), ...(hs.what ? { eventType: EV[k][hs.what] } : {}) });
function both(path, params) {
  const out = [], errs = {}; let busy = false, total = 0;
  ['movie', 'show'].filter((k) => linked(serverOf(k)) && (!hs.kind || hs.kind === k)).forEach((k) => { const e = use(serverOf(k), path, params(k), 20000); if (e.data) { total += e.data.totalRecords || 0; e.data.records.forEach((r) => out.push({ k, r })); } else if (e.error) errs[serverOf(k)] = e.error; else busy = true; });
  return { l: out.sort((a, b) => new Date(b.r.date) - new Date(a.r.date)), errs, busy, total };
}
/** One line of history in full, and for something that was grabbed the way to look for another copy. */
const detail = (k, r, title) => dialog(() => ({ title: evName(r), sub: `${title} · ${when(r.date)}`, w: 640,
  body: facts([['Release', r.sourceTitle], ['Quality', r.quality && r.quality.quality.name], ['Languages', (r.languages || []).map((x) => x.name).join(', ')], ['Found on', cleanIndexer(r.data && r.data.indexer)], ['Downloader', r.data && (r.data.downloadClientName || r.data.downloadClient)], ['Reason', r.data && (r.data.message || r.data.reason)], ['From', r.data && r.data.droppedPath], ['To', r.data && r.data.importedPath], ['Score', r.customFormatScore ? String(r.customFormatScore) : '']]),
  foot: closeB() + (nameOf(k, r).it ? outl('film', 'Open', { h: `#/${k}/${nameOf(k, r).it.id}` }) : '') + (r.eventType === 'grabbed' && can('admin') ? outl('block', 'Mark as failed', { f: async () => { if (!(await ask('Mark as failed?', `${r.sourceTitle || title} is blocked, and Plundarr looks for another copy.`, ['block', 'Block and search']))) return; await arrOf(k).post('history/failed/' + r.id); close(); toast('Marked as failed. Searching for another.'); stale(serverOf(k) + '/history'); } }) : '') }));
function history() {
  const { l, errs, busy, total } = both('history', hq), shown = l.slice(0, hs.n), g = 'display: grid; grid-template-columns: minmax(0, 420fr) minmax(0, 240fr) minmax(0, 200fr) minmax(0, 245fr); align-items: center; gap: 0 20px';
  const rowH = ({ k, r }) => { const { title } = nameOf(k, r); return `<div data-key="${k}${r.id}" class="row">${B(cut(title, 16.5, 500) + cut(evName(r), 15.5, 400, 'var(--lt)') + cut((r.quality && r.quality.quality.name) || '–', 15.5, 400, 'var(--lt)') + cut(daysAgo(r.date) === 0 ? clock(r.date) : when(r.date), 15.5, 400, 'var(--lt)'), `${g}; width: 100%; min-height: 62px; text-align: left`, { cls1: 'l', l: 'Details of ' + title, f: () => detail(k, r, title) })}</div>`; };
  if (phone()) return act('history', val(hs.what, WHAT, (v) => { hs.what = v; hs.n = 60; }, { l: 'What happened' }) + val(hs.kind, turned() ? KINDS.map((x) => (x[0] ? x : ['', 'All'])) : KINDS, (v) => { hs.kind = v; hs.n = 60; }, { l: 'Show' }), problems(errs) + (shown.length ? `<div class="twos">${shown.map(({ k, r }) => {
    const { it, title } = nameOf(k, r), what = evName(r);
    return `<div data-key="${k}${r.id}" class="row">${B(`${thumb(it && it.poster, title, 46)}<span style="flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px">${cut2(title.replace(/, season (\d+), episode (\d+)$/, (x, a, b) => ` ${epCode(a, b)}`), 17, 500)}<span style="font-size: 14.5px; color: ${/fail/i.test(what) ? 'var(--bad)' : 'var(--lt)'}">${what === 'Upgrade' ? 'Upgraded' : esc(what)}</span><span style="font-size: 14.5px; color: var(--mut)">${esc([(r.quality && r.quality.quality.name) || '', daysAgo(r.date) === 0 ? clock(r.date) : when(r.date)].filter(Boolean).join(' · '))}</span></span>`, `${flex} gap: 14px; width: 100%; min-height: 84px; text-align: left; border-radius: 10px`, { l: 'Details of ' + title, f: () => detail(k, r, title) })}</div>`;
  }).join('')}</div>` + (total > shown.length ? `<div style="padding-top: 12px">${bb('down', 'Show more', { f: () => { hs.n += 100; } })}</div>` : '') : busy ? loading() : empty('Nothing here yet', '', '', 'activity')));
  return act('history', val(hs.what, WHAT, (v) => { hs.what = v; hs.n = 60; }, { l: 'What happened', w: 260 }) + val(hs.kind, KINDS, (v) => { hs.kind = v; hs.n = 60; }, { l: 'Show', w: 260 }), problems(errs) + (shown.length ? `<div style="${g}; min-height: 30px">${['Title', 'What happened', 'Quality', 'When'].map((x) => t(x, 14, 500, 'var(--mut)')).join('')}</div>${shown.map(rowH).join('')}` + (total > shown.length ? `<div style="${flex} padding-top: 12px">${bb('down', 'Show more', { f: () => { hs.n += 100; } })}</div>` : '') : busy ? loading() : empty('Nothing here yet', '', '', 'activity')));
}

// ---- blocklist
function blocklist() {
  const { l, errs, busy } = both('blocklist', () => ({ page: 1, pageSize: 500, sortKey: 'date', sortDirection: 'descending' }));
  const fresh = () => stale('radarr/blocklist', 'sonarr/blocklist'), allow = async (some) => {
    for (const k of ['movie', 'show']) { const ids = some.filter((x) => x.k === k).map((x) => x.r.id); if (ids.length) await arrOf(k).del('blocklist/bulk', null, { ids }); }
    st.sel = null; await fresh(); toast(some.length === 1 ? 'That release may be picked again' : `${some.length} releases may be picked again`);
  };
  const clear = async () => { if (await ask('Clear the blocklist?', l.length === 1 ? 'The release may be picked again.' : `All ${l.length} releases may be picked again.`, ['trash', 'Clear'], { keep: 'Keep the list' })) await allow(l); };
  const idOf = (x) => x.k + x.r.id, p = st.sel ? l.filter((x) => st.sel.has(idOf(x))) : [];
  const nameB = ({ k, r }) => { const m = nameOf(k, { ...r, episode: null }).title, ep = k === 'show' && /S\d\dE\d\d(?:-?E?\d\d)?/i.exec(r.sourceTitle || ''); return `${m}${ep ? ' ' + ep[0].toUpperCase() : ''}, ${copyName({ ...r, title: r.sourceTitle }).replace(/^(Web|Telesync|Cam|Tv) /, (x) => x.toLowerCase())}`; };
  const whyB = (r) => (!r.message || /manual|user|plundarr/i.test(r.message) ? 'You blocked it' : 'The download failed');
  const body = l.length ? table(st.sel ? 'minmax(0, 560fr) minmax(0, 250fr) 150px 26px' : 'minmax(0, 560fr) minmax(0, 230fr) 140px 150px', ['Release', 'Why', 'When', ''], l.map((x) => {
    const title = nameB(x), c = [[`<span class="cut" title="${esc([x.r.sourceTitle, cleanIndexer(x.r.indexer), x.r.message].filter(Boolean).join('\n'))}" style="font-size: 16.5px; font-weight: 500; white-space: nowrap">${esc(title)}</span>`], whyB(x.r), when(x.r.date, 1), [st.sel ? tick(st.sel.has(idOf(x)), 'Select ' + title, () => { if (!st.sel.delete(idOf(x))) st.sel.add(idOf(x)); }) : can('admin') ? bb('check', 'Allow again', { s: 40, x: 'margin-left: auto', l: `Allow ${title} again`, f: () => allow([x]) }) : '']];
    c.key = idOf(x);
    return c;
  }), { rh: 66 }) : busy ? loading() : empty('Nothing is blocked', 'Releases that failed or that you blocked are listed here.', '', 'block');
  if (phone() && l.length) {
    const list = `<div class="twos">${l.map((x) => {
      const m = nameOf(x.k, { ...x.r, episode: null }).title, ep = x.k === 'show' && /S\d\dE\d\d(?:-?E?\d\d)?/i.exec(x.r.sourceTitle || ''), title = m + (ep ? ' ' + ep[0].toUpperCase() : ''), key = idOf(x), on = st.sel && st.sel.has(key), words1 = `<span style="flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; text-align: left">${cut2(title, 17, 500)}<span style="font-size: 14.5px; color: var(--lt)">${esc(copyName({ ...x.r, title: x.r.sourceTitle }))}</span><span style="font-size: 14.5px; color: var(--mut)">${esc(`${whyB(x.r)} · ${when(x.r.date, 1)}`)}</span></span>`;
      return `<div data-key="${key}" class="row" style="${flex} gap: 10px; min-height: 86px">${st.sel ? B(words1 + box(on), `${flex} gap: 12px; width: 100%; border-radius: 10px`, { l: title, a: ` role="checkbox" aria-checked="${!!on}"`, f: () => { if (!st.sel.delete(key)) st.sel.add(key); } }) : words1 + (can('admin') ? bb('check', 'Allow again', { p: 12, l: `Allow ${title} again`, f: () => allow([x]) }) : '')}</div>`;
    }).join('')}</div>`;
    if (st.sel) return bulkBar(p.length, [['check', 'Allow again', () => allow(p)]], { done: () => { st.sel = null; }, all: () => { st.sel = new Set(l.map(idOf)); }, none: () => { st.sel = new Set(); } }) + `<main class="pg0">${list}${bulkRoom()}</main>`;
    return act('blocklist', val(hs.kind, KINDS.map((x) => (x[0] ? x : ['', 'All'])), (v) => { hs.kind = v; }, { l: 'Show' }) + (can('admin') ? selectButton(() => { st.sel = new Set(); }) + bb('trash', turned() ? 'Clear all' : 'Clear the list', { f: clear }) : ''), problems(errs) + list);
  }
  if (st.sel) return bulkBar(p.length, [['check', 'Allow again', () => allow(p)]], { done: () => { st.sel = null; }, all: () => { st.sel = new Set(l.map(idOf)); }, none: () => { st.sel = new Set(); }, hint: 'Choose some releases' }) + `<main class="pg0">${body}${bulkRoom()}</main>`;
  return act('blocklist', val(hs.kind, KINDS, (v) => { hs.kind = v; }, { l: 'Show', w: 260 }) + (l.length && can('admin') ? selectButton(() => { st.sel = new Set(); }) + bb('trash', 'Clear the list', { f: clear }) : ''), problems(errs) + body);
}

let timer = 0;
export const activityPage = {
  title: ([a]) => TABS[a || ''] || 'Activity',
  view: ([a, b]) => (a === 'remote' ? (phone() ? remoteView(b, page) : act('remote', '', remoteView(b))) : a === 'calendar' ? calendar() : a === 'history' ? history() : a === 'blocklist' ? blocklist() : queue()),
  open: ([a, b]) => {
    clearInterval(timer); st.sel = null; remoteClose();
    if (a === 'remote') remoteOpen(b); else if (a === 'history') stale('radarr/history', 'sonarr/history'); else if (a === 'blocklist') stale('radarr/blocklist', 'sonarr/blocklist');
    else if (!a) { loadQueue(true); timer = setInterval(() => { if (!document.hidden) loadQueue(true); }, 5000); }
  },
  close: () => { clearInterval(timer); st.sel = null; remoteClose(); },
  esc: () => (st.sel ? ((st.sel = null), true) : false),
};
