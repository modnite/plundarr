// The design's building blocks. Everything that takes words escapes them; names ending in "html" or arguments called [inner] take HTML.
import { P } from './icons.js';
import { esc, on, open, close, under, layers, draw } from './ui.js';
import { phone, upright, turned, narrow } from './prefs.js';
export { esc, on, phone, upright, turned, narrow };
export const ic = (n, s = 22, st = '', cls = '', w = 1.7) => `<svg aria-hidden="true"${cls ? ` class="${cls}"` : ''} width="${s}" height="${s}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="${w}" stroke-linecap="round" stroke-linejoin="round" style="flex-shrink: 0; ${st}">${P[n] || ''}</svg>`;
/** An icon by its name, or HTML as it is. */
const pic1 = (g, s) => (!g ? '' : g[0] === '<' ? g : ic(g, s));
export const flex = 'display: flex; align-items: center;';
/** The see-through material everything on the page is made of, and the darker sheet of questions and menus. */
export const GL = 'background: var(--gl)', SG = 'background: var(--sg); backdrop-filter: blur(34px) saturate(1.4)';
export const tx = (inner, size, w, c = 'var(--fg)', x = '') => `<span style="font-size: ${size}px; font-weight: ${w}; color: ${c}; white-space: nowrap; ${x}">${inner}</span>`;
export const t = (s, size, w, c, x) => tx(esc(s), size, w, c, x);
/** One line that ends in "…" when there is no room, with the whole text on hover. */
export const cut = (s, size, w, c = 'var(--fg)', x = '') => `<span class="cut" title="${esc(s)}" style="display: block; font-size: ${size}px; font-weight: ${w}; line-height: 1.25; color: ${c}; white-space: nowrap; ${x}">${esc(s)}</span>`;
/** The same on a phone runs over up to two lines before it is cut. */
export const cut2 = (s, size, w, c = 'var(--fg)', x = '') => (phone() ? `<span class="cut2" title="${esc(s)}" style="font-size: ${size}px; font-weight: ${w}; line-height: 1.25; color: ${c}; ${x}">${esc(s)}</span>` : cut(s, size, w, c, x));
/** Text that runs over several lines. */
export const prose = (s, x = '', z = 16) => `<p style="margin: 0; font-size: ${z}px; line-height: 1.5; color: var(--sub); ${x}">${esc(s)}</p>`;
export const col = (inner, x = '') => `<div style="display: flex; flex-direction: column; ${x}">${inner}</div>`;
export const row = (inner, x = '') => `<div style="${flex} ${x}">${inner}</div>`;
// B: a button, or a link when o.h is an address in the app. o.f is what it does.
export const B = (inner, st, o = {}) => {
  const base = `border: 0; padding: 0; background: none; color: var(--fg); ${st}`, l = (o.l ? ` aria-label="${esc(o.l)}"` : '') + (o.tip ? ` title="${esc(o.tip)}"` : '') + (o.cls1 ? ` class="${o.cls1}"` : '') + (o.a || '');
  return o.h && !o.dis ? `<a href="${esc(o.h)}"${l}${on('c', o.f)} style="text-decoration: none; box-sizing: border-box; ${base}">${inner}</a>` : `<button type="button"${l}${on('c', o.f)}${o.dis ? ' disabled' : ''} style="box-sizing: border-box; ${base}">${inner}</button>`;
};
const white = 'background: var(--accent); color: var(--on)';
export const sw = (v, l, f, o = {}) => `<button type="button" role="switch" aria-checked="${!!v}" aria-label="${esc(l)}"${on('c', f && (() => f(!v)))}${o.dis ? ' disabled' : ''} style="border: 0; padding: 0; width: 46px; height: 28px; flex-shrink: 0; border-radius: 14px; background: ${v ? 'var(--accent)' : 'var(--off)'}; position: relative"><span style="position: absolute; top: 4px; left: ${v ? 22 : 4}px; width: 20px; height: 20px; border-radius: 50%; background: ${v ? 'var(--on)' : 'var(--knob)'}"></span></button>`;
export const box = (v) => `<span aria-hidden="true" style="width: 26px; height: 26px; flex-shrink: 0; border-radius: 8px; ${flex} justify-content: center; ${v ? white : 'background: var(--off)'}">${v ? ic('check', 17, '', '', 2.4) : ''}</span>`;
export const tick = (v, l, f) => B(box(v), `${flex} width: 42px; height: 42px; margin: 0 -8px; justify-content: center; flex-shrink: 0`, { l, f, dis: !f, a: ` role="checkbox" aria-checked="${!!v}"` });
export const bar = (p, h = 4, c = 'var(--rail)') => `<span aria-hidden="true" style="display: block; width: 100%; height: ${h}px; border-radius: ${h / 2}px; background: ${c}"><span style="display: block; height: ${h}px; border-radius: ${h / 2}px; width: ${Math.max(0, Math.min(100, p))}%; background: var(--accent)"></span></span>`;
export const grow = '<span style="flex-grow: 1"></span>';
export const gap = (h) => `<div style="flex-shrink: 0; height: ${h}px"></div>`;
/** A button of the ordinary size: icon and word on glass, white with o.on. o.after is a small icon behind the word. */
export const bb = (g, s, o = {}) => B(`${pic1(g, o.is || 17)}${s ? `<span class="cut">${esc(s)}</span>` : ''}${o.after ? ic(o.after, 15) : ''}`, `${flex} justify-content: center; gap: ${o.g || 7}px; height: ${o.s || 42}px; padding: 0 ${o.p || 14}px; border-radius: ${o.r || 13}px; ${o.on ? white : GL}; font-size: ${o.z || 15.5}px; font-weight: ${o.on ? 600 : 500}; white-space: nowrap; flex-shrink: 0; ${o.x || ''}`, o);
/** The large buttons of a page. */
export const big = (g, s, o = {}) => bb(g, s, { s: 54, r: 16, z: 16.5, is: 20, g: 10, p: 20, ...o });
export const primary = (g, s, o = {}) => bb(g, s, { ...o, on: 1 });
export const outl = (g, s, o = {}) => bb(g, s, o);
export const small = (s, o = {}) => bb('', s, { s: 40, ...o });
export const linkb = (s, o = {}) => bb('', s, o);
export const icb = (n, l, o = {}) => B(ic(n, o.g || 20, '', o.cls), `width: ${o.s || 40}px; height: ${o.s || 40}px; flex-shrink: 0; border-radius: 12px; ${flex} justify-content: center; ${o.x || ''}`, { l, tip: l, ...o });
/** An icon above its word, without a box: the small buttons of a phone. */
export const tile = (g, s, o = {}) => B(`${ic(g, o.is || 23, '', '', 1.6)}<span class="cut" style="max-width: 100%">${esc(s)}</span>`, `min-width: 0; height: ${o.h || 62}px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; border-radius: 14px; font-size: ${o.z || 13.5}px; font-weight: 500; white-space: nowrap; ${o.on ? white : ''}; ${o.x || ''}`, o);
/** The panel on a phone: four to a row upright, all of them next to each other when it is turned. */
const tiles = (l, x, o) => `<div class="${o.bare ? '' : 'blur'}" style="display: grid; grid-template-columns: repeat(${o.n || (turned() ? Math.max(l.length, 4) : narrow() ? 3 : 4)}, minmax(0, 1fr)); gap: 2px; padding: ${o.bare ? 0 : '8px 6px'}; border-radius: 20px; ${o.bare ? '' : GL}; ${x}">${l.map(([g, s, c = {}]) => tile(g, s, c)).join('')}</div>`;
/** Icon above its word, side by side on one sheet of glass. cells: [icon, word, {f, h, dis, on}] */
export const panel = (cells, x = '', o = {}) => { const l = cells.filter(Boolean); if (phone()) return tiles(l, x, o); return `<div class="blur" style="display: flex; gap: 2px; padding: ${o.pad || 6}px; border-radius: 20px; ${GL}; ${x}">${l.map(([g, s, c = {}]) => B(`${ic(g, 23, '', '', 1.6)}<span class="cut" style="max-width: 100%">${esc(s)}</span>`, `flex: 1 1 0; min-width: 0; height: ${o.h || 66}px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 7px; border-radius: 14px; font-size: ${o.z || 14.5}px; font-weight: 500; white-space: nowrap; ${c.on ? white : ''}`, c)).join('')}</div>`; };
export const h1 = (s, z = 27) => `<h1 class="cut" style="margin: 0; font-size: ${z}px; line-height: 1.25; font-weight: 400; letter-spacing: -0.4px; white-space: nowrap">${esc(s)}</h1>`;
/** The heading of a page: its name, a line under it, and its buttons on the right. */
export const hd = (s, acts = '', sub = '') => (phone() ? `<div class="hdp">${col(h1(s) + (sub ? `<span style="font-size: 15px; line-height: 1.35; color: var(--mut)">${esc(sub)}</span>` : ''), 'gap: 2px; flex: 1 1 auto; min-width: 0')}${acts ? `<div class="hda">${acts}</div>` : ''}</div>` : row(col(h1(s) + (sub ? `<span style="font-size: 15.5px; color: var(--mut)">${esc(sub)}</span>` : ''), 'gap: 2px; flex: 1; min-width: 0') + acts, 'gap: 10px; min-height: 42px; margin-bottom: 14px'));
/** The heading of a part of a page. */
export const lab = (s, r = '', x = '', z = 18) => `<div style="${flex} ${phone() ? 'flex-wrap: wrap; gap: 6px 10px' : 'gap: 10px'}; ${x}"><h2 style="margin: 0; font-size: ${z}px; font-weight: 500; ${phone() ? '' : 'white-space: nowrap; '}flex: 1${phone() ? ' 0 auto; max-width: 100%' : ''}">${esc(s)}</h2>${r}</div>`;
/** Back, with the name of where it goes. */
export const backB = (word, fallback = '#/movies', o = {}) => bb('back', word || 'Back', { f: () => back(fallback), ...o });
/** Back to where you came from, or to [fallback] when this page was opened directly. */
export function back(fallback) { if (history.state && history.state.n > 0) history.back(); else location.hash = fallback; }

// ---- pictures
const COLORS = ['#2E4D7A', '#2F5D57', '#6B3B4A', '#4B3B6B', '#7A5B2E', '#44485A', '#5A2E2E', '#3F5F3A', '#6B4F3D', '#2F5A6B', '#5E3B63', '#3C4A6B'];
export const tint = (s) => { let h = 0; for (const c of String(s || '')) h = (h * 31 + c.charCodeAt(0)) >>> 0; return COLORS[h % COLORS.length]; };
const pic = (src, lazy = true) => (src ? `<img src="${esc(src)}" alt=""${lazy ? ' loading="lazy"' : ''} decoding="async" referrerpolicy="no-referrer">` : '');
export const art = (src, name, r = 12, x = '') => `<span aria-hidden="true" class="poster" style="position: relative; display: block; width: 100%; aspect-ratio: 2 / 3; border-radius: ${r}px; background: ${tint(name)}; overflow: hidden; ${x}">${pic(src)}</span>`;
export const thumb = (src, name, w = 48) => `<span aria-hidden="true" class="thumb" style="position: relative; overflow: hidden; width: ${w}px; height: ${Math.round(w * 1.5)}px; flex-shrink: 0; border-radius: ${w > 50 ? 10 : 7}px; background: ${tint(name)}">${pic(src)}</span>`;
export const wide = (src, name, st, inner = '') => `<span aria-hidden="true" class="wide" style="position: relative; overflow: hidden; flex-shrink: 0; background: ${tint(name)}; ${st}">${pic(src)}${inner}</span>`;
/** The large picture behind the top of a page, dark where the words are. */
export const scene = (src, h, veil, pos = '50% 15%') => (src ? `<div aria-hidden="true" class="scene" data-key="scene-${esc(src)}" style="height: ${h}"><img src="${esc(src)}" alt="" style="object-position: ${pos}"><span style="background: ${veil}"></span></div>` : '');
/** The picture of a title on a phone: sharp at the top, and a soft copy of it under the rest of the page. */
export const tall = (src, h) => (src ? `<div aria-hidden="true" class="scene tall" data-key="scene-${esc(src)}" style="height: 100%"><img src="${esc(src)}" alt="" class="soft"><span style="background: color-mix(in srgb, var(--veil) 62%, transparent)"></span><div class="sharp" style="height: ${h}px"><img src="${esc(src)}" alt=""><span style="background: linear-gradient(color-mix(in srgb, var(--veil) 35%, transparent), transparent 20%, color-mix(in srgb, var(--veil) 48%, transparent) 46%, color-mix(in srgb, var(--veil) 62%, transparent))"></span></div></div>` : '');
/** The first letters of a name in a circle. */
export const face = (name, src) => `<span aria-hidden="true" class="wide" style="position: relative; overflow: hidden; width: 46px; height: 46px; flex-shrink: 0; border-radius: 50%; ${GL}; ${flex} justify-content: center; font-size: 16px; font-weight: 500">${esc(String(name || '?').split(/\s+/).map((x) => x[0]).join('').slice(0, 2))}${pic(src)}</span>`;

export const two = (a, b, o = {}) => `<span style="display: flex; flex-direction: column; gap: 2px; min-width: 0">${cut2(a, o.z || 17, 500)}${b ? cut2(b, o.z2 || 14.5, 400, o.c || 'var(--mut)') : ''}</span>`;
/** A status line; one that starts with * is something to look at. */
export const st2 = (s, z = 14) => cut(s.replace(/^\*/, ''), z, 400, s[0] === '*' ? 'var(--fg)' : 'var(--mut)');

// ---- choosing
/** Pages next to each other, as words. items: [[value, label, address?]] */
export const words = (items, v, f, o = {}) => `<div role="group"${o.l ? ` aria-label="${esc(o.l)}"` : ''} style="display: flex; flex-wrap: wrap; gap: 0 ${o.g || 26}px; min-width: 0; ${o.x || ''}">${items.map(([k, n, h, n2]) => B(esc(n) + (n2 ? ` <b style="color: var(--pink); font-weight: 600">${esc(n2)}</b>` : ''), `display: inline-flex; align-items: center; gap: 6px; height: 44px; font-size: ${o.z || 18}px; font-weight: ${k === v ? 600 : 500}; color: ${k === v ? 'var(--fg)' : 'var(--mut)'}; white-space: nowrap`, { h, f: f && (() => f(k)), a: h ? (k === v ? ' aria-current="page"' : '') : ` aria-pressed="${k === v}"` })).join('')}</div>`;
/** Choice between a few things on one strip of glass; the present one is white. */
export const seg = (items, v, f, o = {}) => `<div role="group"${o.l ? ` aria-label="${esc(o.l)}"` : ''} class="blur" style="display: flex; padding: 5px; border-radius: 17px; ${GL}; ${o.x || ''}">${items.map(([k, n]) => B(esc(n), `flex: 1 1 auto; height: ${o.h || 46}px; padding: 0 ${narrow() ? 4 : o.p || 12}px; border-radius: 12px; ${k === v ? white : ''}; font-size: ${narrow() ? 14.5 : o.z || 16}px; font-weight: ${k === v ? 600 : 500}; white-space: nowrap`, { f: () => f(k), a: ` aria-pressed="${k === v}"` })).join('')}</div>`;
export const go = ic('right', 16, 'color: var(--faint)', '', 2);
export const h3 = (s, x = '') => `<h3 style="margin: 14px 0 6px; font-size: 14.5px; font-weight: 500; color: var(--lt); ${x}">${esc(s)}</h3>`;
/** One line of a menu or a list in a question. With o.on it is the chosen one: white, with a tick. */
export const mrow = (g, s, r = '', o = {}) => {
  const c = o.on ? white : '', inner = `${pic1(g, 21)}<span style="flex: 1; display: flex; flex-direction: column; gap: 2px; min-width: 0; text-align: left">${cut2(s, 17, o.on ? 600 : o.sub ? 500 : 400, 'inherit')}${o.sub ? cut2(o.sub, 14.5, 400, o.on ? 'var(--on2)' : o.sc || 'var(--mut)') : ''}</span>${o.on ? ic('check', 20) : ''}`, h = phone() ? Math.max(48, o.h2 || (o.sub ? 60 : 0)) : o.h2 || (o.sub ? 60 : 42), st = `width: 100%; ${flex} gap: 14px; ${phone() ? 'min-height' : 'height'}: ${h}px; padding: ${phone() ? 6 : 0}px 14px; border-radius: 14px; flex-shrink: 0; ${c}`;
  // What is on the right may be a switch of its own, so it can't sit inside the button.
  return r && /<(button|a) /.test(r) ? `<div class="r" style="${flex} gap: 12px; flex-shrink: 0; padding-right: 14px; border-radius: 14px">${B(inner, st, { ...o, h: o.h })}${r}</div>` : B(inner + r, st, { ...o, cls1: 'r' });
};
/** Opens a menu under a button. [inner] draws its rows; it stays open until something closes it. */
export function menu(el, w, inner, o = {}) {
  if (phone()) return sheet(() => ({ title: o.t || (el.getAttribute('aria-label') || el.textContent || '').split(':')[0].trim(), body: inner(), foot: o.foot ? o.foot() : cancel('Close') }), { ...o, menu: 1 });
  const at = under(el, w, o.align);
  return open({ ...o, view: (i) => `<div data-key="b${i}" style="position: fixed; inset: 0; z-index: ${20 + i}; background: var(--dim1)"${on('c', () => close())}></div><div data-key="m${i}" data-layer="${i}" tabindex="-1" class="scroll" role="menu" style="outline: 0; position: absolute; z-index: ${20 + i}; left: ${at.x}px; ${at.up ? `top: ${at.y}px; transform: translateY(-100%)` : `top: ${at.y}px`}; width: ${w}px; max-height: ${Math.max(260, at.max)}px; box-sizing: border-box; padding: ${o.pad || 10}px; border-radius: 20px; ${SG}; display: flex; flex-direction: column">${inner()}</div>` });
}
/** Rows for menu(): [icon, label, what it does, {r, sub, go, on}] ; falsy rows are left out. */
export const rows = (list) => list.filter(Boolean).map(([g, s, f, o = {}]) => mrow(g, s, o.r || (o.go ? go : ''), { ...o, f: f && ((e, el) => { if (!o.stay) close(); return f(e, el); }) })).join('');
/** A box to type in above a long list. */
export const findBox = (v, set, ph, o = {}) => `<label class="blur" style="height: ${o.s || 44}px; flex-shrink: 0; box-sizing: border-box; padding: 0 16px; border-radius: 14px; ${GL}; ${flex} gap: 10px; ${o.x || ''}">${ic('search', 18)}<input${o.first === false ? '' : ' data-first'}${o.id ? ` id="${o.id}"` : ''} type="text" autocomplete="off" spellcheck="false" aria-label="${esc(ph)}" placeholder="${esc(ph)}" value="${esc(v)}"${on('i', (e, x) => { set(x.value); draw(); })}${on('k', o.enter)} style="flex-grow: 1; min-width: 0; width: 100%; border: 0; outline: 0; background: none; color: var(--fg); font-size: 16px">${v ? B('Clear', 'height: 40px; font-size: 15px; font-weight: 500; color: var(--sub)', { f: () => { set(''); if (o.id) document.getElementById(o.id).focus(); } }) : ''}</label>`;
/** A list to pick one thing from, under a button. opts: [[value, label, sub?]] */
export function choose(el, opts, v, set, o = {}) {
  let find = '';
  menu(el, Math.max(260, o.w || Math.min(460, el.offsetWidth)), () => {
    const l = find ? opts.filter((x) => String(x[1]).toLowerCase().includes(find.toLowerCase())) : opts;
    return (opts.length > 14 ? findBox(find, (x) => { find = x; }, 'Find', { x: 'margin-bottom: 6px' }) : '')
      + (l.length ? l.map(([k, n, sub]) => mrow(null, n, '', { sub, on: k === v, h2: sub ? 60 : 42, f: () => { close(); return set(k); }, a: ` role="menuitemradio" aria-checked="${k === v}"` })).join('') : t('Nothing here', 16, 400, 'var(--mut)', 'padding: 12px 14px')) + (o.more ? o.more() : '');
  }, { align: o.align, t: o.t, foot: o.foot });
}
/** Opens a question in the middle. [make] returns { title, sub, body, foot, w } each time it is drawn; the buttons of [foot] share its width. */
export const dialog = (make, o = {}) => open({ dialog: true, ...o, view: (i) => { const d = make(); return `<div data-key="b${i}" style="position: fixed; inset: 0; z-index: ${20 + i}; background: var(--dim)"${on('c', o.firm ? null : () => close())}></div><div data-key="d${i}" data-layer="${i}" tabindex="-1" role="dialog" aria-modal="true" aria-label="${esc(d.title)}" class="dlg" style="outline: 0; z-index: ${20 + i}; width: ${d.w || 500}px; ${SG}"><h2 class="cut" title="${esc(d.title)}" style="margin: 0 0 ${d.sub ? 6 : 10}px; padding: 0 26px; font-size: 23px; line-height: 1.25; font-weight: 500; white-space: nowrap">${esc(d.title)}</h2><div class="scroll dbody" style="padding: 0 26px">${d.sub ? prose(d.sub, d.body ? 'margin-bottom: 12px' : '') : ''}${d.body || ''}</div>${d.foot ? `<div class="foot">${d.foot}</div>` : ''}</div>`; } });
/** A menu or a list on a phone: a sheet from the bottom with its rows. */
const sheet = (make, o) => open({ dialog: true, ...o, view: (i) => { const d = make(); return `<div data-key="b${i}" style="position: fixed; inset: 0; z-index: ${20 + i}; background: var(--dim)"${on('c', () => close())}></div><div data-key="s${i}" data-layer="${i}" tabindex="-1" role="dialog" aria-modal="true" aria-label="${esc(d.title)}" class="dlg" style="outline: 0; z-index: ${20 + i}; ${SG}">${d.title ? `<h2 style="margin: 0 0 8px; padding: 0 20px; font-size: 21px; line-height: 1.25; font-weight: 500">${esc(d.title)}</h2>` : ''}<div class="scroll dbody mrows" style="padding: 0 20px">${d.body}</div>${d.foot ? `<div class="foot">${d.foot}</div>` : ''}</div>`; } });
export const cancel = (s = 'Cancel', o = {}) => outl('', s, { f: () => close(), ...o });
/** The one button of a question that only shows something. */
export const closeB = (s = 'Close') => primary('', s, { f: () => close() });
/** A plain question. Resolves true when it is confirmed. yes: [icon, word]. With o.keep the safe answer is the white one and comes first. */
export const ask = (title, sub, yes, o = {}) => new Promise((r) => { let v = false; const [g, s] = Array.isArray(yes) ? yes : ['check', yes], ok = { f: () => { v = true; close(); } }; dialog(() => ({ title, sub, body: o.body || '', foot: o.keep ? primary('', o.keep, { f: () => close() }) + outl(g, s, ok) : primary(g, s, ok) + cancel() }), { closed: () => r(v) }); });
export const isOpen = () => layers.length > 0;

// ---- form pieces. [set] keeps what was typed; a page only draws again for it with o.live.
const help = (s, c = 'var(--mut)') => (s ? `<span style="font-size: 14px; line-height: 1.5; color: ${c}">${esc(s)}</span>` : '');
const shown = new Set(); // the passwords that are shown in full
const field = `${flex} gap: 10px; height: 50px; box-sizing: border-box; padding: 0 16px; border-radius: 14px; ${GL}`;
const labelled = (l, inner, o) => `<${o.div ? 'div' : 'label'} style="display: flex; flex-direction: column; gap: 6px; min-width: 0; ${o.x || ''}">${l ? t(l, 15, 500, 'var(--lt)') : ''}${inner}${typeof o.err === 'string' ? help(o.err, 'var(--bad)') : help(o.help)}</${o.div ? 'div' : 'label'}>`;
export const inp = (l, v, set, o = {}) => {
  const k = l || o.l, see = shown.has(k);
  return labelled(l, `<span class="field" style="${field}"><input type="${o.pw && !see ? 'password' : o.num ? 'number' : 'text'}"${o.pw ? ` autocomplete="${o.auto || 'new-password'}"` : ` autocomplete="${o.auto || 'off'}"`}${o.num ? ' step="any"' : ''}${l ? '' : ` aria-label="${esc(o.l)}"`} spellcheck="false" value="${esc(v == null ? '' : v)}"${o.ph ? ` placeholder="${esc(o.ph)}"` : ''}${on('i', (e, el) => { set(o.num ? (el.value === '' ? null : Number(el.value)) : el.value); if (o.live || o.pw) draw(); })}${on('k', o.enter)} style="flex-grow: 1; min-width: 0; width: 100%; border: 0; outline: 0; background: none; color: var(--fg); font-size: 17px">${o.unit ? t(o.unit, 15, 400, 'var(--mut)') : ''}${o.pw && v && !/^\*+$/.test(v) ? B(see ? 'Hide' : 'Show', 'height: 44px; font-size: 15.5px; font-weight: 600; flex-shrink: 0', { f: () => { if (!shown.delete(k)) shown.add(k); } }) : ''}${o.r || ''}</span>`, o);
};
const labelOf = (opts, v) => { const x = opts.find((y) => y[0] === v); return x ? x[1] : ''; };
/** A field that opens a list. */
export const pickBox = (l, text, f, o = {}) => labelled(l, B(`<span class="cut" style="flex: 1; text-align: left; white-space: nowrap">${esc(text)}</span>${ic('down', 16)}`, `width: 100%; ${field}; font-size: 17px`, { l: (l || o.l || 'Choose') + ': ' + text, dis: o.dis, f: (e, el) => f(el) }), { ...o, div: 1 });
export const pick = (l, v, opts, set, o = {}) => pickBox(l, o.text || labelOf(opts, v) || o.ph || 'Choose', (el) => choose(el, opts, v, set, o), o);
/** The same choice as a button of a toolbar. */
export const val = (v, opts, set, o = {}) => B(`<span class="cut" style="max-width: ${o.max || 260}px">${esc(o.text || labelOf(opts, v) || o.ph || 'Choose')}</span>${ic('down', 15)}`, `${flex} gap: 7px; height: ${o.s || 42}px; max-width: 100%; padding: 0 14px; border-radius: 13px; ${GL}; font-size: 15.5px; font-weight: 500; white-space: nowrap; flex-shrink: ${o.shrink ? 1 : 0}`, { l: (o.l ? o.l + ': ' : '') + (o.text || labelOf(opts, v)), dis: o.dis, f: (e, el) => choose(el, opts, v, set, { align: 'right', ...o }) });
export const cols = (n, inner, x = '') => `<div style="display: grid; grid-template-columns: ${upright() ? 'minmax(0, 1fr)' : typeof n === 'number' ? `repeat(${n}, minmax(0, 1fr))` : n}; gap: 14px 12px; align-items: start; ${x}">${inner}</div>`;
/** Less and more, with the number between them. */
export const step = (text, less, plus, o = {}) => { const s = (c, l, f) => B(c, `width: 44px; height: 40px; border-radius: 12px; ${GL}; font-size: 22px; line-height: 1`, { l, f, dis: !f }); return `<span style="${flex} gap: 6px; flex-shrink: 0">${s('−', 'Less' + (o.l ? ': ' + o.l : ''), less)}${t(text, 16.5, 500, 'inherit', `min-width: ${o.w || 50}px; text-align: center`)}${s('+', 'More' + (o.l ? ': ' + o.l : ''), plus)}</span>`; };
/** One line of a page: what it is, a few words under it, and on the right its value, switch or buttons. With o.f the whole line opens something. */
export const line = (g, s, sub, r = '', o = {}) => {
  const inner = `${pic1(g, 22)}<span style="flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 2px; text-align: left">${o.whole || phone() ? `<span style="font-size: ${o.z || 17}px; font-weight: ${o.w || (sub ? 500 : 400)}; line-height: 1.35; overflow-wrap: anywhere">${esc(s)}</span>` : cut(s, o.z || 17, o.w || (sub ? 500 : 400), o.c || 'var(--fg)')}${sub ? `<span style="font-size: ${o.z2 || 14.5}px; line-height: 1.3; color: ${o.sc || 'var(--mut)'}">${esc(sub)}</span>` : ''}</span>${o.v ? cut(o.v, 15, 400, o.vc || 'var(--mut)', `max-width: ${phone() ? 60 : 50}%; flex-shrink: 0`) : ''}`, st = `width: 100%; ${flex} gap: 14px; min-height: ${o.min || (sub ? 62 : 50)}px; box-sizing: border-box; padding: ${o.whole ? 10 : 4}px 0; ${o.x || ''}`;
  return o.f || o.h ? B(inner + (o.r2 || go), st, { ...o, cls1: 'l' }) : `<div style="${st}">${inner}${r}</div>`;
};
/** How something is: a tick when it is fine. */
export const status = (s, bad) => `<span style="${flex} gap: 10px; min-width: 0">${ic(bad === 'off' ? 'info' : bad ? 'block' : 'check', 20, bad && bad !== 'off' ? 'color: var(--bad)' : '', '', 2)}${cut(s, 16.5, 500)}</span>`;
/** cols template, header names ([name, on, fn, up] for one you can sort by), rows of cells: words, or [html]. */
export const table = (tpl, head, rowsIn, o = {}) => {
  if (phone()) return stacked(head, rowsIn, o);
  const g = `display: grid; grid-template-columns: ${tpl}; gap: 0 20px; align-items: center`;
  return `<div role="table" class="${o.cls || ''}"><div role="row" style="${g}; min-height: 30px">${head.map((s) => { const [n, isOn, f, up] = Array.isArray(s) ? s : [s]; return `<span role="columnheader" style="min-width: 0">${!n ? '' : f ? B(`<span>${esc(n)}</span>${isOn ? ic('down', 14, up ? 'transform: rotate(180deg)' : '') : ''}`, `${flex} gap: 4px; height: 30px; font-size: 14px; font-weight: ${isOn ? 600 : 500}; color: ${isOn ? 'var(--fg)' : 'var(--mut)'}`, { f }) : t(n, 14, 500, 'var(--mut)')}</span>`; }).join('')}</div>${rowsIn.map((r) => `<div role="row"${r.key ? ` data-key="${esc(r.key)}"` : ''} class="row" style="${g}; min-height: ${o.rh || 56}px">${r.map((c, i) => `<span role="cell" style="min-width: 0; ${flex}">${Array.isArray(c) ? c[0] : cut(c == null || c === '' ? '–' : c, i ? 15.5 : 16.5, i ? 400 : 500, i ? 'var(--lt)' : 'var(--fg)')}</span>`).join('')}${r.under ? `<div role="cell" style="grid-column: 1 / -1; align-self: start; padding: 4px 0 18px">${r.under}</div>` : ''}</div>`).join('')}</div>`;
};
/** The same table on a phone: each row is a name with the rest under it, and its button on the right. */
function stacked(head, rowsIn, o) {
  const names = head.map((s) => (Array.isArray(s) ? s : [s])), by = names.map((x, i) => [i, x[0], x]).filter((x) => x[2][2]), now = by.find((x) => x[2][1]);
  const words1 = (c, i) => (c == null || c === '' || c === '–' ? '' : `<span>${esc(names[i][0] && o.say && o.say.includes(names[i][0]) ? `${names[i][0]} ${c}` : c)}</span>`), last = head.length - 1;
  return `<div role="table" class="${o.cls || ''}">${by.length > 1 && !o.unsorted ? `<div style="${flex} margin-bottom: 8px">${bb('', 'Order' + (now ? ': ' + now[1] : ''), { after: 'down', f: (e, el) => choose(el, by.map((x) => [x[0], x[1]]), now ? now[0] : null, (i) => names[i][2](), { t: 'Order' }) })}</div>` : ''}${rowsIn.map((r) => {
    const plain = (c) => Array.isArray(c) && !/<(button|a|input|svg)\b/.test(c[0] || ''), mid = r.slice(1, last), text = mid.map((c, i) => (plain(c) ? c[0] : Array.isArray(c) ? '' : words1(c, i + 1))).filter(Boolean).join('<span aria-hidden="true"> · </span>'), html = mid.filter((c) => Array.isArray(c) && !plain(c)).map((c) => c[0]).join('');
    const end = r[last], right = Array.isArray(end) && !plain(end) ? end[0] : '', tail = plain(end) ? end[0] : !Array.isArray(end) && last ? words1(end, last) : '';
    return `<div role="row"${r.key ? ` data-key="${esc(r.key)}"` : ''} class="row" style="${flex} flex-wrap: wrap; gap: 6px 12px; min-height: ${o.rh || 56}px; padding: 8px 0; box-sizing: border-box"><div role="cell" class="namec" style="position: relative; flex: 1 1 0; min-width: 0; display: flex; flex-direction: column; gap: 3px; align-items: stretch">${Array.isArray(r[0]) ? r[0][0] : `<span style="font-size: 16.5px; font-weight: 500; overflow-wrap: anywhere">${esc(r[0])}</span>`}${text || tail ? `<span style="font-size: 14.5px; line-height: 1.35; color: var(--mut); overflow-wrap: anywhere">${[text, tail].filter(Boolean).join(' · ')}</span>` : ''}</div>${html || right ? `<div role="cell" style="${flex} gap: 8px; flex-shrink: 0">${html}${right}</div>` : ''}${r.under ? `<div role="cell" style="flex: 1 0 100%; padding: 4px 0 12px">${r.under}</div>` : ''}</div>`;
  }).join('')}</div>`;
}
export const loading = (s = 'Loading') => `<div class="wait" style="padding: 40px 0; text-align: center; font-size: 17px; color: var(--mut)">${esc(s)}</div>`;
/** Nothing to show: what that means and what to do about it. */
/** The parrot's poses, each with how wide it is for its height. */
const POSES = { empty: 1.238, idle: 1.297, notfound: 1.391, offline: 1.3, watched: 1.337, complete: 1.204, full: 1.181, wontplay: 1.215, nothingdue: 1.529, whattowatch: 1.181, remote: 1.114, update: 1.572 };
export const parrot = (pose, h = turned() ? 104 : phone() ? 163 : 218) => `<img src="/parrot/${pose}.svg" alt="" width="${Math.round(h * POSES[pose])}" height="${h}" style="display: block; flex: none">`;
/** Nothing here, or something wrong: the parrot in the pose [g] names, or an icon, over a few words and what to do. */
export const empty = (s, sub = '', r = '', g = '') => `<div style="padding: ${phone() ? (POSES[g] ? (turned() ? 4 : 76) : g ? 40 : 28) : g ? (POSES[g] ? 72 : 118) : 56}px 0 40px; display: flex; flex-direction: column; align-items: center; text-align: center">${POSES[g] ? parrot(g) : g ? ic(g, 60, '', '', 1.2) : ''}<h2 style="margin: ${g ? 18 : 0}px 0 0; font-size: ${POSES[g] && phone() ? 22 : g ? 28 : 21}px; font-weight: ${g && !(POSES[g] && phone()) ? 400 : 500}">${esc(s)}</h2>${sub ? `<span style="max-width: 640px; margin-top: 6px; font-size: ${g ? 17.5 : 16}px; line-height: 1.4; color: var(--lt)">${esc(sub)}</span>` : ''}${r ? `<div style="${flex} flex-wrap: wrap; justify-content: center; gap: 12px; margin-top: 24px">${r}</div>` : ''}</div>`;
