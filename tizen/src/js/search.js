// Search: what is in the library already at the left, what can be added at the right.
import { data, allTitles } from './data.js';
import { focus, preferred, glide } from './nav.js';
import { h, clear, button, poster, field, fit, fadeLong, spinner, emptyPage } from './ui.js';
import { openDetails } from './details.js';
import { addTitle, addMany } from './manage.js';
import { Picks, tickMark, selectButton, fillBar, plural } from './bulk.js';
import { tileStatus } from './library.js';
import { shell, syncBar, stopPicking, backFromPicking } from './shell.js';

const kind = (it) => [it.year, it.service === 'RADARR' ? 'Movie' : 'Show'].filter(Boolean).join(' · ');
/** "2017 · On disk": where a title of yours stands. */
const have = (it) => [it.year, it.service === 'SONARR' && !it.missing && it.raw.statistics && it.raw.statistics.episodeFileCount ? plural(it.raw.statistics.episodeFileCount, 'episode') + ' on disk' : tileStatus(it).text].filter(Boolean).join(' · ');

export function renderSearch(v) {
  let seq = 0, text = '', mine = [], free = [], errors = [], state = 'start';
  const input = field('', '', { cls: 'sfield', icon: 'search', placeholder: 'Movie or show', hint: 'Press OK to type', onDone: (t) => run(t) });
  input.dataset.autofocus = '';
  const inside = h('div'), scroller = h('div', { class: 'rows', dataset: { marginY: '60' } }, inside);
  v.appendChild(input); v.appendChild(scroller);
  const picks = v._picks = new Picks();
  const type = () => { focus(input); input.click(); };
  v._type = type;

  const row = (it, away) => {
    const r = h('div', { class: 'found f', tabindex: '-1' }, h('span', { class: 'fpic', style: it.poster ? 'background-image:url("' + it.poster + '")' : null }), h('span', { class: 'ftext' }, h('div', { class: 'fname', text: it.title }), h('div', { class: 'fsub', text: away ? kind(it) : have(it) })));
    r._item = it;
    r.addEventListener('click', () => openDetails(it, { onAdded: () => run(text) }));
    if (!away) return r;
    const add = button('Add', () => addTitle(data.clients[it.service], it, () => run(text)), { icon: 'down', small: true });
    add._item = it;
    return h('div', { class: 'new' }, r, add);
  };

  const draw = () => {
    const a = document.activeElement, had = a && inside.contains(a) && a._item;
    clear(inside);
    v.classList.toggle('picking', picks.on);
    if (state === 'busy') { inside.appendChild(h('div', { class: 'blank' }, spinner())); return; }
    if (state === 'start') { inside.appendChild(emptyPage('search', 'What do you want to watch?', 'Type the name of a movie or a show.', [button('Type a name', type, { icon: 'search' })])); return; }
    if (picks.on) {
      const grid = h('div', { class: 'cards foundgrid' }, free.map((it) => {
        const c = poster(it, () => { picks.toggle(it.key); mark(); }, null, { status: { text: kind(it) } });
        c.firstChild._item = it; c.firstChild.appendChild(tickMark());
        return c;
      }));
      inside.appendChild(grid);
      fadeLong(grid); mark();
      return;
    }
    errors.forEach(([service, message]) => inside.appendChild(h('div', { class: 'line sorry' }, h('span', { text: "Can't search " + (service === 'RADARR' ? 'Radarr' : 'Sonarr') + ': ' + message }), button('Try again', () => run(text), { icon: 'restart', small: true }))));
    if (!mine.length && !free.length) {
      if (!errors.length) inside.appendChild(emptyPage('search', 'No movie or show by that name', 'Check the spelling and try again.', [button('Type again', type, { icon: 'search' })]));
      return;
    }
    const cols = h('div', { class: 'scols' });
    if (mine.length) cols.appendChild(h('div', { class: 'scol' }, h('div', { class: 'headline' }, h('h3', { text: 'In your library' })), mine.map((it) => row(it))));
    if (free.length) cols.appendChild(h('div', { class: 'scol' }, h('div', { class: 'headline' }, h('h3', { text: 'Not in your library' }),
      free.length > 1 ? selectButton(() => { picks.on = true; draw(); syncBar(); focus(inside.querySelector('.f')); }) : null), free.map((it) => row(it, true))));
    inside.appendChild(cols);
    Array.prototype.forEach.call(cols.querySelectorAll('.fname'), (n) => fit(n, 0.62));
    if (had) focus(Array.prototype.filter.call(inside.querySelectorAll('.f'), (x) => x._item && x._item.key === had.key)[0] || preferred(v));
  };

  // ---- picking several to add at once
  const mark = () => { Array.prototype.forEach.call(inside.querySelectorAll('.poster.f'), (b) => b.parentNode.classList.toggle('picked', picks.has(b._item.key))); syncBar(); };
  v._redraw = draw;
  v._back = () => backFromPicking(v);
  v._fillBar = (box) => {
    const items = free.filter((it) => picks.has(it.key));
    fillBar(box, items.length, [['down', items.length ? 'Add ' + items.length + (items.length === 1 ? ' title' : ' titles') : 'Add', () => {
      const parts = Object.keys(data.clients).map((k) => [data.clients[k], items.filter((it) => it.service === k)]).filter((x) => x[1].length);
      stopPicking(v);
      // Movies first, then shows: each server has its own qualities and folders.
      const next = () => { const p = parts.shift(); if (p) setTimeout(() => addMany(p[0], p[1], () => { if (parts.length) setTimeout(next, 0); else run(text); }), 0); };
      next();
    }]], { done: () => stopPicking(v) });
  };

  const run = (what) => {
    what = String(what || '').trim();
    if (!what) return;
    const my = ++seq;
    text = what;
    if (picks.on) stopPicking(v);
    state = 'busy'; draw();
    const local = allTitles();
    Promise.all(Object.keys(data.clients).map((k) => data.clients[k].lookup(what).then((list) => ({ k, list }), (e) => ({ k, list: [], error: e.message })))).then((parts) => {
      if (my !== seq) return;
      parts.sort((a) => (a.k === 'RADARR' ? -1 : 1));
      mine = []; free = [];
      errors = parts.filter((p) => p.error).map((p) => [p.k, p.error]);
      // The best match of each server first, then the second of each: a show isn't under thirty movies.
      const longest = Math.max.apply(null, [0].concat(parts.map((p) => p.list.length)));
      for (let i = 0; i < Math.min(30, longest); i++) parts.forEach((p) => {
        const it = p.list[i];
        if (!it) return;
        // Titles already in the library open their library entry (with Play, monitoring and so on).
        const owned = local.filter((x) => x.service === it.service && x.inLibrary && ((it.raw.tmdbId && x.raw.tmdbId === it.raw.tmdbId) || (it.raw.tvdbId && x.raw.tvdbId === it.raw.tvdbId)))[0];
        if (owned || it.inLibrary) mine.push(owned || it); else free.push(it);
      });
      state = 'done';
      scroller.scrollTop = 0;
      draw();
      // A new search ends on what it found, unless the remote has gone somewhere else meanwhile.
      const at = document.activeElement, first = inside.querySelector('.f');
      if (first && shell.section === 'search' && (!at || at === document.body || at === input)) { focus(first); glide(scroller, 'scrollTop', 0); }
    });
  };
  draw();
}
