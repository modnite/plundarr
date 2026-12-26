// Settings > Servers > Indexers: Prowlarr's list with test, sync, adding, changing and removing, as on the Android app.
import { store } from './store.js';
import { ArrClient } from './arr.js';
import { focus, preferred } from './nav.js';
import { h, clear, button, setLabel, panel, prow, prose, pickPanel, askPanel, field, toast, spinner, emptyPage } from './ui.js';
import { page } from './details.js';

/** Prowlarr sends saved passwords and keys back as this; sending it back unchanged keeps the saved one. */
const HIDDEN = '********';
const TEXT_TYPES = ['textbox', 'password', 'number', 'url'];

function client() {
  const cfg = store.server('PROWLARR');
  return cfg ? new ArrClient(cfg) : null;
}

/** Prowlarr help texts carry a little HTML (<br>, links). Show them as plain text. */
function plain(s) {
  if (!s) return '';
  const d = document.createElement('div');
  d.innerHTML = String(s).replace(/<br\s*\/?>/gi, '\n');
  return (d.textContent || '').trim();
}

/** Prowlarr answers a failed save or test with a list of {propertyName, errorMessage}. */
function problem(e) {
  try {
    let b = JSON.parse(e.body);
    if (!Array.isArray(b)) b = [b];
    const msgs = b.map((x) => x && (x.errorMessage || x.message)).filter(Boolean);
    if (msgs.length) return msgs.filter((m, i) => msgs.indexOf(m) === i).join(' ');
  } catch (x) { /* not JSON */ }
  return e.message;
}

function privacy(p) { return { public: 'Public', semiPrivate: 'Semi-private', private: 'Private' }[p] || null; }

function timeText(iso) {
  const d = new Date(iso);
  return (d.toDateString() === new Date().toDateString() ? '' : d.toLocaleDateString([], { weekday: 'short' }) + ' ') + d.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
}

/** "Private · Usenet"; a torrent site says nothing more. */
const kindOf = (ix) => [privacy(ix.privacy), /usenet/i.test(ix.protocol || '') ? 'Usenet' : null].filter(Boolean);
const byName = (a, b) => (a.name || '').toLowerCase().localeCompare((b.name || '').toLowerCase());

export function prowlarrPage(onEdit) {
  const c = client();
  if (!c) return;
  page('ixpage', (el) => {
    const top = h('div', { class: 'eptop' }, h('h1', { text: 'Indexers' })), box = h('div', { class: 'ixlist' }), rows = h('div', { class: 'rows', dataset: { marginY: '110' } }, box), tests = {};
    let landed = false;
    el.appendChild(top); el.appendChild(rows);
    const act = (text, glyph, go, first) => { const b = button(text, () => go(b), { icon: glyph, small: true, autofocus: first }); top.appendChild(b); return b; };
    const said = (msg) => { toast(msg); load(true); };
    act('Add indexer', 'plus', () => addIndexer(c, said), true);
    act('Test all', 'check', (b) => {
      setLabel(b, 'Testing');
      c.call('POST', 'indexer/testall', null, {}, 120000).then((r) => r, (e) => { if (e.status !== 400) throw e; return JSON.parse(e.body); }).then((r) => {
        r = r || [];
        r.forEach((x) => { const fail = (x.validationFailures || []).map((v) => v.errorMessage).filter(Boolean)[0]; tests[x.id] = { ok: x.isValid !== false && !fail, problem: fail }; });
        const bad = r.filter((x) => !tests[x.id].ok).length;
        toast(!r.length ? 'No indexer is turned on.' : bad ? bad + ' of ' + r.length + ' failed' : r.length === 1 ? 'The indexer passed' : 'All ' + r.length + ' indexers passed');
      }, (e) => toast('Test failed: ' + e.message)).then(() => { setLabel(b, 'Test all'); load(true); });
    });
    act('Sync apps', 'copy', () => c.call('POST', 'command', null, { name: 'ApplicationIndexerSync' }).then(() => toast('Sync started'), (e) => toast('Sync failed: ' + e.message)));
    act('Refresh', 'restart', () => load(true));

    const load = (keep) => {
      if (!keep) clear(box).appendChild(spinner());
      return Promise.all([c.call('GET', 'indexer'), c.call('GET', 'indexerstatus').catch(() => []), c.call('GET', 'health').catch(() => [])]).then(([list, status, health]) => { if (el.parentNode) draw(list || [], status || [], health || []); }, (e) => {
        if (!el.parentNode) return;
        clear(box).appendChild(emptyPage('srv', "Can't reach Prowlarr", e.message, [button('Try again', () => load(), { icon: 'restart' }), onEdit ? button('Change server', () => { el._back(); onEdit(); }) : null].filter(Boolean)));
      });
    };
    const draw = (list, status, health) => {
      const at = box.contains(document.activeElement) ? Array.prototype.indexOf.call(box.querySelectorAll('.f'), document.activeElement) : -1, paused = {};
      status.forEach((s) => { if (s.disabledTill && Date.parse(s.disabledTill) > Date.now()) paused[s.indexerId] = s.disabledTill; });
      list.sort((a, b) => (a.enable === b.enable ? byName(a, b) : a.enable ? -1 : 1));
      clear(box);
      health.forEach((x) => box.appendChild(h('p', { class: 'warnline', text: x.message })));
      if (!list.length) box.appendChild(prose('No indexers yet. Add one with the button above.'));
      list.forEach((ix) => {
        const t = tests[ix.id], bad = t && !t.ok ? t.problem || 'The test failed' : paused[ix.id] ? 'Paused after errors until ' + timeText(paused[ix.id]) : null;
        box.appendChild(prow(ix.name, () => editIndexer(c, ix.id, ix.name, said), { sub: bad || [ix.enable ? (t ? 'Passed' : null) : 'Not used'].concat(kindOf(ix)).filter(Boolean).join(' · ') || 'Torrents', bad: !!bad, value: ix.enable ? 'On' : 'Off', go: true }));
      });
      if (onEdit) box.appendChild(prow('Change server', () => { el._back(); onEdit(); }, { sub: 'Address, port and API key', go: true }));
      const all = box.querySelectorAll('.f');
      if (at >= 0) focus(all[Math.min(at, all.length - 1)]);
      else if (!landed && all.length && document.activeElement === top.querySelector('.f')) focus(all[0]);
      landed = true;
    };
    load();
  });
}

/** One line of text, typed in a panel of its own. */
function typePanel(title, value, o, onDone) {
  panel(title, (box, p) => {
    const f = field('', value, { type: o.type, placeholder: o.placeholder || 'Press OK to type', help: o.help });
    f.dataset.autofocus = '';
    box.appendChild(f);
    p.foot(button('Done', () => { p.close(); onDone(f.value); }, { icon: 'check' }), button('Cancel', p.close));
  });
}

/** Every indexer Prowlarr knows, to pick one from; then the same lines as changing one. */
function addIndexer(c, onSaved) {
  let all = null, have = [], error = null, words = '', choices = [];
  const ctx = panel('Add an indexer', (box, p) => {
    if (error) { box.appendChild(prose("Couldn't load the list: " + error)); p.foot(button('Close', p.close)); return; }
    if (!all) { box.appendChild(spinner()); return; }
    box.appendChild(field('', words, { icon: 'search', placeholder: 'Press OK to type a name', onDone: (t) => { if (t.trim() !== words) { words = t.trim(); p.draw(); } } }));
    const hit = all.filter((x) => (x.name || '').toLowerCase().indexOf(words.toLowerCase()) >= 0);
    hit.slice(0, 60).forEach((x) => box.appendChild(prow(x.name, () => {
      const profile = choices[1][0];
      form(c, Object.assign({}, x, { id: 0, enable: true, priority: x.priority || 25, appProfileId: x.appProfileId || (profile && profile.id) }), choices, (msg) => { p.close(); onSaved(msg); });
    }, { sub: kindOf(x).concat(x.language && !/^en/i.test(x.language) ? x.language : [], have.indexOf((x.name || '').toLowerCase()) >= 0 ? 'In your list' : []).join(' · ') || 'Torrents', go: true })));
    if (!hit.length) box.appendChild(prose('No indexer matches "' + words + '".'));
    else if (hit.length > 60) box.appendChild(prose('Showing 60 of ' + hit.length + '. Type part of the name to see others.'));
  });
  Promise.all([c.call('GET', 'indexer/schema', null, null, 60000), c.call('GET', 'indexer').catch(() => [])].concat(['tag', 'appprofile', 'downloadclient'].map((x) => c.call('GET', x).catch(() => [])))).then((r) => {
    all = (r[0] || []).slice().sort(byName); have = (r[1] || []).map((x) => (x.name || '').toLowerCase()); choices = r.slice(2).map((x) => x || []);
  }, (e) => { error = e.message; }).then(() => { if (ctx.layer.parentNode) ctx.draw(true); });
}

function editIndexer(c, id, name, onSaved) {
  Promise.all([c.call('GET', 'indexer/' + id)].concat(['tag', 'appprofile', 'downloadclient'].map((x) => c.call('GET', x).catch(() => [])))).then((r) => form(c, r[0], r.slice(1).map((x) => x || []), onSaved), (e) => toast("Couldn't load " + name + ': ' + e.message));
}

/** Prowlarr's edit window as one list: on or off, name, priority, sync profile, download client, tags and the site's own fields. */
function form(c, ix, [allTags, profiles, clients], onSaved) {
  const now = { name: ix.name, enable: ix.enable !== false, priority: ix.priority == null ? 25 : ix.priority, redirect: !!ix.redirect, appProfileId: ix.appProfileId, downloadClientId: ix.downloadClientId || 0, tags: (ix.tags || []).slice() };
  const values = {}, shown = (ix.fields || []).filter((f) => f.hidden !== 'hidden' && (TEXT_TYPES.indexOf(f.type) >= 0 || f.type === 'checkbox' || f.type === 'select' || f.type === 'info'));
  let advanced = false, status = null, bad = false, force = false, busy = false;
  const typed = (f) => Object.prototype.hasOwnProperty.call(values, f.name), valueOf = (f) => (typed(f) ? values[f.name] : f.value);

  panel(ix.id ? ix.name : 'Add ' + ix.name, (box, p) => {
    const line = (text, go, o) => box.appendChild(prow(text, go, Object.assign({ cls: 'slim' }, o))), set = (k, v) => { now[k] = v; p.draw(); };
    const pick = (text, options, value, on) => line(text, () => pickPanel(text, options, value, on), { value: (options.filter((o) => o[0] === value)[0] || [0, 'Choose'])[1], go: true });
    const site = (f) => {
      const hint = plain(f.helpText), v = valueOf(f), put = (x) => { values[f.name] = x; p.draw(); };
      let options = (f.selectOptions || []).map((o) => [o.value, o.name || String(o.value)]);
      if (!options.length && f.type === 'select' && /^baseurl$/i.test(f.name)) options = (ix.indexerUrls || []).map((u) => [u, u]);
      if (f.type === 'info') { box.appendChild(prose(plain(f.value) || hint || f.label)); return; }
      if (f.type === 'checkbox') { line(f.label, () => put(v !== true), { on: v === true, sub: hint.length < 60 ? hint : null }); return; }
      if (f.type === 'select' && options.length) { pick(f.label, options, v == null ? options[0][0] : v, put); return; }
      const saved = v === HIDDEN, secret = f.type === 'password' || saved, empty = v == null || v === '';
      line(f.label, () => typePanel(f.label, saved || empty ? '' : v, { type: secret ? 'password' : f.type === 'number' ? 'number' : 'text', placeholder: saved ? 'Saved. Leave empty to keep it.' : '', help: hint }, (t) => {
        if (saved && !t.trim()) return;   // keep the saved one
        if (f.type === 'number') put(!t.trim() ? null : isNaN(Number(t)) ? t : Number(t)); else put(t);
      }), { value: saved ? 'Saved' : empty ? 'Empty' : secret ? '••••••••' : String(v), go: true });
    };
    line('Enabled', () => set('enable', !now.enable), { on: now.enable });
    line('Name', () => typePanel('Name', now.name, {}, (t) => { if (t.trim()) set('name', t.trim()); }), { value: now.name, go: true });
    line('Priority', () => pickPanel('Priority', Array.apply(null, Array(50)).map((x, i) => [i + 1, String(i + 1)]), now.priority, (v) => set('priority', v), 'The lowest number wins.'), { value: String(now.priority), go: true });
    if (ix.supportsRedirect) line('Straight to the site', () => set('redirect', !now.redirect), { on: now.redirect });
    if (profiles.length > 1) pick('Sync profile', profiles.map((x) => [x.id, x.name]), now.appProfileId, (v) => set('appProfileId', v));
    if (clients.length) pick('Download client', [[0, "Prowlarr's default"]].concat(clients.map((x) => [x.id, x.name])), now.downloadClientId, (v) => set('downloadClientId', v));
    if (allTags.length) {
      const on = allTags.filter((t) => now.tags.indexOf(t.id) >= 0).map((t) => t.label);
      line('Tags', () => panel('Tags', (b2, p2) => {
        allTags.forEach((t) => { const has = now.tags.indexOf(t.id) >= 0; b2.appendChild(prow(t.label || 'Tag ' + t.id, () => { now.tags = has ? now.tags.filter((x) => x !== t.id) : now.tags.concat(t.id); p2.draw(); }, { on: has })); });
        b2.appendChild(prose('Tags link the indexer to a proxy, such as FlareSolverr, or limit which apps get it.'));
        p2.foot(button('Done', p2.close, { icon: 'check' }));
      }, { onClose: () => p.draw() }), { value: on.length ? on.join(', ') : 'None', go: true });
    }
    shown.filter((f) => !f.advanced).forEach(site);
    if (shown.some((f) => f.advanced)) {
      line('Advanced settings', () => { advanced = !advanced; p.draw(); }, { end: advanced ? 'up' : 'dn' });
      if (advanced) shown.filter((f) => f.advanced).forEach(site);
    }
    if (status) { const s = h('div', { class: 'said' }, h('span', { class: bad ? 'bad' : '', text: status })); box.appendChild(s); }

    const save = (forced) => {
      if (busy) return;
      busy = true; bad = false; status = null; p.draw();
      const body = Object.assign({}, ix, { name: now.name, enable: now.enable, priority: now.priority, downloadClientId: now.downloadClientId, tags: now.tags, fields: (ix.fields || []).map((f) => (typed(f) ? Object.assign({}, f, { value: values[f.name] }) : f)) });
      if (now.appProfileId != null) body.appProfileId = now.appProfileId;
      if (ix.supportsRedirect) body.redirect = now.redirect;
      c.call(ix.id ? 'PUT' : 'POST', ix.id ? 'indexer/' + ix.id : 'indexer', forced ? { forceSave: 'true' } : null, body, 120000).then(() => { p.close(); onSaved((ix.id ? 'Saved ' : 'Added ') + body.name); }, (e) => {
        busy = false; bad = true; status = problem(e);
        force = !forced && body.enable && e.status === 400;   // its test failed: offer to save without it, as Prowlarr's own page does
        p.draw();
        toast(status);
      });
    };
    p.foot(button(busy ? (now.enable ? 'Testing' : 'Saving') : !ix.id ? 'Test and add' : now.enable ? 'Test and save' : 'Save', () => save(false), { icon: 'check' }),
      force ? button(ix.id ? 'Save anyway' : 'Add anyway', () => save(true)) : null,
      ix.id ? button('Remove', () => askPanel('Remove ' + ix.name + '?', { text: 'Prowlarr deletes it, and the next sync removes it from Radarr and Sonarr too.', yes: 'Remove', icon: 'bin', no: 'Keep it', safe: true, go: () => c.call('DELETE', 'indexer/' + ix.id).then(() => { p.close(); onSaved('Removed ' + ix.name); }, (e) => toast("Couldn't remove it: " + e.message)) }), { icon: 'bin' }) : force ? null : button('Cancel', p.close));
  });
}
