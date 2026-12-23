// Files you already have: folders on the disk that aren't in the library yet, matched by name. Used by setup and by Settings, Folders and naming.
import { esc, draw, toast, close, debounce } from './ui.js';
import { flex, grow, t, tick, seg, val, table, status, inp, thumb, mrow, dialog, cancel, loading, primary, backT, B, choose } from './kit.js';
import { arrs } from './api.js';
import { linked, poster, loadLibrary, loadMatches } from './data.js';
import { topbar } from './shell.js';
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
    title: r.name, w: 560, sub: `Which ${WORD[s][0]} is this?`,
    body: inp('Title', q, (v) => { q = v; look(); }) + `<div class="scroll" style="height: 320px; margin-top: 12px">${busy ? loading('Searching') : res.length ? res.map((x) => mrow(null, `${x.title}${x.year ? ` (${x.year})` : ''}`, thumb(poster(x), x.title, 28), { f: () => { r.m = x; r.on = true; if (!r.options.includes(x)) r.options.unshift(x); close(); } })).join('') : para('Nothing found.', 'margin: 16px 0')}</div>`,
    foot: grow + cancel(),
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
/** The switch, the count and the table. */
export function haveList(height) {
  const s = servers().includes(st.kind) ? st.kind : servers()[0], l = st[s];
  st.kind = s;
  const n = l ? l.filter((r) => r.m).length : 0, busy = l && l.some((r) => r.busy), prof = (st.profiles[s] || []).map((p) => [p.id, p.name]);
  return `<div style="${flex} gap: 12px; margin-bottom: 8px">${servers().length > 1 ? seg(servers().map((x) => [x, WORD[x][2] + (st[x] ? ' ' + st[x].length : '')]), s, (v) => { st.kind = v; }, { x: 'width: 240px', l: 'Movies or shows' }) : ''}${grow}${l && l.length ? status(busy ? `Matching, ${l.filter((r) => !r.busy).length} of ${l.length}` : `${n} of ${l.length} matched`, busy ? 'off' : false) : ''}</div>`
    + (!l ? loading('Looking in your folders') : !l.length ? para(`Every folder is already in your library.`, 'margin: 24px 0') : `<div class="scroll" style="${height}">${table('24px minmax(0, 1.2fr) minmax(0, 1fr) 120px', ['', 'Folder', 'Match', 'Quality'], l.map((r) => {
      const opts = r.options.map((x) => [x.tmdbId || x.tvdbId, `${x.title}${x.year ? ` (${x.year})` : ''}`]);
      const row = [[tick(r.on, r.name, () => { if (r.m) r.on = !r.on; else find(r); })], [`<span class="cut" title="${esc(r.path)}">${t(r.name, 14, 600)}</span>`],
        [r.busy ? t('Matching', 14, 500, 'var(--mut)') : r.m ? val(r.m.tmdbId || r.m.tvdbId, [...opts, ['', 'Something else', 'Search by name']], (v) => { if (v === '') { find(r); return; } r.m = r.options.find((x) => (x.tmdbId || x.tvdbId) === v); }, { l: 'Match', text: r.m.title + (norm(read(r.name).title) === norm(r.m.title) && !read(r.name).year && r.m.year ? ` (${r.m.year})` : ''), max: 170, w: 300 }) : notMatched(r)],
        [r.m ? prof.length > 1 ? plainPick(r, prof) : esc((prof[0] || ['', ''])[1]) : '–']];
      row.key = r.path; return row;
    }), { rh: 58 })}</div>`);
}
const notMatched = (r) => B(t('Not matched', 14, 600, 'var(--acc)'), 'height: 40px', { f: () => find(r), tip: 'Search by name' });
const plainPick = (r, prof) => B(`<span class="cut">${esc((prof.find((p) => p[0] === r.profile) || ['', ''])[1])}</span>`, 'height: 40px; max-width: 100%; font-size: 14px; font-weight: 500; color: var(--sub)', { f: (e, el) => choose(el, prof, r.profile, (v) => { r.profile = v; }), tip: 'Quality profile' });
export const addB = (o) => { const n = chosen().length; return primary('', `Add ${n} ${WORD[st.kind][n === 1 ? 0 : 1]}`, { ...o, dis: !n, f: add }); };
export const left = () => servers().some((s) => st[s] && st[s].some((r) => r.on && r.m));

export const havePage = {
  title: () => 'Files you already have',
  open: () => { lookForFiles().catch((e) => toast(e.message)); },
  view: () => topbar(backT('Files you already have', '#/settings/folders'), { on: 'settings' }) + `<main style="max-width: 960px; padding: 8px 48px 64px">${para('Check the matches, then add them. Files stay where they are.', 'margin: 0 0 22px; font-size: 15px')}${haveList('')}<div style="${flex} padding-top: 24px">${grow}${addB({ s: 44 })}</div></main>`,
};
