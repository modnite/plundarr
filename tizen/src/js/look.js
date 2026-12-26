// How the app looks on this TV: theme, accent colour, text size, poster size, and whether the Manage buttons show.
// Kept on this TV only, also after logging out.
const KEY = 'plundarr.look';

export const MODES = [['AUTO', 'Auto'], ['AMOLED', 'AMOLED'], ['DARK', 'Dark'], ['LIGHT', 'Light']];
export const SIZES = [['NORMAL', 'Normal', 1], ['LARGE', 'Large', 1.15], ['EXTRA', 'Extra large', 1.3]];
export const POSTERS = [['SMALL', 'Small', 8], ['MEDIUM', 'Medium', 6], ['LARGE', 'Large', 4]];
export const ACCENTS = [['WHITE', 'White', '#ffffff'], ['GOLD', 'Gold', '#ffc230'], ['SKY', 'Sky', '#35c5f4'], ['VIOLET', 'Violet', '#9b5cf6'], ['JELLY', 'Jelly', '#00a4dc'],
  ['EMERALD', 'Emerald', '#2ecc8f'], ['CORAL', 'Coral', '#ff7a59'], ['ROSE', 'Rose', '#f2557a'], ['CUSTOM', 'Your own', null]];

const START = { mode: 'AMOLED', accent: 'WHITE', hue: 200, shade: 0.5, text: 'NORMAL', posters: 'MEDIUM', manage: true };
let state = load();

function load() {
  try { return Object.assign({}, START, JSON.parse(localStorage.getItem(KEY) || '{}')); } catch (e) { return Object.assign({}, START); }
}

const rgb = (hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
const hex = (c) => '#' + c.map((x) => ('0' + Math.round(x).toString(16)).slice(-2)).join('');
/** [part] of a in b. */
const mix = (a, b, part) => a.map((x, i) => x * part + b[i] * (1 - part));
const bright = (c) => { const l = c.map((x) => { x /= 255; return x <= 0.03928 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4); }); return 0.2126 * l[0] + 0.7152 * l[1] + 0.0722 * l[2]; };
export const inkOn = (colour) => (bright(rgb(colour)) > 0.3 ? '#0a0a0a' : '#ffffff');

/** Your own colour from its two bars: [hue] in degrees, [shade] 0 (pale), 0.5 (full), 1 (deep). */
export function ownColour(hue, shade) {
  const f = (n) => { const k = (n + hue / 60) % 6; return 255 * (1 - 0.82 * Math.max(0, Math.min(k, 4 - k, 1))); };
  const base = [f(5), f(3), f(1)];
  return hex(shade <= 0.5 ? mix(base, [255, 255, 255], 0.25 + 0.75 * (shade / 0.5)) : mix([0, 0, 0], base, 0.7 * ((shade - 0.5) / 0.5)));
}

export const look = {
  get all() { return state; },
  get columns() { return POSTERS.filter((p) => p[0] === state.posters)[0][2]; },
  get accent() { return state.accent === 'CUSTOM' ? ownColour(state.hue, state.shade) : ACCENTS.filter((a) => a[0] === state.accent)[0][2]; },
  set(change) {
    state = Object.assign({}, state, change);
    try { localStorage.setItem(KEY, JSON.stringify(state)); } catch (e) { /* full */ }
    apply();
  },
};

/** Writes the choices into the page's own colours and letter size. */
export function apply() {
  let light = state.mode === 'LIGHT';
  if (state.mode === 'AUTO') { try { light = window.matchMedia('(prefers-color-scheme: light)').matches; } catch (e) { /* dark */ } }
  const root = document.documentElement, accent = look.accent, white = accent === '#ffffff';
  const seed = white ? rgb(light ? '#85858c' : '#6e6e6e') : rgb(accent);
  const ground = light ? mix(seed, rgb('#f7f7f9'), 0.08) : state.mode === 'DARK' ? mix(seed, rgb('#0b0b10'), 0.07) : [0, 0, 0];
  const mark = white ? (light ? '#111114' : '#ffffff') : light && bright(rgb(accent)) > 0.4 ? hex(mix([0, 0, 0], rgb(accent), 0.35)) : accent;
  root.className = (light ? 'light' : 'dark') + ' text-' + state.text.toLowerCase();
  root.style.fontSize = 20 * SIZES.filter((s) => s[0] === state.text)[0][2] + 'px';
  root.style.setProperty('--bgc', ground.map(Math.round).join(','));
  root.style.setProperty('--accent', mark);
  root.style.setProperty('--onaccent', inkOn(mark));
}
