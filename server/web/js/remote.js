// Controls another Jellyfin player: a TV, a phone or another browser.
import { draw, timecode, pad } from './ui.js';
import { ic, pause, play, flex, t, B, bar, grow, outl, small, linkb, backT, wide, lab, two, menu, rows, empty } from './kit.js';
import { S, can, loadSessions, jfImage, TICKS } from './data.js';
import { jf } from './api.js';
import { topbar } from './shell.js';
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
const rb = (n, l, f, s = 52, on) => B(n === 'pause' ? pause(26) : n === 'playing' ? play(26) : /^[−+]/.test(n) ? n : ic(n, 22), `width: ${s}px; height: ${s}px; border-radius: 50%; ${on ? 'background: var(--inv); color: var(--invFg)' : 'background: var(--soft)'}; ${flex} justify-content: center; font-size: 16px; font-weight: 700; flex-shrink: 0`, { l, f, tip: l });
const nameOf = (n) => (n.SeriesName ? n.SeriesName + (n.IndexNumber != null ? ` S${pad(n.ParentIndexNumber)}E${pad(n.IndexNumber)}` : '') : n.Name);

export function remoteView() {
  const l = S.sessions, x = l.find((s) => s.Id === at) || l.find((s) => s.NowPlayingItem) || l[0];
  const head = topbar(backT('Jellyfin remote', '#/activity'), { on: 'activity' });
  if (!x) return head + empty('No players found', 'Open Plundarr or Jellyfin on a TV, phone or another computer. It shows up here once it is signed in.');
  const n = x.NowPlayingItem, ps = x.PlayState || {}, len = n ? (n.RunTimeTicks || 0) / TICKS : 0;
  // Between two answers the time keeps running here.
  const pos = jump != null ? jump : Math.min(len, (ps.PositionTicks || 0) / TICKS + (n && !ps.IsPaused && seen ? (Date.now() - seen) / 1000 : 0));
  const seek = (s) => { jump = Math.max(0, Math.min(len, s)); return state(x, 'Seek', { seekPositionTicks: Math.round(jump * TICKS) }); };
  const list = l.map((s) => B(`${ic(/phone|galaxy|iphone|pixel|android/i.test(s.DeviceName + s.Client) && !/tv/i.test(s.DeviceName + s.Client) ? 'phone' : 'tv', 22, 'color: var(--mut)')}${two(s.DeviceName, s.NowPlayingItem ? (s.PlayState && s.PlayState.IsPaused ? 'Paused: ' : 'Playing: ') + nameOf(s.NowPlayingItem) : 'Nothing playing')}`, `width: 100%; ${flex} gap: 14px; height: 68px; padding: 0 16px; border-radius: 16px; text-align: left; ${s === x ? 'background: var(--soft)' : ''}`, { f: () => { at = s.Id; }, a: s === x ? ' aria-current="true"' : '' })).join('');
  const streams = (n && n.MediaStreams) || [], subs = streams.filter((s) => s.Type === 'Subtitle'), auds = streams.filter((s) => s.Type === 'Audio'), cur = (a, i) => { const s = a.find((y) => y.Index === i); return s ? langName(s.Language) || s.DisplayTitle || 'On' : null; };
  const pick = (el, all, now, cmd, off) => menu(el, 300, () => rows([...(off ? [[null, 'Off', () => general(x, cmd, { Index: '-1' }), { r: now == null || now < 0 ? ic('check', 18, 'color: var(--acc)') : '' }]] : []), ...all.map((s) => [null, s.DisplayTitle || langName(s.Language) || 'Track ' + s.Index, () => general(x, cmd, { Index: String(s.Index) }), { r: s.Index === now ? ic('check', 18, 'color: var(--acc)') : '' }])]));
  const vol = ps.VolumeLevel, canDo = (c) => (x.SupportedCommands || []).includes(c);
  const middle = !n ? `<div style="width: 100%; max-width: 560px; height: 315px; border-radius: 18px; background: var(--soft); ${flex} justify-content: center">${t('Nothing playing', 18, 600, 'var(--mut)')}</div>`
    : `<div style="position: relative; width: 100%; max-width: 560px; height: 315px">${wide(n.Type === 'Episode' ? jfImage(n.Id, 'Primary', 630) : jfImage(n.Id, 'Backdrop', 630), n.Name, 'position: absolute; inset: 0; border-radius: 18px')}</div><div style="display: flex; flex-direction: column; align-items: center; gap: 5px">${t(n.SeriesName || n.Name, 24, 700)}${n.SeriesName ? t(`S${pad(n.ParentIndexNumber)}E${pad(n.IndexNumber)} ${n.Name}`, 15, 500, 'var(--mut)') : t(n.ProductionYear || '', 15, 500, 'var(--mut)')}</div><div style="width: 100%; max-width: 560px; ${flex} gap: 14px; font-size: 14px; font-weight: 600"><span>${timecode(pos)}</span><span style="flex-grow: 1; position: relative; height: 24px; ${flex}">${bar(len ? 100 * pos / len : 0, 6)}${B('', 'position: absolute; inset: 0; width: 100%; height: 100%', { l: 'Seek', f: (e, el) => { const r = el.getBoundingClientRect(); return seek(len * (e.clientX - r.left) / r.width); } })}</span><span>−${timecode(len - pos)}</span></div>
<div style="${flex} gap: 16px">${rb('prev', 'Previous', () => state(x, 'PreviousTrack'))}${rb('−10', 'Back 10 seconds', () => seek(pos - 10))}${rb(ps.IsPaused ? 'playing' : 'pause', ps.IsPaused ? 'Play' : 'Pause', () => state(x, 'PlayPause'), 68, 1)}${rb('+30', 'Forward 30 seconds', () => seek(pos + 30))}${rb('next', 'Next', () => state(x, 'NextTrack'))}</div>
<div style="${flex} gap: 10px; white-space: nowrap; justify-content: center">${vol != null && canDo('SetVolume') ? outl(ic('volume', 20), `Volume ${vol} %`, { p: 18, f: (e, el) => menu(el, 280, () => `<div style="${flex} gap: 10px; height: 44px">${B('−', `width: 44px; height: 40px; border-radius: 10px; background: var(--soft); font-size: 18px; font-weight: 700`, { l: 'Quieter', f: () => { ps.VolumeLevel = Math.max(0, ps.VolumeLevel - 5); return general(x, 'SetVolume', { Volume: String(ps.VolumeLevel) }); } })}<span style="flex-grow: 1; text-align: center">${t(ps.VolumeLevel + ' %', 16, 700)}</span>${B('+', `width: 44px; height: 40px; border-radius: 10px; background: var(--soft); font-size: 18px; font-weight: 700`, { l: 'Louder', f: () => { ps.VolumeLevel = Math.min(100, ps.VolumeLevel + 5); return general(x, 'SetVolume', { Volume: String(ps.VolumeLevel) }); } })}</div>`) }) : ''}${subs.length ? outl(ic('subs', 20), 'Subtitles: ' + (cur(subs, ps.SubtitleStreamIndex) || 'Off'), { p: 18, f: (e, el) => pick(el, subs, ps.SubtitleStreamIndex, 'SetSubtitleStreamIndex', 1) }) : ''}${auds.length > 1 ? outl(ic('speaker', 20), 'Audio: ' + (cur(auds, ps.AudioStreamIndex) || 'Default'), { p: 18, f: (e, el) => pick(el, auds, ps.AudioStreamIndex, 'SetAudioStreamIndex') }) : ''}${outl(ic('stop', 20), 'Stop', { p: 18, f: () => state(x, 'Stop') })}</div>`;
  const nav = (g, l2, c) => rb(g, l2, () => key(x, c), 64);
  return head + `<div style="display: grid; grid-template-columns: 320px minmax(0, 1fr) 300px; gap: 56px; padding: 16px 48px 48px"><section>${lab('Players', '', 'margin-bottom: 8px')}${list}${can('admin') ? `<div style="padding: 14px 16px">${linkb('Jellyfin settings', { h: '#/settings/servers' })}</div>` : ''}</section><section style="display: flex; flex-direction: column; align-items: center; gap: 20px">${middle}</section><section>${lab('Navigation', '', 'margin-bottom: 14px')}<div style="display: grid; grid-template-columns: repeat(3, 64px); gap: 10px; justify-content: center"><span></span>${nav('up', 'Up', 'MoveUp')}<span></span>${nav('back', 'Left', 'MoveLeft')}${B('OK', 'width: 64px; height: 64px; border-radius: 50%; background: var(--inv); color: var(--invFg); font-size: 17px; font-weight: 700', { l: 'Select', f: () => key(x, 'Select') })}${nav('right', 'Right', 'MoveRight')}<span></span>${nav('down', 'Down', 'MoveDown')}<span></span></div><div style="${flex} justify-content: center; gap: 8px; padding-top: 22px">${small('Back', { f: () => key(x, 'Back') })}${small('Home', { f: () => key(x, 'GoHome') })}${small('Menu', { f: () => key(x, 'ToggleContextMenu') })}</div></section></div>`;
}
