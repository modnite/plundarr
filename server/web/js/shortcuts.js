// The list of keys, opened with ? on any page.
import { dialog, closeB, cols, line } from './kit.js';
import { pref } from './prefs.js';

const list = (a) => `<div>${a.map(([s, k]) => line(null, s, '', '', { min: 42, w: 400, z: 16, v: k })).join('')}</div>`;
export const shortcuts = () => {
  let all = false;
  const film = location.hash.startsWith('#/play/');
  const player = [['Play or pause', 'Space'], ['Back ' + pref.skipBack, '←'], ['Forward ' + pref.skipForward, '→'], ['Louder', '↑'], ['Quieter', '↓'], ['Slower or faster', '< >'], ['Next episode', 'N'], ['Skip intro', 'Enter']], player2 = [['Full screen', 'F'], ['Mute', 'M'], ['Subtitles', 'C'], ['Audio', 'A'], ['Streaming quality', 'O'], ['Search', '/'], ['Close', 'Esc'], ['This list', '?']];
  const pages = [['Search or add', '/'], ['Movies', 'M'], ['Shows', 'S'], ['Activity', 'A'], ['Settings', ','], ['Back or close', 'Esc']], pages2 = [['Move between titles', '← ↑ ↓ →'], ['Open a title', 'Enter'], ['Play', 'P'], ['Select', 'X'], ['This list', '?']];
  dialog(() => ({ title: 'Keyboard shortcuts', w: 620, body: cols(2, (film !== all ? list(player) + list(player2) : list(pages) + list(pages2)), 'gap: 0 36px') + line(null, film !== all ? 'Keys on the other pages' : 'Keys while watching', '', '', { f: () => { all = !all; }, min: 46 }), foot: closeB() }));
};
