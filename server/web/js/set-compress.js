// Settings, Library: making old films and episodes smaller.
import { toast, bytes, when } from './ui.js';
import { B, bar, line, sw, ask } from './kit.js';
import { own, use, stale } from './api.js';
import { head, sep, para, cho, waiting } from './set-kit.js';

const KEEP = [[0, 'Don’t keep them'], [3, '3 days'], [7, '7 days'], [14, '14 days'], [30, '30 days']];
const STAGE = { trying: 'Trying a few pieces', compressing: 'Making it smaller', checking: 'Comparing it with the original' };
const words = (sec) => { const h = sec / 3600; return h < 1 ? 'less than an hour' : h < 48 ? `about ${Math.round(h)} hours` : `about ${Math.round(h / 24)} days`; };
const files = (n) => `${n.toLocaleString()} ${n === 1 ? 'file' : 'files'}`;
const SPEED = 4.5; // times as fast as playing, for the guess of how long it takes

async function save(what) { await own.put('compress', what); await stale('plundarr/compress'); }
async function turnOn(v) {
  if (v && !await ask('Make old files smaller?', 'Each original is replaced by the smaller file once that one is complete and looks the same. Originals are deleted after the days set here, and then can’t be brought back.', ['check', 'Turn on'], { keep: 'Not now' })) return;
  await save({ on: v });
}
async function back(x) {
  if (!await ask(`Put the original of ${x.name} back?`, 'The smaller file is deleted, and this one stays as it is from then on.', ['back', 'Put back'], { keep: 'Keep the smaller one' })) return;
  await own.post('compress/back', { file: x.file });
  await stale('plundarr/compress');
  toast('The original is back');
}
function now(d) {
  if (!d.there) return para('The compressor isn’t running, so nothing happens now.', '', 'var(--bad)');
  if (d.now) {
    const s = d.now.paused ? d.waiting || 'Waiting' : `${STAGE[d.now.stage] || ''}, ${Math.round(d.now.done * 100)}%${d.now.speed ? `, ${d.now.speed.toFixed(1)} times as fast as playing it` : ''}`;
    return line(null, d.now.name, s, `<span style="width: 180px">${bar(d.now.done * 100)}</span>`);
  }
  return line(null, !d.on ? 'Off' : d.waiting ? 'Waiting' : d.left ? 'Starting with the next one' : 'Everything is done', d.on ? d.waiting : 'Nothing is changed while this is off');
}
export const compress = {
  view() {
    const e = use('plundarr', 'compress', null, 3000), d = e.data;
    const top = head('Smaller files', 'Films and episodes in H.264 become HEVC, which takes less space and looks nearly the same. Sound, subtitles and what you watched stay as they are.');
    if (!d) return top + waiting(e);
    if (!d.installed) return top + para('This needs the compressor, a second container with access to the graphics chip. The example compose file shows how to add it.');
    return top
      + line(null, 'Make old files smaller', 'One at a time, and never while someone is watching', sw(d.on, 'Make old files smaller', turnOn))
      + line(null, 'Large HEVC files too', 'They become smaller as well, though less than H.264', sw(d.also, 'Large HEVC files too', (v) => save({ also: v })))
      + cho(null, 'Keep originals', 'To put one back if something isn’t right', d.keep, KEEP, (v) => save({ keep: v }))
      + sep('Now') + now(d)
      + line(null, 'Space saved', d.kept ? `The originals still take ${bytes(d.kept)} until they go` : files(d.done), `<span style="font-size: 16.5px; font-weight: 600">${bytes(d.saved)}</span>`)
      + line(null, 'Still to go', d.left ? `${bytes(d.leftSize)}, ${words(d.leftSeconds / SPEED)} of work while nobody watches` : 'Nothing', `<span style="font-size: 16.5px; font-weight: 600">${files(d.left)}</span>`)
      + (d.shared ? line(null, 'Still shared as torrents', 'They get their turn once the torrent is gone', `<span style="font-size: 16.5px; font-weight: 600">${files(d.shared)}</span>`) : '')
      + (d.asItIs ? line(null, 'Left as they are', 'They wouldn’t get much smaller without looking worse', `<span style="font-size: 16.5px; font-weight: 600">${files(d.asItIs)}</span>`) : '')
      + (d.recent.length ? sep('Done') + d.recent.map((x) => line(null, x.name, `${bytes(x.was)} became ${bytes(x.now)}, ${Math.round(100 - 100 * x.now / x.was)}% smaller · likeness ${Math.round(x.score)} of 100 · ${when(x.at)}`, x.back ? B('Put original back', 'height: 36px; padding: 0; font-size: 16px; font-weight: 500; white-space: nowrap', { f: () => back(x) }) : '')).join('') : '');
  },
};
