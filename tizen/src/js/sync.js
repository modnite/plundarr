// "Copy from another device" for Samsung TVs.
//
// A Samsung TV app can't accept connections, so this runs the other way round from the Android TV
// version: the TV shows a QR code with a one-time 256-bit key, a session id and its own address. The
// phone scans it and opens a short-lived listener on port 47870 that serves the same contents a backup
// holds, sealed with that key (AES-256-GCM, AAD "plundarr-sync-1", iv + ciphertext + tag, base64).
// The TV looks for that listener on its own /24 network, opens what it gets with the key, and replies
// through the same listener (sealed with AAD "plundarr-sync-1-reply"): "OK", or "QC:<code>" when the
// phone should approve a Jellyfin Quick Connect sign-in for the TV. Nothing leaves the local network,
// and anything not sealed with the key on the TV's screen is ignored.

import { gcm } from '@noble/ciphers/aes';
import { request, HttpError } from './http.js';
import { normServer, normJellyfin } from './store.js';
import { quickConnectStart, quickConnectFinish } from './jellyfin.js';

export const SYNC_PORT = 47870;
const AAD = utf8('plundarr-sync-1');
const REPLY_AAD = utf8('plundarr-sync-1-reply');

function utf8(s) { return new TextEncoder().encode(s); }

function b64url(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
  return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function b64(bytes) {
  let s = '';
  for (let i = 0; i < bytes.length; i++) s += String.fromCharCode(bytes[i]);
  return btoa(s);
}

function unb64(text) {
  const s = atob(text.trim().replace(/-/g, '+').replace(/_/g, '/'));
  const out = new Uint8Array(s.length);
  for (let i = 0; i < s.length; i++) out[i] = s.charCodeAt(i);
  return out;
}

function random(n) { const b = new Uint8Array(n); crypto.getRandomValues(b); return b; }

export function open(key, sealed, aad) {
  if (sealed.length < 12 + 16) throw new Error('short');
  return gcm(key, sealed.subarray(0, 12), aad).decrypt(sealed.subarray(12));
}

export function seal(key, plain, aad) {
  const iv = random(12);
  const ct = gcm(key, iv, aad).encrypt(plain);
  const out = new Uint8Array(12 + ct.length);
  out.set(iv, 0); out.set(ct, 12);
  return out;
}

/** This TV's IPv4 address on the local network, or null. */
export function tvAddress() {
  const fromUrl = /[?&]ip=([\d.]+)/.exec(location.search);
  if (fromUrl) return Promise.resolve(fromUrl[1]);
  try {
    if (window.webapis && webapis.network && webapis.network.getIp) {
      const ip = webapis.network.getIp();
      if (ip && /^\d+\.\d+\.\d+\.\d+$/.test(ip)) return Promise.resolve(ip);
    }
  } catch (e) { /* fall through */ }
  return new Promise((resolve) => {
    try {
      if (!window.tizen || !tizen.systeminfo) return resolve(null);
      const tryProp = (prop, next) => tizen.systeminfo.getPropertyValue(prop,
        (v) => (v && v.ipAddress && v.ipAddress !== '0.0.0.0' ? resolve(v.ipAddress) : next()), next);
      tryProp('ETHERNET_NETWORK', () => tryProp('WIFI_NETWORK', () => resolve(null)));
    } catch (e) { resolve(null); }
  });
}

export function newTicket(ip) {
  const key = random(32);
  const sid = b64url(random(12));
  return {
    key, sid, ip,
    uri: 'plundarr://sync?v=2&s=' + sid + '&k=' + b64url(key) + '&t=' + ip,
  };
}

/**
 * Looks for the phone on this TV's /24 until it answers with something sealed with the ticket's key,
 * or [isCancelled] says stop. Resolves { host, contents }.
 */
export async function findPhone(ticket, isCancelled) {
  const prefix = ticket.ip.split('.').slice(0, 3).join('.') + '.';
  const own = Number(ticket.ip.split('.')[3]);
  const hosts = [];
  // Nearby addresses first: phones usually sit close to the TV in a home router's range.
  for (let d = 1; d < 255; d++) {
    if (own - d >= 1) hosts.push(own - d);
    if (own + d <= 254) hosts.push(own + d);
  }
  const loopback = ticket.ip.indexOf('127.') === 0;
  for (;;) {
    if (isCancelled()) return null;
    const found = await sweep(loopback ? [1] : hosts, prefix, ticket, isCancelled);
    if (found) return found;
  }
}

function sweep(hosts, prefix, ticket, isCancelled) {
  return new Promise((resolve) => {
    let next = 0, running = 0, done = false;
    const PARALLEL = 48;
    const pump = () => {
      if (done) return;
      if (isCancelled()) { done = true; resolve(null); return; }
      while (running < PARALLEL && next < hosts.length) {
        const host = prefix + hosts[next++];
        running++;
        request('GET', 'http://' + host + ':' + SYNC_PORT + '/sync/' + ticket.sid, { timeout: 1500 })
          .then((res) => {
            if (done || res.status !== 200) return;
            try {
              const plain = open(ticket.key, unb64(res.text), AAD);
              done = true;
              resolve({ host, contents: parseContents(new TextDecoder().decode(plain)) });
            } catch (e) { /* not ours */ }
          })
          .catch(() => null)
          .then(() => { running--; if (!done && running === 0 && next >= hosts.length) { done = true; resolve(null); } else pump(); });
      }
    };
    pump();
  });
}

function parseContents(text) {
  const p = JSON.parse(text);
  const list = Array.isArray(p) ? p : (p.servers || []);
  return {
    servers: list.map(normServer).filter(Boolean),
    jellyfin: p.jellyfin ? Object.assign({}, p.jellyfin) : null,
    settings: p.settings || null,
  };
}

async function reply(host, ticket, text) {
  const body = b64(seal(ticket.key, utf8(text), REPLY_AAD));
  const res = await request('POST', 'http://' + host + ':' + SYNC_PORT + '/sync/' + ticket.sid + '/reply', {
    headers: { 'Content-Type': 'text/plain' }, body, timeout: 30000,
  });
  if (res.status !== 200) throw new HttpError(res.status, 'The phone did not accept the reply.');
  return res.text;
}

/**
 * The whole TV side. [onStatus] gets short progress lines. Resolves { servers, jellyfin } ready to save,
 * where jellyfin has this TV's own sign-in if the phone approved Quick Connect, else just the address.
 */
export async function receiveFromPhone(ticket, onStatus, isCancelled) {
  const found = await findPhone(ticket, isCancelled);
  if (!found) return null;
  onStatus('Found your phone. Setting up…');
  const c = found.contents;
  let jellyfin = c.jellyfin ? normJellyfin(c.jellyfin) : null;
  let qc = null;
  if (jellyfin && jellyfin.auth === 'USER' && jellyfin.token) {
    // The phone's own sign-in isn't reused: the TV asks for its own and the phone approves it.
    jellyfin = Object.assign({}, jellyfin, { token: '' });
    try { qc = await quickConnectStart(jellyfin); } catch (e) { qc = null; }
  }
  try {
    await reply(found.host, ticket, qc ? 'QC:' + qc.code : 'OK');
  } catch (e) { /* the copy itself already worked */ }
  if (qc) {
    onStatus('Signing in to Jellyfin…');
    const signed = await quickConnectFinish(jellyfin, qc.secret, 60000, isCancelled);
    if (signed) jellyfin = signed;
  }
  return { servers: c.servers, jellyfin };
}
