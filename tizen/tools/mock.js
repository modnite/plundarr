// Test bench: serves the built app on :8080 plus fake Radarr (:7878), Sonarr (:8989) and Jellyfin (:8096)
// with made-up titles, so the TV app can be driven in a desktop browser. Not shipped.
const http = require('http');
const fs = require('fs');
const path = require('path');
const url = require('url');

const WWW = path.join(__dirname, '..', 'build', 'www');
const VIDEO = path.join(__dirname, 'media', 'test.mp4');
const KEY = process.env.MOCK_KEY || 'testkey';   // the Android app wants a 32-character key

const MOVIES = [
  ['The Long Voyage', 2021, true], ['Harbor Lights', 2019, true], ['Salt and Rope', 2023, true], ['Midnight Tide', 2022, false],
  ['Cannon Bay', 2018, true], ['The Map Room', 2020, true], ['Northern Reach', 2024, false], ['Quiet Waters', 2017, true],
  ['Gold Coast Run', 2021, true], ['Lantern Island', 2016, true], ['Storm Season', 2025, false], ['The Last Galleon', 2015, true],
].map((m, i) => ({
  id: i + 1, title: m[0], year: m[1], hasFile: m[2], monitored: true, isAvailable: true, tmdbId: 1000 + i,
  overview: 'A crew sets out across open water in search of something they lost years ago. Made-up summary for testing the TV layout, long enough to wrap onto a second and third line on the screen.',
  runtime: 96 + i * 3, certification: 'PG-13', genres: ['Adventure', 'Drama'], ratings: { imdb: { value: 6.5 + (i % 3) / 2 } },
  sizeOnDisk: m[2] ? 4.2e9 : 0, added: '2026-11-' + String(10 + i).padStart(2, '0') + 'T10:00:00Z',
  images: [{ coverType: 'poster', remoteUrl: 'http://localhost:8080/poster/' + encodeURIComponent(m[0]) }, { coverType: 'fanart', remoteUrl: 'http://localhost:8080/fanart/' + i }],
}));
// Two made-up collections, one with a movie that isn't in the library.
const COLLECTIONS = [
  { id: 1, tmdbId: 7001, title: 'The Voyage Collection', members: [0, 1, 2], extra: { title: 'The Voyage Home', year: 2026, tmdbId: 7101 } },
  { id: 2, tmdbId: 7002, title: 'Cannon Bay Collection', members: [4, 5] },
];
// Every file is a Bluray except two cam/telesync copies (the upgrade feature's test case).
MOVIES.forEach((m, i) => {
  if (!m.hasFile) return;
  const q = i === 0 ? { id: 25, name: 'CAM', source: 'cam', resolution: 0 } : i === 4 ? { id: 26, name: 'TELESYNC', source: 'telesync', resolution: 0 } : { id: 7, name: 'Bluray-1080p', source: 'bluray', resolution: 1080 };
  m.movieFile = { id: 100 + i, quality: { quality: q, revision: { version: 1 } }, size: m.sizeOnDisk };
});
// Upgrade test: movie 1 has a better release Radarr refuses only because upgrades are off; movie 5 has none.
const grabbed = [];
const refreshedAt = { radarr: Date.now(), sonarr: Date.now() };
let commandIds = 0;
function releasesFor(id) {
  const rel = (title, q, rejections, weight) => ({ guid: 'g-' + id + '-' + weight, indexerId: 7, title, releaseWeight: weight, downloadAllowed: true,
    quality: { quality: q }, rejections, rejected: rejections.length > 0, size: 2e9, protocol: 'usenet' });
  if (id === 1) return [
    rel('The.Long.Voyage.2021.2160p.WEB-DL', { name: 'WEBDL-2160p', source: 'webdl' }, ['14.0 GB is too big', 'WEBDL-2160p is not wanted in profile'], 1),
    rel('The.Long.Voyage.2021.1080p.WEBRip.x265-GRP', { name: 'WEBRip-1080p', source: 'webrip' }, ['Existing file and the Quality profile does not allow upgrades'], 2),
    rel('The.Long.Voyage.2021.720p.WEBRip', { name: 'WEBRip-720p', source: 'webrip' }, ['Existing file and the Quality profile does not allow upgrades'], 5),
    rel('The.Long.Voyage.2021.CAM', { name: 'CAM', source: 'cam' }, ['CAM is not wanted in profile'], 9),
  ];
  return [rel('Cannon.Bay.2018.TS', { name: 'TELESYNC', source: 'telesync' }, ['Existing file on disk is of equal or higher preference: TELESYNC v1'], 1)];
}
COLLECTIONS.forEach((c) => c.members.forEach((i) => { MOVIES[i].collection = { title: c.title, tmdbId: c.tmdbId }; }));
function collectionJson(c) {
  const movies = c.members.map((i) => MOVIES[i]).map((m) => ({ tmdbId: m.tmdbId, title: m.title, year: m.year, overview: m.overview, images: m.images }));
  if (c.extra) movies.push(Object.assign({ overview: 'Not in the library yet.', images: [{ coverType: 'poster', remoteUrl: 'http://localhost:8080/poster/' + encodeURIComponent(c.extra.title) }] }, c.extra));
  return { id: c.id, tmdbId: c.tmdbId, title: c.title, overview: 'Every film of ' + c.title.replace(/ Collection$/, '') + ', made up for testing.', monitored: false, movies,
    images: [{ coverType: 'poster', remoteUrl: 'http://localhost:8080/poster/' + encodeURIComponent(c.title) }, { coverType: 'fanart', remoteUrl: 'http://localhost:8080/fanart/' + (30 + c.id) }] };
}
const SERIES = ['Deckhands', 'The Lighthouse Keepers', 'Port Royal Nights', 'Tidewater', 'Crow\'s Nest', 'Anchor Street'].map((t, i) => ({
  id: i + 1, title: t, year: 2015 + i, monitored: true, tvdbId: 5000 + i, network: 'HBO', seasonCount: 2,
  overview: 'A made-up series about people who live and work by the sea, for testing.',
  statistics: { episodeFileCount: 10 - i, episodeCount: 12, sizeOnDisk: 2e10 }, added: '2026-10-' + String(10 + i).padStart(2, '0') + 'T10:00:00Z',
  images: [{ coverType: 'poster', remoteUrl: 'http://localhost:8080/poster/' + encodeURIComponent(t) }, { coverType: 'fanart', remoteUrl: 'http://localhost:8080/fanart/' + (i + 20) }],
}));

function send(res, code, body, type) {
  res.writeHead(code, {
    'Content-Type': type || 'application/json',
    'Access-Control-Allow-Origin': '*',
    'Access-Control-Allow-Headers': '*',
    'Access-Control-Allow-Methods': 'GET,POST,PUT,DELETE,OPTIONS',
  });
  res.end(typeof body === 'string' || Buffer.isBuffer(body) ? body : JSON.stringify(body));
}

function readBody(req) {
  return new Promise((r) => { let b = ''; req.on('data', (c) => { b += c; }); req.on('end', () => { try { r(JSON.parse(b || 'null')); } catch (e) { r(null); } }); });
}

function arr(service, port) {
  const lib = service === 'radarr' ? MOVIES : SERIES;
  http.createServer(async (req, res) => {
    if (req.method === 'OPTIONS') return send(res, 204, '');
    const u = url.parse(req.url, true);
    const p = u.pathname.replace(/^\/api\/v3\//, '');
    // Test hooks (no key): /mock/grab?id=7 puts that title in the queue, /mock/import?id=7 finishes it.
    if (p === '/mock/grab') {
      const it = lib.find((x) => x.id === Number(u.query.id));
      grabbed.push({ svc: service, id: 100 + grabbed.length, movieId: it.id, movie: it, series: it, episode: { seasonNumber: 1, episodeNumber: 1, title: 'Pilot' }, title: it.title + '.1080p', size: 2e9, sizeleft: 2e9, status: 'downloading', timeleft: '00:05:00', trackedDownloadState: 'downloading', at: Date.now() });
      return send(res, 200, { ok: true });
    }
    if (p === '/mock/import') {
      const i = grabbed.findIndex((g) => g.svc === service && g.movieId === Number(u.query.id));
      if (i >= 0) grabbed.splice(i, 1);
      const it = lib.find((x) => x.id === Number(u.query.id));
      if (it) { it.hasFile = true; if (it.statistics) it.statistics.episodeFileCount = it.statistics.episodeCount; }
      return send(res, 200, { ok: true });
    }
    if (req.headers['x-api-key'] !== KEY) return send(res, 401, { message: 'Unauthorized' });
    if (p === 'system/status') return send(res, 200, { version: '5.0' });
    if (p === 'movie' || p === 'series') {
      if (req.method === 'POST') { const b = await readBody(req); b.id = lib.length + 1; lib.push(b); return send(res, 201, b); }
      return send(res, 200, lib);
    }
    if (/^(movie|series)\/\d+$/.test(p) && req.method === 'PUT') {
      const b = await readBody(req); const i = lib.findIndex((x) => x.id === b.id); lib[i] = b; return send(res, 202, b);
    }
    if (service === 'radarr' && p === 'collection') return send(res, 200, COLLECTIONS.map(collectionJson));
    if (service === 'radarr' && p === 'movie/lookup/tmdb') {
      const all = COLLECTIONS.map(collectionJson).reduce((a, c) => a.concat(c.movies), []);
      const m = all.find((x) => String(x.tmdbId) === String(u.query.tmdbId));
      return m ? send(res, 200, Object.assign({ status: 'announced', runtime: 110 }, m)) : send(res, 404, {});
    }
    if (p.endsWith('/lookup')) {
      const t = String(u.query.term || '').toLowerCase();
      const hits = lib.filter((x) => x.title.toLowerCase().indexOf(t) >= 0);
      const extra = [{ title: u.query.term + ' Returns', year: 2026, tmdbId: 9999, tvdbId: 9999, overview: 'Not in the library yet.', status: 'announced', images: [{ coverType: 'poster', remoteUrl: 'http://localhost:8080/poster/New' }] }];
      return send(res, 200, hits.concat(extra));
    }
    if (p === 'qualityprofile') return send(res, 200, [{ id: 1, name: 'HD-1080p' }, { id: 2, name: 'Ultra-HD' }]);
    if (p === 'rootfolder') return send(res, 200, [{ id: 1, path: service === 'radarr' ? '/movies' : '/tv', freeSpace: 1e12 }]);
    if (p === 'languageprofile') return send(res, 404, {});
    if (service === 'radarr' && p === 'release' && req.method === 'GET') {
      await new Promise((r) => setTimeout(r, 1500));   // a real search takes a while
      return send(res, 200, releasesFor(Number(u.query.movieId)));
    }
    if (service === 'radarr' && p === 'release' && req.method === 'POST') {
      const b = await readBody(req); const movieId = Number(String(b.guid).split('-')[1]);
      grabbed.push({ id: 30 + grabbed.length, movieId, movie: MOVIES[movieId - 1], title: b.guid, size: 2e9, sizeleft: 2e9, status: 'downloading', timeleft: '00:20:00', trackedDownloadState: 'downloading' });
      return send(res, 200, b);
    }
    // Like the real servers, queue progress only moves when RefreshMonitoredDownloads runs.
    if (p === 'command' && req.method === 'POST') {
      const b = await readBody(req);
      if (b && b.name === 'RefreshMonitoredDownloads') refreshedAt[service] = Date.now();
      return send(res, 201, { id: ++commandIds, name: b && b.name, status: 'started' });
    }
    if (/^command\/\d+$/.test(p)) return send(res, 200, { id: Number(p.split('/')[1]), name: 'RefreshMonitoredDownloads', status: 'completed' });
    if (p === 'queue') {
      return send(res, 200, { records: service === 'radarr'
        ? [{ id: 11, movie: MOVIES[3], title: 'Midnight.Tide.2022.1080p.WEB', size: 4e9, sizeleft: 4e9 * (1 - ((refreshedAt[service] / 1000) % 120) / 120), status: 'downloading', timeleft: '00:12:30', trackedDownloadState: 'downloading' }].concat(grabbed.filter((g) => (g.svc || 'radarr') === 'radarr').map((g) => Object.assign({}, g, { sizeleft: Math.max(0, g.size - (refreshedAt[service] - g.at) * 2e7) })))
        : grabbed.filter((g) => g.svc === 'sonarr').concat([{ id: 21, series: SERIES[0], episode: { seasonNumber: 2, episodeNumber: 3, title: 'Low Tide' }, size: 1e9, sizeleft: 0, status: 'completed', trackedDownloadState: 'importPending', trackedDownloadStatus: 'warning' }]) });
    }
    if (p === 'calendar') {
      const d = (n) => new Date(Date.now() + n * 864e5).toISOString();
      return send(res, 200, service === 'radarr'
        ? [Object.assign({}, MOVIES[6], { digitalRelease: d(3) })]
        : [{ series: SERIES[1], seasonNumber: 3, episodeNumber: 1, title: 'New Light', airDateUtc: d(1), hasFile: false }, { series: SERIES[2], seasonNumber: 1, episodeNumber: 8, title: 'Dock Party', airDateUtc: d(0.1), hasFile: true }]);
    }
    send(res, 404, { message: 'nope ' + p });
  }).listen(port);
}

// ---- Jellyfin ----
const JF_TOKEN = 'jf-token';
// Subtitle test cases: 'base' has an English track named Forced (no flag) and an Italian forced one Jellyfin
// picks by default; 'noforced' drops the English forced and PGS tracks; 'onlyforced'/'nomatch' shape the online results.
let subScenario = 'base', downloaded = [], deleted = [];
const searches = [];
function jfStreams(remux) {
  const ext = (i, lang, title, extra) => Object.assign({ Type: 'Subtitle', Index: i, Language: lang, IsTextSubtitleStream: true, DisplayTitle: title, Title: title,
    IsExternal: true, DeliveryMethod: 'External', DeliveryUrl: '/Videos/x/src1/Subtitles/' + i + '/0/Stream.vtt' }, extra || {});
  const list = [{ Type: 'Video', Index: 0 }, { Type: 'Audio', Index: 1, Language: 'spa', DisplayTitle: 'Spanish AAC Stereo', IsDefault: true }, { Type: 'Audio', Index: 2, Language: 'eng', DisplayTitle: 'English Commentary', Title: 'Commentary' }, { Type: 'Audio', Index: 4, Language: 'eng', DisplayTitle: 'English 5.1' },
    ext(3, 'spa', 'Spanish'), ext(7, 'ita', 'Italiano', { IsForced: true })];
  if (subScenario === 'base') list.push({ Type: 'Subtitle', Index: 5, Language: 'eng', IsTextSubtitleStream: false, Codec: 'PGSSUB', DisplayTitle: 'English PGS', DeliveryMethod: remux ? 'Encode' : undefined },
    ext(6, 'eng', 'English Forced'), ext(8, 'eng', 'English SDH', { IsHearingImpaired: true }));
  downloaded.forEach((id, n) => deleted.indexOf(20 + n) < 0 && list.push(ext(20 + n, 'eng', id === 'r-forced' ? 'English Forced (download)' : 'English (download)', { Path: '/media/Movie.' + id + '.srt' })));
  return list;
}
let qcApproved = false;
const jfMovies = MOVIES.filter((m) => m.hasFile).map((m, i) => ({
  Id: 'm' + m.id, Name: m.title, Type: 'Movie', ProductionYear: m.year, ProviderIds: { Tmdb: String(m.tmdbId) },
  RunTimeTicks: 120 * 1e7, UserData: { PlaybackPositionTicks: i === 1 ? 50 * 1e7 : 0, Played: false }, Overview: m.overview,
}));
const jfSeries = SERIES.slice(0, 4).map((s) => ({ Id: 's' + s.id, Name: s.title, Type: 'Series', ProductionYear: s.year, ProviderIds: { Tvdb: String(s.tvdbId) } }));
function episodesOf(seriesId, seasonId) {
  const out = [];
  for (let n = 1; n <= 6; n++) out.push({ Id: seriesId + '-' + seasonId + '-e' + n, Name: 'Episode ' + n + ' title', Type: 'Episode', SeriesId: seriesId, SeriesName: jfSeries.find((x) => x.Id === seriesId).Name, SeasonId: seasonId, ParentIndexNumber: Number(seasonId.slice(-1)), IndexNumber: n, RunTimeTicks: 120 * 1e7, Overview: 'Something happens on the docks.', UserData: { Played: n < 3, PlaybackPositionTicks: n === 3 ? 30 * 1e7 : 0 } });
  return out;
}

const lastPlaybackInfo = [];
const reports = [];   // what was started and stopped, and where
http.createServer(async (req, res) => {
  if (req.method === 'OPTIONS') return send(res, 204, '');
  const reqBody = await new Promise((r) => { let b = ''; req.on('data', (c) => { b += c; }); req.on('end', () => r(b)); });
  const u = url.parse(req.url, true);
  const p = u.pathname.replace(/^\//, '');
  const auth = String(req.headers.authorization || '');
  const authed = auth.indexOf('Token="' + JF_TOKEN + '"') >= 0 || u.query.api_key === JF_TOKEN;
  console.log('JF', req.method, p, authed ? '' : '(anon)');
  if (p === 'System/Info/Public') return send(res, 200, { ServerName: 'Test Jellyfin', Version: '10.10.0', Id: 'mockserver', ProductName: 'Jellyfin Server' });
  if (p === 'QuickConnect/Initiate') { qcApproved = false; setTimeout(() => { qcApproved = true; }, 6000); return send(res, 200, { Code: '482913', Secret: 'sec' }); }
  if (p === 'QuickConnect/Connect') return send(res, 200, { Authenticated: qcApproved });
  if (p === 'QuickConnect/Authorize') { qcApproved = true; return send(res, 200, true); }
  if (p === 'Users/AuthenticateWithQuickConnect' || p === 'Users/AuthenticateByName') {
    return send(res, 200, { AccessToken: JF_TOKEN, User: { Id: 'u1', Name: 'Dad' }, SessionInfo: { ServerName: 'Test Jellyfin' } });
  }
  if (!authed) return send(res, 401, {});
  if (p === 'Users/Me') return send(res, 200, { Id: 'u1', Name: 'Dad' });
  if (p === 'Users') return send(res, 200, [{ Id: 'u1', Name: 'Dad', Policy: { IsAdministrator: true } }]);
  if (p === 'Items') {
    const list = u.query.IncludeItemTypes === 'Movie' ? jfMovies : jfSeries;
    return send(res, 200, { Items: list, TotalRecordCount: list.length });
  }
  if (p === 'UserItems/Resume') return send(res, 200, { Items: [episodesOf('s2', 'sn1')[2]] });
  if (p === 'Shows/NextUp') {
    if (u.query.seriesId) return send(res, 200, { Items: [episodesOf(u.query.seriesId, 'sn1')[2]] });
    return send(res, 200, { Items: [episodesOf('s1', 'sn1')[2]] });
  }
  let m = /^Shows\/(\w+)\/Seasons$/.exec(p);
  if (m) return send(res, 200, { Items: [{ Id: 'sn1', Name: 'Season 1', Type: 'Season' }, { Id: 'sn2', Name: 'Season 2', Type: 'Season' }] });
  m = /^Shows\/(\w+)\/Episodes$/.exec(p);
  if (m) {
    // Without a season Jellyfin lists the whole show, so the next episode carries on into season 2.
    const eps = u.query.seasonId ? episodesOf(m[1], u.query.seasonId) : episodesOf(m[1], 'sn1').concat(episodesOf(m[1], 'sn2'));
    if (u.query.startItemId) { const i = eps.findIndex((e) => e.Id === u.query.startItemId); return send(res, 200, { Items: eps.slice(i, i + (Number(u.query.Limit) || 2)) }); }
    return send(res, 200, { Items: eps });
  }
  m = /^Items\/([\w-]+)\/PlaybackInfo$/.exec(p);
  if (m) {
    // Default audio is Spanish; English exists twice (commentary first), to exercise the audio-language rule.
    let body = {}; try { body = JSON.parse(reqBody || '{}'); } catch (e) { /* none */ }
    const remux = body.EnableDirectPlay === false;
    lastPlaybackInfo.push({ AudioStreamIndex: body.AudioStreamIndex, SubtitleStreamIndex: body.SubtitleStreamIndex, EnableDirectPlay: body.EnableDirectPlay });
    return send(res, 200, { PlaySessionId: 'ps1', MediaSources: [{ Id: 'src1', Container: 'mp4', SupportsDirectPlay: !remux, SupportsDirectStream: !remux,
      TranscodingUrl: remux ? '/Videos/' + m[1] + '/stream.mp4?remux=1&api_key=' + JF_TOKEN + '&AudioStreamIndex=' + body.AudioStreamIndex : undefined,
      MediaStreams: jfStreams(remux), Path: '/media/Movie.2020.1080p.BluRay-GRP.mkv',
      DefaultAudioStreamIndex: body.AudioStreamIndex != null ? body.AudioStreamIndex : 1, DefaultSubtitleStreamIndex: body.SubtitleStreamIndex != null ? body.SubtitleStreamIndex : 7 }] });
  }
  // Intro 10-25 s everywhere. Credits: episode 4 has a scene after them, episode 6 has none marked, the rest run to the end.
  m = /^MediaSegments\/([\w-]+)$/.exec(p);
  if (m) {
    const seg = (Type, a, b) => ({ Id: Type + m[1], ItemId: m[1], Type, StartTicks: a * 1e7, EndTicks: b * 1e7 });
    const list = [seg('Intro', 10, 25)];
    if (/-e4$/.test(m[1])) list.push(seg('Outro', 80, 95)); else if (!/-e6$/.test(m[1])) list.push(seg('Outro', 100, 119.5));
    return send(res, 200, { Items: list, TotalRecordCount: list.length, StartIndex: 0 });
  }
  m = /^Items\/((\w+)-(sn\d)-e\d)$/.exec(p);
  if (m && req.method === 'GET') return send(res, 200, episodesOf(m[2], m[3]).find((e) => e.Id === m[1]) || {});
  if (p === 'debug/reports') return send(res, 200, reports);
  if (p === 'debug/playbackinfo') return send(res, 200, lastPlaybackInfo);
  if (p === 'debug/scenario') { subScenario = u.query.name || 'base'; downloaded = []; deleted = []; lastPlaybackInfo.length = 0; searches.length = 0; return send(res, 200, { subScenario }); }
  if (p === 'debug/searches') return send(res, 200, { searches, downloaded, deleted });
  m = /^Users\/\w+\/Items\/([\w-]+)$/.exec(p);
  if (m) return send(res, 200, { Id: m[1], MediaSources: [{ Id: 'src1', MediaStreams: jfStreams(false) }] });
  m = /^Items\/([\w-]+)\/RemoteSearch\/Subtitles\/(\w+)$/.exec(p);
  if (m && req.method === 'GET') {
    searches.push(m[2]);
    // 'ranking': a hash match from another release and a same-release file named without a dash after the
    // group. The release match must win (the phone's Iron Man 2 case).
    if (subScenario === 'ranking') return send(res, 200, [
      { Id: 'r-hash', Name: 'Movie.2020.720p.WEB-XYZ', IsHashMatch: true },
      { Id: 'r-release', Name: 'Movie 2020 1080p BrRip x264 - GRP.srt', IsHashMatch: false },
    ]);
    return send(res, 200, subScenario === 'nomatch' ? [{ Id: 'x1', Name: 'Other.Cut.720p.WEB-XYZ', IsHashMatch: false }] : [
      { Id: 'r-full', Name: 'Movie.2020.1080p.BluRay-GRP', IsHashMatch: true, IsForced: false },
      { Id: 'r-forced', Name: 'Movie.2020.1080p.BluRay-GRP', IsHashMatch: false, IsForced: true },
      { Id: 'r-other', Name: 'Movie.2020.720p.WEB-XYZ', IsHashMatch: false },
    ].filter((r) => subScenario !== 'onlyforced' || r.IsForced));
  }
  m = /^Items\/([\w-]+)\/RemoteSearch\/Subtitles\/(.+)$/.exec(p);
  if (m && req.method === 'POST') { const id = decodeURIComponent(m[2]); setTimeout(() => downloaded.push(id), 2000); return send(res, 204, ''); }
  m = /^Videos\/[\w-]+\/Subtitles\/(\d+)$/.exec(p);
  if (m && req.method === 'DELETE') { deleted.push(Number(m[1])); return send(res, 204, ''); }
  m = /Subtitles\/(\d+)\/0\/Stream\.vtt$/.exec(p);
  if (m) return send(res, 200, 'WEBVTT\n\n00:00:01.000 --> 00:00:30.000\nSubtitle track ' + m[1] + '\n', 'text/vtt');
  if (/^Videos\/[\w-]+\/stream(\.mp4)?$/.test(p)) {
    const stat = fs.statSync(VIDEO);
    const range = /bytes=(\d+)-(\d*)/.exec(req.headers.range || '');
    const start = range ? Number(range[1]) : 0, end = range && range[2] ? Number(range[2]) : stat.size - 1;
    res.writeHead(range ? 206 : 200, { 'Content-Type': 'video/mp4', 'Accept-Ranges': 'bytes', 'Content-Length': end - start + 1, 'Access-Control-Allow-Origin': '*',
      'Content-Range': 'bytes ' + start + '-' + end + '/' + stat.size });
    return fs.createReadStream(VIDEO, { start, end }).pipe(res);
  }
  if (p.indexOf('Sessions/Playing') === 0) {
    let b = {}; try { b = JSON.parse(reqBody || '{}'); } catch (e) { /* none */ }
    if (p !== 'Sessions/Playing/Progress') reports.push(p.split('/')[2] === 'Stopped' ? 'stop ' + b.ItemId + ' ' + Math.round(b.PositionTicks / 1e7) : 'start ' + b.ItemId);
  }
  if (p.indexOf('Sessions') === 0) return send(res, 204, '');
  send(res, 404, {});
}).listen(8096);

// ---- App and images ----
http.createServer((req, res) => {
  const u = url.parse(req.url);
  let m = /^\/poster\/(.+)$/.exec(u.pathname);
  if (m) {
    const t = decodeURIComponent(m[1]);
    const hue = [...t].reduce((a, c) => a + c.charCodeAt(0), 0) % 360;
    return send(res, 200, `<svg xmlns="http://www.w3.org/2000/svg" width="342" height="513"><defs><linearGradient id="g" x2="0" y2="1"><stop offset="0" stop-color="hsl(${hue},55%,45%)"/><stop offset="1" stop-color="hsl(${(hue + 40) % 360},50%,18%)"/></linearGradient></defs><rect width="342" height="513" fill="url(#g)"/><text x="24" y="440" font-family="Georgia" font-size="40" fill="#fff">${t.replace(/&/g, '&amp;').replace(/'/g, '&#39;')}</text></svg>`, 'image/svg+xml');
  }
  m = /^\/fanart\/(\d+)$/.exec(u.pathname);
  if (m) {
    const hue = (Number(m[1]) * 47) % 360;
    return send(res, 200, `<svg xmlns="http://www.w3.org/2000/svg" width="1280" height="720"><defs><radialGradient id="g" cx=".7" cy=".3" r=".9"><stop offset="0" stop-color="hsl(${hue},60%,55%)"/><stop offset="1" stop-color="hsl(${hue},40%,10%)"/></radialGradient></defs><rect width="1280" height="720" fill="url(#g)"/><circle cx="950" cy="250" r="120" fill="hsla(${(hue + 180) % 360},70%,70%,.5)"/></svg>`, 'image/svg+xml');
  }
  const file = path.join(WWW, u.pathname === '/' ? 'index.html' : u.pathname);
  if (!file.startsWith(WWW) || !fs.existsSync(file)) return send(res, 404, 'not found', 'text/plain');
  const ext = path.extname(file);
  send(res, 200, fs.readFileSync(file), { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.png': 'image/png' }[ext] || 'application/octet-stream');
}).listen(8080);

arr('radarr', 7878);
arr('sonarr', 8989);
console.log('mock up: app http://localhost:8080  radarr :7878  sonarr :8989  jellyfin :8096  key "' + KEY + '"');
