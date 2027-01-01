// Small DOM helpers and the shared TV pieces: buttons, posters, side panels, inputs.
// White is always and only where the remote is. What is chosen now carries a tick.
import { KEY, focus, preferred, topScope } from './nav.js';
import { ICONS } from './icons.js';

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

/** [size] in pixels of the 1920 x 1080 page, [w] the line weight. */
export function icon(name, size, w, cls) {
  const box = document.createElement('div');
  box.innerHTML = '<svg viewBox="0 0 24 24" width="' + (size || 40) + '" height="' + (size || 40) + '" stroke-width="' + (w || 1.7) + '" class="icon' + (cls ? ' ' + cls : '') + '">' + (ICONS[name] || '') + '</svg>';
  return box.firstChild;
}

/** A word that keeps its place when it turns bold under the remote. */
export function label(text, cls) { const l = h('span', { class: 'label' + (cls ? ' ' + cls : '') }); setText(l, text); return l; }
function setText(l, text) { l.textContent = text; l.dataset.t = text; }

/** A button of glass. o: icon, after (icon behind the word), small, w (least width), cls, autofocus. */
export function button(text, onClick, o) {
  o = o || {};
  const el = h('div', { class: 'btn f' + (o.small ? ' small' : '') + (o.cls ? ' ' + o.cls : ''), tabindex: '-1', style: o.w ? 'min-width:' + o.w + 'px' : null },
    o.icon ? icon(o.icon, o.small ? 34 : 40) : null, label(text), o.after ? icon(o.after, 30) : null);
  el.addEventListener('click', () => onClick(el));
  if (o.autofocus) el.dataset.autofocus = '';
  return el;
}

export function setLabel(btn, text) { setText(btn.querySelector('.label'), text); }

/** Related actions on one sheet of glass. cells: [[icon, name, what it does, cannot be used now]]. */
export function sheet(cells, cls) {
  return h('div', { class: 'sheet' + (cls ? ' ' + cls : '') }, cells.filter(Boolean).map(([name, text, go, off]) => {
    const c = h('div', { class: 'cell f' + (off ? ' disabled' : ''), tabindex: '-1' }, icon(name, 50, 1.6), label(text));
    c.addEventListener('click', () => { if (!off) go(c); });
    return c;
  }));
}

/** One of a few, side by side. options: [[value, name]]. */
export function seg(options, value, onPick, cls) {
  return h('div', { class: 'seg' + (cls ? ' ' + cls : '') }, options.map(([v, name]) => {
    const c = h('div', { class: 'sopt f' + (v === value ? ' on' : ''), tabindex: '-1' }, v === value ? icon('check', 32) : null, label(name));
    c.addEventListener('click', () => onPick(v));
    return c;
  }));
}

/**
 * A picture with its name under it. o.lazy: the picture's address waits in data-src until the row is near (see
 * main.js). o.status: the line under the name ({ text, hot }; hot is as bright as the name).
 */
export function poster(item, onClick, onFocus, o) {
  o = o || {};
  const card = h('div', { class: 'card' });
  const box = h('div', { class: 'poster f', tabindex: '-1' });
  if (item.poster) {
    // decoding=async keeps picture decoding off the moment the remote moves. The browser's own lazy
    // loading is left off when we pace pictures ourselves (it costs a visibility check per poster).
    const img = h('img', { alt: '', loading: o.lazy ? null : 'lazy', decoding: 'async' });
    img.onerror = () => { img.remove(); box.appendChild(h('div', { class: 'ptitle', text: item.title })); };
    if (o.lazy) img.dataset.src = item.poster; else img.src = item.poster;
    box.appendChild(img);
  } else {
    box.appendChild(h('div', { class: 'ptitle', text: item.title }));
  }
  if (item.progress) box.appendChild(bar(item.progress));
  box.addEventListener('click', () => onClick(item));
  if (onFocus) box.addEventListener('focus', () => onFocus(item, box));
  card.appendChild(box);
  card.appendChild(name(item.title));
  if (o.status) card.appendChild(h('div', { class: 'csub' + (o.status.hot ? ' hot' : ''), text: o.status.text }));
  return card;
}

/** The name under a picture. One that is too long fades out at the edge and slides past under the remote. */
export function name(text) { return h('div', { class: 'cname' }, h('span', { text })); }

/** Measures the names in [root], so the long ones fade instead of being cut. */
export function fadeLong(root) {
  Array.prototype.forEach.call(root.querySelectorAll('.cname'), (n) => { if (n.scrollWidth > n.clientWidth + 1) n.classList.add('long'); });
  Array.prototype.forEach.call(root.querySelectorAll('.csub'), (n) => fit(n, 0.75));
}

/** Draws a line of words smaller until it fits its box, down to [least] of its size. */
export function fit(el, least) {
  el.style.fontSize = '';
  const have = el.clientWidth, need = el.scrollWidth;
  if (have > 0 && need > have + 1) el.style.fontSize = (parseFloat(getComputedStyle(el).fontSize) * Math.max(least || 0.6, have / need * 0.99)).toFixed(1) + 'px';
  return el;
}

/** Draws a row of buttons smaller, together, when it is wider than the room it has. */
export function fitRow(el) {
  el.style.zoom = '';
  const have = el.clientWidth, need = el.scrollWidth;
  if (have > 0 && need > have + 1) el.style.zoom = Math.max(0.6, have / need * 0.995).toFixed(3);
  return el;
}

/** A thin progress bar; [part] runs from 0 to 1. */
export function bar(part, cls) { return h('div', { class: 'thin' + (cls ? ' ' + cls : '') }, h('i', { style: 'width:' + (part * 100).toFixed(1) + '%' })); }

export function spinner() { return h('div', { class: 'spinner' }); }

let toastTimer = 0;
export function toast(text) {
  let t = document.getElementById('toast');
  if (!t) { t = h('div', { id: 'toast' }); document.body.appendChild(t); }
  t.textContent = text;
  t.className = document.querySelector('.layer:not(.over)') ? 'left show' : document.querySelector('.player') ? 'top show' : document.querySelector('.page') ? 'corner show' : 'show';
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => t.classList.remove('show'), 4000);
}

/**
 * The sheet of glass at the right side: every question and every choice is one of these. [build] fills [body] and gets
 * { close, draw, foot }; draw() fills it again and keeps the remote on the same row, foot(buttons) puts buttons under
 * the rows, where they stay in sight. Back closes it, and focus goes back to the button that opened it.
 * o: pic and sub (a poster and a line beside the title), wide, player (over a film, at the left), onClose.
 */
export function panel(title, build, o) {
  o = o || {};
  const before = document.activeElement;
  const layer = h('div', { class: 'layer scope' + (o.player ? ' over' : '') });
  const body = h('div', { class: 'sidebody', dataset: { marginY: '70' } });
  const foot = h('div', { class: 'foot' });
  const under = Array.prototype.slice.call(document.querySelectorAll('.layer')).pop();
  const all = () => layer.querySelectorAll('.f');
  const ctx = {
    layer,
    close() {
      if (!layer.parentNode) return;
      layer.remove();
      if (under) under.classList.remove('under');
      if (before && document.body.contains(before)) focus(before); else focus(preferred(topScope()));
      if (o.onClose) o.onClose();
    },
    draw(start) {
      const i = start ? -1 : Array.prototype.indexOf.call(all(), document.activeElement);
      fill();
      const rows = all();
      focus(i >= 0 && rows.length ? rows[Math.min(i, rows.length - 1)] : preferred(layer));
    },
    foot() { clear(foot); Array.prototype.forEach.call(arguments, (b) => { if (b) foot.appendChild(b); }); },
  };
  const fill = () => { clear(body); clear(foot); build(body, ctx); foot.style.display = foot.firstChild ? '' : 'none'; };
  layer._back = ctx.close;
  // Left and Right change a row that has steps (subtitle timing); elsewhere they only move between things side by side.
  layer._keys = (e) => {
    const a = document.activeElement;
    if (e.keyCode !== KEY.LEFT && e.keyCode !== KEY.RIGHT) return false;
    if (a && a._step) { a._step(e.keyCode === KEY.RIGHT ? 1 : -1); return true; }
    return !(a && a.closest && a.closest('.seg, .foot, .side2'));
  };
  const head = !title ? null : o.pic !== undefined
    ? h('div', { class: 'sidehead' }, o.pic ? h('img', { src: o.pic, alt: '', onerror: (e) => e.target.remove() }) : null, h('div', { class: 'grow' }, h('h2', { text: title }), o.sub ? h('div', { class: 'ssub', text: o.sub }) : null))
    : h('h2', { text: title });
  layer.appendChild(h('div', { class: 'sidebox' + (o.wide ? ' wide' : '') }, head, body, foot));
  if (under) under.classList.add('under');
  document.body.appendChild(layer);
  // A title too long for the panel is drawn smaller instead of cut off.
  if (title) fit(layer.querySelector('h2'), 0.62);
  fill();
  setTimeout(() => { if (layer.parentNode && !layer.contains(document.activeElement)) focus(preferred(layer)); }, 0);
  return ctx;
}

export function switchMark(on) { return h('span', { class: 'switch' + (on ? ' on' : '') }); }

/**
 * One row of a panel or a settings page. o: icon, face (round picture), pic (poster), sub (second line), bad (that line
 * is a warning), value (at the right), tick, on (true/false draws a switch), go (arrow), step (function for Left/Right,
 * draws - and + around value), end (icon at the right), cls, autofocus.
 */
export function prow(text, onClick, o) {
  o = o || {};
  const subs = o.sub ? [].concat(o.sub).filter(Boolean) : [];
  const r = h('div', { class: 'prow f' + (subs.length ? ' two' : '') + (subs.length > 1 ? ' three' : '') + (o.cls ? ' ' + o.cls : ''), tabindex: '-1' },
    o.face !== undefined ? face(o.face, text) : null,
    o.pic !== undefined ? h('span', { class: 'rowpic', style: o.pic ? 'background-image:url("' + o.pic + '")' : null }) : null,
    o.icon ? icon(o.icon, 44, 1.6) : null,
    h('span', { class: 'plab' }, h('div', { class: 'pname', text }), subs.map((s, i) => h('div', { class: 'psub' + (o.bad && i === subs.length - 1 ? ' bad' : ''), text: s }))),
    o.step ? h('span', { class: 'pstep' }, h('i', { text: '\u2212' }), h('b', { text: o.value }), h('i', { text: '+' })) : o.value ? h('span', { class: 'pval', text: o.value }) : null,
    o.on != null ? switchMark(o.on) : null,
    o.tick ? icon('check', 40) : null,
    o.end ? icon(o.end, 42) : null,
    o.go ? icon('chev', 32, 2, 'faint') : null);
  if (o.step) r._step = o.step;
  if (o.autofocus) r.dataset.autofocus = '';
  r.addEventListener('click', () => { if (onClick) onClick(r); });
  return r;
}

function face(url, who) {
  const words = String(who || '').split(' ').filter(Boolean);
  return url ? h('span', { class: 'face', style: 'background-image:url("' + url + '")' }) : h('span', { class: 'face', text: words.map((w) => w.charAt(0)).join('').slice(0, 2) });
}

/** Words to read inside a panel. */
export function prose(text) { return h('p', { class: 'prose', text }); }
export function heading(text) { return h('h3', { class: 'sec', text }); }

/** A panel with one list to pick from. options: [[value, name, second line]]; [note] is the text under the list. */
export function pickPanel(title, options, value, onPick, note, switches) {
  panel(title, (body, p) => {
    options.forEach(([v, text, sub]) => body.appendChild(prow(text, () => { p.close(); onPick(v); }, { sub, tick: v === value, autofocus: v === value })));
    (switches || []).forEach((s) => body.appendChild(prow(s.label, () => { p.close(); s.set(); }, { on: s.on, sub: s.sub })));
    if (note) body.appendChild(h('p', { class: 'prose after', text: note }));
  });
}

/**
 * A question. o: text (or a function), rows ([{ label, sub, get, set }]: switches), yes and icon (the thing to do), go,
 * no (its other answer), safe (the other answer is the one to start on, for what can't be undone), pic, sub.
 */
export function askPanel(title, o) {
  panel(title, (body, p) => {
    if (o.text) body.appendChild(prose(typeof o.text === 'function' ? o.text() : o.text));
    (o.rows || []).forEach((r) => body.appendChild(prow(r.label, () => { r.set(!r.get()); p.draw(); }, { on: r.get(), sub: r.sub })));
    const no = button(o.no || 'Cancel', () => { p.close(); if (o.onNo) o.onNo(); }, { autofocus: !!o.safe });
    const yes = button(o.yes, () => { p.close(); o.go(); }, { icon: o.icon, autofocus: !o.safe });
    if (o.safe) p.foot(no, yes); else p.foot(yes, no);
  }, { pic: o.pic, sub: o.sub });
}

/**
 * A text field the remote can move over without the TV keyboard popping up: Enter (or OK) starts typing, the
 * keyboard's Done or Back ends it. o: type, placeholder, help, w, icon, cls, onDone, onInput.
 */
export function field(text, value, o) {
  o = o || {};
  const input = h('input', { type: o.type || 'text', value: value == null ? '' : String(value), spellcheck: 'false', autocomplete: 'off', placeholder: o.placeholder || '' });
  input.setAttribute('autocapitalize', 'off');
  input.tabIndex = -1;
  const wrap = h('div', { class: 'field f' + (o.cls ? ' ' + o.cls : ''), tabindex: '-1', style: o.w ? 'flex:none;width:' + o.w + 'px' : null },
    text ? h('div', { class: 'flabel', text }) : null, h('div', { class: 'fbox' }, o.icon ? icon(o.icon, 46) : null, input, o.hint ? h('span', { class: 'fhint', text: o.hint }) : null), o.help ? h('div', { class: 'fhelp', text: o.help }) : null);
  wrap.addEventListener('click', () => { input.tabIndex = 0; input.focus(); wrap.classList.add('editing'); });
  const stop = () => {
    wrap.classList.remove('editing');
    input.tabIndex = -1;
    if (document.activeElement === input) focus(wrap);
    if (o.onDone) o.onDone(input.value);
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
  input.addEventListener('blur', () => { if (wrap.classList.contains('editing')) { wrap.classList.remove('editing'); input.tabIndex = -1; if (o.onDone) o.onDone(input.value); } });
  if (o.onInput) input.addEventListener('input', () => o.onInput(input.value));
  wrap.input = input;
  Object.defineProperty(wrap, 'value', { get: () => input.value, set: (v) => { input.value = v; } });
  return wrap;
}

/** On or off beside a field: the name above, the switch under it. */
export function toggle(text, on, onChange) {
  const mark = switchMark(on);
  const el = h('div', { class: 'toggle f', tabindex: '-1' }, h('div', { class: 'flabel', text }), h('div', { class: 'tbox' }, mark));
  el.addEventListener('click', () => { on = !on; mark.classList.toggle('on', on); if (onChange) onChange(on); });
  Object.defineProperty(el, 'value', { get: () => on });
  return el;
}

/** A page with nothing on it but why, and what to do about it. */
// The parrot's poses, each with how wide it is for its height.
const POSES = { empty: 1.238, idle: 1.297, notfound: 1.391, offline: 1.3, watched: 1.337, complete: 1.204, full: 1.181, wontplay: 1.215, nothingdue: 1.529, whattowatch: 1.181, remote: 1.114, update: 1.572 };
const parrot = (pose) => h('img', { class: 'bird', src: 'parrot/' + pose + '.svg', style: 'width:' + Math.round(392 * POSES[pose]) + 'px' });
/** [glyph]: the parrot in that pose, or an icon. */
export function emptyPage(glyph, title, text, buttons) {
  return h('div', { class: 'blank' + (POSES[glyph] ? ' withbird' : '') }, POSES[glyph] ? parrot(glyph) : glyph ? icon(glyph, 120, 1.2) : null, h('h2', { text: title }), text ? h('p', { text }) : null, buttons && buttons.length ? h('div', { class: 'buttons' }, buttons) : null);
}

export function runtimeText(min) {
  if (!min) return '';
  const hrs = Math.floor(min / 60), m = min % 60;
  return hrs ? hrs + 'h' + (m ? ' ' + m + 'm' : '') : m + 'm';
}

/** "1h 26m" or "24 min". */
export function minutesText(ticks) {
  const m = Math.max(1, Math.floor(ticks / 6e8));
  return m >= 60 ? runtimeText(m) : m + ' min';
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
