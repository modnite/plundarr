import { flex, t, grow, key, h3, dialog } from './kit.js';
const kc = (a) => a.map(([ks, s]) => `<div style="${flex} gap: 12px; height: 44px; border-bottom: 1px solid var(--line)">${t(s, 15, 500)}${grow}${ks.split(' ').map((k) => key(k)).join('')}</div>`).join('');
/** The list of keys, opened with ? on any page. */
export const shortcuts = () => dialog(() => ({
  title: 'Keyboard shortcuts', w: 820, foot: t('Press ? on any page to see this.', 14, 500, 'var(--mut)'),
  body: `<div style="display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 0 44px"><div>${h3('Anywhere', 'margin-top: 6px')}${kc([['/', 'Search or add'], ['M', 'Movies'], ['S', 'Shows'], ['A', 'Activity'], [',', 'Settings'], ['Esc', 'Back or close'], ['?', 'This list']])}${h3('Library')}${kc([['← ↑ ↓ →', 'Move between titles'], ['Enter', 'Open details'], ['P', 'Play'], ['X', 'Select']])}</div><div>${h3('Player', 'margin-top: 6px')}${kc([['Space', 'Play or pause'], ['←', 'Back 10 seconds'], ['→', 'Forward 30 seconds'], ['↑ ↓', 'Volume'], ['M', 'Mute'], ['F', 'Full screen'], ['C', 'Audio & subtitles'], ['O', 'Options'], ['< >', 'Slower or faster'], ['N', 'Next episode'], ['Enter', 'Skip intro']])}</div></div>`,
}));
