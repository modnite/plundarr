"""Plundarr language keeper: what Radarr and Sonarr can't tell from a name.

1. A foreign show gets the quality profile that fits: English only when an English version exists, its own language when none does.
2. A film or episode without English sound must have English subtitles that follow the speech. If they are missing, it looks for them;
   if none fit, a new download is refused and another one is looked for. Files that were there before are only reported.
3. English subtitles inside a file that are Blu-ray pictures, or that Plundarr can't pick out itself, are taken out by Jellyfin ahead of time.
   The first viewer would otherwise wait for them while Jellyfin reads the whole film.
"""
import base64, contextlib, json, os, re, shutil, sqlite3, sys, threading, time, traceback, urllib.error, urllib.parse, urllib.request
import xml.etree.ElementTree as ET
from datetime import datetime, timezone

ENGINES, STATE, NOTICES, HOLD = (os.environ.get(k, d) for k, d in (('ENGINES', '/engines'), ('STATE', '/state/state.json'), ('NOTICES', '/plundarr/notices.json'), ('HOLD', '/state/refused')))
VIA = os.environ.get('VIA', 'http://localhost:7575')  # Plundarr, which also answers while Radarr or Sonarr is away. Empty: ask those two directly
PORTS = {'sonarr': 8989, 'radarr': 7878}
OWN = 'Any, no English version'          # the profile that lets a show's own language through
OWN_ANYWAY = {'English', 'Japanese', 'Korean', 'Unknown', 'Original'}  # these need no profile of their own
ENG = {'eng', 'en', 'enm'}
DAY = 86400
log = lambda *a: print(datetime.now().strftime('%m-%d %H:%M:%S'), *a, flush=True)


# --- the other programs

def call(url, method='GET', data=None, headers={}, timeout=120, raw=False):
    r = urllib.request.Request(url, method=method, data=None if data is None else json.dumps(data).encode(), headers={'Content-Type': 'application/json', **headers})
    b = urllib.request.urlopen(r, timeout=timeout).read()
    return b if raw else json.loads(b) if b else None


def arr(app, path, method='GET', data=None, timeout=120):
    key = ET.parse(f'{ENGINES}/{app}/config.xml').getroot().findtext('ApiKey')
    at = f'{VIA}/{app}' if VIA else f'http://localhost:{PORTS[app]}'
    return call(f'{at}/api/v3/{path}', method, data, {'X-Api-Key': key}, timeout)


def jelly(path, method='GET', raw=False, timeout=90):
    db = sqlite3.connect(f'file:{ENGINES}/jellyfin/data/data/jellyfin.db?mode=ro&immutable=1', uri=True)
    key = db.execute("select AccessToken from ApiKeys where Name='refresh'").fetchone()[0]
    db.close()
    return call('http://localhost:8096/' + path, method, None, {'Authorization': f'MediaBrowser Token="{key}"'}, timeout, raw)


def load():
    try:
        return json.load(open(STATE))
    except FileNotFoundError:
        return {'since': datetime.now(timezone.utc).isoformat(), 'shows': {}, 'files': {}, 'tries': {}, 'notices': {}}


def save(s):
    for path, what in ((STATE, s), (NOTICES, [{'engine': k.split(' ')[0], 'message': m} for k, m in s['notices'].items()])):
        json.dump(what, open(path + '.new', 'w'), indent=1)
        os.replace(path + '.new', path)


# --- 1. does a show have an English version?

SUBS_ONLY = re.compile(r'(?i)\b(e|eng(lish)?|multi|m)[ ._-]?subs?\b|\bsub(bed|s)?\b|nordic')
SAYS_ENGLISH = re.compile(r'(?i)[ ._\[(-](dual|english|eng|en[ ._-](fr|es|sv|de|it))([ ._\])+-]|$)')


def english_version(show, releases):
    """'yes', 'no' or 'unclear', from the releases there are of it. An indexer that says only "English" often means the subtitles,
    so that counts when the name says it too, or when the show's own language is there as well."""
    mine = [r for r in releases if r.get('mappedSeriesId') == show['id'] or r.get('mappedEpisodeNumbers')]
    own = show['originalLanguage']['name']
    title = re.sub(r'\W+', '.', show['title'])
    english = set()
    for r in mine:
        langs, name = [l['name'] for l in r['languages']], r['title']
        after = name[len(title):] if re.sub(r'\W+', '.', name).lower().startswith(title.lower()) else name
        if not SUBS_ONLY.search(name) and ('English' in langs and own in langs or SAYS_ENGLISH.search(after)):
            english.add(re.sub(r'(?i)[^a-z0-9]', '', name)[:60])
    others = [r for r in mine if own in [l['name'] for l in r['languages']] or 'English' in [l['name'] for l in r['languages']]]
    if len(english) >= 2:
        return 'yes', len(english), len(others)
    return ('no' if len(others) >= 3 else 'unclear'), len(english), len(others)


LATER = {}  # shows whose search failed, and when to try again


def shows(state, only=None):
    profiles = {p['name']: p['id'] for p in arr('sonarr', 'qualityprofile')}
    own = profiles.get(OWN)
    if not own:
        return log('there is no profile', OWN)
    series = arr('sonarr', 'series')
    for k in [k for k in state['shows'] if int(k) not in {s['id'] for s in series}]:
        del state['shows'][k]
        state['notices'].pop(f'sonarr show {k}', None)
    for s in series:
        k, was = str(s['id']), state['shows'].get(str(s['id']))
        if s['originalLanguage']['name'] in OWN_ANYWAY or only and s['id'] not in only:
            continue
        if was and was['profile'] != s['qualityProfileId']:
            continue  # someone chose another one
        if (was and time.time() < was['next'] or time.time() < LATER.get(k, 0)) and not only:
            continue
        season = min([x['seasonNumber'] for x in s['seasons'] if x['seasonNumber'] > 0] or [1])
        try:
            found = arr('sonarr', f"release?seriesId={s['id']}&seasonNumber={season}", timeout=900)
        except Exception as e:
            log(s['title'], 'search failed, again in an hour:', e)
            LATER[k] = time.time() + 3600  # Sonarr may be away: that says nothing about the show, so its profile stays
            continue
        is_, n, m = english_version(s, found)
        before = was['before'] if was else s['qualityProfileId']
        want = own if is_ == 'no' else (profiles.get('Any', 1) if before == own else before)
        if want != s['qualityProfileId']:
            fresh = arr('sonarr', f"series/{s['id']}")
            fresh['qualityProfileId'] = want
            arr('sonarr', f"series/{s['id']}", 'PUT', fresh)
            if fresh['monitored']:
                arr('sonarr', 'command', 'POST', {'name': 'SeriesSearch', 'seriesId': s['id']})
        note = f'sonarr show {k}'
        if is_ == 'unclear':
            state['notices'][note] = f"{s['title']}: it isn't clear whether there is an English version, so for now it only downloads in English. Plundarr looks again every day."
        else:
            state['notices'].pop(note, None)
        state['shows'][k] = {'title': s['title'], 'english': is_, 'profile': want, 'before': before, 'next': time.time() + {'yes': 30, 'no': 7, 'unclear': 1}[is_] * DAY}
        log(s['title'], '| English version:', is_, f'({n} English, {m} in {s["originalLanguage"]["name"]}, of {len(found)})', '| profile', want)
        save(state)


# --- 2. subtitles that follow the speech

RATE, STEP = 16000, 100
NOT_SPOKEN = re.compile(r'(?i)sign|song|\bop\b|\bed\b|opening|ending|kara|title|typeset|lyric|note')
_model = None


def model():
    global _model
    if _model is None:
        from faster_whisper import WhisperModel
        _model = WhisperModel('base', device='cpu', compute_type='int8', cpu_threads=3, download_root='/state/models')
    return _model


def seconds(x):
    h, m, s = x.strip().replace(',', '.').split(':')
    return int(h) * 3600 + int(m) * 60 + float(s)


def from_ass(style, text, start, end):
    plain = re.sub(r'\{[^}]*\}', '', text).replace('\\N', ' ').strip()
    if not plain or NOT_SPOKEN.search(style) or re.search(r'\\(pos|move|an[4-9]|k\d)|\\p1', text) or re.match(r'^[♪#\[(].*[♪#\])]$', plain):
        return None
    return [start, end]


def cues_of_text(text):
    out = []
    if 'Dialogue:' in text:
        for l in text.splitlines():
            if l.startswith('Dialogue:'):
                p = l.split(':', 1)[1].split(',', 9)
                out.append(from_ass(p[3], p[9], seconds(p[1]), seconds(p[2])))
    else:
        for a, b, t in re.findall(r'(\d+:\d\d:\d\d[,.]\d+)\s*-->\s*(\d+:\d\d:\d\d[,.]\d+)[^\n]*\n(.*?)(?=\n\s*\n|\Z)', text.replace('\r', ''), re.S):
            out.append(from_ass('', re.sub(r'<[^>]*>', '', t).replace('\n', ' '), seconds(a), seconds(b)))
    return [c for c in out if c]


def look(path):
    """The sound tracks and full English subtitles of a file."""
    import av
    with av.open(path) as f:
        sound = [{'n': i, 'lang': (s.metadata.get('language') or 'und').lower(), 'title': s.metadata.get('title', '')} for i, s in enumerate(f.streams.audio)]
        subs = [{'index': s.index, 'codec': s.codec_context.name if s.codec_context else '', 'title': s.metadata.get('title', '')} for s in f.streams.subtitles
                if (s.metadata.get('language') or '').lower() in ENG and 'forced' not in str(s.disposition).lower() and 'forced' not in s.metadata.get('title', '').lower()]
    base = os.path.splitext(path)[0]
    beside = [p for p in (os.path.join(os.path.dirname(path), x) for x in os.listdir(os.path.dirname(path)))
              if p.startswith(base + '.') and re.search(r'(?i)\.(en|eng|english)(\.(sdh|cc|hi|\d+))*\.(srt|ass|ssa|vtt)$', p)]
    return sound, subs, beside


def speech(path, track):
    import av, numpy as np
    from faster_whisper.vad import VadOptions, get_speech_timestamps
    parts, resample = [], av.AudioResampler(format='s16', layout='mono', rate=RATE)
    with av.open(path) as f:
        s = f.streams.audio[track]
        first = None
        for frame in f.decode(s):
            if first is None:
                first = float(frame.pts * frame.time_base) if frame.pts is not None else 0.0
            for r in resample.resample(frame):
                parts.append(r.to_ndarray().reshape(-1))
        start = (first or 0) - (f.start_time or 0) / 1e6
    y = np.concatenate(parts).astype(np.float32) / 32768
    said = get_speech_timestamps(y, VadOptions(min_silence_duration_ms=150, speech_pad_ms=30, min_speech_duration_ms=150))
    return y, [[x['start'] / RATE + start, x['end'] / RATE + start] for x in said]


def heard(path, track):
    """The language spoken in a sound track, from five places in it."""
    import av, numpy as np
    votes, heard_in, resample = {}, 0, av.AudioResampler(format='s16', layout='mono', rate=RATE)
    with av.open(path) as f:
        s, long = f.streams.audio[track], (f.duration or 0) / 1e6
        for at in (.2, .35, .5, .65, .8):
            f.seek(int((long * at + (f.start_time or 0) / 1e6) * 1e6))
            got, n = [], 0
            for frame in f.decode(s):
                for x in resample.resample(frame):
                    got.append(x.to_ndarray().reshape(-1))
                    n += len(got[-1])
                if n >= 30 * RATE:
                    break
            if n > 5 * RATE:
                heard_in += 1
                for l, p in model().detect_language(np.concatenate(got)[:30 * RATE].astype(np.float32) / 32768)[2][:4]:
                    votes[l] = votes.get(l, 0) + p
                if heard_in == 2 and votes.get('en', 0) > 1.8:
                    break  # clearly English
    best = max(votes.items(), key=lambda v: v[1]) if votes else ('', 0)
    return best[0], best[1] / max(1, heard_in)


def cues_inside(path, index):
    import av
    out, shown = [], None
    with av.open(path) as f:
        s, zero = next(x for x in f.streams if x.index == index), (f.start_time or 0) / 1e6
        name = s.codec_context.name if s.codec_context else ''
        for p in f.demux(s):
            if p.pts is None or p.size == 0:
                continue
            at, long = float(p.pts * p.time_base) - zero, float((p.duration or 0) * p.time_base)
            if 'pgs' in name or 'dvd' in name:
                if shown is not None and (not long or 'pgs' in name):
                    out.append([shown, min(at, shown + 8)])
                    shown = None
                if 'dvd' in name:
                    out.append([at, at + (long or 3)])
                elif p.size > 60:
                    shown = at
                continue
            t = bytes(p).decode('utf8', 'replace')
            if name in ('ass', 'ssa'):
                q = t.split(',', 8)
                out.append(from_ass(q[2] if len(q) > 8 else '', q[-1], at, at + long))
            else:
                out.append(from_ass('', re.sub(r'<[^>]*>', '', t), at, at + long))
    return [c for c in out if c]


def compare(said, cues):
    """Where the subtitles are against the speech. Positive means they come too early."""
    import numpy as np
    if len(cues) < 20 or not said:
        return {'fits': False, 'why': f'only {len(cues)} lines', 'offset': None}
    n = int(max(said[-1][1], cues[-1][1]) * STEP) + 1

    def line(l):
        a = np.zeros(n, np.float32)
        for s, e in l:
            a[max(0, int(s * STEP)):max(0, int(e * STEP))] = 1
        return a

    def slide(a, b, most):
        a, b = a - a.mean(), b - b.mean()
        d = float(np.sqrt((a * a).sum() * (b * b).sum()))
        if not d:
            return 0.0, 0.0
        size = 2 ** int(np.ceil(np.log2(len(a) * 2)))
        r = np.fft.irfft(np.fft.rfft(a, size) * np.conj(np.fft.rfft(b, size)), size) / d
        r = np.concatenate([r[-most * STEP:], r[:most * STEP + 1]])
        i = int(r.argmax())
        return (i - most * STEP) / STEP, float(r[i])

    A, B = line(said), line(cues)
    offset, best = slide(A, B, 90)
    parts, P = [], 300 * STEP
    for q in range(0, max(1, n - P // 2), P):
        a, b = A[q:q + P], B[q:q + P]
        if a.sum() > 20 * STEP and b.sum() > 20 * STEP:
            o, c = slide(a, b, 20)
            if c > .3:
                parts.append(round(o, 2))
    covered = float((A * B).sum() / max(1, A.sum()))
    r = {'offset': round(offset, 2), 'match': round(best, 2), 'parts': parts, 'covered': round(covered, 2)}
    middle = sorted(parts)[len(parts) // 2] if parts else offset
    r['middle'] = middle
    # One odd stretch, such as a song, doesn't count. Two do.
    far = [p for p in parts if abs(p) > .6]
    r['steady'] = bool(parts) and sum(abs(p - middle) > .35 for p in parts) <= len(parts) // 6
    r['fits'] = best >= .28 and abs(middle) <= .4 and len(far) <= len(parts) // 6 and covered >= .5 and bool(parts)
    r['why'] = '' if r['fits'] else 'no match with the speech' if best < .28 else f'{abs(middle):.1f} s too {"early" if middle > 0 else "late"}' if abs(middle) > .4 else 'they drift' if len(far) > len(parts) // 6 else 'lines are missing'
    return r


def shift(text, by):
    def one(m):
        ass = m.group(0).count('.') and len(m.group(0).split('.')[-1]) == 2
        t = max(0, seconds(m.group(0)) + by)
        h, r = divmod(t, 3600)
        mi, s = divmod(r, 60)
        return f'{int(h)}:{int(mi):02}:{s:05.2f}' if ass else f'{int(h):02}:{int(mi):02}:{s:06.3f}'.replace('.', ',')
    return re.sub(r'\d+:\d\d:\d\d[,.]\d+', one, text)


def fetch(path, said):
    """English subtitles from Jellyfin's subtitle service that follow the speech, or None."""
    name = os.path.basename(path)
    items = []
    m = '/tvseries/' in path and re.search(r'(?i)\bS(\d+)E(\d+)', name)
    if m:
        show = path.split('/tvseries/')[1].split('/')[0]
        for s in jelly('Items?recursive=true&includeItemTypes=Series&fields=Path&searchTerm=' + urllib.parse.quote(re.split(r' \(| - ', show)[0]))['Items']:
            if os.path.basename(s.get('Path', '')) == show:
                items = [e for e in jelly(f"Shows/{s['Id']}/Episodes?fields=Path&season={int(m[1])}")['Items'] if os.path.basename(e.get('Path') or '') == name]
    else:
        items = [e for e in jelly('Items?recursive=true&includeItemTypes=Movie&fields=Path&searchTerm=' + urllib.parse.quote(re.split(r' \(', name)[0]))['Items'] if os.path.basename(e.get('Path') or '') == name]
    if not items:
        return None, 'Jellyfin does not know the file yet'
    found = jelly(f"Items/{items[0]['Id']}/RemoteSearch/Subtitles/eng")
    found.sort(key=lambda x: (not x.get('IsHashMatch'), -(x.get('DownloadCount') or 0)))
    best = 'none are offered' if not found else 'none of those offered fit'
    for x in found[:4]:
        try:
            text = jelly('Providers/Subtitles/Subtitles/' + urllib.parse.quote(x['Id'], safe=''), raw=True).decode('utf-8-sig', 'replace')
        except Exception as e:
            return None, f'the subtitle service has reached its limit for today ({e})'
        r = compare(said, cues_of_text(text))
        if not r['fits'] and r.get('steady') and r['match'] >= .28:
            text = shift(text, r['middle'])
            r = {**compare(said, cues_of_text(text)), 'moved': r['middle']}
        log('  ', x['Name'][:60], {k: v for k, v in r.items() if k != 'parts'})
        if r['fits']:
            to = os.path.splitext(path)[0] + ('.en.ass' if 'Dialogue:' in text else '.en.srt')
            open(to, 'w', encoding='utf8').write(text)
            own = os.stat(path)
            os.chown(to, own.st_uid, own.st_gid)
            return {**r, 'saved': os.path.basename(to)}, ''
    return None, best


def last_times(path, back):
    """The last time of the picture and of each sound track, read from `back` seconds before the end, or from the start with None."""
    import av
    with av.open(path) as f:
        picture = next((s for s in f.streams.video if 'attached_pic' not in str(s.disposition).lower()), None)
        if not picture or not f.duration:
            return None, {}
        sounds = {s.index: i for i, s in enumerate(f.streams.audio)}
        start = (f.start_time or 0) / 1e6
        if back is not None:
            f.seek(int(max(0, start + f.duration / 1e6 - back) * 1e6))
        seen, heard_to = None, {}
        for p in f.demux([picture, *f.streams.audio]):
            if p.pts is None:
                continue
            at = float(p.pts * p.time_base) - start
            if p.stream.index == picture.index:
                seen = max(seen or 0, at)
            else:
                n = sounds[p.stream.index]
                heard_to[n] = max(heard_to.get(n, 0), at)
    return seen, heard_to


def stops(path, n):
    """Words when sound track n ends long before the picture does, else ''."""
    for back in (300, None):  # the last minutes first; only if they look wrong, the whole file
        seen, heard_to = last_times(path, back)
        if back is None and not seen:
            return ''
        if seen and seen - heard_to.get(n, 0) <= max(180, seen * .04):
            return ''
    clock = lambda x: f'{int(x // 3600)}:{int(x % 3600 // 60):02}:{int(x % 60):02}'
    return f'the sound stops at {clock(heard_to.get(n, 0))} of {clock(seen)}'


def check(path, original, get=True, must=False):
    """{'ok': bool, 'how': words}. The file must have English sound, or its own language with English subtitles that fit. With must, only English sound will do."""
    sound, subs, beside = look(path)
    english = next((s for s in sound if s['lang'] in ENG and 'comment' not in s['title'].lower()), None)
    if sound:
        short = stops(path, (english or next((s for s in sound if original and same(s['lang'], original)), sound[0]))['n'])
        if short:
            return {'ok': False, 'how': short, 'wrong': True, 'short': True}
    if english:
        lang, sure = heard(path, english['n'])
        if lang == 'en' or sure < .7:
            return {'ok': True, 'how': 'English sound'}
        english['lang'] = 'und'  # marked wrong
    if not sound:
        return {'ok': True, 'how': 'no sound track'}
    track = next((s for s in sound if original and same(s['lang'], original)), sound[0])
    if track['lang'] in ('und', '') or original and not same(track['lang'], original):  # not marked, or perhaps marked wrong
        lang, sure = heard(path, track['n'])
        if lang == 'en' and sure > .5:
            return {'ok': True, 'how': 'English sound, not marked'}
        if original and lang and lang != original[:2] and sure > .5:
            return {'ok': False, 'how': f'spoken in another language ({lang})', 'wrong': True}
    if must:
        return {'ok': False, 'how': 'no English sound, though there is an English version', 'wrong': True}
    _, said = speech(path, track['n'])
    results = []
    for s in subs:
        r = compare(said, cues_inside(path, s['index']))
        results.append((f"track {s['index']}", r))
    for p in beside:
        r = compare(said, cues_of_text(open(p, encoding='utf-8-sig', errors='replace').read()))
        results.append((os.path.basename(p)[-12:], r))
    good = [x for x in results if x[1]['fits']]
    if good:
        n, r = max(good, key=lambda x: x[1]['match'])
        return {'ok': True, 'how': 'English subtitles fit', 'from': n, **{k: r[k] for k in ('middle', 'match', 'parts', 'covered')}}
    why = '; '.join(f"{n}: {r['why']}" for n, r in results) or 'no English subtitles'
    if get:
        got, no = fetch(path, said)
        if got:
            return {'ok': True, 'how': 'English subtitles found and saved', 'was': why, **{k: got.get(k) for k in ('saved', 'middle', 'match', 'moved', 'parts', 'covered')}}
        why += f'; {no}'
    return {'ok': False, 'how': why, 'results': [r for _, r in results]}


def code(name):
    return {'French': 'fr', 'German': 'de', 'Spanish': 'es', 'Swedish': 'sv', 'Chinese': 'zh', 'Dutch': 'nl', 'Icelandic': 'is', 'Czech': 'cs', 'Greek': 'el', 'Persian': 'fa'}.get(name, name[:2].lower() if name not in ('Unknown', 'Original') else '')


def same(tag, short):
    long = {'ja': ('jpn',), 'ko': ('kor',), 'fr': ('fre', 'fra'), 'de': ('ger', 'deu'), 'es': ('spa',), 'sv': ('swe',), 'zh': ('chi', 'zho'), 'nl': ('dut', 'nld'), 'is': ('ice', 'isl'), 'cs': ('cze', 'ces'), 'el': ('gre', 'ell'), 'fa': ('per', 'fas')}
    return tag == short or tag in long.get(short, ()) or short not in long and tag[:2] == short


def lists(state):
    """The files that came since the last time, with what they are of. The histories don't name them all, so this goes by the lists."""
    since = state['since']
    for m in arr('radarr', 'movie'):
        f = m.get('movieFile')
        if f and f['dateAdded'] > since:
            yield 'radarr', m, None, f
    sizes = state.setdefault('sizes', {})
    for s in arr('sonarr', 'series'):
        k, now = str(s['id']), [s['statistics']['episodeFileCount'], s['statistics']['sizeOnDisk']]
        if sizes.get(k) == now:
            continue
        files = [f for f in arr('sonarr', f"episodefile?seriesId={s['id']}") if f['dateAdded'] > since]
        episodes = {e['episodeFileId']: e for e in reversed(arr('sonarr', f"episode?seriesId={s['id']}"))} if files else {}
        state['later'] = False
        for f in files:
            if f['id'] in episodes:
                yield 'sonarr', s, episodes[f['id']], f
        if not state.pop('later'):
            sizes[k] = now


def new_files(state):
    """What Radarr and Sonarr took in since the last time."""
    state.pop('marks', None)
    for app, of, episode, f in lists(state):
        key = f"{app} file {f['id']}"
        if key in state['files']:
            continue
        path = f['path']
        if not os.path.exists(path):
            continue
        own = (of.get('originalLanguage') or {}).get('name', '')
        must = own == 'English'
        if app == 'sonarr' and own not in OWN_ANYWAY and own:
            known = state['shows'].get(str(of['id']))
            if not known:
                state['later'] = True  # first find out whether there is an English version
                continue
            must = known['english'] != 'no'
        r = check(path, code(own), must=must)
        about = (episode or of)['id']
        again = f'{app} {about}'
        if not r['ok'] and 'does not know the file yet' in r['how'] and state['tries'].get(again + ' wait', 0) < 6:
            state['tries'][again + ' wait'] = state['tries'].get(again + ' wait', 0) + 1
            state['later'] = True
            continue
        state['tries'].pop(again + ' wait', None)
        r.pop('results', None)
        state['files'][key] = {'path': path, 'at': f['dateAdded'], **r}
        title = of['title'] + (f" S{episode['seasonNumber']:02}E{episode['episodeNumber']:02}" if episode else '')
        log(title, '|', 'ok' if r['ok'] else 'REFUSED', '|', r['how'])
        if r['ok']:
            state['notices'].pop(again, None)
            state['tries'].pop(again, None)
        else:
            refuse(state, app, about, f, again, title, r, must, code(own))
        save(state)
    old = sorted(state['files'], key=lambda k: state['files'][k].get('at', ''))
    if len(old) > 3000:
        state['since'] = state['files'][old[-2000]].get('at') or state['since']
        for k in old[:-2000]:
            del state['files'][k]


def sent_by(app, about):
    """Who last sent a download for this: ('arr' or 'plundarr', id in that history), or None."""
    what = 'episodeId' if app == 'sonarr' else 'movieId'
    theirs = arr(app, f'history?pageSize=50&sortKey=date&sortDirection=descending&eventType=1&{what}={about}' if app == 'sonarr' else f'history/movie?movieId={about}&eventType=grabbed')
    theirs = theirs['records'] if isinstance(theirs, dict) else theirs
    found = [(h['date'][:19], 'arr', h['id']) for h in theirs if h.get(what) == about]
    try:
        found += [(e['date'][:19], 'plundarr', e['id']) for e in json.load(open(os.path.dirname(NOTICES) + '/plundarr.json')).get('events', []) if e['eventType'] == 'grabbed' and e.get(what) == about]
    except (OSError, ValueError):
        pass
    return max(found)[1:] if found else None


def refuse(state, app, about, f, again, title, r, must, original):
    """Sets a new file aside and has another release looked for, three times at most."""
    n, path = state['tries'].get(again, 0), f['path']
    sent = sent_by(app, about) if n < 3 else None
    if not sent:
        state.setdefault('wanting', {})[again] = {'path': path, 'title': title, 'must': must, 'original': original, 'next': time.time() + DAY}
        want = 'whole sound' if r.get('short') else 'English' if must else 'English or with English subtitles that fit'
        state['notices'][again] = f"{title}: no copy found with {want} ({r['how']}). The last one was kept."
        return
    state['tries'][again] = n + 1
    os.makedirs(HOLD, exist_ok=True)
    to = os.path.join(HOLD, os.path.basename(path))
    shutil.copy2(path, to + '.part')
    os.replace(to + '.part', to)
    os.utime(to)
    arr(app, f"{'episodefile' if app == 'sonarr' else 'moviefile'}/{f['id']}", 'DELETE')
    who, id_ = sent  # not this release again, and look for another
    if who == 'arr':
        arr(app, f'history/failed/{id_}', 'POST')
    else:
        file = os.path.dirname(NOTICES) + '/refused.json'
        try:
            more = json.load(open(file))
        except (OSError, ValueError):
            more = []
        json.dump(more + [{'engine': app, 'id': id_}], open(file + '.new', 'w'))
        os.replace(file + '.new', file)
    log('   set aside, looking for another copy, try', n + 1)


def wanting(state):
    """Looks again once a day for subtitles of what was kept without them."""
    for again, w in list(state.get('wanting', {}).items()):
        if time.time() < w['next']:
            continue
        if not os.path.exists(w['path']):  # replaced or removed since
            r = {'ok': True, 'how': 'gone'}
        else:
            r = check(w['path'], w['original'], must=w.get('must', False))
        log(w['title'], '|', 'ok' if r['ok'] else 'still not', '|', r['how'])
        if r['ok']:
            del state['wanting'][again]
            state['notices'].pop(again, None)
        else:
            w['next'] = time.time() + DAY
        save(state)


def indexed(path):
    """Whether the index of an mkv says where its text subtitles are, for every one of those tracks."""
    if not path.lower().endswith('.mkv'):
        return False
    try:
        with open(path, 'rb') as f:
            return reads_index(f)
    except Exception:
        return False


def reads_index(f):
    def head(at):
        f.seek(at)
        b = f.read(12)
        a = 9 - b[0].bit_length()
        n = 9 - b[a].bit_length()
        size = int.from_bytes(b[a:a + n], 'big') & ((1 << 7 * n) - 1)
        return int.from_bytes(b[:a], 'big'), size if size != (1 << 7 * n) - 1 else -1, at + a + n

    def parts(b):
        at = 0
        while at < len(b):
            a = 9 - b[at].bit_length()
            n = 9 - b[at + a].bit_length()
            size, to = int.from_bytes(b[at + a:at + a + n], 'big') & ((1 << 7 * n) - 1), at + a + n
            yield int.from_bytes(b[at:at + a], 'big'), b[to:to + size]
            at = to + size

    def body(at, what):
        id, size, to = head(at)
        if id != what or not 0 <= size < 128 << 20:
            raise ValueError('not there')
        f.seek(to)
        return f.read(size)

    num = lambda b: int.from_bytes(b, 'big')
    _, size, to = head(0)
    _, _, start = head(to + size)
    at, where = start, {}
    while True:
        id, size, to = head(at)
        if id == 0x1F43B675 or size < 0:
            break
        where[id] = at
        if id == 0x114D9B74:
            for _, b in parts(body(at, id)):
                d = dict(parts(b)) if _ == 0x4DBB else {}
                if 0x53AB in d and 0x53AC in d:
                    where.setdefault(num(d[0x53AB]), start + num(d[0x53AC]))
        at = to + size
    text = set()
    for id, b in parts(body(where[0x1654AE6B], 0x1654AE6B)):
        d = dict(parts(b)) if id == 0xAE else {}
        if num(d.get(0x83, b'')) == 0x11 and d.get(0x86, b'').startswith(b'S_TEXT'):
            text.add(num(d[0xD7]))
    for id, b in parts(body(where[0x1C53BB6B], 0x1C53BB6B)):
        for k, x in parts(b) if id == 0xBB else ():
            if k == 0xB7:
                d = dict(parts(x))
                if 0xF0 in d:
                    text.discard(num(d.get(0xF7, b'')))
    return not text


def inside(items):
    """The titles with English subtitles inside the file, newest first: (key, id, file id, track, kind, path). Reading one track
    out makes Jellyfin read the whole file and keep all of its text tracks, so one is enough; Blu-ray pictures only where
    there is no text."""
    out = []
    for i in sorted(items, key=lambda i: i.get('DateCreated') or '', reverse=True):
        for m in i.get('MediaSources') or []:
            path = m.get('Path') or ''
            # The compression's own files, and films that are still arriving.
            if '.small.plundarr' in path or '/.plundarr-original/' in path or path.startswith('http'):
                continue
            subs = [t for t in m.get('MediaStreams') or [] if t.get('Type') == 'Subtitle' and (t.get('Language') or 'eng').lower() in ENG]
            blu = [t for t in subs if (t.get('Codec') or '').lower() in ('pgssub', 'hdmv_pgs_subtitle') and not t.get('IsExternal')]
            text = [t for t in subs if t.get('IsTextSubtitleStream')]
            own = [t for t in text if not t.get('IsExternal')]
            if own:
                kind = 'ass' if (own[0].get('Codec') or '').lower() in ('ass', 'ssa') else 'vtt'
                out.append((f"{m['Id']} {m.get('Size')} text", i['Id'], m['Id'], own[0]['Index'], kind, path))
            elif blu and not text:
                out.append((f"{m['Id']} {m.get('Size')}", i['Id'], m['Id'], blu[0]['Index'], 'sup', path))
    return out

HOLD_OFF = '/plundarr/compressor/hold'  # while this is fresh, the compression waits: both read the same disk


@contextlib.contextmanager
def alone():
    done = threading.Event()

    def keep():
        while True:
            try:
                os.makedirs(os.path.dirname(HOLD_OFF), exist_ok=True)
                open(HOLD_OFF, 'w').close()
            except OSError as e:
                log('the compression is not told to wait:', e)
            if done.wait(30):
                return
    t = threading.Thread(target=keep, daemon=True)
    t.start()
    try:
        yield
    finally:
        done.set()
        t.join()
        try:
            os.remove(HOLD_OFF)
        except OSError:
            pass


GAP = 3  # after each film, this many times as long is left to the compression


def ready(state, most=600):
    """Has Jellyfin take those out, one film at a time and only while nobody is watching."""
    todo = inside(jelly('Items?Recursive=true&IncludeItemTypes=Movie,Episode&Fields=MediaSources,DateCreated&collapseBoxSetItems=false')['Items'])
    done, end = state.setdefault('pictures', {}), time.time() + most
    for key in set(done) - {t[0] for t in todo}:
        del done[key]
    for key, item, source, track, kind, path in todo:
        if done.get(key, 0) >= 3:  # 3: taken out, or tried three times
            continue
        if time.time() > end or any(x.get('NowPlayingItem') for x in jelly('Sessions')):
            return
        if kind != 'sup' and indexed(path):  # Plundarr picks these out itself in seconds
            done[key] = 3
            save(state)
            continue
        began = time.time()
        try:
            with alone():
                jelly(f'Videos/{item}/{source}/Subtitles/{track}/0/Stream.{kind}', raw=True, timeout=600)
            done[key] = 3
        except Exception as e:
            done[key] = done.get(key, 0) + 1
            log('subtitles of', item, 'not taken out:', repr(e)[:200])
        save(state)
        time.sleep(min(GAP * (time.time() - began), 900))  # the compression gets most of the time

def tidy():
    if os.path.isdir(HOLD):
        for x in os.scandir(HOLD):
            if time.time() - x.stat().st_mtime > 14 * DAY:
                os.remove(x.path)


def main():
    if len(sys.argv) > 2 and sys.argv[1] == 'check':  # by hand: check LANGUAGE FILE...
        for p in sys.argv[3:]:
            print(json.dumps({'f': p, **check(p, sys.argv[2])}), flush=True)
        return
    if len(sys.argv) > 2 and sys.argv[1] == 'list':  # a file of {f, original}, answers in the next
        done = {json.loads(l)['f'] for l in open(sys.argv[3])} if os.path.exists(sys.argv[3]) else set()
        for x in json.load(open(sys.argv[2])):
            if x['f'] in done:
                continue
            try:
                r = check(x['f'], x['original'], '--get' in sys.argv)
            except Exception as e:
                r = {'ok': None, 'how': repr(e)[:300]}
            print(json.dumps({'f': x['f'], **r}), file=open(sys.argv[3], 'a'), flush=True)
        return
    state = load()
    if len(sys.argv) > 2 and sys.argv[1] == 'show':
        return shows(state, [int(x) for x in sys.argv[2:]])
    log('watching')
    while True:
        for step in (shows, new_files, wanting, ready):
            try:
                step(state)
            except Exception:
                traceback.print_exc()
        tidy()
        save(state)
        time.sleep(120)


if __name__ == '__main__':
    main()
