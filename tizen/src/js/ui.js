// Small DOM helpers and the shared TV pieces: buttons, posters, dialogs, inputs.
import { focus, preferred } from './nav.js';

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

// Material icons (Apache 2.0).
const ICONS = {
  mic: 'M12 14c1.66 0 2.99-1.34 2.99-3L15 5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm5.3-3c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.48 6-3.3 6-6.72h-1.7z',
  search: 'M15.5 14h-.79l-.28-.27A6.471 6.471 0 0016 9.5 6.5 6.5 0 109.5 16c1.61 0 3.09-.59 4.23-1.57l.27.28v.79l5 4.99L20.49 19l-4.99-5zm-6 0C7.01 14 5 11.99 5 9.5S7.01 5 9.5 5 14 7.01 14 9.5 11.99 14 9.5 14z',
  home: 'M10 20v-6h4v6h5v-8h3L12 3 2 12h3v8z',
  movie: 'M18 4l2 4h-3l-2-4h-2l2 4h-3l-2-4H8l2 4H7L5 4H4c-1.1 0-1.99.9-1.99 2L2 18c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V4h-4z',
  tv: 'M21 3H3c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h5v2h8v-2h5c1.1 0 1.99-.9 1.99-2L23 5c0-1.1-.9-2-2-2zm0 14H3V5h18v12z',
  download: 'M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z',
  calendar: 'M19 4h-1V2h-2v2H8V2H6v2H5c-1.11 0-1.99.9-1.99 2L3 20a2 2 0 002 2h14c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2zm0 16H5V10h14v10zM9 14H7v-2h2v2zm4 0h-2v-2h2v2zm4 0h-2v-2h2v2zm-8 4H7v-2h2v2zm4 0h-2v-2h2v2zm4 0h-2v-2h2v2z',
  settings: 'M19.14 12.94c.04-.3.06-.61.06-.94 0-.32-.02-.64-.07-.94l2.03-1.58a.49.49 0 00.12-.61l-1.92-3.32a.488.488 0 00-.59-.22l-2.39.96c-.5-.38-1.03-.7-1.62-.94l-.36-2.54a.484.484 0 00-.48-.41h-3.84c-.24 0-.43.17-.47.41l-.36 2.54c-.59.24-1.13.57-1.62.94l-2.39-.96c-.22-.08-.47 0-.59.22L2.74 8.87c-.12.21-.08.47.12.61l2.03 1.58c-.05.3-.09.63-.09.94s.02.64.07.94l-2.03 1.58a.49.49 0 00-.12.61l1.92 3.32c.12.22.37.29.59.22l2.39-.96c.5.38 1.03.7 1.62.94l.36 2.54c.05.24.24.41.48.41h3.84c.24 0 .44-.17.47-.41l.36-2.54c.59-.24 1.13-.56 1.62-.94l2.39.96c.22.08.47 0 .59-.22l1.92-3.32c.12-.22.07-.47-.12-.61l-2.01-1.58zM12 15.6c-1.98 0-3.6-1.62-3.6-3.6s1.62-3.6 3.6-3.6 3.6 1.62 3.6 3.6-1.62 3.6-3.6 3.6z',
  play: 'M8 5v14l11-7z',
  upgrade: 'M16 18v2H8v-2h8zM11 7.99V16h2V7.99h3L12 4 8 7.99h3z',
  pause: 'M6 19h4V5H6v14zm8-14v14h4V5h-4z',
  info: 'M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm1 15h-2v-6h2v6zm0-8h-2V7h2v2z',
  check: 'M9 16.17L4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z',
  add: 'M19 13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z',
  replay: 'M12 5V1L7 6l5 5V7c3.31 0 6 2.69 6 6s-2.69 6-6 6-6-2.69-6-6H4c0 4.42 3.58 8 8 8s8-3.58 8-8-3.58-8-8-8z',
  list: 'M3 13h2v-2H3v2zm0 4h2v-2H3v2zm0-8h2V7H3v2zm4 4h14v-2H7v2zm0 4h14v-2H7v2zM7 7v2h14V7H7z',
  phone: 'M15.5 1h-8A2.5 2.5 0 005 3.5v17A2.5 2.5 0 007.5 23h8a2.5 2.5 0 002.5-2.5v-17A2.5 2.5 0 0015.5 1zm-4 21c-.83 0-1.5-.67-1.5-1.5s.67-1.5 1.5-1.5 1.5.67 1.5 1.5-.67 1.5-1.5 1.5zm4.5-4H7V4h9v14z',
  edit: 'M3 17.25V21h3.75L17.81 9.94l-3.75-3.75L3 17.25zM20.71 7.04a.996.996 0 000-1.41l-2.34-2.34a.996.996 0 00-1.41 0l-1.83 1.83 3.75 3.75 1.83-1.83z',
  logout: 'M17 7l-1.41 1.41L18.17 11H8v2h10.17l-2.58 2.58L17 17l5-5zM4 5h8V3H4c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h8v-2H4V5z',
  eye: 'M12 4.5C7 4.5 2.73 7.61 1 12c1.73 4.39 6 7.5 11 7.5s9.27-3.11 11-7.5c-1.73-4.39-6-7.5-11-7.5zM12 17c-2.76 0-5-2.24-5-5s2.24-5 5-5 5 2.24 5 5-2.24 5-5 5zm0-8c-1.66 0-3 1.34-3 3s1.34 3 3 3 3-1.34 3-3-1.34-3-3-3z',
  eyeOff: 'M12 7c2.76 0 5 2.24 5 5 0 .65-.13 1.26-.36 1.83l2.92 2.92c1.51-1.26 2.7-2.89 3.43-4.75-1.73-4.39-6-7.5-11-7.5-1.4 0-2.74.25-3.98.7l2.16 2.16C10.74 7.13 11.35 7 12 7zM2 4.27l2.28 2.28.46.46A11.804 11.804 0 001 12c1.73 4.39 6 7.5 11 7.5 1.55 0 3.03-.3 4.38-.84l.42.42L19.73 22 21 20.73 3.27 3 2 4.27zM7.53 9.8l1.55 1.55c-.05.21-.08.43-.08.65 0 1.66 1.34 3 3 3 .22 0 .44-.03.65-.08l1.55 1.55c-.67.33-1.41.53-2.2.53-2.76 0-5-2.24-5-5 0-.79.2-1.53.53-2.2zm4.31-.78l3.15 3.15.02-.16c0-1.66-1.34-3-3-3l-.17.01z',
  subtitles: 'M20 4H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h16c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2zM4 12h4v2H4v-2zm10 6H4v-2h10v2zm6 0h-4v-2h4v2zm0-4H10v-2h10v2z',
  audio: 'M12 3v10.55c-.59-.34-1.27-.55-2-.55-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4V7h4V3h-6z',
  next: 'M6 18l8.5-6L6 6v12zM16 6v12h2V6h-2z',
  warning: 'M1 21h22L12 2 1 21zm12-3h-2v-2h2v2zm0-4h-2v-4h2v4z',
  rewind: 'M11 18V6l-8.5 6 8.5 6zm.5-6l8.5 6V6l-8.5 6z',
  autoskip: 'M15.5 5H11l5 7-5 7h4.5l5-7zM8.5 5H4l5 7-5 7h4.5l5-7z',
  forward: 'M4 18l8.5-6L4 6v12zm9-12v12l8.5-6L13 6z',
  bookmark: 'M17 3H7c-1.1 0-1.99.9-1.99 2L5 21l7-3 7 3V5c0-1.1-.9-2-2-2z',
  bookmarkOff: 'M17 3H7c-1.1 0-1.99.9-1.99 2L5 21l7-3 7 3V5c0-1.1-.9-2-2-2zm0 15l-5-2.18L7 18V5h10v13z',
  speed: 'M20.38 8.57l-1.23 1.85a8 8 0 01-.22 7.58H5.07A8 8 0 0115.58 6.85l1.85-1.23A10 10 0 003.35 19a2 2 0 001.72 1h13.85a2 2 0 001.74-1 10 10 0 00-.27-10.44zm-9.79 6.84a2 2 0 002.83 0l5.66-8.49-8.49 5.66a2 2 0 000 2.83z',
};

export function icon(name, cls) {
  const ns = 'http://www.w3.org/2000/svg';
  const svg = document.createElementNS(ns, 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('class', 'icon' + (cls ? ' ' + cls : ''));
  const p = document.createElementNS(ns, 'path');
  p.setAttribute('d', ICONS[name] || '');
  svg.appendChild(p);
  return svg;
}

/** Pill button. kind: 'primary' (the screen's main action, accent fill), 'accent' (Jellyfin purple) or default outline. */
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
 * near (see main.js). opts.status: a grey year · status line under the title (then no corner dot).
 */
export function poster(item, onClick, onFocus, opts) {
  const card = h('div', { class: 'card' });
  const box = h('div', { class: 'poster f', tabindex: '-1' });
  if (item.poster) {
    // decoding=async keeps picture decoding off the moment the remote moves. The browser's own lazy
    // loading is left off when we pace pictures ourselves (it costs a visibility check per poster).
    const img = h('img', { alt: '', loading: opts && opts.lazy ? null : 'lazy', decoding: 'async' });
    img.onerror = () => { img.remove(); box.appendChild(h('div', { class: 'ptitle', text: item.title })); };
    if (opts && opts.lazy) img.dataset.src = item.poster; else img.src = item.poster;
    box.appendChild(img);
  } else {
    box.appendChild(h('div', { class: 'ptitle', text: item.title }));
  }
  if (item.inLibrary && item.missing && !(opts && opts.status)) {
    box.appendChild(h('span', { class: 'dot ' + (item.monitored ? 'red' : 'grey') }));
  }
  if (item.count) box.appendChild(h('span', { class: 'count', text: String(item.count) }));
  if (item.progress) box.appendChild(h('div', { class: 'pbar' }, h('i', { style: 'width:' + Math.round(item.progress * 100) + '%' })));
  box.addEventListener('click', () => onClick(item));
  if (onFocus) box.addEventListener('focus', () => onFocus(item, box));
  card.appendChild(box);
  card.appendChild(h('div', { class: 'cardtitle', text: item.title }));
  if (opts && opts.status) {
    const st = [item.year, item.status].filter(Boolean).join(' · ');
    if (st) card.appendChild(h('div', { class: 'cardstatus', text: st }));
  }
  return card;
}

export function spinner() { return h('div', { class: 'spinner' }); }

let toastTimer = 0;
export function toast(text) {
  let t = document.getElementById('toast');
  if (!t) { t = h('div', { id: 'toast' }); document.body.appendChild(t); }
  t.textContent = text;
  t.classList.add('show');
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
    if (before && document.body.contains(before)) focus(before);
  };
  layer._back = close;
  const box = h('div', { class: 'dialog' + (opts.wide ? ' wide' : '') }, title ? h('h2', { text: title }) : null);
  box.appendChild(build(close));
  layer.appendChild(box);
  document.body.appendChild(layer);
  setTimeout(() => focus(preferred(layer)), 0);
  return close;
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
  return hrs ? hrs + 'h ' + (m ? m + 'm' : '') : m + 'm';
}

export function clock(ticks) {
  const s = Math.max(0, Math.floor(ticks / 1e7));
  const hh = Math.floor(s / 3600), mm = Math.floor((s % 3600) / 60), ss = s % 60;
  const p = (n) => ('0' + n).slice(-2);
  return hh ? hh + ':' + p(mm) + ':' + p(ss) : mm + ':' + p(ss);
}
