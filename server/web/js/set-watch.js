// Settings, Watching: playback, notifications and how Plundarr looks. Most of this belongs to the browser it is set in.
import { on, draw, toast, close } from './ui.js';
import { ic, flex, grow, t, B, primary, outl, inp, val, cols, line, sw, seg, two, dialog, cancel, ask, h3 } from './kit.js';
import { arrs, own, use, stale, NAMES } from './api.js';
import { S, linked, can } from './data.js';
import { pref, ACCENTS } from './prefs.js';
import { RATES, LANGUAGES } from './stream.js';
import { signIn } from './signin.js';
import { KINDS, isOn, turn, total, possible, allowed, askLeave, show } from './notify.js';
import { head, sep, gap, para, add, more, clone, waiting, fieldsForm, hasFields, saveProvider, mild, clean, tagNames, tagIds, tagPick } from './set-kit.js';

// ======== playback
const langs = () => LANGUAGES.map((l) => [l.code, l.name]);
const BACK = [5, 10, 15, 20, 30], FORWARD = [5, 10, 15, 30, 45, 60, 90];
const skipLine = (l, k, all, icon) => line(icon, l, '', val(pref[k], [...new Set([...all, pref[k]])].sort((a, b) => a - b).map((n) => [n, n + ' seconds']), (v) => { pref[k] = Number(v); }, { l }));
const PIP = !!(document.pictureInPictureEnabled && 'mediaSession' in navigator);
export const playback = {
  view() {
    const s = (g, l, sub, k, o) => line(g, l, sub, sw(pref[k], l, (v) => { pref[k] = v; }, o));
    const people = can('admin') && linked('jellyfin') ? (use('jellyfin', 'Users', null, 120000).data || []).filter((u) => u.Id !== S.me.userId && !u.Policy.IsDisabled) : [];
    const change = async (v) => { if (v === S.me.userId) return; const u = people.find((x) => x.Id === v); if (!await ask(u ? `Watch as ${u.Name}?` : 'Watch as someone else?', 'This browser is signed out first, so they can sign in with their own password.', 'Continue')) return; await own.post('logout').catch(() => {}); S.me = null; signIn(); draw(); };
    return head('Playback', 'For this browser. Phones and TVs keep their own.')
      + line('sliders', 'Streaming quality', pref.quality ? 'Converted by Jellyfin when it is above this' : 'Direct play when possible', val(pref.quality, RATES.map((r) => [r[0], r[1]]), (v) => { pref.quality = v; }, { l: 'Streaming quality' }))
      + line('volume', 'Audio language', '', val(pref.audioLanguage, [['', 'As in the file'], ...langs()], (v) => { pref.audioLanguage = v; }, { l: 'Audio language', w: 260 }))
      + line('subs', 'Subtitles', pref.autoSubtitles ? 'On automatically' : 'Off until you turn them on', val(pref.autoSubtitles ? pref.subtitleLanguage : 'off', [['off', 'Off'], ...langs()], (v) => { if (v === 'off') pref.autoSubtitles = false; else { pref.autoSubtitles = true; pref.subtitleLanguage = v; } }, { l: 'Subtitles', w: 260 }))
      + s('download', 'Download missing subtitles', '', 'downloadSubtitles', { dis: !pref.autoSubtitles }) + s('skip', 'Auto skip', 'Shows only', 'autoSkip')
      + skipLine('Skip back', 'skipBack', BACK, 'timing') + skipLine('Skip forward', 'skipForward', FORWARD, 'timing')
      + s('pip', 'Picture in picture when you change tab', PIP ? 'Chrome and Edge' : 'This browser can’t do this', 'autoPip', { dis: !PIP })
      + line('user', 'Watch as', 'Resume points and watched marks', val(S.me.userId, [[S.me.userId, S.me.user], ...people.map((u) => [u.Id, u.Name]), ...(people.length ? [] : [['', 'Someone else']])], change, { l: 'Watch as', w: 260 }), { last: 1 });
  },
};

// ======== notifications
// What a place can be told, in the words used here: [key, name, the servers' own switches, starts on].
const EVENTS = [['grab', 'Release grabbed', ['onGrab'], false], ['import', 'Download finished', ['onDownload', 'onUpgrade'], true], ['manual', 'Needs attention', ['onManualInteractionRequired'], true], ['health', 'Server problems', ['onHealthIssue', 'includeHealthWarnings'], true], ['healed', 'A server problem is over', ['onHealthRestored'], false], ['update', 'Server updates', ['onApplicationUpdate'], false], ['added', 'Title added', ['onMovieAdded', 'onSeriesAdd'], false], ['deleted', 'Title or file deleted', ['onMovieDelete', 'onSeriesDelete', 'onMovieFileDelete', 'onEpisodeFileDelete'], false], ['rename', 'Files renamed', ['onRename'], false]];
const knows = (m, flag) => flag in m && m['supports' + flag[0].toUpperCase() + flag.slice(1)] !== false;
const has = (m, ev) => ev[2].some((f) => m[f] && f !== 'includeHealthWarnings');
const MEDIA = ['MediaBrowser', 'PlexServer', 'Xbmc', 'SynologyIndexer', 'Trakt'];
const SRV = () => ['radarr', 'sonarr', 'prowlarr'].filter(linked);
const ICON = { Email: 'globe', Mailgun: 'globe', SendGrid: 'globe', Webhook: 'link', CustomScript: 'file' };
function places() {
  const out = [];
  SRV().forEach((s) => (use(s, 'notification').data || []).forEach((x) => { const k = x.implementation + '|' + x.name.toLowerCase(), o = out.find((y) => y.k === k && !y.at[s]); if (o) o.at[s] = x; else out.push({ k, at: { [s]: x } }); }));
  out.forEach((o) => { o.on = Object.keys(o.at); o.x = o.at[o.on[0]]; });
  return out;
}
function about(o) {
  if (MEDIA.includes(o.x.implementation)) return 'Tells it when files change';
  const l = EVENTS.filter((ev) => o.on.some((s) => has(o.at[s], ev))).map((ev) => ev[1]);
  return !l.length ? 'Nothing chosen yet' : l.length > 3 ? `${l.slice(0, 2).join(', ')} and ${l.length - 2} more` : l.join(', ').replace(/, ([A-Z])/g, (_, c) => ', ' + c.toLowerCase());
}
function addPlace() {
  const s = SRV()[0], sch = use(s, 'notification/schema', null, 6e5), rank = (x) => { const i = ['Discord', 'Email', 'Telegram', 'Pushover', 'ntfy.sh', 'Webhook'].indexOf(x.implementationName); return i < 0 ? 9 : i; };
  dialog(() => ({
    title: 'Add a place', w: 520,
    body: waiting(sch) || `<div class="scroll" style="max-height: 480px">${[...sch.data].sort((a, b) => rank(a) - rank(b) || a.implementationName.localeCompare(b.implementationName)).map((x) => line(null, x.implementationName, '', outl('', 'Add', { s: 38, p: 18, f: async () => { const at = {}; for (const y of SRV()) { const m = (await arrs[y].get('notification/schema')).find((z) => z.implementation === x.implementation); if (m) at[y] = m; } close(); editPlace({ at, on: Object.keys(at), x: at[Object.keys(at)[0]], fresh: true }); } }), { min: 54 })).join('')}</div>`,
    foot: grow + cancel('Close'),
  }));
}
function editPlace(o) {
  const at = clone(o.at), first = o.on[0], m = at[first], media = MEDIA.includes(m.implementation), tags = tagNames(first, m.tags);
  let msg = '', bad = false, adv = false, onFor = [...o.on];
  if (o.fresh) { m.name = m.implementationName; }
  const ev = {}; EVENTS.forEach((e) => { ev[e[0]] = o.fresh ? (media ? ['import', 'deleted', 'rename'].includes(e[0]) : e[3]) : o.on.some((s) => has(o.at[s], e)); });
  const save = async (force) => {
    msg = '';
    try {
      for (const s of onFor) {
        const y = at[s];
        if (s !== first) { y.name = m.name; m.fields.forEach((f) => { const z = y.fields.find((q) => q.name === f.name); if (z) z.value = f.value; }); }
        y.tags = await tagIds(s, tags);
        EVENTS.forEach((e) => e[2].forEach((f) => { if (f in y) y[f] = !!ev[e[0]] && knows(y, f); }));
        const r = await saveProvider(s, 'notification', y, force);
        if (r && r.id) y.id = r.id;
      }
      for (const s of o.on) if (!onFor.includes(s) && o.at[s].id) await arrs[s].del('notification/' + o.at[s].id);
    } catch (e) { msg = e.message; bad = mild(e); return; }
    await stale(...SRV().map((s) => s + '/notification')); close(); toast('Saved');
  };
  dialog(() => {
    const evs = EVENTS.filter((e) => onFor.some((s) => at[s] && e[2].some((f) => knows(at[s], f))));
    return {
      title: o.fresh ? 'Add ' + m.implementationName : m.name, w: 600,
      body: cols(1, inp('Name', m.name, (v) => { m.name = v; })) + gap(10) + fieldsForm(m, first, 'notification', { advanced: false }) + `<h3 style="margin: 16px 0 2px; font-size: 16px; font-weight: 700">What to send</h3>` + evs.map((e, i) => line(null, e[1], '', sw(ev[e[0]], e[1], (v) => { ev[e[0]] = v; }), { min: 48, last: i === evs.length - 1 })).join('')
        + `<div style="padding-top: 6px">${more('Advanced', adv, () => { adv = !adv; })}</div>` + (adv ? cols(1, tagPick('Only for titles with these tags', [first], tags, () => {}, 'Empty means everything')) + gap(6) + SRV().filter((s) => at[s]).map((s) => line(null, `Sent by ${NAMES[s]}`, { radarr: 'Movies', sonarr: 'Shows', prowlarr: 'Indexers' }[s], sw(onFor.includes(s), `Sent by ${NAMES[s]}`, (v) => { onFor = v ? [...onFor, s] : onFor.filter((x) => x !== s); }, { dis: s === first }), { min: 56 })).join('') + (hasFields(m, true) ? fieldsForm(m, first, 'notification', { advanced: true }) : '') : '') + (msg ? para(msg, 'margin: 10px 0 0; font-weight: 600', 'var(--acc)') : ''),
      foot: (o.fresh ? '' : outl(ic('trash', 18), 'Remove', { f: async () => { if (!await ask(`Remove ${m.name}?`, 'Nothing is sent there any more.', 'Remove')) return; for (const s of o.on) await arrs[s].del('notification/' + o.at[s].id); await stale(...SRV().map((s) => s + '/notification')); close(); } })) + outl('', 'Test', { f: async () => { msg = ''; try { await arrs[first].post('notification/test', clean(m)); toast('Test sent'); } catch (e) { msg = e.message; } } }) + grow + (bad ? outl('', 'Save anyway', { f: () => save(true) }) : cancel()) + primary('', 'Save', { f: () => save(false) }),
    };
  });
}
async function testAll() {
  let n = 0; const bad = [];
  if (pref.notifyHere && allowed()) { show('Plundarr', 'Notifications work in this browser.', { tag: 'test' }); n++; }
  for (const o of places().filter((x) => !MEDIA.includes(x.x.implementation))) { try { await arrs[o.on[0]].post('notification/test', clean(o.x), null, { timeout: 60000 }); n++; } catch (e) { bad.push(o.x.name); } }
  toast(bad.length ? `${bad.join(' and ')} didn’t accept the test` : n ? 'Test sent' : 'Turn on a place first');
}
const opened = { Downloads: true };
const grp = (s, list) => { const n = list.filter((x) => isOn(x[0])).length, o = !!opened[s]; return `<div style="border-top: 1px solid var(--line)">${B(`${two(s, `${n} of ${list.length} on`)}${grow}${ic('down', 20, `color: var(--mut); ${o ? 'transform: rotate(180deg)' : ''}`)}`, `width: 100%; height: 66px; ${flex} text-align: left`, { f: () => { opened[s] = !o; }, a: ` aria-expanded="${o}"` })}${o ? `<div style="padding: 0 0 10px 18px">${list.map(([k, a, b], i) => line(null, a, b, sw(isOn(k), a, (v) => turn(k, v)), { min: 58, last: i === list.length - 1 })).join('')}</div>` : ''}</div>`; };
export const notify = {
  view() {
    const adm = can('admin'), l = adm ? places() : [], w = adm ? waiting(...SRV().map((s) => use(s, 'notification'))) : '', [n, of] = total(), here = pref.notifyHere && allowed();
    if (adm) SRV().forEach((s) => use(s, 'tag', null, 60000));
    const blocked = possible() && Notification.permission === 'denied';
    return head('Notifications', '', outl('', 'Send test', { s: 40, p: 18, f: testAll })) + `<h3 style="margin: 4px 0 2px; font-size: 16px; font-weight: 700">Where they go</h3>`
      + line('screen', 'This browser', !possible() ? 'Works while Plundarr is open. Needs HTTPS.' : blocked ? 'Blocked in this browser. Allow it in the address bar first.' : 'Works while Plundarr is open', sw(here, 'This browser', async (v) => { if (v && !allowed() && !await askLeave()) { toast('The browser didn’t allow it.'); return; } pref.notifyHere = v; }, { dis: !possible() || blocked }), { last: !adm || (!l.length && !w) })
      + (adm ? w || l.map((o, i) => line(ICON[o.x.implementation] || (MEDIA.includes(o.x.implementation) ? 'screen' : 'bell'), o.x.name, about(o), outl('', 'Edit', { s: 40, p: 18, f: () => editPlace(o) }), { last: i === l.length - 1 })).join('') + `<div style="padding: 2px 0 10px; ${flex} gap: 12px">${add('Add a place', addPlace)}${t('Telegram, Pushover, ntfy, webhook and 20 more', 14, 500, 'var(--mut)')}</div>` : '')
      + sep('What to send', t(`${n} of ${of} on`, 14, 500, 'var(--mut)')) + (adm && l.length ? para('For this browser. Each place above has its own choices under Edit.', 'margin: 0 0 10px', 'var(--mut)') : '') + KINDS.map(([s, k]) => grp(s, k)).join('');
  },
};

// ======== appearance
export const look = {
  view() {
    const own2 = !ACCENTS.some((a) => a[1] === pref.accent), COL = [...ACCENTS, ['Your choice', own2 ? pref.accent : pref.custom === '#35C5F4' ? '#8E8E9A' : pref.custom]];
    return head('Appearance', 'For this browser.') + h3('Theme', 'margin-top: 0') + seg([['auto', 'Auto'], ['light', 'Light'], ['dark', 'Dark'], ['amoled', 'AMOLED']], pref.theme, (v) => { pref.theme = v; }, { x: 'max-width: 560px', h: 44, l: 'Theme' }) + h3('Accent colour', 'margin-top: 28px')
      + `<div style="display: grid; grid-template-columns: repeat(9, minmax(0, 92px))">${COL.map(([n, c], i) => { const last = i === COL.length - 1, sel = last ? own2 : pref.accent === c; return `<span style="position: relative; display: block">${B(`<span style="width: 44px; height: 44px; border-radius: 50%; background: ${c}; color: #0B0B10; ${flex} justify-content: center">${sel ? ic('check', 22) : ''}</span>${t(n, 13, sel ? 700 : 500, sel ? 'var(--fg)' : 'var(--mut)')}`, 'width: 100%; height: 92px; display: flex; flex-direction: column; justify-content: flex-end; align-items: center; gap: 12px', { f: () => { if (!last) pref.accent = c; }, a: ` aria-pressed="${sel}"` })}${last ? `<input type="color" aria-label="Your own accent colour" value="${own2 ? pref.accent : pref.custom}"${on('i', (e, el) => { pref.custom = el.value; pref.accent = el.value; })} style="position: absolute; inset: 0; width: 100%; height: 100%; opacity: 0; cursor: pointer">` : ''}</span>`; }).join('')}</div>`
      + `<p style="margin: 18px 0 0; font-size: 14px; line-height: 21px; color: var(--mut)">The accent also tints the background.</p>` + h3('Library layout', 'margin-top: 30px') + seg([['grid', 'Grid'], ['list', 'List']], pref.layout, (v) => { pref.layout = v; }, { x: 'max-width: 280px', h: 44, l: 'Library layout' }) + h3('Item size', 'margin-top: 24px') + seg([[0, 'Small'], [1, 'Medium'], [2, 'Large']], pref.posterSize, (v) => { pref.posterSize = v; }, { x: 'max-width: 420px', h: 44, l: 'Item size' });
  },
};
