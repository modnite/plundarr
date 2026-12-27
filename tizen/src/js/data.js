// What the screens share: the server clients, both libraries and the Jellyfin matches.
import { store } from './store.js';
import { ArrClient } from './arr.js';
import { Jellyfin } from './jellyfin.js';

export const data = {
  clients: {},
  movies: null, shows: null,           // arrays once loaded
  movieError: null, showError: null,
  collections: null,                   // Radarr collections by TMDb id (names, posters, all their movies)
  jf: null,                            // Jellyfin client when signed in and playback is on
  matches: null,
  matchesError: null,                  // why "Continue watching" is missing, while Jellyfin hasn't answered
  version: 0,                          // bumps whenever something above changes
};

const listeners = [];
export function onData(f) { listeners.push(f); }
export function offData(f) { const i = listeners.indexOf(f); if (i >= 0) listeners.splice(i, 1); }
function changed() { data.version++; listeners.slice().forEach((f) => f()); }

export function rebuildClients() {
  data.clients = {};
  store.servers.forEach((s) => { if (s.service !== 'PROWLARR') data.clients[s.service] = new ArrClient(s); });
  const j = store.jellyfin;
  data.jf = j && j.token && j.playbackEnabled ? new Jellyfin(j) : null;
  data.movies = data.shows = data.matches = data.collections = null;
  data.movieError = data.showError = data.matchesError = null;
}

const again = {};

export function reloadLibrary(service) {
  const c = data.clients[service];
  if (!c) return Promise.resolve();
  // Movies come with Radarr's collections, so the library can show them grouped from its first draw.
  const cols = service === 'RADARR' && c.collections ? c.collections().catch(() => null) : Promise.resolve(null);
  return Promise.all([c.library(), cols]).then((res) => {
    const list = res[0];
    if (service === 'RADARR') {
      data.movies = list; data.movieError = null;
      if (res[1]) { const map = {}; res[1].forEach((x) => { map[x.tmdbId] = x; }); data.collections = map; }
    } else { data.shows = list; data.showError = null; }
    changed();
  }, (e) => {
    if (service === 'RADARR') { data.movies = data.movies || []; data.movieError = e.message; } else { data.shows = data.shows || []; data.showError = e.message; }
    changed();
    // Nothing to show and no answer at all: ask again by itself, so the page comes back when the connection does.
    clearTimeout(again[service]);
    if (/\b[45]\d\d\b/.test(e.message)) return;
    again[service] = setTimeout(() => { if (data.clients[service] === c && !((service === 'RADARR' ? data.movies : data.shows) || []).length) reloadLibrary(service); }, 20000);
  });
}

export function reloadMatches() {
  if (!data.jf) { data.matches = null; changed(); return Promise.resolve(); }
  const jf = data.jf;
  return jf.matches().then((m) => { if (data.jf === jf) { data.matches = m; data.matchesError = null; changed(); } }, () => {
    // The last answer stays up; without one, the library says why the row isn't there.
    if (data.jf !== jf || data.matches) return;
    setTimeout(() => { if (data.jf === jf && !data.matches) reloadMatches(); }, 60000);
    if (data.matchesError) return;
    data.matchesError = "Can't reach Jellyfin, so Continue watching isn't showing. Trying again every minute."; changed();
  });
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
