// Calls to Plundarr and, through it, to Radarr, Sonarr, Prowlarr and Jellyfin.
import { draw } from './ui.js';

export class Fail extends Error { constructor(msg, code, body) { super(msg); this.code = code; this.body = body; } }

/** The readable part of an error answer from any of the servers. */
function problem(body, code, path) {
  const name = { radarr: 'Radarr', sonarr: 'Sonarr', prowlarr: 'Prowlarr', jellyfin: 'Jellyfin' }[path.split('/')[1]] || 'Plundarr';
  if (Array.isArray(body)) { const m = body.map((x) => x && (x.errorMessage || x.message)).filter(Boolean); if (m.length) return m.map((x) => String(x).trim().replace(/[^.!?:]$/, '$&.')).join(' '); }
  if (body && typeof body === 'object') {
    if (body.error) return body.error;
    if (body.errors && !Array.isArray(body.errors)) { const m = Object.values(body.errors).flat(); if (m.length) return m.join(' '); }
    const m = body.message || body.errorMessage || body.title;
    if (m) return m;
  }
  if (code === 403 && typeof body === 'string' && / is already online on /.test(body)) return body;
  return code === 401 ? 'Sign in again.' : code === 403 ? 'Your account isn’t allowed to do that.' : `${name} answered with an error (${code}).`;
}
let lost = () => {};
export const onSignedOut = (fn) => { lost = fn; };

export async function api(method, path, body, o = {}) {
  const ctl = new AbortController(), t = setTimeout(() => ctl.abort(), o.timeout || 30000);
  if (o.signal) o.signal.addEventListener('abort', () => ctl.abort());
  let res, text;
  try {
    res = await fetch(path, { method, signal: ctl.signal, credentials: 'same-origin', headers: body !== undefined && !(body instanceof Blob) ? { 'Content-Type': 'application/json' } : {}, body: body === undefined ? undefined : body instanceof Blob ? body : JSON.stringify(body) });
    text = o.raw ? null : await res.text();
  } catch (e) {
    if (o.signal && o.signal.aborted) throw new Fail('Stopped', -1);
    throw new Fail(ctl.signal.aborted ? 'That took too long.' : 'Plundarr didn’t answer. Check your connection.', 0);
  } finally { clearTimeout(t); }
  if (o.raw && res.ok) return res;
  let out = null;
  if (text) try { out = JSON.parse(text); } catch (e) { out = text; }
  if (!res.ok) {
    if (res.status === 401 && !o.open) lost();
    throw new Fail(problem(out, res.status, path), res.status, out);
  }
  return out;
}
const q = (p) => { if (!p) return ''; const s = new URLSearchParams(); Object.entries(p).forEach(([k, v]) => { if (Array.isArray(v)) v.forEach((x) => s.append(k, x)); else if (v !== undefined && v !== null) s.set(k, v); }); return '?' + s; };
const client = (base) => ({
  get: (p, params, o) => api('GET', base + p + q(params), undefined, o),
  post: (p, body, params, o) => api('POST', base + p + q(params), body, o),
  put: (p, body, params, o) => api('PUT', base + p + q(params), body, o),
  del: (p, params, body, o) => api('DELETE', base + p + q(params), body, o),
  base,
});
export const radarr = client('/radarr/api/v3/'), sonarr = client('/sonarr/api/v3/'), prowlarr = client('/prowlarr/api/v1/'), jf = client('/jellyfin/'), own = client('/plundarr/v1/');
export const arrs = { radarr, sonarr, prowlarr, jellyfin: jf, plundarr: own };
export const NAMES = { radarr: 'Radarr', sonarr: 'Sonarr', prowlarr: 'Prowlarr', jellyfin: 'Jellyfin' };

// ---- answers kept while you move around, asked again when they are old
const kept = new Map();
/** What [server] last answered on [path]. Asks for it when it isn't there or older than [age] ms, and draws again when it arrives. */
export function use(server, path, params, age = 30000) {
  const key = server + '/' + path + q(params);
  let e = kept.get(key);
  if (!e) kept.set(key, e = { at: 0, get: () => arrs[server].get(path, params) });
  if (!e.busy && (e.stale || Date.now() - e.at > (e.error ? 8000 : age))) load(e);
  return e;
}
function load(e) {
  e.stale = false;
  return (e.busy = e.get().then((d) => { e.data = d; e.error = null; }, (x) => { e.error = x; }).then(() => { e.at = Date.now(); e.busy = null; draw(); return e; }));
}
/** Like use(), but waits for the answer. */
export async function need(server, path, params, age = 30000) { const e = use(server, path, params, age); if (e.busy) await e.busy; if (e.error && !e.data) throw e.error; return e.data; }
/** Marks answers that start with [prefix] as old, after a change. */
export async function stale(...prefixes) { const all = []; kept.forEach((e, k) => { if (prefixes.some((p) => k.startsWith(p))) { if (e.busy) e.stale = true; else all.push(load(e)); } }); await Promise.all(all); }
export const forget = () => kept.clear();

/** Starts a job on a server and waits for it to end. */
export async function command(server, body, ms = 60000) {
  const c = await arrs[server].post('command', body), end = Date.now() + ms;
  let s = c;
  while (s && s.id != null && ['completed', 'failed', 'aborted', 'cancelled', 'orphaned'].indexOf(s.status) < 0 && Date.now() < end) {
    await new Promise((r) => setTimeout(r, 700));
    s = await arrs[server].get('command/' + c.id).catch(() => s);
  }
  if (s && s.status === 'failed') throw new Fail(s.exception || s.message || 'The job failed.', 0);
  return s;
}
