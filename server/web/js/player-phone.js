// How the player is laid out on a phone. Upright: the picture with everything under it. Turned: the picture fills the screen, one row of buttons, and panels on the right.
import { esc, on } from './ui.js';
import { ic, flex, B, bb, cut, GL, SG, upright, turned, narrow } from './kit.js';
import { pref, zoom } from './prefs.js';

const high = () => innerHeight / zoom(), TOP = () => (high() < 600 ? 62 : 86), PIC = () => innerWidth * 0.5625 / zoom();
/** Where the picture goes. */
export const stageAt = () => (upright() ? `top: ${TOP()}px; left: 0; right: 0; height: ${PIC()}px` : 'inset: 0');
/** Where the wheel turns while it loads. */
export const spinAt = () => (upright() ? `top: ${TOP() + PIC() / 2}px` : 'top: 45%');
/** How much of the picture's bottom the buttons cover, and what a panel or the next episode covers on its right. Subtitles stay clear of both. */
export const covered = (up) => (upright() || !up ? 0 : 158 * zoom());
export const beside = (panel, next) => (turned() ? (panel ? 320 : next ? 360 : 0) * zoom() : 0);
/** Subtitles are sized for a picture this high, so they stay readable on a small one. */
export const subHeight = () => (upright() ? 360 : Math.min(innerHeight, innerWidth * 0.5625));

const word = (x, g, s, f, o = {}) => B(`${ic(g, o.is || 24, '', '', 1.6)}<span style="font-size: ${tight() ? 11.5 : o.z || 13}px; font-weight: ${o.on ? 600 : 500}; white-space: nowrap">${esc(s)}</span>`, `${o.w ? `width: ${o.w}px; ` : ''}min-width: 0; height: ${o.h || 60}px; padding: 0 ${o.w ? 0 : 3}px; border-radius: ${o.on ? 21 : 14}px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 7px; ${o.on ? 'background: var(--accent); color: var(--on)' : ''}`, { f, l: o.l, a: o.p ? ` aria-expanded="${x.P.panel === o.p}"` : '' });
const small = (x, g, s, f, o = {}) => B(`${ic(g, 17)}<span>${esc(s)}</span>`, `${flex} flex-shrink: 0; gap: ${tight() ? 4 : 6}px; height: 44px; padding: 0 ${tight() ? 2 : 5}px; border-radius: 13px; font-size: ${tight() ? 12.5 : 15}px; font-weight: 500; white-space: nowrap`, { f, a: o.p ? ` aria-expanded="${x.P.panel === o.p}"` : '' });
/** Turned with a larger text size: the row still has to fit. */
const tight = () => turned() && innerWidth / zoom() < 700;
const canPip = (x) => document.pictureInPictureEnabled && !x.P.casting;

export function top(x) {
  const open = turned() && x.P.panel, side = 'max(16px, env(safe-area-inset-left))';
  if (x.P.error) return `<div style="position: absolute; left: ${side}; top: 12px">${bb('back', 'Back', { f: () => x.leave() })}</div>`;
  return `<div data-key="card" style="position: absolute; left: ${side}; right: ${open ? 324 : 16}px; top: ${upright() && high() >= 600 ? 14 : 8}px; ${flex} gap: ${tight() ? 4 : 8}px">${small(x, 'back', 'Back', () => x.leave())}<div style="flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 1px">${x.P.item ? cut(x.title(), upright() ? 19 : 20, 500) : ''}<span class="cut" style="font-size: ${tight() ? 11 : 14.5}px; color: var(--lt); white-space: nowrap">${x.P.item ? x.sub() : ''}</span></div>${upright() || open ? '' : (x.P.next ? small(x, 'next', 'Next episode', () => x.next()) : '') + (canPip(x) ? small(x, 'pip', 'Picture in picture', x.pip) : '') + small(x, 'download', 'Download', x.show('download'), { p: 'download' }) + small(x, document.fullscreenElement ? 'unfull' : 'full', document.fullscreenElement ? 'Exit full screen' : 'Full screen', x.full)}</div>`;
}

export function bottom(x) {
  const off = pref.muted || !pref.volume, loud = x.P.loud && Date.now() - x.P.loud < 1500, still = x.paused(), up = upright(), tall = high() >= 640;
  const vol = [off ? 'mute' : 'speaker', loud ? Math.round((off ? 0 : pref.volume) * 100) + '%' : off ? 'Muted' : 'Volume', x.show('volume'), { p: 'volume', l: 'Volume' }], auto = x.episode() ? [['fwd', pref.autoSkip ? 'Auto skip on' : 'Auto skip off', x.auto]] : [];
  const tracks = [['subs', 'Subtitles', x.show('subs'), { p: 'subs' }], ['vol', 'Audio', x.show('audio'), { p: 'audio' }], ['speed', 'Speed', x.show('speed'), { p: 'speed' }], ['film', 'Quality', x.show('quality'), { p: 'quality', l: 'Streaming quality' }]];
  const rest = [['people', 'Together', x.show('together'), { p: 'together' }], ['cast', 'Cast', x.show('cast'), { p: 'cast' }]];
  const w = up ? (narrow() ? 78 : 104) : tight() ? 64 : 80, h = up ? (tall ? 86 : 70) : 68, three = word(x, 'restart', 'Back ' + pref.skipBack, () => x.skip(-pref.skipBack), { h, z: up ? 15 : 13, is: up ? 28 : 25 }) + word(x, still ? 'play' : 'pause', still ? 'Play' : 'Pause', x.toggle, { w, h, on: 1, z: up ? 15 : 13, is: up ? 32 : 28 }) + word(x, 'fwd', 'Forward ' + pref.skipForward, () => x.skip(pref.skipForward), { h, z: up ? 15 : 13, is: up ? 28 : 25 });
  const all = (l) => l.map((a) => word(x, ...a)).join('');
  if (!up) {
    const open = x.P.panel;
    return `<div data-key="card2" style="position: absolute; left: max(16px, env(safe-area-inset-left)); right: ${open ? 324 : 16}px; bottom: calc(10px + env(safe-area-inset-bottom))"><div style="margin: 0 8px">${x.line()}</div><div style="${flex} justify-content: ${open ? 'center; gap: 22px' : 'space-between'}; margin-top: 12px">${open ? three : all(tracks) + three + all([vol, ...auto, ...rest])}</div></div>`;
  }
  const grid = [...tracks, vol, ...rest, ['download', 'Download', x.show('download'), { p: 'download' }]], more = [...auto, ...(x.P.next ? [['next', 'Next episode', () => x.next()]] : [])];
  return `<div data-key="card2" class="scroll" style="position: absolute; left: 0; right: 0; top: ${TOP() + PIC()}px; bottom: 0; box-sizing: border-box; padding: 26px 20px calc(18px + env(safe-area-inset-bottom)); display: flex; flex-direction: column; gap: ${tall && !more.length ? 20 : 11}px">
<div style="flex-shrink: 0">${x.line()}</div>
<div style="flex-shrink: 0; display: grid; grid-template-columns: 1fr auto 1fr; justify-items: center; align-items: center">${three}</div>
<div style="flex-shrink: 0; display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 4px 0">${grid.map(([g, s, f, o]) => word(x, g, s, f, { z: 13.5, ...o })).join('')}</div>
${more.length ? `<div style="flex-shrink: 0; ${flex} justify-content: space-around">${more.map((a) => small(x, ...a)).join('')}</div>` : ''}
<div style="flex-shrink: 0; margin-top: auto; ${flex} flex-wrap: wrap; gap: 10px">${bb('full', 'Full screen', { x: 'flex: 1 1 auto; height: 50px', f: x.full })}${canPip(x) ? bb('pip', 'Picture in picture', { p: 9, g: 7, x: 'flex: 1 1 auto; height: 50px', f: x.pip }) : ''}</div></div>`;
}

/** A panel: from the bottom upright, on the right when turned. */
export function panel(x, name, body) {
  const close = () => { x.P.panel = ''; }, head = `<div style="flex-shrink: 0; padding: 0 14px 8px; font-size: 19px; line-height: 1.25; font-weight: 500">${name}</div><div class="scroll" style="min-height: 0; overscroll-behavior: contain">${body}</div>`;
  if (turned()) return `<div data-key="panel" role="region" aria-label="${name}" style="backdrop-filter: blur(26px) saturate(1.5); pointer-events: auto; position: absolute; right: 12px; top: 12px; ${x.P.panel === 'subs' ? 'bottom: 12px' : `max-height: ${high() - 24}px`}; width: 296px; box-sizing: border-box; padding: 14px 8px 8px; border-radius: 22px; ${GL}; display: flex; flex-direction: column">${head}</div>`;
  return `<div data-key="veil" aria-hidden="true" style="position: absolute; inset: 0; pointer-events: auto; background: #0008"${on('c', close)}></div><div data-key="panel" role="region" aria-label="${name}" style="backdrop-filter: blur(34px) saturate(1.4); pointer-events: auto; position: absolute; left: 0; right: 0; bottom: 0; max-height: ${high() - TOP() - PIC() * 0.4}px; box-sizing: border-box; padding: 22px 8px calc(18px + env(safe-area-inset-bottom)); border-radius: 30px 30px 0 0; ${SG}; display: flex; flex-direction: column">${head}<div style="flex-shrink: 0; padding: 12px 12px 0; display: flex">${bb('', 'Close', { x: 'flex: 1; height: 50px', f: close })}</div></div>`;
}
/** The button to skip an intro, and what comes next at the end. */
export const promptAt = (next, bar) => (upright() ? (next ? `left: 0; right: 0; bottom: 0; padding: 10px 20px calc(20px + env(safe-area-inset-bottom)); border-radius: 30px 30px 0 0; ${SG}` : `right: 12px; top: ${TOP() + PIC() - 62}px`) : `right: 20px; ${next ? `width: 330px; ${bar ? 'bottom: 158px' : 'top: 50%; transform: translateY(-50%)'}` : `bottom: ${bar ? 158 : 24}px`}`);
export const promptPic = () => Math.max(0, Math.min(170, high() - 170));
