"""Judges a change by its code, not by its title, and compares it with the Jellyfin that runs here. Fixed rules, nothing learns."""
import re

# ---- what a change does

SECURITY, GUARD, DATA, CRASH, PLAYBACK = 'security', 'guard', 'data', 'crash', 'playback'
# (kind, points, added lines or any, what to look for, what that means)
SIGNS = [
    (SECURITY, 6, '+', r'\[Authorize|IsAdministrator|HasPermission\(|PermissionKind\.|\bForbid\(|\bUnauthorized\(|SecurityException|AssertCan|IsParentalAllowed|IsVisible\w*\(|User\.GetUserId\(|RequestHelpers\.GetUserId|GetUserById\(|ContainsUser\(', 'checks who may do something'),
    (SECURITY, 6, '+', r'GetFullPath|GetInvalidFileName|PathHelper\.|IsContainedIn|GetSafe\w*Name|Path\.GetFileName\(|IsPathRooted|ContainsSubPath|GetRelativePath|\.\./|StartsWith\([^)]*(path|dir|root|folder)|GetValidFilename', 'checks a file path'),
    (SECURITY, 6, '+', r'HtmlEncode|Sanitiz|ArgumentList|Normali[sz]ePath\(|Replace\("(\\\\|\\"|\'|\\\\?\'")|Escape\w*\(|RegularExpression\(|StringLength|MaxLength|FixedTimeEquals|DtdProcessing|XmlResolver|ContentDisposition|Content-Disposition|nosniff|Uri\.(Is|Try)|IsFile\b|char\.IsAscii|IsLetterOrDigit|AllowedCharacters|InvalidChars', 'cleans what comes from outside'),
    (SECURITY, 6, '*', r'ForwardedHeaders|MapToIPv4|IsInLocalNetwork|KnownProx|HasRemoteAccess|IsIPv4MappedToIPv6|AllowedTags|BlockedTags|BlockUnrated|ParentalRating|AllowAnonymous', 'touches the rules for who may see or do what'),
    (SECURITY, 4, '-', r'\[From(Query|Route|Body)|\[Http(Get|Post|Delete|Head)', 'takes away something that could be asked from outside'),
    (DATA, 5, '*', r'ExecuteDelete|RemoveRange|File\.Delete|Directory\.Delete|DeleteItem|DeleteFile|BeginTransaction|\.Commit\(|wal_checkpoint|UserData\b|Reattach|OwnerId|SaveChanges', 'changes what is stored or deleted'),
    (CRASH, 4, '+', r'\block\s*\(|LockAsync|\bLock\b|Semaphore|Interlocked|Concurrent(Dictionary|Bag|Queue)|AsyncKeyedLock|LockHelper|ReaderWriter|\.Kill\(|WaitForExit|Timeout|TimeSpan\.From|CancellationToken|IsCancellationRequested|await using|using var|Dispose\(', 'changes how things wait for each other'),
    (CRASH, 3, '+', r'\bis null\b|is not null|[!=]= null|\?\.|TryParse|TryGet\w*\(|\bcatch\b|File\.Exists|Directory\.Exists|\.Exists\b|(Count|Length)\s*(>|==|<|>=)\s*\d|IsNullOrEmpty|IsNullOrWhiteSpace|\.Any\(|\bcontinue;|Distinct(By)?\(|InvariantCulture|FirstOrDefault|\?\?', 'checks for something that may be missing'),
]
VIDEO = r'EncodingHelper|StreamBuilder|DynamicHls|SubtitleEncoder|MediaEncoder|StreamingHelpers|StreamInfo|TranscodeManager|AttachmentExtractor|HlsSegment|EncodingUtils|ProbeResult|MediaInfoHelper|MediaSourceManager|/VideosController|KeyframeExtraction|DynamicHlsPlaylist'
AREAS = [('subtitles', r'subtitle'), ('playback', VIDEO + r'|mediaencoding|streaming|transcod|playstate|trickplay|/session/|/dlna/'),
         ('library', r'emby\.naming|/(library|io|providers|localmetadata|images|playlists|collections|tv|sorting)/|mediabrowser\.(providers|localmetadata|xbmcmetadata)/|/entities/|drawing'),
         ('database', r'server\.implementations/item|jellyfin\.database|/data/|/migrations/|fullsystembackup'),
         ('accounts', r'users?/|usermanager|security|auth|devices?/|networking|/controllers/|quickconnect|jellyfin\.server/|httpserver'), ('server', r'\.cs$')]
NO_CODE = r'(^|/)tests?/|\.tests/|\.github/|\.(md|json|yml|yaml|props|targets|editorconfig|txt|csproj|sln|slnx|xml|sh)$|localization/core|openapi|(snapshot|designer)\.cs$|SharedVersion|AssemblyInfo|/fuzz/'
FIX = r'\bfix|prevent|avoid|resolve[sd]?\b|\bdon.?t\b|\bdo not\b|\bstop\b|correct|handle|\bkeep\b|restore|\bskip\b|ensure|always|\bonly\b|\bproperly\b'
BAD = r'crash|hang(s|ing)?\b|dead ?lock|freez|corrupt|data loss|los(e|es|ing)\b|leak|exponential|infinite|too many|gaps?\b|out of sync|desync|\bstale\b|wrong|never |fail(s|ed|ing)?\b|full library scan|missing|\bslow|nullreference|foreign key|exception|bypass|vulnerab|security|cve-|ghsa|traversal|inject'
# Says that it is about security. Without one of these a check in the code is only that, a check.
SAYS_SECURITY = r'\bsecrets?\b|\blog(ging)?\b.*(token|password)|secur|vulnerab|cve-|ghsa|bypass|travers|inject|\bxss|\bssrf|\bxxe|spoof|permission|unauthori[sz]|authori[sz]ation|authenticat|access (check|control)|parental|sanitiz|\bleak(s|ing)? (user|token|password|key)|expos(e|es|ing)\b.*(user|token|password|key|path)|arbitrary'
CLEAN_UP = r'typos?\b|spelling|warnings?\b|comments?\b|obsolete|deprecat|clean ?-?up|refactor|renam'
WORDING = re.compile(r'^\s*($|//|/?\*|using [\w.= ]+;|[{}();\[\],]+$|\[(Obsolete|Produces|SuppressMessage|ApiExplorerSettings|Tags|EndpointName|Description)|#(region|endregion|pragma|nullable)|_?logger\.|namespace )|<(summary|param|returns|remarks|inheritdoc)', re.I)


LOG = re.compile(r'^\s*_?logger\.', re.I)
SECRET = r'(?<!cancellation)token|secret|passw(or)?d|\b(api|access|private|encryption)?[ _]?key\b|api_?key|credential'


def moved(parts, wording):
    """Lines that are in another order now, or in another block. Whole files that shift don't count."""
    out, files = [], {}
    for file, _, body in parts:
        files.setdefault(file, []).extend(body)
    for body in files.values():
        if any(re.match(r'[+-]\s*namespace ', x) for x in body):
            continue
        minus, plus = ([x[1:].rstrip() for x in body if x[0] == s and not wording(x[1:])] for s in '-+')
        both = {x.strip() for x in minus} & {x.strip() for x in plus}
        minus, plus = ([x for x in l if x.strip() in both] for l in (minus, plus))
        if minus != plus:
            out += plus
    return out


class Change:
    """A change taken apart: files it touches, lines it adds and takes away, and the methods they are in."""

    def __init__(self, diff, title=''):
        self.files, self.plus, self.minus, self.parts, self.tests, self.moved, self.unsaid = [], [], [], [], 0, [], []
        file, part = '', None
        for l in diff.splitlines():
            if l.startswith('diff --git '):
                m = re.search(r' b/(.*?)"?$', l)
                file, part = m[1] if m else '', None
                if not re.search(NO_CODE, file, re.I) and file.endswith('.cs'):
                    self.files.append(file)
            elif l.startswith('@@'):
                m = re.search(r'^@@.*?@@ ?(.*)$', l)
                part = [file, m[1] if m else '', []]
                if self.files and self.files[-1] == file:
                    self.parts.append(part)
            elif part and l[:1] in '+-' and not l.startswith(('+++', '---')):
                if self.files and self.files[-1] == file:
                    (self.plus if l[0] == '+' else self.minus).append(l[1:])
                    part[2].append(l)
                elif l[0] == '+' and re.search(r'\[(Fact|Theory|InlineData|MemberData)', l):
                    self.tests += 1
        # What goes into the log is only wording, unless it is a secret.
        logs = [x for x in self.minus if LOG.search(x)]
        secret = bool(re.search(SECRET, '\n'.join(logs), re.I)) or bool(logs and re.search(SECRET, title, re.I))
        self.unsaid = [x for x in logs if x.strip() not in {y.strip() for y in self.plus}] if secret else []
        self.wording = lambda x: bool(WORDING.search(x)) and not (secret and LOG.search(x))
        self.moved = moved(self.parts, self.wording)
        # A line that only moved is told apart from one that is new.
        there, gone = {x.strip() for x in self.plus}, {x.strip() for x in self.minus}
        self.plus = [x for x in self.plus if x.strip() not in gone and not self.wording(x)]
        self.minus = [x for x in self.minus if x.strip() not in there and not self.wording(x)]
        for p in self.parts:
            p[2] = [x[1:] for x in p[2]]

    def methods(self):
        """The names of the methods around the changed lines, by file."""
        out = {}
        for file, head, body in self.parts:
            names = re.findall(r'(\w+)\s*(?:<[^>()]*>)?\(', head)[:1] + re.findall(r'^\s*(?:public|private|internal|protected)[^=;(]*?(\w+)\s*(?:<[^>()]*>)?\(', '\n'.join(body), re.M)
            out.setdefault(file, set()).update(names)
        return out


def judge(c, title='', text='', stable=False, private=False):
    """Gives (points, kind, area, reasons). The code decides. The title can only add to it."""
    size = len(c.plus) + len(c.minus)
    if not c.files or not size and not c.moved:
        return 0, '', '', ['no code of the program changes']
    area = next(a for a, r in AREAS if re.search(r, '\n'.join(c.files), re.I))
    plus, every = '\n'.join(c.plus), '\n'.join(c.plus + c.minus)
    found, reasons, kind = {}, [], ''
    for k, n, where, what, say in SIGNS:
        # Asked from outside in another way isn't taken away.
        if where == '-' and len(re.findall(what, '\n'.join(c.minus))) <= len(re.findall(what, plus)):
            continue
        if re.search(what, {'+': plus, '-': '\n'.join(c.minus), '*': every}[where], re.I if k == SECURITY else 0):
            found[k] = max(found.get(k, 0), n)
            reasons.append(say)
    if c.unsaid and len(re.findall(SECRET, '\n'.join(c.minus), re.I)) > len(re.findall(SECRET, plus, re.I)):
        found[SECURITY] = 6
        reasons.insert(0, 'keeps secrets out of the log')
    # The same lines in another order or block can do something else.
    for k, n, where, what, say in SIGNS:
        if k not in found and where != '-' and re.search(what, '\n'.join(c.moved), re.I if k == SECURITY else 0):
            found[k] = n - 2
            reasons.append(say + ', in lines that moved')
    # Strings of ffmpeg options, or code that decides how something is played.
    if re.search(VIDEO, '\n'.join(c.files), re.I):
        found[PLAYBACK] = 4
        reasons.append('changes how something is played or converted')
    if area == 'database' and DATA not in found:
        found[DATA] = 3
        reasons.append("changes how the library's data is kept")
    if private:
        found[SECURITY] = 9
        reasons.insert(0, "comes from a private security report")
    n = max(found.values(), default=0)
    if found:
        kind = max(found, key=lambda k: found[k])
    if stable:
        n += 2
        reasons.append('Jellyfin put it in a stable release')
    if c.tests:
        n += 1
        reasons.append('has a test of its own')
    if re.search(CLEAN_UP, title, re.I) and not stable:
        n -= 1
    elif re.search(BAD, title, re.I):
        n += 2
    elif re.search(FIX, title, re.I):
        n += 1
    # New features and clean-ups are large. Repairs seldom are.
    if size > 400 and not private:
        n -= 3
    elif size > 150 and not private:
        n -= 1
    elif size <= 40 and area not in ('accounts', 'server'):
        n += 1
        reasons.append('small and aimed at one thing')
    if kind == SECURITY and not private and not re.search(SAYS_SECURITY, title + '\n' + text, re.I):
        kind = GUARD
    # Code of the program that says nothing is still for a person to look at.
    if n <= 0 and size <= 150:
        n = 1
        reasons.append('only a few lines, and nothing says what they are for' if size else 'only moves lines')
    return n, kind, area, reasons


# ---- whether it matters here

def _n(f, group, *names):
    """How many of something there are here. None when it isn't known."""
    if f is None or group in f.get('missing', []) or group not in f:
        return None
    return sum(v for k, v in f[group].items() if any(re.fullmatch(x, k, re.I) for x in names))


def _has(what, missing=None):
    def test(f):
        return None if f is None or (missing or what) in f['missing'] else f['has'].get(what, 0)
    return test


def _formats(*names):
    return lambda f: _n(f, 'formats', *names)


def _hardware(*names):
    def test(f):
        return None if f is None or 'conversion settings' in f['missing'] else int((f.get('hardware') or 'none').lower() in names)
    return test


def _on(name, part='settings'):
    def test(f):
        return None if f is None or part in f['missing'] or name not in f['on'] else int(f['on'][name])
    return test


def _music(f):
    k, s = _n(f, 'kinds', 'music', 'musicvideos'), _has('songs')(f)
    return None if k is None or s is None else k + s


def _limited(f):
    return None if f is None or 'accounts' in f['missing'] else f['accounts'].get('limited', 0)


def _accounts(f):
    return None if f is None or 'accounts' in f['missing'] else max(f['accounts'].get('all', 0) - 1, 0)


def _apps(*names):
    return lambda f: _n(f, 'apps', *names)


def _plugin(name):
    return lambda f: None if f is None or 'plugins' in f['missing'] else sum(bool(re.search(name, p, re.I)) for p in f['plugins'])


NEVER = lambda f: 0
# (what it is about, how to see that, how much of that is here, words for yes, words for no)
ABOUT = [
    ('live TV', r'live ?tv|\btuner|schedules? ?direct|xmltv|hdhomerun|m3u(?!8)|\bepg\b|/listings/|listingsmanager', _has('tuners'), '{n} tuners are set up', 'no TV tuner is set up'),
    ('music', r'music|album|artist|lyric|normali[sz]ation(task|gain)|audiofileprober|\batl\b|id3v|audiodb|listenbrainz|replaygain', _music, 'there is music in the library', 'there is no music in the library'),
    ('books', r'audio ?book|\bbooks?\b|comic|epub|bookprovider|bookresolver', _has('books'), 'there are {n} books', 'there are no books'),
    ('photos', r'\bphotos?\b|photoalbum|photoprovider', _has('photos'), 'there are {n} photos', 'there are no photos'),
    ('Windows', r'\bwindows\b|iswindows|d3d11|dxva|\bamf\b|\.bat\b', NEVER, '', 'the server runs on Linux'),
    ('Mac', r'videotoolbox|macos|\bosx\b', NEVER, '', 'the server runs on Linux'),
    ('NVIDIA', r'nvenc|nvdec|cuda|cuvid', _hardware('nvenc'), 'NVIDIA does the converting', "NVIDIA isn't used for converting"),
    ('Intel Quick Sync', r'\bqsv|quick ?sync|qsv\b', _hardware('qsv'), 'Quick Sync does the converting', "Quick Sync isn't used for converting"),
    ('VA-API', r'vaapi|va-vk|vulkan', _hardware('vaapi', 'qsv'), 'VA-API does the converting', "VA-API isn't used for converting"),
    ('Rockchip', r'rkmpp|rkrga|rockchip', _hardware('rkmpp'), 'Rockchip does the converting', "there is no Rockchip chip"),
    ('Raspberry Pi', r'v4l2', _hardware('v4l2m2m'), 'V4L2 does the converting', "V4L2 isn't used"),
    ('Dolby Vision', r'dolby ?vision|\bdovi|dovi\b|dvprofile|\bdv(h|he)1?\b|\brpu', _formats(r'range DOVI.*'), '{n} files have Dolby Vision', 'no file has Dolby Vision'),
    ('HDR10+', r'hdr10\+|hdr10 ?plus', _formats(r'range .*HDR10Plus.*'), '{n} files have HDR10+', 'no file has HDR10+'),
    ('HDR', r'\bhdr|tone-?map|\bhlg\b', _formats(r'range (HDR|HLG|DOVI).*'), '{n} files have HDR', 'no file has HDR'),
    ('AV1', r'\bav1|av1\b', _formats('video av1'), '{n} files are AV1', 'no file is AV1'),
    ('VP8 and VP9', r'\bvp[89]|webm', _formats(r'video vp[89]', 'container webm'), '{n} files are VP9 or WebM', 'no file is VP9 or WebM'),
    ('MPEG-2 and VC-1', r'mpeg-?2(?!ts)|\bvc-?1\b', _formats('video mpeg2video', 'video vc1'), '{n} files are MPEG-2 or VC-1', 'no file is MPEG-2 or VC-1'),
    ('interlaced video', r'interlac', _formats('video interlaced'), '{n} files are interlaced', 'no file is interlaced'),
    ('Blu-ray and DVD folders', r'blu-?ray|bdmv|bdinfo|\bdvd|m2ts|\bvob\b|\.iso\b', _formats('container (bluray|dvd|m2ts|iso|mpegts|ts|vob)'), '{n} files are discs or .ts', 'there are no Blu-ray or DVD folders'),
    ('AVI', r'\bavi\b', _formats('container avi'), '{n} files are AVI', 'no file is AVI'),
    ('3D', r'\b3d\b|video3d|halftop|halfside|half_?sbs', NEVER, '', '3D films are not something this server has'),
    ('strm files', r'\bstrm\b|shortcut', _formats('container strm'), '{n} titles are .strm files', 'there are no .strm files'),
    ('picture subtitles', r'\bpgs|dvd_?sub|dvb_?sub|vobsub|graphical ?sub|bitmap ?sub', _formats(r'subtitle (pgssub|hdmv_pgs_subtitle|dvdsub|dvd_subtitle|dvbsub|dvb_subtitle)'), '{n} files have picture subtitles', 'no file has picture subtitles'),
    ('styled subtitles', r'\bass\b|\bssa\b|libass|fallback ?font|attachmentextractor', _formats(r'subtitle (ass|ssa)'), '{n} files have styled (ASS) subtitles', 'no file has styled (ASS) subtitles'),
    ('DTS and TrueHD', r'\bdts|truehd|\bmlp\b', _formats(r'audio (dts.*|truehd|dca|mlp)'), '{n} files have DTS or TrueHD sound', 'no file has DTS or TrueHD sound'),
    ('trickplay pictures', r'trick-?play', _on('library EnableTrickplayImageExtraction', 'libraries'), 'trickplay pictures are on', 'trickplay pictures are off'),
    ('chapter pictures', r'chapter ?image', _on('library EnableChapterImageExtraction', 'libraries'), 'chapter pictures are on', 'chapter pictures are off'),
    ('watching folders', r'real-?time ?monitor|filesystemwatcher', _on('library EnableRealtimeMonitor', 'libraries'), 'Jellyfin watches the folders for changes', "Jellyfin doesn't watch the folders by itself"),
    # The same code runs when a program names a folder that changed. Plundarr wrote these facts, so it is there, and it does that.
    ('announced folders', r'librarymonitor|filerefresher|reportfilesystemchang|media/updated', lambda f: None if f is None else 1, 'Plundarr tells Jellyfin about new films and episodes this way', ''),
    ('Quick Connect', r'quick ?connect', _on('QuickConnectAvailable'), 'Quick Connect is on', 'Quick Connect is off'),
    ('logs from apps', r'clientlog', _on('AllowClientLogUpload'), 'apps may send their logs', "apps can't send their logs"),
    ('playlists', r'playlistmanager|playlistscontroller|playlist(resolver|sprovider|item)|/playlists/|\bplaylists\b', _has('playlists'), 'there are {n} playlists', 'there are no playlists'),
    ('collections', r'box ?sets?|collectionmanager|collectioncontroller', _has('collections'), 'there are {n} collections', 'there are no collections'),
    ('limits on accounts', r'parental|unrated|allowed ?tags|blocked ?tags|official ?rating|access ?schedule|blocked ?media|hidden (items?|library)', _limited, '{n} accounts have limits', 'no account has limits'),
    ("Jellyfin's own Android TV app", r'android ?tv', _apps(r'.*android ?tv.*'), "{n} devices use Jellyfin's Android TV app", "nobody uses Jellyfin's Android TV app"),
    ('DLNA', r'emby\.dlna|dlna(server|manager|entrypoint)|ssdp|contentdirectory|upnp', _plugin('dlna'), 'the DLNA plugin is there', "the DLNA plugin isn't there"),
    ('OMDb', r'\bomdb', _plugin('omdb'), 'OMDb is on', 'OMDb is off'),
]
# Used by a change only when nothing above says more. Always true or not known, never false.
WIDER = [('converting', r'transcod|encodinghelper|mediaencoder|streambuilder|dynamichls|streaminghelpers', lambda f: _n(f, 'converts', 'transcode', 'remux', 'directstream') or None, '{n} plays were converted in the last two weeks'),
         ('subtitles', r'subtitle', lambda f: _n(f, 'formats', r'subtitle (?!external).*') or None, '{n} files have subtitles'),
         ('other people', r'.', lambda f: _accounts(f) or None, '{n} more people have an account')]
OUTSIDE = r'HttpRequest|Authentication|Socket|TaskCanceled|OperationCanceled|WebException|SecurityException|ResourceNotFound|IOException|Unauthorized'
# A hole in something that nobody uses here can still be used by somebody else. Only these close it.
CLOSED = ('limits on accounts', 'Windows', 'Mac')
YES, USED, MAYBE, NO = 'happens', 'used', 'maybe', 'no'


def concerns(c, title, what):
    """How far a change is about one thing. 2: all of its files, all places it changes, or half of those and a title that names nothing else, 1: its title or most of those places, 0: not."""
    parts = [(head, [x for x in body if not c.wording(x)]) for _, head, body in c.parts]
    near = [bool(re.search(what, '\n'.join([head, *body]), re.I)) for head, body in parts if body]
    if c.files and all(re.search(what, f, re.I) for f in c.files) or near and all(near):
        return 2
    named = bool(re.search(what, title, re.I))
    if named and not re.search(r',|/|&|\band\b|\bor\b', title) and sum(near) >= len(near) / 2:
        return 2
    return int(named or bool(near) and sum(near) >= 0.75 * len(near))


def tell(text, n):
    text = text.format(n=n)
    if n == 1:
        text = re.sub(r'^there are 1 (\w+)s\b', r'there is 1 \1', text.replace('1 more people have', '1 more person has'))
        text = re.sub(r'^1 (\w+)s (have|are|were|use)\b', lambda m: f"1 {m[1]} { {'have': 'has', 'are': 'is', 'were': 'was', 'use': 'uses'}[m[2]]}", text)
    return text


def matters(c, title, kind, facts):
    """Gives (YES, USED, MAYBE or NO, why)."""
    if c.files and all('/migrations/' in f.lower() for f in c.files) and re.search(r'routines?/', '\n'.join(c.files), re.I):
        return NO, 'it only runs once, when an older Jellyfin is updated'
    # An error in the log says more than anything else.
    if facts and 'log' not in facts['missing']:
        methods = c.methods()
        for e in facts['errors']:
            if re.search(OUTSIDE, e['kind']):
                continue
            for place in e['place'][:4]:
                *_, cls, method = place.split('.')
                if any(f.rsplit('/', 1)[-1].split('.')[0] == cls and method in m for f, m in methods.items()):
                    times = 'once' if e['times'] == 1 else f"{e['times']} times"
                    return YES, f"your log has {e['kind'] or 'an error'} from the same place in the code, {times} in the last week"
    yes, no, open_, unknown = [], [], [], False
    for name, what, test, there, absent in ABOUT:
        how = concerns(c, title, what)
        if how:
            n = test(facts)
            # A title often names one thing of several. Only the code can say that it is about nothing else.
            if n is None or not n and how < 2:
                unknown = True
            elif n:
                yes.append(tell(there, n))
            elif kind in (SECURITY, GUARD) and name not in CLOSED:
                open_.append(absent)
            else:
                no.append(absent)
    # Only when nothing it is about is here.
    if no and not yes and not open_ and not unknown:
        return NO, no[0]
    if yes:
        return USED, ' and '.join(yes[:2])
    if open_:
        return MAYBE, open_[0] + ", but someone could still use the hole"
    if not unknown:
        for name, what, test, there in WIDER:
            if (kind == SECURITY) == (name == 'other people') and re.search(what, '\n'.join(c.files), re.I):
                n = test(facts)
                if n:
                    return USED, tell(there, n)
    return MAYBE, "the rules can't tell" if facts else "Plundarr hasn't said yet what this Jellyfin is used for"
