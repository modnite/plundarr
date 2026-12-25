// Shared by the settings pages: headings, changes waiting to be saved, and forms built from what a server says it needs.
import { esc, on, draw, toast, close } from './ui.js';
import { flex, ic, t, B, bb, inp, pickBox, pick, line, sw, cols, dialog, cancel, primary, outl, linkb, icb, mrow, menu, choose, loading, box, hd, lab, prose, empty, gap, go, GL } from './kit.js';
import { arrs, NAMES, use, stale } from './api.js';
import { linked } from './data.js';

export const head = (s, sub, right = '') => hd(s, right, sub);
export const sep = (s, right = '', top = 18) => lab(s, right, `margin: ${top}px 0 4px; min-height: 42px`);
export const para = (s, st = '', c = 'var(--sub)') => (c === 'var(--bad)' ? `<p role="alert" data-key="e-${esc(s)}" style="margin: 12px 0 0; ${st}; font-size: 16px; line-height: 1.45; color: ${c}">${esc(s)}</p>` : prose(s, `color: ${c}; ${st}`));
/** What went wrong, under a form. */
export const bad = (s) => (s ? para(s, '', 'var(--bad)') : '');
export { gap };
export const add = (s, f) => bb('plus', s, { f });
/** A line that shows more of a form under itself. */
export const more = (s, isOpen, f) => line(null, s, '', '', { f, r2: ic('down', 16, `color: var(--faint); ${isOpen ? 'transform: rotate(180deg)' : ''}`, '', 2), a: ` aria-expanded="${!!isOpen}"` });
/** A row that opens something. */
export const goLine = (s, sub, f, o = {}) => line(null, s, sub, '', { f, ...o });
/** A line with a choice: the present one on the right, the others in a list. */
export const cho = (g, s, sub, v, opts, set, o = {}) => { const x = opts.find((y) => y[0] === v), text = o.text || (x ? x[1] : o.ph || 'Choose'); return line(g, s, sub, '', { v: text, a: ` aria-label="${esc(s)}: ${esc(text)}"`, f: (e, el) => choose(el, opts, v, set, { align: 'right', w: 320, ...o }), ...o.line }); };
/** A line with a number, typed in a question of its own. show(n) says it in words. */
export const numLine = (s, sub, v, show, set, o = {}) => line(null, s, sub, '', { v: v == null ? '' : show(v), f: () => { let x = v; const ok = () => { close(); return set(x || 0); }; dialog(() => ({ title: s, w: 460, body: inp('', x, (n) => { x = n; }, { l: s, num: true, unit: o.unit, enter: ok, help: o.help === undefined ? sub : o.help }), foot: primary('check', 'Done', { f: ok }) + cancel() })); } });

export const both = () => ['radarr', 'sonarr'].filter(linked);
export const forWhat = (l) => (l.length > 1 ? 'Movies and shows' : l[0] === 'sonarr' ? 'Shows' : 'Movies');
export const clone = (o) => JSON.parse(JSON.stringify(o));
/** What went wrong with a request, or that it is still loading. Empty when [e] has its answer. */
export const waiting = (...e) => { const no = e.find((x) => x.error && !x.data); return no ? empty('Nothing came back', no.error.message) : e.some((x) => !x.data) ? loading() : ''; };

// ---- one setting that lives in both Radarr and Sonarr
/** Settings changed on a page but not saved. Only what was changed is written, so where the two differ they stay as they are. */
export function changes() {
  let ch = {};
  const at = (s, p, f) => `${s}|${p}|${f}`;
  const read = (s, p, f) => { const d = use(s, p, null, 60000).data, o = Array.isArray(d) ? d.find((x) => x.id === 1) : d; return at(s, p, f) in ch ? ch[at(s, p, f)] : o ? o[f] : undefined; };
  return {
    get: (p, f, on = both()) => read(on[0], p, f),
    differs: (p, f, on = both()) => on.length > 1 && JSON.stringify(read(on[0], p, f)) !== JSON.stringify(read(on[1], p, f)),
    set: (p, f, v, on = both()) => { on.forEach((s) => { const d = use(s, p, null, 60000).data, o = Array.isArray(d) ? d.find((x) => x.id === 1) : d; if (o && JSON.stringify(o[f]) === JSON.stringify(v)) delete ch[at(s, p, f)]; else ch[at(s, p, f)] = v; }); draw(); },
    dirty: () => Object.keys(ch).length > 0,
    drop: () => { ch = {}; },
    async save() {
      const jobs = {};
      Object.keys(ch).forEach((k) => { const [s, p, f] = k.split('|'); ((jobs[s + '|' + p] = jobs[s + '|' + p] || {})[f] = ch[k]); });
      for (const k of Object.keys(jobs)) {
        const [s, p] = k.split('|'), one = p === 'delayprofile' ? p + '/1' : p, now = await arrs[s].get(one);
        await arrs[s].put(p + '/' + now.id, { ...now, ...jobs[k] });
        Object.keys(jobs[k]).forEach((f) => delete ch[at(s, p, f)]);
        await stale(`${s}/${p}`);
      }
    },
  };
}
export const DIFFER = 'Movies and shows are set differently. Changing it sets both.';
/** The bar under a page with changes that still have to be saved. */
export const saveBar = (dirty, save, undo) => (dirty ? `<div class="savebar" style="${flex} gap: 10px; min-height: 64px; padding: 0 10px 0 20px; border-radius: 20px; margin-top: 22px"><span style="flex: 1; min-width: 0; font-size: 16.5px; font-weight: 500">Your changes aren’t saved yet</span>${bb('', 'Undo', { f: undo })}${bb('check', 'Save changes', { on: 1, f: async () => { await save(); toast('Saved'); } })}</div>` : '');
/** Asked when a page with unsaved changes is left. */
export const leaving = (dirty, what, hash, save, undo) => {
  if (!dirty) return;
  const stay = () => { close(); location.hash = hash; };
  setTimeout(() => dialog(() => ({ title: 'Save your changes?', w: 500, sub: `You changed ${what}.`, foot: primary('check', 'Save', { f: async () => { await save(); close(); toast('Saved'); } }) + outl('', 'Don’t save', { f: () => { undo(); close(); } }) + outl('', 'Stay here', { f: stay }) }), { firm: true }), 0);
};

// ---- forms from a list of fields
export const HIDDEN = '********';
/** The servers' help texts carry a little HTML. Show them as plain text. */
export const plain = (s) => (s ? (new DOMParser().parseFromString(String(s).replace(/<br\s*\/?>/gi, '\n'), 'text/html').body.textContent || '').trim() : '');
export const fieldOf = (m, n) => (m.fields || []).find((f) => f.name.toLowerCase() === n.toLowerCase());
export const valueOf = (m, n) => { const f = fieldOf(m, n); return f ? f.value : undefined; };
export const setField = (m, n, v) => { const f = fieldOf(m, n); if (f) f.value = v; };
export const secret = (f) => f.value === HIDDEN || f.kept;
const nice = (s) => String(s || '').replace(/\bUrl\b/g, 'URL').replace(/\bApi\b/g, 'API').replace(/API Key/g, 'API key');
/** An input for a field, by its type. */
export function fieldInput(f, o = {}) {
  const num = f.type === 'number', hide = secret(f), help = o.help === undefined ? [plain(f.helpText), plain(f.helpTextWarning)].filter(Boolean).join(' ') : o.help;
  return inp(o.label || nice(f.label), hide && f.value === HIDDEN ? '' : f.value, (v) => {
    if (f.value === HIDDEN) f.kept = true;
    f.value = f.kept && !v ? HIDDEN : v;
  }, { num, pw: f.type === 'password' || f.privacy === 'password' || f.privacy === 'apiKey', ph: hide ? 'Saved on the server' : o.ph || f.placeholder || '', unit: f.unit, help, x: o.x, live: o.live });
}
const lists = new Map();
function optionsFrom(m, f, server, kind) {
  const key = [server, kind, m.implementation, f.name].join('/');
  const e = lists.get(key) || {};
  if (!e.asked) { e.asked = true; lists.set(key, e); arrs[server].post(`${kind}/action/${f.selectOptionsProviderAction}`, m).then((r) => { e.list = (r && (r.options || r.devices)) || []; }, (x) => { e.error = x.message; }).finally(draw); }
  return e;
}
/** Asks again for the choices a server offers, such as after signing in or changing an address. */
export const freshOptions = () => lists.clear();

const multi = (label, list, sel, f, help, o = {}) => {
  const text = list.filter((x) => sel.includes(x[0])).map((x) => x[1]).join(', ');
  return pickBox(label, text || o.ph || 'None', (el) => menu(el, Math.max(260, el.offsetWidth), () => list.map(([k, n, sub]) => mrow(null, n, box(sel.includes(k)), { sub, a: ` role="menuitemcheckbox" aria-checked="${sel.includes(k)}"`, f: () => { const j = sel.indexOf(k); if (j < 0) sel.push(k); else sel.splice(j, 1); f(sel); } })).join('')), { help });
};
export { multi };

/** The fields of [m], in the server's own order: inputs two to a row, switches on their own line. */
export function fieldsForm(m, server, kind, o = {}) {
  const out = []; let run = o.first ? [o.first] : [];
  const flushRun = () => { if (run.length) out.push(`<div style="padding: 7px 0">${cols(o.cols || 2, run.join(''))}</div>`); run = []; };
  const seen = (m.fields || []).filter((f) => (o.only ? o.only.includes(f.name) : !(o.skip || []).some((n) => n.toLowerCase() === f.name.toLowerCase())) && f.hidden !== 'hidden' && !(f.hidden === 'hiddenIfNotSet' && !f.value) && (o.advanced === undefined || !!f.advanced === o.advanced));
  seen.forEach((f) => {
    const help = [plain(f.helpText), plain(f.helpTextWarning)].filter(Boolean).join(' ');
    if (f.type === 'info') { flushRun(); const s = plain(f.value) || help; if (s) out.push(para(s, 'margin: 8px 0; white-space: pre-line')); return; }
    if (f.type === 'checkbox') { flushRun(); out.push(line(null, nice(f.label), help, sw(f.value === true, nice(f.label), (v) => { f.value = v; }))); return; }
    if (f.type === 'oAuth') { flushRun(); out.push(`<div style="padding: 10px 0">${outl('user', nice(f.label) || 'Sign in', { f: () => signInTo(m, f, server, kind) })}</div>`); return; }
    if (f.type === 'keyValueList') { run.push(inp(nice(f.label), (f.value || []).map((x) => `${x.key}=${x.value}`).join(', '), (v) => { f.value = v.split(',').map((s) => s.trim()).filter(Boolean).map((s) => { const i = s.indexOf('='); return i < 0 ? { key: s, value: '' } : { key: s.slice(0, i).trim(), value: s.slice(i + 1).trim() }; }); }, { help: help || 'Such as Name=value, Other=value', ph: 'Name=value' })); return; }
    let opts = (f.selectOptions || []).map((x) => [x.value, x.name || String(x.value), plain(x.hint)]);
    if (!opts.length && f.type === 'select' && /^baseurl$/i.test(f.name) && m.indexerUrls) opts = m.indexerUrls.map((u) => [u, u]);
    if (!opts.length && f.selectOptionsProviderAction) { const e = optionsFrom(m, f, server, kind); if (e.list) opts = e.list.map((x) => [x.value === undefined ? x.id : x.value, x.name || String(x.value), plain(x.hint)]); }
    if (opts.length && (Array.isArray(f.value) || f.type === 'device')) { if (!Array.isArray(f.value)) f.value = f.value ? [f.value] : []; run.push(multi(nice(f.label), opts, f.value, (v) => { f.value = v; }, help)); return; }
    if (opts.length) { if (f.value == null) f.value = opts[0][0]; run.push(pick(nice(f.label), f.value, opts, (v) => { f.value = v; }, { help })); return; }
    if (f.type === 'tag' || f.type === 'device' || Array.isArray(f.value)) { const nums = Array.isArray(f.value) && f.value.length && f.value.every((x) => typeof x === 'number'); run.push(inp(nice(f.label), (f.value || []).join(', '), (v) => { f.value = v.split(',').map((s) => s.trim()).filter(Boolean).map((s) => (nums && !isNaN(s) ? Number(s) : s)); }, { help: help || 'Separate more than one with commas' })); return; }
    run.push(fieldInput(f));
  });
  flushRun();
  return out.join('');
}
export const hasFields = (m, advanced, skip = []) => (m.fields || []).some((f) => !!f.advanced === advanced && f.hidden !== 'hidden' && f.type !== 'info' && !skip.some((n) => n.toLowerCase() === f.name.toLowerCase()));
/** A copy of [m] ready to send: without this page's own notes. */
export const clean = (m) => { const o = clone(m); (o.fields || []).forEach((f) => delete f.kept); delete o.presets; return o; };

/** Signs in at another site (Trakt, Plex and so on) in a new window and puts the keys it hands back in the form. */
async function signInTo(m, f, server, kind) {
  const act = (name, p) => arrs[server].post(`${kind}/action/${name}`, clean(m), p), callbackUrl = `${location.origin}/oauth.html`;
  const w = window.open('about:blank', 'plundarr-signin', 'width=720,height=800');
  if (!w) { toast('Your browser blocked the sign-in window. Allow it for this page and try again.'); return; }
  try {
    let first = await act(f.value || 'startOAuth', { callbackUrl });
    if (!first.oauthUrl) {
      const r = await fetch(first.url, { method: first.method || 'GET', headers: first.headers || {}, body: first.data || undefined }).then((x) => x.json());
      first = await act('continueOAuth', { ...flat(r), callbackUrl });
    }
    w.location = first.oauthUrl;
    const back = await new Promise((res, rej) => {
      const ch = new BroadcastChannel('plundarr-signin'), end = (fn, v) => { ch.close(); clearInterval(t0); fn(v); };
      ch.onmessage = (e) => end(res, e.data);
      const from = Date.now(), t0 = setInterval(() => { if (Date.now() - from > 6e5) end(rej, new Error('The sign-in took too long.')); }, 1000);
    });
    const got = await act('getOAuthToken', { ...flat(first), ...back });
    Object.keys(got || {}).forEach((k) => { const x = fieldOf(m, k); if (x) { x.value = got[k]; } });
    freshOptions();
    toast('Signed in');
  } catch (e) { w.close(); throw e; }
}
const flat = (o) => { const r = {}; Object.keys(o || {}).forEach((k) => { if (typeof o[k] !== 'object') r[k] = o[k]; }); return r; };

/** Test-and-save with a second button to save anyway when the server's own test says no. [st] keeps the message. */
export const saveProvider = (server, kind, m, force) => (m.id ? arrs[server].put(`${kind}/${m.id}`, clean(m), force ? { forceSave: true } : null, { timeout: 90000 }) : arrs[server].post(kind, clean(m), force ? { forceSave: true } : null, { timeout: 90000 }));
/** True when the server only has doubts, so the save can be pushed through. */
export const mild = (e) => e.code === 400 && Array.isArray(e.body) && e.body.length > 0 && e.body.every((x) => x.isWarning || x.severity === 'warning');

// ---- tags, by name, in every server
export const tagsOf = (server) => use(server, 'tag', null, 60000).data || [];
export function allTags(servers = both()) { const l = new Map(); servers.forEach((s) => tagsOf(s).forEach((x) => l.set(x.label, [...(l.get(x.label) || []), s]))); return [...l.keys()].sort(); }
export const tagNames = (server, ids) => (ids || []).map((i) => (tagsOf(server).find((x) => x.id === i) || {}).label).filter(Boolean);
/** The ids of [names] on [server]. Makes the ones that aren't there yet. */
export async function tagIds(server, names) {
  const out = [];
  for (const n of names) { let x = (await arrs[server].get('tag')).find((y) => y.label.toLowerCase() === n.toLowerCase()); if (!x) x = await arrs[server].post('tag', { label: n }); out.push(x.id); }
  await stale(server + '/tag');
  return out;
}
export const tagPick = (label, servers, sel, f, help) => { const l = allTags(servers); return l.length ? multi(label, l.map((x) => [x, x]), sel, f, '', { ph: help || 'None' }) : inp(label, sel.join(', '), (v) => f(v.split(',').map((s) => s.trim().toLowerCase()).filter(Boolean)), { ph: help || 'None' }); };

// ---- choosing a folder on the server
export function browse(server, start, title, done, extra) {
  let path = start || '/', at = null, err = '', typed = path;
  const load = async (p) => { try { at = await arrs[server].get('filesystem', { path: p, allowFoldersWithoutTrailingSlashes: true, includeFiles: false }); path = typed = p; err = ''; } catch (e) { err = e.message; } draw(); };
  load(path);
  dialog(() => ({
    title, w: 500,
    body: `<div style="${flex} gap: 12px; min-height: 42px">${bb('back', 'Up one', { dis: !at || !at.parent, f: () => load(at.parent) })}<div style="flex: 1; min-width: 0">${inp('', typed, (v) => { typed = v; }, { l: `Folder on the server, as ${NAMES[server]} sees it`, enter: () => load(typed) })}</div></div>${bad(err)}`
      + `<div class="scroll" style="height: 260px; margin: 8px -14px 0">${!at ? loading() : (at.directories || []).map((d) => mrow('folder', d.name, go, { h2: 50, f: () => load(d.path) })).join('') || t('No folders in here', 16, 400, 'var(--mut)', 'display: block; padding: 14px')}</div>` + (extra ? extra() : ''),
    foot: primary('check', 'Use this folder', { f: async () => { await done(typed.replace(/(.)\/+$/, '$1')); close(); } }) + cancel(),
  }));
}
export { icb, linkb, on, B, GL };
