// Blu-ray picture subtitles (PGS, a .sup file), drawn over the video. Burned in by Jellyfin they'd make the server
// convert the whole film, and every skip then waits for that. The same file is used by the Samsung TV app.
const PALETTE = 0x14, OBJECT = 0x15, SHOW = 0x16, END = 0x80;

/** Finds where every picture starts; the pictures themselves are only unpacked when they are shown. */
export function readSup(buffer) {
  const b = new Uint8Array(buffer), v = new DataView(buffer), sets = [];
  let now = null, whole = 0;
  for (let i = 0; i + 13 <= b.length;) {
    if (b[i] !== 0x50 || b[i + 1] !== 0x47) break;
    const type = b[i + 10], at = i + 13, end = at + v.getUint16(i + 11);
    if (end > b.length) break;
    if (type === SHOW && end - at >= 11) sets.push(now = { at: i, from: v.getUint32(i + 2) / 90000, fresh: (b[at + 7] & 0xC0) !== 0, shows: b[at + 10] > 0, parts: [] });
    if (now && type !== END) now.parts.push([type, at, end]); else whole = sets.length;
    i = end;
  }
  // Part of a longer track: its last picture may be cut off.
  sets.length = whole;
  return { b, v, sets, last: -1, state: null };
}

/** Which picture is on at [t] seconds, or -1. */
export function supAt(sup, t) {
  const s = sup.sets;
  let lo = 0, hi = s.length;
  while (lo < hi) { const m = (lo + hi) >> 1; if (s[m].from <= t) lo = m + 1; else hi = m; }
  return lo > 0 && s[lo - 1].shows ? lo - 1 : -1;
}

const CHUNK = 256 * 1024, LOOK = 24 * 1024;

/** Place and time of the first segment that starts in [b]: two in a row, so that picture data isn't taken for one. */
function firstSegment(b) {
  const starts = (i) => i + 13 <= b.length && b[i] === 0x50 && b[i + 1] === 0x47 && (b[i + 10] >= 0x14 && b[i + 10] <= 0x17 || b[i + 10] === END);
  for (let i = 0; i + 13 <= b.length; i++) {
    if (starts(i) && starts(i + 13 + b[i + 11] * 256 + b[i + 12])) return { at: i, time: (b[i + 2] * 16777216 + b[i + 3] * 65536 + b[i + 4] * 256 + b[i + 5]) / 90000 };
  }
  return null;
}

/**
 * A track on the server, read a minute at a time around the spot being watched. The whole track is often 10 to 40 MB:
 * on ordinary Wi-Fi that held up the film itself for many seconds. [ask] gets { status, bytes, range } for a Range
 * header ([range] is the answer's Content-Range), [length] is the film's in seconds.
 */
export function supFile(ask, length) {
  let size = -1, from = 0, bytes = new Uint8Array(0), sup = null, busy = false, waitUntil = 0, failed = 0;
  const atEnd = () => size >= 0 && from + bytes.length >= size;
  const last = () => (sup && sup.sets.length ? sup.sets[sup.sets.length - 1].from : -1);
  const knows = (t) => !!sup && (from === 0 || !!sup.sets.length && sup.sets[0].from <= t) && (atEnd() || last() > t);
  const read = async (at, count) => {
    const r = await ask('bytes=' + at + '-' + (at + count - 1));
    if (r.status === 416) { if (size < 0) size = 0; return new Uint8Array(0); }
    if (r.status !== 200 && r.status !== 206) throw new Error('HTTP ' + r.status);
    const b = new Uint8Array(r.bytes), total = r.status === 206 && /\/(\d+)$/.exec(r.range || '');
    if (total) { size = +total[1]; return b; }
    if (r.status === 206) throw new Error('no size');
    size = b.length; // A server that can't send parts sent it all.
    return b.subarray(at, at + count);
  };
  const find = async (t) => {
    if (size < 0) await read(0, 1);
    let lo = 0, loT = 0, hi = size, hiT = Math.max(length || 0, t + 1);
    for (let look = 1; look <= 12 && hi - lo > CHUNK / 2 && t - loT >= 30; look++) {
      const part = look <= 6 ? (t - loT) / Math.max(hiT - loT, 0.001) : 0.5, at = Math.max(lo + 1, Math.min(hi - 1, Math.floor(lo + (hi - lo) * part - LOOK / 2)));
      const seen = firstSegment(await read(at, LOOK)) || firstSegment(await read(at, LOOK * 6));
      if (!seen) hi = at; else if (seen.time <= t) { lo = at + seen.at; loT = seen.time; } else { hi = at; hiT = seen.time; }
    }
    return lo;
  };
  const load = async (t) => {
    if (!knows(t)) { const at = await find(Math.max(0, t - 10)); from = at; bytes = new Uint8Array(0); sup = null; }
    let now = readSup(bytes.buffer);
    while (!atEnd() && (!now.sets.length || now.sets[now.sets.length - 1].from < t + 60)) {
      const more = await read(from + bytes.length, CHUNK);
      if (!more.length) break;
      const all = new Uint8Array(bytes.length + more.length);
      all.set(bytes); all.set(more, bytes.length); bytes = all;
      now = readSup(bytes.buffer);
    }
    // What was watched more than a minute ago can go; a skip back that far loads it again.
    const cut = now.sets.filter((s) => s.fresh && s.from <= t - 60).pop();
    if (cut && cut.at > CHUNK) { bytes = bytes.slice(cut.at); from += cut.at; now = readSup(bytes.buffer); }
    sup = now;
  };
  return {
    /** What to draw from at [t] seconds, or null while it isn't known. Loads more when [ready]: the film goes first. */
    at(t, ready, onFail) {
      if (ready && !busy && Date.now() >= waitUntil && !(knows(t) && (atEnd() || knows(t + 30)))) {
        busy = true;
        load(t).then(() => { failed = 0; }, () => { waitUntil = Date.now() + Math.min(30000, 2000 << Math.min(failed, 4)); if (++failed === 4 && onFail) onFail(); }).then(() => { busy = false; });
      }
      return knows(t) ? sup : null;
    },
  };
}

/** Whether [video] plays with two seconds to spare, or is as far ahead as it gets. */
export function filmReady(video) {
  if (video.readyState < 3 || video.seeking) { video._ready = 0; return false; }
  video._ready = video._ready || Date.now();
  const t = video.currentTime, b = video.buffered;
  for (let i = 0; i < b.length; i++) if (b.start(i) <= t + 0.1 && b.end(i) >= Math.min(t + 2, (video.duration || Infinity) - 0.5)) return true;
  return Date.now() - video._ready > 3000;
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
