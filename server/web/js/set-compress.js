// Settings, Library: making old films and episodes smaller.
import { toast, bytes, when } from './ui.js';
import { B, bar, line, sw, ask } from './kit.js';
import { own, use, stale } from './api.js';
import { head, sep, para, cho, waiting } from './set-kit.js';

const KEEP = [[0, 'Don’t keep them'], [3, '3 days'], [7, '7 days'], [14, '14 days'], [30, '30 days']];
const STAGE = { trying: 'Trial', compressing: 'Compressing', checking: 'Checking' };
const words = (sec) => { const h = sec / 3600; return h < 1 ? 'under 1 hour' : h < 48 ? `${Math.round(h)} hours` : `${Math.round(h / 24)} days`; };
const files = (n) => `${n.toLocaleString()} ${n === 1 ? 'file' : 'files'}`;
const SPEED = 5.5; // times as fast as playing, all files together, for the guess of how long it takes

async function save(what) { await own.put('compress', what); await stale('plundarr/compress'); }
async function turnOn(v, keep) {
  if (v && !await ask('Make old files smaller?', keep ? `Originals are deleted for good after ${keep} days.` : 'Originals are deleted for good at once.', ['check', 'Turn on'], { keep: 'Not now' })) return;
  await save({ on: v });
}
async function back(x) {
  if (!await ask(`Put the original of ${x.name} back?`, 'The smaller file is deleted.', ['back', 'Put back'], { keep: 'Keep the smaller one' })) return;
  await own.post('compress/back', { file: x.file });
  await stale('plundarr/compress');
  toast('The original is back');
}
function now(d) {
  if (!d.there) return para('Compressor not running', '', 'var(--bad)');
  if (d.now.length) return d.now.map((x) => line(null, x.name, x.stage === 'used' ? 'Waiting, being played' : x.paused ? d.waiting || 'Waiting' : `${STAGE[x.stage] || ''}, ${Math.round(x.done * 100)}%${x.speed ? `, ${x.speed.toFixed(1)}×` : ''}`, `<span style="width: min(180px, 30vw)">${bar(x.stage === 'used' ? 100 : x.done * 100)}</span>`)).join('');
  return line(null, !d.on ? 'Off' : d.waiting ? 'Waiting' : d.left ? 'Starting' : 'All done', d.on ? d.waiting : '');
}
export const compress = {
  view() {
    const e = use('plundarr', 'compress', null, 3000), d = e.data;
    const top = head('Smaller files');
    if (!d) return top + waiting(e);
    if (!d.installed) return top + para('Compressor not installed');
    return top
      + line(null, 'H.264 to HEVC', '', sw(d.on, 'H.264 to HEVC', (v) => turnOn(v, d.keep)))
      + line(null, 'Large HEVC files too', '', sw(d.also, 'Large HEVC files too', (v) => save({ also: v })))
      + cho(null, 'Keep originals', '', d.keep, KEEP, (v) => save({ keep: v }))
      + sep('Now') + now(d)
      + line(null, 'Space saved', d.kept ? `${files(d.done)} · ${bytes(d.kept)} in kept originals` : files(d.done), `<span style="font-size: 16.5px; font-weight: 600">${bytes(d.saved)}</span>`)
      + line(null, 'To do', d.left ? `${bytes(d.leftSize)} · ${words(d.leftSeconds / SPEED)}` : '', `<span style="font-size: 16.5px; font-weight: 600">${files(d.left)}</span>`)
      + (d.shared ? line(null, 'Waiting for torrents', '', `<span style="font-size: 16.5px; font-weight: 600">${files(d.shared)}</span>`) : '')
      + (d.asItIs ? line(null, 'Skipped', '', `<span style="font-size: 16.5px; font-weight: 600">${files(d.asItIs)}</span>`) : '')
      + (d.recent.length ? sep('Done') + d.recent.map((x) => line(null, x.name, `${bytes(x.was)} to ${bytes(x.now)} · ${Math.round(x.score)} of 100 · ${when(x.at)}`, x.back ? B('Restore', 'height: 36px; padding: 0; font-size: 16px; font-weight: 500; white-space: nowrap', { f: () => back(x) }) : '')).join('') : '');
  },
};
