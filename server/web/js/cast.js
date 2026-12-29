// Chromecast, in Chrome and Edge over HTTPS. The browser shows its own list of devices; the controls here then drive the TV.
import { own } from './api.js';
import { playbackInfo } from './stream.js';
import { jfImage } from './data.js';
import { draw } from './ui.js';

export const cast = { ready: false, on: false, name: '', player: null, ctl: null, changed: () => {} };
let asked = false;
export function loadCast() {
  if (asked || !window.isSecureContext || !window.chrome) return;
  asked = true;
  let tries = 0;
  const begin = (ok) => {
    if (!ok) return;
    if (!window.cast || !window.cast.framework) { if (tries++ < 20) setTimeout(begin, 250, true); return; }
    const f = window.cast.framework, c = f.CastContext.getInstance();
    c.setOptions({ receiverApplicationId: window.chrome.cast.media.DEFAULT_MEDIA_RECEIVER_APP_ID, autoJoinPolicy: window.chrome.cast.AutoJoinPolicy.ORIGIN_SCOPED });
    cast.player = new f.RemotePlayer(); cast.ctl = new f.RemotePlayerController(cast.player);
    cast.ctl.addEventListener(f.RemotePlayerEventType.ANY_CHANGE, () => {
      const on = cast.player.isConnected;
      if (on !== cast.on) { cast.on = on; const s = c.getCurrentSession(); cast.name = on && s ? s.getCastDevice().friendlyName : ''; draw(); }
      cast.changed();
    });
    cast.ready = true;
    draw();
  };
  window.__onGCastApiAvailable = begin;
  const s = document.createElement('script');
  s.src = 'https://www.gstatic.com/cv/js/sender/v1/cast_sender.js?loadCastFramework=1';
  document.head.append(s);
}
// What every Chromecast opens: H.264 and AAC in HLS.
const profile = {
  Name: 'Plundarr cast', MaxStreamingBitrate: 20e6, MaxStaticBitrate: 20e6, DirectPlayProfiles: [], ContainerProfiles: [],
  TranscodingProfiles: [{ Container: 'ts', Type: 'Video', AudioCodec: 'aac,mp3', VideoCodec: 'h264', Context: 'Streaming', Protocol: 'hls', MaxAudioChannels: '2', MinSegments: 1, BreakOnNonKeyFrames: false }],
  CodecProfiles: [{ Type: 'Video', Codec: 'h264', Conditions: [{ Condition: 'LessThanEqual', Property: 'VideoLevel', Value: '42', IsRequired: false }, { Condition: 'EqualsAny', Property: 'VideoProfile', Value: 'high|main|baseline|constrained baseline', IsRequired: false }, { Condition: 'LessThanEqual', Property: 'Height', Value: '1080', IsRequired: false }] }],
  SubtitleProfiles: [...['vtt', 'ass', 'ssa'].map((Format) => ({ Format, Method: 'External' })), { Format: 'pgssub', Method: 'Encode' }, { Format: 'dvdsub', Method: 'Encode' }],
};
export async function pickDevice() {
  const code = await window.cast.framework.CastContext.getInstance().requestSession();
  if (code) throw new Error(code === 'cancel' ? '' : 'The TV didn’t answer.');
}
/** Sends [item] to the connected TV from [at] seconds with the same tracks. Returns the stream, for reporting. */
export async function castItem(item, at, tracks) {
  const s = window.cast.framework.CastContext.getInstance().getCurrentSession(), M = window.chrome.cast.media;
  if (!s) throw new Error('The TV isn’t connected any more.');
  const [p, { token, address }] = await Promise.all([playbackInfo(item, { convert: true, profile, audio: tracks.audio, sub: tracks.sub }), own.get('stream-token')]);
  // The TV has no sign-in of its own, so its addresses carry the key.
  const full = (u) => (address || location.origin) + u + (u.includes('?') ? '&' : '?') + 'ApiKey=' + encodeURIComponent(token);
  const info = new M.MediaInfo(full(p.url), 'application/x-mpegurl'), meta = item.seriesId ? new M.TvShowMediaMetadata() : new M.MovieMediaMetadata();
  meta.title = item.name; if (item.seriesId) { meta.seriesTitle = item.seriesName; meta.season = item.season; meta.episode = item.episode; }
  meta.images = [new window.chrome.cast.Image(full(jfImage(item.seriesId || item.id, 'Primary', 720)))];
  info.metadata = meta; info.streamType = M.StreamType.BUFFERED; info.duration = item.length;
  const text = p.subtitles.filter((x) => x.url && !x.picture);
  info.tracks = text.map((x) => { const tr = new M.Track(x.index + 1, M.TrackType.TEXT); tr.trackContentId = full(x.url); tr.trackContentType = 'text/vtt'; tr.subtype = M.TextTrackType.SUBTITLES; tr.name = x.name; tr.language = x.language || 'en'; return tr; });
  const req = new M.LoadRequest(info);
  req.currentTime = at; req.autoplay = true;
  if (text.some((x) => x.index === p.subIndex)) req.activeTrackIds = [p.subIndex + 1];
  const err = await s.loadMedia(req);
  if (err) throw new Error('The TV couldn’t open this video.');
  return p;
}
export const stopCast = () => { const c = window.cast && window.cast.framework.CastContext.getInstance(); if (c) c.endCurrentSession(true); };
