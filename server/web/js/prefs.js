// What this browser remembers: looks, playback choices and where the player left tracks per show.
import { draw } from './ui.js';
const KEY = 'plundarr.prefs';
const DEFAULTS = {
  theme: 'amoled', accent: '#FFFFFF', custom: '#35C5F4', posterSize: 1, layout: 'grid', movieView: ['Home'], showView: ['Home'], unwatched: false, movieSort: 'title', showSort: 'title', textSize: 'normal', manage: true,
};
let p = {};
try { p = JSON.parse(localStorage.getItem(KEY)) || {}; } catch (e) { /* first visit */ }
export const pref = new Proxy({}, {
  get: (_, k) => (k in p ? p[k] : DEFAULTS[k]),
  set: (_, k, v) => { p[k] = v; try { localStorage.setItem(KEY, JSON.stringify(p)); } catch (e) { /* private window */ } if (k === 'theme' || k === 'accent' || k === 'textSize') paint(); draw(); return true; },
});
export const defaults = (d) => Object.keys(d).forEach((k) => { if (!(k in DEFAULTS)) DEFAULTS[k] = d[k]; });
export const allPrefs = () => p;

export const ACCENTS = [['White', '#FFFFFF'], ['Gold', '#FFC230'], ['Sky', '#35C5F4'], ['Violet', '#9B5CF6'], ['Jelly', '#00A4DC'], ['Emerald', '#2ECC8F'], ['Coral', '#FF7A59'], ['Rose', '#F2557A']];
const rgb = (h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16));
export const mix = (a, b, t) => { const x = rgb(a), y = rgb(b); return 'rgb(' + x.map((v, i) => Math.round(v * t + y[i] * (1 - t))).join(',') + ')'; };
const system = matchMedia('(prefers-color-scheme: light)');
export const isLight = () => (pref.theme === 'auto' ? system.matches : pref.theme === 'light');
export function palette(theme, chosen) {
  // White tints nothing, and on a light page it turns into black so that its buttons can be seen.
  const white = /^#f{6}$/i.test(chosen), tint = white ? '#8A8A8E' : chosen, light = theme === 'light', accent = white && light ? '#14141A' : chosen;
  const on = white && light ? '#FFFFFF' : '#0A0A0A', on2 = white && light ? '#FFFFFFB8' : '#0A0A0ABD';
  if (light) return { accent, on, on2, bg: mix(tint, '#F7F7F9', 0.08), fg: '#14141A', lt: '#34363F', meta: '#2A2C36', sub: '#3A3D48', mut: '#5A5E6B', faint: '#7A7E8A', nav: '#4A4D58', ph: '#6A6E7A', bad: '#B3261E', pink: '#C2185B', acc: '#14141A', gl: 'linear-gradient(#00000014, #00000014), #FFFFFFA6', sg: '#F4F4F7F0', type: '#FFFFFF', off: '#00000033', knob: '#FFFFFF', rail: '#00000024', over: '#0000000D', bar: '#FFFFFFF2', dim: '#00000066', dim1: '#00000022', veil: mix(tint, '#F7F7F9', 0.08), hi: '#14141A', hiFg: '#FFFFFF', hiMut: '#C9CBD6', hiBad: '#FF8A80', halo: 'rgba(20,20,26,0.35)' };
  return { accent, on, on2, bg: theme === 'amoled' ? '#000000' : mix(tint, '#0B0B10', 0.07), fg: '#FFFFFF', lt: '#DCDCE0', meta: '#E2E2E6', sub: '#D2D2D6', mut: '#A6A6A6', faint: '#8A8A90', nav: '#C4C4C8', ph: '#A6A6AC', bad: '#FF93A8', pink: '#FF5C7A', acc: '#FFFFFF', gl: 'linear-gradient(#FFFFFF1F, #FFFFFF1F), #1C1C2080', sg: 'linear-gradient(#FFFFFF17, #FFFFFF17), #16161ACC', type: 'linear-gradient(#FFFFFF33, #FFFFFF33), #1C1C2080', off: '#FFFFFF2E', knob: '#C8C8CC', rail: '#FFFFFF3A', over: '#FFFFFF14', bar: '#26262BF2', dim: '#00000094', dim1: '#00000040', veil: theme === 'amoled' ? '#000000' : mix(tint, '#0B0B10', 0.07), hi: '#F4F4F4', hiFg: '#0A0A0A', hiMut: '#444444', hiBad: '#B3261E', halo: 'rgba(255,255,255,0.4)' };
}
/** How much larger everything is with the text size that was chosen. */
export const ZOOM = { normal: 1, large: 1.12, extra: 1.25 };
export const zoom = () => ZOOM[pref.textSize] || 1;
/** How a phone is held: 'up', 'turn' (also any other window too small for the ordinary pages), or '' on a computer. */
let held = null;
export const phone = () => held, upright = () => held === 'up', turned = () => held === 'turn';
/** Upright with little room: a small phone, or a larger text size. */
export const narrow = () => held === 'up' && innerWidth / zoom() < 330;
const touch = matchMedia('(pointer: coarse)');
const fit = () => {
  const w = innerWidth / zoom(), h = innerHeight / zoom(), c = document.documentElement.classList, was = held;
  held = w < 480 || (w < 640 && h > w) ? 'up' : w < 960 || (h < 500 && touch.matches) ? 'turn' : '';
  c.toggle('narrow', w < 1160); c.toggle('nar', narrow()); c.toggle('ph', !!held); c.toggle('up', held === 'up'); c.toggle('turn', held === 'turn');
  if (was != null && was !== held) draw();
};
export function paint() {
  const accent = /^#[0-9a-f]{6}$/i.test(pref.accent) ? pref.accent : '#FFFFFF';
  const v = palette(isLight() ? 'light' : pref.theme === 'amoled' ? 'amoled' : 'dark', accent), st = document.documentElement.style;
  Object.keys(v).forEach((k) => st.setProperty('--' + k, v[k]));
  st.setProperty('--z', zoom());
  st.colorScheme = isLight() ? 'light' : 'dark';
  document.documentElement.classList.toggle('light', isLight());
  fit();
}
addEventListener('resize', fit);
system.addEventListener('change', () => { paint(); draw(); });
paint();
