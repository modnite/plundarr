// Search and add: your own library first, then everything Radarr and Sonarr can find.
import { draw, debounce } from './ui.js';
import { flex, B, box, bb, h1, thumb, two, grow, loading, empty } from './kit.js';
import { S, can, linked, toItem, serverName, serverOf, arrOf } from './data.js';
import { page, find, onType } from './shell.js';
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

const soonOut = (it) => it.kind === 'movie' && !it.id && ((it.year && it.year > new Date().getFullYear()) || /announced|tba/i.test(it.raw.status || ''));
const word = (it) => [it.year, it.id ? 'In your library' : soonOut(it) ? 'Not released' : it.kind === 'show' && !it.year ? it.raw.network : ''].filter(Boolean).join(' · ');
const res = (it) => {
  const on = sel && sel.has(it.key), flip = () => { if (!sel.delete(it.key)) sel.set(it.key, it); };
  const inner = `${thumb(it.poster, it.title, 62)}${two(it.title, word(it), { z: 17.5, z2: 15.5 })}`, css = `${flex} gap: 14px; flex: 1; min-width: 0; text-align: left; border-radius: 10px`, tip = { tip: it.raw.overview || '' };
  return `<div data-key="${it.key}" style="${flex} gap: 14px; height: 108px">${sel ? B(inner + grow + box(on), css, { f: flip, l: it.title, a: ` role="checkbox" aria-checked="${!!on}"` }) : it.id ? B(inner, css, { h: `#/${it.kind}/${it.id}` }) + bb('film', 'Open', { h: `#/${it.kind}/${it.id}`, l: 'Open ' + it.title }) : can('add') ? B(inner, css, { ...tip, f: () => addDialog(it), l: 'Add ' + it.title }) + bb('plus', 'Add', { l: 'Add ' + it.title, f: () => addDialog(it, () => { st.q = ''; run(); }) }) : `<span style="${css}">${inner}</span>`}</div>`;
};
/** Your own titles show at once, while the servers still search. */
function titlesOf(kind) {
  const lib = ((kind === 'movie' ? S.movies : S.shows) || []), q = st.q.toLowerCase(), have = lib.filter((x) => q && x.title.toLowerCase().includes(q)), found = st[kind], l = found ? found.map((x) => (x.id ? lib.find((y) => y.id === x.id) || x : x)) : have;
  const own = found ? have.filter((x) => !l.some((y) => y.id === x.id)) : [];
  return [...own, ...l].sort((a, b) => (b.id ? 1 : 0) - (a.id ? 1 : 0)).slice(0, 40);
}
function side(kind, right) {
  const name = kind === 'movie' ? 'Movies' : 'Shows', all = titlesOf(kind).filter((x) => !sel || !x.id);
  return `<section style="min-width: 0"><div style="${flex} gap: 10px; min-height: 42px; margin-bottom: 10px"><div style="flex: 1; min-width: 0">${h1(name, sel ? 19 : 27).replace(/<(\/?)h1/g, '<$1h2')}</div>${right}</div>${!linked(serverOf(kind)) ? empty(serverName(kind) + ' isn’t linked') : all.map(res).join('') + (!st[kind] ? loading('Searching') : st.err[kind] ? empty(serverName(kind) + ' couldn’t search', st.err[kind].message) : !all.length ? empty(sel ? 'Nothing to add here' : 'Nothing found') : '')}</section>`;
}
export const searchPage = {
  title: 'Search and add', keep: true,
  open: () => { if (!find.q && st.q) find.q = st.q; run(); setTimeout(() => { const e = document.getElementById('find'); if (e && document.activeElement !== e && !st.q) e.focus(); }, 0); },
  close: () => { sel = null; }, esc: () => (sel ? ((sel = null), true) : false),
  view: () => {
    const two2 = (r = '') => `<div style="display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 50px">${side('movie', r)}${side('show', '')}</div>`, some = [...(st.movie || []), ...(st.show || [])];
    if (sel) return bulkBar(sel.size, [], { right: bb('plus', sel.size ? `Add ${sel.size} ${sel.size === 1 ? 'title' : 'titles'}` : 'Add', { on: 1, dis: !sel.size, f: () => addMany([...sel.values()], again) }), done: () => { sel = null; }, all: () => ['movie', 'show'].forEach((k) => (st[k] || []).slice(0, 40).forEach((x) => { if (!x.id) sel.set(x.key, x); })), none: () => sel.clear(), hint: 'Choose titles to add' }) + `<main style="padding: 0 48px 48px">${two2()}</main>`;
    if (!st.q) return page(`<div style="padding-top: 52px">${empty('Find a movie or show', 'Type a name at the top. A TMDB, IMDb or TVDB number works too.', '', 'search')}</div>`);
    if (st.movie && st.show && !st.err.movie && !st.err.show && !titlesOf('movie').length && !titlesOf('show').length) return page(`<div style="padding-top: 52px">${empty('No movie or show by that name', 'Check the spelling, or try fewer words.', bb('refresh', 'Search again', { f: () => { st.q = ''; run(); } }), 'search')}</div>`);
    return page(two2(can('add') && some.some((x) => !x.id) ? selectButton(() => { sel = new Map(); }) : ''));
  },
};
