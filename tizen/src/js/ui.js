// Small DOM helpers and the shared TV pieces: buttons, posters, dialogs, inputs.
import { KEY, focus, preferred, topScope } from './nav.js';

export function h(tag, props) {
  const el = document.createElement(tag);
  props = props || {};
  Object.keys(props).forEach((k) => {
    const v = props[k];
    if (v == null || v === false) return;
    if (k === 'class') el.className = v;
    else if (k === 'text') el.textContent = v;
    else if (k === 'html') el.innerHTML = v;
    else if (k === 'style') el.setAttribute('style', v);
    else if (k.indexOf('on') === 0) el.addEventListener(k.slice(2).toLowerCase(), v);
    else if (k === 'dataset') Object.keys(v).forEach((d) => { el.dataset[d] = v[d]; });
    else el.setAttribute(k, v === true ? '' : v);
  });
  for (let i = 2; i < arguments.length; i++) add(el, arguments[i]);
  return el;
}

function add(el, c) {
  if (c == null || c === false) return;
  if (Array.isArray(c)) { c.forEach((x) => add(el, x)); return; }
  el.appendChild(typeof c === 'string' || typeof c === 'number' ? document.createTextNode(String(c)) : c);
}

export function clear(el) { while (el.firstChild) el.removeChild(el.firstChild); return el; }

// Line icons from the approved design: 24 x 24, drawn with a 1.8 stroke. Play, pause and the warning sign are solid.
const ICONS = {
  people: '<circle cx="9" cy="8.5" r="3.2"/><path d="M3.2 19c.5-3.3 2.8-5 5.8-5s5.3 1.7 5.8 5M15.8 5.6a3.2 3.2 0 0 1 0 5.8M17.4 14.4c1.9.7 3 2.3 3.4 4.6"/>',
  mic: '<rect x="9" y="3.5" width="6" height="11" rx="3"/><path d="M5.5 11.5a6.5 6.5 0 0 0 13 0M12 18v3"/>',
  search: '<circle cx="11" cy="11" r="6.5"/><path d="m16 16 4 4"/>',
  sliders: '<path d="M4 7h10M18 7h2M4 17h2M10 17h10"/><circle cx="16" cy="7" r="2"/><circle cx="8" cy="17" r="2"/>',
  back: '<path d="M14.5 5.5 8 12l6.5 6.5"/>',
  right: '<path d="m9.5 5.5 6.5 6.5-6.5 6.5"/>',
  down: '<path d="m6 9.5 6 6 6-6"/>',
  more: '<g fill="currentColor" stroke="none"><circle cx="5.5" cy="12" r="1.9"/><circle cx="12" cy="12" r="1.9"/><circle cx="18.5" cy="12" r="1.9"/></g>',
  check: '<path d="m5 12.5 4.5 4.5L19 7.5"/>',
  speed: '<path d="M5.2 17.5a8.2 8.2 0 1 1 13.6 0"/><path d="m12 13.5 3.8-4.2"/><circle cx="12" cy="13.5" r="1.2"/>',
  subs: '<rect x="3.5" y="5" width="17" height="14" rx="2.5"/><path d="M7 12h4M14 12h3M7 15.5h7"/>',
  refresh: '<path d="M19.5 12a7.5 7.5 0 1 1-2.2-5.3"/><path d="M19.5 4.5v4h-4"/>',
  restart: '<path d="M4.5 12a7.5 7.5 0 1 0 2.2-5.3"/><path d="M4.5 4.5v4h4"/>',
  eye: '<path d="M2.8 12S6 5.8 12 5.8 21.2 12 21.2 12 18 18.2 12 18.2 2.8 12 2.8 12z"/><circle cx="12" cy="12" r="2.8"/>',
  folder: '<path d="M3.5 7A1.5 1.5 0 0 1 5 5.5h4l2 2.3h8a1.5 1.5 0 0 1 1.5 1.5v8.2A1.5 1.5 0 0 1 19 19H5a1.5 1.5 0 0 1-1.5-1.5z"/>',
  trash: '<path d="M5 7h14M9.5 7V4.8h5V7M7 7l.8 12h8.4L17 7M10.3 10.5v5M13.7 10.5v5"/>',
  servers: '<rect x="4" y="4.5" width="16" height="6" rx="2"/><rect x="4" y="13.5" width="16" height="6" rx="2"/><path d="M7.5 7.5h.01M7.5 16.5h.01"/>',
  screen: '<rect x="3.5" y="5" width="17" height="12" rx="2.5"/><path d="M10.5 8.8v4.4l3.6-2.2z"/><path d="M9 20h6"/>',
  indexers: '<path d="M4 6h9M4 11h5M4 16h5"/><circle cx="15" cy="14" r="3.5"/><path d="m17.6 16.6 2.9 2.9"/>',
  copy: '<path d="M4 8.5h14M15 5.5l3 3-3 3M20 15.5H6M9 12.5l-3 3 3 3"/>',
  logout: '<path d="M10 4.5H6.5A1.5 1.5 0 0 0 5 6v12a1.5 1.5 0 0 0 1.5 1.5H10"/><path d="M10 12h9.5M16 8.5l3.5 3.5-3.5 3.5"/>',
  bookmark: '<path d="M7 4.5h10a1 1 0 0 1 1 1v14l-6-4-6 4v-14a1 1 0 0 1 1-1z"/>',
  upgrade: '<circle cx="12" cy="12" r="8.5"/><path d="M12 16V8.5M8.8 11.5 12 8.3l3.2 3.2"/>',
  film: '<rect x="4" y="5" width="16" height="14" rx="2"/><path d="M8 5v14M16 5v14M4 9.7h4M4 14.3h4M16 9.7h4M16 14.3h4"/>',
  tv: '<rect x="3.5" y="6.5" width="17" height="11.5" rx="2"/><path d="m8.5 3 3.5 3.5L15.5 3M9 21h6"/>',
  skip: '<path d="M5 5.5v13l8-6.5zM13 5.5v13l8-6.5z"/>',
  next: '<path d="M6 5.5v13l9.5-6.5z"/><path d="M18.5 5.5v13"/>',
  volume: '<path d="M4.5 9.5v5H8l4.5 4v-13L8 9.5zM16 9a4.5 4.5 0 0 1 0 6"/>',
  globe: '<circle cx="12" cy="12" r="8.5"/><path d="M3.5 12h17M12 3.5c2.6 2.4 3.8 5.2 3.8 8.5s-1.200 6.100-3.800 8.500c-2.600-2.400-3.800-5.200-3.800-8.500s1.200-6.100 3.800-8.500z"/>',
  timing: '<circle cx="12" cy="12" r="8.5"/><path d="M12 7v5l3.2 2"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  download: '<path d="M12 4.5V15M8.5 11.5 12 15l3.5-3.5"/><path d="M5 15v3a1.5 1.5 0 0 0 1.5 1.5h11A1.5 1.5 0 0 0 19 18v-3"/>',
  x: '<path d="m6 6 12 12M18 6 6 18"/>',
  play: '<path d="M7 4.5v15l13-7.5z"/>',
  pause: '<rect x="6" y="5" width="4.5" height="14" rx="1"/><rect x="13.5" y="5" width="4.5" height="14" rx="1"/>',
};
const SOLID = { play: true, pause: true };

export function icon(name, cls) {
  const box = document.createElement('div');
  box.innerHTML = '<svg viewBox="0 0 24 24" class="icon' + (SOLID[name] ? ' solid' : '') + (cls ? ' ' + cls : '') + '">' + (ICONS[name] || '') + '</svg>';
  return box.firstChild;
}

/** A button: a solid grey block with its name on it. */
export function button(label, onClick, opts) {
  opts = opts || {};
  const el = h('div', { class: 'btn f' + (opts.kind ? ' ' + opts.kind : '') + (opts.cls ? ' ' + opts.cls : ''), tabindex: '-1' },
    opts.icon ? icon(opts.icon) : null,
    h('span', { class: 'label', text: label }));
  el.addEventListener('click', () => onClick(el));
  if (opts.autofocus) el.dataset.autofocus = '';
  return el;
}

export function setLabel(btn, label) { btn.querySelector('.label').textContent = label; }

/**
 * Poster card with its title under it. opts.lazy: the picture's address waits in data-src until the row is
 * near (see main.js). opts.status: the grey line under the title ({ text, hot }; hot takes the accent).
 */
export function poster(item, onClick, onFocus, opts) {
  opts = opts || {};
  const card = h('div', { class: 'card' });
  const box = h('div', { class: 'poster f', tabindex: '-1' });
  if (item.poster) {
    // decoding=async keeps picture decoding off the moment the remote moves. The browser's own lazy
    // loading is left off when we pace pictures ourselves (it costs a visibility check per poster).
    const img = h('img', { alt: '', loading: opts.lazy ? null : 'lazy', decoding: 'async' });
    img.onerror = () => { img.remove(); box.appendChild(h('div', { class: 'ptitle', text: item.title })); };
    if (opts.lazy) img.dataset.src = item.poster; else img.src = item.poster;
    box.appendChild(img);
  } else {
    box.appendChild(h('div', { class: 'ptitle', text: item.title }));
  }
  if (item.count) box.appendChild(h('span', { class: 'count', text: String(item.count) }));
  if (item.progress) box.appendChild(h('div', { class: 'pbar' }, h('i', { style: 'width:' + Math.round(item.progress * 100) + '%' })));
  box.addEventListener('click', () => onClick(item));
  if (onFocus) box.addEventListener('focus', () => onFocus(item, box));
  card.appendChild(box);
  card.appendChild(h('div', { class: 'cardtitle', text: item.title }));
  if (opts.status) card.appendChild(h('div', { class: 'cardstatus' + (opts.status.hot ? ' hot' : ''), text: opts.status.text }));
  return card;
}

/** A thin progress bar; [part] runs from 0 to 1. */
export function bar(part, cls) { return h('div', { class: 'thin' + (cls ? ' ' + cls : '') }, h('i', { style: 'width:' + (part * 100).toFixed(1) + '%' })); }

export function spinner() { return h('div', { class: 'spinner' }); }

let toastTimer = 0;
export function toast(text) {
  let t = document.getElementById('toast');
  if (!t) { t = h('div', { id: 'toast' }); document.body.appendChild(t); }
  t.textContent = text;
  t.className = document.querySelector('.osd') ? 'top show' : 'show';
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => t.classList.remove('show'), 4000);
}

/**
 * Modal dialog. [build] gets a close function and returns the body. Back closes it.
 * Focus comes back to whatever had it before.
 */
export function dialog(title, build, opts) {
  opts = opts || {};
  const before = document.activeElement;
  const layer = h('div', { class: 'layer scope' });
  const close = () => {
    if (!layer.parentNode) return;
    layer.remove();
    if (opts.onClose) opts.onClose();
    if (before && document.body.contains(before)) focus(before); else focus(preferred(topScope()));
  };
  layer._back = close;
  const box = h('div', { class: 'dialog' + (opts.wide ? ' wide' : '') }, title ? h('h2', { text: title }) : null);
  box.appendChild(build(close));
  layer.appendChild(box);
  document.body.appendChild(layer);
  setTimeout(() => focus(preferred(layer)), 0);
  return close;
}

/**
 * The panel that slides over the right side: every menu is one of these. [build] fills [body] and gets
 * { close, draw }; draw() fills it again and keeps the remote on the same row. Back closes it, and focus
 * goes back to the button that opened it.
 */
export function panel(title, build, opts) {
  opts = opts || {};
  const before = document.activeElement;
  const layer = h('div', { class: 'layer side scope' + (opts.clear ? ' clear' : '') });
  const body = h('div', { class: 'sidebody', dataset: { marginY: '110' } });
  const at = () => Array.prototype.indexOf.call(body.querySelectorAll('.f'), document.activeElement);
  const ctx = {
    layer,
    close() {
      if (!layer.parentNode) return;
      layer.remove();
      if (before && document.body.contains(before)) focus(before); else focus(preferred(topScope()));
      if (opts.onClose) opts.onClose();
    },
    draw(start) {
      const i = start ? -1 : at();
      clear(body);
      build(body, ctx);
      const rows = body.querySelectorAll('.f');
      focus(i >= 0 && rows.length ? rows[Math.min(i, rows.length - 1)] : preferred(body));
    },
  };
  layer._back = ctx.close;
  // Left and Right change a row that has steps (Speed); elsewhere they do nothing, so focus stays in the panel.
  layer._keys = (e) => {
    const a = document.activeElement;
    if (e.keyCode !== KEY.LEFT && e.keyCode !== KEY.RIGHT) return false;
    if (a && a._step) { a._step(e.keyCode === KEY.RIGHT ? 1 : -1); return true; }
    return !(a && a.closest && a.closest('.seg, .actions'));
  };
  layer.appendChild(h('div', { class: 'sidebox' }, title ? h('h2', { text: title }) : null, body));
  document.body.appendChild(layer);
  // A title too long for the panel is drawn smaller instead of cut off.
  const head = title && layer.querySelector('h2');
  if (head && head.scrollWidth > head.clientWidth) head.style.fontSize = Math.max(28, Math.floor(44 * (head.clientWidth - 56) / (head.scrollWidth - 56))) + 'px';
  build(body, ctx);
  setTimeout(() => { if (layer.parentNode && !layer.contains(document.activeElement)) focus(preferred(layer)); }, 0);
  return ctx;
}

export function switchMark(on) { return h('span', { class: 'switch' + (on ? ' on' : '') }); }

/**
 * One row of a panel or a settings page. o: icon, tag (small grey word after the label), value (grey, right),
 * tick, apart (a line and some space above it), go (arrow), on (true/false draws a switch), step (function for Left/Right, draws the arrows around
 * value), sub (second line), tall, last (no line under it), autofocus.
 */
export function prow(label, onClick, o) {
  o = o || {};
  const r = h('div', { class: 'prow f' + (o.tall ? ' tall' : '') + (o.last ? ' last' : '') + (o.apart ? ' apart' : ''), tabindex: '-1' },
    o.icon ? icon(o.icon, 'mut') : null,
    h('span', { class: 'plab' }, h('span', { text: label }), o.tag ? h('span', { class: 'ptag', text: o.tag }) : null, o.sub ? h('div', { class: 'psubl', text: o.sub }) : null),
    o.step ? h('span', { class: 'pstep' }, icon('back', 'mut'), h('b', { text: o.value }), icon('right', 'mut')) : o.value ? h('span', { class: 'pval', text: o.value }) : null,
    o.tick ? icon('check', 'acc') : null,
    o.on != null ? switchMark(o.on) : null,
    o.go ? icon('right', 'mut go') : null);
  if (o.step) r._step = o.step;
  if (o.autofocus) r.dataset.autofocus = '';
  r.addEventListener('click', () => { if (onClick) onClick(r); });
  return r;
}

/** A panel with one list to pick from. options: [[value, label, note]]; [note] is the text above the list. */
export function pickPanel(title, options, value, onPick, note) {
  panel(title, (body, p) => {
    if (note) body.appendChild(h('p', { class: 'pnote', text: note }));
    options.forEach(([v, label, right], i) => body.appendChild(prow(label, () => { p.close(); onPick(v); },
      { value: right, tick: v === value, autofocus: v === value, last: i === options.length - 1 })));
  });
}

export function confirmDialog(title, text, yesLabel, onYes) {
  dialog(title, (close) => h('div', null,
    h('p', { class: 'soft', text }),
    h('div', { class: 'actions' },
      button('Cancel', close, { autofocus: true }),
      button(yesLabel, () => { close(); onYes(); }, { kind: 'primary' }))));
}

/**
 * A text field the remote can move over without the TV keyboard popping up: Enter (or OK) starts
 * typing, the keyboard's Done or Back ends it.
 */
export function field(label, value, opts) {
  opts = opts || {};
  const input = h('input', { type: opts.type || 'text', value: value == null ? '' : String(value), spellcheck: 'false', autocomplete: 'off', placeholder: opts.placeholder || '' });
  input.setAttribute('autocapitalize', 'off');
  input.tabIndex = -1;
  const wrap = h('div', { class: 'field f' + (opts.cls ? ' ' + opts.cls : ''), tabindex: '-1' }, h('div', { class: 'flabel', text: label }), input);
  wrap.addEventListener('click', () => { input.tabIndex = 0; input.focus(); wrap.classList.add('editing'); });
  const stop = () => {
    wrap.classList.remove('editing');
    input.tabIndex = -1;
    if (document.activeElement === input) focus(wrap);
    if (opts.onDone) opts.onDone(input.value);
  };
  input.addEventListener('keydown', (e) => {
    if (e.keyCode === 13 || e.keyCode === 65376 || e.keyCode === 65385 || e.keyCode === 10009 || e.keyCode === 27) {
      e.preventDefault(); e.stopPropagation(); stop();
    } else if (e.keyCode === 38 || e.keyCode === 40) {
      // Up/Down leave the field (the TV keyboard keeps Left/Right for the cursor).
      e.preventDefault(); stop();
    }
    e.stopPropagation();
  });
  input.addEventListener('blur', () => { if (wrap.classList.contains('editing')) { wrap.classList.remove('editing'); input.tabIndex = -1; if (opts.onDone) opts.onDone(input.value); } });
  if (opts.onInput) input.addEventListener('input', () => opts.onInput(input.value));
  wrap.input = input;
  Object.defineProperty(wrap, 'value', { get: () => input.value, set: (v) => { input.value = v; } });
  return wrap;
}

/** On/off row. */
export function toggle(label, on, onChange) {
  const el = h('div', { class: 'toggle f', tabindex: '-1' }, h('span', { class: 'label', text: label }), h('span', { class: 'switch' }));
  const set = (v) => { on = v; el.classList.toggle('on', !!v); };
  set(on);
  el.addEventListener('click', () => { set(!on); if (onChange) onChange(on); });
  Object.defineProperty(el, 'value', { get: () => on });
  return el;
}

export function runtimeText(min) {
  if (!min) return '';
  const hrs = Math.floor(min / 60), m = min % 60;
  return hrs ? hrs + 'h ' + (m ? ('0' + m).slice(-2) + 'm' : '') : m + 'm';
}

/** "1h 26m" or "24 min". */
export function minutesText(ticks) {
  const m = Math.max(1, Math.floor(ticks / 6e8));
  return m >= 60 ? runtimeText(m).trim() : m + ' min';
}

/** "24 min left" for something started, else ''. */
export function leftText(jf) {
  return jf && jf.canResume && jf.runTimeTicks > jf.positionTicks ? minutesText(jf.runTimeTicks - jf.positionTicks) + ' left' : '';
}

export function clock(ticks) {
  const s = Math.max(0, Math.floor(ticks / 1e7));
  const hh = Math.floor(s / 3600), mm = Math.floor((s % 3600) / 60), ss = s % 60;
  const p = (n) => ('0' + n).slice(-2);
  return hh ? hh + ':' + p(mm) + ':' + p(ss) : mm + ':' + p(ss);
}
