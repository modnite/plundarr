// How a video is played here: what this browser can open, which tracks to start with, and the subtitle files.
import { jf } from './api.js';
import { S, TICKS } from './data.js';
import { pref, defaults } from './prefs.js';

defaults({ quality: 0, audioLanguage: 'eng', subtitleLanguage: 'eng', autoSubtitles: true, downloadSubtitles: true, autoSkip: false, skipBack: 10, skipForward: 30, autoPip: false, subSize: 1, subStyle: 'white', volume: 1, muted: false });
/** [bits per second, name, tallest picture] */
export const RATES = [[0, 'Original'], [40e6, '40 Mbps'], [20e6, '20 Mbps'], [10e6, '10 Mbps'], [6e6, '6 Mbps'], [3e6, '3 Mbps'], [1.5e6, '1.5 Mbps']];

// ISO 639-2 code as Jellyfin labels tracks, the name, and other spellings found in files.
export const LANGUAGES = [
  ['eng', 'English', 'en en-us en-gb'], ['spa', 'Spanish', 'es es-es es-mx es-419'], ['fre', 'French', 'fra fr fr-fr fr-ca'], ['ger', 'German', 'deu de'], ['ita', 'Italian', 'it'], ['por', 'Portuguese', 'pt pt-br pt-pt pob'], ['dut', 'Dutch', 'nld nl'],
  ['swe', 'Swedish', 'sv'], ['nor', 'Norwegian', 'nob nno no nb'], ['dan', 'Danish', 'da'], ['fin', 'Finnish', 'fi'], ['pol', 'Polish', 'pl'], ['cze', 'Czech', 'ces cs'], ['hun', 'Hungarian', 'hu'], ['rum', 'Romanian', 'ron ro'],
  ['gre', 'Greek', 'ell el'], ['tur', 'Turkish', 'tr'], ['rus', 'Russian', 'ru'], ['ukr', 'Ukrainian', 'uk'], ['ara', 'Arabic', 'ar'], ['heb', 'Hebrew', 'he'], ['hin', 'Hindi', 'hi'], ['tha', 'Thai', 'th'], ['vie', 'Vietnamese', 'vi'],
  ['ind', 'Indonesian', 'id'], ['chi', 'Chinese', 'zho zh zh-cn zh-tw chs cht'], ['jpn', 'Japanese', 'ja'], ['kor', 'Korean', 'ko'],
].map(([code, name, also]) => ({ code, name, also: also.split(' ') }));
export function language(code) { const c = String(code || '').trim().toLowerCase(); return (c && LANGUAGES.find((l) => l.code === c || l.also.includes(c) || l.name.toLowerCase() === c)) || null; }
export function speaks(lang, tag) { const x = String(tag || '').trim().toLowerCase(); return !!lang && !!x && (x === lang.code || lang.also.includes(x) || x === lang.name.toLowerCase()); }

// ---- kept in this browser: subtitle delay per file, downloads thrown away, and the tracks last picked per show
const box = (key) => ({
  read() { try { const m = JSON.parse(localStorage.getItem(key)); if (m && typeof m === 'object') return m; } catch (e) { /* start over */ } return {}; },
  get(k) { return this.read()[k]; },
  set(k, v) { const m = this.read(); if (v == null || v === 0) delete m[k]; else m[k] = v; try { localStorage.setItem(key, JSON.stringify(m)); } catch (e) { /* full */ } },
});
export const memory = box('plundarr.subtitles');
const tracks = box('plundarr.tracks');
export const rememberTrack = (item, k, v) => { if (item && item.seriesId) tracks.set(item.seriesId, { ...tracks.get(item.seriesId), [k]: v }); };
export const delayKey = (id, s) => 'delay:' + id + ':' + (s.path ? s.path.split(/[\\/]/).pop() : '#' + s.index);
export const blocked = (id) => memory.get('blocked:' + id) || [];

// ---- what this browser plays
const tester = document.createElement('video');
const can = (type) => { const v = tester.canPlayType(type); return v === 'probably' || v === 'maybe'; };
const mse = (type) => { const M = window.ManagedMediaSource || window.MediaSource; return !!M && M.isTypeSupported(type); };
const chromium = !!window.chrome || / (Chrome|Edg)\//.test(navigator.userAgent), safari = /^((?!chrome|android).)*safari/i.test(navigator.userAgent);
let known = null;
function abilities() {
  if (known) return known;
  const v = ['h264'], a = ['aac', 'mp3'];
  if (can('video/mp4; codecs="hvc1.1.6.L120.B0"') || can('video/mp4; codecs="hev1.1.6.L120.B0"')) v.push('hevc');
  if (can('video/webm; codecs="vp9"')) v.push('vp9');
  if (can('video/mp4; codecs="av01.0.08M.08"')) v.push('av1');
  if (can('audio/mp4; codecs="ac-3"')) a.push('ac3');
  if (can('audio/mp4; codecs="ec-3"')) a.push('eac3');
  if (can('audio/ogg; codecs="opus"') || can('audio/webm; codecs="opus"')) a.push('opus');
  if (can('audio/flac')) a.push('flac');
  if (can('audio/ogg; codecs="vorbis"')) a.push('vorbis');
  return (known = { v, a, hevcHls: v.includes('hevc') && (safari || mse('video/mp4; codecs="hvc1.1.6.L120.B0"')), av1Hls: v.includes('av1') && mse('video/mp4; codecs="av01.0.08M.08"') });
}
function profile(bitrate) {
  const c = abilities(), v = c.v.join(','), a = c.a.join(','), hlsAudio = ['aac', ...(c.a.includes('ac3') ? ['ac3'] : []), ...(c.a.includes('eac3') ? ['eac3'] : [])].join(',');
  const newer = [...(c.hevcHls ? ['hevc'] : []), ...(c.av1Hls ? ['av1'] : [])];
  return {
    Name: 'Plundarr web', MaxStreamingBitrate: bitrate, MaxStaticBitrate: bitrate, MusicStreamingTranscodingBitrate: 384000,
    DirectPlayProfiles: [
      { Container: 'mp4,m4v' + (chromium || safari ? ',mov' : ''), Type: 'Video', VideoCodec: v, AudioCodec: a },
      { Container: 'webm', Type: 'Video', VideoCodec: 'vp8,vp9' + (c.v.includes('av1') ? ',av1' : ''), AudioCodec: 'opus,vorbis' },
      ...(chromium ? [{ Container: 'mkv', Type: 'Video', VideoCodec: v, AudioCodec: a }] : []),
    ],
    TranscodingProfiles: [
      { Container: 'ts', Type: 'Video', AudioCodec: hlsAudio.replace(/,e?ac3/g, '') + ',mp3', VideoCodec: 'h264', Context: 'Streaming', Protocol: 'hls', MaxAudioChannels: '6', MinSegments: 1, BreakOnNonKeyFrames: false },
      ...(newer.length ? [{ Container: 'mp4', Type: 'Video', AudioCodec: hlsAudio, VideoCodec: [...newer, 'h264'].join(','), Context: 'Streaming', Protocol: 'hls', MaxAudioChannels: '6', MinSegments: 1, BreakOnNonKeyFrames: false }] : []),
    ],
    ContainerProfiles: [],
    CodecProfiles: [
      { Type: 'Video', Codec: 'h264', Conditions: [{ Condition: 'EqualsAny', Property: 'VideoProfile', Value: 'high|main|baseline|constrained baseline', IsRequired: false }, { Condition: 'NotEquals', Property: 'IsInterlaced', Value: 'true', IsRequired: false }, { Condition: 'EqualsAny', Property: 'VideoRangeType', Value: 'SDR', IsRequired: false }] },
      { Type: 'Video', Codec: 'hevc,av1,vp9', Conditions: [{ Condition: 'EqualsAny', Property: 'VideoRangeType', Value: 'SDR|HDR10|HDR10Plus|HLG|DOVIWithHDR10|DOVIWithHDR10Plus|DOVIWithHLG|DOVIWithSDR|DOVIWithEL|DOVIWithELHDR10Plus', IsRequired: false }] },
    ],
    // Text subtitles come as WebVTT and are drawn by the page; so are those of Blu-rays (PGS, see pgs.js).
    // Only DVD ones are burned in. Jellyfin burns ASS and SSA in as well unless they are listed, though it hands
    // them over as WebVTT like the rest.
    SubtitleProfiles: [...['vtt', 'ass', 'ssa', 'pgssub'].map((Format) => ({ Format, Method: 'External' })), ...['dvdsub', 'dvbsub'].map((Format) => ({ Format, Method: 'Encode' }))],
  };
}

// ---- names and picks
const label = (s) => ((s.Title || '') + ' ' + (s.DisplayTitle || '')).toLowerCase(), fileOf = (s) => String(s.Path || '').split(/[\\/]/).pop().toLowerCase();
const forcedLike = (s) => !!s.IsForced || /forced|foreign|signs/.test(label(s) + ' ' + fileOf(s)), namedForced = (s) => /forced|foreign|signs/.test(label(s));
const deafLike = (s) => !!s.IsHearingImpaired || /sdh|deaf|hearing/.test(label(s)), commentary = (s) => /commentary/i.test((s.Title || '') + ' ' + (s.DisplayTitle || ''));
const kindOf = (s) => (forcedLike(s) ? 'forced' : deafLike(s) ? 'sdh' : 'full');
const n = (x) => (x ? 1 : 0);
function subName(s) {
  const lang = language(s.Language), all = String(s.DisplayTitle || s.Title || (lang && lang.name) || s.Language || 'Track ' + s.Index);
  const kept = all.split(' - ').filter((x) => !/^(subrip|srt|ass|ssa|pgs|pgssub|hdmv_pgs_subtitle|dvdsub|vobsub|webvtt|vtt|mov_text|external|default)$/i.test(x.trim()));
  const out = (kept.length ? kept : [all]).join(' ').replace(/\s*\((SRT|SUBRIP|ASS|PGS|PGSSUB|VTT)\)$/i, '').trim();
  return out[0].toUpperCase() + out.slice(1);
}
const subTag = (s) => { const c = String(s.Codec || '').toLowerCase(); return { subrip: 'SRT', pgssub: 'PGS', hdmv_pgs_subtitle: 'PGS', dvdsub: 'DVD', dvd_subtitle: 'DVD', webvtt: 'VTT', mov_text: 'SRT' }[c] || c.toUpperCase(); };
function audioName(s) { const l = language(s.Language), base = l ? l.name : s.Language || 'Track ' + s.Index; return commentary(s) ? base + ' commentary' : s.Title && !/\d\.\d|dts|ac-?3|aac|truehd|atmos|surround|stereo/i.test(s.Title) && !s.Title.toLowerCase().includes(base.toLowerCase()) ? `${base}, ${s.Title}` : base; }
const audioTag = (s) => [s.Profile && /DTS|Atmos/i.test(s.Profile) ? s.Profile.replace('DTS-HD MA', 'DTS-HD').replace('DTS-HD HRA', 'DTS-HD') : String(s.Codec || '').toUpperCase(), s.Channels > 6 ? '7.1' : s.Channels === 6 ? '5.1' : s.Channels ? s.Channels + '.0' : ''].filter(Boolean).join(' ');

function preferredAudio(src, lang) {
  if (!lang) return null;
  const all = src.MediaStreams.filter((s) => s.Type === 'Audio'), cur = all.find((s) => s.Index === src.DefaultAudioStreamIndex);
  if (cur && speaks(lang, cur.Language) && !commentary(cur)) return null;
  const hit = all.filter((s) => speaks(lang, s.Language) && !commentary(s)).sort((a, b) => n(b.IsDefault) - n(a.IsDefault) || a.Index - b.Index)[0];
  return hit ? hit.Index : null;
}
function forcedPick(subs, spoken) {
  const hit = spoken && subs.filter((s) => forcedLike(s) && speaks(spoken, s.Language)).sort((a, b) => n(b.IsTextSubtitleStream) - n(a.IsTextSubtitleStream) || n(namedForced(b)) - n(namedForced(a)) || n(b.IsDefault) - n(a.IsDefault) || n(a.IsExternal) - n(b.IsExternal))[0];
  return hit ? hit.Index : null;
}
/** The subtitle to turn on by itself, the same way the phone and TV apps choose. Null keeps the file's choice, -1 is off. */
function autoSubtitle(src, o) {
  const subs = src.MediaStreams.filter((s) => s.Type === 'Subtitle');
  let cur = subs.find((s) => s.Index === src.DefaultSubtitleStreamIndex);
  if (cur && !cur.IsTextSubtitleStream) cur = null;
  const forced = () => { const f = forcedPick(subs, o.spoken); return f != null ? f : -1; };
  if (o.off) return forced();
  if (o.kind && o.lang) {
    const same = subs.filter((s) => speaks(o.lang, s.Language) && kindOf(s) === o.kind).sort((a, b) => n(b.IsTextSubtitleStream) - n(a.IsTextSubtitleStream) || n(b.IsDefault) - n(a.IsDefault) || n(a.IsExternal) - n(b.IsExternal) || b.Index - a.Index)[0];
    if (same) return same.Index;
    if (o.kind === 'forced') return forced();
  }
  if (!o.on) {
    if (!cur) return forcedPick(subs, o.spoken);
    return forcedLike(cur) && !speaks(o.spoken, cur.Language) ? forced() : null;
  }
  if (!o.lang) return null;
  if (cur && speaks(o.lang, cur.Language) && !forcedLike(cur) && !deafLike(cur)) return null;
  const order = (a, b) => n(forcedLike(a)) - n(forcedLike(b)) || n(deafLike(a)) - n(deafLike(b)) || n(b.IsDefault) - n(a.IsDefault) || n(a.IsExternal) - n(b.IsExternal) || b.Index - a.Index;
  const mine = subs.filter((s) => speaks(o.lang, s.Language));
  const text = mine.filter((s) => s.IsTextSubtitleStream).sort(order)[0] || mine.filter((s) => !s.IsTextSubtitleStream && !forcedLike(s)).sort(order)[0];
  if (text) return text.Index;
  const f = forcedPick(subs, o.spoken);
  if (f != null) return f;
  return cur && forcedLike(cur) && !speaks(o.lang, cur.Language) && !speaks(o.spoken, cur.Language) ? -1 : null;
}
/** Blu-ray picture subtitles, which the page draws itself. */
const bluray = (s) => /^(pgssub|hdmv_pgs_subtitle|pgs|sup)$/i.test(s.Codec || '');
const styled = (s) => /^(ass|ssa)$/i.test(s.Codec || '');
const subtitle = (id, src) => (s) => ({
  index: s.Index, name: subName(s), tag: subTag(s), label: label(s), picture: s.IsTextSubtitleStream === false, path: s.Path || null, external: !!s.IsExternal, language: s.Language || '', kind: kindOf(s),
  url: s.IsTextSubtitleStream === false && !bluray(s) ? null : `/jellyfin/Videos/${id}/${src.Id}/Subtitles/${s.Index}/0/Stream.${bluray(s) ? 'sup' : styled(s) ? 'ass' : 'vtt'}`,
  ass: styled(s),
});

/** Asks Jellyfin how to play [item] here: the file itself when the browser can, otherwise converted as it plays. */
export async function playbackInfo(item, o = {}) {
  const uid = S.me.userId, bitrate = pref.quality || 200e6, body = {
    UserId: uid, DeviceProfile: o.profile || profile(bitrate), MaxStreamingBitrate: bitrate, AutoOpenLiveStream: true, EnableDirectPlay: !o.convert, EnableDirectStream: !o.convert, EnableTranscoding: true, AllowVideoStreamCopy: !o.reencode, AllowAudioStreamCopy: true, AlwaysBurnInSubtitleWhenTranscoding: false,
  };
  if (o.audio != null) body.AudioStreamIndex = o.audio;
  if (o.sub != null) body.SubtitleStreamIndex = o.sub;
  // Jellyfin ignores both unless the request also names the file they belong to.
  if (o.audio != null || o.sub != null) body.MediaSourceId = o.source || item.id;
  const ask = (b) => jf.post(`Items/${item.id}/PlaybackInfo`, b, { userId: uid });
  let res = await ask(body), src = res && res.MediaSources && res.MediaSources[0];
  if (!src) throw new Error('Jellyfin couldn’t find a playable file for this.');
  src.MediaStreams = src.MediaStreams || [];
  const show = (item.seriesId && o.audio == null && o.sub == null && tracks.get(item.seriesId)) || {};
  const audio = src.MediaStreams.filter((s) => s.Type === 'Audio'), subs = src.MediaStreams.filter((s) => s.Type === 'Subtitle');
  const want = o.audio != null ? o.audio : preferredAudio(src, language(show.audio != null ? show.audio : pref.audioLanguage));
  // A browser can't switch tracks inside a file, so another track than the first goes through Jellyfin with the picture copied.
  const own = (audio.find((s) => s.IsDefault) || audio[0] || {}).Index, change = want != null && own != null && want !== own;
  const now = audio.find((s) => s.Index === (want != null ? want : own)), spoken = (now && LANGUAGES.find((l) => speaks(l, now.Language))) || language(pref.subtitleLanguage);
  const kept = typeof show.sub === 'string' && show.sub !== 'off' ? show.sub.split(':') : null, lang = (kept && language(kept[0])) || language(pref.subtitleLanguage), kind = kept ? kept[1] || 'full' : null, off = !!o.off || show.sub === 'off';
  let sub = o.sub, find = null;
  const def = src.DefaultSubtitleStreamIndex != null ? src.DefaultSubtitleStreamIndex : -1;
  if (sub == null) {
    sub = autoSubtitle(src, { on: pref.autoSubtitles || !!kind, off, lang, spoken, kind });
    if (sub == null) { const d = subs.find((s) => s.Index === def); if (d && !d.IsTextSubtitleStream) sub = -1; }
    if ((sub != null ? sub : def) < 0 && pref.downloadSubtitles) find = !off && (kind ? kind !== 'forced' : pref.autoSubtitles) ? 'full' : 'forced';
  }
  const pic = subs.find((s) => s.Index === sub), burn = !!pic && !pic.IsTextSubtitleStream && (!!o.profile || !bluray(pic)), subChange = sub != null && sub !== def && (burn || src.TranscodingUrl || (o.sub == null && sub === -1));
  if (change || subChange) {
    const b = { ...body, MediaSourceId: src.Id };
    if (want != null) b.AudioStreamIndex = want;
    if (sub != null) b.SubtitleStreamIndex = sub;
    if (change || burn) { b.EnableDirectPlay = false; b.EnableDirectStream = false; }
    const r2 = await ask(b).catch(() => null), s2 = r2 && r2.MediaSources && r2.MediaSources[0];
    if (s2 && (s2.TranscodingUrl || (b.EnableDirectPlay && (s2.SupportsDirectPlay || s2.SupportsDirectStream)))) { res = r2; src = s2; src.MediaStreams = src.MediaStreams || []; if (want != null) src.DefaultAudioStreamIndex = want; if (!b.EnableDirectPlay) o = { ...o, convert: true }; }
  }
  if (sub != null) src.DefaultSubtitleStreamIndex = sub;
  let url, method;
  if (!o.convert && (src.SupportsDirectPlay || src.SupportsDirectStream) && src.Container) {
    method = src.SupportsDirectPlay ? 'DirectPlay' : 'DirectStream';
    url = `/jellyfin/Videos/${item.id}/stream.${src.Container.split(',')[0]}?` + new URLSearchParams({ Static: true, mediaSourceId: src.Id, deviceId: S.me.deviceId, PlaySessionId: res.PlaySessionId });
  } else if (src.TranscodingUrl) {
    method = 'Transcode';
    // Plundarr adds the sign-in to every request itself, so the key stays out of the page's addresses.
    url = '/jellyfin' + src.TranscodingUrl.replace(/([?&])api_?key=[^&]*&?/gi, '$1').replace(/[?&]$/, '');
  } else throw new Error('This file can’t be played in this browser.');
  const subtitles = src.MediaStreams.filter((s) => s.Type === 'Subtitle').map(subtitle(item.id, src));
  // Whatever Jellyfin burned in is part of the picture, so the page must not draw it again.
  if (method === 'Transcode' && /[?&]SubtitleMethod=Encode/i.test(url)) subtitles.filter((s) => s.index === src.DefaultSubtitleStreamIndex).forEach((s) => { s.picture = true; s.url = null; });
  return {
    url, method, hls: method === 'Transcode' && /\.m3u8/i.test(url), session: res.PlaySessionId, source: src.Id, container: src.Container, size: src.Size, height: (src.MediaStreams.find((s) => s.Type === 'Video') || {}).Height,
    audio: src.MediaStreams.filter((s) => s.Type === 'Audio').map((s) => ({ index: s.Index, name: audioName(s), tag: audioTag(s), language: s.Language || '' })),
    subtitles,
    // The fonts that came with the file, for its styled subtitles.
    fonts: (src.MediaAttachments || []).filter((a) => a.DeliveryUrl && (/font|truetype|opentype/i.test(a.MimeType || '') || /\.(ttf|otf|ttc|woff2?)$/i.test(a.FileName || '') || /^(ttf|otf)$/i.test(a.Codec || ''))).map((a) => '/jellyfin' + a.DeliveryUrl.replace(/([?&])api_?key=[^&]*&?/gi, '$1').replace(/[?&]$/, '')),
    audioIndex: src.DefaultAudioStreamIndex != null ? src.DefaultAudioStreamIndex : own, subIndex: src.DefaultSubtitleStreamIndex != null ? src.DefaultSubtitleStreamIndex : -1,
    find, findLanguage: find === 'forced' ? spoken && spoken.code : lang ? lang.code : pref.subtitleLanguage, file: String(src.Path || src.Name || '').split(/[\\/]/).pop(),
  };
}
/** The item's subtitle tracks, read again after one was added or removed. */
export async function subtitleTracks(id, source) {
  const it = await jf.get('Items/' + id, { userId: S.me.userId }), all = it.MediaSources || [], src = all.find((m) => m.Id === source) || all[0] || { Id: source };
  return (src.MediaStreams || []).filter((s) => s.Type === 'Subtitle').map(subtitle(id, src));
}
export function report(kind, p, item, at, paused, keep) {
  const body = { ItemId: item.id, MediaSourceId: p.source, PlaySessionId: p.session, PositionTicks: Math.max(0, Math.round(at * TICKS)), IsPaused: !!paused, PlayMethod: p.method, CanSeek: true, AudioStreamIndex: p.audioIndex, SubtitleStreamIndex: p.subIndex, VolumeLevel: Math.round(pref.volume * 100), IsMuted: pref.muted };
  const path = 'Sessions/Playing' + { start: '', stop: '/Stopped', progress: '/Progress' }[kind];
  if (keep) { fetch('/jellyfin/' + path, { method: 'POST', keepalive: true, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) }).catch(() => {}); return Promise.resolve(); }
  return jf.post(path, body).catch(() => null);
}

// ---- subtitles online
const SOURCES = { bluray: 'bluray', blu: 'bluray', bdrip: 'bluray', brrip: 'bluray', bdremux: 'bluray', remux: 'bluray', web: 'web', webdl: 'web', webrip: 'web', amzn: 'web', nf: 'web', hmax: 'web', dsnp: 'web', atvp: 'web', hdtv: 'hdtv', dvdrip: 'dvd', dvd: 'dvd', hdrip: 'hdrip' };
const EXT = 'srt ass ssa sub idx vtt smi txt mkv mp4 m4v avi ts webm mov wmv'.split(' ');
const NOT_GROUPS = 'x264 x265 h264 h265 hevc avc xvid divx aac ac3 dts ddp atmos truehd flac 1080p 720p 2160p 480p 4k uhd hdr hdr10 dv sdr remastered extended proper repack srt eng english subs sub forced sdh cc hi internal limited unrated'.split(' ');
/** The same release group and the same kind of source, so the timing fits. */
function sameRelease(file, sub) {
  if (!file) return false;
  const base = (x) => { const i = x.lastIndexOf('.'); return i >= 0 && EXT.includes(x.slice(i + 1).toLowerCase()) ? x.slice(0, i) : x; }, words = (x) => base(x).toLowerCase().split(/[^a-z0-9]+/).filter(Boolean);
  const group = (x) => {
    const b = base(x).trim(), i = b.lastIndexOf('-'), after = i >= 0 ? b.slice(i + 1).trim().toLowerCase() : '';
    if (after.length >= 2 && /^[a-z0-9]+$/.test(after)) return after;
    const last = words(x).pop();
    return last && last.length >= 3 && /[a-z]/.test(last) && !NOT_GROUPS.includes(last) && !SOURCES[last] ? last : null;
  };
  const source = (x) => { const w = words(x).find((y) => SOURCES[y]); return w ? SOURCES[w] : null; }, g = group(file);
  return !!g && g === group(sub || '') && !!source(file) && source(file) === source(sub || '');
}
export async function searchSubtitles(id, lang, file) {
  const l = await jf.get(`Items/${id}/RemoteSearch/Subtitles/${lang}`, null, { timeout: 60000 });
  return (Array.isArray(l) ? l : []).filter((r) => r && r.Id).map((r) => {
    const hash = r.IsHashMatch === true, release = sameRelease(file, r.Name || '');
    return { id: r.Id, name: r.Name || r.Comment || 'Subtitles', from: r.ProviderName || '', forced: r.IsForced === true, deaf: r.HearingImpaired === true || r.IsHearingImpaired === true, good: hash || release, hash, release, downloads: r.DownloadCount || 0 };
  }).sort((a, b) => n(b.release && b.hash) - n(a.release && a.hash) || n(b.release) - n(a.release) || n(b.hash) - n(a.hash) || n(a.forced) - n(b.forced) || n(a.deaf) - n(b.deaf) || b.downloads - a.downloads);
}
export const downloadSubtitle = (id, sub) => jf.post(`Items/${id}/RemoteSearch/Subtitles/${encodeURIComponent(sub)}`, undefined, null, { timeout: 60000 });
export const deleteSubtitle = (id, index) => jf.del(`Videos/${id}/Subtitles/${index}`);

/** WebVTT to [{from, to, html, top}], keeping only italics, bold and underline. */
export function cues(text) {
  const out = [], sec = (s) => s.trim().replace(',', '.').split(':').reduce((a, x) => a * 60 + Number(x), 0), safe = document.createElement('textarea');
  text.replace(/\r/g, '').split(/\n{2,}/).forEach((b) => {
    const lines = b.split('\n'), i = lines.findIndex((x) => x.includes('-->'));
    if (i < 0) return;
    const [a, rest] = lines[i].split('-->'), [z, ...set] = rest.trim().split(/\s+/), raw = lines.slice(i + 1).join('\n').trim();
    if (!raw) return;
    const line = /line:(-?\d+)(%?)/.exec(set.join(' ')), top = /\{\\an[789]\}/.test(raw) || (line && (line[2] ? Number(line[1]) < 40 : Number(line[1]) >= 0 && Number(line[1]) < 6));
    safe.innerHTML = raw.replace(/\{\\[^}]*\}/g, '').replace(/</g, '\u0001').replace(/>/g, '\u0002');
    const html = safe.value.replace(/\u0001(\/?)([ibu])(?:\.[^\u0002]*)?\u0002/gi, '\u0003$1$2\u0004').replace(/\u0001[^\u0002]*\u0002/g, '').replace(/&/g, '&amp;').replace(/[<\u0001]/g, '&lt;').replace(/[>\u0002]/g, '&gt;').replace(/\u0003/g, '<').replace(/\u0004/g, '>').replace(/\n/g, '<br>');
    out.push({ from: sec(a), to: sec(z), html, top: !!top });
  });
  return out.sort((x, y) => x.from - y.from);
}
/** Intro, recap and credits Jellyfin has marked, in seconds. */
export async function segments(id) {
  const kinds = { Intro: 'intro', Recap: 'recap', Outro: 'credits' }, r = await jf.get('MediaSegments/' + id);
  return ((r && r.Items) || []).filter((s) => kinds[s.Type] && s.EndTicks - s.StartTicks >= 3e7).map((s) => ({ kind: kinds[s.Type], start: s.StartTicks / TICKS, end: s.EndTicks / TICKS })).sort((a, b) => a.start - b.start);
}
