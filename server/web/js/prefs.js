// What this browser remembers: looks, playback choices and where the player left tracks per show.
import { draw } from './ui.js';
const KEY = 'plundarr.prefs';
const DEFAULTS = {
  theme: 'auto', accent: '#FFC230', custom: '#35C5F4', posterSize: 1, layout: 'grid', movieView: ['All'], showView: ['All'], unwatched: false, movieSort: 'title', showSort: 'title', progressOnPosters: true, continueRow: true,
};
let p = {};
try { p = JSON.parse(localStorage.getItem(KEY)) || {}; } catch (e) { /* first visit */ }
export const pref = new Proxy({}, {
  get: (_, k) => (k in p ? p[k] : DEFAULTS[k]),
  set: (_, k, v) => { p[k] = v; try { localStorage.setItem(KEY, JSON.stringify(p)); } catch (e) { /* private window */ } if (k === 'theme' || k === 'accent') paint(); draw(); return true; },
});
export const defaults = (d) => Object.keys(d).forEach((k) => { if (!(k in DEFAULTS)) DEFAULTS[k] = d[k]; });
export const allPrefs = () => p;

export const ACCENTS = [['Gold', '#FFC230'], ['Sky', '#35C5F4'], ['Violet', '#9B5CF6'], ['Jelly', '#00A4DC'], ['Emerald', '#2ECC8F'], ['Coral', '#FF7A59'], ['Rose', '#F2557A']];
const rgb = (h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16));
export const mix = (a, b, t) => { const x = rgb(a), y = rgb(b); return 'rgb(' + x.map((v, i) => Math.round(v * t + y[i] * (1 - t))).join(',') + ')'; };
const system = matchMedia('(prefers-color-scheme: light)');
export const isLight = () => (pref.theme === 'auto' ? system.matches : pref.theme === 'light');
export function palette(theme, accent) {
  if (theme === 'light') return { accent, bg: mix(accent, '#F7F7F9', 0.08), fg: '#14141A', mut: '#5A5E6B', sub: '#3A3D48', line: mix(accent, '#D0D0DA', 0.2), soft: mix(accent, '#ECECF1', 0.14), chip: '#FFFFFF', track: '#8A8D99', acc: mix(accent, '#14141A', 0.45), ring: '#14141A', inv: '#14141A', invFg: '#FFFFFF', jf: '#8A3DB0', pw: '#C2521A' };
  return { accent, bg: theme === 'amoled' ? '#000000' : mix(accent, '#0B0B10', 0.07), fg: '#F4F4F6', mut: '#A3A6B4', sub: '#C9CBD6', line: mix(accent, '#2A2A36', 0.18), soft: mix(accent, '#16161D', 0.14), chip: mix(accent, '#22222B', 0.22), track: '#5A5C68', acc: accent, ring: '#FFFFFF', inv: '#F4F4F6', invFg: '#0B0B10', jf: '#C08BE6', pw: '#FF8A4C' };
}
export function paint() {
  const accent = /^#[0-9a-f]{6}$/i.test(pref.accent) ? pref.accent : '#FFC230';
  const v = palette(isLight() ? 'light' : pref.theme === 'amoled' ? 'amoled' : 'dark', accent), st = document.documentElement.style;
  Object.keys(v).forEach((k) => st.setProperty('--' + k, v[k]));
  st.colorScheme = isLight() ? 'light' : 'dark';
}
system.addEventListener('change', () => { paint(); draw(); });
paint();
