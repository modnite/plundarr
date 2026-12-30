// Styled subtitles (ASS and SSA): signs, moving text and drawings are drawn by libass over the video, the way they were made.
// The plain lines stay on the screen until it is ready, and for good on a TV that can't do it.
import { request } from './http.js';

const FANCY = /\\(?:pos|move|org|i?clip|p[1-9]|k|K|t|fr[xyz]?|fa[xy]|fsc[xy])(?![a-z])/;
// Full addresses: its worker looks from its own folder.
const HOME = location.href.replace(/[?#].*$/, '').replace(/[^/]*$/, '') + 'libass/', WAIT = 20000;

/** Is there more in it than lines of speech? */
export const isFancy = (text) => text.split('\n').some((l) => /^Dialogue:/.test(l) && (l.match(/\{[^}]*\}/g) || []).some((x) => FANCY.test(x)));

/** The same file with its spoken lines [by] times as large, and yellow when asked. Signs keep their own look. */
export function restyle(text, by, yellow) {
  if (by === 1 && !yellow) return text;
  const signs = {}, spoken = {}, rows = text.split(/\r?\n/), columns = (l) => l.slice(7).split(',').map((x) => x.trim().toLowerCase());
  let form = [];
  rows.forEach((l) => {
    if (/^Format:/.test(l)) form = columns(l);
    else if (/^Dialogue:/.test(l)) (FANCY.test(l) ? signs : spoken)[(l.slice(9).split(',')[form.indexOf('style')] || '').trim().replace(/^\*/, '')] = true;
  });
  return rows.map((l) => {
    if (/^Format:/.test(l)) form = columns(l);
    if (!/^Style:/.test(l)) return l;
    const f = l.slice(6).split(','), name = f[0].trim().replace(/^\*/, ''), size = form.indexOf('fontsize'), col = form.indexOf('primarycolour');
    if (signs[name] || !spoken[name]) return l;
    if (size > 0) f[size] = String(Math.round(Number(f[size]) * by * 10) / 10);
    if (yellow && col > 0) f[col] = '&H004DE1FF';
    return 'Style:' + f.join(',');
  }).join('\n');
}

let lib = null;
const library = () => lib || (lib = new Promise((ok, no) => {
  const s = document.createElement('script');
  s.src = HOME + 'subtitles-octopus.js'; s.onload = ok; s.onerror = no;
  document.head.appendChild(s);
}));

const fontsOf = (urls) => Promise.all(urls.map((u) => request('GET', u, { timeout: 40000, binary: true })
  .then((r) => (r.status === 200 ? URL.createObjectURL(new Blob([r.bytes])) : null), () => null))).then((l) => l.filter(Boolean));

/** Draws [text] over [video] until close(). [ready] is called once it can; [failed] when this TV can't. */
export function styledSubs(video, text, fonts, ready, failed) {
  let one = null, gone = false, offset = 0, up = 0, timer = 0, own = [];
  // While the buttons show, the lower part of the picture is drawn again above them.
  const low = document.createElement('canvas'), PART = 0.28;
  low.style.cssText = 'position:absolute;display:none;pointer-events:none';
  const drop = () => { clearTimeout(timer); if (one) { try { one.dispose(); } catch (e) { /* its worker never started */ } one = null; } };
  const close = () => { gone = true; if (low.parentNode) low.parentNode.removeChild(low); drop(); own.forEach((u) => URL.revokeObjectURL(u)); };
  const lost = () => { if (gone) return; close(); failed(); };
  const start = (list) => {
    drop();
    // A font it can't read keeps it waiting for ever: then once more without the film's own.
    timer = setTimeout(() => { if (gone) return; if (list.length) start([]); else lost(); }, WAIT);
    try {
      one = new window.SubtitlesOctopus({ video, subContent: text, fonts: list, fallbackFont: HOME + 'default.woff2', workerUrl: HOME + 'subtitles-octopus-worker.js', legacyWorkerUrl: HOME + 'none.js',
        timeOffset: offset, renderMode: 'wasm-blend', targetFps: 24, maxRenderHeight: 1080, onError: lost,
        onReady: () => { if (gone) return; clearTimeout(timer); me.ready = true; one.setIsPaused(video.paused, video.currentTime + offset); ready(); } });
    } catch (e) { lost(); }
  };
  const me = {
    close, ready: false,
    /** Seconds to add to the video's own time. */
    at(s) { if (offset === s) return; offset = s; if (one) one.timeOffset = s; if (one && me.ready && video.paused) one.setIsPaused(true, video.currentTime + s); },
    /** Keeps the words [px] clear of the bottom, out of the way of the buttons; signs higher up stay. Called again and again. */
    lift(px) {
      const c = one && one.canvas;
      if (!c) return;
      if (px !== up) { up = px; c.style.webkitClipPath = c.style.clipPath = px ? 'inset(0 0 ' + PART * 100 + '% 0)' : ''; low.style.display = px ? 'block' : 'none'; }
      if (!px || !c.width) return;
      if (low.parentNode !== c.parentNode) c.parentNode.appendChild(low);
      const h = Math.round(c.height * PART), tall = parseFloat(c.style.height) || 0;
      if (low.width !== c.width || low.height !== h) { low.width = c.width; low.height = h; }
      const x = low.getContext('2d');
      x.clearRect(0, 0, low.width, h); x.drawImage(c, 0, c.height - h, c.width, h, 0, 0, c.width, h);
      low.style.left = c.style.left; low.style.width = c.style.width; low.style.height = tall * PART + 'px'; low.style.top = (parseFloat(c.style.top) || 0) + tall * (1 - PART) - px + 'px';
    },
  };
  Promise.all([library(), fontsOf(fonts)]).then((r) => { own = r[1]; if (!gone) start(own); }).catch(lost);
  return me;
}
