// Signing in with a Jellyfin account, by password or Quick Connect. A server without an owner goes to first-time setup instead.
import { hangUp } from './sync.js';
import { draw, esc } from './ui.js';
import { own } from './api.js';
import { flex, t, inp, primary, outl, linkb, h1, loading } from './kit.js';
import { S } from './data.js';

export const logo = (s) => `<img src="/icon.png" alt="" width="${s}" height="${s}" style="border-radius: ${Math.round(s * 0.24)}px; display: block; flex-shrink: 0">`;
const st = { on: false, user: '', pass: '', err: '', quick: null, setup: null };
let wizard = null;

/** Shows the sign-in page, or setup when [state] says there is no owner yet. */
export function signIn(message, state = {}) {
  hangUp();
  Object.assign(st, { on: true, err: message || (state.error ? sentence(state.error) : ''), pass: '', quick: null });
  if (state.needsSetup) startSetup();
}
const sentence = (s) => s[0].toUpperCase() + s.slice(1) + (/[.!?]$/.test(s) ? '' : '.');
export async function startSetup() { const m = await import('./setup.js'); wizard = m; m.begin(); draw(); }
export function done() { st.on = false; wizard = null; st.quick = null; }

async function signedIn(me) {
  S.me = me; done();
  const { enter } = await import('./main.js');
  await enter();
}
async function send() {
  st.err = '';
  try { await signedIn(await own.post('login', { username: st.user.trim(), password: st.pass }, null, { open: true })); } catch (e) { st.err = e.message; st.pass = ''; draw(); }
}
async function quick() {
  st.err = '';
  let q;
  try { q = await own.post('quickconnect', {}, null, { open: true }); } catch (e) { st.err = e.message; draw(); return; }
  st.quick = q; draw();
  (async () => {
    while (st.quick === q) {
      await new Promise((r) => setTimeout(r, 2500));
      if (st.quick !== q) return;
      try { const r = await own.post('quickconnect/' + q.id, {}, null, { open: true }); if (!r.waiting && st.quick === q) { await signedIn(r); return; } } catch (e) { if (e.code) { st.quick = null; st.err = e.message; draw(); } }
    }
  })();
}

/** The sign-in or setup page while nobody is signed in, or null. */
export function gate() {
  if (wizard) return wizard.view();
  if (!st.on) return null;
  const shell = (inner) => `<div style="min-height: 100vh; display: flex; flex-direction: column; align-items: center; justify-content: center"><div style="width: 380px; display: flex; flex-direction: column; gap: 18px"><div style="${flex} flex-direction: column; gap: 18px; margin-bottom: 10px">${logo(104)}${h1('Plundarr', 34)}</div>${inner}</div></div>`;
  const err = st.err ? `<p role="alert" style="margin: 0; text-align: center; font-size: 14px; line-height: 21px; font-weight: 600; color: var(--acc)">${esc(st.err)}</p>` : '';
  if (st.quick) return shell(`<p style="margin: 0; text-align: center; font-size: 15px; line-height: 23px; color: var(--sub)">In a Jellyfin or Plundarr app where you are signed in, open Quick Connect and type this code.</p><div style="padding: 18px 0; border-radius: 16px; background: var(--soft); text-align: center; font-size: 40px; font-weight: 700; letter-spacing: 0.12em">${esc(st.quick.code)}</div>${loading('Waiting for the code').replace('padding: 40px 0', 'padding: 4px 0')}${outl('', 'Use a password', { s: 52, f: () => { st.quick = null; } })}`);
  return shell(`${inp('Username', st.user, (v) => { st.user = v; }, { auto: 'username', enter: send })}${inp('Password', st.pass, (v) => { st.pass = v; }, { pw: 1, auto: 'current-password', enter: send })}${err}${primary('', 'Sign in', { s: 52, f: send })}${outl('', 'Use Quick Connect', { s: 52, f: quick })}<p style="margin: 4px 0 0; text-align: center; font-size: 14px; line-height: 21px; color: var(--mut)">You stay signed in on this browser until you log out.</p>`);
}
