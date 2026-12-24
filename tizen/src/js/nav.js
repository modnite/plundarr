// Remote-control focus: arrow keys move to the nearest focusable (.f) in that direction inside the
// topmost .scope, Enter clicks, Back goes back. The focused element turns white in CSS.

export const KEY = {
  LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, ENTER: 13,
  BACK: 10009, ESC: 27, BACKSPACE: 8,
  PLAY_PAUSE: 10252, PLAY: 415, PAUSE: 19, STOP: 413, FF: 417, RW: 412, NEXT: 10233, PREV: 10232,
  IME_DONE: 65376, IME_CANCEL: 65385,
};

export function registerTvKeys() {
  try {
    if (window.tizen && tizen.tvinputdevice) {
      ['MediaPlayPause', 'MediaPlay', 'MediaPause', 'MediaStop', 'MediaFastForward', 'MediaRewind', 'MediaTrackNext', 'MediaTrackPrevious']
        .forEach((k) => { try { tizen.tvinputdevice.registerKey(k); } catch (e) { /* not on this model */ } });
    }
  } catch (e) { /* not a TV */ }
}

export function topScope() {
  const scopes = document.querySelectorAll('.scope');
  return scopes[scopes.length - 1] || document.body;
}

function visible(el) {
  if (!el.offsetParent && getComputedStyle(el).position !== 'fixed') return false;
  const r = el.getBoundingClientRect();
  return r.width > 0 && r.height > 0;
}

export function focusables(root) {
  return Array.prototype.filter.call((root || topScope()).querySelectorAll('.f'), (el) => !el.classList.contains('disabled') && visible(el));
}

/** Focus without the browser's own jump-scroll; scroll containers are moved by reveal(). */
export function focus(el) {
  if (!el) return;
  try { el.focus({ preventScroll: true }); } catch (e) { el.focus(); }
  reveal(el);
}

/**
 * Scrolls every scrolling ancestor just enough to show [el] with a margin. The scroll glides there
 * (see glide) instead of jumping, and works from where each list is heading, so a held key keeps
 * one smooth motion going.
 */
export function reveal(el) {
  let p = el.parentElement;
  while (p && p !== document.body) {
    const cs = getComputedStyle(p);
    const r = el.getBoundingClientRect();
    const pr = p.getBoundingClientRect();
    if (/(auto|scroll|hidden)/.test(cs.overflowX) && p.scrollWidth > p.clientWidth) {
      const m = Number(p.dataset.marginX || 96);
      const at = aim(p, 'scrollLeft');
      const left = r.left - pr.left + p.scrollLeft;          // el's place inside the list
      if (left < at + m) glide(p, 'scrollLeft', left - m);
      else if (left + r.width > at + p.clientWidth - m) glide(p, 'scrollLeft', left + r.width - p.clientWidth + m);
    }
    if (/(auto|scroll|hidden)/.test(cs.overflowY) && p.scrollHeight > p.clientHeight) {
      if (p.dataset.snapTop !== undefined) {
        // Rows of a library: the row in focus sits at the top of the list.
        const row = el.closest('[data-row]');
        if (row && p.contains(row)) glide(p, 'scrollTop', !row.previousElementSibling ? 0 : row.getBoundingClientRect().top - pr.top + p.scrollTop - Number(p.dataset.snapTop || 0));
      } else {
        const m = Number(p.dataset.marginY || 80);
        const at = aim(p, 'scrollTop');
        const top = r.top - pr.top + p.scrollTop;
        if (top < at + m) glide(p, 'scrollTop', top - m);
        else if (top + r.height > at + p.clientHeight - m) glide(p, 'scrollTop', top + r.height - p.clientHeight + m);
      }
    }
    p = p.parentElement;
  }
}

const GLIDE_MS = 190;
const raf = window.requestAnimationFrame ? window.requestAnimationFrame.bind(window) : (f) => setTimeout(() => f(Date.now()), 16);
const now = () => (window.performance && performance.now ? performance.now() : Date.now());

/** Where [p] is scrolling to (or is, when it isn't moving). */
function aim(p, prop) {
  const g = p['_g' + prop];
  return g ? g.to : p[prop];
}

/** Moves p[prop] (scrollTop or scrollLeft) to [to] over GLIDE_MS, easing out; a new target takes over smoothly. */
export function glide(p, prop, to) {
  const max = prop === 'scrollTop' ? p.scrollHeight - p.clientHeight : p.scrollWidth - p.clientWidth;
  to = Math.round(Math.max(0, Math.min(max, to)));
  const key = '_g' + prop;
  const g = p[key];
  if (g ? g.to === to : p[prop] === to) return;
  const from = p[prop];
  const anim = { from, to, start: now() };
  p[key] = anim;
  const step = () => {
    if (p[key] !== anim) return;                       // a newer target took over
    const t = Math.min(1, (now() - anim.start) / GLIDE_MS);
    const e = 1 - Math.pow(1 - t, 3);
    p[prop] = Math.round(anim.from + (anim.to - anim.from) * e);
    if (t < 1) raf(step); else p[key] = null;
  };
  raf(step);
}

/** Moves focus one step. Returns true if it moved. */
export function move(dir) {
  const cur = document.activeElement;
  const scope = topScope();
  if (!cur || !scope.contains(cur) || !cur.classList.contains('f')) {
    focus(preferred(scope));
    return true;
  }
  const near = nearby(cur, dir);
  if (near) { focus(near); return true; }
  // Full search: measures every focusable on the page, so only when the fast path has no answer.
  const all = focusables(scope);
  // A group can send focus elsewhere when you leave it (e.g. Left out of a row into the menu).
  const c = cur.getBoundingClientRect();
  const cx = (c.left + c.right) / 2, cy = (c.top + c.bottom) / 2;
  let best = null, bestScore = Infinity;
  all.forEach((el) => {
    if (el === cur) return;
    const r = el.getBoundingClientRect();
    const x = (r.left + r.right) / 2, y = (r.top + r.bottom) / 2;
    let main, cross, overlap;
    // The row across the top is reached with Up only, never sideways out of a page.
    if ((dir === 'left' || dir === 'right') && !el.closest('.topbar') !== !cur.closest('.topbar')) return;
    if ((dir === 'left' || dir === 'right') && el.closest('.menu') !== cur.closest('.menu')) return;
    // The same goes for what can be done with picked things: its last button is the end.
    if ((dir === 'left' || dir === 'right') && el.closest('.selbar') !== cur.closest('.selbar')) return;
    if (dir === 'left') { if (r.right > c.left + 4 && x >= cx) return; main = c.left - r.right; cross = Math.abs(y - cy); overlap = r.bottom > c.top && r.top < c.bottom; }
    else if (dir === 'right') { if (r.left < c.right - 4 && x <= cx) return; main = r.left - c.right; cross = Math.abs(y - cy); overlap = r.bottom > c.top && r.top < c.bottom; }
    else if (dir === 'up') { if (r.bottom > c.top + 4 && y >= cy) return; main = c.top - r.bottom; cross = Math.min(Math.abs(x - cx), Math.abs(r.left - c.left)); overlap = r.right > c.left && r.left < c.right; }
    else { if (r.top < c.bottom - 4 && y <= cy) return; main = r.top - c.bottom; cross = Math.min(Math.abs(x - cx), Math.abs(r.left - c.left)); overlap = r.right > c.left && r.left < c.right; }
    // Up/Down: an item lined up on the left counts as in line too, so a wide field leads to the first
    // button under it (Test and save), not the one nearest its middle.
    main = Math.max(0, main);
    // Things in line with the current one win; then the nearest.
    const score = (overlap ? 0 : 100000) + main + cross * (overlap ? 0.5 : 3);
    if (score < bestScore) { bestScore = score; best = el; }
  });
  if (!best) return false;
  // Up into the menu lands on the page you are on.
  const menu = best.closest('.menu');
  if (menu && !menu.contains(cur)) best = menu.querySelector('.tword.on') || best;
  // Entering a group (menu, a row) lands on its remembered item, not the geometrically nearest.
  const group = best.closest('[data-group]');
  if (group && !group.contains(cur)) {
    const remembered = group._last && group.contains(group._last) && visible(group._last) ? group._last : group.querySelector('.f.selected');
    if (remembered && group.dataset.group === 'menu') best = remembered;
    else if (remembered && group.dataset.group === 'row' && dir !== 'left' && dir !== 'right') best = remembered;
  }
  focus(best);
  return true;
}

/**
 * Fast path for library rows ([data-row] inside a snapTop list): looks only at this row (Left/Right) or
 * the next rows (Up/Down) instead of measuring every poster on the page, which got slow with a big
 * library. Returns null to fall back to the full search (e.g. Left from the first poster to the menu).
 */
function nearby(cur, dir) {
  const row = cur.closest && cur.closest('[data-row]');
  if (!row || !row.parentElement || !row.parentElement.closest('[data-snap-top]') || cur.closest('[data-group]')) return null;
  const c = cur.getBoundingClientRect();
  const cx = (c.left + c.right) / 2;
  if (dir === 'left' || dir === 'right') {
    const list = Array.prototype.filter.call(row.querySelectorAll('.f'), (el) => !el.classList.contains('disabled'));
    const i = list.indexOf(cur);
    return list[dir === 'left' ? i - 1 : i + 1] || null;
  }
  let next = dir === 'up' ? row.previousElementSibling : row.nextElementSibling;
  for (let tries = 0; next && tries < 4; tries++) {
    const opts = Array.prototype.filter.call(next.querySelectorAll('.f'), (el) => !el.classList.contains('disabled'));
    if (opts.length) {
      let best = null, bestD = Infinity;
      opts.forEach((el) => {
        const r = el.getBoundingClientRect();
        const d = Math.abs((r.left + r.right) / 2 - cx);
        if (d < bestD) { bestD = d; best = el; }
      });
      return best;
    }
    next = dir === 'up' ? next.previousElementSibling : next.nextElementSibling;
  }
  return null;
}

export function preferred(scope) {
  return scope.querySelector('.f[data-autofocus]') || focusables(scope)[0];
}

document.addEventListener('focusin', (e) => {
  const g = e.target.closest && e.target.closest('[data-group]');
  if (g) g._last = e.target;
  // The white behind a poster or an episode takes in its title too, so it is drawn by the card around it.
  Array.prototype.forEach.call(document.querySelectorAll('.lit'), (c) => c.classList.remove('lit'));
  const card = e.target.closest && e.target.matches('.poster, .epthumb') && e.target.closest('.card, .epcard');
  if (card) card.classList.add('lit');
});
