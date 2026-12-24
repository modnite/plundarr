// Search and add: your own library first, then everything Radarr and Sonarr can find.
import { draw, debounce, plural } from './ui.js';
import { flex, t, B, box, outl, backT, thumb, lab, two, loading, empty } from './kit.js';
import { S, can, linked, toItem, serverName, serverOf, arrOf } from './data.js';
import { topbar, find, onType } from './shell.js';
import { addDialog } from './details.js';
import { selectButton, bulkBar, addMany } from './bulk.js';

let sel = null; // the titles picked to add, while selecting
const again = () => { sel = null; st.q = ''; run(); };
const st = { q: '', movie: null, show: null, err: {}, run: 0 };
const run = async () => {
  const q = find.q.trim(), n = ++st.run;
  if (q.length < 2) { Object.assign(st, { q: '', movie: null, show: null }); draw(); return; }
  if (q === st.q) return;
  Object.assign(st, { q, movie: null, show: null, err: {} }); draw();
  await Promise.all(['movie', 'show'].filter((k) => linked(serverOf(k))).map(async (k) => {
    try { const l = await arrOf(k).get(k === 'movie' ? 'movie/lookup' : 'series/lookup', { term: q }, { timeout: 60000 }); if (n === st.run) st[k] = (l || []).map((r) => toItem(k, r)); } catch (e) { if (n === st.run) { st.err[k] = e; st[k] = []; } }
    draw();
  }));
};
const soon = debounce(run, 350);
onType((q, now) => (now ? run() : soon()));

const word = (it) => {
  const r = it.raw, now = new Date().getFullYear();
  if (it.kind === 'movie') return [it.year, (it.year && it.year > now) || (r.status && /announced|tba/i.test(r.status)) ? 'Not released' : (r.genres || [])[0]].filter(Boolean).join(' · ');
  return [it.year, it.seasons ? plural(it.seasons, 'season') : r.network].filter(Boolean).join(' · ');
};
const res = (it) => {
  const on = sel && sel.has(it.key), flip = () => { if (!sel.delete(it.key)) sel.set(it.key, it); };
  const inner = `${sel && !it.id ? box(on) : ''}${thumb(it.poster, it.title, 48)}<span style="flex-grow: 1; min-width: 0">${two(it.title, word(it))}</span>`, css = `${flex} gap: 16px; flex-grow: 1; min-width: 0; height: 100%; text-align: left`;
  return `<div data-key="${it.key}" style="${flex} gap: 16px; height: 92px; border-bottom: 1px solid var(--line)">${it.id ? B(inner, css, { h: `#/${it.kind}/${it.id}` }) + t('In library', 14, 600, 'var(--acc)') : sel ? B(inner, css, { f: flip, l: it.title, a: ` role="checkbox" aria-checked="${!!on}"` }) : can('add') ? B(inner, css, { f: () => addDialog(it), l: 'Add ' + it.title }) + outl('', 'Add', { s: 40, p: 20, f: () => addDialog(it, () => { st.q = ''; run(); }) }) : `<span style="${css}">${inner}</span>`}</div>`;
};
function side(kind) {
  const name = kind === 'movie' ? 'Movies' : 'Shows', lib = ((kind === 'movie' ? S.movies : S.shows) || []), q = st.q.toLowerCase();
  if (!linked(serverOf(kind))) return `<section>${lab(name)}${empty(serverName(kind) + ' isn’t linked')}</section>`;
  // Your own titles show at once, while the servers still search.
  const have = lib.filter((x) => q && x.title.toLowerCase().includes(q)), found = st[kind], l = found ? found.map((x) => (x.id ? lib.find((y) => y.id === x.id) || x : x)) : have;
  const own = found ? have.filter((x) => !l.some((y) => y.id === x.id)) : [], all = [...own, ...l].sort((a, b) => (b.id ? 1 : 0) - (a.id ? 1 : 0));
  return `<section>${lab(name, t(found ? `${all.length} found` : '', 13, 500, 'var(--mut)'), 'margin-bottom: 6px')}${all.slice(0, 40).map(res).join('')}${!found ? loading('Searching') : st.err[kind] ? empty(serverName(kind) + ' couldn’t search', st.err[kind].message) : !all.length ? empty('Nothing found') : ''}</section>`;
}
export const searchPage = {
  title: 'Search and add', keep: true,
  open: () => { if (!find.q && st.q) find.q = st.q; run(); setTimeout(() => { const e = document.getElementById('find'); if (e && document.activeElement !== e && !st.q) e.focus(); }, 0); },
  close: () => { sel = null; }, esc: () => (sel ? ((sel = null), true) : false),
  view: () => (sel ? bulkBar(sel.size, [['plus', sel.size ? `Add (${sel.size})` : 'Add', () => addMany([...sel.values()], again)]], { done: () => { sel = null; }, all: () => ['movie', 'show'].forEach((k) => (st[k] || []).slice(0, 40).forEach((x) => { if (!x.id) sel.set(x.key, x); })), none: () => sel.clear(), hint: 'Pick titles to add' })
    : topbar(backT('Search and add') + (can('add') && [...(st.movie || []), ...(st.show || [])].some((x) => !x.id) ? selectButton(() => { sel = new Map(); }) : ''))) + (st.q ? `<div style="display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 56px; padding: 12px 48px 48px">${side('movie')}${side('show')}</div>` : `<div style="padding-top: 120px">${empty('Find a movie or show', 'Type a title. You can also paste a TMDB, IMDb or TVDB number, like tmdb:603.')}</div>`),
};
