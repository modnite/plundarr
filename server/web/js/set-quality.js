// Settings, Quality: profiles, custom formats and file sizes. Radarr and Sonarr each have their own; here they are one list by name.
import { esc, on, draw, toast, close, plural } from './ui.js';
import { phone, t, B, bb, outl, primary, inp, pick, cols, line, sw, words, val, two, go, table, dialog, cancel, ask, menu, rows, backB, empty } from './kit.js';
import { arrs, use, stale } from './api.js';
import { S } from './data.js';
import { replace } from './shell.js';
import { head, gap, bad, more, both, clone, waiting, fieldsForm, saveBar, leaving } from './set-kit.js';

const MOVIES = 'radarr', SHOWS = 'sonarr', KIND = { radarr: 'Movies', sonarr: 'Shows' };
/** The three parts of the page, with the buttons of the open one. */
const top = (v, right = '') => head('Quality') + `<div class="tabs">${words([['', 'Profiles'], ['formats', 'Custom formats'], ['sizes', 'File sizes']], v, (k) => replace('#/settings/quality' + (k ? '/' + k : '')), { l: 'Quality', x: 'flex: 1' })}${right}</div>`;
const forKinds = (l) => (l.length > 1 ? 'Movies and shows' : l[0] === SHOWS ? 'Shows' : l[0] ? 'Movies' : 'Not used');

// ======== profiles
/** Sonarr calls Radarr's "Remux-1080p" "Bluray-1080p Remux". */
const norm = (n) => String(n || '').replace(/^Bluray-(\d+p) Remux$/, 'Remux-$1');
const nameOf = (it) => norm(it.quality ? it.quality.name : it.name);
const idOf = (it) => (it.quality ? it.quality.id : it.id);
const subs = (it) => (it.quality ? [] : (it.items || []).map((x) => norm(x.quality.name)).reverse());
const best = (p) => [...p.items].reverse();
const allowed = (p) => best(p).filter((x) => x.allowed);
const cutName = (p) => { const x = p.items.find((y) => idOf(y) === p.cutoff) || p.items.find((y) => (y.items || []).some((q) => q.quality && q.quality.id === p.cutoff)); return x ? nameOf(x) : ''; };
const state = { side: '', draft: null, adv: false };
const P1 = '#/settings/quality/profile/';

export function profiles() {
  const l = new Map();
  both().forEach((s) => (use(s, 'qualityprofile', null, 60000).data || []).forEach((p) => { const e = l.get(p.name) || { name: p.name, at: {} }; e.at[s] = p; l.set(p.name, e); }));
  const n = { radarr: {}, sonarr: {} };
  (S.movies || []).forEach((x) => { n.radarr[x.raw.qualityProfileId] = (n.radarr[x.raw.qualityProfileId] || 0) + 1; });
  (S.shows || []).forEach((x) => { n.sonarr[x.raw.qualityProfileId] = (n.sonarr[x.raw.qualityProfileId] || 0) + 1; });
  return [...l.values()].map((e) => ({ ...e, on: Object.keys(e.at), used: Object.keys(e.at).map((s) => [s, n[s][e.at[s].id] || 0]) }));
}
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
const changed = () => { const d = state.draft; return !!d && (JSON.stringify([d.at, d.name, d.on]) !== d.was); };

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
  state.draft = null;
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
    title: 'Radarr and Sonarr disagree', w: 580, sub: `The profile ${e.name} is set up differently in each. Pick which one to use. Nothing changes until you do.`,
    body: table('minmax(0, 1.4fr) minmax(0, 1fr) minmax(0, 1fr)', ['', 'Radarr', 'Sonarr'], l, { rh: 46 }) + `<div class="foot" style="padding: 0">${primary('film', 'Use Radarr for both', { f: () => fix(MOVIES, SHOWS) })}${outl('tv', 'Use Sonarr for both', { f: () => fix(SHOWS, MOVIES) })}</div>`,
    foot: outl('', 'Keep both as they are', { f: () => close() }),
  }));
}
async function newProfile() {
  const at = {}; for (const s of both()) at[s] = await arrs[s].get('qualityprofile/schema');
  if (at.radarr && at.sonarr) at.sonarr = carry(at.radarr, at.sonarr);
  Object.values(at).forEach((p) => { p.name = ''; if (!p.items.some((x) => x.allowed)) p.items.forEach((x) => { if (/1080p/.test(nameOf(x)) && !/Remux/.test(nameOf(x))) { x.allowed = true; (x.items || []).forEach((q) => { q.allowed = true; }); } }); p.cutoff = idOf(allowed(p)[0]); p.upgradeAllowed = true; });
  state.side = ''; state.draft = { key: ' new', at, name: '', on: both(), fresh: true, diff: false, was: JSON.stringify([at, '', both()]) };
  location.hash = P1 + '%20new';
}
async function removeProfile(e) {
  if (e.used.some((x) => x[1])) { toast('Give its movies and shows another profile first.'); return; }
  if (!await ask(`Delete ${e.name}?`, 'It is removed from Radarr and Sonarr.', ['trash', 'Delete'], { keep: 'Keep it' })) return;
  for (const s of e.on) await arrs[s].del('qualityprofile/' + e.at[s].id);
  state.draft = null; await stale(...both().map((s) => s + '/qualityprofile')); replace('#/settings/quality');
}
const byUse = (a, b) => b.used.reduce((n, x) => n + x[1], 0) - a.used.reduce((n, x) => n + x[1], 0);
function profilesView() {
  const w = waiting(...both().map((s) => use(s, 'qualityprofile', null, 60000))), all = w ? [] : profiles().sort(byUse);
  return top('', bb('plus', 'New profile', { f: newProfile })) + (w || (all.length ? table('minmax(0, 260fr) minmax(0, 210fr) minmax(150px, 200fr) minmax(70px, 180fr)', ['Name', 'Used for', 'Upgrades', ''], all.map((x) => {
    const p = x.at[x.on[0]], diff = x.on.length > 1 && differences(x).length > 0, n = x.used.filter((y) => y[1]);
    const row = [x.name, [`<span title="${esc(n.map(([s, k]) => plural(k, s === MOVIES ? 'movie' : 'show')).join(', '))}" style="font-size: 15.5px; color: var(--lt)">${forKinds(n.map((y) => y[0]))}</span>`], p.upgradeAllowed ? 'Until ' + cutName(p) : 'Off', [`<span style="display: flex; gap: 8px; margin-left: auto">${diff ? bb('', 'Compare', { l: `Compare ${x.name} in Radarr and Sonarr`, f: () => compare(x) }) : ''}${bb('', 'Edit', { l: 'Edit ' + x.name, h: P1 + encodeURIComponent(x.name) })}</span>`]];
    row.key = x.name; return row;
  }), { rh: 63 }) : empty('No profiles yet', 'A profile says which copies are good enough.')));
}
/** One profile: its choices on the left, the qualities it takes on the right. */
function profileView(name) {
  const w = waiting(...both().map((s) => use(s, 'qualityprofile', null, 60000))), up = `<div style="margin-bottom: 14px">${backB('Quality', '#/settings/quality')}</div>`;
  if (w) return up + w;
  const fresh = name === ' new' && state.draft && state.draft.fresh, e = fresh ? null : profiles().find((x) => x.name === name);
  if (!e && !fresh) return up + empty('This profile is gone', 'It was renamed or deleted.');
  const d = fresh ? state.draft : draftOf(e), at = sides(d), p = d.at[at[0]], list = best(p).filter((x) => nameOf(x) !== 'Unknown' || x.allowed), num = (l, f, o) => inp(l, p[f], (v) => setAll(d, f, v == null ? 0 : v), { num: true, live: true, ...o });
  const lang = d.at.radarr && at.includes(MOVIES) ? (use(MOVIES, 'language', null, 36e5).data || []) : [];
  const move = (x, i) => { const n = nameOf(x), b = (s, dis, f) => bb('', s, { s: 38, p: 10, z: 14, r: 11, dis, l: `Move ${n} ${s.toLowerCase()}`, f }); return b('Up', !i, () => moveTo(d, n, nameOf(list[i - 1]), false)) + b('Down', i === list.length - 1, () => moveTo(d, n, nameOf(list[i + 1]), true)); };
  return up + (d.diff ? `<div style="display: flex; align-items: center; gap: 14px; margin-bottom: 10px">${words([[MOVIES, 'Movies'], [SHOWS, 'Shows']], state.side, (v) => { state.side = v; }, { l: 'Movies or shows' })}${t('Set up differently for each', 15, 400, 'var(--mut)', 'flex: 1')}${bb('', 'Compare', { f: () => compare(e) })}</div>` : '')
    + `<div data-key="p-${esc(d.key)}" class="profile"><div>`
    + cols(1, inp('Name', d.name, (v) => { d.name = v; }, { live: true }) + pick('Used for', d.on.length > 1 ? 'both' : d.on[0], [...(both().length > 1 ? [['both', 'Movies and shows']] : []), ...both().map((s) => [s, KIND[s]])], async (v) => { const on2 = v === 'both' ? both() : [v]; for (const s of on2) if (!d.at[s]) d.at[s] = { ...carry(p, await arrs[s].get('qualityprofile/schema')), name: d.name }; d.on = on2; }, { dis: d.diff }))
    + line(null, 'Upgrade when a better copy appears', '', sw(p.upgradeAllowed, 'Upgrade when a better copy appears', (v) => setAll(d, 'upgradeAllowed', v)), { min: 64 })
    + cols(1, pick('Stop upgrading at', cutName(p), allowed(p).map((x) => [nameOf(x), nameOf(x)]), (v) => setCut(d, v), { dis: !p.upgradeAllowed }) + (lang.length ? pick('Movie language', p.language ? p.language.id : -1, lang.map((x) => [x.id, x.name]), (v) => { d.at.radarr.language = lang.find((x) => x.id === v); }) : '')
      + cols(2, num('Lowest score', 'minFormatScore') + num('Stop at score', 'cutoffFormatScore') + num('Smallest upgrade', 'minUpgradeFormatScore', { help: 'How much higher a score must be' }))) + (fresh ? '' : `<div style="padding-top: 18px">${bb('trash', 'Delete profile', { f: () => removeProfile(e) })}</div>`)
    + `</div><div><div style="font-size: 15px; font-weight: 500; color: var(--lt); margin-bottom: 6px">Best at the top</div>`
    + list.map((x, i) => { const n = nameOf(x), s = subs(x); return `<div data-key="q-${esc(n)}">${line(null, n, s.length ? s.join(', ') : '', move(x, i) + sw(x.allowed, n, (v) => setAllowed(d, n, v)), { min: 52, w: x.allowed ? 500 : 400, c: x.allowed ? '' : 'var(--mut)', x: 'gap: 9px' })}${state.adv ? `<div style="display: flex; gap: 8px; padding: 0 0 8px">${i ? bb('link', 'As good as the one above', { s: 36, z: 14, r: 11, l: `Make ${n} as good as the one above`, f: () => group(d, n, nameOf(list[i - 1])) }) : ''}${s.length ? bb('', 'Split up', { s: 36, z: 14, r: 11, l: `Split up ${n}`, f: () => ungroup(d, n) }) : ''}</div>` : ''}</div>`; }).join('')
    + more('Count some as equally good', state.adv, () => { state.adv = !state.adv; }) + `</div></div>` + saveBar(changed(), saveNow(e), undoP(fresh));
}
const saveNow = (e) => async () => { const n = state.draft.name.trim(), was = e && e.name; await saveProfile(); if (n !== was) replace(P1 + encodeURIComponent(n)); };
const undoP = (fresh) => () => { state.draft = null; if (fresh) replace('#/settings/quality'); };

// ======== custom formats
function formats() {
  const l = new Map();
  both().forEach((s) => (use(s, 'customformat', null, 60000).data || []).forEach((f) => { const e = l.get(f.name) || { name: f.name, at: {} }; e.at[s] = f; l.set(f.name, e); }));
  return [...l.values()].sort((a, b) => a.name.localeCompare(b.name));
}
const orList = (l) => (l.length > 1 ? l.slice(0, -1).join(', ') + ' or ' + l[l.length - 1] : l[0] || '');
const matches = (f) => { const l = f.specifications || [], s = orList(l.map((x) => (x.negate && !/^not /i.test(x.name) ? 'not ' : '') + x.name)); return s && l.length > 1 && l.every((x) => x.implementation === 'ReleaseTitleSpecification' && x.name === specText(x)) ? s + ' in the name' : s; };
/** The kinds of condition in plain words. */
const CKIND = { ReleaseTitleSpecification: 'Words in the release name', ReleaseGroupSpecification: 'Release group', EditionSpecification: 'Edition', LanguageSpecification: 'Language', IndexerFlagSpecification: 'Indexer flag', SourceSpecification: 'Source', ResolutionSpecification: 'Resolution', QualityModifierSpecification: 'Quality modifier', SizeSpecification: 'Size', YearSpecification: 'Year', ReleaseTypeSpecification: 'Release type' };
const ckind = (x) => CKIND[x.implementation] || x.implementationName;
const scoreOf = (p, name) => { const f = p && (p.formatItems || []).find((x) => x.name === name); return f ? f.score : null; };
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
  const m = clone(x), was = m.name; m.fields = (m.fields || []).map((f) => (f.label === 'Regular Expression' ? { ...f, label: 'Words' } : f));
  dialog(() => ({
    title: 'A condition', w: 500, sub: ckind(m),
    body: fieldsForm(m, server, 'customformat', { cols: 1 }) + gap(4) + inp('Name', m.name, (v) => { m.name = v; }, { ph: specText(m) || ckind(m) }) + gap(8) + line(null, 'Must match', 'Otherwise one of the same kind is enough', sw(m.required, 'Must match', (v) => { m.required = v; })) + line(null, 'Turn it around', 'Matches releases that don’t have this', sw(m.negate, 'Turn it around', (v) => { m.negate = v; })),
    foot: primary('check', 'Done', { f: () => { if (!m.name) m.name = was || specText(m) || ckind(m); close(); done(m); } }) + (remove ? outl('trash', 'Remove', { f: () => { close(); remove(); } }) : cancel()),
  }));
}
function editFormat(e) {
  const home = e ? Object.keys(e.at)[0] : both()[0], f = e ? clone(e.at[home]) : { name: '', specifications: [], includeCustomFormatWhenRenaming: false }, ids = {};
  if (e) Object.keys(e.at).forEach((s) => { ids[s] = e.at[s].id; });
  let onFor = e ? Object.keys(e.at) : both(), msg = '', tab = false;
  const scored = e ? profiles().sort(byUse).filter((p) => p.on.some((s) => e.at[s])) : [], scores = {}, scoreNow = (p) => { const l = p.on.filter((s) => e.at[s]).map((s) => scoreOf(p.at[s], e.name)).filter((v) => v != null); return l.length ? l[0] : 0; };
  const mixed = new Set(scored.map(scoreNow)).size > 1, name = (p) => (p.name in scores ? scores[p.name] : scoreNow(p));
  const addSpec = async (ev, el) => { const l = await arrs[home].get('customformat/schema'); menu(el, 260, () => rows(l.map((x) => [null, ckind(x), () => editSpec({ ...x, name: '' }, home, (m) => { f.specifications.push(m); })]))); };
  dialog(() => ({
    title: e ? e.name : 'New format', w: 560,
    body: inp('Name', f.name, (v) => { f.name = v; }) + gap(12) + cols(e && scored.length ? 'minmax(0, 1fr) 190px' : 1, pick('Used for', onFor.length > 1 ? 'both' : onFor[0], [...(both().length > 1 ? [['both', 'Movies and shows']] : []), ...both().map((s) => [s, KIND[s]])], (v) => { onFor = v === 'both' ? both() : [v]; })
        + (e && scored.length ? inp('Score in your profiles', mixed && !Object.keys(scores).length ? null : name(scored[0]), (v) => { scored.forEach((p) => { scores[p.name] = v || 0; }); }, { num: true, ph: 'Differs' }) : '')) + (scored.length > 1 ? more('A score for each profile', tab, () => { tab = !tab; }) + (tab ? cols(2, scored.map((p) => inp(p.name, name(p), (v) => { scores[p.name] = v || 0; }, { num: true })).join('')) : '') : '')
      + `<div style="margin: 18px 0 2px; font-size: 15px; font-weight: 500; color: var(--lt)">It matches when</div>` + f.specifications.map((x, i) => line(null, (x.negate && !/^not /i.test(x.name) ? 'Not: ' : '') + x.name, [ckind(x), specText(x) === x.name ? '' : specText(x), x.required ? 'must match' : ''].filter(Boolean).join(' · '), bb('', 'Edit', { l: 'Edit ' + x.name, f: () => editSpec(x, home, (m) => { f.specifications[i] = m; }, () => { f.specifications.splice(i, 1); }) }))).join('')
      + `<div style="padding: 6px 0">${bb('plus', 'Add a condition', { f: addSpec })}</div>` + line(null, 'Put its name in file names', '', sw(f.includeCustomFormatWhenRenaming, 'Put its name in file names', (v) => { f.includeCustomFormatWhenRenaming = v; })) + bad(msg),
    foot: primary('check', 'Save', { f: async () => {
      msg = '';
      if (!f.name.trim() || !f.specifications.length) { msg = 'It needs a name and at least one condition.'; return; }
      try { await saveFormat(f.name.trim(), f.includeCustomFormatWhenRenaming, f.specifications, home, onFor, ids); for (const p of scored) if (p.name in scores) await setScore({ ...p, on: p.on.filter((s) => onFor.includes(s)) }, f.name.trim(), Math.round(scores[p.name])); } catch (x) { msg = x.message; return; }
      close(); toast('Saved');
    } }) + (e ? outl('copy', 'Copy', { tip: 'Copies the format as text, to share or import elsewhere', f: async () => { await copyText(JSON.stringify(exported(f), null, 2)); toast('Copied. Paste it under Import anywhere.'); } }) + outl('trash', 'Remove', { f: async () => { if (!await ask(`Remove ${e.name}?`, 'Its scores in your profiles go too.', ['trash', 'Remove'], { keep: 'Keep it' })) return; for (const s of Object.keys(ids)) await arrs[s].del('customformat/' + ids[s]); await stale(...both().flatMap((s) => [s + '/customformat', s + '/qualityprofile'])); state.draft = null; close(); } }) : cancel()),
  }));
}
export async function copyText(s) { try { await navigator.clipboard.writeText(s); } catch (e) { const a = document.createElement('textarea'); a.value = s; a.style.position = 'fixed'; document.body.append(a); a.select(); document.execCommand('copy'); a.remove(); } }
const specText = (x) => (x.fields || []).filter((f) => f.value != null && f.value !== '' && f.value !== false).map((f) => { const o = (f.selectOptions || []).find((y) => String(y.value) === String(f.value)); return o ? o.name : String(f.value); }).join(' to ').slice(0, 60);
const exported = (f) => ({ name: f.name, includeCustomFormatWhenRenaming: f.includeCustomFormatWhenRenaming, specifications: f.specifications.map((x) => ({ name: x.name, implementation: x.implementation, negate: x.negate, required: x.required, fields: Object.fromEntries((x.fields || []).map((y) => [y.name, y.value])) })) });
function importFormats() {
  let text = '', from = both()[0], msg = '';
  dialog(() => ({
    title: 'Import formats', w: 500, sub: 'Paste one format or a list of them, from here, Radarr, Sonarr or TRaSH Guides.',
    body: `<textarea data-first aria-label="Format as text" spellcheck="false" placeholder="Paste it here"${on('i', (e, el) => { text = el.value; })} style="display: block; height: 170px; resize: vertical; box-sizing: border-box; width: 100%; padding: 14px 16px; border-radius: 14px; border: 0; outline: 0; background: var(--gl); color: var(--fg); font: inherit; font-size: 16px; line-height: 1.4">${esc(text)}</textarea>` + (both().length > 1 ? `<div style="padding-top: 14px">${pick('It was made for', from, both().map((s) => [s, s === MOVIES ? 'Radarr' : 'Sonarr']), (v) => { from = v; }, { help: 'It is added to both where both know its conditions.' })}</div>` : '') + bad(msg),
    foot: primary('copy', 'Import', { f: async () => {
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
    } }) + cancel(),
  }));
}
function formatsView() {
  const w = waiting(...both().flatMap((s) => [use(s, 'customformat', null, 60000), use(s, 'qualityprofile', null, 60000)])), l = w ? [] : formats();
  return top('formats', bb('copy', 'Import', { f: importFormats }) + bb('plus', 'New format', { f: () => editFormat() })) + (w || (l.length ? table('minmax(0, 220fr) minmax(0, 370fr) minmax(0, 200fr) 22px', ['Format', 'Matches', 'Used for', ''], l.map((f) => {
    const open = { f: () => editFormat(f), l: 'Change ' + f.name, tip: matches(Object.values(f.at)[0]) }, on2 = Object.keys(f.at);
    const row = [[B(two(f.name, ''), 'width: 100%; min-height: 48px; text-align: left', open)], matches(Object.values(f.at)[0]), on2.length < both().length ? KIND[on2[0]] + ' only' : forKinds(on2), [B(go, 'height: 48px; margin-left: auto', open)]];
    row.key = 'cf-' + f.name; return row;
  }), { rh: 62 }) : empty('No formats yet', 'Make one to prefer or avoid releases by what is in their name.')));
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
  };
  size.save = saveSizes;
  return top('sizes', both().length > 1 ? val(s, [[MOVIES, 'Movies'], [SHOWS, 'Shows']], (v) => { size.side = v; }, { l: 'Sizes for', w: 200 }) : '') + (waiting(e) || table('minmax(0, 200fr) minmax(0, 120fr) minmax(0, 300fr) 10px minmax(0, 160fr)', ['Quality', 'Smallest', '', '', 'Largest'], [...e.data].sort((a, b) => a.weight - b.weight).filter((d) => d.quality.name !== 'Unknown').map((d) => {
    const k = s + ':' + d.id, c = size.ch[k] || { lo: d.minSize || 0, hi: d.maxSize == null || d.maxSize === 0 ? null : d.maxSize }, a = posOf(s, c.lo), b = posOf(s, c.hi), n = norm(d.quality.name);
    const set = (o) => { const x = { ...c, ...o }; if (x.lo === (d.minSize || 0) && x.hi === (d.maxSize || null)) delete size.ch[k]; else size.ch[k] = x; draw(); };
    const row = [n, phone() ? '' : text(gb(s, c.lo)), [`<span class="duo"><span style="position: absolute; width: 100%; height: 4px; border-radius: 2px; background: var(--rail)"></span><span style="position: absolute; left: ${a / 10}%; width: ${Math.max(0, b - a) / 10}%; height: 4px; border-radius: 2px; background: var(--accent)"></span><input type="range" min="0" max="1000" value="${a}" aria-label="Smallest for ${esc(n)}" aria-valuetext="${text(gb(s, c.lo))}"${on('i', (ev, el) => { const p = Math.min(Number(el.value), b - 10); if (p !== Number(el.value)) el.value = p; set({ lo: fromPos(s, p) }); })}><input type="range" min="0" max="1000" value="${b}" aria-label="Largest for ${esc(n)}" aria-valuetext="${c.hi == null ? 'No limit' : text(gb(s, c.hi))}"${on('i', (ev, el) => { const p = Math.max(Number(el.value), a + 10); if (p !== Number(el.value)) el.value = p; set({ hi: p >= 995 ? null : fromPos(s, p) }); })}></span>`], [''], c.hi == null ? 'No limit' : text(gb(s, c.hi))];
    if (phone()) { const r = [n, c.lo ? `From ${text(gb(s, c.lo))} to ${c.hi == null ? 'no limit' : text(gb(s, c.hi))}` : c.hi == null ? 'Any size' : `Up to ${text(gb(s, c.hi))}`, '']; r.under = row[2][0]; r.key = k; return r; }
    row.key = k; return row;
  }), { rh: 58 })) + `<p style="margin: 14px 0 0; font-size: 14.5px; line-height: 1.5; color: var(--mut)">Releases outside the range are skipped. Sizes are for ${s === MOVIES ? 'a two hour movie' : 'a 45 minute episode'}.</p>` + saveBar(dirty, saveSizes, () => { size.ch = {}; });
}

export const quality = {
  close() { if (changed()) { const d = state.draft, key = d.key; leaving(true, `the profile ${d.name || 'without a name yet'}`, P1 + encodeURIComponent(key), saveProfile, () => { state.draft = null; }); } else leaving(Object.keys(size.ch).length > 0, 'the file sizes', '#/settings/quality/sizes', size.save, () => { size.ch = {}; }); },
  view: (args) => (args[0] === 'formats' ? formatsView() : args[0] === 'sizes' ? sizesView() : args[0] === 'profile' ? profileView(args[1]) : profilesView()),
};
