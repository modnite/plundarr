// Full-screen Jellyfin player on the TV's own video element, laid out like the Android TV player:
// one card at the bottom with the title, a seek bar you can scrub with the remote, and the buttons. Subtitles,
// Audio and Speed show what is set and open a panel on the right. With the controls hidden: OK pauses, Left/Right skip, any other key shows
// them. Back hides the controls first, then stops. Progress goes back to Jellyfin so Resume works everywhere.
import { data, reloadMatches } from './data.js';
import { store } from './store.js';
import { KEY, focus, move } from './nav.js';
import { h, clear, icon, toast, clock, spinner, panel, prow, confirmDialog } from './ui.js';
import { page } from './details.js';
import { request } from './http.js';
import { language, languageMatches } from './languages.js';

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
const delayLabel = (ms) => (ms === 0 ? 'On time' : (Math.abs(ms) / 1000).toFixed(1).replace(/\.0$/, '') + ' s ' + (ms > 0 ? 'later' : 'earlier'));

export function playJellyfin(item, resume) {
  const jf = data.jf;
  if (!jf) { toast('Sign in to Jellyfin in Settings to play here.'); return; }
  const cfg = store.jellyfin;
  const skipBack = cfg.skipBackSec * 1e7, skipFwd = cfg.skipForwardSec * 1e7;

  page('player', (el, close) => {
    const video = h('video', { autoplay: true, playsinline: true });
    const title = h('div', { class: 'ptitle2' });
    const sub = h('div', { class: 'psub' });
    const wall = h('div', { class: 'pclock' });
    const played = h('i', { class: 'played' }), aim = h('i', { class: 'aim' }), knob = h('b');
    const seek = h('div', { class: 'pseek f', tabindex: '-1' }, h('div', { class: 'track' }, played, aim), knob);
    const tLeft = h('span'), tRight = h('span');
    const stateIcon = h('div', { class: 'pstate' });
    const loading = h('div', { class: 'ploading' }, spinner());
    const btnRow = h('div', { class: 'pbtns', dataset: { group: 'row' } });
    const osd = h('div', { class: 'osd' }, h('div', { class: 'pcard' },
      h('div', { class: 'phead' }, title, sub, wall), h('div', { class: 'pline' }, tLeft, seek, tRight), btnRow));
    // "Skip intro" and the countdown to the next episode, bottom right while the controls are hidden.
    const promptBox = h('div', { class: 'pprompt' });
    el.appendChild(video); el.appendChild(promptBox); el.appendChild(osd); el.appendChild(stateIcon); el.appendChild(loading);

    const press = (b, onClick) => { b.addEventListener('click', () => { onClick(); poke(); }); return b; };
    const roundBtn = (content, cls, onClick) => press(h('div', { class: 'pbtn f' + cls, tabindex: '-1' }, content), onClick);
    // A button that also says what is set now ("Subtitles" over "English").
    const setBtn = (name, label, onClick) => press(h('div', { class: 'ppill f', tabindex: '-1' }, icon(name), h('div', null, h('div', { text: label }), h('div', { class: 'tsub' }))), onClick);
    const setNow = (b, text) => { b.querySelector('.tsub').textContent = text; };

    let cur = item, info = null, offset = 0, stopped = false, progressTimer = 0, osdTimer = 0, pendingSeek = null, seekTimer = 0;
    let scrub = null, scrubTimer = 0, scrubHeld = 0, scrubLastKey = 0, speed = 1, nextEp = null;
    const pos = () => (info && info.method === 'Transcode' ? offset : 0) + Math.round((video.currentTime || 0) * 1e7);
    const dur = () => cur.runTimeTicks || Math.round((video.duration || 0) * 1e7);

    const controlsUp = () => osd.classList.contains('show');
    // The subtitles move up while the controls would cover them.
    const liftSubs = () => {
      const up = controlsUp() && !el.classList.contains('quiet');
      Array.prototype.forEach.call(video.textTracks || [], (t) => {
        if (t.mode !== 'showing' || !t.cues) return;
        Array.prototype.forEach.call(t.cues, (c) => {
          if (c._line === undefined) c._line = [c.snapToLines, c.line];
          try { c.snapToLines = up ? false : c._line[0]; c.line = up ? 58 : c._line[1]; } catch (e) { /* this model can't move them */ }
        });
      });
    };
    const hideOsd = () => {
      osd.classList.remove('show');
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
      const was = controlsUp();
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
      tRight.textContent = d ? '\u2212' + clock(left) : '';
      wall.textContent = scrub != null ? 'OK to jump' : timeOfDay(Date.now()) + (d ? ' \u00b7 Ends at ' + timeOfDay(Date.now() + left / 1e4 / (speed || 1)) : '');
      wall.className = 'pclock' + (scrub != null ? ' aiming' : '');
    };
    /** "S02E03 Night Mooring" beside the title. */
    const paintHead = () => {
      const ep = cur.type === 'Episode';
      title.textContent = cur.seriesName || cur.name;
      sub.textContent = [ep ? [cur.label, cur.name].filter(Boolean).join(' ') : cur.year].filter(Boolean).join(' \u00b7 ');
      paintButtons();
    };
    const paintButtons = () => {
      const track = info && info.subtitles.filter((s) => s.index === info.subtitleIndex)[0], voice = info && info.audio.filter((a) => a.index === info.audioIndex)[0];
      setNow(subBtn, track ? track.name : 'Off');
      setNow(audBtn, voice ? voice.label : 'As in the file');
      setNow(speedBtn, speed + '\u00d7');
      setNow(skipBtn, autoSkip ? 'On' : 'Off');
      skipBtn.style.display = cur.type === 'Episode' ? '' : 'none';
    };

    // Off picked in the player: the rest of this film stays fully off; later episodes still get the
    // forced ("foreign parts only") track, like the phone.
    let subsOff = false;
    dressSubs();
    const searched = {};
    // A text subtitle goes to the video as a local blob: a <track> from another server needs CORS on the
    // video element, which not every TV model handles.
    // The file as it came, per track index, so a new delay can be applied without fetching it again.
    let rawSubs = {};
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
    const attachAll = (p) => {
      Array.prototype.slice.call(video.querySelectorAll('track')).forEach((t) => t.remove());
      rawSubs = {};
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
      }, (e) => { toast(e.message); finish(); });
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
      Array.prototype.forEach.call(video.querySelectorAll('track'), (t) => {
        if (t.track) t.track.mode = info && t._index === info.subtitleIndex ? 'showing' : 'disabled';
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

    const finish = (at) => {
      if (stopped) return;
      stopped = true;
      clearInterval(progressTimer);
      clearInterval(promptTimer);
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
    // The controls make way for a panel, so the picture and its subtitles stay in sight; closing it brings them
    // back on the button that opened it.
    const openPanel = (titleText, from, build) => {
      const p = panel(titleText, build, { clear: true, onClose: () => { el.classList.remove('quiet'); if (!stopped) showOsd(from); } });
      el.classList.add('quiet');
      liftSubs();
      return p;
    };
    const subtitleRows = (body, p) => {
      const playing = cur;
      // A picture subtitle is part of the video Jellyfin sends, so leaving it needs a new stream.
      const track = info.subtitles.filter((s) => s.index === info.subtitleIndex)[0];
      const burned = !!track && (track.picture || !track.url);
      const rows = [prow('Off', () => {
        subsOff = true;
        seriesTracks.set(playing, 'sub', 'off');
        if (burned) choose({ subtitleIndex: -1 }); else { info.subtitleIndex = -1; applySubs(); }
        p.close();
      }, { tick: !track, autofocus: !track })];
      info.subtitles.forEach((s) => rows.push(prow(s.name, () => {
        p.close();
        if (s.index === info.subtitleIndex) return;
        subsOff = false;
        const lang = language(s.language);
        if (lang) seriesTracks.set(playing, 'sub', lang.code + ':' + (s.kind || 'full'));
        if (s.url && !s.picture && !burned && info.method !== 'Transcode') { info.subtitleIndex = s.index; applySubs(); } else choose({ subtitleIndex: s.index });
      }, { tag: s.tag, value: s === track ? 'Showing now' : null, tick: s === track, autofocus: s === track })));
      if (rows.length === 1) body.appendChild(h('p', { class: 'pnote', text: 'This video has no subtitles.' }));
      rows.push(prow('Find more online', () => { p.close(); onlinePanel(); }, { icon: 'globe', apart: true }));
      // Timing for a text track the TV draws itself; it's remembered for this video's file.
      if (track && track.url && !track.picture && rawSubs[track.index] != null) {
        rows.push(prow('Timing and size', () => { p.close(); timingPanel(track); }, { icon: 'timing', value: trackDelay(track) ? delayLabel(trackDelay(track)) : '' }));
      }
      // A downloaded file that turned out wrong (other cut, out of sync) can be removed from the server.
      if (track && track.external) rows.push(prow('Delete this subtitle file', () => { p.close(); deleteSub(track); }, { icon: 'trash' }));
      return rows;
    };
    const audioRows = (body, p) => {
      if (!info.audio.length) body.appendChild(h('p', { class: 'pnote', text: 'No audio tracks.' }));
      return info.audio.map((a) => prow(a.label, () => {
        p.close();
        const lang = language(a.language);
        if (lang) seriesTracks.set(cur, 'audio', lang.code);
        if (a.index !== info.audioIndex) choose({ audioIndex: a.index });
      }, { tick: a.index === info.audioIndex, autofocus: a.index === info.audioIndex }));
    };
    const listPanel = (name, from, rowsOf) => {
      if (!info) return;
      openPanel(name, from, (body, p) => { if (info) rowsOf(body, p).forEach((x) => body.appendChild(x)); });
    };
    // What the server's subtitle downloader has for this video, to pick from.
    const onlinePanel = () => {
      const from = info, forItem = cur, want = language(store.jellyfin.subtitleLanguage) || language('eng');
      let state = 'Searching', list = [];
      const look = () => { state = 'Searching'; return jf.searchSubtitles(forItem.id, want.code, from.fileName); };
      openPanel('Find more online', subBtn, (body, p) => {
        const run = () => look().then((l) => { list = l.slice(0, 8); state = l.length ? '' : 'No ' + want.name + ' subtitles found for this video.'; }, (e) => {
          state = e && e.status === 403 ? "This Jellyfin user can't download subtitles. An admin can allow it in Dashboard > Users > your user > Allow subtitle management." : (e && e.message) || "Couldn't search for subtitles.";
        }).then(() => { if (info === from && !stopped) p.draw(); });
        if (!p.asked) { p.asked = true; run(); }
        if (state) {
          body.appendChild(h('p', { class: 'pnote', text: state }));
          if (state !== 'Searching') body.appendChild(prow('Search again', () => { run(); p.draw(); }, { icon: 'restart', last: true, autofocus: true }));
          return;
        }
        list.forEach((r, i) => body.appendChild(prow(r.name, () => {
          p.close();
          toast('Downloading subtitles');
          subsOff = false;
          fetchOnline(from, forItem, r, false).catch((e) => toast(e && e.status === 403 ? "This Jellyfin user can't download subtitles." : "Couldn't download it: " + ((e && e.message) || 'error')));
        }, { sub: [r.hash ? 'Matches the file' : r.release ? 'Same release' : '', r.hearingImpaired ? 'SDH' : '', r.forced ? 'Forced' : '', r.downloads ? r.downloads + ' downloads' : ''].filter(Boolean).join(' \u00b7 ') || null, tall: true, last: i === list.length - 1, autofocus: !i })));
      });
    };
    const timingPanel = (s) => {
      const from = info;
      openPanel('Timing and size', subBtn, (body, p) => {
        const nudge = (d) => {
          if (info !== from) return;
          subMemory.set(delayKey(cur.id, s), d == null ? 0 : Math.max(-60000, Math.min(60000, trackDelay(s) + d)));
          if (rawSubs[s.index] != null) putTrack(s, rawSubs[s.index]);
          p.draw();
        };
        body.appendChild(h('p', { class: 'pnote', text: 'Later if the words come before the voices. Remembered for this video.' }));
        body.appendChild(h('div', { class: 'timing', text: delayLabel(trackDelay(s)) }));
        body.appendChild(prow('Fine', () => nudge(100), { value: '0.1 s', step: (d) => nudge(d * 100), autofocus: true }));
        body.appendChild(prow('Coarse', () => nudge(1000), { value: '1 s', step: (d) => nudge(d * 1000) }));
        body.appendChild(prow('Reset', () => nudge(null), { icon: 'restart' }));
        const pick = (label, all, now, set) => { const i = Math.max(0, all.findIndex((x) => x[0] === now)), go = (d) => { set(all[(i + d + all.length) % all.length][0]); dressSubs(); p.draw(); }; return prow(label, () => go(1), { value: all[i][1], step: go, last: label === 'Style', apart: label === 'Size' }); };
        body.appendChild(pick('Size', SUB_SIZES, store.jellyfin.subtitleSize || 48, (v) => { store.setJellyfin(Object.assign({}, store.jellyfin, { subtitleSize: v })); }));
        body.appendChild(pick('Style', SUB_STYLES, store.jellyfin.subtitleStyle || 'white', (v) => { store.setJellyfin(Object.assign({}, store.jellyfin, { subtitleStyle: v })); }));
      });
    };
    const deleteSub = (s) => {
      const p = info, forItem = cur;
      confirmDialog('Delete this subtitle file?', 'It is removed from the server, for every app. Use this for a download that is out of sync or for another cut.', 'Delete', () => {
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
      });
    };
    const SPEEDS = [0.5, 0.75, 1, 1.25, 1.5, 2];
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
    const pbutton = (label, on) => h('span', { class: 'ppbtn' + (on ? ' on' : ''), text: label });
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
      if (!p.next) { promptBox.appendChild(pbutton(p.label, true)); return; }
      const thumb = h('div', { class: 'ppthumb' });
      thumb.style.backgroundImage = 'url("' + jf.imageUrl(p.next.id, 270) + '")';
      promptBox.appendChild(h('div', { class: 'ppcard' }, thumb, h('div', { class: 'pptext' },
        h('div', { class: 'pphead', text: 'Next episode in ' + p.seconds }),
        h('div', { class: 'ppname', text: [p.next.label, p.next.name].filter(Boolean).join('  \u00b7  ') }),
        h('div', { class: 'ppbtns' }, pbutton('Play now', choice === 0), pbutton(p.inCredits ? 'Watch credits' : 'Cancel', choice === 1)))));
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
    const playBtn = roundBtn(icon('pause'), ' play', () => toggle());
    const backBtn = roundBtn('\u2212' + sb, '', () => skip(-skipBack));
    const fwdBtn = roundBtn('+' + sf, '', () => skip(skipFwd));
    const subBtn = setBtn('subs', 'Subtitles', () => listPanel('Subtitles', subBtn, subtitleRows));
    const audBtn = setBtn('volume', 'Audio', () => listPanel('Audio', audBtn, audioRows));
    const speedBtn = setBtn('speed', 'Speed', speedPanel);
    const skipBtn = setBtn('skip', 'Auto skip', () => toggleAutoSkip());
    const nextBtn = setBtn('next', 'Next', () => playNext());
    paintHead();
    nextBtn.style.display = 'none';
    [backBtn, playBtn, fwdBtn, h('span', { class: 'grow' }), subBtn, audBtn, speedBtn, skipBtn, nextBtn].forEach((b) => btnRow.appendChild(b));
    playBtn.dataset.autofocus = '1';
    const syncPlayBtn = () => { clear(playBtn).appendChild(icon(video.paused ? 'play' : 'pause')); };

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
      toast("This video can't be played on the TV.");
      finish();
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

    el._back = () => { if (prompt && prompt.next && !controlsUp()) dismissPrompt(); else if (controlsUp()) { commitScrub(); hideOsd(); } else finish(); };
    el._keys = (e) => {
      const k = e.keyCode;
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
        if (k === KEY.LEFT || k === KEY.RIGHT) { showOsd(seek); scrubBy(k === KEY.LEFT ? -1 : 1); return true; }
        if (k === KEY.UP) { showOsd(seek); return true; }
        if (k === KEY.DOWN) { showOsd(); return true; }
        return false;
      }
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
