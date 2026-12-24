// The player: one card at the bottom with the title, the seek line and the buttons, and a panel on the right for tracks and options.
import { draw, drawn, esc, on, toast, clock, bytes, layers, pad } from './ui.js';
import { ic, play, pause, flex, t, cut, B, sw, bar, grow, seg, h3, icb, linkb, primary, small, key, tint, ask, back, loading } from './kit.js';
import { jf } from './api.js';
import { S, TICKS, jfItem, jfImage, episodeAfter, loadMatches, loadSessions, can } from './data.js';
import { pref } from './prefs.js';
import { QUALITIES, download } from './play.js';
import { shortcuts } from './shortcuts.js';
import { RATES, language, speaks, memory, rememberTrack, delayKey, blocked, playbackInfo, subtitleTracks, report, searchSubtitles, downloadSubtitle, deleteSubtitle, cues, segments } from './stream.js';
import { sync, openLine, letGo, groups, create, join, leave, setQueue, askPause, askPlay, askSeek, ready, buffering } from './sync.js';
import { cast, loadCast, pickDevice, castItem, stopCast } from './cast.js';

const F = '#F4F4F6', D = 'rgba(11,11,16,0.85)', G = 'rgba(255,255,255,0.1)', LINE = 'rgba(255,255,255,0.3)', SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2], TAIL = 15;
const video = document.createElement('video'), subs = document.createElement('div');
video.playsInline = true; video.preload = 'auto'; video.disableRemotePlayback = true;
video.style.cssText = 'position:absolute;inset:0;width:100%;height:100%;background:#000;object-fit:contain;display:block';
subs.style.cssText = 'position:absolute;left:0;right:0;pointer-events:none;text-align:center;font-weight:600;line-height:1.32;padding:0 6%';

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
  P.item = null; P.info = null; P.error = ''; P.waiting = true; P.next = null; P.nextKnown = false; P.marks = []; P.skipped = {}; P.stay = false; P.left = 5; P.prompt = null; P.lines = []; P.raw = {}; P.moving = false; P.stuck = 0; P.seekTo = null; P.tried = false; P.startAt = 0;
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
const subtitleLine = () => [episode() ? [P.item.code, P.item.name].filter(Boolean).join(' ') : P.item.year, speed !== 1 ? speed + '×' : '', episode() && pref.autoSkip ? 'Auto skip' : '', sync.group ? 'Watching together' : '', P.casting && cast.on ? 'On ' + cast.name : ''].filter(Boolean).join(' · ');
function fail(msg) { P.error = msg || 'This video can’t be played in this browser.'; P.waiting = false; P.up = true; draw(); }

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
  if (!sync.group) video.play().catch(() => { P.up = true; draw(); });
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
  } else fail('This video can’t be played in this browser.');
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
  if (video.readyState > 0) { video.currentTime = to; } else P.startAt = to;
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
function volume(v) { pref.muted = false; pref.volume = Math.max(0, Math.min(1, Math.round(v * 100) / 100)); sound(); }
function sound() { video.volume = pref.volume; video.muted = pref.muted; if (P && P.casting && cast.on) { cast.player.volumeLevel = pref.volume; cast.ctl.setVolumeLevel(); if (cast.player.isMuted !== pref.muted) cast.ctl.muteOrUnmute(); } wake(); }
function full() { if (document.fullscreenElement) document.exitFullscreen(); else if (document.documentElement.requestFullscreen) document.documentElement.requestFullscreen().catch(() => {}); else if (video.webkitEnterFullscreen) video.webkitEnterFullscreen(); }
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
  P.lines = []; subs.innerHTML = ''; P.shown = '';
  if (!s || !s.url) return;
  if (P.raw[s.index]) { P.lines = P.raw[s.index]; return; }
  try {
    const r = await fetch(s.url, { credentials: 'same-origin' });
    if (!r.ok) throw new Error();
    const lines = cues(await r.text());
    if (P !== me || P.info !== info) return;
    P.raw[s.index] = lines;
    if (track() === s) P.lines = lines;
  } catch (e) { if (P === me && P.info === info) toast('Jellyfin couldn’t hand over these subtitles.'); }
}
function paintSubs() {
  const s = track();
  let html = '', top = false;
  if (s && P.lines.length && !P.casting) {
    const at = video.currentTime - delayOf(s), now = P.lines.filter((c) => at >= c.from && at < c.to);
    top = now.length > 0 && now.every((c) => c.top); html = now.map((c) => c.html).join('<br>');
  }
  const size = [0.034, 0.044, 0.056, 0.07][pref.subSize] * Math.min(innerHeight, innerWidth * 0.5625), up = controls(), sig = [html, top, size, pref.subStyle, up, P.panel ? 1 : 0].join('|');
  if (sig === P.shown) return;
  P.shown = sig;
  subs.style.fontSize = size + 'px'; subs.style.right = P.panel ? '400px' : '0';
  subs.style.top = top ? '6%' : 'auto'; subs.style.bottom = top ? 'auto' : up ? '236px' : '6%';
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
  const p = P.info, cur = track(), burned = !!cur && cur.picture;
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
  if (!(await ask('Delete this subtitle file?', 'It is removed from the server, for every app. Use this for a download that is out of sync or for another cut.', 'Delete'))) return;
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
const controls = () => !!P && (P.up || paused() || !!P.panel || !!P.error || P.drag != null);
let idle = 0;
function wake(e) {
  if (!P) return;
  if (!P.up) { P.up = true; draw(); }
  document.documentElement.style.cursor = '';
  clearTimeout(idle);
  const over = e && e.target.closest && e.target.closest('[data-key="card"]');
  if (!over) idle = setTimeout(() => { if (P && !layers.length && !P.panel) { P.up = false; if (!controls()) document.documentElement.style.cursor = 'none'; draw(); } }, 3000);
}
function paint() {
  const line = el('seek');
  if (!line || !P.item) return;
  const d = dur(), at = P.drag != null ? P.drag : P.aim != null ? P.aim : pos(), pc = d ? Math.min(100, at / d * 100) : 0;
  el('played').style.width = pc + '%'; el('knob').style.left = pc + '%';
  line.setAttribute('aria-valuenow', Math.round(at)); line.setAttribute('aria-valuetext', tm(at));
  const set = (id, v) => { const x = el(id); if (x && x.textContent !== v) x.textContent = v; };
  set('at', tm(at)); set('togo', d ? '−' + tm(d - at) : '');
  set('ends', d ? `${clock(Date.now())} · Ends at ${clock(Date.now() + (d - at) * 1000 / (speed || 1))}` : clock(Date.now()));
}
const c = (g, l, f, o = {}) => B(/^[−+]\d/.test(g) ? esc(g) : g === 'pause' ? pause(26) : g === 'play' ? play(24) : ic(g, 22), `width: ${o.s || 48}px; height: ${o.s || 48}px; flex-shrink: 0; border-radius: 50%; ${flex} justify-content: center; color: ${o.on ? '#0B0B10' : F}; background: ${o.on ? F : G}; font-size: 15px; font-weight: 700`, { l, tip: l, f, dis: o.dis });
const pb = (g, s, f, isOn) => B(`${ic(g, 20)}<span>${esc(s)}</span>`, `${flex} gap: 9px; height: 48px; padding: 0 20px 0 16px; border-radius: 10px; ${isOn ? `background: ${F}; color: #0B0B10` : `background: ${G}; color: ${F}`}; font-size: 15px; font-weight: 600; white-space: nowrap; flex-shrink: 0`, { f });
const show = (name) => () => { P.panel = P.panel === name ? '' : name; if (P.panel) enterPanel(P.panel); draw(); };
function enterPanel(n) { if (n === 'cast') { loadCast(); loadSessions().then(draw, () => {}); } if (n === 'together') refreshGroups(); }

function card() {
  const r = P.panel ? 432 : 32, tracksOn = ['subs', 'audio', 'timing', 'find'].includes(P.panel), narrow = !!P.panel, v = pref.muted ? 0 : pref.volume;
  return `<div data-key="card" style="position: absolute; left: 32px; right: ${r}px; bottom: 28px; height: 184px; box-sizing: border-box; padding: 22px 28px 0; border-radius: 24px; background: ${D}; color: ${F}"><div style="${flex} gap: 14px; height: 32px">${cut(title(), 22, 700, F, 'flex-shrink: 0; max-width: 60%')}${cut(subtitleLine(), 15, 500, '#C9CBD6')}${grow}${narrow ? '' : `<span id="ends" style="font-size: 15px; font-weight: 600; white-space: nowrap"></span>`}</div>
<div style="${flex} gap: 16px; height: 46px; font-size: 14px; font-weight: 600; font-variant-numeric: tabular-nums"><span id="at"></span><span id="seek" role="slider" tabindex="0" aria-label="Position" aria-valuemin="0" aria-valuemax="${Math.round(dur())}" style="position: relative; flex-grow: 1; height: 30px; ${flex} cursor: pointer; touch-action: none; border-radius: 6px"><span style="position: relative; width: 100%; height: 6px; border-radius: 3px; background: ${LINE}"><span id="played" style="position: absolute; left: 0; top: 0; height: 6px; border-radius: 3px; background: var(--accent)"></span></span><span id="knob" aria-hidden="true" style="position: absolute; left: 0; top: 7px; width: 16px; height: 16px; margin-left: -8px; border-radius: 50%; background: var(--accent)"></span><span id="peek" style="display: none; position: absolute; left: 0; bottom: 32px; transform: translateX(-50%); flex-direction: column; align-items: center; gap: 6px; padding: 6px 6px 8px; border-radius: 12px; background: #0B0B10; pointer-events: none"><span id="peekpic" aria-hidden="true" style="display: none"></span><span id="peektime" style="font-size: 14px; font-weight: 700; padding: 0 8px"></span></span></span><span id="togo"></span></div>
<div style="${flex} gap: 10px; padding-top: 2px">${c('−' + pref.skipBack, `Back ${pref.skipBack} seconds`, () => skip(-pref.skipBack))}${c(paused() ? 'play' : 'pause', paused() ? 'Play' : 'Pause', toggle, { s: 56, on: 1 })}${c('+' + pref.skipForward, `Forward ${pref.skipForward} seconds`, () => skip(pref.skipForward))}${P.next ? c('next', 'Next episode', () => nextEpisode()) : ''}<span style="${flex} gap: 10px; margin-left: 10px">${B(ic(pref.muted || !pref.volume ? 'mute' : 'volume', 22), `width: 40px; height: 40px; ${flex} justify-content: center; color: ${F}`, { l: pref.muted ? 'Sound on' : 'Mute', tip: pref.muted ? 'Sound on' : 'Mute', f: () => { pref.muted = !pref.muted; sound(); } })}<span id="vol" role="slider" tabindex="0" aria-label="Volume" aria-valuemin="0" aria-valuemax="100" aria-valuenow="${Math.round(v * 100)}" style="width: ${narrow ? 60 : 110}px; height: 30px; ${flex} cursor: pointer; touch-action: none">${bar(v * 100, 5, LINE)}</span></span>${grow}${pb('subs', 'Audio & subtitles', () => { P.panel = tracksOn ? '' : P.tab || 'subs'; }, tracksOn)}${pb('sliders', 'Options', () => { P.panel = ['options', 'together', 'quality', 'download'].includes(P.panel) ? '' : 'options'; }, ['options', 'together', 'quality', 'download'].includes(P.panel))}${narrow ? '' : c('cast', 'Cast to', show('cast'))}${c(document.fullscreenElement ? 'unfull' : 'full', document.fullscreenElement ? 'Leave full screen' : 'Full screen', full)}</div></div>`;
}
const x = () => icb('x', 'Close', { f: () => { P.panel = ''; }, x: 'margin-right: -10px' });
const hd = (s, to) => `<div style="${flex} height: 44px; flex-shrink: 0; margin-bottom: 6px">${to ? icb('back', 'Back', { f: () => { P.panel = to; }, x: 'margin-left: -10px' }) : ''}${t(s, 20, 700)}${grow}${x()}</div>`;
const r = (g, s, f, right = '', o = {}) => { const words = `${g ? ic(g, 20, 'color: var(--mut)') : ''}<span style="${flex} gap: 9px; min-width: 0">${cut(s, 16, 600)}${o.tag ? t(o.tag, 13, 600, 'var(--mut)') : ''}</span>`, st = `${flex} gap: 12px; flex-grow: 1; min-width: 0; height: 100%; text-align: left`; return `<div style="${flex} gap: 10px; min-height: ${o.h || 54}px; height: ${o.h || 54}px; flex-shrink: 0; ${o.last ? '' : 'border-bottom: 1px solid var(--line)'}">${f ? B(words + (o.in ? grow + right : ''), st, { f, a: o.a }) : `<div style="${st}">${words}</div>`}${o.in ? '' : right}</div>`; };
const tick2 = ic('check', 20, 'color: var(--acc)'), go = ic('right', 18, 'color: var(--mut)'), note = (s, m = '18px 0 0') => `<p style="margin: ${m}; font-size: 14px; line-height: 21px; color: var(--sub)">${esc(s)}</p>`;
const st = (s, f, l) => B(esc(s), `${flex} justify-content: center; height: 40px; border-radius: 10px; background: var(--soft); font-size: 14px; font-weight: 600; white-space: nowrap`, { f, l });
const inner = { in: 1 };
const closeAnd = (f) => () => { P.panel = ''; return f(); };

const panels = {
  subs() {
    const p = P.info, cur = p && track(), lang = language(pref.subtitleLanguage);
    if (!p) return tabs('subs') + loading();
    const list = [r(null, 'Off', closeAnd(() => pickSub(null)), cur ? '' : tick2, inner), ...p.subtitles.map((s) => r(null, s.name, closeAnd(() => pickSub(s)), s === cur ? tick2 : '', { tag: s.tag, in: 1 }))];
    const more = [r('globe', `Find ${lang ? lang.name : ''} subtitles online`, () => { P.panel = 'find'; look(); }, go, inner), cur && cur.url ? r('sliders', 'Timing and look', () => { P.panel = 'timing'; }, go, inner) : r('sliders', 'Look', () => { P.panel = 'timing'; }, go, inner), cur && cur.external && can('admin') ? r('trash', 'Delete this subtitle file', () => removeSub(cur)) : ''].filter(Boolean);
    return tabs('subs') + list.join('') + lastRow(more);
  },
  audio() {
    const p = P.info;
    if (!p) return tabs('audio') + loading();
    return tabs('audio') + (p.audio.length ? lastRow(p.audio.map((a) => r(null, a.name, closeAnd(() => { const l = language(a.language); if (l) rememberTrack(P.item, 'audio', l.code); if (a.index !== p.audioIndex) return change({ audio: a.index }); }), a.index === p.audioIndex ? tick2 : '', { tag: a.tag, in: 1 }))) : note('This video has no sound.'));
  },
  timing() {
    const s = track(), ok = s && s.url, d = ok ? delayOf(s) : 0, move = (by) => () => { const v = by == null ? 0 : Math.max(-60, Math.min(60, Math.round((d + by) * 10) / 10)); memory.set(delayKey(P.item.id, s), v); P.shown = ''; };
    return hd('Timing and look', 'subs') + (ok ? `<div style="${flex} height: 48px">${t('Delay', 14, 600, 'var(--mut)')}${grow}${linkb('Reset', { f: move(null) })}</div><div style="display: grid; grid-template-columns: 1fr 1fr 1.2fr 1fr 1fr; gap: 6px; align-items: center">${st('−1 s', move(-1), 'One second earlier')}${st('−0.1', move(-0.1), 'A tenth of a second earlier')}<span style="text-align: center">${t((d > 0 ? '+' : d < 0 ? '−' : '') + Math.abs(d).toFixed(1) + ' s', 17, 700)}</span>${st('+0.1', move(0.1), 'A tenth of a second later')}${st('+1 s', move(1), 'One second later')}</div>` : note('Subtitles that are pictures keep their own timing and look.', '8px 0 0'))
      + h3('Size', 'margin-top: 24px') + seg([[0, 'Small'], [1, 'Normal'], [2, 'Large'], [3, 'Huge']], pref.subSize, (v) => { pref.subSize = v; }) + h3('Style', 'margin-top: 24px') + seg([['white', 'White'], ['yellow', 'Yellow'], ['boxed', 'Boxed']], pref.subStyle, (v) => { pref.subStyle = v; });
  },
  find() {
    const lang = language(pref.subtitleLanguage), f = P.found;
    return hd(`${lang ? lang.name : 'Find'} subtitles`, 'subs') + (!f || f.busy ? loading('Searching') : f.error ? note(f.error, '8px 0 0') : !f.list.length ? note('Nothing found for this title.', '8px 0 0') : lastRow(f.list.slice(0, 40).map((s) => `<div style="${flex} gap: 12px; min-height: 68px; flex-shrink: 0; border-bottom: 1px solid var(--line)"><span style="flex-grow: 1; min-width: 0; display: flex; flex-direction: column; gap: 3px">${cut(s.name, 14, 600)}${cut([s.release ? 'Same release' : s.hash ? 'Matches this file' : '', s.forced ? 'Forced' : '', s.deaf ? 'SDH' : '', `${s.downloads.toLocaleString('en-US')} downloads`].filter(Boolean).join(' · '), 13, 500, s.good ? 'var(--acc)' : 'var(--mut)')}</span>${icb('download', 'Use these subtitles', { g: 20, f: () => fetchSub(P.info, P.item, s, s.forced, pref.subtitleLanguage) })}</div>`)));
  },
  options() {
    const i = SPEEDS.indexOf(speed), b = (g, l, f, dis) => B(ic(g, 18), `width: 44px; height: 40px; border-radius: 10px; background: var(--soft); ${flex} justify-content: center`, { l, f, dis }), H = { h: 60 };
    return hd('Options') + `<div style="${flex} gap: 12px; height: 60px; flex-shrink: 0; border-bottom: 1px solid var(--line)">${ic('speed', 20, 'color: var(--mut)')}${t('Speed', 16, 600)}${grow}${b('minus', 'Slower', () => setSpeed(i - 1), i === 0)}<span style="width: 52px; text-align: center">${t(speed + '×', 16, 700)}</span>${b('plus', 'Faster', () => setSpeed(i + 1), i === SPEEDS.length - 1)}</div>`
      + (episode() ? r('skip', 'Auto skip', () => flipSkip(), sw(pref.autoSkip, 'Auto skip', () => flipSkip()), H) : '') + r('sliders', 'Streaming quality', () => { P.panel = 'quality'; }, `<span style="${flex} gap: 6px; flex-shrink: 0">${t(rateName(), 15, 500, 'var(--mut)')}${go}</span>`, { h: 60, in: 1 }) + r('download', 'Download', () => { P.panel = 'download'; }, go, { h: 60, in: 1 }) + r('pip', 'Picture in picture', closeAnd(pip), '', H) + r('people', 'Watch together', () => { P.panel = 'together'; refreshGroups(); }, go, { h: 60, in: 1 }) + r('keyb', 'Keyboard shortcuts', () => { shortcuts(); }, key('?'), { h: 60, last: 1, in: 1 });
  },
  quality: () => hd('Streaming quality', 'options') + lastRow(RATES.map(([v, s]) => r(null, s, () => { P.panel = ''; if (v === pref.quality) return; pref.quality = v; if (!P.casting) return again({}); }, v === pref.quality ? tick2 : '', { tag: v ? '' : 'Direct play when possible', in: 1 }))),
  download() {
    const p = P.info, name = [title(), P.item.code].filter(Boolean).join(' '), all = [['Original', p && p.size ? bytes(p.size) : '', null], ...QUALITIES.filter((q) => !p || !p.height || q[1] <= p.height + 40).map((q) => [`${q[0]}, ${q[2]} Mbps`, bytes((q[2] + 0.2) * 1e6 / 8 * dur()), q])];
    return hd('Download', 'options') + note('Saved by your browser, so you can watch it without a connection.', '0 0 8px') + lastRow(all.map(([s, z, q]) => r('download', s, () => { P.panel = ''; download(P.item, q, name); }, t(z, 14, 500, 'var(--mut)'), { h: 60, in: 1 })));
  },
  together() {
    const g = sync.group;
    if (g) return hd('Watch together', 'options') + note('Friends can join from any Jellyfin app on the same server. Play, pause and seeking stay in sync.', '0 0 16px') + `<div data-key="leave" style="display: grid">${primary('', 'Leave the group', { f: () => leave().then(() => sync.on.left('')) })}</div>` + `<div style="padding-top: 22px">${t(g.name, 14, 600, 'var(--mut)')}</div>` + lastRow(g.people.map((n) => r('user', n, null, '', { h: 54 })));
    return hd('Watch together', 'options') + note('Friends can join from any Jellyfin app on the same server. Play, pause and seeking stay in sync.', '0 0 16px') + `<div data-key="begin" style="display: grid">${primary(ic('plus', 20), 'Start a group', { f: () => create(`${S.me.user}’s group`) })}</div>` + `<div style="${flex} padding-top: 22px; flex-shrink: 0">${t('Open groups', 14, 600, 'var(--mut)')}${grow}${icb('refresh', 'Refresh', { g: 20, f: refreshGroups })}</div>` + (P.groups && P.groups.length ? lastRow(P.groups.map((q) => r('people', q.name, null, small('Join', { f: () => join(q.id) }), { h: 64 }))) : note(P.groups ? 'No one has a group open right now.' : 'Looking for groups', '8px 0 0'));
  },
  cast() {
    const me = S.me.deviceId, list = S.sessions.filter((s) => s.SupportsRemoteControl && s.DeviceId !== me && (s.PlayableMediaTypes || []).includes('Video'));
    const rows2 = [cast.ready ? (P.casting && cast.on ? r('tv', 'Stop casting to ' + cast.name, () => { P.panel = ''; stopCast(); }, '', { h: 60 }) : r('cast', 'Chromecast or Google TV', toChromecast, go, { h: 60, in: 1 })) : '', ...list.map((s) => r(/phone|android(?!.*tv)|iphone|ios/i.test(s.DeviceName + ' ' + s.Client) ? 'phone' : /web|chrome|firefox|edge|safari/i.test(s.Client) ? 'screen' : 'tv', s.DeviceName, () => toDevice(s), go, { h: 60, in: 1 }))].filter(Boolean);
    return hd('Cast to') + lastRow(rows2) + note((rows2.length ? '' : 'No other device is signed in right now. ') + 'Casting works in Chrome and Edge when Plundarr is opened over HTTPS. In other browsers, use Play on another device to send it to a Jellyfin app.', rows2.length ? '18px 0 0' : '0');
  },
};
const rateName = () => (RATES.find((q) => q[0] === pref.quality) || RATES[0])[1];
const flipSkip = () => { pref.autoSkip = !pref.autoSkip; if (pref.autoSkip) { P.skipped = {}; P.stay = false; } };
const refreshGroups = () => groups().then((g) => { if (P) { P.groups = g; draw(); } }, (e) => { if (P) { P.groups = []; draw(); toast(e.message); } });
/** The last row of a list has no line under it. */
const lastRow = (a) => { const i = a.length - 1; return a.map((h, k) => (k === i ? h.replace('border-bottom: 1px solid var(--line)', '') : h)).join(''); };
const tabs = (v) => { P.tab = v; return `<div style="${flex} gap: 8px; margin-bottom: 8px; flex-shrink: 0">${seg([['subs', 'Subtitles'], ['audio', 'Audio']], v, (k) => { P.panel = k; }, { x: 'flex-grow: 1' })}${x()}</div>`; };
function look() {
  const me = P, f = (P.found = { busy: true });
  searchSubtitles(P.item.id, pref.subtitleLanguage, P.info.file).then((l) => { f.list = l; }, (e) => { f.error = e.code === 403 ? 'Your account isn’t allowed to download subtitles.' : 'Jellyfin has no subtitle provider that answers. An admin can add one, like Open Subtitles, in Jellyfin’s plugins.'; }).then(() => { f.busy = false; if (P === me) draw(); });
}
function promptBox() {
  const p = P.prompt, bottom = controls() ? 236 : 48, right = P.panel ? 448 : 48;
  if (!p) return '';
  if (!p.next) return `<div data-key="prompt" style="position: absolute; right: ${right}px; bottom: ${bottom}px">${B(`<span>${esc(p.label)}</span>${key('Enter')}`, `${flex} gap: 12px; height: 48px; padding: 0 12px 0 22px; border-radius: 10px; background: ${F}; color: #0B0B10; font-size: 16px; font-weight: 700; white-space: nowrap`, { f: accept })}</div>`;
  return `<div data-key="prompt" style="position: absolute; right: ${right}px; bottom: ${bottom}px; ${flex} gap: 18px; width: 460px; box-sizing: border-box; padding: 14px 18px 14px 14px; border-radius: 24px; background: ${D}; color: ${F}"><span class="wide" style="position: relative; overflow: hidden; width: 160px; height: 90px; border-radius: 14px; flex-shrink: 0; background: ${tint(p.next.name)}"><img src="${jfImage(p.next.id, 'Primary', 180)}" alt=""></span><span style="min-width: 0; flex-grow: 1; display: flex; flex-direction: column; gap: 4px">${t('Next episode in ' + p.seconds, 13, 600, '#C9CBD6')}${cut([p.next.code, p.next.name].filter(Boolean).join(' '), 16, 700, F)}<span style="${flex} gap: 8px; margin-top: 6px">${B('Play now', `height: 36px; padding: 0 16px; border-radius: 10px; background: ${F}; color: #0B0B10; font-size: 14px; font-weight: 700; white-space: nowrap`, { f: accept })}${B(p.credits ? 'Watch credits' : 'Cancel', `height: 36px; padding: 0 16px; border-radius: 10px; background: ${G}; color: ${F}; font-size: 14px; font-weight: 600; white-space: nowrap`, { f: () => { P.stay = true; } })}</span></span></div>`;
}
function view() {
  if (!P) return '';
  const up = controls();
  return `<div id="stage" data-keep="stage" style="position: fixed; inset: 0; background: #000"></div><div data-key="over" style="position: fixed; inset: 0; color: ${F}; pointer-events: none">
${P.casting && cast.on ? `<div style="position: absolute; inset: 0; ${flex} justify-content: center; gap: 14px; color: ${F}">${ic('cast', 34)}${t('Playing on ' + cast.name, 24, 700, F)}</div>` : ''}
${P.waiting && !P.error ? `<div role="status" aria-label="Loading" style="position: absolute; left: 50%; top: 50%; margin: -24px 0 0 -24px">${ic('refresh', 48, `color: ${F}; opacity: .85`, 'spin')}</div>` : ''}
${sync.group && P.group === 'Waiting' && !P.waiting ? `<div style="position: absolute; left: 0; right: 0; top: 44%; text-align: center">${t('Waiting for everyone to be ready', 18, 600, F, 'text-shadow: 0 0 6px #000')}</div>` : ''}
${P.error ? `<div role="alert" style="position: absolute; left: 0; right: 0; top: 34%; display: flex; flex-direction: column; align-items: center; gap: 16px; pointer-events: auto">${t(P.error, 18, 600, F)}${primary(ic('refresh', 20), 'Try again', { f: () => (P.item ? load(P.startAt, {}).catch((e) => fail(e.message)) : begin(P.id, 'resume')) })}</div>` : ''}
<div style="pointer-events: auto; ${up ? '' : 'visibility: hidden'}"><div style="position: absolute; left: 32px; top: 28px; ${flex} gap: 12px">${B(ic('back', 22), `width: 48px; height: 48px; border-radius: 50%; background: ${D}; color: ${F}; ${flex} justify-content: center`, { l: 'Back', tip: 'Back', f: () => leavePage() })}</div>${P.item ? card() : ''}</div>
<div style="pointer-events: auto">${P.item ? promptBox() : ''}</div>
${P.panel ? `<div data-key="panel" class="scroll" role="region" aria-label="Player settings" style="pointer-events: auto; position: absolute; top: 0; right: 0; bottom: 0; width: 400px; box-sizing: border-box; padding: 24px; background: var(--bg); color: var(--fg); border-left: 1px solid var(--line); display: flex; flex-direction: column">${panels[P.panel]()}</div>` : ''}</div>`;
}
function attach() {
  const s = el('stage');
  if (s && video.parentNode !== s) { s.append(video, subs); }
  if (P) paint();
}

// ---- the video's own events
const ev = {
  loadedmetadata: () => { if (!hls && P.startAt > 0 && Math.abs(video.currentTime - P.startAt) > 1) video.currentTime = P.startAt; },
  canplay: () => { P.waiting = false; if (sync.group && P.owe != null && P.owe !== false && !video.seeking) sayReady(); draw(); },
  playing: () => { P.waiting = false; P.started = true; if (P.seekTo != null && !video.seeking) P.seekTo = null; if (sync.group && P.lagged) { P.lagged = false; ready(video.currentTime, true); } wake(); draw(); },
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
  if (e.target.closest('#seek') && P.info) { grab = 'seek'; el('seek').setPointerCapture(e.pointerId); P.drag = spot(e) * dur(); peek(P.drag); paint(); } else if (e.target.closest('#vol')) { grab = 'vol'; el('vol').setPointerCapture(e.pointerId); setVol(e); }
};
const setVol = (e) => { const b = el('vol').getBoundingClientRect(); volume((e.clientX - b.left) / b.width); };
const move = (e) => {
  if (!P) return;
  wake(e);
  if (grab === 'seek') { P.drag = spot(e) * dur(); peek(P.drag); paint(); } else if (grab === 'vol') setVol(e); else if (e.target.closest && e.target.closest('#seek')) peek(spot(e) * dur()); else if (el('peek')) el('peek').style.display = 'none';
};
const up = () => { if (!P) return; if (grab === 'seek' && P.drag != null) { const to = P.drag; P.drag = null; seek(to, false); el('peek').style.display = 'none'; } grab = ''; if (document.activeElement && document.activeElement.closest('[data-key="card"],[data-key="panel"]') && !document.activeElement.matches('input')) document.activeElement.blur(); };
let tapped = 0;
const click = (e) => { if (!P || !e.target.closest('#stage') || layers.length) return; if (P.panel) { P.panel = ''; draw(); return; } clearTimeout(tapped); tapped = setTimeout(() => { if (P) { toggle(); wake(); } }, 220); };
const dbl = (e) => { if (P && e.target.closest('#stage')) { clearTimeout(tapped); full(); } };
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
      addEventListener('pointerdown', down); addEventListener('pointermove', move); addEventListener('pointerup', up); addEventListener('click', click); addEventListener('dblclick', dbl); addEventListener('pagehide', gone); document.addEventListener('fullscreenchange', redraw); document.addEventListener('visibilitychange', tabHidden);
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
    P = null;
    timers.forEach(clearInterval); clearTimeout(idle); clearTimeout(gather); clearTimeout(due);
    removeEventListener('pointerdown', down); removeEventListener('pointermove', move); removeEventListener('pointerup', up); removeEventListener('click', click); removeEventListener('dblclick', dbl); removeEventListener('pagehide', gone); document.removeEventListener('fullscreenchange', redraw); document.removeEventListener('visibilitychange', tabHidden);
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
    if (P.panel) { P.panel = { timing: 'subs', find: 'subs', quality: 'options', download: 'options', together: 'options' }[P.panel] || ''; return true; }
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
      ' ': toggle, k: toggle, ArrowLeft: () => skip(-pref.skipBack), ArrowRight: () => skip(pref.skipForward), ArrowUp: () => volume(pref.volume + 0.05), ArrowDown: () => volume(pref.volume - 0.05), m: () => { pref.muted = !pref.muted; sound(); }, f: full,
      c: show(P.panel === 'audio' ? 'audio' : 'subs'), o: show('options'), '<': () => setSpeed(SPEEDS.indexOf(speed) - 1), '>': () => setSpeed(SPEEDS.indexOf(speed) + 1), n: () => nextEpisode(), MediaPlayPause: toggle, Home: () => seek(0), '?': shortcuts,
    }[k.length === 1 ? k.toLowerCase() : k];
    if (!f) return false;
    f(); wake(); draw();
    return true;
  },
};
/** The video element is put back in place after a draw that made a new stage. */
function drawn1() { queueMicrotask(attach); }
