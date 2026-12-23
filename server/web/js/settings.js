// Settings: the list on the left and the page it opens. Each page is in one of the set-*.js files.
import { flex, B, grow, tile, backT } from './kit.js';
import { esc, toast, draw } from './ui.js';
import { topbar, where, replace } from './shell.js';
import { own } from './api.js';
import { S, can, linked } from './data.js';
import { signIn } from './signin.js';
import { servers, downloaders, indexers, devices, failing } from './set-connect.js';
import { folders } from './set-folders.js';
import { quality } from './set-quality.js';
import { rules, lists } from './set-rules.js';
import { playback, notify, look } from './set-watch.js';
import { backup, system } from './set-system.js';

const A = 'var(--acc)', J = 'var(--jf)', P = 'var(--pw)', F = 'var(--fg)';
const arr = () => linked('radarr') || linked('sonarr');
// [icon, name, address, colour, page, shown when]
const NAV = [
  ['Connections', [['servers', 'Servers', 'servers', A, servers], ['download', 'Downloaders', 'downloaders', A, downloaders, arr], ['indexers', 'Indexers', 'indexers', P, indexers, () => linked('prowlarr')], ['phone', 'People and devices', 'people', J, devices]]],
  ['Library', [['folder', 'Folders and naming', 'folders', A, folders, arr], ['star', 'Quality', 'quality', A, quality, arr], ['rules', 'Release rules', 'rules', A, rules, arr], ['lists', 'Import lists', 'lists', A, lists, arr]]],
  ['Watching', [['screen', 'Playback', 'playback', J, playback, null, 1], ['bell', 'Notifications', 'notifications', F, notify, null, 1], ['palette', 'Appearance', 'appearance', F, look, null, 1]]],
  ['Plundarr', [['copy', 'Copy and back up', 'backup', F, backup], ['pulse', 'System', 'system', F, system], ['logout', 'Log out', 'logout', F, null, null, 1]]],
];
const shown = (x) => (x[6] || can('admin')) && (!x[5] || x[5]());
const pages = () => NAV.flatMap(([, l]) => l).filter(shown);
const current = (args) => pages().find((x) => x[2] === args[0]) || pages()[0];

async function logout() {
  await own.post('logout').catch(() => {});
  S.me = null;
  signIn();
  draw();
}
function nav(on) {
  const bad = failing().length;
  return `<nav aria-label="Settings" style="width: 270px">${NAV.map(([g, l]) => [g, l.filter(shown)]).filter(([, l]) => l.length).map(([g, l], i) => `<h2 style="margin: ${i ? 18 : 0}px 0 6px 10px; font-size: 13px; font-weight: 600; color: var(--mut)">${g}</h2>${l.map(([gl, s, h, c]) => {
    const w = h === 'indexers' && bad ? `${bad} failing` : '';
    return B(`${tile(gl, c, 32)}<span>${s}</span>${w ? `${grow}<span style="font-size: 13px; font-weight: 600; color: var(--acc)">${w}</span>` : ''}`, `width: 100%; ${flex} gap: 12px; height: 44px; padding: 0 12px 0 6px; border-radius: 14px; font-size: 15px; white-space: nowrap; ${on === h ? 'background: var(--soft); font-weight: 700' : 'font-weight: 500'}`, h === 'logout' ? { f: logout } : { h: '#/settings/' + h, f: () => replace('#/settings/' + h), a: on === h ? ' aria-current="page"' : '' });
  }).join('')}`).join('')}</nav>`;
}

let last = null;
const swap = (args) => { const p = args ? current(args)[4] : null; if (last && last !== p && last.close) last.close(); if (p && p !== last && p.open) p.open(); last = p; };
export const settingsPage = {
  title: (args) => current(args)[1],
  open: (args) => { if (args[0] === 'logout') { toast('Use Log out at the bottom of the list.'); } swap(args); },
  close: () => swap(null),
  esc: () => !!(last && last.esc && last.esc(where().args.slice(1))),
  view: (args) => {
    const x = current(args);
    return topbar(backT('Settings'), { on: 'settings' }) + `<div style="display: grid; grid-template-columns: 270px minmax(0, ${x[4].max || 960}px); gap: 64px; padding: 4px 48px 64px">${nav(x[2])}<main data-key="set-${esc(x[2])}">${x[4].view(args.slice(1))}</main></div>`;
  },
};
