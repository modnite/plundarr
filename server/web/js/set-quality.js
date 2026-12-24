// Settings, Quality: profiles, custom formats and file sizes. Radarr and Sonarr each have their own; here they are one list by name.
import { esc, on, draw, toast, close, plural } from './ui.js';
import { ic, flex, grow, t, B, outl, primary, small, icb, inp, pick, cols, line, sw, seg, two, table, dialog, cancel, ask, menu, rows, linkb } from './kit.js';
import { arrs, use, stale } from './api.js';
import { S } from './data.js';
import { replace } from './shell.js';
import { head, gap, para, add, more, both, clone, waiting, fieldsForm } from './set-kit.js';

const MOVIES = 'radarr', SHOWS = 'sonarr', KIND = { radarr: 'Movies', sonarr: 'Shows' };
const tabs = (v) => seg([['', 'Profiles', '#/settings/quality'], ['formats', 'Custom formats', '#/settings/quality/formats'], ['sizes', 'File sizes', '#/settings/quality/sizes']], v, (k) => replace('#/settings/quality' + (k ? '/' + k : '')), { x: 'width: 420px; margin-bottom: 20px' });

// ======== profiles
/** Sonarr calls Radarr's "Remux-1080p" "Bluray-1080p Remux". */
const norm = (n) => String(n || '').replace(/^Bluray-(\d+p) Remux$/, 'Remux-$1');
const nameOf = (it) => norm(it.quality ? it.quality.name : it.name);
const idOf = (it) => (it.quality ? it.quality.id : it.id);
const subs = (it) => (it.quality ? [] : (it.items || []).map((x) => norm(x.quality.name)).reverse());
const best = (p) => [...p.items].reverse();
const allowed = (p) => best(p).filter((x) => x.allowed);
const cutName = (p) => { const x = p.items.find((y) => idOf(y) === p.cutoff) || p.items.find((y) => (y.items || []).some((q) => q.quality && q.quality.id === p.cutoff)); return x ? nameOf(x) : ''; };
const state = { sel: '', side: '', draft: null, adv: false };

export function profiles() {
  const l = new Map();
  both().forEach((s) => (use(s, 'qualityprofile', null, 60000).data || []).forEach((p) => { const e = l.get(p.name) || { name: p.name, at: {} }; e.at[s] = p; l.set(p.name, e); }));
  const n = { radarr: {}, sonarr: {} };
  (S.movies || []).forEach((x) => { n.radarr[x.raw.qualityProfileId] = (n.radarr[x.raw.qualityProfileId] || 0) + 1; });
  (S.shows || []).forEach((x) => { n.sonarr[x.raw.qualityProfileId] = (n.sonarr[x.raw.qualityProfileId] || 0) + 1; });
  return [...l.values()].map((e) => ({ ...e, on: Object.keys(e.at), used: Object.keys(e.at).map((s) => [s, n[s][e.at[s].id] || 0]) }));
}
const usedText = (e) => { const p = e.used.filter((x) => x[1]).map(([s, n]) => plural(n, s === MOVIES ? 'movie' : 'show')); return p.join(' · ') || 'Not used'; };
/** Where the two copies of a profile disagree: [[what, Radarr, Sonarr]]. Only what both servers know counts. */
export function differences(e) {
  const a = e.at.radarr, b = e.at.sonarr, out = [];
  if (!a || !b) return out;
  const row = (n, x, y) => { if (x !== y) out.push([n, x, y]); };
  row('Upgrades', a.upgradeAllowed ? 'On' : 'Off', b.upgradeAllowed ? 'On' : 'Off');
  row('Stop upgrading at', cutName(a), cutName(b));
  row('Lowest score allowed', String(a.minFormatScore), String(b.minFormatScore));
  row('Stop at score', String(a.cutoffFormatScore), String(b.cutoffFormatScore));
  const flat = (p) => { const m = {}; p.items.forEach((x) => { (x.quality ? [nameOf(x)] : subs(x)).forEach((n) => { m[n] = x.allowed; }); }); return m; }, x = flat(a), y = flat(b);
  Object.keys(x).filter((n) => n in y && n !== 'Unknown').reverse().forEach((n) => row(n, x[n] ? 'Allowed' : 'Not allowed', y[n] ? 'Allowed' : 'Not allowed'));
  const oa = allowed(a).map(nameOf).filter((n) => allowed(b).some((z) => nameOf(z) === n)), ob = allowed(b).map(nameOf).filter((n) => oa.includes(n));
  if (oa.join() !== ob.join()) out.push(['Order', oa.join(', '), ob.join(', ')]);
  const sc = (p) => { const m = {}; (p.formatItems || []).forEach((f) => { m[f.name] = f.score; }); return m; }, f = sc(a), g = sc(b);
  Object.keys(f).filter((n) => n in g).forEach((n) => row(`Score of ${n}`, String(f[n]), String(g[n])));
  return out;
}
/** The profile being edited: a copy of each server's, changed together unless they are set differently and one side is picked. */
function draftOf(e) {
  const diff = e.on.length > 1 && differences(e).length > 0;
  if (!diff) state.side = ''; else if (!state.side) state.side = MOVIES;
  if (!state.draft || state.draft.key !== e.name) state.draft = { key: e.name, at: clone(e.at), name: e.name, on: e.on, was: JSON.stringify([e.at, e.name, e.on]), diff };
  return state.draft;
}
const sides = (d) => (d.diff ? [state.side] : d.on.filter((s) => d.at[s]));
const changed = () => { const d = state.draft; return !!d && (d.fresh || JSON.stringify([d.at, d.name, d.on]) !== d.was); };

function setAllowed(d, key, v) {
  sides(d).forEach((s) => {
    const p = d.at[s], x = p.items.find((y) => nameOf(y) === key);
    if (!x) return;
    x.allowed = v; (x.items || []).forEach((q) => { q.allowed = v; });
    const a = allowed(p);
    if (!v && a.length && !a.some((y) => idOf(y) === p.cutoff)) p.cutoff = idOf(a[0]);
  });
}
/** Puts [key] where [other] is. Both are names, so each server moves its own entry. */
function moveTo(d, key, other, below) {
  sides(d).forEach((s) => {
    const l = d.at[s].items, i = l.findIndex((x) => nameOf(x) === key);
    if (i < 0) return;
    const [x] = l.splice(i, 1);
    let j = l.findIndex((y) => nameOf(y) === other);
    if (j < 0) { l.splice(i, 0, x); return; }
    if (!below) j += 1; // lists are kept worst first, so "above" is after
    l.splice(j, 0, x);
  });
}
const setCut = (d, key) => sides(d).forEach((s) => { const x = d.at[s].items.find((y) => nameOf(y) === key); if (x) d.at[s].cutoff = idOf(x); });
const setAll = (d, f, v) => sides(d).forEach((s) => { d.at[s][f] = v; });
function ungroup(d, key) { sides(d).forEach((s) => { const l = d.at[s].items, i = l.findIndex((x) => nameOf(x) === key), g = l[i]; if (!g || g.quality) return; l.splice(i, 1, ...g.items.map((q) => ({ ...q, items: [], allowed: g.allowed }))); if (d.at[s].cutoff === g.id) d.at[s].cutoff = g.items[g.items.length - 1].quality.id; }); }
/** Counts two neighbours as equally good. */
function group(d, key, other) {
  sides(d).forEach((s) => {
    const p = d.at[s], l = p.items, a = l.find((x) => nameOf(x) === key), b = l.find((x) => nameOf(x) === other);
    if (!a || !b) return;
    const parts = l.filter((x) => x === a || x === b).flatMap((x) => (x.quality ? [{ quality: x.quality, items: [], allowed: true }] : x.items.map((q) => ({ ...q, allowed: true })))), at = l.indexOf(b);
    const g = { name: [a, b].find((x) => !x.quality) ? nameOf([a, b].find((x) => !x.quality)) : parts.map((q) => q.quality.name).reverse().join(' or '), id: Math.max(1000, ...l.map((x) => (x.quality ? 0 : x.id))) + 1, items: parts, allowed: true };
    l.splice(at, 1, g); l.splice(l.indexOf(a), 1);
    if ([a, b].some((x) => idOf(x) === p.cutoff)) p.cutoff = g.id;
  });
}

// ---- dragging a row by its handle
let drag = null;
document.addEventListener('pointerdown', (e) => {
  const g = e.target.closest && e.target.closest('[data-grip]');
  if (!g || !state.draft) return;
  e.preventDefault();
  drag = { key: g.getAttribute('data-grip'), id: e.pointerId }; draw();
});
document.addEventListener('pointermove', (e) => {
  if (!drag || e.pointerId !== drag.id) return;
  const rowsEl = [...document.querySelectorAll('[data-q]')], over = rowsEl.find((r) => { const b = r.getBoundingClientRect(); return e.clientY >= b.top && e.clientY < b.bottom; });
  if (!over) return;
  const k = over.getAttribute('data-q');
  if (k === drag.key) return;
  const from = rowsEl.findIndex((r) => r.getAttribute('data-q') === drag.key), to = rowsEl.indexOf(over), b = over.getBoundingClientRect(), half = b.top + b.height / 2;
  if (from < to ? e.clientY > half : e.clientY < half) { moveTo(state.draft, drag.key, k, from < to); draw(); }
});
['pointerup', 'pointercancel'].forEach((k) => document.addEventListener(k, () => { if (drag) { drag = null; draw(); } }));

async function saveProfile() {
  const d = state.draft, name = d.name.trim();
  if (!name) throw new Error('Give the profile a name.');
  for (const s of both()) {
    if (d.on.includes(s)) {
      const p = { ...d.at[s], name };
      if (!allowed(p).length) throw new Error('Allow at least one quality.');
      const r = p.id ? await arrs[s].put('qualityprofile/' + p.id, p) : await arrs[s].post('qualityprofile', p);
      d.at[s] = { ...p, id: r.id };
    } else if (d.at[s] && d.at[s].id) { await arrs[s].del('qualityprofile/' + d.at[s].id); delete d.at[s]; }
  }
  await stale(...both().map((s) => s + '/qualityprofile'));
  state.sel = name; state.draft = null;
  toast('Saved');
}
/** Makes [s]'s copy of a profile say what [from] says, as far as [s] knows the same qualities. */
function carry(from, to) {
  const out = { ...to, upgradeAllowed: from.upgradeAllowed, minFormatScore: from.minFormatScore, cutoffFormatScore: from.cutoffFormatScore, minUpgradeFormatScore: from.minUpgradeFormatScore }, pool = new Map();
  to.items.forEach((x) => (x.quality ? [x] : x.items).forEach((q) => pool.set(norm(q.quality.name), q)));
  const items = []; let gid = 1000;
  from.items.forEach((x) => {
    const qs = (x.quality ? [x] : x.items).map((q) => pool.get(norm(q.quality.name))).filter(Boolean);
    qs.forEach((q) => pool.delete(norm(q.quality.name)));
    if (!qs.length) return;
    if (qs.length === 1) items.push({ quality: qs[0].quality, items: [], allowed: x.allowed }); else items.push({ name: x.name, id: ++gid, items: qs.map((q) => ({ quality: q.quality, items: [], allowed: x.allowed })), allowed: x.allowed });
  });
  out.items = [...[...pool.values()].map((q) => ({ quality: q.quality, items: [], allowed: false })), ...items];
  const cut = out.items.find((y) => nameOf(y) === cutName(from)) || out.items.find((y) => subs(y).includes(cutName(from))) || [...out.items].reverse().find((y) => y.allowed);
  out.cutoff = idOf(cut);
  const sc = {}; (from.formatItems || []).forEach((f) => { sc[f.name] = f.score; });
  out.formatItems = (to.formatItems || []).map((f) => ({ ...f, score: f.name in sc ? sc[f.name] : f.score }));
  return out;
}
export function compare(e) {
  const l = differences(e), fix = async (from, to) => { await arrs[to].put('qualityprofile/' + e.at[to].id, carry(e.at[from], e.at[to])); await stale(to + '/qualityprofile'); state.draft = null; close(); toast(`${e.name} is now the same for movies and shows`); };
  dialog(() => ({
    title: 'Radarr and Sonarr disagree', w: 680, sub: `The profile ${e.name} is set up differently in each. Pick which one to use. Nothing changes until you do.`,
    body: `<div class="scroll" style="max-height: 420px">${table('minmax(0, 1.3fr) minmax(0, 1fr) minmax(0, 1fr)', [e.name, 'Radarr', 'Sonarr'], l.map(([n, a, b]) => [[t(n, 15, 600)], a, b]))}</div>`,
    foot: outl('', 'Keep both as they are', { f: () => close() }) + grow + outl('', 'Use Sonarr for both', { f: () => fix(SHOWS, MOVIES) }) + primary('', 'Use Radarr for both', { f: () => fix(MOVIES, SHOWS) }),
  }));
}
async function newProfile() {
  const at = {}; for (const s of both()) at[s] = await arrs[s].get('qualityprofile/schema');
  if (at.radarr && at.sonarr) at.sonarr = carry(at.radarr, at.sonarr);
  Object.values(at).forEach((p) => { p.name = ''; if (!p.items.some((x) => x.allowed)) p.items.forEach((x) => { if (/1080p/.test(nameOf(x)) && !/Remux/.test(nameOf(x))) { x.allowed = true; (x.items || []).forEach((q) => { q.allowed = true; }); } }); p.cutoff = idOf(allowed(p)[0]); p.upgradeAllowed = true; });
  state.sel = ' new'; state.side = ''; state.draft = { key: ' new', at, name: '', on: both(), fresh: true, diff: false, was: '' };
}
async function removeProfile(e) {
  if (e.used.some((x) => x[1])) { toast('Give its movies and shows another profile first.'); return; }
  if (!await ask(`Delete ${e.name}?`, 'It is removed from Radarr and Sonarr.', 'Delete')) return;
  for (const s of e.on) await arrs[s].del('qualityprofile/' + e.at[s].id);
  state.sel = ''; state.draft = null; await stale(...both().map((s) => s + '/qualityprofile'));
}
const select = async (name) => { if (changed() && state.draft.key !== name && !await ask('Leave without saving?', `Your changes to ${state.draft.name || 'the new profile'} are lost.`, 'Leave')) return; state.sel = name; state.side = ''; state.draft = null; state.adv = false; };
const profB = (n, s, isOn, f) => B(two(n, s), `width: 100%; ${flex} height: 68px; padding: 0 16px; border-radius: 16px; text-align: left; ${isOn ? 'background: var(--soft)' : ''}`, { f, a: isOn ? ' aria-current="true"' : '' });
function profilesView() {
  const load = both().map((s) => use(s, 'qualityprofile', null, 60000)), w = waiting(...load), top = head('Quality', '', primary('', 'Save changes', { s: 40, p: 18, dis: !changed(), f: saveProfile })) + tabs('');
  if (w) return top + w;
  const all = profiles().sort((a, b) => b.used.reduce((n, x) => n + x[1], 0) - a.used.reduce((n, x) => n + x[1], 0)), fresh = state.sel === ' new' && state.draft && state.draft.fresh;
  const e = fresh ? null : all.find((x) => x.name === state.sel) || all[0];
  if (!e && !fresh) return top + para('No profiles yet.');
  const d = fresh ? state.draft : draftOf(e), at = sides(d), p = d.at[at[0]], list = best(p).filter((x) => nameOf(x) !== 'Unknown' || x.allowed), num = (f) => ({ v: p[f], set: (v) => setAll(d, f, v == null ? 0 : v) });
  const lang = d.at.radarr && at.includes(MOVIES) ? (use(MOVIES, 'language', null, 36e5).data || []) : [];
  const rowMenu = (x, i) => (ev, el) => menu(el, 270, () => rows([
    i > 0 && ['up', 'Move up', () => moveTo(d, nameOf(x), nameOf(list[i - 1]), false)], i < list.length - 1 && ['down', 'Move down', () => moveTo(d, nameOf(x), nameOf(list[i + 1]), true)],
    x.quality || !x.items ? null : ['lists', 'Split into separate rows', () => ungroup(d, nameOf(x))], i > 0 && ['link', 'As good as the one above', () => group(d, nameOf(x), nameOf(list[i - 1]))]]), { align: 'right' });
  return top + `<div style="display: grid; grid-template-columns: 250px minmax(0, 1fr); gap: 40px"><div>${all.map((x) => profB(x.name, usedText(x), !fresh && x === e, () => select(x.name))).join('')}${fresh ? profB(d.name || 'New profile', 'Not saved yet', true) : ''}<div style="padding: 8px 16px">${add('New profile', async () => { if (changed() && !await ask('Leave without saving?', `Your changes to ${state.draft.name || 'the new profile'} are lost.`, 'Leave')) return; await newProfile(); })}</div></div><div data-key="p-${esc(d.key)}">`
    + (d.diff ? `<div style="${flex} gap: 14px; margin-bottom: 18px">${seg([[MOVIES, 'Movies'], [SHOWS, 'Shows']], state.side, (v) => { state.side = v; }, { x: 'width: 190px' })}${t('Set up differently for each', 14, 500, 'var(--mut)')}${grow}${small('Compare', { f: () => compare(e) })}</div>` : '')
    + cols(2, inp('Name', d.name, (v) => { d.name = v; }, { live: true }) + pick('Used for', d.on.length > 1 ? 'both' : d.on[0], [...(both().length > 1 ? [['both', 'Movies and shows']] : []), ...both().map((s) => [s, KIND[s]])], async (v) => { const on2 = v === 'both' ? both() : [v]; for (const s of on2) if (!d.at[s]) d.at[s] = { ...carry(p, await arrs[s].get('qualityprofile/schema')), name: d.name }; d.on = on2; }, { dis: d.diff }))
    + line(null, 'Upgrade when a better copy appears', '', sw(p.upgradeAllowed, 'Upgrade when a better copy appears', (v) => setAll(d, 'upgradeAllowed', v)), { min: 60 }) + gap(14)
    + cols(3, pick('Stop upgrading at', cutName(p), allowed(p).map((x) => [nameOf(x), nameOf(x)]), (v) => setCut(d, v), { dis: !p.upgradeAllowed }) + inp('Lowest score allowed', num('minFormatScore').v, num('minFormatScore').set, { num: true, live: true }) + inp('Stop at score', num('cutoffFormatScore').v, num('cutoffFormatScore').set, { num: true, live: true }))
    + `<div style="${flex} margin: 22px 0 4px">${t('Allowed, best first', 14, 600, 'var(--mut)')}${grow}${t('Drag to change the order', 13, 500, 'var(--mut)')}</div>`
    + list.map((x, i) => { const n = nameOf(x), s = subs(x); return `<div data-key="q-${esc(n)}" data-q="${esc(n)}" class="row${drag && drag.key === n ? ' drag' : ''}" style="${flex} gap: 14px; height: 40px; contain-intrinsic-size: auto 41px; ${i === list.length - 1 ? '' : 'border-bottom: 1px solid var(--line)'}"><span aria-hidden="true" data-grip="${esc(n)}" style="color: var(--mut); ${flex} height: 40px">${ic('grip', 18)}</span>${t(n, 15, x.allowed ? 600 : 500, x.allowed ? 'var(--fg)' : 'var(--mut)')}${s.length ? t(s.join(', '), 13, 500, 'var(--mut)') : ''}${grow}<span class="hov2">${icb('more', `Move ${n}`, { s: 32, g: 18, f: rowMenu(x, i) })}</span>${sw(x.allowed, n, (v) => setAllowed(d, n, v))}</div>`; }).join('')
    + `<div style="${flex} padding-top: 14px">${more('Advanced', state.adv, () => { state.adv = !state.adv; })}</div>`
    + (state.adv ? cols(2, (lang.length ? pick('Movie language', p.language ? p.language.id : -1, lang.map((x) => [x.id, x.name]), (v) => { d.at.radarr.language = lang.find((x) => x.id === v); }) : '') + inp('Smallest score step for an upgrade', p.minUpgradeFormatScore, (v) => setAll(d, 'minUpgradeFormatScore', v == null ? 1 : v), { num: true, live: true })) + (fresh ? '' : `<div style="padding-top: 18px">${outl(ic('trash', 18), 'Delete profile', { f: () => removeProfile(e) })}</div>`) : '') + '</div></div>';
}

// ======== custom formats
function formats() {
  const l = new Map();
  both().forEach((s) => (use(s, 'customformat', null, 60000).data || []).forEach((f) => { const e = l.get(f.name) || { name: f.name, at: {} }; e.at[s] = f; l.set(f.name, e); }));
  return [...l.values()].sort((a, b) => a.name.localeCompare(b.name));
}
const matches = (f) => (f.specifications || []).map((x) => (x.negate && !/^not /i.test(x.name) ? 'not ' : '') + x.name).join(', ');
const scoreOf = (p, name) => { const f = p && (p.formatItems || []).find((x) => x.name === name); return f ? f.score : null; };
const cols4 = { pick: null };
async function setScore(e, name, v) {
  for (const s of e.on) {
    const p = await arrs[s].get('qualityprofile/' + e.at[s].id), f = (p.formatItems || []).find((x) => x.name === name);
    if (f && f.score !== v) { f.score = v; await arrs[s].put('qualityprofile/' + p.id, p); }
  }
  state.draft = null;
  await stale(...e.on.map((s) => s + '/qualityprofile'));
}
const flatName = (s) => String(s || '').toLowerCase().replace(/[^a-z0-9]/g, '').replace(/^television$/, 'tv').replace(/^webdl$/, 'web').replace(/remux$/, 'raw');
/** A condition from one server, for the other: numbers behind names (languages, sources) are not the same in both. */
function carrySpec(x, from, to) {
  const a = (from || []).find((y) => y.implementation === x.implementation), b = (to || []).find((y) => y.implementation === x.implementation);
  if (!b) return null;
  const out = { ...clone(b), name: x.name, negate: x.negate, required: x.required };
  for (const f of out.fields) {
    const src = (x.fields || []).find((y) => y.name === f.name), sch = a && a.fields.find((y) => y.name === f.name);
    if (!src) continue;
    if (f.selectOptions && f.selectOptions.length && sch && sch.selectOptions) {
      const o = sch.selectOptions.find((y) => String(y.value) === String(src.value)), z = o && f.selectOptions.find((y) => flatName(y.name) === flatName(o.name));
      if (!z) return null;
      f.value = z.value;
    } else f.value = src.value;
  }
  return out;
}
const schemas = async () => { const o = {}; for (const s of both()) o[s] = await arrs[s].get('customformat/schema'); return o; };
async function saveFormat(name, inName, specs, home, onFor, ids) {
  const sch = await schemas(), body = {};
  for (const s of onFor) {
    const l = s === home ? specs : specs.map((x) => { const y = carrySpec(x, sch[home], sch[s]); if (!y) throw new Error(`${s === SHOWS ? 'Sonarr' : 'Radarr'} doesn’t know the condition “${x.name}”. Use this format for ${KIND[home].toLowerCase()} only.`); return y; });
    body[s] = { ...(ids[s] ? { id: ids[s] } : {}), name, includeCustomFormatWhenRenaming: inName, specifications: l.map((x) => { const y = clone(x); delete y.presets; return y; }) };
  }
  for (const s of onFor) { if (ids[s]) await arrs[s].put('customformat/' + ids[s], body[s]); else await arrs[s].post('customformat', body[s]); }
  for (const s of Object.keys(ids)) if (!onFor.includes(s)) await arrs[s].del('customformat/' + ids[s]);
  await stale(...both().flatMap((s) => [s + '/customformat', s + '/qualityprofile']));
  state.draft = null;
}
function editSpec(x, server, done, remove) {
  const m = clone(x);
  dialog(() => ({
    title: m.implementationName, w: 540,
    body: cols(1, inp('Name', m.name, (v) => { m.name = v; })) + gap(10) + fieldsForm(m, server, 'customformat', { cols: 1 }) + line(null, 'Must match', 'Otherwise one of the same kind is enough', sw(m.required, 'Must match', (v) => { m.required = v; })) + line(null, 'Turn it around', 'Matches releases that don’t have this', sw(m.negate, 'Turn it around', (v) => { m.negate = v; }), { last: 1 }),
    foot: (remove ? outl(ic('trash', 18), 'Remove', { f: () => { close(); remove(); } }) : '') + grow + cancel() + primary('', 'Done', { f: () => { if (!m.name) m.name = m.implementationName; close(); done(m); } }),
  }));
}
function editFormat(e) {
  const home = e ? Object.keys(e.at)[0] : both()[0], f = e ? clone(e.at[home]) : { name: '', specifications: [], includeCustomFormatWhenRenaming: false }, ids = {};
  if (e) Object.keys(e.at).forEach((s) => { ids[s] = e.at[s].id; });
  let onFor = e ? Object.keys(e.at) : both(), msg = '';
  const addSpec = async (ev, el) => { const l = await arrs[home].get('customformat/schema'); menu(el, 260, () => rows(l.map((x) => [null, x.implementationName, () => editSpec({ ...x, name: '' }, home, (m) => { f.specifications.push(m); })]))); };
  dialog(() => ({
    title: e ? 'Edit format' : 'New format', w: 600,
    body: cols(2, inp('Name', f.name, (v) => { f.name = v; }) + pick('Used for', onFor.length > 1 ? 'both' : onFor[0], [...(both().length > 1 ? [['both', 'Movies and shows']] : []), ...both().map((s) => [s, KIND[s]])], (v) => { onFor = v === 'both' ? both() : [v]; }))
      + `<div style="${flex} margin: 20px 0 2px">${t('Matches a release with', 14, 600, 'var(--mut)')}</div>` + (f.specifications.map((x, i) => line(null, (x.negate && !/^not /i.test(x.name) ? 'Not: ' : '') + x.name, [x.implementationName, specText(x), x.required ? 'must match' : ''].filter(Boolean).join(' · '), icb('edit', 'Edit ' + x.name, { g: 19, f: () => editSpec(x, home, (m) => { f.specifications[i] = m; }, () => { f.specifications.splice(i, 1); }) }), { min: 58 })).join('') || para('Add at least one condition.', 'margin: 8px 0'))
      + `<div style="padding-top: 6px">${add('Add a condition', addSpec)}</div>` + line(null, 'Put its name in file names', 'Where the naming has {Custom Formats}', sw(f.includeCustomFormatWhenRenaming, 'Put its name in file names', (v) => { f.includeCustomFormatWhenRenaming = v; }), { last: 1 }) + (msg ? para(msg, 'margin: 10px 0 0; font-weight: 600', 'var(--acc)') : ''),
    foot: (e ? outl(ic('trash', 18), 'Delete', { f: async () => { if (!await ask(`Delete ${e.name}?`, 'Its scores in your profiles go too.', 'Delete')) return; for (const s of Object.keys(ids)) await arrs[s].del('customformat/' + ids[s]); await stale(...both().flatMap((s) => [s + '/customformat', s + '/qualityprofile'])); state.draft = null; close(); } }) + outl('', 'Copy', { tip: 'Copies the format as text, to share or import elsewhere', f: async () => { await copyText(JSON.stringify(exported(f), null, 2)); toast('Copied. Paste it under Import anywhere.'); } }) : '') + grow + cancel() + primary('', 'Save', { f: async () => { msg = ''; if (!f.name.trim() || !f.specifications.length) { msg = 'It needs a name and at least one condition.'; return; } try { await saveFormat(f.name.trim(), f.includeCustomFormatWhenRenaming, f.specifications, home, onFor, ids); } catch (x) { msg = x.message; return; } close(); toast('Saved'); } }),
  }));
}
export async function copyText(s) { try { await navigator.clipboard.writeText(s); } catch (e) { const a = document.createElement('textarea'); a.value = s; a.style.position = 'fixed'; document.body.append(a); a.select(); document.execCommand('copy'); a.remove(); } }
const specText = (x) => (x.fields || []).filter((f) => f.value != null && f.value !== '' && f.value !== false).map((f) => { const o = (f.selectOptions || []).find((y) => String(y.value) === String(f.value)); return o ? o.name : String(f.value); }).join(' to ').slice(0, 60);
const exported = (f) => ({ name: f.name, includeCustomFormatWhenRenaming: f.includeCustomFormatWhenRenaming, specifications: f.specifications.map((x) => ({ name: x.name, implementation: x.implementation, negate: x.negate, required: x.required, fields: Object.fromEntries((x.fields || []).map((y) => [y.name, y.value])) })) });
function importFormats() {
  let text = '', from = both()[0], msg = '';
  dialog(() => ({
    title: 'Import formats', w: 620, sub: 'Paste one format or a list of them, as copied from here, Radarr, Sonarr or TRaSH Guides.',
    body: `<textarea data-first aria-label="Format as text" spellcheck="false" placeholder="{ &quot;name&quot;: … }"${on('i', (e, el) => { text = el.value; })} style="height: 260px; resize: vertical; box-sizing: border-box; width: 100%; padding: 14px; border-radius: 12px; border: 1px solid var(--line); outline: 0; background: var(--soft); color: var(--fg); font: 13px/19px ui-monospace, Consolas, monospace">${esc(text)}</textarea>` + (both().length > 1 ? `<div style="padding-top: 16px">${pick('It was made for', from, both().map((s) => [s, s === MOVIES ? 'Radarr' : 'Sonarr']), (v) => { from = v; }, { help: 'It is added to both where both know its conditions.' })}</div>` : '') + (msg ? para(msg, 'margin: 12px 0 0; font-weight: 600', 'var(--acc)') : ''),
    foot: grow + cancel() + primary('', 'Import', { f: async () => {
      let l; msg = '';
      try { l = JSON.parse(text); } catch (e) { msg = 'That isn’t a format. Copy the whole text, from { to }.'; return; }
      l = Array.isArray(l) ? l : [l];
      const sch = await schemas(), have = formats(); let n = 0;
      for (const f of l) {
        if (!f || !f.name || !Array.isArray(f.specifications)) { msg = 'One of them has no name or conditions.'; return; }
        const specs = f.specifications.map((x) => { const s = sch[from].find((y) => y.implementation === x.implementation); if (!s) throw new Error(`${x.implementation} isn’t a condition this version knows.`); const get = (k) => (Array.isArray(x.fields) ? (x.fields.find((y) => y.name === k) || {}).value : (x.fields || {})[k]); return { ...clone(s), name: x.name, negate: !!x.negate, required: !!x.required, fields: s.fields.map((y) => ({ ...y, value: get(y.name) === undefined ? y.value : get(y.name) })) }; });
        const fits = both().filter((s) => s === from || specs.every((x) => carrySpec(x, sch[from], sch[s]))), old = have.find((x) => x.name === f.name), ids = {};
        if (old) fits.forEach((s) => { if (old.at[s]) ids[s] = old.at[s].id; });
        await saveFormat(f.name, !!f.includeCustomFormatWhenRenaming, specs, from, fits, ids); n++;
      }
      close(); toast(`Imported ${plural(n, 'format')}`);
    } }),
  }));
}
function formatsView() {
  const w = waiting(...both().flatMap((s) => [use(s, 'customformat', null, 60000), use(s, 'qualityprofile', null, 60000)])), top = head('Quality', '', outl('', 'Import', { s: 40, p: 16, f: importFormats }) + primary(ic('plus', 18), 'New format', { s: 40, p: 18, f: () => editFormat() })) + tabs('formats');
  if (w) return top + w;
  const all = profiles().sort((a, b) => b.used.reduce((n, x) => n + x[1], 0) - a.used.reduce((n, x) => n + x[1], 0)), shown = (cols4.pick ? all.filter((p) => cols4.pick.includes(p.name)) : all.slice(0, 3)).slice(0, 4), l = formats();
  return top + `<div style="${flex} gap: 16px; margin: 0 0 10px"><p style="margin: 0; font-size: 15px; line-height: 22px; color: var(--sub)">A release gets the score of every format it matches. The highest total wins.</p>${grow}${all.length > 3 ? linkb('Choose profiles', { f: (e, el) => menu(el, 260, () => rows(all.map((p) => [shown.includes(p) ? 'check' : null, p.name, () => { const now = shown.map((x) => x.name); cols4.pick = now.includes(p.name) ? now.filter((x) => x !== p.name) : [...now, p.name].slice(-4); }, { stay: true, a: ` role="menuitemcheckbox" aria-checked="${shown.includes(p)}"` }])), { align: 'right' }) }) : ''}</div>`
    + (l.length ? table(`minmax(0, 1.5fr) minmax(0, 2fr) ${shown.map(() => '110px ').join('')}44px`, ['Format', 'Matches', ...shown.map((p) => p.name), ''], l.map((f) => {
      const row = [[two(f.name, Object.keys(f.at).length < both().length ? `${KIND[Object.keys(f.at)[0]]} only` : '')], matches(Object.values(f.at)[0]), ...shown.map((p) => {
        const s = p.on.filter((x) => f.at[x]).map((x) => scoreOf(p.at[x], f.name)).filter((x) => x != null), mixed = s.length > 1 && s[0] !== s[1];
        return s.length ? [`<input class="score" type="number" aria-label="Score of ${esc(f.name)} in ${esc(p.name)}" value="${mixed ? '' : s[0]}" placeholder="${mixed ? s.join(' / ') : ''}"${on('g', (e, el) => { if (el.value !== '') return setScore(p, f.name, Math.round(Number(el.value))); })}>`] : '–';
      }), [icb('edit', 'Edit ' + f.name, { g: 19, f: () => editFormat(f) })]];
      row.key = 'cf-' + f.name; return row;
    }), { rh: 62 }) : para('No formats yet. Make one to prefer or avoid releases by what is in their name.', 'margin: 18px 0'));
}

// ======== file sizes
const size = { side: MOVIES, ch: {} };
const MIN = { radarr: 120, sonarr: 45 }, TOP = { radarr: 100, sonarr: 30 }; // minutes the sizes are shown for, and the GB at the end of the line
const gb = (s, mb) => (mb || 0) * MIN[s] / 1024, posOf = (s, mb) => (mb == null ? 1000 : Math.round(Math.sqrt(Math.min(1, gb(s, mb) / TOP[s])) * 1000));
const nice = (g) => (g < 10 ? Math.round(g * 10) / 10 : Math.round(g)), text = (g) => (g <= 0 ? 'Any' : `${nice(g)} GB`);
const fromPos = (s, p) => { const g = (p / 1000) ** 2 * TOP[s]; return nice(g) * 1024 / MIN[s]; };
function sizesView() {
  if (!both().includes(size.side)) size.side = both()[0];
  const s = size.side, e = use(s, 'qualitydefinition', null, 60000), dirty = Object.keys(size.ch).length > 0;
  const saveSizes = async () => {
    for (const x of both()) {
      const mine = Object.keys(size.ch).filter((k) => k.startsWith(x + ':')); if (!mine.length) continue;
      const l = await arrs[x].get('qualitydefinition');
      l.forEach((d) => { const c = size.ch[x + ':' + d.id]; if (!c) return; d.minSize = c.lo; d.maxSize = c.hi; if (d.preferredSize != null) d.preferredSize = Math.max(c.lo, c.hi == null ? d.preferredSize : Math.min(d.preferredSize, c.hi - 1)); if (c.best !== undefined) d.preferredSize = c.best; });
      await arrs[x].put('qualitydefinition/update', l); await stale(x + '/qualitydefinition');
      mine.forEach((k) => delete size.ch[k]);
    }
    toast('Saved');
  };
  const top = head('Quality', '', primary('', 'Save changes', { s: 40, p: 18, dis: !dirty, f: saveSizes })) + tabs('sizes') + `<div style="${flex} gap: 16px; margin-bottom: 10px"><p style="margin: 0; font-size: 15px; line-height: 22px; color: var(--sub)">Releases outside the range are skipped. Sizes are for a two hour movie or a 45 minute episode.</p>${grow}${both().length > 1 ? seg([[MOVIES, 'Movies'], [SHOWS, 'Shows']], s, (v) => { size.side = v; }, { x: 'width: 190px' }) : ''}</div>`;
  return top + (waiting(e) || table('150px minmax(0, 1fr) 90px 90px', ['Quality', '', 'Smallest', 'Largest'], [...e.data].sort((a, b) => b.weight - a.weight).filter((d) => d.quality.name !== 'Unknown').map((d) => {
    const k = s + ':' + d.id, c = size.ch[k] || { lo: d.minSize || 0, hi: d.maxSize == null || d.maxSize === 0 ? null : d.maxSize }, a = posOf(s, c.lo), b = posOf(s, c.hi), n = norm(d.quality.name);
    const set = (o) => { const x = { ...c, ...o }; if (x.lo === (d.minSize || 0) && x.hi === (d.maxSize || null)) delete size.ch[k]; else size.ch[k] = x; draw(); };
    const row = [[t(n, 15, 600)], [`<span class="duo"><span style="position: absolute; width: 100%; height: 4px; border-radius: 2px; background: var(--line)"></span><span style="position: absolute; left: ${a / 10}%; width: ${Math.max(0, b - a) / 10}%; height: 4px; border-radius: 2px; background: var(--accent)"></span><input type="range" min="0" max="1000" value="${a}" aria-label="Smallest for ${esc(n)}" aria-valuetext="${text(gb(s, c.lo))}"${on('i', (ev, el) => { const p = Math.min(Number(el.value), b - 10); if (p !== Number(el.value)) el.value = p; set({ lo: fromPos(s, p) }); })}><input type="range" min="0" max="1000" value="${b}" aria-label="Largest for ${esc(n)}" aria-valuetext="${c.hi == null ? 'No limit' : text(gb(s, c.hi))}"${on('i', (ev, el) => { const p = Math.max(Number(el.value), a + 10); if (p !== Number(el.value)) el.value = p; set({ hi: p >= 995 ? null : fromPos(s, p) }); })}></span>`], text(gb(s, c.lo)), c.hi == null ? 'No limit' : text(gb(s, c.hi))];
    row.key = k; return row;
  }), { rh: 56 }));
}

export const quality = {
  close() { if (changed() || Object.keys(size.ch).length) toast('Your changes in Quality aren’t saved yet.', ['Go back', () => { location.hash = changed() ? '#/settings/quality' : '#/settings/quality/sizes'; }], 8000); },
  view: (args) => (args[0] === 'formats' ? formatsView() : args[0] === 'sizes' ? sizesView() : profilesView()),
};
