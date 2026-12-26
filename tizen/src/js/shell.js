// The main page: which section is up, and picking several things in it.
import { clear } from './ui.js';
import { focus, preferred } from './nav.js';

/** main, top, menu, selbar, content, views by section, act (the word Activity); lastKeyAt: when the remote was last pressed. */
export const shell = { up: false, section: 'movies', views: {}, lastKeyAt: 0 };
export const here = () => shell.views[shell.section];

/** While picking, the menu makes way for what can be done with the picked ones. */
export function syncBar() {
  const v = here();
  if (!shell.up) return;
  const on = !!(v && v._picks && v._picks.on);
  shell.top.classList.toggle('picking', on);
  shell.main.classList.toggle('picking', on);
  if (on) v._fillBar(shell.selbar); else clear(shell.selbar);
}

/** Leaves picking and puts the remote back on the Select button it began with. */
export function stopPicking(v) {
  const inBar = shell.selbar.contains(document.activeElement);
  v._picks.stop();
  v._redraw();
  syncBar();
  const a = document.activeElement;
  if (inBar || !a || a === document.body || !document.body.contains(a)) focus(v.querySelector('[data-k="select"]') || preferred(v) || preferred(shell.top));
}

/** Back while picking: first up to the buttons, then out. */
export function backFromPicking(v) {
  if (!v._picks || !v._picks.on) return false;
  if (shell.selbar.contains(document.activeElement)) stopPicking(v); else focus(shell.selbar.querySelector('[data-k="done"]') || preferred(shell.selbar));
  return true;
}
