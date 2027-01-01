// The player: the title and a few words on top, the seek line and the buttons at the bottom, and a small panel above the button that opened it.
import { draw, drawn, esc, on, toast, clock, bytes, layers, pad } from './ui.js';
import { phone, upright, narrow, ic, flex, t, cut, B, sw, bar, big, bb, mrow, line, step, seg, ask, back, loading, prose, parrot, GL } from './kit.js';
import { jf } from './api.js';
import { S, TICKS, jfItem, jfImage, episodeAfter, loadMatches, loadSessions, can } from './data.js';
import { pref, palette, zoom } from './prefs.js';
import { QUALITIES, download } from './play.js';
import { shortcuts } from './shortcuts.js';
import { RATES, language, speaks, memory, rememberTrack, delayKey, blocked, playbackInfo, subtitleTracks, report, searchSubtitles, downloadSubtitle, deleteSubtitle, cues, segments } from './stream.js';
import { sync, openLine, letGo, groups, create, join, leave, setQueue, askPause, askPlay, askSeek, ready, buffering } from './sync.js';
import { supFile, filmReady, supAt, drawSup } from './pgs.js';
import { readAss, restyle, styledSubs } from './ass.js';
import * as small from './player-phone.js';
import { cast, loadCast, pickDevice, castItem, stopCast } from './cast.js';

const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2], TAIL = 15;
const video = document.createElement('video'), shade = document.createElement('div'), subs = document.createElement('div'), pics = document.createElement('canvas'), dim = document.createElement('div'), told = document.createElement('div');
video.playsInline = true; video.preload = 'auto'; video.disableRemotePlayback = true;
video.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;background:#000;object-fit:contain;display:block';
shade.style.cssText = 'position:absolute;inset:0;pointer-events:none';
subs.style.cssText = 'position:absolute;left:0;right:0;pointer-events:none;text-align:center;font-weight:600;line-height:1.32;padding:0 4%';

pics.style.cssText = 'position:absolute;display:none;pointer-events:none';
dim.style.cssText = 'position:absolute;inset:0;background:#000;opacity:0;pointer-events:none';
told.style.cssText = 'position:absolute;display:none;pointer-events:none;align-items:center;gap:14px;box-sizing:border-box;padding:12px 18px;border-radius:20px;background:rgba(20,20,23,.82);color:#FFF;font-size:17px;font-weight:500;white-space:nowrap;font-variant-numeric:tabular-nums';
told.setAttribute('role', 'status');

/** Everything about what is on now. A new object for each visit, so late answers from an old one are ignored. */
let P = null, hls = null, Hls = null, speed = 1;
const el = (id) => document.getElementById(id);
const pos = () => (P && P.seekTo != null ? P.seekTo : cast.on && P && P.casting ? cast.player.currentTime : video.currentTime || (P && P.startAt) || 0);
const dur = () => (P && P.item && P.item.length) || (Number.isFinite(video.duration) ? video.duration : 0);
const paused = () => (P && P.casting && cast.on ? cast.player.isPaused : video.paused);
const tm = (s) => { s = Math.max(0, Math.floor(s)); const h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60; return h ? `${h}:${pad(m)}:${pad(s % 60)}` : `${pad(m)}:${pad(s % 60)}`; };
const episode = () => P.item && P.item.type === 'Episode';

// ---- loading a video
async function begin(id, at) {
  const me = P;
  P.item = null; P.info = null; P.error = ''; P.waiting = true; P.next = null; P.nextKnown = false; P.marks = []; P.skipped = {}; P.stay = false; P.left = 5; P.prompt = null; P.lines = []; P.sup = null; P.raw = {}; P.moving = false; P.stuck = 0; P.seekTo = null; P.tried = false; P.startAt = 0;
  draw();
  try {
    const o = await jf.get('Items/' + id, { userId: S.me.userId });
    if (P !== me) return;
    P.item = jfItem(o); P.tiles = tilesOf(o); P.startAt = at === 'resume' ? (P.item.resume ? P.item.at : 0) : at || 0;
    document.title = title() + ' · Plundarr';
    history.replaceState(history.state, '', '#/play/' + id);
    draw();
    segments(id).then((x) => { if (P === me && P.item && P.item.id === id) P.marks = x; }, () => {});
    if (episode()) { const x = P.item; episodeAfter(x).then((n) => { if (P === me && P.item === x) { P.next = n || null; P.nextKnown = true; draw(); } }, () => {}); } else P.nextKnown = true;
    media();
    if (P.casting && cast.on) await sendToTv(P.startAt); else await load(P.startAt);
  } catch (e) { if (P === me) fail(e.message); }
}
const title = () => (P.item.seriesName || P.item.name);
const subtitleLine = () => [episode() ? [P.item.season != null ? `Season ${P.item.season}` : '', P.item.episode != null ? `episode ${P.item.episode}` : ''].filter(Boolean).join(', ') : '', !episode() || (innerWidth / (scale() * zoom()) > 1090 && speed === 1 && !sync.group) ? '<span id="ends"></span>' : '', speed !== 1 ? speed + '× speed' : '', sync.group ? 'Watching together' : ''].filter(Boolean).join(' · ');
const NO = 'Try a lower streaming quality, or play it on another device.';
function fail(msg) { P.error = !msg || /can’t be played in this browser/.test(msg) ? NO : msg; P.waiting = false; P.up = true; P.panel = ''; draw(); }

function unload() {
  if (hls) { hls.destroy(); hls = null; }
  video.pause(); video.removeAttribute('src'); video.load();
}
async function load(at, o = {}) {
  const me = P, item = P.item, turn = (P.turn = (P.turn || 0) + 1);
  P.waiting = true; P.error = ''; P.startAt = at; P.started = false;
  if (P.off && o.sub == null) o.off = true;
  if (P.info && P.info.item === item.id) o = { ...o, source: P.info.source };
  const p = await playbackInfo(item, o);
  p.item = item.id;
  if (P !== me || P.turn !== turn) return;
  unload();
  P.info = p; P.asked = o; P.seekTo = at;
  if (p.hls) {
    if (!Hls) Hls = await hlsLib();
    if (P !== me || P.turn !== turn) return;
    if (Hls && Hls.isSupported()) {
      hls = new Hls({ startPosition: at, maxBufferLength: 40, maxMaxBufferLength: 120, backBufferLength: 60, manifestLoadingTimeOut: 60000, levelLoadingTimeOut: 60000, fragLoadingTimeOut: 90000, enableWebVTT: false, renderTextTracksNatively: false });
      let healed = 0;
      hls.on(Hls.Events.ERROR, (_, d) => {
        if (!d.fatal || P !== me) return;
        if (d.type === Hls.ErrorTypes.MEDIA_ERROR && healed++ < 2) hls.recoverMediaError(); else if (d.type === Hls.ErrorTypes.NETWORK_ERROR && healed++ < 2) hls.startLoad(); else broken();
      });
      hls.loadSource(p.url); hls.attachMedia(video);
    } else video.src = p.url;
  } else video.src = p.url;
  video.playbackRate = sync.group ? 1 : speed;
  showSubs();
  report('start', p, item, at, false);
  if (p.find && !P.searched[item.id]) { P.searched[item.id] = true; findQuietly(p, item); }
  if (!sync.group) video.play().catch(() => { if (P) { P.up = P.waits = true; draw(); } });
  draw();
}
let lib = null;
const hlsLib = () => (window.Hls ? Promise.resolve(window.Hls) : lib || (lib = new Promise((ok) => { const s = document.createElement('script'); s.src = '/js/vendor/hls.min.js'; s.onload = () => ok(window.Hls); s.onerror = () => { lib = null; ok(null); }; document.head.append(s); })));
/** The browser couldn't open the file: let Jellyfin convert it, first keeping the picture as it is, then converting that too. */
function broken() {
  if (!P || !P.info || P.casting) return;
  const a = P.asked || {}, at = pos();
  if (P.info.method !== 'Transcode' || !a.reencode) {
    const keep = { audio: P.info.audioIndex, sub: P.info.subIndex, convert: true, reencode: P.info.method === 'Transcode' };
    report('stop', P.info, P.item, at, false);
    load(at, keep).catch((e) => fail(e.message));
  } else fail();
}
/** A track that needs another stream restarts it at the same spot. */
function again(o) { const at = pos(); report('stop', P.info, P.item, at, false); return load(at, { audio: P.info.audioIndex, sub: P.info.subIndex, ...o }).catch((e) => fail(e.message)); }

// ---- playing, pausing and moving
function toggle() {
  if (!P.info) return;
  if (P.casting && cast.on) { cast.ctl.playOrPause(); return; }
  if (sync.group) { (paused() ? askPlay() : askPause()).catch((e) => toast(e.message)); return; }
  if (video.paused) video.play().catch(() => {}); else video.pause();
}
function seek(to, own) {
  if (!P.info) return;
  const d = dur();
  // Skipping past the end stops where the countdown to the next episode begins, so it can still be cancelled.
  if (!own && P.next && !P.stay && !(pref.autoSkip && episode()) && d > 60) to = Math.min(to, Math.max(d - 5.5, Math.min(to, pos())));
  to = Math.max(0, Math.min(d ? d - 1 : to, to));
  if (P.casting && cast.on) { cast.player.currentTime = to; cast.ctl.seek(); return; }
  if (sync.group && own !== 'group') { askSeek(to).catch((e) => toast(e.message)); return; }
  P.seekTo = to; P.stuck = 0;
  if (!video.readyState) P.startAt = to;
  // A long jump by hand starts at the full picture nearest to the spot, where the browser has one to show at once. For the exact
  // spot it first works through up to ten seconds of film. A short skip and one the app makes stay exact.
  else if (!own && video.fastSeek && Math.abs(to - video.currentTime) > 60) video.fastSeek(to);
  else video.currentTime = to;
  paint();
}
let gather = 0;
function skip(by) {
  if (!P.info) return;
  P.aim = Math.max(0, Math.min(dur() - 1, (P.aim != null ? P.aim : pos()) + by));
  wake(); paint();
  clearTimeout(gather);
  gather = setTimeout(() => { if (!P || P.aim == null) return; const x = P.aim; P.aim = null; seek(x); }, 350);
}
function setSpeed(i) {
  if (sync.group) { toast('Speed stays at 1× while watching together.'); return; }
  speed = SPEEDS[Math.max(0, Math.min(SPEEDS.length - 1, i))]; video.playbackRate = speed; draw();
}
function volume(v) { P.loud = Date.now(); pref.muted = false; pref.volume = Math.max(0, Math.min(1, Math.round(v * 100) / 100)); sound(); }
function sound() { video.volume = pref.volume; video.muted = pref.muted; if (P && P.casting && cast.on) { cast.player.volumeLevel = pref.volume; cast.ctl.setVolumeLevel(); if (cast.player.isMuted !== pref.muted) cast.ctl.muteOrUnmute(); } wake(); }
function full() { if (document.fullscreenElement) document.exitFullscreen(); else if (document.documentElement.requestFullscreen) document.documentElement.requestFullscreen().then(() => { if (navigator.maxTouchPoints > 0 && video.videoWidth > video.videoHeight) return screen.orientation.lock('landscape'); }).catch(() => {}); else if (video.webkitEnterFullscreen) video.webkitEnterFullscreen(); }
function pip() { if (document.pictureInPictureElement) document.exitPictureInPicture(); else if (video.requestPictureInPicture) return video.requestPictureInPicture(); else toast('This browser has no picture in picture.'); }
function nextEpisode(finished) {
  if (!P.next || !P.info || P.going) return;
  const n = P.next;
  if (sync.group) { setQueue(n.id, 0).catch((e) => toast(e.message)); return; }
  report('stop', P.info, P.item, finished === true ? dur() : pos(), false);
  unload();
  begin(n.id, 0);
}
function leavePage(finished) {
  if (P.info) { report('stop', P.info, P.item, finished === true ? dur() : pos(), false); P.reported = true; }
  back('#/' + (P.item && P.item.type === 'Episode' ? 'shows' : 'movies'));
}

// ---- subtitles
const track = () => P.info && P.info.subtitles.find((s) => s.index === P.info.subIndex);
const delayOf = (s) => memory.get(delayKey(P.item.id, s)) || 0;
async function showSubs() {
  const s = track(), me = P, info = P.info;
  P.lines = []; P.sup = null; P.ass = null; subs.innerHTML = ''; P.shown = '';
  if (!s || !s.url) return;
  if (s.picture) {
    // A minute at a time, once the film plays (see paintSubs).
    P.sup = P.raw[s.index] = P.raw[s.index] || supFile(async (Range) => { const r = await fetch(s.url, { credentials: 'same-origin', headers: { Range } }); return { status: r.status, bytes: await r.arrayBuffer(), range: r.headers.get('Content-Range') }; }, dur());
    return;
  }
  const use = (x) => { if (Array.isArray(x)) P.lines = x; else if (x.styled) { P.ass = x; P.lines = []; } else P.lines = x.lines; };
  if (P.raw[s.index]) { use(P.raw[s.index]); return; }
  // The first time, they are picked out of the film. That takes seconds, or minutes when Jellyfin has to read all of it, which
  // is longer than Cloudflare waits for an answer. It goes on reading, though: asking again gets them.
  const wanted = () => P === me && P.info === info && track() === s, slow = setTimeout(() => { if (wanted() && !P.lines.length) toast('Getting the subtitles out of the film. They come on by themselves.'); }, 5000), read = (text) => (s.ass ? readAss(text) : cues(text)), near = linesNear(s, wanted, (text) => { const x = read(text); P.lines = x.lines || x; });
  for (let i = 0; wanted(); i++) {
    try {
      const r = await fetch(s.url, { credentials: 'same-origin' });
      if (!r.ok) throw new Error(r.status);
      const lines = read(await r.text());
      clearTimeout(slow); near();
      if (P !== me || P.info !== info) return;
      P.raw[s.index] = lines;
      if (track() === s) use(lines);
      return;
    } catch (e) {
      if (i >= 14 || /^(401|403|404)$/.test(e.message)) { clearTimeout(slow); near(); if (wanted()) toast('Jellyfin couldn’t hand over these subtitles.'); return; }
      await new Promise((ok) => setTimeout(ok, Math.min(30000, 2000 * (i + 1))));
    }
  }
  clearTimeout(slow); near();
}
/** Until all lines are here, the few minutes around where the film is: those come within a second. Returns what stops it. */
function linesNear(s, wanted, use) {
  const stop = new AbortController();
  (async () => {
    let from = 0, to = 0;
    for (let ms = 600; ; ms = 1000) {
      await new Promise((ok) => setTimeout(ok, ms));
      if (stop.signal.aborted || !wanted()) return;
      const t = P.aim != null ? P.aim : pos();
      if (t >= from && t < to - 20) continue;
      from = Math.max(0, t - 30); to = t + 240;
      const r = await fetch(s.url.replace('/0/Stream.', `/${Math.round(from * 1e7)}/Stream.`) + `?EndPositionTicks=${Math.round(to * 1e7)}&CopyTimestamps=true`, { credentials: 'same-origin', signal: stop.signal }), text = r.ok ? await r.text() : '';
      if (!stop.signal.aborted && wanted()) use(text);
    }
  })().catch(() => {});
  return () => stop.abort();
}
/** Styled subtitles are drawn by libass, once the film plays: their fonts can be many megabytes. */
let fancy = null;
function closeFancy() { if (fancy) { fancy.close(); fancy = null; } }
function paintStyled(s) {
  const a = s && P.ass && !P.casting && !P.error ? P.ass : null, key = a ? [P.turn, s.index, pref.subSize, pref.subStyle === 'yellow'].join() : '';
  if (!a) { closeFancy(); return; }
  if (!fancy || fancy.of !== a || fancy.key !== key) {
    if (!fancy && !filmReady(video)) return;
    closeFancy();
    P.shown = '';
    const me = P;
    fancy = styledSubs(video, restyle(a.text, [0.77, 1, 1.27, 1.6][pref.subSize], pref.subStyle === 'yellow'), P.info.fonts, () => { fancy = null; if (P === me && P.ass === a) { P.ass = null; P.raw[s.index] = a.lines; P.lines = a.lines; } });
    fancy.of = a; fancy.key = key;
  }
  fancy.delay(delayOf(s));
  fancy.lift(phone() ? Math.max(0, small.covered(controls()) - below()) : controls() ? Math.max(0, 192 * scale() - below()) : 0);
}
/** The black bar under the picture, in pixels: nearly all of the screen on a phone held upright. */
const below = () => { const w = video.clientWidth, h = video.clientHeight; return video.videoWidth ? (h - Math.min(w / video.videoWidth, h / video.videoHeight) * video.videoHeight) / 2 : 0; };
function paintSubs() {
  const s = track(), me = P, t = s ? video.currentTime - delayOf(s) : 0;
  const sup = s && P.sup && !P.casting && !P.error ? P.sup.at(t, filmReady(video), () => { if (P === me) toast('Jellyfin couldn’t hand over these subtitles.'); }) : null;
  drawSup(pics, video, sup, sup ? supAt(sup, t) : -1, phone() ? small.covered(controls()) : controls() ? 192 * scale() : 0);
  paintStyled(s);
  let html = '', top = false;
  // The plain words, also until libass has the film's fonts.
  const list = P.ass && !(fancy && fancy.ready) ? P.ass.lines : P.lines;
  if (s && list.length && !P.casting && !P.error) {
    const at = video.currentTime - delayOf(s), now = list.filter((c) => at >= c.from && at < c.to);
    top = now.length > 0 && now.every((c) => c.top); html = now.map((c) => c.html).join('<br>');
  }
  const size = [0.034, 0.044, 0.056, 0.07][pref.subSize] * Math.max(320, phone() ? small.subHeight() : Math.min(innerHeight, innerWidth * 0.5625)), up = controls(), bar = below(), sig = [html, top, size, pref.subStyle, up, P.panel, !!(P.prompt && P.prompt.next), innerWidth, bar].join('|');
  if (sig === P.shown) return;
  P.shown = sig;
  const u = scale();
  subs.style.fontSize = size / zoom() + 'px'; subs.style.left = LEFT[P.panel] != null ? (LEFT[P.panel] + 340) * u + 'px' : '0'; subs.style.right = P.panel && LEFT[P.panel] == null ? 360 * u + 'px' : '0';
  // Upright, the picture is a strip in the middle: the words stay with it.
  const edge = Math.max(innerHeight * 0.06, bar > innerHeight * 0.15 ? bar + 8 : 0);
  subs.style.top = top ? edge + 'px' : 'auto'; subs.style.bottom = top ? 'auto' : Math.max(edge, up ? 192 * u : 0) + 'px';
  if (phone()) { subs.style.left = '0'; subs.style.right = small.beside(P.panel, P.prompt && P.prompt.next) / zoom() + 'px'; const high = video.clientHeight, by = Math.max(high * 0.05, bar > high * 0.15 ? bar + 8 : 0); subs.style[top ? 'top' : 'bottom'] = Math.max(by, top ? 0 : small.covered(up) / zoom()) + 'px'; }
  subs.style.color = pref.subStyle === 'yellow' ? '#FFE14D' : '#FFF';
  subs.style.textShadow = pref.subStyle === 'boxed' ? 'none' : '0 0 3px #000, 0 0 3px #000, 0 2px 6px rgba(0,0,0,.9)';
  subs.innerHTML = html && pref.subStyle === 'boxed' ? `<span style="background:rgba(0,0,0,.75);padding:.1em .4em;border-radius:.2em;box-decoration-break:clone;-webkit-box-decoration-break:clone">${html}</span>` : html;
}
/** Nothing on and nothing in the file: look online, and only take a file made for this very release. */
async function findQuietly(p, item) {
  if (!p.findLanguage) return;
  try {
    const no = blocked(item.id), list = (await searchSubtitles(item.id, p.findLanguage, p.file)).filter((r) => !no.includes(r.id)), forced = (r) => r.forced || /forced|foreign/i.test(r.name);
    if (!P || P.info !== p) return;
    const full = p.find === 'full' && list.find((r) => r.good && !r.forced && !r.deaf), hit = full || list.find((r) => r.good && forced(r));
    if (hit) await fetchSub(p, item, hit, !full, p.findLanguage);
  } catch (e) { /* no provider set up, or none has it */ }
}
async function fetchSub(p, item, r, forced, lang) {
  const before = new Set(p.subtitles.map((s) => s.path || '#' + s.index));
  await downloadSubtitle(item.id, r.id);
  // Jellyfin saves the file next to the video and then reads the title again.
  for (let i = 0; i < 20; i++) {
    await new Promise((ok) => setTimeout(ok, 1500));
    if (!P || P.info !== p) return;
    const now = await subtitleTracks(item.id, p.source).catch(() => null), fresh = now && now.filter((s) => s.url && !before.has(s.path || '#' + s.index));
    if (!P || P.info !== p) return;
    if (!fresh || !fresh.length) continue;
    const want = language(lang), s = fresh.find((x) => want && speaks(want, x.language)) || fresh[0];
    if (s.path) memory.set('dl:' + item.id + ':' + s.path, r.id);
    p.subtitles = now; p.subIndex = s.index; P.raw = {}; P.off = false;
    showSubs(); draw();
    toast(forced ? 'Subtitles for the foreign-language parts turned on' : `${want ? want.name : 'New'} subtitles downloaded and turned on`);
    return;
  }
  throw new Error('Jellyfin saved the subtitles but hasn’t listed them yet. Try again in a minute.');
}
function pickSub(s) {
  const p = P.info, cur = track(), burned = !!cur && cur.picture && !cur.url;
  if (!s) { P.off = true; rememberTrack(P.item, 'sub', 'off'); if (burned || P.casting) return change({ sub: -1 }); p.subIndex = -1; showSubs(); return; }
  if (s.index === p.subIndex) return;
  P.off = false;
  const l = language(s.language);
  if (l) rememberTrack(P.item, 'sub', l.code + ':' + s.kind);
  if (s.url && !burned && !P.casting) { p.subIndex = s.index; showSubs(); return; }
  return change({ sub: s.index });
}
const change = (o) => (P.casting ? sendToTv(pos(), { audio: P.info.audioIndex, sub: P.info.subIndex, ...o }) : again(o));
async function removeSub(s) {
  const p = P.info, id = P.item.id;
  if (!(await ask('Delete this subtitle file?', 'It is removed from the server, for every app. Use this for a download that is out of sync or for another cut.', ['trash', 'Delete'], { keep: 'Keep it' }))) return;
  await deleteSubtitle(id, s.index);
  const k = 'dl:' + id + ':' + s.path, from = s.path && memory.get(k);
  if (from) { memory.set('blocked:' + id, [...new Set([...blocked(id), from])]); memory.set(k, null); }
  toast('Subtitle file removed from the server');
  if (!P || P.info !== p) return;
  const now = (await subtitleTracks(id, p.source).catch(() => p.subtitles)).filter((x) => x.path !== s.path || !s.path);
  if (!P || P.info !== p) return;
  p.subtitles = now; p.subIndex = -1; P.raw = {};
  const want = language(pref.subtitleLanguage), n = now.filter((x) => x.url && want && speaks(want, x.language)).sort((a, b) => ({ full: 0, sdh: 1, forced: 2 }[a.kind] - { full: 0, sdh: 1, forced: 2 }[b.kind]))[0];
  if (n) p.subIndex = n.index;
  showSubs(); draw();
}

// ---- skip intro, and the countdown to the next episode
function tick() {
  if (!P) return;
  paint(); paintSubs();
  const p = prompt(), sig = p ? [p.label, p.next && p.next.id, p.seconds].join('|') : '';
  if (sig !== P.promptSig) { P.promptSig = sig; P.prompt = p; draw(); }
}
function prompt() {
  if (!P.info || P.error || P.aim != null || P.drag != null || !dur() || (!P.casting && !P.started)) return null;
  const at = pos(), d = dur(), moving = P.casting ? !paused() : !video.paused && !video.seeking && video.readyState > 2, step = 0.25;
  // Some files stop just before their stated end, and "ended" then never comes.
  const still = d > 60 && !video.paused && !P.casting && d - at < 1.5 && at === P.lastAt;
  P.stuck = still ? P.stuck + step : 0; P.lastAt = at;
  if (P.stuck >= 2) { P.stuck = 0; atEnd(); return null; }
  const credits = P.marks.filter((s) => s.kind === 'credits' && s.end >= d - TAIL && s.start > d / 2).pop(), ending = P.next && d > 60 && at >= Math.min(credits ? credits.start : Infinity, d - 5);
  if (pref.autoSkip && episode() && !sync.group) {
    if (ending) { if (!P.stay && moving && credits && at >= credits.start) nextEpisode(true); return null; }
    const part = P.marks.find((x) => at >= x.start && at < x.end - 1), last = part && part.kind === 'credits' && part.end >= d - TAIL;
    if (part && moving && !P.skipped[part.start] && (!last || P.nextKnown)) {
      P.skipped[part.start] = true;
      if (last) { leavePage(true); return null; }
      toast('Skipped ' + part.kind); seek(part.end, true);
      return null;
    }
  }
  if (ending) {
    if (P.stay) return null;
    if (moving || still) P.left -= step;
    if (P.left <= 0) { nextEpisode(true); return null; }
    return { next: P.next, seconds: Math.ceil(P.left), credits: d - at > 7 };
  }
  if (P.next && d > 60) { P.left = 5; P.stay = false; }
  const s = P.marks.find((x) => at >= x.start && at < x.end - 1);
  return s ? { label: 'Skip ' + s.kind, to: s.kind === 'credits' && s.end >= d - TAIL ? null : s.end } : null;
}
function accept() {
  const p = P.prompt;
  if (!p) return;
  P.prompt = null;
  if (p.next) nextEpisode(true); else if (p.to != null) seek(p.to, true); else leavePage(true);
}
function atEnd() {
  if (!P || !P.info) return;
  if (sync.group && !sync.mine) return;
  if (P.next && !P.stay) nextEpisode(true); else if (!sync.group) leavePage(true);
}

// ---- watching together
let due = 0;
const wireSync = () => { sync.on = {
  joined: async (g) => { speed = 1; video.playbackRate = 1; toast(sync.mine ? 'Group started. Friends can join from any Jellyfin app.' : 'Joined ' + g.name); if (sync.mine && P && P.item) { video.pause(); await setQueue(P.item.id, pos()).catch((e) => toast(e.message)); } draw(); },
  left: (why) => { clearTimeout(due); if (why) toast(why); if (P && P.info && !P.casting && video.paused && !why) video.play().catch(() => {}); draw(); },
  message: (m) => { toast(m); draw(); },
  state: (s) => { if (P) { P.group = s; draw(); } },
  queue: async (id, at) => {
    if (!P) return;
    clearTimeout(due); video.pause();
    if (!P.item || P.item.id !== id) { if (P.info) report('stop', P.info, P.item, pos(), false); unload(); await begin(id, at); } else seek(at, 'group');
    P.owe = true;
    if (video.readyState > 2 && !video.seeking) sayReady();
  },
  command: (c, when, at) => {
    if (!P || !P.info) return;
    clearTimeout(due);
    const run = () => {
      if (!P) return;
      if (c === 'Unpause') { const behind = Math.max(0, (Date.now() - when) / 1000); if (at != null && Math.abs(video.currentTime - (at + behind)) > 0.35) { video.currentTime = at + behind; } video.play().catch(() => {}); } else if (c === 'Pause') { video.pause(); if (at != null && Math.abs(video.currentTime - at) > 0.35) video.currentTime = at; } else if (c === 'Seek') { video.pause(); P.owe = true; seek(at, 'group'); setTimeout(() => { if (P && P.owe && !video.seeking && video.readyState > 2) sayReady(); }, 400); } else if (c === 'Stop') video.pause();
    };
    const ms = when - Date.now();
    if (c !== 'Seek' && ms > 15) due = setTimeout(run, ms); else run();
  },
  order: (c, at) => {
    if (!P || !P.info) return;
    if (c === 'PlayPause') toggle(); else if (c === 'Pause') { if (!paused()) toggle(); } else if (c === 'Unpause') { if (paused()) toggle(); } else if (c === 'Stop') leavePage(); else if (c === 'Seek' && at != null) seek(at); else if (c === 'NextTrack') nextEpisode(); else if (c === 'Rewind') skip(-pref.skipBack); else if (c === 'FastForward') skip(pref.skipForward);
  },
  play: (id, at) => { if (P && id) { if (P.info) report('stop', P.info, P.item, pos(), false); unload(); begin(id.replace(/-/g, ''), at); } },
  general: (c, a) => {
    if (!P) return;
    if (c === 'SetVolume') volume(Number(a.Volume) / 100); else if (c === 'VolumeUp') volume(pref.volume + 0.05); else if (c === 'VolumeDown') volume(pref.volume - 0.05); else if (c === 'Mute' || c === 'Unmute' || c === 'ToggleMute') { pref.muted = c === 'ToggleMute' ? !pref.muted : c === 'Mute'; sound(); } else if (c === 'DisplayMessage') toast([a.Header, a.Text].filter(Boolean).join(': ')); else if (c === 'ToggleFullscreen') full(); else if (c === 'SetAudioStreamIndex') change({ audio: Number(a.Index) }); else if (c === 'SetSubtitleStreamIndex' && P.info) pickSub(P.info.subtitles.find((s) => s.index === Number(a.Index)));
    draw();
  },
}; };
function sayReady() { P.owe = false; ready(video.currentTime, false); }

// ---- casting
async function sendToTv(at, tracks) {
  const p = await castItem(P.item, at, tracks || (P.info ? { audio: P.info.audioIndex, sub: P.info.subIndex } : {}));
  if (P.info && !P.casting) report('stop', P.info, P.item, at, false);
  unload();
  P.info = p; P.casting = true; P.waiting = false; P.seekTo = null; P.started = true;
  report('start', p, P.item, at, false);
  draw();
}
async function toChromecast() {
  try { await pickDevice(); } catch (e) { if (e && e.message && !/cancel/i.test(e.message)) toast(e.message); return; }
  P.panel = '';
  await sendToTv(pos());
}
cast.changed = () => {
  if (!P || !P.casting) return;
  if (!cast.on) { const at = P.castAt || 0; P.casting = false; load(at).catch((e) => fail(e.message)); return; }
  if (cast.player.currentTime > 0) P.castAt = cast.player.currentTime;
};
async function toDevice(s) {
  await jf.post(`Sessions/${s.Id}/Playing`, undefined, { playCommand: 'PlayNow', itemIds: P.item.id, startPositionTicks: Math.round(pos() * TICKS) });
  report('stop', P.info, P.item, pos(), false); P.reported = true;
  toast('Playing on ' + s.DeviceName);
  location.replace('#/activity/remote/' + s.Id);
}

// ---- preview pictures along the seek line
function tilesOf(o) {
  const all = o.Trickplay && Object.values(o.Trickplay)[0], w = all && Object.keys(all).map(Number).sort((a, b) => Math.abs(a - 320) - Math.abs(b - 320))[0];
  return w ? { w, ...all[w] } : null;
}
function peek(sec) {
  const x = P.tiles, box = el('peek'), pic = el('peekpic');
  if (!box) return;
  const d = dur(), pc = d ? sec / d * 100 : 0;
  box.style.display = 'flex'; el('peektime').textContent = tm(sec);
  const line = el('seek').offsetWidth, half = box.offsetWidth / 2;
  box.style.left = Math.max(half - 20, Math.min(line - half + 20, line * pc / 100)) + 'px';
  if (!x) { pic.style.display = 'none'; return; }
  const i = Math.min(x.ThumbnailCount - 1, Math.floor(sec * 1000 / x.Interval)), per = x.TileWidth * x.TileHeight, n = i % per, h = Math.round(184 * x.Height / x.Width);
  pic.style.cssText = `display:block;width:184px;height:${h}px;border-radius:8px;background:#000 url("/jellyfin/Videos/${P.item.id}/Trickplay/${x.w}/${Math.floor(i / per)}.jpg?mediaSourceId=${P.info ? P.info.source : ''}") -${(n % x.TileWidth) * 184}px -${Math.floor(n / x.TileWidth) * h}px / ${x.TileWidth * 184}px auto no-repeat`;
}
const spot = (e) => { const r = el('seek').getBoundingClientRect(); return Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)); };

// ---- drawing
/** The player is drawn for a window of 960 wide and grows a little with a larger one. */
const scale = () => phone() ? 1 : Math.max(0.5, Math.min(innerWidth / 960, Math.max(innerHeight / 540, 0.8), 1.35 * zoom())) / zoom();
const controls = () => !!P && (upright() || (P.up && !(P.prompt && P.prompt.next && !paused())) || paused() || !!P.panel || !!P.error || P.drag != null);
let idle = 0;
function wake(e) {
  if (!P) return;
  if (!P.up) { P.up = true; draw(); }
  document.documentElement.style.cursor = '';
  clearTimeout(idle);
  const over = e && e.target.closest && e.target.closest('[data-key^="card"]');
  if (!over) idle = setTimeout(() => { if (P && !layers.length && !P.panel) { P.up = false; if (!controls()) document.documentElement.style.cursor = 'none'; draw(); } }, 3000);
}
/** What is left, in words. */
const leftOf = (s) => { const m = Math.round(s / 60), h = Math.floor(m / 60); return s < 60 ? `${Math.max(0, Math.round(s))} s left` : h ? `${h}h ${m % 60}m left` : `${m} min left`; };
function paint() {
  const line = el('seek');
  if (!line || !P.item) return;
  const d = dur(), at = P.drag != null ? P.drag : P.aim != null ? P.aim : pos(), pc = d ? Math.min(100, at / d * 100) : 0;
  el('played').style.width = pc + '%'; el('knob').style.left = pc + '%';
  line.setAttribute('aria-valuenow', Math.round(at)); line.setAttribute('aria-valuetext', tm(at));
  const set = (id, v) => { const x = el(id); if (x && x.textContent !== v) x.textContent = v; };
  set('at', tm(at)); set('togo', d ? leftOf(d - at) : '');
  set('ends', d ? `Ends at ${clock(Date.now() + (d - at) * 1000 / (speed || 1))}` : '');
}
/** A button of the player: a picture with its word under it, without a box. */
const k1 = (g, s, f, o = {}) => B(`${ic(g, o.is || 26, '', '', 1.6)}<span style="font-size: 14px; font-weight: ${o.on ? 600 : 500}; white-space: nowrap">${esc(s)}</span>`, `flex-shrink: 0; min-width: 48px; ${o.w ? `width: ${o.w}px; ` : ''}height: ${o.h || 74}px; padding: 0 ${o.w ? 0 : 8}px; border-radius: ${o.w ? 21 : 14}px; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: ${o.w ? 5 : 8}px; ${o.on ? 'background: var(--accent); color: var(--on)' : ''}`, { f, l: o.l, a: o.p ? ` aria-expanded="${P.panel === o.p}"` : '' });
const q1 = (g, s, f, o = {}) => B(`${ic(g, 17)}<span>${esc(s)}</span>`, `${flex} flex-shrink: 0; gap: 7px; height: 42px; padding: 0 6px; border-radius: 13px; font-size: 15.5px; font-weight: 500; white-space: nowrap`, { f, a: o.p ? ` aria-expanded="${P.panel === o.p}"` : '' });
const show = (name) => () => { P.panel = P.panel === name ? '' : name; if (P.panel) enterPanel(P.panel); draw(); };
function enterPanel(n) { if (n === 'cast') { loadCast(); loadSessions().then(draw, () => {}); } if (n === 'together') refreshGroups(); }

/** What the phone's layout needs from here. */
const forPhone = () => ({ P, show, title, sub: subtitleLine, leave: () => leavePage(), next: () => nextEpisode(), pip, full, skip, toggle, paused, episode, auto: flipSkip, line: seekLine });
const topBar = () => phone() ? small.top(forPhone()) : P.error ? `<div style="position: absolute; left: 48px; top: 30px">${bb('back', 'Back', { f: () => leavePage() })}</div>` : `<div data-key="card" style="position: absolute; left: 48px; right: 48px; top: 30px; ${flex} gap: 9px">${q1('back', 'Back', () => leavePage())}<div style="flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 1px">${P.item ? cut(title(), 27, 500) : ''}<span class="cut" style="font-size: 16px; color: var(--lt); white-space: nowrap">${P.item ? subtitleLine() : ''}</span></div>${(P.next ? q1('next', 'Next episode', () => nextEpisode()) : '') + (document.pictureInPictureEnabled && !P.casting ? q1('pip', 'Picture in picture', pip) : '') + q1('download', 'Download', show('download'), { p: 'download' })}${q1(document.fullscreenElement ? 'unfull' : 'full', document.fullscreenElement ? 'Leave full screen' : 'Full screen', full)}</div>`;
const seekLine = () => `<span id="seek" role="slider" tabindex="0" aria-label="Position" aria-valuemin="0" aria-valuemax="${Math.round(dur())}" style="position: relative; display: block; height: 30px; margin: -12px 0; cursor: pointer; touch-action: none; border-radius: 6px"><span style="position: absolute; left: 0; right: 0; top: 12px; height: 6px; border-radius: 3px; background: #FFFFFF4A"><span id="played" style="position: absolute; left: 0; top: 0; height: 6px; border-radius: 3px; background: var(--accent)"></span></span><span id="knob" aria-hidden="true" style="position: absolute; left: 0; top: 6px; width: 18px; height: 18px; margin-left: -9px; border-radius: 50%; background: var(--accent)"></span><span id="peek" style="display: none; position: absolute; left: 0; bottom: 34px; transform: translateX(-50%); flex-direction: column; align-items: center; gap: 6px; padding: 6px 6px 8px; border-radius: 14px; background: var(--sg); pointer-events: none"><span id="peekpic" aria-hidden="true" style="display: none"></span><span id="peektime" style="font-size: 14.5px; font-weight: 500; padding: 0 8px"></span></span></span><div style="${flex} justify-content: space-between; margin-top: 9px; font-size: 14.5px; font-weight: 500; font-variant-numeric: tabular-nums"><span id="at"></span><span id="togo"></span></div>`;
function bottomBar() {
  if (phone()) return small.bottom(forPhone());
  const off = pref.muted || !pref.volume, loud = P.loud && Date.now() - P.loud < 1500, still = paused();
  return `<div data-key="card2" style="position: absolute; left: 40px; right: 40px; bottom: 38px"><div style="margin: 0 8px">${seekLine()}</div>
<div style="display: grid; grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr); align-items: center; margin-top: 22px"><div style="${flex}">${k1('subs', 'Subtitles', show('subs'), { p: 'subs' })}${k1('vol', 'Audio', show('audio'), { p: 'audio' })}${k1('speed', 'Speed', show('speed'), { p: 'speed' })}${k1('film', 'Quality', show('quality'), { p: 'quality', l: 'Streaming quality' })}</div><div style="${flex} gap: 10px">${k1('restart', 'Back ' + pref.skipBack, () => skip(-pref.skipBack), { w: 88, h: 78, is: 28 })}${k1(still ? 'play' : 'pause', still ? 'Play' : 'Pause', toggle, { w: 92, h: 78, is: 34, on: !P.panel && !P.prompt })}${k1('fwd', 'Forward ' + pref.skipForward, () => skip(pref.skipForward), { w: 88, h: 78, is: 28 })}</div><div style="${flex} justify-content: flex-end">${k1(off ? 'mute' : 'speaker', loud ? Math.round((off ? 0 : pref.volume) * 100) + '%' : off ? 'Muted' : 'Volume', show('volume'), { p: 'volume', l: 'Volume' })}${episode() ? k1('fwd', pref.autoSkip ? 'Auto skip on' : 'Auto skip off', flipSkip) : ''}${k1('people', 'Together', show('together'), { p: 'together' })}${k1('cast', 'Cast', show('cast'), { p: 'cast' })}</div></div></div>`;
}
/** Where the left panels start, over their own button. The others hang from the right. */
const LEFT = { subs: 48, timing: 48, find: 48, audio: 130, speed: 170, quality: 230 }, WIDE = { speed: 280, quality: 280, together: 312, cast: 292, volume: 292, download: 312 };
const NAME = { subs: 'Subtitles', timing: 'Timing and size', audio: 'Audio', speed: 'Speed', quality: 'Streaming quality', together: 'Watch together', cast: 'Cast to', volume: 'Volume', download: 'Download' };
function panelBox() {
  const n = P.panel, dl = n === 'download', lang = language(pref.subtitleLanguage), u = scale() * zoom();
  if (phone()) return small.panel(forPhone(), n === 'find' ? `Find ${lang ? lang.name : ''} subtitles` : NAME[n], panels[n]());
  return `<div data-key="panel" role="region" aria-label="${NAME[n] || 'Subtitles'}" style="backdrop-filter: blur(26px) saturate(1.5); pointer-events: auto; position: absolute; ${P.error ? 'left: 50%; margin-left: -146px' : LEFT[n] != null ? `left: ${LEFT[n]}px` : 'right: 48px'}; ${P.error ? 'top: calc(34% + 172px)' : dl ? 'top: 88px' : 'bottom: 188px'}; width: ${WIDE[n] || 340}px; max-height: ${Math.floor(innerHeight / u - (dl ? 280 : 208))}px; box-sizing: border-box; padding: 14px 10px 10px; border-radius: 22px; ${GL}; display: flex; flex-direction: column"><div style="flex-shrink: 0; padding: 0 14px 8px; font-size: 18.5px; line-height: 1.25; font-weight: 500">${n === 'find' ? `Find ${lang ? lang.name : ''} subtitles` : NAME[n]}</div><div class="scroll" style="min-height: 0">${panels[n]()}</div></div>`;
}
const r = (g, s, f, o = {}) => mrow(g, s, o.r ? t(o.r, 15, 400, 'inherit', 'opacity: .75; flex-shrink: 0') : '', { h2: 44, ...o, f });
/** Track names, with what tells two of the same name apart behind them. */
const named = (l, f) => l.map((x) => { const n = f(x); return l.filter((y) => f(y) === n).length > 1 ? `${n}, ${x.tag}` : n; });
const sound1 = (a) => { const c = /(\d\.\d)$/.exec(a.tag); return c ? `${a.name} ${{ '2.0': 'stereo', '1.0': 'mono' }[c[1]] || c[1]}` : a.name; };
const in14 = (s) => `<div style="padding: 0 14px">${s}</div>`, note = (s) => prose(s, 'color: var(--lt); margin: 0 0 10px', 15), note1 = (s) => `<div style="padding: 10px 14px 8px">${t(s, 14.5, 400, 'var(--lt)')}</div>`;
const closeAnd = (f) => () => { P.panel = ''; return f(); };
let quick = 0, quickAt = 0;

const panels = {
  subs() {
    const p = P.info, cur = p && track();
    if (!p) return loading();
    const h2 = 39, names = named(p.subtitles, (s) => s.name);
    return r(null, 'Off', closeAnd(() => pickSub(null)), { on: !cur, h2 }) + p.subtitles.map((s, i) => r(null, names[i], closeAnd(() => pickSub(s)), { on: s === cur, h2 })).join('') + r('search', 'Find more online', () => { P.panel = 'find'; look(); }, { h2 }) + r('speed', 'Timing and size', () => { P.panel = 'timing'; }, { h2 });
  },
  audio() {
    const p = P.info;
    if (!p) return loading();
    const names = named(p.audio, sound1);
    return p.audio.map((a, i) => r(null, names[i], closeAnd(() => { const l = language(a.language); if (l) rememberTrack(P.item, 'audio', l.code); if (a.index !== p.audioIndex) return change({ audio: a.index }); }), { on: a.index === p.audioIndex })).join('') || in14(note('This video has no sound.'));
  },
  timing() {
    const s = track(), ok = s && s.url, d = ok ? delayOf(s) : 0;
    // Pressing quickly many times takes larger steps, so a minute off isn't six hundred presses.
    const move = (dir) => () => { quick = Date.now() - quickAt < 600 ? quick + 1 : 0; quickAt = Date.now(); const by = dir * (quick > 20 ? 1 : quick > 8 ? 0.5 : 0.1), v = dir ? Math.max(-60, Math.min(60, Math.round((d + by) * 10) / 10)) : 0; memory.set(delayKey(P.item.id, s), v); P.shown = ''; };
    return in14(`<div style="${flex} height: 46px; margin-bottom: 6px">${ok ? `${t('Timing', 16.5, 500, '', 'flex: 1')}${d ? B('Reset', 'height: 40px; padding: 0 10px; font-size: 15px; font-weight: 600', { f: move(0) }) : ''}${step((d > 0 ? '+' : d < 0 ? '−' : '') + Math.abs(d).toFixed(1) + ' s', d > -60 ? move(-1) : null, d < 60 ? move(1) : null, { w: 52, l: 'Timing' })}` : t(s ? 'These keep their own timing' : 'Turn subtitles on for their timing', 16, 400, 'var(--lt)')}</div>`
      + seg([[0, 'S'], [1, 'M'], [2, 'L'], [3, 'XL']], pref.subSize, (v) => { pref.subSize = v; }, { h: 36, l: 'Size' }) + '<div style="height: 8px"></div>' + seg([['white', 'White'], ['yellow', 'Yellow'], ['boxed', 'Boxed']], pref.subStyle, (v) => { pref.subStyle = v; }, { h: 36, l: 'Look' }));
  },
  find() {
    const f = P.found, cur = track(), now = cur && cur.path && memory.get('dl:' + P.item.id + ':' + cur.path);
    const list = !f || f.busy ? loading('Searching') : f.error ? in14(note(f.error)) : !f.list.length ? in14(note('Nothing found for this title.')) : f.list.slice(0, 40).map((s) => `<div title="${esc(s.name)}">${r(null, s.forced ? 'Foreign parts only' : s.hash ? 'Matches the file' : s.release ? 'Same release' : s.name, () => fetchSub(P.info, P.item, s, s.forced, pref.subtitleLanguage), { h2: 56, on: s.id === now, sub: [`${s.downloads.toLocaleString('en-US')} downloads`, s.deaf ? 'SDH' : '', s.forced || s.hash || s.release ? s.name : ''].filter(Boolean).join(' · ') })}</div>`).join('');
    return list + (cur && cur.external && can('admin') ? r(null, 'Delete this subtitle file', () => removeSub(cur), { h2: 42 }) : '');
  },
  speed: () => SPEEDS.map((v, i) => r(null, v === 1 ? 'Normal' : v + '×', closeAnd(() => setSpeed(i)), { on: v === speed, h2: 36 })).join(''),
  quality: () => RATES.map(([v, s]) => r(null, s, closeAnd(() => { if (v === pref.quality) return; pref.quality = v; if (!P.casting) return again({}); }), { on: v === pref.quality, h2: 36 })).join(''),
  volume: () => in14(`<div style="${flex} gap: 14px; height: 44px"><span id="vol" role="slider" tabindex="0" aria-label="Volume" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${Math.round((pref.muted ? 0 : pref.volume) * 100)}" style="flex: 1; height: 36px; ${flex} cursor: pointer; touch-action: none">${bar(pref.muted ? 0 : pref.volume * 100, 6)}</span>${t(Math.round((pref.muted ? 0 : pref.volume) * 100) + '%', 16, 500, '', 'width: 46px; text-align: right')}</div>${line(null, 'Mute', '', sw(pref.muted, 'Mute', (v) => { pref.muted = v; sound(); }), { min: 48 })}`),
  download() {
    const p = P.info, name = [title(), P.item.code].filter(Boolean).join(' '), all = [['Original', p && p.size ? bytes(p.size) : '', null], ...QUALITIES.filter((q) => !p || !p.height || q[1] <= p.height + 40).map((q) => [q[0], bytes((q[2] + 0.2) * 1e6 / 8 * dur()), q])];
    return all.map(([s, z, q]) => r(null, s, closeAnd(() => download(P.item, q, name)), { r: z })).join('') + note1('Your browser saves it to this computer.');
  },
  together() {
    const g = sync.group, words = note('Play, pause and seeking stay in step for everyone.'), main = (i, s, f) => big(i, s, { on: 1, s: 48, x: 'width: 100%; margin-bottom: 8px', f });
    if (g) return in14(words + main('logout', 'Leave the group', () => leave().then(() => sync.on.left(''))) + g.people.map((n) => line('user', n, '', '', { min: 44 })).join(''));
    return in14(words + main('people', 'Start a group', () => create(`${S.me.user}’s group`)) + (P.groups || []).map((q) => line(null, q.name, (q.people || []).join(', '), bb('', 'Join', { l: 'Join ' + q.name, f: () => join(q.id) }), { min: 56 })).join(''));
  },
  cast() {
    const me = S.me.deviceId, on2 = P.casting && cast.on, list = S.sessions.filter((s) => s.SupportsRemoteControl && s.DeviceId !== me && (s.PlayableMediaTypes || []).includes('Video'));
    return (P.error ? '' : r(null, 'This browser', closeAnd(() => { if (on2) stopCast(); }), { on: !on2 })) + (on2 ? r(null, cast.name, closeAnd(() => {}), { on: true }) : '') + list.map((s) => r(null, s.DeviceName, () => toDevice(s))).join('') + (cast.ready && !on2 ? r(null, 'Chromecast or Google TV', toChromecast) : '') + note1('Casting works in Chrome and Edge.');
  },
};
const flipSkip = () => { pref.autoSkip = !pref.autoSkip; if (pref.autoSkip) { P.skipped = {}; P.stay = false; } };
const refreshGroups = () => groups().then((g) => { if (P) { P.groups = g; draw(); } }, (e) => { if (P) { P.groups = []; draw(); toast(e.message); } });
function look() {
  const me = P, f = (P.found = { busy: true });
  searchSubtitles(P.item.id, pref.subtitleLanguage, P.info.file).then((l) => { f.list = l; }, (e) => { f.error = e.code === 403 ? 'Your account isn’t allowed to download subtitles.' : 'Jellyfin has no subtitle provider that answers. An admin can add one, like Open Subtitles, in Jellyfin’s plugins.'; }).then(() => { f.busy = false; if (P === me) draw(); });
}
function promptBox() {
  const p = P.prompt;
  if (!p) return '';
  if (!p.next) return `<div data-key="prompt" style="position: absolute; ${phone() ? small.promptAt(false, controls()) : `right: 48px; bottom: ${controls() ? 192 : 48}px`}">${big('fwd', p.label, { on: 1, z: 17.5, p: 22, tip: 'Enter', f: accept })}</div>`;
  const n = p.next, bar2 = controls(), name = [n.episode != null ? n.episode + '.' : '', n.name].filter(Boolean).join(' ');
  return `<div data-key="prompt" style="position: absolute; ${phone() ? small.promptAt(true, bar2) : `right: 48px; width: 340px; ${bar2 ? 'bottom: 192px' : 'top: 50%; transform: translateY(-50%)'}`}">${bar2 ? '' : `<span class="wide" style="display: block; position: relative; overflow: hidden; height: ${phone() ? small.promptPic() : 190}px; border-radius: 18px; background: #26262B"><img src="${jfImage(n.id, 'Primary', 380)}" alt=""></span>`}<div style="margin-top: 14px; font-size: 17px; font-weight: 500; color: var(--lt)">Next episode in ${p.seconds}</div>${cut(name, 28, 500, 'var(--fg)', 'margin-bottom: 14px')}<div style="${flex} gap: 10px">${big('play', 'Play now', { on: 1, x: 'flex: 1', f: accept })}${big('', p.credits ? 'Watch credits' : 'Cancel', { x: 'flex: 1', f: () => { P.stay = true; } })}</div></div>`;
}
const mid = (inner, at = 'top: 34%') => `<div style="position: absolute; left: 0; right: 0; ${at}; display: flex; flex-direction: column; align-items: center; text-align: center; pointer-events: auto">${inner}</div>`;
const SHADE = 'linear-gradient(#000A, #0000 26%, #0000 48%, #0008 70%, #000D)';
function view() {
  if (!P) return '';
  const up = controls(), v = palette('amoled', /^#[0-9a-f]{6}$/i.test(pref.accent) ? pref.accent : '#FFFFFF'), vars = Object.keys(v).map((k) => `--${k}: ${v[k]}`).join('; ');
  return `${upright() ? '<div data-key="black" style="position: fixed; inset: 0; background: #000"></div>' : ''}<div id="stage" data-keep="stage" style="position: fixed; ${phone() ? small.stageAt() : 'inset: 0'}; background: #000; touch-action: none; user-select: none; -webkit-user-select: none; -webkit-touch-callout: none"></div><div data-key="over" style="position: fixed; inset: 0; zoom: ${scale()}; ${vars}; color: var(--fg); pointer-events: none">
${P.casting && cast.on && !P.error ? mid(ic('cast', 60, '', '', 1.2) + t('Playing on ' + cast.name, 28, 400, '', 'margin-top: 18px')) : ''}
${P.waiting && !P.error ? `<div role="status" aria-label="Loading" style="position: absolute; left: 50%; ${phone() ? small.spinAt() : 'top: 45%'}; margin: -24px 0 0 -24px">${ic('refresh', 48, 'opacity: .85', 'spin')}</div>` : ''}
${sync.group && P.group === 'Waiting' && !P.waiting ? mid(t('Waiting for everyone to be ready', 20, 500, '', 'text-shadow: 0 0 6px #000')) : ''}
${P.error ? `<div role="alert">${mid(parrot(/ already watching as /.test(P.error) ? 'full' : 'wontplay') + `<div style="height: 18px"></div>` + t(P.error === NO ? 'This won’t play in this browser' : 'This won’t play right now', upright() ? narrow() ? 18 : 22 : 32, 400) + `<p style="margin: 8px 40px 26px; font-size: 18px; color: var(--lt)">${esc(P.error)}</p><div style="${flex} ${phone() ? 'flex-wrap: wrap; justify-content: center; padding: 0 20px; ' : ''}gap: 12px">${big('restart', 'Try again', { on: 1, x: 'width: 170px', f: () => (P.item ? load(P.startAt, {}).catch((e) => fail(e.message)) : begin(P.id, 'resume')) })}${P.item ? big('tv', 'Another device', { x: 'width: 190px', f: show('cast') }) : ''}</div>`, 'top: 50%; transform: translateY(-50%)')}</div>` : ''}
<div style="pointer-events: auto; ${up ? '' : 'visibility: hidden'}">${topBar()}${P.item && !P.error ? bottomBar() : ''}</div>
<div style="pointer-events: auto">${P.item && !P.error ? promptBox() : ''}</div>
${P.panel ? panelBox() : ''}</div>`;
}
function attach() {
  const s = el('stage'), place = 'position: fixed; background: #000; touch-action: none; user-select: none; -webkit-user-select: none; -webkit-touch-callout: none; ' + (phone() ? small.stageAt() : 'inset: 0');
  // The page never redraws the stage itself, so it is put in place here when the phone turns.
  if (s && s.place !== place) { s.place = place; s.style.cssText = place; P && (P.shown = ''); }
  if (s && video.parentNode !== s) { s.append(video, ...(fancy && fancy.node() ? [fancy.node()] : []), shade, pics, subs, dim, told); }
  if (!P) return;
  const next = P.prompt && P.prompt.next;
  shade.style.background = P.error ? `linear-gradient(#000000A6, #000000C4)${P.item ? `, url("${jfImage(P.item.id, P.item.type === 'Episode' ? 'Primary' : 'Backdrop', 720)}") center / cover` : ''}` : next ? 'linear-gradient(90deg, #0003, #0007 55%, #000C)' : controls() && !upright() ? SHADE : 'none';
  paint();
}

// ---- the video's own events
const ev = {
  loadedmetadata: () => { if (!hls && P.startAt > 0 && Math.abs(video.currentTime - P.startAt) > 1) video.currentTime = P.startAt; },
  canplay: () => { P.waiting = false; if (sync.group && P.owe != null && P.owe !== false && !video.seeking) sayReady(); draw(); },
  playing: () => { P.waiting = false; P.started = true; if (P.seekTo != null && !video.seeking) P.seekTo = null; if (sync.group && P.lagged) { P.lagged = false; ready(video.currentTime, true); } if (Date.now() - touched > 2500) wake(); draw(); },
  waiting: () => { P.waiting = true; draw(); if (sync.group && !video.paused) { const me = P; setTimeout(() => { if (P === me && P.waiting && sync.group && !P.lagged) { P.lagged = true; buffering(video.currentTime, true); } }, 1200); } },
  seeked: () => { P.seekTo = null; if (video.readyState > 2) { P.waiting = false; if (sync.group && P.owe) sayReady(); } P.shown = ''; paintSubs(); draw(); if (P.info) report('progress', P.info, P.item, pos(), video.paused); },
  timeupdate: () => { if (P.seekTo != null && !video.seeking && Math.abs(video.currentTime - P.seekTo) < 2) P.seekTo = null; },
  play: () => { mediaState(); draw(); },
  pause: () => { mediaState(); if (P.info && !P.casting && !video.ended) report('progress', P.info, P.item, pos(), true); draw(); },
  ended: () => atEnd(),
  error: () => { if (video.getAttribute('src') && !hls) broken(); },
};
Object.keys(ev).forEach((k) => video.addEventListener(k, () => { if (P && (P.item || k === 'error')) ev[k](); }));

function media() {
  const m = navigator.mediaSession;
  if (!m || !window.MediaMetadata) return;
  m.metadata = new MediaMetadata({ title: episode() ? [P.item.code, P.item.name].filter(Boolean).join(' ') : P.item.name, artist: P.item.seriesName || '', artwork: [{ src: jfImage(P.item.seriesId || P.item.id, 'Primary', 512), sizes: '342x512', type: 'image/jpeg' }] });
  const set = (k, f) => { try { m.setActionHandler(k, f); } catch (e) { /* not known here */ } };
  set('play', () => { if (paused()) toggle(); }); set('pause', () => { if (!paused()) toggle(); }); set('seekbackward', () => skip(-pref.skipBack)); set('seekforward', () => skip(pref.skipForward)); set('nexttrack', episode() ? () => nextEpisode() : null);
  // Chrome and Edge ask this when you change tab while something plays.
  set('enterpictureinpicture', pref.autoPip ? () => { video.requestPictureInPicture().catch(() => {}); } : null);
}
function mediaState() { if (navigator.mediaSession) navigator.mediaSession.playbackState = video.paused ? 'paused' : 'playing'; }

// ---- pointer: the seek line, the volume, and showing the controls
let grab = '';
const down = (e) => {
  if (!P || e.button) return;
  if (finger(e) && e.target.closest('#stage')) { press(e); return; }
  if (e.target.closest('#seek') && P.info) { grab = 'seek'; el('seek').setPointerCapture(e.pointerId); P.drag = spot(e) * dur(); peek(P.drag); paint(); } else if (e.target.closest('#vol')) { grab = 'vol'; el('vol').setPointerCapture(e.pointerId); setVol(e); }
};
const setVol = (e) => { const b = el('vol').getBoundingClientRect(); volume((e.clientX - b.left) / b.width); };
const move = (e) => {
  if (!P) return;
  if (finger(e) && !grab) { drag(e); return; }
  wake(e);
  if (grab === 'seek') { P.drag = spot(e) * dur(); peek(P.drag); paint(); } else if (grab === 'vol') setVol(e); else if (e.target.closest && e.target.closest('#seek')) peek(spot(e) * dur()); else if (el('peek')) el('peek').style.display = 'none';
};
const up = (e) => { if (!P) return; if (T && e.pointerId === T.id) { release(); return; } if (grab === 'seek' && P.drag != null) { const to = P.drag; P.drag = null; seek(to, false); el('peek').style.display = 'none'; } grab = ''; if (document.activeElement && document.activeElement.closest('[data-key^="card"],[data-key="panel"]') && !document.activeElement.matches('input')) document.activeElement.blur(); };
// ---- fingers, as in the phone app: tap for the buttons, tap twice on a side to skip, hold for double speed, swipe along
// to move through the film, up and down on the left for the brightness and on the right for the volume
let T = null, touched = 0, single = 0, last = { at: 0 }, untold = 0;
const finger = (e) => e.pointerType === 'touch' || e.pointerType === 'pen', SWIPE = 180;
/** A page can't turn an iPhone's volume; there the right side does nothing. */
const loudness = (() => { const v = document.createElement('video'); v.volume = 0.5; return v.volume === 0.5; })();
/** The bubble with what a finger is doing. [part] fills its bar. */
function tell(icon, words, part, side) {
  told.innerHTML = `${ic(icon, 24)}<div style="display:flex;flex-direction:column;gap:8px"><span>${esc(words)}</span>${part == null ? '' : `<span style="display:block;width:150px;height:6px;border-radius:3px;background:#FFFFFF3A;overflow:hidden"><span style="display:block;height:6px;border-radius:3px;background:#FFF;width:${Math.round(part * 100)}%"></span></span>`}</div>`;
  told.style.display = 'flex';
  told.style.left = side === 'left' ? '22%' : side === 'right' ? '78%' : '50%';
  told.style.top = side ? '50%' : 'max(40px, 12%)'; told.style.transform = side ? 'translate(-50%,-50%)' : 'translateX(-50%)';
  clearTimeout(untold);
}
const hush = (ms) => { clearTimeout(untold); untold = setTimeout(() => { told.style.display = 'none'; }, ms); };
function press(e) {
  touched = Date.now();
  if (T) { lost(); return; }
  if (layers.length || !e.isPrimary) return;
  const x = e.clientX, y = e.clientY;
  // The edges belong to the phone's own back, home and notification swipes.
  T = { id: e.pointerId, x, y, left: x < innerWidth / 2, kind: '', edge: x < 28 || x > innerWidth - 28 || y < 36 || y > innerHeight - 36 };
  T.hold = setTimeout(() => {
    if (!T || T.kind || !P || !P.info || P.panel || P.error || P.casting || sync.group || video.paused) return;
    T.kind = 'hold'; video.playbackRate = 2; tell('fwd', '2× speed');
  }, 500);
}
function drag(e) {
  if (!T || e.pointerId !== T.id) return;
  touched = Date.now();
  const dx = e.clientX - T.x, dy = e.clientY - T.y;
  if (!T.kind) {
    if (Math.hypot(dx, dy) < 12) return;
    clearTimeout(T.hold);
    const along = Math.abs(dx) > Math.abs(dy);
    T.kind = T.edge || P.panel || P.error || !P.info || (along ? !dur() : P.casting || (!T.left && !loudness)) ? 'none' : along ? 'seek' : T.left ? 'light' : 'loud';
    T.from = T.kind === 'seek' ? pos() : T.kind === 'light' ? 1 - Number(dim.style.opacity || 0) : pref.muted ? 0 : pref.volume;
  }
  const d = dur(), level = Math.max(0, Math.min(1, T.from - dy / (innerHeight * 0.8))), pc = Math.round(level * 100) + '%';
  if (T.kind === 'seek') { T.to = Math.max(0, Math.min(d - 1, T.from + dx / innerWidth * SWIPE)); tell(T.to < T.from ? 'restart' : 'fwd', `${tm(T.to)}, ${T.to < T.from ? 'back' : 'forward'} ${tm(Math.abs(T.to - T.from))}`, T.to / d); }
  else if (T.kind === 'light') { const l = Math.max(0.1, level); dim.style.opacity = 1 - l; tell('sun', `Brightness ${Math.round(l * 100)}%`, l); }
  else if (T.kind === 'loud') { pref.muted = false; pref.volume = Math.round(level * 100) / 100; video.volume = pref.volume; video.muted = false; tell(level ? 'speaker' : 'mute', 'Volume ' + pc, level); }
}
function release() {
  const t = T, now = Date.now();
  touched = now; clearTimeout(t.hold); T = null;
  if (t.kind) {
    if (t.kind === 'hold') { video.playbackRate = sync.group ? 1 : speed; hush(0); } else hush(600);
    if (t.kind === 'seek') seek(t.to, false);
    if (t.kind === 'loud') draw();
    return;
  }
  clearTimeout(single);
  // The browser wants a tap before a film may start with sound. Firefox puts a play sign on the picture for it.
  if (P.waits && video.paused && !P.panel) { P.waits = false; toggle(); return; }
  if (P.panel) { P.panel = ''; last = { at: 0 }; draw(); return; }
  // Two taps on one side skip, and every further one adds to it.
  if (P.info && !P.error && last.left === t.left && now - last.at < (last.sum ? 700 : 300)) {
    const by = t.left ? -pref.skipBack : pref.skipForward, was = P.up;
    last = { at: now, left: t.left, sum: (last.sum || 0) + Math.abs(by) };
    skip(by);
    if (!was) { P.up = false; draw(); }
    tell(t.left ? 'restart' : 'fwd', `${t.left ? '−' : '+'}${last.sum} s`, null, t.left ? 'left' : 'right'); hush(900);
    return;
  }
  last = { at: now, left: t.left };
  single = setTimeout(() => { if (!P) return; if (P.up && !paused()) { clearTimeout(idle); P.up = false; draw(); } else wake(); }, 300);
}
/** The browser took the finger away, or a second one came down: nothing happens. */
function lost(e) {
  if (e && e.pointerId != null && grab) { P.drag = null; grab = ''; if (el('peek')) el('peek').style.display = 'none'; draw(); return; }
  if (!T || (e && e.pointerId !== T.id)) return;
  clearTimeout(T.hold);
  if (T.kind === 'hold') video.playbackRate = sync.group ? 1 : speed;
  T = null; hush(0);
}
const noMenu = (e) => { if (P && e.target.closest && e.target.closest('#stage') && Date.now() - touched < 3000) e.preventDefault(); };
let tapped = 0;
const click = (e) => { if (!P || !e.target.closest('#stage') || layers.length || Date.now() - touched < 1000) return; if (P.panel) { P.panel = ''; draw(); return; } clearTimeout(tapped); tapped = setTimeout(() => { if (P) { toggle(); wake(); } }, 220); };
const dbl = (e) => { if (P && e.target.closest('#stage') && Date.now() - touched > 1000) { clearTimeout(tapped); full(); } };
const gone = () => { if (P && P.info && !P.reported) report('stop', P.info, P.item, pos(), false, true); };
const redraw = () => draw();
const tabHidden = () => { if (P && document.hidden && P.info) report('progress', P.info, P.item, pos(), paused(), true); };
let timers = [];

export const playerPage = {
  title: 'Player',
  open([id, start]) {
    // The address was only tidied up; the same video goes on.
    if (P && P.item && P.item.id === id && !start) return;
    if (P) { if (P.info) report('stop', P.info, P.item, pos(), false); unload(); } else {
      document.documentElement.style.overflow = 'hidden';
      addEventListener('pointerdown', down); addEventListener('pointermove', move); addEventListener('pointerup', up); addEventListener('pointercancel', lost); addEventListener('contextmenu', noMenu); addEventListener('click', click); addEventListener('dblclick', dbl); addEventListener('pagehide', gone); document.addEventListener('fullscreenchange', redraw); document.addEventListener('visibilitychange', tabHidden); addEventListener('resize', redraw);
      timers = [setInterval(tick, 250), setInterval(() => { if (P && P.info && !paused()) report('progress', P.info, P.item, pos(), false); }, 10000)];
      wireSync(); openLine(); loadCast();
      video.volume = pref.volume; video.muted = pref.muted; speed = 1;
    }
    P = { id, up: true, panel: '', searched: {}, marks: [], lines: [], raw: {}, skipped: {} };
    if (cast.on) P.casting = true;
    const sent = sync.at; sync.at = null;
    begin(id, sent || (start ? 0 : 'resume'));
    drawn(attach);
    wake();
  },
  close() {
    if (P && P.info && !P.reported) report('stop', P.info, P.item, pos(), false);
    if (P && P.casting && cast.on) stopCast();
    lost(); closeFancy(); dim.style.opacity = 0; told.style.display = 'none';
    P = null;
    timers.forEach(clearInterval); clearTimeout(idle); clearTimeout(gather); clearTimeout(due);
    removeEventListener('pointerdown', down); removeEventListener('pointermove', move); removeEventListener('pointerup', up); removeEventListener('pointercancel', lost); removeEventListener('contextmenu', noMenu); removeEventListener('click', click); removeEventListener('dblclick', dbl); removeEventListener('pagehide', gone); document.removeEventListener('fullscreenchange', redraw); document.removeEventListener('visibilitychange', tabHidden); removeEventListener('resize', redraw);
    document.documentElement.style.overflow = ''; document.documentElement.style.cursor = '';
    if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
    if (document.pictureInPictureElement) document.exitPictureInPicture().catch(() => {});
    letGo(); unload();
    if (navigator.mediaSession) navigator.mediaSession.metadata = null;
    // Jellyfin needs a moment before Continue watching is right.
    setTimeout(loadMatches, 700);
  },
  view() { const h = view(); drawn1(); return h; },
  esc() {
    if (P.panel) { P.panel = { timing: 'subs', find: 'subs' }[P.panel] || ''; return true; }
    if (P.prompt && P.prompt.next) { P.stay = true; return true; }
    if (P.up && !paused() && P.info) { P.up = false; return true; }
    leavePage();
    return true;
  },
  keys(e) {
    if (!P) return false;
    const k = e.key, at = document.activeElement, inPanel = at && at.closest && at.closest('[data-key="panel"]');
    if (at && at.id === 'vol' && (k === 'ArrowLeft' || k === 'ArrowRight')) { volume(pref.volume + (k === 'ArrowLeft' ? -0.05 : 0.05)); return true; }
    if (k === 'Enter') { if (P.prompt && !inPanel) { accept(); return true; } return false; }
    if (k === ' ' && inPanel) return false;
    const f = {
      ' ': toggle, k: toggle, ArrowLeft: () => skip(-pref.skipBack), ArrowRight: () => skip(pref.skipForward), ArrowUp: () => volume(pref.volume + 0.05), ArrowDown: () => volume(pref.volume - 0.05), m: () => { P.loud = Date.now(); pref.muted = !pref.muted; sound(); }, f: full,
      c: show('subs'), a: show('audio'), o: show('quality'), '<': () => setSpeed(SPEEDS.indexOf(speed) - 1), '>': () => setSpeed(SPEEDS.indexOf(speed) + 1), n: () => nextEpisode(), MediaPlayPause: toggle, Home: () => seek(0), '/': () => { location.hash = '#/search'; }, '?': shortcuts,
    }[k.length === 1 ? k.toLowerCase() : k];
    if (!f) return false;
    f(); wake(); draw();
    return true;
  },
};
/** The video element is put back in place after a draw that made a new stage. */
function drawn1() { queueMicrotask(attach); }
