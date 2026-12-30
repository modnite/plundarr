// Styled subtitles (ASS and SSA). Plain ones become lines the page draws in the viewer's own size and colour; those with
// signs, moving text or drawings go to libass, which draws them the way they were made.

const FANCY = /\\(?:pos|move|org|i?clip|p[1-9]|k|K|t|fr[xyz]?|fa[xy]|fsc[xy])(?![a-z])/;

/** { styled, lines: [{from, to, html, top}], text } of a subtitle file. */
export function readAss(text) {
  const styles = {}, out = [], seen = new Set(), sec = (s) => s.trim().split(':').reduce((a, x) => a * 60 + Number(x), 0), esc = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
  let part = '', form = [], styled = 0, old = false;
  text.replace(/^\uFEFF/, '').split(/\r?\n/).forEach((l) => {
    if (l[0] === '[') { part = l.toLowerCase(); old = old || part.startsWith('[v4 styles'); return; }
    const c = l.indexOf(':'), key = l.slice(0, c), rest = l.slice(c + 1).trim();
    if (key === 'Format') { form = rest.split(',').map((x) => x.trim().toLowerCase()); return; }
    if (key !== 'Style' && key !== 'Dialogue') return;
    const f = rest.split(','), get = (n) => (f[form.indexOf(n)] || '').trim();
    if (key === 'Style') { const a = Number(get('alignment')); styles[get('name').replace(/^\*/, '')] = { italic: Number(get('italic')) !== 0, top: old ? a >= 5 && a <= 7 : a >= 7 }; return; }
    if (!part.startsWith('[events')) return;
    const raw = f.slice(form.length - 1).join(','), st = styles[get('style').replace(/^\*/, '')] || {}, fancy = (raw.match(/\{[^}]*\}/g) || []).some((x) => FANCY.test(x));
    if (fancy) styled++;
    const from = sec(get('start')), to = sec(get('end')), at = /\\an?(\d+)/.exec(raw);
    let drawing = false, italic = st.italic, html = '';
    raw.split(/(\{[^}]*\})/).forEach((x) => {
      if (x[0] === '{' && x.endsWith('}')) {
        // Only what starts with a backslash is an instruction; the rest between braces is a note between translators.
        (x.match(/\\(?:p\d+|i[01]?(?![a-z]))/g) || []).forEach((k) => { if (k[1] === 'p') drawing = k !== '\\p0'; else italic = k === '\\i' ? st.italic : k === '\\i1'; });
        return;
      }
      if (drawing || !x) return;
      const s = esc(x.replace(/\\h/g, '\u00A0')).replace(/\\N/g, '<br>').replace(/\\n/g, ' ');
      html += italic && x.trim() ? `<i>${s}</i>` : s;
    });
    const bare = html.replace(/<[^>]*>/g, '').trim(), id = from + '|' + to + '|' + bare;
    // Without libass, single letters of a sign and its shadows would only pile up.
    if (!bare || !(to > from) || seen.has(id) || (fancy && bare.length < 3)) return;
    seen.add(id);
    out.push({ from, to, html: html.trim(), top: at ? /\\an/.test(at[0]) ? Number(at[1]) >= 7 : Number(at[1]) >= 5 && Number(at[1]) <= 7 : !!st.top });
  });
  return { styled: styled > 0, lines: out.sort((a, b) => a.from - b.from), text };
}

/** The same file with its spoken lines [by] times as large, and yellow when asked. Signs keep their own look. */
export function restyle(text, by, yellow) {
  if (by === 1 && !yellow) return text;
  const signs = new Set(), spoken = new Set(), rows = text.split(/\r?\n/);
  let form = [];
  rows.forEach((l) => {
    if (/^Format:/.test(l)) form = l.slice(7).split(',').map((x) => x.trim().toLowerCase());
    else if (/^Dialogue:/.test(l)) (FANCY.test(l) ? signs : spoken).add((l.slice(9).split(',')[form.indexOf('style')] || '').trim().replace(/^\*/, ''));
  });
  return rows.map((l) => {
    if (/^Format:/.test(l)) form = l.slice(7).split(',').map((x) => x.trim().toLowerCase());
    if (!/^Style:/.test(l)) return l;
    const f = l.slice(6).split(','), name = f[0].trim().replace(/^\*/, ''), size = form.indexOf('fontsize'), col = form.indexOf('primarycolour');
    if (signs.has(name) || !spoken.has(name)) return l;
    if (size > 0) f[size] = String(Math.round(Number(f[size]) * by * 10) / 10);
    if (yellow && col > 0) f[col] = '&H004DE1FF';
    return 'Style:' + f.join(',');
  }).join('\n');
}

let lib = null;
const library = () => (window.SubtitlesOctopus ? Promise.resolve() : lib || (lib = new Promise((ok, no) => { const s = document.createElement('script'); s.src = '/js/vendor/libass/subtitles-octopus.js'; s.onload = ok; s.onerror = () => { lib = null; no(new Error('libass')); }; document.head.append(s); })));

/** The film's own fonts as blob addresses. One that doesn't arrive is left out: libass would wait for it for ever. */
const kept = { of: '', list: null };
function fontsOf(urls) {
  const of = urls.join();
  if (kept.of === of && kept.list) return kept.list;
  if (kept.list) kept.list.then((l) => l.forEach((u) => URL.revokeObjectURL(u)));
  kept.of = of;
  return (kept.list = Promise.all(urls.map(async (u) => {
    const stop = new AbortController(), timer = setTimeout(() => stop.abort(), 40000);
    try { const r = await fetch(u, { credentials: 'same-origin', signal: stop.signal }); return r.ok ? URL.createObjectURL(await r.blob()) : null; } catch (e) { return null; } finally { clearTimeout(timer); }
  })).then((l) => l.filter(Boolean)));
}

/** Lets libass draw [text] over [video] until close(). [failed] is called when this browser can't. */
export function styledSubs(video, text, fonts, failed) {
  let one = null, gone = false, offset = 0, up = 0;
  // While the buttons show, the lower part of the picture is drawn again above them: the words move, signs higher up stay.
  const low = document.createElement('canvas'), PART = 0.28;
  low.style.cssText = 'position:absolute;display:none;pointer-events:none';
  const lost = () => { if (gone) return; close(); failed(); };
  // A film that stands still sends no word of where it is, and nothing would be drawn until it plays.
  const now = () => { if (one) one.setIsPaused(video.paused, video.currentTime + offset); };
  function close() { gone = true; low.remove(); if (one) { try { one.dispose(); } catch (e) { /* its worker never started */ } one = null; } }
  Promise.all([library(), fontsOf(fonts)]).then(([, own]) => {
    if (gone) return;
    one = new window.SubtitlesOctopus({ video, subContent: text, fonts: own, fallbackFont: '/js/vendor/libass/default.woff2', workerUrl: '/js/vendor/libass/subtitles-octopus-worker.js', legacyWorkerUrl: '/js/vendor/libass/none.js', timeOffset: offset, renderMode: 'wasm-blend', targetFps: 24, maxRenderHeight: 1080, onReady: () => { me.ready = true; now(); }, onError: lost });
  }).catch(lost);
  const me = {
    close, ready: false,
    /** Seconds the subtitles come later than the file says. */
    delay(s) { if (offset === -s) return; offset = -s; if (one) one.timeOffset = offset; },
    /** Keeps the words [px] clear of the bottom, out of the way of the buttons. Called again and again while they show. */
    lift(px) {
      const c = one && one.canvas;
      if (!c) return;
      if (px !== up) { up = px; c.style.clipPath = px ? `inset(0 0 ${PART * 100}% 0)` : ''; low.style.display = px ? 'block' : 'none'; }
      if (!px || !c.width) return;
      if (low.parentNode !== c.parentNode) c.parentNode.append(low);
      const h = Math.round(c.height * PART), tall = parseFloat(c.style.height) || 0;
      if (low.width !== c.width || low.height !== h) { low.width = c.width; low.height = h; }
      const x = low.getContext('2d');
      x.clearRect(0, 0, low.width, h); x.drawImage(c, 0, c.height - h, c.width, h, 0, 0, c.width, h);
      low.style.left = c.style.left; low.style.width = c.style.width; low.style.height = tall * PART + 'px'; low.style.top = (parseFloat(c.style.top) || 0) + tall * (1 - PART) - px + 'px';
    },
    node: () => one && one.canvasParent,
  };
  return me;
}
