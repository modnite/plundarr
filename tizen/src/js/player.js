// Full-screen Jellyfin player on the TV's own video element, laid out like the Android TV player: the title at the top,
// under the picture the seek bar and one row of buttons without boxes. Subtitles, Audio and Speed open a panel at the left.
// With the controls hidden: OK pauses, Left and Right move through the film with only the bar showing, any other key shows
// the controls. Back hides them first, then stops. Progress goes back to Jellyfin so Resume works everywhere.
import { data, reloadMatches } from './data.js';
import { store } from './store.js';
import { KEY, focus, move } from './nav.js';
import { h, clear, icon, toast, clock, spinner, panel, prow, prose, label, button, seg, askPanel, emptyPage, fit, minutesText } from './ui.js';
import { page } from './details.js';
import { request } from './http.js';
import { language, languageMatches } from './languages.js';
import { supFile, filmReady, supAt, drawSup } from './pgs.js';
import { isFancy, restyle, styledSubs } from './ass.js';

function screenSaver(on) {
  try {
    webapis.appcommon.setScreenSaver(on ? webapis.appcommon.AppCommonScreenSaverState.SCREEN_SAVER_ON : webapis.appcommon.AppCommonScreenSaverState.SCREEN_SAVER_OFF);
  } catch (e) { /* not a Samsung TV */ }
}

// Remembered per video, kept on the TV: the subtitle delay set for each track, which Open Subtitles file each
// download came from, and downloads the viewer deleted as wrong (never downloaded again by themselves).
const SUB_MEMORY = 'plundarr.subtitleMemory';
const subMemory = {
  read() {
    try { const m = JSON.parse(localStorage.getItem(SUB_MEMORY) || 'null'); if (m && typeof m === 'object') return m; } catch (e) { /* reset */ }
    return {};
  },
  get(key) { return this.read()[key]; },
  set(key, value) {
    const m = this.read();
    if (value == null || value === 0) delete m[key]; else m[key] = value;
    try { localStorage.setItem(SUB_MEMORY, JSON.stringify(m)); } catch (e) { /* storage full */ }
  },
  blocked(itemId) { return this.get('blocked:' + itemId) || []; },
};
// Per show, kept on the TV: the audio language and subtitle choice last picked in one of its episodes
// ({ audio: 'eng', sub: 'off' | 'eng:full' | 'eng:sdh' | 'eng:forced' }), so the next episode starts the same way.
const SERIES_TRACKS = 'plundarr.seriesTracks';
const seriesTracks = {
  read() {
    try { const m = JSON.parse(localStorage.getItem(SERIES_TRACKS) || 'null'); if (m && typeof m === 'object') return m; } catch (e) { /* reset */ }
    return {};
  },
  get(seriesId) { return seriesId ? this.read()[seriesId] : null; },
  set(item, key, value) {
    if (!item || item.type !== 'Episode' || !item.seriesId) return;
    const m = this.read();
    m[item.seriesId] = Object.assign({}, m[item.seriesId], { [key]: value });
    try { localStorage.setItem(SERIES_TRACKS, JSON.stringify(m)); } catch (e) { /* storage full */ }
  },
};
const fileOf = (path) => String(path || '').split(/[\\/]/).pop();
const delayKey = (itemId, s) => 'delay:' + itemId + ':' + (s.path ? fileOf(s.path) : '#' + s.index);

// How the TV draws text subtitles; the same choices as the Android app, kept for every video.
const SUB_SIZES = [[36, 'Small'], [48, 'Normal'], [62, 'Large'], [77, 'Huge']], SUB_STYLES = [['white', 'White'], ['yellow', 'Yellow'], ['boxed', 'Boxed']];
function dressSubs() {
  let el = document.getElementById('subcss');
  if (!el) { el = h('style', { id: 'subcss' }); document.head.appendChild(el); }
  const j = store.jellyfin || {}, style = j.subtitleStyle || 'white';
  el.textContent = 'video::cue { font-size: ' + (j.subtitleSize || 48) + 'px;' + (style === 'yellow' ? ' color: #FFE45C;' : style === 'boxed' ? ' background: rgba(0,0,0,.75); text-shadow: none;' : '') + ' }';
}

/** Moves every cue of a WebVTT file by [ms] (later when positive). */
function shiftVtt(text, ms) {
  if (!ms) return text;
  const stamp = /(?:(\d+):)?(\d{2}):(\d{2})\.(\d{3})/g;
  const fmt = (t) => {
    t = Math.max(0, Math.round(t));
    const p2 = (n) => (n < 10 ? '0' : '') + n;
    return p2(Math.floor(t / 3600000)) + ':' + p2(Math.floor(t / 60000) % 60) + ':' + p2(Math.floor(t / 1000) % 60) + '.' + ('00' + (t % 1000)).slice(-3);
  };
  return text.split('\n').map((line) => (line.indexOf('-->') < 0 ? line : line.replace(stamp, (all, hh, mm, ss, ms3) =>
    fmt((Number(hh || 0) * 3600 + Number(mm) * 60 + Number(ss)) * 1000 + Number(ms3) + ms)))).join('\n');
}
const delayLabel = (ms) => (ms > 0 ? '+' : ms < 0 ? '\u2212' : '') + (Math.abs(ms) / 1000).toFixed(1) + ' s';
/** "English 5.1" for "English - DTS-HD MA - 5.1 - Default": the language and the channels say enough. */
function voiceName(text) {
  const parts = String(text).split(' - ').map((x) => x.trim()).filter((x) => x && !/^default$/i.test(x)), at = parts.map((x) => !!language(x)).indexOf(true), sound = /\b(\d\.\d|stereo|mono)\b/i.exec(text);
  // What comes before the language is a name someone gave it, such as "Commentary".
  if (at > 0) return parts.slice(0, at).join(' ');
  return [at === 0 ? parts[0] : (parts[0] || text).replace(/\b(\d\.\d|stereo|mono)\b/i, '').trim(), sound ? sound[0].toLowerCase() : ''].filter(Boolean).join(' ');
}
/** The names as they are, with [more] behind the ones that would look the same. */
const apart = (names, more) => names.map((n, i) => (names.filter((x) => x === n).length > 1 && more(i) ? n + ' \u00b7 ' + more(i) : n));

export function playJellyfin(item, resume) {
  const jf = data.jf;
  if (!jf) { toast('Sign in to Jellyfin in Settings to play here.'); return; }
  const cfg = store.jellyfin;
  const skipBack = cfg.skipBackSec * 1e7, skipFwd = cfg.skipForwardSec * 1e7;

  page('player', (el, close) => {
    const video = h('video', { autoplay: true, playsinline: true });
    const title = h('h2'), sub = h('p'), wall = h('div', { class: 'pclock' });
    const played = h('i', { class: 'played' }), aim = h('i', { class: 'aim' }), knob = h('b');
    const seek = h('div', { class: 'pseek f', tabindex: '-1' }, h('div', { class: 'track' }, played, aim), knob);
    const tLeft = h('span'), tRight = h('span'), tAim = h('div', { class: 'ptime' });
    const stateIcon = h('div', { class: 'pstate' });
    const loading = h('div', { class: 'ploading' }, spinner());
    const btnRow = h('div', { class: 'pbtns', dataset: { group: 'row' } });
    const osd = h('div', { class: 'osd' }, h('div', { class: 'shade' }), h('div', { class: 'phead' }, h('div', { class: 'grow' }, title, sub), wall),
      tAim, seek, h('div', { class: 'ptimes' }, tLeft, tRight), h('div', { class: 'phint', text: 'Left and right to move, OK to play from here' }), btnRow);
    // "Skip intro" and the countdown to the next episode, bottom right while the controls are hidden.
    const promptBox = h('div', { class: 'pprompt' });
    const pics = h('canvas', { class: 'ppics' });
    el.appendChild(video); el.appendChild(pics); el.appendChild(promptBox); el.appendChild(osd); el.appendChild(stateIcon); el.appendChild(loading);

    const press = (b, onClick) => { b.addEventListener('click', () => { onClick(); poke(); }); return b; };
    const ibtn = (name, text, onClick, size, cls) => press(h('div', { class: 'ibtn f' + (cls || ''), tabindex: '-1' }, icon(name, size || 54), label(text)), onClick);
    const setIbtn = (b, name, text, size) => { clear(b); b.appendChild(icon(name, size || 54)); b.appendChild(label(text)); };

    let cur = item, info = null, offset = 0, stopped = false, progressTimer = 0, osdTimer = 0, pendingSeek = null, seekTimer = 0;
    let scrub = null, scrubTimer = 0, scrubHeld = 0, scrubLastKey = 0, speed = 1, nextEp = null;
    const pos = () => (info && info.method === 'Transcode' ? offset : 0) + Math.round((video.currentTime || 0) * 1e7);
    const dur = () => cur.runTimeTicks || Math.round((video.duration || 0) * 1e7);

    const controlsUp = () => osd.classList.contains('show');
    // The subtitles move up while the controls would cover them.
    const liftSubs = () => {
      const up = controlsUp();
      Array.prototype.forEach.call(video.textTracks || [], (t) => {
        if (t.mode !== 'showing' || !t.cues) return;
        Array.prototype.forEach.call(t.cues, (c) => {
          if (c._line === undefined) c._line = [c.snapToLines, c.line];
          try { c.snapToLines = up ? false : c._line[0]; c.line = up ? 58 : c._line[1]; } catch (e) { /* this model can't move them */ }
        });
      });
    };
    const hideOsd = () => {
      osd.classList.remove('show'); osd.classList.remove('press');
      liftSubs();
      clearTimeout(osdTimer);
      if (el.contains(document.activeElement)) document.activeElement.blur();
    };
    // Controls stay while paused or while you're moving around them; otherwise they fade after 5 s.
    const poke = () => {
      clearTimeout(osdTimer);
      if (!video.paused) osdTimer = setTimeout(() => { if (document.querySelector('.layer')) poke(); else hideOsd(); }, 5000);
    };
    const showOsd = (focusEl) => {
      const was = controlsUp() && !osd.classList.contains('press');
      osd.classList.remove('press');
      osd.classList.add('show');
      liftSubs();
      paint();
      if (focusEl) focus(focusEl);
      else if (!was || !el.contains(document.activeElement)) focus(playBtn);
      poke();
    };
    const timeOfDay = (ms) => new Date(ms).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
    const paint = () => {
      const p = scrub != null ? scrub : pendingSeek != null ? pendingSeek : pos();
      const d = dur();
      const pct = (t) => (d ? Math.max(0, Math.min(100, (t / d) * 100)) : 0) + '%';
      played.style.width = pct(pos());
      aim.style.width = scrub != null ? pct(scrub) : '0';
      knob.style.left = pct(p);
      const left = Math.max(0, d - p);
      tLeft.textContent = clock(p);
      tRight.textContent = d ? (left < 6e8 ? 'Under a minute left' : minutesText(left) + ' left') : '';
      tAim.textContent = clock(p);
      tAim.style.left = Math.max(180, Math.min(1740, 96 + 1728 * (d ? p / d : 0))) + 'px';
      wall.textContent = timeOfDay(Date.now());
      const ends = d ? 'Ends at ' + timeOfDay(Date.now() + left / 1e4 / (speed || 1)) : '', ep = cur.type === 'Episode';
      const line = [ep && cur.episode != null ? 'Season ' + cur.season + ', episode ' + cur.episode : '', ep ? cur.name : '', ends].filter(Boolean).join(' \u00b7 ');
      if (sub.textContent !== line) sub.textContent = line;
    };
    const paintHead = () => {
      osd.classList.toggle('ep', cur.type === 'Episode');
      title.textContent = cur.seriesName || cur.name;
      fit(title, 0.6);
      paint(); paintButtons();
    };
    const paintButtons = () => {
      skipBtn.style.display = cur.type === 'Episode' ? '' : 'none';
      setLabelOf(skipBtn, autoSkip ? 'Auto skip on' : 'Auto skip off');
      setLabelOf(speedBtn, speed === 1 ? 'Speed' : 'Speed ' + speed + '\u00d7');
    };
    const setLabelOf = (b, text) => { const l = b.querySelector('.label'); l.textContent = text; l.dataset.t = text; };

    // Off picked in the player: the rest of this film stays fully off; later episodes still get the
    // forced ("foreign parts only") track, like the phone.
    let subsOff = false;
    dressSubs();
    const searched = {};
    // A text subtitle goes to the video as a local blob: a <track> from another server needs CORS on the
    // video element, which not every TV model handles.
    // The file as it came, per track index, so a new delay can be applied without fetching it again.
    let rawSubs = {}, rawAss = {};
    const trackDelay = (s) => subMemory.get(delayKey(cur.id, s)) || 0;
    const putTrack = (s, text) => {
      Array.prototype.forEach.call(video.querySelectorAll('track'), (t) => { if (t._index === s.index) t.remove(); });
      const tr = h('track', { kind: 'subtitles', label: s.label, src: URL.createObjectURL(new Blob([shiftVtt(text, trackDelay(s))], { type: 'text/vtt' })) });
      tr._index = s.index;
      video.appendChild(tr);
      tr.addEventListener('load', applySubs);
      applySubs();
    };
    const attachSub = (s, p) => request('GET', s.url, { timeout: 20000 }).then((r) => {
      if (r.status !== 200 || info !== p) return;
      rawSubs[s.index] = r.text;
      putTrack(s, r.text);
    }, () => null);
    // Blu-ray picture subtitles are drawn over the video, so they need no other stream. Only the next minute of the chosen
    // one is fetched, once the film plays.
    let sups = {};
    const paintPics = () => {
      const p = info, s = p && p.subtitles.filter((x) => x.index === p.subtitleIndex)[0];
      let sup = null, t = 0;
      if (s && s.sup) {
        const f = sups[s.index] || (sups[s.index] = supFile((range) => request('GET', s.sup, { timeout: 600000, binary: true, headers: { Range: range } }), dur() / 1e7));
        t = pos() / 1e7 - trackDelay(s) / 1000;
        sup = f.at(t, filmReady(video), () => { if (info === p) toast("Couldn't load those subtitles."); });
      }
      drawSup(pics, video, sup, sup ? supAt(sup, t) : -1, controlsUp() ? 420 : 0);
    };
    // Anime subtitles with signs and moving text: drawn by libass over the video, in place of the plain lines once it is ready.
    let fancy = null, fancyFor = '', noFancy = false;
    const dropFancy = () => { if (fancy) fancy.close(); fancy = null; fancyFor = ''; };
    const dressFancy = () => {
      const p = info, s = p && p.subtitles.filter((x) => x.index === p.subtitleIndex)[0], j = store.jellyfin || {};
      if (!s || !s.ass || noFancy) { dropFancy(); return; }
      const by = (j.subtitleSize || 48) / 48, yellow = j.subtitleStyle === 'yellow', key = [s.ass, by, yellow].join();
      if (key === fancyFor) return;
      dropFancy();
      fancyFor = key;
      const mine = () => fancyFor === key && info === p && !stopped, text = rawAss[s.ass];
      const draw = (raw) => {
        rawAss[s.ass] = raw;
        if (mine() && isFancy(raw)) fancy = styledSubs(video, restyle(raw, by, yellow), p.fonts, applySubs, () => { noFancy = true; dropFancy(); applySubs(); });
      };
      if (text != null) draw(text);
      else request('GET', s.ass, { timeout: 60000 }).then((r) => { if (r.status === 200) draw(r.text); }, () => null);
    };
    const paintFancy = () => {
      if (!fancy) return;
      const s = info.subtitles.filter((x) => x.index === info.subtitleIndex)[0];
      fancy.at((info.method === 'Transcode' ? offset : 0) / 1e7 - (s ? trackDelay(s) : 0) / 1000);
      fancy.lift(controlsUp() ? 420 : 0);
    };
    const picTimer = setInterval(() => { paintPics(); paintFancy(); }, 100);
    const attachAll = (p) => {
      sups = {};
      Array.prototype.slice.call(video.querySelectorAll('track')).forEach((t) => t.remove());
      rawSubs = {}; rawAss = {};
      dropFancy();
      p.subtitles.forEach((s) => { if (s.url) attachSub(s, p); });
    };

    const load = (startTicks, opts) => {
      loading.style.display = '';
      opts = opts || {};
      if (opts.subtitleIndex == null && subsOff) opts = Object.assign({ subsOff: true }, opts);
      // A fresh start of an episode: the tracks picked for this show before.
      if (opts.audioIndex == null && opts.subtitleIndex == null && cur.type === 'Episode') {
        const remembered = seriesTracks.get(cur.seriesId);
        if (remembered) opts = Object.assign({ series: remembered }, opts);
      }
      return jf.playbackInfo(cur.id, Object.assign({ startTicks, mediaSourceId: segmentsFor === cur.id && info ? info.mediaSourceId : null }, opts)).then((p) => {
        info = p;
        offset = p.transcodeOffsetTicks;
        paintHead();
        refreshNext();
        attachAll(p);
        if (p.autoSearch && !searched[cur.id]) { searched[cur.id] = true; findOnline(p, cur); }
        video.src = p.url;
        const seekTo = p.method === 'Transcode' ? 0 : startTicks / 1e7;
        const onMeta = () => {
          video.removeEventListener('loadedmetadata', onMeta);
          if (seekTo > 0) video.currentTime = seekTo;
          applySubs();
          video.playbackRate = speed;
          video.play().catch(() => null);
        };
        video.addEventListener('loadedmetadata', onMeta);
        jf.report('start', info, cur.id, startTicks, false);
        advancing = false;
        if (segmentsFor !== cur.id) loadSegments();
      }, (e) => fail(e.status ? e.message : "Jellyfin didn't answer. Check that the TV is online, then try again.", () => load(startTicks, opts)));
    };

    /**
     * Nothing on and none in the file: ask the server's subtitle providers (Open Subtitles), quietly. Only a
     * file matched to this video (by hash or the same release) is downloaded, since others drift out of sync.
     * 'full': a full subtitle, else a matched forced one. 'forced': only a forced one, in the spoken language.
     */
    const findOnline = (p, forItem) => {
      if (!p.searchLanguage) return;
      jf.searchSubtitles(forItem.id, p.searchLanguage, p.fileName).then((all) => {
        if (info !== p) return;
        const blocked = subMemory.blocked(forItem.id);
        const results = all.filter((r) => blocked.indexOf(r.id) < 0);
        const isForced = (r) => r.forced || /forced|foreign/i.test(r.name);
        let pick = null, forced = false;
        if (p.autoSearch === 'full') pick = results.filter((r) => r.goodMatch && !r.forced && !r.hearingImpaired)[0];
        if (!pick) { pick = results.filter((r) => r.goodMatch && isForced(r))[0]; forced = !!pick; }
        if (pick) return fetchOnline(p, forItem, pick, forced);
      }).catch(() => null);
    };
    const fetchOnline = (p, forItem, r, forced) => {
      const before = {};
      p.subtitles.forEach((s) => { before[s.path || '#' + s.index] = true; });
      return jf.downloadSubtitle(forItem.id, r.id).then(() => {
        // Jellyfin saves the file next to the video, then rescans the item: wait for the new track.
        let tries = 0;
        const poll = () => {
          if (info !== p || stopped) return;
          jf.subtitleTracks(forItem.id, p.mediaSourceId).then((now) => {
            if (info !== p) return;
            const fresh = now.filter((s) => s.url && !before[s.path || '#' + s.index]);
            if (!fresh.length) { if (++tries < 20) setTimeout(poll, 1500); return; }
            const want = forced ? null : language(store.jellyfin.subtitleLanguage);
            const t = (want && fresh.filter((s) => languageMatches(want, s.language))[0]) || fresh[0];
            if (t.path) subMemory.set('dl:' + forItem.id + ':' + t.path, r.id);
            p.subtitles = now;
            p.subtitleIndex = t.index;
            attachAll(p);
            toast(forced ? 'Subtitles for the foreign-language parts turned on' : (want ? want.name : 'New') + ' subtitles downloaded and turned on');
          }, () => { if (++tries < 20) setTimeout(poll, 1500); });
        };
        setTimeout(poll, 1500);
      });
    };

    const applySubs = () => {
      paintButtons();
      dressFancy();
      Array.prototype.forEach.call(video.querySelectorAll('track'), (t) => {
        if (t.track) t.track.mode = info && t._index === info.subtitleIndex && !(fancy && fancy.ready) ? 'showing' : 'disabled';
      });
      liftSubs();
    };

    const seekTicks = (target) => {
      target = Math.max(0, Math.min(dur() ? dur() - 1e7 : target, target));
      // Skipping past the end stops where the countdown to the next episode begins, so it can still be cancelled.
      if (nextEp && !stayHere && !(autoSkip && cur.type === 'Episode') && dur() > 60e7) target = Math.min(target, Math.max(dur() - 5.5e7, Math.min(target, pos())));
      if (info.method === 'Transcode') {
        // A transcode only knows what it has made so far: start a new one at the target.
        jf.report('stop', info, cur.id, pos(), false);
        load(target, { audioIndex: info.audioIndex, subtitleIndex: info.subtitleIndex });
      } else {
        video.currentTime = target / 1e7;
      }
    };

    // Skips gather up while you keep pressing, then one seek runs.
    const skip = (delta) => {
      if (!info) return;
      pendingSeek = Math.max(0, (pendingSeek != null ? pendingSeek : pos()) + delta);
      paint(); if (controlsUp()) poke();
      clearTimeout(seekTimer);
      seekTimer = setTimeout(() => { const t = pendingSeek; pendingSeek = null; seekTicks(t); }, 700);
    };

    const toggle = () => {
      if (video.paused) video.play().catch(() => null); else video.pause();
    };

    const flash = (name) => {
      clear(stateIcon).appendChild(icon(name));
      stateIcon.classList.remove('show'); void stateIcon.offsetWidth; stateIcon.classList.add('show');
    };

    /** Nothing plays: why, and trying again. */
    const fail = (text, again) => {
      if (stopped) return;
      Array.prototype.slice.call(document.querySelectorAll('.layer')).reverse().forEach((l) => { if (l._back) l._back(); });
      loading.style.display = 'none'; showPrompt(null);
      const box = h('div', { class: 'perr' }, emptyPage(/ already watching as /.test(text) ? 'full' : 'wontplay', "This won't play right now", text, [button('Try again', () => { box.remove(); el.classList.remove('failed'); hideOsd(); again(); }, { icon: 'restart', w: 360, autofocus: true }), button('Back', () => finish(), { icon: 'back', w: 280 })]));
      el.classList.add('failed'); el.appendChild(box);
      focus(box.querySelector('.f'));
    };
    const finish = (at) => {
      if (stopped) return;
      stopped = true;
      clearInterval(progressTimer);
      clearInterval(promptTimer);
      clearInterval(picTimer);
      dropFancy();
      // The list is reloaded once Jellyfin has the new position, so "Continue watching" is right straight away.
      const saved = info ? jf.report('stop', info, cur.id, typeof at === 'number' ? at : pos(), false) : null;
      try { video.pause(); video.removeAttribute('src'); video.load(); } catch (e) { /* gone */ }
      screenSaver(true);
      Promise.resolve(saved).then(reloadMatches, reloadMatches);
      close();
    };

    // Picking a track that needs a new stream restarts it at the same spot.
    const choose = (opts) => {
      const at = pos();
      jf.report('stop', info, cur.id, at, false);
      load(at, Object.assign({ audioIndex: info.audioIndex, subtitleIndex: info.subtitleIndex }, opts));
    };
    /** A panel over the film; closing it leaves the remote on the button it came from. */
    const openPanel = (titleText, from, build) => panel(titleText, build, { player: true, onClose: () => { if (!stopped) showOsd(from); } });
    const subtitleRows = (body, p) => {
      const playing = cur;
      // A DVD subtitle is part of the video Jellyfin sends, so leaving it needs a new stream.
      const track = info.subtitles.filter((s) => s.index === info.subtitleIndex)[0];
      const burned = !!track && !track.sup && (track.picture || !track.url);
      const rows = [prow('Off', () => {
        subsOff = true;
        seriesTracks.set(playing, 'sub', 'off');
        if (burned) choose({ subtitleIndex: -1 }); else { info.subtitleIndex = -1; applySubs(); }
        p.close();
      }, { tick: !track, autofocus: !track })];
      const names = apart(info.subtitles.map((s) => s.name), (i) => info.subtitles[i].tag);
      info.subtitles.forEach((s, i) => rows.push(prow(names[i], () => {
        p.close();
        if (s.index === info.subtitleIndex) return;
        subsOff = false;
        const lang = language(s.language);
        if (lang) seriesTracks.set(playing, 'sub', lang.code + ':' + (s.kind || 'full'));
        if (s.sup ? !burned : s.url && !s.picture && !burned && info.method !== 'Transcode') { info.subtitleIndex = s.index; applySubs(); } else choose({ subtitleIndex: s.index });
      }, { value: s === track ? 'On now' : null, tick: s === track, autofocus: s === track })));
      if (rows.length === 1) body.appendChild(prose('This video has no subtitles.'));
      rows.push(prow('Find more online', () => { p.close(); onlinePanel(track); }, { go: true }));
      // Timing for a text track the TV draws itself; it's remembered for this video's file.
      if (track && (track.sup || track.url && !track.picture && rawSubs[track.index] != null)) {
        rows.push(prow('Timing and size', () => { p.close(); timingPanel(track); }, { value: trackDelay(track) ? delayLabel(trackDelay(track)) : '', go: true }));
      }
      return rows;
    };
    const audioRows = (body, p) => {
      if (!info.audio.length) body.appendChild(prose('This video has one audio track.'));
      const names = apart(info.audio.map((a) => voiceName(a.label)), (i) => info.audio[i].label.split(' - ').filter((x) => !/^default$/i.test(x)).slice(1, 2).join(''));
      return info.audio.map((a, i) => prow(names[i], () => {
        p.close();
        const lang = language(a.language);
        if (lang) seriesTracks.set(cur, 'audio', lang.code);
        if (a.index !== info.audioIndex) choose({ audioIndex: a.index });
      }, { value: a.index === info.audioIndex ? 'On now' : null, tick: a.index === info.audioIndex, autofocus: a.index === info.audioIndex }));
    };
    const listPanel = (name, from, rowsOf) => {
      if (!info) return;
      openPanel(name, from, (body, p) => { if (info) rowsOf(body, p).forEach((x) => body.appendChild(x)); });
    };
    // What the server's subtitle downloader has for this video, to pick from.
    const onlinePanel = (track) => {
      const from = info, forItem = cur, want = language(store.jellyfin.subtitleLanguage) || language('eng');
      let state = 'Searching', list = [];
      const look = () => { state = 'Searching'; return jf.searchSubtitles(forItem.id, want.code, from.fileName); };
      openPanel(want.name + ' subtitles online', subBtn, (body, p) => {
        const run = () => look().then((l) => { list = l.slice(0, 8); state = l.length ? '' : 'No ' + want.name + ' subtitles found for this video.'; }, (e) => {
          state = e && e.status === 403 ? "This Jellyfin user can't download subtitles. An admin can allow it in Dashboard > Users > your user > Allow subtitle management." : (e && e.message) || "Couldn't search for subtitles.";
        }).then(() => { if (info === from && !stopped) p.draw(); });
        if (!p.asked) { p.asked = true; run(); }
        if (state) {
          body.appendChild(prose(state));
          if (state !== 'Searching') body.appendChild(prow('Search again', () => { run(); p.draw(); }, { icon: 'restart', autofocus: true }));
        }
        else list.forEach((r, i) => body.appendChild(prow([r.hash ? 'Matches the file' : r.release ? 'Same release' : r.name, r.forced ? 'foreign parts only' : r.hearingImpaired ? 'SDH' : ''].filter(Boolean).join(', '), () => {
          p.close();
          toast('Downloading subtitles');
          subsOff = false;
          fetchOnline(from, forItem, r, false).catch((e) => toast(e && e.status === 403 ? "This Jellyfin user can't download subtitles." : "Couldn't download it: " + ((e && e.message) || 'error')));
        }, { sub: r.downloads ? Number(r.downloads).toLocaleString('en-US') + ' downloads' : null, autofocus: !i })));
        // A downloaded file that turned out wrong (other cut, out of sync) can be removed from the server.
        if (track && track.external) body.appendChild(prow('Delete this subtitle file', () => { p.close(); deleteSub(track); }, { icon: 'bin' }));
      });
    };
    const timingPanel = (s) => {
      const from = info;
      openPanel('Subtitle timing and size', subBtn, (body, p) => {
        const nudge = (d) => {
          if (info !== from) return;
          subMemory.set(delayKey(cur.id, s), d == null ? 0 : Math.max(-60000, Math.min(60000, trackDelay(s) + d)));
          if (rawSubs[s.index] != null) putTrack(s, rawSubs[s.index]);
          p.draw();
        };
        // Held down, the steps grow, so a file that is far off gets there quickly. OK goes back to nothing.
        body.appendChild(prow('Timing', () => nudge(null), { value: delayLabel(trackDelay(s)), step: (d) => { const t = Date.now(); p.held = t - (p.lastAt || 0) < 300 ? (p.held || 0) + 1 : 0; p.lastAt = t; nudge(d * (p.held > 8 ? 1000 : 100)); }, autofocus: true }));
        body.appendChild(prose('Later if the words come before the voices.'));
        const put = (key, v) => { store.setJellyfin(Object.assign({}, store.jellyfin, { [key]: v })); dressSubs(); applySubs(); p.draw(); };
        body.appendChild(seg(SUB_SIZES, SUB_SIZES.filter((x) => x[0] === store.jellyfin.subtitleSize).length ? store.jellyfin.subtitleSize : 48, (v) => put('subtitleSize', v), 'plain'));
        body.appendChild(seg(SUB_STYLES, store.jellyfin.subtitleStyle || 'white', (v) => put('subtitleStyle', v), 'plain'));
      });
    };
    const deleteSub = (s) => {
      const p = info, forItem = cur;
      askPanel('Delete this subtitle file?', { text: 'It is removed from the server, for every app. Use this for a download that is out of sync or for another cut.', yes: 'Delete', icon: 'bin', no: 'Keep it', safe: true, go: () => {
        jf.deleteSubtitle(forItem.id, s.index).then(() => {
          // A download the viewer threw away is never picked again automatically.
          const dlKey = 'dl:' + forItem.id + ':' + s.path;
          const remoteId = s.path && subMemory.get(dlKey);
          if (remoteId) {
            const blocked = subMemory.blocked(forItem.id);
            if (blocked.indexOf(remoteId) < 0) blocked.push(remoteId);
            subMemory.set('blocked:' + forItem.id, blocked);
            subMemory.set(dlKey, null);
          }
          subMemory.set(delayKey(forItem.id, s), null);
          toast('Subtitle file removed from the server');
          if (info !== p) return;
          return jf.subtitleTracks(forItem.id, p.mediaSourceId).catch(() => p.subtitles).then((now) => {
            if (info !== p) return;
            now = now.filter((x) => x.index !== s.index);
            p.subtitles = now;
            if (p.subtitleIndex === s.index) {
              // Turn on the next best track in the same language, if there is one.
              const want = language(store.jellyfin.subtitleLanguage);
              const next = now.filter((x) => x.url && !x.picture && want && languageMatches(want, x.language))
                .sort((a, b) => (/forced|foreign|signs/i.test(a.label) - /forced|foreign|signs/i.test(b.label))
                  || (/sdh|deaf|hearing/i.test(a.label) - /sdh|deaf|hearing/i.test(b.label)) || (b.index - a.index))[0];
              p.subtitleIndex = next ? next.index : -1;
            }
            attachAll(p);
          });
        }, (e) => toast(e && e.status === 403 ? 'Only a Jellyfin admin can remove subtitle files.' : "Couldn't remove it: " + ((e && e.message) || 'error')));
      } });
    };
    const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2];
    const speedPanel = () => openPanel('Speed', speedBtn, (body, p) => {
      SPEEDS.forEach((x) => body.appendChild(prow(x === 1 ? 'Normal' : x + '\u00d7', () => {
        p.close();
        speed = x; video.playbackRate = speed;
        paintButtons(); paint();
      }, { tick: x === speed, autofocus: x === speed })));
    });
    // [finished]: only the credits were left, so the episode counts as watched wherever they began.
    const playNext = (finished) => {
      if (!nextEp || advancing || !info) return;
      advancing = true; showPrompt(null);
      jf.report('stop', info, cur.id, finished === true ? dur() : pos(), false);
      cur = nextEp; info = null; nextEp = null;
      load(0);
    };
    const refreshNext = () => {
      nextEp = null; nextKnown = false; if (document.activeElement === nextBtn) focus(playBtn); nextBtn.style.display = 'none';
      if (cur.type !== 'Episode') return;
      const forItem = cur;
      jf.episodeAfter(cur).then((n) => { if (cur !== forItem) return; nextKnown = true; if (n) { nextEp = n; nextBtn.style.display = ''; } }, () => null);
    };

    // ---- Skip intro, recap and credits; the 5-second countdown to the next episode ----
    let segments = [], segmentsFor = null, prompt = null, choice = 0, left = 5000, stayHere = false, advancing = false, promptTimer = 0;
    let lastAt = -1, stalled = 0, aside = 0;   // ms without movement at the very end; ms the controls have covered the countdown
    const TAIL = 15e7, TICK = 250;   // credits ending within 15 s of the end have nothing after them
    // Auto skip: no buttons and no countdown. Each part is skipped once, so rewinding into it lets you watch it.
    let autoSkip = cfg.autoSkip, autoSkipped = {}, nextKnown = false;
    const toggleAutoSkip = () => {
      autoSkip = !autoSkip;
      if (autoSkip) { autoSkipped = {}; stayHere = false; }
      store.setJellyfin(Object.assign({}, store.jellyfin, { autoSkip }));
      paintHead();
    };
    const loadSegments = () => {
      segmentsFor = cur.id; autoSkipped = {};
      segments = []; stalled = 0; aside = 0; left = 5000; stayHere = false; showPrompt(null);
      const id = cur.id;
      jf.segments(id).then((s) => { if (cur.id === id) segments = s; }, () => null);
    };
    const acceptPrompt = () => {
      const p = prompt;
      if (!p || !info) return;
      showPrompt(null);
      if (p.next) { playNext(true); return; }
      if (p.to != null) { seekTicks(p.to); return; }
      finish(dur());
    };
    const dismissPrompt = () => { stayHere = true; showPrompt(null); };
    const pbutton = (text, glyph, on) => h('div', { class: 'btn' + (on ? ' hot' : '') }, glyph ? icon(glyph, 40) : null, label(text));
    // Redrawn only when what it says changes.
    const showPrompt = (p) => {
      const key = p ? [p.label, p.next && p.next.id, p.seconds, p.next && choice].join('|') : '';
      if (!p || !prompt || !!p.next !== !!prompt.next) choice = p && prompt ? choice : 0;
      prompt = p;
      if (promptBox._key === key) return;
      promptBox._key = key;
      clear(promptBox);
      promptBox.classList.toggle('show', !!p);
      if (!p) return;
      if (!p.next) { promptBox.appendChild(h('div', { class: 'pskip' }, pbutton(p.label, 'fwd', true))); return; }
      const name = h('h2', { text: [p.next.episode, p.next.name].filter((x) => x != null && x !== '').join('. ') });
      promptBox.appendChild(h('div', { class: 'pnext' }, h('div', { class: 'pncard' }, h('div', { class: 'pnpic', style: 'background-image:url("' + jf.imageUrl(p.next.id, 680) + '")' }),
        h('p', { text: 'Next episode in ' + p.seconds }), name,
        h('div', { class: 'buttons' }, pbutton('Play now', 'play', choice === 0), pbutton(p.inCredits ? 'Watch credits' : 'Cancel', null, choice === 1)))));
      fit(name, 0.6);
    };
    const tickPrompt = () => {
      const busy = pendingSeek != null || scrub != null || document.querySelector('.layer');
      if (stopped || !info || advancing || busy || !video.duration) { stalled = 0; showPrompt(null); return; }
      const at = pos(), d = dur();
      // Some files stop a fraction of a second before their stated end, and 'ended' then never comes.
      const stuck = d > 60e7 && !video.paused && !video.ended && d - at < 1.5e7 && at === lastAt;
      stalled = stuck ? stalled + TICK : 0;
      lastAt = at;
      if (stalled >= 2000) { stalled = 0; showPrompt(null); atEnd(); return; }
      const credits = segments.filter((s) => s.kind === 'credits' && s.end >= d - TAIL && s.start > d / 2).pop();
      const ending = nextEp && d > 60e7 && at >= Math.min(credits ? credits.start : Infinity, d - 5e7);
      if (!ending) aside = 0;
      const moving = stuck || (!video.paused && !video.seeking && video.readyState > 2);
      if (autoSkip && cur.type === 'Episode') {   // films keep the button
        if (ending) {
          // Without marked credits the episode plays to its real end, and atEnd moves on.
          showPrompt(null);
          if (!stayHere && moving && credits && at >= credits.start) playNext(true);
          return;
        }
        const part = segments.filter((x) => at >= x.start && at < x.end - 1e7)[0];
        const last = part && part.kind === 'credits' && part.end >= d - TAIL;
        // Final credits close the player, so first be sure that no episode follows.
        if (part && moving && !autoSkipped[part.start] && (!last || nextKnown)) {
          autoSkipped[part.start] = true;
          showPrompt(null);
          if (last) { finish(d); return; }
          toast('Skipped ' + part.kind);
          seekTicks(part.end);
          return;
        }
      }
      // With the controls up the offer steps aside and its countdown waits. Controls left over from a skip make way
      // for the countdown once; called up again, they stay.
      if (controlsUp()) {
        if (ending && !stayHere && !video.paused && aside < 750 && (aside += TICK) >= 750) hideOsd();
        else { showPrompt(null); return; }
      }
      if (nextEp && d > 60e7) {
        if (ending) {
          if (stayHere) { showPrompt(null); return; }
          if (moving) left -= TICK;
          if (left <= 0) { playNext(true); return; }
          showPrompt({ next: nextEp, seconds: Math.ceil(left / 1000), inCredits: d - at > 7e7 });
          return;
        }
        left = 5000; stayHere = false;
      }
      const s = segments.filter((x) => at >= x.start && at < x.end - 1e7)[0];
      showPrompt(s ? { label: 'Skip ' + s.kind, to: s.kind === 'credits' && s.end >= d - TAIL ? null : s.end } : null);
    };
    promptTimer = setInterval(tickPrompt, TICK);

    const sb = Math.round(skipBack / 1e7), sf = Math.round(skipFwd / 1e7);
    const playBtn = ibtn('pause', 'Pause', () => toggle(), 68, ' play');
    const backBtn = ibtn('restart', 'Back ' + sb, () => skip(-skipBack), 56);
    const fwdBtn = ibtn('fwd', 'Forward ' + sf, () => skip(skipFwd), 56);
    const subBtn = ibtn('cc', 'Subtitles', () => listPanel('Subtitles', subBtn, subtitleRows));
    const audBtn = ibtn('vol', 'Audio', () => listPanel('Audio', audBtn, audioRows));
    const speedBtn = ibtn('speed', 'Speed', speedPanel);
    const skipBtn = ibtn('fwd', 'Auto skip on', () => toggleAutoSkip());
    const nextBtn = ibtn('nxt', 'Next', () => playNext());
    nextBtn.style.display = 'none';
    [h('div', { class: 'pgroup' }, subBtn, audBtn, skipBtn), h('div', { class: 'pmid' }, backBtn, playBtn, fwdBtn), h('div', { class: 'pgroup r' }, speedBtn, nextBtn)].forEach((b) => btnRow.appendChild(b));
    paintHead();
    playBtn.dataset.autofocus = '1';
    const syncPlayBtn = () => setIbtn(playBtn, video.paused ? 'play' : 'pause', video.paused ? 'Play' : 'Pause', 68);

    // Seek bar: Left/Right move a target (10 s steps, bigger while you keep pressing); OK or a short pause jumps.
    const scrubBy = (dir) => {
      const d = dur();
      if (!d || !info) return;
      const now = Date.now();
      scrubHeld = now - scrubLastKey < 350 ? scrubHeld + 1 : 0;
      scrubLastKey = now;
      const step = scrubHeld > 30 ? 120e7 : scrubHeld > 12 ? 60e7 : scrubHeld > 4 ? 30e7 : 10e7;
      scrub = Math.max(0, Math.min(d, (scrub != null ? scrub : pos()) + dir * step));
      paint(); poke();
      clearTimeout(scrubTimer);
      scrubTimer = setTimeout(commitScrub, 900);
    };
    const commitScrub = () => {
      clearTimeout(scrubTimer);
      if (scrub == null) return false;
      const t = scrub; scrub = null;
      seekTicks(t); paint();
      if (osd.classList.contains('press')) hideOsd();
      return true;
    };
    seek.addEventListener('blur', () => { commitScrub(); });
    seek.addEventListener('click', () => { if (!commitScrub()) toggle(); poke(); });

    video.addEventListener('playing', () => { loading.style.display = 'none'; screenSaver(false); syncPlayBtn(); poke(); });
    video.addEventListener('play', syncPlayBtn);
    video.addEventListener('waiting', () => { loading.style.display = ''; });
    video.addEventListener('pause', () => { syncPlayBtn(); if (!stopped && !document.querySelector('.layer')) showOsd(el.contains(document.activeElement) ? document.activeElement : null); if (info) jf.report('progress', info, cur.id, pos(), true); });
    video.addEventListener('timeupdate', () => { if (pendingSeek == null && controlsUp()) paint(); });
    video.addEventListener('error', () => {
      // Direct play failed (a codec the TV can't open): ask Jellyfin for a transcode once.
      if (info && info.method !== 'Transcode') { const at = pos(); load(at, { forceTranscode: true }); return; }
      const at = pos();
      fail("The TV can't open this video. Trying again asks Jellyfin for it once more.", () => load(at));
    });
    const atEnd = () => {
      if (advancing || stopped || !info) return;   // the next episode is already on its way
      if (cur.type !== 'Episode' || stayHere) { finish(dur()); return; }
      advancing = true;
      jf.report('stop', info, cur.id, dur(), false);
      jf.episodeAfter(cur).then((next) => {
        if (!next || stopped) { finish(dur()); return; }
        cur = next; info = null;
        load(0);
      }, () => finish());
    };
    video.addEventListener('ended', atEnd);
    progressTimer = setInterval(() => { if (info && !video.paused) jf.report('progress', info, cur.id, pos(), false); }, 10000);

    el._back = () => { if (prompt && prompt.next && !controlsUp()) dismissPrompt(); else if (el.classList.contains('failed')) finish(); else if (controlsUp()) { if (osd.classList.contains('press')) { clearTimeout(scrubTimer); scrub = null; } else commitScrub(); hideOsd(); } else finish(); };
    el._keys = (e) => {
      const k = e.keyCode;
      if (el.classList.contains('failed')) return false;
      // Media keys work the same whether or not the controls are showing.
      if (k === KEY.PLAY_PAUSE) { const was = video.paused; toggle(); if (!controlsUp()) flash(was ? 'play' : 'pause'); return true; }
      if (k === KEY.PLAY) { video.play(); if (!controlsUp()) flash('play'); return true; }
      if (k === KEY.PAUSE) { video.pause(); return true; }
      if (k === KEY.RW) { skip(-skipBack); return true; }
      if (k === KEY.FF) { skip(skipFwd); return true; }
      if (k === KEY.STOP) { finish(); return true; }
      if (k === KEY.NEXT) { playNext(); return true; }
      if (!controlsUp()) {
        if (prompt) {
          if (k === KEY.ENTER) { if (prompt.next && choice === 1) dismissPrompt(); else acceptPrompt(); return true; }
          if (prompt.next && (k === KEY.LEFT || k === KEY.RIGHT)) { choice = k === KEY.RIGHT ? 1 : 0; showPrompt(prompt); return true; }
        }
        if (k === KEY.ENTER) { const was = video.paused; toggle(); flash(was ? 'play' : 'pause'); showOsd(); return true; }
        // Left/Right bring up the seek bar and start moving along it.
        if (k === KEY.LEFT || k === KEY.RIGHT) { showOsd(seek); osd.classList.add('press'); liftSubs(); scrubBy(k === KEY.LEFT ? -1 : 1); return true; }
        if (k === KEY.UP) { showOsd(seek); return true; }
        if (k === KEY.DOWN) { showOsd(); return true; }
        return false;
      }
      // Only the bar is up: Up and Down bring the rest of the controls.
      if (osd.classList.contains('press') && (k === KEY.UP || k === KEY.DOWN)) { showOsd(seek); return true; }
      poke();
      if (document.activeElement === seek && (k === KEY.LEFT || k === KEY.RIGHT)) { scrubBy(k === KEY.LEFT ? -1 : 1); return true; }
      if (document.activeElement === seek && k === KEY.UP) return true;
      if (!el.contains(document.activeElement) && (k === KEY.LEFT || k === KEY.RIGHT || k === KEY.UP || k === KEY.DOWN)) { focus(playBtn); return true; }
      return false;   // arrows move between buttons, OK presses the focused one
    };
    paint();
    load(resume ? item.positionTicks : 0);
  });
}
