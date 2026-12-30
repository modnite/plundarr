// Controls another player: a TV, a phone or another browser.
import { draw, esc, timecode, left } from './ui.js';
import { upright, turned, seg, h1, hd, backB, scene, tile, cut2, flex, t, B, bb, wide, line, lab, choose, empty, ic, two, cols, GL } from './kit.js';
import { S, loadSessions, jfImage, epWords, TICKS } from './data.js';
import { jf } from './api.js';
import { langName } from './details.js';

let at = null, timer = 0, seen = 0, jump = null;
export function remoteOpen(id) {
  if (id) at = id;
  const go = () => loadSessions().then(() => { seen = Date.now(); jump = null; draw(); });
  go(); timer = setInterval(() => { if (!document.hidden) go(); }, 2500);
}
export function remoteClose() { clearInterval(timer); }

const soon = () => setTimeout(() => loadSessions().then(draw), 500);
const state = (x, cmd, p) => jf.post(`Sessions/${x.Id}/Playing/${cmd}`, undefined, p).then(soon);
const key = (x, cmd) => jf.post(`Sessions/${x.Id}/Command/${cmd}`).then(soon);
const general = (x, Name, Arguments) => jf.post(`Sessions/${x.Id}/Command`, { Name, Arguments }).then(soon);
const nameOf = (n) => n.SeriesName || n.Name;
/** A control without a box: its icon above its word. */
const ctl = (g, s, f, o = {}) => B(`${ic(g, 27, '', '', 1.7)}<span style="font-size: 15px; font-weight: 500; white-space: nowrap">${s}</span>`, `min-width: 96px; height: 86px; border-radius: 22px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 6px; ${o.on ? 'width: 150px; background: var(--accent); color: var(--on)' : ''}`, { f, l: o.l || s });
const word = (g, s, f) => B(`${g ? ic(g, 17) : ''}${s}`, `${flex} gap: 8px; height: 44px; padding: 0 7px; border-radius: 12px; font-size: 15.5px; font-weight: 500; white-space: nowrap`, { f });

/** Playing and paused, as the head of a card or the line under a device. */
let part = 'play';
export function remoteView(id, page) {
  const l = S.sessions, x = l.find((s) => s.Id === at) || l.find((s) => s.NowPlayingItem) || l[0];
  if (!x && page) return page(`<div style="margin-bottom: 14px">${backB('Activity', '#/activity')}</div>` + hd('TV remote') + empty('Nothing is playing', 'Start something on a phone or TV, and its controls show up here.', '', 'tv'));
  if (!x) return empty('Nothing is playing', 'Start something on a phone or TV, and its controls show up here.', '', 'tv');
  const n = x.NowPlayingItem, ps = x.PlayState || {}, len = n ? (n.RunTimeTicks || 0) / TICKS : 0, canDo = (c) => (x.SupportedCommands || []).includes(c);
  // Between two answers the time keeps running here.
  const pos = jump != null ? jump : Math.min(len, (ps.PositionTicks || 0) / TICKS + (n && !ps.IsPaused && seen ? (Date.now() - seen) / 1000 : 0));
  const seek = (s) => { jump = Math.max(0, Math.min(len, s)); return state(x, 'Seek', { seekPositionTicks: Math.round(jump * TICKS) }); };
  const phone = (s) => /phone|galaxy|iphone|pixel|android/i.test(s.DeviceName + s.Client) && !/tv/i.test(s.DeviceName + s.Client);
  if (page && !id) return page(`<div style="margin-bottom: 14px">${backB('Activity', '#/activity')}</div>` + hd('TV remote', '', 'Choose what to control') + `<div class="twos">${l.map((s) => line(phone(s) ? 'phone' : 'tv', s.DeviceName, s.NowPlayingItem ? (s.PlayState && s.PlayState.IsPaused ? 'Paused: ' : 'Playing ') + nameOf(s.NowPlayingItem) : 'Nothing playing', '', { min: 70, h: '#/activity/remote/' + s.Id })).join('')}</div>`);
  const list = l.map((s) => { const on = s === x; return B(`${ic(phone(s) ? 'phone' : 'tv', 21)}${two(s.DeviceName, s.NowPlayingItem ? (s.PlayState && s.PlayState.IsPaused ? 'Paused: ' : 'Playing ') + nameOf(s.NowPlayingItem) : 'Nothing playing', { c: on ? 'var(--on2)' : 'var(--mut)', z2: 14.5 }).replace('color: var(--fg)', 'color: inherit')}`, `width: 100%; ${flex} gap: 14px; height: 72px; padding: 0 14px; border-radius: 16px; text-align: left; ${on ? 'background: var(--accent); color: var(--on)' : ''}`, { f: () => { at = s.Id; }, a: on ? ' aria-current="true"' : '' }); }).join('');
  const streams = (n && n.MediaStreams) || [], subs = streams.filter((s) => s.Type === 'Subtitle'), auds = streams.filter((s) => s.Type === 'Audio'), trackName = (s) => [langName(s.Language) || s.DisplayTitle || 'Track ' + s.Index, s.Type === 'Audio' && s.Channels > 2 ? (s.Channels - 1) + '.1' : ''].filter(Boolean).join(' '), cur = (a, i) => { const s = a.find((y) => y.Index === i); return s ? trackName(s) : null; };
  const track = (g, s, all, now, cmd, off) => line(g, s, '', '', { v: cur(all, now) || (off ? 'Off' : 'Default'), f: (e, el) => choose(el, [...(off ? [['-1', 'Off']] : []), ...all.map((y) => [String(y.Index), y.DisplayTitle || trackName(y)])], now == null || now < 0 ? '-1' : String(now), (v) => general(x, cmd, { Index: v }), { w: 380 }) });
  const loud = (d) => () => { ps.VolumeLevel = Math.max(0, Math.min(100, ps.VolumeLevel + d)); return general(x, 'SetVolume', { Volume: String(ps.VolumeLevel) }); }, vol = ps.VolumeLevel != null && canDo('SetVolume');
  const now = !n ? empty('Nothing is playing', 'Start something on ' + x.DeviceName + ', and its controls show up here.', '', 'tv')
    : `<div style="position: relative">${wide(jfImage(n.Id, n.Type === 'Episode' ? 'Primary' : 'Backdrop', 700), nameOf(n), 'display: block; height: 240px; border-radius: 20px', '<span style="position: absolute; inset: 0; background: linear-gradient(transparent 40%, #000000CC)"></span>')}<div style="position: absolute; left: 22px; right: 22px; bottom: 16px; color: #FFFFFF">${t(nameOf(n), 26, 400, 'inherit', 'display: block; overflow: hidden; text-overflow: ellipsis')}${t(n.SeriesName ? [epWords(n.ParentIndexNumber, n.IndexNumber), n.Name].filter(Boolean).join(' · ') : String(n.ProductionYear || ''), 16, 400, 'inherit')}</div></div>
<div style="position: relative; height: 24px; margin-top: 11px; ${flex}"><span style="display: block; width: 100%; height: 5px; border-radius: 3px; background: var(--rail)"><span style="display: block; height: 5px; border-radius: 3px; background: var(--accent); width: ${len ? 100 * pos / len : 0}%"></span></span><span style="position: absolute; left: ${len ? 100 * pos / len : 0}%; margin-left: -9px; width: 18px; height: 18px; border-radius: 50%; background: var(--accent)"></span>${B('', 'position: absolute; inset: 0; width: 100%; height: 100%', { l: 'Move to another moment', f: (e, el) => { const r = el.getBoundingClientRect(); return seek(len * (e.clientX - r.left) / r.width); } })}</div>
<div style="${flex} justify-content: space-between; font-size: 15px; font-weight: 500"><span>${timecode(pos)}</span><span>${left(len - pos)}</span></div>
<div style="${flex} justify-content: center; gap: 22px; margin-top: 12px">${ctl('refresh', 'Back 10', () => seek(pos - 10))}${ctl(ps.IsPaused ? 'play' : 'pause', ps.IsPaused ? 'Play' : 'Pause', () => state(x, 'PlayPause'), { on: 1 })}${ctl('fwd', 'Forward 30', () => seek(pos + 30))}</div>
<div style="${flex} gap: 8px; margin: 12px -7px 0">${word('prev', 'Previous', () => state(x, 'PreviousTrack'))}${word('next', 'Next', () => state(x, 'NextTrack'))}${word('', 'Stop', () => state(x, 'Stop'))}<span style="flex: 1"></span>${vol ? t(ps.VolumeLevel + ' %', 15, 400, 'var(--mut)', 'padding: 0 6px') + word('volume', 'Quieter', loud(-5)) : ''}${canDo('ToggleMute') || canDo('Mute') ? word('mute', ps.IsMuted ? 'Unmute' : 'Mute', () => general(x, ps.IsMuted ? 'Unmute' : 'Mute')) : ''}${vol ? word('vol', 'Louder', loud(5)) : ''}</div>
${cols(2, (subs.length ? track('subs', 'Subtitles', subs, ps.SubtitleStreamIndex, 'SetSubtitleStreamIndex', 1) : '') + (auds.length ? track('vol', 'Audio', auds, ps.AudioStreamIndex, 'SetAudioStreamIndex') : ''), 'gap: 0 40px; margin-top: 8px')}`;
  const nav = (g, s, c) => B(ic(g, 22), `height: 52px; border-radius: 14px; ${GL}; ${flex} justify-content: center`, { l: s, f: () => key(x, c) }), wb = (s, c) => bb('', s, { x: 'width: 100%', f: () => key(x, c) });
  // Walking through the menus of the device, when it listens to that.
  const pad = canDo('MoveUp') || canDo('Select') ? lab('Its menus', '', 'margin: 22px 0 12px', 17) + `<div style="display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px"><span></span>${nav('up', 'Up', 'MoveUp')}<span></span>${nav('back', 'Left', 'MoveLeft')}${B('OK', 'height: 52px; border-radius: 14px; background: var(--accent); color: var(--on); font-size: 17px; font-weight: 600', { l: 'OK', f: () => key(x, 'Select') })}${nav('right', 'Right', 'MoveRight')}<span></span>${nav('down', 'Down', 'MoveDown')}<span></span>${wb('Back', 'Back')}${wb('Home', 'GoHome')}${wb('Menu', 'ToggleContextMenu')}</div>` : '';
  if (page) {
    const src = n && jfImage(n.Id, n.Type === 'Episode' ? 'Primary' : 'Backdrop', 700), c = (g, s, f, o) => tile(g, s, { h: upright() ? 74 : 62, z: 14, is: 25, f, ...o }), three = (s, gap1 = 6) => `<div style="display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: ${gap1}px; margin-top: 12px">${s}</div>`;
    const words1 = `<div style="margin-top: ${upright() ? 'clamp(20px, calc(50dvh - 290px), 90px)' : '10px'}"><span style="font-size: 15px; color: var(--lt)">${esc(x.DeviceName)}</span>${n ? `<h1 style="margin: 0; font-size: 30px; line-height: 1.2; font-weight: 400; overflow-wrap: anywhere">${esc(nameOf(n))}</h1><span style="font-size: 15.5px; color: var(--lt)">${esc(n.SeriesName ? [epWords(n.ParentIndexNumber, n.IndexNumber), n.Name].filter(Boolean).join(' · ') : String(n.ProductionYear || ''))}</span>` : `<h1 style="margin: 0; font-size: 26px; line-height: 1.25; font-weight: 400">Nothing is playing</h1><span style="font-size: 15.5px; color: var(--lt)">Start something on it, and its controls show up here.</span>`}</div>`;
    const seekL = n ? now.slice(now.indexOf('<div style="position: relative; height: 24px'), now.indexOf('<div style="' + flex + ' justify-content: center; gap: 22px')) : '';
    const play = n ? three(c('refresh', 'Back 10', () => seek(pos - 10)) + c(ps.IsPaused ? 'play' : 'pause', ps.IsPaused ? 'Play' : 'Pause', () => state(x, 'PlayPause'), { on: 1, x: 'border-radius: 21px' }) + c('fwd', 'Forward 30', () => seek(pos + 30)))
      + (vol || canDo('ToggleMute') || canDo('Mute') ? three((vol ? c('volume', 'Quieter', loud(-5)) : '<span></span>') + (canDo('ToggleMute') || canDo('Mute') ? c('mute', ps.IsMuted ? 'Unmute' : 'Mute', () => general(x, ps.IsMuted ? 'Unmute' : 'Mute')) : '<span></span>') + (vol ? c('vol', 'Louder', loud(5)) : '<span></span>')) : '')
      + `<div style="margin-top: 8px">${subs.length ? track('subs', 'Subtitles', subs, ps.SubtitleStreamIndex, 'SetSubtitleStreamIndex', 1) : ''}${auds.length ? track('vol', 'Audio', auds, ps.AudioStreamIndex, 'SetAudioStreamIndex') : ''}</div><div style="${flex} justify-content: space-around; margin-top: 8px">${word('prev', 'Previous', () => state(x, 'PreviousTrack'))}${word('next', 'Next', () => state(x, 'NextTrack'))}${word('stop', 'Stop', () => state(x, 'Stop'))}</div>` : '';
    const tabs = n && pad ? `<div style="margin-top: 12px">${seg([['play', 'Playing'], ['move', 'Move around']], part, (v) => { part = v; }, { l: 'Controls' })}</div>` : '', moves = pad.replace(/<h2.*?<\/h2>/, ''), body = tabs ? (part === 'move' ? moves : play) : play + moves;
    return `<div data-key="scened" style="position: relative">${src ? scene(src, upright() ? '380px' : '100%', upright() ? 'linear-gradient(#00000055, transparent 25%, color-mix(in srgb, var(--veil) 55%, transparent) 60%, var(--veil))' : 'linear-gradient(90deg, color-mix(in srgb, var(--veil) 40%, transparent), color-mix(in srgb, var(--veil) 85%, transparent) 50%)') : ''}<div><main class="pg alone">${turned() ? `<div style="display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 24px"><div>${backB('Devices', '#/activity/remote')}${words1}${seekL}</div><div>${tabs}${body}</div></div>` : `${backB('Devices', '#/activity/remote')}${words1}${seekL}${tabs}${body}`}</main></div></div>`;
  }
  return `<div style="display: grid; grid-template-columns: 300px minmax(0, 1fr); gap: 40px; align-items: start"><section aria-label="Devices">${list}${pad}</section><section aria-label="${esc(x.DeviceName)}">${now}</section></div>`;
}
