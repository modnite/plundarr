// First run, Settings, server editing, Copy from another device and Jellyfin sign-in.
import qrcode from 'qrcode-generator';
import { store, SERVICES, baseUrl, normServer } from './store.js';
import { ArrClient } from './arr.js';
import { publicInfo, quickConnectStart, quickConnectFinish, signIn, Jellyfin, APP_VERSION } from './jellyfin.js';
import { tvAddress, newTicket, receiveFromPhone } from './sync.js';
import { focus, preferred } from './nav.js';
import { h, clear, button, dialog, panel, prow, pickPanel, confirmDialog, field, toggle, toast, spinner, icon } from './ui.js';
import { data } from './data.js';
import { page } from './details.js';
import { LANGUAGES, language } from './languages.js';
import { prowlarrPage } from './prowlarr.js';

export function welcome(onDone) {
  const el = h('div', { class: 'welcome scope' },
    h('img', { class: 'logo', src: 'icon.png', alt: '' }),
    h('h1', { text: 'Plundarr' }),
    h('p', { class: 'soft', text: 'Your movies and shows from Radarr, Sonarr and Jellyfin, on this TV.' }),
    h('div', { class: 'buttons center' },
      button('Copy from another device', () => copyFromPhone(onDone), { kind: 'primary', icon: 'copy', autofocus: true }),
      button('Enter by hand', () => editServers(onDone), { icon: 'servers' })),
    h('p', { class: 'soft small', text: 'Copy from another device needs Plundarr set up on an Android phone on the same Wi-Fi.' }));
  return el;
}

function qrImage(text) {
  const qr = qrcode(0, 'M');
  qr.addData(text);
  qr.make();
  const n = qr.getModuleCount();
  const cell = Math.floor(440 / n);
  const c = document.createElement('canvas');
  c.width = c.height = cell * n;
  const g = c.getContext('2d');
  g.fillStyle = '#fff'; g.fillRect(0, 0, c.width, c.height);
  g.fillStyle = '#000';
  for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) if (qr.isDark(y, x)) g.fillRect(x * cell, y * cell, cell, cell);
  // The same text the code shows; handy for tests.
  return h('div', { class: 'qr', dataset: { uri: text } }, c);
}

/** Shows the QR code and waits for the phone. Saves what arrives and calls [onDone]. */
export function copyFromPhone(onDone) {
  let cancelled = false;
  dialog('Copy from another device', (close) => {
    const body = h('div', { class: 'qrbody' });
    const status = h('p', { class: 'soft center' });
    const side = h('div', { class: 'qrside' },
      h('ol', { class: 'steps' },
        h('li', { text: 'Open Plundarr on your phone.' }),
        h('li', { text: 'Go to Settings > Copy and back up, then Send.' }),
        h('li', { text: 'Point the phone at this code.' })),
      h('p', { class: 'soft small', text: 'The phone and the TV need to be on the same network. Your keys go straight from the phone to the TV.' }),
      status,
      h('div', { class: 'actions' }, button('Cancel', close, { autofocus: true })));
    body.appendChild(spinner());
    tvAddress().then((ip) => {
      if (cancelled) return;
      clear(body);
      if (!ip) {
        body.appendChild(h('div', {}, h('p', { text: "This TV isn't on a local network. Connect it to Wi-Fi or Ethernet and try again." }),
          h('div', { class: 'actions left' }, button('Close', close, { autofocus: true }))));
        focus(preferred(body.closest('.scope')));
        return;
      }
      const ticket = newTicket(ip);
      body.appendChild(qrImage(ticket.uri));
      body.appendChild(side);
      status.textContent = 'Waiting for your phone…';
      focus(preferred(body.closest('.scope')));
      receiveFromPhone(ticket, (s) => { status.textContent = s; }, () => cancelled).then((got) => {
        if (!got || cancelled) return;
        if (!got.servers.length && !got.jellyfin) { status.textContent = 'The phone had no servers set up.'; return; }
        if (got.servers.length) store.setServers(got.servers);
        if (got.jellyfin) store.setJellyfin(got.jellyfin);
        const what = got.servers.map((s) => SERVICES[s.service].name);
        if (got.jellyfin) what.push(got.jellyfin.token ? 'Jellyfin' : "Jellyfin's address (sign in under Settings)");
        cancelled = true;
        close();
        toast('Copied ' + what.join(', ') + ' from your phone.');
        onDone();
      }, (e) => { status.textContent = 'Something went wrong: ' + e.message; });
    });
    return body;
  }, { wide: true, onClose: () => { cancelled = true; } });
}

/** Address, port, HTTPS, key and URL base: all three on first run, or just [only] from Settings. */
export function editServers(onDone, only) {
  page('form', (el, close) => {
    const wrap = h('div', { class: 'formwrap' });
    el.appendChild(h('div', { class: 'dscroll', dataset: { marginY: '160' } }, wrap));
    wrap.appendChild(h('h1', { text: only ? SERVICES[only].name : 'Servers' }));
    wrap.appendChild(h('p', { class: 'soft', text: only ? 'The API key is under Settings > General in ' + SERVICES[only].name + '.' : 'Fill in the ones you use. The API key is under Settings > General in each app.' }));
    const forms = {};
    (only ? [only] : Object.keys(SERVICES)).forEach((svc) => {
      const cur = store.server(svc) || {};
      const f = {
        host: field('Address or IP', cur.host || '', { placeholder: 'e.g. 192.168.1.20 or media.example.com' }),
        port: field('Port', cur.port || SERVICES[svc].port, { type: 'number', cls: 'short' }),
        https: toggle('HTTPS', !!cur.useHttps),
        key: field('API key', cur.apiKey || '', { cls: 'long' }),
        base: field('URL base', cur.urlBase || '', { placeholder: 'usually empty', cls: 'short' }),
      };
      forms[svc] = f;
      wrap.appendChild(h('div', { class: 'fbox' },
        only ? null : h('h3', { text: SERVICES[svc].name + (svc === 'PROWLARR' ? ' (optional)' : '') }),
        h('div', { class: 'frow' }, f.host, f.port, f.https),
        h('div', { class: 'frow' }, f.key, f.base)));
    });
    const status = h('p', { class: 'soft' });
    const save = button('Test and save', () => {
      const list = Object.keys(forms).map((svc) => {
        const f = forms[svc];
        if (!f.host.value.trim()) return null;
        return normServer({ service: svc, host: f.host.value.replace(/^https?:\/\//, '').replace(/\/.*$/, ''), port: f.port.value, useHttps: f.https.value || /^https:/.test(f.host.value), apiKey: f.key.value, urlBase: f.base.value });
      }).filter(Boolean);
      if (only && !list.length) { status.textContent = 'Fill in the address.'; return; }
      if (!only && !list.some((s) => s.service !== 'PROWLARR')) { status.textContent = 'Fill in Radarr or Sonarr (or both).'; return; }
      status.textContent = 'Checking…';
      Promise.all(list.map((s) => new ArrClient(s).call('GET', 'system/status').then(() => null, (e) => SERVICES[s.service].name + ' at ' + baseUrl(s) + ': ' + e.message))).then((errs) => {
        errs = errs.filter(Boolean);
        if (errs.length) { status.textContent = errs.join('  '); return; }
        store.setServers(only ? store.servers.concat(list) : list);
        close();
        toast('Saved.');
        onDone();
      });
    }, { kind: 'primary', icon: 'check' });
    // Radarr or Sonarr has to stay, so the last of the two can be changed but not removed.
    const others = store.servers.filter((s) => s.service !== only);
    const canRemove = only && store.server(only) && others.some((s) => s.service !== 'PROWLARR');
    wrap.appendChild(h('div', { class: 'actions left' }, save, button('Cancel', close),
      canRemove ? button('Remove', () => confirmDialog('Remove ' + SERVICES[only].name + '?', 'This TV forgets its address and key. Nothing changes on the server.', 'Remove', () => { store.setServers(others); close(); onDone(); })) : null));
    wrap.appendChild(status);
  });
}

/** Jellyfin: Quick Connect (code shown on the TV), password, or an API key. */
export function jellyfinSetup(onDone) {
  page('form', (el, close) => {
    const cur = store.jellyfin || {};
    const wrap = h('div', { class: 'formwrap' });
    el.appendChild(h('div', { class: 'dscroll', dataset: { marginY: '160' } }, wrap));
    wrap.appendChild(h('h1', { text: 'Jellyfin' }));
    wrap.appendChild(h('p', { class: 'soft', text: 'Sign in to watch your movies and shows right here on the TV.' }));
    const host = field('Address or IP', cur.host || '');
    const port = field('Port', cur.port || 8096, { type: 'number', cls: 'short' });
    const https = toggle('HTTPS', !!cur.useHttps);
    const base = field('URL base', cur.urlBase || '', { cls: 'short' });
    wrap.appendChild(h('div', { class: 'fbox' }, h('div', { class: 'frow' }, host, port, https, base)));
    const status = h('p', { class: 'soft' });
    const cfg = () => ({
      host: host.value.replace(/^https?:\/\//, '').replace(/\/.*$/, '').trim(),
      port: Number(port.value) || 8096, useHttps: https.value || /^https:/.test(host.value), urlBase: base.value,
      playbackEnabled: cur.playbackEnabled !== false, maxBitrate: cur.maxBitrate, skipBackSec: cur.skipBackSec, skipForwardSec: cur.skipForwardSec, audioLanguage: cur.audioLanguage, autoSubtitles: cur.autoSubtitles, subtitleLanguage: cur.subtitleLanguage, downloadSubtitles: cur.downloadSubtitles, autoSkip: cur.autoSkip,
    });
    const done = (signed) => {
      store.setJellyfin(signed);
      close();
      toast('Signed in to Jellyfin' + (signed.userName ? ' as ' + signed.userName : '') + '.');
      onDone();
    };
    let qcCancelled = false;
    el._onClose = () => { qcCancelled = true; };
    const qc = button('Sign in with a code', () => {
      const c = cfg();
      if (!c.host) { status.textContent = 'Fill in the address first.'; return; }
      status.textContent = 'Asking Jellyfin for a code…';
      publicInfo(c).then((pi) => {
        c.serverName = pi && pi.ServerName;
        return quickConnectStart(c);
      }).then((r) => {
        clear(status).appendChild(h('span', null, 'On your phone or computer, open Jellyfin, go to your profile, choose Quick Connect and enter ', h('b', { class: 'code', text: r.code })));
        return quickConnectFinish(c, r.secret, 5 * 60000, () => qcCancelled);
      }).then((signed) => {
        if (signed) done(signed);
        else if (!qcCancelled) status.textContent = 'The code ran out. Try again.';
      }, (e) => { status.textContent = e.message; });
    }, { kind: 'primary', autofocus: true });
    const pw = button('Sign in with a password', () => {
      const c = cfg();
      if (!c.host) { status.textContent = 'Fill in the address first.'; return; }
      dialog('Jellyfin password', (closeD) => {
        const user = field('User name', cur.userName || '');
        const pass = field('Password', '', { type: 'password' });
        const msg = h('p', { class: 'soft' });
        return h('div', { class: 'stack' }, user, pass, msg, h('div', { class: 'actions' },
          button('Sign in', () => {
            msg.textContent = 'Signing in…';
            signIn(c, user.value.trim(), pass.value).then((signed) => { closeD(); done(signed); }, (e) => { msg.textContent = e.status === 401 ? 'Wrong user name or password.' : e.message; });
          }, { kind: 'primary' }),
          button('Cancel', closeD)));
      });
    });
    const key = button('Use an API key', () => {
      const c = cfg();
      if (!c.host) { status.textContent = 'Fill in the address first.'; return; }
      dialog('Jellyfin API key', (closeD) => {
        const k = field('API key (Dashboard > API Keys)', '', { cls: 'long' });
        const msg = h('p', { class: 'soft' });
        return h('div', { class: 'stack' }, k, msg, h('div', { class: 'actions' },
          button('Save', () => {
            const signed = Object.assign({}, c, { auth: 'API_KEY', token: k.value.trim(), userId: null, userName: null });
            new Jellyfin(signed).check().then(() => { closeD(); done(signed); }, (e) => { msg.textContent = e.message; });
          }, { kind: 'primary' }),
          button('Cancel', closeD)));
      });
    });
    wrap.appendChild(h('div', { class: 'actions left' }, qc, pw, key, button('Cancel', close)));
    wrap.appendChild(status);
  });
}

const RATES = [null, 40000000, 20000000, 10000000, 4000000];
const rateName = (r) => (r ? r / 1e6 + ' Mbps' : 'Original');
let prowlarrLine = '';   // "14 indexers · 1 failing", once Prowlarr has answered

/**
 * Settings: the list on the left, what the row in focus holds on the right. [state] keeps the open page
 * between redraws; [onChanged] runs after a change that the rest of the app should follow.
 */
export function settingsPage(state, onChanged) {
  const el = h('div', { class: 'settings' });
  const list = h('div', { class: 'sleft', dataset: { group: 'menu' } });
  const pane = h('div', { class: 'spane', dataset: { marginY: '110', group: 'menu' } });
  const j = store.jellyfin, signedIn = !!(j && j.token);
  const setJf = (change) => { store.setJellyfin(Object.assign({}, store.jellyfin, change)); onChanged(); };
  const serverRow = (glyph, cls, title, sub, onClick) => {
    const r = prow(title, onClick, { sub, go: true });
    r.classList.add('server');
    r.insertBefore(h('span', { class: 'tile ' + cls }, icon(glyph)), r.firstChild);
    pane.appendChild(r);
    return r;
  };
  const arr = (svc, what, glyph, error) => serverRow(glyph, '', SERVICES[svc].name,
    what + ' · ' + (!store.server(svc) ? 'Not set up' : error ? "Can't connect" : 'Connected'), () => editServers(onChanged, svc));
  const servers = () => {
    arr('RADARR', 'Movies', 'film', data.movieError);
    arr('SONARR', 'Shows', 'tv', data.showError);
    serverRow('screen', 'jf', 'Jellyfin', signedIn ? 'Signed in · Change server or sign out' : j ? 'Not signed in · ' + j.host : 'Not set up', () => {
      if (!signedIn) { jellyfinSetup(onChanged); return; }
      panel('Jellyfin', (box, p) => {
        box.appendChild(h('p', { class: 'pnote', text: 'Signed in' + (j.userName ? ' as ' + j.userName : '') + ' · ' + j.host }));
        box.appendChild(prow('Change server', () => { p.close(); jellyfinSetup(onChanged); }, { icon: 'servers' }));
        box.appendChild(prow('Sign out of Jellyfin', () => { p.close(); confirmDialog('Sign out of Jellyfin?', 'Movies and shows stay; playing them here needs a new sign-in.', 'Sign out', () => {
          new Jellyfin(j).signOut();
          setJf({ token: '', userId: null, userName: null });
        }); }, { icon: 'logout', last: true }));
      });
    });
    const cfg = store.server('PROWLARR');
    const row = serverRow('indexers', 'pw', 'Prowlarr', cfg ? prowlarrLine || 'Indexers' : 'Not set up', () => (cfg ? prowlarrPage(() => editServers(onChanged, 'PROWLARR')) : editServers(onChanged, 'PROWLARR')));
    row.classList.add('last');
    if (cfg) indexerLine(cfg).then((t) => { prowlarrLine = t; const l = row.querySelector('.psubl'); if (l) l.textContent = t; });
  };
  const playback = () => {
    if (!signedIn) { pane.appendChild(h('p', { class: 'pnote', text: 'Sign in to Jellyfin under Servers to play movies and shows here.' })); return; }
    const sub = language(j.subtitleLanguage) || language('eng'), audio = language(j.audioLanguage);
    const langs = LANGUAGES.map((l) => [l.code, l.name]);
    const row = (label, onClick, o) => pane.appendChild(prow(label, onClick, o));
    row('Quality', () => pickPanel('Quality', RATES.map((x) => [x, rateName(x)]), j.maxBitrate || null, (v) => setJf({ maxBitrate: v })), { value: rateName(j.maxBitrate) });
    row('Audio', () => pickPanel('Audio', [['', 'As in the file']].concat(langs), audio ? audio.code : '', (v) => setJf({ audioLanguage: v }), 'Used when a video has it. Commentary tracks are skipped.'), { value: audio ? audio.name : 'As in the file' });
    row('Subtitles', () => pickPanel('Subtitles', [['', 'Off']].concat(langs), j.autoSubtitles ? sub.code : '', (v) => setJf(v ? { autoSubtitles: true, subtitleLanguage: v } : { autoSubtitles: false }),
      'Turned on when a video has them. When off, lines spoken in another language are still subtitled.'), { value: j.autoSubtitles ? sub.name : 'Off' });
    row('Download missing subtitles', () => setJf({ downloadSubtitles: !j.downloadSubtitles }), { on: j.downloadSubtitles });
    row('Auto skip', () => setJf({ autoSkip: !j.autoSkip }), { on: j.autoSkip });
    const secs = (label, key, all) => { const now = store.jellyfin[key]; row(label, () => pickPanel(label, (all.indexOf(now) < 0 ? all.concat(now) : all).sort((a, b) => a - b).map((n) => [n, n + ' seconds']), now, (v) => setJf({ [key]: v })), { value: now + ' seconds' }); };
    secs('Skip back', 'skipBackSec', [5, 10, 15, 20, 30]);
    secs('Skip forward', 'skipForwardSec', [10, 15, 30, 45, 60, 90]);
    // An API key belongs to nobody: say whose watched list and resume points to use.
    if (j.auth === 'API_KEY') row('Watch as', () => new Jellyfin(j).get('Users').then((l) => pickPanel('Watch as', (l || []).map((u) => [u.Id, u.Name]), store.jellyfin.userId, (v) => setJf({ userId: v, userName: (l.find((u) => u.Id === v) || {}).Name || null })), (e) => toast(e.message)), { value: j.userName || 'The first administrator' });
    row('Play on this TV', () => setJf({ playbackEnabled: !j.playbackEnabled }), { on: j.playbackEnabled });
  };
  const note = (text) => { pane.appendChild(h('p', { text })); };

  const pages = [
    ['Servers', servers],
    ['Playback', playback],
    ['Copy between devices', () => note('Shows a code to scan with Plundarr on your phone. Its servers and Jellyfin sign-in are copied to this TV.'), () => copyFromPhone(onChanged)],
    ['Log out', () => note('Removes every server and sign-in from this TV.'), () => confirmDialog('Log out?', 'This removes every server, key and sign-in from this TV.', 'Log out', () => {
      if (signedIn) new Jellyfin(j).signOut();
      store.logout();
    })],
  ];
  const open = (i) => {
    state.page = i;
    Array.prototype.forEach.call(list.children, (r, n) => { r.classList.toggle('selected', n === i); });
    clear(pane); pane.scrollTop = 0;
    pane.appendChild(h('h2', { text: pages[i][0] }));
    pages[i][1]();
    const first = pane.querySelector('.f'); if (first) first.classList.add('selected');
  };
  pages.forEach(([title, , onClick], i) => {
    const r = h('div', { class: 'srow f', tabindex: '-1' }, h('span', { text: title }));
    r.addEventListener('focus', () => { if (state.page !== i) open(i); });
    r.addEventListener('click', () => { if (onClick) onClick(); else { const f = pane.querySelector('.f'); if (f) focus(f); } });
    list.appendChild(r);
  });
  el.appendChild(list); el.appendChild(pane);
  el.appendChild(h('div', { class: 'sversion', text: 'Version ' + APP_VERSION }));
  open(state.page || 0);
  return el;
}

/** "14 indexers · 1 failing" */
function indexerLine(cfg) {
  const c = new ArrClient(cfg);
  return Promise.all([c.call('GET', 'indexer'), c.call('GET', 'indexerstatus').catch(() => [])]).then(([list, status]) => {
    const bad = (status || []).filter((s) => s.disabledTill && Date.parse(s.disabledTill) > Date.now()).length;
    return (list || []).length + ' indexers' + (bad ? ' · ' + bad + ' failing' : '');
  }, () => "Can't connect");
}
