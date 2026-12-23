// Starting something: here, on another device, or as a download.
import { toast } from './ui.js';
import { jf } from './api.js';
import { jfFor, nextUp, jfEpisodes, TICKS } from './data.js';

/** Opens the player. Without [resume] it starts from the beginning. */
export function playJf(item, resume) { location.hash = `#/play/${item.id}${resume ? '' : '/start'}`; }
/** The movie, or for a show the episode you are at. */
export async function whatToPlay(j) {
  if (j.playable) return j;
  return (await nextUp(j.id)) || (await jfEpisodes(j.id)).find((e) => e.season > 0) || (await jfEpisodes(j.id))[0] || null;
}
export async function playItem(item) {
  const j = jfFor(item), e = j && (await whatToPlay(j));
  if (e) playJf(e, e.resume); else toast('Jellyfin has nothing to play for this yet.');
}
export async function playOn(session, j, resume = true) {
  const e = await whatToPlay(j);
  if (!e) { toast('Jellyfin has nothing to play for this yet.'); return; }
  await jf.post(`Sessions/${session.Id}/Playing`, undefined, { playCommand: 'PlayNow', itemIds: e.id, startPositionTicks: resume && e.resume ? Math.round(e.at * TICKS) : undefined });
  toast(`Playing on ${session.DeviceName}`, ['Remote', () => { location.hash = '#/activity/remote/' + session.Id; }]);
}

// ---- saving to this computer
export const QUALITIES = [['1080p', 1080, 8], ['720p', 720, 4], ['480p', 480, 1.5]];
export function save(url, name) { const a = document.createElement('a'); a.href = url; a.download = name || ''; document.body.append(a); a.click(); a.remove(); }
export function download(j, q, name) {
  if (!q) { save(`/jellyfin/Items/${j.id}/Download`, ''); toast('Your browser is saving ' + name); return; }
  const p = new URLSearchParams({ Static: false, VideoCodec: 'h264', AudioCodec: 'aac', VideoBitRate: q[2] * 1e6, AudioBitRate: 192000, MaxAudioChannels: 2, MaxHeight: q[1], Context: 'Static', DeviceId: 'plundarr-save-' + Math.random().toString(36).slice(2, 10), PlaySessionId: Math.random().toString(36).slice(2) });
  save(`/jellyfin/Videos/${j.id}/stream.mp4?${p}`, `${name} ${q[0]}.mp4`.replace(/[\\/:*?"<>|]/g, ''));
  toast(`Your browser is saving ${name}. Jellyfin converts it as it goes, so it can take a while.`);
}
