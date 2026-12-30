// Signing in with a Jellyfin account, by password or Quick Connect. A server without an owner goes to first-time setup instead.
import { hangUp } from './sync.js';
import { draw, esc } from './ui.js';
import { own } from './api.js';
import { phone, upright, turned, big, inp, prose, t } from './kit.js';
import { S } from './data.js';

/** The first pages: words on the left over a quiet picture. */
export const hero = (sub, body) => (phone() ? `<div class="herop"><span class="pic" aria-hidden="true"></span><div class="w">${t('Plundarr', upright() ? 44 : 40, 400, 'var(--fg)', 'display: block; letter-spacing: -1px; line-height: 1.2')}<p style="margin: 4px 0 0; font-size: 16px; line-height: 1.4; color: var(--lt)">${esc(sub)}</p></div><div class="f">${body}</div></div>` : `<div class="hero0"><div>${t('Plundarr', 56, 400, 'var(--fg)', 'display: block; letter-spacing: -1.5px; line-height: 1.2')}<p style="margin: 6px 0 24px; font-size: 16.5px; line-height: 1.45; color: var(--lt)">${esc(sub)}</p>${body}</div></div>`);
export const wrong = (s) => (s ? `<p role="alert" style="margin: 14px 0 0; font-size: 16px; line-height: 1.45; font-weight: 500; color: var(--bad)">${esc(s)}</p>` : '');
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
  const full = (g, s, o) => big(g, s, { ...o, x: phone() && turned() && !st.quick ? 'flex: 1 1 auto; min-width: max-content' : 'width: 100%; margin-top: 12px' }), side = phone() && turned();
  if (st.quick) return hero('In a Jellyfin or Plundarr app where you are signed in, open Quick Connect and type this code.', `<div style="padding: 4px 0 14px; font-size: 52px; font-weight: 500; letter-spacing: 0.12em">${esc(st.quick.code)}</div>${prose('Waiting for the code', 16, 'var(--mut)')}${full('keyb', 'Use a password', { f: () => { st.quick = null; } })}`);
  return hero('Sign in with your Jellyfin name and password.', `${inp('Username', st.user, (v) => { st.user = v; }, { auto: 'username', enter: send })}<div style="height: 14px"></div>${inp('Password', st.pass, (v) => { st.pass = v; }, { pw: 1, auto: 'current-password', enter: send })}${wrong(st.err)}<div style="height: ${side ? 14 : 8}px"></div>${side ? '<div style="display: flex; gap: 10px">' : ''}${full(phone() ? 'check' : 'people', 'Sign in', { on: 1, f: send })}${full(phone() ? 'people' : 'phone', side ? 'Quick Connect' : 'Use Quick Connect', { f: quick })}${side ? '</div>' : ''}`);
}
