// Settings, Watching: playback, notifications and how Plundarr looks. Most of this belongs to the browser it is set in.
import { on, draw, toast, close } from './ui.js';
import { phone, upright, ic, flex, t, B, primary, outl, bb, inp, line, sw, seg, dialog, cancel, ask, step, cols } from './kit.js';
import { arrs, own, use, stale, NAMES } from './api.js';
import { S, linked, can } from './data.js';
import { pref, ACCENTS } from './prefs.js';
import { RATES, LANGUAGES } from './stream.js';
import { signIn } from './signin.js';
import { KINDS, isOn, turn, possible, allowed, askLeave, show } from './notify.js';
import { head, sep, gap, bad, more, cho, goLine, clone, waiting, fieldsForm, hasFields, saveProvider, mild, clean, tagNames, tagIds, tagPick } from './set-kit.js';

// ======== playback
const langs = () => LANGUAGES.map((l) => [l.code, l.name]);
const BACK = [5, 10, 15, 20, 30], FORWARD = [5, 10, 15, 30, 45, 60, 90];
const skipLine = (l, k, all) => { const v = pref[k], less = [...all].reverse().find((n) => n < v), plus = all.find((n) => n > v); return line(null, l, '', step(v + ' s', less && (() => { pref[k] = less; }), plus && (() => { pref[k] = plus; }), { l, w: 58 })); };
const PIP = !!(document.pictureInPictureEnabled && 'mediaSession' in navigator);
export const playback = {
  view() {
    const s = (l, sub, k, o) => line(null, l, sub, sw(pref[k], l, (v) => { pref[k] = v; }, o));
    const people = can('admin') && linked('jellyfin') ? (use('jellyfin', 'Users', null, 120000).data || []).filter((u) => u.Id !== S.me.userId && !u.Policy.IsDisabled) : [];
    const change = async (v) => { if (v === S.me.userId) return; const u = people.find((x) => x.Id === v); if (!await ask(u ? `Watch as ${u.Name}?` : 'Watch as someone else?', 'This browser is signed out first, so they can sign in with their own password.', ['user', 'Continue'])) return; await own.post('logout').catch(() => {}); S.me = null; signIn(); draw(); };
    return head('Playback', 'For this browser. Phones and TVs keep their own.')
      + cho(null, 'Watch as', 'Resume points and watched marks', S.me.userId, [[S.me.userId, S.me.user], ...people.map((u) => [u.Id, u.Name]), ...(people.length ? [] : [['', 'Someone else']])], change)
      + cho(null, 'Streaming quality', pref.quality ? 'Converted by Jellyfin when it is above this' : 'Plays the file as it is when possible', pref.quality, RATES.map((r) => [r[0], r[1]]), (v) => { pref.quality = v; })
      + cho(null, 'Audio language', '', pref.audioLanguage, [['', 'As in the file'], ...langs()], (v) => { pref.audioLanguage = v; }) + cho(null, 'Subtitles', '', pref.subtitleLanguage, langs(), (v) => { pref.subtitleLanguage = v; })
      + s('Turn subtitles on by themselves', '', 'autoSubtitles') + s('Download missing subtitles', '', 'downloadSubtitles', { dis: !pref.autoSubtitles }) + s('Auto skip intros and credits', 'Shows only', 'autoSkip')
      + skipLine('Skip back', 'skipBack', BACK) + skipLine('Skip forward', 'skipForward', FORWARD)
      + s('Small window when you change tab', PIP ? 'Chrome and Edge' : 'This browser can’t do this', 'autoPip', { dis: !PIP });
  },
};

// ======== notifications
// What a place can be told, in the words used here: [key, name, the servers' own switches, starts on].
const EVENTS = [['grab', 'Download started', ['onGrab'], false], ['import', 'Download finished', ['onDownload', 'onUpgrade'], true], ['manual', 'Needs attention', ['onManualInteractionRequired'], true], ['health', 'Server problems', ['onHealthIssue', 'includeHealthWarnings'], true], ['healed', 'A server problem is over', ['onHealthRestored'], false], ['update', 'Server updates', ['onApplicationUpdate'], false], ['added', 'Title added', ['onMovieAdded', 'onSeriesAdd'], false], ['deleted', 'Title or file deleted', ['onMovieDelete', 'onSeriesDelete', 'onMovieFileDelete', 'onEpisodeFileDelete'], false], ['rename', 'Files renamed', ['onRename'], false]];
const knows = (m, flag) => flag in m && m['supports' + flag[0].toUpperCase() + flag.slice(1)] !== false;
const has = (m, ev) => ev[2].some((f) => m[f] && f !== 'includeHealthWarnings');
const MEDIA = ['MediaBrowser', 'PlexServer', 'Xbmc', 'SynologyIndexer', 'Trakt'];
const SRV = () => ['radarr', 'sonarr', 'prowlarr'].filter(linked);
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
    title: 'Add a place', w: 500,
    body: waiting(sch) || `<div class="scroll" style="max-height: 480px">${[...sch.data].sort((a, b) => rank(a) - rank(b) || a.implementationName.localeCompare(b.implementationName)).map((x) => goLine(x.implementationName, '', async () => { const at = {}; for (const y of SRV()) { const m = (await arrs[y].get('notification/schema')).find((z) => z.implementation === x.implementation); if (m) at[y] = m; } close(); editPlace({ at, on: Object.keys(at), x: at[Object.keys(at)[0]], fresh: true }); }, { min: 54 })).join('')}</div>`,
    foot: cancel('Close'),
  }));
}
function editPlace(o) {
  const at = clone(o.at), first = o.on[0], m = at[first], media = MEDIA.includes(m.implementation), tags = tagNames(first, m.tags);
  let msg = '', bad2 = false, adv = false, onFor = [...o.on];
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
    } catch (e) { msg = e.message; bad2 = mild(e); return; }
    await stale(...SRV().map((s) => s + '/notification')); close(); toast('Saved');
  };
  dialog(() => {
    const evs = EVENTS.filter((e) => onFor.some((s) => at[s] && e[2].some((f) => knows(at[s], f))));
    return {
      title: m.name || m.implementationName, w: 600,
      body: inp('Name', m.name, (v) => { m.name = v; }) + gap(6) + fieldsForm(m, first, 'notification', { advanced: false, cols: 1 }) + cols(2, evs.map((e) => line(null, e[1], '', sw(ev[e[0]], e[1], (v) => { ev[e[0]] = v; }), { min: 44, z: 16 })).join(''), 'gap: 0 26px; margin: 8px 0') + tagPick('Only for titles with these tags', [first], tags, () => {}, 'Everything') + gap(6)
        + more('Advanced settings', adv, () => { adv = !adv; }) + (adv ? SRV().filter((s) => at[s]).map((s) => line(null, `Sent by ${NAMES[s]}`, { radarr: 'Movies', sonarr: 'Shows', prowlarr: 'Indexers' }[s], sw(onFor.includes(s), `Sent by ${NAMES[s]}`, (v) => { onFor = v ? [...onFor, s] : onFor.filter((x) => x !== s); }, { dis: s === first }))).join('') + (hasFields(m, true) ? fieldsForm(m, first, 'notification', { advanced: true }) : '') : '') + bad(msg),
      foot: primary('check', 'Save', { f: () => save(false) }) + outl('bell', 'Test', { f: async () => { msg = ''; try { await arrs[first].post('notification/test', clean(m)); toast('Test sent'); } catch (e) { msg = e.message; } } }) + (bad2 ? outl('', 'Save anyway', { f: () => save(true) }) : o.fresh ? cancel() : outl('trash', 'Remove', { f: async () => { if (!await ask(`Remove ${m.name}?`, 'Nothing is sent there any more.', ['trash', 'Remove'], { keep: 'Keep it' })) return; for (const s of o.on) await arrs[s].del('notification/' + o.at[s].id); await stale(...SRV().map((s) => s + '/notification')); close(); } })),
    };
  });
}
async function testAll() {
  let n = 0; const bad = [];
  if (pref.notifyHere && allowed()) { show('Plundarr', 'Notifications work in this browser.', { tag: 'test' }); n++; }
  for (const o of places().filter((x) => !MEDIA.includes(x.x.implementation))) { try { await arrs[o.on[0]].post('notification/test', clean(o.x), null, { timeout: 60000 }); n++; } catch (e) { bad.push(o.x.name); } }
  toast(bad.length ? `${bad.join(' and ')} didn’t accept the test` : n ? 'Test sent' : 'Turn on a place first');
}
export const notify = {
  view() {
    const adm = can('admin'), l = adm ? places() : [], w = adm ? waiting(...SRV().map((s) => use(s, 'notification'))) : '', here = pref.notifyHere && allowed(), kinds = KINDS.flatMap(([, k]) => k), half = Math.ceil(kinds.length / 2);
    if (adm) SRV().forEach((s) => use(s, 'tag', null, 60000));
    const blocked = possible() && Notification.permission === 'denied', one = ([k, a, b]) => `<div title="${b}">${line(null, a, '', sw(isOn(k), a, (v) => turn(k, v)), { min: 48 })}</div>`;
    return head('Notifications', '', bb('bell', 'Send test', { f: testAll }) + (adm ? bb('plus', 'Add a place', { f: addPlace }) : ''))
      + line(null, 'This browser', !possible() ? 'Works while Plundarr is open. Needs HTTPS.' : blocked ? 'Blocked in this browser. Allow it in the address bar first.' : 'Works while Plundarr is open', sw(here, 'This browser', async (v) => { if (v && !allowed() && !await askLeave()) { toast('The browser didn’t allow it.'); return; } pref.notifyHere = v; }, { dis: !possible() || blocked }))
      + (w || l.map((o) => goLine(o.x.name, about(o), () => editPlace(o))).join(''))
      + sep('What to send', l.length ? t('To this browser', 15, 400, 'var(--mut)') : '') + cols(2, `<div>${kinds.slice(0, half).map(one).join('')}</div><div>${kinds.slice(half).map(one).join('')}</div>`, 'gap: 0 60px');
  },
};

// ======== appearance
const part = (s, inner) => `<div style="min-width: 0"><div style="margin-bottom: 6px; font-size: 15px; font-weight: 500; color: var(--lt)">${s}</div>${inner}</div>`;
export const look = {
  view() {
    const own2 = !ACCENTS.some((a) => a[1] === pref.accent), COL = [...ACCENTS, ['Your choice', own2 ? pref.accent : pref.custom === '#35C5F4' ? '#5AD1D8' : pref.custom]], ch = (s, k, opts) => part(s, seg(opts, pref[k], (v) => { pref[k] = v; }, { l: s })), wide = 'gap: 26px 40px';
    return head('Appearance', 'For this browser.') + cols(2, ch('Text size', 'textSize', [['normal', 'Normal'], ['large', 'Large'], ['extra', 'Extra large']]) + ch('Theme', 'theme', [['auto', 'Auto'], ['amoled', 'AMOLED'], ['dark', 'Dark'], ['light', 'Light']]), wide)
      + `<div style="margin: 26px 0 24px">${part('Accent colour', `<div style="display: grid; grid-template-columns: ${phone() ? `repeat(${upright() ? 5 : 9}, minmax(0, 1fr)); gap: 6px 0` : 'repeat(9, minmax(0, 88px)); margin-left: -18px'}">${COL.map(([n, c], i) => { const last = i === COL.length - 1, sel = last ? own2 : pref.accent === c; return `<span style="position: relative; display: block">${B(`<span style="width: 46px; height: 46px; border-radius: 50%; background: ${c}; color: #0B0B10; ${flex} justify-content: center">${sel ? ic('check', 22, '', '', 2.2) : ''}</span>${t(n, phone() ? 14 : 15, sel ? 600 : 400, sel ? 'var(--fg)' : 'var(--mut)')}`, `width: 100%; height: ${phone() ? 78 : 86}px; display: flex; flex-direction: column; justify-content: center; align-items: center; gap: ${phone() ? 7 : 12}px; border-radius: 16px`, { f: () => { if (!last) pref.accent = c; }, a: ` aria-pressed="${sel}"` })}${last ? `<input type="color" aria-label="Your own accent colour" value="${own2 ? pref.accent : pref.custom}"${on('i', (e, el) => { pref.custom = el.value; pref.accent = el.value; })} style="position: absolute; inset: 0; width: 100%; height: 100%; opacity: 0; cursor: pointer">` : ''}</span>`; }).join('')}</div>`)}</div>`
      + cols(2, ch('Library', 'layout', [['grid', 'Posters'], ['list', 'List']]) + ch('Poster size', 'posterSize', [[0, 'Small'], [1, 'Medium'], [2, 'Large']]), wide) + gap(16)
      + line(null, 'Manage buttons', 'Turn off to leave only the watching buttons on movies and shows', sw(pref.manage, 'Manage buttons', (v) => { pref.manage = v; }), { z: 18 });
  },
};
