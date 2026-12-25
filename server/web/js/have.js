// Files you already have: folders on the disk that aren't in the library yet, matched by name. Used by setup and by Settings, Folders and naming.
import { esc, draw, toast, close, debounce } from './ui.js';
import { t, cut, tick, words, val, table, inp, thumb, mrow, dialog, cancel, loading, empty, bb, backB, hd } from './kit.js';
import { arrs } from './api.js';
import { linked, poster, loadLibrary, loadMatches } from './data.js';
import { page } from './shell.js';
import { para } from './set-kit.js';

const st = { kind: 'radarr', radarr: null, sonarr: null, busy: false, profiles: {} };
const WORD = { radarr: ['movie', 'movies', 'Movies'], sonarr: ['show', 'shows', 'Shows'] };
const servers = () => ['radarr', 'sonarr'].filter(linked);
const norm = (x) => String(x || '').toLowerCase().replace(/&/g, 'and').replace(/^(the|a|an) /, '').replace(/[^\p{L}\p{N}]/gu, '');
/** The title and year in a folder name, without quality words and brackets. */
function read(name) {
  let s = name.replace(/[._]+/g, ' ').replace(/\[[^\]]*\]|\{[^}]*\}/g, ' ');
  const y = [...s.matchAll(/(?:^|[\s(])((?:19|20)\d\d)(?=$|[\s)])/g)].filter((m) => m.index > 0).pop();
  if (y) s = s.slice(0, y.index);
  s = s.replace(/\b(480p|576p|720p|1080p|2160p|4k|uhd|bluray|blu-ray|brrip|bdrip|web-?dl|webrip|hdtv|dvdrip|remux|x26[45]|h ?26[45]|hevc|complete|season \d+|s\d\d)\b.*$/i, '').replace(/[\s(-]+$/, '').trim();
  return { title: s || name, year: y ? Number(y[1]) : 0 };
}
async function match(s, r) {
  const w = read(r.name);
  let l = [];
  try { l = await arrs[s].get(s === 'radarr' ? 'movie/lookup' : 'series/lookup', { term: w.title + (w.year ? ' ' + w.year : '') }, { timeout: 60000 }); if (!l.length && w.year) l = await arrs[s].get(s === 'radarr' ? 'movie/lookup' : 'series/lookup', { term: w.title }, { timeout: 60000 }); } catch (e) { /* stays unmatched */ }
  r.options = l.filter((x) => !(x.id > 0)).slice(0, 8);
  const same = (x) => norm(x.title) === norm(w.title) || norm(x.originalTitle) === norm(w.title) || (x.alternateTitles || []).some((a) => norm(a.title) === norm(w.title)), near = (x) => !w.year || Math.abs((x.year || 0) - w.year) <= 1;
  r.m = r.options.find((x) => same(x) && near(x)) || (w.year ? r.options.find((x) => near(x) && (norm(x.title).startsWith(norm(w.title)) || norm(w.title).startsWith(norm(x.title)))) : null) || null;
  r.on = !!r.m; r.busy = false;
  draw();
}
export async function lookForFiles() {
  for (const s of servers()) {
    st[s] = null;
    const [roots, profs] = await Promise.all([arrs[s].get('rootfolder'), arrs[s].get('qualityprofile')]);
    st.profiles[s] = profs;
    // Setup touches one profile, so that is the one to start with.
    const p = profs.find((x) => x.name === 'HD-1080p') || profs[0];
    st[s] = [];
    for (const r of roots) { const full = r.unmappedFolders && r.unmappedFolders.length ? r : await arrs[s].get('rootfolder/' + r.id).catch(() => r); (full.unmappedFolders || []).forEach((f) => st[s].push({ name: f.name, path: f.path, root: r.path, busy: true, m: null, on: false, options: [], profile: p.id })); }
    draw();
    const rows = [...st[s]];
    Promise.all([0, 1, 2, 3].map(async () => { while (rows.length) await match(s, rows.shift()); }));
  }
  if (st[st.kind] && !st[st.kind].length) { const o = servers().find((s) => st[s] && st[s].length); if (o) st.kind = o; }
  draw();
}
function find(r) {
  const s = st.kind; let q = read(r.name).title, res = r.options, busy = false;
  const look = debounce(async () => { const at = q; if (at.trim().length < 2) return; busy = true; draw(); const l = await arrs[s].get(s === 'radarr' ? 'movie/lookup' : 'series/lookup', { term: at }).catch(() => []); if (at === q) { res = l.filter((x) => !(x.id > 0)).slice(0, 20); busy = false; } draw(); }, 400);
  dialog(() => ({
    title: `Which ${WORD[s][0]} is this?`, sub: r.name, w: 560,
    body: inp('Name', q, (v) => { q = v; look(); }) + `<div class="scroll" style="height: 320px; margin: 12px -14px 0">${busy ? loading('Searching') : res.length ? res.map((x) => mrow(thumb(poster(x), x.title, 32), x.title, '', { h2: 62, sub: x.year ? String(x.year) : '', f: () => { r.m = x; r.on = true; if (!r.options.includes(x)) r.options.unshift(x); close(); } })).join('') : para('Nothing found.', 'margin: 16px 0')}</div>`,
    foot: cancel(),
  }));
}
const chosen = () => (st[st.kind] || []).filter((r) => r.on && r.m);
async function add() {
  const s = st.kind, l = chosen(), film = s === 'radarr';
  const made = l.map((r) => ({ ...r.m, id: 0, path: r.path, rootFolderPath: r.root, qualityProfileId: r.profile, monitored: true, ...(film ? { minimumAvailability: 'released', addOptions: { searchForMovie: false, monitor: 'movieOnly' } } : { seasonFolder: true, monitorNewItems: 'all', seriesType: r.m.seriesType || 'standard', addOptions: { monitor: 'all', searchForMissingEpisodes: false, searchForCutoffUnmetEpisodes: false } }) }));
  await arrs[s].post(film ? 'movie/import' : 'series/import', made, null, { timeout: 180000 });
  st[s] = st[s].filter((r) => !l.includes(r));
  toast(`Added ${l.length} ${WORD[s][l.length === 1 ? 0 : 1]}`);
  loadLibrary(film ? 'movie' : 'show'); setTimeout(() => { loadLibrary(film ? 'movie' : 'show'); loadMatches(); }, 10000);
  const other = servers().find((x) => x !== s && st[x] && st[x].length);
  if (!chosen().length && other) st.kind = other;
}
const now = () => { const l = servers(); if (!l.includes(st.kind)) st.kind = l[0]; return st.kind; };
/** Movies or shows, when both have folders. */
export const haveTabs = () => (servers().length > 1 ? words(servers().map((x) => [x, WORD[x][2] + (st[x] ? ' ' + st[x].length : '')]), now(), (v) => { st.kind = v; }, { l: 'Movies or shows' }) : '');
/** The quality everything on this list gets. */
export const haveQuality = () => { const s = now(), p = st.profiles[s] || [], l = st[s] || []; return p.length > 1 && l.length ? val(l[0].profile, p.map((x) => [x.id, x.name]), (v) => { l.forEach((r) => { r.profile = v; }); }, { l: 'Quality', w: 280 }) : ''; };
/** The folders with what was found for them. */
export function haveList(height) {
  const s = now(), l = st[s], busy = l ? l.filter((r) => r.busy).length : 0;
  if (!l) return loading('Looking in your folders');
  if (!l.length) return empty('Nothing left to add', 'Every folder is already in your library.', '', 'folder');
  return `<div class="scroll" style="${height}">${table('26px minmax(0, 420fr) minmax(0, 480fr) 130px', ['', 'Folder', busy ? `Match, looking for ${busy} more` : 'Match', ''], l.map((r) => {
    const flip = () => { if (r.m) r.on = !r.on; else find(r); };
    const row = [[tick(r.on, r.name, flip)], [`<span title="${esc(r.path)}" style="min-width: 0">${cut(r.name, 16, 400)}</span>`], [r.busy ? t('Looking', 16, 400, 'var(--mut)') : r.m ? `${thumb(poster(r.m), r.m.title, 36)}<span style="min-width: 0; margin-left: 14px">${cut(r.m.title + (r.m.year ? ', ' + r.m.year : ''), 16.5, 500)}</span>` : t('Not matched', 16, 400, 'var(--lt)')], [r.busy ? '' : bb('search', r.m ? 'Change' : 'Find it', { s: 40, x: 'margin-left: auto', l: `${r.m ? 'Change' : 'Find'} ${r.name}`, f: () => find(r) })]];
    row.key = r.path; return row;
  }), { rh: 70 })}</div>`;
}
export const addB = (o) => { const n = chosen().length; return bb('plus', `Add ${n} ${WORD[now()][n === 1 ? 0 : 1]}`, { on: 1, ...o, dis: !n, f: add }); };
export const left = () => servers().some((s) => st[s] && st[s].some((r) => r.on && r.m));

export const havePage = {
  title: () => 'Files you already have',
  open: () => { lookForFiles().catch((e) => toast(e.message)); },
  view: () => page(`<div style="margin-bottom: 14px">${backB('Folders and naming', '#/settings/folders')}</div>${hd('Files you already have', haveQuality() + addB(), 'Check the matches, then add them. Files stay where they are.')}${haveTabs()}${haveList('')}`),
};
