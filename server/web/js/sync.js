// The open line to Jellyfin: watching together (SyncPlay) and orders from other devices, so this browser can be picked as a player.
import { jf } from './api.js';
import { TICKS } from './data.js';
import { toast } from './ui.js';

let ws = null, alive = 0, pinger = 0, offset = 0, rtt = 0, wanted = false, retry = 0;
export const sync = { group: null, playlist: null, mine: false, on: {}, at: null };
const ORDERS = ['PlayState', 'PlayNext', 'SetVolume', 'VolumeUp', 'VolumeDown', 'Mute', 'Unmute', 'ToggleMute', 'SetAudioStreamIndex', 'SetSubtitleStreamIndex', 'DisplayMessage', 'ToggleFullscreen'];
const announce = () => jf.post('Sessions/Capabilities/Full', { PlayableMediaTypes: ['Video'], SupportedCommands: ORDERS, SupportsMediaControl: true, SupportsPersistentIdentifier: true }).catch(() => {});
// With several tabs open, the one used last starts what another device sends.
const tab = Math.random().toString(36).slice(2), lead = () => { try { localStorage.setItem('plundarr.tab', tab); } catch (e) { /* private window */ } };
const leads = () => { try { return (localStorage.getItem('plundarr.tab') || tab) === tab; } catch (e) { return true; } };
const idle = { play: (id, at) => { if (id && leads()) { sync.at = at; location.hash = '#/play/' + id.replace(/-/g, '') + (at ? '' : '/start'); } }, general: (c, a) => { if (c === 'DisplayMessage' && leads()) toast([a.Header, a.Text].filter(Boolean).join(': ')); } };
export function listen() { hangUp(); sync.on = idle; lead(); openLine(); }
/** The player is closed: the line stays, the group doesn't. */
export function letGo() { clearInterval(pinger); if (sync.group) leave(); sync.on = idle; }
addEventListener('focus', lead);
document.addEventListener('visibilitychange', () => { if (!document.hidden && wanted && !ws) { retry = 0; openLine(); } });
const tell = (name, ...a) => { if (sync.on[name]) sync.on[name](...a); };
const iso = (ms) => new Date(ms).toISOString();

async function clockSync() {
  let best = null;
  for (let i = 0; i < 5; i++) {
    try {
      const t0 = Date.now(), r = await jf.get('GetUtcTime'), t3 = Date.now(), t1 = Date.parse(r.RequestReceptionTime), t2 = Date.parse(r.ResponseTransmissionTime), d = (t3 - t0) - (t2 - t1);
      if (!best || d < best[0]) best = [d, ((t1 - t0) + (t2 - t3)) / 2];
    } catch (e) { /* the next one may do */ }
  }
  if (best) [rtt, offset] = best;
}
export function openLine() {
  wanted = true;
  if (ws) return Promise.resolve();
  return new Promise((ok) => {
    const s = new WebSocket(location.origin.replace(/^http/, 'ws') + '/jellyfin/socket');
    ws = s;
    const slow = setTimeout(ok, 6000);
    s.onopen = () => { clearTimeout(slow); retry = 0; announce(); ok(); };
    s.onmessage = (e) => { try { handle(JSON.parse(e.data)); } catch (x) { console.error(x); } };
    s.onclose = () => {
      clearTimeout(slow); ok();
      if (ws !== s) return;
      ws = null; clearInterval(alive);
      if (sync.group) { sync.group = null; tell('left', 'Lost the connection to Jellyfin, so watching together stopped.'); }
      if (wanted) setTimeout(() => { if (wanted) openLine(); }, Math.min(120000, 2000 * 2 ** retry++));
    };
  });
}
export function hangUp() {
  wanted = false; clearInterval(alive); clearInterval(pinger);
  if (sync.group) leave();
  if (ws) { const s = ws; ws = null; s.close(1000); }
}
async function joinReady() {
  await Promise.all([openLine(), clockSync()]);
  clearInterval(pinger);
  pinger = setInterval(() => { if (sync.group) jf.post('SyncPlay/Ping', { Ping: Math.round(rtt) }).catch(() => {}); }, 10000);
}
export const groups = async () => (await jf.get('SyncPlay/List') || []).map(group);
export async function create(name) { await joinReady(); sync.mine = true; await jf.post('SyncPlay/New', { GroupName: name }); }
export async function join(id) { await joinReady(); sync.mine = false; await jf.post('SyncPlay/Join', { GroupId: id }); }
export async function leave() { sync.group = null; sync.playlist = null; clearInterval(pinger); await jf.post('SyncPlay/Leave').catch(() => {}); }
export const setQueue = (id, at) => jf.post('SyncPlay/SetNewQueue', { PlayingQueue: [id], PlayingItemPosition: 0, StartPositionTicks: Math.round(at * TICKS) });
export const askPause = () => jf.post('SyncPlay/Pause'), askPlay = () => jf.post('SyncPlay/Unpause'), askSeek = (at) => jf.post('SyncPlay/Seek', { PositionTicks: Math.round(at * TICKS) });
const state = (path) => (at, playing) => (sync.playlist ? jf.post('SyncPlay/' + path, { When: iso(Date.now() + offset), PositionTicks: Math.round(at * TICKS), IsPlaying: playing, PlaylistItemId: sync.playlist }).catch(() => {}) : null);
export const ready = state('Ready'), buffering = state('Buffering');

const group = (o) => ({ id: o.GroupId, name: o.GroupName || 'Group', people: o.Participants || [] });
function handle(m) {
  const d = m.Data;
  if (m.MessageType === 'ForceKeepAlive') {
    clearInterval(alive);
    alive = setInterval(() => { if (ws && ws.readyState === 1) ws.send('{"MessageType":"KeepAlive"}'); }, Math.max(10, Number(d) || 60) * 500);
  } else if (m.MessageType === 'SyncPlayGroupUpdate') update(d);
  else if (m.MessageType === 'SyncPlayCommand') {
    if (d.PlaylistItemId && sync.playlist && d.PlaylistItemId !== sync.playlist && d.Command !== 'Stop') return;
    tell('command', d.Command, (Date.parse(d.When) || Date.now() + offset) - offset, d.PositionTicks == null ? null : d.PositionTicks / TICKS);
  } else if (m.MessageType === 'Playstate') tell('order', d.Command, d.SeekPositionTicks == null ? null : d.SeekPositionTicks / TICKS);
  else if (m.MessageType === 'Play') tell('play', (d.ItemIds || [])[d.StartIndex || 0], (d.StartPositionTicks || 0) / TICKS);
  else if (m.MessageType === 'GeneralCommand') tell('general', d.Name, d.Arguments || {});
}
function update(u) {
  const d = u.Data;
  switch (u.Type) {
    case 'GroupJoined': sync.group = group(d); tell('joined', sync.group); break;
    case 'GroupLeft': case 'NotInGroup': if (sync.group) { sync.group = null; sync.playlist = null; tell('left', ''); } break;
    case 'GroupDoesNotExist': sync.group = null; tell('left', 'That group no longer exists.'); break;
    case 'LibraryAccessDenied': tell('message', 'Someone in the group can’t open this title.'); break;
    case 'UserJoined': if (sync.group) sync.group.people.push(String(d)); tell('message', `${d || 'Someone'} joined`); break;
    case 'UserLeft': if (sync.group) sync.group.people = sync.group.people.filter((x) => x !== d); tell('message', `${d || 'Someone'} left`); break;
    case 'StateUpdate': tell('state', d && d.State); break;
    case 'PlayQueue': {
      const it = ((d && d.Playlist) || [])[(d && d.PlayingItemIndex) || 0];
      if (it && it.ItemId) { sync.playlist = it.PlaylistItemId; tell('queue', it.ItemId.replace(/-/g, ''), (d.StartPositionTicks || 0) / TICKS, !!d.IsPlaying, d.Reason); }
      break;
    }
    default:
  }
}
