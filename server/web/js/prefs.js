// What this browser remembers: looks, playback choices and where the player left tracks per show.
import { draw } from './ui.js';
const KEY = 'plundarr.prefs';
const DEFAULTS = {
  theme: 'amoled', accent: '#FFFFFF', custom: '#35C5F4', posterSize: 1, layout: 'grid', movieView: ['All'], showView: ['All'], unwatched: false, movieSort: 'title', showSort: 'title', progressOnPosters: true, continueRow: true,
};
let p = {};
try { p = JSON.parse(localStorage.getItem(KEY)) || {}; } catch (e) { /* first visit */ }
export const pref = new Proxy({}, {
  get: (_, k) => (k in p ? p[k] : DEFAULTS[k]),
  set: (_, k, v) => { p[k] = v; try { localStorage.setItem(KEY, JSON.stringify(p)); } catch (e) { /* private window */ } if (k === 'theme' || k === 'accent') paint(); draw(); return true; },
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
  const white = /^#f{6}$/i.test(chosen), tint = white ? '#8A8A8E' : chosen, dark = theme !== 'light', accent = white && !dark ? '#14141A' : chosen;
  const on = white && !dark ? '#FFFFFF' : '#0B0B10', flat = theme === 'amoled' && white;
  if (theme === 'light') return { accent, on, bad: '#B3261E', btn: mix(tint, '#E3E3E9', 0.1), hi: '#14141A', hiFg: '#FFFFFF', hiMut: '#C9CBD6', hiBad: '#FF8A80', halo: 'rgba(20,20,26,0.35)', bg: mix(tint, '#F7F7F9', 0.08), fg: '#14141A', mut: '#5A5E6B', sub: '#3A3D48', line: mix(tint, '#D0D0DA', 0.2), soft: mix(tint, '#ECECF1', 0.14), chip: '#FFFFFF', track: '#8A8D99', acc: mix(tint, '#14141A', 0.45), ring: '#14141A', inv: '#14141A', invFg: '#FFFFFF', jf: '#8A3DB0', pw: '#C2521A' };
  return { accent, on, bad: '#FF8A80', hi: '#F5F5F5', hiFg: '#111111', hiMut: '#55555C', hiBad: '#B3261E', halo: 'rgba(255,255,255,0.4)', btn: flat ? '#262626' : mix(tint, '#2B2B34', 0.14), bg: theme === 'amoled' ? '#000000' : mix(tint, '#0B0B10', 0.07), fg: '#F4F4F6', mut: '#A3A6B4', sub: '#C9CBD6', line: flat ? '#2A2A2A' : mix(tint, '#2A2A36', 0.18), soft: flat ? '#171717' : mix(tint, '#16161D', 0.14), chip: flat ? '#1E1E1E' : mix(tint, '#22222B', 0.22), track: '#5A5C68', acc: accent, ring: '#FFFFFF', inv: '#F4F4F6', invFg: '#0B0B10', jf: '#C08BE6', pw: '#FF8A4C' };
}
export function paint() {
  const accent = /^#[0-9a-f]{6}$/i.test(pref.accent) ? pref.accent : '#FFFFFF';
  const v = palette(isLight() ? 'light' : pref.theme === 'amoled' ? 'amoled' : 'dark', accent), st = document.documentElement.style;
  Object.keys(v).forEach((k) => st.setProperty('--' + k, v[k]));
  st.colorScheme = isLight() ? 'light' : 'dark';
}
system.addEventListener('change', () => { paint(); draw(); });
paint();
