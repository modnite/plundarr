// Servers, Jellyfin and a per-install device id, kept in localStorage until you log out.
// Field names and defaults match the Android app's ServerConfig / JellyfinConfig JSON, so QR sync and
// backups carry over as they are.

const KEY = 'plundarr.config';
const DEVICE_KEY = 'plundarr.device';

export const SERVICES = {
  RADARR: { name: 'Radarr', port: 7878, api: 'v3' },
  SONARR: { name: 'Sonarr', port: 8989, api: 'v3' },
  PROWLARR: { name: 'Prowlarr', port: 9696, api: 'v1' },
};

export function normServer(s) {
  if (!s || !SERVICES[s.service] || !s.host) return null;
  return {
    service: s.service,
    host: String(s.host).trim(),
    port: Number(s.port) || SERVICES[s.service].port,
    useHttps: !!s.useHttps,
    apiKey: String(s.apiKey || '').trim(),
    urlBase: String(s.urlBase || ''),
  };
}

export function normJellyfin(j) {
  if (!j || !j.host) return null;
  return {
    host: String(j.host).trim(),
    port: Number(j.port) || 8096,
    useHttps: !!j.useHttps,
    urlBase: String(j.urlBase || ''),
    auth: j.auth === 'USER' ? 'USER' : 'API_KEY',
    token: String(j.token || ''),
    userId: j.userId || null,
    userName: j.userName || null,
    serverName: j.serverName || null,
    playbackEnabled: j.playbackEnabled !== false,
    maxBitrate: j.maxBitrate || null,
    skipBackSec: clampSkip(j.skipBackSec, 10),
    skipForwardSec: clampSkip(j.skipForwardSec, 30),
    // ISO 639-2 code of the audio track to start with; blank = the file's own default. Same field as the phone's.
    audioLanguage: j.audioLanguage == null ? 'eng' : String(j.audioLanguage),
    // Shows only: skip intros, recaps and credits and start the next episode without a countdown (same field as the phone's).
    autoSkip: j.autoSkip === true,
    // Turn on subtitles in subtitleLanguage by themselves (same fields as the phone's).
    autoSubtitles: j.autoSubtitles !== false,
    subtitleLanguage: j.subtitleLanguage ? String(j.subtitleLanguage) : 'eng',
    // Quietly fetch a subtitle matched to the file when none is on (same field as the phone's).
    downloadSubtitles: j.downloadSubtitles !== false,
    // How this TV draws subtitles: the letter height in pixels, and white, yellow or boxed.
    subtitleSize: Number(j.subtitleSize) || 48,
    subtitleStyle: j.subtitleStyle || 'white',
  };
}

function clampSkip(v, d) {
  const n = Number(v);
  return n >= 5 && n <= 30 ? n : d;
}

export function baseUrl(c) {
  const scheme = c.useHttps ? 'https' : 'http';
  const h = c.host.indexOf(':') >= 0 && c.host[0] !== '[' ? '[' + c.host + ']' : c.host;
  const b = String(c.urlBase || '').trim().replace(/^\/+|\/+$/g, '');
  return scheme + '://' + h + ':' + c.port + (b ? '/' + b : '');
}

let state = load();
const listeners = [];

function load() {
  try {
    const raw = JSON.parse(localStorage.getItem(KEY) || 'null');
    if (raw) {
      return {
        servers: (raw.servers || []).map(normServer).filter(Boolean),
        jellyfin: normJellyfin(raw.jellyfin),
      };
    }
  } catch (e) { /* damaged: start over */ }
  return { servers: [], jellyfin: null };
}

function save() {
  localStorage.setItem(KEY, JSON.stringify(state));
  listeners.slice().forEach((f) => f(state));
}

export const store = {
  get servers() { return state.servers; },
  get jellyfin() { return state.jellyfin; },
  server(service) { return state.servers.find((s) => s.service === service) || null; },
  setServers(list) {
    // One per service, last one wins.
    const by = {};
    list.map(normServer).filter(Boolean).forEach((s) => { by[s.service] = s; });
    state.servers = Object.keys(by).map((k) => by[k]);
    save();
  },
  setJellyfin(j) { state.jellyfin = normJellyfin(j); save(); },
  logout() { state = { servers: [], jellyfin: null }; save(); },
  onChange(f) { listeners.push(f); },
};

/**
 * This install's Jellyfin DeviceId. Never copied to or from another device: Jellyfin signs out every
 * other session with the same DeviceId when one signs in.
 */
export function deviceId() {
  let id = localStorage.getItem(DEVICE_KEY);
  if (!id) {
    const b = new Uint8Array(16);
    crypto.getRandomValues(b);
    id = 'plundarr-tizen-' + Array.prototype.map.call(b, (x) => ('0' + x.toString(16)).slice(-2)).join('');
    localStorage.setItem(DEVICE_KEY, id);
  }
  return id;
}
