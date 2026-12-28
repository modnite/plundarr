// Blu-ray picture subtitles (PGS, a .sup file), drawn over the video. Burned in by Jellyfin they'd make the server
// convert the whole film, and every skip then waits for that. The same file is used by the Samsung TV app.
const PALETTE = 0x14, OBJECT = 0x15, SHOW = 0x16, END = 0x80;

/** Finds where every picture starts; the pictures themselves are only unpacked when they are shown. */
export function readSup(buffer) {
  const b = new Uint8Array(buffer), v = new DataView(buffer), sets = [];
  let now = null;
  for (let i = 0; i + 13 <= b.length;) {
    if (b[i] !== 0x50 || b[i + 1] !== 0x47) break;
    const type = b[i + 10], at = i + 13, end = at + v.getUint16(i + 11);
    if (end > b.length) break;
    if (type === SHOW && end - at >= 11) sets.push(now = { from: v.getUint32(i + 2) / 90000, fresh: (b[at + 7] & 0xC0) !== 0, shows: b[at + 10] > 0, parts: [] });
    if (now && type !== END) now.parts.push([type, at, end]);
    i = end;
  }
  return { b, v, sets, last: -1, state: null };
}

/** Which picture is on at [t] seconds, or -1. */
export function supAt(sup, t) {
  const s = sup.sets;
  let lo = 0, hi = s.length;
  while (lo < hi) { const m = (lo + hi) >> 1; if (s[m].from <= t) lo = m + 1; else hi = m; }
  return lo > 0 && s[lo - 1].shows ? lo - 1 : -1;
}

function colours(b, at, end, hd) {
  const p = new Uint8Array(1024), r = hd ? 1.793 : 1.596, g1 = hd ? 0.213 : 0.392, g2 = hd ? 0.533 : 0.813, bl = hd ? 2.112 : 2.017;
  for (let i = at + 2; i + 5 <= end; i += 5) {
    const o = b[i] * 4, y = 1.164 * (b[i + 1] - 16), cr = b[i + 2] - 128, cb = b[i + 3] - 128, put = (n, x) => { p[o + n] = Math.max(0, Math.min(255, Math.round(x))); };
    put(0, y + r * cr); put(1, y - g1 * cb - g2 * cr); put(2, y + bl * cb); p[o + 3] = b[i + 4];
  }
  return p;
}

function unpack(o, pal) {
  const out = new Uint8ClampedArray(o.w * o.h * 4), d = o.data;
  let x = 0, y = 0;
  for (let i = 0; i < d.length && y < o.h;) {
    let c = d[i++], n = 1;
    if (!c) {
      const f = d[i++];
      if (!f) { x = 0; y++; continue; }
      n = f & 0x3F;
      if (f & 0x40) n = (n << 8) | d[i++];
      c = f & 0x80 ? d[i++] : 0;
    }
    const a = pal && pal[c * 4 + 3];
    for (; n > 0 && x < o.w; n--, x++) if (a) { const q = (y * o.w + x) * 4; out[q] = pal[c * 4]; out[q + 1] = pal[c * 4 + 1]; out[q + 2] = pal[c * 4 + 2]; out[q + 3] = a; }
  }
  return out;
}

/** The picture at place [n]: the size of the whole screen it was made for, and its pieces as RGBA. */
export function supPicture(sup, n) {
  const { b, v, sets } = sup;
  // A picture may reuse pieces of the ones before it, back to the last fresh start.
  let i = n;
  if (sup.state && sup.last < n && !sets.slice(sup.last + 1, n + 1).some((s) => s.fresh)) i = sup.last + 1;
  else { while (i > 0 && !sets[i].fresh) i--; sup.state = { pal: {}, obj: {} }; }
  const st = sup.state;
  let show = null;
  for (; i <= n; i++) {
    for (const [type, at, end] of sets[i].parts) {
      if (type === SHOW) {
        show = { w: v.getUint16(at), h: v.getUint16(at + 2), pal: b[at + 9], list: [] };
        for (let k = 0, q = at + 11; k < b[at + 10] && q + 8 <= end; k++) {
          const crop = (b[q + 3] & 0x80) !== 0 && q + 16 <= end, one = { id: v.getUint16(q), x: v.getUint16(q + 4), y: v.getUint16(q + 6) };
          if (crop) one.crop = [v.getUint16(q + 8), v.getUint16(q + 10), v.getUint16(q + 12), v.getUint16(q + 14)];
          show.list.push(one); q += crop ? 16 : 8;
        }
      } else if (type === PALETTE) {
        const now = colours(b, at, end, !show || show.h > 576), old = st.pal[b[at]];
        // Later palettes of the same run only name the colours that change.
        if (old && !sets[i].fresh) { for (let q = at + 2; q + 5 <= end; q += 5) old.set(now.subarray(b[q] * 4, b[q] * 4 + 4), b[q] * 4); } else st.pal[b[at]] = now;
      } else if (type === OBJECT) {
        const id = v.getUint16(at), first = (b[at + 3] & 0x80) !== 0;
        if (first && end - at >= 11) st.obj[id] = { w: v.getUint16(at + 7), h: v.getUint16(at + 9), data: b.subarray(at + 11, end) };
        else if (st.obj[id]) { const o = st.obj[id], more = new Uint8Array(o.data.length + end - at - 4); more.set(o.data); more.set(b.subarray(at + 4, end), o.data.length); o.data = more; }
      }
    }
  }
  sup.last = n;
  const parts = [];
  show.list.forEach((p) => { const o = st.obj[p.id]; if (o && o.w && o.h && o.w <= 4096 && o.h <= 4096) parts.push({ x: p.x, y: p.y, w: o.w, h: o.h, crop: p.crop, rgba: unpack(o, st.pal[show.pal]) }); });
  return { w: show.w, h: show.h, parts };
}

/** Draws picture [n] (-1 clears it) on [canvas], placed over [video] as the disc meant it. [lift] is the room the buttons take at the bottom. */
export function drawSup(canvas, video, sup, n, lift) {
  const W = video.clientWidth, H = video.clientHeight, vw = video.videoWidth, vh = video.videoHeight, sig = [n, lift, W, H, vw, vh].join();
  if (canvas._sig === sig && canvas._sup === sup) return;
  if (canvas._sup !== sup || canvas._n !== n) {
    canvas._pic = sup && n >= 0 ? supPicture(sup, n) : null;
    const pic = canvas._pic, c = canvas.getContext('2d');
    if (pic && (canvas.width !== pic.w || canvas.height !== pic.h)) { canvas.width = pic.w; canvas.height = pic.h; } else c.clearRect(0, 0, canvas.width, canvas.height);
    canvas._low = 0;
    if (pic) pic.parts.forEach((p) => {
      const [cx, cy, cw, ch] = p.crop || [0, 0, p.w, p.h];
      c.putImageData(new ImageData(p.rgba, p.w, p.h), p.x - cx, p.y - cy, cx, cy, cw, ch);
      canvas._low = Math.max(canvas._low, p.y + ch);
    });
  }
  canvas._sig = sig; canvas._sup = sup; canvas._n = n;
  const pic = canvas._pic;
  canvas.style.display = pic && vw ? 'block' : 'none';
  if (!pic || !vw) return;
  // Films are often cut to their own shape, while the subtitles were made for the whole 16:9 screen around it.
  const fit = Math.min(W / vw, H / vh), k = Math.max(vw * fit / pic.w, vh * fit / pic.h), top = (H - pic.h * k) / 2, low = top + canvas._low * k;
  canvas.style.width = pic.w * k + 'px'; canvas.style.height = pic.h * k + 'px';
  canvas.style.left = (W - pic.w * k) / 2 + 'px'; canvas.style.top = top - Math.max(0, low - (H - lift)) + 'px';
}
