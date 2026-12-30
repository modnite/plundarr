// A small view layer: pages return HTML text, handlers are registered while drawing, and only what changed is touched.
export const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);

const tables = new Map(), blocks = new Map();
let table = '', list = [];
tables.set('', list);

/** Registers a handler for this draw and returns the attribute that calls it. */
export const on = (kind, fn) => (fn ? ` data-${kind}="${table}:${list.push(fn) - 1}"` : '');

/** A part of the page that is only drawn again when [deps] change. Used for long lists. */
export function block(name, deps, fn) {
  const key = JSON.stringify(deps), old = blocks.get(name);
  if (old && old.key === key && old.alive) { old.used = true; return `<div data-block="${name}" data-same></div>`; }
  const outer = [table, list];
  table = name; list = []; tables.set(name, list);
  const html = fn();
  [table, list] = outer;
  blocks.set(name, { key, used: true, alive: false });
  return `<div data-block="${name}">${html}</div>`;
}

// ---- drawing
let view = () => '', queued = false;
export const setView = (fn) => { view = fn; draw(); };
export function draw() {
  if (queued) return;
  queued = true;
  if (document.hidden) setTimeout(flush, 30); else requestAnimationFrame(flush);
}
const holder = document.createElement('template');
export function flush() {
  queued = false;
  list = []; table = ''; tables.set('', list);
  blocks.forEach((b) => { b.used = false; });
  holder.innerHTML = view();
  morph(document.getElementById('app'), holder.content);
  blocks.forEach((b, name) => { if (b.used) b.alive = true; else { blocks.delete(name); tables.delete(name); } });
  document.querySelectorAll('[role="dialog"] [role="alert"]').forEach((e) => { if (!e.told) { e.told = true; e.scrollIntoView({ block: 'nearest' }); } }); // a message below the fold
  after.splice(0).forEach((f) => f());
}
const after = [];
/** Runs once the page has been drawn. */
export const drawn = (fn) => { after.push(fn); draw(); };

const keyOf = (n) => (n.nodeType === 1 ? n.getAttribute('data-key') || n.getAttribute('data-block') || n.id || null : null);
function morph(live, next) {
  let a = live.firstChild, b = next.firstChild;
  let keys = null;
  while (b) {
    const nb = b.nextSibling, kb = keyOf(b);
    if (kb && (!a || keyOf(a) !== kb)) {
      if (!keys) { keys = new Map(); for (let n = a; n; n = n.nextSibling) { const k = keyOf(n); if (k) keys.set(k, n); } }
      const found = keys.get(kb);
      if (found) { live.insertBefore(found, a); a = found; } else { live.insertBefore(b, a); b = nb; continue; }
    }
    if (!a) { live.appendChild(b); b = nb; continue; }
    const na = a.nextSibling;
    if (a.nodeType !== b.nodeType || a.nodeName !== b.nodeName || keyOf(a) !== kb) {
      if (keyOf(a) && kb !== keyOf(a)) { live.insertBefore(b, a); b = nb; continue; }
      live.replaceChild(b, a);
    } else if (a.nodeType === 3) { if (a.data !== b.data) a.data = b.data; } else if (a.nodeType === 1) one(a, b);
    a = na; b = nb;
  }
  while (a) { const n = a.nextSibling; live.removeChild(a); a = n; }
}
function one(a, b) {
  if (b.hasAttribute('data-same') || (b.hasAttribute('data-keep') && a.getAttribute('data-keep') === b.getAttribute('data-keep'))) return;
  for (const { name, value } of b.attributes) if (a.getAttribute(name) !== value) a.setAttribute(name, value);
  for (let i = a.attributes.length - 1; i >= 0; i--) { const n = a.attributes[i].name; if (n !== 'aria-busy' && !b.hasAttribute(n)) a.removeAttribute(n); }
  if (a.nodeName === 'INPUT' || a.nodeName === 'TEXTAREA') {
    const v = a.nodeName === 'INPUT' ? b.getAttribute('value') || '' : b.textContent;
    if (a.type !== 'file' && a.value !== v) a.value = v;
    if (a.nodeName === 'TEXTAREA') return;
  }
  if (a.nodeName === 'IMG' && a.bad) { if (a.bad === a.getAttribute('src')) a.style.display = 'none'; else a.bad = ''; }
  morph(a, b);
}

// ---- events
function call(kind, e) {
  const el = e.target.closest && e.target.closest(`[data-${kind}]`);
  if (!el || el.disabled) return false;
  const at = el.getAttribute('data-' + kind), i = at.lastIndexOf(':');
  const fn = (tables.get(at.slice(0, i)) || [])[at.slice(i + 1)];
  if (!fn) return false;
  const r = fn(e, el);
  if (r && r.then) {
    el.setAttribute('aria-busy', 'true');
    r.catch((x) => { console.error(x); toast(x.message || 'That didn’t work.'); }).finally(() => { el.removeAttribute('aria-busy'); draw(); });
  }
  if (kind !== 'i') draw();
  return true;
}
document.addEventListener('click', (e) => {
  if (e.ctrlKey || e.metaKey || e.shiftKey) { if (e.target.closest('a')) return; }
  if (call('c', e) && e.target.closest('a,label') && !e.target.closest('input')) e.preventDefault();
});
document.addEventListener('input', (e) => call('i', e));
document.addEventListener('change', (e) => call('g', e));
document.addEventListener('keydown', (e) => { if (e.key === 'Enter' && e.target.nodeName === 'INPUT' && call('k', e)) e.preventDefault(); });
document.addEventListener('contextmenu', (e) => { if (!document.documentElement.classList.contains('ph') && call('m', e)) e.preventDefault(); });
// Pictures that don't load leave the coloured placeholder.
document.addEventListener('error', (e) => { if (e.target.nodeName === 'IMG') { e.target.bad = e.target.getAttribute('src'); e.target.style.display = 'none'; } }, true);
document.addEventListener('load', (e) => { if (e.target.nodeName === 'IMG') { e.target.bad = ''; e.target.style.display = ''; } }, true);

// ---- messages
export function toast(text, action, ms = 5000) {
  const box = document.getElementById('toasts'), el = document.createElement('div');
  el.className = 'toast';
  el.textContent = text;
  const gone = () => el.remove();
  if (action) { const b = document.createElement('button'); b.textContent = action[0]; b.onclick = () => { gone(); action[1](); }; el.append(b); }
  while (box.children.length > 2) box.firstChild.remove();
  box.append(el);
  setTimeout(gone, ms);
}

// ---- layers: dialogs and menus over the page
export const layers = [];
export function open(layer) {
  layer.from = document.activeElement;
  layers.push(layer);
  drawn(() => {
    const el = document.querySelector(`[data-layer="${layers.indexOf(layer)}"]`);
    const first = el && ((!document.documentElement.classList.contains('ph') && el.querySelector('[data-first]')) || (layer.dialog && !document.documentElement.classList.contains('ph') ? el.querySelector('input:not([type=checkbox]),textarea') : null) || el);
    if (first) first.focus({ preventScroll: true });
  });
  return layer;
}
export function close(layer) {
  const i = layer ? layers.indexOf(layer) : layers.length - 1;
  if (i < 0) return;
  const [gone] = layers.splice(i, 1);
  if (gone.closed) gone.closed();
  drawn(() => { if (gone.from && gone.from.isConnected) gone.from.focus({ preventScroll: true }); });
}
export const closeAll = () => { while (layers.length) { const l = layers.pop(); if (l.closed) l.closed(); } draw(); };

/** Where a menu goes: under the button that opened it, kept on the page. Measures are in the page's own pixels, before the text size enlarges them. */
export function under(el, w, align = 'left') {
  const z = Number(getComputedStyle(document.documentElement).getPropertyValue('--z')) || 1, b = el.getBoundingClientRect(), r = { left: b.left / z, right: b.right / z, top: b.top / z, bottom: b.bottom / z }, W = document.documentElement.clientWidth / z, H = innerHeight / z;
  let x = align === 'right' ? r.right - w : r.left;
  x = Math.max(12, Math.min(x, W - w - 12));
  const below = H - r.bottom, up = below < 280 && r.top > below;
  return { x: Math.round(x + scrollX / z), y: Math.round((up ? r.top - 8 : r.bottom + 8) + scrollY / z), up, max: Math.round((up ? r.top : below) - 24), w };
}

// ---- small helpers
export const wait = (ms) => new Promise((r) => setTimeout(r, ms));
export const debounce = (fn, ms) => { let t; return (...a) => { clearTimeout(t); t = setTimeout(() => fn(...a), ms); }; };
export const pad = (n) => ('0' + (n || 0)).slice(-2);
export const plural = (n, one, many) => `${n.toLocaleString('en-US')} ${n === 1 ? one : many || one + 's'}`;
export function bytes(n, d = 1) {
  if (!n || n <= 0) return '0 B';
  const u = ['B', 'KB', 'MB', 'GB', 'TB']; let i = 0;
  while (n >= 1024 && i < 4) { n /= 1024; i++; }
  return (i < 3 ? Math.round(n) : n.toFixed(d)) + ' ' + u[i];
}
const MON = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'], DAY = ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'];
export const clock = (d) => new Date(d).toLocaleTimeString('en-US', { hour: 'numeric', minute: '2-digit' });
export const dayStart = (d) => { const x = new Date(d); x.setHours(0, 0, 0, 0); return x; };
export const daysAgo = (d) => Math.round((dayStart(Date.now()) - dayStart(d)) / 864e5);
export function date(d, year) { const x = new Date(d); if (!d || isNaN(x)) return ''; return `${x.getDate()} ${MON[x.getMonth()]}` + (year || x.getFullYear() !== new Date().getFullYear() ? ' ' + x.getFullYear() : ''); }
/** "Today, 8:10 PM", "Yesterday, 11:20 PM", "23 Dec, 6:40 PM". */
export function when(d, short) {
  if (!d) return '';
  const n = daysAgo(d), day = n === 0 ? 'Today' : n === 1 ? 'Yesterday' : date(d);
  return short || n > 300 ? day : day + ', ' + clock(d);
}
export function ago(d) {
  const s = (Date.now() - new Date(d)) / 1000;
  if (s < 90) return 'just now';
  if (s < 5400) return Math.round(s / 60) + ' min ago';
  if (s < 129600) return plural(Math.round(s / 3600), 'hour') + ' ago';
  return plural(Math.round(s / 86400), 'day') + ' ago';
}
export const MONTHS = MON, DAYS = DAY;
/** 7680 seconds to "2h 08m", for a length; left() for what remains. */
export const length = (s) => { const m = Math.round(s / 60); return m >= 60 ? `${Math.floor(m / 60)}h ${pad(m % 60)}m` : `${m} min`; };
export const left = (s) => { const m = Math.max(1, Math.round(s / 60)); return (m >= 60 ? `${Math.floor(m / 60)}h ${pad(m % 60)}m` : `${m} min`) + ' left'; };
export const timecode = (s) => { s = Math.max(0, Math.floor(s)); const h = Math.floor(s / 3600); return (h ? h + ':' + pad(Math.floor(s / 60) % 60) : Math.floor(s / 60)) + ':' + pad(s % 60); };
