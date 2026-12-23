// Shared by the settings pages: headings, changes waiting to be saved, and forms built from what a server says it needs.
import { esc, on, draw, toast, close } from './ui.js';
import { flex, grow, icb, ic, t, B, inp, pick, line, sw, cols, dialog, cancel, primary, outl, linkb, mrow, menu, loading, box, tx } from './kit.js';
import { arrs, NAMES, use, stale } from './api.js';
import { linked } from './data.js';

export const head = (s, sub, right = '') => `<div style="${flex} gap: 12px; min-height: 44px; margin-bottom: ${sub ? 6 : 14}px"><h2 style="margin: 0; font-size: 24px; font-weight: 700; letter-spacing: -0.01em; white-space: nowrap">${esc(s)}</h2>${grow}${right}</div>${sub ? `<p style="margin: 0 0 18px; max-width: 760px; font-size: 15px; line-height: 22px; color: var(--sub)">${esc(sub)}</p>` : ''}`;
export const sep = (s, right = '', top = 30) => `<div style="${flex} gap: 12px; margin: ${top}px 0 4px; min-height: 36px"><h3 style="margin: 0; font-size: 16px; font-weight: 700; white-space: nowrap">${esc(s)}</h3>${grow}${right}</div>`;
export const para = (s, st = 'margin: 0 0 6px', c = 'var(--sub)') => `<p${c === 'var(--acc)' ? ` role="alert" data-key="e-${esc(s)}"` : ''} style="${st}; font-size: 14px; line-height: 21px; color: ${c}">${esc(s)}</p>`;
export const gap = (h) => `<div style="flex-shrink: 0; height: ${h}px"></div>`;
/** "+ Add folder": a link in the accent colour. */
export const add = (s, f) => B(ic('plus', 18) + `<span>${esc(s)}</span>`, `${flex} gap: 6px; height: 40px; font-size: 14px; font-weight: 600; color: var(--acc); white-space: nowrap; flex-shrink: 0`, { f });
export const more = (s, isOpen, f) => B(`<span>${esc(s)}</span>${ic('down', 16, isOpen ? 'transform: rotate(180deg)' : '')}`, `${flex} gap: 6px; height: 40px; font-size: 14px; font-weight: 600; color: var(--acc); white-space: nowrap; flex-shrink: 0`, { f, a: ` aria-expanded="${!!isOpen}"` });
/** A row that opens something. */
export const goLine = (s, sub, f, o = {}) => B(line(null, s, sub, ic('right', 18, 'color: var(--mut)'), o), 'width: 100%; display: block; text-align: left', { f });

export const both = () => ['radarr', 'sonarr'].filter(linked);
export const forWhat = (l) => (l.length > 1 ? 'Movies and shows' : l[0] === 'sonarr' ? 'Shows' : 'Movies');
export const clone = (o) => JSON.parse(JSON.stringify(o));
/** What went wrong with a request, or that it is still loading. Empty when [e] has its answer. */
export const waiting = (...e) => { const bad = e.find((x) => x.error && !x.data); return bad ? `<p style="margin: 20px 0; font-size: 15px; line-height: 22px; color: var(--sub)">${esc(bad.error.message)}</p>` : e.some((x) => !x.data) ? loading() : ''; };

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
export const saveB = (c, f, extra = () => false) => primary('', 'Save changes', { s: 40, p: 18, dis: !c.dirty() && !extra(), f: async () => { await (f || c.save)(); toast('Saved'); } });
/** Run when a page with unsaved changes is left. */
export const leaving = (c, name, hash, dirty = c.dirty()) => { if (dirty) toast(`Your changes in ${name} aren’t saved yet.`, ['Go back', () => { location.hash = hash; }], 8000); };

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
  }, { num, pw: f.type === 'password' || f.privacy === 'password' || f.privacy === 'apiKey', ph: hide ? 'Saved. Leave blank to keep it.' : o.ph || f.placeholder || '', unit: f.unit, help, x: o.x, live: o.live });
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

const multi = (label, list, sel, f, help) => {
  const text = list.filter((x) => sel.includes(x[0])).map((x) => x[1]).join(', ');
  return pickLike(label, text || 'None', (el) => menu(el, Math.max(240, el.offsetWidth), () => list.map(([k, n, sub], i) => mrow(null, n, box(sel.includes(k)), { sub, last: i === list.length - 1, a: ` role="menuitemcheckbox" aria-checked="${sel.includes(k)}"`, f: () => { const j = sel.indexOf(k); if (j < 0) sel.push(k); else sel.splice(j, 1); f(sel); } })).join('')), help);
};
export { multi };
const pickLike = (l, text, f, help) => `<div style="display: flex; flex-direction: column; gap: 7px; min-width: 0">${t(l, 14, 600, 'var(--sub)')}${B(`<span class="cut" style="flex-grow: 1; text-align: left; white-space: nowrap">${esc(text)}</span>${ic('down', 18, 'color: var(--mut)')}`, `width: 100%; ${flex} gap: 8px; height: 44px; padding: 0 12px 0 14px; border-radius: 12px; background: var(--soft); font-size: 15px`, { l: `${l}: ${text}`, f: (e, el) => f(el) })}${help ? `<span style="font-size: 13px; line-height: 18px; color: var(--mut)">${esc(help)}</span>` : ''}</div>`;

/** The fields of [m], in the server's own order: inputs two to a row, switches on their own line. */
export function fieldsForm(m, server, kind, o = {}) {
  const out = []; let run = [];
  const flushRun = () => { if (run.length) out.push(`<div style="padding: 8px 0">${cols(o.cols || 2, run.join(''))}</div>`); run = []; };
  const seen = (m.fields || []).filter((f) => (o.only ? o.only.includes(f.name) : !(o.skip || []).some((n) => n.toLowerCase() === f.name.toLowerCase())) && f.hidden !== 'hidden' && !(f.hidden === 'hiddenIfNotSet' && !f.value) && (o.advanced === undefined || !!f.advanced === o.advanced));
  seen.forEach((f) => {
    const help = [plain(f.helpText), plain(f.helpTextWarning)].filter(Boolean).join(' ');
    if (f.type === 'info') { flushRun(); const s = plain(f.value) || help; if (s) out.push(para(s, 'margin: 8px 0; white-space: pre-line', 'var(--mut)')); return; }
    if (f.type === 'checkbox') { flushRun(); out.push(line(null, nice(f.label), help, sw(f.value === true, nice(f.label), (v) => { f.value = v; }), { min: help ? 60 : 52 })); return; }
    if (f.type === 'oAuth') { flushRun(); out.push(`<div style="padding: 10px 0">${outl(ic('user', 18), nice(f.label) || 'Sign in', { f: () => signInTo(m, f, server, kind) })}</div>`); return; }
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
export const tagPick = (label, servers, sel, f, help) => { const l = allTags(servers); return l.length ? multi(label, l.map((x) => [x, x]), sel, f, help) : inp(label, sel.join(', '), (v) => f(v.split(',').map((s) => s.trim().toLowerCase()).filter(Boolean)), { ph: 'None', help }); };

// ---- choosing a folder on the server
export function browse(server, start, title, done, extra) {
  let path = start || '/', at = null, err = '', typed = path;
  const load = async (p) => { try { at = await arrs[server].get('filesystem', { path: p, allowFoldersWithoutTrailingSlashes: true, includeFiles: false }); path = typed = p; err = ''; } catch (e) { err = e.message; } draw(); };
  load(path);
  dialog(() => ({
    title, w: 600,
    body: inp('Folder on the server', typed, (v) => { typed = v; }, { enter: () => load(typed), err: err || undefined, help: `As ${NAMES[server]} sees it` })
      + `<div class="scroll" style="height: 320px; margin-top: 14px; border-top: 1px solid var(--line)">${!at ? loading() : (at.parent ? mrow('back', 'Up one folder', '', { f: () => load(at.parent) }) : '') + (at.directories || []).map((d) => mrow('folder', d.name, ic('right', 16, 'color: var(--mut)'), { f: () => load(d.path) })).join('') + ((at.directories || []).length ? '' : `<div style="padding: 16px 0">${t('No folders in here', 14, 500, 'var(--mut)')}</div>`)}</div>` + (extra ? extra() : ''),
    foot: grow + cancel() + primary('', 'Use this folder', { f: async () => { await done(typed.replace(/(.)\/+$/, '$1')); close(); } }),
  }));
}
export const count = (n) => tx(String(n), 14, 500, 'var(--mut)');
export { icb, linkb, on };
