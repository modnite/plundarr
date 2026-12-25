// Settings, Library: where movies and shows are kept, what files are called, and what happens to them.
import { draw, toast, close, bytes, plural, debounce } from './ui.js';
import { bb, inp, pick, cols, line, sw, dialog, primary, cancel, rows, menu, choose, ask, gap } from './kit.js';
import { jf, arrs, use, stale } from './api.js';
import { S, loadLibrary, linked } from './data.js';
import { head, sep, goLine, cho, both, waiting, changes, saveBar, leaving, DIFFER, browse } from './set-kit.js';

const c = changes();
const N = 'config/naming', M = 'config/mediamanagement';
const RAD = ['radarr'], SON = ['sonarr'];
const inside = (p, root) => { const r = root.replace(/[\\/]+$/, ''); return p && (p.startsWith(r + '/') || p.startsWith(r + '\\')); };
const itemsOf = (s) => ((s === 'radarr' ? S.movies : S.shows) || []);

// ---- example names, asked from the servers while someone types
const ex = {};
const KEYS = { radarr: ['renameMovies', 'replaceIllegalCharacters', 'colonReplacementFormat', 'standardMovieFormat', 'movieFolderFormat'], sonarr: ['renameEpisodes', 'replaceIllegalCharacters', 'colonReplacementFormat', 'customColonReplacementFormat', 'multiEpisodeStyle', 'standardEpisodeFormat', 'dailyEpisodeFormat', 'animeEpisodeFormat', 'seriesFolderFormat', 'seasonFolderFormat', 'specialsFolderFormat'] };
const fetchEx = async (s, p) => { try { ex[s] = { ...await arrs[s].get('config/naming/examples', p) }; } catch (e) { ex[s] = { bad: e.message }; } draw(); };
const ask2 = { radarr: debounce(fetchEx, 350), sonarr: debounce(fetchEx, 350) };
const asked = {};
function example(s, k) {
  const p = {}; KEYS[s].forEach((f) => { const v = c.get(N, f, [s]); if (v !== undefined && v !== null) p[f] = v; });
  p[s === 'radarr' ? 'renameMovies' : 'renameEpisodes'] = true;
  const key = JSON.stringify(p);
  if (asked[s] !== key) { asked[s] = key; ask2[s](s, p); }
  return (ex[s] && (ex[s].bad || ex[s][k])) || '';
}
const format = (s, l, f, k) => inp(l, c.get(N, f, [s]), (v) => c.set(N, f, v, [s]), { help: example(s, k), x: 'overflow-wrap: anywhere' });

const COLON = { radarr: [['delete', 'Leave it out'], ['dash', 'Use a dash'], ['spaceDash', 'Use space dash'], ['spaceDashSpace', 'Use space dash space'], ['smart', 'Dash or space dash, whichever fits']], sonarr: [[0, 'Leave it out'], [1, 'Use a dash'], [2, 'Use space dash'], [3, 'Use space dash space'], [4, 'Dash or space dash, whichever fits'], [5, 'Your own']] };
const STYLE = [[0, 'S01E01-02-03'], [1, 'S01E01.S01E02.S01E03'], [2, 'S01E01E02E03'], [3, 'S01E01-E02-E03'], [4, 'S01E01-03'], [5, 'S01E01-E03']];
const TOKENS = { radarr: ['{Movie Title}', '{Movie CleanTitle}', '{Movie TitleThe}', '{Release Year}', '{Movie Collection}', '{Movie Certification}', '{ImdbId}', '{TmdbId}', '{Quality Full}', '{Quality Title}', '{Custom Formats}', '{MediaInfo Simple}', '{MediaInfo VideoCodec}', '{MediaInfo VideoDynamicRange}', '{MediaInfo AudioCodec}', '{MediaInfo AudioChannels}', '{Edition Tags}', '{Release Group}', '{Original Title}'], sonarr: ['{Series Title}', '{Series CleanTitle}', '{Series TitleYear}', '{season:00}', '{episode:00}', '{absolute:000}', '{Air-Date}', '{Episode Title}', '{Episode CleanTitle}', '{ImdbId}', '{TvdbId}', '{Quality Full}', '{Quality Title}', '{Custom Formats}', '{MediaInfo Simple}', '{MediaInfo VideoCodec}', '{MediaInfo VideoDynamicRange}', '{MediaInfo AudioCodec}', '{MediaInfo AudioChannels}', '{Release Group}', '{Original Title}'] };
// The words asked for most, by their own name; the others behind the last button.
const EASY = { radarr: [['Title', '{Movie Title}'], ['Year', '({Release Year})'], ['Collection', '{Movie Collection}'], ['Quality', '{Quality Full}'], ['Edition', '{Edition Tags}'], ['Release group', '{Release Group}'], ['Audio', '{MediaInfo AudioCodec}'], ['Video', '{MediaInfo VideoCodec}']], sonarr: [['Title', '{Series Title}'], ['Season', 'S{season:00}'], ['Episode', 'E{episode:00}'], ['Episode title', '{Episode Title}'], ['Quality', '{Quality Full}'], ['Release group', '{Release Group}'], ['Audio', '{MediaInfo AudioCodec}'], ['Video', '{MediaInfo VideoCodec}']] };
/** What the files of one kind are called, with the words that can go in it. */
function naming(s) {
  const f = s === 'radarr' ? 'standardMovieFormat' : 'standardEpisodeFormat', was = c.get(N, f, [s]), put = (x) => { c.set(N, f, `${c.get(N, f, [s]) || ''} ${x}`.trim(), [s]); };
  let kept = false;
  dialog(() => ({
    title: s === 'radarr' ? 'How movie files are named' : 'How episode files are named', w: 600,
    body: format(s, 'Name', f, s === 'radarr' ? 'movieExample' : 'singleEpisodeExample') + `<div style="margin: 14px 0 8px; font-size: 15px; font-weight: 500; color: var(--lt)">Add a word</div><div style="display: flex; flex-wrap: wrap; gap: 8px">${EASY[s].map(([n, x]) => bb('plus', n, { s: 38, f: () => put(x) })).join('')}${bb('', 'Another word', { s: 38, after: 'down', f: (e, el) => choose(el, TOKENS[s].map((x) => [x, x]), '', put, { w: 300 }) })}</div>`,
    foot: primary('check', 'Save', { f: async () => { const one = changesOf(s, f); await one(); kept = true; close(); toast('Saved'); } }) + cancel(),
  }), { closed: () => { if (!kept) { c.set(N, f, was, [s]); draw(); } } });
}
/** Saves a single format without touching other changes on the page. */
const changesOf = (s, f) => async () => { const v = c.get(N, f, [s]), now = await arrs[s].get(N); await arrs[s].put(`${N}/${now.id}`, { ...now, [f]: v }); await stale(`${s}/${N}`); c.set(N, f, v, [s]); };

function moreNaming() {
  const fm = (s, l, f, k) => (linked(s) ? format(s, l, f, k) : ''), M2 = linked('radarr'), S2 = linked('sonarr');
  dialog(() => ({
    title: 'More naming choices', w: 680,
    body: cols(2, fm('radarr', 'Movie folder', 'movieFolderFormat', 'movieFolderExample') + fm('sonarr', 'Daily episodes', 'dailyEpisodeFormat', 'dailyEpisodeExample') + fm('sonarr', 'Show folder', 'seriesFolderFormat', 'seriesFolderExample') + fm('sonarr', 'Anime episodes', 'animeEpisodeFormat', 'animeEpisodeExample')
      + (S2 ? inp('Season folder', c.get(N, 'seasonFolderFormat', SON), (v) => c.set(N, 'seasonFolderFormat', v, SON)) + inp('Specials folder', c.get(N, 'specialsFolderFormat', SON), (v) => c.set(N, 'specialsFolderFormat', v, SON)) : '')
      + (M2 ? pick(S2 ? 'Colons in movie titles' : 'Colons in titles', c.get(N, 'colonReplacementFormat', RAD), COLON.radarr, (v) => c.set(N, 'colonReplacementFormat', v, RAD)) : '')
      + (S2 ? pick(M2 ? 'Colons in show titles' : 'Colons in titles', c.get(N, 'colonReplacementFormat', SON), COLON.sonarr, (v) => c.set(N, 'colonReplacementFormat', v, SON)) + (c.get(N, 'colonReplacementFormat', SON) === 5 ? inp('Put this instead of a colon', c.get(N, 'customColonReplacementFormat', SON), (v) => c.set(N, 'customColonReplacementFormat', v, SON)) : '') + pick('Files with several episodes', c.get(N, 'multiEpisodeStyle', SON), STYLE, (v) => c.set(N, 'multiEpisodeStyle', v, SON)) : '')) + gap(12)
      + line(null, 'Replace characters a file name can’t have', 'When off, they are left out', sw(c.get(N, 'replaceIllegalCharacters'), 'Replace characters a file name can’t have', (v) => c.set(N, 'replaceIllegalCharacters', v))),
    foot: primary('check', 'Done', { f: () => close() }),
  }));
}
const DATES = [['none', 'When it was imported'], ['release', 'When it came out'], ['cinemas', 'When it was in cinemas']];
function moreFiles() {
  const s = (f, l, sub, on) => line(null, l, on && on.length < 2 ? sub : c.differs(M, f) ? DIFFER : sub, sw(c.get(M, f, on || both()), l, (v) => c.set(M, f, v, on || both())), { min: 44 });
  const R = linked('radarr'), T = linked('sonarr');
  dialog(() => ({
    title: 'More file choices', w: 580,
    body: s('deleteEmptyFolders', 'Delete empty folders', '') + (R ? s('createEmptyMovieFolders', 'Make folders for missing movies', '', RAD) : '') + (T ? s('createEmptySeriesFolders', 'Make folders for missing shows', '', SON) : '')
      + (R ? s('autoUnmonitorPreviouslyDownloadedMovies', 'Stop monitoring movies you delete', '', RAD) : '') + (T ? s('autoUnmonitorPreviouslyDownloadedEpisodes', 'Stop monitoring episodes you delete', '', SON) : '') + (R ? s('autoRenameFolders', 'Rename a movie’s folder with its title', '', RAD) : '')
      + s('skipFreeSpaceCheckWhenImporting', 'Import without checking free space', '') + s('enableMediaInfo', 'Read video details from files', '') + s('setPermissionsLinux', 'Set permissions on imported files', '') + gap(12)
      + cols(2, inp('Keep free on the disk', c.get(M, 'minimumFreeSpaceWhenImporting'), (v) => c.set(M, 'minimumFreeSpaceWhenImporting', v), { num: true, unit: 'MB' }) + (R ? pick(T ? 'Date on movie files' : 'Date on files', c.get(M, 'fileDate', RAD), DATES, (v) => c.set(M, 'fileDate', v, RAD)) : '') + (T ? pick(R ? 'Date on episode files' : 'Date on files', c.get(M, 'fileDate', SON), [['none', 'When it was imported'], ['localAirDate', 'When it aired, local time'], ['utcAirDate', 'When it aired, UTC']], (v) => c.set(M, 'fileDate', v, SON)) : '')
        + inp('Extra files to import', c.get(M, 'extraFileExtensions'), (v) => c.set(M, 'extraFileExtensions', v), { ph: 'srt,sub,nfo' }) + pick('Look at files again', c.get(M, 'rescanAfterRefresh'), [['always', 'After every refresh'], ['afterManual', 'After a refresh you start'], ['never', 'Never']], (v) => c.set(M, 'rescanAfterRefresh', v)) + (T ? pick('Wait for episode titles', c.get(M, 'episodeTitleRequired', SON), [['always', 'Always'], ['bulkSeasonReleases', 'Only for whole seasons'], ['never', 'Never']], (v) => c.set(M, 'episodeTitleRequired', v, SON)) : '')
        + inp('Folder permissions', c.get(M, 'chmodFolder'), (v) => c.set(M, 'chmodFolder', v)) + inp('Group', c.get(M, 'chownGroup'), (v) => c.set(M, 'chownGroup', v), { ph: 'Unchanged' })),
    foot: primary('check', 'Done', { f: () => close() }),
  }));
}

const bare = (p) => p.replace(/\/$/, '');
/** Jellyfin follows when it knows the folders by the same path. Gives back what to say when it can't. */
async function jellyfinToo(beside, add, drop) {
  if (!linked('jellyfin')) return '';
  const libs = await jf.get('Library/VirtualFolders').catch(() => []), all = libs.flatMap((l) => (l.Locations || []).map(bare));
  const lib = libs.find((l) => (l.Locations || []).some((x) => beside.includes(bare(x))));
  if (!lib || all.includes(bare(add))) return '';
  try { await jf.post('Library/VirtualFolders/Paths', { Name: lib.Name, PathInfo: { Path: add } }, { refreshLibrary: !drop }); } catch (e) { return 'Jellyfin can’t see that folder yet. Give its container the same folder, then add it in Jellyfin.'; }
  if (drop) for (const x of lib.Locations) if (bare(x) === bare(drop)) await jf.del('Library/VirtualFolders/Paths', { name: lib.Name, path: x, refreshLibrary: false });
  await stale('jellyfin/Library/VirtualFolders');
  return '';
}
/** Points a library at another folder: adds the new one, moves what is in the old one if asked, and forgets the old one. */
function changeFolder(s, f) {
  const l = itemsOf(s).filter((x) => inside(x.raw.path, f.path)), many = plural(l.length, s === 'radarr' ? 'movie' : 'show');
  let move = true, path = f.path;
  const go = async () => {
    const p = bare(path.trim());
    if (!p || p === bare(f.path)) { close(); return; }
    if (!(use(s, 'rootfolder').data || []).some((x) => bare(x.path) === p)) await arrs[s].post('rootfolder', { path: p });
    if (l.length) await arrs[s].put(s === 'radarr' ? 'movie/editor' : 'series/editor', { [s === 'radarr' ? 'movieIds' : 'seriesIds']: l.map((x) => x.id), rootFolderPath: p, moveFiles: move }, null, { timeout: 120000 });
    await arrs[s].del('rootfolder/' + f.id);
    const note = await jellyfinToo([bare(f.path)], p, f.path);
    await stale(s + '/rootfolder'); loadLibrary(s === 'radarr' ? 'movie' : 'show');
    close();
    if (note) toast(note, null, 12000);
    toast(l.length && move ? `Moving ${many} to the new folder` : 'Changed the folder');
  };
  dialog(() => ({
    title: s === 'radarr' ? 'Movies folder' : 'Shows folder', w: 500,
    body: inp('Folder', path, (v) => { path = v; }, { enter: go, r: bb('', 'Browse', { s: 40, x: 'background: none; margin-right: -12px', f: () => browse(s, path, 'Folder on the server', async (p) => { path = p; }) }) }) + gap(8)
      + (l.length ? line(null, `Move ${many} there too`, move ? 'Can take a while on another disk' : 'For when you have already moved the files yourself', sw(move, `Move ${many} there too`, (v) => { move = v; })) : ''),
    foot: primary('check', 'Change', { f: go }) + cancel(),
  }));
}
const newFolder = (s) => browse(s, '/', s === 'radarr' ? 'Add a movies folder' : 'Add a shows folder', async (p) => { await arrs[s].post('rootfolder', { path: p }); const note = await jellyfinToo((use(s, 'rootfolder').data || []).map((x) => bare(x.path)), p); await stale(s + '/rootfolder'); toast(note || 'Added', null, note ? 12000 : undefined); });
const removeFolder = async (s, f) => { const n = itemsOf(s).filter((x) => inside(x.raw.path, f.path)).length; if (!await ask('Stop using this folder?', n ? `${plural(n, s === 'radarr' ? 'movie is' : 'show is', s === 'radarr' ? 'movies are' : 'shows are')} still in it. Nothing is deleted, but new files for them would have no folder on the list.` : 'Nothing on the disk is deleted.', ['x', 'Stop using it'], { keep: 'Keep it' })) return; await arrs[s].del('rootfolder/' + f.id); await stale(s + '/rootfolder'); };

async function artwork(on) {
  for (const s of both()) { const l = await arrs[s].get('metadata'), x = l.find((y) => /xbmc|kodi/i.test(y.implementation + y.implementationName)) || l[0]; for (const y of l) if (on ? y === x : y.enable) await arrs[s].put('metadata/' + y.id, { ...y, enable: on }); }
  await stale(...both().map((s) => s + '/metadata'));
}
function bin() {
  let start = c.get(M, 'recycleBin') || '/', days = c.get(M, 'recycleBinCleanupDays');
  browse(both()[0], start, 'Recycle bin', async (p) => { c.set(M, 'recycleBin', p); c.set(M, 'recycleBinCleanupDays', days || 0); }, () => gap(12) + inp('Empty it after', days, (v) => { days = v; }, { num: true, unit: 'days', help: '0 keeps deleted files until you remove them' }));
}

const LEAVE = ['folders and naming', '#/settings/folders', c.save, c.drop];
export const folders = {
  close() { leaving(c.dirty(), ...LEAVE); },
  view() {
    const f = both().map((s) => [s, use(s, 'rootfolder', null, 60000)]), n = both().flatMap((s) => [use(s, N, null, 60000), use(s, M, null, 60000)]), md = both().map((s) => use(s, 'metadata', null, 60000)), one = f.map(([, e]) => (e.data || []).length);
    const wait = waiting(...f.map((x) => x[1]), ...n);
    const ren = (s) => (s === 'radarr' ? 'renameMovies' : 'renameEpisodes'), renOn = both().map((s) => c.get(N, ren(s), [s])), rb = c.get(M, 'recycleBin'), days = c.get(M, 'recycleBinCleanupDays');
    const addB = bb('plus', 'Add folder', { f: both().length > 1 ? (e, el) => menu(el, 220, () => rows([['film', 'For movies', () => newFolder('radarr')], ['tv', 'For shows', () => newFolder('sonarr')]]), { align: 'right' }) : () => newFolder(both()[0]) });
    const file = (s, l, k) => (linked(s) ? line(null, l, example(s, k) || c.get(N, s === 'radarr' ? 'standardMovieFormat' : 'standardEpisodeFormat', [s]), bb('', 'Change', { l: `Change how ${l.toLowerCase()} are named`, f: () => naming(s) })) : '');
    return head('Folders and naming', '', addB) + (wait || f.flatMap(([s, e], i) => e.data.map((x) => {
      const l = itemsOf(s).filter((y) => inside(y.raw.path, x.path)).length;
      return line(s === 'radarr' ? 'film' : 'tv', s === 'radarr' ? 'Movies' : 'Shows', [x.path, one[i] > 1 ? plural(l, s === 'radarr' ? 'movie' : 'show') : '', x.accessible === false ? 'can’t be reached' : x.freeSpace ? bytes(x.freeSpace) + ' free' : ''].filter(Boolean).join(' · '), (one[i] > 1 ? bb('', 'Stop using it', { l: 'Stop using ' + x.path, f: () => removeFolder(s, x) }) : '') + bb('', 'Change', { l: 'Change ' + x.path, f: () => changeFolder(s, x) }), x.accessible === false ? { sc: 'var(--bad)' } : {});
    })).join('')
      + line('folder', 'Files you already have', 'Match and add what is already in these folders', '', { h: '#/files' })
      + sep('File names') + line(null, 'Rename files', renOn.length > 1 && renOn[0] !== renOn[1] ? DIFFER : 'When off, files keep the name they were downloaded with', sw(renOn[0], 'Rename files', (v) => both().forEach((s) => c.set(N, ren(s), v, [s]))))
      + file('radarr', 'Movies', 'movieExample') + file('sonarr', 'Episodes', 'singleEpisodeExample')
      + sep('Files') + line(null, 'Link instead of copy', c.differs(M, 'copyUsingHardlinks') ? DIFFER : 'Saves space while a torrent is still seeding', sw(c.get(M, 'copyUsingHardlinks'), 'Link instead of copy', (v) => c.set(M, 'copyUsingHardlinks', v)))
      + line(null, 'Import subtitles and extra files', c.differs(M, 'importExtraFiles') ? DIFFER : '', sw(c.get(M, 'importExtraFiles'), 'Import subtitles and extra files', (v) => c.set(M, 'importExtraFiles', v)))
      + cho(null, 'Recycle bin', c.differs(M, 'recycleBin') ? DIFFER : rb ? (days ? `Deleted files wait here for ${plural(days, 'day')}` : 'Deleted files wait here until you remove them') : 'Deleted files are gone at once', rb ? 1 : 0, [[0, 'Off'], [1, rb || 'Choose a folder']], (v) => { if (v) bin(); else c.set(M, 'recycleBin', ''); }, { text: rb || 'Off' })
      + line(null, 'Save artwork and info next to files', 'Jellyfin does not need this', sw(md.some((e) => (e.data || []).some((x) => x.enable)), 'Save artwork and info next to files', artwork))
      + goLine('More naming choices', 'Folder names, daily and anime episodes, colons', moreNaming) + goLine('More file choices', 'Empty folders, permissions, free space, file dates', moreFiles) + saveBar(c.dirty(), c.save, c.drop));
  },
};
