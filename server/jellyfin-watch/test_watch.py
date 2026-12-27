import json, os, subprocess, tempfile, unittest
from datetime import date, datetime, timedelta, timezone

ROOT = tempfile.mkdtemp()
WORK = os.path.join(ROOT, 'jellyfin')
os.environ.update(STATE=os.path.join(ROOT, 'state'), NOTICES=os.path.join(ROOT, 'notices.json'), UPSTREAM='file://' + WORK, OURS_REF='v12.4',
                  CVES='file://' + os.path.join(ROOT, 'cves.json'), ADVISORIES='file://' + os.path.join(ROOT, 'advisories.json'))
os.environ.update(GIT_CONFIG_COUNT='1', GIT_CONFIG_KEY_0='protocol.file.allow', GIT_CONFIG_VALUE_0='always')
os.makedirs(os.environ['STATE'])
import judge  # noqa: E402
import watch  # noqa: E402  the settings above have to be there first

PLAYLISTS, HELPER = 'Jellyfin.Api/Controllers/PlaylistsController.cs', 'MediaBrowser.Controller/MediaEncoding/EncodingHelper.cs'


def git(*a):
    subprocess.run(['git', '-C', WORK, '-c', 'user.name=t', '-c', 'user.email=t@example.invalid', *a], check=True, capture_output=True)


def commit(title, body='', **files):
    for name, text in files.pop('files', {}).items():
        path = os.path.join(WORK, name)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, 'w') as f:
            f.write(text)
    git('add', '-A')
    git('commit', '-q', '--allow-empty', '-m', title, *(['-m', body] if body else []))


def cve(i, text, links=(), score=7.1):
    return {'cve': {'id': i, 'published': str(date.today()) + 'T00:00:00', 'descriptions': [{'lang': 'en', 'value': text}], 'references': [{'url': u} for u in links],
                    'metrics': {'cvssMetricV31': [{'cvssData': {'baseScore': score}}]}}}


def put(name, what):
    with open(os.path.join(ROOT, name), 'w') as f:
        json.dump(what, f)


def facts(**more):
    f = {'at': datetime.now(timezone.utc).isoformat(), 'version': '12.4', 'accounts': {'all': 3, 'admins': 1}, 'apps': {'Plundarr': 2}, 'plugins': [], 'kinds': {'movies': 1}, 'has': {'tuners': 0, 'songs': 0, 'books': 0, 'photos': 0, 'playlists': 2, 'collections': 0},
         'on': {}, 'hardware': 'none', 'files': 90, 'formats': {'video hevc': 60, 'range SDR': 90}, 'converts': {'transcode': 7}, 'errors': [], 'missing': []}
    return {**f, **more}


def diff(name, minus='', plus='', where='public class Thing'):
    return (f'diff --git a/{name} b/{name}\n--- a/{name}\n+++ b/{name}\n@@ -10,3 +10,3 @@ {where}\n' + ''.join(f'-{x}\n' for x in minus.splitlines()) + ''.join(f'+{x}\n' for x in plus.splitlines()))



def change(*a, **k):
    return judge.Change(diff(*a, **k))


UNKNOWN = "Could affect you: Plundarr hasn't said yet what this Jellyfin is used for."
DIM = "Jellyfin has also 2 the rules can't judge. They are in report.md in the jellyfin-watch folder."


class Judge(unittest.TestCase):
    """The code decides, and what is on the server."""

    def matters(self, c, title='', kind='', f=None):
        return judge.matters(c, title, kind, facts() if f is None else f)

    def test_vague_titles(self):
        for name, minus, plus, kind in (
                ('Jellyfin.Api/Controllers/UserController.cs', '    public ActionResult Get(Guid id)', '    if (!RequestHelpers.AssertCanUpdateUser(User, id)) { return Forbid(); }', 'guard'),
                ('Emby.Server.Implementations/Library/LibraryManager.cs', '_cache.Clear();', 'lock (_cacheLock) { _cache.Clear(); }\nif (item is null) { return; }', None)):
            n, k, *_ = judge.judge(change(name, minus, plus), 'Small changes')
            self.assertGreater(n, 0, name)
            if kind:
                self.assertGreaterEqual(n, watch.ENOUGH)
                self.assertEqual(k, kind)

    def test_moved_code_is_no_check(self):
        line = '    if (!User.HasPermission(PermissionKind.IsAdministrator)) { return Forbid(); }'
        self.assertLess(judge.judge(change('Jellyfin.Api/Controllers/UserController.cs', line, '    ' + line), 'Move')[0], watch.ENOUGH)

    def test_moved_lines_are_a_change(self):
        inside = change('MediaBrowser.MediaEncoding/Encoder/MediaEncoder.cs', 'if (result is null) { throw new FfmpegException(); }', '    if (result is null) { throw new FfmpegException(); }')
        other = change('Emby.Server.Implementations/Library/A.cs', 'Save(a);\nTell(a);', 'Tell(a);\nSave(a);')
        for c in (inside, other):
            self.assertEqual((c.plus, c.minus), ([], []))
            self.assertGreater(judge.judge(c, 'Stop it in time')[0], 0)
        # Not when a whole file shifts, or only its imports do.
        self.assertEqual(judge.judge(change('Emby.Server.Implementations/Library/A.cs', 'namespace A\n    Save(a);', 'namespace A;\nSave(a);'))[0], 0)
        self.assertEqual(judge.judge(change('Emby.Server.Implementations/Library/A.cs', 'using System;\nusing Abc;', 'using Abc;\nusing System;'))[0], 0)

    def test_secrets_in_the_log(self):
        name = 'Emby.Server.Implementations/Session/SessionManager.cs'
        old, new = '_logger.LogInformation("Logging out access token {0}", device.AccessToken);', '_logger.LogInformation("Logging out {0}", device.DeviceName);'
        n, kind, _, why = judge.judge(change(name, old, new), 'Do not log secrets or access tokens')
        self.assertGreaterEqual(n, watch.ENOUGH)
        self.assertEqual((kind, why[0]), ('security', 'keeps secrets out of the log'))
        # Titles that don't say it, and secrets that only the title names.
        self.assertGreaterEqual(judge.judge(change(name, old, new), 'Small changes')[0], watch.ENOUGH)
        self.assertGreater(judge.judge(judge.Change(diff(name, '_logger.LogDebug("Got {0}", x);', '_logger.LogDebug("Got it");'), 'Keep passwords private'))[0], 0)
        self.assertEqual(judge.judge(change(name, '_logger.LogDebug("Got {0}", x);', '_logger.LogDebug("Got it");'), 'Say it better')[0], 0)

    def test_announced_folders(self):
        c = change('Emby.Server.Implementations/IO/FileRefresher.cs', 'a();', 'b();')
        how, why = self.matters(c, 'Prevent full library scan when real-time monitoring detects folder changes', f=facts(on={'library EnableRealtimeMonitor': False}))
        self.assertEqual((how, why), ('used', 'Plundarr tells Jellyfin about new films and episodes this way'))
        self.assertEqual(judge.matters(c, '', '', None)[0], 'maybe')

    def test_no_code(self):
        self.assertEqual(judge.judge(change('tests/Some.Tests/A.cs', 'a', 'b'))[0], 0)
        self.assertEqual(judge.judge(change('Emby.Server.Implementations/Localization/Core/de.json', 'a', 'b'))[0], 0)

    def test_not_used_here(self):
        guide = change('src/Jellyfin.LiveTv/Guide/GuideManager.cs', 'a();', 'b();')
        self.assertEqual(self.matters(guide), ('no', 'no TV tuner is set up'))
        self.assertEqual(self.matters(guide, f=facts(has={**facts()['has'], 'tuners': 1}))[0], 'used')
        self.assertEqual(self.matters(guide, f=facts(missing=['tuners']))[0], 'maybe')
        self.assertEqual(judge.matters(guide, '', '', None)[0], 'maybe')
        # Somebody else can use a hole in it all the same.
        self.assertEqual(self.matters(guide, kind='security')[0], 'maybe')

    def test_title_that_names_one_of_several(self):
        c = change('Jellyfin.Server.Implementations/Item/Items.cs', 'Save(all);', 'foreach (var part in all.Chunk(500)) { Save(part); }')
        self.assertEqual(self.matters(c, 'Fix saving large batches and music')[0], 'maybe')

    def test_one(self):
        for text, say in (('{n} files have HDR', '1 file has HDR'), ('there are {n} books', 'there is 1 book'), ('{n} more people have an account', '1 more person has an account'), ('{n} tuners are set up', '1 tuner is set up')):
            self.assertEqual(judge.tell(text, 1), say)

    def test_in_the_log(self):
        c = change('Emby.Server.Implementations/Library/Finder.cs', 'x.Name;', 'x?.Name;', 'public string FindName(Item x)')
        e = [{'kind': 'NullReferenceException', 'place': ['Emby.Server.Implementations.Library.Finder.FindName'], 'times': 4, 'last': '2026-12-26'}]
        how, why = self.matters(c, f=facts(errors=e))
        self.assertEqual((how, '4 times' in why), ('happens', True))
        e[0]['place'] = ['Emby.Server.Implementations.Library.Finder.Other']
        self.assertEqual(self.matters(c, f=facts(errors=e))[0], 'maybe')


class Watch(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        os.makedirs(WORK)
        git('init', '-q', '-b', 'master')
        git('config', 'uploadpack.allowFilter', 'true')
        git('config', 'uploadpack.allowAnySHA1InWant', 'true')
        body = 'line one of the playlist code\n' * 3 + 'ItemIds = everything.Select(x => x.Id).ToList();\n' + 'the last line of the playlist\n'
        commit('Start', files={PLAYLISTS: body, HELPER: 'a\nb\nc\n', 'Emby.Naming/Names.cs': 'x\n', 'Emby.Server.Implementations/LiveTv/Guide.cs': 'x\n'})
        git('tag', 'v12.4')
        git('branch', 'release-12.z')
        git('checkout', '-q', 'release-12.z')
        commit('Fix audio gaps after a restart (#1)', files={HELPER: 'a\nb\nc\nd\n'})
        commit('Fix guide crash (#2)', files={'Emby.Server.Implementations/LiveTv/Guide.cs': 'y\n'})
        commit('Update the playback wording (#3)', files={HELPER: 'a\nb\nc\nd\n// said better\n'})
        git('checkout', '-q', 'master')
        commit('Backport pull request #1 from jellyfin/release-12.z', files={HELPER: 'a\nb\nc\nd\n'})
        commit('Fix a typo in names (#4)', files={'Emby.Naming/Names.cs': 'z\n'})
        put('advisories.json', [])

    def setUp(self):
        put('cves.json', {'vulnerabilities': [
            cve('CVE-1', 'Jellyfin through 12.4 contains an information disclosure vulnerability that lets users see ids.', [f'https://github.com/jellyfin/jellyfin/blob/v12.4/{PLAYLISTS}#L4']),
            cve('CVE-2', 'Jellyfin is a media server. Prior to version 12.0, a file can be read.'),
            cve('CVE-3', 'Seerr is a request manager for Jellyfin. Through 99.0 it has a problem.')]})
        for f in ('state/state.json', 'state/settled.txt', 'notices.json'):
            if os.path.exists(os.path.join(ROOT, f)):
                os.remove(os.path.join(ROOT, f))

    def told(self, state=None):
        self.assertTrue(watch.once({} if state is None else state))
        with open(watch.NOTICES) as f:
            l = json.load(f)
        self.assertTrue(all(n['engine'] == 'radarr' and n['source'] == 'JellyfinFixCheck' for n in l))
        return [n['message'] for n in l]

    def test_what_counts(self):
        self.assertEqual(self.told(), ['Jellyfin security: information disclosure in PlaylistsController (7.1 of 10). ' + UNKNOWN + ' No repair found in Jellyfin yet. CVE-1',
                                       'Jellyfin fix: Fix audio gaps after a restart. ' + UNKNOWN + ' #1 fits our version as it is.', DIM])

    def test_compared_with_the_server(self):
        put('jellyfin.json', facts())
        try:
            l = self.told()
            self.assertIn('Jellyfin fix: Fix audio gaps after a restart. You use this: 7 plays were converted in the last two weeks. #1 fits our version as it is.', l)
            self.assertIn(DIM.replace('also 2', 'also 1'), l)  # the guide, without a tuner
            put('jellyfin.json', facts(at='2020-01-01T00:00:00.123456789Z'))
            self.assertIn(UNKNOWN, self.told()[0])
        finally:
            os.remove(os.path.join(ROOT, 'jellyfin.json'))

    def test_nothing_is_dropped(self):
        self.told()
        with open(os.path.join(ROOT, 'state/report.md')) as f:
            l = f.read()
        for i in ('#1:', '#2:', '#3:', 'CVE-1:'):
            self.assertIn(f'\n- {i} ', l)

    def test_turned_down(self):
        with open(os.path.join(ROOT, 'state/settled.txt'), 'w') as f:
            f.write('#1 not for us\nCVE-1\n#2\n#4\n')
        self.assertEqual(self.told(), [])

    def test_two_weeks(self):
        state = {}
        self.told(state)
        state['first'] = {k: str(date.today() - timedelta(days=14)) for k in state['first']}
        self.assertEqual(self.told(state), [])

    def test_repair_and_ours(self):
        git('checkout', '-q', '-b', 'repaired', 'master')
        with open(os.path.join(WORK, PLAYLISTS)) as f:
            commit('Only show what the user may see (#9)', files={PLAYLISTS: f.read().replace('everything.Select', 'allowed.Select')})
        git('branch', '-f', 'release-13.z')
        try:
            self.assertIn('Probably repaired in #9, which fits our version as it is.', self.told()[0])
            # Our own version has both repairs, made by hand.
            git('checkout', '-q', '-b', 'ours', 'v12.4')
            git('checkout', 'repaired', '--', PLAYLISTS, HELPER)
            commit('Ours')
            watch.OURS_REPO, watch.OURS_REF = 'file://' + WORK, 'ours'
            self.assertEqual(self.told(), [DIM])  # the guide and the names
        finally:
            watch.OURS_REPO, watch.OURS_REF = '', 'v12.4'
            git('branch', '-D', 'release-13.z')
            git('checkout', '-q', 'master')

    def test_jellyfins_own_report(self):
        put('advisories.json', [{'ghsa_id': 'GHSA-aaaa-bbbb-cccc', 'cve_id': None, 'summary': 'Names can be read by anyone', 'severity': 'high', 'html_url': 'https://github.com/jellyfin/jellyfin/security/advisories/GHSA-aaaa-bbbb-cccc',
                                 'published_at': '2026-12-01T00:00:00Z', 'vulnerabilities': [{'vulnerable_version_range': '>= 12.0, < 12.5'}], 'cvss': {'score': None}}])
        try:
            self.assertIn('Jellyfin security: Names can be read by anyone (8 of 10). ' + UNKNOWN + ' Repaired in Jellyfin 12.5. GHSA-aaaa-bbbb-cccc', self.told())
        finally:
            put('advisories.json', [])

    def test_broken_is_told(self):
        state = {}
        before = self.told(state)
        with open(os.path.join(ROOT, 'cves.json'), 'w') as f:
            f.write('no')
        self.assertFalse(watch.once(state))
        state['good'] = str(date.today() - timedelta(days=8))
        watch.once(state)
        with open(watch.NOTICES) as f:
            l = [n['message'] for n in json.load(f)]
        self.assertIn("hasn't fully worked since", l[-1])
        self.assertEqual(before[1], l[0])

    def test_versions(self):
        for text, v, yes in (('Jellyfin through 12.4 has', 'v12.4', True), ('Jellyfin through 12.4 has', 'v12.4.1', True), ('Jellyfin through 12.4 has', 'v12.5', False), ('Prior to 10.11.9, a', 'v10.11.8', True),
                             ('Prior to 10.11.9, a', 'v10.11.9', False), ('From 10.9.0 until 10.11.10, the', 'v10.8.2', False), ('In Jellyfin 10.8.x through 10.8.3, the', 'v10.8.3', True)):
            self.assertEqual(watch.within(v, **watch.said(text)), yes, (text, v))


if __name__ == '__main__':
    unittest.main()
