// Settings: the list on the left and the page it opens. Each page is in one of the set-*.js files.
import { phone, upright, turned, B, ask, GL, bb, h1, lab, line, backB } from './kit.js';
import { esc, draw } from './ui.js';
import { topbar, page, where, replace } from './shell.js';
import { use } from './api.js';
import { pref } from './prefs.js';
import { own } from './api.js';
import { S, can, linked } from './data.js';
import { signIn } from './signin.js';
import { servers, downloaders, indexers, devices, failing } from './set-connect.js';
import { folders } from './set-folders.js';
import { quality } from './set-quality.js';
import { rules, lists } from './set-rules.js';
import { playback, notify, look } from './set-watch.js';
import { backup, system } from './set-system.js';
import { compress } from './set-compress.js';

const arr = () => linked('radarr') || linked('sonarr');
// [name, address, page, shown when, for everybody]
const NAV = [
  ['Connections', [['Servers', 'servers', servers], ['Downloaders', 'downloaders', downloaders, arr], ['Indexers', 'indexers', indexers, () => linked('prowlarr')], ['People and devices', 'people', devices]]],
  ['Library', [['Folders and naming', 'folders', folders, arr], ['Quality', 'quality', quality, arr], ['Release rules', 'rules', rules, arr], ['Import lists', 'lists', lists, arr], ['Smaller files', 'smaller', compress, arr]]],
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

// ---- on a phone the list is a page of its own
const ICON = { servers: 'servers', downloaders: 'download', indexers: 'search', people: 'people', folders: 'folder', quality: 'film', rules: 'list', lists: 'plus', playback: 'play', notifications: 'bell', appearance: 'palette', backup: 'copy', system: 'info', logout: 'logout' };
/** How it is with a part, in a few words behind its name. Those that need a look start with *. */
function word(h) {
  if (h === 'servers' && can('admin')) { const d = use('plundarr', 'status', null, 60000).data, l = d ? d.servers.filter((x) => !x.off) : [], no = l.filter((x) => !x.ok).length; return no ? `*${no} not answering` : l.length ? `${l.length} connected` : ''; }
  if (h === 'indexers') { const n = failing().length; return n ? `*${n} not working` : ''; }
  if (h === 'downloaders') { const l = use(linked('radarr') ? 'radarr' : 'sonarr', 'downloadclient', null, 60000).data; return l ? `${l.filter((x) => x.enable).length} in use` : ''; }
  return h === 'appearance' ? { auto: 'Auto', amoled: 'AMOLED', dark: 'Dark', light: 'Light' }[pref.theme] || '' : '';
}
const listPage = () => page((upright() ? h1('Settings', 30) : h1('Settings', 25)) + `<div class="setlist">${NAV.map(([g, l]) => [g, l.filter(shown)]).filter(([, l]) => l.length).map(([g, l]) => `<section>${lab(g, '', 'margin: 14px 0 2px', 14.5)}${l.map(([s, h]) => { const w = word(h), bad = w[0] === '*'; return line(ICON[h], s, '', '', { min: 48, ...(h === 'logout' ? { f: logout, r2: ' ' } : { h: '#/settings/' + h }), v: w.replace(/^\*/, ''), vc: bad ? 'var(--bad)' : '' }); }).join('')}</section>`).join('')}</div>`);
const phoneList = (args) => phone() && (!args[0] || args[0] === 'logout');

let last = null;
const swap = (args) => { const p = args ? current(args)[2] : null; if (last && last !== p && last.close) last.close(); if (p && p !== last && p.open) p.open(); last = p; };
export const settingsPage = {
  title: (args) => (phoneList(args) ? 'Settings' : current(args)[0]),
  open: (args) => { swap(phoneList(args) ? null : args); if (args[0] === 'logout') setTimeout(logout, 0); },
  close: () => swap(null),
  esc: () => !!(last && last.esc && last.esc(where().args.slice(1))),
  view: (args) => {
    if (phoneList(args)) return listPage();
    const x = current(args);
    if (phone()) return page(`<div data-key="set-${esc(x[1])}" class="setp">${args[1] === 'profile' || args[1] === 'limits' ? '' : `<div style="margin-bottom: ${upright() ? 14 : 10}px">${backB('Settings', '#/settings')}</div>`}${x[2].view(args.slice(1))}</div>`);
    return topbar() + `<div class="setpage">${nav(x[1])}<main data-key="set-${esc(x[1])}">${x[2].view(args.slice(1))}</main></div>`;
  },
};
