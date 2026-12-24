// Settings > Prowlarr: the indexer list with test, sync, remove and editing, as on the Android app.
import { store } from './store.js';
import { ArrClient } from './arr.js';
import { focus, preferred } from './nav.js';
import { h, clear, button, pickPanel, confirmDialog, field, toggle, toast, spinner } from './ui.js';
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
  return d.toLocaleDateString([], { weekday: 'short' }) + ' ' + d.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
}

export function prowlarrPage(onEdit) {
  const c = client();
  if (!c) return;
  page('form', (el) => {
    const wrap = h('div', { class: 'formwrap' });
    el.appendChild(h('div', { class: 'dscroll', dataset: { marginY: '160' } }, wrap));
    const tests = {};
    let health = [];

    const load = (keepAt) => {
      const rows = wrap.querySelectorAll('.f');
      const at = keepAt ? Array.prototype.indexOf.call(rows, document.activeElement) : -1;
      clear(wrap);
      wrap.appendChild(h('h1', { text: 'Prowlarr' }));
      wrap.appendChild(spinner());
      Promise.all([
        c.call('GET', 'indexer'),
        c.call('GET', 'indexerstatus').catch(() => []),
        c.call('GET', 'indexerstats').catch(() => null),
        c.call('GET', 'health').catch(() => []),
      ]).then(([list, status, stats, hl]) => {
        health = hl || [];
        draw(list || [], status || [], (stats && stats.indexers) || []);
        if (at >= 0) { const again = wrap.querySelectorAll('.f'); focus(again[Math.min(at, again.length - 1)]); }
        else focus(preferred(el));
      }, (e) => {
        clear(wrap);
        wrap.appendChild(h('h1', { text: 'Prowlarr' }));
        wrap.appendChild(h('p', { text: "Couldn't load the indexers: " + e.message }));
        wrap.appendChild(h('div', { class: 'actions left' }, button('Try again', () => load(), { kind: 'primary', autofocus: true })));
        focus(preferred(el));
      });
    };

    const draw = (list, status, stats) => {
      clear(wrap);
      wrap.appendChild(h('h1', { text: 'Prowlarr' }));
      health.forEach((x) => wrap.appendChild(h('p', { class: 'small', style: 'color:#FF8A80', text: '⚠ ' + x.message })));
      const now = Date.now();
      const paused = {};
      status.forEach((s) => { if (s.disabledTill && Date.parse(s.disabledTill) > now) paused[s.indexerId] = s.disabledTill; });
      const st = {};
      stats.forEach((s) => { st[s.indexerId] = s; });
      list.sort((a, b) => (a.enable === b.enable ? (a.name || '').toLowerCase().localeCompare((b.name || '').toLowerCase()) : a.enable ? -1 : 1));
      const on = list.filter((i) => i.enable).length;
      const np = Object.keys(paused).length;
      wrap.appendChild(h('p', { class: 'soft', text: list.length + ' indexers · ' + on + ' on' + (np ? ' · ' + np + ' paused' : '') + '. Select one to edit it.' }));

      const testBtn = button('Test all', () => {
        testBtn.querySelector('.label').textContent = 'Testing';
        c.call('POST', 'indexer/testall', null, {}).then((r) => r, (e) => {
          if (e.status !== 400) throw e;
          return JSON.parse(e.body);
        }).then((r) => {
          (r || []).forEach((x) => {
            const fail = (x.validationFailures || []).map((v) => v.errorMessage).filter(Boolean)[0];
            tests[x.id] = { ok: x.isValid !== false && !fail, problem: fail };
          });
          const bad = (r || []).filter((x) => !tests[x.id].ok).length;
          toast(bad ? bad + ' of ' + r.length + ' failed' : 'All ' + (r || []).length + ' indexers passed');
          load(true);
        }, (e) => { toast('Test failed: ' + e.message); load(true); });
      }, { autofocus: true });
      wrap.appendChild(h('div', { class: 'actions left' },
        testBtn,
        button('Sync apps', () => c.call('POST', 'command', null, { name: 'ApplicationIndexerSync' }).then(() => toast('Sync started'), (e) => toast('Sync failed: ' + e.message))),
        button('Add indexer', () => addIndexer(c, (msg) => { toast(msg); load(true); }), { icon: 'plus' }),
        button('Refresh', () => load(true), { icon: 'refresh' }),
        onEdit ? button('Change server', () => { el._back(); onEdit(); }) : null));
      wrap.appendChild(h('div', { style: 'height:36px' }));

      if (!list.length) wrap.appendChild(h('p', { class: 'soft', text: 'No indexers yet. Add one with the button above.' }));
      list.forEach((ix) => {
        const s = st[ix.id] || {};
        const t = tests[ix.id];
        const line = [
          (ix.protocol || '').replace(/^./, (x) => x.toUpperCase()), privacy(ix.privacy),
          (s.numberOfQueries || 0) + ' queries', (s.numberOfGrabs || 0) + ' grabs',
          s.averageResponseTime > 0 ? s.averageResponseTime + ' ms' : null,
        ].filter(Boolean).join(' · ');
        let warn = null;
        if (t && !t.ok) warn = t.problem || 'Test failed';
        else if (paused[ix.id]) warn = 'Paused after errors until ' + timeText(paused[ix.id]);
        const r = h('div', { class: 'irow f', tabindex: '-1', style: ix.enable ? null : 'opacity:.6' },
          h('div', { class: 'stext' },
            h('div', { class: 'stitle', text: ix.name + (t ? (t.ok ? '  ✓' : '  ✕') : '') }),
            h('div', { class: 'soft', text: (ix.enable ? 'On' : 'Off') + ' · ' + line }),
            warn ? h('div', { class: 'small', style: 'color:#FF8A80', text: warn }) : null));
        r.addEventListener('click', () => editIndexer(c, ix.id, (msg) => { toast(msg); load(true); }));
        wrap.appendChild(r);
      });
    };
    load();
  });
}

/** Pick one of a few values in a dialog: the button shows "Label: current". */
function choice(label, options, value, onPick) {
  const name = () => { const o = options.find((x) => x[0] === value); return o ? o[1] : 'None'; };
  const btn = button(label + ': ' + name(), () => {
    pickPanel(label, options, value, (v) => { value = v; onPick(v); btn.querySelector('.label').textContent = label + ': ' + name(); });
  });
  return btn;
}

function help(text) { return text ? h('p', { class: 'soft small', style: 'margin:-12px 0 24px;white-space:pre-line', text }) : document.createTextNode(''); }

/** Every indexer Prowlarr knows, to pick one from; then the same page as editing. */
function addIndexer(c, onSaved) {
  page('form', (el, close) => {
    const wrap = h('div', { class: 'formwrap' });
    el.appendChild(h('div', { class: 'dscroll', dataset: { marginY: '160' } }, wrap));
    wrap.appendChild(h('h1', { text: 'Add indexer' }));
    wrap.appendChild(spinner());
    const choices = Promise.all(['tag', 'appprofile', 'downloadclient'].map((p) => c.call('GET', p).catch(() => [])));
    c.call('GET', 'indexer/schema', null, null, 60000).then((all) => {
      all = (all || []).slice().sort((a, b) => (a.name || '').toLowerCase().localeCompare((b.name || '').toLowerCase()));
      const list = h('div'), note = h('p', { class: 'soft' });
      const fill = (words) => {
        const hit = all.filter((x) => (x.name || '').toLowerCase().indexOf(words.trim().toLowerCase()) >= 0);
        note.textContent = hit.length > 60 ? 'Showing 60 of ' + hit.length + '. Type part of the name to see others.' : hit.length ? '' : 'No matches.';
        clear(list);
        hit.slice(0, 60).forEach((x) => {
          const r = h('div', { class: 'irow f', tabindex: '-1' }, h('div', { class: 'stext' }, h('div', { class: 'stitle', text: x.name }),
            h('div', { class: 'soft', text: [(x.protocol || '').replace(/^./, (y) => y.toUpperCase()), privacy(x.privacy), x.language].filter(Boolean).join(' · ') })));
          r.addEventListener('click', () => choices.then(([tags, profiles, clients]) => page('form', (el2, close2) => {
            const w = h('div', { class: 'formwrap' });
            el2.appendChild(h('div', { class: 'dscroll', dataset: { marginY: '160' } }, w));
            const fresh = Object.assign({}, x, { id: 0, enable: true, priority: x.priority || 25, appProfileId: x.appProfileId || (profiles[0] && profiles[0].id) });
            form(c, fresh, tags || [], profiles || [], clients || [], w, close2, (msg) => { close(); onSaved(msg); });
          })));
          list.appendChild(r);
        });
      };
      clear(wrap);
      wrap.appendChild(h('h1', { text: 'Add indexer' }));
      wrap.appendChild(h('p', { class: 'soft', text: 'Pick one to fill in and add.' }));
      wrap.appendChild(h('div', { class: 'frow' }, field('Filter by name', '', { cls: 'long', onDone: fill })));
      wrap.appendChild(note); wrap.appendChild(list);
      fill('');
      focus(preferred(el));
    }, (e) => {
      clear(wrap);
      wrap.appendChild(h('h1', { text: 'Add indexer' }));
      wrap.appendChild(h('p', { text: "Couldn't load the list: " + e.message }));
      wrap.appendChild(h('div', { class: 'actions left' }, button('Close', close, { autofocus: true })));
      focus(preferred(el));
    });
  });
}

/** Prowlarr's edit dialog on one page: name, on/off, priority, sync profile, download client, tags and the site's own fields. */
function editIndexer(c, id, onSaved) {
  page('form', (el, close) => {
    const wrap = h('div', { class: 'formwrap' });
    el.appendChild(h('div', { class: 'dscroll', dataset: { marginY: '160' } }, wrap));
    wrap.appendChild(h('h1', { text: 'Edit indexer' }));
    wrap.appendChild(spinner());
    Promise.all([
      c.call('GET', 'indexer/' + id),
      c.call('GET', 'tag').catch(() => []),
      c.call('GET', 'appprofile').catch(() => []),
      c.call('GET', 'downloadclient').catch(() => []),
    ]).then(([ix, tags, profiles, clients]) => {
      clear(wrap);
      form(c, ix, tags || [], profiles || [], clients || [], wrap, close, onSaved);
      focus(preferred(el));
    }, (e) => {
      clear(wrap);
      wrap.appendChild(h('h1', { text: 'Edit indexer' }));
      wrap.appendChild(h('p', { text: "Couldn't load it: " + e.message }));
      wrap.appendChild(h('div', { class: 'actions left' }, button('Close', close, { autofocus: true })));
      focus(preferred(el));
    });
  });
}

function form(c, ix, allTags, profiles, clients, wrap, close, onSaved) {
  const def = ix.definitionName || ix.implementationName;
  wrap.appendChild(h('h1', { text: ix.name }));
  const about = [def && def.toLowerCase() !== (ix.name || '').toLowerCase() ? def : null, plain(ix.description)].filter(Boolean).join(' · ');
  if (about) wrap.appendChild(h('p', { class: 'soft', text: about }));

  const name = field('Name', ix.name, { cls: 'long' });
  const enabled = toggle('Enabled', ix.enable !== false);
  const prio = field('Priority (1 to 50)', ix.priority == null ? 25 : ix.priority, { type: 'number', cls: 'short' });
  let profileId = ix.appProfileId;
  let clientId = ix.downloadClientId || 0;
  const chosen = {};
  (ix.tags || []).forEach((t) => { chosen[t] = true; });
  const redirect = ix.supportsRedirect ? toggle('Redirect grabs to the site', !!ix.redirect) : null;

  wrap.appendChild(h('div', { class: 'frow' }, name));
  wrap.appendChild(h('div', { class: 'frow' }, enabled, prio, redirect));
  wrap.appendChild(help('Off keeps it in Prowlarr but stops searches and syncing it to Radarr and Sonarr. Lower priority wins when two indexers have the same release; 25 is the default.'));
  const picks = h('div', { class: 'frow' });
  if (profiles.length > 1) picks.appendChild(choice('Sync profile', profiles.map((p) => [p.id, p.name]), profileId, (v) => { profileId = v; }));
  if (clients.length) picks.appendChild(choice('Download client', [[0, "Prowlarr's default"]].concat(clients.map((x) => [x.id, x.name])), clientId, (v) => { clientId = v; }));
  if (picks.firstChild) wrap.appendChild(picks);
  if (allTags.length) {
    wrap.appendChild(h('h3', { style: 'font-size:30px;margin:12px 0 18px', text: 'Tags' }));
    const row = h('div', { class: 'frow' });
    allTags.forEach((t) => {
      const b = button(t.label || 'Tag ' + t.id, () => { chosen[t.id] = !chosen[t.id]; b.classList.toggle('on', !!chosen[t.id]); }, { cls: 'chip' + (chosen[t.id] ? ' on' : '') });
      row.appendChild(b);
    });
    wrap.appendChild(row);
    wrap.appendChild(help('Tags link the indexer to a proxy (such as FlareSolverr) or limit which apps get it.'));
  }

  // The site's own fields, in Prowlarr's order; advanced ones behind a switch.
  const values = {};
  const secrets = {};
  const inputs = [];
  const fieldEl = (f) => {
    const box = h('div', { class: 'fbox', style: 'margin:0 0 8px' });
    const hint = plain(f.helpText);
    let options = (f.selectOptions || []).map((o) => [o.value, o.name || String(o.value)]);
    if (!options.length && f.type === 'select' && /^baseurl$/i.test(f.name)) options = (ix.indexerUrls || []).map((u) => [u, u]);
    if (f.type === 'info') {
      box.appendChild(h('p', { class: 'soft small', text: plain(f.value) || hint || f.label }));
      return box;
    }
    if (f.type === 'checkbox') {
      box.appendChild(h('div', { class: 'frow', style: 'margin-bottom:12px' }, toggle(f.label, f.value === true, (v) => { values[f.name] = v; })));
      box.appendChild(help(hint));
      return box;
    }
    if (f.type === 'select' && options.length) {
      let cur = f.value == null ? options[0][0] : f.value;
      box.appendChild(h('div', { class: 'frow', style: 'margin-bottom:12px' }, choice(f.label, options, cur, (v) => { values[f.name] = v; })));
      box.appendChild(help(hint));
      return box;
    }
    const secret = f.value === HIDDEN;
    if (secret) secrets[f.name] = true;
    const input = field(f.label, secret || f.value == null ? '' : f.value, {
      type: f.type === 'password' ? 'password' : f.type === 'number' ? 'number' : 'text',
      cls: 'long', placeholder: secret ? 'Saved. Leave blank to keep it.' : '',
    });
    inputs.push([f, input]);
    box.appendChild(h('div', { class: 'frow', style: 'margin-bottom:12px' }, input));
    box.appendChild(help(hint));
    return box;
  };
  const shown = (ix.fields || []).filter((f) => f.hidden !== 'hidden' && (TEXT_TYPES.indexOf(f.type) >= 0 || f.type === 'checkbox' || f.type === 'select' || f.type === 'info'));
  wrap.appendChild(h('h3', { style: 'font-size:30px;margin:24px 0 18px', text: 'Site settings' }));
  shown.filter((f) => !f.advanced).forEach((f) => wrap.appendChild(fieldEl(f)));
  const adv = shown.filter((f) => f.advanced);
  const advBox = h('div', { style: 'display:none' });
  adv.forEach((f) => advBox.appendChild(fieldEl(f)));
  if (adv.length) {
    wrap.appendChild(h('div', { class: 'frow' }, toggle('Show advanced settings', false, (v) => { advBox.style.display = v ? '' : 'none'; })));
    wrap.appendChild(advBox);
  }

  const status = h('p', { class: 'soft' });
  let force = null;
  const collect = () => {
    inputs.forEach(([f, input]) => {
      const t = input.value;
      if (secrets[f.name] && !t.trim()) return; // keep the saved one
      if (f.type === 'number') {
        if (!t.trim()) { if (f.value != null) values[f.name] = null; return; }
        const n = Number(t.trim());
        values[f.name] = isNaN(n) ? t : n;
      } else if (t !== (f.value == null ? '' : String(f.value))) values[f.name] = t;
    });
  };
  const save = (forced) => {
    const p = Number(prio.value);
    if (!(p >= 1 && p <= 50) || Math.floor(p) !== p) { status.textContent = 'Priority must be a whole number from 1 to 50.'; return; }
    collect();
    const body = Object.assign({}, ix, {
      name: name.value.trim() || ix.name,
      enable: enabled.value,
      priority: p,
      downloadClientId: clientId,
      tags: Object.keys(chosen).filter((k) => chosen[k]).map(Number),
      fields: (ix.fields || []).map((f) => (Object.prototype.hasOwnProperty.call(values, f.name) ? Object.assign({}, f, { value: values[f.name] }) : f)),
    });
    if (profileId != null) body.appProfileId = profileId;
    if (redirect) body.redirect = redirect.value;
    status.textContent = forced ? 'Saving…' : 'Testing and saving…';
    if (force) { force.remove(); force = null; }
    c.call(ix.id ? 'PUT' : 'POST', ix.id ? 'indexer/' + ix.id : 'indexer', forced ? { forceSave: 'true' } : null, body).then(() => {
      close();
      onSaved((ix.id ? 'Saved ' : 'Added ') + body.name);
    }, (e) => {
      status.textContent = problem(e);
      // Prowlarr refused because its test failed: offer to save without the test, as its own page does.
      if (!forced && body.enable && e.status === 400) {
        force = button(ix.id ? 'Save anyway' : 'Add anyway', () => save(true));
        actions.appendChild(force);
      }
    });
  };
  const actions = h('div', { class: 'actions left' },
    button(ix.id ? 'Test and save' : 'Test and add', () => save(false), { kind: 'primary', icon: 'check' }),
    button('Cancel', close),
    ix.id ? button('Remove', () => confirmDialog('Remove ' + ix.name + '?', 'Prowlarr deletes it, and the next sync removes it from Radarr and Sonarr too.', 'Remove', () => {
      c.call('DELETE', 'indexer/' + ix.id).then(() => { close(); onSaved('Removed ' + ix.name); }, (e) => { status.textContent = "Couldn't remove it: " + e.message; });
    })) : null);
  wrap.appendChild(status);
  wrap.appendChild(actions);
}
