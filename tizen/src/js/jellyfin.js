// Jellyfin: sign-in (Quick Connect, password or API key), matching Radarr/Sonarr titles to Jellyfin
// items, and playback info for the built-in player.
import { json, query } from './http.js';
import { baseUrl, deviceId } from './store.js';
import { LANGUAGES, language, languageMatches } from './languages.js';

// Filled in from package.json by build.js.
export const APP_VERSION = typeof __APP_VERSION__ !== 'undefined' ? __APP_VERSION__ : 'dev';

function authHeader(token) {
  let h = 'MediaBrowser Client="Plundarr", Device="Samsung TV", DeviceId="' + deviceId() + '", Version="' + APP_VERSION + '"';
  if (token) h += ', Token="' + token + '"';
  return h;
}

function call(cfg, method, path, params, body, token) {
  return json(method, baseUrl(cfg) + '/' + path.replace(/^\//, '') + query(params), {
    headers: { Authorization: authHeader(token === undefined ? cfg.token : token) },
    json: body,
  });
}

export async function publicInfo(cfg) {
  return call(cfg, 'GET', 'System/Info/Public', null, undefined, null);
}

export async function signIn(cfg, username, password) {
  const res = await call(cfg, 'POST', 'Users/AuthenticateByName', null, { Username: username, Pw: password }, null);
  return withSession(cfg, res);
}

function withSession(cfg, res) {
  return Object.assign({}, cfg, {
    auth: 'USER',
    token: res.AccessToken,
    userId: res.User && res.User.Id,
    userName: res.User && res.User.Name,
    serverName: (res.SessionInfo && res.SessionInfo.ServerName) || cfg.serverName,
  });
}

/** Starts Quick Connect with this TV's own DeviceId. Returns { code, secret }. */
export async function quickConnectStart(cfg) {
  const res = await call(cfg, 'POST', 'QuickConnect/Initiate', null, undefined, null);
  if (!res || !res.Code) throw new Error('Quick Connect is turned off on this Jellyfin server.');
  return { code: res.Code, secret: res.Secret };
}

/** Waits until the code is approved, then signs in. Resolves null on timeout or when cancelled. */
export async function quickConnectFinish(cfg, secret, timeoutMs, isCancelled) {
  const until = Date.now() + timeoutMs;
  while (Date.now() < until) {
    if (isCancelled && isCancelled()) return null;
    try {
      const st = await call(cfg, 'GET', 'QuickConnect/Connect', { secret }, undefined, null);
      if (st && st.Authenticated) {
        const res = await call(cfg, 'POST', 'Users/AuthenticateWithQuickConnect', null, { Secret: secret }, null);
        return withSession(cfg, res);
      }
    } catch (e) { if (e && e.status === 403) throw e; /* otherwise keep waiting */ }
    await sleep(2000);
  }
  return null;
}

export function sleep(ms) { return new Promise((r) => setTimeout(r, ms)); }

const FIELDS = 'Overview,ProviderIds,MediaSourceCount';

function parseItem(o) {
  const ud = o.UserData || {};
  return {
    id: o.Id,
    name: o.Name || 'Untitled',
    type: o.Type || '',
    seriesId: o.SeriesId || null,
    seriesName: o.SeriesName || null,
    seasonId: o.SeasonId || null,
    season: o.ParentIndexNumber,
    episode: o.IndexNumber,
    year: o.ProductionYear || null,
    overview: o.Overview || '',
    runTimeTicks: o.RunTimeTicks || 0,
    positionTicks: ud.PlaybackPositionTicks || 0,
    played: !!ud.Played,
    lastPlayed: Date.parse(ud.LastPlayedDate || '') || 0,
    providerIds: o.ProviderIds || {},
    hasPrimary: !!(o.ImageTags && o.ImageTags.Primary),
    get isSeries() { return this.type === 'Series'; },
    get isPlayable() { return ['Movie', 'Episode', 'Video', 'MusicVideo'].indexOf(this.type) >= 0; },
    // Jellyfin keeps "played" on while you rewatch something, so that doesn't rule out resuming.
    get canResume() { return this.positionTicks > 0; },
    get progress() { return this.runTimeTicks > 0 && this.positionTicks > 0 ? Math.min(1, this.positionTicks / this.runTimeTicks) : null; },
    get label() { return this.season != null && this.episode != null ? 'S' + pad(this.season) + 'E' + pad(this.episode) : (this.episode != null ? 'E' + this.episode : ''); },
  };
}

function pad(n) { return ('0' + n).slice(-2); }
function items(res) { return ((res && res.Items) || res || []).map(parseItem); }

export class Jellyfin {
  constructor(cfg) { this.cfg = cfg; }

  get(path, params) { return call(this.cfg, 'GET', path, params); }
  post(path, body, params) { return call(this.cfg, 'POST', path, params, body); }

  /** Marks a movie, an episode or a whole show as watched, or not. */
  async setPlayed(id, played) { return call(this.cfg, played ? 'POST' : 'DELETE', 'UserPlayedItems/' + id, { userId: await this.userId() }); }

  imageUrl(id, height) {
    return baseUrl(this.cfg) + '/Items/' + id + '/Images/Primary' + query({ fillHeight: height || 360, quality: 90 });
  }

  /** The user to browse as: the signed-in user, or (with an API key) the first administrator. */
  async userId() {
    if (this.cfg.userId) return this.cfg.userId;
    if (this._uid) return this._uid;
    const users = (await this.get('Users')) || [];
    const admin = users.find((u) => u.Policy && u.Policy.IsAdministrator) || users[0];
    if (!admin) throw new Error('No Jellyfin users found.');
    this._uid = admin.Id;
    return this._uid;
  }

  async check() {
    if (this.cfg.auth === 'USER') return this.get('Users/Me');
    return this.get('Sessions', { ActiveWithinSeconds: 60 });
  }

  signOut() { return this.post('Sessions/Logout').catch(() => null); }

  async index(type) {
    const uid = await this.userId();
    const all = [];
    let start = 0;
    for (;;) {
      const res = await this.get('Items', {
        userId: uid, IncludeItemTypes: type, Recursive: true, Fields: 'ProviderIds',
        EnableImages: false, EnableUserData: true, CollapseBoxSetItems: false,
        SortBy: 'SortName,Id', SortOrder: 'Ascending', StartIndex: start, Limit: 500, EnableTotalRecordCount: true,
      });
      const page = (res && res.Items) || [];
      page.forEach((o) => { if (String(o.LocationType).toLowerCase() !== 'virtual') all.push(parseItem(o)); });
      start += page.length;
      const total = res && res.TotalRecordCount;
      if (page.length === 0 || (total != null && start >= total) || page.length < 500) break;
    }
    return all;
  }

  /** Movies and series in Jellyfin, indexed for matching, plus what's in progress. */
  async matches() {
    const uid = await this.userId();
    const progress = this.progress = await this.seriesInProgress(uid);
    const [movies, series] = await Promise.all([this.index('Movie'), this.index('Series')]);
    // When Jellyfin has a title twice (say an HD and a 4K library), use the copy that was watched last.
    const newest = (list, when) => list.map((it, i) => ({ it, i, t: when(it) })).sort((x, y) => (y.t - x.t) || (x.i - y.i)).map((x) => x.it);
    return new Matches(this, uid, new ProviderIndex(newest(movies, (m) => m.lastPlayed)),
      new ProviderIndex(newest(series, (x) => (progress[x.id] ? progress[x.id].lastWatched : 0))), progress);
  }

  /**
   * Series for "Continue watching", as { seriesId: { lastWatched, halfWatched } }: ones with a half-watched
   * episode (Jellyfin's Resume list) and ones with a next episode after the last one watched (Next Up).
   * The same rules as the Android app's JellyfinMatches.kt.
   */
  async seriesInProgress(uid) {
    const none = () => [];
    const half = {}, finished = {}, out = {};
    const resume = await this.get('UserItems/Resume', { userId: uid, IncludeItemTypes: 'Episode', Limit: 100, ImageTypeLimit: 1, EnableImageTypes: 'Primary' })
      .catch(() => this.get('Users/' + uid + '/Items/Resume', { IncludeItemTypes: 'Episode', Limit: 100, ImageTypeLimit: 1, EnableImageTypes: 'Primary' })).then(items).catch(none);
    resume.forEach((ep) => { if (ep.seriesId && (!half[ep.seriesId] || ep.lastPlayed > half[ep.seriesId].lastPlayed)) half[ep.seriesId] = ep; });
    // Next Up doesn't say when a show was last watched, so that comes from the episodes finished most recently.
    const done = await this.get('Items', {
      userId: uid, IncludeItemTypes: 'Episode', Recursive: true, Filters: 'IsPlayed', SortBy: 'DatePlayed', SortOrder: 'Descending',
      Limit: 1000, EnableImages: false, EnableUserData: true, EnableTotalRecordCount: false,
    }).then(items).catch(none);
    done.forEach((ep) => { if (ep.seriesId) finished[ep.seriesId] = Math.max(finished[ep.seriesId] || 0, ep.lastPlayed); });
    const cutoff = new Date(Date.now() - NEXT_UP_DAYS * 86400000).toISOString();
    const next = await this.get('Shows/NextUp', { userId: uid, Limit: 200, ImageTypeLimit: 1, EnableImageTypes: 'Primary', EnableRewatching: false, nextUpDateCutoff: cutoff }).then(items).catch(none);
    // An episode abandoned before you watched others of the show isn't where you are now.
    Object.keys(half).forEach((id) => { if (half[id].lastPlayed >= (finished[id] || 0)) out[id] = { lastWatched: half[id].lastPlayed, halfWatched: half[id].id, ep: half[id] }; });
    next.forEach((ep) => {
      // The very first episode means nothing has been watched yet.
      if (!ep.seriesId || out[ep.seriesId] || (ep.season === 1 && ep.episode === 1 && !ep.canResume)) return;
      out[ep.seriesId] = { lastWatched: Math.max(finished[ep.seriesId] || 0, ep.lastPlayed), halfWatched: null, ep };
    });
    return out;
  }

  async item(id) { return parseItem(await this.get('Items/' + id, { userId: await this.userId() })); }

  async seasons(seriesId) { return items(await this.get('Shows/' + seriesId + '/Seasons', { userId: await this.userId(), Fields: FIELDS })); }

  async episodes(seriesId, seasonId) {
    return items(await this.get('Shows/' + seriesId + '/Episodes', { userId: await this.userId(), seasonId: seasonId || undefined, Fields: FIELDS }));
  }

  /** The episode to play for a series: the one you stopped partway through, otherwise the next one. */
  async nextUp(seriesId) {
    const at = this.progress && this.progress[seriesId];
    if (at && at.halfWatched) {
      // Asked again, because it may have been finished or moved on since the list was loaded.
      const ep = await this.item(at.halfWatched).catch(() => null);
      if (ep && ep.canResume) return ep;
    }
    const list = items(await this.get('Shows/NextUp', { userId: await this.userId(), seriesId, Limit: 1, Fields: 'Overview' }));
    return list[0] || null;
  }

  /** The episode after this one, for playing on. */
  // Carries on into the next season. Episodes without a file are passed over, and so are specials unless a
  // special is what's playing.
  async episodeAfter(ep) {
    if (!ep.seriesId) return null;
    const list = items(await this.get('Shows/' + ep.seriesId + '/Episodes', { userId: await this.userId(), startItemId: ep.id, isMissing: false, Limit: 30, Fields: FIELDS }));
    const here = list.filter((e) => e.id === ep.id)[0];
    const special = !!here && here.season === 0;
    return list.filter((e) => e.id !== ep.id && (special || e.season !== 0))[0] || null;
  }

  /** The intro, recap and credits Jellyfin has marked in [itemId] (10.10+), in ticks; empty when there are none. */
  async segments(itemId) {
    const kinds = { Intro: 'intro', Recap: 'recap', Outro: 'credits' };
    const r = await this.get('MediaSegments/' + itemId);
    return ((r && r.Items) || []).filter((s) => kinds[s.Type] && s.EndTicks - s.StartTicks >= 3e7)
      .map((s) => ({ kind: kinds[s.Type], start: s.StartTicks, end: s.EndTicks })).sort((a, b) => a.start - b.start);
  }

  /** Asks the server how to play [itemId] here: direct when the TV can, otherwise an HLS transcode. */
  async playbackInfo(itemId, opts) {
    opts = opts || {};
    const uid = await this.userId();
    const bitrate = this.cfg.maxBitrate || 120000000;
    const body = {
      UserId: uid,
      DeviceProfile: deviceProfile(bitrate),
      MaxStreamingBitrate: bitrate,
      StartTimeTicks: opts.startTicks || 0,
      AutoOpenLiveStream: true,
      EnableDirectPlay: !opts.forceTranscode,
      EnableDirectStream: !opts.forceTranscode,
      EnableTranscoding: true,
      AllowVideoStreamCopy: true,
      AllowAudioStreamCopy: true,
    };
    if (opts.audioIndex != null) body.AudioStreamIndex = opts.audioIndex;
    if (opts.subtitleIndex != null) body.SubtitleStreamIndex = opts.subtitleIndex;
    // Jellyfin ignores both unless the request also names the file they belong to.
    if (opts.audioIndex != null || opts.subtitleIndex != null) body.MediaSourceId = opts.mediaSourceId || itemId;
    let res = await this.post('Items/' + itemId + '/PlaybackInfo', body, { userId: uid });
    let src = res && res.MediaSources && res.MediaSources[0];
    if (!src) throw new Error("Jellyfin couldn't find a playable file for this.");
    // The TV's video element can't switch audio tracks inside a file, so a track other than the file's
    // default is played through Jellyfin (video copied as is, only the audio picked).
    // An episode of a show the viewer picked tracks for before starts the same way (opts.series, kept by the player).
    const series = opts.series || {};
    const audioPref = series.audio != null ? series.audio : this.cfg.audioLanguage;
    const want = opts.audioIndex != null ? opts.audioIndex : preferredAudio(src, language(audioPref));
    // Compare with the track the file itself starts on: a direct stream always plays that one, whatever was asked.
    const audioStreams = (src.MediaStreams || []).filter((x) => x.Type === 'Audio');
    const fileAudio = (audioStreams.filter((x) => x.IsDefault)[0] || audioStreams[0] || {}).Index;
    const audioChange = want != null && fileAudio != null && want !== fileAudio;
    // Subtitles, like the phone. On a fresh start (no track asked for): a text track in the chosen language
    // turns on by itself, or a picture one (Blu-ray's, drawn by pgs.js). With subtitles off (the setting, or
    // Off picked earlier this session) the "foreign parts only" track in the spoken language still comes on.
    // A picture default nobody asked for is turned off so the video can play directly.
    const subs = (src.MediaStreams || []).filter((x) => x.Type === 'Subtitle');
    const audioNow = audioStreams.filter((x) => x.Index === (want != null ? want : fileAudio))[0];
    const spoken = (audioNow && LANGUAGES.filter((l) => languageMatches(l, audioNow.Language))[0]) || language(this.cfg.subtitleLanguage);
    let subWant = opts.subtitleIndex;
    let autoSearch = null;
    const seriesSub = typeof series.sub === 'string' && series.sub !== 'off' ? series.sub.split(':') : null;
    const subLang = (seriesSub && language(seriesSub[0])) || language(this.cfg.subtitleLanguage);
    const kind = seriesSub ? (seriesSub[1] || 'full') : null;
    const subsOff = !!opts.subsOff || series.sub === 'off';
    const wantSubs = !subsOff && (kind ? kind !== 'forced' : this.cfg.autoSubtitles);
    if (subWant == null) {
      const pick = autoSubtitle(src, {
        on: this.cfg.autoSubtitles || !!kind, off: subsOff, lang: subLang, spoken, kind,
      });
      if (pick != null) subWant = pick;
      else {
        const def = subs.filter((x) => x.Index === src.DefaultSubtitleStreamIndex)[0];
        if (def && !def.IsTextSubtitleStream) subWant = -1;
      }
      const chosen = subWant != null ? subWant : (src.DefaultSubtitleStreamIndex != null ? src.DefaultSubtitleStreamIndex : -1);
      if (chosen < 0 && this.cfg.downloadSubtitles) autoSearch = wantSubs ? 'full' : 'forced';
    }
    const subStream = subs.filter((x) => x.Index === subWant)[0];
    const burn = !!subStream && !subStream.IsTextSubtitleStream && !isBluray(subStream);
    const subChange = subWant != null && subWant !== (src.DefaultSubtitleStreamIndex != null ? src.DefaultSubtitleStreamIndex : -1)
      && (burn || src.TranscodingUrl || opts.subtitleIndex == null && subWant === -1);
    if ((audioChange && !opts.forceTranscode) || subChange) {
      const again = Object.assign({}, body, { MediaSourceId: src.Id });
      if (want != null) again.AudioStreamIndex = want;
      if (subWant != null) again.SubtitleStreamIndex = subWant;
      if ((audioChange && !opts.forceTranscode) || burn) { again.EnableDirectPlay = false; again.EnableDirectStream = false; }
      const res2 = await this.post('Items/' + itemId + '/PlaybackInfo', again, { userId: uid }).catch(() => null);
      const src2 = res2 && res2.MediaSources && res2.MediaSources[0];
      if (src2 && (src2.TranscodingUrl || (again.EnableDirectPlay !== false && (src2.SupportsDirectPlay || src2.SupportsDirectStream)))) {
        res = res2;
        src = Object.assign({}, src2, { DefaultAudioStreamIndex: want != null ? want : src2.DefaultAudioStreamIndex });
        if (again.EnableDirectPlay === false) opts = Object.assign({}, opts, { forceTranscode: true });
      }
    }
    if (subWant != null) src = Object.assign({}, src, { DefaultSubtitleStreamIndex: subWant });
    const base = baseUrl(this.cfg);
    let url, method;
    if (!opts.forceTranscode && (src.SupportsDirectPlay || src.SupportsDirectStream) && src.Container) {
      method = src.SupportsDirectPlay ? 'DirectPlay' : 'DirectStream';
      url = base + '/Videos/' + itemId + '/stream.' + src.Container.split(',')[0] + query({
        Static: true, mediaSourceId: src.Id, deviceId: deviceId(), api_key: this.cfg.token, PlaySessionId: res.PlaySessionId,
      });
    } else if (src.TranscodingUrl) {
      method = 'Transcode';
      url = base + src.TranscodingUrl;
    } else {
      throw new Error("This file can't be played on the TV.");
    }
    const streams = src.MediaStreams || [];
    return {
      url, method,
      playSessionId: res.PlaySessionId,
      mediaSourceId: src.Id,
      audio: streams.filter((s) => s.Type === 'Audio').map((s) => ({ index: s.Index, label: s.DisplayTitle || s.Language || 'Track ' + s.Index, language: s.Language || '' })),
      subtitles: streams.filter((s) => s.Type === 'Subtitle').map((s) => ({
        index: s.Index,
        label: s.DisplayTitle || s.Language || 'Track ' + s.Index,
        name: trackName(s), tag: subtitleTag(s),
        // Text only: every track with an address here is fetched as the film starts, and picture ones are some 30 MB each.
        url: s.IsTextSubtitleStream !== false && s.DeliveryMethod === 'External' && s.DeliveryUrl ? withKey(base + s.DeliveryUrl, this.cfg.token) : null,
        ass: s.DeliveryMethod === 'External' && /^(ass|ssa)$/i.test(s.Codec || '') ? withKey(base + '/Videos/' + itemId + '/' + src.Id + '/Subtitles/' + s.Index + '/0/Stream.ass', this.cfg.token) : null,
        burnedIn: s.DeliveryMethod === 'Encode',
        picture: s.IsTextSubtitleStream === false,
        sup: isBluray(s) && s.DeliveryMethod !== 'Encode' ? withKey(base + '/Videos/' + itemId + '/' + src.Id + '/Subtitles/' + s.Index + '/0/Stream.sup', this.cfg.token) : null,
        path: s.Path || null,
        external: !!s.IsExternal,
        language: s.Language || '',
        kind: subtitleKind(s),
      })),
      // The letters the styled subtitles were made with.
      fonts: (src.MediaAttachments || []).filter((a) => a.DeliveryUrl && (/font|opentype|truetype/i.test(a.MimeType || '') || /\.(ttf|otf|ttc|woff2?)$/i.test(a.FileName || ''))).map((a) => withKey(base + a.DeliveryUrl, this.cfg.token)),
      audioIndex: src.DefaultAudioStreamIndex,
      subtitleIndex: src.DefaultSubtitleStreamIndex != null ? src.DefaultSubtitleStreamIndex : -1,
      // Nothing on: look online (matched files only). 'full' in the subtitle language, 'forced' in the spoken one.
      autoSearch,
      searchLanguage: autoSearch === 'forced' ? (spoken && spoken.code) : (subLang ? subLang.code : this.cfg.subtitleLanguage),
      fileName: String(src.Path || src.Name || '').split(/[\\/]/).pop(),
      transcodeOffsetTicks: method === 'Transcode' ? (opts.startTicks || 0) : 0,
    };
  }

  /**
   * The server's subtitle providers (Open Subtitles etc.), best matches first. [language] is ISO 639-2.
   * Same release name ranks above a hash match: Open Subtitles' hash links are user-submitted and sometimes
   * wrong (Iron Man 2's YIFY hash pointed at a file 14 s late).
   */
  async searchSubtitles(itemId, language, fileName) {
    const list = await this.get('Items/' + itemId + '/RemoteSearch/Subtitles/' + language);
    return (Array.isArray(list) ? list : []).filter((r) => r && r.Id).map((r) => {
      const name = r.Name || r.Comment || 'Subtitles';
      const hash = r.IsHashMatch === true;
      const release = sameRelease(fileName, r.Name || '');
      return { id: r.Id, name, forced: r.IsForced === true, hearingImpaired: r.HearingImpaired === true || r.IsHearingImpaired === true,
        goodMatch: hash || release, hash, release, downloads: r.DownloadCount || 0 };
    }).sort((a, b) => ((b.release && b.hash) - (a.release && a.hash)) || (b.release - a.release) || (b.hash - a.hash) || (a.forced - b.forced) || (a.hearingImpaired - b.hearingImpaired) || (b.downloads - a.downloads));
  }

  /** Saves a found subtitle next to the video; Jellyfin then lists it as an external track. */
  downloadSubtitle(itemId, subtitleId) {
    return this.post('Items/' + itemId + '/RemoteSearch/Subtitles/' + encodeURIComponent(subtitleId));
  }

  /** Deletes an external subtitle file (one saved next to the video) from the server. Needs an admin user. */
  deleteSubtitle(itemId, index) {
    return call(this.cfg, 'DELETE', 'Videos/' + itemId + '/Subtitles/' + index);
  }

  /** The item's subtitle tracks as the player shows them, re-read from the server. */
  async subtitleTracks(itemId, mediaSourceId) {
    const uid = await this.userId();
    const it = await this.get('Users/' + uid + '/Items/' + itemId);
    const srcs = (it && it.MediaSources) || [];
    const src = srcs.filter((m) => m.Id === mediaSourceId)[0] || srcs[0] || {};
    const base = baseUrl(this.cfg);
    return (src.MediaStreams || it.MediaStreams || []).filter((s) => s.Type === 'Subtitle').map((s) => ({
      index: s.Index,
      label: s.DisplayTitle || s.Language || 'Track ' + s.Index,
      name: trackName(s), tag: subtitleTag(s),
      // A file saved next to the video: Jellyfin hands it out as WebVTT.
      url: s.IsTextSubtitleStream !== false && (s.IsExternal || s.DeliveryMethod === 'External')
        ? withKey(base + (s.DeliveryUrl || '/Videos/' + itemId + '/' + (src.Id || mediaSourceId) + '/Subtitles/' + s.Index + '/0/Stream.vtt'), this.cfg.token) : null,
      burnedIn: false,
      picture: s.IsTextSubtitleStream === false,
      sup: isBluray(s) ? withKey(base + '/Videos/' + itemId + '/' + (src.Id || mediaSourceId) + '/Subtitles/' + s.Index + '/0/Stream.sup', this.cfg.token) : null,
      path: s.Path || null,
      external: !!s.IsExternal,
      language: s.Language || '',
      kind: subtitleKind(s),
    }));
  }

  report(kind, p, itemId, positionTicks, paused) {
    const body = {
      ItemId: itemId, MediaSourceId: p.mediaSourceId, PlaySessionId: p.playSessionId,
      PositionTicks: Math.round(positionTicks), IsPaused: !!paused, PlayMethod: p.method, CanSeek: true,
      AudioStreamIndex: p.audioIndex, SubtitleStreamIndex: p.subtitleIndex,
    };
    const path = kind === 'start' ? 'Sessions/Playing' : kind === 'stop' ? 'Sessions/Playing/Stopped' : 'Sessions/Playing/Progress';
    return this.post(path, body).catch(() => null);
  }
}

// Some Jellyfin versions want the key on subtitle files too; a key already in the URL is left alone.
const withKey = (u, token) => (/[?&]api_key=/i.test(u) ? u : u + (u.indexOf('?') >= 0 ? '&' : '?') + 'api_key=' + encodeURIComponent(token));

/** Blu-ray picture subtitles (PGS), which the TV app draws itself. */
const isBluray = (s) => /^(pgssub|hdmv_pgs_subtitle|pgs|sup)$/i.test(s.Codec || '');

const isCommentary = (s) => /commentary/i.test((s.Title || '') + ' ' + (s.DisplayTitle || ''));

/** The audio track in the chosen language: the file's default if it already is, else the first, skipping commentary. */
function preferredAudio(src, lang) {
  if (!lang) return null;
  const audio = (src.MediaStreams || []).filter((s) => s.Type === 'Audio');
  const cur = audio.filter((s) => s.Index === src.DefaultAudioStreamIndex)[0];
  if (cur && languageMatches(lang, cur.Language) && !isCommentary(cur)) return null;
  const hits = audio.filter((s) => languageMatches(lang, s.Language) && !isCommentary(s))
    .sort((a, b) => (b.IsDefault ? 1 : 0) - (a.IsDefault ? 1 : 0) || a.Index - b.Index);
  return hits.length ? hits[0].Index : null;
}

/** "English SDH", from Jellyfin's "English SDH - SUBRIP - External": the format goes in its own small tag. */
function trackName(s) {
  const lang = language(s.Language);
  const all = String(s.DisplayTitle || s.Title || (lang && lang.name) || s.Language || 'Track ' + s.Index);
  const kept = all.split(' - ').filter((x) => !/^(subrip|srt|ass|ssa|pgs|pgssub|hdmv_pgs_subtitle|dvdsub|vobsub|webvtt|vtt|mov_text|external|default)$/i.test(x.trim()));
  const name = (kept.length ? kept : [all]).join(' ').replace(/\s*\((SRT|SUBRIP|ASS|PGS|PGSSUB|VTT)\)$/i, '').trim();
  return name.charAt(0).toUpperCase() + name.slice(1);
}
function subtitleTag(s) {
  const c = String(s.Codec || '').toLowerCase();
  return { subrip: 'SRT', pgssub: 'PGS', hdmv_pgs_subtitle: 'PGS', dvdsub: 'DVD', dvd_subtitle: 'DVD', webvtt: 'VTT', mov_text: 'SRT' }[c] || c.toUpperCase();
}
const label = (s) => ((s.Title || '') + ' ' + (s.DisplayTitle || '')).toLowerCase();
const fileOf = (s) => String(s.Path || '').split(/[\\/]/).pop().toLowerCase();
/** Forced by flag, or named that way ("Forced", "Foreign parts", "Signs"), as many rips only label it. */
const forcedLike = (s) => !!s.IsForced || /forced|foreign|signs/.test(label(s) + ' ' + fileOf(s));
const namedForced = (s) => /forced|foreign|signs/.test(label(s));
/** SDH by flag, or named that way ("SDH", "for Deaf", "Hearing impaired"). */
const hearingImpairedLike = (s) => !!s.IsHearingImpaired || /sdh|deaf|hearing/.test(label(s));
/** 'forced', 'sdh' or 'full': what the player remembers per show, with the language. */
function subtitleKind(s) { return forcedLike(s) ? 'forced' : hearingImpairedLike(s) ? 'sdh' : 'full'; }

/** A forced ("foreign parts only") subtitle in the spoken language: text first, else a picture one (burned in). */
function forcedPick(subs, spoken) {
  if (!spoken) return null;
  const hits = subs.filter((s) => forcedLike(s) && languageMatches(spoken, s.Language)).sort((a, b) =>
    (b.IsTextSubtitleStream ? 1 : 0) - (a.IsTextSubtitleStream ? 1 : 0) || (namedForced(b) ? 1 : 0) - (namedForced(a) ? 1 : 0)
    || (/without formatting/.test(label(a)) ? 1 : 0) - (/without formatting/.test(label(b)) ? 1 : 0)
    || (b.IsDefault ? 1 : 0) - (a.IsDefault ? 1 : 0) || (a.IsExternal ? 1 : 0) - (b.IsExternal ? 1 : 0));
  return hits.length ? hits[0].Index : null;
}

/**
 * The subtitle to turn on by itself (the phone's autoPick). [o.on]: subtitles wanted in [o.lang];
 * otherwise, or with [o.off] (Off picked earlier), only the forced track in [o.spoken]. Null keeps the file's choice, -1 turns it off.
 * Full tracks beat SDH, which beat forced ones; text beats picture (picture ones are burned in).
 */
function autoSubtitle(src, o) {
  const subs = (src.MediaStreams || []).filter((s) => s.Type === 'Subtitle');
  let cur = subs.filter((s) => s.Index === src.DefaultSubtitleStreamIndex)[0];
  // The TV only burns in a picture track it asked for, so a picture default counts as nothing chosen yet.
  if (cur && !cur.IsTextSubtitleStream) cur = null;
  // Off picked earlier this session: only the forced track in the spoken language, else nothing.
  if (o.off) { const f = forcedPick(subs, o.spoken); return f != null ? f : -1; }
  // A show the viewer picked subtitles for: the same kind (full, SDH or forced) in the same language.
  if (o.kind && o.lang) {
    const same = subs.filter((s) => languageMatches(o.lang, s.Language) && subtitleKind(s) === o.kind).sort((a, b) =>
      (b.IsTextSubtitleStream ? 1 : 0) - (a.IsTextSubtitleStream ? 1 : 0) || (b.IsDefault ? 1 : 0) - (a.IsDefault ? 1 : 0)
      || (a.IsExternal ? 1 : 0) - (b.IsExternal ? 1 : 0) || b.Index - a.Index)[0];
    if (same) return same.Index;
    if (o.kind === 'forced') { const f = forcedPick(subs, o.spoken); return f != null ? f : -1; }
  }
  if (!o.on) {
    if (!cur) return forcedPick(subs, o.spoken);
    // Jellyfin may have turned on another language's forced track (Italian "forced" on an English film).
    if (forcedLike(cur) && !languageMatches(o.spoken, cur.Language)) { const f = forcedPick(subs, o.spoken); return f != null ? f : -1; }
    return null;
  }
  if (!o.lang) return null;
  if (cur && languageMatches(o.lang, cur.Language) && !forcedLike(cur) && !hearingImpairedLike(cur)) return null;
  const order = (a, b) => (forcedLike(a) ? 1 : 0) - (forcedLike(b) ? 1 : 0) || (hearingImpairedLike(a) ? 1 : 0) - (hearingImpairedLike(b) ? 1 : 0)
    || (b.IsDefault ? 1 : 0) - (a.IsDefault ? 1 : 0) || (a.IsExternal ? 1 : 0) - (b.IsExternal ? 1 : 0) || b.Index - a.Index;
  const inLang = subs.filter((s) => languageMatches(o.lang, s.Language));
  const text = inLang.filter((s) => s.IsTextSubtitleStream).sort(order)[0];
  if (text) return text.Index;
  const pic = inLang.filter((s) => !s.IsTextSubtitleStream && !forcedLike(s)).sort(order)[0];
  if (pic) return pic.Index;
  const f = forcedPick(subs, o.spoken);
  if (f != null) return f;
  // Nothing in your language: don't leave another language's forced track on (it would also stop the search online).
  return cur && forcedLike(cur) && !languageMatches(o.lang, cur.Language) && !languageMatches(o.spoken, cur.Language) ? -1 : null;
}

const SOURCES = {
  bluray: 'bluray', blu: 'bluray', bdrip: 'bluray', brrip: 'bluray', bdremux: 'bluray', remux: 'bluray',
  web: 'web', webdl: 'web', webrip: 'web', amzn: 'web', nf: 'web', hmax: 'web', dsnp: 'web', atvp: 'web',
  hdtv: 'hdtv', dvdrip: 'dvd', dvd: 'dvd', hdrip: 'hdrip',
};
const FILE_EXTENSIONS = ['srt', 'ass', 'ssa', 'sub', 'idx', 'vtt', 'smi', 'txt', 'mkv', 'mp4', 'm4v', 'avi', 'ts', 'webm', 'mov', 'wmv'];
// Last words of a name that are never a release group.
const NOT_GROUPS = ('x264 x265 h264 h265 hevc avc xvid divx aac ac3 dts ddp atmos truehd flac 1080p 720p 2160p 480p 4k uhd hdr hdr10 dv sdr '
  + 'remastered extended proper repack srt eng english subs sub forced sdh cc hi internal limited unrated').split(' ');
/**
 * Same release as [fileName]: same release group and same kind of source (Blu-ray, web, HDTV...). The group is
 * the part after the last dash ("x264-SPARKS", "... - YIFY"), or for a name without one its last word
 * ("BrRip.x264.YIFY"). Mirrors the phone.
 */
export function sameRelease(fileName, subName) {
  if (!fileName) return false;
  const base = (n) => {
    const i = n.lastIndexOf('.');
    return i >= 0 && FILE_EXTENSIONS.indexOf(n.slice(i + 1).toLowerCase()) >= 0 ? n.slice(0, i) : n;
  };
  const words = (n) => base(n).toLowerCase().split(/[^a-z0-9]+/).filter((w) => w);
  const group = (n) => {
    const b = base(n).trim();
    const i = b.lastIndexOf('-');
    const after = i >= 0 ? b.slice(i + 1).trim().toLowerCase() : '';
    if (after.length >= 2 && /^[a-z0-9]+$/.test(after)) return after;
    const last = words(n).pop();
    return last && last.length >= 3 && /[a-z]/.test(last) && NOT_GROUPS.indexOf(last) < 0 && !SOURCES[last] ? last : null;
  };
  const source = (n) => { const w = words(n); for (let k = 0; k < w.length; k++) if (SOURCES[w[k]]) return SOURCES[w[k]]; return null; };
  const g = group(fileName);
  return !!g && g === group(subName || '') && !!source(fileName) && source(fileName) === source(subName || '');
}

function deviceProfile(bitrate) {
  return {
    Name: 'Plundarr Tizen',
    MaxStreamingBitrate: bitrate,
    MaxStaticBitrate: bitrate,
    MusicStreamingTranscodingBitrate: 384000,
    DirectPlayProfiles: [
      { Container: 'mp4,m4v,mkv,mov,ts,m2ts,webm', Type: 'Video', VideoCodec: 'h264,hevc,vp9,av1,mpeg2video', AudioCodec: 'aac,mp3,ac3,eac3,opus,flac,vorbis,pcm_s16le' },
    ],
    TranscodingProfiles: [
      { Container: 'ts', Type: 'Video', AudioCodec: 'aac,ac3,eac3,mp3', VideoCodec: 'h264,hevc', Context: 'Streaming', Protocol: 'hls', MaxAudioChannels: '6', MinSegments: 1, BreakOnNonKeyFrames: true },
    ],
    ContainerProfiles: [],
    CodecProfiles: [],
    SubtitleProfiles: [
      { Format: 'vtt', Method: 'External' },
      { Format: 'srt', Method: 'External' },
      { Format: 'subrip', Method: 'External' },
      // Jellyfin hands ASS and SSA over as WebVTT. Burned in, they'd make it convert the whole video.
      { Format: 'ass', Method: 'External' },
      { Format: 'ssa', Method: 'External' },
      { Format: 'pgssub', Method: 'External' },
      { Format: 'dvdsub', Method: 'Encode' },
    ],
  };
}

/** Shows not watched for this long drop out of "Continue watching". The same default as Jellyfin's own Next Up. */
const NEXT_UP_DAYS = 365;

function norm(t) { return String(t || '').toLowerCase().replace(/[^a-z0-9]/g, ''); }

class ProviderIndex {
  constructor(list) {
    this.tmdb = {}; this.imdb = {}; this.tvdb = {}; this.titleYear = {}; this.title = {};
    this.size = list.length;
    list.forEach((it) => {
      const m = /^(.+?)\s*\((\d{4})\)$/.exec(it.name.trim());
      const name = m ? m[1] : it.name;
      const year = it.year || (m ? Number(m[2]) : null);
      it._year = year;
      const ty = norm(name) + '|' + (year || 0);
      if (!this.titleYear[ty]) this.titleYear[ty] = it;
      (this.title[norm(name)] = this.title[norm(name)] || []).push(it);
      const ids = {};
      Object.keys(it.providerIds).forEach((k) => { const v = it.providerIds[k]; if (v) ids[k.toLowerCase()] = String(v).toLowerCase(); });
      it._ids = ids;
      if (ids.tmdb && !this.tmdb[ids.tmdb]) this.tmdb[ids.tmdb] = it;
      if (ids.imdb && !this.imdb[ids.imdb]) this.imdb[ids.imdb] = it;
      if (ids.tvdb && !this.tvdb[ids.tvdb]) this.tvdb[ids.tvdb] = it;
    });
  }

  find(want, title, year, titleOnly) {
    if (want.tvdb && this.tvdb[want.tvdb]) return this.tvdb[want.tvdb];
    if (want.tmdb && this.tmdb[want.tmdb]) return this.tmdb[want.tmdb];
    if (want.imdb && this.imdb[want.imdb]) return this.imdb[want.imdb];
    // Title fallbacks keep remakes apart: years must agree within one, and an item whose own IDs name a different title is never taken.
    const noConflict = (c) => c && !Object.keys(want).some((k) => want[k] && c._ids[k] && c._ids[k] !== want[k]);
    const t = norm(title);
    const exact = this.titleYear[t + '|' + (year || 0)];
    if (noConflict(exact)) return exact;
    if (year) {
      const near = this.titleYear[t + '|' + (year - 1)] || this.titleYear[t + '|' + (year + 1)];
      if (noConflict(near)) return near;
    }
    if (titleOnly) {
      const c = (this.title[t] || []).filter((x) => (!year || !x._year || Math.abs(x._year - year) <= 1) && noConflict(x));
      if (c.length === 1) return c[0];
    }
    return null;
  }
}

export class Matches {
  constructor(client, userId, movies, series, inProgressSeries) {
    this.client = client; this.userId = userId; this.movies = movies; this.series = series; this.inProgressSeries = inProgressSeries;
  }

  forItem(item) {
    const raw = item.raw;
    const want = {
      tmdb: raw.tmdbId > 0 ? String(raw.tmdbId) : null,
      imdb: raw.imdbId ? String(raw.imdbId).toLowerCase() : null,
      tvdb: item.service === 'SONARR' && raw.tvdbId > 0 ? String(raw.tvdbId) : null,
    };
    const idx = item.service === 'RADARR' ? this.movies : this.series;
    return idx.find(want, item.title, item.year, item.service === 'RADARR' ? !item.missing : item.inLibrary);
  }

  inProgress(jf) { return !!jf && (jf.canResume || (jf.isSeries && jf.id in this.inProgressSeries)); }
  /** The episode a show is at (half-watched or next), or the movie itself. */
  current(jf) { return jf && jf.isSeries ? (this.inProgressSeries[jf.id] || {}).ep || null : jf; }
  /** When you last watched it; "Continue watching" sorts on this, newest first. */
  lastWatched(jf) { return !jf ? 0 : jf.id in this.inProgressSeries ? this.inProgressSeries[jf.id].lastWatched : jf.lastPlayed; }
}
