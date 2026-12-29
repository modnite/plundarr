import json, os, sys, tempfile
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import keeper as K

d = tempfile.mkdtemp()
K.HOLD, K.STATE, K.NOTICES = d + '/hold', d + '/s.json', d + '/notices.json'
f = d + '/Show - S01E01 - x.mkv'
calls, seen, result, sent = [], [], {'ok': False, 'how': 'no English subtitles'}, {'arr': True}
show = dict(id=9, title='Show', originalLanguage=dict(name='Danish'), statistics=dict(episodeFileCount=1, sizeOnDisk=0))
file = dict(id=70, path=f, dateAdded='2999-01-01T00:00:00Z')


def arr(app, path, method='GET', data=None, timeout=0):
    if method != 'GET':
        return calls.append((method, path))
    if path == 'series': return [show]
    if path == 'movie': return []
    if path.startswith('episodefile'): return [dict(file)]
    if path.startswith('episode?'): return [dict(id=5, episodeFileId=file['id'], seasonNumber=1, episodeNumber=1)]
    if path.startswith('history'): return {'records': [dict(id=33, date='2026-01-02T00:00:00Z', episodeId=5)] if sent['arr'] else []}
    raise Exception(path)


def comes():
    file['id'] += 1
    show['statistics']['sizeOnDisk'] += 1
    open(f, 'w').write('x')
    calls.clear()
    K.new_files(s)


K.arr, K.check = arr, lambda p, o, get=True, must=False: (seen.append((o, must)), dict(result))[1]
s = K.load()
comes()
assert not calls and not s['files'], 'waits until the show is judged'
s['shows']['9'] = {'english': 'no'}
K.new_files(s)
assert calls == [('DELETE', 'episodefile/71'), ('POST', 'history/failed/33')], calls
assert os.path.exists(K.HOLD + '/' + os.path.basename(f)) and seen[-1] == ('da', False)

# a newer download by Plundarr itself is refused there
json.dump({'events': [dict(id=2000000001, eventType='grabbed', date='2026-01-03T00:00:00Z', episodeId=5)]}, open(d + '/plundarr.json', 'w'))
comes()
assert calls == [('DELETE', 'episodefile/72')] and json.load(open(d + '/refused.json')) == [{'engine': 'sonarr', 'id': 2000000001}], calls
comes()
assert len(json.load(open(d + '/refused.json'))) == 2
assert not s['notices']
comes()
assert not calls and len(s['notices']) == 1 and os.path.exists(f), 'kept after three tries'
K.save(s)
assert json.load(open(K.NOTICES))[0]['engine'] == 'sonarr'
n = len(seen)
K.new_files(s)
assert len(seen) == n, 'the same file is not judged twice'

s['wanting']['sonarr 5']['next'] = 0
result = dict(ok=True, how='found')
K.wanting(s)
assert not s['notices'] and not s['wanting'], 'the notice goes when subtitles turn up'
s['shows']['9']['english'] = 'yes'
comes()
assert seen[-1] == ('da', True) and not calls

show['title'] = 'The Dual'
L = lambda t: dict(title=t, seriesId=9, mappedSeriesId=9, languages=[dict(name='Danish')])
assert K.english_version(show, [L('The.Dual.S01E0%d.1080p' % i) for i in range(5)])[0] == 'no'
assert K.english_version(show, [L('The.Dual.S01E0%d.DUAL.1080p' % i) for i in range(5)])[0] == 'yes'
assert K.english_version(show, [])[0] == 'unclear'
assert K.cues_of_text(K.shift('1\n00:00:01,500 --> 00:00:02,000\nHello\n', 1.25)) == [[2.75, 3.25]]

# a search that fails, because Sonarr is away, changes nothing about the show
def away(app, path, method='GET', data=None, timeout=0):
    if path == 'qualityprofile': return [dict(name='Any', id=1), dict(name=K.OWN, id=7)]
    if path == 'series': return [dict(show, qualityProfileId=7, seasons=[dict(seasonNumber=1)])]
    if path.startswith('release'): seen.append(path); raise OSError('502')
    raise AssertionError((method, path))


K.arr, seen[:] = away, []
s['shows'] = {'9': {'title': 'Show', 'english': 'no', 'profile': 7, 'before': 1, 'next': 0}}
K.shows(s)
K.shows(s)
assert s['shows']['9']['profile'] == 7 and s['shows']['9']['next'] == 0 and len(seen) == 1, 'asked again an hour later, not at once'

# subtitles that are pictures are taken out ahead of time, but not while someone watches
P = lambda i, *subs: dict(Id=i, DateCreated=i, MediaSources=[dict(Id='m' + i, Size=1, MediaStreams=[dict(Type='Subtitle', Index=n, Language=l, Codec=c, IsTextSubtitleStream=c != 'PGSSUB') for n, (l, c) in enumerate(subs)])])
films, on, got = [P('1', ('fre', 'PGSSUB'), ('eng', 'PGSSUB')), P('2', ('eng', 'subrip'), ('eng', 'PGSSUB')), P('3', ('eng', 'PGSSUB')), P('4', ('fre', 'PGSSUB'))], [dict(NowPlayingItem={})], []
def jelly(path, method='GET', raw=False, timeout=90):
    if path.startswith('Items'): return dict(Items=films)
    if path == 'Sessions': return on
    got.append(path); return b''
K.jelly, K.save = jelly, lambda s: None
on[0]['NowPlayingItem'] = {'Name': 'x'}
K.ready(s)
assert not got
on.clear()
K.ready(s); K.ready(s)
assert got == ['Videos/3/m3/Subtitles/0/0/Stream.sup', 'Videos/1/m1/Subtitles/1/0/Stream.sup'], got
films.pop(0); K.ready(s)
assert list(s['pictures']) == ['m3 1']
print('all good')
