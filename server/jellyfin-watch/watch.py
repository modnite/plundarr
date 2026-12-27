"""Looks for Jellyfin fixes worth bringing over to our own version of it, by fixed rules. Runs by itself, see the README."""
import json, os, re, subprocess, sys, tempfile, time, traceback, urllib.request
from datetime import date, datetime, timedelta, timezone

import judge

E = os.environ.get
STATE, NOTICES = E('STATE', '/state'), E('NOTICES', '/plundarr/notices-jellyfin.json')
UPSTREAM = E('UPSTREAM', 'https://github.com/jellyfin/jellyfin.git')
JELLYFIN = E('JELLYFIN_URL', 'http://jellyfin:8096')
# Our own version, once there is one: its repository, and the branch or tag that is in use.
OURS_REPO, OURS_REF = E('OURS_REPO', ''), E('OURS_REF', '')
GIT = ['git', '-c', 'safe.directory=*', '-C', os.path.join(STATE, 'jellyfin.git')]
ENGINE, HOURS, DAYS = E('ENGINE', 'radarr'), float(E('HOURS', '12')), int(E('DAYS', '14'))
CVES = E('CVES', 'https://services.nvd.nist.gov/rest/json/cves/2.0?keywordSearch=jellyfin&resultsPerPage=2000')
ADVISORIES = E('ADVISORIES', 'https://api.github.com/repos/jellyfin/jellyfin/security-advisories?per_page=100&state=published')
ABOUT = E('ABOUT', os.path.join(os.path.dirname(NOTICES), 'jellyfin.json'))  # what Plundarr says about the Jellyfin that runs here
PRIVATE = 'Merge commit from fork'  # how GitHub names a fix from a private security report
ENOUGH = 6  # points a change needs to be told about, see judge.py


def log(*a):
    print(datetime.now().strftime('%Y-%m-%d %H:%M'), *a, flush=True)


def git(*a, ok=False, data=None, env=None):
    r = subprocess.run([*GIT, *a], capture_output=True, input=data, env={**os.environ, **(env or {})})
    if r.returncode and not ok:
        raise RuntimeError(f"git {' '.join(a[:3])}: {r.stderr.decode(errors='replace')[-300:]}")
    return r if ok else r.stdout.decode(errors='replace')


def fetch():
    path = os.path.join(STATE, 'jellyfin.git')
    if not os.path.isdir(os.path.join(path, 'objects')):
        subprocess.run(['git', 'init', '-q', '--bare', path], check=True)
    for name, url in (('origin', UPSTREAM), ('ours', OURS_REPO)):
        if not url:
            continue
        # The files themselves are fetched when they are needed.
        for k, v in (('url', url), ('promisor', 'true'), ('partialclonefilter', 'blob:none')):
            git('config', f'remote.{name}.{k}', v)
    git('fetch', '-q', '--prune', '--filter=blob:none', 'origin', '+refs/heads/master:refs/up/master', '+refs/heads/release-*:refs/up/release-*', '+refs/tags/v*:refs/tags/v*')
    if OURS_REPO:
        git('fetch', '-q', '--no-tags', '--filter=blob:none', 'ours', f'+{OURS_REF or "HEAD"}:refs/ours/used')


def get(url, seconds=60):
    q = urllib.request.Request(url, headers={'User-Agent': 'jellyfin-watch', 'Accept': 'application/json'})
    with urllib.request.urlopen(q, timeout=seconds) as r:
        return json.load(r)


def ver(s):
    return tuple(([int(x) for x in re.findall(r'\d+', s)] + [0, 0, 0])[:3])


def ours(state):
    """What we run: our own version when one is set, or else what Jellyfin says it is. Gives (ref, version it is based on)."""
    if OURS_REPO or OURS_REF:
        ref = 'refs/ours/used' if OURS_REPO else OURS_REF
        near = git('describe', '--tags', '--abbrev=0', '--match', 'v[0-9]*', ref, ok=True)
        base = near.stdout.decode().strip() if near.returncode == 0 else state.get('base') or ''
        if not base:
            raise RuntimeError("can't tell which Jellyfin release our version is based on")
        return ref, base
    try:
        v = ver(get(JELLYFIN + '/System/Info/Public', 15)['Version'])
        tags = [t for t in git('tag', '-l', 'v*').split() if ver(t) == v and '-' not in t]
        if tags:
            return tags[0], tags[0]
        raise RuntimeError(f'no release {v}')
    except Exception as e:
        if state.get('base'):
            log("can't ask Jellyfin its version, using the last one:", e)
            return state['base'], state['base']
        raise


# ---- fixes

def code(files):
    return [p for p in files if p and not re.search(judge.NO_CODE, p, re.I)]


def branches(base):
    """The release branches from ours on, the oldest first, then the development branch."""
    l = [b for b in git('for-each-ref', '--format=%(refname)', 'refs/up').split() if re.search(r'/release-\d+(\.\d+)*\.z$', b)]
    b = ver(base)
    # release-12.z is for 12.x, release-10.11.z for 10.11.x
    def ends(r):
        n = [int(x) for x in re.findall(r'\d+', r.rsplit('/', 1)[1])]
        return tuple(n), n >= list(b[:len(n)])
    return sorted((r for r in l if ends(r)[1]), key=lambda r: ends(r)[0]) + ['refs/up/master']


def named(title, body):
    """What a change is about. Merges have that in their text."""
    if title.startswith((PRIVATE, 'Merge pull request')):
        l = [x.strip('* ').strip() for x in body.splitlines()]
        title = next((x for x in l if x and not re.match(r'(co-authored|signed-off)-by', x, re.I)), title)
    return re.sub(r'\s*\(#\d+\)$', '', title)


def changes(ref, base):
    """Every change since ours that Jellyfin merged, each once: {id, commit, day, title, text, stable}."""
    seen, out = set(), []
    for b in branches(base):
        raw = git('log', '--first-parent', '-m', '--name-only', '--no-renames', '--format=%x1e%H%x1f%cs%x1f%s%x1f%b%x1f', b, '--not', ref)
        for one in raw.split('\x1e')[1:]:
            commit, day, title, body, files = one.split('\x1f')
            n = re.search(r'^Merge pull request #(\d+)', title) or re.search(r'\(#(\d+)\)$', title)
            if re.match(r'Backport pull request #|Merge (remote-tracking )?branch', title):
                continue
            hidden = title.startswith(PRIVATE)
            title = named(title, body)
            key = f'#{n[1]}' if n else commit[:9]
            if key in seen or title in seen:
                continue
            seen |= {key, title}
            out.append({'id': key, 'commit': commit, 'day': day, 'title': title, 'text': body, 'stable': 'release' in b, 'private': hidden, 'files': code(files.split('\n'))})
    return out


def bring(commits):
    """Gets all files that the changes touch at once. One by one takes minutes."""
    ids = set()
    for i in range(0, len(commits), 200):
        out = git('diff-tree', '-r', '-m', '--first-parent', '--no-commit-id', '--no-renames', '--stdin', data='\n'.join(commits[i:i + 200]).encode())
        for l in out.splitlines():
            p = l.split()
            if l.startswith(':') and l.endswith('.cs'):
                ids |= {x for x in p[2:4] if x.strip('0')}
    if not ids:
        return
    want = list(ids - set(git('cat-file', '--batch-all-objects', '--unordered', '--batch-check=%(objectname)').split()))
    for i in range(0, len(want), 2000):
        git('-c', 'fetch.negotiationAlgorithm=noop', 'fetch', '-q', '--no-tags', '--no-write-fetch-head', '--filter=blob:none', '--stdin', 'origin', ok=True, data='\n'.join(want[i:i + 2000]).encode())


def taken_apart(c):
    if 'parts' not in c:
        c['parts'] = judge.Change(git('diff', '--no-renames', f"{c['commit']}^1", c['commit']), c['title'])
    return c['parts']


def fits(ref, c, cache):
    """Whether a change still has to be made in our version: 'have', 'fits' or 'differs'. It only compares text."""
    if c['commit'] not in cache:
        cache[c['commit']] = compare(ref, c['commit'], c['files'])
    return cache[c['commit']]


def compare(ref, commit, files):
    if not files:
        return 'differs'
    r = git('diff', '--binary', f'{commit}^1', commit, '--', *files, ok=True)
    if r.returncode:
        raise RuntimeError(f"can't read {commit[:9]}: {r.stderr.decode(errors='replace')[-300:]}")
    patch = r.stdout
    with tempfile.TemporaryDirectory() as d:
        env = {'GIT_INDEX_FILE': os.path.join(d, 'index')}
        git('read-tree', ref, env=env)
        if git('apply', '--cached', '--check', '-', ok=True, data=patch, env=env).returncode == 0:
            return 'fits'
        if git('apply', '--cached', '--check', '-R', '-', ok=True, data=patch, env=env).returncode == 0:
            return 'have'
    return 'differs'


# ---- security reports

def within(v, start=None, after=None, before=None, last=None):
    v = ver(v)
    # "through 12.4" has every 12.4.x in it
    top = last and len(re.findall(r'\d+', last))
    return not (start and v < ver(start) or after and v <= ver(after) or before and v >= ver(before) or last and v[:top] > ver(last)[:top])


def said(text):
    """The versions a report is about, from its text."""
    N = r'(?:versions? )?v?(\d+(?:\.\d+)*)(?:\.x)?'
    m = lambda r: (re.search(r, text, re.I) or [None, None])[1]
    r = {'start': m(rf'(?:from|starting (?:with|in)(?: version)?|in versions?) {N}'), 'before': m(rf'(?:before|prior to|until) (?:version )?{N}'), 'last': m(rf'(?:through|up to(?: and including)?) {N}') or m(rf'{N} and (?:below|earlier)')}
    return r if r['before'] or r['last'] else None


def reports():
    """Security reports about Jellyfin itself: {id, day, title, text, score, ranges, places}."""
    out, failed = {}, []
    try:
        for x in get(CVES)['vulnerabilities']:
            c = x['cve']
            text = next((d['value'] for d in c['descriptions'] if d['lang'] == 'en'), '')
            cpe = [m for k in c.get('configurations', []) for n in k['nodes'] for m in n['cpeMatch'] if ':jellyfin:jellyfin:' in m['criteria']]
            if c.get('vulnStatus') == 'Rejected' or not (cpe or re.match(r'(In )?Jellyfin\b', text)):
                continue
            ranges = [{'start': m.get('versionStartIncluding'), 'after': m.get('versionStartExcluding'), 'before': m.get('versionEndExcluding'), 'last': m.get('versionEndIncluding')} for m in cpe if m.get('vulnerable')]
            ranges = [r for r in ranges if r['before'] or r['last']] or [r for r in [said(text)] if r]
            scores = [m['cvssData']['baseScore'] for l in c.get('metrics', {}).values() for m in l if 'baseScore' in m.get('cvssData', {})]
            out[c['id']] = {'id': c['id'], 'day': c['published'][:10], 'text': text, 'score': max(scores, default=0), 'ranges': ranges, 'links': [r['url'] for r in c.get('references', [])]}
    except Exception as e:
        failed.append(f'CVE list: {e}')
    try:
        for a in get(ADVISORIES):
            i = a.get('cve_id') or a['ghsa_id']
            ranges = []
            for v in a.get('vulnerabilities') or []:
                r = {{'<': 'before', '<=': 'last', '>=': 'start', '>': 'after'}[o]: n for o, n in re.findall(r'(<=|>=|<|>)\s*v?([\d.]+)', v.get('vulnerable_version_range') or '')}
                if r.get('before') or r.get('last'):
                    ranges.append(r)
            old = out.get(i, {})
            out[i] = {'id': i, 'day': (a.get('published_at') or '')[:10], 'text': a['summary'], 'links': [a['html_url'], *old.get('links', [])], 'ranges': ranges or old.get('ranges', []),
                      'score': (a.get('cvss') or {}).get('score') or {'critical': 9.5, 'high': 8, 'medium': 5, 'low': 3}.get(a.get('severity'), 0)}
    except Exception as e:
        failed.append(f"Jellyfin's own reports: {e}")
    return list(out.values()), failed


def places(links):
    """The lines of code a report points at: [(tag, file, from, to)]."""
    out = []
    for u in links:
        m = re.search(r'/blob/([^/]+)/([^#]+)#L(\d+)(?:-L(\d+))?', u)
        if m:
            out.append((m[1], m[2], int(m[3]), int(m[4] or m[3])))
    return out


def lines(ref, file):
    r = git('show', f'{ref}:{file}', ok=True)
    return [x.strip() for x in r.stdout.decode(errors='replace').splitlines()] if r.returncode == 0 else []


def pointed(links):
    """{file: the lines a report points at}, without the short ones that say nothing."""
    out = {}
    for tag, file, a, b in places(links):
        out.setdefault(file, set()).update(x for x in lines(tag, file)[a - 1:b] if len(x) > 20)
    return {f: l for f, l in out.items() if l}


def remains(ref, bad):
    """Whether the lines a report points at are still in our version. None when it points at nothing."""
    if not bad:
        return None
    return any(l & set(lines(ref, f)) for f, l in bad.items())


def repairs(bad, r, all_changes):
    """The change that repairs a report, and whether that is certain: it names the report or the report names it. Otherwise a change that
    takes away most of the lines the report points at."""
    links = ' '.join(r['links'])
    ids = {x.lower() for x in re.findall(r'GHSA-((?:\w{4}-){2}\w{4})', r['id'] + ' ' + links)}
    shas, pulls = re.findall(r'/commit/([0-9a-f]{7,40})', links), {'#' + x for x in re.findall(r'jellyfin/jellyfin/pull/(\d+)', links)}
    titles = set()
    for x in shas:
        g = git('log', '-1', '--format=%s%x1f%b', x, ok=True)
        if g.returncode == 0:
            titles.add(named(*g.stdout.decode(errors='replace').split('\x1f')))
    for c in all_changes:
        text = (c['title'] + ' ' + c['text']).lower()
        if c['id'] in pulls or c['title'] in titles or any(c['commit'].startswith(x) for x in shas) or r['id'].lower() in text or any(i in text for i in ids):
            return c, True
    if shas or pulls:
        return None, False
    for c in all_changes:
        if c['day'] < str(date.fromisoformat(r['day'] or '2000-01-01') - timedelta(days=45)):
            continue
        both = set(c['files']) & set(bad)
        if not both:
            continue
        gone = {x[1:].strip() for x in git('diff', '-U0', f"{c['commit']}^1", c['commit'], '--', *both).splitlines() if x.startswith('-')}
        # Lines that only moved don't count.
        gone -= {x for f in both for x in lines(c['commit'], f)}
        shared = any(w in r['text'].lower() for w in re.findall(r'[a-z]{8,}', c['title'].lower()))
        if any(len(gone & bad[f]) * 3 >= len(bad[f]) or shared and len(gone & bad[f]) > 1 for f in both):
            return c, False
    return None, False


# ---- telling

def short(s, n=90):
    s = re.sub(r'\s+', ' ', s).strip().rstrip('.')
    return s if len(s) <= n else s[:n].rsplit(' ', 1)[0].rstrip(' ,;:') + '…'


def what(text):
    """The part of a report that says what is wrong."""
    text = re.sub(r'^Jellyfin is an? [^.]*\. ', '', text)
    m = re.search(r'contain(?:s|ed)? an? (.+?)(?: vulnerability| flaw)?( in (?:the )?[\w./ ]+?)?(?: (?:that|which|where|by|and)\b|[.,] |\.?$)', text)
    return m[1] + (m[2] or '') if m else re.sub(r'^.*?(?:prior to|before|until|through|below)[^,]*, ', '', text, flags=re.I)


FITS = {'fits': 'fits our version as it is', 'differs': 'needs changes to fit our version'}
MATTERS = {judge.YES: 'It happens to you', judge.USED: 'You use this', judge.MAYBE: 'Could affect you', judge.NO: "Doesn't affect you"}
ORDER = [judge.YES, judge.USED, judge.MAYBE, judge.NO]


def about():
    """What Plundarr says about the Jellyfin that runs here, or None. Old news doesn't count."""
    try:
        with open(ABOUT) as f:
            a = json.load(f)
        if datetime.now(timezone.utc) - datetime.fromisoformat(re.sub(r'\.\d+', '', a['at'])) < timedelta(days=10):
            return a
    except (FileNotFoundError, ValueError, KeyError, TypeError) as e:
        log('nothing to compare with yet:', e)


def look(state):
    fetch()
    ref, base = ours(state)
    state['base'] = base
    at = git('rev-parse', ref + '^{commit}').strip()
    if state.get('at') != at:
        state['at'], state['fits'] = at, {}
    cache, here = state['fits'], about()
    all_changes = changes(ref, base)
    bring([c['commit'] for c in all_changes])
    known, failed = reports()
    found, used, left = [], set(), []
    for r in known:
        if not any(within(base, **x) for x in r['ranges']):
            continue
        bad = pointed(r['links'])
        if remains(ref, bad) is False:
            continue
        c, sure = repairs(bad, r, all_changes)
        how = fits(ref, c, cache) if c else ''
        if how == 'have':
            continue
        if c:
            used.add(c['id'])
        title = short(what(r['text']))
        part = next((m[1] for f in bad if (m := re.search(r'(\w+Controller)\.cs$', f))), '')
        if part and ' in ' not in title and part not in title:
            title += ' in ' + part
        parts = judge.Change('')
        parts.files = list(bad)
        if c:
            parts = taken_apart(c)
        found.append({'id': r['id'], 'kind': 'security', 'points': 10 + r['score'], 'day': r['day'], 'title': title, 'score': r['score'], 'fix': c and c['id'], 'commit': c and c['commit'][:9], 'how': how, 'sure': sure,
                      'since': next((x['before'] for x in r['ranges'] if x.get('before')), None), 'more': short(r['text'], 600), 'here': judge.matters(parts, title, 'security', here), 'clear': True})
    for c in all_changes:
        if c['id'] in used:
            continue
        parts = taken_apart(c)
        n, kind, area, reasons = judge.judge(parts, c['title'], c['text'], c['stable'], c['private'])
        if n <= 0:
            left.append({**c, 'why': 'nothing in it looks like a repair' if area else reasons[0]})
            continue
        how = fits(ref, c, cache)
        if how == 'have':
            continue
        found.append({'id': c['id'], 'kind': kind or area, 'area': area, 'points': n, 'day': c['day'], 'title': short(c['title']), 'fix': c['id'], 'commit': c['commit'][:9], 'how': how, 'stable': c['stable'], 'reasons': reasons,
                      'here': judge.matters(parts, c['title'], kind, here), 'clear': n >= ENOUGH})
    found.sort(key=lambda f: (f['kind'] != 'security', ORDER.index(f['here'][0]), -f['points'], f['day']))
    return found, left, failed, ref, base, len(all_changes), here


def settled():
    """What was turned down: one id on each line of settled.txt, anything after it is a note."""
    try:
        with open(os.path.join(STATE, 'settled.txt')) as f:
            return {l.split()[0] for l in f if l.strip() and not l.startswith('# ')}
    except FileNotFoundError:
        return set()


def repaired(f):
    if f['fix']:
        return f"{'Repaired' if f.get('sure', True) else 'Probably repaired'} in {f['fix']}, which {FITS[f['how']]}."
    return f"Repaired in Jellyfin {f['since']}." if f.get('since') else 'No repair found in Jellyfin yet.'


def message(f):
    how, why = f['here']
    here = f"{MATTERS[how]}: {why}."
    if f['kind'] == 'security' and f.get('score') is not None:
        grade = f" ({f['score']} of 10)" if f['score'] else ''
        return f"Jellyfin security: {f['title']}{grade}. {here} {repaired(f)} {f['id']}"
    # A check that isn't called security is told as what it is.
    does = f" It {f['reasons'][0]}." if f['kind'] == 'guard' else ''
    return f"Jellyfin {'security' if f['kind'] == 'security' else 'fix'}: {f['title']}.{does} {here} {f['fix']} {FITS[f['how']]}."


def tell(state, found, today):
    """What affects us, or could. Security with a repair stays until it is settled, the rest is told for two weeks. All of it stays in the list."""
    first, no = state.setdefault('first', {}), settled()
    open_ = [f for f in found if f['id'] not in no and f['here'][0] != judge.NO]
    for f in open_:
        # A repair that comes later is news, and so is an error that turns up in the log.
        key = f['id'] + ('+' if 'since' in f and f['fix'] else '') + ('!' if f['here'][0] == judge.YES else '')
        f['key'] = key
        first.setdefault(key, str(today))
    fresh = lambda f: (today - date.fromisoformat(first[f['key']])).days < DAYS
    clear = [f for f in open_ if f['clear']]
    safe = [f for f in clear if f['kind'] == 'security' and 'since' in f and (f['fix'] or f['since'] or fresh(f))]
    rest = [f for f in clear if f not in safe and 'since' not in f and fresh(f)]
    out = [message(f) for f in safe[:5]] + [message(f) for f in rest[:4]]
    more, dim = len(safe[5:]) + len(rest[4:]), sum(not f['clear'] and fresh(f) for f in open_)
    if more or dim:
        l = [f"{more} more worth having"] * bool(more) + [f"{dim} the rules can't judge"] * bool(dim)
        out.append(f"Jellyfin has also {' and '.join(l)}. They are in report.md in the jellyfin-watch folder.")
    return out


def write(path, text):
    with open(path + '.new', 'w') as f:
        f.write(text)
    os.chmod(path + '.new', 0o644)
    os.replace(path + '.new', path)


def report(found, left, base, n, failed, here):
    no = settled()
    o = ['# Jellyfin fixes for our version', '', f'Ours is based on {base}. {n} changes since then were looked at on {date.today()}. Every one of them is in one of the lists below, or is already in our version.']
    o += [f'Not everything could be read: {x}' for x in failed]
    o += [f"Compared with this server as it was on {here['at'][:10]}: {here['files']} files, {here['accounts'].get('all', '?')} accounts, apps: {', '.join(sorted(here['apps'])) or 'none'}."] if here else ["Plundarr hasn't said yet what this server is used for, so nothing could be compared with it."]
    if here and here['missing']:
        o.append(f"Not known about this server: {', '.join(here['missing'])}. What depends on that counts as \"could affect you\".")
    lists = [('Security', lambda f: f['kind'] == 'security' and f['clear'] and f['here'][0] != judge.NO), ('Other fixes', lambda f: f['kind'] != 'security' and f['clear'] and f['here'][0] != judge.NO),
             ("The rules can't judge these", lambda f: not f['clear'] and f['here'][0] != judge.NO), ("Doesn't affect you", lambda f: f['here'][0] == judge.NO)]
    for head, pick in lists + [('Turned down', None)]:
        o += ['', f'## {head}', '']
        l = [f for f in found if (f['id'] in no if pick is None else f['id'] not in no and pick(f))]
        o += [f"- {f['id']}: {f['title']}. {MATTERS[f['here'][0]]}: {f['here'][1]}. {repaired(f)}{' Commit ' + f['commit'] + '.' if f['fix'] else ''} {f['day']}, {f['points']:g} points, {f['kind']}{': ' + ', '.join(f['reasons']) if f.get('reasons') else ''}."
              + (f"\n  {f['more']}" if f.get('more') else '') for f in l] or ['Nothing.']
    o += ['', '## Left out', ''] + [f"- {c['id']}: {short(c['title'])}. {c['day']}, {c['why']}." for c in left]
    write(os.path.join(STATE, 'report.md'), '\n'.join(o) + '\n')


def once(state):
    today = date.today()
    try:
        found, left, failed, ref, base, n, here = look(state)
        if not failed:
            state['good'] = str(today)
        report(found, left, base, n, failed, here)
        state['said'] = tell(state, found, today)
        state['base'] = base
        log(f'ours is {base}, {n} changes since, {sum(f['clear'] and f['here'][0] != judge.NO for f in found)} worth having, telling {len(state["said"])}', *failed)
        ok = not failed
    except Exception:
        traceback.print_exc()
        ok = False
    state.setdefault('good', str(today))
    out = list(state.get('said', []))
    # Silence must not look like good news.
    if (today - date.fromisoformat(state['good'])).days >= 7:
        out.append(f"The check for Jellyfin's fixes hasn't fully worked since {state['good']}. Its log says why.")
    write(NOTICES, json.dumps([{'engine': ENGINE, 'source': 'JellyfinFixCheck', 'message': m} for m in out], ensure_ascii=False))
    write(os.path.join(STATE, 'state.json'), json.dumps(state, indent=1))
    return ok


def main():
    try:
        with open(os.path.join(STATE, 'state.json')) as f:
            state = json.load(f)
    except (FileNotFoundError, ValueError):
        state = {}
    while True:
        ok = once(state)
        if 'once' in sys.argv:
            return 0 if ok else 1
        time.sleep((HOURS if ok else 1) * 3600)


if __name__ == '__main__':
    sys.exit(main())
