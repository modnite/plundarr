// What the screens share: the server clients, both libraries and the Jellyfin matches.
import { store } from './store.js';
import { ArrClient } from './arr.js';
import { Jellyfin } from './jellyfin.js';

export const data = {
  clients: {},
  movies: null, shows: null,           // arrays once loaded
  movieError: null, showError: null,
  jf: null,                            // Jellyfin client when signed in and playback is on
  matches: null,
  version: 0,                          // bumps whenever something above changes
};

const listeners = [];
export function onData(f) { listeners.push(f); }
function changed() { data.version++; listeners.slice().forEach((f) => f()); }

export function rebuildClients() {
  data.clients = {};
  store.servers.forEach((s) => { if (s.service !== 'PROWLARR') data.clients[s.service] = new ArrClient(s); });
  const j = store.jellyfin;
  data.jf = j && j.token && j.playbackEnabled ? new Jellyfin(j) : null;
  data.movies = data.shows = data.matches = null;
  data.movieError = data.showError = null;
}

export function reloadLibrary(service) {
  const c = data.clients[service];
  if (!c) return Promise.resolve();
  return c.library().then((list) => {
    if (service === 'RADARR') { data.movies = list; data.movieError = null; } else { data.shows = list; data.showError = null; }
    changed();
  }, (e) => {
    if (service === 'RADARR') { data.movies = data.movies || []; data.movieError = e.message; } else { data.shows = data.shows || []; data.showError = e.message; }
    changed();
  });
}

export function reloadMatches() {
  if (!data.jf) { data.matches = null; changed(); return Promise.resolve(); }
  const jf = data.jf;
  return jf.matches().then((m) => { if (data.jf === jf) { data.matches = m; changed(); } }, () => null);
}

export function loadAll() {
  rebuildClients();
  changed();
  return Promise.all([reloadLibrary('RADARR'), reloadLibrary('SONARR'), reloadMatches()]);
}

export function jfFor(item) {
  return data.matches && item && item.inLibrary ? data.matches.forItem(item) : null;
}

export function allTitles() {
  return (data.movies || []).concat(data.shows || []);
}
