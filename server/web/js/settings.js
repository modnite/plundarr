// Settings: the list on the left and the page it opens. Each page is in one of the set-*.js files.
import { B, ask, GL } from './kit.js';
import { esc, draw } from './ui.js';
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

const arr = () => linked('radarr') || linked('sonarr');
// [name, address, page, shown when, for everybody]
const NAV = [
  ['Connections', [['Servers', 'servers', servers], ['Downloaders', 'downloaders', downloaders, arr], ['Indexers', 'indexers', indexers, () => linked('prowlarr')], ['People and devices', 'people', devices]]],
  ['Library', [['Folders and naming', 'folders', folders, arr], ['Quality', 'quality', quality, arr], ['Release rules', 'rules', rules, arr], ['Import lists', 'lists', lists, arr]]],
  ['Watching', [['Playback', 'playback', playback, null, 1], ['Notifications', 'notifications', notify, null, 1], ['Appearance', 'appearance', look, null, 1]]],
  ['Plundarr', [['Copy and back up', 'backup', backup], ['System', 'system', system], ['Log out', 'logout', null, null, 1]]],
];
const shown = (x) => (x[4] || can('admin')) && (!x[3] || x[3]());
const pages = () => NAV.flatMap(([, l]) => l).filter(shown);
const current = (args) => pages().find((x) => x[1] === args[0]) || pages()[0];

async function logout() {
  if (!await ask('Log out?', 'This browser is signed out. Phones and TVs stay signed in.', ['logout', 'Log out'], { keep: 'Stay signed in' })) return;
  await own.post('logout').catch(() => {});
  S.me = null;
  signIn();
  draw();
}
function nav(on) {
  return `<nav aria-label="Settings">${NAV.map(([g, l]) => [g, l.filter(shown)]).filter(([, l]) => l.length).map(([g, l]) => `<h2 style="margin: 0; padding-left: 12px; font-size: 14.5px; line-height: 32px; font-weight: 400; color: var(--lt)">${g}</h2>${l.map(([s, h]) => {
    const bad = h === 'indexers' ? failing().length : 0;
    return B(`${esc(s)}${bad ? `<span style="color: var(--pink)">${bad}</span>` : ''}`, `width: 100%; display: flex; align-items: center; gap: 8px; height: 36px; padding: 0 12px; border-radius: 11px; font-size: 16.5px; white-space: nowrap; font-weight: ${on === h ? `600; ${GL}` : 500}`, h === 'logout' ? { f: logout } : { h: '#/settings/' + h, l: bad ? `${s}, ${bad} not working` : '', f: () => replace('#/settings/' + h), a: on === h ? ' aria-current="page"' : '' });
  }).join('')}`).join('')}</nav>`;
}

let last = null;
const swap = (args) => { const p = args ? current(args)[2] : null; if (last && last !== p && last.close) last.close(); if (p && p !== last && p.open) p.open(); last = p; };
export const settingsPage = {
  title: (args) => current(args)[0],
  open: (args) => { swap(args); if (args[0] === 'logout') setTimeout(logout, 0); },
  close: () => swap(null),
  esc: () => !!(last && last.esc && last.esc(where().args.slice(1))),
  view: (args) => {
    const x = current(args);
    return topbar() + `<div class="setpage">${nav(x[1])}<main data-key="set-${esc(x[1])}">${x[2].view(args.slice(1))}</main></div>`;
  },
};
