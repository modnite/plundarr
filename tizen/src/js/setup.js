// First start, Settings, editing a server, copying from the phone, and signing in to Jellyfin.
import qrcode from 'qrcode-generator';
import { store, SERVICES, baseUrl, normServer } from './store.js';
import { ArrClient, sizedImageUrl } from './arr.js';
import { publicInfo, quickConnectStart, quickConnectFinish, signIn, Jellyfin, APP_VERSION } from './jellyfin.js';
import { tvAddress, newTicket, receiveFromPhone } from './sync.js';
import { focus, preferred } from './nav.js';
import { h, clear, button, icon, panel, prow, prose, heading, seg, pickPanel, askPanel, field, toggle, toast, fit } from './ui.js';
import { data } from './data.js';
import { page } from './details.js';
import { look, MODES, SIZES, POSTERS, ACCENTS, ownColour, inkOn } from './look.js';
import { LANGUAGES, language } from './languages.js';
import { prowlarrPage } from './prowlarr.js';
import { findJellyfin, signedIn, forgetOwn } from './own.js';

/** What each server is for, in the order they are shown. */
const KINDS = [['RADARR', 'Movies', 'film'], ['SONARR', 'Shows', 'tv'], ['JELLYFIN', 'Watching', 'play'], ['PROWLARR', 'Indexers', 'srv']];
const nameOf = (svc) => (svc === 'JELLYFIN' ? 'Jellyfin' : SERVICES[svc].name);
const hostOnly = (s) => String(s).replace(/^https?:\/\//, '').replace(/\/.*$/, '').replace(/:\d+$/, '').trim();

export function welcome(onDone) {
  return h('div', { class: 'start scope' },
    h('div', { class: 'back', style: 'background-image:url("start.webp")' }),
    h('div', { class: 'hello' },
      h('h1', { text: 'Plundarr' }),
      h('p', { text: 'Your movies and shows from Radarr, Sonarr and Jellyfin, on this TV.' }),
      button('Copy from my phone', () => copyFromPhone(onDone), { icon: 'copy', autofocus: true }),
      button('Sign in to Plundarr', () => jellyfinSetup(() => { if (store.servers.length) onDone(); }), { icon: 'people' }),
      button('Enter it by hand', () => byHand(onDone), { icon: 'set' }),
      h('p', { class: 'hint', text: 'Copying is quickest. It needs Plundarr on an Android phone on the same Wi-Fi.' })));
}

function qrImage(text) {
  const qr = qrcode(0, 'M');
  qr.addData(text);
  qr.make();
  const n = qr.getModuleCount(), cell = Math.max(1, Math.floor(624 / n));
  const c = document.createElement('canvas');
  c.width = c.height = cell * n;
  const g = c.getContext('2d');
  g.fillStyle = '#fff'; g.fillRect(0, 0, c.width, c.height);
  g.fillStyle = '#000';
  for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) if (qr.isDark(y, x)) g.fillRect(x * cell, y * cell, cell, cell);
  // The same text the code shows; handy for tests.
  return h('div', { class: 'qr', dataset: { uri: text } }, c);
}

/** Shows the code and waits for the phone. Saves what arrives and calls [onDone]. */
export function copyFromPhone(onDone) {
  let gone = false;
  page('', (el, close) => {
    el._onClose = () => { gone = true; };
    const status = h('p', { text: 'Waiting for your phone' });
    const steps = ['Open Plundarr on your phone', 'Go to Settings, Copy and back up', 'Choose Send', 'Point the phone at this code'];
    const side = h('div', { class: 'qrside' }, h('h1', { text: 'Copy from my phone' }), steps.map((s, i) => h('div', { class: 'step' }, h('b', { text: String(i + 1) }), s)), status, button('Cancel', close, { w: 320, autofocus: true }));
    const code = h('div', { class: 'qr' });
    el.appendChild(code); el.appendChild(side);
    tvAddress().then((ip) => {
      if (gone) return;
      if (!ip) { code.remove(); side.classList.add('alone'); status.textContent = "This TV isn't on a local network. Connect it to Wi-Fi or a cable and try again."; return; }
      const ticket = newTicket(ip);
      el.replaceChild(qrImage(ticket.uri), code);
      receiveFromPhone(ticket, (s) => { status.textContent = s; }, () => gone).then((got) => {
        if (!got || gone) return;
        if (!got.servers.length && !got.jellyfin) { status.textContent = 'The phone had no servers set up.'; return; }
        if (got.servers.length) store.setServers(got.servers);
        if (got.jellyfin) store.setJellyfin(got.jellyfin);
        const what = got.servers.map((s) => SERVICES[s.service].name);
        if (got.jellyfin) what.push(got.jellyfin.token ? 'Jellyfin' : "Jellyfin's address (sign in under Settings)");
        close();
        toast('Copied ' + what.join(', ') + ' from your phone.');
        onDone();
      }, (e) => { status.textContent = 'Something went wrong: ' + e.message; });
    });
  });
}

/** The boxes of one server. A path behind the address (a URL base) is typed with it. Gives { rows, read(): what is filled in, or null }. */
function serverFields(svc, cur) {
  cur = cur || {};
  const film = svc === 'JELLYFIN';
  const host = field('Address or IP', (cur.host || '') + (cur.host && cur.urlBase ? '/' + String(cur.urlBase).replace(/^\/+|\/+$/g, '') : ''), { placeholder: 'media.example.com or 192.168.1.20' });
  const port = field('Port', cur.port || (film ? 8096 : SERVICES[svc].port), { type: 'number', w: 240 });
  const https = toggle('Secure (HTTPS)', !!cur.useHttps), key = film ? null : field('API key', cur.apiKey || '', { type: 'password', help: 'In ' + nameOf(svc) + ', under Settings, General.' });
  return {
    rows: [host, h('div', { class: 'frow side2' }, port, https), key],
    read() {
      const address = hostOnly(host.value), typed = /:(\d+)(\/|$)/.exec(host.value.replace(/^https?:\/\//, ''));
      if (!address) return null;
      return { service: svc, typed: !!typed, host: address, port: Number(typed ? typed[1] : port.value) || (film ? 8096 : SERVICES[svc].port), useHttps: https.value || /^https:/.test(host.value), apiKey: key ? key.value.trim() : '', urlBase: host.value.trim().replace(/^https?:\/\//, '').replace(/^[^/]*\/?/, '').replace(/\/+$/, '') };
    },
  };
}

const jfAddress = (c) => ({ host: c.host, port: c.port, useHttps: c.useHttps, urlBase: c.urlBase });
/** Resolves to { version }, or fails with words that can be shown. */
const tryServer = (s) => (s.service === 'JELLYFIN' ? findJellyfin(jfAddress(s), s.typed).then((found) => { Object.assign(s, jfAddress(found)); return found; }) : new ArrClient(normServer(s)).call('GET', 'system/status').then((r) => ({ version: r && r.version })));
const shortVersion = (v) => String(v || '').split('.').slice(0, 2).join('.');

/** All servers on one page: what they are for at the left, the boxes of the one the remote is on at the right. */
export function byHand(onDone) {
  page('byhand', (el, close) => {
    el.appendChild(h('h1', { text: 'Enter it by hand' }));
    el.appendChild(h('p', { class: 'lead', text: 'Fill in the ones you use. Press OK on a box to type.' }));
    const list = h('div', { class: 'slist', dataset: { group: 'menu' } }), pane = h('div', { class: 'pane' }), said = h('div', { class: 'said' }), forms = {};
    KINDS.forEach(([svc]) => { forms[svc] = serverFields(svc, svc === 'JELLYFIN' ? store.jellyfin : store.server(svc)); });
    let open = '';
    const save = button('Test and save', () => {
      const all = KINDS.map(([svc]) => forms[svc].read()).filter(Boolean), arrs = all.filter((s) => s.service !== 'JELLYFIN'), jf = all.filter((s) => s.service === 'JELLYFIN')[0];
      if (!arrs.some((s) => s.service !== 'PROWLARR')) { tell('Fill in Movies or Shows, or both.', true); return; }
      tell('Checking');
      Promise.all(all.map((s) => tryServer(s).then(() => null, (e) => ({ svc: s.service, text: nameOf(s.service) + ' at ' + baseUrl(s) + ': ' + e.message })))).then((bad) => {
        bad = bad.filter(Boolean);
        if (bad.length) { show(bad[0].svc); tell(bad.map((b) => b.text).join('  '), true); return; }
        const old = store.jellyfin, same = jf && old && old.token && baseUrl(old) === baseUrl(jf);
        store.setServers(arrs);
        if (jf && !same) store.setJellyfin(Object.assign({}, old, jfAddress(jf), { token: '', userId: null, userName: null }));
        close();
        toast('Saved');
        onDone();
        if (jf && !same) jellyfinSignIn(onDone);
      });
    }, { icon: 'check' });
    const tell = (text, bad) => { clear(said).appendChild(h('span', { class: bad ? 'bad' : '', text })); };
    const show = (svc) => {
      if (open === svc) return;
      open = svc;
      KINDS.forEach(([s], i) => list.children[i].classList.toggle('on', s === svc));
      clear(pane); clear(said);
      forms[svc].rows.concat([said, h('div', { class: 'buttons' }, save, button('Cancel', close))]).forEach((x) => { if (x) pane.appendChild(x); });
    };
    KINDS.forEach(([svc, text, glyph], i) => {
      const r = prow(text, () => focus(forms[svc].rows[0]), { icon: glyph, sub: nameOf(svc), autofocus: !i });
      r.addEventListener('focus', () => show(svc));
      list.appendChild(r);
    });
    el.appendChild(list); el.appendChild(pane);
    show('RADARR');
  });
}

/** One server in the panel at the side. [svc] may be JELLYFIN: then signing in follows. */
export function editServer(onDone, svc) {
  const jf = svc === 'JELLYFIN', cur = jf ? store.jellyfin : store.server(svc), f = serverFields(svc, cur), said = h('div', { class: 'said' });
  const others = store.servers.filter((s) => s.service !== svc);
  // Radarr or Sonarr has to stay, so the last of the two can be changed but not removed.
  const canRemove = !jf && cur && (svc === 'PROWLARR' || others.some((s) => s.service !== 'PROWLARR'));
  const tell = (text, kind) => { clear(said); if (kind === 'good') said.appendChild(icon('check', 40, 2)); said.appendChild(h('span', { class: kind || '', text })); };
  panel(KINDS.filter((k) => k[0] === svc)[0][1], (box, p) => {
    f.rows.forEach((r) => { if (r) box.appendChild(r); });
    box.appendChild(said);
    p.foot(button(jf ? 'Sign in' : 'Test and save', () => {
      const s = f.read();
      if (!s) { tell('Fill in the address.', 'bad'); return; }
      tell('Checking');
      tryServer(s).then((r) => {
        if (jf) { const next = Object.assign({}, cur, jfAddress(s), { token: '', userId: null, userName: null }); if (!cur || !cur.token) store.setJellyfin(next); p.close(); jellyfinSignIn(onDone, next); return; }
        store.setServers(others.concat(normServer(s)));
        tell('Connected to ' + nameOf(svc) + (r.version ? ' ' + shortVersion(r.version) : ''), 'good');
        toast('Saved');
        setTimeout(() => { p.close(); onDone(); }, 700);
      }, (e) => tell(e.message, 'bad'));
    }, { icon: 'check' }), canRemove ? button('Remove', () => askPanel('Remove ' + nameOf(svc) + '?', { text: 'This TV forgets its address and key. Nothing changes on the server.', yes: 'Remove', icon: 'bin', no: 'Keep it', safe: true, go: () => { store.setServers(others); p.close(); onDone(); } }), { icon: 'bin' }) : button('Cancel', p.close));
  });
}

/** Signs in to Jellyfin; asks for its address first when there is none. */
export function jellyfinSetup(onDone) { if (store.jellyfin && store.jellyfin.host) jellyfinSignIn(onDone); else editServer(onDone, 'JELLYFIN'); }

/** With a code, a password or an API key, on a page of its own. The sign-in there was stays until the new one works. */
function jellyfinSignIn(onDone, to) {
  page('', (el, close) => {
    const cfg = Object.assign({}, to || store.jellyfin), box = h('div', { class: 'form' });
    let turn = 0;   // a code that is still being waited for stops counting once another way is chosen
    el.appendChild(box);
    el._onClose = () => { turn++; };
    const done = (signed) => {
      store.setJellyfin(signed);
      return signedIn(signed).then(() => 'Signed in' + (signed.userName ? ' as ' + signed.userName : ''), (e) => e.message).then((text) => { close(); toast(text); onDone(); });
    };
    const start = () => { turn++; clear(box).appendChild(h('h1', { text: 'Sign in to Jellyfin' })); return turn; };
    const row = function () { const r = h('div', { class: 'buttons' }, Array.prototype.slice.call(arguments)); box.appendChild(r); return r; };
    const elsewhere = () => button('Change the address', () => { close(); editServer(onDone, 'JELLYFIN'); }, { icon: 'srv' });

    const withCode = () => {
      const me = start();
      const lead = h('p', { class: 'lead', text: 'On your phone or computer, open Jellyfin, go to your profile, choose Quick Connect and enter this code.' }), code = h('div', { class: 'code', text: ' ' }), note = h('p', { class: 'small', text: 'Asking Jellyfin for a code' });
      [lead, code, note].forEach((x) => box.appendChild(x));
      const buttons = row(button('Use a password', withPassword, { icon: 'people', w: 420, autofocus: true }), button('Cancel', close, { w: 280 }));
      focus(preferred(el));
      publicInfo(cfg).then((i) => { cfg.serverName = i && i.ServerName; return quickConnectStart(cfg); }).then((r) => {
        if (me !== turn) return null;
        code.textContent = r.code.length === 6 ? r.code.slice(0, 3) + ' ' + r.code.slice(3) : r.code;
        note.textContent = 'The TV signs in by itself after that';
        return quickConnectFinish(cfg, r.secret, 5 * 60000, () => me !== turn);
      }).then((signed) => {
        if (me !== turn) return;
        if (signed) done(signed);
        else { note.textContent = 'The code ran out.'; buttons.insertBefore(button('New code', withCode, { icon: 'restart' }), buttons.firstChild); }
      }, (e) => {
        if (me !== turn) return;
        lead.textContent = "Can't get a code from " + cfg.host + '.'; code.remove(); note.textContent = e.message;
        buttons.insertBefore(elsewhere(), buttons.lastChild);
      });
    };
    const ask = (fields, help, yes, go, others) => {
      start();
      box.classList.add('narrow');
      const said = h('div', { class: 'said' });
      fields.concat([said]).forEach((x) => box.appendChild(x));
      row.apply(null, [button(yes, () => { clear(said).appendChild(h('span', { text: 'Signing in' })); go().then(done, (e) => { clear(said).appendChild(h('span', { class: 'bad', text: e.status === 401 ? 'Wrong name, password or key.' : e.message })); }); }, { icon: 'check' })].concat(others));
      focus(fields[0]);
    };
    const withPassword = () => {
      const user = field('Username', cfg.userName || ''), pass = field('Password', '', { type: 'password', placeholder: 'Press OK to type', help: 'Used once to sign in. Plundarr never keeps your password.' });
      ask([user, pass], '', 'Sign in', () => signIn(cfg, user.value.trim(), pass.value), [button('Use a code', withCode, { icon: 'srv' }), button('Use an API key', withKey)]);
    };
    const withKey = () => {
      const key = field('API key', '', { type: 'password', placeholder: 'Press OK to type', help: 'In Jellyfin, under Dashboard, API Keys.' });
      ask([key], '', 'Sign in', () => { const signed = Object.assign({}, cfg, { auth: 'API_KEY', token: key.value.trim(), userId: null, userName: null }); return new Jellyfin(signed).check().then(() => signed); }, [button('Use a password', withPassword, { icon: 'people' }), button('Cancel', close)]);
    };
    withCode();
  });
}

// ---------- Settings ----------

const RATES = [[null, 'Original', 'Best picture'], [40000000, '40 Mbps', 'Good for 4K'], [20000000, '20 Mbps', 'Good for 4K on slower Wi-Fi'], [10000000, '10 Mbps', 'Good for 1080p'], [6000000, '6 Mbps', 'A little softer'], [3000000, '3 Mbps', 'For a slow connection']];
const rateName = (r) => (r ? r / 1e6 + ' Mbps' : 'Original');
const seen = {};   // how each server answered last: { text, bad }

/**
 * Settings: the pages at the left, what the one under the remote holds at the right. [onChanged] runs after a change that
 * the rest of the app should follow.
 */
export function settingsPage(view, onChanged) {
  const list = h('div', { class: 'slist', dataset: { group: 'menu' } }), inner = h('div', { class: 'spin' }), pane = h('div', { class: 'spane', dataset: { marginY: '110', group: 'menu' } }, inner);
  let at = 0, timer = 0, testing = false;
  view.appendChild(list); view.appendChild(pane);
  const setJf = (change) => { store.setJellyfin(Object.assign({}, store.jellyfin, change)); onChanged(); draw(); };
  const changed = () => { Object.keys(seen).forEach((k) => delete seen[k]); onChanged(); draw(); };
  const row = (text, go, o) => inner.appendChild(prow(text, go, o));

  // ---- Servers
  const check = (svc) => {
    if (svc === 'JELLYFIN') {
      const j = store.jellyfin;
      return !j || !j.host ? { text: 'Not set up' } : !j.token ? { text: 'Sign in to turn it on' }
        : new Jellyfin(j).check().then(() => ({ text: j.userName ? 'Signed in as ' + j.userName : 'Signed in' }), (e) => (e.status === 401 ? { text: 'Signed out', bad: true } : { text: "Can't reach it", bad: true }));
    }
    const s = store.server(svc);
    if (!s) return { text: svc === 'PROWLARR' ? 'Optional' : 'Not set up' };
    return (svc === 'PROWLARR' ? indexerLine(s) : tryServer(s).then(() => ({ text: 'Connected' }))).catch(() => ({ text: "Can't reach it", bad: true }));
  };
  const testAll = (again) => {
    if (testing) return Promise.resolve();
    testing = true;
    return Promise.all(KINDS.map(([svc]) => (seen[svc] && !again ? null : Promise.resolve(check(svc)).then((r) => { seen[svc] = r; if (at === 0) draw(); })))).then(() => { testing = false; });
  };
  const servers = () => {
    KINDS.forEach(([svc, text, glyph]) => {
      const s = seen[svc] || { text: 'Checking' };
      row(text, () => {
        if (svc === 'JELLYFIN' && store.jellyfin && store.jellyfin.token) jellyfinPanel();
        else if (svc === 'JELLYFIN') jellyfinSetup(changed);
        else if (svc === 'PROWLARR' && store.server(svc)) prowlarrPage(() => editServer(changed, svc));
        else editServer(changed, svc);
      }, { icon: glyph, sub: nameOf(svc) + ' · ' + s.text, bad: s.bad, go: true });
    });
    inner.appendChild(h('div', { class: 'buttons' },
      button('Test all', () => { KINDS.forEach(([svc]) => delete seen[svc]); draw(); testAll(true).then(() => { const bad = KINDS.filter(([k]) => seen[k] && seen[k].bad).length; toast(bad ? bad + (bad === 1 ? ' needs a look' : ' need a look') : 'Everything answers'); }); }, { icon: 'restart', w: 300 }),
      button('Copy from my phone', () => copyFromPhone(changed), { icon: 'copy', w: 460 })));
    testAll();
  };
  const jellyfinPanel = () => panel('Watching', (box, p) => {
    const j = store.jellyfin;
    box.appendChild(prose('Connected to ' + (j.serverName || j.host) + (j.userName ? ', signed in as ' + j.userName : '') + '.'));
    const line = (text, sub, go, value) => box.appendChild(prow(text, go, { sub, value, go: true, cls: 'tall' }));
    // An API key belongs to nobody: say whose watched list to use. Signed in as somebody, another person signs in.
    line('Watch as', 'Whose place in each title is kept', () => {
      if (j.auth !== 'API_KEY') { p.close(); jellyfinSignIn(changed); return; }
      new Jellyfin(j).get('Users').then((l) => pickPanel('Who is watching?', (l || []).map((u) => [u.Id, u.Name]), j.userId, (v) => { setJf({ userId: v, userName: (l.filter((u) => u.Id === v)[0] || {}).Name || null }); p.draw(); }, "Plundarr keeps this person's place in every movie and show."), (e) => toast(e.message));
    }, j.userName || 'Choose');
    line('Playback', 'Quality, subtitles, skipping', () => { p.close(); open(1); focus(inner.querySelector('.f')); });
    line('Change server', 'Address and sign-in', () => { p.close(); editServer(changed, 'JELLYFIN'); });
    line('Sign out of Jellyfin', 'Movies and shows stay', () => askPanel('Sign out of Jellyfin?', { text: 'Movies and shows stay in the list. Playing them here needs a new sign-in.', yes: 'Sign out', icon: 'out', no: 'Stay signed in', safe: true, go: () => {
      new Jellyfin(j).signOut();
      p.close();
      store.setJellyfin(Object.assign({}, j, { token: '', userId: null, userName: null }));
      forgetOwn();
      if (store.servers.length) changed();
    } }));
  });

  // ---- Playback
  const playback = () => {
    const j = store.jellyfin;
    if (!j || !j.token) { inner.appendChild(prose('Sign in to Jellyfin to play movies and shows here.')); inner.appendChild(h('div', { class: 'buttons' }, button('Sign in to Jellyfin', () => jellyfinSetup(changed), { icon: 'play' }))); return; }
    const langs = LANGUAGES.map((l) => [l.code, l.name]), sub = language(j.subtitleLanguage) || language('eng'), audio = language(j.audioLanguage);
    row('Play on this TV', () => setJf({ playbackEnabled: !j.playbackEnabled }), { on: j.playbackEnabled });
    row('Streaming quality', () => pickPanel('Streaming quality', RATES, j.maxBitrate || null, (v) => setJf({ maxBitrate: v })), { value: rateName(j.maxBitrate), go: true });
    row('Audio language', () => pickPanel('Audio language', [['', 'As in the file']].concat(langs), audio ? audio.code : '', (v) => setJf({ audioLanguage: v }), 'Used when a video has it. Commentary tracks are skipped.'), { value: audio ? audio.name : 'As in the file', go: true });
    row('Subtitles', () => pickPanel('Subtitles', [['', 'Off']].concat(langs), j.autoSubtitles ? sub.code : '', (v) => setJf(v ? { autoSubtitles: true, subtitleLanguage: v } : { autoSubtitles: false }), 'Turned on when a video has them. When off, lines spoken in another language are still subtitled.'), { value: j.autoSubtitles ? sub.name + ', on by themselves' : 'Off', go: true });
    row('Download missing subtitles', () => setJf({ downloadSubtitles: !j.downloadSubtitles }), { on: j.downloadSubtitles });
    row('Auto skip intros and credits', () => setJf({ autoSkip: !j.autoSkip }), { on: j.autoSkip, value: 'Shows only' });
    const secs = (text, key) => { const now = j[key], all = [5, 10, 15, 20, 30]; row(text, () => pickPanel(text, (all.indexOf(now) < 0 ? all.concat(now).sort((a, b) => a - b) : all).map((n) => [n, n + ' seconds']), now, (v) => setJf({ [key]: v })), { value: now + ' seconds', go: true }); };
    secs('Skip back', 'skipBackSec');
    secs('Skip forward', 'skipForwardSec');
  };

  // ---- Appearance
  const setLook = (change) => { look.set(change); draw(); };
  const picture = () => { const all = (data.movies || []).concat(data.shows || []); return all.filter((x) => x.fanart && !x.missing)[0] || all.filter((x) => x.fanart)[0]; };
  const appearance = () => {
    const now = look.all, m = picture(), title = h('h2', { text: m ? m.title : 'Plundarr' });
    inner.appendChild(h('div', { class: 'sample' + (m ? '' : ' bare'), style: m ? 'background-image:url("' + sizedImageUrl(m.fanart, 1280) + '")' : null }, h('div', { class: 'shade' }), h('h3', { text: 'Text size' }), title, seg(SIZES, now.text, (v) => setLook({ text: v }))));
    row('Manage buttons', () => setLook({ manage: !now.manage }), { cls: 'card2', sub: 'Turn off to leave only the watching buttons', value: now.manage ? 'Shown' : 'Hidden' });
    inner.appendChild(heading('Theme')); inner.appendChild(seg(MODES, now.mode, (v) => setLook({ mode: v })));
    inner.appendChild(heading('Accent colour'));
    inner.appendChild(h('div', { class: 'dots' }, ACCENTS.map(([id, text, colour]) => {
      const c = colour || ownColour(now.hue, now.shade), on = id === now.accent;
      const s = h('div', { class: 'swatch f' + (on ? ' on' : ''), tabindex: '-1' }, h('span', { style: 'background:' + c + ';color:' + inkOn(c) }, on ? icon('check', 44, 2.4) : null), text);
      s.addEventListener('click', () => (id === 'CUSTOM' ? ownPanel() : setLook({ accent: id })));
      return s;
    })));
    inner.appendChild(heading('Posters')); inner.appendChild(seg(POSTERS, now.posters, (v) => { setLook({ posters: v }); onChanged(); }));
    inner.appendChild(heading('About'));
    // One item for the remote, so that the page can scroll down to it. TMDB's terms ask for its logo and this exact sentence.
    inner.appendChild(h('div', { class: 'about f', tabindex: '-1' },
      prose('Plundarr ' + APP_VERSION + ' for Samsung TVs. It plays through your own Jellyfin.'),
      h('div', { class: 'credit' }, h('img', { src: 'tmdb.svg', alt: 'TMDB' }), prose('This product uses the TMDB API but is not endorsed or certified by TMDB.')),
      prose('Some show details and episode lists come from TVmaze.com, under CC BY-SA.')));
    fit(title, 0.5);
  };
  const ownPanel = () => {
    let hue = look.all.hue, shade = look.all.shade;
    panel('Your own colour', (box, p) => {
      const patch = h('span'), bars = [];
      const paint = () => { patch.style.background = ownColour(hue, shade); bars.forEach((f) => f()); };
      box.appendChild(h('div', { class: 'owncol' }, patch, h('div', null, h('h3', { text: 'Dune: Part Two' }), h('p', { class: 'accent', text: 'On disk' }))));
      const slide = (text, stops, where, step) => {
        const knob = h('i'), track = h('div', null, knob), s = h('div', { class: 'slide f', tabindex: '-1' }, track);
        box.appendChild(heading(text)); box.appendChild(s);
        bars.push(() => { track.style.background = 'linear-gradient(90deg,' + stops().join(',') + ')'; knob.style.left = (where() * 100).toFixed(1) + '%'; });
        s._step = (d) => { step(d); paint(); };
      };
      slide('Colour', () => [0, 60, 120, 180, 240, 300, 360].map((x) => ownColour(x, 0.5)), () => hue / 360, (d) => { hue = Math.max(0, Math.min(360, hue + d * 5)); });
      slide('Shade', () => [0, 0.25, 0.5, 0.75, 1].map((x) => ownColour(hue, x)), () => shade, (d) => { shade = Math.max(0, Math.min(1, Math.round((shade + d * 0.05) * 100) / 100)); });
      box.querySelector('.accent').style.color = 'inherit';
      paint();
      p.foot(button('Use it', () => { p.close(); setLook({ accent: 'CUSTOM', hue, shade }); }, { icon: 'check' }), button('Cancel', p.close));
    });
  };

  // ---- Copy and back up, Log out
  const copying = () => {
    row('Copy from my phone', () => copyFromPhone(changed), { icon: 'copy', sub: 'Shows a code to scan with Plundarr on the phone', go: true });
    row('Enter it by hand', () => byHand(changed), { icon: 'set', sub: 'Addresses and keys', go: true });
  };
  const askOut = () => askPanel('Log out?', { text: 'This TV forgets every server, key and sign-in. Nothing changes on the servers.', yes: 'Log out', icon: 'out', no: 'Stay signed in', safe: true, go: () => {
    if (store.jellyfin && store.jellyfin.token) new Jellyfin(store.jellyfin).signOut();
    Object.keys(seen).forEach((k) => delete seen[k]);
    store.logout();
    forgetOwn();
  } });
  const leaving = () => { inner.appendChild(prose('This TV forgets every server, key and sign-in. Nothing changes on the servers.')); inner.appendChild(h('div', { class: 'buttons' }, button('Log out', askOut, { icon: 'out' }))); };

  const pages = [['Servers', servers], ['Playback', playback], ['Appearance', appearance], ['Copy and back up', copying], ['Log out', leaving]];
  /** Fills the page again; the remote stays on the same thing in it. */
  const draw = () => {
    const a = document.activeElement, i = inner.contains(a) ? Array.prototype.indexOf.call(inner.querySelectorAll('.f'), a) : -1;
    clear(inner);
    pages[at][1]();
    const all = inner.querySelectorAll('.f');
    if (i >= 0 && all.length) focus(all[Math.min(i, all.length - 1)]);
  };
  const open = (i) => {
    clearTimeout(timer);
    at = i;
    Array.prototype.forEach.call(list.children, (r, n) => r.classList.toggle('on', n === i));
    pane._last = null; pane._gscrollTop = null; pane.scrollTop = 0;
    draw();
  };
  pages.forEach(([title], i) => {
    const r = h('div', { class: 'srow f', tabindex: '-1' }, h('span', { class: 'label', text: title, dataset: { t: title } }));
    // The page follows the remote, a moment later, so running down the list stays light.
    r.addEventListener('focus', () => { clearTimeout(timer); if (at !== i) timer = setTimeout(() => open(i), 140); });
    r.addEventListener('blur', () => clearTimeout(timer));
    r.addEventListener('click', () => { if (at !== i) open(i); if (pages[i][1] === leaving) askOut(); else { const f = inner.querySelector('.f'); if (f) focus(f); } });
    list.appendChild(r);
  });
  list.children[0].classList.add('on');
  return {
    draw,
    enter: () => list.children[at],
    back: () => { if (!inner.contains(document.activeElement)) return false; focus(list.children[at]); return true; },
  };
}

/** "14 indexers", or how many are failing. */
function indexerLine(cfg) {
  const c = new ArrClient(cfg);
  return Promise.all([c.call('GET', 'indexer'), c.call('GET', 'indexerstatus').catch(() => [])]).then(([list, status]) => {
    const bad = (status || []).filter((s) => s.disabledTill && Date.parse(s.disabledTill) > Date.now()).length, n = (list || []).length;
    return bad ? { text: bad + (bad === 1 ? ' is failing' : ' are failing'), bad: true } : { text: n + (n === 1 ? ' indexer' : ' indexers') };
  });
}
