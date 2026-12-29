// Radarr and Sonarr (API v3), the same calls the Android app makes.
import { json, query } from './http.js';
import { baseUrl, SERVICES } from './store.js';

export function formatBytes(n) {
  if (!n || n <= 0) return '0 B';
  const u = ['B', 'KB', 'MB', 'GB', 'TB'];
  let v = n, i = 0;
  while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
  return i === 0 ? n + ' B' : v.toFixed(1) + ' ' + u[i];
}

/** Asks TMDB / TheTVDB for a smaller copy of an image where they offer one. */
export function sizedImageUrl(url, width) {
  if (!url) return null;
  const tmdb = /(image\.tmdb\.org\/t\/p\/)(original|w\d+)\//;
  if (tmdb.test(url)) {
    const size = [185, 342, 500, 780, 1280].find((s) => s >= width) || 1280;
    return url.replace(tmdb, '$1w' + size + '/');
  }
  if (url.indexOf('artworks.thetvdb.com/banners/v4/') >= 0 && url.indexOf('/posters/') >= 0 && width <= 400 && url.indexOf('_t.') < 0) {
    const dot = url.lastIndexOf('.');
    if (dot > url.lastIndexOf('/')) return url.slice(0, dot) + '_t' + url.slice(dot);
  }
  return url;
}

// Radarr's theatre-recorded and pre-release qualities: worth replacing once a proper release exists.
const LOW_NAMES = ['CAM', 'TELESYNC', 'TELECINE', 'WORKPRINT', 'DVDSCR', 'REGIONAL'];
const LOW_SOURCES = { cam: 'CAM', telesync: 'TELESYNC', telecine: 'TELECINE', workprint: 'WORKPRINT' };
function lowName(q) {
  if (!q) return null;
  const name = String(q.name || '').toUpperCase();
  if (LOW_NAMES.indexOf(name) >= 0) return name;
  return LOW_SOURCES[String(q.source || '').toLowerCase()] || null;
}

/** 'CAM', 'TELESYNC'… when a movie's file is a cam or telesync copy; null otherwise. */
export function lowQuality(item) {
  const f = item && item.raw && item.raw.movieFile;
  return f && f.quality ? lowName(f.quality.quality) : null;
}

function image(raw, type, width) {
  const img = (raw.images || []).find((i) => i && i.coverType === type);
  if (!img) return null;
  const u = img.remoteUrl || (img.url && img.url.indexOf('http') === 0 ? img.url : null);
  return u ? sizedImageUrl(u, width) : null;
}

function toItem(service, raw) {
  const id = raw.id > 0 ? raw.id : null;
  let status, missing;
  if (service === 'RADARR') {
    const hasFile = raw.hasFile === true;
    if (id == null) status = raw.status ? raw.status[0].toUpperCase() + raw.status.slice(1) : '';
    else if (hasFile) status = lowName(raw.movieFile && raw.movieFile.quality && raw.movieFile.quality.quality) || 'On disk';
    else if (raw.isAvailable === false) status = 'Not yet released';
    else if (raw.monitored) status = 'Missing';
    else status = 'Unmonitored';
    missing = id != null && !hasFile;
  } else {
    const st = raw.statistics || {};
    const have = st.episodeFileCount || 0, total = st.episodeCount || 0;
    status = id == null
      ? [raw.network, raw.seasonCount ? raw.seasonCount + ' seasons' : null].filter(Boolean).join(' · ')
      : have + '/' + total + ' episodes';
    missing = id != null && have < total;
  }
  const ratings = raw.ratings || {};
  const rating = (ratings.imdb && ratings.imdb.value) || (ratings.tmdb && ratings.tmdb.value) || ratings.value || null;
  return {
    service,
    key: service + ':' + (id || raw.tmdbId || raw.tvdbId || raw.title),
    id,
    title: raw.title || 'Untitled',
    year: raw.year > 0 ? raw.year : null,
    overview: raw.overview || '',
    poster: image(raw, 'poster', 342),
    fanart: image(raw, 'fanart', 1280),
    status,
    monitored: raw.monitored === true,
    inLibrary: id != null,
    missing,
    notReleased: service === 'RADARR' && raw.isAvailable === false,
    runtime: raw.runtime || null,
    certification: raw.certification || null,
    genres: raw.genres || [],
    rating: rating ? Number(rating) : null,
    network: raw.network || null,
    added: (raw.movieFile && raw.movieFile.dateAdded) || raw.added || '',
    raw,
  };
}

/** Why a release was turned down. Older servers send words, newer ones { reason }. */
/** "1080p Blu-ray, x265": what a copy is, without the file name's code. */
function copyName(r) {
  const q = (r.quality && r.quality.quality && r.quality.quality.name) || '', t = q.toLowerCase(), size = (/\d{3,4}p/.exec(q) || [''])[0].replace('2160p', '4K');
  if (!q) return r.title || '';
  const kind = /remux/.test(t) ? 'Blu-ray, full size' : /bluray|br-disk/.test(t) ? 'Blu-ray' : /web/.test(t) ? 'web copy' : /hdtv|sdtv/.test(t) ? 'TV recording' : /dvd/.test(t) ? 'DVD' : /telesync|telecine/.test(t) ? 'telesync copy' : /cam/.test(t) ? 'cam copy' : '';
  if (!kind) return q;
  const first = [size, kind].filter(Boolean).join(' '), spoken = (r.languages || []).map((l) => l.name).filter((n) => n && ['English', 'Unknown', 'Original'].indexOf(n) < 0).slice(0, 2);
  return [first.charAt(0).toUpperCase() + first.slice(1), /[xh]\.?265|hevc/i.test(r.title || '') ? 'x265' : null].concat(spoken).filter(Boolean).join(', ');
}

/** Why a release was turned down, in plain words where the server's own are known. */
function plainWhy(w) {
  const t = w.toLowerCase();
  return /larger than|maximum allowed/.test(t) ? 'Bigger than your limit' : /smaller than|minimum allowed/.test(t) ? 'Smaller than your limit'
    : /not wanted in profile/.test(t) || (/quality profile/.test(t) && /not/.test(t)) ? 'Not a quality you want' : /language/.test(t) && /wanted|not/.test(t) ? 'Not in the language you want'
      : /existing file|cutoff/.test(t) || (/already/.test(t) && !/queue/.test(t)) ? 'You have one as good' : /queue/.test(t) ? 'Already downloading' : /blocklist|blacklist/.test(t) ? 'Blocked before'
        : /custom format/.test(t) ? 'Not the kind you prefer' : /seeders/.test(t) ? 'Too few seeders' : w.replace(/\.$/, '');
}

function rejections(r) { return (r.rejections || []).map((x) => String((x && x.reason) || x)); }

/** "3 days" from a release's age. */
function ageText(hours) {
  const n = (v, one) => Math.round(v) + ' ' + one + (Math.round(v) === 1 ? '' : 's');
  return hours < 1 ? 'New' : hours < 48 ? n(hours, 'hour') : hours < 336 ? n(hours / 24, 'day') : hours < 1440 ? n(hours / 168, 'week') : hours < 17520 ? n(hours / 730, 'month') : n(hours / 8760, 'year');
}

/** True when searching for this show would find nothing to do: Sonarr accepts it and then quietly does nothing. */
export function nothingToSearch(item) {
  const st = item.raw.statistics, seasons = item.raw.seasons || [];
  return item.service === 'SONARR' && !!st && seasons.length > 0 && !seasons.some((s) => s.monitored) && (st.episodeCount || 0) <= (st.episodeFileCount || 0);
}

export class ArrClient {
  constructor(config) {
    this.config = config;
    this.service = config.service;
    this.label = this.service === 'RADARR' ? 'Movies' : 'Shows';
  }

  url(path, params) {
    return baseUrl(this.config) + '/api/' + SERVICES[this.service].api + '/' + path.replace(/^\//, '') + query(params);
  }

  call(method, path, params, body, timeout) {
    return json(method, this.url(path, params), { headers: { 'X-Api-Key': this.config.apiKey }, json: body, timeout });
  }

  /**
   * Swaps a cam or telesync copy for a proper release (same as the Android app). Radarr's own search won't
   * when the quality profile has upgrades off: it rejects every release with "does not allow upgrades". So
   * this runs Radarr's interactive search and grabs the release Radarr ranks highest among those that fail
   * only that check. The import then replaces the old file. Returns 'grabbed', 'none' or 'busy'.
   */
  async upgrade(item) {
    if (!item.id) return { result: 'none' };
    const q = await this.call('GET', 'queue', { page: 1, pageSize: 200, _: Date.now() });
    if (((q && q.records) || []).some((o) => o.movieId === item.id)) return { result: 'busy' };
    const releases = (await this.call('GET', 'release', { movieId: item.id }, null, 150000)) || [];
    const ok = releases.filter((r) => {
      const qq = r.quality && r.quality.quality;
      return qq && !lowName(qq) && qq.name !== 'Unknown' && r.downloadAllowed !== false &&
        rejections(r).every((x) => x.toLowerCase().indexOf('does not allow upgrades') >= 0);
    }).sort((a, b) => (a.releaseWeight == null ? 1e9 : a.releaseWeight) - (b.releaseWeight == null ? 1e9 : b.releaseWeight));
    const best = ok[0];
    if (!best) return { result: 'none' };
    await this.call('POST', 'release', null, { guid: best.guid, indexerId: best.indexerId });
    return { result: 'grabbed', quality: best.quality.quality.name, release: best.title };
  }

  /** Upgrades several movies in turn; progress(n, total) as it goes. Resolves to a summary line. */
  async upgradeAll(items, progress) {
    const n = { grabbed: 0, busy: 0, none: 0, failed: 0 };
    for (let i = 0; i < items.length; i++) {
      if (progress) progress(i + 1, items.length);
      try { n[(await this.upgrade(items[i])).result]++; } catch (e) { n.failed++; }
    }
    const parts = [
      n.grabbed ? n.grabbed + ' downloading' : null,
      n.busy ? n.busy + ' already downloading' : null,
      n.none ? n.none + ' with no better release yet' : null,
      n.failed ? n.failed + " couldn't be searched" : null,
    ].filter(Boolean).join(', ');
    return parts.charAt(0).toUpperCase() + parts.slice(1) + '.';
  }

  status() { return this.call('GET', 'system/status'); }

  async library() {
    const list = await this.call('GET', this.service === 'RADARR' ? 'movie' : 'series');
    return (list || []).map((r) => toItem(this.service, r)).sort((a, b) => a.title.toLowerCase() < b.title.toLowerCase() ? -1 : 1);
  }

  /** Radarr's collections (Radarr v4.3 or newer), each with all of its movies. */
  async collections() {
    const list = await this.call('GET', 'collection');
    return (list || []).map((c) => ({
      id: c.id, raw: c, monitored: c.monitored === true,
      tmdbId: c.tmdbId,
      title: c.title || 'Collection',
      overview: c.overview || '',
      poster: image(c, 'poster', 342),
      fanart: image(c, 'fanart', 1280),
      movies: (c.movies || []).map((m) => toItem('RADARR', m)),
    }));
  }

  /** Following a collection: Radarr adds its new movies by itself, with these choices. */
  followCollection(c, on, opts) {
    return this.call('PUT', 'collection/' + c.id, null, Object.assign({}, c.raw, { monitored: on }, opts ? { qualityProfileId: opts.qualityProfileId, rootFolderPath: opts.rootFolderPath, searchOnAdd: opts.searchNow } : {}));
  }

  /** The collection of a movie that was just added, once Radarr has fetched its other movies. */
  async collectionSoon(tmdbId) {
    let asked = false, found = null;
    for (let i = 0; i < 12; i++) {
      found = (await this.collections().catch(() => [])).find((c) => c.tmdbId === tmdbId) || found;
      if (found && found.movies.length > 1) return found;
      if (found && !asked) { asked = true; await this.call('POST', 'command', null, { name: 'RefreshCollections', collectionIds: [found.id] }).catch(() => null); }
      await new Promise((r) => setTimeout(r, 2000));
    }
    return found;
  }

  /** One title of the library, by its id. */
  async title(id) { return toItem(this.service, await this.call('GET', (this.service === 'RADARR' ? 'movie/' : 'series/') + id)); }

  /** What the indexers offer for { movieId }, { episodeId } or { seriesId, seasonNumber }: the best first, turned down ones last. */
  async releases(what) {
    return this.toReleases((await this.call('GET', 'release', what, null, 180000)) || []);
  }

  toReleases(list) {
    return list.map((r) => {
      const hours = r.ageHours == null ? (r.age || 0) * 24 : r.ageHours, why = rejections(r);
      return {
        quick: r.quick === true, guid: r.guid, indexerId: r.indexerId, title: r.title || '', rejected: r.rejected === true, why, plainWhy: why.map(plainWhy), weight: r.releaseWeight == null ? 1e9 : r.releaseWeight, name: copyName(r),
        line: [r.size ? formatBytes(r.size) : null, r.protocol !== 'torrent' ? 'Usenet' : r.seeders == null ? 'Torrent' : r.seeders === 1 ? '1 seeder' : r.seeders + ' seeders', hours < 24 ? 'New today' : ageText(hours) + ' old'].filter(Boolean).join(' · '),
        from: String(r.indexer || '').replace(/\s*\(Prowlarr\)$/, ''),
      };
    }).sort((a, b) => a.rejected - b.rejected || a.weight - b.weight);
  }

  /** Sends one release to the download client, also one that was turned down. */
  grab(r, what) {
    const body = { guid: r.guid, indexerId: r.indexerId };
    if (r.rejected && what.movieId) body.movieId = what.movieId;
    if (r.rejected && what.episodeId) body.episodeId = what.episodeId;
    if (r.rejected && what.seriesId) Object.assign(body, { seriesId: what.seriesId, seasonNumber: what.seasonNumber });
    return this.call('POST', 'release', null, body);
  }

  /** The files of a title: [{ id, name, sub, size, season }]. */
  async files(item) {
    const film = this.service === 'RADARR';
    const [list, eps] = await Promise.all([this.call('GET', film ? 'moviefile' : 'episodefile', film ? { movieId: item.id } : { seriesId: item.id }), film ? [] : this.episodes(item)]);
    return (list || []).map((f) => {
      const of = eps.filter((e) => e.fileId === f.id);
      return {
        id: f.id, size: f.size || 0, season: film ? null : f.seasonNumber,
        name: of.length ? of.map((e) => e.number).join(', ') + '. ' + of[0].title : String(f.relativePath || f.path || 'File').replace(/^.*[\\/]/, ''),
        sub: [f.quality && f.quality.quality && f.quality.quality.name, f.size ? formatBytes(f.size) : null].filter(Boolean).join(' · '), order: of.length ? of[0].season * 1000 + of[0].number : 0,
      };
    }).sort((a, b) => a.order - b.order);
  }

  deleteFiles(ids) {
    if (this.service === 'SONARR') return this.deleteEpisodeFiles(ids);
    return ids.reduce((p, id) => p.then(() => this.call('DELETE', 'moviefile/' + id)), Promise.resolve());
  }

  /** A movie that isn't in the library yet, as Radarr's lookup gives it (ready to add). */
  async lookupTmdb(item) {
    const r = await this.call('GET', 'movie/lookup/tmdb', { tmdbId: item.raw.tmdbId });
    const obj = Array.isArray(r) ? r[0] : r;
    return obj ? toItem('RADARR', obj) : item;
  }

  async lookup(term) {
    const list = await this.call('GET', this.service === 'RADARR' ? 'movie/lookup' : 'series/lookup', { term });
    return (list || []).map((r) => toItem(this.service, r));
  }

  async qualityProfiles() {
    return ((await this.call('GET', 'qualityprofile')) || []).map((p) => ({ id: p.id, name: p.name || 'Profile ' + p.id }));
  }

  async rootFolders() {
    return ((await this.call('GET', 'rootfolder')) || []).map((r) => ({ id: r.id, path: r.path, freeSpace: r.freeSpace }));
  }

  async add(item, opts) {
    const body = Object.assign({}, item.raw, {
      qualityProfileId: opts.qualityProfileId,
      rootFolderPath: opts.rootFolderPath,
      monitored: true,
    });
    if (this.service === 'RADARR') {
      body.minimumAvailability = 'released';
      body.addOptions = { searchForMovie: opts.searchNow };
      return toItem('RADARR', await this.call('POST', 'movie', null, body));
    }
    body.seasonFolder = true;
    body.addOptions = { monitor: opts.monitor || 'all', searchForMissingEpisodes: opts.searchNow, searchForCutoffUnmetEpisodes: false };
    // Sonarr v3 needs a language profile; v4 dropped them (that call 404s there).
    try {
      const lp = await this.call('GET', 'languageprofile');
      if (lp && lp[0]) body.languageProfileId = lp[0].id;
    } catch (e) { /* v4 */ }
    return toItem('SONARR', await this.call('POST', 'series', null, body));
  }

  /** Asks the server to check the download clients now instead of on its own schedule. */
  refreshDownloads() {
    return this.call('POST', 'command', null, { name: 'RefreshMonitoredDownloads' });
  }

  /**
   * Same, then waits (up to 2.5 s) for the server to finish, so a queue read right after has the download
   * clients' latest progress. Radarr/Sonarr only update queue progress when this runs (once a minute on their own).
   */
  async refreshDownloadsAndWait() {
    const cmd = await this.refreshDownloads();
    if (!cmd || cmd.id == null) return;
    const deadline = Date.now() + 2500;
    while (Date.now() < deadline) {
      await new Promise((r) => setTimeout(r, 250));
      let s = null;
      try { s = await this.call('GET', 'command/' + cmd.id); } catch (e) { /* try again */ }
      if (s && ['completed', 'failed', 'aborted', 'cancelled', 'orphaned'].indexOf(s.status) >= 0) return;
    }
  }

  /** Who is in a title of the library, main parts first: [{ name, character, photo }]. */
  async cast(item) {
    if (!item.id) return [];
    if (this.service !== 'RADARR') return showCast(item);
    const list = await this.call('GET', 'credit', { movieId: item.id });
    return (list || []).filter((c) => String(c.type).toLowerCase() === 'cast').sort((a, b) => (a.order == null ? 999 : a.order) - (b.order == null ? 999 : b.order))
      .slice(0, 12).map((c) => ({ name: c.personName || '', character: c.character || '', photo: castPhoto(c) })).filter((c) => c.name);
  }

  /** Every episode Sonarr knows of a show. */
  async episodes(item) {
    return ((await this.call('GET', 'episode', { seriesId: item.id })) || []).map((e) => ({
      id: e.id, fileId: e.hasFile === true ? e.episodeFileId || null : null, monitored: e.monitored === true, season: e.seasonNumber, number: e.episodeNumber, title: e.title || 'TBA', hasFile: e.hasFile === true, air: Date.parse(e.airDateUtc || '') || 0,
    }));
  }

  searchNow(item) {
    if (!item.id) return Promise.resolve();
    const cmd = this.service === 'RADARR'
      ? { name: 'MoviesSearch', movieIds: [item.id] }
      : { name: 'SeriesSearch', seriesId: item.id };
    return this.call('POST', 'command', null, cmd);
  }

  async setMonitored(item, monitored) {
    const path = (this.service === 'RADARR' ? 'movie/' : 'series/') + item.id;
    const raw = Object.assign({}, item.raw, { monitored });
    return toItem(this.service, await this.call('PUT', path, null, raw));
  }

  // ---- several at once

  /** Changes the same settings ({ monitored, qualityProfileId, rootFolderPath with moveFiles }) on several titles with one call. */
  edit(items, change) {
    const ids = items.map((it) => it.id);
    return this.service === 'RADARR' ? this.call('PUT', 'movie/editor', null, Object.assign({ movieIds: ids }, change))
      : this.call('PUT', 'series/editor', null, Object.assign({ seriesIds: ids }, change));
  }

  /** Radarr takes a list; Sonarr searches one show per command. Resolves to how many couldn't be started. */
  async searchMany(items) {
    if (this.service === 'RADARR') { await this.call('POST', 'command', null, { name: 'MoviesSearch', movieIds: items.map((it) => it.id) }); return 0; }
    let failed = 0;
    for (let i = 0; i < items.length; i++) { try { await this.searchNow(items[i]); } catch (e) { failed++; } }
    if (failed === items.length) throw new Error("Sonarr couldn't start the search.");
    return failed;
  }

  /** exclude: import lists don't add it again. */
  remove(item, deleteFiles, exclude) {
    const film = this.service === 'RADARR';
    return this.call('DELETE', (film ? 'movie/' : 'series/') + item.id, { deleteFiles: !!deleteFiles, [film ? 'addImportExclusion' : 'addImportListExclusion']: !!exclude });
  }

  searchEpisodes(ids) { return this.call('POST', 'command', null, { name: 'EpisodeSearch', episodeIds: ids }); }
  monitorEpisodes(ids, monitored) { return this.call('PUT', 'episode/monitor', null, { episodeIds: ids, monitored }); }
  deleteEpisodeFiles(ids) { return this.call('DELETE', 'episodefile/bulk', null, { episodeFileIds: ids }); }

  /** Takes downloads out of the queue. block: never pick those releases again, and search for others. */
  dropFromQueue(entries, o) {
    return this.call('DELETE', 'queue/bulk', { removeFromClient: !!o.client, blocklist: !!o.block, skipRedownload: !o.block || !!o.quiet }, { ids: entries.map((e) => e.id) });
  }

  grabNow(entries) { return this.call('POST', 'queue/grab/bulk', null, { ids: entries.map((e) => e.id) }); }

  /** The files of a finished download, with what the server makes of them. */
  importFiles(e) { return this.call('GET', 'manualimport', { downloadId: e.downloadId, filterExistingFiles: true }, null, 120000).then((l) => l || []); }

  /** Imports files as told: files is [[file from importFiles, { movieId } or { seriesId, episodeIds }]]. */
  importAs(e, files, mode) {
    return this.call('POST', 'command', null, { name: 'ManualImport', importMode: mode || 'auto', files: files.map(([f, to]) => Object.assign({
      path: f.path, folderName: f.folderName, releaseGroup: f.releaseGroup, quality: f.quality, languages: f.languages, indexerFlags: f.indexerFlags || 0, downloadId: e.downloadId,
    }, to, to.seriesId && f.releaseType ? { releaseType: f.releaseType } : {})) });
  }

  /** Imports what the server can match by itself in a finished download; fails when nothing matches. */
  async importDownload(e) {
    const film = this.service === 'RADARR';
    const list = (await this.call('GET', 'manualimport', { downloadId: e.downloadId, filterExistingFiles: true }, null, 120000)) || [];
    const files = list.filter((f) => f.quality && (film ? f.movie || e.itemId : f.series && f.episodes && f.episodes.length)).map((f) => Object.assign({
      path: f.path, folderName: f.folderName, releaseGroup: f.releaseGroup, quality: f.quality, languages: f.languages, indexerFlags: f.indexerFlags || 0, downloadId: e.downloadId,
    }, film ? { movieId: f.movie ? f.movie.id : e.itemId } : { seriesId: f.series.id, episodeIds: f.episodes.map((x) => x.id), releaseType: f.releaseType }));
    if (!files.length) throw new Error('No match');
    return this.call('POST', 'command', null, { name: 'ManualImport', files, importMode: 'auto' });
  }

  async queue() {
    // The timestamp keeps the TV's web engine from answering with a cached copy.
    const params = { page: 1, pageSize: 200, includeUnknownMovieItems: true, includeUnknownSeriesItems: true, _: Date.now() };
    if (this.service === 'RADARR') params.includeMovie = true;
    else { params.includeSeries = true; params.includeEpisode = true; }
    let records = [];
    for (; params.page <= 10; params.page++) {
      const res = await this.call('GET', 'queue', params), part = (res && res.records) || res || [];
      records = records.concat(part);
      if (!part.length || !res.totalRecords || records.length >= res.totalRecords) break;
    }
    return records.map((o) => {
      let title, detail;
      if (this.service === 'RADARR') {
        const m = o.movie;
        title = m ? (m.title || 'Unknown') : (o.title || 'Unknown');
        detail = '';
      } else {
        const ep = o.episode;
        title = ((o.series && o.series.title) || o.title || 'Unknown') + (ep ? ' S' + pad(ep.seasonNumber) + 'E' + pad(ep.episodeNumber) : '');
        detail = (ep && ep.title) || '';
      }
      const size = o.size || 0, left = o.sizeleft || 0;
      const phase = queuePhase(o);
      const info = PHASES[phase];
      const done = phase === 'importPending' || phase === 'importBlocked' || phase === 'importing' || phase === 'imported' || phase === 'completed';
      return {
        service: this.service,
        id: o.id, downloadId: o.downloadId || null,
        canImport: !!o.downloadId && ['importPending', 'importBlocked', 'failedPending', 'completed', 'warning'].indexOf(phase) >= 0,
        key: this.service + ':' + (o.id != null ? o.id : (o.downloadId || o.title)),
        title, detail,
        episodeId: o.episodeId || null, until: o.estimatedCompletionTime || '', left: o.sizeleft || 0, usenet: o.protocol === 'usenet',
        itemId: o.movieId || o.seriesId || (o.movie && o.movie.id) || (o.series && o.series.id) || null,
        poster: image(o.movie || o.series || {}, 'poster', 185),
        release: o.title || '',
        quality: (o.quality && o.quality.quality && o.quality.quality.name) || '',
        size, client: o.downloadClient || '', indexer: o.indexer || '',
        progress: done ? 1 : (size > 0 ? Math.max(0, Math.min(1, 1 - left / size)) : 0),
        phase, step: phase === 'downloading' && ['checking', 'unpacking', 'saving'].indexOf(o.step) >= 0 ? o.step : '',
        status: info[0],
        attention: !!info[1],
        serious: !!info[2],
        warn: !!info[1],
        messages: queueMessages(o),
        timeleft: o.timeleft && o.timeleft !== '00:00:00' ? o.timeleft : null,
      };
    });
  }

  async calendar(start, end) {
    const iso = (d) => d.toISOString();
    if (this.service === 'RADARR') {
      const list = await this.call('GET', 'calendar', { start: iso(start), end: iso(end), unmonitored: false });
      const out = [];
      (list || []).forEach((m) => {
        [['inCinemas', 'In cinemas'], ['digitalRelease', 'Digital release'], ['physicalRelease', 'Physical release']].forEach((p) => {
          if (!m[p[0]]) return;
          const d = new Date(m[p[0]]);
          if (d < start || d > end) return;
          out.push({ date: d, timed: false, title: m.title || 'Untitled', detail: p[1], hasFile: m.hasFile === true, service: 'RADARR', titleId: m.id });
        });
      });
      return out;
    }
    const list = await this.call('GET', 'calendar', { start: iso(start), end: iso(end), includeSeries: true, unmonitored: false });
    return (list || []).map((e) => ({
      date: new Date(e.airDateUtc || e.airDate),
      timed: !!e.airDateUtc,
      title: (e.series && e.series.title) || 'Unknown series',
      detail: e.finaleType === 'series' ? 'Series finale' : e.finaleType === 'season' ? 'Season finale' : e.episodeNumber === 1 && e.seasonNumber > 0 ? 'Season ' + e.seasonNumber + ' begins' : 'Episode ' + e.episodeNumber,
      hasFile: e.hasFile === true,
      service: 'SONARR',
      titleId: e.seriesId || (e.series && e.series.id),
    }));
  }
}

function castPhoto(c) {
  const img = (c.images || []).find((i) => i && i.remoteUrl);
  return img ? sizedImageUrl(img.remoteUrl, 185) : null;
}

function pad(n) { return ('0' + (n || 0)).slice(-2); }

// Same buckets as the phone app's QueuePhase.
const PHASES = {
  downloading: ['Downloading'], queued: ['Queued in client'], paused: ['Paused'], delayed: ['Delayed'],
  clientUnavailable: ['Client unavailable', true], importPending: ['Waiting to import'], importing: ['Importing'],
  importBlocked: ['Import blocked', true, true], imported: ['Imported'], failedPending: ['Failed, waiting', true, true],
  failed: ['Failed', true, true], warning: ['Needs attention', true], completed: ['Completed'], unknown: ['Unknown'],
};

function queuePhase(o) {
  const status = String(o.status || '').toLowerCase();
  const state = String(o.trackedDownloadState || '').toLowerCase();
  const ts = String(o.trackedDownloadStatus || '').toLowerCase();
  if (state === 'importblocked') return 'importBlocked';
  if (state === 'failedpending') return 'failedPending';
  if (state === 'failed' || status === 'failed') return 'failed';
  if (state === 'importing') return 'importing';
  if (state === 'imported') return 'imported';
  if (state === 'importpending' && ts === 'warning') return 'importBlocked';   // v3 style
  if (state === 'importpending') return 'importPending';
  if (status === 'delay' || status === 'pending') return 'delayed';
  if (status === 'downloadclientunavailable') return 'clientUnavailable';
  if (status === 'paused') return 'paused';
  if (status === 'queued') return 'queued';
  if (ts === 'warning' || ts === 'error' || status === 'warning') return 'warning';
  if (status === 'completed') return 'completed';
  if (status === 'downloading') return 'downloading';
  return 'unknown';
}

function queueMessages(o) {
  const out = [];
  (o.statusMessages || []).forEach((m) => {
    const msgs = (m.messages || []).filter(Boolean);
    if (msgs.length) msgs.forEach((x) => out.push(x)); else if (m.title) out.push(m.title);
  });
  if (o.errorMessage) out.push(o.errorMessage);
  return out.filter((x, i) => out.indexOf(x) === i);
}

/** Sonarr has no cast data, so this asks TVMaze (public, no key) with the show's TVDB id, as the Android app does. */
async function showCast(item) {
  const id = item.raw && item.raw.tvdbId, get = async (path) => { const r = await fetch('https://api.tvmaze.com/' + path); return r.ok ? r.json() : null; };
  if (!id) return [];
  const show = await get('lookup/shows?thetvdb=' + id), list = show && await get('shows/' + show.id + '/cast'), seen = {};
  return (list || []).map((c) => ({ name: (c.person && c.person.name) || '', character: (c.character && c.character.name) || '', photo: (c.person && c.person.image && c.person.image.medium) || null }))
    .filter((c) => c.name && !seen[c.name] && (seen[c.name] = true)).slice(0, 12);
}
