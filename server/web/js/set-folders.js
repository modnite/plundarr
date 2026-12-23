// Settings, Library: where movies and shows are kept, what files are called, and what happens to them.
import { esc, draw, toast, close, bytes, plural, debounce } from './ui.js';
import { grow, outl, inp, pick, val, cols, line, sw, dialog, primary, rows, menu, ask, lab } from './kit.js';
import { jf, arrs, use, stale } from './api.js';
import { S, loadLibrary, linked } from './data.js';
import { head, sep, gap, add, goLine, both, waiting, changes, saveB, leaving, DIFFER, browse } from './set-kit.js';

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
  const v = ex[s] && (ex[s].bad || ex[s][k]);
  return `<p style="margin: 8px 0 0; font-size: 14px; line-height: 20px; color: var(--mut); overflow-wrap: anywhere; min-height: 20px">${v ? (ex[s].bad ? '' : 'Example: ') + esc(v) : ''}</p>`;
}

const format = (s, l, f, k, o = {}) => `<div style="padding: ${o.pad || '16px 0 0'}">${inp(l, c.get(N, f, [s]), (v) => c.set(N, f, v, [s]), o)}${example(s, k)}</div>`;

const COLON = { radarr: [['delete', 'Leave it out'], ['dash', 'Use a dash'], ['spaceDash', 'Use space dash'], ['spaceDashSpace', 'Use space dash space'], ['smart', 'Dash or space dash, whichever fits']], sonarr: [[0, 'Leave it out'], [1, 'Use a dash'], [2, 'Use space dash'], [3, 'Use space dash space'], [4, 'Dash or space dash, whichever fits'], [5, 'Your own']] };
const STYLE = [[0, 'S01E01-02-03'], [1, 'S01E01.S01E02.S01E03'], [2, 'S01E01E02E03'], [3, 'S01E01-E02-E03'], [4, 'S01E01-03'], [5, 'S01E01-E03']];
const TOKENS = { radarr: ['{Movie Title}', '{Movie CleanTitle}', '{Movie TitleThe}', '{Release Year}', '{Movie Collection}', '{Movie Certification}', '{ImdbId}', '{TmdbId}', '{Quality Full}', '{Quality Title}', '{Custom Formats}', '{MediaInfo Simple}', '{MediaInfo VideoCodec}', '{MediaInfo VideoDynamicRange}', '{MediaInfo AudioCodec}', '{MediaInfo AudioChannels}', '{Edition Tags}', '{Release Group}', '{Original Title}'], sonarr: ['{Series Title}', '{Series CleanTitle}', '{Series TitleYear}', '{season:00}', '{episode:00}', '{absolute:000}', '{Air-Date}', '{Episode Title}', '{Episode CleanTitle}', '{ImdbId}', '{TvdbId}', '{Quality Full}', '{Quality Title}', '{Custom Formats}', '{MediaInfo Simple}', '{MediaInfo VideoCodec}', '{MediaInfo VideoDynamicRange}', '{MediaInfo AudioCodec}', '{MediaInfo AudioChannels}', '{Release Group}', '{Original Title}'] };
const words = (s, f) => ({ r: `<span class="onfocus">${outlSmall('Add a word', (e, el) => menu(el, 280, () => rows(TOKENS[s].map((x) => [null, x, () => c.set(N, f, `${c.get(N, f, [s]) || ''} ${x}`.trim(), [s])])), { align: 'right' }))}</span>` });
const outlSmall = (s, f) => outl('', s, { s: 30, p: 12, f });

function moreNaming() {
  dialog(() => ({
    title: 'More naming choices', w: 680, sub: 'These are kept with the other changes on the page. Press Save changes there when you are done.',
    body: (linked('radarr') ? lab('Movies') + format('radarr', 'Movie folder', 'movieFolderFormat', 'movieFolderExample', { pad: '10px 0 0', ...words('radarr', 'movieFolderFormat') }) + gap(12) + pick('Colons in titles', c.get(N, 'colonReplacementFormat', RAD), COLON.radarr, (v) => c.set(N, 'colonReplacementFormat', v, RAD)) + gap(22) : '')
      + (linked('sonarr') ? lab('Shows') + format('sonarr', 'Daily episodes', 'dailyEpisodeFormat', 'dailyEpisodeExample', { pad: '10px 0 0', ...words('sonarr', 'dailyEpisodeFormat') }) + format('sonarr', 'Anime episodes', 'animeEpisodeFormat', 'animeEpisodeExample', words('sonarr', 'animeEpisodeFormat'))
        + format('sonarr', 'Show folder', 'seriesFolderFormat', 'seriesFolderExample', words('sonarr', 'seriesFolderFormat')) + `<div style="padding-top: 16px">${cols(2, inp('Season folder', c.get(N, 'seasonFolderFormat', SON), (v) => c.set(N, 'seasonFolderFormat', v, SON)) + inp('Specials folder', c.get(N, 'specialsFolderFormat', SON), (v) => c.set(N, 'specialsFolderFormat', v, SON))
          + pick('Files with several episodes', c.get(N, 'multiEpisodeStyle', SON), STYLE, (v) => c.set(N, 'multiEpisodeStyle', v, SON)) + pick('Colons in titles', c.get(N, 'colonReplacementFormat', SON), COLON.sonarr, (v) => c.set(N, 'colonReplacementFormat', v, SON)) + (c.get(N, 'colonReplacementFormat', SON) === 5 ? inp('Put this instead of a colon', c.get(N, 'customColonReplacementFormat', SON), (v) => c.set(N, 'customColonReplacementFormat', v, SON)) : ''))}</div>` : '') + gap(8)
      + line(null, 'Replace characters a file name can’t have', 'When off, they are left out', sw(c.get(N, 'replaceIllegalCharacters'), 'Replace characters a file name can’t have', (v) => c.set(N, 'replaceIllegalCharacters', v)), { last: 1 }),
    foot: grow + primary('', 'Done', { f: () => close() }),
  }));
}
const DATES = [['none', 'When it was imported'], ['release', 'When it came out'], ['cinemas', 'When it was in cinemas']];
function moreFiles() {
  const s = (f, l, sub, on, o = {}) => line(null, l, on && on.length < 2 ? sub : c.differs(M, f) ? DIFFER : sub, sw(c.get(M, f, on || both()), l, (v) => c.set(M, f, v, on || both())), { min: sub ? 60 : 52, ...o });
  dialog(() => ({
    title: 'More file choices', w: 640, sub: 'These are kept with the other changes on the page. Press Save changes there when you are done.',
    body: s('deleteEmptyFolders', 'Delete empty folders', 'After a movie or show has lost its last file')
      + (linked('radarr') ? s('createEmptyMovieFolders', 'Make folders for missing movies', '', RAD) + s('autoRenameFolders', 'Rename a movie’s folder when its title changes', '', RAD) + s('autoUnmonitorPreviouslyDownloadedMovies', 'Stop monitoring movies whose file you delete', '', RAD) : '')
      + (linked('sonarr') ? s('createEmptySeriesFolders', 'Make folders for missing shows', '', SON) + s('autoUnmonitorPreviouslyDownloadedEpisodes', 'Stop monitoring episodes whose file you delete', '', SON) : '')
      + s('skipFreeSpaceCheckWhenImporting', 'Import without checking free space', 'Only for disks that report it wrong') + s('enableMediaInfo', 'Read video details from files', 'Codec, languages and resolution') + s('setPermissionsLinux', 'Set permissions on imported files', 'Linux only') + gap(12)
      + cols(2, inp('Folder permissions', c.get(M, 'chmodFolder'), (v) => c.set(M, 'chmodFolder', v)) + inp('Group', c.get(M, 'chownGroup'), (v) => c.set(M, 'chownGroup', v), { ph: 'Unchanged' }) + inp('Keep free on the disk', c.get(M, 'minimumFreeSpaceWhenImporting'), (v) => c.set(M, 'minimumFreeSpaceWhenImporting', v), { num: true, unit: 'MB' }) + inp('Extra files to import', c.get(M, 'extraFileExtensions'), (v) => c.set(M, 'extraFileExtensions', v), { ph: 'srt,sub,nfo' })
        + pick('Look at files again after a refresh', c.get(M, 'rescanAfterRefresh'), [['always', 'Always'], ['afterManual', 'After a refresh you start'], ['never', 'Never']], (v) => c.set(M, 'rescanAfterRefresh', v)) + (linked('radarr') ? pick('Date on movie files', c.get(M, 'fileDate', RAD), DATES, (v) => c.set(M, 'fileDate', v, RAD)) : '') + (linked('sonarr') ? pick('Date on episode files', c.get(M, 'fileDate', SON), [['none', 'When it was imported'], ['localAirDate', 'When it aired, local time'], ['utcAirDate', 'When it aired, UTC']], (v) => c.set(M, 'fileDate', v, SON)) + pick('Wait for episode titles', c.get(M, 'episodeTitleRequired', SON), [['always', 'Always'], ['bulkSeasonReleases', 'Only for whole seasons'], ['never', 'Never']], (v) => c.set(M, 'episodeTitleRequired', v, SON)) : '')),
    foot: grow + primary('', 'Done', { f: () => close() }),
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
  let move = true;
  browse(s, f.path, s === 'radarr' ? 'Movies folder' : 'Shows folder', async (p) => {
    if (p.replace(/\/$/, '') === f.path.replace(/\/$/, '')) return;
    if (!(use(s, 'rootfolder').data || []).some((x) => x.path.replace(/\/$/, '') === p)) await arrs[s].post('rootfolder', { path: p });
    if (l.length) await arrs[s].put(s === 'radarr' ? 'movie/editor' : 'series/editor', { [s === 'radarr' ? 'movieIds' : 'seriesIds']: l.map((x) => x.id), rootFolderPath: p, moveFiles: move }, null, { timeout: 120000 });
    await arrs[s].del('rootfolder/' + f.id);
    const note = await jellyfinToo([bare(f.path)], p, f.path);
    await stale(s + '/rootfolder'); loadLibrary(s === 'radarr' ? 'movie' : 'show');
    if (note) toast(note, null, 12000);
    toast(l.length && move ? `Moving ${many} to the new folder` : 'Changed the folder');
  }, () => (l.length ? line(null, `Move ${many} there too`, move ? 'Can take a while on another disk' : 'Choose this off when you have already moved the files yourself', sw(move, `Move ${many} there too`, (v) => { move = v; }), { last: 1 }) : ''));
}
const newFolder = (s) => browse(s, '/', s === 'radarr' ? 'Add a movies folder' : 'Add a shows folder', async (p) => { await arrs[s].post('rootfolder', { path: p }); const note = await jellyfinToo((use(s, 'rootfolder').data || []).map((x) => bare(x.path)), p); await stale(s + '/rootfolder'); toast(note || 'Added', null, note ? 12000 : undefined); });
const removeFolder = async (s, f) => { const n = itemsOf(s).filter((x) => inside(x.raw.path, f.path)).length; if (!await ask('Stop using this folder?', n ? `${plural(n, s === 'radarr' ? 'movie is' : 'show is', s === 'radarr' ? 'movies are' : 'shows are')} still in it. Nothing is deleted, but new files for them would have no folder on the list.` : 'Nothing on the disk is deleted.', 'Stop using it')) return; await arrs[s].del('rootfolder/' + f.id); await stale(s + '/rootfolder'); };

async function artwork(on) {
  for (const s of both()) { const l = await arrs[s].get('metadata'), x = l.find((y) => /xbmc|kodi/i.test(y.implementation + y.implementationName)) || l[0]; for (const y of l) if (on ? y === x : y.enable) await arrs[s].put('metadata/' + y.id, { ...y, enable: on }); }
  await stale(...both().map((s) => s + '/metadata'));
}
function bin() {
  let start = c.get(M, 'recycleBin') || '/', days = c.get(M, 'recycleBinCleanupDays');
  browse(both()[0], start, 'Recycle bin', async (p) => { c.set(M, 'recycleBin', p); c.set(M, 'recycleBinCleanupDays', days || 0); }, () => gap(12) + inp('Empty it after', days, (v) => { days = v; }, { num: true, unit: 'days', help: '0 keeps deleted files until you remove them' }));
}

export const folders = {
  close() { leaving(c, 'Folders and naming', '#/settings/folders'); },
  view() {
    const f = both().map((s) => [s, use(s, 'rootfolder', null, 60000)]), n = both().flatMap((s) => [use(s, N, null, 60000), use(s, M, null, 60000)]), md = both().map((s) => use(s, 'metadata', null, 60000)), one = f.map(([, e]) => (e.data || []).length);
    const wait = waiting(...f.map((x) => x[1]), ...n);
    const ren = (s) => (s === 'radarr' ? 'renameMovies' : 'renameEpisodes'), renOn = both().map((s) => c.get(N, ren(s), [s])), rb = c.get(M, 'recycleBin'), days = c.get(M, 'recycleBinCleanupDays');
    return head('Folders and naming', '', saveB(c)) + (wait || f.flatMap(([s, e], i) => e.data.map((x) => {
      const l = itemsOf(s).filter((y) => inside(y.raw.path, x.path)).length;
      return line(s === 'radarr' ? 'film' : 'tv', s === 'radarr' ? 'Movies' : 'Shows', [x.path, plural(l, s === 'radarr' ? 'movie' : 'show'), x.accessible === false ? 'can’t be reached' : x.freeSpace ? bytes(x.freeSpace) + ' free' : ''].filter(Boolean).join(' · '), outl('', 'Change', { s: 40, p: 16, f: one[i] > 1 ? (e2, el) => menu(el, 240, () => rows([['folder', 'Use another folder', () => changeFolder(s, x)], ['trash', 'Stop using this one', () => removeFolder(s, x)]]), { align: 'right' }) : () => changeFolder(s, x) }));
    })).join('')
      + `<div style="padding-top: 6px">${add('Add folder', both().length > 1 ? (e, el) => menu(el, 220, () => rows([['film', 'For movies', () => newFolder('radarr')], ['tv', 'For shows', () => newFolder('sonarr')]])) : () => newFolder(both()[0]))}</div>`
      + sep('File names') + line(null, 'Rename files', renOn.length > 1 && renOn[0] !== renOn[1] ? DIFFER : 'When off, files keep the name they were downloaded with', sw(renOn[0], 'Rename files', (v) => both().forEach((s) => c.set(N, ren(s), v, [s]))))
      + (linked('radarr') ? format('radarr', 'Movies', 'standardMovieFormat', 'movieExample', { pad: linked('sonarr') ? '16px 0 0' : '16px 0 18px', ...words('radarr', 'standardMovieFormat') }) : '') + (linked('sonarr') ? format('sonarr', 'Episodes', 'standardEpisodeFormat', 'singleEpisodeExample', { pad: '16px 0 18px', ...words('sonarr', 'standardEpisodeFormat') }) : '')
      + goLine('More naming choices', 'Folder names, daily and anime episodes, colons, multi-episode style', moreNaming)
      + sep('Files') + line(null, 'Link instead of copy', c.differs(M, 'copyUsingHardlinks') ? DIFFER : 'Saves space while a torrent is still seeding', sw(c.get(M, 'copyUsingHardlinks'), 'Link instead of copy', (v) => c.set(M, 'copyUsingHardlinks', v)))
      + line(null, 'Import subtitles and extra files', c.differs(M, 'importExtraFiles') ? DIFFER : '', sw(c.get(M, 'importExtraFiles'), 'Import subtitles and extra files', (v) => c.set(M, 'importExtraFiles', v)))
      + line(null, 'Recycle bin', c.differs(M, 'recycleBin') ? DIFFER : rb ? (days ? `Deleted files wait here for ${plural(days, 'day')}` : 'Deleted files wait here until you remove them') : 'Off. Deleted files are gone at once.', val(rb ? 1 : 0, [[0, 'Off'], [1, rb || 'Choose a folder']], (v) => { if (v) bin(); else c.set(M, 'recycleBin', ''); }, { l: 'Recycle bin', text: rb || 'Off', w: 280 }))
      + line(null, 'Save artwork and info next to files', 'Jellyfin does not need this', sw(md.some((e) => (e.data || []).some((x) => x.enable)), 'Save artwork and info next to files', artwork))
      + goLine('More file choices', 'Empty folders, permissions, free space, file dates', moreFiles) + goLine('Files you already have', 'Match and add what is already in these folders', () => { location.hash = '#/files'; }, { last: 1 }));
  },
};

